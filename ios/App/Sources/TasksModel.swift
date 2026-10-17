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

    var isRunning: Bool { status == "queued" || status == "in_progress" }

    var lastModifiedAt: Date { updatedAt ?? runCompletedAt ?? runStartedAt ?? createdAt }

    func lastModifiedLabel(now: Date = Date()) -> String {
        let seconds = max(0, Int(now.timeIntervalSince(lastModifiedAt)))
        if seconds < 60 { return "Just now" }
        if seconds < 3600 { return "\(seconds / 60)m ago" }
        if seconds < 86_400 { return "\(seconds / 3600)h ago" }
        if seconds < 604_800 { return "\(seconds / 86_400)d ago" }
        let formatter = RelativeDateTimeFormatter()
        formatter.locale = Locale(identifier: "en_US")
        formatter.unitsStyle = .abbreviated
        formatter.dateTimeStyle = .numeric
        return formatter.localizedString(for: lastModifiedAt, relativeTo: now)
    }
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
    var route: ConversationRoute?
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
        loadError = nil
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
            tasks = summaries.map { summary in
                ConversationItem(id: summary.taskId, title: summary.title, status: summary.status,
                         createdAt: parseDate(summary.createdAt) ?? Date(),
                         runStartedAt: parseDate(summary.lastRunStartedAt), runCompletedAt: parseDate(summary.lastRunCompletedAt),
                         updatedAt: parseDate(summary.updatedAt))
            }
            loadError = nil
            tasksLoaded = true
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

    /// Creates a task and returns its ID. A retried create reuses the same clientMessageId on the server.
    func create(_ raw: String, using app: AppModel, attachments: [UploadedAttachment] = []) async throws -> String {
        let text = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard (!text.isEmpty || !attachments.isEmpty), text.count <= 4000 else { throw ConversationInputError.invalidLength }
        guard let api = app.liveClient() else {
            let id = UUID().uuidString
            let now = Date()
            tasks.insert(ConversationItem(id: id, title: text, status: "in_progress", createdAt: now, runStartedAt: now), at: 0)
            demoThreads[id] = [ChatMessage(role: "user", text: text)]
            return id
        }
        let token = revision
        let receipt = try await api.createTask(clientMessageId: UUID().uuidString, text: text, clientContext: currentClientContext(), attachmentIds: attachments.map(\.id))
        guard token == revision else { throw CancellationError() }
        let now = Date()
        tasks.removeAll { $0.id == receipt.taskId }
        tasks.insert(ConversationItem(id: receipt.taskId, title: text, status: "queued", createdAt: now, runStartedAt: now), at: 0)
        return receipt.taskId
    }

    func thread(for taskId: String, app: AppModel, observesExternalMessages: Bool = false) -> ConversationThreadModel {
        let title = tasks.first { $0.id == taskId }?.title ?? ""
        if let api = app.liveClient() { return ConversationThreadModel(taskId: taskId, title: title, backend: .live(api), observesExternalMessages: observesExternalMessages, storeScope: app.listeningScope) }
        return ConversationThreadModel(taskId: taskId, title: title, backend: .demo(self))
    }

    // MARK: Offline Demo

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
    case invalidLength
    var errorDescription: String? { "Start the conversation in 4,000 characters or fewer." }
}

/// A conversation loads history, follows active replies and accepts follow-up messages.
@MainActor @Observable
final class ConversationThreadModel {
    enum Backend { case live(InstantClient), demo(ConversationsModel) }

    let taskId: String
    var title: String
    var messages: [ChatMessage] = []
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
    private struct PendingInput: Codable {
        let id: String
        let text: String
        let attachments: [UploadedAttachment]
        let context: MessageClientContext
    }
    private var pendingInput: PendingInput?
    @ObservationIgnored private var operationID = UUID()
    private var pendingKey: String? {
        storeScope.map { "instant.taskInput." + SHA256.hash(data: Data($0.utf8)).map { String(format: "%02x", $0) }.joined() + "." + taskId }
    }
    private func savePending(_ value: PendingInput?) {
        pendingInput = value
        guard let key = pendingKey else { return }
        if let value, let data = try? JSONEncoder().encode(value) { UserDefaults.standard.set(data, forKey: key) }
        else { UserDefaults.standard.removeObject(forKey: key) }
    }
    /// Whether messages older than the first visible one exist, on this iPhone or on the server.
    var hasOlderMessages = false
    @ObservationIgnored private let backend: Backend
    @ObservationIgnored private let observesExternalMessages: Bool
    @ObservationIgnored private var followTask: Task<Void, Never>?
    @ObservationIgnored private let storeScope: String?
    @ObservationIgnored private var isLoadingOlder = false
    /// Whether the server had more below the last page it sent; used when nothing is stored.
    @ObservationIgnored private var serverHasOlder = false

