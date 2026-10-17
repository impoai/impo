import SwiftUI
import InstantClient

enum ConversationRoute: Identifiable, Equatable {
    case new(prefill: String)
    case detail(String)
    var id: String {
        switch self { case .new(let text): "new:\(text)"; case .detail(let id): "detail:\(id)" }
    }
}

// MARK: - New conversation

struct NewConversationView: View {
    @Environment(AppModel.self) private var model
    @Environment(ConversationsModel.self) private var tasks
    @Environment(\.dismiss) private var dismiss
    @State private var text: String
    @State private var sending = false
    @State private var error: String?
    @State private var focused = false
    @State private var voice = VoiceInput()
    @State private var attachments: [UploadedAttachment] = []

    private let suggestions: [(String, String)] = [
        ("sparkles", "Explore an idea"),
        ("sparkles", "Plan my week"),
        ("party.popper", "Find something to learn"),
    ]

    init(prefill: String) { _text = State(initialValue: prefill) }

    var body: some View {
        ZStack {
            InstantBackground()
            VStack(alignment: .leading, spacing: 0) {
                ConversationTopBar(title: "New conversation", subtitle: nil) { dismiss() }
                Spacer()
                VStack(alignment: .leading, spacing: AppSpace.s1) {
                    ForEach(suggestions, id: \.1) { symbol, suggestion in
                        Button { text = suggestion; focused = true } label: {
                            ListRowLabel(icon: symbol, title: suggestion, detail: nil)
                        }.buttonStyle(RowPressStyle())
                    }
                    if let error { Text(error).font(AppFont.bodySmall).foregroundStyle(InstantStyle.accent) }
                    ChatComposer(text: $text, focused: $focused, attachments: $attachments, placeholder: "What would you like to talk about?", identifier: "task.new",
                                 sendDisabled: sending, voice: voice, onSend: submit) { clip in
                        // A conversation starts from text: transcribe, then create it like a typed request.
                        text = try await model.transcribe(clip)
                        submit()
                    }
                        .padding(.top, AppSpace.s3)
                }.padding(.horizontal, AppSpace.s4 + 2).padding(.bottom, AppSpace.s2)
            }
            VoiceOverlay(voice: voice)
        }
        .animation(.easeOut(duration: 0.18), value: voice.active)
    }

    private func submit() {
        guard !sending else { return }
        sending = true
        error = nil
        Task {
            defer { sending = false }
            do {
                let id = try await tasks.create(text, using: model, attachments: attachments)
                tasks.route = .detail(id)
            } catch {
                self.error = (error as? ConversationInputError)?.errorDescription ?? "Couldn't create this conversation. Check your connection and try again."
            }
        }
    }
}

// MARK: - Conversation

struct ConversationView: View {
    @Environment(AppModel.self) private var model
    @Environment(ConversationsModel.self) private var tasks
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var phase
    @State var thread: ConversationThreadModel
    var embedded = false
    private var text: String {
        get { thread.draft }
        nonmutating set { thread.draft = newValue }
    }
    @State private var focused = false
    @State private var voice = VoiceInput()
    @State private var viewport = ConversationViewport()
    @State private var dayContext = ChatDayContext()
    private var attachments: [UploadedAttachment] {
        get { thread.draftAttachments }
        nonmutating set { thread.draftAttachments = newValue }
    }

