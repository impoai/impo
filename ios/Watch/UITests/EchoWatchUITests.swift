import XCTest

/// A local recording does not require a reachable or foreground iPhone.
@MainActor final class EchoWatchUITests: XCTestCase {
    func testEnergyDiagnosticsShowsLocalSamplesWithoutStartingRecording() {
        let app = XCUIApplication(); app.launchArguments = ["--watch-question-fixture"]; app.launch()
        XCTAssertTrue(app.buttons["watch.ask"].waitForExistence(timeout: 15))
        for _ in 0..<4 { app.swipeUp() }
        XCTAssertFalse(app.buttons["Energy diagnostics"].exists, "Diagnostics stay hidden without the iPhone Debug preference")
        app.terminate()
        app.launchArguments.append("--watch-debug-mode"); app.launch()
        let diagnostics = app.buttons["Energy diagnostics"]
        for _ in 0..<8 where !diagnostics.isHittable { app.swipeUp() }
        XCTAssertTrue(diagnostics.waitForExistence(timeout: 5)); diagnostics.tap()
        XCTAssertTrue(app.staticTexts.matching(NSPredicate(format: "label CONTAINS 'Battery:' AND label CONTAINS 'Thermal:'")).firstMatch.waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["watch.energy.send"].exists)
        let image = XCTAttachment(screenshot: app.screenshot()); image.name = "Watch energy diagnostics"; image.lifetime = .keepAlways; add(image)
        app.terminate()
        app.launchArguments = ["--watch-question-fixture"]; app.launch()
        XCTAssertTrue(app.buttons["watch.ask"].waitForExistence(timeout: 15))
        for _ in 0..<4 { app.swipeUp() }
        XCTAssertFalse(app.buttons["Energy diagnostics"].exists, "Debug mode is not enabled by the Watch build configuration")
        XCTAssertFalse(app.buttons["watch.energy.send"].exists)
    }

    func testRecordingReachesMainChatThroughPairedPhone() throws {
        guard ProcessInfo.processInfo.environment["IMPO_WATCH_PAIRED_DELIVERY"] == "1" else {
            throw XCTSkip("Requires an isolated paired phone running the local API fixture")
        }
        let app = XCUIApplication()
        app.launch()
        XCTAssertTrue(app.buttons["watch.ask"].waitForExistence(timeout: 15))
        app.buttons["watch.ask"].tap()
        for host in [app, XCUIApplication(bundleIdentifier: "com.apple.springboard")] {
            let allow = host.buttons["Allow"]
            if allow.waitForExistence(timeout: 2) { allow.tap() }
        }
        guard app.buttons["watch.question.send"].waitForExistence(timeout: 15) else {
            XCTFail("Microphone capture did not start: \(app.debugDescription)")
            return
        }
        sleep(3)
        app.buttons["watch.question.send"].tap()
        let sent = app.staticTexts.matching(NSPredicate(format: "identifier BEGINSWITH %@ AND label == %@", "watch.question.status.", "Sent to Main Chat")).firstMatch
        XCTAssertTrue(sent.waitForExistence(timeout: 40), app.debugDescription)
        let capture = XCTAttachment(screenshot: app.screenshot()); capture.name = "Paired phone server receipt"; capture.lifetime = .keepAlways; add(capture)
    }

