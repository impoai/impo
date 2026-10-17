import Foundation
import InstantClient
import XCTest
@testable import Instant

@MainActor final class CompletedEchoTests: XCTestCase {
    func testLateStartReceiptPreservesStopAndSealedManifest() async throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let config = URLSessionConfiguration.ephemeral; config.protocolClasses = [CompletedEchoProtocol.self]
        let http = URLSession(configuration: config); defer { http.invalidateAndCancel() }
        let client = InstantClient(baseURL: URL(string: "https://completed-echo.invalid")!, bearerToken: "test", session: http)
        CompletedEchoProtocol.requests.reset(); CompletedEchoProtocol.requests.allow(); CompletedEchoProtocol.requests.holdStart()
        var capture: FinishingCapture?
        let model = ListeningModel(storageRoot: root, captureFactory: { store, _ in let next = FinishingCapture(store: store); capture = next; return next },
            requestPermission: { true }, isAppActive: { true }, observeAudio: false, observeNetwork: false)
        model.configure(scope: "late-start", client: client); model.start(length: 3600)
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
    }

    /// Finished audio uploads while recording; the manifest written on stop declares those parts with the rest,
    /// an unacknowledged upload is never removed, and the end closes the original manifest.
    func testPhoneUploadsWhileRecordingAndClosesTheManifestAfterCaptureFinalization() async throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let config = URLSessionConfiguration.ephemeral; config.protocolClasses = [CompletedEchoProtocol.self]
        let http = URLSession(configuration: config); defer { http.invalidateAndCancel() }
        let client = InstantClient(baseURL: URL(string: "https://completed-echo.invalid")!, bearerToken: "test", session: http)
        CompletedEchoProtocol.requests.reset()
        var capture: FinishingCapture?
        let model = ListeningModel(storageRoot: root, captureFactory: { store, _ in let next = FinishingCapture(store: store); capture = next; return next },
            requestPermission: { true }, isAppActive: { true }, observeAudio: false, observeNetwork: false)
        model.configure(scope: "complete-test", client: client)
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
        await reopened.sync()
        XCTAssertEqual(CompletedEchoProtocol.requests.paths.filter { $0.hasSuffix("/listening/batches") || $0.hasSuffix("/end") }.count, 0)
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
        func reset() { lock.withLock { value = 0; accepting = false; seen = []; holdingStart = false } }
    }
    static let requests = Requests()
    override class func canInit(with request: URLRequest) -> Bool { request.url?.host == "completed-echo.invalid" }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func startLoading() {
        Self.requests.add(request.url?.path ?? "")
        if Self.requests.holdIfNeeded(self) { return }
        guard Self.requests.accepts else { client?.urlProtocol(self, didFailWithError: URLError(.notConnectedToInternet)); return }
        if replyEchoLifecycleIfNeeded() { return }
        let body = listeningTestRequestBody(request)
        let response: [String: Any] = ["batchId": body["batchId"]!, "streamId": body["streamId"]!, "sequence": body["sequence"]!, "status": "accepted"]
        client?.urlProtocol(self, didReceive: HTTPURLResponse(url: request.url!, statusCode: 202, httpVersion: nil, headerFields: nil)!, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: try! JSONSerialization.data(withJSONObject: response)); client?.urlProtocolDidFinishLoading(self)
    }
    override func stopLoading() {}
}
