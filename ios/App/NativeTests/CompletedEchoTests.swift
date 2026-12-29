import Foundation
import InstantClient
import XCTest
@testable import Instant

@MainActor final class CompletedEchoTests: XCTestCase {
    func testConsentAndPlanRefusalStopCaptureAndKeepAudioLocal() async throws {
        let cases: [(Int, String, String, Bool)] = [
            (402, "subscription_required", RewindCopy.freeLimit, true),
            (403, "ai_consent_required", RewindCopy.consentRequired, false),
        ]
        for (status, code, message, paywall) in cases {
            let f = try fixture()
            f.server.start = .hold
            f.configure(); f.model.start(length: 3600)
            try await eventually { f.model.isRecording && f.server.holding == 1 }
            let part = try f.capture.emit()
            f.server.start = .status(status, code); f.server.release()
            try await f.ended()
            XCTAssertEqual(f.model.notice, message)
            XCTAssertEqual(f.model.paywallRequested, paywall)
            XCTAssertEqual(f.server.posts, ["/api/v1/listening/sessions"])
            XCTAssertEqual(try f.sessions().first?.delivery?.state, .unavailable)
            XCTAssertTrue(f.hasAudio(part))
        }
    }

    func testCaptureStartsDuringRegistrationAndSendsPartsInOrderAfterIt() async throws {
        let f = try fixture()
        f.server.start = .hold
        f.configure(); f.model.networkChanged(.wifi)
        f.model.start(length: 3600)
        try await eventually { f.model.isRecording && f.server.holding == 1 }
        let session = try XCTUnwrap(f.sessions().first)
        XCTAssertEqual(session.id, f.sessionID); XCTAssertNil(session.endedAt)
        XCTAssertEqual(session.delivery?.state, .waiting)
        let first = try f.capture.emit(), second = try f.capture.emit()
        try await eventually { f.model.pending.count == 2 }
        XCTAssertEqual(f.server.posts, ["/api/v1/listening/sessions"])
        f.server.start = .accept; f.server.release()
        try await eventually { f.server.uploadedParts == [first, second] }
        XCTAssertEqual(try f.sessions().first?.delivery?.state, .registered)
        XCTAssertTrue(f.model.isRecording)
    }

    func testOfflineStartKeepsAudioAfterStopAndRetriesTheIdenticalRegistration() async throws {
        let f = try fixture()
        f.server.start = .offline
        f.configure()
        f.model.start(length: 3600)
        try await eventually { f.model.isRecording && f.server.starts.count == 1 }
        let first = try f.capture.emit(), second = try f.capture.emit()
        f.model.stop()
        try await f.ended()
        XCTAssertTrue(f.hasAudio(first)); XCTAssertTrue(f.hasAudio(second))
        XCTAssertEqual(try f.sessions().first?.delivery?.state, .waiting)
        XCTAssertEqual(f.server.posts, ["/api/v1/listening/sessions"])

        f.server.start = .accept
        f.model.networkChanged(.wifi)
        try await eventually { f.server.endReasons == ["manual"] && (try? f.sessions().isEmpty) == true }
        XCTAssertEqual(f.server.starts.count, 2)
        XCTAssertEqual(f.server.starts.first, f.server.starts.last, "The same capture identity survives a failed request")
        XCTAssertEqual(f.server.uploadedParts, [first, second])
        XCTAssertEqual(Array(f.server.posts.suffix(2)), ["/api/v1/listening/batches",
            "/api/v1/listening/sessions/\(f.server.starts.last?["sessionId"] ?? "")/end"])
        XCTAssertFalse(f.hasAudio(first)); XCTAssertFalse(f.hasAudio(second))
    }

