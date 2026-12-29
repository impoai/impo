import XCTest
import SwiftUI
import InstantClient
@testable import Instant

@MainActor final class ComposerTextViewTests: XCTestCase {
    private let chineseDraft = "\u{9644}\u{8FD1}\u{7684}\u{5496}\u{5561}\u{9986}"

    func testMentionCompletionReplacesOnlyTheTokenAtTheCaret() throws {
        let draft = "📎 Ask @Impo, then @Kitchn tomorrow"
        let range = (draft as NSString).range(of: "@Kit")
        let edit = try XCTUnwrap(ComposerMentionEdit(text: draft, caret: NSRange(location: NSMaxRange(range), length: 0)))
        XCTAssertEqual(edit.query, "Kit")
        let gadget = ComposerMention(name: "Kitchen", detail: "", target: GadgetMentionTarget(pairingId: "p1", scope: "family"))
        let result = try XCTUnwrap(edit.completing(gadget))
        XCTAssertEqual(result.text, "📎 Ask @Impo, then @Kitchen tomorrow")
        XCTAssertEqual(result.offset, "📎 Ask @Impo, then @Kitchen ".utf16.count)
    }

    func testAgentChoiceConsumesOnlyTheQueryAndKeepsTheCaretInTheBody() throws {
        let agent = ComposerMention(name: "impo", detail: "", target: nil)
        for (before, after, expected, prefix) in [
            ("@", "", "", ""),
            ("@im", " tomorrow", "tomorrow", ""),
            ("📎 @Kim @im", "po tomorrow", "📎 @Kim tomorrow", "📎 @Kim "),
            ("@en", "o, @Lamp", ", @Lamp", ""),
            ("@impo said\n@", "keep this", "@impo said\nkeep this", "@impo said\n"),
        ] {
            let edit = try XCTUnwrap(ComposerMentionEdit(text: before + after, caret: NSRange(location: before.utf16.count, length: 0)))
            XCTAssertEqual(edit.completing(agent), ComposerMentionCaret(text: expected, offset: prefix.utf16.count))
        }
        let member = ComposerMention(name: "impo", detail: "", target: nil, userId: "p1")
        let edit = try XCTUnwrap(ComposerMentionEdit(text: "@", caret: NSRange(location: 1, length: 0)))
        XCTAssertEqual(edit.completing(member)?.text, "@impo ")
    }

    func testAcceptedSendStartsNextDraftBeforeAnotherKeyboardEdit() async throws {
        let fixture = try await ComposerFixture()
        defer { fixture.close() }
        fixture.input.insertText("First")
        XCTAssertEqual(fixture.state.text, "First")
        fixture.send()
        XCTAssertEqual(fixture.state.sent, ["First"])
        XCTAssertEqual(fixture.state.text, "")
        XCTAssertEqual(fixture.input.text, "")
        fixture.input.insertText("Next")
        XCTAssertEqual(fixture.input.text, "Next")
        XCTAssertEqual(fixture.state.text, "Next")
        try await Task.sleep(for: .milliseconds(250))
        XCTAssertEqual(fixture.input.text, "Next")
        XCTAssertEqual(fixture.state.text, "Next")
        XCTAssertTrue(fixture.input.isFirstResponder)
    }

    func testLateKeyboardCallbacksCannotRestoreTheSentDraftOrSubmitItsSuccessor() async throws {
        let fixture = try await ComposerFixture()
        defer { fixture.close() }
        let old = fixture.input
        let change = try XCTUnwrap(old.onTextChange)
        let delegate = try XCTUnwrap(old.delegate)
        fixture.compose(chineseDraft)
        fixture.send()
        XCTAssertEqual(fixture.state.sent, [chineseDraft])
        XCTAssertNil(old.window)
        XCTAssertNil(old.delegate)
        XCTAssertNil(old.onTextChange)
        XCTAssertTrue(fixture.input.window === fixture.window)
        XCTAssertTrue(fixture.input.isFirstResponder)
        old.insertText("!")
        change(chineseDraft + "!")
        XCTAssertEqual(fixture.state.text, "")
        XCTAssertEqual(fixture.input.text, "")
        fixture.compose("Next")
        change(chineseDraft)
        delegate.textViewDidEndEditing?(old)
        XCTAssertEqual(delegate.textView?(old, shouldChangeTextIn: old.selectedRange, replacementText: "\n"), false)
        XCTAssertEqual(fixture.state.sent, [chineseDraft])
        XCTAssertTrue(fixture.state.focused)
        XCTAssertEqual(fixture.state.text, "Next")
        XCTAssertEqual(fixture.input.text, "Next")
        XCTAssertNotNil(fixture.input.markedTextRange)
    }

