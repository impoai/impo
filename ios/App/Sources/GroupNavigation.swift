import Foundation
import InstantClient

struct GroupAgentIntroVisit {
    static let seenKey = "groupAgentIntroSeen"
    private var completedIntro = false

    func shouldShow(seen: Bool, inGroupChat: Bool, access: GroupWorkAccess) -> Bool {
        !seen && inGroupChat && access.allowsWork
    }

    mutating func acknowledge(seen: inout Bool) {
        seen = true
        completedIntro = true
    }

    mutating func allowsHintAfterTurningOn(seen: inout Bool) -> Bool {
        if !seen { acknowledge(seen: &seen) }
        return !completedIntro
    }
}

struct GroupAskAgentState {
    static let idleLimit: TimeInterval = 10 * 60
    private let idleTimeout: TimeInterval
    private(set) var deadline: Date?
    var isOn: Bool { deadline != nil }

    init(idleTimeout: TimeInterval = Self.idleLimit) {
        self.idleTimeout = idleTimeout
    }

    mutating func set(_ on: Bool, now: Date = .now) {
        if on != isOn { deadline = on ? now.addingTimeInterval(idleTimeout) : nil }
    }

    mutating func expire(now: Date = .now) {
        if let deadline, deadline <= now { self.deadline = nil }
    }

    mutating func changeGroup(from: GroupRoute?, to: GroupRoute?) {
        if from != to { deadline = nil }
    }

    mutating func sent(now: Date = .now) {
        expire(now: now)
        if isOn { deadline = now.addingTimeInterval(idleTimeout) }
    }

    mutating func addressesAgent(once: Bool = false, now: Date = .now) -> Bool {
        expire(now: now)
        return isOn || once
    }

    static func route(family: Bool, explicit: Bool, text: String, hasGadget: Bool, matchesSkill: Bool = false) -> MainChatRoute {
        guard family else { return .agent }
        if explicit { return .familyAskAgent }
        return hasGadget || matchesSkill || MainChatMentions.mentionsAgent(text) ? .familyAgent : .members
    }

    static func replyQuestions(in messages: [ChatMessage]) -> [String: String] {
        var previousIndex: Int?
        var previews: [String: String] = [:]
        for (index, message) in messages.enumerated() {
            guard let sequence = message.sequence, sequence > 0 else { continue }
            defer { previousIndex = index }
            guard message.role == "assistant", message.taskResult == nil, let previousIndex, previousIndex < index - 1 else { continue }
            let previous = messages[previousIndex]
            guard previous.sequence == sequence - 1, previous.role == "user",
                  previous.isAgentQuestion || MainChatMentions.mentionsAgent(previous.text) else { continue }
            let text = previous.actionText
            if !text.isEmpty { previews[message.id] = text }
        }
        return previews
    }
}

enum GroupTab: Int {
    case chat = 0
    case moments = 1
    case gadgets = 2
    case rewind = 3
    case members = 4
    case tasks = 5
    case files = 6
    case agent = 7
    case locations = 8
    case toymix = 9

    static func tabs(inFamily: Bool) -> [Self] {
        let items: [Self] = [.members, .locations, .tasks, .files, .rewind, .gadgets, .agent, .toymix]
        return items.filter { $0.available(inFamily: inFamily) }
    }

    func available(inFamily: Bool) -> Bool {
        switch self {
        case .members, .locations: inFamily
        case .toymix:
            #if os(iOS) && !targetEnvironment(macCatalyst)
            inFamily
            #else
            false
            #endif
        case .rewind: !inFamily
        default: true
        }
    }
}

enum ChatAgentStatus: Equatable {
    case disconnected, unavailable, working, ready, unknown

    static func current(connected: Bool?, access: GroupWorkAccess, working: Bool) -> Self {
        if connected == false { return .disconnected }
        if !access.allowsWork { return .unavailable }
        if working { return .working }
        return connected == true ? .ready : .unknown
    }
}

enum GroupRoute: Hashable {
    case group(String)
    case me
    case setting(SettingsView.Route)
    case conversation
    case create
    case manageGroups
    case groupWorkRecovery
    case invitations(String?)
    case photos
    case liveRewind
    case details
    case moments
    case memory
    case logins
    case model
    case instructions
    case usage
    case boost
    case sharedLinks
    case connections
    case browser

    static func entry(for owner: String?) -> Self { .group(ShareSpaceRules.key(owner)) }

    static func path(owner: String?, tab: GroupTab = .chat, page: Self? = nil) -> [Self] {
        var path = [entry(for: owner)]
        guard tab.available(inFamily: owner != nil) else { return path }
        if tab == .moments { path.append(.moments) }
        else if tab != .chat { path.append(.details) }
        if let page { path.append(page) }
        return path
    }

