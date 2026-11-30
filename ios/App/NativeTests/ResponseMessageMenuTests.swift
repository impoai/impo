import XCTest
import UIKit
@testable import Instant
@testable import ResponseText

@MainActor final class ResponseMessageMenuTests: XCTestCase {
    private func view(_ source: String) -> ResponseMarkdownTextView {
        let textView = ResponseMarkdownTextView()
        textView.frame = CGRect(x: 0, y: 0, width: 340, height: 900)
        textView.setMarkdownAttributedText(MarkdownRenderer.renderLaTeX(ResponseMath(source).renderedMarkdown, config: .baseline()))
        textView.layoutIfNeeded()
        return textView
    }

    func testMessageMenuCannotStartNativeSelectionAndCancelReleasesSnapshot() throws {
        let textView = view("First paragraph.\n\nSecond paragraph.")
        let controller = textView.messageMenu
        var active: [Bool] = []
        textView.onInteractionChanged = { active.append($0) }
        XCTAssertFalse(textView.canBecomeFirstResponder)
        _ = try XCTUnwrap(controller.prepareMessage(at: CGPoint(x: 15, y: 12)))
        controller.beginMessageInteraction()
        XCTAssertTrue(controller.isInteracting)
        XCTAssertFalse(textView.canBecomeFirstResponder)
        XCTAssertEqual(textView.selectedRange.length, 0)
        controller.finish()
        XCTAssertFalse(controller.isInteracting)
        XCTAssertEqual(active, [true, false])
    }

