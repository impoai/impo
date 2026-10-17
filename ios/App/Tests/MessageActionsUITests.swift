import XCTest

/// Uses the synthetic owned-message API on port 3044; no provider credentials.
@MainActor final class MessageActionsUITests: XCTestCase {
    private let app = XCUIApplication()
    override func setUpWithError() throws {
        continueAfterFailure = false
        app.launchArguments = ["--reset-demo", "--reset-conversation-cache", "--show-main", "--live-backend", "http://127.0.0.1:3044", "--permission-preview", "allowed"]
        app.launch()
        XCTAssertTrue(app.textViews["chat.input"].waitForExistence(timeout: 15))
    }
    private func openMenu() {
        let heading = app.staticTexts["A little room for today"].firstMatch
        XCTAssertTrue(heading.waitForExistence(timeout: 15), app.debugDescription)
        for _ in 0..<5 where !heading.isHittable { app.scrollViews["chat.scroll"].swipeDown() }
        heading.press(forDuration: 0.8)
        XCTAssertTrue(app.buttons["message.menu.copy"].waitForExistence(timeout: 5), app.debugDescription)
    }
    func testLayoutFeedbackPersistenceReplyAndShare() {
        openMenu()
        let good = app.buttons["message.feedback.positive"], bad = app.buttons["message.feedback.negative"]
        XCTAssertTrue(good.waitForExistence(timeout: 5)); XCTAssertTrue(bad.exists)
        let select = app.buttons["message.menu.select"]
        XCTAssertTrue(select.isHittable)
        XCTAssertLessThan(good.frame.maxY, app.buttons["message.menu.reply"].frame.minY)
        capture("Long press with feedback above the message and actions below")
        let enabled = NSPredicate(format: "enabled == true")
        expectation(for: enabled, evaluatedWith: good); waitForExpectations(timeout: 8)
        let next = (good.value as? String == "Selected") ? bad : good
        next.tap()
        expectation(for: NSPredicate(format: "value == 'Selected'"), evaluatedWith: next); waitForExpectations(timeout: 8)
        app.buttons["message.menu.dismiss"].tap()
        openMenu()
        expectation(for: NSPredicate(format: "value == 'Selected'"), evaluatedWith: next); waitForExpectations(timeout: 8)
        app.buttons["message.menu.reply"].tap()
        let input = app.textViews["chat.input"]
        expectation(for: NSPredicate(format: "value CONTAINS '> Hello Android'"), evaluatedWith: input); waitForExpectations(timeout: 5)
        XCTAssertFalse(app.descendants(matching: .any)["chat.thinking"].exists)
        app.swipeDown()
        openMenu()
        app.buttons["message.menu.share"].tap()
        XCTAssertTrue(app.buttons["Close"].waitForExistence(timeout: 5) || app.otherElements["ActivityListView"].exists, app.debugDescription)
        capture("Native share sheet")
    }
    func testCopyAndSelectKeepTheWholeResponse() {
        openMenu()
        app.buttons["message.menu.copy"].tap()
        XCTAssertFalse(app.menuItems["Select All"].exists)
        openMenu()
        app.buttons["message.menu.select"].tap()
        XCTAssertTrue(app.menuItems["Select All"].waitForExistence(timeout: 5), app.debugDescription)
        capture("Native selection after choosing Select")
    }
    func testOutsideTapDismissesMenuBesideActionsAndBetweenCards() {
        app.terminate()
        app.launchArguments += ["-impo.appearance", "light"]
        app.launch()
        openMenu()
        let copy = app.buttons["message.menu.copy"]
        let x = app.frame.maxX - 32
        XCTAssertGreaterThan(x, copy.frame.maxX)
        capture("Menu before tapping the empty area beside its actions")
        app.coordinate(withNormalizedOffset: .zero)
            .withOffset(CGVector(dx: x, dy: copy.frame.midY)).tap()
        XCTAssertTrue(copy.waitForNonExistence(timeout: 4))
        XCTAssertTrue(app.textViews["chat.input"].isHittable)

        openMenu()
        let reply = app.buttons["message.menu.reply"]
        // The menu has a six-point inset and an eight-point gap above its card.
        app.coordinate(withNormalizedOffset: .zero)
            .withOffset(CGVector(dx: reply.frame.midX, dy: reply.frame.minY - 10)).tap()
        XCTAssertTrue(copy.waitForNonExistence(timeout: 4))
        XCTAssertFalse(app.buttons["message.feedback.positive"].exists)
        openMenu()
        copy.tap()
        XCTAssertTrue(copy.waitForNonExistence(timeout: 4))
        capture("Conversation restored after outside-tap dismissal and reopening")
    }
    func testDarkMenuKeepsEveryActionReachableAtLargeTextSize() {
        app.terminate()
        app.launchArguments += ["-impo.appearance", "dark", "-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityL"]
        app.launch()
        openMenu()
        for action in ["reply", "copy", "select", "share"] { XCTAssertTrue(app.buttons["message.menu.\(action)"].isHittable) }
        XCTAssertTrue(app.buttons["message.feedback.negative"].isHittable)
        capture("Dark message menu with large text")
        let share = app.buttons["message.menu.share"]
        app.coordinate(withNormalizedOffset: .zero)
            .withOffset(CGVector(dx: app.frame.maxX - 32, dy: share.frame.midY)).tap()
        XCTAssertTrue(share.waitForNonExistence(timeout: 4))
    }
    private func capture(_ name: String) {
        let shot = XCTAttachment(screenshot: app.screenshot()); shot.name = name; shot.lifetime = .keepAlways; add(shot)
    }
}