    func testRelaunchRecoversQueuedAudioForItsAccountAndUploadsBeforeEnd() async throws {
        let f = try fixture()
        let started = Date().addingTimeInterval(-120)
        let id = UUID().uuidString.lowercased()
        try EchoSessionStore(store: f.store).save(LocalEchoSession(id: id, startedAt: started, plannedEndAt: started.addingTimeInterval(3600),
            timeZone: "UTC", delivery: RewindLocalDelivery(audioChoice: nil)))
        var scoped = f.store; scoped.sessionId = id
        let writer = ListeningSegmentWriter(store: scoped, origin: started)
        try writer.handle(.begin(sample: 0, audio: [Float](repeating: 0.1, count: 16_000), overlap: 0))
        try writer.handle(.end(sample: 16_000))
        let part = try XCTUnwrap(f.store.recordings().first?.id)
        try ListeningBatchStore(store: f.store).seal(completedSessionIDs: [id])

        var unfinished: ListeningSegmentWriter? = ListeningSegmentWriter(store: scoped, origin: started.addingTimeInterval(30))
        try unfinished?.handle(.begin(sample: 0, audio: [Float](repeating: 0.1, count: 16_000), overlap: 0))
        unfinished = nil
        let rawPart = try XCTUnwrap(f.store.recordings().last?.id)
        XCTAssertNotEqual(part, rawPart)
        XCTAssertTrue(FileManager.default.fileExists(atPath: f.store.rawURL(rawPart).path))

        f.configure(scope: "another-" + f.scope)
        try await eventually { f.model.localSessions.isEmpty }
        XCTAssertTrue(f.hasAudio(part))
        XCTAssertTrue(f.server.posts.isEmpty)

        f.configure()
        f.model.networkChanged(.wifi)
        try await eventually { f.server.endReasons == ["manual"] && (try? f.sessions().isEmpty) == true }
        XCTAssertFalse(f.model.isRecording)
        XCTAssertEqual(f.server.posts, ["/api/v1/listening/sessions", "/api/v1/listening/batches",
            "/api/v1/listening/batches", "/api/v1/listening/sessions/\(id)/end"])
        XCTAssertEqual(f.server.uploadedParts, [part, rawPart])
        XCTAssertFalse(f.hasAudio(part))
        XCTAssertFalse(FileManager.default.fileExists(atPath: f.store.rawURL(rawPart).path))
    }

    func testAClosedRegistrationNeverUploadsOrDiscardsQueuedAudio() async throws {
        let f = try fixture()
        f.server.start = .hold
        f.configure(); f.model.start(length: 3600)
        try await eventually { f.model.isRecording && f.server.holding == 1 }
        let id = try XCTUnwrap(f.sessionID), part = try f.capture.emit()
        f.model.stop()
        f.server.start = .closed; f.server.release()
        try await eventually { f.model.localSessions.first?.delivery?.state == .unavailable && !f.model.isFinishing }
        XCTAssertTrue(f.hasAudio(part))
        XCTAssertEqual(f.server.posts, ["/api/v1/listening/sessions"])
        f.model.deleteUnavailableRewind(id)
        XCTAssertTrue(try f.sessions().isEmpty)
        XCTAssertFalse(f.hasAudio(part))
    }

    func testPartsUploadWhileRecordingAndAFailureIsShown() async throws {
        let f = try fixture()
        try await f.begin()
        let first = try f.capture.emit()
        try await eventually { f.server.uploadedParts == [first] && (try? f.store.recordings().isEmpty) == true }
        XCTAssertFalse(f.hasAudio(first)); XCTAssertFalse(f.model.partsFailing)
        f.server.parts = .offline
        let second = try f.capture.emit()
        try await eventually { f.model.partsFailing }
        XCTAssertTrue(f.hasAudio(second), "A part that failed while recording stays for the next attempt")
        XCTAssertTrue(f.model.isRecording, "A failing upload never pauses the recording")
        f.server.parts = .accept
        f.model.networkChanged(.offline); XCTAssertTrue(f.model.partsFailing)
        f.model.networkChanged(.wifi)
        try await eventually { !f.model.partsFailing && f.server.uploadedParts == [first, second] }
        XCTAssertFalse(f.hasAudio(second))
        XCTAssertTrue(f.server.endReasons.isEmpty)
    }

