import SwiftUI
import InstantClient
import VoiceInputCore
import VoiceInputUI

struct ComposerHoldGesture: UIGestureRecognizerRepresentable {
    var enabled: Bool
    var immediate = false
    let voice: VoiceInput
    let onBegan: (UILongPressGestureRecognizer) -> Void

    func makeUIGestureRecognizer(context: Context) -> UILongPressGestureRecognizer {
        let recognizer = UILongPressGestureRecognizer()
        recognizer.cancelsTouchesInView = true
        configure(recognizer)
        return recognizer
    }

    func updateUIGestureRecognizer(_ recognizer: UILongPressGestureRecognizer, context: Context) { configure(recognizer) }

    private func configure(_ recognizer: UILongPressGestureRecognizer) {
        if recognizer.state == .possible {
            recognizer.minimumPressDuration = immediate ? 0 : VoiceGesture.tapMs / 1000
            recognizer.allowableMovement = immediate ? .greatestFiniteMagnitude : VoiceGesture.slop
            recognizer.isEnabled = enabled
        }
    }

    func handleUIGestureRecognizerAction(_ recognizer: UILongPressGestureRecognizer, context: Context) {
        if recognizer.state == .began { onBegan(recognizer) }
        else { voice.follow(recognizer) }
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

struct ComposerFloatingHint: View {
    let text: String

    var body: some View {
        Text(text).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
            .fixedSize(horizontal: false, vertical: true)
            .frame(maxWidth: .infinity, minHeight: 28, alignment: .leading)
            .padding(.vertical, 8).padding(.horizontal, 14)
            .paperSurface(cornerRadius: AppRadii.lg)
            .allowsHitTesting(false)
            .accessibilityIdentifier("chat.composer.hint")
    }
}

/// Connection trouble as one thin line above the composer. Reload only re-reads; it never resends.
struct ConversationConnectionLine: View {
    let state: ChatConnection
    let reload: () -> Void
    @State private var slow = false
    var body: some View {
        HStack(spacing: AppSpace.s2) {
            if state == .reconnecting {
                ProgressView().controlSize(.mini)
                Text(slow ? String(localized: "Still trying to reconnect. Check your connection.") : String(localized: "Reconnecting automatically…"))
            } else {
                Text("Can't reach Impo")
            }
            if state != .reconnecting || slow {
                Button(action: reload) { Text("Reload").frame(minHeight: 44).contentShape(Rectangle()) }
                    .font(AppFont.bodySmall.weight(.semibold)).foregroundStyle(InstantStyle.ink).fixedSize()
                    .accessibilityIdentifier("chat.connection.reload")
            }
        }
        .task(id: state) {
            slow = false
            guard state == .reconnecting else { return }
            do { try await Task.sleep(for: .seconds(4)); slow = true } catch {}
        }
        .font(AppFont.bodySmall).foregroundStyle(InstantStyle.ink)
        .frame(maxWidth: .infinity, alignment: .leading).padding(.horizontal, 14)
        .accessibilityElement(children: .contain).accessibilityIdentifier("chat.connection")
    }
}

struct ConversationConnectionPill: View {
    let state: ChatConnection
    let reload: () -> Void
    var body: some View {
        ConversationConnectionLine(state: state, reload: reload)
            .fixedSize(horizontal: false, vertical: true)
            .padding(.vertical, state == .reconnecting ? AppSpace.s2 : 0)
            .paperSurface(cornerRadius: AppRadii.lg)
            .frame(maxWidth: .infinity, alignment: .leading)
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

enum MainChatComposerMode: Equatable {
    case personal, group

    init(inGroup: Bool) {
        self = inGroup ? .group : .personal
    }

    func usesAgentStyle(summoned: Bool) -> Bool { summonMarkState(summoned: summoned).isOn }

    func summonMarkState(summoned: Bool) -> ComposerSummonMarkState {
        switch self {
        case .personal: .personal
        case .group: summoned ? .on : .off
        }
    }
}

enum ComposerSummonMarkState: Equatable {
    case off, on, personal

    var isOn: Bool { self != .off }

    var accessibilityValue: LocalizedStringResource? {
        switch self {
        case .off: LocalizedStringResource("summon.accessibility.off", defaultValue: "Off")
        case .on: LocalizedStringResource("summon.accessibility.on", defaultValue: "On")
        case .personal: nil
        }
    }
}

struct ChatComposer: View {
    enum SendAction {
        case queued(([ComposerUpload]) -> Bool)
        case direct((_ accepted: @escaping () -> Void) -> Void)

        var acceptsUploads: Bool {
            if case .queued = self { return true }
            return false
        }
    }

    @Environment(AppModel.self) private var model
    @Environment(ListeningModel.self) private var listening
    @Binding var text: String
    @Binding var focused: Bool
    var mainChatInput: ComposerTextView.Session?
    @Binding var attachments: [UploadedAttachment]
    var incoming: Binding<[IncomingAttachment]>?
    var keepsAttachmentsBySpace = false
    let placeholder: String
    var agentTarget: Binding<Bool>? = nil
    var mainChatMode: MainChatComposerMode? = nil
    var sendLabel: String?
    var acknowledgeAgentIntro: (() -> Void)? = nil
    /// Accessibility prefix: `<identifier>.input`, `.voice`, `.send`, `.mode`, `.camera`, `.attachments.add`, `.panel`, `.voice.notice`.
    var identifier = "chat"
    var sendDisabled = false
    /// A problem with what is being sent, with an optional action such as Retry.
    var notice: ComposerNotice?
    /// Whether the attachment panel is open, for a screen that moves other controls aside; else the composer keeps it.
    var panel: Binding<Bool>?
    var stickers: Binding<Bool>? = nil
    /// False where files may not be sent (a member in a shared gadget's conversation): no camera,
    /// photo or file controls. Text, voice, Call and Live stay.
    var attaches = true
    let voice: VoiceInput
    var voiceTarget: String?
    /// Main Chat only: the panel's Call tile.
    var onCall: (() -> Void)?
    /// Main Chat only: the panel's Live tile, Gadget Live on an online gadget.
    var onLive: (() -> Void)?
    var onMention: ((ComposerMentionEdit?, CGFloat?) -> Void)?
    var mentionCaret: ComposerMentionCaret?
    var onSkillQuery: ((String?) -> Void)?
    var onStopReply: (() -> Void)?
    var stoppingReply = false
    var onSticker: ((StickerCatalog.Sticker) -> Bool)? = nil
    let onSend: SendAction
    var onAskOnce: (([ComposerUpload]) -> Bool)? = nil
    let onSpoken: @MainActor (String, Bool) async throws -> Void
    var onVoice: (@MainActor () -> VoiceInput.SendClip?)? = nil
    @State private var localInput = ComposerTextView.Session()
    private var inputSession: ComposerTextView.Session { mainChatInput ?? localInput }
    @State private var attachmentBlocked = false
    @State private var ownPanel = false
    @State private var place = ComposerPlace()
    /// The person's last choice, on this device: "text" or "voice" (docs/composer.md).
    #if DEBUG
    @AppStorage("composer.inputMode") private var inputMode = ProcessInfo.processInfo.arguments.contains("--voice-mode") ? "voice" : "text"
    #else
    @AppStorage("composer.inputMode") private var inputMode = "text"
    #endif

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
            VoiceRecoveryBanner(target: dictationTarget, endpoint: model.dictation.endpoint, store: model.dictation.recoverableStore,
                                socket: model.dictation.socket, strings: model.dictation.strings) { spoken, _ in insert(spoken) }
                .accessibilityIdentifier("\(identifier).voice.recovery")
            AttachmentPicker(files: $attachments, blocked: $attachmentBlocked, disabled: sendDisabled, allowsPendingSend: onSend.acceptsUploads,
                             keepsBySpace: keepsAttachmentsBySpace, incoming: incoming) { actions in
                VStack(spacing: AppSpace.s3) {
                    row(actions)
                    if stickersOpen, let onSticker {
                        StickerPanel(account: model.accountScope, identifier: "\(identifier).stickers", onSend: onSticker)
                            .transition(.move(edge: .bottom).combined(with: .opacity))
                    }
                    if panelOpen && hasPanel {
                        AttachmentPanel(actions: actions, identifier: "\(identifier).panel", attaches: attaches,
                                        onCall: onCall.map { call in { panelOpen = false; call() } },
                                        onLive: onLive.map { live in { panelOpen = false; live() } },
                                        close: { panelOpen = false })
                            .transition(.move(edge: .bottom).combined(with: .opacity))
                    }
                }
            }
        }
        .animation(.easeOut(duration: 0.18), value: panelOpen)
        .animation(.easeOut(duration: 0.18), value: stickersOpen)
        .onChange(of: focused) { _, focused in if focused { panelOpen = false; stickersOpen = false } }
        .onChange(of: panelOpen) { _, open in if open { stickersOpen = false } }
        .onDisappear { voice.leave(model.dictation) }
    }

    private var dictationTarget: String { (voiceTarget ?? identifier) + "|" + (model.listeningScope ?? (model.useLiveBackend ? "signed-out" : "local")) }

    private func insert(_ spoken: String) {
        text = quoted.with(body: VoiceInput.joined(quoted.body, spoken))
        inputMode = "text"
    }

    private var panelOpen: Bool {
        get { panel?.wrappedValue ?? ownPanel }
        nonmutating set { if let panel { panel.wrappedValue = newValue } else { ownPanel = newValue } }
    }

    private var stickersOpen: Bool {
        get { stickers?.wrappedValue == true && onSticker != nil }
        nonmutating set { stickers?.wrappedValue = newValue }
    }

    /// The panel has something to offer: attaching, or Main Chat's Call or Live.
    private var hasPanel: Bool { attaches || onCall != nil || onLive != nil }

    private func isEmpty(_ actions: AttachmentActions) -> Bool {
        text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty && attachments.isEmpty && !(onSend.acceptsUploads && actions.hasUploads)
    }
    /// Voice mode shows the hold bar while there is no text; typed or transcribed text keeps its field and Send.
    /// Attachments stay above the bar and go with the clip.
    private var showsHoldBar: Bool { inputMode == "voice" && text.isEmpty && !(mainChatInput != nil && focused) }
    /// A file still uploading holds the clip back, so the words never leave without it.
    private var canHold: Bool { text.isEmpty && !attachmentBlocked && !sendDisabled }

    private func row(_ actions: AttachmentActions) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            if let quote = quoted.quote { quoteBar(quote) }
            if let acknowledgeAgentIntro, !focused, !model.dictation.isOpen(for: voice.id) {
                GroupAgentIntroCard(acknowledge: acknowledgeAgentIntro)
            }
            controls(actions)
        }
        .padding(8)
        .modifier(ComposerSurface(agent: showsAgentStyle, speaks: speaksToAgent, holding: voice.stage == .holding))
        .background(place.allowsHitTesting(false).accessibilityHidden(true))
    }

