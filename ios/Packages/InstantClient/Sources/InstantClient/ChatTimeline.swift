import Foundation

/// Where a message this client sends is (contracts/timeline.md, Entry).
public enum TimelinePhase: String, Sendable { case sending, sent, failed }

/// One change of a message this client sends: the tap, the receipt, a failure or a retry.
public struct TimelineSend<Local: Equatable>: Equatable {
    public var clientId: String
    public var phase: TimelinePhase
    /// The server accepted the send and its run is going: the reply's place is directly after the message.
    /// Only a `sent` send gets that place, so a send that fails never has one to give back.
    public var wantsReply: Bool
    public var local: Local
    public var serverMessageId: String?
    public var sequence: Int?
    public var submissionId: String?
    public var replyMessageId: String?
    public var shownAt: String?

    public init(clientId: String, phase: TimelinePhase, wantsReply: Bool, local: Local, serverMessageId: String? = nil, sequence: Int? = nil,
                submissionId: String? = nil, replyMessageId: String? = nil, shownAt: String? = nil) {
        self.clientId = clientId; self.phase = phase; self.wantsReply = wantsReply; self.local = local
        self.serverMessageId = serverMessageId; self.sequence = sequence; self.submissionId = submissionId
        self.replyMessageId = replyMessageId; self.shownAt = shownAt
    }
}

/// A server copy of a message, as a read, the device record or a stream gave it.
public struct TimelineRow: Equatable, Sendable {
    public var message: StoreMessage
    /// The sequence is the server's. A stream that names a message no read has shown yet has none.
    public var placed: Bool
    /// The run that writes this reply, when the client knows it.
    public var submissionId: String?
    /// A message whose run may end with nothing to show (contracts/timeline.md, rule 10). It follows from
    /// the message, so no caller can leave it out.
    public var quiet: Bool

    public init(_ message: StoreMessage, placed: Bool = true, submissionId: String? = nil) {
        self.message = message; self.placed = placed; self.submissionId = submissionId
        quiet = message.startsQuietRun
    }
}

/// One row of the message list (contracts/timeline.md, Entry).
public struct TimelineEntry<Local: Equatable>: Equatable, Identifiable {
    public enum Kind: Sendable { case message, reply }
    public let key: String
    public let kind: Kind
    public fileprivate(set) var server: StoreMessage?
    public fileprivate(set) var sequence: Int?
    public fileprivate(set) var local: Local?
    /// A message: its own client id. A reply: the client id of the own message it answers.
    public fileprivate(set) var clientId: String?
    public fileprivate(set) var phase: TimelinePhase?
    public fileprivate(set) var submissionId: String?
    public fileprivate(set) var open = false
    public fileprivate(set) var shownAt: String?
    fileprivate var asked = false
    fileprivate var quiet = false

    public var id: String { key }
    /// The row has something to draw besides the activity line.
    public var shows: Bool { server?.isListed == true || (kind == .message && local != nil) }

    fileprivate init(key: String, kind: Kind) { self.key = key; self.kind = kind }
    fileprivate var unplacedSend: Bool { kind == .message && clientId != nil && sequence == nil }
    fileprivate var ended: Bool { server.map { $0.isTerminal && $0.isListed } == true }
}

/// contracts/timeline.md: one conversation's rows, their order and how each one changes. No I/O:
/// the client reports what the stores and streams did, and draws `entries` one to one.
public struct ChatTimeline<Local: Equatable> {
    public private(set) var entries: [TimelineEntry<Local>] = []
    private var active: Set<String> = []
    private var gone: Set<String> = []
    private var positions: [String: Int] = [:]
    private var stale = false
    /// Server message id to the key of the entry that shows it, also before the copy arrives.
    private var servers: [String: String] = [:]
    /// Client id to key, for a send whose server copy came first under its own id.
    private var aliases: [String: String] = [:]
    /// Reply entries without a server copy.
    private var waiting: Set<String> = []

    public init() {}

    public static func replyKey(_ clientId: String) -> String { "reply:" + clientId }

