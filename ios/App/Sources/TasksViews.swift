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
    @Environment(ListeningModel.self) private var listening
    @Environment(\.groupsListAlongside) private var groupsListAlongside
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
    @State private var openingQueuedID: String?

    private var queueScope: String? { tasks.queuedCreationScope(using: model, source: feedSource) }
    private var queued: [ChatSend] { queueScope.map { model.chatOutbox.entries($0) } ?? [] }
    private var openingReceipt: ChatSend.Receipt? { queued.first { $0.id == openingQueuedID }?.receipt }
    private var queueRecovery: String? { queueScope.flatMap { model.chatOutbox.recovery($0) } }

    let feedSource: FeedTaskSource?
    init(prefill: String, feedSource: FeedTaskSource? = nil) { _text = State(initialValue: prefill); self.feedSource = feedSource }

    var body: some View {
        ZStack {
            InstantBackground()
            VStack(alignment: .leading, spacing: 0) {
                ConversationTopBar(title: String(localized: "New task")) { dismiss() }
                ScrollView { outgoingContent }
                editor
            }
        }
        .onAppear { visible = true }
        .onDisappear { visible = false }
        .onChange(of: openingReceipt) { _, receipt in
            guard receipt != nil, visible, let entry = queued.first(where: { $0.id == openingQueuedID }) else { return }
            tasks.openQueuedCreation(entry, using: model, source: feedSource)
        }
        .task(id: queueScope) {
            if let scope = queueScope {
                model.chatOutbox.restore(scope)
                tasks.adoptSavedCreation(using: model, source: feedSource)
            }
            deliveryRecovery = tasks.creationRecovery(using: model, source: feedSource)
            if let pending = tasks.pendingCreation(using: model, source: feedSource) {
                outgoing = pending
            }
            if !text.isEmpty { focused = true }
        }
    }

    @ViewBuilder private var outgoingContent: some View {
        if let scope = queueScope, !queued.isEmpty {
            let rows = Dictionary(model.chatOutbox.messages(scope).map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
            ForEach(queued) { entry in
                if let row = rows[entry.id] {
                    LocalOutgoingMessage(text: row.text, files: row.files, delivery: row.delivery, localFiles: row.localFiles,
                        traceMessage: row, delete: { updateQueued(entry, delete: true) }, allowsRetry: model.groupWorkAccess.allowsWork,
                        retry: { updateQueued(entry, delete: false) })
                    if entry.receipt != nil {
                        Button("Open task") { tasks.openQueuedCreation(entry, using: model, source: feedSource) }
                            .buttonStyle(TextButtonStyle())
                    }
                }
            }
        }
        if let outgoing {
            LocalOutgoingMessage(text: outgoing.text, files: outgoing.attachments.map(\.deliveredFile), delivery: outgoing.delivery,
                                 delete: {
                                     tasks.deleteFailedCreation(outgoing.id, using: model, source: feedSource)
                                     self.outgoing = tasks.pendingCreation(using: model, source: feedSource)
                                 },
                                 allowsRetry: model.groupWorkAccess.allowsWork, retry: { submit(retry: true) })
            if outgoing.receipt != nil {
                LiveReplyActivity(steps: []).padding(.horizontal, AppSpace.s4).frame(maxWidth: .infinity, alignment: .leading)
                    .accessibilityIdentifier("task.new.thinking")
            }
            if outgoing.receipt != nil { Button("Open task") { submit(retry: true) }.buttonStyle(TextButtonStyle()) }
        }
    }

    private var editor: some View {
        VStack(alignment: .leading, spacing: AppSpace.s1) {
            if let recovery = deliveryRecovery ?? queueRecovery {
                OutgoingStorageRecoveryNotice(message: recovery) {
                    deliveryRecovery = tasks.creationRecovery(using: model, source: feedSource)
                    outgoing = tasks.pendingCreation(using: model, source: feedSource)
                    if let scope = queueScope { model.chatOutbox.restore(scope, retry: true) }
                }
            }
            if let error { Text(error).font(AppFont.bodySmall).foregroundStyle(InstantStyle.accent) }
            if model.groupWorkAccess.allowsWork { composerView.padding(.top, AppSpace.s3) }
            else { GroupWorkNotice(access: model.groupWorkAccess).padding(.top, AppSpace.s3) }
        }.padding(.horizontal, AppSpace.s4 + 2).padding(.bottom, AppSpace.s2)
            .overlay(alignment: .top) {
                if !groupsListAlongside, model.useLiveBackend, model.accountNotConnected || listening.networkPathAvailable == false {
                    ConversationConnectionPill(state: .unreachable) { model.retryConnection(model.retryChatHistory) }
                        .padding(.horizontal, AppSpace.s4 + 2)
                        .alignmentGuide(.top) { $0[.bottom] }
                }
            }
    }

    private var composerView: ChatComposer {
        let action: ChatComposer.SendAction = queueScope == nil ? .direct { submit(accepted: $0) } : .queued(sendQueued)
        return ChatComposer(text: $text, focused: $focused, attachments: $attachments, placeholder: String(localized: "Say something to Impo…"),
            mainChatMode: .personal, identifier: "task.new",
            sendDisabled: sending || deliveryRecovery != nil || queueRecovery != nil,
            voice: voice, onSend: action, onSpoken: { spoken, _ in
                text = VoiceInput.joined(text, spoken)
                if queueScope != nil { _ = sendQueued([]) }
                else { submit() }
            })
    }

    private func sendQueued(_ uploads: [ComposerUpload]) -> Bool {
        do {
            openingQueuedID = try tasks.queueCreation(text, using: model, attachments: attachments, uploads: uploads, source: feedSource)
            text = ""; attachments = []; error = nil
            return true
        } catch let problem as ConversationInputError {
            error = problem.localizedDescription
            return false
        } catch let full as ChatOutboxFull {
            error = full.localizedDescription
            return false
        } catch {
            self.error = String(localized: "Couldn't save your message on this device.")
            return false
        }
    }

    private func updateQueued(_ entry: ChatSend, delete: Bool) {
        guard delete || model.groupWorkAccess.allowsWork else { return }
        guard let scope = queueScope else { return }
        let changed = delete ? model.chatOutbox.delete(entry.id, scope: scope) : model.chatOutbox.retry(entry.id, scope: scope)
        guard changed else { error = String(localized: "Couldn't save your message on this device."); return }
        error = nil
        if !delete {
            openingQueuedID = entry.id
            tasks.sendQueuedCreation(using: model, source: feedSource)
        }
    }

    private func submit(retry: Bool = false, accepted: () -> Void = {}) {
        guard !sending, model.groupWorkAccess.allowsWork || (retry && outgoing?.receipt != nil) else { return }
        let command: PendingTaskCreation
        do {
            if retry, let saved = outgoing { command = saved }
            else {
                command = try tasks.captureCreation(text, using: model, attachments: attachments, feedSource: feedSource)
                outgoing = command; text = ""; attachments = []
                accepted()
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
    @Environment(\.groupsListAlongside) private var groupsListAlongside
    @Environment(AppModel.self) private var model
    @Environment(ListeningModel.self) private var listening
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
    private var attachments: [UploadedAttachment] {
        get { thread.draftAttachments }
        nonmutating set { thread.draftAttachments = newValue }
    }

    var body: some View {
        let messages = ConversationRowRules.visible(thread.visibleMessages)
        let listed = messages.filter { !$0.isReplyPlaceholder }
        let timeLabels = dayContext.timeLabels(for: messages)
        ZStack {
            InstantBackground()
            VStack(spacing: 0) {
                if !embedded { ConversationTopBar(title: thread.title.isEmpty ? String(localized: "Task") : thread.title, callTarget: ConversationCallTarget.page(taskId: thread.taskId, name: resolvedGadgetName ?? (thread.title.isEmpty ? String(localized: "Task") : thread.title), family: model.isFamilyContext), onCallReturn: { thread.changed() }) {
                    dismiss()
                    Task { await tasks.refresh(using: model) }
                } }
                ImpoConversationScrollView(rows: rows(messages, timeLabels: timeLabels),
                    unreadMessages: ConversationUnreadMessages([]), identifier: "task.scrollToBottom",
                    padding: EdgeInsets(top: 0, leading: ConversationStyle.pageInset, bottom: AppSpace.s6, trailing: ConversationStyle.pageInset),
                    onReachTop: {
                        // Same as Chat: nearing the first message loads the page before it.
                        thread.loadOlder()
                    },
                    followRequest: visit.follows, jumpCause: model.debugMode ? thread.listEvent : nil)
                    .gesture(ConversationTapToClose(enabled: focused) { focused = false })
            }
            // Keep native composer measurement separate from the scrolling message viewport.
            .safeAreaInset(edge: .bottom, spacing: 0) {
                VStack(spacing: AppSpace.s2) {
                    if let recovery = thread.deliveryRecovery ?? thread.outboxRecovery { OutgoingStorageRecoveryNotice(message: recovery, reload: thread.reloadSavedMessages) }
                    if model.groupWorkAccess.allowsWork {
                        ChatComposer(text: Binding(get: { text }, set: { text = $0 }), focused: $focused, attachments: Binding(get: { attachments }, set: { attachments = $0 }),
                                     placeholder: String(localized: "Say something to Impo…"), mainChatMode: .personal, identifier: "task.detail",
                                     sendDisabled: thread.deliveryRecovery != nil || thread.outboxRecovery != nil,
                                     notice: thread.composerError.map { ComposerNotice(text: $0) },
                                     attaches: attaches, voice: voice, voiceTarget: "task:\(thread.taskId)",
                                     onStopReply: thread.canStopReply ? { thread.stopReply() } : nil, stoppingReply: thread.stoppingReply,
                                     onSend: .queued { uploads in
                                         guard thread.send(text, attachments: attachments, uploads: uploads) else { return false }
                                         text = ""; attachments = []; return true
                                     }) { spoken, _ in
                            if thread.send(spoken, attachments: attachments) { attachments = [] } else { text = VoiceInput.joined(text, spoken) }
                        }
                    } else {
                        GroupWorkNotice(access: model.groupWorkAccess)
                    }
                }.padding(.horizontal, AppSpace.s4 + 2).padding(.top, AppSpace.s2).padding(.bottom, AppSpace.s2)
                .overlay(alignment: .top) {
                    VStack(spacing: 0) {
                        if !groupsListAlongside, let state = taskConnection {
                            ConversationConnectionPill(state: state) { model.retryConnection { thread.stop(); thread.start() } }
                        }
                    }
                    .padding(.horizontal, AppSpace.s4 + 2)
                    .alignmentGuide(.top) { $0[.bottom] }
                }
            }
        }
        .appReview(model.appReview, on: model.listeningScope, moments: [.task(thread.taskId)],
                   busy: !pageActive || focused || liveTranscript != nil || offeredDraft != nil || thread.status == "in_progress",
                   errors: [thread.composerError, thread.deliveryRecovery, thread.outboxRecovery,
                            thread.connection == .unreachable ? "taskConnection" : nil, ReadAloudPlayer.shared.failedMessageID])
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
        .onChange(of: model.groupWorkAccess) { _, access in
            if !access.allowsWork { focused = false; voice.leave(model.dictation); offeredDraft = nil }
        }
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
        .modifier(SessionReading(thread: thread, messages: listed, visit: $visit))
    }

    private var taskConnection: ChatConnection? {
        if model.useLiveBackend && (model.accountNotConnected || listening.networkPathAvailable == false) { return .unreachable }
        return thread.connection
    }

    /// A Today plan item's draft goes into the composer, editable and not sent; other text is replaced only when the user agrees.
    private func takeDraft() {
        guard pageActive, model.groupWorkAccess.allowsWork, let draft = tasks.pendingDraft, draft.taskId == thread.taskId else { return }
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

    private func rows(_ messages: [ChatMessage], timeLabels: [String: String]) -> [ConversationListRow] {
        let gadgetName = resolvedGadgetName
        let activeID = ReplyParts.oneShotMessageID(in: thread.messages,
            running: thread.isRunning || thread.hasSendingInput)
        var rows: [ConversationListRow] = []
        if thread.olderHistoryFailed {
            rows.append(ConversationListRow(id: "task.older.retry") {
                Button(earlierHistoryTitle(failed: true)) { thread.loadOlder(retry: true) }
                    .buttonStyle(SecondaryButtonStyle()).frame(maxWidth: .infinity)
            })
        }
        if messages.isEmpty, thread.tailRead, !thread.isRunning, thread.branch == nil {
            rows.append(ConversationListRow(id: "task.empty") {
                Text("Send a message to continue.").font(AppFont.body).foregroundStyle(InstantStyle.muted)
                    .frame(maxWidth: .infinity, minHeight: 60)
                    .accessibilityIdentifier("task.empty")
            })
        }
        // A branch starts with where it came from, above its first message (contracts/branches.md).
        if let branch = thread.branch, !thread.hasOlderMessages {
            rows.append(ConversationListRow(id: "task.branch", revision: AnyHashable(branch)) {
                BranchHeader(branch: branch) {
                    model.openGroupPage()
                    dismiss()
                    Task { await tasks.refresh(using: model) }
                }
            })
        }
        for (message, rowID) in zip(messages, ChatRowIdentity.rowIDs(messages)) {
            let timeLabel = timeLabels[message.id]
            rows.append(ConversationListRow(id: rowID, revision: [message.text.utf8.count, message.files.count, message.showsReplyActions ? 1 : 0,
                timeLabel == nil ? 0 : 1, message.gadget == nil ? 0 : 1, gadgetName?.hashValue ?? 0, message.othersAuthor == nil ? 0 : 1, message.delivery?.hashValueForRow ?? 0,
                message.replyOpen ? 1 : 0, message.isReplyPlaceholder ? 1 : 0, message.replyNotice?.utf8.count ?? 0, message.traceRevision, message.localFileRevision]) {
                TaskMessageRow(thread: thread, message: message, timeLabel: timeLabel, gadgetName: gadgetName,
                               linksActive: message.id == activeID,
                               onTranscript: { liveTranscript = $0 },
                               onQuote: {
                                   guard model.groupWorkAccess.allowsWork else { return }
                                   text = replyDraft(quote: $0, draft: text); focused = true
                               }).equatable()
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
        guard let sessionId, visit.lastRead != nil else { return nil }
        return ReadStateRules.openTarget(messages: thread.messages.map { ($0.sequence, $0.status) },
                                         newestUnread: model.readState.newestUnread(of: sessionId), known: model.readState.knownCursor(sessionId))
    }
}

/// One Task conversation message. Equal values skip the body, so a stream delta renders only
/// the streaming row (docs/ios-rendering.md rule 6).
struct TaskMessageRow: View, Equatable {
    @Environment(AppModel.self) private var app
    @State private var sentReplyLink = false
    let thread: ConversationThreadModel
    let message: ChatMessage
    let timeLabel: String?
    let gadgetName: String?
    let linksActive: Bool
    let onTranscript: (GadgetLiveTranscriptSheet) -> Void
    let onQuote: (String) -> Void

    nonisolated static func == (a: Self, b: Self) -> Bool {
        a.thread === b.thread && a.message == b.message && a.timeLabel == b.timeLabel && a.gadgetName == b.gadgetName
            && a.linksActive == b.linksActive
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            if let timeLabel { ChatTimeLabel(label: timeLabel) }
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
                        PersonMessage(message: message, identifier: "task.message", spacing: AppSpace.s3,
                                      reply: app.groupWorkAccess.allowsWork ? { onQuote(message.actionText) } : nil) {
                            userExtras(trailing: message.othersAuthor == nil)
                        }
                        .environment(\.deliveryFailure, deliveryFailure)
                    }
                default:
                    if message.isReplyPlaceholder {
                        ReplyFooterLine(footer: .activity)
                    } else if !message.text.isEmpty {
                        ConversationAssistantMessage(id: message.id, text: message.text, showsActions: message.showsReplyActions,
                                                     footer: message.replyFooter, usage: message.usage, trace: message.trace,
                                                     identifier: "task.message.assistant", spacing: AppSpace.s3,
                                                     onReplyLink: linksActive && !sentReplyLink && app.groupWorkAccess.allowsWork ? { label in
                                                         sentReplyLink = true
                                                         _ = thread.send(label)
                                                     } : nil,
                                                     widgetsEnabled: true, onWidgetAction: { _ = thread.send($0) }) {
                            onQuote(message.text)
                        } attachments: { replyExtras }
                    } else {
                        MessageActionSurface(text: { message.actionText }, reply: app.groupWorkAccess.allowsWork ? { onQuote(message.actionText) } : nil) {
                            replyExtras
                            if app.debugMode, let trace = message.trace { ReplyTraceLine(trace: trace) }
                        }
                    }
                }
            }
            .padding(.top, (message.role == "user" ? ConversationStyle.turnGap : ConversationStyle.replyGap) - ConversationStyle.rowGap)
            if message.role == "assistant", message.text.isEmpty, !message.isReplyPlaceholder {
                ReplyFooterLine(footer: message.replyFooter).padding(.top, message.hasContent ? ConversationStyle.rowGap : 0)
            }
        }
        .environment(thread)
    }

    /// A user message's files, then `Said to {gadget}` for one said to the gadget: trailing under one's own bubble,
    /// leading under someone else's.
    private var deliveryFailure: DeliveryFailure? {
        guard let delivery = message.delivery else { return nil }
        return DeliveryFailure(delivery, allowsRetry: app.groupWorkAccess.allowsWork && thread.isQueued(delivery.clientId), retry: {
            thread.handleQueuedMessage(delivery.clientId)
        }, delete: thread.canDeleteFailed(delivery.clientId) ? { thread.deleteFailed(delivery.clientId) } : nil)
    }

    @ViewBuilder private func userExtras(trailing: Bool) -> some View {
        let mark = message.text.isEmpty ? message.delivery?.presentation ?? .none : .none
        if !message.files.isEmpty { DeliveredFilesView(files: message.files, trailing: trailing, mark: mark) }
        if !message.localFiles.isEmpty { ChatLocalFilesView(files: message.localFiles, failed: mark == .failed && message.files.isEmpty) }
        if trailing { OutgoingTraceLine(message: message) }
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
            BrowserCards(cards: message.browserViews, onSignIn: linksActive && app.groupWorkAccess.allowsWork ? { _ = thread.send($0) } : nil)
        }
        if !message.products.isEmpty { ProductResultsView(messageID: message.id, selections: message.products) }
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
        let speaking = ReadAloudPlayer.shared.phase == .playing
        ZStack {
            Text(title).font(AppFont.navigationTitle).foregroundStyle(InstantStyle.ink).lineLimit(1).truncationMode(.tail)
                .accessibilityAddTraits(.isHeader)
                .padding(.horizontal, speaking && callTarget != nil ? 108 : 60)
            HStack(spacing: AppSpace.s2) {
                CircleButton(symbol: "arrow-left", label: String(localized: "Back"), action: onBack).accessibilityIdentifier("task.back")
                Spacer(minLength: 0)
                ChatHeaderSpeechButton(identifier: "task.header.stopReading") { ImpoIcon("volume-2", size: 19) }
                if let callTarget { ConversationCallButton(target: callTarget, onReturn: onCallReturn) }
            }
        }.padding(.horizontal, AppSpace.s4 + 2).frame(minHeight: AppLayout.headerHeight)
    }
}

struct BranchHeader: View {
    let branch: ConversationBranch
    let openMainChat: () -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: AppSpace.s2) {
            Button(action: openMainChat) {
                HStack(spacing: 6) {
                    ImpoIcon("git-branch", size: 14).accessibilityHidden(true)
                    Text("Branched from Chat").font(AppFont.meta)
                }
                .foregroundStyle(InstantStyle.muted)
                .frame(minHeight: 44).contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Branched from Chat")
            .accessibilityHint("Opens Chat")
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
    var localFiles: [ChatLocalFile] = []
    var traceMessage: ChatMessage?
    var delete: (() -> Void)? = nil
    var allowsRetry = true
    let retry: () -> Void
    var body: some View {
        let mark = delivery?.presentation ?? .none
        VStack(alignment: .trailing, spacing: AppSpace.s2) {
            if !text.isEmpty { ConversationUserMessage(text: text, mark: mark) }
            if !files.isEmpty { DeliveredFilesView(files: files, trailing: true, mark: text.isEmpty ? mark : .none) }
            if !localFiles.isEmpty { ChatLocalFilesView(files: localFiles, failed: mark == .failed && text.isEmpty && files.isEmpty) }
            if let traceMessage { OutgoingTraceLine(message: traceMessage) }
        }.ownPicture(true).padding(AppSpace.s4).frame(maxWidth: .infinity, alignment: .trailing)
            .environment(\.deliveryFailure, DeliveryFailure(delivery, allowsRetry: allowsRetry, retry: retry, delete: delete))
    }
}
