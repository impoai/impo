import XCTest

@MainActor final class WatchNotificationUITests: XCTestCase {
    func testTappingWatchNotificationReturnsToTheAppWithoutCrashing() {
        openWatchNotification(terminateBeforeTap: false)
    }

    func testTappingWatchNotificationRelaunchesTheAppWithoutCrashing() {
        openWatchNotification(terminateBeforeTap: true)
    }

    private func openWatchNotification(terminateBeforeTap: Bool) {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--reset-demo", "--show-main", "--watch-notification-test"]
        app.launch()
        let springboard = XCUIApplication(bundleIdentifier: "com.apple.springboard")
        let allow = springboard.alerts.buttons["Allow"]
        if allow.waitForExistence(timeout: 5) { allow.tap() }
        XCTAssertTrue(app.buttons["chat.settings"].waitForExistence(timeout: 10))
        XCUIDevice.shared.press(.home)
        let notification = springboard.staticTexts["Start Rewind from your watch"].firstMatch
        XCTAssertTrue(notification.waitForExistence(timeout: 30), springboard.debugDescription)
        if terminateBeforeTap { app.terminate() }
        notification.tap()
        XCTAssertTrue(app.wait(for: .runningForeground, timeout: 10))
        XCTAssertTrue(app.windows.firstMatch.waitForExistence(timeout: 10))
        if !terminateBeforeTap { XCTAssertTrue(app.buttons["chat.settings"].exists) }
        let crash = XCTNSPredicateExpectation(predicate: NSPredicate(format: "state != %d", XCUIApplication.State.runningForeground.rawValue), object: app)
        XCTAssertEqual(XCTWaiter.wait(for: [crash], timeout: 5), .timedOut)
        let screenshot = XCTAttachment(screenshot: app.screenshot())
        screenshot.name = "App after opening the Watch notification"
        screenshot.lifetime = .keepAlways
        add(screenshot)
    }
}
