import Foundation
import XCTest
import InstantClient
@testable import Instant

/// Profile links and research on the app model (contracts/client-protocol.md, Profile links and research).
@MainActor
final class ProfileLinksModelTests: XCTestCase {
    private func makeModel(_ defaults: UserDefaults) -> (AppModel, URLSession) {
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [LinksServer.self]
        let session = URLSession(configuration: config)
        // Blocks run last first: every model's work ends before the session closes.
        addTeardownBlock { session.invalidateAndCancel() }
        let model = AppModel(defaults: defaults, session: session)
        addTeardownBlock { await model.drain(); await model.region.settle() }
        model.useLiveBackend = true
        model.backendURL = "http://127.0.0.1:39221"
        return (model, session)
    }

    func testSettingsLinksKeepTheirSavedValueOnRejectedOrOfflineWrites() async throws {
        let suite = "ProfileLinksModelTests.Confirmed.\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        LinksServer.reset()
        let (model, _) = makeModel(defaults)
        _ = try await model.restoreAccountProfile()
        await model.region.settle()
        var initial = ProfileLinks(); initial[.github] = "octocat"
        let saved = await model.saveProfileLinks(initial, confirmed: true)
        XCTAssertEqual(saved, .saved)
        await model.region.settle()
        var draft = ProfileLinks(); draft[.github] = "different"
        LinksServer.rejectNext = "Synthetic refusal"
        let rejected = await model.saveProfileLinks(draft, confirmed: true)
        XCTAssertEqual(rejected, .rejected("Synthetic refusal"))
        XCTAssertEqual(model.profileLinks, initial)
        LinksServer.offline = true
        let offline = await model.saveProfileLinks(draft, confirmed: true)
        XCTAssertEqual(offline, .unavailable)
        XCTAssertEqual(model.profileLinks, initial)
        LinksServer.offline = false
    }

    func testSavingLinksPatchesTheAccountAndReadsResearchUntilItCompletes() async throws {
        let suite = "ProfileLinksModelTests.\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        LinksServer.reset()
        let (model, session) = makeModel(defaults)
        let restored = try await model.restoreAccountProfile()
        XCTAssertTrue(restored)
        XCTAssertTrue(model.profileLinks.isEmpty)
        XCTAssertEqual(model.profileResearch?.status, ProfileResearch.Status.none)

        var links = ProfileLinks()
        links[.github] = "octocat"; links[.phone] = ""
        let result = await model.saveProfileLinks(links)
        XCTAssertEqual(result, .saved)
        // The region sync may have written the device locale first; the links travel in their own patch.
        let sent = try XCTUnwrap(LinksServer.patches.compactMap { $0["links"] as? [String: Any] }.first)
        XCTAssertEqual(sent["github"] as? String, "octocat")
        XCTAssertTrue(sent["phone"] is NSNull, "a cleared field is sent as null so the server clears it")
        XCTAssertEqual(model.profileLinks.github, "octocat")
        XCTAssertEqual(model.profileResearch?.status, .pending)
        // The research is followed until the server reports it complete; the suggestions become first requests.
        LinksServer.research = ["status": "completed", "found": true, "headline": "You build tools", "summary": "You maintain a CLI.",
                                "facts": [["text": "Maintains a CLI"]], "suggestions": [["title": "Plan a release", "body": "Ships monthly", "prompt": "Help me plan my next release."]], "sources": []]
        await model.refreshProfileResearch()
        XCTAssertEqual(model.profileResearch?.status, .completed)
        XCTAssertEqual(model.profileResearch?.suggestions.first?.prompt, "Help me plan my next release.")
        // Links survive a relaunch on this device and are restored from the account.
        let reopened = AppModel(defaults: defaults, session: session)
        addTeardownBlock { await reopened.drain() }
        XCTAssertEqual(reopened.profileLinks.github, "octocat")

        // A rejected link stays on the form; the account keeps what it had.
        LinksServer.rejectNext = "github must be a GitHub username"
        var bad = ProfileLinks(); bad[.github] = "not a user"
        let rejected = await model.saveProfileLinks(bad)
        XCTAssertEqual(rejected, .rejected("github must be a GitHub username"))
    }

