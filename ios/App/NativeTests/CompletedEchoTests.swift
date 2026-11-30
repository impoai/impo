import Foundation
import InstantClient
import XCTest
@testable import Instant

@MainActor final class CompletedEchoTests: XCTestCase {
    func testLateStartReceiptPreservesStopAndSealedManifest() async throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let config = URLSessionConfiguration.ephemeral; config.protocolClasses = [CompletedEchoProtocol.self]
        let http = URLSession(configuration: config); addTeardownBlock { http.invalidateAndCancel() }
        let client = InstantClient(baseURL: URL(string: "https://completed-echo.invalid")!, bearerToken: "test", session: http)
        CompletedEchoProtocol.requests.reset(); CompletedEchoProtocol.requests.allow(); CompletedEchoProtocol.requests.holdStart()
        var capture: FinishingCapture?
        let model = ListeningModel(storageRoot: root, captureFactory: { store, _ in let next = FinishingCapture(store: store); capture = next; return next },
            requestPermission: { true }, isAppActive: { true }, observeAudio: false, observeNetwork: false)
        model.configure(scope: "late-start", client: client); model.start(length: 3600)
        addTeardownBlock { await model.drain() }
        try await eventually { model.isRecording && CompletedEchoProtocol.requests.hasHeldStart }
        model.stop(); try await eventually { capture?.waiting == true }
        let store = EchoSessionStore(store: try ListeningStore(scope: "late-start", root: root))
        var stopped = try XCTUnwrap(store.sessions().first)
        XCTAssertNotNil(stopped.endedAt)
        stopped.liveBatchIds = [UUID().uuidString.lowercased()]; try store.save(stopped)
        CompletedEchoProtocol.requests.releaseStart()
        try await eventually { (try? store.sessions().first?.registered) == true }
        let acknowledged = try XCTUnwrap(store.sessions().first)
        XCTAssertEqual(acknowledged.endedAt, stopped.endedAt)
        XCTAssertEqual(acknowledged.liveBatchIds, stopped.liveBatchIds)
        CompletedEchoProtocol.requests.reset()
        capture?.finish(); try await eventually { !model.isFinishing }
        // Stop queued sync work before the fixture invalidates its HTTP session.
        model.configure(scope: nil, client: nil)
    }

    /// Finished audio uploads while recording; the manifest written on stop declares those parts with the rest,
    /// an unacknowledged upload is never removed, and the end closes the original manifest.
    func testPhoneUploadsWhileRecordingAndClosesTheManifestAfterCaptureFinalization() async throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let config = URLSessionConfiguration.ephemeral; config.protocolClasses = [CompletedEchoProtocol.self]
        let http = URLSession(configuration: config); addTeardownBlock { http.invalidateAndCancel() }
        let client = InstantClient(baseURL: URL(string: "https://completed-echo.invalid")!, bearerToken: "test", session: http)
        CompletedEchoProtocol.requests.reset()
        var capture: FinishingCapture?
        let model = ListeningModel(storageRoot: root, captureFactory: { store, _ in let next = FinishingCapture(store: store); capture = next; return next },
            requestPermission: { true }, isAppActive: { true }, observeAudio: false, observeNetwork: false)
        model.configure(scope: "complete-test", client: client)
        addTeardownBlock { await model.drain() }
        model.start(length: 3600)
        try await eventually { model.isRecording }
        try await eventually { CompletedEchoProtocol.requests.paths.contains("/api/v1/listening/sessions") }
        XCTAssertEqual(CompletedEchoProtocol.requests.count, 1, "The session is announced at start, nothing else")
        let offlineStore = try ListeningStore(scope: "complete-test", root: root)
        for _ in 0..<3 { await model.sync(force: false, live: true) }
        XCTAssertTrue(try ListeningBatchStore(store: offlineStore).batches().isEmpty, "Offline heartbeats must not scan and seal live audio")
        XCTAssertEqual(try offlineStore.recordings().count, 1, "The original audio stays recoverable while offline")
        model.networkChanged(.wifi)
        await model.sync(); await model.sync(force: false)
        XCTAssertEqual(CompletedEchoProtocol.requests.count, 1, "A completed-session sync does nothing while recording")
        let store = try ListeningStore(scope: "complete-test", root: root)
        XCTAssertEqual(try store.recordings().count, 1)
        // Offline: the finished audio is sealed and declared, but stays on the iPhone.
        await model.sync(force: true, live: true)
        let announced = try XCTUnwrap(EchoSessionStore(store: store).sessions().first)
        XCTAssertEqual(announced.liveBatchIds?.count, 1); XCTAssertNil(announced.batchIds)
        XCTAssertEqual(try store.recordings().count, 1, "An unacknowledged upload is never removed")
        let bytes = try Data(contentsOf: ListeningBatchStore(store: store).payloadURL(announced.liveBatchIds![0]))
        // Online: the same part uploads while recording and its audio leaves the iPhone.
        CompletedEchoProtocol.requests.reset(); CompletedEchoProtocol.requests.allow()
        await model.sync(force: true, live: true)
        XCTAssertTrue(try store.recordings().isEmpty); XCTAssertTrue(try ListeningBatchStore(store: store).batches().isEmpty)
        XCTAssertEqual(CompletedEchoProtocol.requests.paths.filter { $0.hasSuffix("/listening/batches") }.count, 1)
        CompletedEchoProtocol.requests.reset(); CompletedEchoProtocol.requests.allow()
        model.stop()
        try await eventually { capture?.waiting == true }
        await model.sync()
        XCTAssertEqual(CompletedEchoProtocol.requests.count, 0, "Stop must drain the writer before registration")
        capture?.finish()
        try await eventually { (try? EchoSessionStore(store: store).sessions().first?.synced) == true }
        let completed = try XCTUnwrap(EchoSessionStore(store: store).sessions().first)
        XCTAssertEqual(completed.batchIds, announced.liveBatchIds, "The manifest declares the parts uploaded while recording")
        XCTAssertEqual(CompletedEchoProtocol.requests.paths.filter { $0.hasSuffix("/listening/batches") }.count, 0, "Nothing uploads twice")
        XCTAssertTrue(CompletedEchoProtocol.requests.paths.contains { $0.hasSuffix("/end") })
        XCTAssertTrue(model.localSessions.isEmpty)
        _ = bytes
        // A reopened app finds nothing left to do.
        CompletedEchoProtocol.requests.reset(); CompletedEchoProtocol.requests.allow()
        let reopened = ListeningModel(storageRoot: root, observeAudio: false, observeNetwork: false)
        reopened.configure(scope: "complete-test", client: client)
        addTeardownBlock { await reopened.drain() }
        await reopened.sync()
        XCTAssertEqual(CompletedEchoProtocol.requests.paths.filter { $0.hasSuffix("/listening/batches") || $0.hasSuffix("/end") }.count, 0)
        reopened.configure(scope: nil, client: nil)
        model.configure(scope: nil, client: nil)
    }
    func testConflictingSessionDoesNotBlockAnotherReadySession() async throws {
        try await checkIndependentSessions(failurePath: "/listening/sessions", status: 409, code: "session_conflict")
    }

    func testFailedBatchDoesNotBlockAnotherReadySession() async throws {
        try await checkIndependentSessions(failurePath: "/listening/batches", status: 409, code: "batch_conflict")
    }

    func testUnrelatedGoneResponseKeepsAudioAndContinuesOtherSessions() async throws {
        try await checkIndependentSessions(failurePath: "/listening/batches", status: 410, code: "expired")
    }

    func testExactDeletedBatchResponseMayRemoveOwnedAudio() async throws {
        try await checkIndependentSessions(failurePath: "/listening/batches", status: 410, code: "batch_deleted", retained: false)
    }

    func testMissingAcknowledgedSessionNeverUsesACreatingStart() async throws {
        try await checkIndependentSessions(failurePath: "/listening/sessions", status: 404, code: "session_unknown", registered: true)
    }

    func testDiscardedAcknowledgedSessionKeepsAudioAndNeverUsesACreatingStart() async throws {
        try await checkIndependentSessions(failurePath: "/listening/sessions", status: 410, code: "session_deleted", registered: true)
    }

    func testOldServerRejectingExistingOnlyKeepsAudioAndDoesNotDowngradeTheRequest() async throws {
        try await checkIndependentSessions(failurePath: "/listening/sessions", status: 400, code: "invalid_request", registered: true)
    }

    func testHeldAcceptedReceiptAfterSameOwnerReloginKeepsAudioBeforeReconfiguration() async throws {
        try await checkHeldLoginReceipt(deleted: false, replaceLogin: true)
    }

    func testHeldDeletedBatchAfterSameOwnerReloginKeepsAudioBeforeReconfiguration() async throws {
        try await checkHeldLoginReceipt(deleted: true, replaceLogin: true)
    }

    func testSameLoginClientRefreshDoesNotInvalidateHeldReceipt() async throws {
        try await checkHeldLoginReceipt(deleted: false, replaceLogin: false)
    }

    func testWatchAuthenticationRestoredPreservesLiveLoginBindingBeforeReconfiguration() async throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let suite = "CompletedEchoTests.\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let config = URLSessionConfiguration.ephemeral; config.protocolClasses = [CompletedEchoProtocol.self]
        let http = URLSession(configuration: config); addTeardownBlock { http.invalidateAndCancel() }
        let app = AppModel(defaults: defaults, session: http)
        app.backendURL = "http://completed-echo.local:3001"
        app.useLiveBackend = true
        let scope = try XCTUnwrap(app.listeningScope)
        let store = try ListeningStore(scope: scope, root: root)
        let sessions = EchoSessionStore(store: store), queue = ListeningBatchStore(store: store)
        let at = Date().addingTimeInterval(-7200), id = UUID().uuidString.lowercased()
        var saved = LocalEchoSession(id: id, startedAt: at, plannedEndAt: at.addingTimeInterval(3600), timeZone: "UTC", endedAt: at.addingTimeInterval(60))
        saved.registered = true; try sessions.save(saved)
        let audioID = UUID().uuidString.lowercased(), audio = Data([2, 7, 1])
        try store.save(PendingRecording(id: audioID, startedAt: at, endedAt: at.addingTimeInterval(30), hasSpeech: true, ready: true, listeningSessionId: id))
        try audio.write(to: store.audioURL(audioID))
        let model = ListeningModel(storageRoot: root, observeAudio: false, observeNetwork: false)
        let authorizationID = app.listeningAuthorizationID
        model.configure(scope: app.listeningScope, client: app.listeningClient(), authorizationID: authorizationID,
            isCurrent: { authorizationID != nil && app.listeningAuthorizationID == authorizationID })
        let watch = WatchBridge(store: try WatchQuestionStore(directory: root.appendingPathComponent("watch-questions")))
        watch.attach(model, model: app)
        watch.authenticationRestored()
        addTeardownBlock { await model.drain() }
        CompletedEchoProtocol.requests.reset(); CompletedEchoProtocol.requests.allow(); CompletedEchoProtocol.requests.holdBatch(deleted: false)
        let sync = Task { await model.sync(force: true) }
        try await eventually { CompletedEchoProtocol.requests.hasHeldBatch }
        let batchID = try XCTUnwrap(queue.batches().first?.batchId)
        app.useLiveBackend = false
        CompletedEchoProtocol.requests.releaseBatch()
        await sync.value
        XCTAssertEqual(try Data(contentsOf: store.audioURL(audioID)), audio)
        XCTAssertEqual(try queue.batches().first?.batchId, batchID)
        XCTAssertFalse(try XCTUnwrap(sessions.sessions().first).synced)
        XCTAssertFalse(CompletedEchoProtocol.requests.paths.contains { $0.hasSuffix("/end") })
        app.useLiveBackend = true
        watch.authenticationRestored()
        CompletedEchoProtocol.requests.reset(); CompletedEchoProtocol.requests.allow()
        await model.sync(force: true)
        XCTAssertTrue(try store.recordings().isEmpty)
        XCTAssertTrue(try XCTUnwrap(sessions.sessions().first).synced)
        model.configure(scope: nil, client: nil)
    }

    private func checkHeldLoginReceipt(deleted: Bool, replaceLogin: Bool) async throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let scope = "same-owner-login", store = try ListeningStore(scope: scope, root: root)
        let sessions = EchoSessionStore(store: store), queue = ListeningBatchStore(store: store)
        let at = Date().addingTimeInterval(-7200), id = UUID().uuidString.lowercased()
        var saved = LocalEchoSession(id: id, startedAt: at, plannedEndAt: at.addingTimeInterval(3600), timeZone: "UTC", endedAt: at.addingTimeInterval(60))
        saved.registered = true; try sessions.save(saved)
        let audioID = UUID().uuidString.lowercased(), audio = Data([3, 1, 4])
        try store.save(PendingRecording(id: audioID, startedAt: at, endedAt: at.addingTimeInterval(30), hasSpeech: true, ready: true, listeningSessionId: id))
        try audio.write(to: store.audioURL(audioID))
        let config = URLSessionConfiguration.ephemeral; config.protocolClasses = [CompletedEchoProtocol.self]
        let http = URLSession(configuration: config); addTeardownBlock { http.invalidateAndCancel() }
        let client = InstantClient(baseURL: URL(string: "https://completed-echo.invalid")!, bearerToken: "synthetic", session: http)
        let model = ListeningModel(storageRoot: root, observeAudio: false, observeNetwork: false)
        var login = "login-one"
        model.configure(scope: scope, client: client, authorizationID: login, isCurrent: { login == "login-one" })
        addTeardownBlock { await model.drain() }
        CompletedEchoProtocol.requests.reset(); CompletedEchoProtocol.requests.allow(); CompletedEchoProtocol.requests.holdBatch(deleted: deleted)
        let sync = Task { await model.sync(force: true) }
        try await eventually { CompletedEchoProtocol.requests.hasHeldBatch }
        let batchID = try XCTUnwrap(queue.batches().first?.batchId)
        if replaceLogin {
            // No configure callback runs before the old response. Cleanup must read the live login.
            login = "login-two"
        } else {
            model.configure(scope: scope, client: client, authorizationID: login, isCurrent: { login == "login-one" })
        }
        CompletedEchoProtocol.requests.releaseBatch()
        await sync.value
        if replaceLogin {
            XCTAssertEqual(try Data(contentsOf: store.audioURL(audioID)), audio)
            XCTAssertEqual(try queue.batches().first?.batchId, batchID)
            XCTAssertFalse(try XCTUnwrap(sessions.sessions().first).synced)
            XCTAssertFalse(CompletedEchoProtocol.requests.paths.contains { $0.hasSuffix("/end") })
            // The new login reuses the owner's original queue and immutable identity.
            model.configure(scope: scope, client: client, authorizationID: login, isCurrent: { login == "login-two" })
            CompletedEchoProtocol.requests.reset(); CompletedEchoProtocol.requests.allow()
            await model.sync(force: true)
        }
        XCTAssertTrue(try store.recordings().isEmpty)
        XCTAssertTrue(try XCTUnwrap(sessions.sessions().first).synced)
        model.configure(scope: nil, client: nil)
    }

    private func checkIndependentSessions(failurePath: String, status: Int, code: String, retained: Bool = true, registered: Bool = false) async throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let scope = "isolated-sessions"
        let store = try ListeningStore(scope: scope, root: root), sessionStore = EchoSessionStore(store: try ListeningStore(scope: scope, root: root))
        let start = Date().addingTimeInterval(-7200)
        let ids = [UUID().uuidString.lowercased(), UUID().uuidString.lowercased()]
        var audioIDs: [String] = []
        for (index, id) in ids.enumerated() {
            let at = start.addingTimeInterval(Double(index) * 3600)
            var session = LocalEchoSession(id: id, startedAt: at, plannedEndAt: at.addingTimeInterval(3600), timeZone: "UTC", endedAt: at.addingTimeInterval(60))
            session.registered = registered; try sessionStore.save(session)
            let audioID = UUID().uuidString.lowercased(); audioIDs.append(audioID)
            try store.save(PendingRecording(id: audioID, startedAt: at, endedAt: at.addingTimeInterval(30), hasSpeech: true, ready: true, listeningSessionId: id))
            try Data([1, 2, 3]).write(to: store.audioURL(audioID))
        }
        IndependentEchoProtocol.configure(session: ids[0], path: failurePath, status: status, code: code)
        let configuration = URLSessionConfiguration.ephemeral; configuration.protocolClasses = [IndependentEchoProtocol.self]
        let http = URLSession(configuration: configuration); addTeardownBlock { http.invalidateAndCancel() }
        let client = InstantClient(baseURL: URL(string: "https://independent-echo.invalid")!, bearerToken: "synthetic", session: http)
        let model = ListeningModel(storageRoot: root, observeAudio: false, observeNetwork: false)
        model.configure(scope: scope, client: client)
        addTeardownBlock { await model.drain() }
        await model.sync(force: true)
        let sessions = try sessionStore.sessions()
        XCTAssertEqual(sessions.first { $0.id == ids[1] }?.synced, true, "The other session completes in the same pass")
        XCTAssertEqual(sessions.first { $0.id == ids[0] }?.synced, !retained)
        XCTAssertEqual(FileManager.default.fileExists(atPath: store.audioURL(audioIDs[0]).path), retained)
        XCTAssertFalse(FileManager.default.fileExists(atPath: store.audioURL(audioIDs[1]).path))
        if retained { XCTAssertNotNil(model.uploadError, "A successful session must not clear another session's failure") }
        if registered {
            let starts = IndependentEchoProtocol.requests.filter { $0.method == "POST" && $0.path.hasSuffix("/listening/sessions") }
            XCTAssertEqual(Set(starts.compactMap(\.sessionId)), Set(ids), "Both acknowledged sessions must attempt manifest adoption")
            XCTAssertTrue(starts.allSatisfy { $0.existingOnly }, "Every registration POST for an acknowledged session must be existingOnly")
        }
        model.configure(scope: nil, client: nil)
    }

    private func eventually(_ predicate: () -> Bool) async throws {
        for _ in 0..<300 { if predicate() { return }; try await Task.sleep(for: .milliseconds(10)) }
        XCTFail("Timed out waiting for completed-session lifecycle")
    }
}

