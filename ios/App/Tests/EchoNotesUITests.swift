import XCTest

@MainActor final class EchoNotesUITests: XCTestCase {
    func testRewindNavigationAndAboutYouInBothAppearances() async throws {
        continueAfterFailure = false
        try await controlSessions("reset")
        for appearance in ["light", "dark"] {
            let app = launchEchoes(["-impo.appearance", appearance])
            XCTAssertEqual(app.buttons["tab.memories"].label, "Rewind")
            XCTAssertFalse(app.segmentedControls["memories.sections"].exists)
            XCTAssertTrue(app.staticTexts["Making room for walks and creative time"].waitForExistence(timeout: 15))
            XCTAssertTrue(app.buttons["listening.toggle"].isHittable)
            capture("Rewind — direct navigation \(appearance)", app)
            app.buttons["tab.chat"].tap(); app.buttons["chat.assistant"].tap()
            app.buttons["assistant.memories"].tap()
            XCTAssertTrue(app.buttons["memories.profile"].waitForExistence(timeout: 10))
            capture("About you — agent memories \(appearance)", app)
            app.buttons["memories.back"].tap()
            XCTAssertTrue(app.buttons["assistant.memories"].waitForExistence(timeout: 5))
            app.buttons["tab.memories"].tap()
            XCTAssertTrue(app.buttons["tab.memories"].isSelected)
            app.terminate()
        }
    }

