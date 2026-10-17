import XCTest

@MainActor final class DeviceRecoveryUITests: XCTestCase {
    func testUnacknowledgedContinueRemainsRetryableAfterServerAdmission() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--device-recovery-fixture", "--recovery-uncertain-running"]
        app.launch()
        let action = app.buttons["deviceRecovery.continue.fixture-health"]
        XCTAssertTrue(action.waitForExistence(timeout: 15))
        action.tap()
        XCTAssertTrue(app.buttons["Retry Continue"].waitForExistence(timeout: 10))
        XCTAssertTrue(action.isEnabled)
        capture(app, "Device recovery — unacknowledged Continue")
        action.tap()
        XCTAssertTrue(app.staticTexts["deviceRecovery.fixture.reply"].waitForExistence(timeout: 10))
        XCTAssertTrue(gone(app.buttons["deviceRecovery.cancel.fixture-health"]))
    }

    func testContinueAndCancelInBothAppearances() {
        continueAfterFailure = false
        let app = XCUIApplication()
        for appearance in ["light", "dark"] {
            app.launchArguments = ["--device-recovery-fixture", "-impo.appearance", appearance]
            app.launch()
            let action = app.buttons["deviceRecovery.continue.fixture-health"]
            XCTAssertTrue(action.waitForExistence(timeout: 15))
            XCTAssertTrue(action.isEnabled)
            XCTAssertGreaterThanOrEqual(action.frame.height, 44)
            capture(app, "Device recovery pending — \(appearance)")
            action.tap()
            XCTAssertTrue(app.staticTexts["deviceRecovery.fixture.reply"].waitForExistence(timeout: 10))
            XCTAssertTrue(gone(app.buttons["deviceRecovery.cancel.fixture-health"]), "An ended request leaves the cards")
            capture(app, "Device recovery completed — \(appearance)")
            app.terminate()
            app.launch()
            let cancel = app.buttons["deviceRecovery.cancel.fixture-health"]
            XCTAssertTrue(cancel.waitForExistence(timeout: 10))
            cancel.tap()
            XCTAssertTrue(gone(app.buttons["deviceRecovery.cancel.fixture-health"]))
            app.terminate()
        }
    }

    func testRequestSitsUnderItsReplyAndGuidesOtherDevices() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--device-recovery-fixture", "--recovery-wrong-device"]
        app.launch()
        let action = app.buttons["deviceRecovery.continue.fixture-health"]
        XCTAssertTrue(action.waitForExistence(timeout: 15))
        XCTAssertFalse(action.isEnabled)
        let original = app.staticTexts["deviceRecovery.fixture.original"]
        XCTAssertTrue(original.exists)
        XCTAssertGreaterThan(action.frame.minY, original.frame.maxY, "The request is under the reply that timed out")
        XCTAssertTrue(app.staticTexts["deviceRecovery.status.fixture-health"].label.contains("Continue on the device that made this request"))
        app.buttons["deviceRecovery.cancel.fixture-health"].tap()
        XCTAssertTrue(gone(app.buttons["deviceRecovery.cancel.fixture-health"]))
        app.terminate()
        app.launchArguments = ["--device-recovery-fixture", "--recovery-unavailable"]
        app.launch()
        XCTAssertTrue(original.waitForExistence(timeout: 15))
        XCTAssertFalse(app.buttons["deviceRecovery.continue.fixture-health"].exists, "A failed refresh shows no request and no extra card")
    }

    func testStoppedReplyShowsOneLineWithoutRetry() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--device-recovery-fixture", "--fixture-stopped-reply"]
        app.launch()
        let status = app.staticTexts["reply.status"]
        XCTAssertTrue(status.waitForExistence(timeout: 15))
        XCTAssertEqual(status.label, "Reply stopped")
        XCTAssertFalse(app.buttons["Retry"].exists)
        capture(app, "Reply stopped line")
    }

    func testLostHistoryShowsOneThinLineWithReload() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--device-recovery-fixture", "--fixture-offline"]
        app.launch()
        XCTAssertTrue(app.buttons["chat.connection.reload"].waitForExistence(timeout: 20))
        XCTAssertTrue(app.staticTexts["Can't reach Impo"].exists)
        capture(app, "Connection line")
    }

    func testAccessibilityTextKeepsActionsReachable() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--device-recovery-fixture", "-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"]
        app.launch()
        let action = app.buttons["deviceRecovery.continue.fixture-health"]
        XCTAssertTrue(action.waitForExistence(timeout: 15))
        if !action.isHittable { app.scrollViews["deviceRecovery.fixture.scroll"].swipeUp() }
        XCTAssertTrue(action.isHittable)
        XCTAssertGreaterThanOrEqual(action.frame.height, 44)
        capture(app, "Device recovery — accessibility text")
        action.tap()
        XCTAssertTrue(app.staticTexts["deviceRecovery.fixture.reply"].waitForExistence(timeout: 10))
    }

    /// Every visible card has Cancel, so its absence means the card left.
    private func gone(_ element: XCUIElement) -> Bool {
        let left = XCTNSPredicateExpectation(predicate: NSPredicate(format: "exists == false"), object: element)
        return XCTWaiter.wait(for: [left], timeout: 10) == .completed
    }

    private func capture(_ app: XCUIApplication, _ name: String) {
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = name; attachment.lifetime = .keepAlways; add(attachment)
    }
}
