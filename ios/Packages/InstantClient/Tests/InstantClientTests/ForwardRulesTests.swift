import Foundation
import XCTest
@testable import InstantClient

final class ForwardRulesTests: XCTestCase {
    private typealias Item = ForwardRules.Item

    private func text(_ id: String, _ words: String, by author: String = "Li", files: [String] = [], placed: Bool = true) -> Item {
        Item(id: id, kind: .message, text: words, author: author, attachmentIds: files, fileNames: files.map { "\($0).jpg" }, placed: placed)
    }

    func testOnlyPlacedMessagesAndStickersCanBeSelected() {
        XCTAssertTrue(text("a", "Hello").isSelectable)
        XCTAssertTrue(Item(id: "s", kind: .sticker("impo-wave"), text: "👋", author: "Li", placed: true).isSelectable)
        XCTAssertTrue(text("p", "", files: ["photo"]).isSelectable, "a photo without words")
        XCTAssertFalse(text("e", "  \n").isSelectable, "nothing to send")
        XCTAssertFalse(text("q", "Still sending", placed: false).isSelectable)
        XCTAssertFalse(Item(id: "r", kind: .record, text: "Li joined", author: "", placed: true).isSelectable)
    }

    func testSelectionStartsWithThePressedMessageAndStopsAtThirty() {
        var selection = ForwardRules.Selection()
        XCTAssertEqual(selection.toggle(text("a", "A")), .refused, "nothing is chosen outside selection mode")
        selection.start(with: text("a", "A"))
        XCTAssertTrue(selection.isActive)
        XCTAssertEqual(selection.ids, ["a"])
        XCTAssertEqual(selection.toggle(text("a", "A")), .removed)
        XCTAssertEqual(selection.toggle(Item(id: "r", kind: .record, text: "Call", author: "", placed: true)), .refused)
        for index in 0..<ForwardRules.maxMessages { XCTAssertEqual(selection.toggle(text("m\(index)", "\(index)")), .added) }
        XCTAssertEqual(selection.toggle(text("over", "31st")), .full)
        XCTAssertEqual(selection.ids.count, 30)
        XCTAssertEqual(selection.toggle(text("m3", "3")), .removed)
        XCTAssertEqual(selection.toggle(text("over", "31st")), .added)
        selection.keep(["m0", "over"])
        XCTAssertEqual(selection.ids, ["m0", "over"], "a deleted or hidden message leaves the selection")
        selection.end()
        XCTAssertFalse(selection.isActive)
        XCTAssertTrue(selection.ids.isEmpty)

        var unplaced = ForwardRules.Selection()
        unplaced.start(with: text("x", "sending", placed: false))
        XCTAssertTrue(unplaced.isActive)
        XCTAssertTrue(unplaced.ids.isEmpty)
    }

    func testDeleteNeedsEverySelectedMessageToBeDeletable() {
        let mine: Set<String> = ["a", "b"]
        XCTAssertTrue(ForwardRules.canDelete(["a", "b"], deletable: mine.contains))
        XCTAssertFalse(ForwardRules.canDelete(["a", "c"], deletable: mine.contains))
        XCTAssertFalse(ForwardRules.canDelete([], deletable: mine.contains))
    }

    func testForwardKeepsTheConversationOrderNotTheTapOrder() {
        let conversation = [text("1", "first"), Item(id: "2", kind: .record, text: "Call", author: "", placed: true), text("3", "third"),
                            text("4", "fourth", placed: false), text("5", "fifth")]
        XCTAssertEqual(ForwardRules.ordered(["5", "1", "2", "4", "3", "gone"], in: conversation).map(\.id), ["1", "3", "5"])
    }

