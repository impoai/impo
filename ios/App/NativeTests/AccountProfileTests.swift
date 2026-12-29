import Foundation
import XCTest
import InstantClient
@testable import Instant

@MainActor
final class AccountProfileTests: XCTestCase {
    func testRewindUsesTheKeptPersonalPlanAcrossLaunches() throws {
        let suite = "AccountProfileTests.RewindPlan.\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        defaults.set(true, forKey: "instant.live")
        defaults.set("http://127.0.0.1:39201", forKey: "instant.backend")
        let model = AppModel(defaults: defaults, appliesLaunchServerOverrides: false)
        model.applyPlan(AccountPlan(tier: "pro"))
        XCTAssertFalse(model.personalRewindIsPro, "A space's contextual plan does not grant Personal Rewind Pro")
        let login = try XCTUnwrap(model.listeningAuthorizationID)
        model.applyPersonalPlan(AccountPlan(tier: "pro"), login: login)
        model.applyPlan(AccountPlan(tier: "free"))
        XCTAssertTrue(model.personalRewindIsPro)

        let reopened = AppModel(defaults: defaults, appliesLaunchServerOverrides: false)
        XCTAssertNil(reopened.personalPlan)
        XCTAssertTrue(reopened.personalRewindIsPro)
        reopened.backendURL = "http://127.0.0.1:39203"
        XCTAssertFalse(reopened.personalRewindIsPro)
    }

    func testReturningProfileRestoresAndPersistsAssistantSetup() async throws {
        let suite = "AccountProfileTests.\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [AccountProfileProtocol.self]
        let session = URLSession(configuration: config)
        addTeardownBlock { session.invalidateAndCancel() }
        let model = AppModel(defaults: defaults, session: session)
        addTeardownBlock { await model.drain() }
        model.useLiveBackend = true
        model.backendURL = "http://127.0.0.1:39201"
        let restored = try await model.restoreAccountProfile()
        XCTAssertTrue(restored)
        XCTAssertTrue(model.isOnboarded)
        XCTAssertEqual(model.assistantName, String(localized: "Impo"))
        XCTAssertEqual(model.switchLook.picture, .agent)
        XCTAssertEqual(model.displayName, "Alex")
        XCTAssertEqual(model.mode, "Power")
        XCTAssertEqual(model.personalPlan?.tier, "pro")
        XCTAssertEqual(model.personalSpeechInput, "gemini")
        XCTAssertEqual(model.modeAvailable, true)
        XCTAssertTrue(model.canSelectMode)
        await model.selectMode("Balanced")
        XCTAssertEqual(model.mode, "Balanced")
        XCTAssertEqual(model.modeAvailable, true)
        XCTAssertNil(model.modeError)
        let reopened = AppModel(defaults: defaults, session: session)
        addTeardownBlock { await reopened.drain() }
        XCTAssertTrue(reopened.isOnboarded)
        XCTAssertEqual(reopened.assistantName, String(localized: "Impo"))
        XCTAssertEqual(reopened.switchLook.picture, .agent)
        XCTAssertEqual(reopened.displayName, "Alex")
        XCTAssertEqual(reopened.mode, "Balanced")
        await model.region.settle()
    }

