import XCTest

@MainActor final class AppearanceUITests: XCTestCase {
    func testSystemFollowsDeviceOnColdLaunchAndLiveChanges() {
        continueAfterFailure = false
        let device = XCUIDevice.shared
        let original = device.appearance
        let app = XCUIApplication()
        app.launchArguments = ["--appearance-fixture"]
        defer { app.terminate(); device.appearance = original }
        app.launch()
        let picker = app.segmentedControls["settings.appearance"]
        XCTAssertTrue(picker.waitForExistence(timeout: 15))
        picker.buttons["System"].tap()
        app.terminate()

        device.appearance = .dark
        app.launch()
        capture(app, "System theme on a dark device")
        XCTAssertTrue(app.staticTexts["Dark appearance"].waitForExistence(timeout: 5))
        XCTAssertTrue(picker.buttons["System"].isSelected)
        device.appearance = .light
        XCTAssertTrue(app.staticTexts["Light appearance"].waitForExistence(timeout: 5))
        device.appearance = .dark
        XCTAssertTrue(app.staticTexts["Dark appearance"].waitForExistence(timeout: 5))
        capture(app, "System theme follows a live dark-mode change")

        device.press(.home)
        device.appearance = .light
        app.activate()
        XCTAssertTrue(app.staticTexts["Light appearance"].waitForExistence(timeout: 5))
        capture(app, "System theme follows a background light-mode change")
    }

    func testExplicitThemesCanReturnToTheCurrentSystemAppearance() {
        continueAfterFailure = false
        let device = XCUIDevice.shared
        let original = device.appearance
        let app = XCUIApplication()
        app.launchArguments = ["--appearance-fixture"]
        defer { app.terminate(); device.appearance = original }
        device.appearance = .dark
        app.launch()
        let picker = app.segmentedControls["settings.appearance"]
        XCTAssertTrue(picker.waitForExistence(timeout: 15))
        picker.buttons["Light"].tap()
        XCTAssertTrue(app.staticTexts["Light appearance"].waitForExistence(timeout: 5))
        picker.buttons["System"].tap()
        XCTAssertTrue(app.staticTexts["Dark appearance"].waitForExistence(timeout: 5))
        picker.buttons["Dark"].tap()
        device.appearance = .light
        XCTAssertTrue(app.staticTexts["Dark appearance"].waitForExistence(timeout: 5))
        picker.buttons["System"].tap()
        XCTAssertTrue(app.staticTexts["Light appearance"].waitForExistence(timeout: 5))
    }

    func testAppearanceIsAvailableInTheAppSettings() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--show-main", "--live-backend", "http://127.0.0.1:3041", "--permission-preview", "allowed"]
        app.launch()
        XCTAssertTrue(app.buttons["chat.settings"].waitForExistence(timeout: 20))
        app.buttons["chat.settings"].tap()
        let picker = app.segmentedControls["settings.appearance"]
        for _ in 0..<5 where !picker.isHittable { app.swipeUp() }
        XCTAssertTrue(picker.isHittable)
        picker.buttons["Dark"].tap()
        XCTAssertTrue(picker.buttons["Dark"].isSelected)
        capture(app, "Dark settings")
        app.buttons["settings.back"].tap()
        XCTAssertTrue(picker.waitForNonExistence(timeout: 5))
        capture(app, "Dark Chat")
    }
    func testThemeSwitchingPersistsAndBrandedLoadingRemainsAccessible() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--appearance-fixture"]
        app.launch()
        let picker = app.segmentedControls["settings.appearance"]
        XCTAssertTrue(picker.waitForExistence(timeout: 15))
        picker.buttons["Dark"].tap()
        XCTAssertTrue(app.staticTexts["Dark appearance"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.descendants(matching: .any)["appearance.loading"].exists)
        capture(app, "Dark appearance and branded loading")
        app.terminate(); app.launch()
        XCTAssertTrue(app.staticTexts["Dark appearance"].waitForExistence(timeout: 10))
        XCTAssertTrue(picker.buttons["Dark"].isSelected)
        picker.buttons["Light"].tap()
        XCTAssertTrue(app.staticTexts["Light appearance"].waitForExistence(timeout: 5))
        capture(app, "Light appearance and branded loading")
        picker.buttons["System"].tap()
        XCTAssertTrue(picker.buttons["System"].isSelected)
    }
    private func capture(_ app: XCUIApplication, _ name: String) {
        let shot = XCTAttachment(screenshot: app.screenshot())
        shot.name = name; shot.lifetime = .keepAlways; add(shot)
    }
}