    func testOnlyTheDeletedBatchResponseDropsAPart() async throws {
        let f = try fixture()
        try await f.begin()
        f.server.parts = .status(410, "gone")
        let part = try f.capture.emit()
        try await eventually { f.model.partsFailing }
        XCTAssertTrue(f.hasAudio(part), "Another 410 is a failure, not a refusal of this part")
        f.server.parts = .status(410, "batch_deleted")
        f.model.networkChanged(.offline); f.model.networkChanged(.wifi)
        try await eventually { !f.model.partsFailing && (try? f.store.recordings().isEmpty) == true }
        XCTAssertFalse(f.hasAudio(part)); XCTAssertTrue(try ListeningBatchStore(store: f.store).batches().isEmpty)
        XCTAssertTrue(f.server.uploadedParts.isEmpty); XCTAssertTrue(f.model.isRecording)
    }

    func testStopKeepsTheAudioAndSendsItLaterWhenUploadsFail() async throws {
        let f = try fixture()
        try await f.begin()
        f.server.parts = .offline
        let part = try f.capture.emit()
        try await eventually { f.model.partsFailing }
        let id = try XCTUnwrap(f.sessionID)
        f.model.stop()
        XCTAssertFalse(f.model.isListening); XCTAssertEqual(f.model.endingSessionID, id)
        try await f.ended()
        XCTAssertTrue(f.server.endReasons.isEmpty, "The end waits for the last part")
        XCTAssertEqual(f.model.notice, RewindCopy.queuedToSync)
        XCTAssertTrue(f.hasAudio(part)); XCTAssertEqual(f.model.localSessions.map(\.id), [id])
        f.server.parts = .accept
        f.model.networkChanged(.offline); f.model.networkChanged(.wifi)
        try await eventually { f.server.endReasons == ["manual"] && (try? f.sessions().isEmpty) == true }
        XCTAssertEqual(f.server.uploadedParts, [part])
        XCTAssertEqual(f.server.posts.last, "/api/v1/listening/sessions/\(id)/end")
        XCTAssertFalse(f.hasAudio(part)); XCTAssertTrue(try f.store.recordings().isEmpty)
        XCTAssertTrue(try ListeningBatchStore(store: f.store).batches().isEmpty)
    }

    func testStopDoesNotWaitForAHangingUpload() async throws {
        let f = try fixture(stopBudget: (0.3, 2))
        try await f.begin()
        f.server.parts = .hold
        let part = try f.capture.emit()
        try await eventually { f.server.holding == 1 }
        let stopped = Date()
        f.model.stop()
        try await f.ended()
        XCTAssertLessThan(Date().timeIntervalSince(stopped), 2.5, "The end does not wait for an upload that hangs")
        XCTAssertTrue(f.server.endReasons.isEmpty)
        XCTAssertTrue(f.hasAudio(part)); XCTAssertEqual(try f.sessions().count, 1)
        XCTAssertEqual(f.model.notice, RewindCopy.queuedToSync)
    }

    func testStopUploadsTheRemainingPartsBeforeTheEnd() async throws {
        let f = try fixture()
        f.finalParts = 1
        try await f.begin()
        f.model.networkChanged(.offline)
        let part = try f.capture.emit()
        try await eventually { f.model.pending.count == 1 }
        XCTAssertEqual(f.server.posts, ["/api/v1/listening/sessions"])
        let id = try XCTUnwrap(f.sessionID)
        f.model.stop()
        try await f.ended()
        let last = try XCTUnwrap(f.capture.finalPartIDs.first)
        XCTAssertEqual(f.server.uploadedParts, [part, last], "Stop uploads the queued part and the final part in capture order")
        XCTAssertEqual(f.server.posts.last, "/api/v1/listening/sessions/\(id)/end")
        XCTAssertEqual(f.server.posts.filter { $0.hasSuffix("/end") }.count, 1)
        XCTAssertNil(f.model.notice)
        XCTAssertFalse(f.hasAudio(part)); XCTAssertFalse(f.hasAudio(last)); XCTAssertTrue(try f.sessions().isEmpty)
    }