    func testModelChoicesConfirmTheOwnerProfileAndKeepSelectionOnFailure() async throws {
        let suite = "AccountProfileTests.Models.\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        defaults.set("clerk:current-owner", forKey: AppModel.accountOwnerKey)
        PowerModelProtocol.reset()
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [PowerModelProtocol.self]
        let session = URLSession(configuration: config)
        addTeardownBlock { session.invalidateAndCancel() }
        let model = AppModel(defaults: defaults, session: session)
        addTeardownBlock { await model.drain(); await model.region.settle() }
        model.useLiveBackend = true; model.backendURL = "http://127.0.0.1:39231"
        model.applyProfile(AccountProfile(onboarded: true, mode: "Power", plan: AccountPlan(tier: "pro"), languages: ["en-US"], locale: "en-US", localeAuto: false, timeZone: "UTC", timeZoneAuto: false))
        model.mode = "Power"
        XCTAssertEqual(model.assistantName, "Impo")
        await model.refreshModelCatalog()
        XCTAssertEqual(model.modelCatalog?.power.count, 2)
        await model.selectPowerModel("sol")
        XCTAssertEqual(model.agentModel, "sol")
        XCTAssertEqual(model.modelSummary, "Power · Sol")
        XCTAssertNil(model.modelCatalogError)
        PowerModelProtocol.fail = true
        await model.selectPowerModel(nil)
        XCTAssertEqual(model.agentModel, "sol", "a failed clear never changes the selected mark")
        XCTAssertNotNil(model.modelCatalogError)
        PowerModelProtocol.fail = false
        await model.selectPowerModel(nil)
        XCTAssertNil(model.agentModel)
        XCTAssertEqual(model.modelSummary, "Power · Sonnet")
        let patchCount = PowerModelProtocol.patches.count
        await model.selectPowerModel(nil)
        XCTAssertEqual(PowerModelProtocol.patches.count, patchCount)
        model.mode = "Balanced"
        await model.selectPowerModel("sol", adminChoice: true)
        XCTAssertEqual(model.mode, "Power")
        XCTAssertEqual(PowerModelProtocol.patches.last(where: { $0["model"] != nil }) as? [String: String], ["mode": "Power", "model": "sol"])
        model.applyProfile(AccountProfile(onboarded: true, mode: "Balanced", plan: AccountPlan(tier: "free"), languages: ["en-US"], locale: "en-US", localeAuto: false, timeZone: "UTC", timeZoneAuto: false))
        await model.selectPowerModel("sol")
        XCTAssertNotNil(model.paywall)
        XCTAssertFalse(model.modeBusy)
        model.adoptAccount("clerk:another-owner")
        XCTAssertNil(model.agentModel)
        XCTAssertNil(model.modelCatalog)
    }

    func testLegacyServerKeepsModesUnavailableAndDoesNotWriteThePreviewChoice() async throws {
        let suite = "AccountProfileTests.\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        defaults.set("Power", forKey: "instant.mode")
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [AccountProfileProtocol.self]
        let session = URLSession(configuration: config)
        addTeardownBlock { session.invalidateAndCancel() }
        let model = AppModel(defaults: defaults, session: session)
        addTeardownBlock { await model.drain() }
        model.useLiveBackend = true
        model.backendURL = "http://127.0.0.1:39203"
        await model.refreshMode()
        XCTAssertEqual(model.modeAvailable, false)
        XCTAssertFalse(model.canSelectMode)
        XCTAssertFalse(model.modeBusy)
        XCTAssertEqual(model.modeError, "Mode is not available for this account yet. Your current model stays active.")
        await model.selectMode("Balanced")
        XCTAssertEqual(model.mode, "Power")
        XCTAssertEqual(defaults.string(forKey: "instant.mode"), "Power")
        await model.region.settle()
    }

    func testUnavailableProfileDoesNotCompleteOnboarding() async throws {
        let suite = "AccountProfileTests.\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [AccountProfileProtocol.self]
        let session = URLSession(configuration: config)
        addTeardownBlock { session.invalidateAndCancel() }
        let model = AppModel(defaults: defaults, session: session)
        addTeardownBlock { await model.drain() }
        model.useLiveBackend = true
        model.backendURL = "http://127.0.0.1:39202"
        do {
            _ = try await model.restoreAccountProfile()
            XCTFail("A failed profile read must not be treated as unfinished onboarding")
        } catch { XCTAssertTrue(error is InstantAPIError) }
        XCTAssertFalse(model.isOnboarded)
        await model.refreshMode()
        XCTAssertNil(model.modeAvailable)
        XCTAssertTrue(model.canSelectMode)
        XCTAssertNotNil(model.modeError)
    }

