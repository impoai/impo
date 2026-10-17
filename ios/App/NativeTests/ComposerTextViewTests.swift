import XCTest
import SwiftUI
import InstantClient
@testable import Instant

@MainActor final class ComposerTextViewTests: XCTestCase {
    private let chineseDraft = "\u{9644}\u{8FD1}\u{7684}\u{5496}\u{5561}\u{9986}"

    func testAcceptedSendClearsMarkedTextWithAndWithoutKeyboardDismissal() async throws {
        for dismiss in [true, false] {
            let fixture = try await ComposerFixture(dismissOnSend: dismiss)
            defer { fixture.close() }
            fixture.compose(chineseDraft)
            XCTAssertNotNil(fixture.input.markedTextRange)
            XCTAssertEqual(fixture.state.text, chineseDraft)

            // Both the Send button and native Send key use this accepted-send binding update.
            if dismiss { fixture.state.send() }
            else {
                XCTAssertEqual(fixture.input.delegate?.textView?(fixture.input,
                    shouldChangeTextIn: fixture.input.selectedRange, replacementText: "\n"), false)
            }
            try await Task.sleep(for: .milliseconds(250))
            XCTAssertEqual(fixture.state.sent, [chineseDraft])
            XCTAssertEqual(fixture.state.text, "")
            XCTAssertEqual(fixture.input.text, "", "The placeholder must never cover a stale native draft.")
            XCTAssertNil(fixture.input.markedTextRange)
            XCTAssertEqual(fixture.input.isFirstResponder, !dismiss)
            attach(fixture.window, name: dismiss ? "Cleared Chat composer" : "Cleared Conversation composer")

            fixture.input.insertText("Next message")
            fixture.input.delegate?.textViewDidChange?(fixture.input)
            XCTAssertEqual(fixture.state.text, "Next message", "The next message must not restore sent composition.")
        }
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
        _ = fixture.input.delegate?.textView?(fixture.input,
            shouldChangeTextIn: fixture.input.selectedRange, replacementText: "\n")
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

    private func attach(_ window: UIWindow, name: String) {
        let image = UIGraphicsImageRenderer(bounds: window.bounds).image { _ in
            window.drawHierarchy(in: window.bounds, afterScreenUpdates: true)
        }
        let attachment = XCTAttachment(image: image)
        attachment.name = name; attachment.lifetime = .keepAlways; add(attachment)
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
    func send() {
        guard acceptsSend else { return }
        sent.append(text)
        text = ""
        if dismissOnSend { focused = false }
    }
}

@MainActor private struct ComposerHarness: View {
    @Bindable var state: ComposerDraft
    let voice = VoiceInput()
    var body: some View {
        VStack {
            Text(state.status)
            Spacer()
            ChatComposer(text: $state.text, focused: $state.focused, attachments: $state.attachments,
                placeholder: "Chat or hold to speak...", identifier: "composer", voice: voice,
                onSend: { state.send() }, onClip: { _ in })
        }.padding(16).background(InstantStyle.paper)
    }
}

@MainActor private final class ComposerFixture {
    let state: ComposerDraft
    let window: UIWindow
    let input: UITextView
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
        input = try XCTUnwrap(descendants(host.view).first { $0.accessibilityIdentifier == "composer.input" } as? UITextView)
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
        // Programmatic UITextInput calls do not provide the keyboard's change callback.
        input.delegate?.textViewDidChange?(input)
    }

    func close() {
        window.endEditing(true)
        window.isHidden = true
        previousWindow?.makeKey()
    }
}
