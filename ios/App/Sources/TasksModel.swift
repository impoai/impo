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

    func lastModifiedLabel(now: Date = Date()) -> String {
        RelativeTimeLabel.text(for: lastModifiedAt, now: now)
    }
}

/// A conversation row's second line: "2h ago", or "Bob · 2h ago" for someone else's Task in a Family.
enum ConversationRowText {
    static func meta(_ item: ConversationItem, now: Date = Date()) -> String {
        let time = item.lastModifiedLabel(now: now)
        guard let name = FamilyText.byline(item.author) else { return time }
        return "\(name) · \(time)"
    }
}

/// Relative publication and modification times use the same wording across the app.
enum RelativeTimeLabel {
    static func text(for date: Date, now: Date = Date()) -> String {
        let seconds = max(0, Int(now.timeIntervalSince(date)))
        if seconds < 60 { return "Just now" }
        if seconds < 3600 { return "\(seconds / 60)m ago" }
        if seconds < 86_400 { return "\(seconds / 3600)h ago" }
        if seconds < 604_800 { return "\(seconds / 86_400)d ago" }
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
    var schedulesLoading = false
    @ObservationIgnored private var scheduleRequest = UUID()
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
        self.scope = scope; revision = UUID()
        tasks = []; schedules = []; scheduleError = nil; schedulesLoading = false; scheduleRequest = UUID(); loadError = nil; route = nil
        tasksLoaded = false; tasksLoading = false; taskRequest = UUID()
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

    func refresh(using app: AppModel) async {
        configure(scope: app.listeningScope)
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
            let summaries = try await api.tasks()
            guard token == revision, request == taskRequest, !Task.isCancelled else { return }
            let values = summaries.filter { $0.status != "idle" }.map { summary in
                ConversationItem(id: summary.taskId, title: summary.title, status: summary.status,
                         createdAt: parseDate(summary.createdAt) ?? Date(),
                         runStartedAt: parseDate(summary.lastRunStartedAt), runCompletedAt: parseDate(summary.lastRunCompletedAt),
                         updatedAt: parseDate(summary.updatedAt), scheduleId: summary.scheduleId, author: summary.author,
                         conversationId: summary.conversationId)
            }
            if tasks != values { tasks = values }
            if loadError != nil { loadError = nil }
            if !tasksLoaded { tasksLoaded = true }
        } catch {
            guard token == revision, request == taskRequest, !Task.isCancelled else { return }
            loadError = "Couldn't load your conversations. Pull to try again."
        }
    }

    func refreshSchedules(using app: AppModel) async {
        configure(scope: app.listeningScope)
        let request = UUID(); scheduleRequest = request
        guard let api = app.liveClient() else { schedules = []; scheduleError = "Sign in to use triggers."; return }
        schedulesLoading = true
        do {
            let values = try await api.scheduledTasks()
            guard request == scheduleRequest, scope == app.listeningScope else { return }
            schedules = values; scheduleError = nil; schedulesLoading = false
        } catch {
            guard request == scheduleRequest, scope == app.listeningScope else { return }
            scheduleError = "Couldn't load triggers. Pull to try again."; schedulesLoading = false
        }
    }

    func pendingCreation(using app: AppModel, source: FeedTaskSource?) -> PendingTaskCreation? {
        guard !app.useLiveBackend || app.listeningScope != nil else { return nil }
        let scope = app.listeningScope ?? "demo"
        guard let stored = creations.read(scope: scope, source: source) else { return nil }
        return knownCreations[creations.deliveryScope(scope: scope, source: source)].flatMap { $0.id == stored.id ? $0 : nil } ?? stored
    }

