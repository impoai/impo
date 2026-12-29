import Foundation

/// One message as the Message Store holds it (contracts/message-store.md).
public struct StoreMessage: Equatable, Sendable, Identifiable {
    public var id: String
    public var clientMessageId: String?
    public var role: String
    public var sequence: Int
    public var text: String
    public var status: String
    public var replyError: String?
    public var createdAt: String?
    public var files: [DeliveredFile] = []
    public var actions: [ClientAction] = []
    public var products: [ProductSelection] = []
    public var browserViews: [BrowserCard] = []
    public var usage: MessageUsage?
    public var trace: MessageTrace?
    /// History-only parts: a stream never sends them, so a stream keeps them.
    public var gadget: GadgetOrigin?
    public var call: CallRecord?
    /// Who typed it in a shared gadget's conversation; a history-only field like `gadget`.
    public var author: MessageAuthor?
    /// A Group member's sticker id (contracts/stickers.md); `text` is its emoji.
    public var sticker: String?
    /// The file in Files a member message points at; a history-only part like `gadget`.
    public var driveFile: DriveFileReference?
    public var voiceNote: VoiceNote?
    public var miniGameMessage: MiniGameMessage?
    public var miniGame: MiniGameLink? {
        get { miniGameMessage?.link }
        set { miniGameMessage = newValue.map(MiniGameMessage.play) }
    }
    public var groupEvent: GroupEvent?
    public var taskResult: TaskResultLink?
    public var addressedTo: String?
    public var mentions: [MessageMention] = []
    public var spoken = false
    public var bodyUnavailable = false
    /// The history parts held content this client may not show.
    public var hasPartContent = false

    public init(id: String, role: String, sequence: Int, text: String, status: String, createdAt: String?) {
        self.id = id; self.role = role; self.sequence = sequence; self.text = text; self.status = status; self.createdAt = createdAt
    }

    public init(_ message: ConversationMessage) {
        self.init(id: message.id, role: message.role, sequence: message.sequence, text: message.text, status: message.status, createdAt: message.createdAt)
        files = message.files; actions = message.actions; products = message.products; browserViews = message.browserViews
        usage = message.usage; trace = message.trace; gadget = message.gadget; call = message.call; author = message.author; sticker = message.sticker
        driveFile = message.driveFile
        voiceNote = message.voiceNote
        miniGameMessage = message.miniGameMessage
        groupEvent = message.groupEvent
        taskResult = message.taskResult
        replyError = message.replyError
        clientMessageId = message.clientMessageId
        addressedTo = message.addressedTo
        mentions = message.mentions
        spoken = message.spoken
        bodyUnavailable = message.bodyUnavailable
        hasPartContent = message.hasPartContent
    }

    var isTerminal: Bool { MessageStore.terminal(status) }
    var hasContent: Bool {
        !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || hasPartContent || !files.isEmpty || !actions.isEmpty
            || !products.isEmpty || !browserViews.isEmpty
    }
    /// The message has something a list row draws: content, an "unavailable", "Reply failed" or
    /// "Reply stopped" line, or a gadget or Call record.
    public var isListed: Bool {
        !text.isEmpty || !files.isEmpty || !actions.isEmpty || !products.isEmpty || !browserViews.isEmpty || bodyUnavailable
            || (role == "assistant" && (status == "failed" || status == "cancelled"))
            || (role == "user" && (gadget != nil || call != nil)) || groupEvent != nil || taskResult != nil
    }
    /// The run this message starts may end with nothing to show: the agent may stay quiet after a gadget
    /// event or a Live session (contracts/gadget-conversation.md, Agent behaviour).
    public var startsQuietRun: Bool {
        guard role == "user" else { return false }
        switch gadget {
        case .event, .liveSession: return true
        default: return false
        }
    }
    /// An unfinished reply, or a completed one whose content history has not caught up with.
    var toRecover: Bool { role == "assistant" && (!isTerminal || (status == "completed" && !hasContent)) }
}

/// The failed-reply codes that have their own notice (contracts/client-protocol.md).
public enum ReplyError {
    public static func notice(_ code: String?) -> String? {
        switch code {
        case "content_policy_violation": return String(localized: "The model blocked this reply after a content safety check.", bundle: .module)
        case "max_steps": return String(localized: "This reply reached its step limit. Send a message to continue.", bundle: .module)
        default: return nil
        }
    }
}