    func testConsecutiveIdenticalMessagesAreSeparateDrafts() async throws {
        let fixture = try await ComposerFixture()
        defer { fixture.close() }
        for _ in 0..<3 {
            fixture.input.insertText("Again")
            fixture.send()
            XCTAssertEqual(fixture.input.text, "")
            XCTAssertEqual(fixture.state.text, "")
            XCTAssertTrue(fixture.input.isFirstResponder)
        }
        XCTAssertEqual(fixture.state.sent, ["Again", "Again", "Again"])
    }

    func testNextDraftDoesNotInheritAQuoteOrAnOldAcceptance() async throws {
        let fixture = try await ComposerFixture()
        defer { fixture.close() }
        let reply = "> A question\n\nMy answer"
        fixture.state.text = reply
        try await Task.sleep(for: .milliseconds(250))
        XCTAssertEqual(fixture.input.text, "My answer")
        let oldAcceptance = fixture.acceptance()
        fixture.send()
        fixture.input.insertText("New topic")
        oldAcceptance()
        XCTAssertEqual(fixture.state.sent, [reply])
        XCTAssertEqual(fixture.input.text, "New topic")
        XCTAssertEqual(fixture.state.text, "New topic")
    }

    func testAcceptedSendClearsMarkedTextWithAndWithoutKeyboardDismissal() async throws {
        for dismiss in [true, false] {
            let fixture = try await ComposerFixture(dismissOnSend: dismiss)
            defer { fixture.close() }
            fixture.compose(chineseDraft)
            XCTAssertNotNil(fixture.input.markedTextRange)
            XCTAssertEqual(fixture.state.text, chineseDraft)

            fixture.send()
            XCTAssertEqual(fixture.input.text, "")
            try await Task.sleep(for: .milliseconds(250))
            XCTAssertEqual(fixture.state.sent, [chineseDraft])
            XCTAssertEqual(fixture.state.text, "")
            XCTAssertEqual(fixture.input.text, "", "The placeholder must never cover a stale native draft.")
            XCTAssertTrue(fixture.input.showsPlaceholder)
            XCTAssertNil(fixture.input.markedTextRange)
            XCTAssertEqual(fixture.input.isFirstResponder, !dismiss)
            attach(fixture.window, name: dismiss ? "Cleared Chat composer" : "Cleared Conversation composer")

            fixture.input.insertText("Next message")
            XCTAssertEqual(fixture.state.text, "Next message", "The next message must not restore sent composition.")
            XCTAssertFalse(fixture.input.showsPlaceholder)
        }
    }

    func testKeyboardTextAfterAcceptedSendReachesTheDraftAndHidesThePlaceholder() async throws {
        let late = "\u{8FD9}\u{4F60}\u{5F97}\u{559D} 5 \u{5E74}"
        let fixture = try await ComposerFixture()
        defer { fixture.close() }
        fixture.compose(chineseDraft)
        XCTAssertEqual(fixture.input.delegate?.textView?(fixture.input,
            shouldChangeTextIn: fixture.input.selectedRange, replacementText: "\n"), false)
        try await Task.sleep(for: .milliseconds(250))
        XCTAssertEqual(fixture.state.sent, [chineseDraft])
        XCTAssertEqual(fixture.input.text, "")
        XCTAssertTrue(fixture.input.showsPlaceholder)

        fixture.input.setMarkedText(late, selectedRange: NSRange(location: late.utf16.count, length: 0))
        XCTAssertEqual(fixture.state.text, late, "Text a keyboard delivers after Send must reach the draft without a delegate call.")
        XCTAssertFalse(fixture.input.showsPlaceholder, "The placeholder must never cover text in the field.")
        try await Task.sleep(for: .milliseconds(250))
        XCTAssertEqual(fixture.input.text, late)
        XCTAssertNotNil(fixture.input.markedTextRange)
        XCTAssertFalse(fixture.input.showsPlaceholder)
        attach(fixture.window, name: "Keyboard text after Send")
    }

    func testDraftViewShowsPlaceholderOnlyWhileItsOwnTextIsEmpty() throws {
        let view = DraftTextView(frame: CGRect(x: 0, y: 0, width: 320, height: 44))
        var reported: [String] = []
        view.onTextChange = { reported.append($0) }
        view.placeholder = "Message the group\u{2026}"
        XCTAssertTrue(view.showsPlaceholder)

        let all = try XCTUnwrap(view.textRange(from: view.beginningOfDocument, to: view.endOfDocument))
        view.replace(all, withText: chineseDraft)
        XCTAssertEqual(reported, [chineseDraft])
        XCTAssertFalse(view.showsPlaceholder)

        XCTAssertTrue(view.show(""))
        XCTAssertEqual(view.text, "")
        XCTAssertTrue(view.showsPlaceholder)
        XCTAssertEqual(reported, [chineseDraft], "A change the screen made is not reported back to it.")
        XCTAssertFalse(view.show(""), "A draft the field already shows leaves the native buffer alone.")

        XCTAssertTrue(view.show("Use this suggestion"))
        XCTAssertFalse(view.showsPlaceholder)
        view.layoutIfNeeded()
        XCTAssertFalse(view.showsPlaceholder)
    }

