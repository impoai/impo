import SwiftUI
import ConversationUI
import InstantClient

enum ConversationRoute: Identifiable, Equatable {
    case new(prefill: String, feedSource: FeedTaskSource? = nil)
    case detail(String)
    var id: String {
        switch self { case .new(let text, let source): "new:\(source?.briefId ?? ""):\(source?.cardId ?? ""):\(text)"; case .detail(let id): "detail:\(id)" }
    }
}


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
    @State private var outgoing: PendingTaskCreation?
    @State private var deliveryRecovery: String?
    @State private var visible = false

    let feedSource: FeedTaskSource?
    init(prefill: String, feedSource: FeedTaskSource? = nil) { _text = State(initialValue: prefill); self.feedSource = feedSource }

    var body: some View {
        ZStack {
            InstantBackground()
            VStack(alignment: .leading, spacing: 0) {
                ConversationTopBar(title: "New conversation") { dismiss() }
                ScrollView {
                    if let outgoing {
                        LocalOutgoingMessage(text: outgoing.text, files: outgoing.attachments.map(\.deliveredFile), delivery: outgoing.delivery, retry: { submit(retry: true) })
                        if OutgoingDelivery.showsThinking(outgoing: outgoing.delivery?.phase, running: outgoing.receipt != nil) {
                            LiveReplyActivity(steps: []).padding(.horizontal, AppSpace.s4).frame(maxWidth: .infinity, alignment: .leading)
                                .accessibilityIdentifier("task.new.thinking")
                        }
                        if outgoing.receipt != nil { Button("Open conversation") { submit(retry: true) }.buttonStyle(TextButtonStyle()) }
                    }
                }
                VStack(alignment: .leading, spacing: AppSpace.s1) {
                    if let recovery = deliveryRecovery {
                        OutgoingStorageRecoveryNotice(message: recovery) {
                            deliveryRecovery = tasks.creationRecovery(using: model, source: feedSource)
                            outgoing = tasks.pendingCreation(using: model, source: feedSource)
                        }
                    }
                    if let error { Text(error).font(AppFont.bodySmall).foregroundStyle(InstantStyle.accent) }
                    ChatComposer(text: $text, focused: $focused, attachments: $attachments, placeholder: "What would you like to talk about?", identifier: "task.new",
                                 sendDisabled: sending || deliveryRecovery != nil || (outgoing?.receipt == nil && outgoing != nil), voice: voice, onSend: { submit() }) { spoken in
                        text = VoiceInput.joined(text, spoken)
                        submit()
                    }
                        .padding(.top, AppSpace.s3)
                }.padding(.horizontal, AppSpace.s4 + 2).padding(.bottom, AppSpace.s2)
            }
        }
        .onAppear { visible = true }
        .onDisappear { visible = false }
        .task {
            deliveryRecovery = tasks.creationRecovery(using: model, source: feedSource)
            if let pending = tasks.pendingCreation(using: model, source: feedSource) {
                outgoing = pending
            }
            if !text.isEmpty { focused = true }
        }
    }

    private func submit(retry: Bool = false) {
        guard !sending else { return }
        let command: PendingTaskCreation
        do {
            if retry, let saved = outgoing { command = saved }
            else {
                command = try tasks.captureCreation(text, using: model, attachments: attachments, feedSource: feedSource)
                outgoing = command; text = ""; attachments = []
            }
        } catch { self.error = error.localizedDescription; return }
        sending = true; error = nil
        let attempt = (outgoing?.delivery?.attempt ?? 0) + 1
        outgoing?.delivery?.apply(.attemptStarted, attempt: attempt)
        let scope = model.listeningScope
        Task {
            defer { sending = false }
            do {
                let id = try await tasks.create(command, using: model)
                outgoing = tasks.pendingCreation(using: model, source: feedSource)
                if visible, scope == model.listeningScope { tasks.route = .detail(id) }
            } catch {
                if scope == model.listeningScope { outgoing = tasks.pendingCreation(using: model, source: feedSource) }
            }
        }
    }
}