    func testOutgoingMessagesCarryWordsStickersAndUploadsWithStableIds() {
        let items = [text("1", "  Dinner at 7  ", files: ["a1"]), Item(id: "2", kind: .sticker("impo-heart"), text: "❤️", author: "Li", placed: true),
                     text("3", "", files: (1...9).map { "f\($0)" })]
        let batch = "4F6C0B4E-0000-4000-8000-000000000001"
        let outgoing = ForwardRules.outgoing(items, batch: batch)
        XCTAssertEqual(outgoing.map(\.clientMessageId), (0..<3).map { "forward-4f6c0b4e-0000-4000-8000-000000000001-\($0)" })
        XCTAssertEqual(outgoing, ForwardRules.outgoing(items, batch: batch), "a retry repeats the same ids")
        XCTAssertEqual(outgoing[0].text, "Dinner at 7")
        XCTAssertEqual(outgoing[0].attachmentIds, ["a1"])
        XCTAssertNil(outgoing[0].sticker)
        XCTAssertEqual(outgoing[1].sticker, "impo-heart")
        XCTAssertTrue(outgoing[1].attachmentIds.isEmpty)
        XCTAssertEqual(outgoing[2].text, "")
        XCTAssertEqual(outgoing[2].attachmentIds.count, ForwardRules.maxComposerFiles)
        let long = String(repeating: "字", count: ForwardRules.textLimit + 5)
        XCTAssertEqual(ForwardRules.outgoing([text("l", long)], batch: batch)[0].text.utf16.count, ForwardRules.textLimit)
    }

    func testUploadIdsComeOnlyFromUploads() {
        XCTAssertEqual(ForwardRules.attachmentID(fileId: "upload_4F6C0B4E-0000-4000-8000-000000000001"), "4f6c0b4e-0000-4000-8000-000000000001")
        XCTAssertNil(ForwardRules.attachmentID(fileId: "bind_artifact_abc"))
        XCTAssertNil(ForwardRules.attachmentID(fileId: "upload_not-a-uuid"))
    }

    func testOneMessageQuotesItsWordsAndSeveralQuoteNamedLines() {
        let line: (String, String) -> String = { "\($0): \($1)" }
        XCTAssertEqual(ForwardRules.quote([text("1", "  Dinner at 7\nat the usual place ")], line: line), "Dinner at 7\nat the usual place")
        let several = [text("1", "Dinner at 7\n\nat the usual  place", by: "Li"), text("2", "", by: "Wen", files: ["menu"]),
                       Item(id: "3", kind: .sticker("impo-ok"), text: "👌", author: "Impo", placed: true)]
        XCTAssertEqual(ForwardRules.quote(several, line: line), "Li: Dinner at 7 at the usual place\nWen: menu.jpg\nImpo: 👌")
    }

    func testTheQuoteIsTrimmedToTheLimit() {
        let line: (String, String) -> String = { "\($0): \($1)" }
        let long = String(repeating: "a", count: 2000)
        let one = ForwardRules.quote([text("1", long)], line: line)
        XCTAssertEqual(one.count, ForwardRules.quoteLimit)
        XCTAssertTrue(one.hasSuffix("…"))
        let many = ForwardRules.quote((0..<30).map { text("\($0)", String(repeating: "b", count: 80)) }, line: line)
        XCTAssertEqual(many.count, ForwardRules.quoteLimit)
        XCTAssertEqual(ForwardRules.quote([text("1", "short")], line: line, limit: 3), "sh…")
    }

    func testComposerTakesAtMostEightFilesAndCountsTheRest() {
        let items = [text("1", "", files: ["a", "b", "c"]), text("2", "", files: ["d", "e", "f", "g", "h", "i"]), text("3", "", files: ["a"])]
        let all = ForwardRules.composerFiles(items)
        XCTAssertEqual(all.ids, ["a", "b", "c", "d", "e", "f", "g", "h"])
        XCTAssertEqual(all.dropped, 1, "the same upload counts once")
        let after = ForwardRules.composerFiles(items, existing: 6)
        XCTAssertEqual(after.ids, ["a", "b"])
        XCTAssertEqual(after.dropped, 7)
        XCTAssertEqual(ForwardRules.composerFiles([text("1", "words")]).ids, [])
        XCTAssertEqual(ForwardRules.composerFiles([text("1", "words")]).dropped, 0)
    }

