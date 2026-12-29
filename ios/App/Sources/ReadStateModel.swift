import SwiftUI
import InstantClient
import UserNotifications

@MainActor @Observable
final class ReadStateModel {
    /// The open space's last state the server returned, with this device's own reads applied; nil until read or
    /// without a live account.
    private(set) var state: ReadState?
    private var localMainChats: [MessageSyncSpace]?
    private var pendingLocalReads: [String: (sequence: Int, remaining: Int, newest: Int)] = [:]
    private var pending: [String: Int] = [:]
    @ObservationIgnored var defaults: UserDefaults = .standard
    var mainChat: MainChatReadState? {
        guard let localMainChats else { return state?.mainChat }
        let space = localMainChats.first { owner == nil ? $0.kind == "personal" : $0.ownerId == owner }
        return space.map { MainChatReadState(conversationId: $0.conversationId, lastReadSequence: localCursor($0), hasUnread: localCount($0) > 0) }
    }
    /// Every space's unread, Personal first (contracts/read-state.md, Spaces). It belongs to the signed-in account, not
    /// to the open space: a switch keeps it until the new space's read answers, and another account never sees it.
    var spaces: [SpaceReadState] {
        let counts = self.marks
        return visibleSpaces.map { space in
            var counted = space
            counted.chatUnread = counts.space(space.ownerId)
            counted.mentioned = space.mentioned && counted.chatUnread > 0
            return counted
        }
    }
    private var visibleSpaces: [SpaceReadState] {
        guard let localMainChats else { return listedSpaces.map { muting($0) } }
        return localMainChats.map { local in
            muting(listedSpaces.first { $0.ownerId == local.ownerId } ?? SpaceReadState(ownerId: local.ownerId))
        }
    }
    private var mutes: [String: Bool] = [:]
    private func muting(_ space: SpaceReadState) -> SpaceReadState {
        var shown = space
        shown.todayNew = false
        if let muted = mutes[space.ownerId.lowercased()] { shown.muted = muted }
        return shown
    }
    func isMuted(_ owner: String?) -> Bool {
        guard let key = owner?.lowercased() else { return false }
        return mutes[key] ?? listedSpaces.first { $0.ownerId.lowercased() == key }?.muted ?? false
    }
    func showMuted(_ owner: String, _ muted: Bool?) {
        mutes[owner.lowercased()] = muted
        publishBadge()
    }
    private var listedSpaces: [SpaceReadState] = []
    /// The app icon badge: unread chat in every space; Today never counts in it (contracts/read-state.md, App badge).
    var appBadge: Int? { sessionsHeld || localMainChats != nil ? marks.total : nil }
    private var sessionsHeld = false
    var marks: ReadMarks { ReadStateRules.marks(sessions: projectedSessions, spaces: visibleSpaces, open: owner) }
    private var projectedSessions: [SessionReadState] {
        guard let localMainChats else { return sessions.values.filter { $0.place == .mainChat } }
        return localMainChats.compactMap { space in
            guard let id = space.conversationId else { return nil }
            let count = localCount(space)
            guard count > 0 else { return nil }
            return SessionReadState(sessionId: id, ownerId: space.ownerId, place: .mainChat, lastReadSeq: localCursor(space), unreadCount: count)
        }
    }

    private func localCursor(_ space: MessageSyncSpace) -> Int {
        max(space.lastReadSequence, space.conversationId.flatMap { cursors[$0.lowercased()] } ?? 0)
    }

    private func localCount(_ space: MessageSyncSpace) -> Int {
        guard let key = space.conversationId?.lowercased() else { return space.unreadCount }
        if let local = pendingLocalReads[key], local.sequence > space.lastReadSequence {
            guard let newest = space.newestUnreadSequence, newest > local.newest else { return local.remaining }
            return ReadStateRules.pendingCount(lastRead: space.lastReadSequence, unreadCount: space.unreadCount,
                                               newestUnread: newest, pending: local.sequence)
        }
        return ReadStateRules.pendingCount(lastRead: space.lastReadSequence, unreadCount: space.unreadCount,
                                           newestUnread: space.newestUnreadSequence, pending: pending[key])
    }

