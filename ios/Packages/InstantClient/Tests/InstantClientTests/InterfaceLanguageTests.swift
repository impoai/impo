import Foundation
import XCTest
@testable import InstantClient

final class InterfaceLanguageTests: XCTestCase {
    func testLanguageMatchingUsesTheFirstSupportedPreference() {
        XCTAssertEqual(InterfaceLanguage.match(["nl-NL", "zh-Hant-HK", "en"]), "zh-TW")
        XCTAssertEqual(InterfaceLanguage.match(["zh-MO"]), "zh-TW")
        XCTAssertEqual(InterfaceLanguage.match(["zh-Hans-TW"]), "zh-CN")
        XCTAssertEqual(InterfaceLanguage.match(["pt-PT"]), "pt-BR")
        XCTAssertEqual(InterfaceLanguage.match(["en-GB"]), "en-US")
        XCTAssertEqual(InterfaceLanguage.match(["ar", "th"]), "en-US")
        XCTAssertEqual(InterfaceLanguage.match([]), "en-US")
    }

    func testInterfaceLanguageMatchesTheBundleCatalog() {
        let shipped = ["en", "zh-Hans", "zh-Hant"]
        for (preferences, expected) in [(["ja", "zh-Hans"], "zh-CN"), (["ja", "en"], "en-US"), (["zh-Hant"], "zh-TW")] {
            let localizations = Bundle.preferredLocalizations(from: shipped, forPreferences: preferences)
            XCTAssertEqual(InterfaceLanguage.match(localizations), expected)
        }
        XCTAssertEqual(InterfaceLanguage.current, InterfaceLanguage.match(Bundle.main.preferredLocalizations))
    }

    func testOwnerRequestsCarryTheInterfaceLanguage() async throws {
        let client = InstantClient(baseURL: URL(string: "https://example.invalid")!, bearerToken: "token")
        let request = try await client.owner("group").makeRequest("GET", ["profile"])
        XCTAssertEqual(request.value(forHTTPHeaderField: "Accept-Language"), InterfaceLanguage.current)
        XCTAssertTrue(AccountLanguages.supported.contains { $0.tag == InterfaceLanguage.current })
    }
}