/// What a stream's reducer holds after an event, as the store needs it.
public struct StreamSnapshot: Sendable {
    public var messageId: String?
    public var text: String
    public var status: String?
    public var finished: Bool
    public var failed: Bool
    public var replyError: String?
    public var files: [DeliveredFile] = []
    public var actions: [ClientAction] = []
    public var products: [ProductSelection] = []
    public var browserViews: [BrowserCard] = []

    public init(messageId: String?, text: String, status: String?, finished: Bool, failed: Bool) {
        self.messageId = messageId; self.text = text; self.status = status; self.finished = finished; self.failed = failed
    }

    public init(_ state: UIMessageState) {
        self.init(messageId: state.messageId, text: state.text, status: state.status, finished: state.finished, failed: !state.errors.isEmpty)
        replyError = state.errors.first { ReplyError.notice($0) != nil }
        files = state.files; actions = state.actions; products = state.products; browserViews = state.browserViews
    }
}

public enum StoreEffect: Equatable, Sendable {
    case subscribe(String)
    case refresh(RefreshReason)
}
public enum RefreshReason: String, Sendable { case accepted, followed, streamFinished = "stream-finished", streamBroken = "stream-broken", reconnect }
public enum StreamOutcome: String, Sendable { case finished, broken, aborted }
public enum StoreConnection: String, Sendable { case reconnecting, offline }

/// contracts/message-store.md: one conversation's messages, who may change each one, and what
/// the client does next. No I/O: the client reports results as events and carries out the effects.
public struct MessageStore: Sendable {
    public private(set) var messages: [StoreMessage] = []
    public private(set) var active: [String] = []
    public private(set) var connection: StoreConnection?
    /// Open streams by submission, with the message each one writes once known.
    private var streams: [String: String?] = [:]
    /// The run that writes each reply, as reads and streams named it.
    private var writers: [String: String] = [:]
    /// Messages whose sequence this store made up because no read has shown them yet.
    private var unplaced: Set<String> = []
    private var broken: [String: Int] = [:]
    private var failedReads = 0
    private var reads: [String: Changes] = [:]
    /// Messages seen so far; equal sequences keep this order.
    private var seen: [String: Int] = [:]

    private struct Changes: Sendable {
        var messages: Set<String> = []
        var submissions: Set<String> = []
        var finished: Set<String> = []
    }

    public init() {}

    static func terminal(_ status: String) -> Bool { ["completed", "failed", "cancelled"].contains(status) }

    public var working: Bool { !active.isEmpty }

    /// The next forward read starts below the oldest reply still to recover.
    public func syncAfter(_ latestSequence: Int) -> Int {
        messages.filter(\.toRecover).map { $0.sequence - 1 }.reduce(latestSequence, min)
    }

    /// Streams of this submission that broke since its last finish or reconnect.
    public func brokenCount(_ submissionId: String) -> Int { broken[submissionId] ?? 0 }

    public mutating func restored(_ cached: [StoreMessage]) {
        let shown = Set(messages.map(\.id))
        place(cached.filter { !shown.contains($0.id) })
    }

    /// A page from this device's record of the sync feed. The record can be older than what the
    /// streams said, so it never takes back a stream's message or run. With `confirmsActive`
    /// the page also says which runs are going.
    public mutating func localRead(_ page: [StoreMessage], activeSubmissions: [ActiveSubmission], confirmsActive: Bool) -> [StoreEffect] {
        guard confirmsActive else {
            for submission in activeSubmissions { writers[submission.messageId] = submission.submissionId }
            merge(page, changed: Changes())
            return []
        }
        let read = UUID().uuidString
        reads[read] = Changes(submissions: Set(streams.keys))
        return pageRead(read, messages: page, activeSubmissions: activeSubmissions)
    }

    /// The server deleted these messages, or the device record withdrew them. A stream that
    /// writes one of them ends here.
    public mutating func deleted(_ ids: Set<String>) {
        guard !ids.isEmpty else { return }
        let ended = streams.compactMap { submission, message in message.map(ids.contains) == true ? submission : nil }
        for submission in ended { streams[submission] = nil }
        active.removeAll { ended.contains($0) }
        messages.removeAll { ids.contains($0.id) }
        for id in ids { seen[id] = nil; writers[id] = nil }
        unplaced.subtract(ids)
    }