    private var speaksToAgent: Bool { showsHoldBar && showsAgentStyle }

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
            if let state = mainChatMode?.summonMarkState(summoned: isSummoning) {
                summonControl(state)
            } else if attaches {
                Button { focused = false; actions.openCamera() } label: {
                    ImpoIcon("camera", size: 20).frame(width: 44, height: 44).contentShape(Rectangle())
                }
                .buttonStyle(ToolbarButtonStyle()).disabled(actions.disabled)
                .accessibilityLabel("Take a photo").accessibilityIdentifier("\(identifier).camera")
            }
            HStack(spacing: 9) {
                HStack(spacing: 0) {
                    if showsHoldBar { holdBar(actions) } else { input(actions) }
                    if onSticker != nil, stickers != nil { stickerButton }
                }
                if isEmpty(actions), let onStopReply, !model.dictation.isOpen(for: voice.id) {
                    Button(action: onStopReply) {
                        ImpoIcon("square", size: 17).frame(width: 44, height: 44).contentShape(Rectangle())
                    }.modifier(ComposerToolStyling(onForest: speaksToAgent)).disabled(stoppingReply)
                        .accessibilityLabel("Stop reply").accessibilityIdentifier("\(identifier).stop")
                } else if isEmpty(actions) || (showsHoldBar && !onSend.acceptsUploads) {
                    modeToggle
                } else { sendButton(actions) }
            }
            .gesture(ComposerHoldGesture(enabled: !showsHoldBar && canHold, voice: voice) { startHold($0, inserts: true) })
            if hasPanel {
                Button {
                    let open = !panelOpen
                    if open { focused = false }
                    panelOpen = open
                } label: {
                    ImpoIcon(panelOpen ? "x" : "plus", size: 20).frame(width: 44, height: 44).contentShape(Rectangle())
                }
                .modifier(ComposerToolStyling(onForest: speaksToAgent))
                .accessibilityLabel(panelOpen ? String(localized: "Close attachments") : String(localized: "Attach"))
                .accessibilityIdentifier("\(identifier).attachments.add")
            }
        }
    }

    private func input(_ actions: AttachmentActions) -> some View {
        // Under a quote the field edits only the text below it; the draft keeps the quote in front.
        ComposerTextView(text: Binding(get: { quoted.body }, set: { text = quoted.with(body: $0) }), focused: $focused, session: inputSession,
                         placeholder: isSummoning ? String(localized: "Impo is summoned. Say something…") : placeholder,
                         placeholderColor: showsAgentStyle ? InstantStyle.forest : InstantStyle.tertiary,
                         identifier: "\(identifier).input", onSend: { submit(actions) },
                         onMention: onMention, mentionCaret: mentionCaret, onSkillQuery: onSkillQuery)
    }

    private var isSummoning: Bool { agentTarget?.wrappedValue == true }

    private var showsAgentStyle: Bool {
        mainChatMode?.usesAgentStyle(summoned: isSummoning) ?? isSummoning
    }

    private func holdBar(_ actions: AttachmentActions) -> some View {
        let caption = if actions.hasVideoProblem { String(localized: "Can't send this video") }
            else if actions.hasFailedUploads { String(localized: "Upload failed") }
            else if attachmentBlocked { actions.isReading ? String(localized: "Preparing…") : String(localized: "Uploading…") }
            else { showsAgentStyle ? HoldBarText.agent : String(localized: "Hold to talk") }
        return HoldBarLabel(caption: caption, agent: showsAgentStyle, enabled: !attachmentBlocked)
            .gesture(ComposerHoldGesture(enabled: canHold, immediate: true, voice: voice) { startHold($0) })
            .disabled(!canHold)
            .accessibilityElement()
            .accessibilityAddTraits(.isButton)
            .accessibilityAction { if canHold { startHold() } }
            .accessibilityLabel(caption)
            .accessibilityHint("Release to send. Slide up and left to cancel, or up and right to turn it into text.")
            .accessibilityIdentifier("\(identifier).voice")
    }

    private func startHold(_ press: UILongPressGestureRecognizer? = nil, inserts: Bool = false) {
        guard let window = VoiceHoldWindow(composer: place.view, press: press) else { return }
        focused = false
        panelOpen = false
        guard !model.useLiveBackend || model.listeningScope != nil else {
            voice.notice = String(localized: "Your account is reconnecting. Try again in a moment.")
            return
        }
        let toAgent = isSummoning, name = dictationTarget
        voice.hold(.init(dictation: model.dictation, isCurrent: { dictationTarget == name }, sendClip: toAgent || inserts ? nil : onVoice?(), sendText: {
            if inserts { insert($0); focused = true } else { try await onSpoken($0, toAgent) }
        }, place: { insert($0) }, inserts: inserts, window: window),
                   name: name, echoActive: listening.isListening, assistantName: model.assistantName, live: model.useLiveBackend)
    }

    private var stickerButton: some View {
        Button {
            Haptics.action()
            if stickersOpen {
                stickersOpen = false
                if !showsHoldBar { focused = true }
            } else {
                focused = false
                panelOpen = false
                stickersOpen = true
            }
        } label: {
            ImpoIcon(stickersOpen ? "keyboard" : "smile", size: 22).foregroundStyle(speaksToAgent ? InstantStyle.onForest : InstantStyle.icon)
                .frame(width: 40, height: 44).contentShape(Rectangle())
        }
        .buttonStyle(PressStyle())
        .accessibilityLabel(stickersOpen ? String(localized: "Show keyboard") : String(localized: "Stickers"))
        .accessibilityIdentifier("\(identifier).stickers.toggle")
    }

    @ViewBuilder private func summonControl(_ state: ComposerSummonMarkState) -> some View {
        let mark = ComposerSummonMark(state: state).frame(width: 44, height: 44)
        if let value = state.accessibilityValue {
            Button {
                Haptics.action()
                if let agentTarget { agentTarget.wrappedValue.toggle() }
            } label: {
                mark.accessibilityHidden(true).contentShape(Rectangle())
            }
            .buttonStyle(PressStyle())
            .accessibilityLabel("Summon Impo")
            .accessibilityValue(Text(value))
            .accessibilityAddTraits(.isToggle)
            .accessibilityIdentifier("\(identifier).agent")
        } else {
            mark.accessibilityElement(children: .ignore)
                .accessibilityLabel("Impo")
                .accessibilityAddTraits(.isImage)
                .accessibilityIdentifier("\(identifier).agent")
        }
    }

    /// Shows the mode a tap switches to: voice from text, the keyboard from voice.
    private var modeToggle: some View {
        let toVoice = !showsHoldBar
        return ComposerModeButton(toVoice: toVoice, onForest: speaksToAgent, identifier: identifier) {
            if toVoice { inputMode = "voice"; focused = false } else {
                inputMode = "text"; panelOpen = false; focused = true
            }
        }
    }

    private func canSubmit(_ actions: AttachmentActions) -> Bool {
        !sendDisabled && !isEmpty(actions) && (onSend.acceptsUploads ? !actions.isReading : !attachmentBlocked)
    }

    private func submit(_ actions: AttachmentActions, askOnce: Bool = false) {
        guard canSubmit(actions) else { return }
        Haptics.action()
        panelOpen = false
        let accepted = inputSession.onAcceptance()
        let action = askOnce ? onAskOnce.map(SendAction.queued) ?? onSend : onSend
        switch action {
        case .queued(let send):
            actions.handoff { uploads in
                guard send(uploads) else { return false }
                accepted()
                return true
            }
        case .direct(let send):
            send(accepted)
        }
    }

    private func sendButton(_ actions: AttachmentActions) -> some View {
        let button = Button { submit(actions) } label: {
            ImpoIcon("arrow-up", size: 20).foregroundStyle(InstantStyle.onForest)
                .frame(width: 44, height: 44)
                .background(InstantStyle.forest, in: Circle())
        }
        return Group {
            if onAskOnce != nil {
                button.buttonStyle(AskOnceSendStyle { submit(actions, askOnce: true) })
                    .accessibilityAction(named: Text("Summon Impo for this message")) { submit(actions, askOnce: true) }
            } else {
                button
            }
        }
        .frame(width: 44, height: 44).disabled(!canSubmit(actions))
        .accessibilityLabel(sendLabel ?? String(localized: "Send message"))
        .accessibilityIdentifier("\(identifier).send")
        #if targetEnvironment(macCatalyst)
        .keyboardShortcut(.return, modifiers: .command)
        #endif
    }
}

