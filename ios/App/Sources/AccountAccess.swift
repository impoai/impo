import SwiftUI
import ClerkKit
import InstantClient

/// Authentication and profile setup are separate. A failed profile read is never
/// evidence that an authenticated account needs to sign in or repeat onboarding.
struct AccountSessionSnapshot: Equatable {
    var loaded: Bool
    var sessionID: String?
    var userID: String?
    var active: Bool

    func keptIdentity(matching owner: String?) -> String? {
        guard active, sessionID != nil, let userID, owner == "clerk:" + userID else { return nil }
        return owner
    }
}

struct PendingAccountSignOut: Codable, Equatable, Identifiable {
    var id = UUID()
    let endpoint: URL?
    let sessionID: String?
    let userID: String?
    let localIdentity: Bool
    var sessions: Set<String>
    var push: PushSignOutRegistration?
    var revokeWatch: Bool
    var photos: PhotoLifeSignOutWithdrawal?

    var finished: Bool { sessions.isEmpty && push == nil && !revokeWatch && photos == nil }
    var canRetry: Bool { !sessions.isEmpty || (localIdentity && !finished) }

    mutating func ended(_ id: String) {
        sessions.remove(id)
        if id == sessionID { revokeWatch = false; photos = nil }
    }
}

struct AccountSignOutCleanup: Codable, Equatable {
    let scope: String?
}

struct AccountSignOutJournal: Codable, Equatable {
    var signedOutSessions: Set<String> = []
    var pending: [PendingAccountSignOut] = []
    var localCleanup: AccountSignOutCleanup?

    mutating func append(_ work: PendingAccountSignOut) {
        signedOutSessions.formUnion(work.sessions)
        if !work.finished { pending.append(work) }
    }

    mutating func replacePush(installationID: String, endpoint: URL, revision: Int) {
        for index in pending.indices where pending[index].endpoint == endpoint {
            if let push = pending[index].push, push.installationID == installationID, push.revision < revision {
                pending[index].push = nil
            }
        }
        pending.removeAll(where: \.finished)
    }
}