struct ConversationView: View {
    @Environment(\.primaryPageActive) private var pageActive
    @Environment(AppModel.self) private var model
    @Environment(ConversationsModel.self) private var tasks
    @Environment(GadgetsModel.self) private var gadgets
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var phase
    @State var thread: ConversationThreadModel
    var embedded = false
    /// The gadget this conversation belongs to, when the caller knows it.
    var gadgetName: String? = nil
    private var text: String {
        get { thread.draft }
        nonmutating set { thread.draft = newValue }
    }
    @State private var focused = false
    @State private var offeredDraft: String?
    @State private var voice = VoiceInput()
    @State private var dayContext = ChatDayContext()
    @State private var liveTranscript: GadgetLiveTranscriptSheet?
    @State private var visit = ChatUnreadVisit()
    @State private var visibleRows: [String] = []
    private var attachments: [UploadedAttachment] {
        get { thread.draftAttachments }
        nonmutating set { thread.draftAttachments = newValue }
    }

    var body: some View {
        let messages = ConversationRowRules.visible(thread.messages)
        let separators = dayContext.separators(for: messages)
        let unreadID = visit.firstUnread(in: messages, hasOlder: thread.hasOlderMessages, othersCount: true)
        ZStack {
            InstantBackground()
            VStack(spacing: 0) {
                if !embedded { ConversationTopBar(title: thread.title.isEmpty ? "Conversation" : thread.title, callTarget: ConversationCallTarget.page(taskId: thread.taskId, name: resolvedGadgetName ?? (thread.title.isEmpty ? "Conversation" : thread.title), family: model.isFamilyContext), onCallReturn: { thread.changed() }) {
                    dismiss()
                    Task { await tasks.refresh(using: model) }
                } }
                ImpoConversationScrollView(rows: rows(messages, separators: separators, unreadID: unreadID),
                    unreadMessages: ConversationUnreadMessages(messages), identifier: "task.scrollToBottom",
                    padding: EdgeInsets(top: 0, leading: ConversationStyle.pageInset, bottom: AppSpace.s6, trailing: ConversationStyle.pageInset),
                    onReachTop: {
                        // Same as Chat: nearing the first message loads the page before it.
                        thread.loadOlder()
                    },
                    reveal: unreadID == nil || visit.preservesViewport ? nil : ConversationListReveal(id: ChatUnreadVisit.separatorID, request: visit.number),
                    followRequest: visit.follows,
                    onVisibleRows: { rows in
                        visibleRows = rows
                        if rows.contains(ChatUnreadVisit.separatorID) { visit.revealed = true }
                    })
            }
            // Keep native composer measurement separate from the scrolling message viewport.
            .safeAreaInset(edge: .bottom, spacing: 0) {
                VStack(spacing: AppSpace.s2) {
                    if let state = thread.connection {
                        ConversationConnectionLine(state: state) { thread.stop(); thread.start() }
                    }
                    if let recovery = thread.deliveryRecovery { OutgoingStorageRecoveryNotice(message: recovery, reload: thread.reloadSavedMessages) }
                    ChatComposer(text: Binding(get: { text }, set: { text = $0 }), focused: $focused, attachments: Binding(get: { attachments }, set: { attachments = $0 }), placeholder: "Chat or Hold to Speak", identifier: "task.detail",
                                 sendDisabled: thread.isSending || thread.hasPendingInput || thread.deliveryRecovery != nil,
                                 attaches: attaches, voice: voice, voiceTarget: "task:\(thread.taskId)",
                                 onSend: { if thread.send(text, attachments: attachments) { text = ""; attachments = [] } }) { spoken in
                        if thread.send(spoken, attachments: attachments) { attachments = [] } else { text = VoiceInput.joined(text, spoken) }
                    }
                }.padding(.horizontal, AppSpace.s4 + 2).padding(.top, AppSpace.s2).padding(.bottom, AppSpace.s2)
            }
        }
        .refreshChatDays($dayContext)
        .sheet(item: $liveTranscript) { sheet in
            GadgetLiveTranscriptView(sheet: sheet)
                .presentationDetents([.medium, .large]).presentationDragIndicator(.visible).presentationBackground(InstantStyle.paper)
                .primaryPagePresentation()
        }
        .onAppear { if pageActive { thread.start(); takeDraft() } }
        .onChange(of: pageActive) { _, active in
            if active { thread.start(); takeDraft() }
            else { thread.stop(); focused = false; voice.leave(model.dictation) }
        }
        .onChange(of: tasks.pendingDraft?.text) { _, _ in takeDraft() }
        .alert("Use this suggestion from Moments?", isPresented: Binding(get: { offeredDraft != nil }, set: { if !$0 { offeredDraft = nil } })) {
            Button("Replace draft") { text = offeredDraft ?? text; offeredDraft = nil; focused = true }
            Button("Keep current draft", role: .cancel) { offeredDraft = nil }
        } message: { Text("You already have a message in progress. Nothing will be sent automatically.") }
        .onDisappear { thread.stop(); focused = false; voice.leave(model.dictation) }
        // A member cannot attach files here: a draft's files would only be refused.
        .onChange(of: attaches) { _, attaches in if !attaches, !attachments.isEmpty { attachments = [] } }
        // Messages from other devices, gadgets and Trigger runs arrive as `conversation:<taskId>` notices.
        .syncs([SyncResource.conversation(thread.taskId)]) { thread.changed() }
        .onChange(of: phase) { _, phase in if phase == .active && pageActive { thread.start() } else if phase == .background { thread.stop() } }
        // The list load right after this reply ends plays the completion haptic at once, and only once.
        .onChange(of: thread.status) { was, now in if was == "in_progress", now != "in_progress" { Task { await tasks.refresh(using: model) } } }
        .modifier(SessionReading(thread: thread, messages: messages, separated: unreadID != nil, visibleRows: visibleRows, visit: $visit))
    }

