import XCTest

@MainActor
final class VoiceComposerUITests: XCTestCase {
    private let app = XCUIApplication()

    override func setUpWithError() throws {
        continueAfterFailure = false
        app.launchArguments = ["--reset-demo", "--show-main", "--voice-fixture", "Voice gesture regression"]
        app.launch()
        XCTAssertTrue(app.textViews["chat.input"].waitForExistence(timeout: 10))
    }

    func testHoldingLeftMiddleAndRightOfComposerSendsOnce() {
        for fraction in [0.08, 0.5, 0.92] {
            let before = messages.count
            let input = app.textViews["chat.input"]
            input.coordinate(withNormalizedOffset: CGVector(dx: fraction, dy: 0.5)).press(forDuration: 0.9)
            XCTAssertTrue(element("chat.voice.transcribing").waitForExistence(timeout: 2))
            let sent = XCTNSPredicateExpectation(predicate: NSPredicate(format: "count == %d", before + 1), object: messages)
            XCTAssertEqual(XCTWaiter.wait(for: [sent], timeout: 6), .completed)
            waitUntilGone("chat.thinking")
            XCTAssertEqual(messages.count, before + 1)
        }
        // The indicator remains part of the same hold target.
        element("chat.voice").press(forDuration: 0.9)
        XCTAssertTrue(element("chat.voice.transcribing").waitForExistence(timeout: 2))
    }

