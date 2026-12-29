import Foundation
import CryptoKit
import InstantClient
import Observation

/// One row in the Conversations list, from the server in live mode or local in offline Demo.
struct ConversationItem: Identifiable, Equatable, Codable {
    let id: String
    var title: String
    var status: String
    var createdAt: Date
    var runStartedAt: Date?
    var runCompletedAt: Date?
    var updatedAt: Date?
    /// Set when a Trigger run created this conversation.
    var scheduleId: String?
    /// Who started it in a Family; nil in Personal and for a Task the agent or a schedule started.
    var author: MessageAuthor? = nil
    var conversationId: String? = nil

    var isRunning: Bool { status == "queued" || status == "in_progress" }

    var lastModifiedAt: Date { updatedAt ?? runCompletedAt ?? runStartedAt ?? createdAt }
}

/// Relative publication and modification times use the same wording across the app.
enum RelativeTimeLabel {
    static func text(for date: Date, now: Date = Date()) -> String {
        let seconds = max(0, Int(now.timeIntervalSince(date)))
        if seconds < 60 { return String(localized: "Just now") }
        if seconds < 3600 { return String(localized: "\(String(describing: seconds / 60))m ago") }
        if seconds < 86_400 { return String(localized: "\(String(describing: seconds / 3600))h ago") }
        if seconds < 604_800 { return String(localized: "\(String(describing: seconds / 86_400))d ago") }
        return relativeFormatter.localizedString(for: date, relativeTo: now)
    }
    // Built once: rows older than a week ask for it on every sidebar redraw. Formatting is thread-safe and the formatter is never mutated.
    nonisolated(unsafe) private static let relativeFormatter: RelativeDateTimeFormatter = {
        let formatter = RelativeDateTimeFormatter()
        formatter.locale = Locale(identifier: "en_US")
        formatter.unitsStyle = .abbreviated
        formatter.dateTimeStyle = .numeric
        return formatter
    }()
}

/// Server timestamps come with or without fractional seconds.
private func parseDate(_ value: String?) -> Date? {
    guard let value else { return nil }
    return (try? Date(value, strategy: .iso8601.year().month().day().timeZone(separator: .omitted).time(includingFractionalSeconds: true)))
        ?? (try? Date(value, strategy: .iso8601))
}

private func currentClientContext() -> MessageClientContext {
    MessageClientContext.current()
}

@MainActor @Observable
final class ConversationsModel {
    var tasks: [ConversationItem] = []
    var schedules: [ScheduledTask] = []
    var scheduleError: String?
    private(set) var schedulesLoading = false
    private(set) var schedulesLoaded = false
    @ObservationIgnored private var scheduleRequest = UUID()
    private var knownGoals: [UserModel.Thread] = []
    private var leavingGoals: Set<String> = []
    private(set) var goalsLoaded = false
    private(set) var goalError: String?
    @ObservationIgnored private var goalOrder = ResponseOrder()
    var goals: [UserModel.Thread] { knownGoals.filter { !leavingGoals.contains($0.id) } }
    var loadError: String?
    private(set) var tasksLoaded = false
    private(set) var tasksLoading = false
    @ObservationIgnored private var taskRequest = UUID()
    /// The conversation page currently shown over the main app.
    var route: ConversationRoute? { didSet { if route == nil { lastThread = nil } } }
    /// A draft for the conversation about to open (a Today plan item's task); that page takes it once.
    var pendingDraft: PendingDraft?
    struct PendingDraft: Equatable { let taskId: String; let text: String }
    /// Offline Demo keeps its tasks on this device (cleared by Reset Demo with the other `instant.` keys).
    @ObservationIgnored private var demoThreads: [String: [ChatMessage]] = [:] { didSet { saveDemo() } }
    @ObservationIgnored private var demoTasks: [ConversationItem] = []
    private static let demoKey = "instant.demoTasks"
    /// The account (endpoint + identity) whose tasks are shown; nil in offline Demo.
    @ObservationIgnored private var scope: String?
    @ObservationIgnored private var revision = UUID()
    /// Another account's task titles and open conversation never stay on screen.
    func configure(scope: String?) {
        guard scope != self.scope else { return }
        shelfRefresh.cancelAll()
        self.scope = scope; revision = UUID()
        let keptTasks = ConversationStore.kept([ConversationItem].self, named: "tasks", scope: scope)
        let keptSchedules = ConversationStore.kept([ScheduledTask].self, named: "triggers", scope: scope)
        tasks = keptTasks ?? []; schedules = keptSchedules ?? []
        scheduleError = nil; schedulesLoading = false; schedulesLoaded = keptSchedules != nil; scheduleRequest = UUID(); loadError = nil; route = nil
        tasksLoaded = keptTasks != nil; tasksLoading = false; taskRequest = UUID()
        let keptGoals = ConversationStore.kept([UserModel.Thread].self, named: "goals", scope: scope)
        knownGoals = keptGoals ?? []; goalsLoaded = keptGoals != nil; goalError = nil; leavingGoals = []; goalOrder = ResponseOrder()
    }
    private struct DemoStore: Codable { var tasks: [ConversationItem]; var threads: [String: [ChatMessage]] }

    @ObservationIgnored private let creations = TaskCreationStore()
    private var knownCreations: [String: PendingTaskCreation] = [:]

    init() {
        if let data = UserDefaults.standard.data(forKey: Self.demoKey),
           let store = try? JSONDecoder().decode(DemoStore.self, from: data) {
            demoTasks = store.tasks
            demoThreads = store.threads
        }
    }

    private func saveDemo() {
        demoTasks = tasks.filter { demoThreads[$0.id] != nil }
        UserDefaults.standard.set(try? JSONEncoder().encode(DemoStore(tasks: demoTasks, threads: demoThreads)), forKey: Self.demoKey)
    }

    @ObservationIgnored private let shelfRefresh = SharedRefresh<Void>()

    func refresh(using app: AppModel) async {
        configure(scope: app.listeningScope)
        guard let scope, let login = app.listeningAuthorizationID else {
            await refreshShelf(using: app)
            return
        }
        try? await shelfRefresh.run(login + "|" + scope) { await self.refreshShelf(using: app) }
    }

    private func refreshShelf(using app: AppModel) async {
        let token = revision
        let request = UUID(); taskRequest = request
        tasksLoading = true
        // Observation reports every assignment, equal or not; an unchanged list must not redraw the sidebar mid-animation.
        if loadError != nil { loadError = nil }
        defer { if token == revision, request == taskRequest { tasksLoading = false } }
        guard let api = app.liveClient() else {
            // After Reset Demo the stored tasks are gone even though this model outlived it.
            if UserDefaults.standard.data(forKey: Self.demoKey) == nil { demoThreads = [:]; demoTasks = [] }
            tasks = demoTasks
            tasksLoaded = true
            return
        }
        do {
            let (summaries, version) = try await DataVersion.read { try await api.tasks() }
            guard token == revision, request == taskRequest, !Task.isCancelled else { return }
            let values = summaries.filter { $0.status != "idle" }.map { summary in
                ConversationItem(id: summary.taskId, title: summary.title, status: summary.status,
                         createdAt: parseDate(summary.createdAt) ?? Date(),
                         runStartedAt: parseDate(summary.lastRunStartedAt), runCompletedAt: parseDate(summary.lastRunCompletedAt),
                         updatedAt: parseDate(summary.updatedAt), scheduleId: summary.scheduleId, author: summary.author,
                         conversationId: summary.conversationId)
            }
            if !tasksLoaded || tasks != values {
                ConversationStore.keep(values, named: "tasks", scope: scope)
                if tasks != values { tasks = values }
            }
            if loadError != nil { loadError = nil }
            if !tasksLoaded { tasksLoaded = true }
            app.sync.applied(SyncResource.tasks, version: version)
        } catch {
            guard token == revision, request == taskRequest, !Task.isCancelled else { return }
            loadError = String(localized: "Couldn't load your tasks. Pull to try again.")
        }
    }

