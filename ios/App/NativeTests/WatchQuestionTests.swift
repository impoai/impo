import CryptoKit
import Foundation
import InstantClient
import XCTest
@testable import Instant

@MainActor final class WatchQuestionTests: XCTestCase {
    func testProductionRecordingOwnerWaitsForAuthenticationRestoration() throws {
        let name = "watch-owner-\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: name))
        defer { defaults.removePersistentDomain(forName: name) }
        defaults.set(AppModel.productionServerURL, forKey: "instant.backend")
        defaults.set(true, forKey: "instant.live")
        let model = AppModel(defaults: defaults)
        XCTAssertFalse(model.usesRealAuth)
        XCTAssertNil(model.listeningScope, "A cold launch must not bind Watch audio to the development account on production")
        XCTAssertNil(model.listeningClient())
        model.backendURL = "http://127.0.0.1:3001"
        XCTAssertNotNil(model.listeningScope, "Explicit local-development accounts remain supported")
        XCTAssertNil(WatchQuestionAccount.owner(AppModel.productionServerURL + "|instant-dev-alice"))
        XCTAssertEqual(WatchQuestionAccount.owner("http://127.0.0.1:3001|instant-dev-alice"), "http://127.0.0.1:3001|instant-dev-alice")
        XCTAssertEqual(WatchQuestionAccount.owner(AppModel.productionServerURL + "|clerk:alice"), AppModel.productionServerURL + "|clerk:alice")
    }

    func testLatestReplacementRejectsLateFilesAndReceiptsAcrossRelaunch() throws {
        let f = try QuestionFixture(); defer { f.close() }
        let first = WatchQuestion(owner: "alice", createdAt: Date(timeIntervalSince1970: 100))
        let latest = WatchQuestion(owner: "alice", createdAt: Date(timeIntervalSince1970: 101))
        try f.receive(first, bytes: "old"); try f.receive(latest, bytes: "new")
        let reopened = try WatchQuestionStore(directory: f.root)
        XCTAssertEqual(try reopened.records(owner: "alice").map(\.id), [latest.id])
        XCTAssertFalse(FileManager.default.fileExists(atPath: reopened.audio(first.id).path))
        XCTAssertFalse(try reopened.accept(id: first.id, owner: "alice"))
        XCTAssertNil(try reopened.receive(first, file: f.clip("old")))
        XCTAssertEqual(try reopened.audioData(id: latest.id, owner: "alice"), Data("new".utf8))
        XCTAssertFalse(try reopened.accept(id: latest.id, owner: "bob"))
        XCTAssertTrue(try reopened.accept(id: latest.id, owner: "alice"))
        XCTAssertFalse(FileManager.default.fileExists(atPath: reopened.audio(latest.id).path))
        XCTAssertNotNil(try reopened.receive(latest, file: f.clip("duplicate"))?.acceptedAt)
        XCTAssertFalse(FileManager.default.fileExists(atPath: reopened.audio(latest.id).path))
        XCTAssertFalse(try reopened.accept(id: latest.id, owner: "alice"))
        XCTAssertNil(try reopened.receive(first, file: f.clip("old after receipt")))
    }

    func testAnnouncementFencesOldAudioAndPreservesImmutableRetryPayload() throws {
        let f = try QuestionFixture(); defer { f.close() }
        let first = WatchQuestion(owner: "alice", createdAt: Date(timeIntervalSince1970: 100))
        let latest = WatchQuestion(owner: "alice", createdAt: Date(timeIntervalSince1970: 101))
        try f.receive(first); try f.store.announce(latest)
        XCTAssertNil(try f.store.receive(first, file: f.clip()))
        XCTAssertNil(try f.store.audioData(id: latest.id, owner: "alice"))
        try f.receive(latest)
        XCTAssertTrue(try f.store.bindDevice(id: latest.id, owner: "alice", deviceID: "phone"))
        XCTAssertEqual(try f.store.announce(latest)?.deviceID, "phone")
        XCTAssertThrowsError(try f.store.bindDevice(id: latest.id, owner: "alice", deviceID: "changed"))
        XCTAssertThrowsError(try f.store.receive(latest, file: f.clip("changed audio")))
        XCTAssertThrowsError(try f.store.receive(WatchQuestion(owner: "bob", id: latest.id, createdAt: latest.createdAt), file: f.clip()))
    }