    /// A Today plan item's draft goes into the composer, editable and not sent; other text is replaced only when the user agrees.
    private func takeDraft() {
        guard pageActive, let draft = tasks.pendingDraft, draft.taskId == thread.taskId else { return }
        tasks.pendingDraft = nil
        let current = text.trimmingCharacters(in: .whitespacesAndNewlines)
        if current.isEmpty || current == draft.text { text = draft.text; focused = true } else { offeredDraft = draft.text }
    }

    /// The caller's gadget name, else the gadget whose conversation this task is.
    private var resolvedGadgetName: String? {
        gadgetName ?? gadgets.gadgets.first { $0.conversation?.taskId == thread.taskId }?.name
    }

    /// A member of the shared gadget may not attach files (contracts/gadget-sharing.md). The gadget
    /// list says so before this conversation's first read does.
    private var attaches: Bool {
        guard thread.access?.isMember != true else { return false }
        return gadgets.gadgets.first { $0.conversation?.taskId == thread.taskId }?.isShared != true
    }

    private func rows(_ messages: [ChatMessage], separators: [String: String], unreadID: String?) -> [ConversationListRow] {
        let gadgetName = resolvedGadgetName
        let activeID = ReplyParts.activeMessageID(in: thread.messages,
            running: thread.isRunning || thread.isSending || thread.hasPendingInput)
        var rows: [ConversationListRow] = []
        // A branch starts with where it came from, above its first message (contracts/branches.md).
        if let branch = thread.branch, !thread.hasOlderMessages {
            rows.append(ConversationListRow(id: "task.branch", revision: AnyHashable(branch)) {
                BranchHeader(branch: branch) {
                    model.selectedTab = 0
                    dismiss()
                    Task { await tasks.refresh(using: model) }
                }
            })
        }
        for message in messages {
            let separator = separators[message.id]
            if message.id == unreadID {
                rows.append(ConversationListRow(id: ChatUnreadVisit.separatorID) { NewMessagesSeparator() })
            }
            rows.append(ConversationListRow(id: message.id, revision: [message.text.utf8.count, message.files.count,
                separator == nil ? 0 : 1, message.gadget == nil ? 0 : 1, gadgetName?.hashValue ?? 0, message.othersAuthor == nil ? 0 : 1, message.delivery?.hashValueForRow ?? 0]) {
                TaskMessageRow(thread: thread, message: message, separator: separator, gadgetName: gadgetName,
                               linksActive: message.id == activeID,
                               onTranscript: { liveTranscript = $0 },
                               onQuote: { text = replyDraft(quote: $0, draft: text); focused = true }).equatable()
            })
        }
        if thread.showsThinking {
            rows.append(ConversationListRow(id: "task.thinking") {
                LiveReplyActivity(steps: thread.steps).accessibilityIdentifier("task.thinking")
            })
        }
        return rows
    }
}

