import XCTest

@MainActor final class ResponseRenderingUITests: XCTestCase {
    private let app = XCUIApplication()
    override func setUpWithError() throws {
        continueAfterFailure = false
        app.launchArguments = ["--reset-demo", "--response-render-fixture"]
        app.launch()
    }

    func testSelectAllStaysInRenderedResponseAndCopiesMathAndTable() throws {
        let heading = app.staticTexts["对数求导"].firstMatch
        XCTAssertTrue(heading.waitForExistence(timeout: 15))
        sleep(2)
        let frame = heading.frame
        capture("Rendered response before selection")
        heading.press(forDuration: 0.8)
        XCTAssertTrue(action("Select Text").waitForExistence(timeout: 4), app.debugDescription)
        XCTAssertFalse(app.menuItems["Select All"].exists)
        XCTAssertFalse(app.menuItems["Done"].exists)
        capture("Message actions before text selection")
        enterSelection()
        XCTAssertTrue(app.menuItems["Copy"].waitForExistence(timeout: 4), app.debugDescription)
        capture("Native in-place selection menu")
        let selectAll = app.menuItems["Select All"]
        XCTAssertTrue(selectAll.waitForExistence(timeout: 3), app.debugDescription)
        selectAll.tap()
        let selection = try diagnostic()
        XCTAssertEqual(selection["location"] as? Int, 0)
        XCTAssertEqual(selection["length"] as? Int, selection["total"] as? Int)
        let text = try XCTUnwrap(selection["text"] as? String)
        XCTAssertTrue(text.contains(#"\frac{y'}{y}=\ln x+1"#), text)
        XCTAssertTrue(text.contains("Function\tDerivative\tDescription"), text)
        XCTAssertTrue(text.contains("Budget example: $5 and $10."), text)
        XCTAssertFalse(text.contains("\u{FFFC}"))
        XCTAssertFalse(app.sheets.firstMatch.exists)
        XCTAssertFalse(app.keyboards.firstMatch.exists)
        XCTAssertEqual(heading.frame.minY, frame.minY, accuracy: 3)
        capture("Whole rendered response selected")
        if !app.menuItems["Copy"].exists { heading.tap() }
        XCTAssertTrue(app.menuItems["Copy"].waitForExistence(timeout: 3))
        app.menuItems["Copy"].tap()
        let inspect = element("response.fixture.copy")
        inspect.tap()
        XCTAssertEqual(inspect.value as? String, text)
    }

    func testMessageCopyDoesNotEnterSelectionAndOutsideTapRestoresMessageMenu() {
        let heading = app.staticTexts["对数求导"].firstMatch
        XCTAssertTrue(heading.waitForExistence(timeout: 15))
        heading.press(forDuration: 0.8)
        XCTAssertTrue(action("Select Text").waitForExistence(timeout: 4))
        action("Copy").tap()
        let inspect = element("response.fixture.copy")
        inspect.tap()
        let copied = inspect.value as? String ?? ""
        XCTAssertTrue(copied.contains("Budget example: $5 and $10."), copied)
        XCTAssertTrue(copied.contains("Function\tDerivative\tDescription"), copied)
        XCTAssertFalse(app.menuItems["Done"].exists)
        heading.press(forDuration: 0.8)
        enterSelection()
        app.navigationBars.firstMatch.tap()
        heading.press(forDuration: 0.8)
        XCTAssertTrue(action("Select Text").waitForExistence(timeout: 4))
        XCTAssertFalse(app.menuItems["Done"].exists)
        capture("Outside tap returns to message actions without Done")
    }

    func testAnotherLongPressReopensMessageActionsWithoutFinishingSelection() {
        let heading = app.staticTexts["对数求导"].firstMatch
        XCTAssertTrue(heading.waitForExistence(timeout: 15))
        heading.press(forDuration: 0.8)
        enterSelection()
        let paragraph = app.staticTexts.matching(NSPredicate(format: "label CONTAINS %@", "先取对数")).firstMatch
        XCTAssertTrue(paragraph.isHittable)
        paragraph.coordinate(withNormalizedOffset: CGVector(dx: 0.75, dy: 0.5)).press(forDuration: 0.8)
        capture("Second long press without choosing a selection action")
        XCTAssertTrue(action("Select Text").waitForExistence(timeout: 4), app.debugDescription)
        XCTAssertFalse(app.menuItems["Select All"].exists)
        for _ in 0..<2 {
            enterSelection()
            paragraph.coordinate(withNormalizedOffset: CGVector(dx: 0.75, dy: 0.5)).press(forDuration: 0.8)
            XCTAssertTrue(action("Select Text").waitForExistence(timeout: 4), app.debugDescription)
        }
    }

    func testSelectionMenuAvoidsTheParagraphAndKeepsFormatCopyInMore() throws {
        app.buttons["Long reply"].tap()
        let paragraph = app.staticTexts.matching(NSPredicate(format: "label BEGINSWITH %@", "Paragraph 2.")).firstMatch
        XCTAssertTrue(paragraph.waitForExistence(timeout: 10))
        paragraph.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).press(forDuration: 0.8)
        enterSelection()
        let selection = try diagnostic()
        let startY = try XCTUnwrap(selection["startY"] as? Double)
        let endY = try XCTUnwrap(selection["endY"] as? Double)
        let copy = app.menuItems["Copy"].frame
        XCTAssertTrue(copy.maxY <= startY || copy.minY >= endY, "Menu \(copy) overlaps selection \(startY)...\(endY)")
        XCTAssertFalse(app.menuItems["Copy as Markdown"].exists)
        capture("Compact selection menu outside the selected paragraph")
        XCTAssertTrue(action("More").exists)
        action("More").tap()
        XCTAssertTrue(action("Copy as Markdown").waitForExistence(timeout: 3), app.debugDescription)
        action("Copy as Markdown").tap()
        let inspect = element("response.fixture.copy")
        inspect.tap()
        let copied = inspect.value as? String ?? ""
        XCTAssertTrue(copied.hasPrefix("Paragraph 2."), copied)
        XCTAssertFalse(copied.contains("Paragraph 1."), copied)
        paragraph.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).press(forDuration: 0.8)
        XCTAssertTrue(action("Select Text").waitForExistence(timeout: 4))
    }