    static func canPush(_ route: Self, from path: [Self], owner: String?, tab: GroupTab) -> Bool {
        guard path.first == entry(for: owner) else { return false }
        if path.count == 1 { return route == .create || (route == .boost && owner != nil) }
        if route == .boost, owner != nil, path.last == .usage || path.last == .model || path.last == .details { return true }
        guard path.count == 2 else { return false }
        if path.last == .moments { return route == .connections }
        guard path.last == .details else { return false }
        switch tab {
        case .members:
            return owner != nil && route == .create
        case .agent:
            switch route {
            case .memory, .model, .instructions, .connections, .browser, .logins, .usage: return true
            case .sharedLinks: return owner == nil
            default: return false
            }
        case .files: return route == .photos || (route == .sharedLinks && owner != nil)
        default: return false
        }
    }

    static func allowsInteractivePop(_ path: [Self], split: Bool, inPlace: Self?) -> Bool {
        guard let route = path.last, route != inPlace else { return false }
        switch route {
        case .group, .me: return !split
        default: return true
        }
    }
}

struct GroupBackState: Equatable {
    var path: [GroupRoute] = []
    var split = false
    var inPlace: GroupRoute?
    var showsRewindStart = false

    var leavesChat: Bool {
        if !split, path.count == 1, case .group = path[0] { return true }
        return false
    }

    func allowsPop(stackDepth: Int, transitioning: Bool, presenting: Bool) -> Bool {
        stackDepth > 1 && !transitioning && !presenting && !showsRewindStart
            && GroupRoute.allowsInteractivePop(path, split: split, inPlace: inPlace)
    }
}

struct GroupTriggerList {
    private let active: [ScheduledTask]
    let paused: [ScheduledTask]

    init(_ schedules: [ScheduledTask]) {
        paused = schedules.filter { !$0.hasUpcomingRun }
        active = schedules.filter(\.hasUpcomingRun)
            .map { (schedule: $0, next: $0.nextRunAt.flatMap(ServerDate.parse) ?? .distantFuture) }
            .sorted { $0.next < $1.next }
            .map(\.schedule)
    }

    var count: Int { active.count }
    var canFold: Bool { count > 3 }

    func rows(expanded: Bool) -> ArraySlice<ScheduledTask> {
        canFold && !expanded ? active.prefix(2) : active[...]
    }
}

extension ScheduledTask {
    var hasUpcomingRun: Bool { enabled && nextRunAt != nil }
}

enum TaskActivityLabel {
    static func text(for date: Date, now: Date, calendar: Calendar = .current,
                     locale: Locale = Locale(identifier: InterfaceLanguage.current)) -> String {
        if calendar.isDate(date, inSameDayAs: now) || date > now {
            let minutes = max(0, Int(now.timeIntervalSince(date)) / 60)
            if minutes == 0 { return String(localized: "Just now", locale: locale) }
            if minutes < 60 {
                return Duration.seconds(minutes * 60).formatted(.units(allowed: [.minutes], width: .abbreviated).locale(locale))
            }
            return Duration.seconds((minutes / 60) * 3600).formatted(.units(allowed: [.hours], width: .abbreviated).locale(locale))
        }
        if let yesterday = calendar.date(byAdding: .day, value: -1, to: now), calendar.isDate(date, inSameDayAs: yesterday) {
            return String(localized: "Yesterday", locale: locale)
        }
        let style = Date.FormatStyle(locale: locale, calendar: calendar, timeZone: calendar.timeZone).month(.abbreviated).day()
        return calendar.isDate(date, equalTo: now, toGranularity: .year) ? date.formatted(style) : date.formatted(style.year())
    }
}

struct GroupNavigationRequest: Equatable {
    let id = UUID()
    let owner: String?
    let account: String?
    let tab: GroupTab
    let page: GroupRoute?

    func path(forAccount account: String?, owner: String?) -> [GroupRoute]? {
        guard self.account == account, ShareSpaceRules.key(self.owner) == ShareSpaceRules.key(owner) else { return nil }
        return GroupRoute.path(owner: owner, tab: tab, page: page)
    }
}

extension AppModel {
    func enterGroupChat(owner: String?) -> [GroupRoute] {
        HangProbe.shared.opened(owner.map { String($0.prefix(8)) } ?? "personal")
        if owner != nil { ChatOpenMonitor.begin() } else { ChatOpenMonitor.cancel() }
        switchContext(to: owner)
        ChatOpenMonitor.mark(.navigation)
        selectedTab = GroupTab.chat.rawValue
        return GroupRoute.path(owner: activeOwnerID)
    }
}

