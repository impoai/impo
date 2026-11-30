import SwiftUI
import InstantClient
import VoiceInputCore
import VoiceInputUI

/// A real hold across the composer. Taps continue to the text view/buttons;
/// recognition cancels their touch and tracks the finger until release.
struct ComposerHoldGesture: UIGestureRecognizerRepresentable {
    var enabled: Bool
    var holds = true
    var onTap: (@MainActor () -> Void)?
    var onBegan: () -> Void
    var onMoved: (Bool) -> Void
    var onEnded: () -> Void
    var onCancelled: () -> Void

    func makeCoordinator(converter: CoordinateSpaceConverter) -> Coordinator { Coordinator() }

    func makeUIGestureRecognizer(context: Context) -> ComposerPressRecognizer {
        let recognizer = ComposerPressRecognizer()
        recognizer.minimumPressDuration = 0.35
        recognizer.allowableMovement = 12
        recognizer.cancelsTouchesInView = true
        recognizer.isEnabled = enabled
        recognizer.onTap = onTap
        return recognizer
    }

    func updateUIGestureRecognizer(_ recognizer: ComposerPressRecognizer, context: Context) {
        recognizer.isEnabled = enabled
        recognizer.onTap = onTap
    }

    func handleUIGestureRecognizerAction(_ recognizer: ComposerPressRecognizer, context: Context) {
        // Window coordinates remain stable when dismissing the keyboard moves the dock.
        let y = recognizer.location(in: nil).y
        switch recognizer.state {
        case .began:
            context.coordinator.originY = y
            context.coordinator.holding = holds
            if holds { onBegan() }
        case .changed:
            if context.coordinator.holding { onMoved(y - context.coordinator.originY < -65) }
        case .ended:
            guard context.coordinator.holding else { break }
            onMoved(y - context.coordinator.originY < -65)
            onEnded()
        case .cancelled, .failed:
            if context.coordinator.holding { onCancelled() }
        default:
            break
        }
    }

    final class Coordinator {
        var originY: CGFloat = 0
        var holding = false
    }
}

final class ComposerPressRecognizer: UILongPressGestureRecognizer {
    var onTap: (@MainActor () -> Void)?

    override func touchesEnded(_ touches: Set<UITouch>, with event: UIEvent) {
        let tapped = state == .possible
        super.touchesEnded(touches, with: event)
        if tapped { onTap?() }
    }
}

@MainActor @Observable
final class VoiceInput {
    var notice: String?
    @ObservationIgnored let id = UUID()
    @ObservationIgnored private var blocked = false
    @ObservationIgnored private var armed = false
    @ObservationIgnored private let cancelFeedback = UISelectionFeedbackGenerator()

    static func joined(_ text: String, _ spoken: String) -> String { VoiceText.join(text, spoken) }

    func hold(_ dictation: VoiceDictation, sendsOnRelease: Bool, echoActive: Bool, assistantName: String, live: Bool, target: String,
              deliver: @escaping VoiceDictation.Deliver) {
        notice = nil
        armed = false
        if dictation.needsPermission, !dictation.isActive, !echoActive, live {
            blocked = true
            Task {
                notice = await dictation.requestPermission()
                    ? "You're all set. Hold the input field again to talk."
                    : "Allow Microphone access in Settings to talk to Impo."
            }
            return
        }
        blocked = !start(dictation, handsFree: false, sendsOnRelease: sendsOnRelease, echoActive: echoActive, assistantName: assistantName,
                         live: live, target: target, deliver: deliver)
        guard !blocked else { return }
        cancelFeedback.prepare()
        UIImpactFeedbackGenerator(style: .medium).impactOccurred()
    }

    func tap(_ dictation: VoiceDictation, echoActive: Bool, assistantName: String, live: Bool, target: String,
             deliver: @escaping VoiceDictation.Deliver) {
        if dictation.isRecording(for: id) {
            dictation.finish(owner: id)
            return
        }
        notice = nil
        guard start(dictation, handsFree: true, sendsOnRelease: false, echoActive: echoActive, assistantName: assistantName, live: live,
                    target: target, deliver: deliver) else { return }
        UIImpactFeedbackGenerator(style: .light).impactOccurred()
    }

    func move(cancel: Bool, _ dictation: VoiceDictation) {
        guard !blocked, dictation.isRecording(for: id), cancel != armed else { return }
        armed = cancel
        dictation.armCancel(cancel, owner: id)
        cancelFeedback.selectionChanged()
        cancelFeedback.prepare()
    }

