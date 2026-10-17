import XCTest

/// Uses only the synthetic loopback API started with --gadgets on port 3048.
@MainActor final class GadgetsUITests: XCTestCase {
    func testDeviceManagementRemainsVisibleWithAccessibilityText() async throws {
        continueAfterFailure = false
        try await control("ready")
        let app = XCUIApplication()
        app.launchArguments = ["--reset-demo", "--show-main", "--live-backend", "http://127.0.0.1:3048", "--permission-preview", "allowed",
            "-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"]
        app.launch()
        let gadgets = app.buttons["tab.gadgets"]
        XCTAssertTrue(gadgets.waitForExistence(timeout: 20)); gadgets.tap()
        let row = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'gadget.row.' AND label CONTAINS 'Desk companion'")).firstMatch
        XCTAssertTrue(row.waitForExistence(timeout: 15))
        XCTAssertTrue(row.label.contains("Impo Desk · Official · Dev"), row.label)
        app.scrollViews.firstMatch.swipeUp()
        row.tap()
        XCTAssertTrue(app.buttons["gadget.options"].waitForExistence(timeout: 10))
        XCTAssertTrue(app.buttons["gadget.options"].isHittable)
        app.segmentedControls["gadget.sections"].buttons["Device"].tap()
        let rename = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'gadget.rename.' AND identifier != 'gadget.rename.save'")).firstMatch
        let remove = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'gadget.remove.'")).firstMatch
        XCTAssertTrue(rename.waitForExistence(timeout: 10))
        XCTAssertTrue(rename.isHittable)
        XCTAssertTrue(remove.isHittable)
        XCTAssertGreaterThanOrEqual(remove.frame.height, 44)
        capture(app, "Gadget management — accessibility text")
        remove.tap()
        XCTAssertTrue(app.alerts.buttons["Remove gadget"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["This disconnects the gadget from your account. Its conversation is kept in Conversations. Set it up again to reconnect."].exists)
    }

    func testDetailEdgeBackResetsAndManagementRemainsReachableInBothThemes() async throws {
        continueAfterFailure = false
        let app = XCUIApplication()
        for theme in ["light", "dark"] {
            try await control("ready")
            app.launchArguments = ["--reset-demo", "--show-main", "--live-backend", "http://127.0.0.1:3048", "--permission-preview", "allowed", "-impo.appearance", theme]
            app.launch()
            XCTAssertTrue(app.buttons["tab.gadgets"].waitForExistence(timeout: 20))
            app.buttons["tab.gadgets"].tap()
            let desk = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'gadget.row.' AND label CONTAINS 'Desk companion'")).firstMatch
            XCTAssertTrue(desk.waitForExistence(timeout: 15))
            XCTAssertTrue(desk.label.contains("Connected"))
            capture(app, "\(theme) Connected gadget list")
            desk.tap()
            XCTAssertTrue(app.textViews["task.detail.input"].waitForExistence(timeout: 15))
            capture(app, "\(theme) Connected gadget conversation")
            for section in ["Conversation", "Device"] {
                if section == "Device" {
                    desk.tap()
                    app.segmentedControls["gadget.sections"].buttons["Device"].tap()
                    capture(app, "\(theme) Styled gadget device")
                    app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'gadget.remove.'")).firstMatch.tap()
                    XCTAssertTrue(app.alerts.buttons["Cancel"].waitForExistence(timeout: 5))
                    capture(app, "\(theme) Compact removal alert")
                    app.alerts.buttons["Cancel"].tap()
                }
                let back = app.buttons["gadget.back"]
                let originalX = back.frame.minX
                app.coordinate(withNormalizedOffset: CGVector(dx: 0.02, dy: 0.45))
                    .press(forDuration: 0.05, thenDragTo: app.coordinate(withNormalizedOffset: CGVector(dx: 0.12, dy: 0.45)), withVelocity: .slow, thenHoldForDuration: 0.3)
                try await Task.sleep(for: .milliseconds(500))
                XCTAssertTrue(back.exists, "A short edge drag must keep the detail open")
                XCTAssertEqual(back.frame.minX, originalX, accuracy: 2, "An incomplete drag must reset the page offset")
                app.coordinate(withNormalizedOffset: CGVector(dx: 0.4, dy: 0.45))
                    .press(forDuration: 0.05, thenDragTo: app.coordinate(withNormalizedOffset: CGVector(dx: 0.85, dy: 0.45)))
                XCTAssertTrue(back.exists, "A drag away from the edge must not navigate back")
                swipeBack(app)
                XCTAssertTrue(desk.waitForExistence(timeout: 5), "A full edge swipe must return from \(section)")
            }
            app.terminate()
        }
    }

    func testCustomGadgetsShowTheirBindingAndOnlyNotSetUpDetailsPointToThePlatform() async throws {
        continueAfterFailure = false
        try await control("ready")
        let app = XCUIApplication()
        app.launchArguments = ["--reset-demo", "--show-main", "--live-backend", "http://127.0.0.1:3048", "--permission-preview", "allowed"]
        app.launch()
        if app.buttons["Not now"].waitForExistence(timeout: 3) { app.buttons["Not now"].tap() }
        XCTAssertTrue(app.buttons["tab.gadgets"].waitForExistence(timeout: 20)); app.buttons["tab.gadgets"].tap()
        let row = { (name: String) in app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'gadget.row.' AND label CONTAINS %@", name)).firstMatch }
        XCTAssertTrue(row("Kitchen companion").waitForExistence(timeout: 15))
        XCTAssertTrue(row("Kitchen companion").label.contains("Kitchen Timer · Custom"), row("Kitchen companion").label)
        let workshop = row("Workshop prototype")
        XCTAssertTrue(workshop.waitForExistence(timeout: 5))
        XCTAssertTrue(workshop.label.contains("Custom · Not set up"), workshop.label)
        XCTAssertFalse(workshop.label.contains("developer platform"), workshop.label)
        XCTAssertFalse(app.staticTexts["gadget.setup.hint"].exists)
        workshop.tap()
        XCTAssertTrue(app.segmentedControls["gadget.sections"].waitForExistence(timeout: 10))
        app.segmentedControls["gadget.sections"].buttons["Device"].tap()
        let hint = app.staticTexts["gadget.setup.hint"]
        XCTAssertTrue(hint.waitForExistence(timeout: 5))
        XCTAssertTrue(hint.label.contains("Describe this gadget on the Impo developer platform to give the agent its instructions."), hint.label)
        capture(app, "Gadget not set up")
        swipeBack(app)
        XCTAssertTrue(row("Desk companion").waitForExistence(timeout: 5)); row("Desk companion").tap()
        XCTAssertTrue(app.segmentedControls["gadget.sections"].waitForExistence(timeout: 10))
        app.segmentedControls["gadget.sections"].buttons["Device"].tap()
        XCTAssertTrue(app.descendants(matching: .any)["gadget.origin"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.staticTexts["gadget.setup.hint"].exists)
        app.terminate()
    }

    func testRenamePersistsAndRemovalRequiresConfirmation() async throws {
        continueAfterFailure = false
        let app = XCUIApplication()
        try await control("ready")
        app.launchArguments = ["--reset-demo", "--show-main", "--live-backend", "http://127.0.0.1:3048", "--permission-preview", "allowed"]
        app.launch()
        if app.buttons["Not now"].waitForExistence(timeout: 3) { app.buttons["Not now"].tap() }
        XCTAssertTrue(app.buttons["tab.gadgets"].waitForExistence(timeout: 20)); app.buttons["tab.gadgets"].tap()
        let desk = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'gadget.row.' AND label CONTAINS 'Desk companion'")).firstMatch
        XCTAssertTrue(desk.waitForExistence(timeout: 15)); desk.tap()
        let options = app.buttons["gadget.options"]
        XCTAssertTrue(options.waitForExistence(timeout: 10))
        XCTAssertGreaterThanOrEqual(options.frame.height, 44)
        options.tap(); app.buttons["Rename gadget"].tap()
        let name = app.textFields["gadget.rename.name"]
        XCTAssertTrue(name.waitForExistence(timeout: 5))
        name.coordinate(withNormalizedOffset: CGVector(dx: 0.95, dy: 0.5)).tap()
        name.typeText(String(repeating: XCUIKeyboardKey.delete.rawValue, count: "Desk companion".count))
        XCTAssertFalse(app.buttons["gadget.rename.save"].isEnabled)
        name.typeText("Studio companion")
        app.buttons["gadget.rename.save"].tap()
        XCTAssertTrue(app.staticTexts["Studio companion"].waitForExistence(timeout: 10))
        capture(app, "Renamed gadget conversation")
        app.terminate(); app.launch()
        if app.buttons["Not now"].waitForExistence(timeout: 3) { app.buttons["Not now"].tap() }
        XCTAssertTrue(app.buttons["tab.gadgets"].waitForExistence(timeout: 20)); app.buttons["tab.gadgets"].tap()
        let renamed = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'gadget.row.' AND label CONTAINS 'Studio companion'")).firstMatch
        XCTAssertTrue(renamed.waitForExistence(timeout: 15)); renamed.tap()
        XCTAssertTrue(app.textViews["task.detail.input"].waitForExistence(timeout: 15), "Renaming must preserve the gadget's conversation")
        app.segmentedControls["gadget.sections"].buttons["Device"].tap()
        XCTAssertTrue(app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'gadget.rename.' AND identifier != 'gadget.rename.save'")).firstMatch.exists)
        let remove = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'gadget.remove.'")).firstMatch
        XCTAssertTrue(remove.exists)
        XCTAssertGreaterThanOrEqual(remove.frame.height, 44)
        capture(app, "Gadget device management")
        remove.tap()
        XCTAssertTrue(app.alerts.buttons["Remove gadget"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.alerts.buttons["Cancel"].isHittable)
        app.alerts.buttons["Cancel"].tap()
        XCTAssertTrue(app.staticTexts["Studio companion"].exists)
        remove.tap()
        app.alerts.buttons["Remove gadget"].tap()
        let kitchen = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'gadget.row.' AND label CONTAINS 'Kitchen companion'")).firstMatch
        XCTAssertTrue(kitchen.waitForExistence(timeout: 15))
        XCTAssertFalse(renamed.exists)
        capture(app, "Gadget removed from account")
        app.terminate()
        try await control("ready")
    }

    func testPrimaryNavigationDeviceConversationAndEchoInBothThemes() async throws {
        continueAfterFailure = false
        let app = XCUIApplication()
        for theme in ["light", "dark"] {
            try await control("ready")
            app.launchArguments = ["--reset-demo", "--show-main", "--live-backend", "http://127.0.0.1:3048", "--permission-preview", "allowed", "-impo.appearance", theme]
            app.launch()
            for (id, label) in [("chat", "Main Chat"), ("today", "Today"), ("gadgets", "Gadgets"), ("memories", "Rewind")] {
                let tab = app.buttons["tab.\(id)"]
                XCTAssertTrue(tab.waitForExistence(timeout: 20))
                XCTAssertEqual(tab.label, label)
                XCTAssertEqual(tab.staticTexts.count, 0, "Dock destinations keep accessible names without captions")
                XCTAssertGreaterThanOrEqual(tab.frame.height, 44)
            }
            let mainInput = app.textViews["chat.input"]
            mainInput.tap(); mainInput.typeText("Keep this main draft")
            app.buttons["chat.sidebar"].tap()
            app.buttons["sidebar.gadgets"].tap()
            XCTAssertFalse(app.textViews["chat.input"].exists, "The gadget destination must not send through the main composer")
            let desk = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'gadget.row.' AND label CONTAINS 'Desk companion'")).firstMatch
            XCTAssertTrue(desk.waitForExistence(timeout: 15))
            XCTAssertTrue(desk.label.contains("Connected"))
            capture(app, "\(theme) Gadgets")
            desk.tap()
            XCTAssertTrue(app.textViews["task.detail.input"].waitForExistence(timeout: 15))
            XCTAssertFalse(app.buttons["task.back"].exists, "The conversation is embedded in the gadget's page")
            let event = UUID().uuidString
            try await control("event", event: event)
            XCTAssertTrue(app.staticTexts.containing(NSPredicate(format: "label CONTAINS %@", event)).firstMatch.waitForExistence(timeout: 15))
            capture(app, "\(theme) Gadget conversation")
            let draft = app.textViews["task.detail.input"]
            draft.tap(); draft.typeText("Keep my gadget draft")
            app.segmentedControls["gadget.sections"].buttons["Device"].tap()
            XCTAssertTrue(app.staticTexts["Capabilities"].waitForExistence(timeout: 5))
            XCTAssertTrue(app.staticTexts["Event triggers"].exists)
            capture(app, "\(theme) Gadget device")
            app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'gadget.remove.'")).firstMatch.tap()
            XCTAssertTrue(app.alerts.buttons["Remove gadget"].waitForExistence(timeout: 5))
            XCTAssertTrue(app.alerts.buttons["Cancel"].isHittable)
            capture(app, "\(theme) Gadget removal confirmation")
            app.alerts.buttons["Cancel"].tap()
            app.segmentedControls["gadget.sections"].buttons["Conversation"].tap()
            let input = app.textViews["task.detail.input"]
            XCTAssertTrue(input.waitForExistence(timeout: 10))
            XCTAssertEqual(input.value as? String, "Keep my gadget draft")
            app.buttons["task.detail.send"].tap()
            swipeBack(app)
            XCTAssertTrue(desk.waitForExistence(timeout: 5))
            desk.tap()
            app.segmentedControls["gadget.sections"].buttons["Device"].tap()
            app.coordinate(withNormalizedOffset: CGVector(dx: 0.4, dy: 0.45))
                .press(forDuration: 0.05, thenDragTo: app.coordinate(withNormalizedOffset: CGVector(dx: 0.85, dy: 0.45)))
            XCTAssertTrue(app.buttons["gadget.back"].exists, "A drag away from the edge must not navigate back")
            swipeBack(app)
            XCTAssertTrue(desk.waitForExistence(timeout: 5))
            let kitchen = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'gadget.row.' AND label CONTAINS 'Kitchen companion'")).firstMatch
            XCTAssertTrue(kitchen.waitForExistence(timeout: 5)); kitchen.tap()
            XCTAssertTrue(app.staticTexts["gadget.offline"].waitForExistence(timeout: 5))
            XCTAssertTrue(app.textViews["task.detail.input"].waitForExistence(timeout: 10))
            capture(app, "\(theme) Offline conversation")
            app.buttons["gadget.back"].tap()
            app.buttons["tab.chat"].tap()
            XCTAssertEqual(app.textViews["chat.input"].value as? String, "Keep this main draft")
            app.buttons["chat.sidebar"].tap()
            XCTAssertTrue(app.staticTexts["Conversations"].waitForExistence(timeout: 5))
            XCTAssertFalse(app.buttons.matching(identifier: "task.row").matching(NSPredicate(format: "label CONTAINS 'standing channel for the gadget'")).firstMatch.exists)
            XCTAssertTrue(app.buttons.matching(identifier: "task.row").matching(NSPredicate(format: "label CONTAINS 'research notes'")).firstMatch.exists, "An ordinary conversation with a similar name stays visible")
            app.buttons["sidebar.scheduled"].tap()
            XCTAssertTrue(app.staticTexts["Triggers"].waitForExistence(timeout: 5))
            app.buttons["Close"].tap()
            app.buttons["tab.memories"].tap()
            XCTAssertTrue(app.buttons["listening.toggle"].waitForExistence(timeout: 5))
            XCTAssertTrue(app.buttons["listening.toggle"].isHittable)
            capture(app, "\(theme) Memories Rewind entry")
            app.terminate()
        }
    }

    func testFailedRefreshKeepsDevicesAndEmptyStateIsExplicit() async throws {
        continueAfterFailure = false
        let app = XCUIApplication()
        try await control("ready")
        app.launchArguments = ["--reset-demo", "--show-main", "--live-backend", "http://127.0.0.1:3048", "--permission-preview", "allowed"]
        app.launch()
        XCTAssertTrue(app.buttons["tab.gadgets"].waitForExistence(timeout: 20)); app.buttons["tab.gadgets"].tap()
        let row = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'gadget.row.'")).firstMatch
        XCTAssertTrue(row.waitForExistence(timeout: 15))
        try await control("error")
        XCTAssertTrue(app.otherElements["gadgets.error"].waitForExistence(timeout: 20) || app.staticTexts["Couldn't refresh your gadgets. Check your connection and try again."].exists)
        XCTAssertTrue(row.exists)
        XCTAssertFalse(app.otherElements["gadgets.empty"].exists)
        try await control("empty")
        app.buttons["Try again"].tap()
        XCTAssertTrue(app.staticTexts["A proactive agent, always around you."].waitForExistence(timeout: 10), "an account without gadgets sees the introduction and the Pro offer")
        capture(app, "Gadgets introduction slogan")
        XCTAssertFalse(row.exists)
        try await control("ready")
    }

    private func control(_ mode: String, event: String = "") async throws {
        var request = URLRequest(url: URL(string: "http://127.0.0.1:3048/fixture/gadgets?mode=\(mode)&event=\(event)")!)
        request.httpMethod = "POST"
        let (_, response) = try await URLSession.shared.data(for: request)
        XCTAssertEqual((response as? HTTPURLResponse)?.statusCode, 200)
    }

    private func capture(_ app: XCUIApplication, _ name: String) {
        let shot = XCTAttachment(screenshot: app.screenshot())
        shot.name = name; shot.lifetime = .keepAlways; add(shot)
    }

    private func swipeBack(_ app: XCUIApplication) {
        app.coordinate(withNormalizedOffset: CGVector(dx: 0.02, dy: 0.45))
            .press(forDuration: 0.05, thenDragTo: app.coordinate(withNormalizedOffset: CGVector(dx: 0.8, dy: 0.45)))
    }
}