enum HoldBarText {
    static let agent = String(localized: "Hold to ask Impo")
}

struct ComposerPlace: UIViewRepresentable {
    let view = UIView()

    func makeUIView(context: Context) -> UIView { view }
    func updateUIView(_ uiView: UIView, context: Context) {}

    func sizeThatFits(_ proposal: ProposedViewSize, uiView: UIView, context: Context) -> CGSize? {
        proposal.replacingUnspecifiedDimensions()
    }
}

struct ComposerSurface: ViewModifier {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    let agent: Bool
    let speaks: Bool
    let holding: Bool

    func body(content: Content) -> some View {
        let shape = RoundedRectangle(cornerRadius: speaks ? 30 : 24, style: .continuous)
        content
            .foregroundStyle(speaks ? InstantStyle.onForest : InstantStyle.iconStrong)
            .background {
                if speaks {
                    shape.fill(InstantStyle.forest)
                        .overlay(shape.strokeBorder(InstantStyle.onForest.opacity(0.14), lineWidth: 1))
                        .shadow(color: InstantStyle.floatShadow, radius: 9, y: 4)
                } else {
                    Color.clear.instantGlass(cornerRadius: 24, tint: agent ? InstantStyle.accentMuted : nil)
                }
            }
            .overlay {
                if agent && !speaks {
                    shape.strokeBorder(InstantStyle.forest.opacity(0.55), lineWidth: 1.5).allowsHitTesting(false)
                }
            }
            .contentShape(shape)
            .scaleEffect(holding && !reduceMotion ? 0.98 : 1)
            .animation(.easeOut(duration: 0.18), value: speaks)
            .animation(.easeOut(duration: 0.12), value: holding)
    }
}