    func newestUnread(of sessionId: String?) -> Int? {
        guard let key = sessionId?.lowercased() else { return nil }
        let local = localMainChats?.first { $0.conversationId?.lowercased() == key }?.newestUnreadSequence
        let listed = sessions[key]?.newestUnreadSeq
        return [local, listed].compactMap { $0 }.max()
    }

    func useMainChatInventory(_ spaces: [MessageSyncSpace]?) {
        guard localMainChats != spaces else { return }
        if let spaces {
            for previous in localMainChats ?? [] where !spaces.contains(where: {
                $0.ownerId == previous.ownerId && $0.membershipId == previous.membershipId && $0.conversationId == previous.conversationId
            }) {
                guard let key = previous.conversationId?.lowercased() else { continue }
                writes.removeValue(forKey: key)?.cancel()
                sessions[key] = nil
                cursors[key] = nil
                pendingLocalReads[key] = nil
                if pending.removeValue(forKey: key) != nil { savePending() }
            }
        }
        localMainChats = spaces
        for space in spaces ?? [] {
            if let key = space.conversationId?.lowercased() {
                cursors[key] = max(cursors[key] ?? 0, space.lastReadSequence)
                if let pending = pendingLocalReads[key], space.lastReadSequence >= pending.sequence { pendingLocalReads[key] = nil }
            }
        }
        reads += 1
        publishBadge()
    }
    /// Sets the icon badge; replaced in tests.
    @ObservationIgnored var badge: (Int) -> Void = { AppBadge.set($0) }
    var mainChatUnread: Bool { mainChatCount > 0 }
    /// The Main Chat entry's count: its session's unread items. Until the open space's read answers after a switch,
    /// its listed session from the last lists (contracts/read-state.md, Spaces, Switching).
    var mainChatCount: Int { marks.mainChat }
    private(set) var sessions: [String: SessionReadState] = [:]
    private(set) var sessionsRead = false
    @ObservationIgnored var sessionRead: ((String) -> Void)?
    @ObservationIgnored var mainChatRead: (() -> Void)?
    @ObservationIgnored var refreshed: (([SessionReadState]) -> Void)?
    var todayUnread: Bool { state?.today.hasUnread ?? ReadStateRules.space(listedSpaces, owner: owner)?.todayNew ?? false }
    /// Counts successful reads from the server, so a screen can take its position from a fresh one.
    private(set) var reads = 0
    /// The open space (nil is Personal), whose entry in `spaces` follows this device's own reads. Observed: the marks
    /// derived from `spaces` before the space's own read answers follow it.
    private(set) var owner: String?
    @ObservationIgnored private var client: InstantClient?
    @ObservationIgnored private var scope: String?
    @ObservationIgnored private var account: String?
    @ObservationIgnored private var revision = UUID()
    @ObservationIgnored private var accountRevision = UUID()
    @ObservationIgnored private var cursors: [String: Int] = [:]
    @ObservationIgnored private var writes: [String: Task<Void, Never>] = [:]
    /// Push, history reads and change notices all read; only the newest started answer is applied.
    @ObservationIgnored private var order = ResponseOrder()
    /// The one `GET /read-state` in flight (contracts/read-state.md, Refresh, One read at a time), and whether another
    /// refresh asked for a read while it ran: it then runs once more after the answer.
    @ObservationIgnored private var reading: (id: UUID, task: Task<Void, Never>)?
    @ObservationIgnored private var readAgain = false
    /// Told the data version of each applied read (contracts/sync.md, Stale answers).
    @ObservationIgnored var applied: ((Int?, [SpaceReadState]) -> Void)?

