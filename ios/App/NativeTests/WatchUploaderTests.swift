import Foundation
import XCTest
import InstantClient
@testable import Instant

/// Synthetic metadata/bytes and URLProtocol only; no keychain, WatchConnectivity or microphone.
@MainActor final class WatchUploaderTests: XCTestCase {
    func testNewPhoneOwnerWinsBeforeCredentialDelivery() throws {
        let nextOwner = "synthetic-owner-b"
        let waiting = WatchRewindAccount(hasPhoneContext: true, phoneOwner: nextOwner, credentialOwner: "synthetic-owner")
        XCTAssertEqual(waiting.recordingOwner, nextOwner)
        XCTAssertTrue(waiting.needsCredential, "A previous offer for B must not suppress a new matching credential request")
        XCTAssertFalse(waiting.acceptsCredential(owner: "synthetic-owner"), "A delayed A delivery cannot replace the B context")
        XCTAssertTrue(waiting.acceptsCredential(owner: nextOwner))
        XCTAssertFalse(waiting.mayContinue(recordingOwnedBy: "synthetic-owner"))
        let connected = WatchRewindAccount(hasPhoneContext: true, phoneOwner: nextOwner, credentialOwner: nextOwner)
        XCTAssertFalse(connected.needsCredential); XCTAssertFalse(connected.acceptsCredential(owner: "synthetic-owner"))
    }

    func testExplicitSignOutCannotUseStaleCredentialButOfflinePairedOwnerSurvives() {
        let signedOut = WatchRewindAccount(hasPhoneContext: true, phoneOwner: nil, credentialOwner: "alice")
        XCTAssertNil(signedOut.recordingOwner); XCTAssertFalse(signedOut.credentialIsCurrent)
        XCTAssertFalse(signedOut.needsCredential); XCTAssertFalse(signedOut.acceptsCredential(owner: "alice"))
        let offline = WatchRewindAccount(hasPhoneContext: false, phoneOwner: nil, credentialOwner: "alice")
        XCTAssertEqual(offline.recordingOwner, "alice"); XCTAssertTrue(offline.credentialIsCurrent)
        let unknown = WatchRewindAccount(hasPhoneContext: false, phoneOwner: nil, credentialOwner: nil)
        XCTAssertNil(unknown.recordingOwner); XCTAssertTrue(unknown.needsCredential)
    }

    func testStartRegistersTheSessionBeforeAnythingIsSaved() async throws {
        let f = try WatchUploadFixture(); defer { f.close() }
        let recording = try await f.start()
        XCTAssertNil(recording.endedAt)
        XCTAssertEqual(f.state.paths, ["/api/v1/listening/sessions"])
        XCTAssertEqual(f.state.sources, ["watch"])
        XCTAssertEqual(try f.store.recordings().map(\.id), [recording.id])
    }

    func testRefusedStartRecordsNothingAndIsNotRetried() async throws {
        let cases: [(WatchUploadState.Reply, WatchRewindStartFailure, String)] = [
            (.status(402, "subscription_required"), .subscriptionRequired, "Impo Free records up to 1 hour. Choose 1 hour, or upgrade to Impo Pro for longer Rewinds."),
            (.status(403, "ai_consent_required"), .consentRequired, "Allow AI processing in Impo on your iPhone to use Rewind."),
            (.offline, .noConnection, "Rewind needs a connection to start."),
            (.status(503, "unavailable"), .noConnection, "Rewind needs a connection to start."),
        ]
        for (reply, expected, message) in cases {
            let f = try WatchUploadFixture(); defer { f.close() }
            f.state.start = reply
            let result = await f.uploader.start(length: 3600, owner: f.credential.owner, credential: f.credential)
            XCTAssertEqual(result, .failure(expected))
            XCTAssertEqual(expected.message, message)
            XCTAssertEqual(f.state.paths, ["/api/v1/listening/sessions"], "A refused start is asked once")
            XCTAssertTrue(try f.store.recordings().isEmpty)
        }
    }

