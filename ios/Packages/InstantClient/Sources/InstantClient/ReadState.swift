import Foundation

/// How far the account has read Main Chat and Today (contracts/read-state.md).
/// Shared by every device; each position only moves forward.
public struct ReadState: Codable, Equatable, Sendable {
    /// The open space's (`Impo-Owner`) Main Chat and Today.
    public var mainChat: MainChatReadState
    public var today: TodayReadState
    /// Every space the person can open, Personal first, then each Family as `GET /contexts` lists them
    /// (contracts/read-state.md, Spaces). Empty from a server that does not send it.
    public var spaces: [SpaceReadState]
    /// The app icon badge: every followed session's unread count, in every space (contracts/read-state.md, App badge).
    /// Chat only: Today never counts in it.
    public var appBadge: Int
    /// Every session the person follows that has something unread, in every space (contracts/read-state.md, API).
    /// A session that is not listed has nothing unread.
    public var sessions: [SessionReadState]
    public init(mainChat: MainChatReadState, today: TodayReadState, spaces: [SpaceReadState] = [], appBadge: Int = 0,
                sessions: [SessionReadState] = []) {
        self.mainChat = mainChat; self.today = today; self.spaces = spaces
        self.appBadge = max(0, appBadge)
        self.sessions = sessions
    }
    private enum CodingKeys: String, CodingKey { case mainChat, today, spaces, appBadge, sessions }
    public init(from decoder: any Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        mainChat = try c.decode(MainChatReadState.self, forKey: .mainChat)
        today = try c.decode(TodayReadState.self, forKey: .today)
        spaces = try c.decodeIfPresent([SpaceReadState].self, forKey: .spaces) ?? []
        appBadge = max(0, try c.decodeIfPresent(Int.self, forKey: .appBadge) ?? 0)
        sessions = try c.decodeIfPresent([SessionReadState].self, forKey: .sessions) ?? []
    }
}

/// One followed session with something unread for the reading person (contracts/read-state.md, API): a Main
/// Chat, a Conversation, a Trigger run or a gadget's conversation. `sessionId` is the conversation's id.
public struct SessionReadState: Codable, Equatable, Sendable, Identifiable {
    public var sessionId: String
    /// The space that lists the session for this person: their Personal owner or a Group. Nil only in an entry this
    /// device made itself, before the server listed the session.
    public var ownerId: String?
    /// The `taskId` of the `/tasks/:taskId` routes; nil for a Main Chat.
    public var taskId: String?
    /// Which entry leads to the session's row (contracts/read-state.md, API, Marks).
    public var place: SessionPlace
    /// The highest sequence the person has read there.
    public var lastReadSeq: Int
    /// A finished item after `lastReadSeq` that the person did not write.
    public var unread: Bool
    /// How many unread items the session holds for the person, 1…100 (more count as 100), whoever they are addressed
    /// to (contracts/read-state.md, Unread count). The session's row and the Main Chat entry show this number.
    public var unreadCount: Int
    /// The sequence of the session's newest unread item: a read up to it clears the session. Nil from a server before
    /// this field (contracts/read-state.md, API).
    public var newestUnreadSeq: Int?
    public var id: String { sessionId }
    public init(sessionId: String, ownerId: String? = nil, taskId: String? = nil, place: SessionPlace? = nil, lastReadSeq: Int, unread: Bool = true,
                unreadCount: Int? = nil, newestUnreadSeq: Int? = nil) {
        self.sessionId = sessionId; self.ownerId = ownerId; self.taskId = taskId; self.place = place ?? .of(taskId: taskId)
        self.lastReadSeq = lastReadSeq
        self.unread = unread; self.unreadCount = ReadStateRules.sessionCount(unreadCount, unread: unread)
        self.newestUnreadSeq = newestUnreadSeq
    }
    private enum CodingKeys: String, CodingKey { case sessionId, ownerId, taskId, place, lastReadSeq, unread, unreadCount, newestUnreadSeq }
    public init(from decoder: any Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        sessionId = try c.decode(String.self, forKey: .sessionId)
        ownerId = try c.decodeIfPresent(String.self, forKey: .ownerId)
        taskId = try c.decodeIfPresent(String.self, forKey: .taskId)
        place = try c.decodeIfPresent(String.self, forKey: .place).flatMap(SessionPlace.init(rawValue:)) ?? .of(taskId: taskId)
        lastReadSeq = try c.decode(Int.self, forKey: .lastReadSeq)
        unread = try c.decodeIfPresent(Bool.self, forKey: .unread) ?? true
        unreadCount = ReadStateRules.sessionCount(try c.decodeIfPresent(Int.self, forKey: .unreadCount), unread: unread)
        newestUnreadSeq = try c.decodeIfPresent(Int.self, forKey: .newestUnreadSeq)
    }
}