    func testUnboundOfflineCaptureBindsOnceAndWatchKeepsOnlyOneRecording() throws {
        let f = try QuestionFixture(); defer { f.close() }
        let offline = WatchQuestion(owner: nil)
        try f.store.begin(offline); try f.receive(offline)
        XCTAssertNil(WatchQuestion(metadata: offline.metadata))
        try f.store.bindOwner(id: offline.id, owner: "alice")
        try f.store.bindOwner(id: offline.id, owner: "bob")
        XCTAssertEqual(try f.store.allRecords().first?.question.owner, "alice")
        let latest = WatchQuestion(owner: "bob")
        try f.store.begin(latest); try f.receive(latest)
        XCTAssertEqual(try f.store.allRecords().map(\.id), [latest.id])
        XCTAssertFalse(FileManager.default.fileExists(atPath: f.store.audio(offline.id).path))
        XCTAssertNil(try f.store.audioData(id: latest.id, owner: "alice"))
    }

    func testMalformedTransfersAndVoiceLimitsAndBothComplicationLinks() throws {
        let f = try QuestionFixture(); defer { f.close() }
        for q in [WatchQuestion(owner: ""), WatchQuestion(owner: "alice", id: "../../outside"), WatchQuestion(owner: "alice", timeZone: "Invalid/Zone")] {
            XCTAssertNil(WatchQuestion(metadata: q.metadata))
            XCTAssertThrowsError(try f.store.receive(q, file: f.clip()))
        }
        let q = WatchQuestion(owner: "alice")
        XCTAssertEqual(WatchQuestion(metadata: q.metadata), q)
        XCTAssertThrowsError(try f.store.receive(q, file: f.clip("")))
        XCTAssertThrowsError(try f.store.receive(q, file: f.clip(String(repeating: "x", count: WatchQuestionStore.maxAudioBytes + 1))))
        XCTAssertTrue(EchoDeepLink.isQuestion(EchoDeepLink.question))
        XCTAssertFalse(EchoDeepLink.isQuestion(EchoDeepLink.start(hours: 1)))
        XCTAssertEqual(EchoDeepLink.hours(from: EchoDeepLink.start(hours: 1)), 1)
    }