private struct SessionReading: ViewModifier {
    @Environment(AppModel.self) private var model
    @Environment(\.primaryPageActive) private var pageActive
    @Environment(\.scenePhase) private var phase
    let thread: ConversationThreadModel
    let messages: [ChatMessage]
    let separated: Bool
    let visibleRows: [String]
    @Binding var visit: ChatUnreadVisit
    @State private var token = UUID()
    @State private var appeared = false

    func body(content: Content) -> some View {
        let sessionId = thread.conversationId
        let shown = appeared && pageActive
        let reading = shown && phase == .active && model.viewing.isFront(token)
        content
            .onAppear { appeared = true }
            .onDisappear { appeared = false; model.viewing.hide(token) }
            .onChange(of: shown ? sessionId : nil, initial: true) { _, session in model.viewing.show(token, sessionId: session) }
            .onChange(of: shown, initial: true) { _, shown in
                if shown { visit.begin(model.readState.position(of: sessionId), preservingViewport: visit.number > 0) }
            }
            .onChange(of: phase) { _, phase in
                if phase == .active && shown { visit.begin(nil, preservingViewport: visit.number > 0) }
            }
            .onChange(of: SessionPosition(sessionId: sessionId, reads: model.readState.reads)) { _, _ in
                if shown { visit.snapshot(model.readState.position(of: sessionId)) }
            }
            .onChange(of: shown && visit.needsOlder(in: messages, hasOlder: thread.hasOlderMessages, loading: thread.isLoadingOlder), initial: true) { _, needed in
                if needed { visit.olderLoads += 1; thread.loadOlder() }
            }
            .onChange(of: ChatUnreadVisit.sending(in: messages)) { _, sending in if sending != nil { visit.sent() } }
            .onChange(of: reading ? followTarget(sessionId) : nil, initial: true) { _, target in
                if let target, let sessionId { model.readState.follow(session: sessionId, sequence: target, messages: thread.messages) }
            }
            .onChange(of: reading ? readTarget(sessionId) : nil, initial: true) { _, target in
                if let target, let sessionId { model.readState.read(session: sessionId, sequence: target, messages: thread.messages) }
            }
    }

    private struct SessionPosition: Equatable {
        let sessionId: String?
        let reads: Int
    }

    private func followTarget(_ sessionId: String?) -> Int? {
        guard let sessionId, thread.tailRead, model.readState.follows(sessionId) == false else { return nil }
        return ReadStateRules.newestFinished(thread.messages.map { ($0.sequence, $0.status) })
    }

    private func readTarget(_ sessionId: String?) -> Int? {
        guard let sessionId, visit.lastRead != nil, !separated || visit.revealed else { return nil }
        let shown = Set(visibleRows)
        return ReadStateRules.chatReadTarget(visible: messages.filter { shown.contains($0.id) }.map { ($0.sequence, $0.status) },
                                             known: model.readState.knownCursor(sessionId) ?? -1)
    }
}

/// One Task conversation message. Equal values skip the body, so a stream delta renders only
/// the streaming row (docs/ios-rendering.md rule 6).
struct TaskMessageRow: View, Equatable {
    @Environment(AppModel.self) private var app
    let thread: ConversationThreadModel
    let message: ChatMessage
    let separator: String?
    let gadgetName: String?
    let linksActive: Bool
    let onTranscript: (GadgetLiveTranscriptSheet) -> Void
    let onQuote: (String) -> Void