    func testMessageCopyIncludesWholeRenderedResponseWithoutChangingSelection() {
        let textView = view(#"""
        ## Heading

        Before $x^2$ and after.

        | Item | Formula |
        | --- | --- |
        | Tea | $nx^{n-1}$ |

        Last paragraph.
        """#)
        textView.pasteboard = .withUniqueName()
        defer { UIPasteboard.remove(withName: textView.pasteboard.name) }
        textView.selectedRange = NSRange(location: 0, length: 0)
        textView.messageMenu.copyResponse()
        let copied = textView.pasteboard.string ?? ""
        XCTAssertTrue(copied.contains("Heading"), copied)
        XCTAssertTrue(copied.contains("Before $x^2$ and after."), copied)
        XCTAssertTrue(copied.contains("Item\tFormula\nTea\t$nx^{n-1}$"), copied)
        XCTAssertTrue(copied.contains("Last paragraph."), copied)
        XCTAssertNotNil(textView.pasteboard.value(forPasteboardType: "public.html"))
        XCTAssertEqual(textView.selectedRange.length, 0)
        XCTAssertFalse(textView.messageMenu.isInteracting)
        XCTAssertFalse(textView.canBecomeFirstResponder)
    }

    func testParagraphSelectionStartsAtThePressedParagraphAndTrimsNewlines() throws {
        let textView = view("First paragraph.\n\nSecond paragraph with **bold words**.\n\nLast paragraph.")
        let string = textView.attributedText.string as NSString
        let second = string.range(of: "Second paragraph with bold words.")
        let position = try XCTUnwrap(textView.position(from: textView.beginningOfDocument, offset: second.location + 4))
        let caret = textView.caretRect(for: position)
        let selected = textView.messageMenu.paragraphRange(at: CGPoint(x: caret.midX, y: caret.midY))
        XCTAssertEqual(selected, second)
    }

    func testVoiceOverOffersMessageCopyAndSelectText() throws {
        let textView = view("Readable reply.")
        let element = try XCTUnwrap(textView.accessibilityElements?.first as? UIAccessibilityElement)
        let actions = element.accessibilityCustomActions?.map(\.name) ?? []
        XCTAssertTrue(actions.contains("Copy Response"))
        XCTAssertTrue(actions.contains("Select Text"))
    }

    func testSelectionMenuHasNoDoneAndKeepsFormatActionsInMore() throws {
        let textView = view("First paragraph.\n\nSecond paragraph.")
        let coordinator = MarkdownTextViewRepresentable.Coordinator()
        let menu = try XCTUnwrap(coordinator.textView(textView,
            editMenuForTextIn: NSRange(location: 0, length: 5), suggestedActions: []))
        XCTAssertEqual(menu.children.compactMap { ($0 as? UIAction)?.title }, ["Copy", "Select All"])
        let more = try XCTUnwrap(menu.children.compactMap { $0 as? UIMenu }.first)
        XCTAssertEqual(more.title, "More")
        XCTAssertTrue(more.children.contains { ($0 as? UIAction)?.title == "Copy as Markdown" })
    }

    func testATapOnTheSelectionKeepsItAndATapElsewhereEndsIt() throws {
        let textView = view("First paragraph.\n\nSecond paragraph.")
        // Needs a host app's window scene; hosted app suites (Impo NativeTests) run it.
        guard let scene = UIApplication.shared.connectedScenes.compactMap({ $0 as? UIWindowScene }).first else {
            throw XCTSkip("No window scene without a host app")
        }
        let previousWindow = scene.windows.first { $0.isKeyWindow }
        let window = UIWindow(windowScene: scene)
        window.rootViewController = UIViewController()
        window.rootViewController?.view.addSubview(textView)
        window.makeKeyAndVisible()
        defer { textView.messageMenu.finish(); window.isHidden = true; previousWindow?.makeKey() }

        textView.messageMenu.beginSelection(in: NSRange(location: 0, length: 16))
        let selected = try XCTUnwrap(textView.selectedTextRange)
        let line = try XCTUnwrap(textView.selectionRects(for: selected).first { !$0.rect.isEmpty }).rect
        XCTAssertTrue(textView.isPointInSelection(CGPoint(x: line.midX, y: line.midY)))

        textView.messageMenu.selectionTapped(at: CGPoint(x: line.midX, y: line.midY))
        XCTAssertEqual(textView.messageMenu.phase, .selection, "A tap on the selected words keeps the selection")
        XCTAssertEqual(textView.selectedRange, NSRange(location: 0, length: 16))
        XCTAssertTrue(textView.isFirstResponder)

        let below = CGPoint(x: line.midX, y: line.maxY + 200)
        XCTAssertFalse(textView.isPointInSelection(below))
        textView.messageMenu.selectionTapped(at: below)
        XCTAssertEqual(textView.messageMenu.phase, .idle, "A tap off the selection ends it")
        XCTAssertEqual(textView.selectedRange.length, 0)
        XCTAssertFalse(textView.isFirstResponder)
    }

    func testAbandonedSelectionCanReopenMessageMenuAndReleaseResponder() throws {
        let textView = view("First paragraph.\n\nSecond paragraph.")
        let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let previousWindow = scene.windows.first { $0.isKeyWindow }
        let window = UIWindow(windowScene: scene)
        window.rootViewController = UIViewController()
        window.rootViewController?.view.addSubview(textView)
        window.makeKeyAndVisible()
        defer { textView.messageMenu.finish(); window.isHidden = true; previousWindow?.makeKey() }

        textView.messageMenu.beginSelection(in: NSRange(location: 0, length: 5))
        XCTAssertEqual(textView.messageMenu.phase, .selection)
        XCTAssertTrue(textView.isFirstResponder)
        XCTAssertGreaterThan(textView.selectedRange.length, 0)
        let rect = textView.messageMenu.selectionMenuTargetRect()
        XCTAssertFalse(rect.isNull)
        XCTAssertGreaterThan(rect.height, 0)

        // No Copy or explicit completion action occurs before this long press.
        XCTAssertNotNil(textView.messageMenu.prepareMessage(at: CGPoint(x: 180, y: 60)))
        XCTAssertEqual(textView.messageMenu.phase, .idle)
        XCTAssertFalse(textView.isFirstResponder)
        XCTAssertEqual(textView.selectedRange.length, 0)
        XCTAssertFalse(textView.canBecomeFirstResponder)
    }
}