    func testLostReceiptRetriesIdenticalAudioAndOnlyThenAcknowledges() async throws {
        let f = try QuestionFixture(); defer { f.close() }
        let q = WatchQuestion(owner: "alice", timeZone: "Asia/Shanghai")
        try f.receive(q, bytes: "recorded AAC"); QuestionProtocol.failNext(f.host)
        var acks: [String] = [], updates = 0, registrations = 0
        do {
            try await WatchQuestionDelivery(store: f.store).drain(owner: "alice", client: f.client, isCurrent: { true },
                registerDevice: { registrations += 1; return "phone-device" }, acknowledge: { acks.append($0.id) }, didSend: { updates += 1 })
            XCTFail("Expected a lost receipt")
        } catch { }
        XCTAssertTrue(acks.isEmpty)
        XCTAssertTrue(FileManager.default.fileExists(atPath: f.store.audio(q.id).path))
        let reopened = WatchQuestionDelivery(store: try WatchQuestionStore(directory: f.root))
        try await reopened.drain(owner: "alice", client: f.client, isCurrent: { true },
            registerDevice: { XCTFail("Use the saved binding"); return "changed" }, acknowledge: { acks.append($0.id) }, didSend: { updates += 1 })
        XCTAssertEqual(acks, [q.id]); XCTAssertEqual(updates, 1); XCTAssertEqual(registrations, 1)
        let bodies = QuestionProtocol.bodies(f.host)
        XCTAssertEqual(bodies.count, 2)
        XCTAssertEqual(try JSONSerialization.jsonObject(with: bodies[0]) as? NSDictionary, try JSONSerialization.jsonObject(with: bodies[1]) as? NSDictionary)
        let body = try XCTUnwrap(JSONSerialization.jsonObject(with: bodies[0]) as? [String: Any])
        XCTAssertEqual(body["clientMessageId"] as? String, q.id)
        XCTAssertEqual(body["audio"] as? String, Data("recorded AAC".utf8).base64EncodedString())
        XCTAssertEqual(body["mimeType"] as? String, "audio/mp4")
        XCTAssertEqual(body["steer"] as? Bool, true)
        XCTAssertEqual(body["deviceId"] as? String, "phone-device")
        XCTAssertEqual((body["clientContext"] as? [String: String])?["timeZone"], "Asia/Shanghai")
        try await reopened.drain(owner: "alice", client: f.client, isCurrent: { true }, acknowledge: { _ in XCTFail("Already accepted") }, didSend: {})
        XCTAssertEqual(QuestionProtocol.bodies(f.host).count, 2)
    }

    func testReplacementDuringDeviceRegistrationSendsOnlyTheLatestClip() async throws {
        let f = try QuestionFixture(); defer { f.close() }
        let first = WatchQuestion(owner: "alice", createdAt: Date(timeIntervalSince1970: 100))
        let latest = WatchQuestion(owner: "alice", createdAt: Date(timeIntervalSince1970: 101))
        try f.receive(first)
        var acks: [String] = [], registrations = 0
        try await WatchQuestionDelivery(store: f.store).drain(owner: "alice", client: f.client, isCurrent: { true }, registerDevice: {
            registrations += 1
            if registrations == 1 { try f.receive(latest) }
            return "phone"
        }, acknowledge: { acks.append($0.id) }, didSend: {})
        XCTAssertEqual(acks, [latest.id]); XCTAssertEqual(QuestionProtocol.bodies(f.host).count, 1)
    }

    func testReplacementDuringHTTPContinuesAfterOldReceiptOrConnectionFailure() async throws {
        for fail in [false, true] {
            let f = try QuestionFixture(); defer { f.close() }
            let first = WatchQuestion(owner: "alice", createdAt: Date(timeIntervalSince1970: 100))
            let latest = WatchQuestion(owner: "alice", createdAt: Date(timeIntervalSince1970: 101))
            try f.receive(first)
            let store = f.store, file = try f.clip("new audio")
            QuestionProtocol.afterRequest(f.host) { _ = try? store.receive(latest, file: file) }
            if fail { QuestionProtocol.failNext(f.host) }
            var acks: [String] = []
            try await WatchQuestionDelivery(store: store).drain(owner: "alice", client: f.client, isCurrent: { true },
                acknowledge: { acks.append($0.id) }, didSend: {})
            XCTAssertEqual(acks.last, latest.id)
            XCTAssertEqual(QuestionProtocol.bodies(f.host).count, 2)
            XCTAssertEqual(try store.records(owner: "alice").first?.id, latest.id)
            XCTAssertNotNil(try store.records(owner: "alice").first?.acceptedAt)
        }
    }

    func testAccountChangeDuringReceiptCannotRefreshOrSendAnotherAccount() async throws {
        let f = try QuestionFixture(); defer { f.close() }
        let q = WatchQuestion(owner: "alice")
        try f.receive(q); try f.receive(WatchQuestion(owner: "bob"))
        var checks = 0, acks: [String] = []
        try await WatchQuestionDelivery(store: f.store).drain(owner: "alice", client: f.client,
            isCurrent: { checks += 1; return checks == 1 }, acknowledge: { acks.append($0.id) }, didSend: { XCTFail("Account switched") })
        XCTAssertEqual(acks, [q.id]); XCTAssertEqual(QuestionProtocol.bodies(f.host).count, 1)
        XCTAssertNil(try f.store.records(owner: "bob").first?.acceptedAt)
    }