    func testInputAppliedDuringAClearDoesNotSurviveIt() throws {
        let view = FlushingDraftView(frame: CGRect(x: 0, y: 0, width: 320, height: 44))
        var reported: [String] = []
        view.onTextChange = { reported.append($0) }
        view.placeholder = "Message the group\u{2026}"
        let all = try XCTUnwrap(view.textRange(from: view.beginningOfDocument, to: view.endOfDocument))
        view.replace(all, withText: chineseDraft)
        view.pending = "\u{8FD9}\u{4F60}\u{5F97}\u{559D} 5 \u{5E74}"

        XCTAssertTrue(view.show(""))
        XCTAssertNil(view.pending)
        XCTAssertEqual(view.text, "", "Keyboard input queued before Send belongs to the sent draft, not the next one.")
        XCTAssertTrue(view.showsPlaceholder)
        XCTAssertEqual(reported, [chineseDraft])
    }

    func testBackgroundUpdatePreservesMarkedTextAndSelection() async throws {
        let fixture = try await ComposerFixture()
        defer { fixture.close() }
        fixture.compose(chineseDraft)
        let selection = fixture.input.selectedRange
        fixture.state.status = "A reply is streaming"
        try await Task.sleep(for: .milliseconds(250))
        XCTAssertEqual(fixture.input.text, chineseDraft)
        XCTAssertEqual(fixture.state.text, chineseDraft)
        XCTAssertNotNil(fixture.input.markedTextRange)
        XCTAssertEqual(fixture.input.selectedRange, selection)
        XCTAssertTrue(fixture.input.isFirstResponder)
    }

    func testRejectedSendKeepsDraftAndComposition() async throws {
        let fixture = try await ComposerFixture()
        defer { fixture.close() }
        fixture.compose(chineseDraft)
        fixture.state.acceptsSend = false
        let original = fixture.input
        fixture.send()
        XCTAssertTrue(fixture.input === original)
        try await Task.sleep(for: .milliseconds(250))
        XCTAssertTrue(fixture.state.sent.isEmpty)
        XCTAssertEqual(fixture.input.text, chineseDraft)
        XCTAssertEqual(fixture.state.text, chineseDraft)
        XCTAssertNotNil(fixture.input.markedTextRange)
    }

    func testExplicitReplacementUpdatesFocusedNativeDraft() async throws {
        let fixture = try await ComposerFixture()
        defer { fixture.close() }
        fixture.compose(chineseDraft)
        fixture.state.text = "Use this suggestion"
        try await Task.sleep(for: .milliseconds(250))
        XCTAssertEqual(fixture.input.text, "Use this suggestion")
        XCTAssertEqual(fixture.state.text, "Use this suggestion")
        XCTAssertNil(fixture.input.markedTextRange)
        XCTAssertTrue(fixture.input.isFirstResponder)
    }

    func testAttachmentsUseTheSendSideOfTheComposer() async throws {
        let fixture = try await ComposerFixture(dismissOnSend: true)
        defer { fixture.close() }
        func capture(name: String, mediaType: String) async throws -> [Int] {
            fixture.state.attachments = [try JSONDecoder().decode(UploadedAttachment.self, from: Data("""
                {"id":"sample","name":"\(name)","mediaType":"\(mediaType)","sizeBytes":100,"status":"ready"}
                """.utf8))]
            try await Task.sleep(for: .milliseconds(350))
            let frame = try XCTUnwrap(fixture.attachmentFrame())
            let image = UIGraphicsImageRenderer(bounds: fixture.window.bounds).image { _ in
                fixture.window.drawHierarchy(in: fixture.window.bounds, afterScreenUpdates: true)
            }
            let attachment = XCTAttachment(image: image)
            attachment.name = "Composer with \(name)"
            attachment.lifetime = .keepAlways
            add(attachment)
            return try [frame.minX + 22, frame.maxX - 22].map { x in
                let rect = CGRect(x: x, y: frame.midY - 4, width: 8, height: 8)
                let pixels = rect.applying(CGAffineTransform(scaleX: image.scale, y: image.scale))
                let crop = try XCTUnwrap(image.cgImage?.cropping(to: pixels))
                var rgb = [UInt8](repeating: 0, count: 4)
                let context = try XCTUnwrap(CGContext(data: &rgb, width: 1, height: 1, bitsPerComponent: 8,
                    bytesPerRow: 4, space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue))
                context.draw(crop, in: CGRect(x: 0, y: 0, width: 1, height: 1))
                return rgb.prefix(3).map(Int.init).reduce(0, +)
            }
        }
        let document = try await capture(name: "Paper.pdf", mediaType: "application/pdf")
        let photo = try await capture(name: "Photo.jpg", mediaType: "image/jpeg")
        XCTAssertGreaterThan(document[0], document[1], "A document uses the trailing edge next to Send")
        XCTAssertGreaterThan(photo[0], photo[1], "A photo uses the trailing edge next to Send")
    }