    func refreshSchedules(using app: AppModel) async {
        configure(scope: app.listeningScope)
        let owner = scope
        let request = UUID(); scheduleRequest = request
        defer { if request == scheduleRequest { schedulesLoading = false } }
        guard let api = app.liveClient() else { schedules = []; scheduleError = String(localized: "Sign in to use triggers."); return }
        schedulesLoading = true
        if scheduleError != nil { scheduleError = nil }
        do {
            let values = try await api.scheduledTasks()
            guard !Task.isCancelled, request == scheduleRequest, owner == app.listeningScope else { return }
            if !schedulesLoaded || schedules != values {
                ConversationStore.keep(values, named: "triggers", scope: scope)
                if schedules != values { schedules = values }
            }
            if !schedulesLoaded { schedulesLoaded = true }
        } catch {
            guard !Task.isCancelled, request == scheduleRequest, owner == app.listeningScope else { return }
            scheduleError = String(localized: "Couldn't load triggers. Pull to try again.")
        }
    }

    func refreshGoals(using app: AppModel) async {
        configure(scope: app.listeningScope)
        let owner = scope
        guard let api = app.liveClient() else { knownGoals = []; goalsLoaded = true; return }
        let ticket = goalOrder.start()
        do {
            let values = try await api.userModel().threads.filter { $0.goal != false }
            guard !Task.isCancelled, owner == scope, goalOrder.accept(ticket) else { return }
            show(goals: values)
        } catch {
            guard !Task.isCancelled, owner == scope, !(error is CancellationError) else { return }
            if !goalsLoaded { goalError = String(localized: "Couldn't load this. Check your connection and try again.") }
        }
    }

    func finishGoal(_ id: String, using app: AppModel) async {
        await leaveGoal(id, failure: String(localized: "Couldn't save this. Check your connection and try again."), using: app) { _ = try await $0.finishGoal(id) }
    }

    func removeGoal(_ id: String, using app: AppModel) async {
        await leaveGoal(id, failure: String(localized: "Couldn't remove this. Check your connection and try again."), using: app) {
            try await $0.forgetUserModel(.threads, id: id)
        }
    }

    private func leaveGoal(_ id: String, failure: String, using app: AppModel, request: (InstantClient) async throws -> Void) async {
        guard let api = app.liveClient() else { return }
        let owner = scope
        leavingGoals.insert(id); goalError = nil
        do {
            try await request(api)
            guard owner == scope else { return }
            goalOrder.fence()
            show(goals: knownGoals.filter { $0.id != id })
            leavingGoals.remove(id)
        } catch {
            guard owner == scope else { return }
            leavingGoals.remove(id); goalError = failure
        }
    }

    private func show(goals values: [UserModel.Thread]) {
        ConversationStore.keep(values, named: "goals", scope: scope)
        if knownGoals != values { knownGoals = values }
        goalsLoaded = true; goalError = nil
    }

    func pendingCreation(using app: AppModel, source: FeedTaskSource?) -> PendingTaskCreation? {
        guard !app.useLiveBackend || app.listeningScope != nil else { return nil }
        let scope = app.listeningScope ?? "demo"
        guard let stored = creations.read(scope: scope, source: source) else { return nil }
        let current = knownCreations[creations.deliveryScope(scope: scope, source: source)].flatMap { $0.id == stored.id ? $0 : nil } ?? stored
        return acknowledge(current, scope: scope, app: app) ? nil : current
    }

    private func acknowledge(_ command: PendingTaskCreation, scope: String, app: AppModel) -> Bool {
        guard let receipt = command.receipt, scope == app.listeningScope, thread(for: receipt.taskId, app: app).seedCreation(command) else { return false }
        let lane = creations.deliveryScope(scope: scope, source: command.source)
        if knownCreations[lane]?.id == command.id { knownCreations.removeValue(forKey: lane) }
        creations.remove(command, scope: scope)
        return creations.read(scope: scope, source: command.source)?.id != command.id
    }

    func creationRecovery(using app: AppModel, source: FeedTaskSource?) -> String? { creations.recovery(scope: app.listeningScope ?? "demo", source: source) }