enum GroupListRules {
    enum Row: Equatable, Identifiable {
        case space(ShareSpaceRules.Space)
        case invitations

        var id: String {
            switch self {
            case .space(let space): "space:\(space.key)"
            case .invitations: "invitations"
            }
        }

        var space: ShareSpaceRules.Space? {
            if case .space(let space) = self { space } else { nil }
        }
    }

    static func rows(_ spaces: [ShareSpaceRules.Space], invitations: Bool) -> [Row] {
        let personal = spaces.first { $0.ownerId == nil }.map { [Row.space($0)] } ?? []
        return personal + (invitations ? [.invitations] : []) + spaces.filter { $0.ownerId != nil }.map(Row.space)
    }

    static func showsInvite(_ spaces: [ShareSpaceRules.Space], known: Bool, canCreate: Bool) -> Bool {
        known && canCreate && spaces.count == 1 && spaces.first?.key == ShareSpaceRules.personal
    }

    static func showsGadgetShop(_ spaces: [ShareSpaceRules.Space], known: Bool, hasProducts: Bool) -> Bool {
        known && hasProducts && spaces.count == 1 && spaces.first?.key == ShareSpaceRules.personal
    }

    static func sort(_ spaces: [ShareSpaceRules.Space], activity: [String: Date]) -> [ShareSpaceRules.Space] {
        SpaceActivityRules.ordered(spaces, owner: \.ownerId, activity: activity)
    }
}

struct GroupPreview: Equatable, Sendable {
    struct Outgoing: Codable, Equatable {
        let clientID: String
        let serverID: String?
        let sequence: Int?
        let afterSequence: Int?
        let kind: String
        let text: String
        let date: Date?

        init?(_ message: ChatMessage, sequence: Int? = nil) {
            guard let delivery = message.delivery else { return nil }
            clientID = delivery.clientId
            serverID = delivery.serverMessageId
            self.sequence = sequence
            afterSequence = message.outboxPosition?.afterSequence
            date = message.createdAt
            let content = GroupPreview.content(message)
            kind = content?.kind ?? "other"
            text = content?.text ?? ""
        }

        func follows(_ message: SpaceLastMessage) -> Bool {
            guard serverID != message.id, clientID != message.id else { return false }
            if let sequence { return sequence > message.seq }
            if let afterSequence, afterSequence >= message.seq { return true }
            guard let date, let serverDate = ReadStateRules.date(message.createdAt) else { return false }
            return date > serverDate
        }
    }

    let text: String?
    let date: Date?

    private init(text: String?, date: Date?) {
        self.text = text; self.date = date
    }

    init?(_ message: ChatMessage?) {
        guard let message else { return nil }
        let text = Self.content(message).map { Self.line(kind: $0.kind, text: $0.text) } ?? ""
        guard !text.isEmpty || message.createdAt != nil else { return nil }
        self.init(text: text.isEmpty ? nil : text, date: message.createdAt)
    }

    static func content(_ message: ChatMessage) -> (kind: String, text: String)? {
        let said = plainText(words(message.text, role: message.role))
        let names = message.files.map(\.name) + message.localFiles.map(\.file.name)
        let kind: String
        if message.call != nil { kind = "call" }
        else if message.sticker != nil { kind = "sticker" }
        else if message.spoken { kind = "voice" }
        else if !said.isEmpty { kind = "text" }
        else if message.files.contains(where: { VideoSendRules.isVideo(mediaType: $0.mediaType) })
                    || message.localFiles.contains(where: { VideoSendRules.isVideo(mediaType: $0.file.mediaType) }) { kind = "video" }
        else if message.files.contains(where: \.isPreviewImage)
                    || message.localFiles.contains(where: { ComposerThumbnail.isImage(name: $0.file.name, mediaType: $0.file.mediaType) }) { kind = "image" }
        else if !names.isEmpty { kind = "file" }
        else if !message.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || !message.actions.isEmpty
                    || !message.products.isEmpty || !message.browserViews.isEmpty { kind = "other" }
        else if message.role == "assistant", message.status == "failed" { kind = "failed" }
        else if message.role == "assistant", message.status == "cancelled" { kind = "stopped" }
        else { return nil }
        return (kind, kind == "file" ? fileNames(names) : kind == "text" || kind == "voice" ? said : "")
    }

    static func state(read: SpaceReadState?, context: OwnerContext?, kept: SpaceLastMessageState?) -> SpaceLastMessageState? {
        read?.lastMessage ?? context?.lastMessage ?? (read == nil && context == nil ? kept : nil)
    }