    func creationRecovery(using app: AppModel, source: FeedTaskSource?) -> String? { creations.recovery(scope: app.listeningScope ?? "demo", source: source) }
    func captureCreation(_ raw: String, using app: AppModel, attachments: [UploadedAttachment], feedSource: FeedTaskSource?) throws -> PendingTaskCreation {
        let text = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard (!text.isEmpty || !attachments.isEmpty), text.utf16.count <= 4000 else { throw ConversationInputError.invalidLength }
        guard !app.useLiveBackend || app.listeningScope != nil else { throw CancellationError() }
        let scope = app.listeningScope ?? "demo"
        let lane = creations.deliveryScope(scope: scope, source: feedSource)
        if let known = knownCreations[lane], creations.read(scope: scope, source: feedSource)?.id == known.id { try creations.update(known, scope: scope) }
        let command = try creations.prepare(scope: scope, text: text, attachments: attachments, source: feedSource)
        knownCreations.removeValue(forKey: lane)
        return command
    }
    func create(_ raw: String, using app: AppModel, attachments: [UploadedAttachment] = [], feedSource: FeedTaskSource? = nil) async throws -> String {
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
        guard creations.read(scope: scope, source: captured.source)?.id == captured.id else { throw CancellationError() }
        let token = revision
        let lane = creations.deliveryScope(scope: scope, source: captured.source)
        var command = knownCreations[lane].flatMap { $0.id == captured.id ? $0 : nil } ?? captured
        if let receipt = command.receipt { thread(for: receipt.taskId, app: app).seedCreation(command); return receipt.taskId }
        command.delivery = command.delivery ?? OutgoingDelivery(scope: creations.deliveryScope(scope: scope, source: command.source), clientId: command.id, text: command.text)
        let attempt = (command.delivery?.attempt ?? 0) + 1
        command.delivery?.apply(.attemptStarted, attempt: attempt)
        try creations.update(command, scope: scope)
        let receipt: TaskReceipt
        do {
            receipt = try await api.createTask(clientMessageId: command.id, text: command.text, clientContext: command.context,
                attachmentIds: command.attachments.map(\.id), feedSource: command.source)
        } catch {
            let attempt = command.delivery?.attempt
            command.delivery?.apply(.attemptFailed, attempt: attempt, code: (error as? InstantAPIError)?.code ?? "unconfirmed", retryable: true)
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
        thread(for: receipt.taskId, app: app).seedCreation(command)
        tasks.removeAll { $0.id == receipt.taskId }
        let now = Date()
        tasks.insert(ConversationItem(id: receipt.taskId, title: command.text, status: "queued", createdAt: now, runStartedAt: now,
                                      conversationId: receipt.conversationId), at: 0)
        return receipt.taskId
    }

    /// A presenter's content closure runs on every render of the presenter; the page keeps the
    /// first model, so the same conversation is made once, not per render (docs/ios-rendering.md rule 8).
    @ObservationIgnored private var lastThread: (key: String, thread: ConversationThreadModel)?

    func thread(for taskId: String, app: AppModel) -> ConversationThreadModel {
        let key = [taskId, app.listeningScope ?? "demo", app.debugMode ? "usage" : ""].joined(separator: "|")
        if let lastThread, lastThread.key == key { return lastThread.thread }
        let listed = tasks.first { $0.id == taskId }
        let title = listed?.title ?? ""
        let thread = if let api = app.liveClient() { ConversationThreadModel(taskId: taskId, title: title, backend: .live(api), storeScope: app.listeningScope, asksForUsage: app.debugMode, conversationId: listed?.conversationId) }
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
                text: "This is an offline Demo. Sign in to continue this conversation with your agent."))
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
        case .invalidLength: "Start the conversation in 4,000 characters or fewer."
        case .unreadableSavedMessages: OutgoingStoredJSON.recoveryMessage
        case .pendingCreation: "Your previous message hasn't been confirmed. Reopen this draft and send it again before editing it."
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
    var draft = ""
    var draftAttachments: [UploadedAttachment] = []
    var status = "queued"
    var startedAt: Date?
    var connection: ChatConnection?
    /// Intermediate steps of the run in progress; shown while it runs, then dropped.
    var steps: [StreamStep] = []
    var isRunning: Bool { status == "queued" || status == "in_progress" }
    var isSending = false
    var hasPendingInput: Bool { pendingInput != nil }
    var showsThinking: Bool { OutgoingDelivery.showsThinking(outgoing: pendingInput?.delivery?.phase, running: isRunning) }
    private struct PendingInput: Codable, Equatable {
        let id: String
        let text: String
        let attachments: [UploadedAttachment]
        let context: MessageClientContext
        var delivery: OutgoingDelivery?
    }
    private var acceptedInputs: [PendingInput] = []
    private var pendingInput: PendingInput?
    @ObservationIgnored private var shownMessages: [String: (source: StoreMessage, message: ChatMessage)] = [:]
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
    func reloadSavedMessages() { restoreSavedMessages(); stop(); start() }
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
    private(set) var isLoadingOlder = false
    /// Whether the server had more below the last page it sent; used when nothing is stored.
    @ObservationIgnored private var serverHasOlder = false

