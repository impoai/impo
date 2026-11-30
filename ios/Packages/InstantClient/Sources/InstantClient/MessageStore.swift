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
    /// History-only parts: a stream never sends them, so a stream keeps them.
    public var gadget: GadgetOrigin?
    public var call: CallRecord?
    /// Who typed it in a shared gadget's conversation; a history-only field like `gadget`.
    public var author: MessageAuthor?
    /// The history parts held content this client may not show.
    public var hasPartContent = false

    public init(id: String, role: String, sequence: Int, text: String, status: String, createdAt: String?) {
        self.id = id; self.role = role; self.sequence = sequence; self.text = text; self.status = status; self.createdAt = createdAt
    }

    public init(_ message: ConversationMessage) {
        self.init(id: message.id, role: message.role, sequence: message.sequence, text: message.text, status: message.status, createdAt: message.createdAt)
        files = message.files; actions = message.actions; products = message.products; browserViews = message.browserViews
        usage = message.usage; gadget = message.gadget; call = message.call; author = message.author
        replyError = message.replyError
        clientMessageId = message.clientMessageId
        hasPartContent = message.hasPartContent
    }

    var isTerminal: Bool { MessageStore.terminal(status) }
    var hasContent: Bool {
        !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || hasPartContent || !files.isEmpty || !actions.isEmpty
            || !products.isEmpty || !browserViews.isEmpty
    }
    /// An unfinished reply, or a completed one whose content history has not caught up with.
    var toRecover: Bool { role == "assistant" && (!isTerminal || (status == "completed" && !hasContent)) }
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
        replyError = state.errors.first { $0 == "content_policy_violation" }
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

    public mutating func readStarted(_ read: String) { reads[read] = Changes() }

    public mutating func pageRead(_ read: String, messages page: [StoreMessage], activeSubmissions: [ActiveSubmission]) -> [StoreEffect] {
        let changed = endRead(read)
        merge(page, changed: changed)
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
        let prior = messages.first { $0.id == id }
        var message = StoreMessage(id: id, role: "assistant", sequence: prior?.sequence ?? nextSequence, text: snapshot.text,
            status: snapshot.finished ? (snapshot.failed ? "failed" : snapshot.status ?? "running") : "streaming",
            createdAt: prior.map { $0.createdAt } ?? now)
        message.files = snapshot.files; message.actions = snapshot.actions; message.products = snapshot.products
        message.browserViews = snapshot.browserViews
        message.gadget = prior?.gadget; message.call = prior?.call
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
        let owned = Set(streams.values.compactMap { $0 })
        var added: [StoreMessage] = []
        for message in page {
            guard let index = messages.firstIndex(where: { $0.id == message.id }) else { added.append(message); continue }
            if owned.contains(message.id) || changed.messages.contains(message.id) {
                messages[index].sequence = message.sequence
                if messages[index].clientMessageId == nil { messages[index].clientMessageId = message.clientMessageId }
            } else {
                let identity = messages[index].clientMessageId ?? message.clientMessageId
                messages[index] = message
                messages[index].clientMessageId = identity
            }
        }
        place(added)
    }

    private mutating func place(_ added: [StoreMessage]) {
        for message in added where seen[message.id] == nil { seen[message.id] = seen.count }
        messages = (messages + added).sorted { ($0.sequence, seen[$0.id] ?? 0) < ($1.sequence, seen[$1.id] ?? 0) }
    }
}