    /// `scope` is the open space of `account` (`AppModel.listeningScope`); `owner` names that space (nil is Personal).
    /// Another space drops its state; another account (or none) also drops `spaces` and the badge.
    func configure(scope: String?, account: String?, owner: String?, client: InstantClient?) {
        if account != self.account {
            self.account = account; listedSpaces = []; sessionsHeld = false
            localMainChats = nil
            mutes = [:]
            pendingLocalReads = [:]
            accountRevision = UUID()
            for write in writes.values { write.cancel() }
            writes = [:]; cursors = [:]; sessions = [:]; sessionsRead = false
            pending = account.flatMap { defaults.dictionary(forKey: Self.pendingKey($0)) as? [String: Int] } ?? [:]
            for (key, sequence) in pending { cursors[key] = max(cursors[key] ?? 0, sequence) }
        }
        defer { if client != nil { sendPending() } }
        guard scope != self.scope else { self.client = client; if self.owner != owner { self.owner = owner }; return }
        self.scope = scope; self.owner = owner; self.client = client; revision = UUID()
        // The open space's own state goes; its marks show from the kept `spaces` and `sessions` until the new space's
        // read answers (`mainChatCount`, `todayUnread`), so a switch never blanks them. A read still running for the
        // space before answers too late to apply and no longer holds back the new space's read.
        state = nil
        reading = nil; readAgain = false
    }

    func suspend() {
        if sessionsRead { sessionsRead = false }
    }

    func session(_ sessionId: String?) -> SessionReadState? {
        guard let sessionId else { return nil }
        if let spaces = localMainChats, spaces.contains(where: { $0.conversationId == sessionId }) {
            return projectedSessions.first { $0.sessionId == sessionId }
        }
        return sessions[sessionId.lowercased()]
    }

    func position(of sessionId: String?) -> MainChatReadState? {
        guard let sessionId else { return nil }
        if let space = localMainChats?.first(where: { $0.conversationId == sessionId }) {
            return MainChatReadState(conversationId: sessionId, lastReadSequence: localCursor(space), hasUnread: localCount(space) > 0)
        }
        guard sessionsRead else { return nil }
        let key = sessionId.lowercased(), entry = sessions[key]
        return MainChatReadState(conversationId: sessionId, lastReadSequence: entry?.lastReadSeq ?? cursors[key] ?? 0, hasUnread: entry?.unread ?? false)
    }

    var sessionsByTask: [String: SessionReadState] {
        sessions.values.reduce(into: [:]) { byTask, session in
            if let task = session.taskId?.lowercased() { byTask[task] = session }
        }
    }

    func knownCursor(_ sessionId: String) -> Int? { cursors[sessionId.lowercased()] }

    func pendingRead(_ sessionId: String) -> Int? { pending[sessionId.lowercased()] }

    func follows(_ sessionId: String) -> Bool? {
        guard sessionsRead else { return nil }
        let key = sessionId.lowercased()
        return cursors[key] != nil || sessions[key] != nil
    }

    func follow(session sessionId: String, sequence: Int, messages: [ChatMessage]) {
        guard follows(sessionId) == false else { return }
        read(session: sessionId, sequence: sequence, messages: messages)
    }

    func moved(_ change: SessionReadChange) {
        guard let sequence = change.lastReadSeq else { return }
        let key = change.sessionId.lowercased()
        if let known = cursors[key], sequence > known {
            cursors[key] = sequence
            if var held = sessions[key], held.lastReadSeq < sequence { held.lastReadSeq = sequence; sessions[key] = held }
            if var chat = mainChat(key), chat.lastReadSequence < sequence { chat.lastReadSequence = sequence; state?.mainChat = chat }
        }
        sessionRead?(change.sessionId)
    }

    /// Reads the account's state. A failed read keeps the last known state. One read runs at a time: a refresh while
    /// one is in flight waits for it and has it run once more after its answer, so a switch, the stream's first
    /// `version` event and the end of a history read cost one or two reads, not four.
    func refresh() async {
        sendPending()
        if let reading { readAgain = true; await reading.task.value; return }
        let id = UUID()
        let task = Task { [weak self] in
            while true {
                guard let self, self.reading?.id == id else { return }
                self.readAgain = false
                await self.readOnce()
                guard self.readAgain else { break }
            }
            if let self, self.reading?.id == id { self.reading = nil }
        }
        reading = (id, task)
        await task.value
    }