struct HoldBarLabel: View {
    let caption: String
    let agent: Bool
    var enabled = true

    var body: some View {
        Text(caption)
            .font(AppFont.scaled(17, weight: .semibold))
            .lineLimit(1).minimumScaleFactor(0.65)
            .foregroundStyle(agent ? InstantStyle.onForest : enabled ? InstantStyle.ink : InstantStyle.tertiary)
            .frame(maxWidth: .infinity, minHeight: 44)
            .contentShape(Rectangle().inset(by: -8))
    }
}

struct ComposerModeButton: View {
    let toVoice: Bool
    let onForest: Bool
    let identifier: String
    let action: () -> Void

    var body: some View {
        Button {
            Haptics.action()
            action()
        } label: {
            ImpoIcon(toVoice ? "audio-lines" : "keyboard", size: 20)
                .frame(width: 44, height: 44)
                .background(onForest ? InstantStyle.onForest.opacity(0.12) : InstantStyle.secondary, in: Circle())
                .foregroundStyle(onForest ? InstantStyle.onForest : InstantStyle.iconStrong).contentShape(Circle())
        }
        .buttonStyle(PressStyle())
        .accessibilityLabel(toVoice ? String(localized: "Switch to voice") : String(localized: "Switch to keyboard"))
        .accessibilityHint(toVoice ? String(localized: "Then hold the bar to talk.") : "")
        .accessibilityIdentifier("\(identifier).mode")
    }
}