/// Which entry leads to a session's row (contracts/read-state.md, API): its space's Main Chat entry, the Gadgets
/// page, or the sidebar's Conversations.
public enum SessionPlace: String, Codable, Equatable, Sendable {
    case mainChat, gadget, conversation

    /// A session without `place` (from a server before this field): the Main Chat when it has no task, else a
    /// Conversation.
    public static func of(taskId: String?) -> SessionPlace { taskId == nil ? .mainChat : .conversation }
}

/// Every unread count the app shows, the icon badge too, from one function of the sessions this device holds
/// (contracts/read-state.md, Marks). Each session counts in exactly one of `mainChat`, `gadgets`, `conversations`
/// and `otherSpaces`.
public struct ReadMarks: Equatable, Sendable {
    /// The open space's Main Chat: the Main Chat entry's count.
    public var mainChat = 0
    /// The open space's gadget conversations: the Gadgets entry's count.
    public var gadgets = 0
    /// The open space's other Conversations: the sidebar's Conversations.
    public var conversations = 0
    /// Every session of another space: "Other spaces" in the sidebar's header.
    public var otherSpaces = 0
    /// Another space in `spaces` has new Today posts: the dot of "Other spaces" and of the sidebar button while their
    /// counts are 0 (contracts/read-state.md, Paths).
    public var otherSpacesNew = false
    /// Each space's count (the switch menu's rows), keyed by the lowercased owner id; every listed space has one.
    public var spaces: [String: Int] = [:]
    /// Each row's count, keyed by the lowercased session id; a session with nothing to show has none.
    public var sessions: [String: Int] = [:]
    public var mutedOpen = 0
    /// The sidebar button's count: everything the sidebar leads to.
    public var sidebar: Int { gadgets + conversations + otherSpaces }
    /// The app icon badge: the Main Chat entry and the sidebar button together.
    public var total: Int { mainChat + sidebar - mutedOpen }
    public init() {}
    /// The count of the space `ownerId` names, 0 for a space not listed.
    public func space(_ ownerId: String?) -> Int { ownerId.flatMap { spaces[$0.lowercased()] } ?? 0 }
    /// The count of the session `sessionId` names, 0 for none.
    public func session(_ sessionId: String?) -> Int { sessionId.flatMap { sessions[$0.lowercased()] } ?? 0 }
}

/// `PUT /read-state/sessions/:sessionId`'s answer: the stored cursor after the write and the app badge counted
/// after it. The cursor can be above the request (another device read further) or below it (the server caps it at
/// the session's newest item).
public struct SessionReadAnswer: Decodable, Equatable, Sendable {
    public var sessionId: String
    public var lastReadSeq: Int
    public var appBadge: Int
    public init(sessionId: String, lastReadSeq: Int, appBadge: Int) {
        self.sessionId = sessionId; self.lastReadSeq = lastReadSeq; self.appBadge = appBadge
    }
}

public struct SpaceLastMessage: Codable, Hashable, Sendable {
    public struct Sender: Codable, Hashable, Sendable {
        public let kind: String
        public let id: String?
        public let name: String