    func release(_ dictation: VoiceDictation) {
        if blocked { blocked = false; return }
        let cancelled = armed
        armed = false
        if cancelled { dictation.cancel(owner: id) } else { dictation.finish(owner: id) }
    }

    func interrupted(_ dictation: VoiceDictation) {
        if blocked { blocked = false; return }
        armed = false
        dictation.finish(owner: id, stoppedBy: .interrupted)
    }

    func leave(_ dictation: VoiceDictation) {
        blocked = false
        armed = false
        dictation.detach(owner: id)
    }

    private func start(_ dictation: VoiceDictation, handsFree: Bool, sendsOnRelease: Bool, echoActive: Bool, assistantName: String,
                       live: Bool, target: String, deliver: @escaping VoiceDictation.Deliver) -> Bool {
        if dictation.isActive {
            if !dictation.isRecording(for: id) { notice = "Voice input is in use in another conversation. Finish it there first." }
            return false
        }
        if echoActive {
            notice = "Rewind is using the microphone. Stop Rewind to talk to \(assistantName)."
            return false
        }
        if !live && dictation.fixture == nil {
            notice = VoiceTranscriptionError.needsServer.errorDescription
            return false
        }
        return dictation.begin(handsFree: handsFree, sendsOnRelease: sendsOnRelease, target: target, owner: id, deliver: deliver)
    }
}

/// The one message composer used by Chat, new tasks, task conversations and Rewind questions
/// (docs/composer.md): camera, native multiline text or a Hold to talk bar, a mode control that
/// becomes Send once there is a draft, and + for the attachment panel. Sliding up cancels a hold.
/// A problem with what the user is sending, shown inside the composer.
struct ComposerNotice {
    struct Action { let title: String; let run: () -> Void }
    let text: String
    var action: Action?
}

/// Connection trouble as one thin line above the composer. Reload only re-reads; it never resends.
struct ConversationConnectionLine: View {
    let state: ChatConnection
    let reload: () -> Void
    var body: some View {
        HStack(spacing: AppSpace.s2) {
            if state == .reconnecting {
                ProgressView().controlSize(.mini)
                Text("Reconnecting…")
            } else {
                Text("Can't reach Impo")
                Button(action: reload) { Text("Reload").frame(minHeight: 44).contentShape(Rectangle()) }
                    .font(AppFont.meta.weight(.semibold)).foregroundStyle(InstantStyle.ink)
                    .accessibilityIdentifier("chat.connection.reload")
            }
        }
        .font(AppFont.meta).foregroundStyle(InstantStyle.muted)
        .frame(maxWidth: .infinity, alignment: .leading).padding(.horizontal, 14)
        .accessibilityElement(children: .contain).accessibilityIdentifier("chat.connection")
    }
}

/// "Reply stopped" or "Reply failed" under a reply that ended without finishing.
struct ReplyStatusLine: View {
    let text: String
    var body: some View {
        Text(text).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
            .accessibilityIdentifier("reply.status")
    }
}

struct ChatComposer: View {
    @Environment(AppModel.self) private var model
    @Environment(ListeningModel.self) private var listening
    @Binding var text: String
    @Binding var focused: Bool
    @Binding var attachments: [UploadedAttachment]
    var incoming: Binding<[IncomingAttachment]>?
    let placeholder: String
    var agentTarget: Binding<Bool>? = nil
    var agentName = "impo"
    /// Accessibility prefix: `<identifier>.input`, `.voice`, `.send`, `.mode`, `.camera`, `.attachments.add`, `.panel`, `.voice.notice`.
    var identifier = "chat"
    var sendDisabled = false
    /// A problem with what is being sent, with an optional action such as Retry.
    var notice: ComposerNotice?
    /// Whether the attachment panel is open, for a screen that moves other controls aside; else the composer keeps it.
    var panel: Binding<Bool>?
    /// False where files may not be sent (a member in a shared gadget's conversation): no camera,
    /// photo or file controls. Text, voice, Call and Live stay.
    var attaches = true
    let voice: VoiceInput
    var voiceTarget: String?
    /// Main Chat only: the panel's Call tile.
    var onCall: (() -> Void)?
    /// Main Chat only: the panel's Live tile, Gadget Live on an online gadget.
    var onLive: (() -> Void)?
    var onMentionAnchor: ((CGFloat?) -> Void)?
    let onSend: () -> Void
    let onSpoken: @MainActor (String) async throws -> Void
    @State private var attachmentBlocked = false
    @State private var ownPanel = false
    /// The person's last choice, on this device: "text" or "voice" (docs/composer.md).
    @AppStorage("composer.inputMode") private var inputMode = ProcessInfo.processInfo.arguments.contains("--voice-mode") ? "voice" : "text"