    func testProfileLoadSyncsLanguageAndRegionOnceAndKeepsPendingEditsAcrossRelaunch() async throws {
        let suite = "AccountProfileTests.\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        RegionServer.reset()
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [RegionServer.self]
        let session = URLSession(configuration: config)
        addTeardownBlock { session.invalidateAndCancel() }
        let device = DeviceRegion(language: "zh-Hant-HK", locale: "en-GB", timeZone: "Asia/Hong_Kong")
        let model = AppModel(defaults: defaults, session: session)
        addTeardownBlock { await model.drain() }
        model.useLiveBackend = true
        model.backendURL = "http://127.0.0.1:39211"
        model.region.device = { device }
        let restored = try await model.restoreAccountProfile()
        XCTAssertTrue(restored)
        await model.region.settle()
        XCTAssertEqual(RegionServer.patches.count, 1)
        XCTAssertEqual(RegionServer.patches[0] as NSDictionary, ["languages": ["zh-TW"], "locale": "en-GB", "timeZone": "Asia/Hong_Kong"] as NSDictionary)
        XCTAssertEqual(model.region.languages, ["zh-TW"])
        XCTAssertEqual(model.region.timeZone, "Asia/Hong_Kong")

        // A profile that already matches this iPhone is not written again.
        let reloaded = await model.refreshProfile()
        XCTAssertTrue(reloaded)
        await model.region.settle()
        XCTAssertEqual(RegionServer.patches.count, 1)

        // Changing the primary keeps the other languages.
        model.region.toggleOther("en-US")
        await model.region.settle()
        XCTAssertEqual(RegionServer.patches.count, 2)
        model.region.choosePrimary("ja-JP")
        await model.region.settle()
        XCTAssertEqual(RegionServer.patches.count, 3)
        XCTAssertEqual(RegionServer.patches[2] as NSDictionary, ["languages": ["ja-JP", "en-US"]] as NSDictionary)

        // An edit made offline stays on the device and is sent after the next launch's profile load.
        RegionServer.offline = true
        model.region.chooseLocale("fr-FR")
        await model.region.settle()
        XCTAssertNotNil(model.region.error)
        XCTAssertEqual(model.region.locale, "fr-FR")
        XCTAssertEqual(model.region.confirmed?.locale, "en-GB", "The settings control keeps the saved value while a write is unconfirmed")
        XCTAssertFalse(model.region.localeAuto)
        RegionServer.offline = false
        let reopened = AppModel(defaults: defaults, session: session)
        addTeardownBlock { await reopened.drain() }
        reopened.useLiveBackend = true
        reopened.backendURL = "http://127.0.0.1:39211"
        reopened.region.device = { device }
        let relaunched = await reopened.refreshProfile()
        XCTAssertTrue(relaunched)
        XCTAssertEqual(reopened.region.locale, "fr-FR")
        await reopened.region.settle()
        XCTAssertEqual(RegionServer.patches.count, 4)
        XCTAssertEqual(RegionServer.patches[3] as NSDictionary, ["locale": "fr-FR", "localeAuto": false] as NSDictionary)
        XCTAssertNil(reopened.region.error)

        // Automatic goes back on with this iPhone's values.
        reopened.region.setTimeZoneAuto(false)
        await reopened.region.settle()
        XCTAssertEqual(RegionServer.patches.count, 5)
        XCTAssertEqual(RegionServer.patches[4] as NSDictionary, ["timeZone": "Asia/Hong_Kong", "timeZoneAuto": false] as NSDictionary)
        reopened.region.chooseLocale(nil)
        await reopened.region.settle()
        XCTAssertEqual(RegionServer.patches.count, 6)
        XCTAssertEqual(RegionServer.patches[5] as NSDictionary, ["locale": "en-GB", "localeAuto": true] as NSDictionary)
    }

    func testFailedProfileLookupIsUnknownAndWritesNothing() async throws {
        let suite = "AccountProfileTests.\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        RegionServer.reset(); RegionServer.offline = true
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [RegionServer.self]
        let session = URLSession(configuration: config)
        addTeardownBlock { session.invalidateAndCancel() }
        let model = AppModel(defaults: defaults, session: session)
        addTeardownBlock { await model.drain() }
        model.useLiveBackend = true
        model.backendURL = "http://127.0.0.1:39211"
        let loaded = await model.refreshProfile()
        XCTAssertFalse(loaded)
        XCTAssertFalse(model.region.loaded)
        XCTAssertNotNil(model.region.error)
        model.region.chooseLocale("fr-FR")
        await model.region.settle()
        XCTAssertTrue(RegionServer.patches.isEmpty)
        RegionServer.offline = false
    }
}

/// A profile endpoint that keeps what PATCH sends, like the API.
private final class RegionServer: URLProtocol, @unchecked Sendable {
    private static let lock = NSLock()
    nonisolated(unsafe) private static var profile: [String: Any] = [:]
    nonisolated(unsafe) private static var sent: [[String: Any]] = []
    nonisolated(unsafe) private static var isOffline = false
    static var patches: [[String: Any]] { lock.withLock { sent } }
    static var offline: Bool {
        get { lock.withLock { isOffline } }
        set { lock.withLock { isOffline = newValue } }
    }
    static func reset() {
        lock.withLock { profile = ["onboarded": true, "languages": [String](), "localeAuto": true, "timeZoneAuto": true]; sent = []; isOffline = false }
    }
    override class func canInit(with request: URLRequest) -> Bool { request.url?.port == 39211 }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func startLoading() {
        guard !Self.offline else { client?.urlProtocol(self, didFailWithError: URLError(.notConnectedToInternet)); return }
        var bytes = request.httpBody ?? Data()
        if let stream = request.httpBodyStream {
            stream.open(); defer { stream.close() }
            var buffer = [UInt8](repeating: 0, count: 4096)
            while stream.hasBytesAvailable { let n = stream.read(&buffer, maxLength: buffer.count); if n <= 0 { break }; bytes.append(buffer, count: n) }
        }
        let body = Self.lock.withLock { () -> Data in
            if request.httpMethod == "PATCH", let patch = (try? JSONSerialization.jsonObject(with: bytes)) as? [String: Any] {
                Self.sent.append(patch); Self.profile.merge(patch) { $1 }
            }
            return try! JSONSerialization.data(withJSONObject: Self.profile)
        }
        let response = HTTPURLResponse(url: request.url!, statusCode: 200, httpVersion: nil, headerFields: ["Content-Type": "application/json"])!
        client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: body)
        client?.urlProtocolDidFinishLoading(self)
    }
    override func stopLoading() {}
}