    nonisolated static func == (a: Self, b: Self) -> Bool {
        a.thread === b.thread && a.message == b.message && a.separator == b.separator && a.gadgetName == b.gadgetName
            && a.linksActive == b.linksActive
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            if let separator { ChatDaySeparator(label: separator) }
            VStack(alignment: .leading, spacing: AppSpace.s3) {
                switch (message.role, message.gadget) {
                case ("user", .event(_, let label)?):
                    GadgetEventRow(label: label, date: message.createdAt, gadgetName: gadgetName)
                case ("user", .liveSession(let startedAt, let endedAt, let transcript)?):
                    GadgetLiveRow(title: GadgetConversationText.liveRow(minutes: GadgetConversationText.liveMinutes(startedAt: startedAt, endedAt: endedAt))) {
                        onTranscript(GadgetLiveTranscriptSheet(id: message.id, title: GadgetConversationText.liveTitle(gadgetName),
                            lines: transcript.map { GadgetConversationText.transcriptLine($0, gadgetName: gadgetName) }))
                    }
                case ("user", _):
                    // Someone else's message in a Family or a shared gadget's conversation sits on the left with their
                    // picture and name; files and the `Said to` caption follow under its bubble (contracts/family.md).
                    if let call = message.call {
                        GadgetLiveRow(title: CallText.row(minutes: GadgetConversationText.liveMinutes(startedAt: call.startedAt, endedAt: call.endedAt)), identifier: "task.message.call") {
                            onTranscript(GadgetLiveTranscriptSheet(id: message.id, title: CallText.title(gadgetName ?? app.assistantName),
                                lines: CallText.transcript(call, assistantName: gadgetName ?? app.assistantName)))
                        }
                    } else {
                        MessageActionSurface(text: { message.actionText }, reply: { onQuote(message.actionText) }) {
                            if let author = message.othersAuthor {
                                OthersMessage(author: author, text: message.text, identifier: "task.message", spacing: AppSpace.s3) {
                                    userExtras(trailing: false)
                                }
                            } else {
                                VStack(alignment: .leading, spacing: AppSpace.s3) {
                                    if !message.text.isEmpty { ConversationUserMessage(text: message.text, sending: message.delivery?.presentation == .indicator).accessibilityIdentifier("task.message.user") }
                                    userExtras(trailing: true)
                                }
                            }
                        }
                    }
                default:
                    if !message.text.isEmpty {
                        ConversationAssistantMessage(id: message.id, text: message.text, showsActions: message.showsReplyActions, usage: message.usage,
                                                     identifier: "task.message.assistant", spacing: AppSpace.s3,
                                                     onReplyLink: linksActive ? { _ = thread.send($0) } : nil,
                                                     widgetsEnabled: !thread.isSending && !thread.hasPendingInput, onWidgetAction: { _ = thread.send($0) }) {
                            onQuote(message.text)
                        } attachments: { replyExtras }
                    } else {
                        MessageActionSurface(text: { message.actionText }, reply: { onQuote(message.actionText) }) { replyExtras }
                    }
                }
            }
            .padding(.top, (message.role == "user" ? ConversationStyle.turnGap : ConversationStyle.replyGap) - ConversationStyle.rowGap)
        }
    }

    /// A user message's files, then `Said to {gadget}` for one said to the gadget: trailing under one's own bubble,
    /// leading under someone else's.
    @ViewBuilder private func userExtras(trailing: Bool) -> some View {
        if let delivery = message.delivery { OutgoingDeliveryLine(delivery: delivery) { thread.retryPending() } }
        if !message.files.isEmpty { DeliveredFilesView(files: message.files, trailing: trailing, sending: message.text.isEmpty && message.delivery?.presentation == .indicator) }
        if message.gadget == .voice {
            GadgetMessageCaption(icon: "mic", text: GadgetConversationText.saidTo(gadgetName), trailing: trailing)
                .padding(.top, -AppSpace.s2)
        }
    }

    /// Files, cards and status delivered with a reply, below its text, then the gadget's caption.
    @ViewBuilder private var replyExtras: some View {
        if !message.files.isEmpty { DeliveredFilesView(files: message.files) }
        if !message.actions.isEmpty { ClientActionsView(actions: message.actions) }
        if !message.browserViews.isEmpty {
            BrowserCards(cards: message.browserViews, onSignIn: linksActive ? { _ = thread.send($0) } : nil)
        }
        if !message.products.isEmpty { ProductResultsView(messageID: message.id, selections: message.products) }
        if let notice = message.replyNotice { ReplyStatusLine(text: notice) }
        if message.gadget == .spoken {
            GadgetMessageCaption(icon: "volume-2", text: GadgetConversationText.spokenAloud).padding(.top, -AppSpace.s2)
        }
    }
}