    func testStartNeedsTheCredentialOfTheRecordingOwner() async throws {
        let f = try WatchUploadFixture(); defer { f.close() }
        let missing = await f.uploader.start(length: 3600, owner: f.credential.owner, credential: nil)
        let other = await f.uploader.start(length: 3600, owner: "synthetic-owner-b", credential: f.credential)
        XCTAssertEqual(missing, .failure(.notConnected)); XCTAssertEqual(other, .failure(.notConnected))
        XCTAssertTrue(f.state.paths.isEmpty); XCTAssertTrue(try f.store.recordings().isEmpty)
    }

    func testPartsUploadWhileRecordingAndAFailureIsReported() async throws {
        let f = try WatchUploadFixture(); defer { f.close() }
        let recording = try await f.start()
        try f.addPart(recording.id, 1)
        let sent = await f.uploader.uploadPending(recording.id, credential: f.credential)
        XCTAssertEqual(sent, .sent); XCTAssertFalse(f.audioExists(recording.id, 1))
        f.state.parts = .status(503, "unavailable")
        try f.addPart(recording.id, 2)
        let failing = await f.uploader.uploadPending(recording.id, credential: f.credential)
        XCTAssertEqual(failing, .failing); XCTAssertTrue(f.audioExists(recording.id, 2))
        XCTAssertEqual(try f.store.recording(recording.id).pendingParts, 1)
        f.state.parts = .accept
        let recovered = await f.uploader.uploadPending(recording.id, credential: f.credential)
        XCTAssertEqual(recovered, .sent); XCTAssertFalse(f.audioExists(recording.id, 2))
        XCTAssertFalse(f.state.paths.contains { $0.hasSuffix("/end") }, "Only Stop ends the session")
    }

    func testMismatchedReceiptKeepsThePart() async throws {
        let f = try WatchUploadFixture(); defer { f.close() }
        let recording = try await f.start()
        try f.addPart(recording.id, 1)
        f.state.parts = .mismatch
        let outcome = await f.uploader.uploadPending(recording.id, credential: f.credential)
        XCTAssertEqual(outcome, .failing)
        XCTAssertTrue(f.audioExists(recording.id, 1))
        XCTAssertEqual(try f.store.recording(recording.id).pendingParts, 1)
    }

    func testOnlyExactDeletedBatchResponseDropsThePart() async throws {
        for code in ["expired", "batch_deleted"] {
            let f = try WatchUploadFixture(); defer { f.close() }
            let recording = try await f.start()
            try f.addPart(recording.id, 1)
            f.state.parts = .status(410, code)
            let outcome = await f.uploader.uploadPending(recording.id, credential: f.credential)
            XCTAssertEqual(outcome, code == "batch_deleted" ? .sent : .failing)
            XCTAssertEqual(f.audioExists(recording.id, 1), code != "batch_deleted")
            XCTAssertEqual(f.state.paths.filter { $0.hasSuffix("/listening/batches") }.count, 1)
        }
    }

    func testPlanAndConsentRefusalsOfAPartAreNotConnectionFailures() async throws {
        let cases: [(WatchUploadState.Reply, WatchUploader.Parts)] = [
            (.status(402, "subscription_required"), .subscriptionRequired), (.status(403, "ai_consent_required"), .consentRequired),
        ]
        for (reply, expected) in cases {
            let f = try WatchUploadFixture(); defer { f.close() }
            let recording = try await f.start()
            try f.addPart(recording.id, 1); try f.addPart(recording.id, 2)
            f.state.parts = reply
            let outcome = await f.uploader.uploadPending(recording.id, credential: f.credential)
            XCTAssertEqual(outcome, expected)
            XCTAssertEqual(f.state.paths.filter { $0.hasSuffix("/listening/batches") }.count, 1, "The pass stops at the refusal")
        }
    }

    func testRejectedCredentialIsReportedAtStartAndOnAPart() async throws {
        let f = try WatchUploadFixture(); defer { f.close() }
        let recording = try await f.start()
        try f.addPart(recording.id, 1)
        f.state.parts = .status(401, "unauthorized"); f.state.start = .status(401, "unauthorized")
        let part = await f.uploader.uploadPending(recording.id, credential: f.credential)
        XCTAssertEqual(part, .credentialRejected); XCTAssertTrue(f.audioExists(recording.id, 1))
        let second = await f.uploader.start(length: 3600, owner: f.credential.owner, credential: f.credential)
        XCTAssertEqual(second, .failure(.credentialRejected))
        XCTAssertEqual(WatchRewindStartFailure.credentialRejected.message, "Open Impo on your iPhone to connect your account.")
    }