    func deleteFailedCreation(_ id: String, using app: AppModel, source: FeedTaskSource?) {
        guard let scope = app.listeningScope, let saved = pendingCreation(using: app, source: source),
              saved.id == id, saved.delivery?.phase == .failed else { return }
        creations.remove(saved, scope: scope)
    }
    func captureCreation(_ raw: String, using app: AppModel, attachments: [UploadedAttachment], feedSource: FeedTaskSource?) throws -> PendingTaskCreation {
        guard app.groupWorkAccess.allowsWork else { throw app.groupWorkAccess }
        let text = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard (!text.isEmpty || !attachments.isEmpty), text.utf16.count <= Self.textLimit else { throw ConversationInputError.invalidLength }
        guard !app.useLiveBackend || app.listeningScope != nil else { throw CancellationError() }
        let scope = app.listeningScope ?? "demo"
        let lane = creations.deliveryScope(scope: scope, source: feedSource)
        if let known = knownCreations[lane], creations.read(scope: scope, source: feedSource)?.id == known.id { try creations.update(known, scope: scope) }
        let command = try creations.prepare(scope: scope, text: text, attachments: attachments, source: feedSource)
        knownCreations.removeValue(forKey: lane)
        if app.useLiveBackend { app.appReview.sent() }
        return command
    }
    func create(_ raw: String, using app: AppModel, attachments: [UploadedAttachment] = [], feedSource: FeedTaskSource? = nil) async throws -> String {
        guard app.groupWorkAccess.allowsWork else { throw app.groupWorkAccess }
        guard app.liveClient() != nil else {
            let id = UUID().uuidString
            tasks.insert(ConversationItem(id: id, title: raw, status: "in_progress", createdAt: Date(), runStartedAt: Date()), at: 0)
            demoThreads[id] = [ChatMessage(role: "user", text: raw, files: attachments.map(\.deliveredFile))]
            return id
        }
        return try await create(captureCreation(raw, using: app, attachments: attachments, feedSource: feedSource), using: app)
    }
    func create(_ captured: PendingTaskCreation, using app: AppModel) async throws -> String {
        if !app.useLiveBackend {
            guard captured.delivery?.scope == creations.deliveryScope(scope: "demo", source: captured.source) else { throw CancellationError() }
            let id = try await create(captured.text, using: app, attachments: captured.attachments, feedSource: captured.source)
            creations.clear(scope: "demo", source: captured.source)
            return id
        }
        guard let api = app.liveClient(), let scope = app.listeningScope else { throw CancellationError() }
        guard let saved = creations.read(scope: scope, source: captured.source), saved.id == captured.id else { throw CancellationError() }
        let token = revision
        let lane = creations.deliveryScope(scope: scope, source: captured.source)
        var command = knownCreations[lane].flatMap { $0.id == captured.id ? $0 : nil } ?? captured
        if let receipt = command.receipt { _ = acknowledge(command, scope: scope, app: app); return receipt.taskId }
        if let delivery = saved.delivery, delivery.phase == .failed, !delivery.canRetry { throw CancellationError() }
        guard app.groupWorkAccess.allowsWork else { throw app.groupWorkAccess }
        command.delivery = command.delivery ?? OutgoingDelivery(scope: creations.deliveryScope(scope: scope, source: command.source), clientId: command.id, text: command.text)
        let attempt = (command.delivery?.attempt ?? 0) + 1
        command.delivery?.apply(.attemptStarted, attempt: attempt)
        try creations.update(command, scope: scope)
        let receipt: TaskReceipt
        do {
            receipt = try await api.createTask(clientMessageId: command.id, text: command.text, clientContext: command.context,
                attachmentIds: command.attachments.map(\.id), feedSource: command.source)
        } catch {
            let failure = OutgoingAdmissionFailure(error)
            let attempt = command.delivery?.attempt
            command.delivery?.apply(.attemptFailed, attempt: attempt, code: failure.code, retryable: failure.retryable)
            try? creations.update(command, scope: scope)
            throw error
        }
        command.receipt = receipt
        command.delivery?.apply(.receiptAccepted, receiptKey: receipt.submissionId, serverMessageId: receipt.messageId)
        if creations.read(scope: scope, source: command.source)?.id == command.id {
            knownCreations[lane] = command
            try? creations.update(command, scope: scope)
            if creations.read(scope: scope, source: command.source)?.receipt == receipt { knownCreations.removeValue(forKey: lane) }
        }
        guard token == revision, scope == app.listeningScope, !Task.isCancelled else { throw CancellationError() }
        _ = acknowledge(command, scope: scope, app: app)
        tasks.removeAll { $0.id == receipt.taskId }
        let now = Date()
        tasks.insert(ConversationItem(id: receipt.taskId, title: command.text, status: "queued", createdAt: now, runStartedAt: now,
                                      conversationId: receipt.conversationId), at: 0)
        return receipt.taskId
    }

    static let textLimit = 32_768

    func queuedCreationScope(using app: AppModel, source: FeedTaskSource?) -> String? {
        app.listeningScope.map { creations.deliveryScope(scope: $0, source: source) + ".outbox" }
    }

    func queueCreation(_ raw: String, using app: AppModel, attachments: [UploadedAttachment], uploads: [ComposerUpload],
                       source: FeedTaskSource?) throws -> String {
        guard app.groupWorkAccess.allowsWork else { throw app.groupWorkAccess }
        let text = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard (!text.isEmpty || !attachments.isEmpty || !uploads.isEmpty), text.utf16.count <= Self.textLimit, !text.contains("\0") else {
            throw ConversationInputError.invalidLength
        }
        guard let scope = queuedCreationScope(using: app, source: source), let current = app.listeningScope else { throw CancellationError() }
        app.chatOutbox.restore(scope)
        adoptSavedCreation(using: app, source: source)
        guard creations.read(scope: current, source: source) == nil else { throw CancellationError() }
        let id = UUID().uuidString
        let entry = ChatSend(delivery: OutgoingDelivery(scope: scope, clientId: id, text: text), context: currentClientContext(),
                             files: attachments.map(ChatSend.File.ready) + uploads.map { .local($0.file) }, feedSource: source)
        try app.chatOutbox.enqueue(entry, uploads: uploads, scope: scope, uploadScope: current)
        sendQueuedCreation(using: app, source: source)
        app.appReview.sent()
        return id
    }

    func adoptSavedCreation(using app: AppModel, source: FeedTaskSource?) {
        guard app.useLiveBackend, let current = app.listeningScope, let scope = queuedCreationScope(using: app, source: source),
              let saved = pendingCreation(using: app, source: source), saved.receipt == nil, UUID(uuidString: saved.id) != nil else { return }
        var delivery = saved.delivery ?? OutgoingDelivery(scope: scope, clientId: saved.id, text: saved.text)
        delivery.scope = scope
        delivery.apply(.restored)
        let entry = ChatSend(delivery: delivery, context: saved.context, files: saved.attachments.map(ChatSend.File.ready), feedSource: saved.source)
        guard (try? app.chatOutbox.adopt(entry, voice: nil, scope: scope)) != nil else { return }
        knownCreations.removeValue(forKey: creations.deliveryScope(scope: current, source: source))
        creations.remove(saved, scope: current)
    }

    func sendQueuedCreation(using app: AppModel, source: FeedTaskSource?) {
        guard app.groupWorkAccess.allowsWork, let scope = queuedCreationScope(using: app, source: source), let home = app.listeningScope,
              let api = app.listeningClient(), let authorization = app.listeningAuthorizationID else { return }
        app.chatOutbox.drain(scope, client: api, check: { [weak app] in
            try Task.checkCancellation()
            guard app?.listeningAuthorizationID == authorization, app?.groupWorkAccess.allowsWork == true else { throw CancellationError() }
        }, keep: app.uploadCache(scope: home), submit: { entry, api, check in
            try check()
            let receipt = try await api.createTask(clientMessageId: entry.id, text: entry.delivery.text, clientContext: entry.context,
                attachmentIds: entry.readyFiles.map(\.id), feedSource: entry.feedSource)
            return ChatSend.Receipt(messageID: receipt.messageId, submissionID: receipt.submissionId, task: receipt)
        }, accepted: { [weak app, weak self] entry in
            guard let app, app.listeningAuthorizationID == authorization, let receipt = entry.receipt?.task else { return }
            ChatTraceLinks.record(scope: "\(home)|task|\(receipt.taskId)", messageID: receipt.messageId, submissionID: receipt.submissionId)
            if app.listeningScope == home, let self { Task { await self.refresh(using: app) } }
        })
    }

    func openQueuedCreation(_ entry: ChatSend, using app: AppModel, source: FeedTaskSource?) {
        guard let scope = queuedCreationScope(using: app, source: source), entry.delivery.scope == scope,
              let receipt = entry.receipt?.task else { return }
        let command = PendingTaskCreation(id: entry.id, text: entry.delivery.text, attachments: entry.readyFiles,
            context: entry.context, source: entry.feedSource, delivery: entry.delivery, receipt: receipt)
        if thread(for: receipt.taskId, app: app).seedCreation(command) { app.chatOutbox.removeAccepted(entry.id, scope: scope) }
        route = .detail(receipt.taskId)
    }

    /// A presenter's content closure runs on every render of the presenter; the page keeps the
    /// first model, so the same conversation is made once, not per render (docs/ios-rendering.md rule 8).
    @ObservationIgnored private var lastThread: (key: String, thread: ConversationThreadModel)?

