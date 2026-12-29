import AVFoundation
import Foundation
import InstantClient
import XCTest
@testable import Instant

@MainActor
final class ListeningOfflineTests: XCTestCase {
    func testSpeechLeftByAnEarlierRunIsDeletedAndNeverUploaded() async throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let scope = "offline-" + UUID().uuidString
        let store = try ListeningStore(scope: scope, root: root)
        let writer = ListeningSegmentWriter(store: store, origin: Date().addingTimeInterval(-600))
        try writer.handle(.begin(sample: 0, audio: [Float](repeating: 0.1, count: 16_000), overlap: 0))
        try writer.handle(.end(sample: 16_000))
        let item = try XCTUnwrap(store.recordings().first)
        XCTAssertTrue(item.ready)
        XCTAssertGreaterThan(try Data(contentsOf: store.audioURL(item.id)).count, 0)
        let config = URLSessionConfiguration.ephemeral; config.protocolClasses = [OfflineUploadProtocol.self]
        let session = URLSession(configuration: config)
        addTeardownBlock { session.invalidateAndCancel() }
        let client = InstantClient(baseURL: URL(string: "https://offline.listening.invalid")!, bearerToken: "offline-test", session: session)
        OfflineUploadProtocol.fixture.reset()
        let model = ListeningModel(storageRoot: root, observeAudio: false, observeNetwork: false)
        model.configure(scope: scope, client: client)
        addTeardownBlock { await model.drain() }
        model.networkChanged(.wifi)
        try await eventually { (try? store.recordings().isEmpty) == true }
        XCTAssertFalse(FileManager.default.fileExists(atPath: store.audioURL(item.id).path))
        XCTAssertTrue(model.pending.isEmpty)
        try await Task.sleep(for: .milliseconds(100))
        XCTAssertEqual(OfflineUploadProtocol.fixture.posts, [], "Audio of an earlier run is never uploaded")
        XCTAssertNil(model.notice)
    }

    private func eventually(_ predicate: () -> Bool, file: StaticString = #filePath, line: UInt = #line) async throws {
        for _ in 0..<200 {
            if predicate() { return }
            try await Task.sleep(for: .milliseconds(10))
        }
        XCTFail("Timed out waiting for the earlier audio to be deleted", file: file, line: line)
    }
}

private final class OfflineUploadProtocol: URLProtocol, @unchecked Sendable {
    static let fixture = OfflineUploadFixture()
    override class func canInit(with request: URLRequest) -> Bool { request.url?.host == "offline.listening.invalid" }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func startLoading() {
        if request.httpMethod == "POST" { Self.fixture.post(request.url?.path ?? "") }
        if replyEchoLifecycleIfNeeded() { return }
        client?.urlProtocol(self, didReceive: HTTPURLResponse(url: request.url!, statusCode: 200, httpVersion: nil, headerFields: nil)!, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: try! JSONSerialization.data(withJSONObject: ["segments": [Any]()]))
        client?.urlProtocolDidFinishLoading(self)
    }
    override func stopLoading() {}
}
private final class OfflineUploadFixture: @unchecked Sendable {
    private let lock = NSLock()
    private var paths: [String] = []
    var posts: [String] { lock.withLock { paths } }
    func reset() { lock.withLock { paths = [] } }
    func post(_ path: String) { lock.withLock { paths.append(path) } }
}