    private func attach(_ window: UIWindow, name: String) {
        let image = UIGraphicsImageRenderer(bounds: window.bounds).image { _ in
            window.drawHierarchy(in: window.bounds, afterScreenUpdates: true)
        }
        let attachment = XCTAttachment(image: image)
        attachment.name = name; attachment.lifetime = .keepAlways; add(attachment)
    }
}

private final class FlushingDraftView: DraftTextView {
    var pending: String?
    override var text: String! {
        get { super.text }
        set {
            super.text = newValue
            if let pending {
                self.pending = nil
                insertText(pending)
            }
        }
    }
}

@MainActor @Observable private final class ComposerDraft {
    var text = ""
    var focused = true
    var attachments: [UploadedAttachment] = []
    var status = "Composer regression"
    var acceptsSend = true
    var sent: [String] = []
    let dismissOnSend: Bool
    init(dismissOnSend: Bool) { self.dismissOnSend = dismissOnSend }
    func send() -> Bool {
        guard acceptsSend else { return false }
        sent.append(text)
        text = ""
        if dismissOnSend { focused = false }
        return true
    }
}

@MainActor private struct ComposerHarness: View {
    @Bindable var state: ComposerDraft
    let voice = VoiceInput()
    var body: some View {
        let action: ChatComposer.SendAction = state.dismissOnSend
            ? .direct { accepted in if state.send() { accepted() } }
            : .queued { _ in state.send() }
        VStack {
            Text(state.status)
            Spacer()
            ChatComposer(text: $state.text, focused: $state.focused, attachments: $state.attachments,
                placeholder: "Chat or hold to speak...", identifier: "composer", voice: voice,
                onSend: action, onSpoken: { _, _ in })
        }.padding(16).background(InstantStyle.paper)
    }
}

@MainActor private final class ComposerFixture {
    let state: ComposerDraft
    let window: UIWindow
    private let coordinator: ComposerTextView.Coordinator
    var input: DraftTextView { coordinator.input }
    private let previousWindow: UIWindow?

    init(dismissOnSend: Bool = false) async throws {
        state = ComposerDraft(dismissOnSend: dismissOnSend)
        let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        previousWindow = scene.windows.first { $0.isKeyWindow }
        window = UIWindow(windowScene: scene)
        window.frame = scene.coordinateSpace.bounds
        window.overrideUserInterfaceStyle = dismissOnSend ? .light : .dark
        let defaults = try XCTUnwrap(UserDefaults(suiteName: "composer-test-\(UUID().uuidString)"))
        let host = UIHostingController(rootView: ComposerHarness(state: state)
            .environment(AppModel(defaults: defaults))
            .environment(ListeningModel(storageRoot: FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString),
                observeAudio: false, observeNetwork: false)))
        window.rootViewController = host
        window.windowLevel = .alert + 1
        window.makeKeyAndVisible()
        host.view.layoutIfNeeded()
        func descendants(_ view: UIView) -> [UIView] { [view] + view.subviews.flatMap(descendants) }
        let initial = try XCTUnwrap(descendants(host.view).first { $0.accessibilityIdentifier == "composer.input" } as? DraftTextView)
        coordinator = try XCTUnwrap(initial.delegate as? ComposerTextView.Coordinator)
        for _ in 0..<50 where !input.isFirstResponder {
            state.focused = true
            window.makeKey()
            input.becomeFirstResponder()
            try await Task.sleep(for: .milliseconds(20))
        }
        XCTAssertTrue(input.isFirstResponder)
    }

    func compose(_ text: String) {
        input.setMarkedText(text, selectedRange: NSRange(location: text.utf16.count, length: 0))
    }

    func send() {
        XCTAssertEqual(input.delegate?.textView?(input, shouldChangeTextIn: input.selectedRange, replacementText: "\n"), false)
    }

    func acceptance() -> () -> Void { coordinator.parent.session.onAcceptance() }

    func attachmentFrame() -> CGRect? {
        func scrollView(in view: UIView) -> UIScrollView? {
            if let scroll = view as? UIScrollView, scroll.bounds.height == 44 { return scroll }
            return view.subviews.lazy.compactMap(scrollView(in:)).first
        }
        guard let strip = scrollView(in: window) else { return nil }
        return strip.convert(strip.bounds, to: window)
    }

    func close() {
        window.endEditing(true)
        window.isHidden = true
        previousWindow?.makeKey()
    }
}