    init(taskId: String, title: String, backend: Backend, observesExternalMessages: Bool = false, storeScope: String? = nil) {
        self.taskId = taskId
        self.title = title
        self.backend = backend
        self.observesExternalMessages = observesExternalMessages
        self.storeScope = storeScope
        if let key = pendingKey, let data = UserDefaults.standard.data(forKey: key) {
            pendingInput = try? JSONDecoder().decode(PendingInput.self, from: data)
        }
    }

    /// This conversation's messages kept on the iPhone, like the main chat's; none without an account scope.
    private var store: ConversationStore? { storeScope.map { ConversationStore(scope: "\($0)|task|\(taskId)") } }

    func start() {
        guard followTask == nil else { return }
        let token = UUID(); operationID = token
        if let pendingInput {
            if !messages.contains(where: { $0.id == pendingInput.id }) {
                messages.append(ChatMessage(id: pendingInput.id, role: "user", text: pendingInput.text,
                    files: pendingInput.attachments.map(\.deliveredFile), createdAt: ChatDayContext.parse(pendingInput.context.currentDate)))
            }
            isSending = true; status = "queued"
            followTask = Task { await transmit(pendingInput, token: token) }
        } else { followTask = Task { await follow() } }
    }

    func stop() {
        // Leaving the page only closes the subscription; the server keeps running the task.
        operationID = UUID(); isSending = false
        followTask?.cancel()
        followTask = nil
    }