        public init(kind: String, id: String? = nil, name: String) {
            self.kind = kind; self.id = id; self.name = name
        }
    }

    public let id: String
    public let seq: Int
    public let sender: Sender
    public let kind: String
    public let text: String
    public let addressedTo: String?
    public let createdAt: String

    public init(id: String, seq: Int, sender: Sender, kind: String, text: String, addressedTo: String? = nil, createdAt: String) {
        self.id = id; self.seq = seq; self.sender = sender; self.kind = kind; self.text = text
        self.addressedTo = addressedTo; self.createdAt = createdAt
    }
}

public enum SpaceLastMessageState: Codable, Hashable, Sendable {
    case empty
    case message(SpaceLastMessage)

    public init(from decoder: any Decoder) throws {
        let container = try decoder.singleValueContainer()
        self = container.decodeNil() ? .empty : .message(try container.decode(SpaceLastMessage.self))
    }

    public func encode(to encoder: any Encoder) throws {
        var container = encoder.singleValueContainer()
        switch self {
        case .empty: try container.encodeNil()
        case .message(let message): try container.encode(message)
        }
    }
}

/// One space's unread for the reading person, from their own positions there (contracts/read-state.md, Spaces).
public struct SpaceReadState: Codable, Equatable, Sendable {
    /// The space's owner: the person's own id for Personal, a Family's id.
    public var ownerId: String
    /// The unread chat items of the sessions listed under this space: the menu row's count.
    public var chatUnread: Int
    /// Today has a post after the person's position there: the menu row's dot when nothing is unread in chat.
    public var todayNew: Bool
    public var lastActivityAt: String?
    public var lastMessage: SpaceLastMessageState?
    public var muted: Bool
    public var mentioned: Bool
    public var isUnread: Bool { chatUnread > 0 || todayNew }
    public init(ownerId: String, chatUnread: Int = 0, todayNew: Bool = false, lastActivityAt: String? = nil, lastMessage: SpaceLastMessageState? = nil,
                muted: Bool = false, mentioned: Bool = false) {
        self.ownerId = ownerId; self.chatUnread = max(0, chatUnread); self.todayNew = todayNew
        self.lastActivityAt = lastActivityAt; self.lastMessage = lastMessage
        self.muted = muted; self.mentioned = mentioned
    }
    private enum CodingKeys: String, CodingKey { case ownerId, chatUnread, todayNew, lastActivityAt, lastMessage, muted, mentioned }
    public init(from decoder: any Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        ownerId = try c.decode(String.self, forKey: .ownerId)
        chatUnread = max(0, try c.decodeIfPresent(Int.self, forKey: .chatUnread) ?? 0)
        todayNew = try c.decodeIfPresent(Bool.self, forKey: .todayNew) ?? false
        lastActivityAt = try c.decodeIfPresent(String.self, forKey: .lastActivityAt)
        lastMessage = c.contains(.lastMessage) ? try c.decode(SpaceLastMessageState.self, forKey: .lastMessage) : nil
        muted = (try? c.decodeIfPresent(Bool.self, forKey: .muted)) ?? false
        mentioned = (try? c.decodeIfPresent(Bool.self, forKey: .mentioned)) ?? false
    }
}

/// `PUT /read-state/today`'s answer: Today's position after the write, and the app badge (which a Today read never
/// changes: it counts chat only).
public struct TodayReadAnswer: Decodable, Equatable, Sendable {
    public var today: TodayReadState
    public var appBadge: Int?
    public init(today: TodayReadState, appBadge: Int? = nil) { self.today = today; self.appBadge = appBadge }
}

