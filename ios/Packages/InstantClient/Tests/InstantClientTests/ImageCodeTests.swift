import Foundation
import XCTest
@testable import InstantClient

final class ImageCodeTests: XCTestCase {
    private static let fixture = URL(fileURLWithPath: #filePath)
        .deletingLastPathComponent().appendingPathComponent("../../../../../contracts/fixtures/qr-codes.json").standardized

    func testEveryFixtureCase() throws {
        let root = try JSONSerialization.jsonObject(with: Data(contentsOf: Self.fixture)) as! [String: Any]
        let cases = root["cases"] as! [[String: Any]]
        XCTAssertGreaterThanOrEqual(cases.count, 6)
        for item in cases {
            let name = item["name"] as! String
            let action = ImageCodeRules.action(for: item["codes"] as! [String])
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

    func testReadingOrderIsTopToBottomThenLeftToRight() {
        let codes = [
            FoundImageCode(payload: "bottom", top: 0.7, left: 0.1),
            FoundImageCode(payload: "top right", top: 0.2, left: 0.6),
            FoundImageCode(payload: "top left", top: 0.21, left: 0.1),
        ]
        XCTAssertEqual(ImageCodeRules.inReadingOrder(codes), ["top left", "top right", "bottom"])
    }

    func testTheConfirmSheetSplitsOutTheDomain() throws {
        let parts = ImageCodeRules.addressParts(try XCTUnwrap(URL(string: "https://shop.example.com/menu?shop=example.com")))
        XCTAssertEqual(parts.before, "https://")
        XCTAssertEqual(parts.host, "shop.example.com")
        XCTAssertEqual(parts.after, "/menu?shop=example.com")
    }
}