    func testFailedEndIsSentLaterWithoutAnyAudio() async throws {
        let f = try fixture()
        try await f.begin()
        f.server.end = .offline
        let part = try f.capture.emit()
        try await eventually { f.server.uploadedParts == [part] }
        let id = try XCTUnwrap(f.sessionID)
        f.model.stop()
        try await f.ended()
        XCTAssertFalse(f.hasAudio(part), "Audio the server has does not stay on the phone")
        XCTAssertTrue(try f.store.recordings().isEmpty)
        let waiting = try XCTUnwrap(f.sessions().first)
        XCTAssertEqual(waiting.id, id); XCTAssertNotNil(waiting.endedAt)
        XCTAssertTrue(f.model.localSessions.isEmpty, "An ended Rewind is never shown as waiting to sync")
        f.server.end = .accept
        let sent = f.server.posts.count
        f.model.flushSessionEnds()
        try await eventually { (try? f.sessions().isEmpty) == true }
        XCTAssertEqual(Array(f.server.posts.dropFirst(sent)), ["/api/v1/listening/sessions/\(id)/end"])
    }

    func testAudioOfAnEarlierRunIsDeletedAndOnlyItsEndIsSent() async throws {
        let f = try fixture()
        let now = Date(), sessions = EchoSessionStore(store: f.store)
        let open = LocalEchoSession(id: UUID().uuidString.lowercased(), startedAt: now.addingTimeInterval(-600), plannedEndAt: now.addingTimeInterval(3000), timeZone: "UTC")
        let ended = LocalEchoSession(id: UUID().uuidString.lowercased(), startedAt: now.addingTimeInterval(-7200), plannedEndAt: now.addingTimeInterval(-3600), timeZone: "UTC",
            endedAt: now.addingTimeInterval(-3600), reason: .duration)
        let expired = LocalEchoSession(id: UUID().uuidString.lowercased(), startedAt: now.addingTimeInterval(-262_800), plannedEndAt: now.addingTimeInterval(-259_200), timeZone: "UTC",
            endedAt: now.addingTimeInterval(-259_200))
        for session in [open, ended, expired] { try sessions.save(session) }
        var parts: [String] = []
        for index in 0..<2 {
            let start = now.addingTimeInterval(Double(index) * 30 - 600)
            let item = PendingRecording(id: UUID().uuidString.lowercased(), startedAt: start, endedAt: start.addingTimeInterval(30), ready: true, listeningSessionId: open.id)
            try f.store.save(item); try Data([1, 2, 3]).write(to: f.store.audioURL(item.id)); parts.append(item.id)
            if index == 0 { try ListeningBatchStore(store: f.store).seal(completedSessionIDs: [open.id]) }
        }
        XCTAssertEqual(try ListeningBatchStore(store: f.store).batches().count, 1)
        f.configure(); f.model.networkChanged(.wifi)
        try await eventually { f.server.posts.count == 2 && (try? f.sessions().isEmpty) == true }
        try await Task.sleep(for: .milliseconds(100))
        XCTAssertEqual(f.server.posts, ["/api/v1/listening/sessions/\(ended.id)/end", "/api/v1/listening/sessions/\(open.id)/end"],
            "An end that is more than a day late is dropped")
        XCTAssertEqual(f.server.endReasons, ["duration", "manual"])
        XCTAssertTrue(f.server.uploadedParts.isEmpty, "Audio of an earlier run is never uploaded")
        for part in parts { XCTAssertFalse(f.hasAudio(part)) }
        XCTAssertTrue(try f.store.recordings().isEmpty); XCTAssertTrue(try ListeningBatchStore(store: f.store).batches().isEmpty)
        XCTAssertTrue(f.model.pending.isEmpty); XCTAssertTrue(f.model.localSessions.isEmpty)
        XCTAssertEqual(f.model.notice, RewindCopy.stoppedWhenClosed)
    }