private struct ConversationTopBar: View {
    let title: String
    var callTarget: ConversationCallTarget? = nil
    var onCallReturn: () -> Void = {}
    var onBack: () -> Void
    var body: some View {
        ZStack {
            Text(title).font(AppFont.navigationTitle).foregroundStyle(InstantStyle.ink).lineLimit(1)
                .accessibilityAddTraits(.isHeader)
                .padding(.horizontal, 60)
            HStack {
                CircleButton(symbol: "arrow-left", label: "Back", action: onBack).accessibilityIdentifier("task.back")
                Spacer(minLength: 0)
                if let callTarget { ConversationCallButton(target: callTarget, onReturn: onCallReturn) }
            }
        }.padding(.horizontal, AppSpace.s4 + 2).frame(minHeight: AppLayout.headerHeight)
    }
}

/// "Branched from Main Chat" and what the branch is about, at the top of its history (contracts/branches.md).
struct BranchHeader: View {
    let branch: ConversationBranch
    let openMainChat: () -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: AppSpace.s2) {
            Button(action: openMainChat) {
                HStack(spacing: 6) {
                    ImpoIcon("git-branch", size: 14).accessibilityHidden(true)
                    Text("Branched from Main Chat").font(AppFont.meta)
                }
                .foregroundStyle(InstantStyle.muted)
                .frame(minHeight: 44).contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Branched from Main Chat")
            .accessibilityHint("Opens Main Chat")
            .accessibilityIdentifier("task.branch.source")
            switch branch.body {
            case .summarizing:
                HStack(spacing: AppSpace.s2) {
                    ProgressView().controlSize(.small).tint(InstantStyle.muted)
                    Text("Summarizing…").font(AppFont.body).foregroundStyle(InstantStyle.muted)
                }
                .accessibilityElement(children: .combine)
                .accessibilityIdentifier("task.branch.summarizing")
            case .text(let text):
                Text(text).font(AppFont.body).foregroundStyle(InstantStyle.muted)
                    .fixedSize(horizontal: false, vertical: true)
                    .textSelection(.enabled)
                    .accessibilityIdentifier("task.branch.summary")
            case .none:
                EmptyView()
            }
            Rectangle().fill(InstantStyle.border).frame(height: 1).padding(.top, AppSpace.s2).accessibilityHidden(true)
        }
        .padding(.top, AppSpace.s2)
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}

struct LocalOutgoingMessage: View {
    let text: String
    let files: [DeliveredFile]
    let delivery: OutgoingDelivery?
    let retry: () -> Void
    var body: some View {
        VStack(alignment: .trailing, spacing: AppSpace.s2) {
            if !text.isEmpty { ConversationUserMessage(text: text, sending: delivery?.presentation == .indicator) }
            if !files.isEmpty { DeliveredFilesView(files: files, trailing: true, sending: text.isEmpty && delivery?.presentation == .indicator) }
            if let delivery { OutgoingDeliveryLine(delivery: delivery, retry: retry) }
        }.padding(AppSpace.s4).frame(maxWidth: .infinity, alignment: .trailing)
    }
}