    init(taskId: String, title: String, backend: Backend, storeScope: String? = nil, asksForUsage: Bool = false, source: Source = .task,
         conversationId: String? = nil, initialDelivery: PendingTaskCreation? = nil) {
        self.taskId = taskId
        self.source = source
        self.conversationId = conversationId
        self.asksForUsage = asksForUsage
        self.title = title
        self.backend = backend
        self.storeScope = storeScope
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

    func start(transmitPending: Bool = false) {
        guard followTask == nil else { return }
        let token = UUID(); operationID = token; changedDuringFollow = false
        if let pending = pendingInput, pending.delivery?.phase == .accepted, let receipt = pending.delivery?.receiptKey {
            acceptedInputs.removeAll { $0.id == pending.id }; acceptedInputs.append(pending)
            if saveAcceptedInputs() { _ = savePending(nil) }
            isSending = false; show()
            followTask = Task { await follow(conversation.followed(receipt)) }
            return
        }
        if !transmitPending, var pending = pendingInput {
            pending.delivery = pending.delivery ?? OutgoingDelivery(scope: pendingKey ?? taskId, clientId: pending.id, text: pending.text)
            pending.delivery?.apply(.restored); savePending(pending)
        }
        show()
        if transmitPending, var pending = pendingInput {
            pending.delivery = pending.delivery ?? OutgoingDelivery(scope: pendingKey ?? taskId, clientId: pending.id, text: pending.text)
            let attempt = (pending.delivery?.attempt ?? 0) + 1
            pending.delivery?.apply(.attemptStarted, attempt: attempt)
            savePending(pending)
            isSending = true
            show()
            followTask = Task { await transmit(pending, token: token) }
        } else { followTask = Task { await follow() } }
    }
    func retryPending() { stop(); start(transmitPending: true) }
    func seedCreation(_ command: PendingTaskCreation) {
        guard let receipt = command.receipt, receipt.taskId == taskId, !acceptedInputs.contains(where: { $0.id == command.id }) else { return }
        conversationId = receipt.conversationId
        let pending = PendingInput(id: command.id, text: command.text, attachments: command.attachments, context: command.context, delivery: command.delivery)
        acceptedInputs.append(pending)
        _ = saveAcceptedInputs()
        _ = conversation.followed(receipt.submissionId)
        show()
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
        // Leaving the page only closes the subscription; the server keeps running the task.
        operationID = UUID(); isSending = false
        followTask?.cancel()
        followTask = nil
    }

    func send(_ raw: String, attachments: [UploadedAttachment] = []) -> Bool {
        let text = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard (!text.isEmpty || !attachments.isEmpty), !isSending, pendingInput == nil, deliveryRecovery == nil, text.utf16.count <= 32_768 else { return false }
        stop()
        switch backend {
        case .demo(let tasks):
            messages.append(ChatMessage(role: "user", text: text))
            status = "in_progress"
            followTask = Task {
                messages = await tasks.demoReply(taskId, to: text)
                status = "completed"
            }
        case .live:
            var pending = PendingInput(id: UUID().uuidString, text: text, attachments: attachments, context: currentClientContext())
            pending.delivery = OutgoingDelivery(scope: pendingKey ?? taskId, clientId: pending.id, text: text)
            guard savePending(pending) else { return false }
            messages.append(ChatMessage(id: pending.id, role: "user", text: text, files: attachments.map(\.deliveredFile), createdAt: ChatDayContext.parse(pending.context.currentDate)))
            start(transmitPending: true)
        }
        return true
    }

    private func transmit(_ original: PendingInput, token: UUID) async {
        guard case .live(let api) = backend else { return }
        let pending = acceptedInputs.first { $0.id == original.id && $0.delivery?.phase == .accepted } ?? original
        do {
            if pending.delivery?.phase == .accepted, let receipt = pending.delivery?.receiptKey {
                isSending = false
                await follow(conversation.followed(receipt))
                return
            }
            let receipt = switch source {
            case .task: try await api.sendTaskMessage(taskId, clientMessageId: pending.id, text: pending.text,
                clientContext: pending.context, attachmentIds: pending.attachments.map(\.id), steer: true)
            case .mainChat: try await api.sendMessage(clientMessageId: pending.id, text: pending.text,
                clientContext: pending.context, attachmentIds: pending.attachments.map(\.id))
            }
            var accepted = pending
            accepted.delivery?.apply(.receiptAccepted, receiptKey: receipt.submissionId, serverMessageId: receipt.messageId)
            acceptedInputs.removeAll { $0.id == pending.id }
            acceptedInputs.append(accepted)
            var canPersist = true
            if let key = pendingKey {
                canPersist = UserDefaults.standard.data(forKey: key).flatMap { try? JSONDecoder().decode(PendingInput.self, from: $0) }?.id == pending.id
                if canPersist { restoreSavedMessages() }
                else if let raw = UserDefaults.standard.object(forKey: key), (raw as? Data).flatMap({ try? JSONDecoder().decode(PendingInput.self, from: $0) }) == nil { pendingStorageUnreadable = true }
            }
            if canPersist {
                let persisted = saveAcceptedInputs()
                if pendingInput?.id == pending.id { _ = savePending(persisted ? nil : accepted) }
            }
            guard token == operationID, !Task.isCancelled else { return }
            isSending = false
            messages.removeAll { $0.id == pending.id }
            let effects = conversation.followed(receipt.submissionId)
            show()
            await follow(effects)
        } catch {
            guard token == operationID, !Task.isCancelled else { return }
            var failed = pending
            failed.delivery?.apply(.attemptFailed, attempt: pending.delivery?.attempt, code: (error as? InstantAPIError)?.code ?? "unconfirmed", retryable: true)
            savePending(failed)
            isSending = false
            show()
            await follow()
        }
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
                show()
                if !tailRead { tailRead = true }
                var follow: [String] = []
                for case .subscribe(let id) in effects where conversation.active.contains(id) && !follow.contains(id) { follow.append(id) }
                effects = []
                if follow.isEmpty {
                    // Every run this conversation follows stopped after repeated broken streams.
                    if conversation.working { connection = .unreachable; return }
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
                show()
            }
            try Task.checkCancellation()
            effects = conversation.streamEnded(submissionId, outcome: .finished)
        } catch {
            let cancelled = Task.isCancelled || error is CancellationError || (error as? URLError)?.code == .cancelled
            effects = conversation.streamEnded(submissionId, outcome: cancelled ? .aborted : .broken)
            if cancelled { show(); return nil }
            connection = Self.connection(conversation.connection)
        }
        steps = []
        show()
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
    private func show() {
        // A message the store did not change keeps its converted value, so a delta changes one element (docs/ios-rendering.md rule 5).
        var converted: [String: (source: StoreMessage, message: ChatMessage)] = [:]
        let stored = conversation.messages.map { source in
            let message = shownMessages[source.id].flatMap { $0.source == source ? $0.message : nil } ?? ChatMessage(source)
            converted[source.id] = (source, message)
            return message
        }
        shownMessages = converted
        let local = (acceptedInputs + (pendingInput.map { [$0] } ?? [])).map { pending in
            var message = ChatMessage(id: pending.id, role: "user", text: pending.text, files: pending.attachments.map(\.deliveredFile), createdAt: ChatDayContext.parse(pending.context.currentDate))
            var delivery = pending.delivery ?? OutgoingDelivery(scope: pendingKey ?? taskId, clientId: pending.id, text: pending.text)
            if pending.delivery == nil { delivery.apply(.restored) }
            message.delivery = delivery
            return message
        }
        messages = ChatDeliveryProjection.project(stored.filter(\.isListed), local: local)
        let previous = acceptedInputs.count
        acceptedInputs.removeAll { pending in stored.contains { message in
            pending.delivery?.matches(.init(scope: pending.delivery!.scope, id: message.id, role: message.role, clientId: message.clientMessageId)) == true
                && (pending.text.isEmpty || !message.text.isEmpty) && pending.attachments.allSatisfy { file in message.files.contains { $0.id == file.deliveredFile.id } }
        } }
        if previous != acceptedInputs.count { _ = saveAcceptedInputs() }
        if !hasOlderMessages, let first = conversation.messages.first { startedAt = parseDate(first.createdAt) }
        guard !isSending else { return }
        if conversation.working { status = "in_progress"; return }
        let last = conversation.messages.last { $0.role == "assistant" }?.status
        status = last == "failed" ? "failed" : last == "cancelled" ? "cancelled" : "completed"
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
            show()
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
    func loadOlder() {
        guard case .live(let api) = backend, hasOlderMessages, !isLoadingOlder,
              let oldest = messages.compactMap(\.sequence).min() else { return }
        let store = store
        let read = UUID().uuidString
        conversation.readStarted(read)
        isLoadingOlder = true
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
                    if older.isEmpty { conversation.olderRead(read, messages: []); return }
                }
            }
            guard !Task.isCancelled else { conversation.olderRead(read, messages: []); return }
            conversation.olderRead(read, messages: older.map(StoreMessage.init))
            show()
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
            show()
        })
    }
}