public struct MainChatReadState: Codable, Equatable, Sendable {
    public var conversationId: String?
    public var lastReadSequence: Int
    public var hasUnread: Bool
    public init(conversationId: String?, lastReadSequence: Int, hasUnread: Bool = false) {
        self.conversationId = conversationId; self.lastReadSequence = lastReadSequence; self.hasUnread = hasUnread
    }
    private enum CodingKeys: String, CodingKey { case conversationId, lastReadSequence, hasUnread }
    public init(from decoder: any Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        conversationId = try c.decodeIfPresent(String.self, forKey: .conversationId)
        lastReadSequence = try c.decode(Int.self, forKey: .lastReadSequence)
        // PUT responses carry only the position.
        hasUnread = try c.decodeIfPresent(Bool.self, forKey: .hasUnread) ?? false
    }
}

public struct TodayReadState: Codable, Equatable, Sendable {
    public var lastReadAt: String?
    public var lastReadBriefId: String?
    /// Today has a post after the position: the Today entry's dot. Never a number (contracts/read-state.md, Two marks).
    public var hasUnread: Bool
    public init(lastReadAt: String?, lastReadBriefId: String?, hasUnread: Bool = false) {
        self.lastReadAt = lastReadAt; self.lastReadBriefId = lastReadBriefId; self.hasUnread = hasUnread
    }
    private enum CodingKeys: String, CodingKey { case lastReadAt, lastReadBriefId, hasUnread }
    public init(from decoder: any Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        lastReadAt = try c.decodeIfPresent(String.self, forKey: .lastReadAt)
        lastReadBriefId = try c.decodeIfPresent(String.self, forKey: .lastReadBriefId)
        hasUnread = try c.decodeIfPresent(Bool.self, forKey: .hasUnread) ?? false
    }
}

/// The client side of the read-state rules, kept free of UI so each rule is testable.
public enum ReadStateRules {
    public static func isFinished(_ status: String?) -> Bool { status == "completed" || status == "failed" }

    /// The first finished agent message after `lastRead`, the one the "New messages" separator sits above.
    public static func firstUnread(_ messages: [(id: String, role: String, sequence: Int?, status: String?)], after lastRead: Int) -> String? {
        messages.first { $0.role == "assistant" && isFinished($0.status) && ($0.sequence ?? 0) > lastRead }?.id
    }

    /// Whether the loaded history reaches the first unread message: the oldest loaded message
    /// is at or before the read position, or the conversation start is loaded.
    public static func reachesFirstUnread(oldestLoaded: Int?, lastRead: Int, reachedStart: Bool) -> Bool {
        reachedStart || (oldestLoaded.map { $0 <= lastRead + 1 } ?? false)
    }

    /// Whether a return to a kept page leaves its list where it is (contracts/read-state.md, Opening a session).
    /// It does only when the visit before it had opened: nothing was unread then (`lastRead` is `.max`), or its
    /// "New messages" separator was on screen. A visit that ended before that (the app was still starting, or the
    /// read state or the first unread item had not arrived) passes its opening on: the next visit opens at the
    /// first unread item.
    public static func returnKeepsViewport(lastRead: Int?, separatorShown: Bool) -> Bool {
        lastRead == .max || separatorShown
    }

    /// Where opening a session reads to (contracts/read-state.md, Reading a session): the newest finished item it
    /// holds or knows to be unread, or nil when that is nothing or would not move the cursor.
    public static func openTarget(messages: [(sequence: Int?, status: String?)], newestUnread: Int?, known: Int?) -> Int? {
        let newest = max(newestFinished(messages), newestUnread ?? 0)
        guard newest > 0 else { return nil }
        return cursorWrite(requested: newest, known: known)
    }

    /// A session's count while this device has read up to `pending` and the server has not answered: counted from
    /// the higher position, at most `newestUnread - pending` items, and the server's count when it did not say its
    /// newest unread item (contracts/read-state.md, Reads wait on the device).
    public static func pendingCount(lastRead: Int, unreadCount: Int, newestUnread: Int?, pending: Int?) -> Int {
        guard let pending, pending > lastRead, let newestUnread else { return unreadCount }
        return newestUnread <= pending ? 0 : min(unreadCount, newestUnread - pending)
    }