    func testMessageMenuHoldsStreamingUntilCancelled() {
        app.buttons["Streaming"].tap()
        element("response.fixture.stream").tap()
        let paragraph = app.staticTexts["First paragraph is ready for selection."].firstMatch
        XCTAssertTrue(paragraph.waitForExistence(timeout: 6))
        paragraph.press(forDuration: 0.8)
        XCTAssertTrue(action("Select Text").waitForExistence(timeout: 4))
        sleep(9)
        XCTAssertFalse(app.staticTexts["The response is complete."].exists)
        capture("Message menu freezes streaming without text selection")
        let copy = app.buttons["message.menu.copy"]
        app.coordinate(withNormalizedOffset: .zero)
            .withOffset(CGVector(dx: app.frame.maxX - 32, dy: copy.frame.midY)).tap()
        XCTAssertTrue(copy.waitForNonExistence(timeout: 4))
        XCTAssertTrue(app.staticTexts["The response is complete."].waitForExistence(timeout: 6))
    }

    func testTableLongPressUsesTheSameTwoStageMenu() throws {
        let row = app.staticTexts.matching(NSPredicate(format: "label CONTAINS %@", "Natural logarithm")).firstMatch
        XCTAssertTrue(row.waitForExistence(timeout: 12))
        row.press(forDuration: 0.8)
        enterSelection()
        let selection = try diagnostic()
        XCTAssertEqual(selection["length"] as? Int, 1)
        XCTAssertTrue((selection["text"] as? String)?.contains("Function\tDerivative\tDescription") == true)
        capture("Select Text starts on an atomic table")
    }

    func testStreamingPreservesSelectionAndResumesAfterOutsideTap() throws {
        app.buttons["Streaming"].tap()
        element("response.fixture.stream").tap()
        let paragraph = app.staticTexts["First paragraph is ready for selection."].firstMatch
        XCTAssertTrue(paragraph.waitForExistence(timeout: 6))
        paragraph.coordinate(withNormalizedOffset: CGVector(dx: 0.18, dy: 0.4)).press(forDuration: 0.8)
        enterSelection()
        XCTAssertTrue(app.menuItems["Copy"].waitForExistence(timeout: 4))
        let initial = try diagnostic()
        let frame = paragraph.frame
        sleep(9)
        let current = try diagnostic()
        XCTAssertEqual(current["total"] as? Int, initial["total"] as? Int)
        XCTAssertEqual(current["text"] as? String, initial["text"] as? String)
        XCTAssertEqual(paragraph.frame.minY, frame.minY, accuracy: 3)
        XCTAssertFalse(app.staticTexts["The response is complete."].exists)
        capture("Selection frozen during streaming")
        XCTAssertFalse(app.menuItems["Done"].exists)
        app.navigationBars.firstMatch.tap()
        XCTAssertTrue(app.staticTexts["The response is complete."].waitForExistence(timeout: 6))
        capture("Completed stream after selection ends")
    }

    func testDraggingHandlePastScreenScrollsAndSelectsAcrossParagraphs() throws {
        app.buttons["Long reply"].tap()
        let paragraph = app.staticTexts.matching(NSPredicate(format: "label BEGINSWITH %@", "Paragraph 1.")).firstMatch
        XCTAssertTrue(paragraph.waitForExistence(timeout: 10))
        paragraph.coordinate(withNormalizedOffset: CGVector(dx: 0.12, dy: 0.1)).press(forDuration: 0.8)
        enterSelection()
        XCTAssertTrue(app.menuItems["Copy"].waitForExistence(timeout: 4))
        let initial = try diagnostic()
        let x = try XCTUnwrap(initial["endX"] as? Double)
        let y = try XCTUnwrap(initial["endY"] as? Double)
        let origin = app.coordinate(withNormalizedOffset: .zero)
        let scroll = element("response.fixture.scroll")
        let end = origin.withOffset(CGVector(dx: 220, dy: scroll.frame.maxY - 5))
        origin.withOffset(CGVector(dx: x, dy: y + 3)).press(forDuration: 0.2, thenDragTo: end, withVelocity: .slow, thenHoldForDuration: 3)
        let result = try diagnostic()
        XCTAssertGreaterThan(result["scrollY"] as? Double ?? 0, initial["scrollY"] as? Double ?? 0)
        XCTAssertGreaterThan(result["length"] as? Int ?? 0, 600)
        XCTAssertTrue((result["text"] as? String)?.contains("Paragraph 6.") == true, "\(result)")
        capture("Handle drag scrolls the containing chat")
    }

