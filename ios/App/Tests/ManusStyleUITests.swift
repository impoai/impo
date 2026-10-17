import XCTest

@MainActor final class ManusStyleUITests: XCTestCase {
    func testActivityReplacesOneLineAndDisappearsWhenFinished() {
        continueAfterFailure = false
        let app = XCUIApplication()
        for appearance in ["light", "dark"] {
            app.launchArguments = ["--reset-demo", "--manus-style-fixture", "-impo.appearance", appearance]
            app.launch()
            let row = app.descendants(matching: .any)["style.activity"].firstMatch
            XCTAssertTrue(row.waitForExistence(timeout: 15))
            let initialHeight = row.frame.height
            for index in 1...12 {
                app.buttons["style.next"].tap()
                XCTAssertTrue(row.label.contains("Checking calendar \(index)"))
                XCTAssertEqual(row.frame.height, initialHeight, accuracy: 1)
                XCTAssertFalse(app.staticTexts["Raw command arguments must stay hidden"].exists)
                XCTAssertFalse(app.staticTexts["Raw result must stay hidden"].exists)
            }
            capture(app, "Rebyte typography and one-line activity — \(appearance)")
            app.buttons["style.finish"].tap()
            XCTAssertTrue(row.waitForNonExistence(timeout: 5))
            app.terminate()
        }
    }

    func testActivityStaysOneLineWithAccessibilityText() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--reset-demo", "--manus-style-fixture", "-impo.appearance", "light",
                               "-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"]
        app.launch()
        let row = app.descendants(matching: .any)["style.activity"].firstMatch
        XCTAssertTrue(row.waitForExistence(timeout: 15))
        let height = row.frame.height
        app.buttons["style.next"].tap()
        XCTAssertEqual(row.frame.height, height, accuracy: 1)
        XCTAssertLessThanOrEqual(row.frame.width, app.frame.width - 32)
        XCTAssertTrue(row.label.contains("for an afternoon walk and creative time"), "VoiceOver retains the full summary")
        XCTAssertTrue(row.isHittable)
        capture(app, "One-line activity — accessibility text")
        app.terminate()
    }

    func testToolAndCommandDetailsAppearInTheSingleActivityRow() {
        continueAfterFailure = false
        let app = XCUIApplication()
        for appearance in ["light", "dark"] {
            app.launchArguments = ["--reset-demo", "--manus-style-fixture", "--tool-activity-fixture", "-impo.appearance", appearance]
            app.launch()
            let row = app.descendants(matching: .any)["style.activity"].firstMatch
            XCTAssertTrue(row.waitForExistence(timeout: 15))
            let height = row.frame.height
            for summary in ["Using calendar.search_events", "Running npm test", "Checking available dates for an afternoon walk and creative time"] {
                app.buttons["style.next"].tap()
                XCTAssertEqual(row.label, summary)
                XCTAssertEqual(row.frame.height, height, accuracy: 1)
                XCTAssertFalse(app.staticTexts["Raw result must stay hidden"].exists)
                capture(app, "Tool summary — \(appearance) — \(summary)")
            }
            app.buttons["style.finish"].tap()
            XCTAssertTrue(row.waitForNonExistence(timeout: 5))
            app.terminate()
        }
    }

    private func capture(_ app: XCUIApplication, _ name: String) {
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = name; attachment.lifetime = .keepAlways; add(attachment)
    }
}