    func thread(for taskId: String, app: AppModel) -> ConversationThreadModel {
        let key = [taskId, app.listeningScope ?? "demo", app.debugMode ? "usage" : ""].joined(separator: "|")
        if let lastThread, lastThread.key == key { return lastThread.thread }
        let listed = tasks.first { $0.id == taskId }
        let title = listed?.title ?? ""
        let thread = if let api = app.liveClient() { ConversationThreadModel(taskId: taskId, title: title, backend: .live(api), storeScope: app.listeningScope, asksForUsage: app.debugMode, conversationId: listed?.conversationId, app: app) }
            else { ConversationThreadModel(taskId: taskId, title: title, backend: .demo(self)) }
        lastThread = (key, thread)
        return thread
    }


    fileprivate func demoMessages(_ taskId: String) -> [ChatMessage] { demoThreads[taskId] ?? [] }

    fileprivate func demoReply(_ taskId: String, to text: String?) async -> [ChatMessage] {
        if let text { demoThreads[taskId, default: []].append(ChatMessage(role: "user", text: text)) }
        setStatus(taskId, "in_progress", started: Date())
        try? await Task.sleep(for: .milliseconds(900))
        // A reopened page can start a second follower; only an unanswered request gets a reply.
        if !Task.isCancelled, demoThreads[taskId]?.last?.role == "user" {
            demoThreads[taskId, default: []].append(ChatMessage(role: "assistant",
                text: String(localized: "This is an offline Demo. Sign in to continue this task with your agent.")))
            setStatus(taskId, "completed", completed: Date())
        }
        return demoThreads[taskId] ?? []
    }

    fileprivate func demoCreatedAt(_ taskId: String) -> Date? { tasks.first { $0.id == taskId }?.createdAt }

    fileprivate func setStatus(_ taskId: String, _ status: String, started: Date? = nil, completed: Date? = nil) {
        guard let index = tasks.firstIndex(where: { $0.id == taskId }) else { return }
        tasks[index].status = status
        tasks[index].updatedAt = Date()
        if let started { tasks[index].runStartedAt = started; tasks[index].runCompletedAt = nil }
        if let completed { tasks[index].runCompletedAt = completed }
        if demoThreads[taskId] != nil { saveDemo() }
    }
}

enum ConversationInputError: LocalizedError {
    case invalidLength, pendingCreation, unreadableSavedMessages
    var errorDescription: String? {
        switch self {
        case .invalidLength: String(localized: "Start the task in 32,768 characters or fewer.")
        case .unreadableSavedMessages: OutgoingStoredJSON.recoveryMessage
        case .pendingCreation: String(localized: "Your previous message hasn't been confirmed. Reopen this draft and send it again before editing it.")
        }
    }
}

/// An exact first-message command, persisted before POST so a lost receipt cannot duplicate it.
struct PendingTaskCreation: Codable {
    let id: String
    let text: String
    let attachments: [UploadedAttachment]
    let context: MessageClientContext
    let source: FeedTaskSource?
    var delivery: OutgoingDelivery?
    var receipt: TaskReceipt?
}
struct TaskCreationStore {
    let defaults: UserDefaults
    init(defaults: UserDefaults = .standard) { self.defaults = defaults }
    private func key(scope: String, source: FeedTaskSource?) -> String {
        let lane = scope + "/" + (source.map { $0.briefId + "/" + $0.cardId } ?? "new")
        return "instant.taskCreation." + SHA256.hash(data: Data(lane.utf8)).map { String(format: "%02x", $0) }.joined()
    }
    func deliveryScope(scope: String, source: FeedTaskSource?) -> String { key(scope: scope, source: source) }
    func read(scope: String, source: FeedTaskSource?) -> PendingTaskCreation? {
        guard let data = defaults.data(forKey: key(scope: scope, source: source)) else { return nil }
        guard var value = try? JSONDecoder().decode(PendingTaskCreation.self, from: data) else { return nil }
        value.delivery = value.delivery ?? OutgoingDelivery(scope: key(scope: scope, source: source), clientId: value.id, text: value.text)
        if let receipt = value.receipt { value.delivery?.apply(.receiptAccepted, receiptKey: receipt.submissionId, serverMessageId: receipt.messageId) }
        value.delivery?.apply(.restored)
        return value
    }
    func recovery(scope: String, source: FeedTaskSource?) -> String? {
        defaults.object(forKey: key(scope: scope, source: source)) != nil && read(scope: scope, source: source) == nil ? OutgoingStoredJSON.recoveryMessage : nil
    }
    func prepare(scope: String, text: String, attachments: [UploadedAttachment], source: FeedTaskSource?) throws -> PendingTaskCreation {
        guard recovery(scope: scope, source: source) == nil else { throw ConversationInputError.unreadableSavedMessages }
        if let saved = read(scope: scope, source: source), saved.receipt == nil { throw ConversationInputError.pendingCreation }
        var command = PendingTaskCreation(id: UUID().uuidString, text: text, attachments: attachments, context: .current(), source: source)
        command.delivery = OutgoingDelivery(scope: key(scope: scope, source: source), clientId: command.id, text: text)
        try save(command, scope: scope)
        return command
    }
    func update(_ command: PendingTaskCreation, scope: String) throws {
        guard read(scope: scope, source: command.source)?.id == command.id else { throw CancellationError() }
        try save(command, scope: scope)
    }
    func save(_ command: PendingTaskCreation, scope: String) throws {
        guard recovery(scope: scope, source: command.source) == nil else { throw ConversationInputError.unreadableSavedMessages }
        defaults.set(try JSONEncoder().encode(command), forKey: key(scope: scope, source: command.source))
    }
    func clear(scope: String, source: FeedTaskSource?) {
        guard recovery(scope: scope, source: source) == nil else { return }
        defaults.removeObject(forKey: key(scope: scope, source: source))
    }
    func remove(_ command: PendingTaskCreation, scope: String) {
        guard read(scope: scope, source: command.source)?.id == command.id else { return }
        clear(scope: scope, source: command.source)
    }
}

/// A conversation loads history, follows active replies and accepts follow-up messages.
@MainActor @Observable
final class ConversationThreadModel {
    enum Backend { case live(InstantClient), demo(ConversationsModel) }
    /// A Task conversation, or the Main Chat of the client's owner (the family chat reads the Family's
    /// Main Chat with a client pinned to the Family).
    enum Source: Equatable { case task, mainChat }

