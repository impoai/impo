import SwiftUI
import InstantClient
import UserNotifications

@MainActor @Observable
final class ReadStateModel {
    /// The open space's last state the server returned, with this device's own reads applied; nil until read or
    /// without a live account.
    private(set) var state: ReadState?
    /// Every space's unread, Personal first (contracts/read-state.md, Spaces). It belongs to the signed-in account, not
    /// to the open space: a switch keeps it until the new space's read answers, and another account never sees it.
    var spaces: [SpaceReadState] {
        guard sessionsHeld else { return listedSpaces }
        let counts = self.marks
        return listedSpaces.map { space in
            var counted = space
            counted.chatUnread = counts.space(space.ownerId)
            return counted
        }
    }
    private var listedSpaces: [SpaceReadState] = []
    /// The app icon badge: unread chat in every space; Today never counts in it (contracts/read-state.md, App badge).
    var appBadge: Int? { sessionsHeld ? marks.total : listedBadge }
    private var listedBadge: Int?
    private var sessionsHeld = false
    var marks: ReadMarks { ReadStateRules.marks(sessions: Array(sessions.values), spaces: listedSpaces, open: owner) }
    /// Sets the icon badge; replaced in tests.
    @ObservationIgnored var badge: (Int) -> Void = { AppBadge.set($0) }
    var mainChatUnread: Bool { mainChatCount > 0 }
    /// The Main Chat entry's count: its session's unread items. Until the open space's read answers after a switch,
    /// its listed session from the last lists (contracts/read-state.md, Spaces, Switching).
    var mainChatCount: Int { marks.mainChat }
    private(set) var sessions: [String: SessionReadState] = [:]
    private(set) var sessionsRead = false
    @ObservationIgnored var debounce: Duration = .seconds(1)
    @ObservationIgnored var sessionRead: ((String) -> Void)?
    @ObservationIgnored var refreshed: (([SessionReadState]) -> Void)?
    /// The Today entry's dot. Until the open space's read answers after a switch, that space's `todayNew` from the last
    /// list of spaces.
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
    @ObservationIgnored private var writes: [String: SessionWrite] = [:]

    private struct SessionWrite {
        let task: Task<Void, Never>
        let sequence: Int
        let before: SessionBefore
    }

    private struct SessionBefore {
        let session: SessionReadState?
        let cursor: Int?
        let mainChat: MainChatReadState?
    }
    /// Push, history reads and change notices all read; only the newest started answer is applied.
    @ObservationIgnored private var order = ResponseOrder()
    /// The one `GET /read-state` in flight (contracts/read-state.md, Refresh, One read at a time), and whether another
    /// refresh asked for a read while it ran: it then runs once more after the answer.
    @ObservationIgnored private var reading: (id: UUID, task: Task<Void, Never>)?
    @ObservationIgnored private var readAgain = false
    /// Told the data version of each applied read (contracts/sync.md, Stale answers).
    @ObservationIgnored var applied: ((Int?) -> Void)?

    /// `scope` is the open space of `account` (`AppModel.listeningScope`); `owner` names that space (nil is Personal).
    /// Another space drops its state; another account (or none) also drops `spaces` and the badge.
    func configure(scope: String?, account: String?, owner: String?, client: InstantClient?) {
        if account != self.account {
            self.account = account; listedSpaces = []; listedBadge = nil; sessionsHeld = false
            accountRevision = UUID()
            for write in writes.values { write.task.cancel() }
            writes = [:]; cursors = [:]; sessions = [:]; sessionsRead = false
        }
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
        sessionId.flatMap { sessions[$0.lowercased()] }
    }

    func position(of sessionId: String?) -> MainChatReadState? {
        guard sessionsRead, let sessionId else { return nil }
        let key = sessionId.lowercased(), entry = sessions[key]
        return MainChatReadState(conversationId: sessionId, lastReadSequence: entry?.lastReadSeq ?? cursors[key] ?? 0, hasUnread: entry?.unread ?? false)
    }

    var sessionsByTask: [String: SessionReadState] {
        sessions.values.reduce(into: [:]) { byTask, session in
            if let task = session.taskId?.lowercased() { byTask[task] = session }
        }
    }