    func testLiveAudioResumesAfterLostChunkReplyAndOnlyServerReceiptClearsWatch() async throws {
        let watch = try QuestionFixture(), phone = try QuestionFixture()
        defer { watch.close(); phone.close() }
        let question = WatchQuestion(owner: "alice")
        try watch.receive(question, bytes: String(repeating: "recorded audio ", count: 9000))
        let record = try XCTUnwrap(watch.store.allRecords().first)
        let audio = try XCTUnwrap(watch.store.audioData(id: question.id, owner: "alice"))
        var calls = 0
        do {
            try await WatchQuestionLiveTransfer.send(record, audio: audio, isCurrent: { true }, exchange: { chunk in
                calls += 1
                XCTAssertLessThanOrEqual(chunk.audio.count, 32 * 1024)
                XCTAssertNotNil(try phone.store.receive(chunk))
                if calls == 2 { throw URLError(.networkConnectionLost) }
                return try XCTUnwrap(phone.store.status(id: question.id, owner: "alice"))
            }, progress: { XCTAssertNotEqual($0.phase, .sent) })
            XCTFail("The second chunk's reply was lost")
        } catch { }
        XCTAssertFalse(try XCTUnwrap(phone.store.allRecords().first).isPending, "A partial clip must not reach HTTP")
        var requests: [Int] = []
        let reopened = try WatchQuestionStore(directory: phone.root)
        try await WatchQuestionLiveTransfer.send(record, audio: audio, isCurrent: { true }, exchange: { chunk in
            requests.append(chunk.offset)
            XCTAssertEqual(WatchQuestionChunk(metadata: chunk.metadata)?.audio, chunk.audio)
            try reopened.receive(chunk)
            return try XCTUnwrap(reopened.status(id: question.id, owner: "alice"))
        }, progress: { XCTAssertNotEqual($0.phase, .sent) })
        XCTAssertEqual(requests.prefix(2), [0, 64 * 1024], "Resume from the durable prefix without duplicating audio")
        XCTAssertEqual(try reopened.audioData(id: question.id, owner: "alice"), audio)
        XCTAssertTrue(try XCTUnwrap(watch.store.allRecords().first).isPending)
        try await WatchQuestionDelivery(store: reopened).drain(owner: "alice", client: phone.client, isCurrent: { true },
            acknowledge: { _ in }, didSend: {})
        // The server accepted it, but the Watch missed the status notification.
        try await WatchQuestionLiveTransfer.send(record, audio: audio, isCurrent: { true }, exchange: { chunk in
            try reopened.receive(chunk)
            return try XCTUnwrap(reopened.status(id: question.id, owner: "alice"))
        }, progress: { status in
            XCTAssertEqual(status.phase, .sent)
            XCTAssertEqual(WatchQuestionStatus(metadata: status.metadata), status)
            _ = try? watch.store.accept(id: status.id, owner: status.owner)
        })
        XCTAssertEqual(QuestionProtocol.bodies(phone.host).count, 1)
        XCTAssertFalse(FileManager.default.fileExists(atPath: watch.store.audio(question.id).path))
    }

