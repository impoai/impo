import XCTest

@MainActor final class IconNavigationUITests: XCTestCase {
    func testNavigationKeepsItsLabelsAndSelectionInBothAppearances() {
        continueAfterFailure = false
        let app = XCUIApplication()
        for appearance in ["light", "dark"] {
            app.launchArguments = ["--show-main", "--live-backend", "http://127.0.0.1:3041", "--permission-preview", "allowed", "-impo.appearance", appearance]
            app.launch()
            for (id, title) in [("chat", "Main Chat"), ("today", "Today"), ("gadgets", "Gadgets"), ("memories", "Rewind")] {
                let button = app.buttons["tab.\(id)"]
                XCTAssertTrue(button.waitForExistence(timeout: 20))
                XCTAssertEqual(button.label, title)
                XCTAssertEqual(button.staticTexts.count, 0, "Destination names remain accessible without visible tab labels")
                XCTAssertGreaterThanOrEqual(button.frame.height, 44)
                button.tap()
                XCTAssertTrue(button.isSelected)
                // Let the dock's short crossfade settle before visual evidence is captured.
                Thread.sleep(forTimeInterval: 0.4)
                let shot = XCTAttachment(screenshot: app.screenshot())
                shot.name = "\(appearance) \(title) icons"; shot.lifetime = .keepAlways; add(shot)
            }
            let rewind = app.buttons["listening.toggle"]
            XCTAssertTrue(rewind.isHittable)
            XCTAssertEqual(rewind.staticTexts.count, 0)
            XCTAssertGreaterThanOrEqual(rewind.frame.height, 44)
            app.terminate()
        }
    }
}
