import XCTest

@MainActor final class HealthConnectionUITests: XCTestCase {
    func testHealthConnectionInSettingsPreservesPermissionChoiceInBothAppearances() {
        continueAfterFailure = false
        let app = XCUIApplication()
        for appearance in ["light", "dark"] {
            app.launchArguments = ["--reset-demo", "--show-main", "-impo.appearance", appearance]
            app.launch()
            let settings = app.buttons["chat.settings"]
            XCTAssertTrue(settings.waitForExistence(timeout: 15))
            settings.tap()
            app.buttons["settings.connections"].tap()
            let integration = app.staticTexts["connection.health.integration"]
            scrollTo(integration, in: app)
            for metric in ["activity", "heart-vitals", "body", "sleep-workouts", "nutrition"] {
                let dataType = app.descendants(matching: .any)["connection.health.data.\(metric)"]
                scrollTo(dataType, in: app)
            }
            capture(app, "Apple Health data types — \(appearance)")
            let health = app.buttons["connection.health"]
            scrollTo(health, in: app)
            XCTAssertEqual(health.label, "Connect")
            XCTAssertGreaterThanOrEqual(health.frame.height, 44)
            XCTAssertEqual(app.staticTexts["connection.health.status"].label, "Permission not requested")
            XCTAssertFalse(app.buttons["connection.health.disconnect"].exists)
            capture(app, "Apple Health access controls — \(appearance)")
            app.terminate()
        }
    }

    func testOnboardingHealthSheetScrollsAndDismissesAtAccessibilitySize() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--reset-demo", "--onboarding-step", "2", "-impo.appearance", "light",
                               "-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"]
        app.launch()
        let entry = app.buttons["onboarding.connect.health"]
        scrollTo(entry, in: app)
        XCTAssertGreaterThanOrEqual(entry.frame.height, 44)
        entry.tap()
        let done = app.buttons["onboarding.permission.done"]
        XCTAssertTrue(done.waitForExistence(timeout: 5))
        XCTAssertTrue(done.isHittable)
        capture(app, "Apple Health sheet — accessibility text")
        let health = app.buttons["connection.health"]
        scrollTo(health, in: app)
        XCTAssertEqual(health.label, "Connect")
        XCTAssertGreaterThanOrEqual(health.frame.height, 44)
        XCTAssertEqual(app.staticTexts["connection.health.status"].label, "Permission not requested")
        XCTAssertTrue(done.isHittable)
        capture(app, "Apple Health permissions — accessibility text")
        done.tap()
        XCTAssertTrue(done.waitForNonExistence(timeout: 5))
        XCTAssertTrue(app.buttons["onboarding.connections.continue"].isHittable)
        XCTAssertEqual(entry.label, "Connect")
        app.terminate()
    }

    private func scrollTo(_ element: XCUIElement, in app: XCUIApplication) {
        _ = element.waitForExistence(timeout: 10)
        let permissionScroll = app.scrollViews["onboarding.permission.scroll"]
        let scroll = permissionScroll.exists ? permissionScroll : app.scrollViews.firstMatch
        let done = app.buttons["onboarding.permission.done"]
        func visibleFrame() -> CGRect {
            let bottom = done.exists ? min(scroll.frame.maxY, done.frame.minY) : scroll.frame.maxY
            return CGRect(x: scroll.frame.minX, y: scroll.frame.minY + 4,
                          width: scroll.frame.width, height: bottom - scroll.frame.minY - 8)
        }
        for _ in 0..<24 {
            let visible = visibleFrame()
            if element.exists && element.isHittable && visible.contains(element.frame) { break }
            let needsDown = element.exists && element.frame.minY < visible.minY
            let start = scroll.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: needsDown ? 0.4 : 0.75))
            let end = scroll.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: needsDown ? 0.75 : 0.4))
            start.press(forDuration: 0.05, thenDragTo: end)
        }
        XCTAssertTrue(element.isHittable)
        let visible = visibleFrame()
        if !visible.contains(element.frame) { capture(app, "Control visibility failure") }
        XCTAssertTrue(visible.contains(element.frame), "Control \(element.identifier) at \(element.frame) must fit in \(visible).")
    }

    private func capture(_ app: XCUIApplication, _ name: String) {
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }
}
