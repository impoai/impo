import Foundation
import XCTest
@testable import InstantClient

final class EchoNotesTests: XCTestCase {
    func testInitialAndExistingOnlySessionCommandsPreserveTheirWireContract() async throws {
        ExistingSessionCommandProtocol.reset()
        let configuration = URLSessionConfiguration.ephemeral; configuration.protocolClasses = [ExistingSessionCommandProtocol.self]
        let session = URLSession(configuration: configuration); defer { session.invalidateAndCancel() }
        let client = InstantClient(baseURL: URL(string: "https://session-command.invalid")!, bearerToken: "synthetic", session: session)
        let start = Date(timeIntervalSince1970: 1793966400), end = Date(timeIntervalSince1970: 1793970000)
        let initial = try await client.startEchoSession(id: "original-session", startedAt: start, plannedEndAt: end, timeZone: "UTC")
        let updated = try await client.startEchoSession(id: initial.id, startedAt: start, plannedEndAt: end, timeZone: "UTC", batchIds: ["original-batch"], existingOnly: true)
        XCTAssertEqual(initial.id, updated.id)
    }

    func testSessionCompletenessFieldsAreOptionalAndIndependent() throws {
        let base: [String: Any] = ["id": "s", "startedAt": "2026-11-06T10:00:00Z", "status": "empty", "recordingCount": 0, "timeZone": "UTC"]
        func decode(_ fields: [String: Any]) throws -> EchoSession {
            try JSONDecoder().decode(EchoSession.self, from: JSONSerialization.data(withJSONObject: base.merging(fields) { _, value in value }))
        }
        let legacy = try decode([:])
        XCTAssertNil(legacy.missingBatchCount); XCTAssertNil(legacy.chaptersIncomplete)
        let unknown = try decode(["missingBatchCount": NSNull(), "chaptersIncomplete": NSNull()])
        XCTAssertNil(unknown.missingBatchCount); XCTAssertNil(unknown.chaptersIncomplete)
        let current = try decode(["missingBatchCount": 1, "transcriptionIncomplete": true, "chaptersIncomplete": true,
                                  "speakers": ["status": "fallback", "fallbackReason": "empty_second_pass"]])
        XCTAssertEqual(current.missingBatchCount, 1); XCTAssertEqual(current.transcriptionIncomplete, true)
        XCTAssertEqual(current.chaptersIncomplete, true); XCTAssertEqual(current.speakers?.fallbackReason, "empty_second_pass")
        XCTAssertNil(current.failedBatchIds, "Missing uploads are not server retry targets")
    }

