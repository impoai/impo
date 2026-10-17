import XCTest

/// Run the synthetic fixture on port 3043 with --conversation-delay-ms 5000.
@MainActor final class ChatActivityUITests: XCTestCase {
    func testIdleChatNeverShowsThinkingOnColdLaunchRelaunchOrForeground() {
        continueAfterFailure = false
        let app = XCUIApplication()
        let arguments = ["--show-main", "--live-backend", "http://127.0.0.1:3043", "--permission-preview", "allowed"]
        app.launchArguments = ["--reset-demo", "--reset-conversation-cache"] + arguments
        app.launch()
        assertIdleWhileSynchronizing(app)
        let newest = app.staticTexts["Help me make room for a good day."]
        XCTAssertTrue(newest.waitForExistence(timeout: 15), app.debugDescription)
        XCTAssertFalse(app.descendants(matching: .any)["chat.thinking"].exists)
        capture("Idle cold launch", app)

        app.terminate()
        app.launchArguments = arguments
        app.launch()
        XCTAssertTrue(newest.waitForExistence(timeout: 3), "Cached messages should appear without waiting for history")
        assertIdleWhileSynchronizing(app)
        capture("Idle cached relaunch", app)

        XCUIDevice.shared.press(.home)
        app.activate()
        assertIdleWhileSynchronizing(app)
        capture("Idle foreground resume", app)
    }

    /// Separate from the delayed-history scenario; run the ordinary fixture on 3060.
    func testSendCorrectionWhileReplyIsRunning() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--reset-demo", "--reset-conversation-cache", "--show-main", "--live-backend", "http://127.0.0.1:3060", "--permission-preview", "allowed"]
        app.launch()
        let input = app.textViews["chat.input"]
        XCTAssertTrue(input.waitForExistence(timeout: 10))
        input.tap(); input.typeText("slow steering original")
        app.buttons["chat.send"].tap()
        XCTAssertTrue(app.descendants(matching: .any)["chat.thinking"].waitForExistence(timeout: 5))
        input.tap(); input.typeText("Updated steering request")
        XCTAssertTrue(app.buttons["chat.send"].isEnabled)
        capture("Send remains available during a reply", app)
        app.buttons["chat.send"].tap()
        XCTAssertTrue(input.isHittable)
        XCTAssertEqual(input.value as? String, "")
        // Server acceptance and terminal state are checked through the fixture history;
        // keep this UI test on the composer, including its ability to accept the next edit.
        input.tap(); input.typeText("Ready for the next correction")
        XCTAssertTrue(app.buttons["chat.send"].isEnabled)
        capture("Correction accepted and reply completed", app)
    }

    private func assertIdleWhileSynchronizing(_ app: XCUIApplication) {
        XCTAssertTrue(app.textViews["chat.input"].waitForExistence(timeout: 10))
        // Keep the API request pending while observing the actual rendered row.
        // An assertion only after history completes would miss the startup flash.
        for _ in 0..<8 {
            XCTAssertFalse(app.descendants(matching: .any)["chat.thinking"].exists,
                           "Reading conversation history must not show Thinking")
            Thread.sleep(forTimeInterval: 0.2)
        }
    }

    private func capture(_ name: String, _ app: XCUIApplication) {
        let shot = XCTAttachment(screenshot: app.screenshot())
        shot.name = name; shot.lifetime = .keepAlways; add(shot)
    }
}
