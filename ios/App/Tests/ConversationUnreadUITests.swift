import XCTest

@MainActor final class ConversationUnreadUITests: XCTestCase {
    func testNewMessagesCountAndClearWithoutMovingTheReader() {
        continueAfterFailure = false
        let app = XCUIApplication()
        for appearance in ["light", "dark"] {
            app.launchArguments = ["--conversation-unread-fixture", "-impo.appearance", appearance]
            app.launch()
            let list = app.scrollViews["unreadFixture.scroll"]
            XCTAssertTrue(list.waitForExistence(timeout: 15))
            list.swipeDown()
            let latest = app.buttons["unreadFixture.latest"]
            XCTAssertTrue(latest.waitForExistence(timeout: 5))
            app.buttons["unreadFixture.older"].tap()
            XCTAssertEqual(latest.value as? String, "0")
            app.buttons["unreadFixture.add"].tap()
            XCTAssertTrue(app.staticTexts["1 new message"].waitForExistence(timeout: 5))
            app.buttons["unreadFixture.add"].tap()
            XCTAssertTrue(app.staticTexts["2 new messages"].waitForExistence(timeout: 5))
            XCTAssertEqual(latest.value as? String, "2")
            XCTAssertGreaterThanOrEqual(latest.frame.height, 44)
            let attachment = XCTAttachment(screenshot: app.screenshot())
            attachment.name = "New messages below — \(appearance)"; attachment.lifetime = .keepAlways; add(attachment)
            latest.tap()
            XCTAssertTrue(latest.waitForNonExistence(timeout: 5))
            app.terminate()
        }
    }
}
