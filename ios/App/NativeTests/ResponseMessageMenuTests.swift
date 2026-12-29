import XCTest
import UIKit
import SwiftUI
import InstantClient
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

    func testOverlayLocalizationUsesTheNativeButtonsAndKeepsTheSelectionTitle() throws {
        let textView = view("A sent message.")
        let overlay = ResponseActionsOverlay(textView: textView,
            actions: MarkdownMessageActions(reply: {}, selectTitle: "选择文字"), sourceRect: textView.bounds)
        let titles = ["message.menu.reply": "回复", "message.menu.copy": "复制", "message.menu.share": "分享"]
        let root = try XCTUnwrap(overlay.view)
        MarkdownSpokenText.localizeButtons(in: root, titles: titles)

        func descendants(_ view: UIView) -> [UIView] {
            [view] + view.subviews.flatMap(descendants)
        }

        let buttons = descendants(root).compactMap { $0 as? UIButton }
        for (id, title) in titles {
            let button = try XCTUnwrap(buttons.first { $0.accessibilityIdentifier == id })
            XCTAssertEqual(button.configuration?.title, title)
            XCTAssertNotNil(button.configuration?.image)
            XCTAssertEqual(button.accessibilityLabel, title)
        }
        let select = try XCTUnwrap(buttons.first { $0.accessibilityIdentifier == "message.menu.select" })
        XCTAssertEqual(select.configuration?.title, "选择文字")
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

@MainActor extension ResponseMessageMenuTests {
    func testBubbleTextReadsExactlyAsTyped() {
        let config = MarkdownStyleConfig.resolve(layers: [.default, PlainMarkdown.theme(size: 14, lineHeight: 22, color: .primary)],
                                                 traitCollection: .current)
        let samples = [
            "# Not a heading", "1. Not a list\n- Nor this\n> Nor a quote", "**not bold** _nor italic_ `nor code` ~~nor struck~~",
            "| a | b |\n|---|---|\n| 1 | 2 |", "$5 and $10, \\(x\\) <b>tag</b> &amp; [link](https://impo.ai) www.impo.ai",
            "    Four spaces\n\tand a tab", "Line one\nLine two\n\nAfter a blank line", "Title\n===", "A backslash \\\nnext",
        ]
        for text in samples {
            let rendered = MarkdownRenderer.render(PlainMarkdown.escaped(text), config: config, flags: PlainMarkdown.flags)
            XCTAssertEqual(MarkdownTextView.pasteboardText(of: rendered, in: NSRange(location: 0, length: rendered.length)), text)
            var links = 0
            rendered.enumerateAttribute(.link, in: NSRange(location: 0, length: rendered.length)) { value, _, _ in
                if value != nil { links += 1 }
            }
            XCTAssertEqual(links, 0, text)
        }
    }

    func testAMessageOfManyLinesFoldsOpensAtOnceAndCopiesAllOfIt() async throws {
        let line = "今天我们讨论一下这个问题，看看有没有更好的办法。"
        let typed = Array(repeating: line, count: 460).joined(separator: "\n")
        let handle = MarkdownMessageHandle()
        let start = ContinuousClock.now
        let host = try await MessageHost(ConversationUserMessage(text: typed, reply: {}, handle: handle))
        defer { host.close() }
        XCTAssertLessThan(ContinuousClock.now - start, .seconds(3))
        let textView = try XCTUnwrap(host.textViews().first)
        XCTAssertEqual(textView.attributedText.string.components(separatedBy: line).count - 1, MessageFold.shownRows / 2)
        XCTAssertTrue(textView.attributedText.string.contains("…"))
        XCTAssertTrue(PlainMarkdown.flags(for: typed).lineBreaksEndParagraphs)
        textView.pasteboard = .withUniqueName()
        defer { UIPasteboard.remove(withName: textView.pasteboard.name) }
        handle.copy()
        XCTAssertEqual(textView.pasteboard.string, typed)
    }

    func testTheFullMessagePageShowsAllOfItAtOnceWithItsLinks() async throws {
        let line = "今天我们讨论一下这个问题，看看有没有更好的办法。"
        let typed = Array(repeating: line, count: 460).joined(separator: "\n") + "\nhttps://impo.ai/docs"
        let start = ContinuousClock.now
        let host = try await MessageHost(FullMessageText(text: typed) { _ in }.frame(height: 700))
        defer { host.close() }
        XCTAssertLessThan(ContinuousClock.now - start, .seconds(3))
        let textView = try XCTUnwrap(host.descendants(host.window).compactMap { $0 as? UITextView }.first)
        XCTAssertEqual(textView.text, typed)
        XCTAssertTrue(textView.isSelectable && !textView.isEditable)
        let link = (typed as NSString).range(of: "https://impo.ai/docs")
        XCTAssertEqual(textView.attributedText.attribute(.link, at: link.location, effectiveRange: nil) as? URL, URL(string: "https://impo.ai/docs"))
    }

    func testABubbleHugsItsWidestLine() {
        let font = UIFont.systemFont(ofSize: 17)
        func whole(_ text: String) -> CGFloat {
            ceil((text as NSString).boundingRect(with: CGSize(width: 300, height: CGFloat.greatestFiniteMagnitude),
                options: [.usesLineFragmentOrigin], attributes: [.font: font], context: nil).width) + 2
        }
        for text in ["Hi", "Hi\nHow are you?\n\nOK", "今天\n去公园玩吗？", String(repeating: "A longer line that wraps. ", count: 6), " "] {
            XCTAssertEqual(HuggingTextLayout.width(of: text, font: font, limit: 300), whole(text), accuracy: 1, text)
        }
        XCTAssertEqual(PlainMarkdown.flags(for: "One\nTwo"), PlainMarkdown.flags)
    }

    func testBubbleSelectTextSelectsInPlaceWithoutASheet() async throws {
        let handle = MarkdownMessageHandle()
        let replies = ReplyCount()
        let host = try await MessageHost(ConversationUserMessage(text: "Pick up the kids at 5.\nThen dinner at *Rosa's*.",
                                                                 reply: { replies.count += 1 }, handle: handle))
        defer { host.close() }
        let textView = try XCTUnwrap(host.textViews().first)
        XCTAssertEqual(textView.messageMenu.style, .actionsOverlay, "A long press opens the same message menu as an Agent reply")
        XCTAssertEqual(textView.messageMenu.actions?.selectTitle, "Select text", "The same name as the photo and file menus")
        XCTAssertTrue(textView.isSelectionEnabled)
        XCTAssertEqual(textView.attributedText.string, "Pick up the kids at 5.\u{2028}Then dinner at *Rosa's*.")
        textView.messageMenu.actions?.reply?()
        XCTAssertEqual(replies.count, 1)

        let whole = NSRange(location: 0, length: textView.attributedText.length)
        let pressed = textView.messageMenu.paragraphRange(at: CGPoint(x: 8, y: 8))
        XCTAssertEqual(pressed, whole, "A bubble is one paragraph, so Select takes the bubble")
        textView.messageMenu.beginSelection(in: pressed)
        host.assertSelectsInPlace(textView, whole)
        textView.messageMenu.finish()

        handle.selectText()
        host.assertSelectsInPlace(textView, whole)
    }

    func testBubbleCopiesAndSharesExactlyWhatWasTyped() async throws {
        let typed = " Pick up the *bold* kids\nThen dinner\n\nAfter a blank line"
        let handle = MarkdownMessageHandle()
        let host = try await MessageHost(ConversationUserMessage(text: typed, reply: {}, handle: handle))
        defer { host.close() }
        let textView = try XCTUnwrap(host.textViews().first)
        textView.pasteboard = .withUniqueName()
        defer { UIPasteboard.remove(withName: textView.pasteboard.name) }

        handle.copy()
        XCTAssertEqual(textView.pasteboard.string, typed, "Copy in the message menu")
        XCTAssertNil(textView.pasteboard.value(forPasteboardType: "public.html"))
        XCTAssertEqual(textView.messageMenu.readableResponse(), typed, "Share in the message menu")

        let whole = NSRange(location: 0, length: textView.attributedText.length)
        textView.messageMenu.beginSelection(in: whole)
        host.assertSelectsInPlace(textView, whole)
        textView.copy(nil)
        XCTAssertEqual(textView.pasteboard.string, typed, "Copy of the native selection")
        for hidden in ["\u{2028}", "\u{00A0}", "\u{200B}", "\\"] {
            XCTAssertFalse(textView.pasteboard.string?.contains(hidden) ?? true, hidden)
        }
        textView.messageMenu.finish()
    }

    func testMessageMenusLiftThePartInsteadOfACustomPreview() throws {
        let sources = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent().appendingPathComponent("Sources")
        let files = try XCTUnwrap(FileManager.default.enumerator(at: sources, includingPropertiesForKeys: nil))
            .compactMap { $0 as? URL }.filter { $0.pathExtension == "swift" }
        XCTAssertGreaterThan(files.count, 50, sources.path)
        let custom = try NSRegularExpression(pattern: #"\}\s*preview\s*:|preview\s*:\s*\{"#)
        var menus = 0
        for file in files {
            let source = try String(contentsOf: file, encoding: .utf8)
            menus += source.components(separatedBy: ".contextMenu").count - 1
            XCTAssertNil(custom.firstMatch(in: source, range: NSRange(source.startIndex..., in: source)),
                         "\(file.lastPathComponent): a custom context menu preview draws the part again outside the conversation's environment (AppModel trap) on a wide card; lift the part with messageMenu(_:in:)")
        }
        XCTAssertGreaterThan(menus, 0, "The scan reads the app's context menus")
        let photos = try String(contentsOf: sources.appendingPathComponent("DeliveredImagesView.swift"), encoding: .utf8)
        let cards = try String(contentsOf: sources.appendingPathComponent("DeliveredFilesView.swift"), encoding: .utf8)
        XCTAssertTrue(photos.contains(".messageMenu(menu, in:"), "A photo lifts alone, at its size and corners")
        XCTAssertTrue(cards.contains(".messageMenu(fileMenu(actions), in:"), "A file card lifts alone")
    }

    func testBubbleMenuShowsTheBubbleWhereItIsAndAsWideAsItIs() async throws {
        for side in [MessageSide.own, .others] {
            let host = try await MessageHost(MessageBubble(text: "Pick up the kids at 5.", side: side, reply: {}).frame(maxWidth: .infinity, alignment: side == .own ? .trailing : .leading))
            defer { host.close() }
            let textView = try XCTUnwrap(host.textViews().first)
            let bubble = try XCTUnwrap(textView.messageMenu.actions?.bubble, "Bubbles pass their padding and corners to the menu")
            let sideInset = ChatType.bubbleSide
            XCTAssertEqual(bubble.insets.leading, sideInset)
            XCTAssertEqual(bubble.insets.trailing, sideInset)
            XCTAssertEqual(side == .own ? bubble.bottomTrailing : bubble.topLeading, 5, "The tail corner")

            textView.messageMenu.presentActions(at: CGPoint(x: 4, y: 4))
            let overlay = try XCTUnwrap(host.window.rootViewController?.presentedViewController as? ResponseActionsOverlay)
            for _ in 0..<50 where overlay.view.window == nil || overlay.isBeingPresented { try await Task.sleep(for: .milliseconds(20)) }
            overlay.view.layoutIfNeeded(); overlay.view.layoutIfNeeded()
            func find(_ view: UIView, _ id: String) -> UIView? {
                view.accessibilityIdentifier == id ? view : view.subviews.lazy.compactMap { find($0, id) }.first
            }
            let card = try XCTUnwrap(find(overlay.view, "message.menu.bubble"))
            let shown = card.convert(card.bounds, to: nil), source = textView.convert(textView.bounds, to: nil)
            XCTAssertEqual(shown.minX, source.minX - sideInset, accuracy: 1, "\(side): the bubble's place")
            XCTAssertEqual(shown.width, source.width + 2 * sideInset, accuracy: 1, "\(side): the bubble's width")
            let reply = try XCTUnwrap(find(overlay.view, "message.menu.reply"))
            XCTAssertEqual(reply.convert(reply.bounds, to: nil).midX > host.window.bounds.midX, side == .own, "\(side): the menu on the bubble's side")
            overlay.close()
            for _ in 0..<50 where host.window.rootViewController?.presentedViewController != nil { try await Task.sleep(for: .milliseconds(20)) }
        }
    }

    func testOverlayReplyUsesTheQuoteIconOfTheOtherMessageMenus() throws {
        let quote = try XCTUnwrap(ImpoIcon.image(named: "quote")?.pngData())
        XCTAssertEqual(ImpoIcon.menuImage(named: "arrowshape.turn.up.left")?.pngData(), quote)
        XCTAssertEqual(ImpoIcon.menuImage(named: "doc.on.doc")?.pngData(), ImpoIcon.image(named: "copy")?.pngData())
    }

    func testShortBubbleHugsItsText() async throws {
        let host = try await MessageHost(ConversationUserMessage(text: "Hi there", reply: {}))
        defer { host.close() }
        let textView = try XCTUnwrap(host.textViews().first)
        XCTAssertLessThan(textView.bounds.width, 120)
        XCTAssertLessThan(textView.bounds.height, 30, "One line, not wrapped")
    }

    func testOthersBubbleAndOwnBubbleShareTheMessageMenu() async throws {
        let bob = MessageAuthor(name: "Bob Smith", isSelf: false, kind: "member", userId: "u-bob")
        let replies = ReplyCount()
        let host = try await MessageHost(VStack {
            PersonMessage(message: ChatMessage(role: "user", text: "Who picks up the kids?", author: bob), identifier: "chat.message",
                          reply: { replies.count += 1 }) { EmptyView() }
            PersonMessage(message: ChatMessage(role: "user", text: "I will."), identifier: "chat.message",
                          reply: { replies.count += 10 }) { EmptyView() }
        })
        defer { host.close() }
        let views = host.textViews()
        XCTAssertEqual(views.count, 2)
        for view in views {
            XCTAssertEqual(view.messageMenu.style, .actionsOverlay)
            XCTAssertTrue(view.isSelectionEnabled)
            view.messageMenu.actions?.reply?()
        }
        XCTAssertEqual(replies.count, 11)
    }

    func testAgentReplySelectStartsAtThePressedParagraphInPlace() async throws {
        let defaults = try XCTUnwrap(UserDefaults(suiteName: "select-in-place-\(UUID().uuidString)"))
        let replies = ReplyCount()
        let host = try await MessageHost(ConversationAssistantMessage(id: "reply", text: "First paragraph of the reply.\n\nSecond paragraph.",
                                                                      identifier: "chat.message.assistant", reply: { replies.count += 1 }) { EmptyView() }
            .environment(AppModel(defaults: defaults)))
        defer { host.close() }
        let textView = try XCTUnwrap(host.textViews().first)
        XCTAssertEqual(textView.messageMenu.style, .actionsOverlay)
        XCTAssertTrue(textView.isSelectionEnabled, "Agent replies are selectable again (ad4101d9 turned this off)")
        XCTAssertEqual(textView.messageMenu.actions?.selectTitle, "Select text")
        textView.messageMenu.actions?.reply?()
        XCTAssertEqual(replies.count, 1)

        let string = textView.attributedText.string as NSString
        let second = string.range(of: "Second paragraph.")
        let position = try XCTUnwrap(textView.position(from: textView.beginningOfDocument, offset: second.location + 2))
        let caret = textView.caretRect(for: position)
        let pressed = textView.messageMenu.paragraphRange(at: CGPoint(x: caret.midX, y: caret.midY))
        XCTAssertEqual(pressed, second)
        textView.messageMenu.beginSelection(in: pressed)
        host.assertSelectsInPlace(textView, second)
        textView.messageMenu.finish()

        textView.messageMenu.selectResponse()
        host.assertSelectsInPlace(textView, NSRange(location: 0, length: string.length))
    }
}

@MainActor private final class ReplyCount {
    var count = 0
}

@MainActor private final class MessageHost {
    let window: UIWindow
    private let previous: UIWindow?

    init(_ view: some View) async throws {
        let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        previous = scene.windows.first { $0.isKeyWindow }
        window = UIWindow(windowScene: scene)
        window.frame = CGRect(x: 0, y: 0, width: 390, height: 844)
        window.rootViewController = UIHostingController(rootView: AnyView(view.padding(16).frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)))
        window.windowLevel = .alert + 1
        window.makeKeyAndVisible()
        for _ in 0..<50 {
            window.layoutIfNeeded()
            if !textViews().isEmpty && textViews().allSatisfy({ $0.attributedText.length > 0 && $0.bounds.width > 0 }) { break }
            try await Task.sleep(for: .milliseconds(20))
        }
    }

    func descendants(_ view: UIView) -> [UIView] { [view] + view.subviews.flatMap(descendants) }

    func textViews() -> [ResponseMarkdownTextView] {
        descendants(window).compactMap { $0 as? ResponseMarkdownTextView }
    }

    func assertSelectsInPlace(_ textView: ResponseMarkdownTextView, _ range: NSRange, file: StaticString = #filePath, line: UInt = #line) {
        XCTAssertEqual(textView.messageMenu.phase, .selection, file: file, line: line)
        XCTAssertTrue(textView.isFirstResponder, file: file, line: line)
        XCTAssertEqual(textView.selectedRange, range, file: file, line: line)
        XCTAssertTrue(textView.window === window, "The selection stays in the conversation", file: file, line: line)
        XCTAssertNil(window.rootViewController?.presentedViewController, "No sheet, dialog or page for selecting", file: file, line: line)
    }

    func close() {
        for textView in textViews() { textView.messageMenu.finish() }
        window.isHidden = true
        window.rootViewController = nil
        previous?.makeKey()
    }
}