    func testLongConversationStillScrollsToLatestAnswer() {
        app.buttons["Long chat"].tap()
        XCTAssertTrue(app.staticTexts["Answer 1"].waitForExistence(timeout: 8))
        element("response.fixture.latest").tap()
        let last = app.staticTexts["End of answer 100."].firstMatch
        XCTAssertTrue(last.waitForExistence(timeout: 10))
        XCTAssertTrue(last.isHittable)
        last.press(forDuration: 0.8)
        enterSelection()
        XCTAssertTrue(app.menuItems["Copy"].waitForExistence(timeout: 4))
        capture("Native selection in a long conversation")
    }

    func testSelectionWorksInTheActualMainChat() {
        app.terminate()
        app.launchArguments = ["--reset-demo", "--show-main"]
        app.launch()
        let input = element("chat.input")
        XCTAssertTrue(input.waitForExistence(timeout: 10))
        input.tap(); input.typeText("Hello")
        element("chat.send").tap()
        let reply = app.staticTexts["Hey! How's your day going?"].firstMatch
        XCTAssertTrue(reply.waitForExistence(timeout: 10), app.debugDescription)
        reply.press(forDuration: 0.8)
        capture("Message menu in Main Chat")
        enterSelection()
        XCTAssertTrue(app.menuItems["Copy"].waitForExistence(timeout: 4))
        XCTAssertFalse(app.keyboards.firstMatch.exists)
        XCTAssertFalse(app.sheets.firstMatch.exists)
        capture("In-place selection in the main chat")
    }

    func testTypographyKeepsParagraphGapsAndSelectionAtBothTextSizes() {
        for large in [false, true] {
            app.terminate()
            app.launchArguments = ["--reset-demo", "--response-render-fixture", "--typography-fixture"]
                + (large ? ["--large-response-type"] : [])
            app.launch()
            let heading = app.staticTexts["Room to read"].firstMatch
            XCTAssertTrue(heading.waitForExistence(timeout: 12))
            capture(large ? "Typography at accessibility size" : "Typography with normal text size")
            let scroll = element("response.fixture.scroll")
            let continued = app.staticTexts["A continued paragraph belongs to the same point and keeps its indentation."].firstMatch
            for _ in 0..<6 {
                if continued.isHittable { break }
                scroll.swipeUp()
            }
            XCTAssertTrue(continued.isHittable)
            let frame = continued.frame
            continued.coordinate(withNormalizedOffset: CGVector(dx: 0.25, dy: 0.25)).press(forDuration: 0.8)
            enterSelection()
            XCTAssertTrue(app.menuItems["Copy"].waitForExistence(timeout: 4))
            XCTAssertEqual(continued.frame.minY, frame.minY, accuracy: 2)
            capture(large ? "Large text list continuation and native selection" : "List paragraph spacing and native selection")
            app.navigationBars.firstMatch.tap()
            let last = app.staticTexts["Last paragraph after the table and code."].firstMatch
            for _ in 0..<10 {
                if last.isHittable { break }
                scroll.swipeUp()
            }
            XCTAssertTrue(last.isHittable)
            capture(large ? "Large text code and formula spacing" : "Code and tall table formula spacing")
        }
    }

    private func diagnostic() throws -> [String: Any] {
        let value = try XCTUnwrap(element("response.fixture.selection").value as? String)
        return try XCTUnwrap(JSONSerialization.jsonObject(with: Data(value.utf8)) as? [String: Any])
    }
    private func action(_ title: String) -> XCUIElement {
        if title == "Select Text" { return app.buttons["message.menu.select"] }
        if title == "Copy", app.buttons["message.menu.copy"].exists { return app.buttons["message.menu.copy"] }
        return app.descendants(matching: .any).matching(identifier: title).firstMatch
    }
    private func enterSelection() {
        XCTAssertTrue(action("Select Text").waitForExistence(timeout: 4), app.debugDescription)
        action("Select Text").tap()
        XCTAssertTrue(app.menuItems["Copy"].waitForExistence(timeout: 5), app.debugDescription)
        XCTAssertFalse(app.menuItems["Done"].exists)
    }
    private func element(_ id: String) -> XCUIElement { app.descendants(matching: .any).matching(identifier: id).firstMatch }
    private func capture(_ name: String) {
        let attachment = XCTAttachment(screenshot: app.screenshot()); attachment.name = name; attachment.lifetime = .keepAlways; add(attachment)
    }
}