@MainActor @Observable final class OfflineSignOut {
    static let shared = OfflineSignOut()
    private static let key = "impo.account.signOut"
    private var journal: AccountSignOutJournal
    @ObservationIgnored private let defaults: UserDefaults
    @ObservationIgnored private var running: Task<Void, Never>?
    @ObservationIgnored private let network: URLSession

    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
        journal = defaults.data(forKey: Self.key).flatMap { try? JSONDecoder().decode(AccountSignOutJournal.self, from: $0) } ?? AccountSignOutJournal()
        let config = URLSessionConfiguration.ephemeral
        config.timeoutIntervalForRequest = 5
        config.timeoutIntervalForResource = 8
        network = URLSession(configuration: config)
    }

    var hasPendingWork: Bool { journal.pending.contains(where: \.canRetry) }
    var localCleanup: AccountSignOutCleanup? { journal.localCleanup }

    func blocks(_ id: String) -> Bool { journal.signedOutSessions.contains(id) }

    func record(_ work: PendingAccountSignOut, scope: String?) {
        journal.localCleanup = AccountSignOutCleanup(scope: scope)
        journal.append(work)
        persist()
    }

    func finishedLocalCleanup() {
        journal.localCleanup = nil
        persist()
    }

    func retryRestoredSessions(_ sessions: Set<String>) {
        let alreadyPending = journal.pending.reduce(into: Set<String>()) { $0.formUnion($1.sessions) }
        var restored = sessions.intersection(journal.signedOutSessions).subtracting(alreadyPending)
        guard !restored.isEmpty else { return }
        for index in journal.pending.indices {
            if let id = journal.pending[index].sessionID, restored.remove(id) != nil { journal.pending[index].sessions.insert(id) }
        }
        if !restored.isEmpty {
            journal.append(PendingAccountSignOut(endpoint: nil, sessionID: nil, userID: nil, localIdentity: false,
                                                  sessions: restored, push: nil, revokeWatch: false, photos: nil))
        }
        persist()
    }

    func replacedPush(installationID: String, scope: String, revision: Int) {
        guard !journal.pending.isEmpty, let address = scope.split(separator: "|", maxSplits: 1).first,
              let endpoint = URL(string: String(address)) else { return }
        journal.replacePush(installationID: installationID, endpoint: endpoint, revision: revision)
        persist()
    }

    func flush() async {
        if let running { await running.value; return }
        guard hasPendingWork else { return }
        let task = Task { await self.advancePending() }
        running = task
        await task.value
        running = nil
    }

    func prepareSignIn() async throws {
        guard ClerkConfig.isConfigured else { return }
        try await AppModel.loadClerkIfNeeded()
        guard Clerk.shared.client?.activeSessions.contains(where: { blocks($0.id) }) == true else { return }
        await flush()
        try Task.checkCancellation()
        for session in Clerk.shared.client?.activeSessions ?? [] where blocks(session.id) {
            try await endSession(session.id)
            for id in journal.pending.map(\.id) { update(id) { $0.ended(session.id) } }
        }
    }

    private func advancePending() async {
        for work in journal.pending where work.canRetry {
            if ClerkConfig.isConfigured, !work.sessions.isEmpty, !Clerk.shared.isLoaded {
                do { try await AppModel.loadClerkIfNeeded() } catch { continue }
            }
            if let client = client(for: work) {
                if let push = work.push {
                    do {
                        try await PushNotifications.shared.revoke(push, using: client)
                        update(work.id) { $0.push = nil }
                    } catch {
                        guard AccountAccessRecovery.isRefusal(error) else { continue }
                    }
                }
                if work.revokeWatch {
                    _ = try? await client.revokeDeviceCredentials(device: "watch")
                    update(work.id) { $0.revokeWatch = false }
                }
                if let photos = work.photos {
                    await photos.send(using: client)
                    update(work.id) { $0.photos = nil }
                }
            } else {
                if ClerkConfig.isConfigured, retainedSession(work)?.status == .active, work.endpoint != nil {
                    _ = try? await Clerk.shared.refreshClient()
                    continue
                }
                update(work.id) { $0.revokeWatch = false; $0.photos = nil }
            }
            guard ClerkConfig.isConfigured else { continue }
            for id in work.sessions {
                do {
                    try await endSession(id)
                    update(work.id) { $0.ended(id) }
                } catch { continue }
            }
        }
    }

    private func sessionFor(_ work: PendingAccountSignOut) -> Session? {
        guard let session = retainedSession(work), session.status == .active, let user = session.user,
              work.userID == nil || user.id == work.userID else { return nil }
        return session
    }

    private func retainedSession(_ work: PendingAccountSignOut) -> Session? {
        guard ClerkConfig.isConfigured, let id = work.sessionID else { return nil }
        return Clerk.shared.session?.id == id ? Clerk.shared.session : Clerk.shared.client?.sessions.first { $0.id == id }
    }

    private func client(for work: PendingAccountSignOut) -> InstantClient? {
        guard let endpoint = work.endpoint else { return nil }
        #if DEBUG
        if work.localIdentity, WatchQuestionAccount.isLocalHost(endpoint.host ?? "") {
            return InstantClient(baseURL: endpoint, bearerToken: AppModel.liveIdentity, session: network)
        }
        #endif
        if let session = sessionFor(work), let user = session.user {
            let identity = ClerkTokenProvider.Identity(userID: user.id, sessionID: session.id)
            let provider = ClerkTokenProvider(identity: identity, current: { [weak self] in
                self?.sessionFor(work).flatMap { session in session.user.map { .init(userID: $0.id, sessionID: session.id) } }
            }, fetch: { [weak self] skipCache in
                guard let session = self?.sessionFor(work) else { throw ClerkTokenError.notSignedIn }
                if Clerk.shared.session?.id == session.id { return try await ClerkTokenProvider.clerkToken(skipCache: skipCache) }
                return try await session.getToken(Session.GetTokenOptions(skipCache: skipCache))
            })
            return InstantClient(baseURL: endpoint, tokenProvider: provider, session: network)
        }
        return nil
    }

    private func endSession(_ id: String) async throws {
        do { try await Clerk.shared.auth.signOut(sessionId: id) }
        catch let error as ClerkAPIError where AccountAccessRecovery.isRefusal(error) || error.code == "resource_not_found" {
            let client = try await Clerk.shared.refreshClient()
            if client?.activeSessions.contains(where: { $0.id == id }) == true { throw error }
        }
    }

    private func update(_ id: UUID, _ change: (inout PendingAccountSignOut) -> Void) {
        guard let index = journal.pending.firstIndex(where: { $0.id == id }) else { return }
        change(&journal.pending[index])
        journal.pending.removeAll(where: \.finished)
        persist()
    }

    private func persist() { defaults.set(try? JSONEncoder().encode(journal), forKey: Self.key) }
}

@MainActor @Observable
final class AccountAccessRecovery {
    enum Phase: Equatable {
        case loading, signedOut, restoring, reconnecting, needsSetup, ready
        case failed(String)
    }
    private(set) var phase: Phase = .loading
    private var snapshot: AccountSessionSnapshot?
    private var revision = 0
    private var restoring = false

    var refused: Bool { if case .failed = phase { true } else { false } }
    var isRecovering: Bool { phase == .loading || phase == .restoring || phase == .reconnecting }