    func testConsentAndPlanRefusalOfAPartStopTheRewind() async throws {
        let cases: [(RewindServer.Reply, String, Bool)] = [
            (.status(403, "ai_consent_required"), "Allow AI processing in Impo to use Rewind.", false),
            (.status(402, "subscription_required"), "Impo Free records up to 1 hour. Choose 1 hour, or upgrade to Impo Pro for longer Rewinds.", true),
        ]
        for (reply, message, paywall) in cases {
            let f = try fixture()
            try await f.begin()
            f.server.parts = reply
            let part = try f.capture.emit()
            try await f.ended()
            XCTAssertEqual(f.server.endReasons, ["manual"])
            XCTAssertEqual(f.model.notice, message, "The refusal is shown, not a connection message")
            XCTAssertEqual(f.model.paywallRequested, paywall)
            XCTAssertFalse(f.hasAudio(part)); XCTAssertTrue(try f.sessions().isEmpty)
            try await Task.sleep(for: .milliseconds(100))
            XCTAssertEqual(f.server.posts.filter { $0.hasSuffix("/listening/batches") }.count, 2, "Once while recording and once at stop")
        }
    }

    func testAChangedLoginStopsTheRewindAndUploadsNothingMore() async throws {
        let f = try fixture()
        try await f.begin()
        f.model.networkChanged(.offline)
        let part = try f.capture.emit()
        try await eventually { f.model.pending.count == 1 }
        let id = try XCTUnwrap(f.sessionID)
        f.loginIsCurrent = false
        f.model.configure(scope: nil, client: nil)
        await f.model.drain()
        XCTAssertFalse(f.model.isListening)
        XCTAssertFalse(f.model.isRecording)
        XCTAssertEqual(f.server.posts, ["/api/v1/listening/sessions"], "Nothing is sent with a login that is no longer current")
        XCTAssertFalse(f.hasAudio(part)); XCTAssertTrue(try f.store.recordings().isEmpty)
        XCTAssertEqual(try f.sessions().map(\.id), [id])
        f.loginIsCurrent = true
        f.configure()
        try await eventually { f.server.endReasons == ["manual"] && (try? f.sessions().isEmpty) == true }
        XCTAssertEqual(f.server.posts, ["/api/v1/listening/sessions", "/api/v1/listening/sessions/\(id)/end"])
        XCTAssertNil(f.model.notice)
    }

    func testChangedLoginDuringFinalUploadDoesNotSendEnd() async throws {
        let f = try fixture()
        try await f.begin()
        let id = try XCTUnwrap(f.sessionID)
        f.model.networkChanged(.offline)
        try f.capture.emit()
        try await eventually { f.model.pending.count == 1 }
        f.server.parts = .hold
        f.model.stop()
        try await eventually { f.server.holding == 1 }
        XCTAssertEqual(f.server.posts, ["/api/v1/listening/sessions", "/api/v1/listening/batches"])

        f.loginIsCurrent = false
        f.model.configure(scope: nil, client: nil)
        f.server.parts = .accept
        f.server.release()
        await f.model.drain()

        XCTAssertFalse(f.model.isRecording)
        XCTAssertTrue(f.server.endReasons.isEmpty)
        XCTAssertEqual(try f.sessions().map(\.id), [id])
        f.loginIsCurrent = true
        f.configure()
        try await eventually { f.server.endReasons == ["manual"] && (try? f.sessions().isEmpty) == true }
    }

    private func fixture(stopBudget: (uploads: TimeInterval, end: TimeInterval) = (RewindStopBudget.uploads, RewindStopBudget.end)) throws -> RewindFixture {
        let fixture = try RewindFixture(stopBudget: stopBudget)
        addTeardownBlock { await fixture.close() }
        return fixture
    }
}

@MainActor private func eventually(_ predicate: () -> Bool, file: StaticString = #filePath, line: UInt = #line) async throws {
    for _ in 0..<300 { if predicate() { return }; try await Task.sleep(for: .milliseconds(10)) }
    XCTFail("Timed out waiting for the Rewind", file: file, line: line)
}

@MainActor private final class RewindFixture {
    let root: URL
    let scope: String
    let store: ListeningStore
    let server = RewindServer()
    private let http: URLSession
    private let client: InstantClient
    private(set) var model: ListeningModel!
    private(set) var captures: [PartCapture] = []
    var loginIsCurrent = true
    var finalParts = 0