    public mutating func send(_ send: TimelineSend<Local>) {
        var found = own(send.clientId)
        if found == nil, let id = send.serverMessageId, let key = servers[id], let index = index(key), entries[index].kind == .message,
           entries[index].clientId == nil {
            aliases[send.clientId] = key
            found = index
        }
        if let index = found, send.phase == .sending, entries[index].phase == .failed, entries[index].server == nil, entries[index].sequence == nil {
            found = moveToEnd(index)
        }
        if found == nil {
            if let id = send.serverMessageId, gone.contains(id) { return }
            guard index(send.clientId) == nil else { return }
            var entry = TimelineEntry<Local>(key: send.clientId, kind: .message)
            entry.shownAt = send.shownAt
            entry.sequence = send.sequence
            let position = send.sequence == nil ? entries.count : place(send.sequence)
            insert(entry, at: position)
            found = position
        }
        guard let index = found else { return }
        entries[index].clientId = send.clientId
        entries[index].local = send.local
        if entries[index].server != nil { entries[index].phase = .sent } else if entries[index].phase != .sent { entries[index].phase = send.phase }
        if entries[index].shownAt == nil { entries[index].shownAt = send.shownAt }
        if let run = send.submissionId { entries[index].submissionId = run }
        if entries[index].sequence == nil { entries[index].sequence = send.sequence }
        if let id = send.serverMessageId, entries[index].server == nil, servers[id] == nil, !gone.contains(id) { servers[id] = entries[index].key }
        slot(of: index, send)
    }

    /// The copies that have an entry are applied before the new ones, so an entry that was not placed
    /// gets its sequence before a new row is placed around it (contracts/timeline.md, rule 3).
    public mutating func rows(_ rows: [TimelineRow]) {
        let ordered = rows.enumerated().sorted { ($0.element.message.sequence, $0.offset) < ($1.element.message.sequence, $1.offset) }
        var new: [TimelineRow] = []
        for (_, row) in ordered where !gone.contains(row.message.id) {
            if let index = find(row) { update(index, row) } else { new.append(row) }
        }
        for row in new {
            if let index = find(row) { update(index, row) } else { add(row) }
        }
    }

    public mutating func runs(_ active: Set<String>) {
        guard active != self.active else { return }
        self.active = active
        for index in entries.indices where entries[index].kind == .reply && !entries[index].open { refresh(index) }
    }

    public mutating func settle() {
        var removed: Set<String> = []
        for index in entries.indices where entries[index].kind == .reply && entries[index].open {
            let entry = entries[index]
            if let run = entry.submissionId, active.contains(run) { continue }
            if entry.shows { entries[index].open = false } else { removed.insert(entry.key) }
        }
        drop(removed)
    }

    public mutating func delivered(_ clientId: String) {
        guard let index = own(clientId), entries[index].server != nil else { return }
        entries[index].local = nil
        entries[index].phase = .sent
    }

    public mutating func discard(_ clientId: String) {
        guard let index = own(clientId), entries[index].server == nil else { return }
        var removed: Set<String> = [entries[index].key]
        if let slot = unusedSlot(after: index, clientId) { removed.insert(entries[slot].key) }
        drop(removed)
    }

    public mutating func remove(_ ids: Set<String>) {
        gone.formUnion(ids)
        var removed: Set<String> = []
        for id in ids {
            guard let key = servers[id], let index = index(key) else { continue }
            removed.insert(key)
            if let client = entries[index].clientId, entries[index].kind == .message, let slot = unusedSlot(after: index, client) {
                removed.insert(entries[slot].key)
            }
        }
        drop(removed)
    }

    public mutating func reset() { self = ChatTimeline() }