private struct ComposerToolStyling: ViewModifier {
    let onForest: Bool

    func body(content: Content) -> some View {
        if onForest { content.buttonStyle(ForestToolStyle()) } else { content.buttonStyle(ToolbarButtonStyle()) }
    }
}

private struct ForestToolStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label.foregroundStyle(InstantStyle.onForest.opacity(configuration.isPressed ? 0.6 : 0.9))
    }
}

private struct AskOnceSendStyle: PrimitiveButtonStyle {
    @Environment(\.isEnabled) private var enabled
    let ask: () -> Void

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .contentShape(Circle())
            .opacity(enabled ? 1 : 0.5)
            .gesture(LongPressGesture().exclusively(before: TapGesture()).onEnded { result in
                guard enabled else { return }
                switch result {
                case .first: ask()
                case .second: configuration.trigger()
                }
            })
            .accessibilityAction { if enabled { configuration.trigger() } }
    }
}

private struct GroupAgentIntroCard: View {
    let acknowledge: () -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            VStack(alignment: .leading, spacing: AppSpace.s2) {
                Text("Summon this group's Impo")
                    .font(AppFont.rowTitle).foregroundStyle(InstantStyle.ink)
                    .accessibilityAddTraits(.isHeader)
                GroupRulesList(lines: FamilyText.askRules)
                Button("Got it", action: acknowledge)
                    .buttonStyle(TextButtonStyle(fills: false))
                    .frame(maxWidth: .infinity, alignment: .trailing)
                    .accessibilityIdentifier("chat.groupAgentIntro.acknowledge")
            }
            .padding(.horizontal, AppSpace.s3).padding(.top, AppSpace.s3)
            .background(InstantStyle.accentMuted, in: RoundedRectangle(cornerRadius: AppRadii.lg, style: .continuous))
            .accessibilityElement(children: .contain)
            .accessibilityIdentifier("chat.groupAgentIntro")
            Path { arrow in
                arrow.move(to: .zero)
                arrow.addLine(to: CGPoint(x: 16, y: 0))
                arrow.addLine(to: CGPoint(x: 8, y: 8))
                arrow.closeSubpath()
            }
            .fill(InstantStyle.accentMuted)
            .frame(width: 16, height: 8).padding(.leading, 14)
            .accessibilityHidden(true)
        }
    }
}

