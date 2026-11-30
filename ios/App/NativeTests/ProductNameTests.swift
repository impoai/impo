import XCTest
@testable import Instant

/// The product is called 应诺 on a Chinese device (Traditional: 應諾) and Impo elsewhere.
final class ProductNameTests: XCTestCase {
    func testTheAppShipsItsChineseNames() throws {
        XCTAssertEqual(try displayName("zh-Hans"), "应诺")
        XCTAssertEqual(try displayName("zh-Hant"), "應諾")
    }

    func testOnlyTheLatinWordmarkIsSetTight() {
        XCTAssertTrue(ProductName.isLatin("Impo"))
        XCTAssertFalse(ProductName.isLatin("应诺"))
        // The test host runs in English.
        XCTAssertEqual(ProductName.current, "Impo")
        XCTAssertEqual(ProductName.wordmarkTracking(size: 58), -0.065 * 58, accuracy: 0.001)
    }

    private func displayName(_ localization: String) throws -> String? {
        let path = try XCTUnwrap(Bundle.main.path(forResource: "InfoPlist", ofType: "strings", inDirectory: nil, forLocalization: localization))
        return NSDictionary(contentsOfFile: path)?["CFBundleDisplayName"] as? String
    }
}
