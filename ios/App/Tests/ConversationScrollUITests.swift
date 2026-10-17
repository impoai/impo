import XCTest

/// Uses the real main conversation and local variable-height history fixture on port 3024.
@MainActor final class ConversationScrollUITests: XCTestCase {
    func testTaskConversationFollowsTheNewReply() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--reset-demo", "--show-main", "--live-backend", "http://127.0.0.1:3024",
                               "--permission-preview", "allowed"]
        app.launch()
        XCTAssertTrue(app.buttons["chat.sidebar"].waitForExistence(timeout: 20))
        app.buttons["chat.sidebar"].tap()
        let task = app.buttons["task.row"].firstMatch
        XCTAssertTrue(task.waitForExistence(timeout: 10)); task.tap()
        let replies = app.descendants(matching: .any).matching(identifier: "task.message.assistant")
        XCTAssertTrue(replies.firstMatch.waitForExistence(timeout: 10))
        let count = replies.count
        let input = app.textViews["task.detail.input"]
        XCTAssertTrue(input.waitForExistence(timeout: 10))
        input.tap(); input.typeText("A short follow-up for the scroll regression.")
        app.buttons["task.detail.send"].tap()
        let received = expectation(for: NSPredicate { _, _ in replies.count > count }, evaluatedWith: app)
        wait(for: [received], timeout: 15)
        XCTAssertTrue(app.staticTexts["A short follow-up for the scroll regression."].exists)
        XCTAssertFalse(app.buttons["task.scrollToBottom"].exists)
    }

    /// A delayed page can arrive after the reader has moved away from its trigger.
    /// Uses a fresh synthetic conversation on port 3025, with 120 short history entries.
    func testDelayedHistoryPageKeepsTheExactReadingPosition() throws {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--reset-demo", "--show-main", "--live-backend", "http://127.0.0.1:3025",
                               "--permission-preview", "allowed", "--reset-conversation-cache", "--history-page-control"]
        app.launch()
        XCTAssertTrue(app.staticTexts["Help me make room for a good day."].waitForExistence(timeout: 20))
        let list = app.scrollViews["chat.scroll"]
        let from = list.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.25))
        from.press(forDuration: 0.01, thenDragTo: list.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.65)),
                   withVelocity: XCUIGestureVelocity(rawValue: 240), thenHoldForDuration: 0.3)
        Thread.sleep(forTimeInterval: 0.5)
        // Start the real pagination request deterministically; its UI-triggered path is
        // covered separately by ConversationHistoryUITests.
        let load = app.buttons["chat.test.loadOlder"]
        let initialCount = try XCTUnwrap(Int(load.value as? String ?? ""))
        load.tap()
        let visible = list.staticTexts.matching(NSPredicate(format: "label BEGINSWITH 'Question '")).allElementsBoundByIndex
            .first { $0.isHittable && $0.frame.minY > list.frame.minY + 40 && $0.frame.maxY < list.frame.midY + 100 }
        // Pin the message identity: an index-bound XCUIElement can refer to a different
        // message after lazy rows are inserted or recycled.
        let label = try XCTUnwrap(visible, app.debugDescription).label
        let anchor = list.staticTexts.matching(NSPredicate(format: "label == %@", label)).firstMatch
        let before = anchor.frame.minY
        Thread.sleep(forTimeInterval: 11)
        XCTAssertGreaterThan(try XCTUnwrap(Int(load.value as? String ?? "")), initialCount)
        XCTAssertEqual(anchor.frame.minY, before, accuracy: 3, "A delayed older page must not align the old first row to the top")
        let shot = XCTAttachment(screenshot: app.screenshot()); shot.name = "Reading after a delayed history page"; shot.lifetime = .keepAlways; add(shot)
    }

    func testReadingOlderRepliesTracksTheFingerWithoutSnapping() throws {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--reset-demo", "--show-main", "--live-backend", "http://127.0.0.1:3024",
                               "--permission-preview", "allowed", "--scroll-continuity-probe"]
        app.launch()
        XCTAssertTrue(app.staticTexts["Help me make room for a good day."].waitForExistence(timeout: 20))
        Thread.sleep(forTimeInterval: 1)
        let list = app.scrollViews["chat.scroll"]
        for _ in 0..<36 {
            let start = list.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.2))
            let end = list.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.8))
            start.press(forDuration: 0.01, thenDragTo: end, withVelocity: XCUIGestureVelocity(rawValue: 240), thenHoldForDuration: 0.2)
        }
        for _ in 0..<10 { list.swipeUp(velocity: .fast) }
        for _ in 0..<18 { list.swipeDown(velocity: .fast) }
        Thread.sleep(forTimeInterval: 1)
        let probe = app.descendants(matching: .any)["chat.scroll.probe"].firstMatch
        let value = try XCTUnwrap(probe.value as? String)
        let metrics = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(value.utf8)) as? [String: Double])
        let evidence = XCTAttachment(string: value); evidence.name = "Scroll continuity"; evidence.lifetime = .keepAlways; add(evidence)
        let shot = XCTAttachment(screenshot: app.screenshot()); shot.name = "Reading older replies"; shot.lifetime = .keepAlways; add(shot)
        XCTAssertGreaterThan(metrics["samples"] ?? 0, 100)
        XCTAssertLessThan(metrics["dragJump"] ?? .infinity, 35, "Visible replies must track the finger: \(value)")
        XCTAssertLessThan(metrics["idleJump"] ?? .infinity, 3, "Reading position must stay still: \(value)")
        XCTAssertLessThan(metrics["coastJump"] ?? .infinity, 50, "Inertial scrolling must remain continuous: \(value)")
        XCTAssertTrue(app.buttons["chat.scrollToBottom"].exists)
    }
}
