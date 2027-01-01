import Foundation
import XCTest
@testable import InstantClient

/// contracts/message-actions.md, Message text: every client runs the cases in contracts/fixtures/message-text.json.
final class MessageTextTests: XCTestCase {
    private static let fixture = URL(fileURLWithPath: #filePath)
        .deletingLastPathComponent().appendingPathComponent("../../../../../contracts/fixtures/message-text.json").standardized

    private func root() throws -> [String: Any] {
        try JSONSerialization.jsonObject(with: Data(contentsOf: Self.fixture)) as! [String: Any]
    }

    func testEveryLinkCase() throws {
        let cases = try root()["links"] as! [[String: Any]]
        XCTAssertFalse(cases.isEmpty)
        for item in cases {
            let text = item["text"] as! String
            let expected = (item["links"] as! [[String: String]]).map { [$0["text"]!, $0["kind"]!, $0["href"]!] }
            let found = MessageLinks.find(text)
            XCTAssertEqual(found.map { [$0.text, $0.kind.rawValue, $0.href] }, expected, item["name"] as! String)
            for link in found {
                XCTAssertEqual((text as NSString).substring(with: NSRange(location: link.start, length: link.end - link.start)), link.text)
            }
        }
    }

    func testEveryReplyAddressCase() throws {
        let cases = try root()["replyAddresses"] as! [[String: Any]]
        XCTAssertFalse(cases.isEmpty)
        for item in cases {
            XCTAssertEqual(MessageLinks.replyAddresses(item["text"] as! String).map(\.text), item["links"] as! [String], item["name"] as! String)
        }
        XCTAssertTrue(MessageLinks.replyAddresses("https://example.com/", joined: true).isEmpty)
        XCTAssertEqual(MessageLinks.replyAddresses("https://example.com/a", joined: true).count, 1)
    }

    func testEveryQuoteCase() throws {
        for item in try root()["quotes"] as! [[String: Any]] {
            let split = MessageQuote(item["text"] as! String)
            XCTAssertEqual(split.quote, item["quote"] as? String, item["name"] as! String)
            XCTAssertEqual(split.body, item["body"] as! String, item["name"] as! String)
        }
    }

    func testAQuoteAloneStaysTheWords() {
        XCTAssertNil(MessageQuote.message("> only\n\n").quote)
        XCTAssertEqual(MessageQuote.message("> a\n\nb").body, "b")
    }

    func testLongTextStaysFast() {
        let started = Date()
        _ = MessageLinks.find(String(repeating: "a.", count: 20000) + String(repeating: "1-", count: 20000))
        XCTAssertLessThan(Date().timeIntervalSince(started), 2)
    }

    func testLongMessagesFold() throws {
        let file = URL(fileURLWithPath: #filePath).deletingLastPathComponent()
            .appendingPathComponent("../../../../../contracts/fixtures/message-fold.json").standardized
        let fixture = try JSONSerialization.jsonObject(with: Data(contentsOf: file)) as! [String: Any]
        for item in fixture["cases"] as! [[String: Any]] {
            XCTAssertEqual(MessageFold.preview(item["text"] as! String), item["preview"] as? String, item["name"] as! String)
        }
    }
}