    var body: some View {
        let separators = dayContext.separators(for: thread.messages)
        let replyStarts = Set(thread.messages.indices.filter { index in
            thread.messages[index].role != "user" && (index == 0 || thread.messages[index - 1].role == "user")
        }.map { thread.messages[$0].id })
        ZStack {
            InstantBackground()
            VStack(spacing: 0) {
                if !embedded { ConversationTopBar(title: thread.title.isEmpty ? "Conversation" : thread.title, subtitle: thread) {
                    dismiss()
                    Task { await tasks.refresh(using: model) }
                } }
                ScrollViewReader { proxy in
                    ScrollView {
                        LazyVStack(alignment: .leading, spacing: ConversationStyle.rowGap) {
                            ForEach(thread.messages) { message in
                                VStack(alignment: .leading, spacing: 0) {
                                    if let label = separators[message.id] { ChatDaySeparator(label: label) }
                                    VStack(alignment: .leading, spacing: AppSpace.s3) {
                                        if message.role == "user" {
                                            if !message.text.isEmpty { userBubble(message.text) }
                                            if !message.files.isEmpty { DeliveredFilesView(files: message.files) }
                                        } else {
                                            if replyStarts.contains(message.id) { ConversationAssistantLabel().padding(.bottom, 1) }
                                            if !message.text.isEmpty { assistantText(message.text, id: message.id) }
                                            if !message.files.isEmpty { DeliveredFilesView(files: message.files) }
                                            if !message.actions.isEmpty { ClientActionsView(actions: message.actions) }
                                            if !message.browserViews.isEmpty { BrowserCards(cards: message.browserViews) }
                                            if !message.generatedUI.isEmpty { GeneratedUICards(cards: message.generatedUI, enabled: !thread.isSending && !thread.hasPendingInput) { _ = thread.send($0) } }
                                            if !message.products.isEmpty { ProductResultsView(messageID: message.id, selections: message.products) }
                                            if let notice = message.replyNotice { ReplyStatusLine(text: notice) }
                                        }
                                    }
                                    .padding(.top, (message.role == "user" ? ConversationStyle.turnGap : ConversationStyle.replyGap) - ConversationStyle.rowGap)
                                    .background { ConversationRowAnchor(id: message.id, viewport: viewport) }
                                }
                                .id(message.id)
                                .onAppear {
                                    // Same as Chat: reaching the first message loads the page before it.
                                    if message.id == thread.messages.first?.id { thread.loadOlder { viewport.captureBeforePrepending() } }
                                }
                            }
                            // Same as Chat: "…" holds the message's place until its text arrives.
                            if voice.transcribing { TranscribingBubble() }
                            if thread.isRunning {
                                LiveReplyActivity(steps: thread.steps)
                                    .accessibilityIdentifier("task.thinking")
                            }
                            Color.clear.frame(height: 1).id("bottom")
                        }.scrollTargetLayout()
                        .frame(maxWidth: ConversationStyle.readingWidth)
                        .padding(.horizontal, ConversationStyle.pageInset).padding(.bottom, AppSpace.s6)
                        .frame(maxWidth: .infinity)
                    }
                    .scrollIndicators(.hidden).scrollDismissesKeyboard(.interactively)
                    .onChange(of: thread.messages.first?.id) { _, _ in viewport.restoreAfterPrepending() }
                    .followsBottom(proxy, content: [AnyHashable(thread.messages.count), AnyHashable(thread.messages.last?.text.count ?? 0), AnyHashable(thread.messages.last?.files.count ?? 0), AnyHashable(thread.isRunning), AnyHashable(thread.messages.last?.status), AnyHashable(thread.steps.count), AnyHashable(voice.transcribing)],
                                   messageIDs: thread.messages.map(\.id), identifier: "task.scrollToBottom")
                }
            }
            // Keep native composer measurement separate from the scrolling message viewport.
            .safeAreaInset(edge: .bottom, spacing: 0) {
                VStack(spacing: AppSpace.s2) {
                    if let state = thread.connection {
                        ConversationConnectionLine(state: state) { thread.stop(); thread.start() }
                    }
                    ChatComposer(text: Binding(get: { text }, set: { text = $0 }), focused: $focused, attachments: Binding(get: { attachments }, set: { attachments = $0 }), placeholder: "Chat or Hold to Speak", identifier: "task.detail",
                                 sendDisabled: thread.isSending || thread.hasPendingInput, showsTranscribing: false, notice: composerNotice, voice: voice,
                                 onSend: { if thread.send(text, attachments: attachments) { text = ""; attachments = [] } }) { clip in
                        let spoken = try await model.transcribe(clip)
                        // A pending admission keeps the words in the composer until it is confirmed.
                        if !thread.send(spoken) { text = text.isEmpty ? spoken : text + " " + spoken }
                    }
                }.padding(.horizontal, AppSpace.s4 + 2).padding(.top, AppSpace.s2).padding(.bottom, AppSpace.s2)
            }
            VoiceOverlay(voice: voice)
        }
        .animation(.easeOut(duration: 0.18), value: voice.active)
        .refreshChatDays($dayContext)
        .onAppear { thread.start() }
        .onDisappear { thread.stop() }
        .onChange(of: phase) { _, phase in if phase == .active { thread.start() } else if phase == .background { thread.stop() } }
    }

    /// An unconfirmed message keeps its Retry here; it resends the same message id.
    private var composerNotice: ComposerNotice? {
        guard thread.hasPendingInput && !thread.isSending else { return nil }
        return ComposerNotice(text: "Couldn't confirm your message. Retry sends it once.",
                              action: .init(title: "Retry") { thread.stop(); thread.start() })
    }

    private func userBubble(_ text: String) -> some View {
        ConversationUserMessage(text: text)
            .accessibilityIdentifier("task.message.user")
    }

    private func assistantText(_ text: String, id: String) -> some View {
        ConversationAssistantMessage(id: id, text: text) { self.text = replyDraft(quote: text, draft: self.text); focused = true }
            .accessibilityIdentifier("task.message.assistant")
    }
}

// MARK: - Shared pieces

private struct ConversationTopBar: View {
    let title: String
    var subtitle: ConversationThreadModel?
    var onBack: () -> Void
    var body: some View {
        ZStack {
            VStack(spacing: 2) {
                Text(title).font(AppFont.navigationTitle).foregroundStyle(InstantStyle.ink).lineLimit(1)
                    .accessibilityAddTraits(.isHeader)
                if let thread = subtitle { ConversationStatusLabel(thread: thread) }
            }.padding(.horizontal, 60)
            HStack {
                CircleButton(symbol: "arrow-left", label: "Back", action: onBack).accessibilityIdentifier("task.back")
                Spacer(minLength: 0)
            }
        }.padding(.horizontal, AppSpace.s4 + 2).frame(minHeight: AppLayout.headerHeight)
    }
}

private struct ConversationStatusLabel: View {
    let thread: ConversationThreadModel
    var body: some View {
        HStack(spacing: AppSpace.s1) {
            // A reply's ending is shown under that reply, not here.
            if thread.isRunning { ProgressView().controlSize(.mini); Text("Replying…") } else { Text("Conversation") }
        }.font(AppFont.meta).foregroundStyle(InstantStyle.muted).accessibilityElement(children: .combine)
            .accessibilityIdentifier("task.status")
    }
}