    /// A listed session after this device's own read up to `pending`: nil when nothing is left unread.
    public static func sessionAfterPending(_ session: SessionReadState, pending: Int?) -> SessionReadState? {
        guard let pending, pending > session.lastReadSeq else { return session }
        let count = pendingCount(lastRead: session.lastReadSeq, unreadCount: session.unreadCount, newestUnread: session.newestUnreadSeq, pending: pending)
        guard count > 0 else { return nil }
        var next = session
        next.lastReadSeq = pending; next.unreadCount = count
        return next
    }

    /// The position to send after these messages were on screen, or nil when it would not move.
    public static func chatReadTarget(visible: [(sequence: Int?, status: String?)], known: Int) -> Int? {
        let highest = visible.filter { $0.status.map { ["completed", "failed", "cancelled"].contains($0) } ?? false }
            .compactMap(\.sequence).max()
        guard let highest, highest > known else { return nil }
        return highest
    }

    /// Whether held messages still have a finished agent message after `lastRead`.
    public static func chatHasUnread(_ messages: [(role: String, sequence: Int?, status: String?)], lastRead: Int) -> Bool {
        chatUnreadCount(messages, lastRead: lastRead) > 0
    }

    /// How many finished agent messages held messages have after `lastRead`, at most 100: a session's count once this
    /// device has read up to `lastRead` there (contracts/read-state.md, Unread count).
    public static func chatUnreadCount(_ messages: [(role: String, sequence: Int?, status: String?)], lastRead: Int) -> Int {
        min(sessionCountCap, messages.filter { $0.role == "assistant" && isFinished($0.status) && ($0.sequence ?? 0) > lastRead }.count)
    }

    /// Feed order: `scheduledAt`, then `id`. True when the post comes after the read position.
    public static func isAfter(scheduledAt: String, id: String, position: TodayReadState) -> Bool {
        guard let at = position.lastReadAt, let readID = position.lastReadBriefId else { return true }
        guard let post = date(scheduledAt), let read = date(at) else { return false }
        if post != read { return post > read }
        return id.lowercased() > readID.lowercased()
    }

    /// A post that shows the "New" mark: completed with cards, on any day, after the visit's snapshot.
    public static func isNew(_ brief: TodayBrief, snapshot: TodayReadState?) -> Bool {
        guard let snapshot, brief.status == "completed", !(brief.content?.cards.isEmpty ?? true) else { return false }
        return isAfter(scheduledAt: brief.scheduledAt, id: brief.id, position: snapshot)
    }

    /// Today's state after a server answer: positions only move forward, so an answer whose position is
    /// before the one this device knows (read before this device's own write landed) keeps `known`.
    public static func mergeToday(known: TodayReadState?, fresh: TodayReadState) -> TodayReadState {
        guard let known, let at = known.lastReadAt, let id = known.lastReadBriefId,
              isAfter(scheduledAt: at, id: id, position: fresh) else { return fresh }
        return known
    }

    /// Main Chat's state after a server answer: the position only moves forward, so an answer for the same
    /// conversation whose position is before the one this device knows (read before this device's own write
    /// landed) keeps the known position and dot. Another conversation (a new Main Chat) takes the answer.
    public static func mergeMainChat(known: MainChatReadState?, fresh: MainChatReadState) -> MainChatReadState {
        guard let known, known.conversationId == fresh.conversationId, known.lastReadSequence > fresh.lastReadSequence else { return fresh }
        var merged = fresh
        merged.lastReadSequence = known.lastReadSequence; merged.hasUnread = known.hasUnread
        return merged
    }

    /// The post to mark read: the newest completed post of the list, when it is after `known`.
    public static func todayReadTarget(_ briefs: [TodayBrief], known: TodayReadState?) -> TodayBrief? {
        guard let newest = briefs.first(where: { $0.status == "completed" && !($0.content?.cards.isEmpty ?? true) }) else { return nil }
        guard let known else { return newest }
        return isAfter(scheduledAt: newest.scheduledAt, id: newest.id, position: known) ? newest : nil
    }

