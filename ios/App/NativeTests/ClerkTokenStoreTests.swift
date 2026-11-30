import Foundation
import XCTest
import InstantClient
@testable import Instant

@MainActor
final class ClerkTokenProviderTests: XCTestCase {
    private let alice = ClerkTokenProvider.Identity(userID: "alice", sessionID: "session-a")
    private let bob = ClerkTokenProvider.Identity(userID: "bob", sessionID: "session-b")

    func testReturnsSDKTokenWhateverItsExpiryLooksLikeOnThisDevice() async throws {
        // App Review 1.0 (175): a device clock ~50 s fast made every fresh 60 s token look expired.
        let fixture = TokenFixture(identity: alice)
        for exp in [-3600.0, 0, 5, 3600] {
            fixture.exp = Date().timeIntervalSince1970 + exp
            let token = try await fixture.provider().token()
            XCTAssertEqual(try ClerkTokenProvider.Identity(jwt: token), alice)
        }
    }

    func testRefreshAfterRejectionSkipsSDKCache() async throws {
        let fixture = TokenFixture(identity: alice)
        let provider = fixture.provider()
        let old = try await provider.token()
        _ = try await provider.refreshToken(rejectedToken: old)
        XCTAssertEqual(fixture.skipCache, [false, true])
    }

    func testAccountChangeDuringFetchIsNeverReturned() async throws {
        let fixture = TokenFixture(identity: alice)
        let provider = fixture.provider()
        fixture.onFetch = { fixture.identity = self.bob }
        do { _ = try await provider.token(); XCTFail("A token fetched across an account change must be discarded") } catch {}
        fixture.onFetch = nil
        do { _ = try await provider.token(); XCTFail("Alice's provider cannot adopt Bob's session") } catch {}
        let current = try await fixture.provider().token()
        XCTAssertEqual(try ClerkTokenProvider.Identity(jwt: current), bob)
    }

    func testSameUserNewSessionInvalidatesOldProvider() async throws {
        let fixture = TokenFixture(identity: alice)
        let old = fixture.provider()
        _ = try await old.token()
        fixture.identity = .init(userID: alice.userID, sessionID: "replacement-session")
        do { _ = try await old.token(); XCTFail("Old session must not be silently replaced") } catch {}
    }

    func testTokenForAnotherAccountIsRejected() async throws {
        let fixture = TokenFixture(identity: alice)
        fixture.issuedTo = bob
        do { _ = try await fixture.provider().token(); XCTFail("Wrong account must be rejected") } catch {}
    }

    func testARefusalNamesItsCheckInTheLogWithoutIDs() async throws {
        // iOS 273 admin check: "notSignedIn" alone could not say which check refused. The log names it, ids never.
        let mine = ClerkTokenProvider.Identity(userID: "user_trace_private", sessionID: "sess_trace_private")
        let fixture = TokenFixture(identity: mine)
        fixture.issuedTo = .init(userID: mine.userID, sessionID: "sess_trace_other")
        do { _ = try await fixture.provider().token(); XCTFail("A token for another session must be refused") } catch ClerkTokenError.notSignedIn {}
        let log = try await ListeningDiagnostics.shared.read()
        let row = try XCTUnwrap(log.split(separator: "\n").last { $0.contains("\"token.jwt\"") })
        XCTAssertTrue(row.contains("\"jwtUserMatches\":\"true\""), String(row))
        XCTAssertTrue(row.contains("\"jwtSessionMatches\":\"false\""), String(row))
        XCTAssertFalse(log.contains("trace_private") || log.contains("trace_other"), "No account or session id reaches the log")
    }

    func testProviderForAnotherUserIDHasNoIdentity() async throws {
        let fixture = TokenFixture(identity: alice)
        do { _ = try await fixture.provider(userID: bob.userID).token(); XCTFail("Bob's recordings cannot use Alice's session") } catch {}
        XCTAssertEqual(fixture.skipCache, [], "No token is requested for another account")
    }

    func testDelayedUploadUsesCurrentTokenForItsOwnerOnly() async throws {
        let fixture = TokenFixture(identity: alice)
        let old = try await fixture.provider().token()
        var request = URLRequest(url: URL(string: "https://test.invalid/api/v1/listening/batches")!)
        request.httpMethod = "POST"
        request.httpBody = Data("same immutable batch".utf8)
        request.allowsCellularAccess = false
        request.setValue("Bearer \(old)", forHTTPHeaderField: "Authorization")
        let fresh = try await ListeningBackgroundUpload.authorizeDelayedRequest(request, provider: fixture.provider(identity:))
        XCTAssertNotEqual(fresh.value(forHTTPHeaderField: "Authorization"), request.value(forHTTPHeaderField: "Authorization"))
        XCTAssertEqual(fresh.url, request.url)
        XCTAssertEqual(fresh.httpBody, request.httpBody)
        XCTAssertEqual(fresh.httpMethod, "POST")
        XCTAssertFalse(fresh.allowsCellularAccess)
        fixture.identity = bob
        do { _ = try await ListeningBackgroundUpload.authorizeDelayedRequest(request, provider: fixture.provider(identity:)); XCTFail("Cannot reauthorize another user's queued audio") } catch {}
    }