    private func readOnce() async {
        guard let client else { return }
        let token = revision, ticket = order.start()
        guard let (fresh, version) = try? await DataVersion.read({ try await client.readState() }), token == revision, order.accept(ticket) else { return }
        applied?(version, fresh.spaces)
        mergeSessions(fresh.sessions)
        // Positions only move forward: an answer read before this device's own write landed keeps the known state.
        var mainChat = ReadStateRules.mergeMainChat(known: state?.mainChat, fresh: fresh.mainChat)
        if let key = mainChat.conversationId?.lowercased(), let entry = pending[key], entry > mainChat.lastReadSequence {
            mainChat.lastReadSequence = entry
            mainChat.hasUnread = mainChat.hasUnread && sessions[key] != nil
        }
        let today = ReadStateRules.mergeToday(known: state?.today, fresh: fresh.today)
        state = ReadState(mainChat: mainChat, today: today)
        var list = fresh.spaces
        if today != fresh.today { list = ReadStateRules.updating(list, owner: owner, todayNew: today.hasUnread) }
        listedSpaces = list
        mutes = mutes.filter { key, muted in !list.contains { $0.ownerId.lowercased() == key && $0.muted == muted } }
        if let conversationId = mainChat.conversationId {
            let key = conversationId.lowercased()
            cursors[key] = max(cursors[key] ?? 0, mainChat.lastReadSequence)
        }
        sessionsHeld = true
        publishBadge()
        sessionsRead = true
        reads += 1
        refreshed?(Array(sessions.values))
    }

    private func mergeSessions(_ fresh: [SessionReadState]) {
        let listed = Dictionary(fresh.map { ($0.sessionId.lowercased(), $0) }, uniquingKeysWith: { first, _ in first })
        var next: [String: SessionReadState] = [:]
        for key in Set(listed.keys).union(sessions.keys) {
            let held = sessions[key], answer = listed[key]
            var merged = ReadStateRules.mergeSession(held: held, known: cursors[key], fresh: answer)
            if let answer, let entry = pending[key], entry > answer.lastReadSeq, answer.newestUnreadSeq != nil {
                merged = ReadStateRules.sessionAfterPending(answer, pending: entry)
            }
            if let merged { next[key] = merged }
            if let answer { cursors[key] = max(cursors[key] ?? 0, answer.lastReadSeq) }
        }
        if sessions != next { sessions = next }
    }

    func readMainChat(sequence: Int, messages: [ChatMessage], othersCount: Bool = false) {
        guard let conversationId = mainChat?.conversationId else { return }
        read(session: conversationId, sequence: sequence, messages: messages, othersCount: othersCount)
    }

    func read(session sessionId: String, sequence: Int, messages: [ChatMessage], othersCount: Bool = true) {
        let key = sessionId.lowercased()
        guard client != nil, let target = ReadStateRules.cursorWrite(requested: sequence, known: cursors[key]) else { return }
        let held = sessions[key]
        let remaining = ReadStateRules.chatUnreadCount(messages.map { ($0.unreadRole(othersCount: othersCount), $0.sequence, $0.status) }, lastRead: target)
        let next = ReadStateRules.sessionAfterRead(held, sessionId: sessionId, sequence: target, remaining: remaining,
                                                   place: mainChat(key) != nil ? .mainChat : .conversation)
        if localMainChats?.contains(where: { $0.conversationId?.lowercased() == key }) == true {
            let newest = max(target, newestUnread(of: sessionId) ?? 0, ReadStateRules.newestFinished(messages.map { ($0.sequence, $0.status) }))
            pendingLocalReads[key] = (target, remaining, newest)
        }
        cursors[key] = target
        setSession(key, next, cursor: target)
        if held?.place == .mainChat || next?.place == .mainChat || mainChat(key) != nil { publishBadge() }
        if next == nil { sessionRead?(sessionId) }
        pending[key] = max(pending[key] ?? -1, target)
        savePending()
        send(key)
    }

    private func sendPending() {
        for key in pending.keys { send(key) }
    }