    func knownCursor(_ sessionId: String) -> Int? { cursors[sessionId.lowercased()] }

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
        applied?(version)
        mergeSessions(fresh.sessions)
        // Positions only move forward: an answer read before this device's own write landed keeps the known state.
        let mainChat = ReadStateRules.mergeMainChat(known: state?.mainChat, fresh: fresh.mainChat)
        let today = ReadStateRules.mergeToday(known: state?.today, fresh: fresh.today)
        state = ReadState(mainChat: mainChat, today: today)
        var list = fresh.spaces
        if today != fresh.today { list = ReadStateRules.updating(list, owner: owner, todayNew: today.hasUnread) }
        listedSpaces = list
        if let conversationId = mainChat.conversationId {
            let key = conversationId.lowercased()
            cursors[key] = max(cursors[key] ?? 0, mainChat.lastReadSequence)
        }
        listedBadge = fresh.appBadge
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
            if let merged = ReadStateRules.mergeSession(held: held, known: cursors[key], fresh: answer) { next[key] = merged }
            if let answer { cursors[key] = max(cursors[key] ?? 0, answer.lastReadSeq) }
        }
        if sessions != next { sessions = next }
    }

    func readMainChat(sequence: Int, messages: [ChatMessage], othersCount: Bool = false) {
        guard let conversationId = state?.mainChat.conversationId else { return }
        read(session: conversationId, sequence: sequence, messages: messages, othersCount: othersCount)
    }

    func read(session sessionId: String, sequence: Int, messages: [ChatMessage], othersCount: Bool = true) {
        let key = sessionId.lowercased()
        guard let client, let target = ReadStateRules.cursorWrite(requested: sequence, known: cursors[key]) else { return }
        let held = sessions[key], waiting = writes[key]
        let before = waiting?.before ?? SessionBefore(session: held, cursor: cursors[key], mainChat: mainChat(key))
        let remaining = ReadStateRules.chatUnreadCount(messages.map { ($0.unreadRole(othersCount: othersCount), $0.sequence, $0.status) }, lastRead: target)
        let next = ReadStateRules.sessionAfterRead(held, sessionId: sessionId, sequence: target, remaining: remaining,
                                                   place: mainChat(key) != nil ? .mainChat : .conversation)
        cursors[key] = target
        setSession(key, next, cursor: target)
        if (held?.unreadCount ?? 0) != (next?.unreadCount ?? 0) { publishBadge() }
        if next == nil { sessionRead?(sessionId) }
        waiting?.task.cancel()
        let token = accountRevision, wait = debounce, restore = before
        let task = Task { [weak self] in
            do { try await Task.sleep(for: wait) } catch { return }
            let sent = try? await client.readSession(sessionId: sessionId, seq: target)
            guard let self, token == accountRevision, !Task.isCancelled, writes[key]?.sequence == target else { return }
            writes[key] = nil
            if let sent {
                cursors[key] = max(cursors[key] ?? 0, sent.lastReadSeq)
                listedBadge = max(0, sent.appBadge)
                publishBadge()
            } else if cursors[key] == target {
                cursors[key] = restore.cursor
                setSession(key, restore.session, mainChat: restore.mainChat)
                publishBadge()
            }
        }
        writes[key] = SessionWrite(task: task, sequence: target, before: restore)
    }

    private func mainChat(_ key: String) -> MainChatReadState? {
        guard let chat = state?.mainChat, chat.conversationId?.lowercased() == key else { return nil }
        return chat
    }

    private func setSession(_ key: String, _ session: SessionReadState?, cursor: Int? = nil, mainChat restored: MainChatReadState? = nil) {
        if sessions[key] != session { sessions[key] = session }
        guard var chat = mainChat(key) else { return }
        if let restored { chat = restored } else if let cursor {
            chat.lastReadSequence = max(chat.lastReadSequence, cursor)
            chat.hasUnread = session?.unread ?? false
        } else { return }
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
            // The answer is the position after the write. The badge counts chat only, so a Today read never moves it;
            // the answer's badge is still the newest value the server had.
            setToday(ReadStateRules.mergeToday(known: known, fresh: sent.today))
            if let badge = sent.appBadge.map({ max(0, $0) }), badge != listedBadge {
                listedBadge = badge
                if !sessionsHeld { publishBadge() }
            }
        }
    }

    /// The open space's Today as this device knows it, with its entry's dot in `spaces`.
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

struct SidebarButton: View {
    @Environment(AppModel.self) private var model
    let id: String
    let action: () -> Void

    var body: some View {
        let count = model.sidebarOpen ? 0 : model.readState.marks.sidebar
        CircleButton(symbol: "menu", label: ReadStateRules.countLabel("Open sidebar", count: count), action: action)
            .accessibilityIdentifier(id)
            .overlay(alignment: .topTrailing) {
                if let text = ReadStateRules.badgeText(count: count) {
                    UnreadBadge(text: text).offset(x: 3, y: -3).allowsHitTesting(false).accessibilityIdentifier("\(id).unread")
                }
            }
    }
}

/// A session row's count (contracts/read-state.md, Session list). It overlays the row, so it never moves it.
struct SessionUnreadMark: View {
    let session: SessionReadState?

    var body: some View {
        switch ReadStateRules.sessionMark(session) {
        case .none: EmptyView()
        case .count(let text): UnreadBadge(text: text)
        }
    }
}

/// A dot mark: a small red dot without a number, always new Today posts (contracts/read-state.md, Unread marks).
struct UnreadDot: View {
    var body: some View {
        Circle().fill(InstantStyle.unreadRed).frame(width: 8, height: 8)
            .overlay(Circle().strokeBorder(InstantStyle.paper, lineWidth: 1.5))
            .accessibilityHidden(true)
    }
}
