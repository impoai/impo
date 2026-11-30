import SwiftUI

/// Authentication and profile setup are separate. A failed profile read is never
/// evidence that an authenticated account needs to sign in or repeat onboarding.
struct AccountSessionSnapshot: Equatable {
    var loaded: Bool
    var sessionID: String?
    var userID: String?
    var active: Bool
}

@MainActor @Observable
final class AccountAccessRecovery {
    enum Phase: Equatable {
        case loading, signedOut, restoring, needsSetup, ready
        case failed(String)
    }
    private(set) var phase: Phase = .loading
    private var snapshot: AccountSessionSnapshot?
    private var revision = 0

    func reconcile(
        _ next: AccountSessionSnapshot,
        retry: Bool = false,
        adopt: () async throws -> Bool,
        keptFamily: () -> Bool = { false },
        restore: () async throws -> Bool
    ) async {
        if next == snapshot {
            // Foreground events must not tear down a ready chat or an onboarding
            // form. An in-flight restore already has an owner.
            if !retry || phase == .ready || phase == .needsSetup || phase == .restoring { return }
        }
        revision += 1
        let operation = revision
        snapshot = next
        // No saved session means nothing to restore: sign-in shows at once, even while
        // the SDK is still loading (a fresh install has no cached client to wait for).
        guard next.sessionID != nil else { phase = .signedOut; return }
        guard next.loaded else { phase = .loading; return }
        guard next.active, next.userID != nil else {
            phase = .failed("Your sign-in could not be restored. Try again or sign out.")
            return
        }
        phase = .restoring
        do {
            let alreadyOnboarded = try await adopt()
            guard revision == operation else { return }
            try Task.checkCancellation()
            if alreadyOnboarded { phase = .ready; return }
            // Someone with only a Family whose Family was open at the last launch opens it at once from the kept state
            // (`needsSetup` with Family shows the Family); this launch's profile can only take it away, and a failed
            // read is no answer: the Family stays open and the profile is read again with the sync stream.
            let opensFamily = keptFamily()
            if opensFamily { phase = .needsSetup }
            let onboarded: Bool
            do { onboarded = try await restore() }
            catch where opensFamily && !(error is CancellationError) {
                ListeningDiagnostics.shared.error("auth.account_restore_failed", error)
                return
            }
            guard revision == operation else { return }
            try Task.checkCancellation()
            phase = onboarded ? .ready : .needsSetup
        } catch is CancellationError {
            if revision == operation { snapshot = nil }
        } catch {
            guard revision == operation else { return }
            ListeningDiagnostics.shared.error("auth.account_restore_failed", error)
            phase = .failed("Couldn't restore your account. Check your connection and try again.")
        }
    }

    func loadingFailed() {
        guard phase == .loading else { return }
        revision += 1
        snapshot = nil
        phase = .failed("Couldn't connect to sign-in services. Check your connection and try again.")
        ListeningDiagnostics.shared.record("auth.restore_timeout")
    }

    func completedSetup() { revision += 1; phase = .ready }
    func signedOut() { revision += 1; snapshot = nil; phase = .signedOut }
}

struct AccountAccessView: View {
    let phase: AccountAccessRecovery.Phase
    let retry: @MainActor () async -> Void
    let signOut: @MainActor () async throws -> Void
    @State private var busy = false
    @State private var signOutError: String?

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
                Button("Sign out") {
                    busy = true; signOutError = nil
                    Task {
                        do { try await signOut() }
                        catch { signOutError = "Couldn't sign out. Check your connection and try again." }
                        busy = false
                    }
                }.buttonStyle(TextButtonStyle()).disabled(busy)
                if let signOutError { Text(signOutError).foregroundStyle(InstantStyle.destructive) }
            } else {
                ProgressView()
                Text(phase == .restoring ? "Restoring your account…" : "Getting Impo ready…")
                    .font(AppFont.body).foregroundStyle(InstantStyle.muted)
            }
        }
        .padding(AppSpace.s6)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(InstantStyle.paper)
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
            await recovery.reconcile(session, adopt: { false }, restore: { throw URLError(.notConnectedToInternet) })
        }
    }
}
#endif