struct ComposerSummonMark: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    let state: ComposerSummonMarkState

    var body: some View {
        Circle().fill(state.isOn ? InstantStyle.summonMarkSurface : InstantStyle.secondary)
            .overlay { logo }
            .overlay {
                if state.isOn { Circle().strokeBorder(InstantStyle.forest, lineWidth: 2) }
            }
            .frame(width: 34, height: 34)
            .overlay(alignment: .bottomTrailing) {
                if state == .on {
                    ImpoIcon("check", size: 9)
                        .foregroundStyle(InstantStyle.onForest)
                        .frame(width: 15, height: 15)
                        .background(InstantStyle.forest, in: Circle())
                        .offset(x: 3, y: 3)
                }
            }
    }

    @ViewBuilder private var logo: some View {
        let monochrome = state.isOn ? nil : InstantStyle.tertiary
        let summoned = state == .on
        let mark = ImpoBrandMark(size: 20, monochrome: monochrome)
        if reduceMotion {
            mark
        } else {
            mark.keyframeAnimator(initialValue: CGFloat.zero, trigger: summoned) { _, lift in
                ImpoBrandMark(size: 20, lift: summoned ? lift : 0, monochrome: monochrome)
            } keyframes: { _ in
                MoveKeyframe(CGFloat.zero)
                CubicKeyframe(-2.5, duration: 0.09)
                CubicKeyframe(0, duration: 0.13)
            }
        }
    }
}