    func testSlideUpCancelsFromMiddleOfInput() {
        let start = app.textViews["chat.input"].coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5))
        start.press(forDuration: 0.8, thenDragTo: start.withOffset(CGVector(dx: 0, dy: -180)))
        XCTAssertFalse(element("chat.voice.transcribing").waitForExistence(timeout: 2))
        XCTAssertEqual(messages.count, 0)
        XCTAssertFalse(element("voice.preview").exists)
        XCTAssertFalse(app.keyboards.firstMatch.exists)
    }

    func testTapTypesAndLongPressPreservesDraft() {
        let input = app.textViews["chat.input"]
        let voice = element("chat.voice")
        XCTAssertEqual(input.frame.midY, voice.frame.midY, accuracy: 4)
        XCTAssertLessThanOrEqual(input.frame.maxX, voice.frame.minX)
        XCTAssertLessThanOrEqual(input.frame.height, 48, "An empty composer must occupy one text row")
        XCTAssertTrue(app.staticTexts["Chat or Hold to Speak"].exists)
        XCTAssertFalse(element("chat.send").exists)
        let compact = XCTAttachment(screenshot: app.screenshot())
        compact.name = "Single-row Chat composer"; compact.lifetime = .keepAlways; add(compact)
        input.tap()
        XCTAssertTrue(app.keyboards.firstMatch.waitForExistence(timeout: 3))
        XCTAssertFalse(element("voice.preview").exists)
        input.typeText("Keep this draft")
        input.press(forDuration: 0.9)
        XCTAssertEqual(input.value as? String, "Keep this draft")
        XCTAssertFalse(element("voice.preview").exists)
        XCTAssertEqual(messages.count, 0)
        element("chat.send").tap()
        XCTAssertTrue(app.staticTexts["Keep this draft"].waitForExistence(timeout: 3))
        let cleared = XCTNSPredicateExpectation(predicate: NSPredicate(format: "value == %@", ""), object: input)
        XCTAssertEqual(XCTWaiter.wait(for: [cleared], timeout: 3), .completed)
        XCTAssertTrue(element("chat.voice").exists)
        XCTAssertFalse(element("chat.send").exists)
    }

    func testAttachmentMenuSharesInputRowAndPreservesDraft() {
        app.terminate()
        // Picker presentation must work offline; this loopback endpoint has no server or account.
        app.launchArguments = ["--reset-demo", "--show-main", "--live-backend", "http://127.0.0.1:1",
                               "--permission-preview", "allowed"]
        app.launch()
        let input = app.textViews["task.new.input"]
        XCTAssertTrue(app.buttons["chat.sidebar"].waitForExistence(timeout: 10))
        // The offline account has no saved city; dismiss its optional location fallback.
        let skipCity = app.buttons["permissions.skip-city"]
        if skipCity.waitForExistence(timeout: 5) { skipCity.tap() }
        // New-task drafts stay editable while the offline Chat history retries.
        app.buttons["chat.sidebar"].tap()
        XCTAssertTrue(app.buttons["sidebar.newTask"].waitForExistence(timeout: 5))
        app.buttons["sidebar.newTask"].tap()
        XCTAssertTrue(input.waitForExistence(timeout: 10))
        let attach = app.buttons["task.new.attachments.add"]
        XCTAssertTrue(attach.waitForExistence(timeout: 5))
        XCTAssertTrue(attach.isEnabled)
        XCTAssertEqual(attach.frame.midY, input.frame.midY, accuracy: 4)
        XCTAssertLessThanOrEqual(attach.frame.maxX, input.frame.minX)
        input.tap(); input.typeText("Keep this attachment draft")
        attach.tap()
        // iOS 26 can expose a SwiftUI menu in a full-screen cover as native
        // cells without labels. Exercise the actual picker and retain its image.
        XCTAssertTrue(app.collectionViews.cells.firstMatch.waitForExistence(timeout: 5))
        XCTAssertEqual(app.collectionViews.cells.count, 2)
        XCTAssertFalse(element("voice.preview").exists)
        let menu = XCTAttachment(screenshot: app.screenshot())
        menu.name = "Attachment menu inside the task composer"; menu.lifetime = .keepAlways; add(menu)
        if app.buttons["Choose files"].exists { app.buttons["Choose files"].tap() }
        else { app.collectionViews.cells.element(boundBy: 0).tap() }
        let cancel = app.buttons["Cancel"].firstMatch
        XCTAssertTrue(cancel.waitForExistence(timeout: 5))
        cancel.tap()
        XCTAssertEqual(input.value as? String, "Keep this attachment draft")
        attach.tap()
        XCTAssertTrue(app.collectionViews.cells.firstMatch.waitForExistence(timeout: 5))
        if app.buttons["Photo library"].exists { app.buttons["Photo library"].tap() }
        else { app.collectionViews.cells.element(boundBy: 1).tap() }
        XCTAssertTrue(cancel.waitForExistence(timeout: 5))
        cancel.tap()
        XCTAssertEqual(input.value as? String, "Keep this attachment draft")
        XCTAssertFalse(element("voice.preview").exists)
    }

    /// New tasks and task conversations use the same composer and hold-to-talk as Chat.
    func testTaskComposersMatchChatIncludingHoldToTalk() {
        element("chat.sidebar").tap()
        element("sidebar.newTask").tap()
        let newInput = element("task.new.input")
        XCTAssertTrue(newInput.waitForExistence(timeout: 5))
        XCTAssertEqual(newInput.elementType, .textView, "Same native multiline input as Chat")
        XCTAssertTrue(element("task.new.voice").exists, "Empty composer offers hold to talk")
        XCTAssertFalse(element("task.new.send").exists)

        // Speech starts the task, exactly like typing it.
        newInput.press(forDuration: 0.9)
        let taskMessages = app.descendants(matching: .any).matching(identifier: "task.message.user")
        XCTAssertTrue(taskMessages.firstMatch.waitForExistence(timeout: 8))
        XCTAssertEqual(taskMessages.firstMatch.label, "Voice gesture regression")
        XCTAssertTrue(app.staticTexts["Conversation"].waitForExistence(timeout: 10))

        // Inside the task: "…" while transcribing, then the spoken follow-up is sent.
        let detailInput = element("task.detail.input")
        XCTAssertTrue(element("task.detail.voice").waitForExistence(timeout: 5))
        detailInput.press(forDuration: 0.9)
        XCTAssertTrue(element("chat.voice.transcribing").waitForExistence(timeout: 2))
        let sent = XCTNSPredicateExpectation(predicate: NSPredicate(format: "count == 2"), object: taskMessages)
        XCTAssertEqual(XCTWaiter.wait(for: [sent], timeout: 8), .completed)
        waitUntilGone("chat.voice.transcribing")

        // Slide up cancels here too.
        XCTAssertTrue(app.staticTexts["Conversation"].waitForExistence(timeout: 10))
        let start = detailInput.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5))
        start.press(forDuration: 0.8, thenDragTo: start.withOffset(CGVector(dx: 0, dy: -180)))
        XCTAssertFalse(element("chat.voice.transcribing").waitForExistence(timeout: 2))
        XCTAssertEqual(taskMessages.count, 2)
        XCTAssertFalse(element("voice.preview").exists)

        // Typing switches the voice button to Send, as in Chat.
        detailInput.tap()
        detailInput.typeText("Thanks")
        XCTAssertTrue(element("task.detail.send").waitForExistence(timeout: 2))
        XCTAssertFalse(element("task.detail.voice").exists)
    }

    private var messages: XCUIElementQuery { app.descendants(matching: .any).matching(identifier: "chat.message.user") }
    private func element(_ id: String) -> XCUIElement { app.descendants(matching: .any).matching(identifier: id).firstMatch }
    private func waitUntilGone(_ id: String) {
        let gone = XCTNSPredicateExpectation(predicate: NSPredicate(format: "exists == false"), object: element(id))
        XCTAssertEqual(XCTWaiter.wait(for: [gone], timeout: 8), .completed)
    }
}