    let taskId: String
    let source: Source
    var title: String
    private(set) var conversationId: String?
    private(set) var tailRead = false
    var messages: [ChatMessage] = []
    /// Set when this conversation is a branch of a Main Chat reply (contracts/branches.md).
    var branch: ConversationBranch?
    /// The reader's role while this conversation's gadget has members (contracts/gadget-sharing.md).
    var access: ConversationAccess?
    var draft = "" {
        didSet {
            guard let storeScope, let draftKey, oldValue != draft else { return }
            if let app, app.listeningScope != storeScope { return }
            if draft.isEmpty { ConversationStore.dropKept(draftKey, scope: storeScope) }
            else { ConversationStore.keep(draft, named: draftKey, scope: storeScope) }
        }
    }
    var draftAttachments: [UploadedAttachment] = []
    var composerError: String?
    private(set) var stoppingReply = false
    var status = "queued"
    var startedAt: Date?
    var connection: ChatConnection?
    /// Intermediate steps of the run in progress; shown while it runs, then dropped.
    var steps: [StreamStep] = []
    var isRunning: Bool { status == "queued" || status == "in_progress" }
    private(set) var replySlots: [ChatReplySlot] = []
    private struct PendingInput: Codable, Equatable {
        let id: String
        let text: String
        let attachments: [UploadedAttachment]
        let context: MessageClientContext
        var delivery: OutgoingDelivery?
    }
    private var acceptedInputs: [PendingInput] = []
    private var pendingInput: PendingInput?
    @ObservationIgnored private var feed = ChatTimelineFeed()
    @ObservationIgnored private(set) var listEvent = "open"
    @ObservationIgnored private var operationID = UUID()
    private var pendingKey: String? {
        storeScope.map { "instant.taskInput." + SHA256.hash(data: Data($0.utf8)).map { String(format: "%02x", $0) }.joined() + "." + taskId }
    }
    private var pendingStorageUnreadable = false
    private var acceptedStorageUnreadable = false
    private var opaqueAcceptedInputs: [Any] = []
    var deliveryRecovery: String? { pendingStorageUnreadable || acceptedStorageUnreadable || !opaqueAcceptedInputs.isEmpty ? OutgoingStoredJSON.recoveryMessage : nil }
    private func restoreSavedMessages() {
        guard let key = pendingKey else { return }
        pendingStorageUnreadable = false; acceptedStorageUnreadable = false; opaqueAcceptedInputs = []
        if let raw = UserDefaults.standard.object(forKey: key) {
            if let data = raw as? Data, var value = try? JSONDecoder().decode(PendingInput.self, from: data) {
                value.delivery?.apply(.restored)
                if pendingInput?.delivery?.phase != .accepted { pendingInput = value }
            } else { pendingStorageUnreadable = true }
        }
        if let raw = UserDefaults.standard.object(forKey: key + ".accepted") {
            if let data = raw as? Data, let values = OutgoingStoredJSON.array(data) {
                var decoded: [PendingInput] = []
                for value in values {
                    if let input = OutgoingStoredJSON.decode(PendingInput.self, value) { decoded.append(input) }
                    else { opaqueAcceptedInputs.append(value) }
                }
                for input in acceptedInputs { decoded.removeAll { $0.id == input.id }; decoded.append(input) }
                acceptedInputs = decoded
            } else { acceptedStorageUnreadable = true }
        }
    }
    func reloadSavedMessages() {
        if let scope = outboxScope { app?.chatOutbox.restore(scope, retry: true) }
        restoreSavedMessages(); stop(); start()
    }
    @discardableResult private func saveAcceptedInputs() -> Bool {
        guard let key = pendingKey else { return true }
        if let raw = UserDefaults.standard.object(forKey: key + ".accepted") {
            guard let data = raw as? Data, let values = OutgoingStoredJSON.array(data) else { acceptedStorageUnreadable = true; return false }
            opaqueAcceptedInputs = values.filter { OutgoingStoredJSON.decode(PendingInput.self, $0) == nil }
        }
        guard !acceptedStorageUnreadable else { return false }
        let values = opaqueAcceptedInputs + acceptedInputs.compactMap { OutgoingStoredJSON.encode($0) }
        guard let data = try? JSONSerialization.data(withJSONObject: values) else { return false }
        UserDefaults.standard.set(data, forKey: key + ".accepted")
        return true
    }
    @discardableResult private func savePending(_ value: PendingInput?) -> Bool {
        guard let key = pendingKey else { pendingInput = value; return true }
        if let raw = UserDefaults.standard.object(forKey: key) {
            guard let existing = (raw as? Data).flatMap({ try? JSONDecoder().decode(PendingInput.self, from: $0) }) else { pendingStorageUnreadable = true; return false }
            guard existing.id == (value?.id ?? pendingInput?.id) else { return false }
        }
        guard !pendingStorageUnreadable else { return false }
        if let value {
            guard let data = try? JSONEncoder().encode(value) else { return false }
            UserDefaults.standard.set(data, forKey: key)
        } else { UserDefaults.standard.removeObject(forKey: key) }
        pendingInput = value
        return true
    }
    /// Whether messages older than the first visible one exist, on this iPhone or on the server.
    var hasOlderMessages = false
    @ObservationIgnored private let backend: Backend
    /// A `conversation:<taskId>` notice came while a read or a followed reply was running.
    @ObservationIgnored private var changedDuringFollow = false
    /// Debug mode: reads ask for each reply's usage.
    @ObservationIgnored private let asksForUsage: Bool
    @ObservationIgnored private var followTask: Task<Void, Never>?
    @ObservationIgnored private var olderTask: Task<Void, Never>?
    /// Server reads of older pages shown from this iPhone, for their authors (`refreshAuthors`).
    @ObservationIgnored private var authorReads: [Task<Void, Never>] = []
    /// This conversation's messages and runs, and who may change each message (contracts/message-store.md).
    @ObservationIgnored private var conversation = MessageStore()
    @ObservationIgnored private let storeScope: String?
    @ObservationIgnored private weak var app: AppModel?
    @ObservationIgnored private var pageOpen = false
    private var outboxScope: String? { storeScope.map { source == .task ? "\($0)|task|\(taskId)" : $0 } }
    private var draftKey: String? {
        guard source == .task else { return nil }
        let id = SHA256.hash(data: Data(taskId.utf8)).map { String(format: "%02x", $0) }.joined()
        return "task-draft-" + id
    }
    var visibleMessages: [ChatMessage] {
        var rows = ChatTimelineRows.rows(messages, slots: replySlots)
        if case .demo = backend, isRunning {
            var thinking = ChatMessage(id: "task.thinking", role: "assistant", text: "", status: "streaming", createdAt: nil)
            thinking.replyOpen = true
            rows.append(thinking)
        }
        guard let scope = outboxScope else { return rows }
        return ChatTraceLinks.project(ChatTimelineRows.overlay(rows, local: app?.chatOutbox.messages(scope) ?? []), scope: scope)
    }
    var outboxRecovery: String? { outboxScope.flatMap { app?.chatOutbox.recovery($0) } }
    var hasSendingInput: Bool {
        guard let scope = outboxScope else { return false }
        return app?.chatOutbox.entries(scope).contains { $0.delivery.phase == .preparing || $0.delivery.phase == .sending } ?? false
    }
    private(set) var isLoadingOlder = false
    private(set) var olderHistoryFailed = false
    /// Whether the server had more below the last page it sent; used when nothing is stored.
    @ObservationIgnored private var serverHasOlder = false