    // MARK: Spaces (contracts/read-state.md, Spaces)

    /// The index of the space `owner` names in `spaces`: nil is Personal, the first entry; a Family by its id.
    public static func spaceIndex(_ spaces: [SpaceReadState], owner: String?) -> Int? {
        guard let owner = owner?.lowercased() else { return spaces.isEmpty ? nil : 0 }
        return spaces.indices.dropFirst().first { spaces[$0].ownerId.lowercased() == owner }
    }

    /// The entry of the space `owner` names (nil is Personal).
    public static func space(_ spaces: [SpaceReadState], owner: String?) -> SpaceReadState? {
        spaceIndex(spaces, owner: owner).map { spaces[$0] }
    }

    /// What a space row of the switch's menu ends with (contracts/read-state.md, Spaces). The switch itself carries no
    /// mark: one on the open space's picture would read as its own unread.
    public enum SpaceMark: Equatable, Sendable {
        case none
        /// Nothing unread in chat, and Today has new posts.
        case dot
        /// Its unread chat count: "1"…"99", "99+".
        case count(String)
    }

    /// A count for unread chat, else a dot for new Today posts, else nothing.
    public static func spaceMark(_ space: SpaceReadState?) -> SpaceMark {
        guard let space else { return .none }
        if let text = badgeText(count: space.chatUnread) { return .count(text) }
        return space.todayNew ? .dot : .none
    }

    /// A menu row's accessibility label: "Personal, 42 unread messages", "The Smiths, New posts in Moments", or the title.
    public static func spaceLabel(_ title: String, _ space: SpaceReadState?) -> String {
        guard let space, space.isUnread else { return title }
        return space.chatUnread > 0 ? countLabel(title, count: space.chatUnread) : String(localized: "\(String(describing: title)), New posts in \(String(describing: FeatureNames.moments))", bundle: .module)
    }

    /// The space `owner` names (nil is Personal) after this device read its Today: its dot is `todayNew`. Chat counts
    /// are never moved here; they follow from the held sessions (`marks`).
    public static func updating(_ spaces: [SpaceReadState], owner: String?, todayNew: Bool) -> [SpaceReadState] {
        guard let index = spaceIndex(spaces, owner: owner) else { return spaces }
        var next = spaces
        next[index].todayNew = todayNew
        return next
    }

    /// Every count the app shows, from the sessions this device holds (its own reads applied), the spaces and the open
    /// space `open` (nil is Personal, the first of `spaces`). A session's count is its `unreadCount` within 0…100, 0
    /// when it is not unread. A session of a space not in `spaces` counts nowhere, not in `total` either: a count with
    /// no row to lead to is not shown. A session this device made itself (no owner yet) counts in the open space.
    public static func marks(sessions: [SessionReadState], spaces: [SpaceReadState], open: String?) -> ReadMarks {
        var marks = ReadMarks()
        for space in spaces { marks.spaces[space.ownerId.lowercased()] = 0 }
        guard let opened = open?.lowercased() ?? spaces.first?.ownerId.lowercased() else { return marks }
        let muted = Set(spaces.filter(\.muted).map { $0.ownerId.lowercased() })
        marks.otherSpacesNew = spaces.contains { $0.todayNew && !$0.muted && $0.ownerId.lowercased() != opened }
        for session in sessions {
            let count = session.unread ? min(sessionCountCap, max(0, session.unreadCount)) : 0
            let owner = session.ownerId?.lowercased() ?? opened
            guard count > 0, let held = marks.spaces[owner] else { continue }
            marks.spaces[owner] = held + count
            marks.sessions[session.sessionId.lowercased(), default: 0] += count
            if owner != opened {
                if !muted.contains(owner) { marks.otherSpaces += count }
                continue
            }
            if muted.contains(owner) { marks.mutedOpen += count }
            switch session.place {
            case .mainChat: marks.mainChat += count
            case .gadget: marks.gadgets += count
            case .conversation: marks.conversations += count
            }
        }
        return marks
    }