    /// The submissions with an open stream.
    public var openStreams: [String] { streams.keys.sorted() }

    /// This client stops following replies, for example before it sends again or when the app
    /// leaves the screen. Every open stream ends; no message is removed. A later read or receipt
    /// says which runs are going.
    public mutating func stopFollowing() {
        for submission in openStreams { _ = streamEnded(submission, outcome: .aborted) }
        active = []
    }

    /// The run that writes this reply, when a read or a stream named it.
    public func submission(of messageId: String) -> String? { writers[messageId] }
    /// The reply this submission writes, once a read or its stream named it.
    public func reply(to submissionId: String) -> String? { writers.first { $0.value == submissionId }?.key }

    /// False while the message's sequence is this store's guess and not the server's.
    public func isPlaced(_ messageId: String) -> Bool { !unplaced.contains(messageId) }

    public mutating func readStarted(_ read: String) { reads[read] = Changes() }

    public mutating func pageRead(_ read: String, messages page: [StoreMessage], activeSubmissions: [ActiveSubmission]) -> [StoreEffect] {
        let changed = endRead(read)
        merge(page, changed: changed)
        for submission in activeSubmissions { writers[submission.messageId] = submission.submissionId }
        var next = activeSubmissions.filter { !Self.terminal($0.status) }.map(\.submissionId)
        for id in active where changed.submissions.contains(id) && !next.contains(id) { next.append(id) }
        active = next.filter { !changed.finished.contains($0) }
        failedReads = 0
        connection = active.contains(where: offline) ? .offline : nil
        return subscriptions()
    }

    public mutating func olderRead(_ read: String, messages page: [StoreMessage]) {
        merge(page, changed: endRead(read))
    }

    public mutating func readFailed(_ read: String) {
        reads[read] = nil
        failedReads += 1
        connection = failedReads >= 3 ? .offline : .reconnecting
    }

    public mutating func accepted(submissionId: String, messageId: String, text: String, createdAt: String?) -> [StoreEffect] {
        if !messages.contains(where: { $0.id == messageId }) {
            unplaced.insert(messageId)
            place([StoreMessage(id: messageId, role: "user", sequence: nextSequence, text: text, status: "completed", createdAt: createdAt)])
        }
        touch(messageId, submissionId)
        if !active.contains(submissionId) { active.append(submissionId) }
        return [.subscribe(submissionId), .refresh(.accepted)]
    }

    /// A run this client did not send, such as a device-recovery continuation.
    public mutating func followed(_ submissionId: String) -> [StoreEffect] {
        for read in reads.keys { reads[read]?.submissions.insert(submissionId) }
        if !active.contains(submissionId) { active.append(submissionId) }
        return [.subscribe(submissionId), .refresh(.followed)]
    }

    public mutating func streamOpened(_ submissionId: String) { streams[submissionId] = .some(nil) }

    public mutating func streamUpdated(_ submissionId: String, now: String, snapshot: StreamSnapshot) {
        guard let id = snapshot.messageId, !id.isEmpty else { return }
        streams[submissionId] = id
        writers[id] = submissionId
        let prior = messages.first { $0.id == id }
        if prior == nil { unplaced.insert(id) }
        var message = prior ?? StoreMessage(id: id, role: "assistant", sequence: nextSequence, text: "", status: "streaming", createdAt: now)
        message.role = "assistant"
        message.text = snapshot.text
        message.status = snapshot.finished ? (snapshot.failed ? "failed" : snapshot.status ?? "running") : "streaming"
        message.files = Self.streamed(snapshot.files, shown: prior?.files ?? [])
        message.products = Self.streamed(snapshot.products, shown: prior?.products ?? [])
        message.actions = Self.streamed(snapshot.actions, shown: prior?.actions ?? [])
        message.browserViews = Self.streamed(snapshot.browserViews, shown: prior?.browserViews ?? [])
        message.bodyUnavailable = false; message.hasPartContent = false
        message.replyError = snapshot.replyError ?? prior?.replyError
        if let index = messages.firstIndex(where: { $0.id == id }) { messages[index] = message } else { place([message]) }
        touch(id, submissionId)
        if snapshot.finished && message.isTerminal {
            active.removeAll { $0 == submissionId }
            for read in reads.keys { reads[read]?.finished.insert(submissionId) }
        }
        // Received data proves this subscription is connected. Another reply may
        // still need recovery; its warning and all retry limits must survive.
        let waiting = active.filter { brokenCount($0) > 0 && (streams[$0] ?? nil) == nil }
        connection = waiting.contains(where: offline) ? .offline : waiting.isEmpty ? nil : .reconnecting
    }