    func testStopKeepsWhatCouldNotBeSentAndSendsItLater() async throws {
        let f = try WatchUploadFixture(); defer { f.close() }
        let recording = try await f.start()
        try f.addPart(recording.id, 1); try f.addPart(recording.id, 2)
        f.state.parts = .offline
        f.uploader.markEnded(recording.id, at: recording.startedAt.addingTimeInterval(60), reason: .duration)
        let finished = await f.uploader.finish(recording.id, credential: f.credential, uploadBudget: 2, endTimeout: 2)
        XCTAssertEqual(finished, .init(dropped: 0, ended: false, kept: true))
        XCTAssertTrue(f.state.endReasons.isEmpty, "The end waits for the last part")
        XCTAssertTrue(f.audioExists(recording.id, 1)); XCTAssertTrue(f.audioExists(recording.id, 2))
        f.state.parts = .accept
        let waiting = await f.uploader.sendPendingEnds(credential: f.credential, now: recording.startedAt.addingTimeInterval(120))
        XCTAssertEqual(waiting, 0)
        XCTAssertEqual(f.state.paths.suffix(3), ["/api/v1/listening/batches", "/api/v1/listening/batches", "/api/v1/listening/sessions/\(recording.id)/end"])
        XCTAssertEqual(f.state.endReasons, ["duration"])
        XCTAssertFalse(f.audioExists(recording.id, 1)); XCTAssertFalse(f.audioExists(recording.id, 2))
        XCTAssertTrue(try f.store.recordings().isEmpty)
    }

    func testStopDoesNotWaitForAHangingUpload() async throws {
        let f = try WatchUploadFixture(); defer { f.close() }
        let recording = try await f.start()
        try f.addPart(recording.id, 1)
        f.state.parts = .hold
        f.uploader.markEnded(recording.id, at: recording.startedAt.addingTimeInterval(30), reason: .manual)
        let began = Date()
        let finished = await f.uploader.finish(recording.id, credential: f.credential, uploadBudget: 0.3, endTimeout: 2)
        XCTAssertLessThan(Date().timeIntervalSince(began), 2, "The upload budget bounds Stop")
        XCTAssertEqual(finished, .init(dropped: 0, ended: false, kept: true))
        XCTAssertEqual(f.state.paths.filter { $0.hasSuffix("/listening/batches") }.count, 1)
        XCTAssertTrue(f.state.endReasons.isEmpty)
        XCTAssertTrue(f.audioExists(recording.id, 1)); XCTAssertEqual(try f.store.recordings().map(\.id), [recording.id])
    }

    func testStopUploadsTheRemainingPartsBeforeTheEnd() async throws {
        let f = try WatchUploadFixture(); defer { f.close() }
        let recording = try await f.start()
        try f.addPart(recording.id, 1); try f.addPart(recording.id, 2)
        f.uploader.markEnded(recording.id, at: recording.startedAt.addingTimeInterval(60), reason: .manual)
        let finished = await f.uploader.finish(recording.id, credential: f.credential, uploadBudget: 2, endTimeout: 2)
        XCTAssertEqual(finished, .init(dropped: 0, ended: true))
        XCTAssertEqual(f.state.paths.suffix(3), ["/api/v1/listening/batches", "/api/v1/listening/batches", "/api/v1/listening/sessions/\(recording.id)/end"])
        XCTAssertTrue(try f.store.recordings().isEmpty)
    }