private final class FinishingCapture: ListeningCaptureSession, @unchecked Sendable {
    let store: ListeningStore
    private let lock = NSLock()
    private var continuation: CheckedContinuation<String?, Never>?
    var waiting: Bool { lock.withLock { continuation != nil } }
    var isReceivingAudio: Bool { true }
    init(store: ListeningStore) { self.store = store }
    func start() async throws {
        let item = PendingRecording(id: UUID().uuidString.lowercased(), startedAt: Date().addingTimeInterval(-90), endedAt: Date().addingTimeInterval(-60), hasSpeech: true, ready: true, listeningSessionId: store.sessionId)
        try store.save(item); try Data([1, 2, 3]).write(to: store.audioURL(item.id))
    }
    func stop(deactivateSession: Bool) async -> String? {
        await withCheckedContinuation { next in lock.withLock { continuation = next } }
    }
    func finish() { let next = lock.withLock { let value = continuation; continuation = nil; return value }; next?.resume(returning: nil) }
}
private final class CompletedEchoProtocol: URLProtocol, @unchecked Sendable {
    final class Requests: @unchecked Sendable {
        private let lock = NSLock(); private var value = 0; private var accepting = false; private var seen: [String] = []
        private var holdingStart = false
        private var heldStart: CompletedEchoProtocol?
        private var holdingBatch = false
        private var heldBatch: CompletedEchoProtocol?
        private var deletedBatch = false
        var hasHeldBatch: Bool { lock.withLock { heldBatch != nil } }
        func holdBatch(deleted: Bool) { lock.withLock { holdingBatch = true; deletedBatch = deleted } }
        func holdBatchIfNeeded(_ request: CompletedEchoProtocol) -> Bool {
            lock.withLock {
                guard holdingBatch, request.request.url?.path == "/api/v1/listening/batches" else { return false }
                holdingBatch = false; heldBatch = request; return true
            }
        }
        func releaseBatch() {
            let (request, deleted) = lock.withLock { let value = (heldBatch, deletedBatch); heldBatch = nil; return value }
            request?.replyBatch(deleted: deleted)
        }
        var hasHeldStart: Bool { lock.withLock { heldStart != nil } }
        func holdStart() { lock.withLock { holdingStart = true } }
        func holdIfNeeded(_ request: CompletedEchoProtocol) -> Bool {
            lock.withLock {
                guard holdingStart, request.request.url?.path == "/api/v1/listening/sessions" else { return false }
                holdingStart = false; heldStart = request; return true
            }
        }
        func releaseStart() {
            let request = lock.withLock { let request = heldStart; heldStart = nil; return request }
            _ = request?.replyEchoLifecycleIfNeeded()
        }
        var count: Int { lock.withLock { value } }
        var paths: [String] { lock.withLock { seen } }
        func add(_ path: String) { lock.withLock { value += 1; seen.append(path) } }
        var accepts: Bool { lock.withLock { accepting } }
        func allow() { lock.withLock { accepting = true } }
        func reset() { lock.withLock { value = 0; accepting = false; seen = []; holdingStart = false; heldStart = nil; holdingBatch = false; heldBatch = nil; deletedBatch = false } }
    }
    static let requests = Requests()
    override class func canInit(with request: URLRequest) -> Bool { ["completed-echo.invalid", "completed-echo.local"].contains(request.url?.host) }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func startLoading() {
        Self.requests.add(request.url?.path ?? "")
        if Self.requests.holdIfNeeded(self) { return }
        guard Self.requests.accepts else { client?.urlProtocol(self, didFailWithError: URLError(.notConnectedToInternet)); return }
        if replyEchoLifecycleIfNeeded() { return }
        if Self.requests.holdBatchIfNeeded(self) { return }
        guard request.url?.path.hasSuffix("/listening/batches") == true else {
            client?.urlProtocol(self, didReceive: HTTPURLResponse(url: request.url!, statusCode: 404, httpVersion: nil, headerFields: nil)!, cacheStoragePolicy: .notAllowed)
            client?.urlProtocol(self, didLoad: Data(#"{"error":{"code":"not_found","message":"Synthetic route not found","retryable":false}}"#.utf8))
            client?.urlProtocolDidFinishLoading(self)
            return
        }
        replyBatch(deleted: false)
    }
    func replyBatch(deleted: Bool) {
        let body = listeningTestRequestBody(request)
        let response: [String: Any] = deleted ? ["error": ["code": "batch_deleted", "message": "Synthetic deletion", "retryable": false]]
            : ["batchId": body["batchId"]!, "streamId": body["streamId"]!, "sequence": body["sequence"]!, "status": "accepted"]
        client?.urlProtocol(self, didReceive: HTTPURLResponse(url: request.url!, statusCode: deleted ? 410 : 202, httpVersion: nil, headerFields: nil)!, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: try! JSONSerialization.data(withJSONObject: response)); client?.urlProtocolDidFinishLoading(self)
    }
    override func stopLoading() {}
}

/// Routes two independent saved sessions; no real transport, microphone or account is used.
private final class IndependentEchoProtocol: URLProtocol, @unchecked Sendable {
    private static let lock = NSLock()
    nonisolated(unsafe) private static var failure: (session: String, path: String, status: Int, code: String)?
    nonisolated(unsafe) private static var seen: [(method: String, path: String, sessionId: String?, existingOnly: Bool)] = []
    static var requests: [(method: String, path: String, sessionId: String?, existingOnly: Bool)] { lock.withLock { seen } }
    static func configure(session: String, path: String, status: Int, code: String) {
        lock.withLock { failure = (session, path, status, code); seen = [] }
    }
    override class func canInit(with request: URLRequest) -> Bool { request.url?.host == "independent-echo.invalid" }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func startLoading() {
        let body = listeningTestRequestBody(request)
        Self.lock.withLock { Self.seen.append((request.httpMethod ?? "GET", request.url?.path ?? "", body["sessionId"] as? String, body["existingOnly"] as? Bool == true)) }
        if let fail = Self.lock.withLock({ Self.failure }), request.url?.path.hasSuffix(fail.path) == true,
           body["sessionId"] as? String == fail.session {
            let response: [String: Any] = ["error": ["code": fail.code, "message": "Synthetic session failure", "retryable": false]]
            client?.urlProtocol(self, didReceive: HTTPURLResponse(url: request.url!, statusCode: fail.status, httpVersion: nil, headerFields: nil)!, cacheStoragePolicy: .notAllowed)
            client?.urlProtocol(self, didLoad: try! JSONSerialization.data(withJSONObject: response)); client?.urlProtocolDidFinishLoading(self)
            return
        }
        if replyEchoLifecycleIfNeeded() { return }
        let response: [String: Any] = ["batchId": body["batchId"]!, "streamId": body["streamId"]!, "sequence": body["sequence"]!, "status": "accepted"]
        client?.urlProtocol(self, didReceive: HTTPURLResponse(url: request.url!, statusCode: 202, httpVersion: nil, headerFields: nil)!, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: try! JSONSerialization.data(withJSONObject: response)); client?.urlProtocolDidFinishLoading(self)
    }
    override func stopLoading() {}
}