    func testChunksRejectChangedPayloadsGapsAndSupersededRecordings() throws {
        let f = try QuestionFixture(); defer { f.close() }
        let q = WatchQuestion(owner: "alice", createdAt: Date(timeIntervalSince1970: 100))
        let data = Data(repeating: 42, count: 40_000)
        let digest = SHA256.hash(data: data).map { String(format: "%02x", $0) }.joined()
        func chunk(_ offset: Int, _ bytes: Data, digest value: String? = nil, owner: String = "alice") -> WatchQuestionChunk {
            WatchQuestionChunk(question: WatchQuestion(owner: owner, id: q.id, createdAt: q.createdAt), offset: offset,
                total: data.count, digest: value ?? digest, audio: bytes)
        }
        XCTAssertThrowsError(try f.store.receive(chunk(32_768, data.suffix(7_232))))
        let first = chunk(0, data.prefix(32_768))
        XCTAssertNotNil(try f.store.receive(first))
        XCTAssertThrowsError(try f.store.receive(chunk(0, Data(repeating: 43, count: 32_768))))
        XCTAssertThrowsError(try f.store.receive(chunk(0, data.prefix(32_768), owner: "bob")))
        XCTAssertThrowsError(try f.store.receive(chunk(32_768, Data(repeating: 43, count: 7_232))))
        XCTAssertThrowsError(try f.store.receive(chunk(32_768, data.suffix(7_232), digest: String(repeating: "0", count: 64))))
        XCTAssertFalse(try XCTUnwrap(f.store.allRecords().first).isPending)
        let latest = WatchQuestion(owner: "alice", createdAt: Date(timeIntervalSince1970: 101))
        try f.store.announce(latest)
        XCTAssertNil(try f.store.receive(first))
        XCTAssertFalse(FileManager.default.fileExists(atPath: f.store.audio(q.id).path))
        XCTAssertNil(WatchQuestionChunk(metadata: ["watchVoiceChunk": Data()]))
    }

    func testRegistrationFailureRemainsRetryableAndSilenceStopsAutomaticRetries() async throws {
        let f = try QuestionFixture(); defer { f.close() }
        let q = WatchQuestion(owner: "alice")
        try f.receive(q)
        let delivery = WatchQuestionDelivery(store: f.store)
        do {
            try await delivery.drain(owner: "alice", client: f.client, isCurrent: { true },
                registerDevice: { throw URLError(.notConnectedToInternet) }, acknowledge: { _ in XCTFail() }, didSend: {})
            XCTFail()
        } catch { }
        XCTAssertEqual(try f.store.status(id: q.id, owner: "alice")?.phase, .waiting)
        XCTAssertTrue(try XCTUnwrap(f.store.allRecords().first).needsDelivery)
        QuestionProtocol.rejectNext(f.host)
        do {
            try await delivery.drain(owner: "alice", client: f.client, isCurrent: { true }, acknowledge: { _ in XCTFail() }, didSend: {})
            XCTFail()
        } catch { }
        XCTAssertEqual(try f.store.status(id: q.id, owner: "alice")?.phase, .noSpeech)
        XCTAssertTrue(try XCTUnwrap(f.store.allRecords().first).isPending)
        XCTAssertFalse(try XCTUnwrap(f.store.allRecords().first).needsDelivery)
        try await delivery.drain(owner: "alice", client: f.client, isCurrent: { true }, acknowledge: { _ in XCTFail() }, didSend: {})
        XCTAssertEqual(QuestionProtocol.bodies(f.host).count, 1)
        let replacement = WatchQuestion(owner: "alice", createdAt: q.createdAt.addingTimeInterval(1))
        try f.receive(replacement)
        try await delivery.drain(owner: "alice", client: f.client, isCurrent: { true }, acknowledge: { XCTAssertEqual($0.id, replacement.id) }, didSend: {})
        XCTAssertNotNil(try f.store.allRecords().first?.acceptedAt)
    }

