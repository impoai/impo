import Foundation
import XCTest
@testable import InstantClient

final class LocalizationTests: XCTestCase {
    func testPackageCatalogLoadsTheTwoChineseLocalizations() throws {
        for (language, expected) in [("zh-Hans", "个人"), ("zh-Hant", "個人")] {
            let url = try XCTUnwrap(Bundle.module.url(forResource: language, withExtension: "lproj"))
            let bundle = try XCTUnwrap(Bundle(url: url))
            XCTAssertEqual(String(localized: "Personal", bundle: bundle), expected)
        }
    }
}