    init(stopBudget: (uploads: TimeInterval, end: TimeInterval)) throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        let scope = "rewind-" + UUID().uuidString.lowercased(), host = "rewind-\(UUID().uuidString.lowercased()).invalid"
        self.root = root; self.scope = scope
        store = try ListeningStore(scope: scope, root: root)
        RewindProtocol.register(host, server)
        let config = URLSessionConfiguration.ephemeral; config.protocolClasses = [RewindProtocol.self]
        http = URLSession(configuration: config)
        client = InstantClient(baseURL: URL(string: "https://\(host)")!, bearerToken: "test", session: http)
        model = ListeningModel(storageRoot: root, captureFactory: { [unowned self] store, update in
            let capture = PartCapture(store: store, update: update, finalParts: self.finalParts)
            self.captures.append(capture)
            return capture
        }, requestPermission: { true }, isAppActive: { true }, observeAudio: false, observeNetwork: false, stopBudget: stopBudget)
    }

    var capture: PartCapture { captures[captures.count - 1] }
    var sessionID: String? { model.listeningSessionID?.uuidString.lowercased() }
    func sessions() throws -> [LocalEchoSession] { try EchoSessionStore(store: store).sessions() }
    func hasAudio(_ id: String) -> Bool { FileManager.default.fileExists(atPath: store.audioURL(id).path) }

    func configure(scope: String? = nil) {
        model.configure(scope: scope ?? self.scope, client: client, authorizationID: "login", isCurrent: { [unowned self] in self.loginIsCurrent })
    }

    func begin() async throws {
        configure(); model.networkChanged(.wifi)
        model.start(length: 3600)
        try await eventually { self.model.isRecording && self.model.localSessions.first?.isRegistered == true }
    }

    func ended() async throws {
        try await eventually { !self.model.isListening && !self.model.isFinishing && self.model.endingSessionID == nil }
    }

    func close() async {
        server.shutDown()
        model.stop()
        await model.drain()
        http.invalidateAndCancel()
        try? FileManager.default.removeItem(at: root)
        UserDefaults.standard.removeObject(forKey: "impo.echo.sessionLength.\(scope)")
    }
}

private final class PartCapture: ListeningCaptureSession, @unchecked Sendable {
    private let store: ListeningStore
    private let update: @Sendable (ListeningCapture.Update) -> Void
    private let finalParts: Int
    private let lock = NSLock()
    private var count = 0
    private var last: [String] = []
    var isReceivingAudio: Bool { true }
    var finalPartIDs: [String] { lock.withLock { last } }
    init(store: ListeningStore, update: @escaping @Sendable (ListeningCapture.Update) -> Void, finalParts: Int) {
        self.store = store; self.update = update; self.finalParts = finalParts
    }
    func start() async throws { }
    func stop(deactivateSession: Bool) async -> String? {
        let ids = (0..<finalParts).compactMap { _ in try? write() }
        lock.withLock { last += ids }
        return nil
    }
    @discardableResult func emit() throws -> String {
        let id = try write()
        update(.saved)
        return id
    }
    private func write() throws -> String {
        let index = lock.withLock { count += 1; return count }
        let id = UUID().uuidString.lowercased(), start = Date().addingTimeInterval(Double(index) * 30 - 3600)
        try store.save(PendingRecording(id: id, startedAt: start, endedAt: start.addingTimeInterval(30), ready: true, listeningSessionId: store.sessionId))
        try Data([1, 2, 3]).write(to: store.audioURL(id))
        return id
    }
}

private final class RewindServer: @unchecked Sendable {
    enum Reply { case accept, closed, status(Int, String), offline, hold }
    private let lock = NSLock()
    private var replies: [String: Reply] = [:]
    private var seen: [String] = []
    private var reasons: [String] = []
    private var accepted: [String] = []
    private var registrations: [[String: String]] = []
    private var held: [RewindProtocol] = []
    var start: Reply { get { reply("start") } set { set("start", newValue) } }
    var parts: Reply { get { reply("parts") } set { set("parts", newValue) } }
    var end: Reply { get { reply("end") } set { set("end", newValue) } }
    var posts: [String] { lock.withLock { seen } }
    var starts: [[String: String]] { lock.withLock { registrations } }
    var endReasons: [String] { lock.withLock { reasons } }
    var uploadedParts: [String] { lock.withLock { accepted } }
    var holding: Int { lock.withLock { held.count } }
    private func reply(_ key: String) -> Reply { lock.withLock { replies[key] ?? .accept } }
    private func set(_ key: String, _ value: Reply) { lock.withLock { replies[key] = value } }
    private static func kind(_ path: String) -> String { path.hasSuffix("/listening/batches") ? "parts" : path.hasSuffix("/end") ? "end" : "start" }

