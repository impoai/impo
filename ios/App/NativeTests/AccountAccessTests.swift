import XCTest
@testable import Instant

@MainActor
final class AccountAccessTests: XCTestCase {
    private let signedIn = AccountSessionSnapshot(loaded: true, sessionID: "session_A", userID: "user_A", active: true)
    private let signedOut = AccountSessionSnapshot(loaded: true, active: false)

    func testDelayedSDKRestorationReplacesSignInWithTheExistingAccount() async {
        let recovery = AccountAccessRecovery()
        await recovery.reconcile(signedOut, adopt: { XCTFail(); return false }, restore: { XCTFail(); return false })
        XCTAssertEqual(recovery.phase, .signedOut)
        var adopted = false
        await recovery.reconcile(signedIn, adopt: { adopted = true; return false }, restore: {
            XCTAssertTrue(adopted)
            return true
        })
        XCTAssertEqual(recovery.phase, .ready)
    }

    func testProfileFailureOffersRetryWithoutReturningToLoginOrSetup() async {
        let recovery = AccountAccessRecovery()
        await recovery.reconcile(signedIn, adopt: { false }, restore: { throw URLError(.notConnectedToInternet) })
        guard case .failed = recovery.phase else { return XCTFail("A failed read must remain recoverable") }
        await recovery.reconcile(signedIn, retry: true, adopt: { false }, restore: { true })
        XCTAssertEqual(recovery.phase, .ready)
        await recovery.reconcile(signedIn, retry: true, adopt: { XCTFail("Foreground must preserve a ready chat"); return false }, restore: { XCTFail(); return false })
        XCTAssertEqual(recovery.phase, .ready)
    }

    /// Someone with only a Family whose Family was open at the last launch: it opens before the profile answers, and
    /// the answer can only take it away. A failed read is no answer.
    func testAKeptFamilyOpensAtOnceAndTheProfileCanOnlyTakeItAway() async {
        let recovery = AccountAccessRecovery()
        var continuation: CheckedContinuation<Bool, Never>?
        let task = Task {
            await recovery.reconcile(signedIn, adopt: { false }, keptFamily: { true }, restore: {
                await withCheckedContinuation { continuation = $0 }
            })
        }
        while continuation == nil { await Task.yield() }
        XCTAssertEqual(recovery.phase, .needsSetup, "Open before the profile answers (needsSetup with Family is the Family)")
        continuation?.resume(returning: false)
        await task.value
        XCTAssertEqual(recovery.phase, .needsSetup)

        let offline = AccountAccessRecovery()
        await offline.reconcile(signedIn, adopt: { false }, keptFamily: { true }, restore: { throw URLError(.notConnectedToInternet) })
        XCTAssertEqual(offline.phase, .needsSetup, "The Family stays open; the profile is read again later")

        let setUpElsewhere = AccountAccessRecovery()
        await setUpElsewhere.reconcile(signedIn, adopt: { false }, keptFamily: { true }, restore: { true })
        XCTAssertEqual(setUpElsewhere.phase, .ready)

        let noFamily = AccountAccessRecovery()
        await noFamily.reconcile(signedIn, adopt: { false }, keptFamily: { false }, restore: { throw URLError(.notConnectedToInternet) })
        guard case .failed = noFamily.phase else { return XCTFail("Without a kept Family a failed read still offers Retry") }
    }

    func testOnlyAnActualUnfinishedProfileStartsSetup() async {
        let recovery = AccountAccessRecovery()
        await recovery.reconcile(signedIn, adopt: { false }, restore: { false })
        XCTAssertEqual(recovery.phase, .needsSetup)
        recovery.completedSetup()
        XCTAssertEqual(recovery.phase, .ready)
    }

    func testSessionLossAndPendingSessionsNeverUseTheCachedOnboardingFlag() async {
        let recovery = AccountAccessRecovery()
        await recovery.reconcile(signedIn, adopt: { true }, restore: { XCTFail(); return false })
        XCTAssertEqual(recovery.phase, .ready)
        await recovery.reconcile(signedOut, adopt: { XCTFail(); return true }, restore: { XCTFail(); return true })
        XCTAssertEqual(recovery.phase, .signedOut)
        var pending = signedIn; pending.active = false
        await recovery.reconcile(pending, adopt: { XCTFail(); return true }, restore: { XCTFail(); return true })
        guard case .failed = recovery.phase else { return XCTFail("Incomplete sessions cannot open the account") }
    }

    func testSignOutDiscardsAnOlderProfileCompletion() async {
        let recovery = AccountAccessRecovery()
        var continuation: CheckedContinuation<Bool, Never>?
        let task = Task {
            await recovery.reconcile(signedIn, adopt: { false }, restore: {
                await withCheckedContinuation { continuation = $0 }
            })
        }
        while continuation == nil { await Task.yield() }
        recovery.signedOut()
        continuation?.resume(returning: true)
        await task.value
        XCTAssertEqual(recovery.phase, .signedOut)
    }

    func testFreshInstallShowsSignInBeforeTheSDKLoads() async {
        let recovery = AccountAccessRecovery()
        let fresh = AccountSessionSnapshot(loaded: false, active: false)
        await recovery.reconcile(fresh, adopt: { XCTFail(); return false }, restore: { XCTFail(); return false })
        XCTAssertEqual(recovery.phase, .signedOut, "Nothing to restore must not wait for Clerk")
        recovery.loadingFailed()
        XCTAssertEqual(recovery.phase, .signedOut, "A slow SDK must never replace sign-in with the recovery page")
        var saved = signedIn; saved.loaded = false
        await recovery.reconcile(saved, adopt: { XCTFail(); return false }, restore: { XCTFail(); return false })
        XCTAssertEqual(recovery.phase, .loading, "A saved session still waits to be restored")
    }

    func testBootstrapTimeoutCanRecoverWhenSDKBecomesReady() async {
        let recovery = AccountAccessRecovery()
        recovery.loadingFailed()
        guard case .failed = recovery.phase else { return XCTFail("Bootstrap needs a retry state") }
        await recovery.reconcile(signedIn, adopt: { true }, restore: { XCTFail(); return false })
        XCTAssertEqual(recovery.phase, .ready)
    }

    func testSessionExpiryReturnsToLoginWithoutErasingTheOwnersCachedProfile() {
        let suite = "AccountAccessTests.\(UUID().uuidString)"
        let defaults = UserDefaults(suiteName: suite)!
        defer { defaults.removePersistentDomain(forName: suite) }
        defaults.set(true, forKey: "instant.onboarded")
        let model = AppModel(defaults: defaults)
        model.onboardingStep = 6
        model.accountSessionUnavailable()
        XCTAssertFalse(model.isOnboarded)
        XCTAssertEqual(model.onboardingStep, 1)
        XCTAssertTrue(defaults.bool(forKey: "instant.onboarded"))
    }

    func testChangingAccountsDoesNotReuseThePreviousAccountsSetupStep() {
        let suite = "AccountAccessTests.\(UUID().uuidString)"
        let defaults = UserDefaults(suiteName: suite)!
        defer { defaults.removePersistentDomain(forName: suite) }
        let model = AppModel(defaults: defaults)
        model.adoptAccount("clerk:previous")
        model.onboardingStep = 6
        model.adoptAccount("clerk:next")
        XCTAssertEqual(model.onboardingStep, 0)
        XCTAssertFalse(model.isOnboarded)
    }
}