    private func send(_ key: String) {
        guard let client, writes[key] == nil, pending[key] != nil else { return }
        let token = accountRevision
        writes[key] = Task { [weak self] in
            guard let target = self?.pending[key] else { self?.writes[key] = nil; return }
            var answer: SessionReadAnswer?
            var gone = false
            do { answer = try await client.readSession(sessionId: key, seq: target) } catch { gone = Self.gone(error) }
            guard let self, token == accountRevision, !Task.isCancelled else { return }
            writes[key] = nil
            guard answer != nil || gone else { return }
            if let entry = pending[key], entry <= target { pending[key] = nil; savePending() }
            if let answer {
                if answer.lastReadSeq < target, cursors[key] == target { cursors[key] = answer.lastReadSeq }
                else { cursors[key] = max(cursors[key] ?? 0, answer.lastReadSeq) }
                if mainChat(key) != nil {
                    publishBadge()
                    mainChatRead?()
                }
            }
            if pending[key] != nil { send(key) }
        }
    }

    private static func gone(_ error: any Error) -> Bool {
        if let api = error as? InstantAPIError { return api.statusCode == 404 }
        if case InstantClientError.unexpectedHTTPStatus(404)? = error as? InstantClientError { return true }
        return false
    }

    private static func pendingKey(_ account: String) -> String { "impo.pendingReads.\(account)" }

    private func savePending() {
        guard let account else { return }
        if pending.isEmpty { defaults.removeObject(forKey: Self.pendingKey(account)) } else { defaults.set(pending, forKey: Self.pendingKey(account)) }
    }

    private func mainChat(_ key: String) -> MainChatReadState? {
        guard let chat = mainChat, chat.conversationId?.lowercased() == key else { return nil }
        return chat
    }

    private func setSession(_ key: String, _ session: SessionReadState?, cursor: Int) {
        if sessions[key] != session { sessions[key] = session }
        guard var chat = mainChat(key) else { return }
        chat.lastReadSequence = max(chat.lastReadSequence, cursor)
        chat.hasUnread = session?.unread ?? false
        setMainChat(chat)
    }

    /// The newest post of Today was on screen; posts before it are read too. The write belongs to this
    /// model, not to the screen's task: moving the position changes the screen's read target, which
    /// cancels that task, and a write cancelled with it would never reach the server.
    func readToday(_ brief: TodayBrief) {
        guard let client else { return }
        let token = revision, before = state?.today
        if var today = state?.today {
            today.lastReadAt = brief.scheduledAt; today.lastReadBriefId = brief.id; today.hasUnread = false
            setToday(today)
        }
        Task { [weak self] in
            let sent = try? await client.readToday(briefId: brief.id)
            guard let self, token == revision else { return }
            guard let sent else {
                // A failed write must not hold the position ahead of the server: put back what this write replaced.
                if let before, state?.today.lastReadBriefId == brief.id { setToday(before) }
                return
            }
            guard let known = state?.today else { return }
            setToday(ReadStateRules.mergeToday(known: known, fresh: sent.today))
        }
    }

    private func setToday(_ today: TodayReadState) {
        state?.today = today
        listedSpaces = ReadStateRules.updating(listedSpaces, owner: owner, todayNew: today.hasUnread)
    }

    private func publishBadge() {
        if let appBadge { badge(appBadge) }
    }

    private func setMainChat(_ chat: MainChatReadState) {
        state?.mainChat = chat
    }
}

/// The app icon badge. Signing out or switching accounts clears it with the delivered notifications.
enum AppBadge {
    static func set(_ count: Int) {
        UNUserNotificationCenter.current().setBadgeCount(count) { _ in }
    }
}

/// A count mark: unread chat as a small red capsule with a white number, "99+" above 99 (contracts/read-state.md,
/// Unread marks). A count is always unread chat.
struct UnreadBadge: View {
    let text: String
    var body: some View {
        Text(text).font(.system(size: 11, weight: .semibold).monospacedDigit()).foregroundStyle(.white)
            .lineLimit(1).fixedSize()
            .padding(.horizontal, 5).frame(minWidth: 17, minHeight: 17)
            .background(Capsule().fill(InstantStyle.unreadRed))
            .overlay(Capsule().strokeBorder(InstantStyle.paper, lineWidth: 1.5))
            .accessibilityHidden(true)
    }
}

struct UnreadDot: View {
    var body: some View {
        Circle().fill(InstantStyle.unreadRed).frame(width: 8, height: 8)
            .overlay(Circle().strokeBorder(InstantStyle.paper, lineWidth: 1.5))
            .accessibilityHidden(true)
    }
}
