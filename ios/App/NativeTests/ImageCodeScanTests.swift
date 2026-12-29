import XCTest
import InstantClient
@testable import Instant

@MainActor final class ImageCodeScanTests: XCTestCase {
    private static let fixtures = URL(fileURLWithPath: #filePath)
        .deletingLastPathComponent().appendingPathComponent("../../../contracts/fixtures").standardized

    func testVisionReadsEveryFixtureImage() async throws {
        let root = try JSONSerialization.jsonObject(with: Data(contentsOf: Self.fixtures.appendingPathComponent("qr-codes.json"))) as! [String: Any]
        let cases = (root["cases"] as! [[String: Any]]).filter { $0["image"] != nil }
        XCTAssertEqual(cases.count, 6)
        for item in cases {
            let name = item["name"] as! String
            let image = Self.fixtures.appendingPathComponent(item["image"] as! String)
            let payloads = await ImageCodeReader.payloads(at: image)
            XCTAssertEqual(Set(payloads), Set(item["codes"] as! [String]), name)
            let action = ImageCodeRules.action(for: payloads)
            guard let expected = item["expected"] as? [String: String] else {
                XCTAssertNil(action, name)
                continue
            }
            switch (expected["action"], action) {
            case ("invite", .invite(let code)?): XCTAssertEqual(code, expected["value"], name)
            case ("link", .link(let url)?): XCTAssertEqual(url.absoluteString, expected["value"], name)
            case ("text", .text(let text)?): XCTAssertEqual(text, expected["value"], name)
            default: XCTFail("\(name): expected \(expected), got \(String(describing: action))")
            }
        }
    }

    func testTheScannerKeepsOneResultPerFile() async throws {
        let scanner = ImageCodeScanner()
        let image = Self.fixtures.appendingPathComponent("qr-url.png")
        scanner.scan("file-1", urls: [image])
        scanner.scan("file-1", urls: [image])
        for _ in 0..<100 where scanner.action(for: "file-1") == nil { try await Task.sleep(for: .milliseconds(20)) }
        XCTAssertEqual(scanner.action(for: "file-1"), .link(try XCTUnwrap(URL(string: "https://example.com/menu?table=4"))))
        XCTAssertNil(scanner.action(for: "file-2"))
    }

    func testBackgroundScansQueueUpAndAViewerScanJoinsTheQueue() async throws {
        let scanner = ImageCodeScanner()
        let image = { (name: String) in Self.fixtures.appendingPathComponent(name) }
        scanner.scan("none", urls: [image("qr-none.png")], soon: false)
        scanner.scan("text", urls: [image("qr-text.png")], soon: false)
        scanner.scan("url", urls: [image("qr-url.png")], soon: false)
        scanner.scan("url", urls: [image("qr-url.png")])
        scanner.scan("text", urls: [image("qr-text.png")], soon: false)
        for _ in 0..<200 where scanner.action(for: "url") == nil || scanner.action(for: "text") == nil {
            try await Task.sleep(for: .milliseconds(20))
        }
        XCTAssertEqual(scanner.action(for: "url"), .link(try XCTUnwrap(URL(string: "https://example.com/menu?table=4"))))
        XCTAssertEqual(scanner.action(for: "text"), .text("Table 4: order at the counter"))
        XCTAssertNil(scanner.action(for: "none"))
    }

    func testTheConfirmSheetBoldsOnlyTheDomain() throws {
        let address = ImageCodeSheet.address(try XCTUnwrap(URL(string: "https://shop.example.com/menu")))
        XCTAssertEqual(String(address.characters), "https://shop.example.com/menu")
        let bold = address.runs.filter { $0.inlinePresentationIntent == .stronglyEmphasized }.map { String(address[$0.range].characters) }
        XCTAssertEqual(bold, ["shop.example.com"])
    }

    func testGroupEventLines() {
        let me = MessageAuthor(name: "Ana", isSelf: true, userId: "u1")
        let other = MessageAuthor(name: "Ben", isSelf: false, userId: "u2")
        XCTAssertEqual(GroupEventText.line(GroupEvent(kind: .joined, userId: "u1"), author: me, agent: "Impo"), "You joined the group")
        XCTAssertEqual(GroupEventText.line(GroupEvent(kind: .joined, userId: "u2"), author: other, agent: "Impo"), "Ben joined the group")
        XCTAssertEqual(GroupEventText.line(GroupEvent(kind: .ownerChanged, userId: "u2"), author: other, agent: "Impo"), "Ben is now the group owner")
        XCTAssertEqual(GroupEventText.line(GroupEvent(kind: .renamed, userId: "u2", name: "Trip"), author: other, agent: "Impo"), "Ben renamed the group to “Trip”")
        XCTAssertEqual(GroupEventText.line(GroupEvent(kind: .renamed, name: "Trip"), author: nil, agent: "Impo"), "Impo renamed the group to “Trip”")
        XCTAssertEqual(GroupEventText.line(GroupEvent(kind: .joined, userId: "gone"), author: nil, agent: "Impo"), "Former member joined the group")
        XCTAssertEqual(GroupEventText.line(GroupEvent(kind: .boosted, userId: "u1"), author: me, agent: "Impo"), "You boosted this group")
        XCTAssertEqual(GroupEventText.line(GroupEvent(kind: .boosted, userId: "u2"), author: other, agent: "Impo"), "Ben boosted this group")
        XCTAssertNil(GroupEvent(.object(["kind": .string("boosted")])))
    }
}