    func testPersonalSetupAgreesToAIAndOpensChatInOneWrite() async throws {
        let suite = "ProfileLinksModelTests.\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        LinksServer.reset()
        let (model, _) = makeModel(defaults)

        try await model.completeOnboarding(allowAI: true)

        let patch = try XCTUnwrap(LinksServer.patches.first { $0["onboarded"] as? Bool == true })
        XCTAssertEqual(patch["aiConsent"] as? Bool, true)
        XCTAssertEqual(patch["linksPrompted"] as? Bool, true)
        XCTAssertNil(patch["links"])
        XCTAssertNil(patch["assistantName"])
        XCTAssertNil(patch["avatarIndex"])
        XCTAssertTrue(model.isOnboarded)
        XCTAssertTrue(model.phonePromptClosed)
        XCTAssertFalse(model.needsLinksPrompt)
    }
}

extension ProfileLinksModelTests {
    func testAnExistingAccountIsAskedOnceAndNotNowIsRememberedOnTheAccount() async throws {
        let suite = "ProfileLinksModelTests.\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        LinksServer.reset(); LinksServer.promptedFlag = false
        let (model, session) = makeModel(defaults)
        XCTAssertFalse(model.needsLinksPrompt, "unknown until the profile loads")
        let restored = try await model.restoreAccountProfile()
        XCTAssertTrue(restored)
        XCTAssertTrue(model.needsLinksPrompt)
        model.skipLinksPrompt()
        XCTAssertFalse(model.needsLinksPrompt)
        try await Task.sleep(for: .milliseconds(300))
        XCTAssertEqual(LinksServer.patches.last?["linksPrompted"] as? Bool, true)
        // Another device reads the answered flag and never asks.
        let other = AppModel(defaults: try XCTUnwrap(UserDefaults(suiteName: suite + ".other")), session: session)
        addTeardownBlock { await other.drain() }
        other.useLiveBackend = true; other.backendURL = "http://127.0.0.1:39221"
        _ = try await other.restoreAccountProfile()
        XCTAssertFalse(other.needsLinksPrompt)
        // An older server without the flag never prompts.
        LinksServer.promptedFlag = nil
        let legacy = AppModel(defaults: try XCTUnwrap(UserDefaults(suiteName: suite + ".legacy")), session: session)
        addTeardownBlock { await legacy.drain() }
        legacy.useLiveBackend = true; legacy.backendURL = "http://127.0.0.1:39221"
        _ = try await legacy.restoreAccountProfile()
        XCTAssertFalse(legacy.needsLinksPrompt)
    }
}

extension ProfileLinksModelTests {
    func testTheNameTravelsWithTheLinksInOneProfilePatch() async throws {
        let suite = "ProfileLinksModelTests.\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        LinksServer.reset()
        let (model, _) = makeModel(defaults)
        _ = try await model.restoreAccountProfile()
        // An empty name changes nothing.
        await model.saveDisplayName("   ")
        XCTAssertFalse(LinksServer.patches.contains { $0["displayName"] != nil })
        XCTAssertEqual(model.displayName, "")
        var links = ProfileLinks(); links[.github] = "ada"
        _ = await model.saveProfileLinks(links, name: "  Ada Lovelace  ")
        XCTAssertEqual(model.displayName, "Ada Lovelace")
        XCTAssertEqual(defaults.string(forKey: "instant.displayName"), "Ada Lovelace")
        let patch = try XCTUnwrap(LinksServer.patches.last)
        XCTAssertEqual(patch["displayName"] as? String, "Ada Lovelace", "research reads the name when the links are saved")
        XCTAssertEqual((patch["links"] as? [String: Any])?["github"] as? String, "ada")
        // A name alone is a profile write too; Brief settings never carry it.
        await model.saveDisplayName("Ada")
        XCTAssertEqual(LinksServer.patches.last?["displayName"] as? String, "Ada")
        XCTAssertFalse(LinksServer.writes.contains { $0.hasSuffix("/today/settings") }, "\(LinksServer.writes)")
    }
}