    // F12: a session that began while the person was in a Family names that organization; after a dissolve or leave,
    // Clerk refuses every token request that names it.
    func testSessionNamingAnOrganizationIsSetToNoneBeforeItsToken() async throws {
        let clerk = OrganizationFixture(organizationID: "org_dissolved")
        let token = try await clerk.token()
        XCTAssertEqual(token, "jwt-without-organization")
        XCTAssertEqual(clerk.events, ["clear session-a", "token"])
    }

    func testSessionWithoutOrganizationIsLeftAlone() async throws {
        let clerk = OrganizationFixture(organizationID: nil)
        _ = try await clerk.token()
        XCTAssertEqual(clerk.events, ["token"])
    }

    func testConcurrentRequestsClearTheOrganizationOnce() async throws {
        let clerk = OrganizationFixture(organizationID: "org_dissolved")
        clerk.holdClear = true
        let first = Task { try await clerk.token() }
        let second = Task { try await clerk.token() }
        while clerk.reads < 2 { await Task.yield() }
        clerk.releaseClear()
        let tokens = try await [first.value, second.value]
        XCTAssertEqual(tokens, ["jwt-without-organization", "jwt-without-organization"])
        XCTAssertEqual(clerk.events, ["clear session-a", "token", "token"])
    }

    func testFailedClearAsksForNoTokenAndTheNextRequestClearsAgain() async throws {
        let clerk = OrganizationFixture(organizationID: "org_dissolved")
        clerk.clearFails = true
        do { _ = try await clerk.token(); XCTFail("A token request must not name the stale organization") } catch {}
        XCTAssertEqual(clerk.events, ["clear session-a"])
        clerk.clearFails = false
        _ = try await clerk.token()
        XCTAssertEqual(clerk.events, ["clear session-a", "clear session-a", "token"])
    }
}

/// Clerk as the F12 experiment saw it: a token request that names a deleted organization answers 404, and setting the
/// session to no organization makes the next one succeed.
@MainActor
private final class OrganizationFixture {
    struct OrganizationNotFound: Error {}
    struct ClearFailed: Error {}
    var organizationID: String?
    var events: [String] = []
    var reads = 0
    var holdClear = false
    var clearFails = false
    private var released = false
    private var gate: CheckedContinuation<Void, Never>?
    init(organizationID: String?) { self.organizationID = organizationID }

    func releaseClear() { released = true; gate?.resume(); gate = nil }
    func token() async throws -> String? {
        try await ClerkTokenProvider.personalToken(
            session: { self.reads += 1; return .init(id: "session-a", organizationID: self.organizationID) },
            clearOrganization: { sessionID in
                self.events.append("clear \(sessionID)")
                if self.holdClear, !self.released { await withCheckedContinuation { self.gate = $0 } }
                if self.clearFails { throw ClearFailed() }
                self.organizationID = nil
            },
            token: {
                self.events.append("token")
                guard self.organizationID == nil else { throw OrganizationNotFound() }
                return "jwt-without-organization"
            })
    }
}

@MainActor
private final class TokenFixture {
    var identity: ClerkTokenProvider.Identity?
    var issuedTo: ClerkTokenProvider.Identity?
    var exp = Date().timeIntervalSince1970 + 60
    var skipCache: [Bool] = []
    var onFetch: (() -> Void)?
    init(identity: ClerkTokenProvider.Identity) { self.identity = identity }

    func provider(userID: String? = nil) -> ClerkTokenProvider {
        ClerkTokenProvider(userID: userID, current: { self.identity }, fetch: { try self.fetch($0) })
    }
    func provider(identity: ClerkTokenProvider.Identity) -> ClerkTokenProvider {
        ClerkTokenProvider(identity: identity, current: { self.identity }, fetch: { try self.fetch($0) })
    }
    private func fetch(_ skip: Bool) throws -> String? {
        skipCache.append(skip)
        onFetch?()
        guard let owner = issuedTo ?? identity else { return nil }
        let data = try JSONSerialization.data(withJSONObject: ["sub":owner.userID, "sid":owner.sessionID, "exp":exp, "serial":skipCache.count])
        let payload = data.base64EncodedString().replacingOccurrences(of: "+", with: "-").replacingOccurrences(of: "/", with: "_").replacingOccurrences(of: "=", with: "")
        return "header.\(payload).signature"
    }
}
