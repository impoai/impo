import XCTest
@testable import Instant

/// Which identity a Debug build uses (AppModel.usesLocalIdentity). Release always requires the Clerk account.
final class DebugAccountRouteTests: XCTestCase {
    private let none: [String] = []

    func testASavedClerkSessionIsRestoredForALocalServer() {
        // Relaunch after a sign-in against a local server in Clerk mode: restore it, as Release does.
        XCTAssertFalse(AppModel.usesLocalIdentity(signedIn: false, savedSession: true, arguments: none, localBackend: true))
        XCTAssertFalse(AppModel.usesLocalIdentity(signedIn: false, savedSession: true,
                                                  arguments: ["--live-backend", "http://127.0.0.1:3071"], localBackend: true))
    }

    func testWithoutASavedSessionALocalServerUsesTheLocalIdentity() {
        XCTAssertTrue(AppModel.usesLocalIdentity(signedIn: false, savedSession: false, arguments: none, localBackend: true))
        XCTAssertTrue(AppModel.usesLocalIdentity(signedIn: false, savedSession: false,
                                                 arguments: ["--live-backend", "http://127.0.0.1:3001"], localBackend: false))
    }

    func testTheProductionServerAlwaysNeedsTheAccount() {
        XCTAssertFalse(AppModel.usesLocalIdentity(signedIn: false, savedSession: false, arguments: none, localBackend: false))
    }

    func testScreenFixturesKeepTheLocalIdentityUntilASignInCompletes() {
        for fixture in ["--show-main", "--onboarding-step"] {
            XCTAssertTrue(AppModel.usesLocalIdentity(signedIn: false, savedSession: true, arguments: [fixture], localBackend: true))
            XCTAssertFalse(AppModel.usesLocalIdentity(signedIn: true, savedSession: true, arguments: [fixture], localBackend: true))
        }
    }

    func testACompletedSignInNeverFallsBackToTheLocalIdentity() {
        XCTAssertFalse(AppModel.usesLocalIdentity(signedIn: true, savedSession: false,
                                                  arguments: ["--live-backend", "http://127.0.0.1:3071"], localBackend: true))
    }
}