    func testCopyAttachmentsNamesTheSourceSpaceAndReadsTheCopiesInOrder() async throws {
        let host = UUID().uuidString.lowercased() + ".forward-test.invalid"
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [ForwardFixtureProtocol.self]
        let session = URLSession(configuration: config)
        defer { session.invalidateAndCancel() }
        let client = InstantClient(baseURL: URL(string: "https://\(host)")!, bearerToken: "swift-forward-test", session: session, ownerID: nil)
        let copies = try await client.owner("group-2").copyAttachments(["a1", "a2"], from: "group-1")
        let request = try XCTUnwrap(ForwardRequests.shared.last(host))
        XCTAssertEqual(request.method, "POST")
        XCTAssertEqual(request.path, "/api/v1/attachments/copies")
        XCTAssertEqual(request.owner, "group-2")
        XCTAssertEqual(request.body?["from"] as? String, "group-1")
        XCTAssertEqual(request.body?["attachmentIds"] as? [String], ["a1", "a2"])
        XCTAssertEqual(copies.map(\.sourceId), ["a1", "a2"])
        XCTAssertEqual(copies.map(\.attachment.id), ["c1", "c2"])
        XCTAssertEqual(copies[0].attachment.preview?.fileId, "upload_p1")
        XCTAssertNil(copies[1].attachment.preview)

        _ = try await client.copyAttachments(["a1"], from: nil)
        let personal = try XCTUnwrap(ForwardRequests.shared.last(host))
        XCTAssertNil(personal.owner)
        XCTAssertNil(personal.body?["from"])
    }
}

private struct ForwardRequest {
    let method: String
    let path: String
    let owner: String?
    let body: [String: Any]?
}

private final class ForwardRequests: @unchecked Sendable {
    static let shared = ForwardRequests()
    private let lock = NSLock()
    private var requests: [String: [ForwardRequest]] = [:]

    func record(_ request: ForwardRequest, host: String) { lock.withLock { requests[host, default: []].append(request) } }
    func last(_ host: String) -> ForwardRequest? { lock.withLock { requests[host]?.last } }
}

private final class ForwardFixtureProtocol: URLProtocol, @unchecked Sendable {
    override class func canInit(with request: URLRequest) -> Bool { request.url?.host?.hasSuffix(".forward-test.invalid") == true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }

    override func startLoading() {
        let url = request.url!
        let body = requestData().flatMap { try? JSONSerialization.jsonObject(with: $0) as? [String: Any] }
        ForwardRequests.shared.record(ForwardRequest(method: request.httpMethod ?? "GET", path: url.path,
                                                     owner: request.value(forHTTPHeaderField: "Impo-Owner"), body: body), host: url.host!)
        let ids = body?["attachmentIds"] as? [String] ?? []
        let copies: [[String: Any]] = ids.enumerated().map { index, id in
            var attachment: [String: Any] = ["id": "c\(index + 1)", "userId": "group-2", "name": "IMG_\(index).jpg", "mediaType": "image/jpeg",
                                             "sizeBytes": 2048, "sha256": String(repeating: "a", count: 64), "status": "ready",
                                             "createdAt": "2026-12-12T08:00:00.000Z"]
            if index == 0 { attachment["preview"] = ["fileId": "upload_p1", "width": 640, "height": 480] }
            return ["sourceId": id, "attachment": attachment]
        }
        let response = HTTPURLResponse(url: url, statusCode: 200, httpVersion: "HTTP/1.1", headerFields: ["Content-Type": "application/json"])!
        client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: try! JSONSerialization.data(withJSONObject: ["copies": copies]))
        client?.urlProtocolDidFinishLoading(self)
    }

    override func stopLoading() {}

    private func requestData() -> Data? {
        if let data = request.httpBody { return data }
        guard let stream = request.httpBodyStream else { return nil }
        stream.open()
        defer { stream.close() }
        var data = Data()
        var bytes = [UInt8](repeating: 0, count: 1024)
        while stream.hasBytesAvailable {
            let count = stream.read(&bytes, maxLength: bytes.count)
            if count <= 0 { break }
            data.append(contentsOf: bytes.prefix(count))
        }
        return data.isEmpty ? nil : data
    }
}