    init(taskId: String, title: String, backend: Backend, storeScope: String? = nil, asksForUsage: Bool = false, source: Source = .task,
         conversationId: String? = nil, initialDelivery: PendingTaskCreation? = nil, app: AppModel? = nil) {
        self.taskId = taskId
        self.source = source
        self.conversationId = conversationId
        self.asksForUsage = asksForUsage
        self.title = title
        self.backend = backend
        self.storeScope = storeScope
        self.app = app
        if let draftKey { draft = ConversationStore.kept(String.self, named: draftKey, scope: storeScope) ?? "" }
        restoreSavedMessages()
        if let initialDelivery { seedCreation(initialDelivery) }
    }

    /// This conversation's messages kept on the iPhone, like the main chat's; none without an account scope.
    private var store: ConversationStore? {
        storeScope.map { ConversationStore(scope: source == .task ? "\($0)|task|\(taskId)" : "\($0)|thread|\(taskId)") }
    }

    /// One page of this conversation, the same for a Task and a Main Chat.
    private struct Page {
        let title: String?
        let conversationId: String
        let messages: [ConversationMessage]
        let rawMessages: [Data]
        let activeSubmissions: [ActiveSubmission]
        let hasMore: Bool
        let nextAfterSequence: Int
        let branch: ConversationBranch?
        let access: ConversationAccess?

        init(_ page: TaskConversationPage) {
            title = page.title; conversationId = page.conversationId; messages = page.messages; rawMessages = page.rawMessages
            activeSubmissions = page.activeSubmissions; hasMore = page.hasMore; nextAfterSequence = page.nextAfterSequence
            branch = page.branch; access = page.access
        }
        init(_ page: ConversationPage) {
            title = nil; conversationId = page.conversationId; messages = page.messages; rawMessages = page.rawMessages
            activeSubmissions = page.activeSubmissions; hasMore = page.hasMore; nextAfterSequence = page.nextAfterSequence
            branch = nil; access = nil
        }
    }

    private func page(_ api: InstantClient, after: Int) async throws -> Page {
        switch source {
        case .task: Page(try await api.taskConversation(taskId, afterSequence: after, usage: asksForUsage))
        case .mainChat: Page(try await api.conversation(afterSequence: after, usage: asksForUsage))
        }
    }

    private func page(_ api: InstantClient, before: Int?) async throws -> Page {
        switch source {
        case .task: Page(try await api.taskConversation(taskId, beforeSequence: before, usage: asksForUsage))
        case .mainChat: Page(try await api.conversation(beforeSequence: before, usage: asksForUsage))
        }
    }

    private func keep(_ page: Page, in store: ConversationStore?) { store?.store(messages: page.messages, raw: page.rawMessages) }

    func start() {
        pageOpen = true
        if let scope = outboxScope { app?.chatOutbox.restore(scope) }
        adoptSavedInput()
        guard followTask == nil else { return }
        let token = UUID(); operationID = token; changedDuringFollow = false
        if let pending = pendingInput, pending.delivery?.phase == .accepted, let receipt = pending.delivery?.receiptKey {
            acceptedInputs.removeAll { $0.id == pending.id }; acceptedInputs.append(pending)
            if saveAcceptedInputs() { _ = savePending(nil) }
            show("restore")
            followTask = Task { await follow(conversation.followed(receipt)) }
            return
        }
        if var pending = pendingInput {
            pending.delivery = pending.delivery ?? OutgoingDelivery(scope: pendingKey ?? taskId, clientId: pending.id, text: pending.text)
            pending.delivery?.apply(.restored); savePending(pending)
        }
        show("restore")
        followTask = Task { await follow() }
    }

    private func adoptSavedInput() {
        guard let app, let scope = outboxScope, let home = storeScope, app.listeningScope == home,
              let pending = pendingInput, pending.delivery?.phase != .accepted, UUID(uuidString: pending.id) != nil else { return }
        var delivery = pending.delivery ?? OutgoingDelivery(scope: scope, clientId: pending.id, text: pending.text)
        delivery.scope = scope
        delivery.apply(.restored)
        let entry = ChatSend(delivery: delivery, context: pending.context, files: pending.attachments.map(ChatSend.File.ready))
        guard (try? app.chatOutbox.adopt(entry, voice: nil, scope: scope)) != nil else { return }
        _ = savePending(nil)
    }

    func canDeleteFailed(_ id: String) -> Bool {
        isQueued(id) || (pendingInput?.id == id && pendingInput?.delivery?.phase == .failed)
    }

    func deleteFailed(_ id: String) {
        if isQueued(id) { handleQueuedMessage(id, delete: true); return }
        guard app == nil || app?.listeningScope == storeScope, canDeleteFailed(id), savePending(nil) else { return }
        feed.discard(id)
        show("delete")
    }
    @discardableResult func seedCreation(_ command: PendingTaskCreation) -> Bool {
        guard let receipt = command.receipt, receipt.taskId == taskId else { return false }
        if let scope = outboxScope { ChatTraceLinks.record(scope: scope, messageID: receipt.messageId, submissionID: receipt.submissionId) }
        guard !acceptedInputs.contains(where: { $0.id == command.id }) else { return saveAcceptedInputs() }
        conversationId = receipt.conversationId
        let pending = PendingInput(id: command.id, text: command.text, attachments: command.attachments, context: command.context, delivery: command.delivery)
        acceptedInputs.append(pending)
        let saved = saveAcceptedInputs()
        _ = conversation.followed(receipt.submissionId)
        show("receipt")
        return saved
    }


    /// Stops following and waits until no request of this conversation is left running,
    /// so whoever owns the session can close it.
    func drain() async {
        let running = [followTask, olderTask].compactMap { $0 } + authorReads
        stop()
        olderTask?.cancel()
        authorReads.forEach { $0.cancel() }
        for task in running { await task.value }
        authorReads.removeAll()
    }

    /// The server says this conversation changed (contracts/sync.md, `conversation:<taskId>`): read the
    /// new tail now, or once more when the running read or followed reply ends.
    func changed() {
        guard case .live = backend else { return }
        if followTask != nil { changedDuringFollow = true } else { start() }
    }

    func stop() {
        pageOpen = false
        // Leaving the page only closes the subscription; the server keeps running the task.
        operationID = UUID()
        followTask?.cancel()
        followTask = nil
    }

    var canStopReply: Bool { if case .live = backend { return isRunning && !conversation.active.isEmpty }; return false }

    func stopReply() {
        guard !stoppingReply, case .live(let api) = backend, let app,
              let scope = app.listeningScope, scope == storeScope,
              let authorization = app.listeningAuthorizationID, !conversation.active.isEmpty else { return }
        let submissions = conversation.active
        stoppingReply = true
        composerError = nil
        Task {
            defer { stoppingReply = false }
            do {
                for id in submissions {
                    guard app.listeningScope == scope, app.listeningAuthorizationID == authorization else { return }
                    _ = try await api.cancelSubmission(id)
                }
            } catch is CancellationError {
                return
            } catch {
                if app.listeningScope == scope, app.listeningAuthorizationID == authorization {
                    composerError = String(localized: "Couldn't stop the reply. Try again.")
                }
            }
            if pageOpen, app.listeningScope == scope, app.listeningAuthorizationID == authorization { changed() }
        }
    }

