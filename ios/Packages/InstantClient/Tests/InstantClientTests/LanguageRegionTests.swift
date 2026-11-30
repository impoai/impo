import Foundation
import XCTest
@testable import InstantClient

final class LanguageRegionTests: XCTestCase {
    func testProfileDecodesLanguageRegionWithDefaultsForOlderServers() throws {
        let current = try JSONDecoder().decode(AccountProfile.self, from: Data(#"""
        {"onboarded":true,"languages":["zh-TW","en-US"],"locale":"en-GB","localeAuto":false,"timeZone":"Asia/Taipei","timeZoneAuto":true}
        """#.utf8))
        XCTAssertEqual(current.languages, ["zh-TW", "en-US"])
        XCTAssertEqual(current.locale, "en-GB"); XCTAssertFalse(current.localeAuto)
        XCTAssertEqual(current.timeZone, "Asia/Taipei"); XCTAssertTrue(current.timeZoneAuto)
        let legacy = try JSONDecoder().decode(AccountProfile.self, from: Data(#"{"onboarded":true}"#.utf8))
        XCTAssertEqual(legacy.languages, []); XCTAssertNil(legacy.locale); XCTAssertNil(legacy.timeZone)
        XCTAssertTrue(legacy.localeAuto); XCTAssertTrue(legacy.timeZoneAuto)
    }

    func testDeviceLanguageMapsToTheSupportedList() {
        let cases = ["zh-Hant-TW": "zh-TW", "zh-Hant": "zh-TW", "zh-HK": "zh-TW", "zh-MO": "zh-TW", "zh_TW": "zh-TW",
                     "zh-Hans-CN": "zh-CN", "zh-Hans-HK": "zh-CN", "zh-Hant-CN": "zh-TW", "zh": "zh-CN", "zh-SG": "zh-CN", "en-GB": "en-US", "en": "en-US",
                     "pt-PT": "pt-BR", "ja": "ja-JP", "ko-KR": "ko-KR", "de-AT": "de-DE", "fr-CA": "fr-FR", "es-MX": "es-ES"]
        for (device, expected) in cases { XCTAssertEqual(AccountLanguages.match(device), expected, device) }
        XCTAssertNil(AccountLanguages.match("ru-RU"))
    }

    func testDeviceUpdateSendsOnlyWhatDiffers() {
        let device = DeviceRegion(language: "ru-RU", locale: "en-GB", timeZone: "Europe/London")
        XCTAssertEqual(device.update(for: AccountProfile(onboarded: true)),
                       LanguageRegionUpdate(languages: ["en-US"], locale: "en-GB", timeZone: "Europe/London"))
        let synced = AccountProfile(onboarded: true, languages: ["ja-JP"], locale: "en-GB", timeZone: "Europe/London")
        XCTAssertNil(device.update(for: synced))
        let manual = AccountProfile(onboarded: true, languages: ["ja-JP"], locale: "fr-FR", localeAuto: false, timeZone: "Asia/Tokyo", timeZoneAuto: false)
        XCTAssertNil(device.update(for: manual))
        let moved = AccountProfile(onboarded: true, languages: ["ja-JP"], locale: "en-GB", timeZone: "Asia/Tokyo")
        XCTAssertEqual(device.update(for: moved), LanguageRegionUpdate(timeZone: "Europe/London"))
        // A Family's region is never Automatic; one with none yet takes this device's once (contracts/client-protocol.md).
        let family = AccountProfile(onboarded: true, languages: ["ja-JP"], localeAuto: false, timeZoneAuto: false)
        XCTAssertEqual(device.update(for: family), LanguageRegionUpdate(locale: "en-GB", timeZone: "Europe/London"))
    }

    func testDeviceLocaleDropsExtensionsTheAPIRejects() {
        XCTAssertEqual(DeviceRegion.bcp47(Locale(identifier: "en_GB@rg=uszzzz")), "en-GB")
        XCTAssertEqual(DeviceRegion.bcp47(Locale(identifier: "zh-Hans-CN")), "zh-Hans-CN")
        XCTAssertEqual(DeviceRegion.bcp47(Locale(identifier: "en_US@calendar=japanese")), "en-US")
    }

    func testUpdatesMergeNewerFieldsOverOlderOnes() {
        let older = LanguageRegionUpdate(languages: ["en-US"], locale: "en-GB", timeZone: "Europe/London")
        let newer = LanguageRegionUpdate(locale: "fr-FR", localeAuto: false)
        XCTAssertEqual(older.merging(newer), LanguageRegionUpdate(languages: ["en-US"], locale: "fr-FR", localeAuto: false, timeZone: "Europe/London"))
        XCTAssertTrue(LanguageRegionUpdate().isEmpty)
    }

    func testPatchSendsOnlyLanguageRegionFieldsAndTodaySettingsNoLongerSendRegion() async throws {
        let config = URLSessionConfiguration.ephemeral; config.protocolClasses = [RegionURLProtocol.self]
        let session = URLSession(configuration: config); defer { session.invalidateAndCancel() }
        let client = InstantClient(baseURL: URL(string: "https://region.test/instant")!, bearerToken: "alice", session: session)
        let profile = try await client.updateProfile(region: LanguageRegionUpdate(languages: ["zh-CN", "en-US"], locale: "zh-CN", localeAuto: false))
        XCTAssertEqual(profile.languages, ["zh-CN", "en-US"])
        let settings = try await client.configureToday(enabled: false)
        XCTAssertEqual(settings.settings?.enabled, false)
        // A missing `enabled` means the default: on.
        let defaults = try JSONDecoder().decode(TodaySettingsResponse.self, from: Data(#"{"settings":{"userId":"u","topics":[],"updatedAt":"2026-10-26T00:00:00Z"}}"#.utf8))
        XCTAssertEqual(defaults.settings?.enabled, true)
    }
}

private final class RegionURLProtocol: URLProtocol, @unchecked Sendable {
    override class func canInit(with request: URLRequest) -> Bool { request.url?.host == "region.test" }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func stopLoading() {}
    override func startLoading() {
        var bytes = request.httpBody ?? Data()
        if let stream = request.httpBodyStream {
            stream.open(); defer { stream.close() }
            var buffer = [UInt8](repeating: 0, count: 4096)
            while stream.hasBytesAvailable { let n = stream.read(&buffer, maxLength: buffer.count); if n <= 0 { break }; bytes.append(buffer, count: n) }
        }
        let body = (try? JSONSerialization.jsonObject(with: bytes)) as? [String: Any] ?? [:]
        let valid: Bool; let response: String
        switch (request.httpMethod, request.url?.path) {
        case ("PATCH", "/instant/api/v1/profile"):
            valid = Set(body.keys) == ["languages", "locale", "localeAuto"] && body["languages"] as? [String] == ["zh-CN", "en-US"] && body["localeAuto"] as? Bool == false
            response = #"{"onboarded":true,"languages":["zh-CN","en-US"],"locale":"zh-CN","localeAuto":false,"timeZoneAuto":true}"#
        case ("PUT", "/instant/api/v1/today/settings"):
            // The name and city belong to the profile; Today settings carry only `enabled`, content and the client version.
            valid = Set(body.keys) == ["enabled", "briefClientVersion"] && body["enabled"] as? Bool == false
            response = #"{"settings":{"userId":"u","enabled":false,"topics":[],"briefClientVersion":3,"updatedAt":"2026-10-26T00:00:00Z"}}"#
        default: valid = false; response = ""
        }
        guard valid else { client?.urlProtocol(self, didFailWithError: InstantClientError.invalidResponse); return }
        client?.urlProtocol(self, didReceive: HTTPURLResponse(url: request.url!, statusCode: 200, httpVersion: "HTTP/1.1", headerFields: ["Content-Type": "application/json"])!, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: Data(response.utf8)); client?.urlProtocolDidFinishLoading(self)
    }
}