    /// The accessibility label of "Other spaces" in the sidebar's header: "3 unread messages in other spaces", or
    /// "New posts in other spaces" with only the dot.
    public static func otherSpacesLabel(count: Int, new: Bool = false) -> String {
        if count <= 0 && new { return String(localized: "New posts in other spaces", bundle: .module) }
        if count > 99 { return String(localized: "99+ unread messages in other spaces", bundle: .module) }
        return String(localized: "\(count) unread messages in other spaces", bundle: .module)
    }

    /// What "Other spaces" shows (contracts/read-state.md, Paths): the count of other spaces' unread chat, else a dot
    /// while another space has new posts, else nothing, and then it is hidden.
    public static func otherSpacesMark(_ marks: ReadMarks) -> SpaceMark {
        if let text = badgeText(count: marks.otherSpaces) { return .count(text) }
        return marks.otherSpacesNew ? .dot : .none
    }

    /// What the sidebar button shows (contracts/read-state.md, Paths): nothing while the sidebar is open; else its
    /// count, else a dot while another space has new posts or the sidebar's More row shows its dot (`SidebarMore.dot`).
    public static func sidebarButtonMark(_ marks: ReadMarks, moreDot: Bool, sidebarOpen: Bool) -> SpaceMark {
        if sidebarOpen { return .none }
        if let text = badgeText(count: marks.sidebar) { return .count(text) }
        return marks.otherSpacesNew || moreDot ? .dot : .none
    }

    /// The sidebar button's accessibility label: "Open sidebar", "Open sidebar, 3 unread messages", or "Open sidebar,
    /// new items" with only the dot.
    public static func sidebarButtonLabel(_ marks: ReadMarks, moreDot: Bool, sidebarOpen: Bool) -> String {
        switch sidebarButtonMark(marks, moreDot: moreDot, sidebarOpen: sidebarOpen) {
        case .none: String(localized: "Open sidebar", bundle: .module)
        case .dot: String(localized: "Open sidebar, new items", bundle: .module)
        case .count: countLabel(String(localized: "Open sidebar", bundle: .module), count: marks.sidebar)
        }
    }

    /// What a session's row ends with in a session list (contracts/read-state.md, Session list): its unread count, or
    /// nothing. A count is always unread chat.
    public enum SessionMark: Equatable, Sendable {
        case none
        /// The unread count: "1"…"99", "99+".
        case count(String)
    }

    /// A listed session shows its count; a session not listed shows nothing.
    public static func sessionMark(_ session: SessionReadState?) -> SessionMark {
        guard let session, session.unread, let text = badgeText(count: session.unreadCount) else { return .none }
        return .count(text)
    }

    /// A session row's accessibility label: "Plan the trip, 2 unread messages", or the title.
    public static func sessionLabel(_ title: String, _ session: SessionReadState?) -> String {
        guard let session, session.unread, session.unreadCount > 0 else { return title }
        return countLabel(title, count: session.unreadCount)
    }

    /// A session's unread count: at most 100, and at least 1 while it is unread (a listed session always holds one).
    public static func sessionCount(_ count: Int?, unread: Bool) -> Int {
        guard unread else { return 0 }
        return min(sessionCountCap, max(1, count ?? 1))
    }

    public static let sessionCountCap = 100

    /// The sequence to write for a session, or nil when the cursor would not move: a cursor only moves forward, so a
    /// request at or below the known one is never sent. An unknown cursor (a session that is not listed and that
    /// this device has not written in this run) takes any request, 0 for an empty session too; that first write is
    /// what makes the person follow a session they opened (contracts/read-state.md, Reading a session).
    public static func cursorWrite(requested: Int, known: Int?) -> Int? {
        guard requested >= 0 else { return nil }
        guard let known else { return requested }
        return requested > known ? requested : nil
    }