    func receive(_ request: RewindProtocol, path: String, body: [String: Any]) -> Reply {
        lock.withLock {
            seen.append(path)
            if Self.kind(path) == "start" { registrations.append(body.compactMapValues { $0 as? String }) }
            if path.hasSuffix("/end"), let reason = body["reason"] as? String { reasons.append(reason) }
            let reply = replies[Self.kind(path)] ?? .accept
            if case .hold = reply { held.append(request) }
            return reply
        }
    }
    func uploaded(_ body: [String: Any]) {
        let ids = (body["items"] as? [[String: Any]] ?? []).compactMap { $0["segmentId"] as? String }
        lock.withLock { accepted += ids }
    }
    func forget(_ request: RewindProtocol) { lock.withLock { held.removeAll { $0 === request } } }
    func release() {
        let waiting = lock.withLock {
            let waiting = held.map { ($0, replies[Self.kind($0.request.url?.path ?? "")] ?? .accept) }
            held = []
            return waiting
        }
        for (request, reply) in waiting { request.answer(reply) }
    }
    func shutDown() {
        lock.withLock { replies = ["start": .offline, "parts": .offline, "end": .offline] }
        release()
    }
}

private final class RewindProtocol: URLProtocol, @unchecked Sendable {
    private final class Registry: @unchecked Sendable { let lock = NSLock(); var servers: [String: RewindServer] = [:] }
    private static let registry = Registry()
    static func register(_ host: String, _ server: RewindServer) { registry.lock.withLock { registry.servers[host] = server } }
    private var server: RewindServer? { request.url?.host.flatMap { host in Self.registry.lock.withLock { Self.registry.servers[host] } } }
    private var body: [String: Any] = [:]
    override class func canInit(with request: URLRequest) -> Bool { request.url?.host?.hasPrefix("rewind-") == true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func stopLoading() { server?.forget(self) }
    override func startLoading() {
        guard request.httpMethod == "POST", let server, let path = request.url?.path else {
            if !replyEchoLifecycleIfNeeded() { respond(404, ["error": ["code": "not_found", "message": "Synthetic route not found", "retryable": false]]) }
            return
        }
        body = listeningTestRequestBody(request)
        answer(server.receive(self, path: path, body: body))
    }
    func answer(_ reply: RewindServer.Reply) {
        switch reply {
        case .hold: break
        case .offline: client?.urlProtocol(self, didFailWithError: URLError(.notConnectedToInternet))
        case .closed:
            respond(200, ["session": ["id": body["sessionId"] ?? "", "startedAt": body["startedAt"] ?? "",
                "plannedEndAt": body["plannedEndAt"] ?? "", "endedAt": body["startedAt"] ?? "",
                "status": "empty", "endReason": "abandoned", "recordingCount": 0, "timeZone": "UTC"]])
        case .status(let status, let code): respond(status, ["error": ["code": code, "message": "Synthetic failure", "retryable": false]])
        case .accept:
            guard request.url?.path.hasSuffix("/listening/batches") == true else { _ = replyEchoLifecycleIfNeeded(); return }
            server?.uploaded(body)
            respond(202, ["status": "accepted", "batchId": body["batchId"] ?? "", "streamId": body["streamId"] ?? "", "sequence": body["sequence"] ?? 0])
        }
    }
    private func respond(_ status: Int, _ body: [String: Any]) {
        client?.urlProtocol(self, didReceive: HTTPURLResponse(url: request.url!, statusCode: status, httpVersion: nil, headerFields: nil)!, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: try! JSONSerialization.data(withJSONObject: body)); client?.urlProtocolDidFinishLoading(self)
    }
}