private final class AccountProfileProtocol: URLProtocol, @unchecked Sendable {
    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func startLoading() {
        let available = [39201, 39203].contains(request.url?.port ?? 0) && request.url?.path == "/api/v1/profile"
        let mode = request.httpMethod == "PATCH" ? "Balanced" : "Power"
        var body = available
            ? #"{"onboarded":true,"displayName":"Alex","assistantName":"Robin","avatarIndex":2,"mode":"\#(mode)","plan":{"tier":"pro"},"speechInput":"gemini","languages":["en-US"],"localeAuto":false,"timeZoneAuto":false}"#
            : #"{"error":{"code":"profile_unavailable","message":"Unavailable","retryable":true}}"#
        if request.url?.port == 39203 { body = #"{"onboarded":true,"assistantName":"Robin"}"# }
        let response = HTTPURLResponse(url: request.url!, statusCode: available ? 200 : 503, httpVersion: nil, headerFields: ["Content-Type": "application/json"])!
        client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: Data(body.utf8))
        client?.urlProtocolDidFinishLoading(self)
    }
    override func stopLoading() {}
}

private final class PowerModelProtocol: URLProtocol, @unchecked Sendable {
    nonisolated(unsafe) static var patches: [[String: Any]] = []
    nonisolated(unsafe) static var fail = false
    nonisolated(unsafe) static var selectedModel: String?
    nonisolated(unsafe) static var selectedMode = "Power"
    static func reset() { patches = []; fail = false; selectedModel = nil; selectedMode = "Power" }
    override class func canInit(with request: URLRequest) -> Bool { request.url?.port == 39231 }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func startLoading() {
        let models = #"[{"id":"sonnet","name":"Sonnet","maker":"anthropic"},{"id":"sol","name":"Sol","maker":"openai"}]"#
        var status = 200
        let body: String
        if request.url?.path == "/api/v1/models" {
            XCTAssertEqual(request.httpMethod, "GET")
            body = "{\"power\":\(models),\"catalog\":\(models),\"admin\":true}"
        } else if request.httpMethod == "PATCH" {
            var bytes = request.httpBody ?? Data()
            if let stream = request.httpBodyStream {
                stream.open(); defer { stream.close() }
                var buffer = [UInt8](repeating: 0, count: 2048)
                while stream.hasBytesAvailable {
                    let count = stream.read(&buffer, maxLength: buffer.count)
                    if count <= 0 { break }; bytes.append(buffer, count: count)
                }
            }
            let patch = (try? JSONSerialization.jsonObject(with: bytes)) as? [String: Any] ?? [:]
            Self.patches.append(patch)
            if Self.fail {
                status = 503; body = #"{"error":{"code":"unavailable","message":"Try again","retryable":true}}"#
            } else {
                if let mode = patch["mode"] as? String { Self.selectedMode = mode }
                if patch["model"] is NSNull { Self.selectedModel = nil }
                else if let model = patch["model"] as? String { Self.selectedModel = model }
                body = String(decoding: try! JSONSerialization.data(withJSONObject: ["onboarded": true, "mode": Self.selectedMode, "model": Self.selectedModel as Any? ?? NSNull(), "plan": ["tier": "pro"], "languages": ["en-US"], "locale": "en-US", "localeAuto": false, "timeZone": "UTC", "timeZoneAuto": false]), as: UTF8.self)
            }
        } else { status = 404; body = "{}" }
        client?.urlProtocol(self, didReceive: HTTPURLResponse(url: request.url!, statusCode: status, httpVersion: nil, headerFields: ["Content-Type": "application/json"])!, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: Data(body.utf8)); client?.urlProtocolDidFinishLoading(self)
    }
    override func stopLoading() {}
}