    var body: some View {
        VStack(spacing: 10) {
            if let notice {
                HStack(alignment: .center, spacing: 8) {
                    Text(notice.text).font(AppFont.meta).fixedSize(horizontal: false, vertical: true)
                        .frame(maxWidth: .infinity, alignment: .leading).padding(.vertical, 8)
                        .accessibilityIdentifier("\(identifier).notice")
                    if let action = notice.action {
                        Button(action: action.run) { Text(action.title).frame(minHeight: 44).padding(.horizontal, 10).contentShape(Rectangle()) }
                            .font(AppFont.meta.weight(.semibold)).foregroundStyle(InstantStyle.ink)
                            .accessibilityIdentifier("\(identifier).notice.action")
                    }
                }.foregroundStyle(InstantStyle.muted).padding(.leading, 14).padding(.trailing, 4).frame(minHeight: 44)
                    .paperSurface(cornerRadius: AppRadii.lg, shadow: false)
            }
            if let notice = voice.notice {
                HStack(alignment: .center, spacing: 8) {
                    Text(notice).font(AppFont.meta).fixedSize(horizontal: false, vertical: true)
                        .frame(maxWidth: .infinity, alignment: .leading).padding(.vertical, 8)
                        .accessibilityIdentifier("\(identifier).voice.notice")
                    Button { voice.notice = nil } label: { ImpoIcon("xmark").frame(width: 44, height: 44) }
                        .accessibilityLabel("Dismiss voice notice")
                }.foregroundStyle(InstantStyle.muted).padding(.leading, 14).padding(.trailing, 4).frame(minHeight: 44)
                    .paperSurface(cornerRadius: AppRadii.lg, shadow: false)
            }
            VoiceRecoveryBanner(target: dictationTarget, endpoint: model.dictation.endpoint, store: model.dictation.store,
                                socket: model.dictation.socket, strings: model.dictation.strings) { spoken, _ in place(spoken) }
                .accessibilityIdentifier("\(identifier).voice.recovery")
            if model.dictation.isOpen(for: voice.id) {
                VoiceLivePanel(controller: model.dictation.controller, strings: model.dictation.strings)
                    .frame(maxWidth: .infinity)
                    .accessibilityIdentifier("\(identifier).voice.panel")
            }
            AttachmentPicker(files: $attachments, blocked: $attachmentBlocked, disabled: sendDisabled, incoming: incoming) { actions in
                VStack(spacing: AppSpace.s3) {
                    row(actions)
                    if panelOpen && hasPanel {
                        AttachmentPanel(actions: actions, identifier: "\(identifier).panel", attaches: attaches,
                                        onCall: onCall.map { call in { panelOpen = false; model.dictation.finish(owner: voice.id); call() } },
                                        onLive: onLive.map { live in { panelOpen = false; model.dictation.finish(owner: voice.id); live() } },
                                        close: { panelOpen = false })
                            .transition(.move(edge: .bottom).combined(with: .opacity))
                    }
                }
            }
        }
        .animation(.easeOut(duration: 0.18), value: panelOpen)
        .animation(.easeOut(duration: 0.18), value: model.dictation.isOpen(for: voice.id))
        .onChange(of: focused) { _, focused in if focused { panelOpen = false } }
        .onDisappear { voice.leave(model.dictation) }
    }

    private var dictationTarget: String { (voiceTarget ?? identifier) + "|" + (model.listeningScope ?? "local") }

    private func place(_ spoken: String) {
        if toAgent { insertAgentMention() }
        text = quoted.with(body: VoiceInput.joined(quoted.body, spoken))
        inputMode = "text"
    }

    private func deliver(_ spoken: String, _ ending: VoiceDictation.Ending) async throws {
        switch ending {
        case .released: try await onSpoken(spoken)
        case .inserted: place(spoken); focused = true
        case .done: place(spoken)
        }
    }

    private var panelOpen: Bool {
        get { panel?.wrappedValue ?? ownPanel }
        nonmutating set { if let panel { panel.wrappedValue = newValue } else { ownPanel = newValue } }
    }

    /// The panel has something to offer: attaching, or Main Chat's Call or Live.
    private var hasPanel: Bool { attaches || onCall != nil || onLive != nil }

    private var isEmpty: Bool { text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty && attachments.isEmpty }
    /// Voice mode shows the hold bar while there is no text; typed or transcribed text keeps its field and Send.
    /// Attachments stay above the bar and go with the clip.
    private var showsHoldBar: Bool { inputMode == "voice" && text.isEmpty }
    /// A file still uploading holds the clip back, so the words never leave without it.
    private var canHold: Bool { text.isEmpty && !attachmentBlocked && !sendDisabled }

