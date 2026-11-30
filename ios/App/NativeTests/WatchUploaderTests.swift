import Foundation
import XCTest
import InstantClient
@testable import Instant

/// Synthetic metadata/bytes and URLProtocol only; no keychain, WatchConnectivity or microphone.
@MainActor final class WatchUploaderTests: XCTestCase {
    func testNewPhoneOwnerWinsBeforeCredentialDeliveryAndKeepsOldRecordingsOwned() async throws {
        let f = try WatchUploadFixture(); defer { f.close() }
        let old = try f.recording()
        let nextOwner = "synthetic-owner-b"
        let waiting = WatchRewindAccount(hasPhoneContext: true, phoneOwner: nextOwner, credentialOwner: f.credential.owner)
        XCTAssertEqual(waiting.recordingOwner, nextOwner)
        XCTAssertTrue(waiting.needsCredential, "A previous offer for B must not suppress a new matching credential request")
        XCTAssertFalse(waiting.acceptsCredential(owner: f.credential.owner), "A delayed A delivery cannot replace the B context")
        XCTAssertTrue(waiting.acceptsCredential(owner: nextOwner))
        let fresh = try f.recording(owner: waiting.recordingOwner, offset: 120)
        let fenced = await f.uploader.drain(credential: f.credential, force: true, isCurrent: { waiting.credentialIsCurrent })
        XCTAssertEqual(fenced, .idle); XCTAssertTrue(f.state.paths.isEmpty)
        XCTAssertTrue(f.audioExists(old)); XCTAssertTrue(f.audioExists(fresh))
        let nextCredential = try XCTUnwrap(WatchCredential(message: ["watchCredential": "impo-device-synthetic-b", "echoOwner": nextOwner, "watchAPI": f.credential.api.absoluteString]))
        let connected = WatchRewindAccount(hasPhoneContext: true, phoneOwner: nextOwner, credentialOwner: nextCredential.owner)
        XCTAssertFalse(connected.needsCredential); XCTAssertFalse(connected.acceptsCredential(owner: f.credential.owner))
        _ = await f.uploader.drain(credential: nextCredential, force: true, isCurrent: { connected.credentialIsCurrent })
        XCTAssertTrue(f.audioExists(old)); XCTAssertFalse(f.audioExists(fresh))
        XCTAssertEqual(try f.store.recording(old.id).owner, f.credential.owner)
        XCTAssertTrue(f.state.paths.contains("/api/v1/listening/sessions/\(fresh.id)/end"))
        XCTAssertFalse(f.state.paths.contains("/api/v1/listening/sessions/\(old.id)/end"))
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

    func testMismatchedReceiptKeepsThePart() async throws {
        let f = try WatchUploadFixture(); defer { f.close() }
        let recording = try f.recording()
        f.state.mode = .mismatch
        let result = await f.drain()
        XCTAssertEqual(result, .waitingForConnection)
        XCTAssertTrue(f.audioExists(recording))
        XCTAssertEqual(try f.store.recording(recording.id).pendingParts, 1)
        XCTAssertFalse(f.state.paths.contains { $0.hasSuffix("/end") })
    }

    func testOnlyExactDeletedBatchResponsePermitsCleanup() async throws {
        for code in ["expired", "batch_deleted"] {
            let f = try WatchUploadFixture(); defer { f.close() }
            let recording = try f.recording()
            f.state.mode = .gone(code)
            _ = await f.drain()
            XCTAssertEqual(f.audioExists(recording), code != "batch_deleted")
        }
    }

    func testFirstSessionFailureDoesNotBlockSecondSession() async throws {
        let f = try WatchUploadFixture(); defer { f.close() }
        let first = try f.recording(), second = try f.recording(offset: 120)
        f.state.mode = .conflict(first.id)
        let outcome = await f.drain(); XCTAssertEqual(outcome, .recoveryRequired)
        XCTAssertTrue(f.audioExists(first)); XCTAssertFalse(f.audioExists(second))
        XCTAssertTrue(f.state.paths.contains("/api/v1/listening/sessions/\(second.id)/end"))
    }

    func testUnknownOwnerNeverBindsToCurrentCredential() async throws {
        let f = try WatchUploadFixture(); defer { f.close() }
        let recording = try f.recording(owner: nil)
        let outcome = await f.drain(); XCTAssertEqual(outcome, .ownerUnknown)
        XCTAssertTrue(f.state.paths.isEmpty); XCTAssertTrue(f.audioExists(recording))
        XCTAssertNil(try f.store.recording(recording.id).owner)
    }

    func testAccountChangeDuringUploadFencesTheReceiptAndNextPart() async throws {
        let f = try WatchUploadFixture(); defer { f.close() }
        let recording = try f.recording(parts: 2)
        f.state.mode = .hold
        var current = true
        let task = Task { await f.uploader.drain(credential: f.credential, force: true, isCurrent: { current }) }
        for _ in 0..<300 {
            if f.state.hasHeld { break }
            try await Task.sleep(for: .milliseconds(10))
        }
        XCTAssertTrue(f.state.hasHeld)
        current = false; f.state.release()
        let outcome = await task.value; XCTAssertEqual(outcome, .idle)
        XCTAssertTrue(f.audioExists(recording))
        XCTAssertEqual(try f.store.recording(recording.id).pendingParts, 2)
        XCTAssertEqual(f.state.paths.filter { $0.hasSuffix("/listening/batches") }.count, 1)
    }

    func testPreviouslyAcknowledgedMissingSessionDoesNotRegisterAgain() async throws {
        let f = try WatchUploadFixture(); defer { f.close() }
        var recording = try f.recording(); recording.registered = true; try f.store.save(recording)
        f.state.mode = .missing
        let outcome = await f.drain(); XCTAssertEqual(outcome, .recoveryRequired)
        XCTAssertFalse(f.state.paths.contains("/api/v1/listening/sessions"))
        XCTAssertTrue(f.audioExists(recording))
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
    func recording(owner: String? = "synthetic-owner", offset: TimeInterval = 0, parts: Int = 1) throws -> WatchRecording {
        let start = Date(timeIntervalSince1970: 1793966400 + offset)
        var recording = WatchRecording(startedAt: start, plannedEndAt: start.addingTimeInterval(3600), timeZone: "UTC", owner: owner)
        for sequence in 1...parts {
            recording.parts.append(.init(sequence: sequence, startedAt: start.addingTimeInterval(Double(sequence - 1) * 30), endedAt: start.addingTimeInterval(Double(sequence) * 30)))
            try Data([1, 2, 3]).write(to: store.audio(recording.id, part: sequence))
        }
        recording.complete = true; recording.endedAt = recording.parts.last?.endedAt
        try store.save(recording); return recording
    }
    func audioExists(_ recording: WatchRecording) -> Bool { FileManager.default.fileExists(atPath: store.audio(recording.id, part: 1).path) }
    func drain() async -> WatchUploader.Outcome { await uploader.drain(credential: credential, force: true, isCurrent: { true }) }
    func close() { state.release(); http.invalidateAndCancel(); try? FileManager.default.removeItem(at: root) }
}

private final class WatchUploadState: @unchecked Sendable {
    enum Mode { case accept, mismatch, gone(String), conflict(String), missing, hold }
    private let lock = NSLock()
    private var storedMode = Mode.accept
    private var seen: [String] = []
    private var held: WatchUploadProtocol?
    var mode: Mode { get { lock.withLock { storedMode } } set { lock.withLock { storedMode = newValue } } }
    var paths: [String] { lock.withLock { seen } }
    var hasHeld: Bool { lock.withLock { held != nil } }
    func record(_ path: String) { lock.withLock { seen.append(path) } }
    func hold(_ request: WatchUploadProtocol) { lock.withLock { held = request } }
    func release() { let request = lock.withLock { let value = held; held = nil; return value }; request?.accept() }
}
private final class WatchUploadProtocol: URLProtocol, @unchecked Sendable {
    private final class Registry: @unchecked Sendable { let lock = NSLock(); var states: [String: WatchUploadState] = [:] }
    private static let registry = Registry()
    private var batchBody: [String: Any] = [:]
    static func register(_ host: String, _ state: WatchUploadState) { registry.lock.withLock { registry.states[host] = state } }
    override class func canInit(with request: URLRequest) -> Bool { request.url?.host?.hasPrefix("watch-upload-") == true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func stopLoading() { }
    override func startLoading() {
        let state = Self.registry.lock.withLock { Self.registry.states[request.url!.host!]! }
        state.record(request.url!.path)
        let body = listeningTestRequestBody(request); batchBody = body
        if case .conflict(let id) = state.mode, body["sessionId"] as? String == id {
            fail(409, "session_conflict"); return
        }
        if request.url!.path.hasSuffix("/listening/batches") {
            switch state.mode {
            case .mismatch: accept(wrong: true)
            case .gone(let code): fail(410, code)
            case .missing: fail(404, "session_unknown")
            case .hold: state.hold(self)
            default: accept()
            }
        } else { _ = replyEchoLifecycleIfNeeded() }
    }
    func accept(wrong: Bool = false) {
        let body = batchBody
        respond(202, ["status": "accepted", "batchId": body["batchId"]!, "streamId": wrong ? "wrong" : body["streamId"]!, "sequence": body["sequence"]!])
    }
    private func fail(_ status: Int, _ code: String) { respond(status, ["error": ["code": code, "message": "Synthetic failure", "retryable": false]]) }
    private func respond(_ status: Int, _ body: [String: Any]) {
        client?.urlProtocol(self, didReceive: HTTPURLResponse(url: request.url!, statusCode: status, httpVersion: nil, headerFields: nil)!, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: try! JSONSerialization.data(withJSONObject: body)); client?.urlProtocolDidFinishLoading(self)
    }
}