    /// The highest sequence among the finished items a session holds, 0 for none: what the first write of a session
    /// with no known cursor sends.
    public static func newestFinished(_ messages: [(sequence: Int?, status: String?)]) -> Int {
        chatReadTarget(visible: messages, known: -1) ?? 0
    }

    /// The task a listed session belongs to, for the rows that are keyed by task (the sidebar's conversations, a
    /// gadget's row): the entry whose `taskId` is `taskId`.
    public static func session(taskId: String, in sessions: [SessionReadState]) -> SessionReadState? {
        let task = taskId.lowercased()
        return sessions.first { $0.taskId?.lowercased() == task }
    }

    /// A session's entry after a server answer listed `fresh` for it (nil: not listed, nothing unread), while this
    /// device knows the cursor `known` there. An answer read before this device's own write landed has a cursor
    /// behind `known`; it keeps `held`, this device's own view. Any other answer replaces it.
    public static func mergeSession(held: SessionReadState?, known: Int?, fresh: SessionReadState?) -> SessionReadState? {
        guard let fresh else { return nil }
        if let known, fresh.lastReadSeq < known { return held }
        return fresh
    }

    /// A session's entry once the person has read up to `sequence` there and `remaining` says how many later finished
    /// items that the person did not write this device holds: with none the session leaves the list; otherwise its
    /// count is what remains.
    /// An entry this device makes itself (the server did not list the session) takes `place`.
    public static func sessionAfterRead(_ session: SessionReadState?, sessionId: String, sequence: Int, remaining: Int,
                                        place: SessionPlace = .conversation) -> SessionReadState? {
        guard remaining > 0 else { return nil }
        var next = session ?? SessionReadState(sessionId: sessionId, place: place, lastReadSeq: sequence, unread: true)
        next.lastReadSeq = max(next.lastReadSeq, sequence); next.unread = true
        next.unreadCount = sessionCount(remaining, unread: true)
        return next
    }

    /// The number of a count mark, "99+" above 99, or nil for none.
    public static func badgeText(count: Int) -> String? {
        guard count > 0 else { return nil }
        return count > 99 ? "99+" : String(count)
    }

    /// A count mark's accessibility label: "Main Chat, 3 unread messages", "…, 1 unread message", or the title.
    public static func countLabel(_ title: String, count: Int) -> String {
        guard count > 0 else { return title }
        if count > 99 { return String(localized: "\(title), 99+ unread messages", bundle: .module) }
        return String(localized: "\(title), \(count) unread messages", bundle: .module)
    }

    /// The Moments entry's accessibility label: "Moments, New posts" while it shows its dot, or the title.
    public static func todayLabel(_ title: String, new: Bool) -> String {
        new ? String(localized: "\(String(describing: title)), New posts", bundle: .module) : title
    }

    public static func date(_ value: String) -> Date? {
        serverFractional.date(from: value) ?? serverWhole.date(from: value)
    }
    // Built once: creating a formatter is expensive. ISO8601DateFormatter is thread-safe; these are never mutated.
    nonisolated(unsafe) private static let serverFractional: ISO8601DateFormatter = {
        let formatter = ISO8601DateFormatter(); formatter.formatOptions = [.withInternetDateTime, .withFractionalSeconds]; return formatter
    }()
    nonisolated(unsafe) private static let serverWhole = ISO8601DateFormatter()
}

extension InstantClient {
    public func readState() async throws -> ReadState {
        try await send("GET", ["read-state"])
    }
    /// Moves the person's cursor in one session to `seq` (contracts/read-state.md, API). 404 for a session the
    /// person cannot open.
    public func readSession(sessionId: String, seq: Int) async throws -> SessionReadAnswer {
        try await send("PUT", ["read-state", "sessions", sessionId], body: .object(["seq": .number(Double(seq))]))
    }
    public func readToday(briefId: String) async throws -> TodayReadAnswer {
        try await send("PUT", ["read-state", "today"], body: .object(["briefId": .string(briefId)]))
    }
}