struct ConversationTapToClose: UIGestureRecognizerRepresentable {
    var enabled: Bool
    var close: () -> Void

    func makeCoordinator(converter: CoordinateSpaceConverter) -> Coordinator { Coordinator() }

    func makeUIGestureRecognizer(context: Context) -> UITapGestureRecognizer {
        let recognizer = UITapGestureRecognizer()
        recognizer.cancelsTouchesInView = false
        recognizer.delaysTouchesEnded = false
        recognizer.delegate = context.coordinator
        recognizer.isEnabled = enabled
        return recognizer
    }

    func updateUIGestureRecognizer(_ recognizer: UITapGestureRecognizer, context: Context) {
        if recognizer.isEnabled != enabled { recognizer.isEnabled = enabled }
    }

    func handleUIGestureRecognizerAction(_ recognizer: UITapGestureRecognizer, context: Context) {
        if recognizer.state == .ended { close() }
    }

    static func isTap(heldFor duration: TimeInterval) -> Bool { duration < 0.35 }

    final class Coordinator: NSObject, UIGestureRecognizerDelegate {
        private var touchedAt: TimeInterval?

        func gestureRecognizer(_ gestureRecognizer: UIGestureRecognizer, shouldReceive touch: UITouch) -> Bool {
            touchedAt = touch.timestamp
            return true
        }

        func gestureRecognizerShouldBegin(_ gestureRecognizer: UIGestureRecognizer) -> Bool {
            guard let touchedAt else { return true }
            return ConversationTapToClose.isTap(heldFor: ProcessInfo.processInfo.systemUptime - touchedAt)
        }

        func gestureRecognizer(_ gestureRecognizer: UIGestureRecognizer, shouldRecognizeSimultaneouslyWith other: UIGestureRecognizer) -> Bool { true }
    }
}