    func testSpeakerBadgesKeepCitationLinks() async throws {
        continueAfterFailure = false
        try await controlSessions("reset")
        let app = launchEchoes()
        let row = app.buttons.containing(.staticText, identifier: "Making room for walks and creative time").firstMatch
        XCTAssertTrue(row.waitForExistence(timeout: 15)); row.tap()
        let citation = app.links.matching(NSPredicate(format: "label CONTAINS %@", "①")).firstMatch
        XCTAssertTrue(citation.waitForExistence(timeout: 10), app.debugDescription)
        citation.tap()
        XCTAssertTrue(app.buttons["echo.note.open-source"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["Speaker 1"].firstMatch.exists)
        capture("Rewind — speaker badge citation", app)
        app.terminate()
    }

    func testSpeakerEditorSupportsDarkAppearanceAndLargeText() async throws {
        continueAfterFailure = false
        try await controlSessions("reset")
        let app = XCUIApplication()
        app.launchArguments = ["--reset-demo", "--show-main", "--live-backend", "http://127.0.0.1:3059", "--permission-preview", "allowed",
                               "-impo.appearance", "dark", "-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityM"]
        app.launch()
        XCTAssertTrue(app.buttons["tab.memories"].waitForExistence(timeout: 20))
        if app.buttons["Not now"].waitForExistence(timeout: 2) { app.buttons["Not now"].tap() }
        app.buttons["tab.memories"].tap()
        let row = app.buttons.containing(.staticText, identifier: "Making room for walks and creative time").firstMatch
        XCTAssertTrue(row.waitForExistence(timeout: 15)); row.tap()
        let person = app.buttons["echo.person.S0"]
        XCTAssertTrue(person.waitForExistence(timeout: 10)); XCTAssertGreaterThanOrEqual(person.frame.height, 44)
        capture("Rewind — dark large-text people", app)
        person.tap()
        let field = app.textFields["echo.person.name"]
        XCTAssertTrue(field.waitForExistence(timeout: 5)); field.tap(); field.typeText("Alexandra Montgomery")
        XCTAssertTrue(app.buttons["echo.person.save"].isHittable)
        XCTAssertLessThan(app.staticTexts["echo.person.help"].frame.maxY, app.staticTexts["echo.person.saved-heading"].frame.minY)
        capture("Rewind — dark large-text name editor", app)
        app.buttons["echo.person.save"].tap()
        XCTAssertTrue(person.waitForExistence(timeout: 10))
        XCTAssertTrue(person.label.contains("Alexandra Montgomery"))
        XCTAssertGreaterThanOrEqual(person.frame.height, 44)
        XCTAssertLessThanOrEqual(person.frame.maxX, app.frame.maxX)
        capture("Rewind — dark large-text named person", app)
        openTranscript(app)
        XCTAssertTrue(app.textViews["echo.question.input"].exists)
        XCTAssertLessThanOrEqual(app.textViews["echo.question.input"].frame.maxX, app.frame.maxX)
        capture("Rewind — dark large-text transcript", app)
        app.terminate()
    }

    func testSpeakerNamesUpdateNoteAndTranscriptAndCanBeReused() async throws {
        continueAfterFailure = false
        try await controlSessions("reset")
        let app = launchEchoes()
        let row = app.buttons.containing(.staticText, identifier: "Making room for walks and creative time").firstMatch
        XCTAssertTrue(row.waitForExistence(timeout: 15)); row.tap()
        let first = app.buttons["echo.person.S0"]
        XCTAssertTrue(first.waitForExistence(timeout: 10))
        XCTAssertTrue(first.label.contains("Speaker 1"))
        XCTAssertTrue(app.buttons["echo.person.S1"].label.contains("Speaker 2"))
        capture("Rewind — speaker badges before naming", app)
        first.tap()
        let field = app.textFields["echo.person.name"]
        XCTAssertTrue(field.waitForExistence(timeout: 5)); field.tap(); field.typeText("Alex Chen")
        capture("Rewind — name a speaker", app)
        app.buttons["echo.person.save"].tap()
        XCTAssertTrue(first.waitForExistence(timeout: 10))
        XCTAssertTrue(first.label.contains("Alex Chen"), app.debugDescription)
        let overview = app.staticTexts.containing(NSPredicate(format: "label CONTAINS %@", "suggested walks;")).firstMatch
        XCTAssertTrue(overview.waitForExistence(timeout: 5))
        XCTAssertTrue(overview.label.contains("Alex Chen"))
        XCTAssertNotNil(overview.label.range(of: "Speaker\\s+2", options: .regularExpression))
        app.buttons["echo.person.S1"].tap()
        let saved = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@", "echo.person.saved.")).firstMatch
        XCTAssertTrue(saved.waitForExistence(timeout: 5)); XCTAssertEqual(saved.label, "Alex Chen")
        capture("Rewind — reuse a saved name", app)
        saved.tap()
        XCTAssertTrue(app.buttons["echo.person.S1"].waitForExistence(timeout: 10))
        XCTAssertTrue(app.buttons["echo.person.S1"].label.contains("Alex Chen"))
        capture("Rewind — named speakers and note", app)
        openTranscript(app)
        let last = app.staticTexts["This final sentence is part of the complete transcription, even though the summary does not cite it."]
        for _ in 0..<10 where !last.isHittable { app.swipeUp() }
        XCTAssertTrue(last.isHittable)
        XCTAssertTrue(app.staticTexts["Alex Chen"].firstMatch.exists, app.debugDescription)
        capture("Rewind — names in full transcription", app)
        app.buttons["echo.transcript.back"].tap()
        app.buttons["Back"].firstMatch.tap(); XCTAssertTrue(row.waitForExistence(timeout: 10)); row.tap()
        XCTAssertTrue(first.waitForExistence(timeout: 10)); XCTAssertTrue(first.label.contains("Alex Chen"))
        first.tap()
        XCTAssertTrue(app.buttons["echo.person.remove"].waitForExistence(timeout: 5)); app.buttons["echo.person.remove"].tap()
        XCTAssertTrue(first.waitForExistence(timeout: 10)); XCTAssertTrue(first.label.contains("Add name"))
        XCTAssertTrue(app.buttons["echo.person.S1"].label.contains("Alex Chen"))
        first.tap(); XCTAssertTrue(saved.waitForExistence(timeout: 5))
        app.buttons["Cancel"].tap()
        app.terminate()
    }

    func testEchoContainsSummaryAndFullChronologicalTranscription() async throws {
        continueAfterFailure = false
        try await controlSessions("reset")
        let app = XCUIApplication()
        app.launchArguments = ["--reset-demo", "--show-main", "--live-backend", "http://127.0.0.1:3059", "--permission-preview", "allowed"]
        app.launch()
        XCTAssertTrue(app.buttons["tab.memories"].waitForExistence(timeout: 20))
        if app.buttons["Not now"].waitForExistence(timeout: 2) { app.buttons["Not now"].tap() }
        app.buttons["tab.memories"].tap()
        XCTAssertEqual(app.buttons["tab.memories"].label, "Rewind")
        XCTAssertFalse(app.segmentedControls["memories.sections"].exists)
        let title = "Making room for walks and creative time"
        let row = app.buttons.containing(.staticText, identifier: title).firstMatch
        XCTAssertTrue(row.waitForExistence(timeout: 15), app.debugDescription)
        capture("Recordings — one session per row", app)
        row.tap()
        XCTAssertTrue(app.staticTexts[title].waitForExistence(timeout: 10))
        XCTAssertTrue(app.staticTexts.containing(NSPredicate(format: "label CONTAINS %@", "Two ideas, no shared plan")).firstMatch.waitForExistence(timeout: 5))
        capture("Recordings — summary and key points", app)
        XCTAssertTrue(app.textViews["echo.question.input"].exists)
        XCTAssertFalse(app.otherElements["echo.transcription"].exists)
        openTranscript(app)
        let last = app.staticTexts["This final sentence is part of the complete transcription, even though the summary does not cite it."]
        for _ in 0..<10 where !last.isHittable { app.swipeUp() }
        XCTAssertTrue(last.isHittable, app.debugDescription)
        XCTAssertTrue(app.staticTexts["Transcription"].exists || app.otherElements["echo.transcription"].exists)
        capture("Recordings — complete time-ordered transcription", app)
        XCTAssertTrue(app.textViews["echo.question.input"].exists)
        app.buttons["echo.transcript.back"].tap()
        app.buttons["Back"].firstMatch.tap()
        XCTAssertTrue(row.waitForExistence(timeout: 10))
    }

    func testQuestionOpensAConversationAndReturnsToItsNote() async throws {
        continueAfterFailure = false
        try await controlSessions("reset")
        let app = launchEchoes()
        let row = app.buttons.containing(.staticText, identifier: "Making room for walks and creative time").firstMatch
        XCTAssertTrue(row.waitForExistence(timeout: 15)); row.tap()
        let input = app.textViews["echo.question.input"]
        XCTAssertTrue(input.waitForExistence(timeout: 10)); input.tap(); input.typeText("What should we do next?")
        capture("Rewind — ask about the note", app)
        app.buttons["echo.question.send"].tap()
        XCTAssertTrue(app.textViews["task.detail.input"].waitForExistence(timeout: 15))
        XCTAssertTrue(app.staticTexts["What should we do next?"].firstMatch.exists)
        capture("Rewind — question conversation", app)
        app.buttons["task.back"].tap()
        XCTAssertTrue(input.waitForExistence(timeout: 10))
        let conversation = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@", "echo.conversation.")).firstMatch
        for _ in 0..<10 where !conversation.isHittable || conversation.frame.maxY > input.frame.minY { app.swipeUp() }
        XCTAssertTrue(conversation.isHittable)
        XCTAssertLessThanOrEqual(conversation.frame.maxY, input.frame.minY)
        capture("Rewind — resume a previous question", app)
        conversation.tap()
        XCTAssertTrue(app.textViews["task.detail.input"].waitForExistence(timeout: 10))
        app.buttons["task.back"].tap()
        app.terminate()
    }

    func testReaderBottomRemainsAboveComposerAndKeyboard() async throws {
        try await verifyReaderBottom()
    }

    func testReaderBottomWithLargeText() async throws {
        try await verifyReaderBottom(largeText: true)
    }

    private func verifyReaderBottom(largeText: Bool = false) async throws {
        continueAfterFailure = false
        try await controlSessions("reset")
        let app = launchEchoes(largeText ? ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityM"] : [])
        let row = app.buttons.containing(.staticText, identifier: "Making room for walks and creative time").firstMatch
        XCTAssertTrue(row.waitForExistence(timeout: 15)); row.tap()
        let input = app.textViews["echo.question.input"]
        XCTAssertTrue(input.waitForExistence(timeout: 10))
        let link = app.buttons["echo.note.transcript"]
        for _ in 0..<30 where !link.isHittable || link.frame.maxY > input.frame.minY - 8 { swipeReader(app, above: input) }
        XCTAssertTrue(link.isHittable)
        XCTAssertLessThanOrEqual(link.frame.maxY, input.frame.minY - 8, "The final Note row must scroll completely above the composer")
        capture("Rewind — final Note row clears composer", app)
        input.tap(); input.typeText("Please explain the complete conversation and suggest a few useful next steps for tomorrow.")
        XCTAssertTrue(app.keyboards.firstMatch.exists)
        XCTAssertLessThanOrEqual(input.frame.maxY, app.keyboards.firstMatch.frame.minY)
        capture("Rewind — composer above keyboard", app)
        for _ in 0..<8 where link.frame.maxY > input.frame.minY - 8 { swipeReader(app, above: input) }
        XCTAssertLessThanOrEqual(link.frame.maxY, input.frame.minY - 8, "A growing composer must resize the reading area")
        capture("Rewind — Note bottom with multiline draft", app)
        link.tap()
        XCTAssertTrue(app.buttons["echo.transcript.back"].waitForExistence(timeout: 5))
        let last = app.staticTexts["This final sentence is part of the complete transcription, even though the summary does not cite it."]
        for _ in 0..<30 where !last.isHittable || last.frame.maxY > input.frame.minY - 8 { swipeReader(app, above: input) }
        XCTAssertTrue(last.isHittable)
        XCTAssertLessThanOrEqual(last.frame.maxY, input.frame.minY - 8, "The final Transcript line must remain above the composer")
        capture("Rewind — final Transcript line clears composer", app)
        app.terminate()
    }

    private func swipeReader(_ app: XCUIApplication, above input: XCUIElement) {
        // Start inside the visible reading area, including when the keyboard covers half the screen.
        let top = app.navigationBars.firstMatch.frame.maxY + 12
        let bottom = input.frame.minY - 20
        let origin = app.coordinate(withNormalizedOffset: .zero)
        origin.withOffset(CGVector(dx: app.frame.midX, dy: bottom - 10)).press(forDuration: 0.05,
            thenDragTo: origin.withOffset(CGVector(dx: app.frame.midX, dy: top + 10)))
    }

    private func openTranscript(_ app: XCUIApplication) {
        let link = app.buttons["echo.note.transcript"]
        for _ in 0..<25 where !link.isHittable { app.swipeUp() }
        XCTAssertTrue(link.isHittable); link.tap()
        XCTAssertTrue(app.buttons["echo.transcript.back"].waitForExistence(timeout: 5))
    }

    func testSilentEchoesAreHiddenAndStatusRefreshShowsTheEmptyState() async throws {
        continueAfterFailure = false
        try await controlSessions("mixed")
        let app = launchEchoes()
        XCTAssertTrue(app.staticTexts["Preparing transcription and summary…"].waitForExistence(timeout: 15))
        XCTAssertTrue(app.staticTexts["Summary couldn't be completed. Open to view the transcription."].exists)
        XCTAssertTrue(app.staticTexts["Making room for walks and creative time"].exists)
        XCTAssertFalse(app.staticTexts["No speech was detected."].exists)
        XCTAssertEqual(sessionRows(app).count, 3)
        capture("Recordings — silent recordings hidden", app)

        try await controlSessions("empty")
        XCTAssertTrue(app.staticTexts["A place for your conversations."].waitForExistence(timeout: 20))
        XCTAssertEqual(sessionRows(app).count, 0)
        XCTAssertFalse(app.staticTexts["No speech was detected."].exists)
        capture("Recordings — only silent recordings", app)
        app.terminate()
        try await controlSessions("reset")
    }

    func testSilentPageKeepsEarlierEchoesReachable() async throws {
        continueAfterFailure = false
        try await controlSessions("empty-page")
        let app = launchEchoes()
        let earlier = app.buttons["Earlier Rewinds"]
        XCTAssertTrue(earlier.waitForExistence(timeout: 15))
        XCTAssertEqual(sessionRows(app).count, 0)
        XCTAssertFalse(app.staticTexts["A place for your conversations."].exists)
        XCTAssertFalse(app.staticTexts["No speech was detected."].exists)
        earlier.tap()
        XCTAssertTrue(app.staticTexts["Making room for walks and creative time"].waitForExistence(timeout: 10))
        XCTAssertEqual(sessionRows(app).count, 1)
        app.terminate()
        try await controlSessions("reset")
    }

    private func launchEchoes(_ arguments: [String] = []) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments = ["--reset-demo", "--show-main", "--live-backend", "http://127.0.0.1:3059", "--permission-preview", "allowed"] + arguments
        app.launch()
        XCTAssertTrue(app.buttons["tab.memories"].waitForExistence(timeout: 20))
        if app.buttons["Not now"].waitForExistence(timeout: 2) { app.buttons["Not now"].tap() }
        app.buttons["tab.memories"].tap()
        return app
    }

    private func sessionRows(_ app: XCUIApplication) -> XCUIElementQuery {
        app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@", "echo.session."))
    }

    private func controlSessions(_ mode: String) async throws {
        var request = URLRequest(url: URL(string: "http://127.0.0.1:3059/fixture/echo-sessions?mode=\(mode)")!)
        request.httpMethod = "POST"
        let (_, response) = try await URLSession.shared.data(for: request)
        XCTAssertEqual((response as? HTTPURLResponse)?.statusCode, 200)
    }
    private func capture(_ name: String, _ app: XCUIApplication) {
        let attachment = XCTAttachment(screenshot: app.screenshot()); attachment.name = name; attachment.lifetime = .keepAlways; add(attachment)
    }
}