    func testAskImpoRecordsImmediatelyAndReplacesTheLatestOfflineClip() {
        let app = XCUIApplication()
        app.launchArguments = ["--watch-question-fixture"]
        app.launch()
        XCTAssertTrue(app.buttons["watch.ask"].waitForExistence(timeout: 15))
        let shortcuts = XCTAttachment(screenshot: app.screenshot()); shortcuts.name = "Distinct Watch shortcut artwork"; shortcuts.lifetime = .keepAlways; add(shortcuts)
        app.buttons["watch.ask"].tap()
        for host in [app, XCUIApplication(bundleIdentifier: "com.apple.springboard")] {
            let allow = host.buttons["Allow"]
            if allow.waitForExistence(timeout: 2) { allow.tap() }
        }
        let send = app.buttons["watch.question.send"]
        XCTAssertTrue(send.waitForExistence(timeout: 15), app.debugDescription)
        XCTAssertTrue(app.staticTexts["watch.question.recording"].exists)
        XCTAssertEqual(app.textFields.count, 0)
        sleep(2); send.tap()
        let status = app.staticTexts.matching(NSPredicate(format: "identifier BEGINSWITH %@", "watch.question.status.")).firstMatch
        XCTAssertTrue(status.waitForExistence(timeout: 5), app.debugDescription)
        XCTAssertEqual(status.label, "Saved on this watch")
        let first = status.identifier
        XCTAssertFalse(first.isEmpty)
        let capture = XCTAttachment(screenshot: app.screenshot()); capture.name = "Latest offline voice recording"; capture.lifetime = .keepAlways; add(capture)
        app.buttons["watch.question.again"].tap()
        XCTAssertTrue(send.waitForExistence(timeout: 5))
        sleep(2); send.tap()
        XCTAssertTrue(status.waitForExistence(timeout: 5))
        XCTAssertNotEqual(status.identifier, first)
        app.terminate(); app.launch(); app.buttons["watch.ask"].tap()
        XCTAssertTrue(send.waitForExistence(timeout: 10), "Reopening starts recording without text input")
        sleep(1); send.tap()
        XCTAssertTrue(status.waitForExistence(timeout: 5))
        XCTAssertEqual(status.label, "Saved on this watch")
        XCTAssertEqual(app.textFields.count, 0)
    }

    func testRecordingUsesTheWatchAndSavesAfterStop() throws {
        let app = XCUIApplication(); app.launch()
        let oneHour = app.buttons["watch.length.1h"]
        XCTAssertTrue(oneHour.waitForExistence(timeout: 15), app.debugDescription)
        oneHour.tap()
        let springboard = XCUIApplication(bundleIdentifier: "com.apple.springboard")
        for host in [app, springboard] {
            let allow = host.buttons["Allow"]
            if allow.waitForExistence(timeout: 2) { allow.tap() }
        }
        XCTAssertTrue(app.buttons["watch.stop"].waitForExistence(timeout: 15), app.debugDescription)
        XCTAssertTrue(app.staticTexts["Rewind on this watch"].exists)
        let timer = app.staticTexts["watch.rewind.remaining"]
        XCTAssertTrue(timer.isHittable, "Remaining time is visible without scrolling")
        let before = try XCTUnwrap(remainingSeconds(timer.label), timer.label)
        XCTAssertTrue((3500...3600).contains(before), timer.label)
        sleep(2)
        let after = try XCTUnwrap(remainingSeconds(timer.label), timer.label)
        XCTAssertLessThan(after, before, "Remaining time decreases while Rewind runs")
        XCTAssertTrue(app.buttons["watch.stop"].isHittable, "Stop is visible without scrolling")
        let capture = XCTAttachment(screenshot: app.screenshot()); capture.name = "Watch Rewind remaining time"; capture.lifetime = .keepAlways; add(capture)
        app.buttons["watch.stop"].tap()
        XCTAssertTrue(oneHour.waitForExistence(timeout: 10))
        // The recording stays on the watch, owed to the server, until the watch has a credential and a connection.
        XCTAssertTrue(app.staticTexts.matching(NSPredicate(format: "label CONTAINS 'finishing upload'")).firstMatch.waitForExistence(timeout: 5), app.debugDescription)
        XCTAssertTrue(app.buttons["watch.upload"].exists)
    }

    private func remainingSeconds(_ label: String) -> Int? {
        let fields = label.split(separator: ":")
        let values = fields.compactMap { Int($0) }
        guard (2...3).contains(fields.count), values.count == fields.count else { return nil }
        return values.reduce(0) { $0 * 60 + $1 }
    }
}