    func testFailedEndIsKeptWithoutAudioAndSentLaterWithoutAnyUpload() async throws {
        let f = try WatchUploadFixture(); defer { f.close() }
        let recording = try await f.start()
        try f.addPart(recording.id, 1)
        f.state.end = .offline
        f.uploader.markEnded(recording.id, at: recording.startedAt.addingTimeInterval(30), reason: .duration)
        let finished = await f.uploader.finish(recording.id, credential: f.credential, uploadBudget: 2, endTimeout: 2)
        XCTAssertEqual(finished, .init(dropped: 0, ended: false))
        XCTAssertFalse(f.audioExists(recording.id, 1), "Audio the server has does not stay on the watch")
        XCTAssertEqual(try f.store.recordings().map(\.id), [recording.id])
        let stillWaiting = await f.uploader.sendPendingEnds(credential: f.credential, now: recording.startedAt.addingTimeInterval(120))
        XCTAssertEqual(stillWaiting, 1)
        f.state.end = .accept
        let uploadsBefore = f.state.paths.filter { $0.hasSuffix("/listening/batches") }.count
        let waiting = await f.uploader.sendPendingEnds(credential: f.credential, now: recording.startedAt.addingTimeInterval(180))
        XCTAssertEqual(waiting, 0)
        XCTAssertEqual(f.state.paths.filter { $0.hasSuffix("/listening/batches") }.count, uploadsBefore, "Only the end is retried")
        XCTAssertEqual(f.state.endReasons.last, "duration")
        XCTAssertTrue(try f.store.recordings().isEmpty)
    }

    func testEndRefusedByTheServerIsFinal() async throws {
        let f = try WatchUploadFixture(); defer { f.close() }
        let recording = try await f.start()
        f.state.end = .status(404, "session_unknown")
        f.uploader.markEnded(recording.id, at: recording.startedAt.addingTimeInterval(5), reason: .manual)
        let finished = await f.uploader.finish(recording.id, credential: f.credential, uploadBudget: 2, endTimeout: 2)
        XCTAssertEqual(finished, .init(dropped: 0, ended: true))
        XCTAssertTrue(try f.store.recordings().isEmpty)
    }

    func testAudioOfAnEarlierRunIsSentBeforeItsEnd() async throws {
        let f = try WatchUploadFixture(); defer { f.close() }
        let own = try f.leftover(), old = try f.leftover(offset: -200_000)
        let foreign = try f.leftover(owner: "synthetic-owner-b", offset: 240)
        let waiting = await f.uploader.sendPendingEnds(credential: f.credential, now: own.startedAt.addingTimeInterval(600))
        XCTAssertEqual(waiting, 1, "Another account's end waits for its own credential")
        XCTAssertEqual(f.state.paths.filter { $0.hasSuffix("/listening/batches") }.count, 2)
        XCTAssertEqual(Set(f.state.paths.filter { $0.hasSuffix("/end") }), Set([own, old].map { "/api/v1/listening/sessions/\($0.id)/end" }))
        for recording in [own, old] { XCTAssertFalse(f.audioExists(recording.id, 1)) }
        XCTAssertTrue(f.audioExists(foreign.id, 1))
        XCTAssertEqual(try f.store.recordings().map(\.id), [foreign.id])
        let expired = await f.uploader.sendPendingEnds(credential: f.credential, now: foreign.plannedEndAt.addingTimeInterval(RewindStopBudget.registrationWindow + 1))
        XCTAssertEqual(expired, 0); XCTAssertTrue(try f.store.recordings().isEmpty)
    }
}

@MainActor private final class WatchUploadFixture {
    let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
    let store: WatchRecordingStore
    let credential: WatchCredential
    let state = WatchUploadState()
    let http: URLSession
    let uploader: WatchUploader
    init() throws {
        store = try WatchRecordingStore(directory: root)
        let host = "watch-upload-" + UUID().uuidString.lowercased() + ".invalid"
        credential = WatchCredential(message: ["watchCredential": "impo-device-synthetic", "echoOwner": "synthetic-owner", "watchAPI": "https://\(host)"])!
        WatchUploadProtocol.register(host, state)
        let configuration = URLSessionConfiguration.ephemeral; configuration.protocolClasses = [WatchUploadProtocol.self]
        let transport = URLSession(configuration: configuration); http = transport
        uploader = WatchUploader(store: store, makeClient: { credential in
            InstantClient(baseURL: credential.api, bearerToken: credential.token, session: transport)
        })
    }
    func start() async throws -> WatchRecording {
        try await uploader.start(length: 3600, owner: credential.owner, credential: credential).get()
    }
    func addPart(_ id: String, _ sequence: Int) throws {
        var recording = try store.recording(id)
        let start = recording.startedAt.addingTimeInterval(Double(sequence - 1) * 30)
        recording.parts.append(.init(sequence: sequence, startedAt: start, endedAt: start.addingTimeInterval(30)))
        try Data([1, 2, 3]).write(to: store.audio(id, part: sequence))
        try store.save(recording)
    }
    func leftover(owner: String? = "synthetic-owner", offset: TimeInterval = 0) throws -> WatchRecording {
        let start = Date(timeIntervalSince1970: 1793966400 + offset)
        var recording = WatchRecording(startedAt: start, plannedEndAt: start.addingTimeInterval(3600), timeZone: "UTC", owner: owner)
        recording.parts.append(.init(sequence: 1, startedAt: start, endedAt: start.addingTimeInterval(30)))
        try Data([1, 2, 3]).write(to: store.audio(recording.id, part: 1))
        try store.save(recording); return recording
    }
    func audioExists(_ id: String, _ sequence: Int) -> Bool { FileManager.default.fileExists(atPath: store.audio(id, part: sequence).path) }
    func close() { http.invalidateAndCancel(); try? FileManager.default.removeItem(at: root) }
}