    public mutating func streamEnded(_ submissionId: String, outcome: StreamOutcome) -> [StoreEffect] {
        let owned = streams.removeValue(forKey: submissionId) ?? nil
        if let owned {
            if let index = messages.firstIndex(where: { $0.id == owned }), messages[index].status == "streaming" {
                messages[index].status = "reconnecting"
            }
            touch(owned, submissionId)
        }
        switch outcome {
        case .finished:
            broken[submissionId] = nil
            return [.refresh(.streamFinished)]
        case .broken:
            broken[submissionId, default: 0] += 1
            connection = offline(submissionId) ? .offline : .reconnecting
            return [.refresh(.streamBroken)]
        case .aborted:
            return []
        }
    }

    /// The person asked to try again: counts reset and the next read follows every active run.
    public mutating func reconnect() -> [StoreEffect] {
        broken = [:]
        failedReads = 0
        connection = .reconnecting
        return [.refresh(.reconnect)]
    }

    /// A stream that attaches to a run already going replays it from its start, so its snapshot can have less than
    /// a read gave. A card or an action the shown message has and the snapshot does not have yet stays (rule 5).
    private static func streamed<Item: Identifiable>(_ snapshot: [Item], shown: [Item]) -> [Item] where Item.ID == String {
        let sent = Set(snapshot.map(\.id))
        return snapshot + shown.filter { !sent.contains($0.id) }
    }

    private func offline(_ submissionId: String) -> Bool { brokenCount(submissionId) >= 5 }

    private func subscriptions() -> [StoreEffect] {
        active.filter { streams[$0] == nil && !offline($0) }.sorted().map(StoreEffect.subscribe)
    }

    private mutating func endRead(_ read: String) -> Changes { reads.removeValue(forKey: read) ?? Changes() }

    private mutating func touch(_ messageId: String, _ submissionId: String) {
        for read in reads.keys {
            reads[read]?.messages.insert(messageId)
            reads[read]?.submissions.insert(submissionId)
        }
    }

    private var nextSequence: Int { (messages.map(\.sequence).max() ?? 0) + 1 }

    /// A read replaces a message unless a stream owns it or something changed it after the read started.
    private mutating func merge(_ page: [StoreMessage], changed: Changes) {
        unplaced.subtract(page.map(\.id))
        let owned = Set(streams.values.compactMap { $0 })
        var added: [StoreMessage] = []
        for message in page {
            guard let index = messages.firstIndex(where: { $0.id == message.id }) else { added.append(message); continue }
            if owned.contains(message.id) || changed.messages.contains(message.id) || (messages[index].isTerminal && !message.isTerminal) {
                messages[index].sequence = message.sequence
                if messages[index].clientMessageId == nil { messages[index].clientMessageId = message.clientMessageId }
                if messages[index].addressedTo == nil { messages[index].addressedTo = message.addressedTo }
                if messages[index].mentions.isEmpty { messages[index].mentions = message.mentions }
            } else {
                let identity = messages[index].clientMessageId ?? message.clientMessageId
                let addressedTo = messages[index].addressedTo ?? message.addressedTo
                messages[index] = message
                messages[index].clientMessageId = identity
                messages[index].addressedTo = addressedTo
            }
        }
        place(added)
    }

    private mutating func place(_ added: [StoreMessage]) {
        for message in added where seen[message.id] == nil { seen[message.id] = seen.count }
        messages = (messages + added).sorted { ($0.sequence, seen[$0.id] ?? 0) < ($1.sequence, seen[$1.id] ?? 0) }
    }
}