    func send(_ raw: String, attachments: [UploadedAttachment] = []) -> Bool {
        let text = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard (!text.isEmpty || !attachments.isEmpty), !isSending, pendingInput == nil, text.utf16.count <= 32_768 else { return false }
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
            let pending = PendingInput(id: UUID().uuidString, text: text, attachments: attachments, context: currentClientContext())
            savePending(pending)
            messages.append(ChatMessage(id: pending.id, role: "user", text: text, files: attachments.map(\.deliveredFile), createdAt: ChatDayContext.parse(pending.context.currentDate)))
            status = "queued"
            start()
        }
        return true
    }

    private func transmit(_ pending: PendingInput, token: UUID) async {
        guard case .live(let api) = backend else { return }
        do {
            let receipt = try await api.sendTaskMessage(taskId, clientMessageId: pending.id, text: pending.text,
                clientContext: pending.context, attachmentIds: pending.attachments.map(\.id), steer: true)
            guard token == operationID, !Task.isCancelled else { return }
            savePending(nil); isSending = false
            if let index = messages.firstIndex(where: { $0.id == pending.id }) { messages[index].id = receipt.messageId }
            await follow()
        } catch {
            guard token == operationID, !Task.isCancelled else { return }
            // The composer offers Retry for the saved message; it resends the same id.
            isSending = false; status = "failed"
        }
    }

    private func follow() async {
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
            var failures = 0
            while !Task.isCancelled {
                do {
                    let page = try await loadTail(api)
                    failures = 0
                    connection = nil
                    guard !Task.isCancelled else { return }
                    guard let active = page.active.first else {
                        status = page.finalStatus
                        if !observesExternalMessages { return }
                        // Idle gadget conversations read only a tiny tail page until an external message arrives.
                        while !Task.isCancelled {
                            try await Task.sleep(for: .seconds(4))
                            let changes = try await api.taskConversation(taskId, afterSequence: page.lastSequence, limit: 1)
                            if !changes.messages.isEmpty || !changes.activeSubmissions.isEmpty { break }
                        }
                        continue
                    }
                    status = "in_progress"
                    for try await state in api.stream(submissionId: active.submissionId) {
                        if Task.isCancelled { return }
                        if let id = state.messageId, !state.text.isEmpty || !state.files.isEmpty || !state.actions.isEmpty || !state.products.isEmpty || !state.generatedUI.isEmpty || !state.browserViews.isEmpty {
                            if let index = messages.firstIndex(where: { $0.id == id }) { messages[index].text = state.text; messages[index].files = state.files; messages[index].actions = state.actions; messages[index].products = state.products; messages[index].generatedUI = state.generatedUI; messages[index].browserViews = state.browserViews }
                            else { messages.append(ChatMessage(id: id, role: "assistant", text: state.text, files: state.files, actions: state.actions, products: state.products, generatedUI: state.generatedUI, browserViews: state.browserViews)) }
                        }
                        steps = state.done ? [] : state.steps
                        if state.done { break }
                    }
                    steps = []
                } catch {
                    if Task.isCancelled { return }
                    // The reply keeps running on the server: a dropped stream or brief outage reconnects.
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
            }
        }
    }

    /// Shows what this iPhone stored at once, fetches only the newest page or
    /// what it has not seen, and reports any reply still running. Older pages
    /// load on demand (`loadOlder`), as in the main chat.
    private func loadTail(_ api: InstantClient) async throws -> (active: [ActiveSubmission], finalStatus: String, lastSequence: Int) {
        let store = store
        var cached: [ConversationMessage] = []
        if let store, !messages.contains(where: { $0.sequence != nil }) {
            cached = store.latest()
            merge(cached.map(ChatMessage.init))
            if let first = cached.first { hasOlderMessages = !store.reachedStart || !store.before(first.sequence, limit: 1).isEmpty }
        }
        var fetched: [ConversationMessage] = []
        var active: [ActiveSubmission] = []
        if let store, let newest = store.newestSequence {
            // Everything after the newest stored message: new turns and any reply still open.
            var after = newest
            var finishedPages = false
            for _ in 0..<1000 {
                let page = try await api.taskConversation(taskId, afterSequence: after)
                try Task.checkCancellation()
                title = page.title
                fetched.append(contentsOf: page.messages)
                active = page.activeSubmissions
                store.store(page)
                if !page.hasMore { finishedPages = true; break }
                guard page.nextAfterSequence > after else { throw InstantClientError.invalidResponse }
                after = page.nextAfterSequence
            }
            guard finishedPages else { throw InstantClientError.invalidResponse }
        } else {
            let page = try await api.taskConversation(taskId, beforeSequence: nil)
            try Task.checkCancellation()
            title = page.title
            fetched = page.messages
            active = page.activeSubmissions
            store?.store(page)
            if !page.hasMore { store?.reachedStart = true }
            serverHasOlder = page.hasMore
            hasOlderMessages = page.hasMore
        }
        merge(fetched.map(ChatMessage.init))
        let known = (cached + fetched).sorted { $0.sequence < $1.sequence }
        if !hasOlderMessages, let first = known.first { startedAt = parseDate(first.createdAt) }
        let last = known.last { $0.role == "assistant" }?.status
        let finalStatus = last == "failed" ? "failed" : last == "cancelled" ? "cancelled" : "completed"
        return (active, finalStatus, messages.compactMap(\.sequence).max() ?? 0)
    }

    /// Loads the page before the oldest visible message, from this iPhone when
    /// it has it and from the server otherwise.
    func loadOlder(beforePrepending: @escaping @MainActor () -> Void = {}) {
        guard case .live(let api) = backend, hasOlderMessages, !isLoadingOlder,
              let oldest = messages.compactMap(\.sequence).min() else { return }
        let store = store
        isLoadingOlder = true
        Task { [self] in
            defer { isLoadingOlder = false }
            var older = store?.before(oldest) ?? []
            if older.count < ConversationStore.pageSize, !(store?.reachedStart ?? false), store != nil || serverHasOlder {
                do {
                    let page = try await api.taskConversation(taskId, beforeSequence: older.first?.sequence ?? oldest)
                    store?.store(page)
                    if !page.hasMore { store?.reachedStart = true }
                    serverHasOlder = page.hasMore
                    older = page.messages + older
                } catch {
                    if older.isEmpty { return }
                }
            }
            guard !Task.isCancelled else { return }
            let currentOldest = messages.compactMap(\.sequence).min() ?? oldest
            if older.contains(where: { $0.sequence < currentOldest }) { beforePrepending() }
            merge(older.map(ChatMessage.init))
            let first = messages.compactMap(\.sequence).min() ?? oldest
            if let store { hasOlderMessages = !store.reachedStart || !store.before(first, limit: 1).isEmpty }
            else { hasOlderMessages = serverHasOlder }
            if !hasOlderMessages, let earliest = older.first { startedAt = parseDate(earliest.createdAt) }
        }
    }

    /// Server messages replace their earlier copies by id; a message sent from
    /// here and not yet sequenced stays at the end until the server returns it.
    private func merge(_ incoming: [ChatMessage]) {
        var updated = messages
        for message in incoming {
            if let index = updated.firstIndex(where: { $0.id == message.id }) {
                updated[index] = message
            } else if message.isListed {
                updated.append(message)
            }
        }
        var seen = Set<String>()
        let sequenced = updated.filter { $0.sequence != nil && seen.insert($0.id).inserted }.sorted { $0.sequence! < $1.sequence! }
        let pending = updated.filter { $0.sequence == nil && seen.insert($0.id).inserted }
        messages = sequenced + pending
    }
}
