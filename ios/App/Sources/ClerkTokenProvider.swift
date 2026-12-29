import Foundation
import ClerkKit
import InstantClient

/// Clerk's SDK owns token caching and refresh, as on Android (AuthController.tokenProvider).
/// A provider only binds a request to the account and login session it began with:
/// it checks that identity before and after asking the SDK and never judges expiry
/// against the device clock; the server rejects a stale token and the client refreshes.
struct ClerkTokenProvider: InstantTokenProvider {
    struct Identity: Equatable, Sendable {
        let userID: String
        let sessionID: String

        /// The account a token was issued to. Expiry is the server's to judge.
        init(jwt: String) throws {
            struct Claims: Decodable { let sub: String; let sid: String }
            let parts = jwt.split(separator: ".", omittingEmptySubsequences: false)
            guard parts.count == 3 else { throw ClerkTokenError.invalidToken }
            var payload = String(parts[1]).replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/")
            payload += String(repeating: "=", count: (4 - payload.count % 4) % 4)
            guard let data = Data(base64Encoded: payload), let claims = try? JSONDecoder().decode(Claims.self, from: data),
                  !claims.sub.isEmpty, !claims.sid.isEmpty else { throw ClerkTokenError.invalidToken }
            userID = claims.sub; sessionID = claims.sid
        }
        init(userID: String, sessionID: String) { self.userID = userID; self.sessionID = sessionID }
    }

    typealias Fetch = @MainActor @Sendable (_ skipCache: Bool) async throws -> String?
    private let identity: Identity?
    private let current: @MainActor @Sendable () -> Identity?
    private let fetch: Fetch

    /// Binds to the active account, or to nothing when `userID` names another account.
    @MainActor init(userID: String? = nil, current: @escaping @MainActor @Sendable () -> Identity? = ClerkTokenProvider.clerkIdentity,
                    fetch: @escaping Fetch = ClerkTokenProvider.clerkToken) {
        let active = current()
        self.init(identity: userID == nil || active?.userID == userID ? active : nil, current: current, fetch: fetch)
    }
    init(identity: Identity?, current: @escaping @MainActor @Sendable () -> Identity? = ClerkTokenProvider.clerkIdentity,
         fetch: @escaping Fetch = ClerkTokenProvider.clerkToken) {
        self.identity = identity; self.current = current; self.fetch = fetch
    }

    func token() async throws -> String { try await read(skipCache: false) }
    func refreshToken(rejectedToken: String) async throws -> String { try await read(skipCache: true) }

    @MainActor private func read(skipCache: Bool) async throws -> String {
        try Task.checkCancellation()
        guard let identity else { throw AuthTrace.notSignedIn("token.unbound") }
        guard current() == identity else { throw AuthTrace.notSignedIn("token.before", AuthTrace.compare(identity, current())) }
        guard let jwt = try await fetch(skipCache) else { throw ClerkTokenError.noToken }
        // The SDK may change sessions while the fetch is suspended. Never hand
        // one account's request a credential for another.
        guard current() == identity else { throw AuthTrace.notSignedIn("token.after", AuthTrace.compare(identity, current())) }
        let issued = try Identity(jwt: jwt)
        guard issued == identity else { throw AuthTrace.notSignedIn("token.jwt", AuthTrace.compare(identity, issued, prefix: "jwt")) }
        return jwt
    }

