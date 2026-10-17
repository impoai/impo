import XCTest

@MainActor final class ModelModeUITests: XCTestCase {
    func testModeIsVisibleOutsideDebugAndRestoredAfterRelaunch() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--reset-demo", "--show-main", "--live-backend", "http://127.0.0.1:3016"]
        app.launch(); open(app)
        let power = app.buttons["settings.mode.power"]
        power.tap()
        XCTAssertTrue(NSPredicate(format: "selected == true AND enabled == true").evaluateEventually(power))
        let shot = XCTAttachment(screenshot: app.screenshot()); shot.name = "Model mode selection"; shot.lifetime = .keepAlways; add(shot)
        app.terminate()
        app.launchArguments = ["--show-main", "--live-backend", "http://127.0.0.1:3016"]
        app.launch(); open(app)
        XCTAssertTrue(power.isSelected)
        let balanced = app.buttons["settings.mode.balanced"]
        balanced.tap()
        XCTAssertTrue(NSPredicate(format: "selected == true AND enabled == true").evaluateEventually(balanced))
    }
    func testLegacyServerShowsDisabledModePreviewWithoutAnActiveSelection() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--reset-demo", "--show-main", "--live-backend", "http://127.0.0.1:3017"]
        app.launch()
        XCTAssertTrue(app.buttons["chat.settings"].waitForExistence(timeout: 20))
        app.buttons["chat.settings"].tap()
        let power = app.buttons["settings.mode.power"]
        for _ in 0..<4 where !power.isHittable { app.swipeUp() }
        XCTAssertTrue(power.waitForExistence(timeout: 10))
        XCTAssertTrue(app.staticTexts["Model switching is coming soon. Your current model stays active."].waitForExistence(timeout: 10))
        XCTAssertFalse(power.isEnabled)
        XCTAssertFalse(power.isSelected)
        let balanced = app.buttons["settings.mode.balanced"]
        XCTAssertFalse(balanced.isEnabled)
        XCTAssertFalse(balanced.isSelected)
        let shot = XCTAttachment(screenshot: app.screenshot())
        shot.name = "Unavailable model preview"; shot.lifetime = .keepAlways; add(shot)
    }

    /// A Free account (fixture `--free-plan`): Power opens the paywall instead of saving, the Plan row says Free, and the
    /// Gadgets tab leads with the launch offer (contracts/subscriptions.md, Restraint). No paywall appears before that tap.
    func testFreePlanOpensThePaywallOnlyForProThings() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--reset-demo", "--show-main", "--live-backend", "http://127.0.0.1:3018"]
        app.launch()
        XCTAssertTrue(app.buttons["chat.settings"].waitForExistence(timeout: 20))
        XCTAssertFalse(app.otherElements["plan.paywall"].exists, "nothing sells before the user reaches for a Pro thing")
        app.buttons["chat.settings"].tap()
        let plan = app.buttons["settings.plan"]
        for _ in 0..<4 where !plan.isHittable { app.swipeUp() }
        XCTAssertTrue(plan.waitForExistence(timeout: 10))
        XCTAssertTrue(app.staticTexts["Free · Pro adds Power mode and Rewinds up to 8 hours"].exists)
        let power = app.buttons["settings.mode.power"]
        for _ in 0..<4 where !power.isHittable { app.swipeUp() }
        XCTAssertTrue(NSPredicate(format: "enabled == true").evaluateEventually(power))
        power.tap()
        XCTAssertTrue(app.staticTexts["Power mode is part of Impo Pro"].waitForExistence(timeout: 10))
        let shot = XCTAttachment(screenshot: app.screenshot()); shot.name = "Impo Pro paywall"; shot.lifetime = .keepAlways; add(shot)
        app.buttons["plan.close"].tap()
        XCTAssertTrue(NSPredicate(format: "exists == false").evaluateEventually(app.staticTexts["Power mode is part of Impo Pro"]))
        XCTAssertFalse(power.isSelected, "a refused mode is never shown as saved")
        app.terminate()
        app.launchArguments = ["--show-main", "--live-backend", "http://127.0.0.1:3018"]
        app.launch()
        XCTAssertTrue(app.buttons["tab.gadgets"].waitForExistence(timeout: 20))
        app.buttons["tab.gadgets"].tap()
        XCTAssertTrue(app.staticTexts["A proactive agent, always around you."].waitForExistence(timeout: 15))
        let opened = XCTAttachment(screenshot: app.screenshot()); opened.name = "Gadgets tab"; opened.lifetime = .keepAlways; add(opened)
        let offer = app.buttons["gadgets.offer"]
        for _ in 0..<4 where !offer.exists || !offer.isHittable { app.swipeUp() }
        let scrolled = XCTAttachment(screenshot: app.screenshot()); scrolled.name = "Gadgets offer"; scrolled.lifetime = .keepAlways; add(scrolled)
        XCTAssertTrue(offer.waitForExistence(timeout: 15))
        let gadgets = XCTAttachment(screenshot: app.screenshot()); gadgets.name = "Gadgets introduction"; gadgets.lifetime = .keepAlways; add(gadgets)
        offer.tap()
        XCTAssertTrue(app.staticTexts["Six months of Pro, a gadget on us"].waitForExistence(timeout: 10))
    }

    private func open(_ app: XCUIApplication) {
        XCTAssertTrue(app.buttons["chat.settings"].waitForExistence(timeout: 20))
        app.buttons["chat.settings"].tap()
        let power = app.buttons["settings.mode.power"]
        for _ in 0..<4 where !power.isHittable { app.swipeUp() }
        XCTAssertTrue(power.waitForExistence(timeout: 10))
        XCTAssertTrue(NSPredicate(format: "enabled == true").evaluateEventually(power))
        XCTAssertFalse(app.buttons["settings.manage"].exists)
    }
}
private extension NSPredicate {
    func evaluateEventually(_ element: XCUIElement) -> Bool {
        XCTWaiter.wait(for: [XCTNSPredicateExpectation(predicate: self, object: element)], timeout: 10) == .completed
    }
}
