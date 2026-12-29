import Foundation
import StoreKit
import XCTest
@testable import Instant

@MainActor final class AppUpdateTests: XCTestCase {
    private let start = Date(timeIntervalSince1970: 2_000_000)
    private let newer = AppUpdate.Release(version: "1.10", minimumOsVersion: "18.0")

    private func freshStore() -> UserDefaults {
        let name = "AppUpdateTests-\(UUID().uuidString)"
        let store = UserDefaults(suiteName: name)!
        addTeardownBlock { UserDefaults.standard.removePersistentDomain(forName: name) }
        return store
    }

    private func model(_ store: UserDefaults, environment: AppStore.Environment? = .production,
                       lookup: @escaping @MainActor () async -> AppUpdate.Release?) -> AppUpdate {
        AppUpdate(store: store, currentVersion: "1.9", currentBuild: "310", systemVersion: "18.2",
                  environment: { environment }, lookup: lookup)
    }

    func testNumericComparisonAndMissingTrailingComponents() {
        XCTAssertEqual(AppUpdate.compare("1.10", "1.9"), .orderedDescending)
        XCTAssertEqual(AppUpdate.compare("1.0", "1.0.0"), .orderedSame)
        XCTAssertEqual(AppUpdate.compare("18.2.1", "18.3"), .orderedAscending)
        XCTAssertNil(AppUpdate.compare("1..2", "1.2"))
        XCTAssertNil(AppUpdate.compare("1.2 beta", "1.2"))
    }

    func testOnlyTheAppStoreInstallationLooksUpUpdates() async {
        for environment in [AppStore.Environment.sandbox, .xcode, nil] {
            let update = model(freshStore(), environment: environment) {
                XCTFail("Non-App Store installations must not request a lookup")
                return self.newer
            }
            await update.enterForeground()
            await update.check(.manual)
            XCTAssertEqual(update.supportsUpdates, false)
            XCTAssertNil(update.availableVersion)
            XCTAssertNil(update.promptVersion)
        }
    }

    func testFirstForegroundAlwaysChecksAndAnotherChecksOnlyAfterSixHours() async {
        let store = freshStore()
        store.set(start, forKey: AppUpdate.answeredKey)
        var lookups = 0
        let update = model(store) {
            lookups += 1
            return self.newer
        }

        await update.enterForeground(now: { self.start })
        XCTAssertEqual(update.promptVersion, "1.10")
        update.clearPrompt()
        await update.enterForeground(now: { self.start.addingTimeInterval(60) })
        await update.tick(now: { self.start.addingTimeInterval(AppUpdate.interval - 1) })
        XCTAssertEqual(lookups, 1)
        await update.tick(now: { self.start.addingTimeInterval(AppUpdate.interval) })
        XCTAssertEqual(lookups, 2)
        XCTAssertEqual(update.promptVersion, "1.10")
    }

    func testLaterSuppressesOnlyInUseChecksForThatVersion() async {
        let store = freshStore()
        let update = model(store) { self.newer }
        await update.enterForeground(now: { self.start })
        update.later("1.10", at: start)
        XCTAssertEqual(update.availableVersion, "1.10")

        await update.enterForeground(now: { self.start.addingTimeInterval(AppUpdate.interval) })
        XCTAssertNil(update.promptVersion)
        await update.tick(now: { self.start.addingTimeInterval(AppUpdate.reminderInterval) })
        XCTAssertEqual(update.promptVersion, "1.10")

        let reopened = model(store) { self.newer }
        await reopened.enterForeground(now: { self.start.addingTimeInterval(60) })
        XCTAssertEqual(reopened.promptVersion, "1.10")

        let differentRelease = model(store) { AppUpdate.Release(version: "1.11", minimumOsVersion: "18.0") }
        await differentRelease.enterForeground(now: { self.start.addingTimeInterval(60) })
        differentRelease.clearPrompt()
        await differentRelease.enterForeground(now: { self.start.addingTimeInterval(AppUpdate.interval + 60) })
        XCTAssertEqual(differentRelease.promptVersion, "1.11")
    }

    func testManualChecksIgnoreTheIntervalAndNeverShowADialog() async {
        let store = freshStore()
        var lookups = 0
        let update = model(store) {
            lookups += 1
            return self.newer
        }
        await update.check(.page, now: { self.start })
        await update.check(.manual, now: { self.start })
        XCTAssertEqual(lookups, 2)
        XCTAssertNil(update.promptVersion)
        XCTAssertEqual(update.availableVersion, "1.10")
        XCTAssertEqual(store.object(forKey: AppUpdate.answeredKey) as? Date, start)
        XCTAssertEqual(model(store) { nil }.availableVersion, "1.10")
    }

    func testRemindersOffStillKeepsNewVersionsAcrossLaunches() async {
        let store = freshStore()
        let update = model(store) { self.newer }
        await update.enterForeground()
        XCTAssertNotNil(update.promptVersion)
        update.reminders = false
        XCTAssertNil(update.promptVersion)

        let reopened = model(store) { self.newer }
        await reopened.enterForeground()
        XCTAssertFalse(reopened.reminders)
        XCTAssertNil(reopened.promptVersion)
        XCTAssertEqual(reopened.availableVersion, "1.10")
    }

    func testFailedChecksKeepTheLastAnswerAndRetryOnForeground() async {
        let store = freshStore()
        store.set(start, forKey: AppUpdate.answeredKey)
        store.set("1.10", forKey: AppUpdate.availableKey)
        var lookups = 0
        let update = model(store) {
            lookups += 1
            return lookups == 3 ? self.newer : nil
        }
        let later = start.addingTimeInterval(AppUpdate.interval)
        await update.check(.manual, now: { later })
        XCTAssertTrue(update.manualFailed)
        await update.enterForeground(now: { later })
        await update.tick(now: { later })
        XCTAssertEqual(lookups, 2)
        XCTAssertEqual(store.object(forKey: AppUpdate.answeredKey) as? Date, start)
        XCTAssertEqual(update.availableVersion, "1.10")
        XCTAssertNil(update.promptVersion)
        await update.enterForeground(now: { later })
        XCTAssertEqual(lookups, 3)
        XCTAssertFalse(update.manualFailed)
        XCTAssertEqual(store.object(forKey: AppUpdate.answeredKey) as? Date, later)
    }

    func testIncompatibleOrCurrentReleaseClearsTheKeptUpdate() async {
        for release in [AppUpdate.Release(version: "1.9.0", minimumOsVersion: "18"),
                        AppUpdate.Release(version: "1.10", minimumOsVersion: "18.2.1")] {
            let store = freshStore()
            store.set("1.10", forKey: AppUpdate.availableKey)
            let update = model(store) { release }
            await update.enterForeground(now: { self.start })
            XCTAssertNil(update.availableVersion)
            XCTAssertNil(update.promptVersion)
            XCTAssertNil(store.string(forKey: AppUpdate.availableKey))
            XCTAssertEqual(store.object(forKey: AppUpdate.answeredKey) as? Date, start)
        }
    }
}