    @MainActor static func clerkIdentity() -> Identity? {
        guard ClerkConfig.isConfigured, let session = Clerk.shared.session, let user = Clerk.shared.user,
              !OfflineSignOut.shared.blocks(session.id) else { return nil }
        return Identity(userID: user.id, sessionID: session.id)
    }
    @MainActor static func clerkToken(skipCache: Bool) async throws -> String? {
        try await personalToken(
            session: { Clerk.shared.session.map { SessionState(id: $0.id, organizationID: $0.lastActiveOrganizationId) } },
            clearOrganization: {
                // The app log records the step, without ids or tokens.
                do { try await Clerk.shared.auth.setActive(sessionId: $0, organizationId: nil) } catch {
                    ListeningDiagnostics.shared.record("auth.clerk_organization_clear_failed", ["reason": (error as? ClerkAPIError)?.code ?? "other"])
                    throw error
                }
                ListeningDiagnostics.shared.record("auth.clerk_organization_cleared")
            },
            token: {
                // Read again: `Session` is a value, and clearing the organization replaces it.
                guard let session = Clerk.shared.session else { throw AuthTrace.notSignedIn("token.read") }
                return try await session.getToken(Session.GetTokenOptions(skipCache: skipCache))
            })
    }

    struct SessionState: Equatable, Sendable {
        let id: String
        let organizationID: String?
    }

    /// Impo never uses a Clerk active organization; the context is the `Impo-Owner` header (contracts/family.md, "Why a
    /// header, not Clerk's active organization"). Clerk still gives a new session one when the person signs in while in a
    /// Family, and the SDK names the cached one in every token request. Once that Family is dissolved, or the person
    /// leaves or is removed, Clerk answers each request 404 `organization_not_found_or_unauthorized` until the SDK
    /// reloads its client. So a session that names an organization is set to none first, by one request per session.
    @MainActor static func personalToken(session: @MainActor () -> SessionState?,
                                         clearOrganization: @escaping @MainActor (_ sessionID: String) async throws -> Void,
                                         token: @MainActor () async throws -> String?) async throws -> String? {
        guard let state = session() else { throw AuthTrace.notSignedIn("token.session") }
        if state.organizationID != nil {
            try await OrganizationClearing.run(sessionID: state.id, clearOrganization)
            guard session()?.id == state.id else { throw AuthTrace.notSignedIn("token.organization", ["sessionPresent": String(session() != nil)]) }
        }
        return try await token()
    }
}

/// Requests that start while a session's organization is being cleared wait for that one clear.
@MainActor private enum OrganizationClearing {
    static var running: (sessionID: String, task: Task<Void, Error>)?

    static func run(sessionID: String, _ clear: @escaping @MainActor (String) async throws -> Void) async throws {
        if let running, running.sessionID == sessionID { return try await running.task.value }
        let task = Task { @MainActor in try await clear(sessionID) }
        running = (sessionID, task)
        defer { if running?.task == task { running = nil } }
        try await task.value
    }
}

/// Says which check found no signed-in account, so a "not signed in" in the app log names its place. Records booleans and
/// states only, never ids or tokens.
@MainActor enum AuthTrace {
    static func notSignedIn(_ stage: String, _ fields: [String: String] = [:]) -> ClerkTokenError {
        var all = fields
        all["stage"] = stage
        if ClerkConfig.isConfigured {
            let client = Clerk.shared.client, session = Clerk.shared.session
            all["clientLoaded"] = String(client != nil)
            all["sessions"] = String(client?.sessions.count ?? 0)
            all["lastActiveSet"] = String(client?.lastActiveSessionId != nil)
            all["sessionPresent"] = String(session != nil)
            all["sessionStatus"] = session.map { "\($0.status)" } ?? "none"
            all["userPresent"] = String(Clerk.shared.user != nil)
            all["organizationSet"] = String(session?.lastActiveOrganizationId != nil)
        }
        ListeningDiagnostics.shared.record("auth.not_signed_in", all)
        return .notSignedIn
    }

    static func compare(_ expected: ClerkTokenProvider.Identity, _ actual: ClerkTokenProvider.Identity?, prefix: String = "current") -> [String: String] {
        [prefix + "Present": String(actual != nil), prefix + "UserMatches": String(actual?.userID == expected.userID),
         prefix + "SessionMatches": String(actual?.sessionID == expected.sessionID)]
    }
}

enum ClerkTokenError: Error {
    case notSignedIn
    case noToken
    case invalidToken
}