/// A profile endpoint with research: PATCH keeps the links and makes a pending run.
private final class LinksServer: URLProtocol, @unchecked Sendable {
    private static let lock = NSLock()
    nonisolated(unsafe) private static var profile: [String: Any] = [:]
    nonisolated(unsafe) private static var sent: [[String: Any]] = []
    nonisolated(unsafe) private static var researchState: [String: Any] = ["status": "none"]
    nonisolated(unsafe) private static var isOffline = false
    nonisolated(unsafe) private static var writeLog: [String] = []
    nonisolated(unsafe) private static var rejection: String?
    /// The server's `linksPrompted`; nil leaves it out, like an older server.
    nonisolated(unsafe) private static var prompted: Bool? = true
    static var promptedFlag: Bool? { get { lock.withLock { prompted } } set { lock.withLock { prompted = newValue } } }
    static var patches: [[String: Any]] { lock.withLock { sent } }
    /// "METHOD /path" of every write, in order.
    static var writes: [String] { lock.withLock { writeLog } }
    /// Every display name sent to Brief settings.
    static var offline: Bool { get { lock.withLock { isOffline } } set { lock.withLock { isOffline = newValue } } }
    static var research: [String: Any] { get { lock.withLock { researchState } } set { lock.withLock { researchState = newValue } } }
    static var rejectNext: String? { get { lock.withLock { rejection } } set { lock.withLock { rejection = newValue } } }
    static func reset() {
        lock.withLock { profile = ["onboarded": true, "languages": ["en-US"], "localeAuto": true, "timeZoneAuto": true, "links": [String: Any]()]; sent = []; isOffline = false; researchState = ["status": "none"]; rejection = nil; prompted = true; writeLog = [] }
    }
    override class func canInit(with request: URLRequest) -> Bool { request.url?.port == 39221 }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func startLoading() {
        guard !Self.offline else { client?.urlProtocol(self, didFailWithError: URLError(.notConnectedToInternet)); return }
        var bytes = request.httpBody ?? Data()
        if let stream = request.httpBodyStream {
            stream.open(); defer { stream.close() }
            var buffer = [UInt8](repeating: 0, count: 4096)
            while stream.hasBytesAvailable { let n = stream.read(&buffer, maxLength: buffer.count); if n <= 0 { break }; bytes.append(buffer, count: n) }
        }
        let path = request.url?.path ?? ""
        var status = 200
        let body: Data = Self.lock.withLock {
            if path.hasSuffix("/profile/research") { return try! JSONSerialization.data(withJSONObject: Self.researchState) }
            if request.httpMethod != "GET" { Self.writeLog.append("\(request.httpMethod ?? "") \(path)") }
            if path.hasSuffix("/today/settings") {
                return try! JSONSerialization.data(withJSONObject: ["settings": ["enabled": true]])
            }
            if request.httpMethod == "PATCH", let patch = (try? JSONSerialization.jsonObject(with: bytes)) as? [String: Any] {
                if let message = Self.rejection {
                    Self.rejection = nil; status = 400
                    return try! JSONSerialization.data(withJSONObject: ["error": ["code": "invalid_request", "message": message, "retryable": false]])
                }
                Self.sent.append(patch)
                var merged = patch
                if let links = patch["links"] as? [String: Any] {
                    let kept = links.filter { !($0.value is NSNull) && !(($0.value as? String)?.isEmpty ?? true) }
                    merged["links"] = kept
                    if !kept.isEmpty { Self.researchState = ["status": "pending", "requestedAt": "2026-10-19T10:00:00Z"]; Self.prompted = true }
                }
                if patch["linksPrompted"] as? Bool == true { Self.prompted = true }
                Self.profile.merge(merged) { $1 }
            }
            var view = Self.profile
            view.removeValue(forKey: "linksPrompted")
            if let prompted = Self.prompted { view["linksPrompted"] = prompted }
            return try! JSONSerialization.data(withJSONObject: view)
        }
        let response = HTTPURLResponse(url: request.url!, statusCode: status, httpVersion: nil, headerFields: ["Content-Type": "application/json"])!
        client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: body)
        client?.urlProtocolDidFinishLoading(self)
    }
    override func stopLoading() {}
}