    /// contracts/timeline.md, rule 2: the reply slot comes with the receipt and no send takes it back.
    private mutating func slot(of index: Int, _ send: TimelineSend<Local>) {
        guard send.wantsReply, send.phase == .sent else { return }
        let next = index + 1
        if !entries[index].asked {
            entries[index].asked = true
            if next < entries.count, entries[next].kind == .reply, entries[next].clientId == nil,
               answers(entries[next], entries[index], run: send.submissionId) {
                entries[next].clientId = send.clientId
            } else {
                var slot = TimelineEntry<Local>(key: Self.replyKey(send.clientId), kind: .reply)
                slot.clientId = send.clientId
                slot.open = true
                slot.shownAt = send.shownAt
                guard self.index(slot.key) == nil else { return }
                insert(slot, at: next)
                waiting.insert(slot.key)
            }
        }
        guard next < entries.count, entries[next].kind == .reply, entries[next].clientId == send.clientId else { return }
        if entries[next].submissionId == nil { entries[next].submissionId = send.submissionId }
        if let reply = send.replyMessageId, entries[next].server == nil, servers[reply] == nil, !gone.contains(reply) { servers[reply] = entries[next].key }
        refresh(next)
    }

    private func answers(_ reply: TimelineEntry<Local>, _ question: TimelineEntry<Local>, run: String?) -> Bool {
        guard reply.server?.taskResult == nil else { return false }
        if let run, reply.submissionId == run { return true }
        guard let asked = question.sequence, let sequence = reply.sequence else { return false }
        return sequence == asked + 1
    }

    private func unusedSlot(after index: Int, _ clientId: String) -> Int? {
        let next = index + 1
        guard next < entries.count, entries[next].kind == .reply, entries[next].clientId == clientId,
              entries[next].server == nil, entries[next].submissionId == nil else { return nil }
        return next
    }

    private mutating func find(_ row: TimelineRow) -> Int? {
        let message = row.message
        if let key = servers[message.id], let index = index(key) { return index }
        guard message.taskResult == nil else { return nil }
        guard message.role == "assistant" else {
            guard let client = message.clientMessageId, let index = own(client), entries[index].kind == .message,
                  entries[index].server == nil else { return nil }
            return index
        }
        for key in waiting {
            guard let index = index(key), entries[index].server == nil else { continue }
            if let run = row.submissionId, entries[index].submissionId == run { return index }
            guard row.placed, index > 0, entries[index - 1].kind == .message, entries[index - 1].clientId == entries[index].clientId,
                  let asked = entries[index - 1].sequence, asked + 1 == message.sequence else { continue }
            return index
        }
        return nil
    }

    private mutating func update(_ index: Int, _ row: TimelineRow) {
        if entries[index].server == row.message, !row.placed || entries[index].sequence != nil,
           row.submissionId == nil || row.submissionId == entries[index].submissionId { return }
        entries[index].server = entries[index].server.map { Self.forward($0, row.message) } ?? row.message
        if row.placed, entries[index].sequence == nil { entries[index].sequence = row.message.sequence }
        if entries[index].kind == .reply, let run = row.submissionId { entries[index].submissionId = run }
        if entries[index].kind == .message, entries[index].clientId != nil { entries[index].phase = .sent }
        if entries[index].kind == .message, row.quiet { entries[index].quiet = true }
        servers[row.message.id] = entries[index].key
        waiting.remove(entries[index].key)
        refresh(index)
    }

    private mutating func add(_ row: TimelineRow) {
        let message = row.message
        let reply = message.role == "assistant"
        let running = reply && !message.isTerminal && row.submissionId.map(active.contains) == true
        guard message.isListed || (running && !answersQuiet(row)) else { return }
        let question = reply ? asker(of: row.submissionId) : nil
        let asking = question.flatMap { entries[$0].clientId }
        var key = message.id
        if let asking { key = Self.replyKey(asking) }
        else if !reply, let client = message.clientMessageId, index(client) == nil { key = client }
        guard index(key) == nil else { return }
        var entry = TimelineEntry<Local>(key: key, kind: reply ? .reply : .message)
        entry.server = message
        entry.sequence = row.placed ? message.sequence : nil
        entry.submissionId = reply ? row.submissionId : nil
        entry.open = running
        entry.quiet = !reply && row.quiet
        entry.shownAt = message.createdAt
        if let question, let asking {
            entry.clientId = asking
            entries[question].asked = true
            insert(entry, at: question + 1)
        } else {
            insert(entry, at: place(entry.sequence))
        }
        servers[message.id] = key
    }

