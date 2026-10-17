import XCTest

/// Uses only the shared synthetic --day-history --long-history 120 --gadgets fixture on 3048.
@MainActor final class ChatDaySeparatorUITests: XCTestCase {
    func testMainChatDatesAndDelayedPrependPreserveTheReadingPosition() throws {
        continueAfterFailure = false
        let app = launch("light", paging: true)
        XCTAssertTrue(app.staticTexts["Help me make room for a good day."].waitForExistence(timeout: 20))
        let list = app.scrollViews["chat.scroll"]
        list.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.25))
            .press(forDuration: 0.01, thenDragTo: list.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.65)),
                   withVelocity: XCUIGestureVelocity(rawValue: 240), thenHoldForDuration: 0.3)
        let visible = list.staticTexts.matching(NSPredicate(format: "label BEGINSWITH 'Question '")).allElementsBoundByIndex
            .first { $0.isHittable && $0.frame.minY > list.frame.minY + 40 && $0.frame.maxY < list.frame.maxY - 40 }
        let label = try XCTUnwrap(visible, app.debugDescription).label
        let anchor = list.staticTexts.matching(NSPredicate(format: "label == %@", label)).firstMatch
        let before = anchor.frame.minY
        let load = app.buttons["chat.test.loadOlder"]
        let count = try XCTUnwrap(Int(load.value as? String ?? ""))
        load.tap()
        let loaded = expectation(for: NSPredicate { _, _ in Int(load.value as? String ?? "0") ?? 0 > count }, evaluatedWith: app)
        wait(for: [loaded], timeout: 12)
        XCTAssertEqual(anchor.frame.minY, before, accuracy: 3, "Prepending a same-day page must preserve the message body position")
        capture("Main Chat after a dated history prepend", app)

        app.buttons["chat.search"].tap()
        let search = app.textFields["chat.search.field"]
        XCTAssertTrue(search.waitForExistence(timeout: 5))
        search.tap(); search.typeText("Help me make room")
        XCTAssertTrue(separator("Today", in: app).waitForExistence(timeout: 5))
        capture("Main Chat Today search result", app)
        search.tap(); search.typeText(String(repeating: XCUIKeyboardKey.delete.rawValue, count: "Help me make room".count))
        search.typeText("Question 81 of")
        XCTAssertTrue(separator("Yesterday", in: app).waitForExistence(timeout: 5))
        XCTAssertFalse(separator("Today", in: app).exists)
        capture("Main Chat Yesterday search result", app)
        app.terminate()
    }

    func testConversationAndGadgetDatesInBothAppearances() async throws {
        continueAfterFailure = false
        for theme in ["light", "dark"] {
            let app = launch(theme)
            XCTAssertTrue(app.buttons["chat.sidebar"].waitForExistence(timeout: 20))
            app.buttons["chat.sidebar"].tap()
            let conversation = app.buttons.matching(NSPredicate(format: "identifier == 'task.row' AND label CONTAINS 'Plan a quiet weekend'")).firstMatch
            XCTAssertTrue(conversation.waitForExistence(timeout: 10)); conversation.tap()
            XCTAssertTrue(app.textViews["task.detail.input"].waitForExistence(timeout: 15))
            try await verifyDays(app, name: "\(theme) Conversation")
            app.buttons["task.back"].tap()
            app.buttons["tab.gadgets"].tap()
            let gadget = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'gadget.row.' AND label CONTAINS 'Desk companion'")).firstMatch
            XCTAssertTrue(gadget.waitForExistence(timeout: 10)); gadget.tap()
            XCTAssertTrue(app.textViews["task.detail.input"].waitForExistence(timeout: 15))
            try await verifyDays(app, name: "\(theme) Gadget conversation")
            app.terminate()
        }
    }

    private func launch(_ theme: String, paging: Bool = false) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments = ["--reset-demo", "--show-main", "--live-backend", "http://127.0.0.1:3048",
            "--permission-preview", "allowed", "--reset-conversation-cache", "-impo.appearance", theme]
        if paging { app.launchArguments.append("--history-page-control") }
        app.launch()
        return app
    }

    private func separator(_ label: String, in app: XCUIApplication) -> XCUIElement {
        app.descendants(matching: .any).matching(NSPredicate(format: "identifier == 'chat.daySeparator' AND label == %@", label)).firstMatch
    }

    private func verifyDays(_ app: XCUIApplication, name: String) async throws {
        let (data, _) = try await URLSession.shared.data(from: URL(string: "http://127.0.0.1:3048/fixture/chat-days")!)
        let fixture = try XCTUnwrap(JSONSerialization.jsonObject(with: data) as? [String: Any])
        let formatter = ISO8601DateFormatter(); formatter.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        let now = try XCTUnwrap(formatter.date(from: try XCTUnwrap(fixture["now"] as? String)))
        var calendar = Calendar(identifier: .gregorian); calendar.timeZone = .current
        let earlier = try XCTUnwrap(calendar.date(byAdding: .day, value: -3, to: now))
        let display = DateFormatter(); display.locale = Locale(identifier: "en_US_POSIX"); display.calendar = calendar
        display.timeZone = .current; display.dateFormat = "MMM d, yyyy"
        let expected: Set<String> = ["Today", "Yesterday", display.string(from: earlier)]
        var seen = Set<String>()
        for attempt in 0..<9 {
            for label in expected {
                let heading = separator(label, in: app)
                if heading.exists && heading.isHittable && heading.frame.minY > 90 && heading.frame.maxY < app.frame.maxY - 140 {
                    if seen.insert(label).inserted { capture("\(name) visible \(label)", app) }
                }
            }
            if attempt == 0 { capture("\(name) newest messages", app) }
            if seen == expected { break }
            app.scrollViews.firstMatch.swipeDown(velocity: .fast)
        }
        XCTAssertEqual(seen, expected, app.debugDescription)
        capture("\(name) older date headings", app)
        for label in expected {
            XCTAssertLessThanOrEqual(app.descendants(matching: .any).matching(NSPredicate(format: "identifier == 'chat.daySeparator' AND label == %@", label)).count, 1,
                                     "Unknown message times must not duplicate a same-day heading")
        }
    }

    private func capture(_ name: String, _ app: XCUIApplication) {
        let image = XCTAttachment(screenshot: app.screenshot()); image.name = name; image.lifetime = .keepAlways; add(image)
    }
}