    func testDirectSendNeedsTheAccountCredentialAndAPhoneThatDoesNotHoldTheClip() throws {
        let f = try QuestionFixture(); defer { f.close() }
        let q = WatchQuestion(owner: "alice")
        try f.receive(q)
        let record = try XCTUnwrap(f.store.allRecords().first)
        func allowed(_ owner: String?, reachable: Bool = false, _ phase: WatchQuestionStatus.Phase? = nil, id: String? = nil) -> Bool {
            WatchQuestionSender.canSend(record, credentialOwner: owner, phoneReachable: reachable,
                phoneStatus: phase.map { WatchQuestionStatus(id: id ?? q.id, owner: "alice", phase: $0) })
        }
        XCTAssertTrue(allowed("alice"))
        XCTAssertTrue(allowed("alice", .receiving))
        XCTAssertTrue(allowed("alice", .sending, id: UUID().uuidString.lowercased()))
        XCTAssertFalse(allowed("alice", reachable: true))
        XCTAssertFalse(allowed("alice", .sending))
        XCTAssertFalse(allowed("alice", .waiting))
        XCTAssertFalse(allowed("bob"))
        XCTAssertFalse(allowed(nil))
    }

    func testDirectSendKeepsThePhonePayloadWithoutADeviceAndTreatsAConflictAsSent() async throws {
        let f = try QuestionFixture(); defer { f.close() }
        let q = WatchQuestion(owner: "alice", timeZone: "Asia/Shanghai")
        try await WatchQuestionSender.send(q, audio: Data("clip".utf8), client: f.client)
        let body = try XCTUnwrap(JSONSerialization.jsonObject(with: XCTUnwrap(QuestionProtocol.bodies(f.host).first)) as? [String: Any])
        XCTAssertEqual(body["clientMessageId"] as? String, q.id)
        XCTAssertEqual(body["steer"] as? Bool, true)
        XCTAssertNil(body["deviceId"])
        XCTAssertEqual((body["clientContext"] as? [String: String])?["timeZone"], "Asia/Shanghai")

        QuestionProtocol.rejectNext(f.host, status: 409, code: "idempotency_conflict")
        try await WatchQuestionSender.send(q, audio: Data("clip".utf8), client: f.client)

        let failures: [(Int, String, WatchQuestionFailure)] = [(422, "empty_transcript", .noSpeech), (401, "unauthorized", .signIn), (403, "ai_consent_required", .rejected)]
        for (status, code, expected) in failures {
            QuestionProtocol.rejectNext(f.host, status: status, code: code)
            do { try await WatchQuestionSender.send(q, audio: Data("clip".utf8), client: f.client); XCTFail(code) }
            catch { XCTAssertEqual(WatchQuestionSender.failure(error), expected, code) }
        }
        QuestionProtocol.failNext(f.host)
        do { try await WatchQuestionSender.send(q, audio: Data("clip".utf8), client: f.client); XCTFail() }
        catch { XCTAssertEqual(WatchQuestionSender.failure(error), .connection) }
    }

    func testDirectChoiceSurvivesRelaunchAndDiscardRemovesTheAudio() throws {
        let f = try QuestionFixture(); defer { f.close() }
        let q = WatchQuestion(owner: "alice")
        try f.store.begin(q)
        try f.receive(q)
        try f.store.sendDirectly(id: q.id)
        let reopened = try WatchQuestionStore(directory: f.root)
        XCTAssertEqual(try reopened.allRecords().first?.direct, true)
        try reopened.discard(id: q.id)
        XCTAssertTrue(try reopened.allRecords().isEmpty)
        XCTAssertFalse(FileManager.default.fileExists(atPath: reopened.audio(q.id).path))
    }
}

@MainActor private final class QuestionFixture {
    let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
    let host = "watch-question-\(UUID().uuidString.lowercased()).test"
    let store: WatchQuestionStore
    let session: URLSession
    let client: InstantClient
    init() throws {
        store = try WatchQuestionStore(directory: root)
        let config = URLSessionConfiguration.ephemeral; config.protocolClasses = [QuestionProtocol.self]
        session = URLSession(configuration: config)
        client = InstantClient(baseURL: URL(string: "http://\(host)")!, bearerToken: "alice", session: session)
        QuestionProtocol.prepare(host)
    }
    func clip(_ bytes: String = "audio") throws -> URL {
        let file = root.appendingPathComponent("test-audio.bin")
        try Data(bytes.utf8).write(to: file); return file
    }
    func receive(_ question: WatchQuestion, bytes: String = "audio") throws {
        try store.receive(question, file: clip(bytes))
    }
    func close() { session.invalidateAndCancel(); QuestionProtocol.remove(host); try? FileManager.default.removeItem(at: root) }
}