    /// contracts/timeline.md, rule 3: the reader's own message that started this run and has no reply entry yet.
    private func asker(of run: String?) -> Int? {
        guard let run else { return nil }
        return entries.firstIndex { $0.kind == .message && $0.clientId != nil && $0.submissionId == run && !$0.asked }
    }

    /// contracts/timeline.md, rule 10: the reply to a message that may get no answer has no row before
    /// its first content, so a run that stays quiet draws nothing and has nothing to take back.
    private func answersQuiet(_ row: TimelineRow) -> Bool {
        guard row.placed else { return false }
        return entries.contains { $0.kind == .message && $0.quiet && $0.sequence == row.message.sequence - 1 }
    }

    /// After the last entry the server placed at or before `sequence`, and after the reply slot that
    /// belongs to it; always above the reader's own sends that the server has not placed. A placed
    /// row also goes above a reply that only a stream has named: a read that had that reply's place
    /// would carry the reply too.
    private func place(_ sequence: Int?) -> Int {
        var position = entries.count
        while position > 0 {
            if let known = entries[position - 1].sequence, sequence.map({ known <= $0 }) ?? true { break }
            position -= 1
        }
        while position < entries.count, entries[position].sequence == nil, !entries[position].unplacedSend,
              sequence == nil || entries[position].clientId != nil { position += 1 }
        return position
    }

    private mutating func refresh(_ index: Int) {
        guard entries[index].kind == .reply else { return }
        if entries[index].ended { entries[index].open = false }
        else if let run = entries[index].submissionId, active.contains(run) { entries[index].open = true }
    }

    /// contracts/timeline.md, rule 4: a copy with less than the row shows does not replace it.
    static func forward(_ old: StoreMessage, _ new: StoreMessage) -> StoreMessage {
        guard new.role == "assistant" else {
            var next = new
            if next.clientMessageId == nil { next.clientMessageId = old.clientMessageId }
            guard !new.bodyUnavailable else { return next }
            if next.text.isEmpty { next.text = old.text }
            if next.files.isEmpty { next.files = old.files }
            if next.sticker == nil { next.sticker = old.sticker }
            if next.driveFile == nil { next.driveFile = old.driveFile }
            if next.voiceNote == nil { next.voiceNote = old.voiceNote }
            if next.miniGameMessage == nil && next.id == old.id { next.miniGameMessage = old.miniGameMessage }
            return next
        }
        if new.bodyUnavailable { return new }
        if new.isTerminal { return new.status != "completed" || new.isListed || !old.isListed ? new : old }
        if old.isTerminal { return old }
        return new.text.count >= old.text.count ? new : old
    }

    private mutating func own(_ clientId: String) -> Int? {
        guard let index = index(aliases[clientId] ?? clientId), entries[index].kind == .message else { return nil }
        return index
    }

    private mutating func index(_ key: String) -> Int? {
        if stale {
            positions = Dictionary(entries.enumerated().map { ($0.element.key, $0.offset) }, uniquingKeysWith: { first, _ in first })
            assert(positions.count == entries.count, "two Timeline entries have one key")
            stale = false
        }
        return positions[key]
    }

    private mutating func moveToEnd(_ index: Int) -> Int {
        guard index != entries.count - 1 else { return index }
        entries.append(entries.remove(at: index))
        stale = true
        return entries.count - 1
    }

    private mutating func insert(_ entry: TimelineEntry<Local>, at position: Int) {
        if position == entries.count, !stale { positions[entry.key] = position } else { stale = true }
        entries.insert(entry, at: position)
    }

    private mutating func drop(_ keys: Set<String>) {
        guard !keys.isEmpty else { return }
        entries.removeAll { keys.contains($0.key) }
        servers = servers.filter { !keys.contains($0.value) }
        aliases = aliases.filter { !keys.contains($0.value) }
        waiting.subtract(keys)
        stale = true
    }
}

extension TimelineSend: Sendable where Local: Sendable {}
extension TimelineEntry: Sendable where Local: Sendable {}
extension ChatTimeline: Sendable where Local: Sendable {}