    func send(_ raw: String, attachments: [UploadedAttachment] = [], uploads: [ComposerUpload] = []) -> Bool {
        guard app?.groupWorkAccess.allowsWork != false else { return false }
        let text = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard (!text.isEmpty || !attachments.isEmpty || !uploads.isEmpty),
              deliveryRecovery == nil, text.utf16.count <= 32_768, !text.contains("\0") else { return false }
        switch backend {
        case .live:
            guard let app, let scope = outboxScope, let home = storeScope, app.listeningScope == home else { return false }
            app.chatOutbox.restore(scope)
            adoptSavedInput()
            let entry = ChatSend(delivery: OutgoingDelivery(scope: scope, clientId: UUID().uuidString, text: text),
                                 context: currentClientContext(), files: attachments.map(ChatSend.File.ready) + uploads.map { .local($0.file) },
                                 afterSequence: conversation.messages.last?.sequence)
            do { try app.chatOutbox.enqueue(entry, uploads: uploads, scope: scope, uploadScope: home) }
            catch let full as ChatOutboxFull { composerError = full.errorDescription; return false }
            catch { composerError = String(localized: "Couldn't save your message on this device."); return false }
            composerError = nil
            show("send")
            sendFromOutbox()
            app.appReview.sent()
        case .demo(let tasks):
            guard uploads.isEmpty else { return false }
            stop()
            messages.append(ChatMessage(role: "user", text: text))
            status = "in_progress"
            followTask = Task {
                messages = await tasks.demoReply(taskId, to: text)
                status = "completed"
            }
        }
        return true
    }

    func isQueued(_ id: String) -> Bool {
        guard let scope = outboxScope else { return false }
        return app?.chatOutbox.entries(scope).contains { $0.id == id } ?? false
    }

    func handleQueuedMessage(_ id: String, delete: Bool = false) {
        guard let app, let scope = outboxScope, app.listeningScope == storeScope else { return }
        guard delete || app.groupWorkAccess.allowsWork else { return }
        let changed = delete ? app.chatOutbox.delete(id, scope: scope) : app.chatOutbox.retry(id, scope: scope, after: conversation.messages.last?.sequence)
        guard changed else { composerError = String(localized: "Couldn't save your message on this device."); return }
        composerError = nil
        if delete { feed.discard(id) }
        show(delete ? "delete" : "outbox")
        sendFromOutbox()
    }

    private func sendFromOutbox() {
        guard case .live = backend, let app, let scope = outboxScope, let authorization = app.listeningAuthorizationID,
              app.groupWorkAccess.allowsWork, let home = storeScope, app.listeningScope == home, let api = app.listeningClient() else { return }
        let source = source, taskId = taskId
        app.chatOutbox.drain(scope, client: api, check: { [weak app] in
            try Task.checkCancellation()
            guard app?.listeningAuthorizationID == authorization, app?.groupWorkAccess.allowsWork == true else { throw CancellationError() }
        }, keep: app.uploadCache(scope: home), submit: { entry, api, check in
            try check()
            let receipt = switch source {
            case .task: try await api.sendTaskMessage(taskId, clientMessageId: entry.id, text: entry.delivery.text,
                clientContext: entry.context, attachmentIds: entry.readyFiles.map(\.id), steer: true)
            case .mainChat: try await api.sendMessage(clientMessageId: entry.id, text: entry.delivery.text,
                clientContext: entry.context, attachmentIds: entry.readyFiles.map(\.id))
            }
            return ChatSend.Receipt(messageID: receipt.messageId, submissionID: receipt.submissionId)
        }, accepted: { [weak self, weak app] entry in
            guard let app, app.listeningAuthorizationID == authorization, let receipt = entry.receipt, let submission = receipt.submissionID else { return }
            ChatTraceLinks.record(scope: scope, messageID: receipt.messageID, submissionID: submission)
            guard let self, self.pageOpen, app.listeningScope == home else { return }
            self.stop()
            self.pageOpen = true
            let following = self.conversation.followed(submission)
            self.show("receipt")
            self.followTask = Task { await self.follow(following) }
        })
    }

    private func follow(_ initial: [StoreEffect] = []) async {
        switch backend {
        case .demo(let tasks):
            startedAt = tasks.demoCreatedAt(taskId)
            messages = tasks.demoMessages(taskId)
            if messages.last?.role == "user" {
                status = "in_progress"
                messages = await tasks.demoReply(taskId, to: nil)
            }
            if !Task.isCancelled { status = "completed" }
        case .live(let api):
            let operation = operationID
            defer {
                if operation == operationID {
                    feed.settle(conversation)
                    listEvent = "settle"
                    showTimeline()
                }
            }
            var effects = initial
            var failures = 0
            while !Task.isCancelled {
                do {
                    effects += try await loadTail(api)
                } catch {
                    if Task.isCancelled { return }
                    // The reply keeps running on the server: a brief outage reconnects.
                    failures += 1
                    if isTransientNetworkError(error), failures <= 3 {
                        ListeningDiagnostics.shared.record("task.stream_reconnect", ["attempt": String(failures)])
                        connection = .reconnecting
                        try? await Task.sleep(for: .seconds(1 << (failures - 1)))
                        continue
                    }
                    connection = .unreachable
                    status = "failed"; followTask = nil
                    return
                }
                failures = 0
                connection = Self.connection(conversation.connection)
                show("read")
                if !tailRead { tailRead = true }
                var follow: [String] = []
                for case .subscribe(let id) in effects where conversation.active.contains(id) && !follow.contains(id) { follow.append(id) }
                effects = []
                if follow.isEmpty {
                    // Every run this conversation follows stopped after repeated broken streams.
                    if conversation.working {
                        connection = .unreachable
                        if operation == operationID { followTask = nil }
                        return
                    }
                    // A change noticed during this read: read again. Otherwise the next notice starts a new read.
                    if changedDuringFollow { changedDuringFollow = false; continue }
                    if operation == operationID { followTask = nil }
                    return
                }
                var broken: String?
                for id in follow {
                    guard let ended = await consume(api, submissionId: id) else { return }
                    if ended.contains(.refresh(.streamBroken)) { broken = id }
                }
                if let broken {
                    try? await Task.sleep(for: .seconds(min(1.5 * pow(2, Double(conversation.brokenCount(broken))), 30)))
                }
                // Re-read history after the replies end: final text, status and any later run.
            }
        }
    }

    /// Follows one reply into the store. Nil when this operation was cancelled.
    private func consume(_ api: InstantClient, submissionId: String) async -> [StoreEffect]? {
        conversation.streamOpened(submissionId)
        var effects: [StoreEffect]
        do {
            for try await state in api.stream(submissionId: submissionId) {
                try Task.checkCancellation()
                conversation.streamUpdated(submissionId, now: Date().formatted(.iso8601), snapshot: StreamSnapshot(state))
                connection = Self.connection(conversation.connection)
                steps = state.done ? [] : state.steps
                show("stream")
                if state.done, pageOpen, let app {
                    if state.status == "failed" || !state.errors.isEmpty { app.appReview.showedError() }
                    else if state.status == "completed", !state.aborted { app.appReview.completed(.task(taskId)) }
                }
            }
            try Task.checkCancellation()
            effects = conversation.streamEnded(submissionId, outcome: .finished)
        } catch {
            let cancelled = Task.isCancelled || error is CancellationError || (error as? URLError)?.code == .cancelled
            effects = conversation.streamEnded(submissionId, outcome: cancelled ? .aborted : .broken)
            if cancelled { show("stream"); return nil }
            connection = Self.connection(conversation.connection)
        }
        steps = []
        show("stream")
        return effects
    }