    func reconcile(
        _ next: AccountSessionSnapshot,
        retry: Bool = false,
        adopt: () async throws -> Bool,
        restore: () async throws -> Bool
    ) async {
        if next == snapshot {
            // Foreground events must not tear down a ready chat or an onboarding
            // form. An in-flight restore already has an owner.
            if !retry || phase == .ready || phase == .needsSetup || restoring { return }
        }
        revision += 1
        let operation = revision
        let lostSession = next.loaded && next.sessionID == nil && snapshot?.sessionID != nil
        snapshot = next
        restoring = false
        // No saved session means nothing to restore: sign-in shows at once, even while
        // the SDK is still loading (a fresh install has no cached client to wait for).
        guard next.sessionID != nil else {
            if lostSession {
                phase = .failed(String(localized: "Your sign-in could not be restored. Try again or sign out."))
            } else if !refused || retry { phase = .signedOut }
            return
        }
        guard next.loaded else { phase = .reconnecting; return }
        guard next.active else {
            phase = .failed(String(localized: "Your sign-in could not be restored. Try again or sign out."))
            return
        }
        guard next.userID != nil else { phase = .reconnecting; return }
        if phase != .reconnecting { phase = .restoring }
        restoring = true
        defer { if revision == operation { restoring = false } }
        do {
            let alreadyOnboarded = try await adopt()
            guard revision == operation else { return }
            try Task.checkCancellation()
            if alreadyOnboarded { phase = .ready; return }
            let onboarded = try await restore()
            guard revision == operation else { return }
            try Task.checkCancellation()
            phase = onboarded ? .ready : .needsSetup
        } catch is CancellationError {
            if revision == operation {
                snapshot = nil
                phase = .reconnecting
            }
        } catch {
            guard revision == operation else { return }
            ListeningDiagnostics.shared.error("auth.account_restore_failed", error)
            phase = Self.isRefusal(error)
                ? .failed(String(localized: "Your sign-in could not be restored. Try again or sign out."))
                : .reconnecting
        }
    }

    func bootstrapRefused(_ error: any Error, for session: AccountSessionSnapshot) {
        guard snapshot == session, phase == .reconnecting, Self.isRefusal(error) else { return }
        revision += 1
        restoring = false
        phase = .failed(String(localized: "Your sign-in could not be restored. Try again or sign out."))
    }

    static func isRefusal(_ error: any Error) -> Bool {
        if let api = error as? InstantAPIError { return api.statusCode == 401 || api.code == "account_deleted" }
        if case .unexpectedHTTPStatus(401)? = error as? InstantClientError { return true }
        if let clerk = error as? ClerkAPIError {
            return ["authentication_invalid", "signed_out", "session_not_found", "session_revoked", "session_expired", "session_token_invalid"].contains(clerk.code)
        }
        let underlying = error as NSError
        return underlying.domain == "Impo" && underlying.code == 410
    }

    func completedSetup() { revision += 1; restoring = false; phase = .ready }
    func signedOut() { revision += 1; restoring = false; snapshot = nil; phase = .signedOut }
}

struct AccountAccessView: View {
    let phase: AccountAccessRecovery.Phase
    let retry: @MainActor () async -> Void
    let signOut: @MainActor () -> Void
    @State private var busy = false

    var body: some View {
        VStack(spacing: AppSpace.s5) {
            if case .failed(let message) = phase {
                Text("Restore your account").font(AppFont.h1)
                Text(message).font(AppFont.body).foregroundStyle(InstantStyle.muted)
                    .multilineTextAlignment(.center)
                Button("Try again") {
                    busy = true
                    Task { await retry(); busy = false }
                }.buttonStyle(PrimaryButtonStyle()).disabled(busy)
                Button("Sign out", action: signOut).buttonStyle(TextButtonStyle()).disabled(busy)
            } else {
                ProgressView()
                Text(status).font(AppFont.body).foregroundStyle(InstantStyle.muted)
            }
        }
        .padding(AppSpace.s6)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(InstantStyle.paper)
    }

    private var status: String {
        switch phase {
        case .restoring: String(localized: "Restoring your account…")
        case .reconnecting: String(localized: "Reconnecting…")
        default: String(localized: "Getting Impo ready…")
        }
    }
}

#if DEBUG
/// Manual Simulator review of the production recovery view, without a real account.
struct AccountAccessFixture: View {
    @State private var recovery = AccountAccessRecovery()
    private let session = AccountSessionSnapshot(loaded: true, sessionID: "fixture", userID: "fixture", active: true)

    var body: some View {
        Group {
            if recovery.phase == .ready {
                Text("Account restored").font(AppFont.h1)
            } else if recovery.phase == .signedOut {
                Text("Signed out").font(AppFont.h1)
            } else {
                AccountAccessView(phase: recovery.phase, retry: {
                    await recovery.reconcile(session, retry: true, adopt: { false }, restore: { true })
                }, signOut: { recovery.signedOut() })
            }
        }
        .task {
            await recovery.reconcile(session, adopt: { false }, restore: {
                throw InstantClientError.unexpectedHTTPStatus(401)
            })
        }
    }
}
#endif