    func testSectionTableDecodesAndFlattensIntoPlainText() throws {
        let json = """
        {"title":"Round","overview":[{"text":"o","sourceIds":["a:u1"]}],"sections":[{"heading":"Progress","kind":"topics","items":[],
        "table":{"caption":"By project","columns":["Item","Progress","Expected"],"rows":[
        [{"text":"Gateway","sourceIds":["a:u1"]},{"text":"Ada leads it","sourceIds":["a:u1"]},{"text":"Today","sourceIds":["a:u1"]}],
        [{"text":"Menu","sourceIds":["a:u1"]},{"text":"Nearly done","sourceIds":["a:u1"]},{"text":"","sourceIds":[]}]]},
        "paragraphs":[{"text":"Gateway — Progress: Ada leads it · Expected: Today","sourceIds":["a:u1"]}]}]}
        """
        let document = try JSONDecoder().decode(EchoNoteDocument.self, from: Data(json.utf8))
        let table = try XCTUnwrap(document.sections[0].table)
        XCTAssertEqual(table.columns, ["Item", "Progress", "Expected"])
        XCTAssertEqual(table.rowText(table.rows[1]), "Menu — Progress: Nearly done")
        // The flattened rows are for readers without tables; this reader draws the table instead.
        XCTAssertTrue(document.sections[0].bulletItems.isEmpty)
        XCTAssertEqual(document.plainText, "Round\n\no\n\nProgress\n\nBy project\n\n• Gateway — Progress: Ada leads it · Expected: Today\n\n• Menu — Progress: Nearly done")
    }
    func testBulletWidgetsDecodeAndAnUnreadableWidgetLeavesTheNoteReadable() throws {
        let widget = #"{"kind":"widget","schemaVersion":4,"catalog":"impo.native.v4","surfaceId":"s1","summary":"Options compared","document":"{}"}"#
        let json = """
        {"title":"Round","overview":[{"text":"o","sourceIds":["a:u1"]}],"sections":[],
        "chapters":[{"heading":"Flow","startedAt":"2026-10-28T10:00:00Z","endedAt":"2026-10-28T10:01:00Z","items":[
        {"text":"a","sourceIds":["a:u1"],"startedAt":"2026-10-28T10:00:00Z","endedAt":"2026-10-28T10:00:30Z","widget":\(widget)},
        {"text":"b","sourceIds":["a:u1"],"startedAt":"2026-10-28T10:00:30Z","endedAt":"2026-10-28T10:01:00Z","widget":{"kind":"widget","schemaVersion":9}}]}]}
        """
        let document = try JSONDecoder().decode(EchoNoteDocument.self, from: Data(json.utf8))
        let bullets = document.chapterItems[0].bulletItems
        XCTAssertEqual(bullets[0].widgetCard?.summary, "Options compared")
        XCTAssertNil(bullets[1].widgetCard)
        XCTAssertEqual(document.plainText, "Round\n\no\n\nFlow\n\n• a\n\n  [Options compared]\n\n• b")
    }
}

private final class ExistingSessionCommandProtocol: URLProtocol, @unchecked Sendable {
    private final class Requests: @unchecked Sendable { let lock = NSLock(); var count = 0 }
    private static let requests = Requests()
    static func reset() { requests.lock.withLock { requests.count = 0 } }
    override class func canInit(with request: URLRequest) -> Bool { request.url?.host == "session-command.invalid" }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func stopLoading() { }
    override func startLoading() {
        XCTAssertEqual(request.httpMethod, "POST"); XCTAssertEqual(request.url?.path, "/api/v1/listening/sessions")
        var bytes = request.httpBody ?? Data()
        if bytes.isEmpty, let stream = request.httpBodyStream {
            stream.open(); defer { stream.close() }
            var buffer = [UInt8](repeating: 0, count: 4096)
            while stream.hasBytesAvailable { let count = stream.read(&buffer, maxLength: buffer.count); if count <= 0 { break }; bytes.append(contentsOf: buffer.prefix(count)) }
        }
        let body = (try? JSONSerialization.jsonObject(with: bytes)) as? [String: Any] ?? [:]
        XCTAssertEqual(body["sessionId"] as? String, "original-session")
        XCTAssertEqual(body["startedAt"] as? String, "2026-11-06T12:00:00.000Z")
        XCTAssertEqual(body["plannedEndAt"] as? String, "2026-11-06T13:00:00.000Z")
        let index = Self.requests.lock.withLock { let index = Self.requests.count; Self.requests.count += 1; return index }
        if index == 0 {
            XCTAssertNil(body["batchIds"])
            XCTAssertNil(body["existingOnly"], "Initial registration remains compatible with old servers")
        } else {
            XCTAssertEqual(index, 1, "No creating fallback or extra endpoint is used")
            XCTAssertEqual(body["batchIds"] as? [String], ["original-batch"])
            XCTAssertEqual(body["existingOnly"] as? Bool, true)
        }
        let session: [String: Any] = ["id": "original-session", "startedAt": "2026-11-06T12:00:00Z", "status": "ended", "recordingCount": 0, "timeZone": "UTC"]
        client?.urlProtocol(self, didReceive: HTTPURLResponse(url: request.url!, statusCode: 200, httpVersion: nil, headerFields: nil)!, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: try! JSONSerialization.data(withJSONObject: ["session": session])); client?.urlProtocolDidFinishLoading(self)
    }
}
