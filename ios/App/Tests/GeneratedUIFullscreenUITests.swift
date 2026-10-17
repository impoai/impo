import XCTest

@MainActor final class GeneratedUIFullscreenUITests: XCTestCase {
    func testFullScreenKeepsFormAndHTMLStateInBothAppearances() {
        continueAfterFailure = false
        let app = XCUIApplication()
        for appearance in ["light", "dark"] {
            app.launchArguments = ["--reset-demo", "--generated-ui-fixture", "-impo.appearance", appearance]
            app.launch()
            let expand = app.buttons["generated-ui.expand.fullscreen-preview"]
            XCTAssertTrue(expand.waitForExistence(timeout: 15))
            XCTAssertTrue(expand.label.contains("Full screen"))
            XCTAssertGreaterThanOrEqual(expand.frame.height, 44)
            let inlineHeight = app.scrollViews["generated-ui.fullscreen-preview"].frame.height
            expand.tap()
            let close = app.buttons["generated-ui.close"]
            XCTAssertTrue(close.waitForExistence(timeout: 5))
            XCTAssertGreaterThan(app.scrollViews["generated-ui.fullscreen-preview"].frame.height, inlineHeight)
            let field = app.textFields.firstMatch
            XCTAssertTrue(field.waitForExistence(timeout: 5))
            field.tap()
            field.typeText(String(repeating: XCUIKeyboardKey.delete.rawValue, count: 5) + "Paris")
            close.tap()
            XCTAssertTrue(expand.waitForExistence(timeout: 5))
            XCTAssertTrue(app.keyboards.firstMatch.waitForNonExistence(timeout: 5))
            expand.tap()
            XCTAssertTrue(close.waitForExistence(timeout: 5))
            XCTAssertEqual(field.value as? String, "Paris")
            let counter = app.webViews.buttons["Count: 0"]
            XCTAssertTrue(counter.waitForExistence(timeout: 10))
            if !counter.isHittable { app.scrollViews["generated-ui.fullscreen-preview"].swipeUp() }
            counter.tap()
            XCTAssertTrue(app.webViews.buttons["Count: 1"].waitForExistence(timeout: 3))
            capture(app, "Generated UI full screen — \(appearance)")
            close.tap()
            XCTAssertTrue(expand.waitForExistence(timeout: 5))
            expand.tap()
            XCTAssertTrue(close.waitForExistence(timeout: 5))
            XCTAssertTrue(app.webViews.buttons["Count: 1"].waitForExistence(timeout: 5))
            app.staticTexts["Plan trip"].tap()
            close.tap()
            XCTAssertTrue(expand.waitForExistence(timeout: 5))
            let action = app.staticTexts["generated-ui.last-action"]
            XCTAssertTrue(action.label.contains("Paris"))
            capture(app, "Generated UI inline — \(appearance)")
            app.terminate()
        }
    }

    func testFullScreenControlsRemainVisibleWithAccessibilityText() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--reset-demo", "--generated-ui-fixture", "-impo.appearance", "light",
            "-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"]
        app.launch()
        let expand = app.buttons["generated-ui.expand.fullscreen-preview"]
        XCTAssertTrue(expand.waitForExistence(timeout: 15))
        XCTAssertTrue(expand.isHittable)
        XCTAssertLessThanOrEqual(expand.frame.maxX, app.frame.maxX)
        capture(app, "Generated UI entry — accessibility text")
        expand.tap()
        let close = app.buttons["generated-ui.close"]
        XCTAssertTrue(close.waitForExistence(timeout: 5))
        XCTAssertTrue(close.isHittable)
        capture(app, "Generated UI full screen — accessibility text")
        close.tap()
        XCTAssertTrue(expand.waitForExistence(timeout: 5))
    }

    private func capture(_ app: XCUIApplication, _ name: String) {
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = name; attachment.lifetime = .keepAlways; add(attachment)
    }
}
