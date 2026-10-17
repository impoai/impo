import XCTest

/// Uses the shared synthetic API on port 3041; no production account is modified.
@MainActor final class ChatSidebarUITests: XCTestCase {
    func testDrawerGesturesSearchAndTaskReturnInBothThemes() {
        continueAfterFailure = false
        let app = XCUIApplication()
        for theme in ["light", "dark"] {
            app.launchArguments = ["--reset-demo", "--show-main", "--live-backend", "http://127.0.0.1:3041",
                                   "--permission-preview", "allowed", "-impo.appearance", theme]
            app.launch()
            let menu = app.buttons["chat.sidebar"]
            XCTAssertTrue(menu.waitForExistence(timeout: 20))
            XCTAssertFalse(app.buttons["tab.tasks"].exists)
            app.textViews["chat.input"].tap(); app.textViews["chat.input"].typeText("Keep my draft")
            menu.tap()
            XCTAssertTrue(app.buttons["sidebar.newTask"].waitForExistence(timeout: 5))
            XCTAssertFalse(app.keyboards.firstMatch.exists)
            let row = app.buttons.matching(identifier: "task.row").firstMatch
            XCTAssertTrue(row.waitForExistence(timeout: 15))
            capture(app, "\(theme) task drawer")
            let search = app.textFields["sidebar.search"]
            search.tap(); search.typeText("no-such-task-8fa2")
            XCTAssertTrue(app.staticTexts["No matching conversations"].waitForExistence(timeout: 5))
            app.buttons["Clear conversation search"].tap()
            row.tap()
            XCTAssertTrue(app.textViews["task.detail.input"].waitForExistence(timeout: 10))
            app.buttons["task.back"].tap()
            XCTAssertTrue(menu.waitForExistence(timeout: 5))
            XCTAssertEqual(app.textViews["chat.input"].value as? String, "Keep my draft")
            let start = app.coordinate(withNormalizedOffset: CGVector(dx: 0.02, dy: 0.45))
            start.press(forDuration: 0.05, thenDragTo: app.coordinate(withNormalizedOffset: CGVector(dx: 0.72, dy: 0.45)))
            XCTAssertTrue(app.buttons["sidebar.newTask"].waitForExistence(timeout: 5))
            app.coordinate(withNormalizedOffset: CGVector(dx: 0.7, dy: 0.4))
                .press(forDuration: 0.05, thenDragTo: app.coordinate(withNormalizedOffset: CGVector(dx: 0.08, dy: 0.4)))
            XCTAssertTrue(menu.waitForExistence(timeout: 5))
            menu.tap()
            app.buttons["chat.sidebar.close"].tap()
            XCTAssertTrue(menu.waitForExistence(timeout: 5))
            app.terminate()
        }
    }

    func testNewTaskAndScheduledTasksStayReachable() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--reset-demo", "--show-main", "--live-backend", "http://127.0.0.1:3041", "--permission-preview", "allowed"]
        app.launch()
        XCTAssertTrue(app.buttons["chat.sidebar"].waitForExistence(timeout: 20))
        app.buttons["chat.sidebar"].tap(); app.buttons["sidebar.newTask"].tap()
        let input = app.textViews["task.new.input"]
        XCTAssertTrue(input.waitForExistence(timeout: 10))
        input.tap(); input.typeText("Plan a quiet afternoon")
        app.buttons["task.new.send"].tap()
        XCTAssertTrue(app.textViews["task.detail.input"].waitForExistence(timeout: 15))
        XCTAssertTrue(app.staticTexts["Conversation"].waitForExistence(timeout: 15))
        app.buttons["task.back"].tap()
        app.buttons["chat.sidebar"].tap(); app.buttons["sidebar.scheduled"].tap()
        XCTAssertTrue(app.buttons["schedule.new"].waitForExistence(timeout: 10))
        app.buttons["schedule.new"].tap()
        XCTAssertTrue(app.textFields["schedule.title"].waitForExistence(timeout: 10))
    }

    private func capture(_ app: XCUIApplication, _ name: String) {
        let shot = XCTAttachment(screenshot: app.screenshot())
        shot.name = name; shot.lifetime = .keepAlways; add(shot)
    }
}