private final class QuestionProtocol: URLProtocol, @unchecked Sendable {
    private struct State { var fail = false; var reject: (status: Int, code: String)?; var bodies: [Data] = []; var afterRequest: (@Sendable () -> Void)? }
    private final class Storage: @unchecked Sendable { let lock = NSLock(); var hosts: [String: State] = [:] }
    private static let storage = Storage()
    static func prepare(_ host: String) { storage.lock.withLock { storage.hosts[host] = State() } }
    static func remove(_ host: String) { _ = storage.lock.withLock { storage.hosts.removeValue(forKey: host) } }
    static func failNext(_ host: String) { storage.lock.withLock { storage.hosts[host]?.fail = true } }
    static func rejectNext(_ host: String, status: Int = 422, code: String = "empty_transcript") { storage.lock.withLock { storage.hosts[host]?.reject = (status, code) } }
    static func afterRequest(_ host: String, _ action: @escaping @Sendable () -> Void) { storage.lock.withLock { storage.hosts[host]?.afterRequest = action } }
    static func bodies(_ host: String) -> [Data] { storage.lock.withLock { storage.hosts[host]?.bodies ?? [] } }
    override class func canInit(with request: URLRequest) -> Bool { request.url?.host?.hasPrefix("watch-question-") == true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func stopLoading() { }
    override func startLoading() {
        guard request.httpMethod == "POST", request.url?.path == "/api/v1/conversation/voice-messages" else {
            client?.urlProtocol(self, didFailWithError: URLError(.unsupportedURL)); return
        }
        var body = request.httpBody ?? Data()
        if let stream = request.httpBodyStream {
            stream.open(); defer { stream.close() }
            var bytes = [UInt8](repeating: 0, count: 4096)
            while stream.hasBytesAvailable { let count = stream.read(&bytes, maxLength: bytes.count); if count <= 0 { break }; body.append(bytes, count: count) }
        }
        let fail = Self.storage.lock.withLock {
            let host = request.url!.host!, fail = Self.storage.hosts[host]?.fail == true
            Self.storage.hosts[host]?.bodies.append(body); Self.storage.hosts[host]?.fail = false
            return fail
        }
        let action = Self.storage.lock.withLock {
            let host = request.url!.host!, action = Self.storage.hosts[host]?.afterRequest
            Self.storage.hosts[host]?.afterRequest = nil
            return action
        }
        action?()
        if fail { client?.urlProtocol(self, didFailWithError: URLError(.networkConnectionLost)); return }
        let reject = Self.storage.lock.withLock {
            let host = request.url!.host!, reject = Self.storage.hosts[host]?.reject
            Self.storage.hosts[host]?.reject = nil; return reject
        }
        if let reject {
            client?.urlProtocol(self, didReceive: HTTPURLResponse(url: request.url!, statusCode: reject.status, httpVersion: nil, headerFields: ["Content-Type": "application/json"])!, cacheStoragePolicy: .notAllowed)
            client?.urlProtocol(self, didLoad: Data(#"{"error":{"code":"\#(reject.code)","message":"Refused","retryable":false}}"#.utf8))
            client?.urlProtocolDidFinishLoading(self); return
        }
        client?.urlProtocol(self, didReceive: HTTPURLResponse(url: request.url!, statusCode: 200, httpVersion: nil, headerFields: ["Content-Type": "application/json"])!, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: Data(#"{"messageId":"message","submissionId":"submission","text":"Voice question"}"#.utf8))
        client?.urlProtocolDidFinishLoading(self)
    }
}
