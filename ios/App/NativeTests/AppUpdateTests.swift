import Foundation
import StoreKit
import XCTest
import InstantClient
@testable import Instant

/// The optional App Store update (contracts/app-releases.md, iOS): only an App Store installation asks, once per
/// process, and a late answer is not shown.
@MainActor final class AppUpdateTests: XCTestCase {
    private func release(build: Int = 320) -> AppRelease? {
        let json = #"{"schemaVersion":1,"platform":"ios","channel":"app-store","latest":{"version":"1.3","build":\#(build),"url":"https://apps.apple.com/app/id6816377222","minimumSystemVersion":"18.0"}}"#
        return AppRelease.update(from: Data(json.utf8), channel: "app-store", installedBuild: 310, systemVersion: "18.0")
    }

    func testOnlyAnAppStoreInstallationReadsAFeed() {
        XCTAssertEqual(AppUpdate.channel(for: .production), "app-store")
        // TestFlight and App Review installations are signed in the sandbox: no feed, so no prompt.
        XCTAssertNil(AppUpdate.channel(for: .sandbox))
        XCTAssertNil(AppUpdate.channel(for: .xcode))
    }

    func testAnAppStoreInstallationSeesTheNewerReleaseOnce() async throws {
        let update = AppUpdate()
        var asked: [String] = []
        await update.checkOnce(environment: { .production }, release: { asked.append($0); return self.release() })
        XCTAssertEqual(asked, ["app-store"])
        XCTAssertEqual(update.available?.version, "1.3")
        XCTAssertEqual(update.available?.url.absoluteString, "https://apps.apple.com/app/id6816377222")
        // Later: the prompt goes, and the same process does not ask again.
        update.available = nil
        await update.checkOnce(environment: { .production }, release: { asked.append($0); return self.release() })
        XCTAssertEqual(asked, ["app-store"])
        XCTAssertNil(update.available)
    }

    func testTestFlightAndReviewInstallationsNeverAsk() async {
        for environment in [AppStore.Environment.sandbox, .xcode] {
            let update = AppUpdate()
            var asked = false
            await update.checkOnce(environment: { environment }, release: { _ in asked = true; return self.release() })
            XCTAssertFalse(asked, "\(environment)")
            XCTAssertNil(update.available)
        }
        // An unverified or unreadable app transaction does not ask either.
        let update = AppUpdate()
        var asked = false
        await update.checkOnce(environment: { nil }, release: { _ in asked = true; return self.release() })
        XCTAssertFalse(asked)
    }

    func testALateAnswerIsNotShown() async {
        let start = Date(timeIntervalSince1970: 1_000_000)
        for (seconds, shown) in [(14.9, true), (15.0, false)] {
            let update = AppUpdate()
            var clock = [start, start.addingTimeInterval(seconds)]
            await update.checkOnce(environment: { .production }, release: { _ in self.release() }, now: { clock.removeFirst() })
            XCTAssertEqual(update.available != nil, shown, "\(seconds) s")
        }
    }

    func testNoPromptWithoutANewerRelease() async {
        // The App Store feed names the live release; the installed build is the same or newer (as in App Review).
        let update = AppUpdate()
        await update.checkOnce(environment: { .production }, release: { _ in self.release(build: 310) })
        XCTAssertNil(update.available)
    }
}