    static func projected(_ state: SpaceLastMessageState, outgoing: [Outgoing], personal: Bool, viewerID: String?) -> Self? {
        let server: SpaceLastMessage? = if case .message(let message) = state { message } else { nil }
        let newer = outgoing.filter { candidate in server.map(candidate.follows) ?? true }
        let latest = newer.enumerated().max { first, next in
            return (first.element.date ?? .distantPast, first.offset) < (next.element.date ?? .distantPast, next.offset)
        }?.element
        if let latest {
            let text = line(kind: latest.kind, text: latest.text)
            return Self(text: personal ? text : byline(String(localized: "You"), text: text), date: latest.date)
        }
        guard let server else { return nil }
        let own = server.sender.kind == "person" && viewerID != nil && server.sender.id == viewerID
        let sender = own ? String(localized: "You") : server.sender.name
        let text = line(kind: server.kind, text: server.text)
        return Self(text: personal ? text : byline(sender, text: text), date: ReadStateRules.date(server.createdAt))
    }

    static func cached(scope: String) -> Self? {
        Self(ConversationStore(scope: scope, createIfMissing: false).latest(1).last.map(ChatMessage.init))
    }

    static func local(_ message: ConversationMessage, owner: String, viewer: String?, agent: String, person: String) -> SpaceLastMessage? {
        guard message.role != "system", let date = message.createdAt, ["completed", "failed", "cancelled"].contains(message.status) else { return nil }
        let text = plainText(words(message.text, role: message.role))
        let kind: String
        if message.call != nil { kind = "call" }
        else if message.sticker != nil { kind = "sticker" }
        else if message.spoken, !message.text.isEmpty || !message.files.isEmpty { kind = "voice" }
        else if !text.isEmpty { kind = "text" }
        else if !message.files.isEmpty {
            kind = message.files.contains { VideoSendRules.isVideo(mediaType: $0.mediaType) } ? "video"
                : message.files.contains { $0.mediaType.hasPrefix("image/") } ? "image" : "file"
        }
        else if message.hasPartContent || !message.text.isEmpty { kind = "other" }
        else if message.role == "assistant", message.status == "failed" { kind = "failed" }
        else if message.role == "assistant", message.status == "cancelled" { kind = "stopped" }
        else { return nil }
        let sender: SpaceLastMessage.Sender
        if message.role == "assistant" { sender = .init(kind: "agent", name: agent) }
        else if let author = message.author { sender = .init(kind: "person", id: author.userId ?? (author.isSelf ? viewer : nil), name: author.name) }
        else if message.role == "user", viewer == owner { sender = .init(kind: "person", id: viewer, name: person) }
        else { sender = .init(kind: "system", name: String(localized: "System")) }
        let shown = kind == "file" ? fileNames(message.files.map(\.name)) : kind == "text" || kind == "voice" ? text : ""
        return SpaceLastMessage(id: message.id, seq: message.sequence, sender: sender, kind: kind, text: shown, addressedTo: message.addressedTo, createdAt: date)
    }

    private static func words(_ text: String, role: String) -> String {
        role == "user" ? MessageQuote.message(text).body : text
    }

    private static func plainText(_ value: String) -> String {
        let plain = ResponseDocument(value).plainText.split(whereSeparator: \.isWhitespace).joined(separator: " ")
        return String(plain.prefix(160))
    }

    private static func byline(_ name: String, text: String) -> String {
        String(localized: "\(name): \(text)")
    }

    static func line(kind: String, text: String) -> String {
        switch kind {
        case "text": text.isEmpty ? label(kind: "other") : text
        case "voice", "file": text.isEmpty ? label(kind: kind) : "\(label(kind: kind)) \(text)"
        default: label(kind: kind)
        }
    }

    private static func fileNames(_ names: [String]) -> String {
        String(names.filter { !$0.isEmpty }.joined(separator: ", ").split(whereSeparator: \.isWhitespace).joined(separator: " ").prefix(160))
    }

    private static func label(kind: String) -> String {
        switch kind {
        case "image": String(localized: "[Photo]")
        case "video": String(localized: "[Video]")
        case "voice": String(localized: "[Voice]")
        case "sticker": String(localized: "[Sticker]")
        case "file": String(localized: "[File]")
        case "call": String(localized: "[Call]")
        case "failed": String(localized: "[Reply failed]")
        case "stopped": String(localized: "[Reply stopped]")
        default: String(localized: "[Message]")
        }
    }
}

struct GroupTaskActivity: Equatable {
    let running: Int
    let title: String

    init?(tasks: [ConversationItem], gadgetTasks: Set<String>) {
        let running = tasks.filter { $0.isRunning && !gadgetTasks.contains($0.id) }
        guard let first = running.max(by: { $0.lastModifiedAt < $1.lastModifiedAt }) else { return nil }
        self.running = running.count
        title = first.title
    }
}