    private static func connection(_ value: StoreConnection?) -> ChatConnection? {
        switch value {
        case .reconnecting: .reconnecting
        case .offline: .unreachable
        case nil: nil
        }
    }

    /// Shows the store's messages, then input not yet accepted. The run is in progress while the
    /// store has an active run; otherwise the status is how the last reply ended.
    private func show(_ event: String = "update") {
        listEvent = event
        let stored = feed.read(conversation)
        var local = (acceptedInputs + (pendingInput.map { [$0] } ?? [])).map { pending in
            var message = ChatMessage(id: pending.id, role: "user", text: pending.text, files: pending.attachments.map(\.deliveredFile), createdAt: ChatDayContext.parse(pending.context.currentDate))
            var delivery = pending.delivery ?? OutgoingDelivery(scope: pendingKey ?? taskId, clientId: pending.id, text: pending.text)
            if pending.delivery == nil { delivery.apply(.restored) }
            message.delivery = delivery
            message.startsAgentTurn = true
            if delivery.phase == .accepted, let id = delivery.receiptKey { message.trace = MessageTrace(turnId: nil, submissionId: id) }
            return message
        }
        if let scope = outboxScope {
            ChatTraceLinks.learn(stored, scope: scope)
            app?.chatOutbox.reconcile(stored, scope: scope)
            local += app?.chatOutbox.messages(scope) ?? []
        }
        feed.send(local, conversation)
        showTimeline()
        let previous = acceptedInputs.count
        acceptedInputs.removeAll { pending in stored.contains { message in
            pending.delivery?.matches(.init(scope: pending.delivery!.scope, id: message.id, role: message.role, clientId: message.clientMessageId)) == true
                && (pending.text.isEmpty || !message.text.isEmpty) && pending.attachments.allSatisfy { file in message.files.contains { $0.id == file.deliveredFile.id } }
        } }
        if previous != acceptedInputs.count { _ = saveAcceptedInputs() }
        if !hasOlderMessages, let first = conversation.messages.first { startedAt = parseDate(first.createdAt) }
        if conversation.working { status = "in_progress"; return }
        let last = conversation.messages.last { $0.role == "assistant" }?.status
        status = last == "failed" ? "failed" : last == "cancelled" ? "cancelled" : "completed"
    }

    private func showTimeline() {
        let shown = feed.rows()
        messages = shown.messages
        if replySlots != shown.slots { replySlots = shown.slots }
    }

    /// Shows what this iPhone stored at once, then reads the newest page, or the newest stored
    /// page again (authors can change) and what it has not seen, from below any reply still to
    /// recover. Older pages load on demand (`loadOlder`).
    private func loadTail(_ api: InstantClient) async throws -> [StoreEffect] {
        let store = store
        if let store, conversation.messages.isEmpty {
            let cached = store.latest()
            conversation.restored(cached.map(StoreMessage.init))
            if let first = cached.first { hasOlderMessages = !store.reachedStart || !store.before(first.sequence, limit: 1).isEmpty }
            show("stored")
        }
        var effects: [StoreEffect] = []
        var after = store?.readAfter(conversation)
        for _ in 0..<1000 {
            let read = UUID().uuidString
            conversation.readStarted(read)
            let page: Page
            do {
                if let after { page = try await self.page(api, after: after) }
                else { page = try await self.page(api, before: nil) }
                try Task.checkCancellation()
            } catch {
                conversation.readFailed(read)
                throw error
            }
            if let title = page.title { self.title = title }
            if conversationId != page.conversationId { conversationId = page.conversationId }
            if branch != page.branch { branch = page.branch }
            if access != page.access { access = page.access }
            keep(page, in: store)
            effects += conversation.pageRead(read, messages: page.messages.map(StoreMessage.init), activeSubmissions: page.activeSubmissions)
            guard let current = after else {
                // The newest page; its hasMore points backward.
                if !page.hasMore { store?.reachedStart = true }
                serverHasOlder = page.hasMore
                hasOlderMessages = page.hasMore
                return effects
            }
            if !page.hasMore { return effects }
            guard page.nextAfterSequence > current else { throw InstantClientError.invalidResponse }
            after = page.nextAfterSequence
        }
        throw InstantClientError.invalidResponse
    }

    /// Loads the page before the oldest visible message, from this iPhone when
    /// it has it and from the server otherwise.
    func loadOlder(retry: Bool = false) {
        guard case .live(let api) = backend, hasOlderMessages, !isLoadingOlder, retry || !olderHistoryFailed,
              let oldest = messages.compactMap(\.sequence).min() else { return }
        let store = store
        let read = UUID().uuidString
        conversation.readStarted(read)
        isLoadingOlder = true
        olderHistoryFailed = false
        olderTask = Task { [self] in
            defer { isLoadingOlder = false; olderTask = nil }
            var older = store?.before(oldest) ?? []
            let fromStore = !older.isEmpty
            if older.count < ConversationStore.pageSize, !(store?.reachedStart ?? false), store != nil || serverHasOlder {
                do {
                    let page = try await self.page(api, before: older.first?.sequence ?? oldest)
                    keep(page, in: store)
                    if !page.hasMore { store?.reachedStart = true }
                    serverHasOlder = page.hasMore
                    older = page.messages + older
                } catch {
                    if !Task.isCancelled { olderHistoryFailed = true }
                    if older.isEmpty { conversation.olderRead(read, messages: []); return }
                }
            }
            guard !Task.isCancelled else { conversation.olderRead(read, messages: []); return }
            conversation.olderRead(read, messages: older.map(StoreMessage.init))
            show("older")
            let first = messages.compactMap(\.sequence).min() ?? oldest
            if let store { hasOlderMessages = !store.reachedStart || !store.before(first, limit: 1).isEmpty }
            else { hasOlderMessages = serverHasOlder }
            if !hasOlderMessages, let earliest = older.first { startedAt = parseDate(earliest.createdAt) }
            if fromStore, let store { refreshAuthors(below: oldest, store: store, api: api) }
        }
    }

    /// An older page shown from this iPhone is read once from the server, so the authors on it are current
    /// (contracts/conversation-cache.md, Older messages). The store changes only `author`; a failed read
    /// keeps the page as stored and is not retried.
    private func refreshAuthors(below sequence: Int, store: ConversationStore, api: InstantClient) {
        let read = UUID().uuidString
        conversation.readStarted(read)
        authorReads.append(Task { [self] in
            let page = try? await self.page(api, before: sequence)
            // A page of another conversation is not applied (contracts/conversation-cache.md, Older messages).
            guard let page, !Task.isCancelled, page.conversationId == store.conversationId ?? page.conversationId else {
                conversation.olderRead(read, messages: []); return
            }
            keep(page, in: store)
            conversation.olderRead(read, messages: page.messages.map(StoreMessage.init))
            show("older")
        })
    }
}
