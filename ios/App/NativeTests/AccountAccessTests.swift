import Foundation
import XCTest
import InstantClient
@testable import Instant

@MainActor
final class AccountAccessTests: XCTestCase {
    private let signedIn = AccountSessionSnapshot(loaded: true, sessionID: "session_A", userID: "user_A", active: true)
    private let signedOut = AccountSessionSnapshot(loaded: true, active: false)

    func testOfflineSignOutJournalSurvivesRelaunchWithItsSessionFenceAndCleanup() throws {
        let suite = "AccountAccessTests.\(UUID().uuidString)"
        let defaults = UserDefaults(suiteName: suite)!
        defer { defaults.removePersistentDomain(forName: suite) }
        let work = PendingAccountSignOut(endpoint: URL(string: "https://example.test"), sessionID: "old", userID: "alice",
                                         localIdentity: false, sessions: ["old"], push: nil, revokeWatch: false, photos: nil)
        OfflineSignOut(defaults: defaults).record(work, scope: "old-scope")

        let relaunched = OfflineSignOut(defaults: defaults)
        XCTAssertTrue(relaunched.blocks("old"))
        XCTAssertFalse(relaunched.blocks("new"))
        XCTAssertTrue(relaunched.hasPendingWork)
        XCTAssertEqual(relaunched.localCleanup?.scope, "old-scope")
        relaunched.finishedLocalCleanup()
        XCTAssertNil(OfflineSignOut(defaults: defaults).localCleanup)
        XCTAssertTrue(OfflineSignOut(defaults: defaults).blocks("old"))
    }

    func testOnlyANewerRegistrationForThisInstallationAndEndpointReplacesTheRevoke() throws {
        let endpoint = try XCTUnwrap(URL(string: "https://example.test"))
        let otherEndpoint = try XCTUnwrap(URL(string: "https://other.test"))
        let push = PushSignOutRegistration(installationID: "phone", registrationID: "retired", revision: 5)
        let work = PendingAccountSignOut(endpoint: endpoint, sessionID: "old", userID: "alice", localIdentity: false,
                                         sessions: ["old"], push: push, revokeWatch: false, photos: nil)
        var journal = AccountSignOutJournal()
        journal.append(work)
        journal.replacePush(installationID: "other-phone", endpoint: endpoint, revision: 6)
        journal.replacePush(installationID: "phone", endpoint: otherEndpoint, revision: 6)
        journal.replacePush(installationID: "phone", endpoint: endpoint, revision: 5)
        XCTAssertEqual(journal.pending.first?.push, push)
        journal.replacePush(installationID: "phone", endpoint: endpoint, revision: 6)
        XCTAssertNil(journal.pending.first?.push)
        XCTAssertEqual(journal.pending.first?.sessions, ["old"])
        XCTAssertEqual(journal.signedOutSessions, ["old"])
    }

    func testPushDeliveryRequiresTheCurrentRegistrationAndAnActiveDevice() {
        XCTAssertFalse(PushSignOutRegistration.accepts("old", current: "old", suspended: true))
        XCTAssertFalse(PushSignOutRegistration.accepts("old", current: "new", suspended: false))
        XCTAssertFalse(PushSignOutRegistration.accepts(nil, current: "new", suspended: false))
        XCTAssertTrue(PushSignOutRegistration.accepts("NEW", current: "new", suspended: false))
    }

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
        XCTAssertEqual(recovery.phase, .reconnecting)
        XCTAssertTrue(recovery.isRecovering)
        await recovery.reconcile(signedIn, retry: true, adopt: { false }, restore: { true })
        XCTAssertEqual(recovery.phase, .ready)
        await recovery.reconcile(signedIn, retry: true, adopt: { XCTFail("Foreground must preserve a ready chat"); return false }, restore: { XCTFail(); return false })
        XCTAssertEqual(recovery.phase, .ready)
    }

    func testProfileRestoreKeepsAccessRecoveringUntilAnAnswer() async {
        let recovery = AccountAccessRecovery()
        var continuation: CheckedContinuation<Bool, Never>?
        let task = Task {
            await recovery.reconcile(signedIn, adopt: { false }, restore: {
                await withCheckedContinuation { continuation = $0 }
            })
        }
        while continuation == nil { await Task.yield() }
        XCTAssertEqual(recovery.phase, .restoring)
        XCTAssertTrue(recovery.isRecovering)
        continuation?.resume(returning: false)
        await task.value
        XCTAssertEqual(recovery.phase, .needsSetup)

        let offline = AccountAccessRecovery()
        await offline.reconcile(signedIn, adopt: { false }, restore: { throw URLError(.notConnectedToInternet) })
        XCTAssertEqual(offline.phase, .reconnecting)

        let setUpElsewhere = AccountAccessRecovery()
        await setUpElsewhere.reconcile(signedIn, adopt: { false }, restore: { true })
        XCTAssertEqual(setUpElsewhere.phase, .ready)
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
        XCTAssertTrue(recovery.refused)
        recovery.signedOut()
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
        var saved = signedIn; saved.loaded = false
        await recovery.reconcile(saved, adopt: { XCTFail(); return false }, restore: { XCTFail(); return false })
        XCTAssertEqual(recovery.phase, .reconnecting)
    }

    func testRepeatedBootstrapFailureKeepsAValidSavedAccountUntilSDKBecomesReady() async {
        let recovery = AccountAccessRecovery()
        var saved = signedIn; saved.loaded = false
        for _ in 0..<8 {
            await recovery.reconcile(saved, retry: true, adopt: { XCTFail(); return false }, restore: { XCTFail(); return false })
            recovery.bootstrapRefused(URLError(.timedOut), for: saved)
            XCTAssertEqual(recovery.phase, .reconnecting)
            XCTAssertEqual(saved.keptIdentity(matching: "clerk:user_A"), "clerk:user_A")
            XCTAssertNil(saved.keptIdentity(matching: "clerk:someone-else"))
        }
        await recovery.reconcile(signedIn, adopt: { true }, restore: { XCTFail(); return false })
        XCTAssertEqual(recovery.phase, .ready)
    }

    func testOnlyAnAuthenticationRefusalOpensAccountRecovery() async throws {
        let recovery = AccountAccessRecovery()
        let decoder = JSONDecoder()
        let groupRefusal = try decoder.decode(InstantAPIError.self, from: Data(
            #"{"statusCode":403,"code":"owner_unavailable","message":"","retryable":false}"#.utf8))
        await recovery.reconcile(signedIn, adopt: { false }, restore: { throw groupRefusal })
        XCTAssertEqual(recovery.phase, .reconnecting)
        let authRefusal = try decoder.decode(InstantAPIError.self, from: Data(
            #"{"statusCode":401,"code":"unauthorized","message":"","retryable":false}"#.utf8))
        await recovery.reconcile(signedIn, retry: true, adopt: { false }, restore: { throw authRefusal })
        XCTAssertTrue(recovery.refused)
        XCTAssertFalse(recovery.isRecovering)
        var saved = signedIn; saved.loaded = false
        await recovery.reconcile(saved, adopt: { XCTFail(); return false }, restore: { XCTFail(); return false })
        recovery.bootstrapRefused(InstantClientError.unexpectedHTTPStatus(401), for: saved)
        XCTAssertTrue(recovery.refused)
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