private final class WatchUploadState: @unchecked Sendable {
    enum Reply { case accept, mismatch, status(Int, String), offline, hold }
    private let lock = NSLock()
    private var replies: [String: Reply] = [:]
    private var seen: [String] = []
    private var reasons: [String] = []
    private var origins: [String] = []
    var start: Reply { get { reply("start") } set { set("start", newValue) } }
    var parts: Reply { get { reply("parts") } set { set("parts", newValue) } }
    var end: Reply { get { reply("end") } set { set("end", newValue) } }
    var paths: [String] { lock.withLock { seen } }
    var endReasons: [String] { lock.withLock { reasons } }
    var sources: [String] { lock.withLock { origins } }
    private func reply(_ key: String) -> Reply { lock.withLock { replies[key] ?? .accept } }
    private func set(_ key: String, _ value: Reply) { lock.withLock { replies[key] = value } }
    func record(_ path: String, body: [String: Any]) {
        lock.withLock {
            seen.append(path)
            if path.hasSuffix("/end"), let reason = body["reason"] as? String { reasons.append(reason) }
            if path.hasSuffix("/listening/sessions"), let source = body["source"] as? String { origins.append(source) }
        }
    }
}
private final class WatchUploadProtocol: URLProtocol, @unchecked Sendable {
    private final class Registry: @unchecked Sendable { let lock = NSLock(); var states: [String: WatchUploadState] = [:] }
    private static let registry = Registry()
    static func register(_ host: String, _ state: WatchUploadState) { registry.lock.withLock { registry.states[host] = state } }
    override class func canInit(with request: URLRequest) -> Bool { request.url?.host?.hasPrefix("watch-upload-") == true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func stopLoading() { }
    override func startLoading() {
        let state = Self.registry.lock.withLock { Self.registry.states[request.url!.host!]! }
        let path = request.url!.path, body = listeningTestRequestBody(request)
        state.record(path, body: body)
        let batch = path.hasSuffix("/listening/batches")
        switch batch ? state.parts : path.hasSuffix("/end") ? state.end : state.start {
        case .hold: return
        case .offline: client?.urlProtocol(self, didFailWithError: URLError(.notConnectedToInternet))
        case .status(let status, let code): respond(status, ["error": ["code": code, "message": "Synthetic failure", "retryable": false]])
        case .mismatch: respond(202, ["status": "accepted", "batchId": body["batchId"]!, "streamId": "wrong", "sequence": body["sequence"]!])
        case .accept:
            if batch { respond(202, ["status": "accepted", "batchId": body["batchId"]!, "streamId": body["streamId"]!, "sequence": body["sequence"]!]) }
            else { _ = replyEchoLifecycleIfNeeded() }
        }
    }
    private func respond(_ status: Int, _ body: [String: Any]) {
        client?.urlProtocol(self, didReceive: HTTPURLResponse(url: request.url!, statusCode: status, httpVersion: nil, headerFields: nil)!, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: try! JSONSerialization.data(withJSONObject: body)); client?.urlProtocolDidFinishLoading(self)
    }
}