    /// Camera, input (or the hold bar), mode or Send, and + on one row. The input still grows for a long draft.
    /// In text mode holding the empty field or the mode control records; in voice mode the whole composer does.
    private func row(_ actions: AttachmentActions) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            if let quote = quoted.quote { quoteBar(quote) }
            controls(actions)
        }
        .padding(8)
        .foregroundStyle(InstantStyle.iconStrong)
        .instantGlass(cornerRadius: 24)
    }

    /// What is being replied to, above the field, as in Today: two lines of the quote and a button that removes it.
    private func quoteBar(_ quote: String) -> some View {
        HStack(alignment: .center, spacing: 10) {
            Capsule().fill(InstantStyle.forest.opacity(0.5)).frame(width: 3).padding(.vertical, 2)
            let preview = QuotedDraft.preview(quote)
            Text((try? AttributedString(markdown: preview, options: .init(interpretedSyntax: .inlineOnlyPreservingWhitespace))) ?? AttributedString(preview))
                .font(AppFont.meta).foregroundStyle(InstantStyle.muted).lineLimit(2)
                .frame(maxWidth: .infinity, alignment: .leading)
                .accessibilityLabel("Replying to: \(quote)")
            Button { text = quoted.body } label: {
                ImpoIcon("x", size: 14).foregroundStyle(InstantStyle.icon).frame(width: 36, height: 36).contentShape(Rectangle())
            }
            .accessibilityLabel("Remove quote").accessibilityIdentifier("\(identifier).quote.remove")
        }
        .fixedSize(horizontal: false, vertical: true)
        .padding(.leading, 10).padding(.vertical, 4)
        .background(InstantStyle.hover, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
        .accessibilityElement(children: .contain).accessibilityIdentifier("\(identifier).quote")
    }

    private var quoted: QuotedDraft { QuotedDraft(text) }

    private func controls(_ actions: AttachmentActions) -> some View {
        HStack(spacing: 3) {
            if attaches {
                Button { focused = false; actions.openCamera() } label: {
                    ImpoIcon("camera", size: 20).frame(width: 44, height: 44).contentShape(Rectangle())
                }
                .buttonStyle(ToolbarButtonStyle()).disabled(actions.disabled)
                .accessibilityLabel("Take a photo").accessibilityIdentifier("\(identifier).camera")
            }
            HStack(spacing: 9) {
                HStack(spacing: 0) {
                    if showsHoldBar { holdBar } else { input }
                    if let agentTarget { agentButton(agentTarget) }
                }
                if isEmpty || showsHoldBar { modeToggle } else { sendButton }
            }
            .gesture(holdGesture(enabled: !showsHoldBar && canHold))
            if hasPanel {
                Button {
                    let open = !panelOpen
                    if open { focused = false }
                    panelOpen = open
                } label: {
                    ImpoIcon(panelOpen ? "x" : "plus", size: 20).frame(width: 44, height: 44).contentShape(Rectangle())
                }
                .buttonStyle(ToolbarButtonStyle())
                .accessibilityLabel(panelOpen ? "Close attachments" : "Attach")
                .accessibilityIdentifier("\(identifier).attachments.add")
            }
        }
    }

    private var input: some View {
        // Under a quote the field edits only the text below it; the draft keeps the quote in front.
        ComposerTextView(text: Binding(get: { quoted.body }, set: { text = quoted.with(body: $0) }), focused: $focused,
                         identifier: "\(identifier).input", onSend: { if !sendDisabled && !attachmentBlocked { Haptics.action(); send() } },
                         onMentionAnchor: onMentionAnchor)
            .overlay(alignment: .leading) {
                if quoted.body.isEmpty {
                    Text(placeholder).font(AppFont.ui).foregroundStyle(InstantStyle.tertiary).lineLimit(1)
                        .allowsHitTesting(false)
                }
            }
    }

    private var toAgent: Bool { agentTarget?.wrappedValue == true }

    private var holdBar: some View {
        let recording = model.dictation.isRecording(for: voice.id)
        let usable = recording || !attachmentBlocked
        return Text(recording ? "Listening…" : attachmentBlocked ? "Uploading…" : toAgent ? "Hold to ask \(agentName)" : "Hold to talk")
            .font(AppFont.ui.weight(.semibold))
            .lineLimit(1).minimumScaleFactor(0.75)
            .foregroundStyle(attachmentBlocked && !recording ? InstantStyle.tertiary : InstantStyle.ink)
            .frame(maxWidth: .infinity, minHeight: 44)
            .background(model.dictation.isOpen(for: voice.id) ? InstantStyle.secondary : .clear, in: Capsule())
            .contentShape(Rectangle())
            .gesture(holdGesture(enabled: usable, holds: canHold, onTap: { tapBar() }))
            .disabled(!usable)
            .accessibilityElement()
            .accessibilityAddTraits(.isButton)
            .accessibilityAction { if usable { tapBar() } }
            .accessibilityLabel(recording ? "Done talking" : toAgent ? "Hold to talk to \(agentName)" : "Hold to talk")
            .accessibilityHint(recording ? "Puts your words in the message field." : "Release to send. Slide up to cancel. Tap to talk hands-free.")
            .accessibilityIdentifier("\(identifier).voice")
    }

    private func tapBar() {
        focused = false
        panelOpen = false
        voice.tap(model.dictation, echoActive: listening.isListening, assistantName: model.assistantName,
                  live: model.useLiveBackend, target: dictationTarget, deliver: { try await deliver($0, $1) })
    }

    private func agentButton(_ selected: Binding<Bool>) -> some View {
        let voiceMode = showsHoldBar
        let isSelected = voiceMode && selected.wrappedValue
        return Button {
            Haptics.action()
            if voiceMode {
                selected.wrappedValue.toggle()
            } else {
                insertAgentMention()
                focused = true
            }
        } label: {
            AssistantAvatar(size: 28)
                .padding(3)
                .overlay {
                    if isSelected {
                        RoundedRectangle(cornerRadius: 11, style: .continuous)
                            .strokeBorder(InstantStyle.forest, lineWidth: 2)
                    }
                }
                .frame(width: 44, height: 44)
                .contentShape(Rectangle())
        }
        .buttonStyle(PressStyle())
        .accessibilityLabel(voiceMode
            ? (isSelected ? "Next voice message goes to \(agentName)" : "Send the next voice message to \(agentName)")
            : "Mention \(agentName)")
        .accessibilityHint(isSelected ? "Tap to send it to the group instead." : "")
        .accessibilityAddTraits(isSelected ? .isSelected : [])
        .accessibilityIdentifier("\(identifier).agent")
    }

    private func insertAgentMention() {
        text = quoted.with(body: MainChatMentions.appendingAgent(to: quoted.body, name: agentName))
        agentTarget?.wrappedValue = false
    }

    /// Shows the mode a tap switches to: voice from text, the keyboard from voice.
    private var modeToggle: some View {
        let toVoice = !showsHoldBar
        return Button {
            Haptics.action()
            if toVoice { inputMode = "voice"; focused = false } else {
                if toAgent { insertAgentMention() }
                inputMode = "text"; panelOpen = false; focused = true
            }
        } label: {
            ImpoIcon(toVoice ? "audio-lines" : "keyboard", size: 20)
                .frame(width: 44, height: 44)
                .background(InstantStyle.secondary, in: Circle())
                .foregroundStyle(InstantStyle.iconStrong).contentShape(Circle())
        }
        .buttonStyle(PressStyle())
        .accessibilityLabel(toVoice ? "Switch to voice" : "Switch to keyboard")
        .accessibilityHint(toVoice ? "Then hold the bar to talk." : "")
        .accessibilityIdentifier("\(identifier).mode")
    }

    private var sendButton: some View {
        Button { Haptics.action(); send() } label: {
            ImpoIcon("arrow.up", size: 20)
                .frame(width: 44, height: 44)
                .background(InstantStyle.forest, in: Circle())
                .foregroundStyle(InstantStyle.onForest)
        }.frame(width: 44, height: 44).disabled(sendDisabled || attachmentBlocked)
            .accessibilityLabel("Send message").accessibilityIdentifier("\(identifier).send")
        #if targetEnvironment(macCatalyst)
        .keyboardShortcut(.return, modifiers: .command)
        #endif
    }

    private func send() { panelOpen = false; onSend() }

    private func holdGesture(enabled: Bool, holds: Bool = true, onTap: (@MainActor () -> Void)? = nil) -> ComposerHoldGesture {
        ComposerHoldGesture(enabled: enabled, holds: holds, onTap: onTap,
            onBegan: {
                focused = false
                panelOpen = false
                voice.hold(model.dictation, sendsOnRelease: showsHoldBar, echoActive: listening.isListening, assistantName: model.assistantName,
                           live: model.useLiveBackend, target: dictationTarget, deliver: { try await deliver($0, $1) })
            },
            onMoved: { voice.move(cancel: $0, model.dictation) },
            onEnded: { voice.release(model.dictation) },
            onCancelled: { voice.interrupted(model.dictation) })
    }
}
