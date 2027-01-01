import SwiftUI
import InstantClient
import CryptoKit
import ClerkKit
import PhotoIntelligence

struct ChatMessage: Identifiable, Codable, Equatable {
    var id: String = UUID().uuidString
    var role: String
    var text: String
    /// Files delivered with an assistant reply; never saved with the offline Demo chat.
    var files: [DeliveredFile] = []
    var actions: [ClientAction] = []
    var products: [ProductSelection] = []
    var browserViews: [BrowserCard] = []
    /// Server order; nil for input not yet accepted and for the offline Demo.
    var sequence: Int?
    var status: String?
    var replyError: String?
    var createdAt: Date?
    /// Turn usage from a Debug mode conversation read; never cached with the Demo chat.
    var usage: MessageUsage? = nil
    var trace: MessageTrace? = nil
    var traceUnforwarded = false
    var startsAgentTurn = false
    var localFiles: [ChatLocalFile] = []
    /// Where a gadget conversation message came from; never cached with the Demo chat.
    var gadget: GadgetOrigin? = nil
    /// A finished Call in Main Chat; never cached with the Demo chat.
    var call: CallRecord? = nil
    /// Who typed it in a shared gadget's conversation; never cached with the Demo chat.
    var author: MessageAuthor? = nil
    var sticker: String? = nil
    var driveFile: DriveFileReference? = nil
    var voiceNote: VoiceNote? = nil
    var localVoice: URL? = nil
    var miniGameMessage: MiniGameMessage? = nil
    var groupEvent: GroupEvent? = nil
    var taskResult: TaskResultLink? = nil
    var addressedTo: String? = nil
    var mentions: [MessageMention] = []
    /// A local voice message: it waits for its transcript even when it carries files.
    var spoken = false
    var bodyUnavailable = false
    var clientMessageId: String?
    var delivery: OutgoingDelivery?
    var outboxPosition: ChatOutboxPosition?
    var rowKey: String?
    var replyOpen = false

    private enum CodingKeys: String, CodingKey { case id, role, text, createdAt }

    init(id: String = UUID().uuidString, role: String, text: String, files: [DeliveredFile] = [], actions: [ClientAction] = [], products: [ProductSelection] = [], browserViews: [BrowserCard] = [], sequence: Int? = nil, status: String? = nil, createdAt: Date? = Date(), usage: MessageUsage? = nil, gadget: GadgetOrigin? = nil, call: CallRecord? = nil, author: MessageAuthor? = nil) {
        self.id = id; self.role = role; self.text = text; self.files = files; self.actions = actions; self.products = products; self.browserViews = browserViews; self.sequence = sequence; self.status = status
        self.createdAt = createdAt; self.usage = usage; self.gadget = gadget; self.call = call; self.author = author
    }

    init(_ message: ConversationMessage) {
        self.init(id: message.id, role: message.role, text: message.text, files: message.files, actions: message.actions, products: message.products, browserViews: message.browserViews, sequence: message.sequence, status: message.status, createdAt: ChatDayContext.parse(message.createdAt), usage: message.usage, gadget: message.gadget, call: message.call, author: message.author)
        replyError = message.replyError
        clientMessageId = message.clientMessageId
        sticker = message.sticker
        driveFile = message.driveFile
        voiceNote = message.voiceNote
        miniGameMessage = message.miniGameMessage
        groupEvent = message.groupEvent
        taskResult = message.taskResult
        addressedTo = message.addressedTo
        mentions = message.mentions
        spoken = message.spoken
        bodyUnavailable = message.bodyUnavailable
        trace = message.trace
    }

    init(_ message: StoreMessage) {
        self.init(id: message.id, role: message.role, text: message.text, files: message.files, actions: message.actions, products: message.products, browserViews: message.browserViews, sequence: message.sequence, status: message.status, createdAt: ChatDayContext.parse(message.createdAt), usage: message.usage, gadget: message.gadget, call: message.call, author: message.author)
        replyError = message.replyError
        clientMessageId = message.clientMessageId
        sticker = message.sticker
        driveFile = message.driveFile
        voiceNote = message.voiceNote
        miniGameMessage = message.miniGameMessage
        groupEvent = message.groupEvent
        taskResult = message.taskResult
        addressedTo = message.addressedTo
        mentions = message.mentions
        spoken = message.spoken
        bodyUnavailable = message.bodyUnavailable
        trace = message.trace
    }

    var isAgentQuestion: Bool {
        role == "user" && sticker == nil &&
            (addressedTo == "agent" || MainChatMentions.startsWithAgentMention(MessageQuote.message(text).body))
    }

    /// Who wrote someone else's message, which then sits on the left with their picture and name (contracts/family.md,
    /// Others' messages on the left): a user message whose author is not the reader, typed or said to a gadget. Nil puts
    /// it on the right as the reader's own; gadget event lines, Live and Call rows keep their own rows.
    var othersAuthor: MessageAuthor? {
        guard role == "user", call == nil, let author, !author.isSelf else { return nil }
        switch gadget {
        case nil, .voice?: return author
        default: return nil
        }
    }

    var isOwn: Bool { role == "user" && author?.isSelf != false }

    func unreadRole(othersCount: Bool) -> String {
        if taskResult?.countsAsUnread == false { return "system" }
        return othersCount && othersAuthor != nil ? "assistant" : role
    }

    /// Finished replies with text show the action row (contracts/message-actions.md).
    var showsReplyActions: Bool { role == "assistant" && status == "completed" && !text.isEmpty }
    var replyFooter: ReplyFooter {
        if replyOpen { return .activity }
        if showsReplyActions { return .actions }
        return replyNotice.map(ReplyFooter.ended) ?? .reserved
    }

    var actionText: String {
        text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? (files.map(\.name) + localFiles.map(\.file.name)).joined(separator: "\n")
            : role == "user" ? MessageQuote.message(text).body : text
    }

    var hasContent: Bool { !text.isEmpty || voiceNote != nil || !files.isEmpty || !localFiles.isEmpty || !actions.isEmpty || !products.isEmpty || !browserViews.isEmpty || taskResult != nil }
    /// A reply that ended without finishing shows this line under it, with no action.
    var replyNotice: String? {
        if bodyUnavailable && text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { return String(localized: "Message unavailable") }
        guard role == "assistant" else { return nil }
        if status == "failed", let notice = ReplyError.notice(replyError) { return notice }
        return status == "failed" ? String(localized: "Reply failed") : status == "cancelled" ? String(localized: "Reply stopped") : nil
    }
    /// Kept in the list even without content, so its ending stays visible. A gadget event or
    /// Live session or Call is listed for its row; a finished empty reply is not (the gadget stayed quiet).
    var isListed: Bool { hasContent || replyNotice != nil || (role == "user" && (gadget != nil || call != nil)) || groupEvent != nil }
    /// A sent voice message whose transcript has not arrived yet: shown as "…". A Call or a
    /// gadget's Live session is also a user message without text, but it is finished.
    var awaitsTranscript: Bool { voiceNote == nil && !bodyUnavailable && delivery?.phase != .failed && role == "user" && text.isEmpty && call == nil && gadget == nil && (spoken || !hasContent) }
    var voiceFailed: Bool { voiceNote == nil && !bodyUnavailable && delivery?.phase == .failed && role == "user" && text.isEmpty && call == nil && gadget == nil && (spoken || !hasContent) }
    var isReplyPlaceholder: Bool { role == "assistant" && replyOpen && !isListed }
}

enum ChatRowIdentity {
    static func preferred(_ message: ChatMessage) -> String {
        message.rowKey ?? (message.role == "user" ? message.clientMessageId ?? message.delivery?.clientId ?? message.id : message.id)
    }

    static func rowIDs(_ messages: [ChatMessage]) -> [String] {
        var used = Set<String>()
        return messages.map { message in
            let preferred = preferred(message)
            var id = used.contains(preferred) ? message.id : preferred
            while !used.insert(id).inserted { id += "+" }
            return id
        }
    }
}

enum ChatDeliveryProjection {
    static func matches(_ message: ChatMessage, delivery: OutgoingDelivery) -> Bool {
        guard message.role == "user", message.othersAuthor == nil else { return false }
        if let clientID = message.clientMessageId { return clientID == delivery.clientId }
        if message.id == delivery.serverMessageId { return true }
        return message.delivery?.scope == delivery.scope && message.delivery?.clientId == delivery.clientId
    }

    static func merged(_ canonical: ChatMessage, with item: ChatMessage) -> ChatMessage {
        guard let delivery = item.delivery else { return canonical }
        var row = canonical
        var strongest = delivery
        if let previous = row.delivery, previous.phase == .accepted || (delivery.phase != .accepted && previous.attempt > delivery.attempt) { strongest = previous }
        if row.sequence != nil {
            strongest = strongest.reduced(.init(.messageObserved, scope: strongest.scope, clientId: strongest.clientId,
                messageId: row.id, role: row.role, messageClientId: row.clientMessageId)) ?? strongest
        }
        row.delivery = strongest
        row.startsAgentTurn = item.startsAgentTurn
        row.addressedTo = row.addressedTo ?? item.addressedTo
        if row.mentions.isEmpty { row.mentions = item.mentions }
        row.driveFile = row.driveFile ?? item.driveFile
        row.voiceNote = row.voiceNote ?? item.voiceNote
        row.localVoice = item.localVoice
        if row.id == item.id && !row.bodyUnavailable { row.miniGameMessage = row.miniGameMessage ?? item.miniGameMessage }
        row.trace = row.trace ?? item.trace
        row.localFiles = item.localFiles
        let existing = Set(row.files.map(\.id))
        row.files += item.files.filter { !existing.contains($0.id) }
        if row.text.isEmpty { row.text = item.text }
        return row
    }
}

struct ChatReplySlot: Equatable {
    let row: ChatMessage
    let after: String?
}

enum ChatTimelineRows {
    static func message(_ entry: TimelineEntry<ChatMessage>, canonical: ChatMessage? = nil) -> ChatMessage {
        var row: ChatMessage
        if let server = entry.server {
            row = canonical ?? ChatMessage(server)
            if let sequence = entry.sequence { row.sequence = sequence }
            if let local = entry.local { row = ChatDeliveryProjection.merged(row, with: local) }
            if let shown = entry.shownAt, shown != server.createdAt {
                row.createdAt = ChatDayContext.parse(shown) ?? row.createdAt
            }
        } else if let local = entry.local {
            row = local
        } else {
            row = ChatMessage(id: entry.key, role: "assistant", text: "", status: "streaming", createdAt: ChatDayContext.parse(entry.shownAt))
        }
        row.rowKey = entry.key
        row.replyOpen = entry.open
        return row
    }

    static func shown(_ entries: [TimelineEntry<ChatMessage>], row: (TimelineEntry<ChatMessage>) -> ChatMessage = { ChatTimelineRows.message($0) }) -> (messages: [ChatMessage], slots: [ChatReplySlot]) {
        var listed: [ChatMessage] = [], slots: [ChatReplySlot] = []
        var previous: String?
        let newest = entries.last { $0.kind == .reply && $0.open }?.key
        for entry in entries {
            if entry.kind == .message || entry.shows {
                var message = row(entry)
                if message.replyOpen, entry.key != newest { message.replyOpen = false }
                listed.append(message)
            } else if entry.open { slots.append(ChatReplySlot(row: row(entry), after: previous)) }
            else { continue }
            previous = entry.key
        }
        return (listed, slots)
    }

    static func send(_ item: ChatMessage, delivery: OutgoingDelivery, active: [String], copy: StoreMessage? = nil, placed: Bool = false) -> TimelineSend<ChatMessage> {
        let phase: TimelinePhase = delivery.phase == .accepted ? .sent : delivery.phase == .failed ? .failed : .sending
        let run = item.startsAgentTurn && phase == .sent ? delivery.receiptKey : nil
        return TimelineSend(clientId: delivery.clientId, phase: phase, wantsReply: run.map(active.contains) == true, local: item,
                            serverMessageId: delivery.serverMessageId ?? copy?.id, sequence: placed ? copy?.sequence : nil,
                            submissionId: run, shownAt: item.createdAt?.formatted(.iso8601))
    }

    static func rows(_ messages: [ChatMessage], slots: [ChatReplySlot]) -> [ChatMessage] {
        guard !slots.isEmpty else { return messages }
        var rows = messages
        for slot in slots {
            let after = slot.after.flatMap { key in rows.firstIndex { ($0.rowKey ?? $0.id) == key } }
            rows.insert(slot.row, at: after.map { $0 + 1 } ?? (slot.after == nil ? rows.startIndex : rows.endIndex))
        }
        return rows
    }

    static func overlay(_ rows: [ChatMessage], local: [ChatMessage]) -> [ChatMessage] {
        guard !local.isEmpty else { return rows }
        var shown = rows
        for item in local {
            guard let delivery = item.delivery else { if !shown.contains(where: { $0.id == item.id }) { shown.append(item) }; continue }
            var row = item
            if let index = shown.firstIndex(where: { $0.rowKey == delivery.clientId }) ?? shown.firstIndex(where: { ChatDeliveryProjection.matches($0, delivery: delivery) }) {
                if shown[index].id != item.id { row = ChatDeliveryProjection.merged(shown[index], with: item) }
                row.rowKey = shown[index].rowKey ?? delivery.clientId
                row.replyOpen = shown[index].replyOpen
                shown[index] = row
            } else {
                row.rowKey = delivery.clientId
                shown.append(row)
            }
        }
        return shown
    }
}

struct ChatTimelineFeed {
    private var timeline = ChatTimeline<ChatMessage>()
    private var sends: Set<String> = []
    private var stored: [String: (source: StoreMessage, message: ChatMessage)] = [:]
    private var shown: [String: (source: TimelineEntry<ChatMessage>, message: ChatMessage)] = [:]

    mutating func read(_ conversation: MessageStore) -> [ChatMessage] {
        let known = stored
        var converted: [String: (source: StoreMessage, message: ChatMessage)] = [:]
        let messages = conversation.messages.map { source in
            let message = known[source.id].flatMap { $0.source == source ? $0.message : nil } ?? ChatMessage(source)
            converted[source.id] = (source, message)
            return message
        }
        stored = converted
        timeline.runs(Set(conversation.active))
        timeline.rows(conversation.messages.map { TimelineRow($0, placed: conversation.isPlaced($0.id), submissionId: conversation.submission(of: $0.id)) })
        return messages
    }

    mutating func send(_ local: [ChatMessage], _ conversation: MessageStore) {
        let copies = Dictionary(conversation.messages.compactMap { copy in copy.clientMessageId.map { ($0, copy) } }, uniquingKeysWith: { first, _ in first })
        var items: [(delivery: OutgoingDelivery, message: ChatMessage)] = []
        var places: [String: Int] = [:]
        for item in local {
            guard let delivery = item.delivery else { continue }
            if let place = places[delivery.clientId] {
                if delivery.phase == .accepted, items[place].delivery.phase != .accepted { items[place] = (delivery, item) }
            } else {
                places[delivery.clientId] = items.count
                items.append((delivery, item))
            }
        }
        for item in items {
            let copy = copies[item.delivery.clientId]
            timeline.send(ChatTimelineRows.send(item.message, delivery: item.delivery, active: conversation.active, copy: copy,
                                                placed: copy.map { conversation.isPlaced($0.id) } ?? false))
        }
        let sent = Set(places.keys)
        for id in sends.subtracting(sent) { timeline.delivered(id); timeline.discard(id) }
        sends = sent
    }

    mutating func settle(_ conversation: MessageStore) {
        timeline.runs(Set(conversation.active))
        timeline.settle()
    }

    mutating func remove(_ ids: Set<String>) { timeline.remove(ids) }

    mutating func discard(_ clientId: String) { timeline.discard(clientId) }

    mutating func rows() -> (messages: [ChatMessage], slots: [ChatReplySlot]) {
        let known = shown, canonical = stored
        var converted: [String: (source: TimelineEntry<ChatMessage>, message: ChatMessage)] = [:]
        let result = ChatTimelineRows.shown(timeline.entries) { entry in
            let message = known[entry.key].flatMap { $0.source == entry ? $0.message : nil }
                ?? ChatTimelineRows.message(entry, canonical: entry.server.flatMap { server in canonical[server.id].flatMap { $0.source == server ? $0.message : nil } })
            converted[entry.key] = (entry, message)
            return message
        }
        shown = converted
        return result
    }
}

/// Connection trouble, shown as one thin line above the composer.
enum ChatConnection: Equatable { case reconnecting, unreachable }

@MainActor @Observable
final class AppModel {
    #if os(iOS) && !targetEnvironment(macCatalyst)
    let miniGameChat = MiniGameChat()
    #endif
    let chatOutbox = ChatOutbox()
    let driveWriting = DriveWritingStore()
    let replyFeedback = ReplyFeedbackCache()
    let deviceData: DeviceDataService
    let deviceRecoveries: DeviceRecoveriesModel
    let readState = ReadStateModel()
    let mainChatSync = MainChatSyncEngine()
    @ObservationIgnored let fileWork = SharedFileWork()
    var driveSkillsSnapshot: (context: DriveLinkContext, listing: DriveSkillListing)?
    @ObservationIgnored var driveSkillsRequest = 0
    @ObservationIgnored var driveSkillsApplied = 0
    var pendingSkillDraft: DriveLinkContext?
    let viewing = SessionViewing()
    let groupDrafts = GroupListDrafts()
    let starredGroups = StarredGroups()
    var viewedSession: String? { viewing.sessionId(mainChat: readState.mainChat?.conversationId) }
    /// The one `GET /events` stream and the screens it refreshes (contracts/sync.md).
    @ObservationIgnored let sync = SyncModel()
    @ObservationIgnored let presence = MemberPresence()
    private(set) var preparingDeviceRecoveryID: String?
    let connectors: ConnectorsModel
    /// The Family, its members, invites and the contexts to switch to (contracts/family.md).
    let family = FamilyModel()
    let groupUsage = GroupUsageModel()

    // MARK: Someone who joined only for the Family

    /// The account set up Impo for itself or used it (the server's `onboarded`); joining a Family never sets it.
    private(set) var personalSetUp = UserDefaults.standard.bool(forKey: "instant.personalSetUp")
    /// Joined a Family and never set up Impo for themselves: the whole app is the Family's and there is nothing to
    /// switch to (contracts/family-everyday.md, One app, one owner at a time).
    /// Before this launch's profile answers it follows the kept state (`familyShown`), so a reopened Family opens at once.
    var familyOnly: Bool { useLiveBackend && familyShown && !personalSetUp }
    var needsPersonalSetupWithoutGroup: Bool {
        familyOnly && family.contextsLoaded && familyOnlyOwner == nil
    }
    /// The Family open at the last launch opens at a cold start without waiting for the profile
    /// (`SpaceLookRules.opensKeptFamily`); a closed gate then shows setup with the notice.
    var opensKeptFamily: Bool { SpaceLookRules.opensKeptFamily(accountSpaces, activeOwner: activeOwnerID) }
    /// Setting up an own agent, offered by the space switch to someone with only a Family. Setup runs in Personal.
    private(set) var showPersonalSetup = false
    func startPersonalSetup() {
        guard familyOnly else { return }
        showPersonalSetup = true
        switchContext(to: nil)
    }
    /// Setup closed before it finished: back to the Family.
    func closePersonalSetup() {
        showPersonalSetup = false
        enterFamilyIfOnly()
    }
    /// Setup finished: the person now has their own space and stays in it.
    func personalSetupFinished() { showPersonalSetup = false }
    /// Someone with only a Family is always in it, also when the space saved on this iPhone was Personal; never in one
    /// that refused during this launch (`refusedFamilies`), which would loop: 403, Personal, entered again, 403.
    func enterFamilyIfOnly() {
        guard familyOnly, !showPersonalSetup, activeOwnerID == nil, let id = familyOnlyOwner else { return }
        switchContext(to: id)
    }
    /// Families that refused during this launch, by owner id in lower case: 403 `owner_unavailable` (contracts/family.md,
    /// Active context), and an open one that went with the gate or left the list. The app never enters one by itself
    /// again in this launch, even while `GET /contexts` still lists it; the person's own switch, a join, a notification
    /// tap or an offer still opens it. Kept in memory only: a new launch, a sign-out or another account forgets them.
    private(set) var refusedFamilies: Set<String> = []
    /// The Family someone with only a Family is put into now (`familyOnlyOwner(contexts:family:refused:)`).
    var familyOnlyOwner: String? { Self.familyOnlyOwner(contexts: family.contexts, family: family.family, refused: refusedFamilies) }
    /// The Family someone with only a Family is put into: the first listed, else the one read; never one that refused
    /// during this launch. Nil when there is none to enter: setup shows, with the notice.
    nonisolated static func familyOnlyOwner(contexts: [OwnerContext], family: Family?, refused: Set<String>) -> String? {
        let open = { (owner: String) in !refused.contains(owner.lowercased()) }
        return FamilyRules.familyContexts(contexts).first { open($0.ownerId) }?.ownerId ?? family.flatMap { open($0.id) ? $0.id : nil }
    }
    /// Photo Recap was opened or shown on this iPhone in this sign-in (MyPhotosRules); sets nothing on the account.
    /// Showing it counts: turning search off keeps the page open, to turn it on again.
    var myPhotosOpened = false
    func myPhotosShown() {
        if !myPhotosOpened { myPhotosOpened = true }
        // Photo questions and the profile need this iPhone registered for the person's own agent, also for someone who
        // never opened their own Main Chat (invited to a Family, no Personal setup).
        startDeviceConnection()
    }
    /// Whether this server hands out the photo models is in the profile, and the profile may have been read before
    /// it did (contracts/photo-intelligence.md, Turning search on). While Photo Recap says "not available" it reads
    /// the profile again: when it opens, when the app comes back, and on Check again.
    func recheckPhotoModels() async {
        guard myPhotosOpened, !photoModelsAvailable else { return }
        await refreshProfile()
    }
    /// The connection that registers this iPhone and answers device tool calls is running (tests).
    var deviceConnectionStarted: Bool { deviceTask != nil }
    /// How often a `deviceInvocations` notice woke the device connection (tests).
    @ObservationIgnored private(set) var deviceWakes = 0
    @ObservationIgnored private var syncRegistered = false
    /// The server hands out the on-device photo models (contracts/photo-intelligence.md, Turning search on).
    private(set) var photoModelsAvailable = false
    /// The signed-in account Photo Recap indexes for; nil when nobody is signed in.
    var photosAccount: MyPhotosIndex.Account? {
        guard let scope = accountScope, let url = try? endpoint() else { return nil }
        return MyPhotosIndex.Account(scope: scope, endpoint: url)
    }
    /// Joining with an invite code, shown over whatever the app shows below it.
    var familyJoin: FamilyJoinFlow?
    /// A join waiting for the person to sign in with the account they already have.
    var pendingJoin: FamilyJoinFlow?
    let copiedInvite = CopiedInviteWatch()

    /// A join needs a signed-in person: the welcome screen moves on to the app's sign-in (phone first, Apple, Google
    /// or email), which says which Family is waiting.
    func showSignInForJoin() { if onboardingStep == 0 { onboardingStep = 1 } }
    /// Who invited the holder of this code, read before anyone signs in: no account and no token are sent.
    func checkInviteCode(_ code: String) async throws -> GroupInvitePreview {
        try await InstantClient.checkInviteCode(code, baseURL: try codeCheckEndpoint(), session: session)
    }
    #if DEBUG
    nonisolated static let releaseBuild = false
    #else
    nonisolated static let releaseBuild = true
    #endif
    /// Where a code check goes. A Release build talks only to production, but until a sign-in sets `backendURL`
    /// (`didSignIn`) it still holds the local development default, so a signed-out check goes to production
    /// directly. A Debug build checks against whatever server it is set to.
    func codeCheckEndpoint(release: Bool = AppModel.releaseBuild) throws -> URL {
        if release, !useLiveBackend, let production = URL(string: Self.productionServerURL) { return production }
        return try endpoint()
    }

    /// Signed in for real, so a join acts as this person (never the local development identity).
    var joinSignedIn: Bool { ClerkConfig.isConfigured ? (usesRealAuth && listeningAuthorizationID != nil) : accountScope != nil }



    /// `keepJoin`: an account change in the middle of a join (signing in as the invited person) keeps the
    /// join and its code; only a sign-out ends it.
    private func resetFamilyState(keepJoin: Bool = false) {
        showPersonalSetup = false
        groupNavigationRequest = nil
        pendingSkillDraft = nil
        driveSkillsSnapshot = nil
        if !keepJoin { familyJoin = nil; pendingJoin = nil }
        personalSetUp = false; UserDefaults.standard.removeObject(forKey: "instant.personalSetUp")
        myPhotosOpened = false; photoModelsAvailable = false
    }
    /// The active context's owner, sent as `Impo-Owner`; nil is Personal and sends no header, as before.
    /// It is part of `listeningScope`, so every cache and every stale-response check is per owner.
    private(set) var activeOwnerID: String?
    /// The account may see Family (`AccountProfile.family`); without it the app looks exactly as today.
    /// Only this launch's profile read sets it, never a value kept on the device: the gate can close between launches
    /// (contracts/family.md, Feature gate). Until that read answers, only the space and switch this account had at the
    /// last launch show (`ownerSwitchShown`, `SpaceLookRules`); an account that never had them sees no Family.
    private(set) var familyEnabled = false
    /// This launch's `GET /profile` answered, so `familyEnabled` is this launch's gate and no longer unknown.
    private(set) var familyGateRead = false
    /// The kept looks of the signed-in account (contracts/family-everyday.md, The switch's look). Read through
    /// `accountSpaces`, which never hands one account's looks to another.
    private(set) var keptSpaces: KeptSpaces?
    nonisolated static let keptSpacesKey = "instant.spaces"
    var accountSpaces: KeptSpaces? { SpaceLookRules.kept(keptSpaces, account: accountScope) }
    private var modeKnown = false
    /// Family as this device knows it now: this launch's gate once the profile answered; before that, what this account
    /// had at its last launch (a Family open, or the switch). Family entry points follow it, so a reopened Family never
    /// shows "Join a Family" or "You're not in a Family" for a moment, and an account that never had Family sees none.
    var familyShown: Bool { familyGateRead ? familyEnabled : (isFamilyContext || accountSpaces?.switchShown == true) }

    /// Lists that belong to one owner (Today, conversations and Triggers, Gadgets, Memories) follow a switch in the same
    /// change as the switch: they hold the new owner's data or nothing, so no frame draws the previous owner's lists.
    @ObservationIgnored private var ownerFollower: (@MainActor (String?, InstantClient?) -> Void)?
    /// Once at launch, with the app's owner-bound models.
    func followOwner(tasks: ConversationsModel, gadgets: GadgetsModel, today: TodayModel, memories: MemoriesModel) {
        StickerStore.shared.connect { [weak self] in
            StickerContext(client: self?.listeningClient(), owner: self?.activeOwnerID, account: self?.accountScope)
        }
        ownerFollower = { scope, client in
            VoiceNotePlayer.shared.follow(scope)
            tasks.configure(scope: scope); gadgets.configure(scope: scope)
            today.configure(scope: scope, client: client); memories.configure(scope: scope, client: client)
        }
        ownerFollower?(listeningScope, listeningClient())
    }

    var ownerSwitchShown: Bool { familyShown }

    /// Read state follows the open space; its list of spaces and the app badge follow the signed-in account.
    func configureReadState() {
        readState.configure(scope: listeningScope, account: accountScope, owner: activeOwnerID, client: listeningClient())
        configureMessageSync()
    }
    /// What the switch draws now: the open space only, from this launch's reads of that space or its kept look.
    var switchLook: SwitchLook {
        let owner = activeOwnerID?.lowercased()
        let listed = owner.flatMap { id in family.contexts.first { $0.ownerId.lowercased() == id } }
        return SpaceLookRules.look(owner: owner,
                                   listedName: listed?.name, listedPicture: listed.map(\.picture),
                                   read: familyRead, kept: accountSpaces?.looks[SpaceLookRules.key(owner)])
    }
    /// The Family `FamilyModel` read last, with its people; another Family's look never comes from it.
    var familyRead: SpaceLookRules.ReadFamily? {
        guard family.membersLoaded, let group = family.family else { return nil }
        return SpaceLookRules.ReadFamily(id: group.id, name: group.name, people: SpaceLookRules.people(family.members), picture: group.picture,
                                         boosted: group.boosted)
    }
    func groupBoosted(_ owner: String?) -> Bool? {
        guard let owner = owner?.lowercased() else { return nil }
        if let group = family.family, group.id.lowercased() == owner { return group.boosted }
        if let listed = family.contexts.first(where: { $0.ownerId.lowercased() == owner }), let boosted = listed.boosted { return boosted }
        return accountSpaces?.looks[SpaceLookRules.key(owner)]?.boosted
    }
    /// How many people joined a Family, as far as this device knows: the read Family's, else its kept look's.
    func familyPeopleCount(_ owner: String) -> Int? {
        if let read = familyRead, read.id.lowercased() == owner.lowercased() { return read.people.count }
        if let group = family.openFamily(owner) { return group.members }
        let kept = accountSpaces?.looks[SpaceLookRules.key(owner)]
        return kept?.people?.count ?? kept?.memberCount
    }
    /// The Families listed last, for the switch's menu before this launch's `GET /contexts` answers.
    var keptFamilies: [(id: String, name: String)] { SpaceLookRules.keptFamilies(accountSpaces) }
    var switchFamilies: [(id: String, name: String)] {
        let listed = family.familyContexts.map { (id: $0.ownerId, name: $0.name) }
        if family.contextsLoaded || !listed.isEmpty { return listed }
        if !keptFamilies.isEmpty { return keptFamilies }
        if let read = family.family { return [(id: read.id, name: read.name)] }
        if let id = activeOwnerID { return [(id: id, name: activeFamilyName ?? FamilyText.family)] }
        return []
    }
    var sidebarSpaces: SidebarSpaceRules.Rows {
        guard ownerSwitchShown else { return .none }
        return SpaceLookRules.sidebarSpaces(accountSpaces, personal: !familyOnly, families: switchFamilies, read: readState.spaces, active: activeOwnerID)
    }
    var shareSpaces: [ShareSpaceRules.Space] {
        let spaces = ShareSpaceRules.spaces(personal: true, families: familyShown ? switchFamilies : [], activeOwner: activeOwnerID)
        return GroupListRules.sort(spaces, activity: accountSpaces?.activity ?? [:])
    }
    var groupWorkAccess: GroupWorkAccess { groupWorkAccess(for: activeOwnerID) }
    func groupWorkAccess(for owner: String?) -> GroupWorkAccess {
        family.workAccess(for: owner, kept: accountSpaces?.looks[SpaceLookRules.key(owner)])
    }
    var shareSpacesKnown: Bool {
        ShareSpaceRules.known(contextsRead: family.contextsLoaded || family.loadError != nil, keptFamily: !keptFamilies.isEmpty,
                              familyOff: familyGateRead && !familyEnabled)
    }
    func spaceLook(_ owner: String?) -> SwitchLook {
        let key = SpaceLookRules.key(owner)
        guard key != SpaceLookRules.key(activeOwnerID) else { return switchLook }
        let kept = accountSpaces?.looks[key]
        let listed = family.contexts.first { SpaceLookRules.key($0.ownerId) == key }
        return SpaceLookRules.look(owner: owner,
                                   listedName: listed?.name, listedPicture: listed.map(\.picture),
                                   read: familyRead, kept: kept)
    }

    private func updateKept(_ change: (KeptSpaces) -> KeptSpaces) {
        guard let account = accountScope else { return }
        let next = change(SpaceLookRules.kept(keptSpaces, account: account) ?? KeptSpaces(account: account))
        guard next != keptSpaces else { return }
        keptSpaces = next
        defaults.set(try? JSONEncoder().encode(next), forKey: Self.keptSpacesKey)
    }
    private func keepMode() {
        guard modeKnown else { return }
        updateKept { SpaceLookRules.withMode($0, owner: activeOwnerID, mode: mode) }
    }

    var groupAgentName: String { assistantName }

    private func applyKeptMode(resetIfUnknown: Bool) {
        if let kept = accountSpaces?.looks[SpaceLookRules.key(activeOwnerID)]?.mode, ["Balanced", "Power"].contains(kept) {
            mode = kept
            modeKnown = true
        } else if resetIfUnknown {
            mode = "Balanced"
            modeKnown = false
        }
    }
    /// `GET /contexts` and the Family reads answered (`FamilyModel.refresh`): keep every listed Family's name, the read
    /// Family's people, and whether the switch shows.
    func keepFamilyLooks() {
        guard family.contextsLoaded else { return }
        let contexts = family.contexts, read = familyRead, shown = ownerSwitchShown
        let listed = Set(family.familyContexts.map { SpaceLookRules.key($0.ownerId) })
        for owner in accountSpaces?.families ?? [] where !listed.contains(owner) { dropGroupCache(owner) }
        let seen = readState.spaces
        let listedReads = seen.filter { $0.ownerId == seen.first?.ownerId || listed.contains(SpaceLookRules.key($0.ownerId)) }
        updateKept {
            let kept = SpaceLookRules.updated($0, contexts: contexts, read: read, switchShown: shown)
            return SpaceLookRules.withReadMessages(kept, read: listedReads, includesFamilies: true, refused: refusedFamilies)
        }
    }
    /// Shown once after the app fell back to Personal or the person left the Family.
    var familyNotice: String?
    var isFamilyContext: Bool { activeOwnerID != nil }
    func groupMembers(_ owner: String) -> [LookPerson] {
        if let read = familyRead, read.id.lowercased() == owner.lowercased() { return read.people }
        return accountSpaces?.looks[SpaceLookRules.key(owner)]?.people ?? []
    }

    func canRenameGroup(_ owner: String) -> Bool {
        let key = SpaceLookRules.key(owner)
        guard !refusedFamilies.contains(key) else { return false }
        let listed = family.familyContexts.first { SpaceLookRules.key($0.ownerId) == key }
        guard !family.contextsLoaded || listed != nil else { return false }
        let role = (listed?.role ?? family.openFamily(owner)?.role ?? accountSpaces?.looks[key]?.role)?.lowercased()
        return role == "owner" || role == "admin" || role == "member"
    }

    func keepGroupName(_ group: Family) {
        let key = SpaceLookRules.key(group.id)
        guard accountSpaces?.looks[key] != nil else { return }
        updateKept { kept in
            var updated = kept
            updated.looks[key]?.familyName = group.name
            updated.looks[key]?.picture = group.picture
            updated.looks[key]?.boosted = group.boosted
            return updated
        }
    }

    func groupForInvite(_ owner: String) -> Family? {
        if let group = family.openFamily(owner) { return group.managesGroup ? group : nil }
        guard let look = accountSpaces?.looks[SpaceLookRules.key(owner)], look.role == "owner",
              let name = look.familyName, let count = look.people?.count ?? look.memberCount else { return nil }
        let viewer = look.people?.first { $0.isSelf == true }
        return Family(id: owner, name: name, role: "owner",
                      owner: FamilyPerson(userId: accountId ?? "", name: viewer?.name ?? accountName, imageUrl: viewer?.imageUrl, isSelf: true),
                      members: count)
    }

    func groupPreviewScope(_ owner: String?) -> String? {
        guard accountScope != nil, let url = try? endpoint() else { return nil }
        return url.absoluteString + "|" + activeIdentityTag + Self.ownerSuffix(owner)
    }

    func groupLastMessage(_ owner: String?, read: SpaceReadState?) -> SpaceLastMessageState? {
        if let owner, refusedFamilies.contains(owner.lowercased()) { return .empty }
        if mainChatSync.scope == accountScope, let id = messageOwner(owner), let database = mainChatSync.database {
            _ = mainChatSync.revision
            let latest = try? database.preview(owner: id) { message in
                GroupPreview.local(message, owner: id, viewer: groupPreviewViewerID, agent: assistantName, person: accountName)
            }
            if let latest { return .message(latest) }
            if mainChatSync.ready { return .empty }
        }
        let key = SpaceLookRules.key(owner)
        let context = family.contexts.first { SpaceLookRules.key($0.isFamily ? $0.ownerId : nil) == key }
        return GroupPreview.state(read: read, context: context, kept: accountSpaces?.lastMessages?[key])
    }

    var groupPreviewViewerID: String? {
        accountId ?? readState.spaces.first?.ownerId ?? family.contexts.first { !$0.isFamily }?.ownerId ?? accountSpaces?.viewerID
    }

    func groupOutgoingPreviews(_ owner: String?, scope: String) -> [GroupPreview.Outgoing] {
        guard owner.map({ !refusedFamilies.contains($0.lowercased()) }) ?? true else { return [] }
        _ = pendingInputsRevision
        var candidates = accountSpaces?.reconciledSends?[SpaceLookRules.key(owner)].map { [$0] } ?? []
        let accepted = (outgoingObject("instant.acceptedLiveInputs")?[scope] as? [Any]) ?? []
        let pending = outgoingObject("instant.pendingLiveInputs")?[scope].flatMap(decodedInput)
        candidates += (accepted.compactMap(decodedInput) + (pending.map { [$0] } ?? [])).compactMap {
            GroupPreview.Outgoing(localMessage($0, scope: scope))
        }
        let sequenceByID = Dictionary(chatOutbox.entries(scope).compactMap { entry in
            entry.receipt?.sequence.map { (entry.id, $0) }
        }, uniquingKeysWith: { _, recent in recent })
        candidates += chatOutbox.messages(scope).compactMap { GroupPreview.Outgoing($0, sequence: sequenceByID[$0.id]) }
        if owner == nil, let message = photoLife.outgoingMessage, let preview = GroupPreview.Outgoing(message) {
            candidates.append(preview)
        }
        return candidates
    }

    private func rememberReconciledPreview(_ local: [ChatMessage], canonical: [ChatMessage]) {
        guard !local.isEmpty else { return }
        let owner = activeOwnerID, key = SpaceLookRules.key(activeOwnerID)
        if let owner, refusedFamilies.contains(owner.lowercased()) { return }
        let state = groupLastMessage(owner, read: ReadStateRules.space(readState.spaces, owner: owner))
        let known = accountSpaces?.reconciledSends?[key]
        var newest = known
        for message in local {
            guard let delivery = message.delivery, delivery.phase == .accepted,
                  let echoed = canonical.first(where: { $0.isListed && ChatDeliveryProjection.matches($0, delivery: delivery) }),
                  let sequence = echoed.sequence, sequence > (newest?.sequence ?? -1),
                  let candidate = GroupPreview.Outgoing(message, sequence: sequence) else { continue }
            if case .message(let server) = state, !candidate.follows(server) { continue }
            newest = candidate
        }
        guard let newest, newest != known else { return }
        updateKept { spaces in
            var next = spaces
            next.reconciledSends = next.reconciledSends ?? [:]
            next.reconciledSends?[key] = newest
            return next
        }
    }

    private var familyChatRevision = 0
    private var familyChatOwners: Set<String> {
        get { _ = familyChatRevision; return Set(defaults.stringArray(forKey: "instant.familyChatOwners") ?? []) }
        set { defaults.set(newValue.sorted(), forKey: "instant.familyChatOwners"); familyChatRevision += 1 }
    }
    private var familyChatKey: String { activeOwnerID?.lowercased() ?? "" }
    private var familyChatRefusals: Set<String> = []
    var familyChatActive: Bool { isFamilyContext && gadgetMentionsAvailable }
    var gadgetMentionsAvailable: Bool {
        !familyChatRefusals.contains(familyChatKey)
            && (familyChatOwners.contains(familyChatKey) || familyChatOwners.contains(""))
    }
    var agentMentionName: String { MainChatMentions.agentName }
    /// Voice Calls are Personal only: the server refuses `POST /calls` with a Family owner.
    var callsAvailable: Bool { !isFamilyContext }
    /// Rewind is Personal only (contracts/family-everyday.md, One app): a Family shows Main Chat, Today and Gadgets,
    /// with no Rewind tab, record button or Rewind row, so a recording never has to ask whose space it is in.
    var rewindAvailable: Bool { !isFamilyContext }
    /// A Family's Map tab: where its members are (contracts/family-everyday.md, Map).
    var familyMapAvailable: Bool { isFamilyContext }
    /// Settings opens on Family (a Family alert was tapped, or the deletion flow links to it).
    var openFamily = false
    var sharedInboxRequest = UUID()
    private(set) var groupNavigationRequest: GroupNavigationRequest?
    var chatMessageRequest: String?

    func openGroupPage(tab: GroupTab = .chat, page: GroupRoute? = nil) {
        groupNavigationRequest = GroupNavigationRequest(owner: activeOwnerID, account: accountScope, tab: tab, page: page)
    }

    func rememberAdmittedGroup(_ group: Family) {
        familyEnabled = true; familyGateRead = true
        family.admitted(group)
        updateKept { SpaceLookRules.admitted(group, to: $0) }
    }

    func openRedeemedGroup(_ group: Family) {
        rememberAdmittedGroup(group)
        switchContext(to: group.id)
        openGroupPage()
        if let scope = listeningScope {
            background { app in
                guard app.listeningScope == scope else { return }
                async let profile = app.refreshProfile()
                async let roster: Void = app.family.refresh(using: app)
                _ = await (profile, roster)
            }
        }
    }

    func consumeGroupNavigationRequest(_ request: GroupNavigationRequest) {
        if groupNavigationRequest == request { groupNavigationRequest = nil }
    }
    /// The active context's name for the context mark: the Family's name, nil in Personal.
    var activeFamilyName: String? {
        guard let activeOwnerID else { return nil }
        return family.contexts.first { $0.ownerId.lowercased() == activeOwnerID.lowercased() }?.name
            ?? (family.family?.id.lowercased() == activeOwnerID.lowercased() ? family.family?.name : nil)
            ?? accountSpaces?.looks[SpaceLookRules.key(activeOwnerID)]?.familyName ?? FamilyText.family
    }

    /// One explicit action switches the context (contracts/family.md, Active context). Everything that shows
    /// context data follows `listeningScope`; this drops the visible Main Chat and shows the new owner's kept agent
    /// and look at once (none when this device has none yet), then reads them for the new one. Nothing else in the
    /// UI changes.
    func switchContext(to owner: String?) {
        let owner = owner?.lowercased()
        guard owner != activeOwnerID?.lowercased() else { return }
        // A way into a Family (the person's switch, a join, a notification tap, an offer, a retry) tries it again; the
        // app's own entry never targets a refused one (`familyOnlyOwner`). Another refusal records it again.
        if let owner { refusedFamilies.remove(owner) }
        keepMode()
        invalidateOperation()
        openedChatBinding = nil
        deviceToolStatus = nil
        activeOwnerID = owner
        groupUsage.close()
        sync.configure(scope: listeningScope)
        family.prepareGroupRead()
        if !groupTab.available(inFamily: isFamilyContext) { selectedTab = GroupTab.chat.rawValue }
        if let owner { defaults.set(owner, forKey: Self.activeOwnerKey) } else { defaults.removeObject(forKey: Self.activeOwnerKey) }
        // Back in that Family: its pinned work resumes there, so it is no longer waiting.
        if let owner, stranded.contains(where: { $0.ownerId == owner }) { stranded.removeAll { $0.ownerId == owner } }
        messages = []; resetConversation(); hasOlderMessages = false; liveSteps = []
        composerNotice = nil; connection = nil
        pendingBriefDraft = nil; pendingSkillDraft = nil; driveChatDraft = nil; notificationBriefID = nil; notificationScheduleID = nil
        // Main Chat in the same step: the space's stored conversation, or the loading state until its history answers;
        // never the opening for a moment, nor the previous space's chat.
        if useLiveBackend, let scope = conversationScope {
            configureMessageSync()
            if !showSyncedChat() { showStoredConversation(ConversationStore(scope: scope, createIfMissing: false)) }
            isLoadingHistory = true
        }
        applyKeptMode(resetIfUnknown: true)
        modeRevision += 1; modeBusy = false; modeAvailable = nil; modeError = nil
        agentModel = nil; modelCatalog = nil; modelCatalogRequest = UUID(); modelCatalogError = nil
        if let scope = listeningScope, let kept = keptOwnerProfiles[scope] {
            applyOwnerProfile(kept, fromRead: true)
            if owner == nil { applyPlan(personalPlan ?? kept.plan) }
            sync.applied(SyncResource.profile, version: ownerProfileVersions[scope])
        } else {
            applyPlan(owner == nil ? personalPlan : nil)
        }
        configureReadState()
        ownerFollower?(listeningScope, listeningClient())
        configureConnectors()
        guard useLiveBackend else { return }
        background { model in
            await model.openChatIfNeeded()
        }
    }

    func resetChatStorage() async {
        invalidateOperation()
        mainChatSync.configure(scope: nil)
        driveSkillsSnapshot = nil
        let removal = LocalStorage.discardChats()
        openedChatBinding = nil
        messages = []; resetConversation(); hasOlderMessages = false; liveSteps = []
        composerNotice = nil; connection = nil
        if useLiveBackend, let scope = conversationScope {
            configureMessageSync()
            if !showSyncedChat() { showStoredConversation(ConversationStore(scope: scope, createIfMissing: false)) }
            isLoadingHistory = true
            background { model in await model.openChatIfNeeded() }
        }
        await removal.value
    }

    /// Rewind audio of that owner still waiting on this iPhone.
    private static func hasQueuedRewinds(scope: String) -> Bool {
        guard let base = try? FileManager.default.url(for: .applicationSupportDirectory, in: .userDomainMask, appropriateFor: nil, create: false) else { return false }
        let hash = SHA256.hash(data: Data(scope.utf8)).map { String(format: "%02x", $0) }.joined()
        let directory = base.appendingPathComponent("Listening/\(hash)", isDirectory: true)
        guard FileManager.default.fileExists(atPath: directory.path) else { return false }
        return ((try? ListeningStore(existingDirectory: directory).storageBytes()) ?? 0) > 0
    }

    /// A request answered 403 `owner_unavailable`: back to Personal, read the contexts again, say why.
    @ObservationIgnored private var ownerObserver: NSObjectProtocol?
    func observeOwnerAvailability() {
        guard ownerObserver == nil else { return }
        ownerObserver = NotificationCenter.default.addObserver(forName: .instantOwnerUnavailable, object: nil, queue: .main) { [weak self] note in
            let owner = (note.object as? String)?.lowercased()
            MainActor.assumeIsolated {
                guard let self else { return }
                // Any Family that answered so is not entered by itself again in this launch, also one not open now
                // (pinned work of another Family); the open one is recorded as it goes (`contextUnavailable`).
                if let owner {
                    self.refusedFamilies.insert(owner)
                    self.dropGroupCache(owner)
                }
                guard let active = self.activeOwnerID, owner == nil || owner == active.lowercased() else { return }
                self.contextUnavailable()
            }
        }
    }
    nonisolated static func lostFamilyNotice(unavailable: Bool, waitingWork: Bool) -> String? {
        let lost = unavailable ? FamilyText.unavailableWithoutPersonal : nil
        guard waitingWork else { return lost }
        let queued = String(localized: "Unsent work stays here. Retry or delete it from Groups.")
        return [lost, queued].compactMap { $0 }.joined(separator: " ")
    }

    func contextUnavailable(unavailable: Bool = true) {
        guard let lost = activeOwnerID else { return }
        // Work started in the Family stays pinned to it: queued Rewind audio and an unsent message are never
        // re-routed to Personal and never deleted automatically. They wait for an explicit Retry or Delete.
        let waiting = waitingWork(owner: lost, name: activeFamilyName ?? FamilyText.family)
        // Refused (403 `owner_unavailable`, gate closed, no longer listed): not entered by itself again in this launch,
        // so someone with only a Family stays out with the notice instead of looping. Leaving is not a refusal.
        if unavailable { refusedFamilies.insert(lost.lowercased()) }
        dropGroupCache(lost)
        switchContext(to: nil)
        if let waiting { stranded.removeAll { $0.ownerId == waiting.ownerId }; stranded.append(waiting) }
        familyNotice = Self.lostFamilyNotice(unavailable: unavailable, waitingWork: waiting != nil)
        background { model in await model.family.refresh(using: model) }
    }

    func dropGroupCache(_ owner: String) {
        guard let accountScope else { return }
        let scope = accountScope + Self.ownerSuffix(owner)
        if driveSkillsSnapshot?.context.scope == scope { driveSkillsSnapshot = nil }
        keptOwnerProfiles[scope] = nil
        ownerProfileVersions[scope] = nil
        ConversationStore.dropKept(scope: scope)
        if mainChatSync.scope != accountScope { configureMessageSync() }
        if mainChatSync.scope == accountScope {
            mainChatSync.revoke(owner: owner.lowercased(), legacyScope: scope)
            if mainChatSync.ready || !mainChatSync.inventory.isEmpty { readState.useMainChatInventory(mainChatSync.inventory) }
        }
        updateKept { spaces in
            var next = spaces
            let key = SpaceLookRules.key(owner)
            next.lastMessages?[key] = nil
            next.reconciledSends?[key] = nil
            return next
        }
    }

    /// Unsynced work of a Family this person can no longer use, kept on this iPhone (contracts/family.md;
    /// coordinator rule: no automatic upload, no automatic deletion; explicit Retry or confirmed Delete).
    struct StrandedFamilyWork: Codable, Equatable, Identifiable {
        let ownerId: String
        let name: String
        var rewinds: Bool
        var message: Bool
        var id: String { ownerId }
    }
    var stranded: [StrandedFamilyWork] {
        get { _ = strandedRevision; return defaults.data(forKey: Self.strandedKey).flatMap { try? JSONDecoder().decode([StrandedFamilyWork].self, from: $0) } ?? [] }
        set { defaults.set(try? JSONEncoder().encode(newValue), forKey: Self.strandedKey); strandedRevision += 1 }
    }
    private var strandedRevision = 0
    nonisolated static let strandedKey = "instant.family.stranded"

    /// A Family the person lost while another context was active: keep any of its waiting work listed.
    func noteWaitingWork(owner: String, name: String) {
        guard let waiting = waitingWork(owner: owner.lowercased(), name: name) else { return }
        stranded.removeAll { $0.ownerId == waiting.ownerId }; stranded.append(waiting)
        familyNotice = Self.lostFamilyNotice(unavailable: false, waitingWork: true)
    }

    private func waitingWork(owner: String, name: String) -> StrandedFamilyWork? {
        guard let scope = accountScope, let url = try? endpoint() else { return nil }
        let rewinds = Self.hasQueuedRewinds(scope: scope + Self.ownerSuffix(owner))
        let message = pendingInputs[url.absoluteString + "|" + activeIdentityTag + Self.ownerSuffix(owner)] != nil
            || chatOutbox.hasUnsent(scope + Self.ownerSuffix(owner))
        return rewinds || message ? StrandedFamilyWork(ownerId: owner, name: name, rewinds: rewinds, message: message) : nil
    }

    /// Retry in the same Family: read the contexts again and, when the Family is listed, switch to it so its
    /// pinned work uploads under its own owner. Returns a message when it is still unavailable.
    func retryStranded(_ work: StrandedFamilyWork) async -> String? {
        // Read the list itself: a refresh running at the same time may keep an older one.
        guard let scope = accountScope, let api = accountClient(), let contexts = try? await api.contexts(), accountScope == scope,
              FamilyRules.restoredOwner(saved: work.ownerId, contexts: contexts) != nil else {
            await family.refresh(using: self)
            return FamilyText.stillUnavailable(work.name)
        }
        await family.refresh(using: self)
        stranded.removeAll { $0.ownerId == work.ownerId }
        switchContext(to: work.ownerId)
        openGroupPage()
        return nil
    }

    /// Deletes the Family's waiting Rewind audio and unsent message from this iPhone, after the person confirmed.
    func deleteStranded(_ work: StrandedFamilyWork, listening: ListeningModel) async throws {
        guard let scope = accountScope, let url = try? endpoint() else { return }
        try await listening.deleteLocalAccountData(scope: scope + Self.ownerSuffix(work.ownerId))
        try chatOutbox.discardAll(scope + Self.ownerSuffix(work.ownerId))
        var inputs = pendingInputs
        inputs.removeValue(forKey: url.absoluteString + "|" + activeIdentityTag + Self.ownerSuffix(work.ownerId))
        pendingInputs = inputs
        stranded.removeAll { $0.ownerId == work.ownerId }
    }

    nonisolated static let activeOwnerKey = "instant.family.activeOwner"
    let region: LanguageRegionModel
    let dictation = VoiceDictation()
    var calendarEnabled = false
    /// This iPhone is paired with an Apple Watch that does not have Impo yet; WatchBridge keeps it current (contracts/main-chat-opening.md).
    var watchAppMissing = false
    var remindersEnabled = false
    var contactsEnabled = false
    var deviceConnectionStatus = String(localized: "Connect your iPhone to use its data.")
    var deviceToolStatus: String?
    /// Intermediate steps of the reply in progress; shown while it runs, then dropped.
    var liveSteps: [StreamStep] = []
    @ObservationIgnored private var deviceTask: Task<Void, Never>?
    /// Wakes the device connection to read pending tool calls; fired by `deviceInvocations` notices.
    @ObservationIgnored private var deviceWake: AsyncStream<Void>.Continuation?
    @ObservationIgnored private(set) var deviceOperationID = UUID()
    @ObservationIgnored private var isForeground = true
    @ObservationIgnored private(set) var networkOffline = false
    var onboardingStep = 0
    var deletionNotice: SavedDeletion?
    var deletionCleanupError: String?
    struct SavedDeletion: Codable, Identifiable {
        var id: String { receipt.requestId }
        let receipt: AccountDeletionReceipt
        let endpoint: URL
        let scope: String
        let identity: String
        let localCleanupPending: Bool
    }
    private var savedDeletion: SavedDeletion? {
        get { defaults.data(forKey: "impo.accountDeletion.receipt").flatMap { try? JSONDecoder().decode(SavedDeletion.self, from: $0) } }
        set { defaults.set(newValue.flatMap { try? JSONEncoder().encode($0) }, forKey: "impo.accountDeletion.receipt") }
    }
    var isOnboarded = false
    let accountAccess = AccountAccessRecovery()
    let assistantName = String(localized: "Impo")
    var displayName = ""
    private(set) var profileDisplayName: String?
    var needsAccountName: Bool { AccountNameRules.needsName(profileDisplayName) }
    /// The user's city on the account profile (`PATCH /profile` `location`), manual or from this iPhone.
    var profileLocation: TodayLocation?
    /// True once a profile was read in this session, so an unknown city is not shown as none.
    var profileLoaded = false
    /// "you" when the name is unknown, for phrases like "What I know about you".
    var nameOrYou: String { displayName.isEmpty ? String(localized: "you") : displayName }
    var connectedServices: Set<String> = []
    var mode = "Balanced"
    var modeBusy = false
    private(set) var modeAvailable: Bool?
    var canSelectMode: Bool { !modeBusy && modeAvailable != false && listeningAuthorizationID != nil }
    var modeError: String?
    private var modeRevision = 0
    /// Server model list and the active owner's saved Power choice.
    var modelCatalog: ModelCatalog?
    private var modelCatalogLanguage: String?
    var availableModelCatalog: ModelCatalog? {
        let language = InterfaceLanguage.current
        guard modelCatalogLanguage == language, let modelCatalog else { return nil }
        return ModelCatalogPresentation.visible(modelCatalog, language: language)
    }
    var agentModel: String?
    var modelSummary: String {
        ModelCatalogPresentation.summary(mode: mode, model: agentModel, availableCatalog: availableModelCatalog, language: InterfaceLanguage.current)
    }
    @ObservationIgnored private var modelCatalogRequest = UUID()
    var modelCatalogError: String?
    /// The account's plan from the server (contracts/subscriptions.md); nil until a profile loaded, which counts as Free.
    var plan: AccountPlan?
    var powerNeedsBoost = 0
    var isPro: Bool { plan?.isPro == true }
    #if targetEnvironment(macCatalyst)
    var accountId: String? {
        didSet { if accountId != oldValue { CrashReporting.setAccount(accountId) } }
    }
    #else
    var accountId: String?
    #endif
    /// The paywall opens only for a reason: a Pro thing a Free user reached for.
    var paywall: ProPaywallReason?
    @ObservationIgnored var personalPlanOrder = ResponseOrder()
    @ObservationIgnored var personalSpeechInputOrder = ResponseOrder()
    private var billedPlan: (login: String, plan: AccountPlan)?
    private var billedPlanError: (login: String, message: String)?
    private var savedSpeechInput: (login: String, value: String)?
    var personalPlan: AccountPlan? {
        billedPlan?.login == listeningAuthorizationID ? billedPlan?.plan : nil
    }
    var personalRewindIsPro: Bool {
        if let personalPlan { return personalPlan.isPro }
        return accountScope.map { defaults.bool(forKey: "instant.personalPlanPro." + $0) } ?? false
    }
    var planError: String? {
        billedPlanError?.login == listeningAuthorizationID ? billedPlanError?.message : nil
    }
    var personalSpeechInput: String? {
        savedSpeechInput?.login == listeningAuthorizationID ? savedSpeechInput?.value : nil
    }
    func applyPersonalSpeechInput(_ value: String?, login: String) {
        guard listeningAuthorizationID == login, personalSpeechInput != value else { return }
        savedSpeechInput = value.map { (login, $0) }
    }
    func setPersonalPlanError(_ message: String?, login: String) {
        guard listeningAuthorizationID == login else { return }
        billedPlanError = message.map { (login, $0) }
    }
    func applyPersonalPlan(_ plan: AccountPlan, login: String) {
        guard listeningAuthorizationID == login, let scope = accountScope else { return }
        if personalPlan != plan { billedPlan = (login, plan) }
        defaults.set(plan.isPro, forKey: "instant.personalPlanPro." + scope)
        if !isFamilyContext { applyPlan(plan) }
    }
    func applyPlan(_ plan: AccountPlan?) {
        guard self.plan != plan else { return }
        self.plan = plan
        defaults.set(plan?.isPro == true, forKey: "instant.planPro")
    }
    @ObservationIgnored private let profileRefresh = SharedRefresh<(profile: AccountProfile, version: Int?, ticket: Int)>()
    @ObservationIgnored private var keptOwnerProfiles: [String: AccountProfile] = [:]
    @ObservationIgnored private var ownerProfileVersions: [String: Int] = [:]

    var keptCustomInstructions: String? {
        guard let scope = listeningScope else { return nil }
        return ConversationStore.kept(String.self, named: "custom-instructions", scope: scope)
            ?? keptOwnerProfiles[scope]?.customInstructions
    }

    func applyProfile(_ profile: AccountProfile, fromRead: Bool = false) {
        if let scope = listeningScope { keptOwnerProfiles[scope] = profile }
        applyAccountFields(profile, fromRead: fromRead)
        applyOwnerProfile(profile, fromRead: fromRead)
        enforceFamilyGate(profile)
    }

    private func applyAccountFields(_ profile: AccountProfile, fromRead: Bool) {
        let name = profile.displayName?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        if fromRead || profileDisplayName != nil { profileDisplayName = name }
        displayName = name
        profileLoaded = true
        if let id = profile.accountId { accountId = id }
        if let links = profile.links { profileLinks = links }
        if let prompted = profile.linksPrompted { linksPrompted = prompted }
        if let consent = profile.aiConsent { aiConsent = consent }
        if let consent = profile.photoConsent { photoConsent = consent }
        if familyEnabled != profile.family { familyEnabled = profile.family }
        if !familyGateRead { familyGateRead = true }
        photoModelsAvailable = profile.photoModels
        if personalSetUp != profile.onboarded { personalSetUp = profile.onboarded; defaults.set(profile.onboarded, forKey: "instant.personalSetUp") }
    }

    private func enforceFamilyGate(_ profile: AccountProfile) {
        guard !profile.family else { return }
        if activeOwnerID != nil { contextUnavailable() }
        for owner in accountSpaces?.families ?? [] { dropGroupCache(owner) }
        updateKept(SpaceLookRules.gateClosed)
    }

    private func applyChatAvailability(_ available: Bool, key: String) {
        if available {
            if !familyChatOwners.contains(key) { familyChatOwners.insert(key) }
            if familyChatRefusals.contains(key) { familyChatRefusals.remove(key) }
        } else {
            if familyChatOwners.contains(key) { familyChatOwners.remove(key) }
            if !key.isEmpty && !familyChatRefusals.contains(key) { familyChatRefusals.insert(key) }
        }
    }

    private func applyOwnerProfile(_ profile: AccountProfile, fromRead: Bool) {
        applyChatAvailability(profile.familyChat, key: familyChatKey)
        if let plan = profile.plan, !fromRead || isFamilyContext { applyPlan(plan) }
        if !fromRead || !modeBusy {
            agentModel = profile.model
            if let selected = profile.mode, ["Balanced", "Power"].contains(selected) {
                mode = selected
                modeAvailable = true
                modeError = nil
            }
        }
        profileLocation = profile.location
        modeKnown = true
        keepMode()
        if profile.family || !isFamilyContext { region.received(profile, scope: listeningScope, client: listeningClient()) }
    }
    /// Whether the account agreed to the AI data disclosure (contracts/client-protocol.md, AI data consent);
    /// nil until a profile loaded. False puts AIConsentGate in place of the app.
    var aiConsent: Bool?
    /// Records the account's choice; the server refuses AI work without it.
    func setAIConsent(_ allow: Bool) async throws {
        guard let client = liveClient() else { throw InstantClientError.invalidResponse }
        let scope = listeningScope, ticket = region.profileOrder.start()
        let profile = try await client.updateProfile(aiConsent: allow)
        // An answer for an account or space that is no longer open changes nothing here.
        guard listeningScope == scope else { return }
        if region.profileOrder.accept(ticket) { applyProfile(profile) }
        aiConsent = profile.aiConsent ?? allow
    }
    /// Whether the person allowed Photo Recap (contracts/client-protocol.md, Photo Recap consent); nil until a profile
    /// that carries it loaded, and then no prompt shows.
    var photoConsent: Bool?
    /// Records Allow in the Photo Recap consent prompt; the prompt never shows again on any device.
    func allowPhotoRecap() async throws {
        guard let client = liveClient() else { throw InstantClientError.invalidResponse }
        let scope = listeningScope, ticket = region.profileOrder.start()
        let profile = try await client.updateProfile(photoConsent: true)
        guard listeningScope == scope else { return }
        if region.profileOrder.accept(ticket) { applyProfile(profile) }
        photoConsent = profile.photoConsent ?? true
    }
    /// A request was refused for want of consent (another device withdrew): read the profile, which shows the gate.
    @ObservationIgnored private var aiConsentObserver: NSObjectProtocol?
    func observeAIConsent() {
        guard aiConsentObserver == nil else { return }
        aiConsentObserver = NotificationCenter.default.addObserver(forName: .instantAIConsentRequired, object: nil, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { guard let self else { return }; self.aiConsent = false; Task { await self.refreshProfile() } }
        }
    }
    var backendURL = "http://127.0.0.1:3001" {
        didSet {
            if oldValue != backendURL { configureConnectors() }
            if oldValue != backendURL && useLiveBackend {
                stopDeviceConnection()
                invalidateOperation()
                messages = []; resetConversation()
                composerNotice = nil; connection = nil
            }
        }
    }
    var useLiveBackend = false {
        didSet { if oldValue != useLiveBackend { invalidateOperation(); stopDeviceConnection(); configureConnectors() } }
    }
    /// True once a real Clerk sign-in has completed; switches the token provider
    /// away from the fixed local-dev fixture identity. Settings → Development's
    /// live-backend toggle keeps working independently, for local testing against
    /// a server running in local-dev auth mode.
    var usesRealAuth = false
    var debugMode = false {
        didSet {
            guard oldValue != debugMode else { return }
            defaults.set(debugMode, forKey: Self.debugModeKey)
            InstantNetworkMeter.shared.setEnabled(debugMode)
        }
    }
    /// The frame rate and memory readout, while Debug mode is on.
    var performanceOverlay = true
    nonisolated private static let debugModeKey = "instant.debugMode"
    var groupTab: GroupTab { GroupTab(rawValue: selectedTab) ?? .chat }
    var selectedTab = GroupTab.chat.rawValue {
        didSet {
            if !groupTab.available(inFamily: isFamilyContext) { selectedTab = GroupTab.chat.rawValue }
        }
    }
    var familyHomeOnScreen = false
    /// Public links the account shared for profile research (contracts/client-protocol.md); mirrored from the server profile.
    var profileLinks = ProfileLinks()
    /// What Impo found from the links; nil until read from the server (or on a server without research).
    var profileResearch: ProfileResearch?
    /// Whether the account answered the links prompt once (saved links or Not now); nil until a profile loaded or on an older server.
    var linksPrompted: Bool?
    /// An existing account that was never asked for links is asked once over Main Chat (ProfileLinksViews.swift).
    var needsLinksPrompt: Bool { useLiveBackend && isOnboarded && !isFamilyContext && linksPrompted == false && profileLinks.isEmpty }
    var pendingBriefDraft: String?
    var driveChatDraft: DriveChatDraft?
    var notificationBriefID: String?
    /// A tapped reminder alert's plan; the Triggers list opens it, or stays on the list once a one-time reminder is gone.
    var notificationScheduleID: String?
    var transcriptNavigationID = UUID() { didSet { echoNavigationPending = true } }
    var echoNavigationPending = false
    var rewindNoteToOpen: String?
    var messages: [ChatMessage] = []
    /// Older messages exist that are not loaded; the chat offers to load them at its top.
    private(set) var hasOlderMessages = false
    private(set) var isLoadingOlder = false
    private(set) var olderHistoryFailed = false
    private(set) var failedChatHistoryGaps: Set<Int> = []
    private(set) var loadingChatGapBefore: Int?
    var isThinking = false
    private(set) var replySlots: [ChatReplySlot] = []
    /// The current Main Chat reply finished (not stopped) in this session; drives the completion haptic and Auto read.
    struct ReplyEnd: Equatable {
        let id = UUID()
        let failed: Bool
        /// The reply's message ID when Auto read may read it: a reply to a message this device sent, ended `completed`
        /// with text (`AutoRead.readable`).
        var autoRead: String? = nil
    }
    private(set) var replyEnded: ReplyEnd?
    private var reviewingVisibleMainChat: Bool { isForeground && viewing.mainChatOnScreen && viewing.conversationOnScreen == nil }
    let appReview: AppReviewProgress
    /// Submissions started by messages this device sent in this session (typed, hold to talk, with attachments).
    /// Only their replies can be read by Auto read; a reply already running at open, or another device's or another
    /// Family member's, is followed without ever being added here (contracts/message-actions.md, Auto read).
    @ObservationIgnored private var ownSubmissions: Set<String> = []
    /// The first words of a Main Chat reply arrived; a new value per reply, so the root view never reads `messages`.
    private(set) var replyStarted: UUID?
    @ObservationIgnored private var startedReplies: Set<String> = []
    private var usedReplyLinksByScope: [String: Set<String>] = [:]
    var usedReplyLinks: Set<String> { listeningScope.flatMap { usedReplyLinksByScope[$0] } ?? [] }
    private(set) var isLoadingHistory = false
    private(set) var chatHistoryGaps: [MessageSyncGap] = []
    var chatHistoryGapBefore: Int? { chatHistoryGaps.last?.beforeSequence }
    private(set) var emptyHistoryScope: String?
    var hasSendingChatInput: Bool {
        guard useLiveBackend, let scope = listeningScope else { return false }
        return chatOutbox.entries(scope).contains { $0.delivery.phase == .preparing || $0.delivery.phase == .sending }
    }
    /// A problem with what the user is sending; shown above the composer input.
    var composerNotice: String?
    var connection: ChatConnection?
    var activeSubmission: String?
    private(set) var stoppingReply = false
    /// Main Chat's messages and runs, and who may change each message (contracts/message-store.md).
    @ObservationIgnored private(set) var conversation = MessageStore()
    @ObservationIgnored private var syncedHistoryFloor: Int?
    @ObservationIgnored private var omittedChatHistory: MessageSyncGap?
    @ObservationIgnored private var unreadHistoryStart: Int?
    @ObservationIgnored private var syncedConversationID: String?
    @ObservationIgnored private var syncedMembershipID: String?
    @ObservationIgnored private var feed = ChatTimelineFeed()
    @ObservationIgnored private(set) var chatEvent = "open"
    @ObservationIgnored private var recordedRows: [String: Int] = [:]
    @ObservationIgnored private var cachedRows: Set<String> = []
    @ObservationIgnored private var finishedRuns: [String: String] = [:]
    @ObservationIgnored private var activeChatTombstones = Set<String>()
    private var pendingChatDeletions: [String: Set<String>] = [:]
    private func resetConversation() {
        conversation = MessageStore()
        syncedHistoryFloor = nil
        omittedChatHistory = nil
        unreadHistoryStart = nil
        syncedConversationID = nil
        syncedMembershipID = nil
        feed = ChatTimelineFeed()
        recordedRows = [:]
        cachedRows = []
        finishedRuns = [:]
        replySlots = []
        activeChatTombstones = []
        confirmedChatSequence = nil
        chatHistoryGaps = []
        olderHistoryFailed = false
        failedChatHistoryGaps = []
    }
    @ObservationIgnored private var responseTask: Task<Void, Never>?
    @ObservationIgnored private var olderChatTask: Task<Void, Never>?
    /// Requests this model starts by itself, such as suggestion and read-state refreshes; `drain()` ends them.
    @ObservationIgnored private var backgroundWork: [UUID: Task<Void, Never>] = [:]
    @ObservationIgnored private var draining = false
    @ObservationIgnored private var responseScope: String?
    @ObservationIgnored private var recoveryReconciliationScope: String?
    @ObservationIgnored private var reconciledRecoverySubmissions: Set<String> = []
    @ObservationIgnored private var operationID = UUID()
    /// The local-dev identity. Debug builds take `--local-identity bob` to be the second development account (two-person hand checks).
    nonisolated static let liveIdentity: String = {
        #if DEBUG
        let arguments = ProcessInfo.processInfo.arguments
        if let index = arguments.firstIndex(of: "--local-identity"), arguments.indices.contains(index + 1),
           arguments[index + 1].range(of: "^[a-z]{1,20}$", options: .regularExpression) != nil { return "instant-dev-" + arguments[index + 1] }
        #endif
        return "instant-dev-alice"
    }()
    nonisolated static let productionServerURL = ClerkConfig.apiBaseURL
    nonisolated private static let productionHost = URLComponents(string: productionServerURL)?.host?.lowercased()
    nonisolated private static let productionPath = URLComponents(string: productionServerURL)?.path ?? ""
    private struct PendingInput: Codable {
        let clientID: String
        let text: String
        var deviceID: String?
        var clientContext: MessageClientContext?
        /// A voice message keeps its clip until the server accepts it; `text` stays empty.
        var audio: Data?
        var audioMimeType: String?
        var attachmentIds: [String]?
        var attachments: [UploadedAttachment]?
        var steer: Bool?
        var route: MainChatRoute?
        var gadgetTarget: GadgetMentionTarget?
        var delivery: OutgoingDelivery?
        var sticker: String?
        var mentions: [MemberMention]?
    }
    private struct LiveContext {
        let operationID: UUID
        let endpoint: URL
        let identity: String
        var scope: String { endpoint.absoluteString + "|" + identity }
    }
    /// All features use account-bound providers over Clerk's own token cache.
    private var activeTokenProvider: any InstantTokenProvider {
        if usesRealAuth || requiresAccountSession {
            return ClerkTokenProvider(identity: listeningAuthorizationID == nil ? nil : ClerkTokenProvider.clerkIdentity())
        }
        return StaticInstantToken(Self.liveIdentity)
    }
    /// The identity that account-bound local state (pending input, device receipts,
    /// connectors) is keyed by: the actual Clerk user, never just "some Clerk user".
    private var activeIdentityTag: String {
        if usesRealAuth { return "clerk:" + (Clerk.shared.user?.id ?? "signed-out") }
        if requiresAccountSession { return keptClerkIdentity ?? "clerk:signed-out" }
        return Self.liveIdentity
    }
    /// The identity plus the active Family: the key for state that belongs to the active owner (pending input,
    /// connectors, the Main Chat cache). Personal keeps the identity alone, so earlier keys keep their meaning.
    private var activeContextTag: String { activeIdentityTag + Self.ownerSuffix(activeOwnerID) }
    nonisolated static func ownerSuffix(_ owner: String?) -> String { owner.map { "|owner:" + $0.lowercased() } ?? "" }
    nonisolated static let accountOwnerKey = "instant.accountOwner"
    /// Keys that describe this device or app build, not an account. Every other
    /// unscoped `instant.` key is account state and is cleared when the owner changes;
    /// `instant.listening.` keys already carry their account scope.
    nonisolated private static let deviceKeys: Set<String> = ["instant.installationID", debugModeKey, accountOwnerKey,
        "instant.backend", "instant.live", "instant.appliedBuildServer"]

    /// Sign-in shows before the SDK has loaded on a device with no saved session, so every
    /// sign-in loads the environment and client first. A failure is the sign-in's own
    /// retryable error on the sign-in screen, never a dead end.
    static func loadClerkIfNeeded() async throws {
        guard !Clerk.shared.isLoaded else { return }
        _ = try await Clerk.shared.refreshEnvironment()
        _ = try await Clerk.shared.refreshClient()
    }

    /// Drives the existing onboarding login buttons with a real Clerk sign-in;
    /// on success this app talks to the real deployed backend under the signed-in
    /// user's identity instead of the fixed local-dev fixture.
    func signIn(with brand: LoginBrand) async throws {
        try requireAuthConfiguration()
        try await OfflineSignOut.shared.prepareSignIn()
        if Clerk.shared.session?.status == .active, Clerk.shared.user != nil {
            try didSignIn()
            return
        }
        let provider: OAuthProvider = switch brand {
        case .google: .google
        case .apple: .apple
        }
        if provider == .apple {
            try await Clerk.shared.auth.signInWithApple()
        } else {
            try await Clerk.shared.auth.signInWithOAuth(provider: provider)
        }
        try didSignIn()
    }


    #if DEBUG
    /// A one-time server-minted token (Backend API's /sign_in_tokens), used
    /// only by automated tests to sign in for real without any UI - there is
    /// no first-party UI path that calls this.
    func signIn(ticket: String) async throws {
        try requireAuthConfiguration()
        // Like every sign-in: Clerk loads first, so a client read still in flight cannot replace the signed-in client.
        try await OfflineSignOut.shared.prepareSignIn()
        let attempt = try await Clerk.shared.auth.signInWithTicket(ticket)
        let created = attempt.createdSessionId
        ListeningDiagnostics.shared.record("auth.ticket_result", ["status": "\(attempt.status)", "created": String(created != nil),
                                                                  "current": String(created != nil && Clerk.shared.session?.id == created)])
        // As the password and phone flows do: the session this sign-in created becomes the active one.
        if let created, Clerk.shared.session?.id != created { try await Clerk.shared.auth.setActive(sessionId: created) }
        try didSignIn()
    }

    /// `--sign-in-ticket <token>` at launch, after the saved session was restored. A signed-in account stays, as on
    /// Android (Clerk would answer `session_exists`); sign out first to switch. The outcome goes to the diagnostics
    /// log, never the token.
    func signIn(launchTicket ticket: String) async {
        if usesRealAuth, Clerk.shared.session?.status == .active {
            ListeningDiagnostics.shared.record("auth.ticket_skipped", ["reason": "signed_in"])
            return
        }
        do {
            try await signIn(ticket: ticket)
            isOnboarded = true
            ListeningDiagnostics.shared.record("auth.ticket_signed_in")
        } catch {
            ListeningDiagnostics.shared.error("auth.ticket_sign_in_failed", error, ["reason": (error as? ClerkAPIError)?.code ?? "other"])
        }
    }
    #endif

    func finishCodeSignIn() throws {
        try requireAuthConfiguration()
        try didSignIn()
    }

    private func requireAuthConfiguration() throws {
        guard ClerkConfig.isConfigured else {
            throw NSError(domain: "ImpoConfiguration", code: 1,
                          userInfo: [NSLocalizedDescriptionKey: String(localized: "Configure Clerk in Config.local.xcconfig to sign in. See the iOS setup guide.")])
        }
    }

    private func didSignIn() throws {
        if let subject = Clerk.shared.user?.id, (defaults.stringArray(forKey: "impo.deletedIdentities") ?? []).contains(subject) {
            throw NSError(domain: "Impo", code: 410, userInfo: [NSLocalizedDescriptionKey: String(localized: "This account has been deleted. Sign out before creating a new account.")])
        }
        guard let session = Clerk.shared.session, session.status == .active, Clerk.shared.user != nil,
              !OfflineSignOut.shared.blocks(session.id) else { throw AuthTrace.notSignedIn("signin.session") }
        usesRealAuth = true
        adoptAccount(activeIdentityTag)
        // The account is known now: the space this launch reopened draws its kept look before any network answer.
        applyKeptMode(resetIfUnknown: false)
        #if !DEBUG
        // Release pairs the production Clerk instance with the deployed
        // production backend (see ClerkConfig). A Debug build's real sign-in
        // uses the Dev Clerk instance instead - its tokens only verify against
        // a locally-run server in clerk auth mode with matching Dev keys, not
        // the deployed production server, so backendURL/useLiveBackend are
        // deliberately left alone there (whatever local/LAN target the
        // developer already configured in Settings).
        if !useLiveBackend || backendURL == "http://127.0.0.1:3001" {
            backendURL = Self.productionServerURL
        }
        useLiveBackend = true
        #endif
        ownerFollower?(listeningScope, listeningClient())
        configureConnectors()
        registerSync()
    }

    /// What the app always shows while signed in (contracts/sync.md, Resources). Screens register their own.
    /// Once per app run, whoever is signed in and however: a Clerk sign-in, or the local development identity, which
    /// never passes `didSignIn`. Without it nothing wakes the device connection for a new tool call.
    private func registerSync() {
        guard !syncRegistered else { return }
        syncRegistered = true
        readState.applied = { [weak self] version, spaces in
            guard let self else { return }
            sync.applied(SyncResource.readState, version: version)
            let includesFamilies = familyEnabled || !familyGateRead
            updateKept {
                let kept = includesFamilies ? SpaceLookRules.withReadActivity($0, read: spaces) : $0
                return SpaceLookRules.withReadMessages(kept, read: spaces, includesFamilies: includesFamilies, refused: refusedFamilies)
            }
        }
        sync.onReadState = { [weak self] change in
            self?.readState.moved(change)
            self?.syncAccountMessages(followUpIfRunning: true)
        }
        readState.mainChatRead = { [weak self] in self?.syncAccountMessages(followUpIfRunning: true) }
        sync.onMessageSync = { [weak self] version in
            guard let self, version > mainChatSync.version else { return }
            syncAccountMessages(followUpIfRunning: true)
        }
        sync.onAccountDisconnected = { [weak self] in self?.mainChatSync.noteOffline() }
        sync.onPresence = { [weak self] change in self?.presence.apply(change) }
        sync.onAccountConnected = { [weak self] in
            guard let self else { return }
            presence.reconnected()
            syncAccountMessages()
            if deviceTask == nil { startDeviceConnection() }
            else { deviceWake?.yield() }
        }
        sync.onResourcesChanged = { [weak self] resources, account, device in
            guard let self else { return }
            if account, resources.isEmpty || !resources.isDisjoint(with: [SyncResource.family, SyncResource.mainChat, SyncResource.readState]) {
                syncAccountMessages(followUpIfRunning: true)
            }
            if resources.contains(SyncResource.family) || resources.contains(SyncResource.familyInvites) {
                background { await $0.family.refreshAccount(using: $0, invalidated: true) }
            }
            if !account, resources.isEmpty || resources.contains(SyncResource.family) { refreshNewestMainChatAuthors() }
            if account, resources.isEmpty || resources.contains(SyncResource.profile) {
                let version = sync.accountVersion
                background { await $0.refreshAccountProfile(through: version) }
            }
            if account, resources.isEmpty || resources.contains(SyncResource.profileResearch) {
                background { await $0.refreshProfileResearch() }
            }
            if account, resources.isEmpty || resources.contains(SyncResource.notificationSettings) {
                background { _ in await PushNotifications.shared.refresh() }
            }
            if account, resources.contains(SyncResource.deviceInvocations), device == nil || device == sync.deviceID {
                deviceWakes += 1
                deviceWake?.yield()
            }
            if resources.contains(SyncResource.connectors), account != isFamilyContext {
                background {
                    if !$0.sync.hasApplied(SyncResource.connectors, through: $0.sync.version) { await $0.refreshConnectors() }
                }
            }
        }
        let always: [(String, @MainActor (AppModel) async -> Void)] = [
            (SyncResource.profile, {
                if $0.isFamilyContext, !$0.sync.hasApplied(SyncResource.profile, through: $0.sync.version) {
                    await $0.refreshProfile()
                }
            }),
            (SyncResource.readState, { await $0.readState.refresh() }),
            (SyncResource.mainChat, { $0.syncMainChat() }),
            (SyncResource.deviceRecoveries, { await $0.refreshDeviceRecoveries() }),
        ]
        for (resource, refresh) in always {
            sync.register(UUID(), resources: [resource]) { [weak self] in if let self { await refresh(self) } }
        }
    }

    /// Another device (or the server) changed Main Chat: read the new messages unless a send or a
    /// followed reply is running, which reads history itself when it ends.
    func syncMainChat() {
        if !mainChatSync.unsupported {
            syncAccountMessages()
            refreshNewestMainChatAuthors()
            return
        }
        guard useLiveBackend, isForeground, listeningScope != nil else { return }
        guard !sync.hasApplied(SyncResource.mainChat, through: sync.version) else { return }
        if responseTask != nil {
            pendingChatVersion = sync.version
            if followingChatReply && familyChatActive { readFamilyChatAside() }
            return
        }
        do { startLive(endpoint: try endpoint()) } catch {}
    }

    var canStopReply: Bool { useLiveBackend && activeSubmission != nil }

    func stopReply() {
        guard !stoppingReply, let client = liveClient(), let scope = listeningScope,
              let authorization = listeningAuthorizationID, !conversation.active.isEmpty else { return }
        let submissions = conversation.active
        stoppingReply = true
        composerNotice = nil
        background { app in
            defer { app.stoppingReply = false }
            do {
                for id in submissions {
                    guard app.listeningScope == scope, app.listeningAuthorizationID == authorization else { return }
                    _ = try await client.cancelSubmission(id)
                }
                if app.listeningScope == scope, app.listeningAuthorizationID == authorization { app.syncMainChat() }
            } catch is CancellationError {
            } catch {
                guard app.listeningScope == scope, app.listeningAuthorizationID == authorization else { return }
                app.composerNotice = String(localized: "Couldn't stop the reply. Try again.")
                app.syncMainChat()
            }
        }
    }

    @ObservationIgnored private var confirmedChatSequence: Int?
    @ObservationIgnored private var pendingChatVersion: Int?
    @ObservationIgnored private var followingChatReply = false
    @ObservationIgnored private var familyChatRead: Task<Void, Never>?

    private func messageOwner(_ owner: String?) -> String? {
        owner?.lowercased() ?? mainChatSync.inventory.first { $0.kind == "personal" }?.ownerId ?? groupPreviewViewerID?.lowercased()
    }

    private func refreshNewestMainChatAuthors() {
        guard viewing.mainChatOnScreen, let owner = activeOwnerID, let client = liveClient(),
              let history = try? mainChatSync.database?.history(owner: owner) else { return }
        background { await $0.mainChatSync.refreshAuthors(owner: owner, messages: history.messages, using: client) }
    }

    private func configureMessageSync() {
        let scope = accountScope
        if let held = mainChatSync.scope, let scope, held != scope { mainChatSync.signOut() }
        if mainChatSync.scope != scope || mainChatSync.database == nil { mainChatSync.configure(scope: scope) }
        if let scope {
            for owner in accountSpaces?.families ?? [] {
                ConversationStore(scope: scope + Self.ownerSuffix(owner), createIfMissing: false).markMainChat(account: scope)
            }
        }
        mainChatSync.scopeIsCurrent = { [weak self] in
            guard let self else { return false }
            return self.mainChatSync.scope == self.accountScope && !self.draining
        }
        readState.useMainChatInventory(mainChatSync.ready || !mainChatSync.inventory.isEmpty ? mainChatSync.inventory : nil)
        mainChatSync.willApply = { [weak self] spaces in
            guard let self, self.mainChatSync.scope == self.accountScope, let scope = self.accountScope else { return }
            for space in spaces {
                let legacy = scope + Self.ownerSuffix(space.kind == "personal" ? nil : space.ownerId)
                self.mainChatSync.migrate(owner: space.ownerId, legacyScope: legacy,
                                          seed: space.ownerId == (self.activeOwnerID ?? spaces.first { $0.kind == "personal" }?.ownerId))
            }
        }
        mainChatSync.didApply = { [weak self] changed in
            guard let self, self.mainChatSync.scope == self.accountScope else { return }
            self.readState.useMainChatInventory((self.mainChatSync.ready || !self.mainChatSync.inventory.isEmpty) ? self.mainChatSync.inventory : nil)
            if let activeOwnerID = self.activeOwnerID, self.mainChatSync.ready,
               !self.mainChatSync.inventory.contains(where: { $0.ownerId == activeOwnerID }) {
                self.contextUnavailable()
                return
            }
            guard let owner = self.messageOwner(self.activeOwnerID), changed.contains(owner),
                  self.viewing.mainChatSynced(running: self.responseTask != nil) else { return }
            self.showAppliedChat()
        }
    }

    private func showAppliedChat() {
        _ = showSyncedChat()
        if responseTask == nil, isForeground, !defersChatDelivery, conversation.working,
           let endpoint = try? endpoint() { startLive(endpoint: endpoint) }
    }

    func mainChatOnScreen(_ shown: Bool) {
        if viewing.showMainChat(shown) { showAppliedChat() }
    }

    @discardableResult
    func syncAccountMessages(followUpIfRunning: Bool = false) -> Task<Void, Never>? {
        guard useLiveBackend, !draining, !Task.isCancelled, let client = accountClient(), let scope = accountScope else { return nil }
        registerSync()
        if mainChatSync.scope != scope || mainChatSync.database == nil { configureMessageSync() }
        if let owner = messageOwner(activeOwnerID) {
            mainChatSync.migrate(owner: owner, legacyScope: scope + Self.ownerSuffix(activeOwnerID), seed: true)
        }
        return mainChatSync.synchronize(using: client, usage: debugMode, followUpIfRunning: followUpIfRunning)
    }

    @discardableResult
    private func showSyncedChat(confirmActive: Bool = true) -> Bool {
        ChatOpenMonitor.mark(.history)
        guard !mainChatSync.unsupported, mainChatSync.scope == accountScope, let owner = messageOwner(activeOwnerID),
              let database = mainChatSync.database else { return false }
        let identity = try? database.conversation(owner: owner)
        guard identity != nil || mainChatSync.ready else { return false }
        let membership = mainChatSync.inventory.first { $0.ownerId == owner }?.membershipId
        if let previous = syncedConversationID, previous != identity || (syncedMembershipID != nil && syncedMembershipID != membership) {
            resetConversation()
        }
        syncedConversationID = identity
        syncedMembershipID = membership
        guard let history = try? database.history(owner: owner, from: syncedHistoryFloor, omitted: omittedChatHistory) else { return false }
        ChatOpenMonitor.mark(.merge)
        syncedHistoryFloor = history.messages.first?.sequence ?? syncedHistoryFloor
        hasOlderMessages = history.hasOlder
        chatHistoryGaps = history.gaps
        emptyHistoryScope = mainChatSync.ready && history.messages.isEmpty && !history.hasOlder ? conversationScope : nil
        let deleted = (try? database.deletedMessages(owner: owner)) ?? []
        activeChatTombstones = deleted
        if let scope = listeningScope { pendingChatDeletions[scope]?.subtract(deleted) }
        let page = history.messages.map(StoreMessage.init)
        let recorded = Dictionary(page.map { ($0.id, $0.sequence) }, uniquingKeysWith: { first, _ in first })
        let oldest = page.first?.sequence ?? (history.hasOlder ? Int.max : Int.min)
        let removed = deleted.union(recordedRows.filter { recorded[$0.key] == nil && $0.value >= oldest }.keys)
            .union(cachedRows.filter { recorded[$0] == nil })
        cachedRows = []
        recordedRows.merge(recorded) { _, sequence in sequence }
        for id in removed { recordedRows[id] = nil }
        let finished = finishedRuns
        let terminal = Set(page.filter { $0.status == "completed" || $0.status == "failed" || $0.status == "cancelled" }.map(\.id))
        finishedRuns = finished.filter { !terminal.contains($0.value) && !removed.contains($0.value) }
        let active = history.activeSubmissions.filter { finished[$0.submissionId] == nil && !removed.contains($0.messageId) }
        if !deleted.isEmpty, let scope = listeningScope {
            if let accepted = acceptedInputs[scope], accepted.contains(where: { $0.delivery?.serverMessageId.map(deleted.contains) == true }) {
                acceptedInputs[scope] = accepted.filter { $0.delivery?.serverMessageId.map(deleted.contains) != true }
            }
            if pendingInputs[scope]?.delivery?.serverMessageId.map(deleted.contains) == true { pendingInputs.removeValue(forKey: scope) }
            chatOutbox.removeDeleted(deleted, scope: scope)
        }
        conversation.deleted(removed)
        feed.remove(removed)
        _ = conversation.localRead(page, activeSubmissions: active, confirmsActive: confirmActive)
        showConversation("record")
        return true
    }

    private func readFamilyChatAside() {
        guard familyChatRead == nil, let url = try? endpoint(), let api = liveClient() else { return }
        let context = LiveContext(operationID: operationID, endpoint: url, identity: activeContextTag)
        familyChatRead = Task { [self] in
            isLoadingHistory = true
            defer {
                if isCurrent(context) {
                    familyChatRead = nil
                    isLoadingHistory = false
                }
            }
            let store = ConversationStore(scope: context.scope)
            var after = store.readAfter(conversation, confirmed: confirmedChatSequence)
            let requestedVersion = sync.version
            var version: Int?
            for _ in 0..<20 {
                guard isCurrent(context), !Task.isCancelled else { return }
                let read = UUID().uuidString
                conversation.readStarted(read)
                let page: ConversationPage
                do {
                    let (result, readVersion) = try await chatPage(api, after.map(MainChatHistoryPass.Request.forward) ?? .newest, context: context)
                    page = result
                    if let readVersion { version = min(version ?? readVersion, readVersion) }
                } catch {
                    if isCurrent(context) {
                        conversation.readFailed(read)
                        if (error as? URLError)?.code == .notConnectedToInternet { connection = .unreachable }
                    }
                    return
                }
                guard isCurrent(context), !Task.isCancelled else { return }
                guard store.conversationId == nil || store.conversationId == page.conversationId else {
                    conversation.readFailed(read)
                    return
                }
                store.conversationId = page.conversationId
                store.store(page)
                _ = conversation.pageRead(read, messages: page.messages.map(StoreMessage.init), activeSubmissions: page.activeSubmissions)
                confirmChatPage(page, after: after)
                connection = Self.connection(conversation.connection)
                showConversation("read")
                if after == nil || !page.hasMore {
                    sync.applied(SyncResource.mainChat, version: version ?? requestedVersion)
                    return
                }
                guard let current = after, page.nextAfterSequence > current else { return }
                after = page.nextAfterSequence
            }
        }
    }

    private func chatPage(_ api: InstantClient, _ request: MainChatHistoryPass.Request, context: LiveContext) async throws -> (ConversationPage, Int?) {
        var failures = 0
        while true {
            try check(context)
            do {
                return try await DataVersion.read {
                    switch request {
                    case .newest:
                        try await api.conversation(beforeSequence: nil, limit: MainChatHistoryPass.newestLimit, usage: debugMode)
                    case .forward(let after):
                        try await api.conversation(afterSequence: after, limit: MainChatHistoryPass.forwardLimit, usage: debugMode)
                    case .backward(let before):
                        try await api.conversation(beforeSequence: before, limit: MainChatHistoryPass.newestLimit, usage: debugMode)
                    }
                }
            } catch {
                guard Self.historyUnavailable(error), failures < 3 else { throw error }
                try check(context)
                try await Task.sleep(for: .seconds(1 << failures))
                failures += 1
            }
        }
    }

    private static func historyUnavailable(_ error: any Error) -> Bool {
        guard let api = error as? InstantAPIError else { return false }
        return api.statusCode == 503 && api.code == "history_unavailable"
    }

    private func confirmChatPage(_ page: ConversationPage, after: Int?) {
        if let sequence = page.messages.last?.sequence {
            confirmedChatSequence = max(confirmedChatSequence ?? sequence, sequence)
        } else if confirmedChatSequence == nil, after == nil, !page.hasMore {
            confirmedChatSequence = 0
        }
    }

    /// Local account state belongs to exactly one identity. Sign-out clears it, but an
    /// identity can also change without it (an expired or revoked session followed by a
    /// different sign-in, or Clerk restoring another account), so every sign-in re-checks.
    func adoptAccount(_ identity: String) {
        deletionNotice = nil
        let owner = defaults.string(forKey: Self.accountOwnerKey)
        guard owner != identity else { return }
        if owner != nil { clearAccountState() }
        else if identity.hasPrefix("clerk:") {
            // Before owners were recorded, every Clerk account shared the "|clerk" input slot.
            // Its only possible owner is the account this install was already signed in to.
            var inputs = pendingInputs
            for key in inputs.keys where key.hasSuffix("|clerk") {
                inputs[String(key.dropLast("clerk".count)) + identity] = inputs.removeValue(forKey: key)
            }
            pendingInputs = inputs
        }
        defaults.set(identity, forKey: Self.accountOwnerKey)
    }

    /// Drop another account's profile, pending input, device consent and visible chat.
    private func clearAccountState() {
        resetFamilyState(keepJoin: true)
        pendingBriefDraft = nil
        driveChatDraft = nil
        profileLinks = ProfileLinks(); profileResearch = nil; linksPrompted = nil; aiConsent = nil; photoConsent = nil
        invalidateOperation()
        stopDeviceConnection()
        sync.forget()
        presence.reset()
        openedChatBinding = nil
        clearOwnerProfiles()
        replyFeedback.clear()
        heldDevice = nil
        for key in defaults.dictionaryRepresentation().keys
        where key.hasPrefix("instant.") && !key.hasPrefix("instant.listening.") && !Self.deviceKeys.contains(key) {
            defaults.removeObject(forKey: key)
        }
        isOnboarded = false; onboardingStep = 0; selectedTab = 0; phonePromptClosed = false
        activeOwnerID = nil; groupUsage.close(); familyEnabled = false; familyGateRead = false; familyNotice = nil; family.reset()
        keptSpaces = nil; modeKnown = false; accountPhoto.bind(nil); FaceImages.shared.clear(); refusedFamilies = []
        modeRevision += 1; modeBusy = false; modeAvailable = nil; modeError = nil
        agentModel = nil; modelCatalog = nil; modelCatalogRequest = UUID(); modelCatalogError = nil
        plan = nil; accountId = nil; paywall = nil; billedPlan = nil; billedPlanError = nil; savedSpeechInput = nil
        displayName = ""; profileDisplayName = nil; profileLocation = nil; profileLoaded = false; connectedServices = []; mode = "Balanced"
        messages = []; resetConversation(); liveSteps = []; isThinking = false; composerNotice = nil; connection = nil; activeSubmission = nil
        hasOlderMessages = false; ownSubmissions = []
        ownerFollower?(nil, nil)
        ConversationStore.removeAll()
        mainChatSync.signOut()
        readState.configure(scope: nil, account: nil, owner: nil, client: nil)
        calendarEnabled = false; remindersEnabled = false; contactsEnabled = false
    }

    /// Clerk restores a signed-in session from the Keychain on launch (it
    /// survives app reinstalls), but `usesRealAuth` starts false every fresh
    /// process. Call once at startup so a returning signed-in user's requests
    /// use their real session token instead of silently falling back to the
    /// local-dev fixture identity.
    /// The signed-in account, for Settings. Nil in offline Demo or local-dev identity.
    /// The signed-in account's verified phone number, shown in Settings.
    var accountPhone: String? { usesRealAuth && ClerkConfig.isConfigured ? Clerk.shared.user?.verifiedPhoneNumber : nil }
    /// Set when "Add your phone number" closes, so a failed skip save doesn't ask again this launch.
    var phonePromptClosed = false
    /// Accounts without a verified phone are asked once to add one, until they skip it on any device.
    var shouldPromptForPhone: Bool {
        guard !phonePromptClosed, !familyOnly, usesRealAuth, ClerkConfig.isConfigured, let user = Clerk.shared.user else { return false }
        return user.verifiedPhoneNumber == nil && !user.phonePromptSkipped
    }
    /// The signed-in account's email, or its phone number for a phone-only account.
    var accountContact: String? {
        guard usesRealAuth && ClerkConfig.isConfigured, let user = Clerk.shared.user else { return nil }
        return user.primaryEmailAddress?.emailAddress ?? user.primaryPhoneNumber?.phoneNumber
    }
    let accountPhoto = AccountPhotoEditor()
    var accountImageURL: URL? {
        guard let user = accountPhotoUser, user.hasImage else { return nil }
        return URL(string: user.imageUrl)
    }
    var signInName: String {
        guard usesRealAuth, ClerkConfig.isConfigured, let user = Clerk.shared.user else { return "" }
        return AccountNameRules.signInName(first: user.firstName, last: user.lastName)
    }

    var accountName: String { displayName.isEmpty ? signInName : displayName }

    func saveAccountName(_ raw: String) async throws {
        guard let name = AccountNameRules.validName(raw), let scope = listeningAuthorizationID, let client = accountClient() else {
            throw InstantClientError.invalidResponse
        }
        let ticket = region.profileOrder.start()
        let profile = try await client.updateProfile(displayName: name)
        try Task.checkCancellation()
        guard listeningAuthorizationID == scope else { throw CancellationError() }
        guard profile.displayName == name else { throw InstantClientError.invalidResponse }
        if region.profileOrder.confirm(ticket) {
            if profileDisplayName != nil { profileDisplayName = name }
            displayName = name
            persistProfile()
        } else {
            guard await refreshProfile(), profileDisplayName == name else { throw InstantClientError.invalidResponse }
        }
    }

    func signOut() {
        let clerkSession = ClerkConfig.isConfigured ? rawClerkSession : nil
        var sessions = ClerkConfig.isConfigured ? Set(Clerk.shared.client?.activeSessions.map(\.id) ?? []) : []
        if let clerkSession { sessions.insert(clerkSession.id) }
        let endpoint = try? endpoint()
        let scope = accountScope ?? clerkSession?.user.flatMap { user in endpoint.map { "\($0.absoluteString)|clerk:\(user.id)" } }
        let push = PushNotifications.shared.signOutRegistration(scope: scope)
        let local = !requiresAccountSession && !usesRealAuth && scope != nil
        let canRevoke = clerkSession != nil || local
        let photos = photoLife.signOutWithdrawal()
        let work = PendingAccountSignOut(endpoint: endpoint, sessionID: clerkSession?.id, userID: clerkSession?.user?.id,
            localIdentity: local, sessions: sessions, push: push, revokeWatch: canRevoke && scope != nil, photos: canRevoke ? photos : nil)
        OfflineSignOut.shared.record(work, scope: scope)
        finishLocalSignOut()
        Task { await OfflineSignOut.shared.flush() }
    }

    func finishLocalSignOut() {
        guard let cleanup = OfflineSignOut.shared.localCleanup else { return }
        PushNotifications.shared.endLocalRegistration()
        dictation.cancel()
        usesRealAuth = false
        resetDemo()
        onboardingStep = 1
        accountAccess.signedOut()
        readState.configure(scope: nil, account: nil, owner: nil, client: nil)
        photoLife.use(nil)
        if let scope = cleanup.scope {
            defaults.removeObject(forKey: "impo.watchCredential.issued." + scope)
            Task { await MyPhotosIndex.shared.remove(scope: scope) }
        }
        OfflineSignOut.shared.finishedLocalCleanup()
    }

    struct PendingDeletion: Codable {
        let challenge: AccountDeletionChallenge
        let endpoint: URL
        let scope: String
        let identity: String
    }
    private var pendingDeletion: PendingDeletion? {
        get { defaults.data(forKey: "impo.accountDeletion.pending").flatMap { try? JSONDecoder().decode(PendingDeletion.self, from: $0) } }
        set { defaults.set(newValue.flatMap { try? JSONEncoder().encode($0) }, forKey: "impo.accountDeletion.pending") }
    }
    func deleteAccount(challenge: AccountDeletionChallenge, confirmation: String, appleAuthorizationCode: String? = nil, listening: ListeningModel) async throws {
        guard let client = accountClient(), let scope = accountScope else { throw CancellationError() }
        let intent = PendingDeletion(challenge: challenge, endpoint: try endpoint(), scope: scope, identity: activeIdentityTag)
        pendingDeletion = intent
        let receipt: AccountDeletionReceipt
        do { receipt = try await client.deleteAccount(challenge: challenge, confirmation: confirmation, appleAuthorizationCode: appleAuthorizationCode) }
        catch {
            // The server may have committed just before the connection failed or Clerk signed out.
            guard let recovered = try? await InstantClient(baseURL: intent.endpoint, bearerToken: challenge.token, session: session).accountDeletionStatus(challenge.challengeId) else {
                if let error = error as? InstantAPIError, [400, 403, 409].contains(error.statusCode) { pendingDeletion = nil }
                throw error
            }
            receipt = recovered
        }
        await acceptDeletion(receipt, intent: intent, listening: listening)
    }
    func recoverAccountDeletion(listening: ListeningModel) async {
        if let saved = savedDeletion { await finishLocalDeletion(saved, listening: listening) }
        if let intent = pendingDeletion,
           let receipt = try? await InstantClient(baseURL: intent.endpoint, bearerToken: intent.challenge.token, session: session).accountDeletionStatus(intent.challenge.challengeId),
           pendingDeletion?.challenge.challengeId == intent.challenge.challengeId {
            await acceptDeletion(receipt, intent: intent, listening: listening)
        }
    }
    private func acceptDeletion(_ receipt: AccountDeletionReceipt, intent: PendingDeletion, listening: ListeningModel) async {
        let saved = SavedDeletion(receipt: receipt, endpoint: intent.endpoint, scope: intent.scope, identity: intent.identity, localCleanupPending: true)
        savedDeletion = saved
        pendingDeletion = nil
        deletionCleanupError = nil
        let canNotify = canShowDeletion(for: intent.identity)
        await finishLocalDeletion(saved, listening: listening)
        if ClerkConfig.isConfigured, "clerk:" + (Clerk.shared.user?.id ?? "") == intent.identity { try? await Clerk.shared.auth.signOut() }
        if canNotify && canShowDeletion(for: intent.identity) { deletionNotice = saved }
    }

    private func canShowDeletion(for identity: String) -> Bool {
        if let owner = defaults.string(forKey: Self.accountOwnerKey), owner != identity { return false }
        if let subject = accountSessionSnapshot.userID, "clerk:" + subject != identity { return false }
        return true
    }

    func finishLocalDeletion(_ saved: SavedDeletion, listening: ListeningModel) async {
        guard savedDeletion?.id == saved.id else { return }
        guard saved.localCleanupPending else { savedDeletion = nil; return }
        // Rewinds queued in the person's Family on this iPhone go with the account (its membership ends).
        let familyScopes = family.contexts.filter(\.isFamily).map { saved.scope + Self.ownerSuffix($0.ownerId) }
        if saved.identity.hasPrefix("clerk:") {
            let subject = String(saved.identity.dropFirst(6))
            defaults.set(Array(Set((defaults.stringArray(forKey: "impo.deletedIdentities") ?? []) + [subject])), forKey: "impo.deletedIdentities")
        }
        if canShowDeletion(for: saved.identity),
           activeIdentityTag == saved.identity || defaults.string(forKey: Self.accountOwnerKey) == saved.identity {
            dictation.cancel(); usesRealAuth = false; resetDemo(); onboardingStep = 1
            PushNotifications.shared.configure(scope: nil, client: nil)
        }
        await MyPhotosIndex.shared.remove(scope: saved.scope)
        await dictation.deleteLocal(scope: saved.scope)
        do {
            try await listening.deleteLocalAccountData(scope: saved.scope)
            for scope in familyScopes { try await listening.deleteLocalAccountData(scope: scope) }
            for scope in [saved.scope] + familyScopes { try await chatOutbox.erase(scope) }
            guard savedDeletion?.id == saved.id else { return }
            savedDeletion = nil
            deletionCleanupError = nil
        } catch {
            guard savedDeletion?.id == saved.id else { return }
            deletionCleanupError = String(localized: "Your account is closed. Some Rewinds on this iPhone still need to be removed. Reopen Impo to retry.")
        }
    }

    var requiresAccountSession: Bool {
        guard ClerkConfig.isConfigured else { return false }
        #if DEBUG
        if Self.usesLocalIdentity(signedIn: usesRealAuth, savedSession: savedClerkSession != nil, arguments: ProcessInfo.processInfo.arguments,
                                  localBackend: useLiveBackend && Self.isLocalDevelopmentHost(URL(string: backendURL)?.host ?? "")) { return false }
        #endif
        return true
    }

    #if DEBUG
    /// Debug only: the fixed local identity serves screen fixtures, and a local server while no Clerk session is saved.
    /// A saved session is restored as in Release, whatever server the build uses; sign out to use the local identity again.
    nonisolated static func usesLocalIdentity(signedIn: Bool, savedSession: Bool, arguments: [String], localBackend: Bool) -> Bool {
        guard !signedIn else { return false }
        if arguments.contains("--show-main") || arguments.contains("--onboarding-step") { return true }
        return !savedSession && (arguments.contains("--live-backend") || localBackend)
    }
    #endif

    /// The session Clerk restored on this device. A restored client can contain an active session before it
    /// selects it; only a unique active session is safe to resume without user selection.
    private var rawClerkSession: Session? {
        let sessions = Clerk.shared.client?.activeSessions ?? []
        return Clerk.shared.session ?? (sessions.count == 1 ? sessions.first : nil)
    }

    private var savedClerkSession: Session? {
        guard let session = rawClerkSession, !OfflineSignOut.shared.blocks(session.id) else { return nil }
        return session
    }

    var restoredSignedOutSessions: Set<String> {
        guard ClerkConfig.isConfigured else { return [] }
        return Set((Clerk.shared.client?.activeSessions ?? []).map(\.id).filter { OfflineSignOut.shared.blocks($0) })
    }

    /// Read by SwiftUI so late SDK restoration and session expiry update the route.
    var accountSessionSnapshot: AccountSessionSnapshot {
        guard requiresAccountSession else { return .init(loaded: true, active: false) }
        let session = savedClerkSession
        return .init(loaded: Clerk.shared.isLoaded, sessionID: session?.id,
                     userID: session?.user?.id, active: session?.status == .active)
    }

    private var keptClerkIdentity: String? {
        guard !accountAccess.refused else { return nil }
        return accountSessionSnapshot.keptIdentity(matching: defaults.string(forKey: Self.accountOwnerKey))
    }

    var hasKeptAccountSession: Bool { keptClerkIdentity != nil }
    var defersChatDelivery: Bool { requiresAccountSession && (accountAccess.isRecovering || listeningAuthorizationID == nil) }
    @ObservationIgnored private var bootstrappingAccount = false

    func syncRealAuthFromClerkSession(retry: Bool = false) async {
        guard requiresAccountSession, !Task.isCancelled else { return }
        let snapshot = accountSessionSnapshot
        if snapshot.loaded && (snapshot.sessionID == nil || !snapshot.active) {
            accountSessionUnavailable()
        }
        await accountAccess.reconcile(snapshot, retry: retry, adopt: {
            if let sessionID = snapshot.sessionID, Clerk.shared.session?.id != sessionID {
                try await Clerk.shared.auth.setActive(sessionId: sessionID)
            }
            guard Clerk.shared.session?.id == snapshot.sessionID, Clerk.shared.user?.id == snapshot.userID else {
                throw CancellationError()
            }
            try self.didSignIn()
            return false
        }, restore: {
            let onboarded = try await self.restoreAccountProfile(refreshResearch: false)
            self.background { await $0.refreshProfileResearch() }
            return onboarded
        })
        if accountAccess.refused { accountSessionUnavailable() }
        guard retry, (!snapshot.loaded || snapshot.userID == nil), snapshot.sessionID != nil, !accountAccess.refused, !bootstrappingAccount,
              !Task.isCancelled else { return }
        bootstrappingAccount = true
        defer { bootstrappingAccount = false }
        do {
            if snapshot.loaded { _ = try await Clerk.shared.refreshClient() }
            else { try await Self.loadClerkIfNeeded() }
        } catch is CancellationError {
            return
        } catch {
            guard !Task.isCancelled else { return }
            ListeningDiagnostics.shared.error("auth.bootstrap_failed", error)
            accountAccess.bootstrapRefused(error, for: snapshot)
            if accountAccess.refused { accountSessionUnavailable() }
            return
        }
        if accountSessionSnapshot != snapshot {
            await syncRealAuthFromClerkSession()
        }
    }
    @ObservationIgnored private let defaults: UserDefaults
    @ObservationIgnored private let session: URLSession

    init(defaults: UserDefaults = .standard, session: URLSession = .shared, appliesLaunchServerOverrides: Bool = true) {
        connectors = ConnectorsModel(defaults: defaults)
        deviceRecoveries = DeviceRecoveriesModel(defaults: defaults)
        region = LanguageRegionModel(defaults: defaults)
        self.defaults = defaults
        appReview = AppReviewProgress(defaults: defaults)
        self.session = session
        #if DEBUG
        if ProcessInfo.processInfo.arguments.contains("--account-deletion-fixture") {
            for key in ["impo.accountDeletion.receipt", "impo.accountDeletion.pending", "impo.deletedIdentities"] { defaults.removeObject(forKey: key) }
        }
        if ProcessInfo.processInfo.arguments.contains("--reset-demo") {
            for key in defaults.dictionaryRepresentation().keys where key.hasPrefix("instant.") && key != "instant.installationID" { defaults.removeObject(forKey: key) }
        }
        if ProcessInfo.processInfo.arguments.contains("--scroll-continuity-probe")
            || ProcessInfo.processInfo.arguments.contains("--reset-conversation-cache") {
            // Each synthetic regression must exercise history paging, not a previous run's cache.
            ConversationStore.removeAll()
            MainChatDatabase.removeAll()
        }
        debugMode = defaults.bool(forKey: Self.debugModeKey) || ProcessInfo.processInfo.arguments.contains("--debug-mode")
        #else
        debugMode = defaults.bool(forKey: Self.debugModeKey)
        #endif
        deviceData = DeviceDataService()
        calendarEnabled = defaults.bool(forKey: "instant.device.calendarEnabled")
        remindersEnabled = defaults.bool(forKey: "instant.device.remindersEnabled")
        contactsEnabled = defaults.bool(forKey: "instant.device.contactsEnabled")
        isOnboarded = defaults.bool(forKey: "instant.onboarded")
        keptSpaces = defaults.data(forKey: Self.keptSpacesKey).flatMap { try? JSONDecoder().decode(KeptSpaces.self, from: $0) }
        // "Demo" was the old placeholder default, never a name the user chose.
        displayName = defaults.string(forKey: "instant.displayName").flatMap { $0 == "Demo" ? nil : $0 } ?? ""
        connectedServices = Set(defaults.stringArray(forKey: "instant.connections") ?? [])
        mode = defaults.string(forKey: "instant.mode").flatMap { ["Balanced", "Power"].contains($0) ? $0 : nil } ?? "Balanced"
        if defaults.bool(forKey: "instant.planPro") { plan = AccountPlan(tier: "pro") }
        backendURL = defaults.string(forKey: "instant.backend") ?? "http://127.0.0.1:3001"
        useLiveBackend = defaults.bool(forKey: "instant.live")
        #if DEBUG
        if appliesLaunchServerOverrides, let buildServer = Bundle.main.object(forInfoDictionaryKey: "InstantDevelopmentServerURL") as? String,
           !buildServer.isEmpty, !buildServer.contains("$("), defaults.string(forKey: "instant.appliedBuildServer") != buildServer {
            backendURL = buildServer
            useLiveBackend = true
            defaults.set(buildServer, forKey: "instant.backend")
            defaults.set(true, forKey: "instant.live")
            defaults.set(buildServer, forKey: "instant.appliedBuildServer")
        }
        if appliesLaunchServerOverrides, let index = ProcessInfo.processInfo.arguments.firstIndex(of: "--live-backend"), ProcessInfo.processInfo.arguments.indices.contains(index + 1) {
            backendURL = ProcessInfo.processInfo.arguments[index + 1]
            useLiveBackend = true
        }
        #endif
        // Restored at launch, then checked against `GET /contexts` (FamilyModel.refresh).
        activeOwnerID = defaults.string(forKey: Self.activeOwnerKey)
        if let owner = activeOwnerID, stranded.contains(where: { $0.ownerId == owner }) { stranded.removeAll { $0.ownerId == owner } }
        // Its kept look, when the account is already known (a Clerk account is known at `didSignIn`).
        applyKeptMode(resetIfUnknown: false)
        if let data = defaults.data(forKey: "instant.profileLinks"), let links = try? JSONDecoder().decode(ProfileLinks.self, from: data) { profileLinks = links }
        if !useLiveBackend { loadDemoMessages() }
        #if DEBUG
        if ProcessInfo.processInfo.arguments.contains("--show-main") { isOnboarded = true }
        // Screenshot and UI-test aid: start on a tab, e.g. `--open-tab gadgets`.
        if let index = ProcessInfo.processInfo.arguments.firstIndex(of: "--open-tab"), ProcessInfo.processInfo.arguments.indices.contains(index + 1) {
            let tabs: [String: GroupTab] = ["chat": .chat, "today": .moments, "memories": .rewind, "members": .members,
                                            "tasks": .tasks, "more": .agent, "files": .files, "gadgets": .gadgets, "agent": .agent,
                                            "map": .locations, "toymix": .toymix]
            let name = ProcessInfo.processInfo.arguments[index + 1]
            if name == "photos" { openGroupPage(tab: .files, page: .photos) }
            else if let tab = tabs[name] { openGroupPage(tab: tab) }
        }
        if let index = ProcessInfo.processInfo.arguments.firstIndex(of: "--onboarding-step"), ProcessInfo.processInfo.arguments.indices.contains(index + 1) {
            onboardingStep = Int(ProcessInfo.processInfo.arguments[index + 1]) ?? 0
            isOnboarded = false
        }
        #endif
        configureConnectors()
        dictation.connect(self)
    }

    func persistProfile() {
        keepMode()
        defaults.set(isOnboarded, forKey: "instant.onboarded")
        defaults.set(displayName, forKey: "instant.displayName")
        defaults.set(Array(connectedServices), forKey: "instant.connections")
        defaults.set(mode, forKey: "instant.mode")
        defaults.set(backendURL, forKey: "instant.backend")
        defaults.set(useLiveBackend, forKey: "instant.live")
        defaults.set(try? JSONEncoder().encode(profileLinks), forKey: "instant.profileLinks")
    }

    func completeOnboarding(allowAI: Bool? = nil) async throws {
        guard !isFamilyContext, familyJoin == nil, pendingJoin == nil,
              let scope = listeningScope, let client = liveClient() else { throw InstantClientError.invalidResponse }
        let ticket = region.profileOrder.start()
        let profile = try await client.updateProfile(aiConsent: allowAI, onboarded: true, linksPrompted: true)
        try Task.checkCancellation()
        guard listeningScope == scope, familyJoin == nil, pendingJoin == nil else { throw CancellationError() }
        guard profile.onboarded, profile.aiConsent != false else { throw InstantClientError.invalidResponse }
        phonePromptClosed = true
        if region.profileOrder.confirm(ticket) { applyProfile(profile) }
        aiConsent = profile.aiConsent ?? aiConsent
        linksPrompted = true
        isOnboarded = true
        personalSetUp = true; defaults.set(true, forKey: "instant.personalSetUp")
        accountAccess.completedSetup()
        personalSetupFinished()
        persistProfile()
    }

    /// A returning account skips onboarding: restore what the server remembers and report
    /// whether this account already finished it. A failed read remains an error.
    func restoreAccountProfile(refreshResearch: Bool = true) async throws -> Bool {
        let profile = try await readAccountProfile()
        if profile.onboarded { isOnboarded = true }
        persistProfile()
        if refreshResearch { await refreshProfileResearch() }
        return profile.onboarded
    }

    @discardableResult func refreshAccountProfile(ifKept: Bool = false, through version: Int? = nil) async -> Bool {
        guard let scope = accountScope else { return false }
        if ifKept, keptOwnerProfiles[scope] != nil { return true }
        if let version, let applied = ownerProfileVersions[scope], applied == version { return true }
        do {
            _ = try await readAccountProfile()
            if accountScope == scope, let applied = ownerProfileVersions[scope], let version, applied < version {
                _ = try await readAccountProfile()
            }
            return true
        } catch { return false }
    }

    private func readAccountProfile() async throws -> AccountProfile {
        guard let scope = accountScope, let login = listeningAuthorizationID, let client = accountClient() else {
            throw AuthTrace.notSignedIn("restore.client", ["live": String(useLiveBackend), "scope": String(accountScope != nil)])
        }
        let (profile, version, ticket) = try await readOwnerProfile(client, scope: scope)
        try Task.checkCancellation()
        guard accountScope == scope, listeningAuthorizationID == login else { throw CancellationError() }
        if region.profileOrder.accept(ticket) {
            keptOwnerProfiles[scope] = profile
            ownerProfileVersions[scope] = version
            applyAccountFields(profile, fromRead: true)
            if !isFamilyContext {
                applyOwnerProfile(profile, fromRead: true)
                sync.applied(SyncResource.profile, version: version)
            } else {
                applyChatAvailability(profile.familyChat, key: "")
            }
            enforceFamilyGate(profile)
        }
        return profile
    }

    func accountSessionUnavailable() {
        profileDisplayName = nil
        usesRealAuth = false
        ownerFollower?(nil, nil)
        invalidateOperation()
        openedChatBinding = nil
        stopDeviceConnection()
        configureConnectors()
        // Keep cached data for its owner. An expired session must return to
        // sign-in even if setup finished earlier in this same app process.
        isOnboarded = false
        onboardingStep = min(onboardingStep, 1)
    }

    /// The plan at launch and after sign-in, so Rewind lengths and the Power choice are right before Settings is ever opened.
    @discardableResult func refreshProfile() async -> Bool {
        guard let scope = listeningScope, let login = listeningAuthorizationID, let client = liveClient() else { return false }
        do {
            let (profile, version, ticket) = try await readOwnerProfile(client, scope: scope)
            guard !Task.isCancelled, listeningScope == scope, listeningAuthorizationID == login else { return false }
            // A read started before a confirmed profile write would put the old values back; the read still succeeded.
            if region.profileOrder.accept(ticket) { applyProfile(profile, fromRead: true); recordProfileVersion(version, scope: scope) }
            return true
        } catch {
            if !Task.isCancelled, listeningScope == scope, listeningAuthorizationID == login { region.loadFailed(scope: scope, client: listeningClient()) }
            return false
        }
    }

    private func recordProfileVersion(_ version: Int?, scope: String) {
        ownerProfileVersions[scope] = version
        sync.applied(SyncResource.profile, version: version)
    }

    private func clearOwnerProfiles() {
        profileRefresh.cancelAll()
        keptOwnerProfiles.removeAll()
        familyChatRefusals.removeAll()
        ownerProfileVersions.removeAll()
    }

    private func readOwnerProfile(_ client: InstantClient, scope: String) async throws -> (AccountProfile, Int?, Int) {
        let login = listeningAuthorizationID
        return try await profileRefresh.run((login ?? "") + "|" + scope) {
            let ticket = self.region.profileOrder.start()
            let (profile, version) = try await DataVersion.read {
                if client.ownerID == nil, self.listeningAuthorizationID == login, let session = ProStore.Session(self) {
                    return try await ProStore.shared.readProfile(session, model: self).profile
                }
                return try await client.profile()
            }
            return (profile, version, ticket)
        }
    }

    func refreshMode() async {
        guard let scope = listeningScope, let login = listeningAuthorizationID, let client = liveClient() else { return }
        async let catalog: Void = refreshModelCatalog()
        async let entitlements: Void = ProStore.shared.syncEntitlements(model: self)
        await refreshModeProfile(client, scope: scope, login: login)
        _ = await (catalog, entitlements)
    }

    private func refreshModeProfile(_ client: InstantClient, scope: String, login: String) async {
        guard !modeBusy else { return }
        let revision = modeRevision
        let lastApplied = region.profileOrder.applied
        do {
            let (profile, version, ticket) = try await readOwnerProfile(client, scope: scope)
            guard !Task.isCancelled, listeningScope == scope, listeningAuthorizationID == login, modeRevision == revision,
                  region.profileOrder.accept(ticket) else { return }
            applyProfile(profile, fromRead: true)
            recordProfileVersion(version, scope: scope)
            guard listeningScope == scope else { return }
            guard let selected = profile.mode, ["Balanced", "Power"].contains(selected) else {
                modeAvailable = false; modeError = String(localized: "Mode is not available for this account yet. Your current model stays active."); return
            }
            if mode != selected { mode = selected }
            modeAvailable = true; modeError = nil; persistProfile()
        } catch {
            guard !Task.isCancelled, listeningScope == scope, listeningAuthorizationID == login, modeRevision == revision,
                  lastApplied == region.profileOrder.applied else { return }
            modeError = String(localized: "Couldn't load your mode. Please try again.")
        }
    }

    func refreshModelCatalog() async {
        let language = InterfaceLanguage.current
        guard !InterfaceLanguage.isChinese(language) else {
            modelCatalogRequest = UUID()
            modelCatalog = nil
            modelCatalogError = nil
            modelCatalogLanguage = nil
            return
        }
        guard let scope = listeningScope, let login = listeningAuthorizationID, let client = liveClient() else { return }
        let revision = modeRevision
        let request = UUID()
        modelCatalogRequest = request
        let current = { !Task.isCancelled && self.modelCatalogRequest == request && self.listeningScope == scope
            && self.listeningAuthorizationID == login && InterfaceLanguage.current == language }
        do {
            let models = try await client.models()
            guard current() else { return }
            if modelCatalog != models { modelCatalog = models }
            if modelCatalogLanguage != language { modelCatalogLanguage = language }
            if !modeBusy, modeRevision == revision { modelCatalogError = nil }
        } catch {
            guard current(), !modeBusy, modeRevision == revision, availableModelCatalog == nil else { return }
            modelCatalogError = String(localized: "Couldn't load the model list. Please try again.")
        }
    }

    /// A model is shown as selected only after the owner profile confirms it.
    func selectPowerModel(_ model: String?, adminChoice: Bool = false) async {
        let language = InterfaceLanguage.current
        guard let current = availableModelCatalog, canSelectMode,
              ModelCatalogPresentation.canSelect(model, in: current, language: language, adminChoice: adminChoice, inGroup: isFamilyContext),
              model != nil || !ModelCatalogPresentation.isCurrentDefault(agentModel, mode: mode, in: current, language: language),
              let scope = listeningScope, let login = listeningAuthorizationID, let client = liveClient() else { return }
        if !isPro { refusePower(); return }
        modeRevision += 1
        let revision = modeRevision
        let currentSave = { !Task.isCancelled && self.listeningScope == scope && self.listeningAuthorizationID == login && self.modeRevision == revision }
        modeBusy = true; modelCatalogError = nil
        defer { if modeRevision == revision { modeBusy = false } }
        let ticket = region.profileOrder.start()
        do {
            let profile = try await client.updateProfile(mode: adminChoice ? "Power" : nil, model: model, clearModel: model == nil)
            guard currentSave(), region.profileOrder.confirm(ticket) else { return }
            applyProfile(profile)
            guard profile.model == model, !adminChoice || profile.mode == "Power" else {
                modelCatalogError = String(localized: "Your model wasn't saved. Please try again."); return
            }
            if let selected = profile.mode { mode = selected; modeAvailable = true }
            persistProfile()
        } catch let error as InstantAPIError where error.code == "subscription_required" || error.code == "boost_required" {
            guard currentSave() else { return }
            applyPlan(AccountPlan(tier: "free")); refusePower()
        } catch {
            guard currentSave() else { return }
            modelCatalogError = GroupPermissions.refusal(error, fallback: String(localized: "Couldn't confirm your model. Retry to check your saved preference."))
        }
    }

    private func refusePower() {
        if isFamilyContext { powerNeedsBoost += 1 } else { paywall = .power }
    }

    func selectMode(_ selected: String) async {
        guard ["Balanced", "Power"].contains(selected), selected != mode, canSelectMode,
              let scope = listeningScope, let login = listeningAuthorizationID, let client = liveClient() else { return }
        // Power is part of Pro: a Free account sees the plan, not a request that would be refused.
        if selected == "Power", !isPro { refusePower(); return }
        modeRevision += 1
        let revision = modeRevision
        let currentSave = { !Task.isCancelled && self.listeningScope == scope && self.listeningAuthorizationID == login && self.modeRevision == revision }
        modeBusy = true; modeError = nil
        defer { if modeRevision == revision { modeBusy = false } }
        let ticket = region.profileOrder.start()
        do {
            let profile = try await client.updateProfile(mode: selected)
            guard currentSave(), region.profileOrder.confirm(ticket) else { return }
            applyProfile(profile)
            guard profile.mode == selected else { modeError = String(localized: "Your mode wasn't saved. Please try again."); return }
            mode = selected; modeAvailable = true; persistProfile()
        } catch let error as InstantAPIError where error.code == "subscription_required" || error.code == "boost_required" {
            guard currentSave() else { return }
            applyPlan(AccountPlan(tier: "free")); refusePower()
        } catch {
            guard currentSave() else { return }
            modeError = GroupPermissions.refusal(error, fallback: String(localized: "Couldn't confirm your mode. Retry to check your saved preference."))
        }
    }

    func resetDemo() {
        resetFamilyState()
        clearOwnerProfiles()
        openedChatBinding = nil
        replyFeedback.clear()
        pendingBriefDraft = nil
        driveChatDraft = nil
        rewindNoteToOpen = nil
        invalidateOperation()
        stopDeviceConnection()
        for key in defaults.dictionaryRepresentation().keys where key.hasPrefix("instant.") && !key.hasPrefix("instant.listening.") && key != "instant.installationID" && key != Self.debugModeKey { defaults.removeObject(forKey: key) }
        isOnboarded = false; onboardingStep = 0; selectedTab = 0; phonePromptClosed = false
        profileLinks = ProfileLinks(); profileResearch = nil; linksPrompted = nil; aiConsent = nil; photoConsent = nil
        displayName = ""; profileDisplayName = nil; profileLocation = nil; profileLoaded = false; connectedServices = []; messages = []; resetConversation(); hasOlderMessages = false
        ownerFollower?(nil, nil)
        ConversationStore.removeAll()
        mainChatSync.signOut()
        isThinking = false; composerNotice = nil; connection = nil; activeSubmission = nil
        activeOwnerID = nil; groupUsage.close(); familyEnabled = false; familyGateRead = false; familyNotice = nil; family.reset()
        keptSpaces = nil; modeKnown = false; accountPhoto.bind(nil); FaceImages.shared.clear(); refusedFamilies = []
        useLiveBackend = false; mode = "Balanced"; backendURL = "http://127.0.0.1:3001"; plan = nil; accountId = nil; paywall = nil
        billedPlan = nil; billedPlanError = nil; savedSpeechInput = nil
        modeRevision += 1; modeBusy = false; modeAvailable = nil; modeError = nil
        agentModel = nil; modelCatalog = nil; modelCatalogRequest = UUID(); modelCatalogError = nil
        calendarEnabled = false; remindersEnabled = false; contactsEnabled = false
    }

    func chooseSuggestion(_ suggestion: ProfileResearch.Suggestion) {
        send(suggestion.prompt, toAgent: true)
    }

    /// The local-dev identity only talks to a loopback/private-network origin
    /// with no path. The locally configured production origin is also allowed
    /// at its configured path.
    /// The API the watch should speak to: the same server this iPhone uses.
    func apiEndpointString() -> String? { (try? endpoint())?.absoluteString }

    func endpoint() throws -> URL {
        guard var parts = URLComponents(string: backendURL.trimmingCharacters(in: .whitespacesAndNewlines)),
              ["http", "https"].contains(parts.scheme?.lowercased() ?? ""),
              parts.user == nil, parts.password == nil, parts.query == nil, parts.fragment == nil
        else { throw URLError(.badURL) }
        let host = parts.host?.lowercased() ?? ""
        let isProduction = host == Self.productionHost
        guard isProduction ? parts.path == Self.productionPath
            : Self.isLocalDevelopmentHost(host) && (parts.path.isEmpty || parts.path == "/")
        else { throw URLError(.badURL) }
        parts.scheme = parts.scheme?.lowercased()
        parts.host = host
        parts.path = isProduction ? Self.productionPath : ""
        if (parts.scheme == "http" && parts.port == 80) || (parts.scheme == "https" && parts.port == 443) { parts.port = nil }
        guard let url = parts.url else { throw URLError(.badURL) }
        return url
    }

    nonisolated private static func isLocalDevelopmentHost(_ host: String) -> Bool {
        WatchQuestionAccount.isLocalHost(host)
    }

    /// A client for live features outside the main chat (such as Tasks), or nil in offline Demo.
    func liveClient() -> InstantClient? {
        guard useLiveBackend, !requiresAccountSession || listeningAuthorizationID != nil, let url = try? endpoint() else { return nil }
        return contextClient(url)
    }

    /// A client in the active context.
    private func contextClient(_ url: URL) -> InstantClient {
        InstantClient(baseURL: url, tokenProvider: activeTokenProvider, session: session, ownerID: activeOwnerID, localMainChat: true)
    }

    func downloadFile(_ file: DeliveredFile) async throws -> URL {
        guard let api = listeningClient() else { throw CancellationError() }
        let access = try deliveredFileAccess(file.fileId)
        let downloaded = try await fileWork.value("file|\(access.key)|\(file.fileId)|\(file.localName)|\(file.sizeBytes)") {
            try await api.downloadFile(file, into: access.folder, publish: access.publish) { try await access.validate() }
        }
        try access.validate()
        DeliveredFileCache.markUsed(downloaded)
        return downloaded
    }

    func downloadPreview(_ preview: AttachmentPreview) async throws -> URL {
        guard let api = listeningClient() else { throw CancellationError() }
        let access = try deliveredFileAccess(preview.fileId)
        let downloaded = try await api.downloadPreview(preview, into: access.folder, publish: access.publish) {
            try await access.validate()
        }
        try access.validate()
        DeliveredFileCache.markUsed(downloaded)
        return downloaded
    }

    func downloadThumbnail(_ file: DeliveredFile) async throws -> URL {
        switch file.thumbnailSource {
        case .preview(let preview): return try await downloadPreview(preview)
        case .original(let original): return try await downloadFile(original)
        }
    }

    func downloadMedia(_ media: TodayMedia) async throws -> URL {
        #if DEBUG
        if let preview = try TodayPreview.mediaFile(media) { return preview }
        #endif
        guard let api = listeningClient() else { throw CancellationError() }
        let access = try deliveredFileAccess(media.fileId)
        let downloaded = try await api.downloadMedia(media, into: access.folder, publish: access.publish) {
            try await access.validate()
        }
        try access.validate()
        DeliveredFileCache.markUsed(downloaded)
        return downloaded
    }

    func deliveredFileAccess(_ fileID: String) throws -> (folder: URL, key: String, validate: @MainActor @Sendable () throws -> Void, publish: InstantClient.DownloadPublisher) {
        guard let scope = listeningScope, let authorization = listeningAuthorizationID else { throw CancellationError() }
        if mainChatSync.scope != accountScope { configureMessageSync() }
        let owner = activeOwnerID?.lowercased() ?? ""
        let epoch = mainChatSync.fileEpoch(owner: owner)
        let validate: @MainActor @Sendable () throws -> Void = { [weak self] in
            guard let self, self.listeningScope == scope, self.listeningAuthorizationID == authorization,
                  self.mainChatSync.fileEpoch(owner: owner) == epoch,
                  self.mainChatSync.permitsDeliveredFile(owner: owner, fileID: fileID) else { throw CancellationError() }
            try Task.checkCancellation()
        }
        try validate()
        if let database = mainChatSync.database {
            for message in conversation.messages where !activeChatTombstones.contains(message.id)
                && message.files.contains(where: { $0.fileId == fileID || $0.preview?.fileId == fileID }) {
                try database.rememberDeliveredFile(scopeOwner: owner, messageID: message.id, fileID: fileID)
            }
        }
        return (DeliveredFileCache.folder(scope), "\(scope)|\(authorization)|\(epoch?.uuidString ?? "")", validate, { @MainActor staged, destination in
            try validate()
            try InstantClient.publishDownload(staged, to: destination)
        })
    }

    func uploadCache(scope: String) -> UploadKeep {
        let authorization = listeningAuthorizationID
        let owner = activeOwnerID?.lowercased() ?? ""
        let epoch = mainChatSync.fileEpoch(owner: owner)
        return { [weak self] bytes, file, preview, source in
            guard let self, let authorization, listeningAuthorizationID == authorization, listeningScope == scope,
                  mainChatSync.fileEpoch(owner: owner) == epoch, mainChatSync.permitsDeliveredFile(owner: owner, fileID: file.deliveredFile.fileId) else { return }
            let folder = DeliveredFileCache.folder(scope)
            let delivered = file.deliveredFile
            if source.map({ (try? InstantClient.keepDownload(copying: $0, fileId: delivered.fileId, name: delivered.localName, in: folder)) != nil }) != true {
                try? InstantClient.keepDownload(bytes, fileId: delivered.fileId, name: delivered.localName, in: folder)
            }
            if let preview, let kept = file.preview, mainChatSync.permitsDeliveredFile(owner: owner, fileID: kept.fileId) {
                try? InstantClient.keepDownload(preview.data, fileId: kept.fileId, name: AttachmentPreview.localName, in: folder)
            }
        }
    }

    func shoppingProducts(messageID: String, selectionID: String, productID: String? = nil) async throws -> ShoppingProducts {
        guard let scope = listeningScope, let api = listeningClient() else { throw CancellationError() }
        let result = try await api.shoppingProducts(messageId: messageID, selectionId: selectionID, productId: productID)
        try Task.checkCancellation()
        guard listeningScope == scope else { throw CancellationError() }
        return result
    }

    /// Everything that shows context is isolated by endpoint, the actual signed-in account AND the active owner.
    /// Personal is the account scope alone, as before Family existed.
    var listeningScope: String? { accountScope.map { $0 + Self.ownerSuffix(activeOwnerID) } }

    var accountScope: String? {
        guard useLiveBackend, let url = try? endpoint() else { return nil }
        if usesRealAuth || requiresAccountSession {
            guard let identity = keptClerkIdentity else { return nil }
            return url.absoluteString + "|" + identity
        }
        // Never advertise the local fixture identity to a Watch, where an offline recording binds its owner permanently.
        guard Self.isLocalDevelopmentHost(url.host?.lowercased() ?? "") else { return nil }
        return url.absoluteString + "|" + Self.liveIdentity
    }

    /// A login binding for Rewind continuations, never a local storage namespace.
    /// Read directly at cleanup so a delayed UI reconfiguration cannot admit an old response.
    var listeningAuthorizationID: String? {
        guard let scope = accountScope else { return nil }
        if requiresAccountSession {
            guard usesRealAuth, Clerk.shared.isLoaded, Clerk.shared.session?.status == .active,
                  let identity = ClerkTokenProvider.clerkIdentity() else { return nil }
            return scope + "|session:" + identity.sessionID
        }
        return scope
    }

    var legacyRewindAuthorizationID: String? {
        guard let owner = activeOwnerID, groupWorkAccess.allowsWork else { return nil }
        return listeningAuthorizationID.map { $0 + Self.ownerSuffix(owner) }
    }

    func configurePersonalRewind(_ listening: ListeningModel) {
        let authorizationID = listeningAuthorizationID
        listening.local.aiConsent = { [weak self] in self?.aiConsent }
        listening.local.personalNotesAllowed = { [weak self] in self?.rewindAvailable == true && self?.familyOnly == false }
        listening.configure(scope: accountScope, client: accountClient(), authorizationID: authorizationID,
            isCurrent: { [weak self] in authorizationID != nil && self?.listeningAuthorizationID == authorizationID },
            canStart: { [weak self] in self?.familyOnly == false && self?.rewindAvailable == true })
    }

    func listeningClient() -> InstantClient? { accountClient()?.owner(activeOwnerID) }

    /// The client for reading one Family's routes (`/family/...`): the active Family by `Impo-Owner`; in Personal no
    /// header, which the server reads as the person's first Family (a super admin may be in several). A change to a
    /// Family always names it (`FamilyModel.run`).
    func familyClient() -> InstantClient? { accountClient()?.owner(activeOwnerID) }

    func connectHangProbe() {
        guard listeningAuthorizationID != nil, let url = try? endpoint() else { return }
        HangProbe.shared.connect(url: url, provider: activeTokenProvider)
    }

    /// The signed-in account's client without a context header: Personal, and identity routes.
    func accountClient() -> InstantClient? {
        guard listeningAuthorizationID != nil, let url = try? endpoint() else { return nil }
        return InstantClient(baseURL: url, tokenProvider: activeTokenProvider, session: session, localMainChat: true)
    }

    private var groupTemplateCacheKey: String? {
        guard let endpoint = try? endpoint() else { return nil }
        return "instant.groupTemplates.\(InterfaceLanguage.current)|\(endpoint.absoluteString)"
    }

    func keptGroupTemplates() -> [GroupTemplate] {
        guard let key = groupTemplateCacheKey, let data = defaults.data(forKey: key) else { return [] }
        return (try? JSONDecoder().decode([GroupTemplate].self, from: data)) ?? []
    }

    func refreshGroupTemplates() async -> [GroupTemplate]? {
        guard let key = groupTemplateCacheKey, let login = listeningAuthorizationID, let client = accountClient(),
              let catalog = try? await client.groupTemplates(), !Task.isCancelled,
              listeningAuthorizationID == login, groupTemplateCacheKey == key else { return nil }
        if let data = try? JSONEncoder().encode(catalog) { defaults.set(data, forKey: key) }
        return catalog
    }

    func groupSetupConnectors(owner: String) -> ConnectorsModel {
        let model = ConnectorsModel(session: session, defaults: defaults)
        model.configure(endpoint: listeningAuthorizationID != nil ? (try? endpoint()) : nil,
                        identityTag: activeIdentityTag + Self.ownerSuffix(owner), tokenProvider: activeTokenProvider, ownerID: owner)
        return model
    }

    private func invalidateOperation() {
        operationID = UUID()
        retireSessionTask(responseTask)
        retireSessionTask(familyChatRead)
        retireSessionTask(olderChatTask)
        olderChatTask = nil
        isLoadingOlder = false
        loadingChatGapBefore = nil
        familyChatRead = nil
        followingChatReply = false
        conversation.stopFollowing()
        pendingChatVersion = nil
        responseTask = nil
        responseScope = nil
        isLoadingHistory = false
        isThinking = false
        activeSubmission = nil
    }

    private func isCurrent(_ context: LiveContext) -> Bool {
        !Task.isCancelled && useLiveBackend && operationID == context.operationID && (try? endpoint()) == context.endpoint
            && activeContextTag == context.identity
    }

    private func check(_ context: LiveContext) throws {
        guard isCurrent(context) else { throw CancellationError() }
    }

    /// `pendingInputs` lives in UserDefaults, which Observation cannot see; each write moves this.
    private var pendingInputsRevision = 0
    private func outgoingObject(_ key: String) -> [String: Any]? {
        guard let raw = defaults.object(forKey: key) else { return [:] }
        return (raw as? Data).flatMap(OutgoingStoredJSON.object)
    }
    private func decodedInput(_ value: Any) -> PendingInput? {
        guard let input = OutgoingStoredJSON.decode(PendingInput.self, value), !input.clientID.isEmpty,
              input.delivery == nil || input.delivery?.clientId == input.clientID else { return nil }
        return input
    }
    private func restoreOutbox(_ scope: String) {
        chatOutbox.restore(scope)
        guard scope == conversationScope, let pending = pendingInputs[scope], let entry = Self.outboxSend(pending, scope: scope),
              (try? chatOutbox.adopt(entry, voice: pending.audio, scope: scope)) != nil else { return }
        var inputs = pendingInputs
        inputs.removeValue(forKey: scope)
        pendingInputs = inputs
    }
    private static func outboxSend(_ pending: PendingInput, scope: String) -> ChatSend? {
        let attachments = pending.attachments ?? []
        guard UUID(uuidString: pending.clientID) != nil, Set(attachments.map(\.id)) == Set(pending.attachmentIds ?? attachments.map(\.id)) else { return nil }
        var delivery = pending.delivery ?? OutgoingDelivery(scope: scope, clientId: pending.clientID, text: pending.text)
        delivery.scope = scope
        let attempted = pending.delivery.map { $0.phase != .preparing || $0.attempt > 0 } ?? false
        var receipt: ChatSend.Receipt?
        if delivery.phase == .accepted {
            guard let messageID = delivery.serverMessageId else { return nil }
            receipt = ChatSend.Receipt(messageID: messageID, submissionID: pending.route == .members ? nil : delivery.receiptKey)
        } else if attempted {
            delivery.apply(.restored)
        }
        return ChatSend(delivery: delivery, context: pending.clientContext ?? .current(), files: attachments.map(ChatSend.File.ready),
                        mainRoute: pending.route, gadget: pending.gadgetTarget, deviceID: pending.deviceID, receipt: receipt,
                        waitsForAccount: attempted ? nil : true, mentions: pending.mentions, sticker: pending.sticker,
                        voice: pending.audio.map { _ in ChatSend.Voice(mimeType: pending.audioMimeType ?? "audio/mp4") })
    }
    var deliveryRecovery: String? {
        _ = pendingInputsRevision
        guard useLiveBackend else { return nil }
        if let scope = listeningScope, let problem = chatOutbox.recovery(scope) { return problem }
        guard let pending = outgoingObject("instant.pendingLiveInputs"), let accepted = outgoingObject("instant.acceptedLiveInputs") else { return OutgoingStoredJSON.recoveryMessage }
        if pending.values.contains(where: { decodedInput($0) == nil }) || accepted.values.contains(where: { value in
            guard let rows = value as? [Any] else { return true }
            return rows.contains { decodedInput($0) == nil }
        }) { return OutgoingStoredJSON.recoveryMessage }
        return nil
    }
    func reloadSavedMessages() {
        if let scope = listeningScope { chatOutbox.restore(scope, retry: true) }
        pendingInputsRevision += 1
        if !defersChatDelivery, let url = try? endpoint() { startLive(endpoint: url) }
        else { showConversation() }
    }
    private var pendingInputs: [String: PendingInput] {
        get { outgoingObject("instant.pendingLiveInputs")?.compactMapValues(decodedInput) ?? [:] }
        set {
            guard let original = outgoingObject("instant.pendingLiveInputs") else { return }
            var merged = original.filter { decodedInput($0.value) == nil }
            for (scope, value) in newValue where merged[scope] == nil { merged[scope] = OutgoingStoredJSON.encode(value) }
            guard let data = try? JSONSerialization.data(withJSONObject: merged) else { return }
            defaults.set(data, forKey: "instant.pendingLiveInputs"); pendingInputsRevision += 1
        }
    }
    private var acceptedInputs: [String: [PendingInput]] {
        get { outgoingObject("instant.acceptedLiveInputs")?.compactMapValues { ($0 as? [Any])?.compactMap(decodedInput) } ?? [:] }
        set {
            guard let original = outgoingObject("instant.acceptedLiveInputs") else { return }
            var merged = original.filter { !($0.value is [Any]) }
            for scope in Set(original.keys).union(newValue.keys) where merged[scope] == nil {
                let opaque = (original[scope] as? [Any] ?? []).filter { decodedInput($0) == nil }
                merged[scope] = opaque + (newValue[scope] ?? []).compactMap { OutgoingStoredJSON.encode($0) }
            }
            guard let data = try? JSONSerialization.data(withJSONObject: merged) else { return }
            defaults.set(data, forKey: "instant.acceptedLiveInputs"); pendingInputsRevision += 1
        }
    }
    private func localMessage(_ pending: PendingInput, scope: String) -> ChatMessage {
        var message = ChatMessage(id: pending.clientID, role: "user", text: pending.delivery?.phase == .accepted ? pending.delivery!.text : pending.text, files: pending.attachments?.map(\.deliveredFile) ?? [], createdAt: ChatDayContext.parse(pending.clientContext?.currentDate))
        message.spoken = pending.audio != nil || pending.audioMimeType != nil
        message.startsAgentTurn = pending.route != .members
        message.addressedTo = pending.route?.addressedTo
        message.sticker = pending.sticker
        message.mentions = (pending.mentions ?? []).map { MessageMention(userId: $0.userId, name: $0.name, isSelf: false) }
        message.driveFile = pending.clientContext?.file
        message.delivery = pending.delivery ?? OutgoingDelivery(scope: scope, clientId: pending.clientID, text: pending.text)
        if message.startsAgentTurn, pending.delivery?.phase == .accepted, let id = pending.delivery?.receiptKey {
            message.trace = MessageTrace(turnId: nil, submissionId: id)
        }
        return message
    }
    @discardableResult
    func send(_ raw: String, attachments: [UploadedAttachment] = [], uploads: [ComposerUpload] = [], gadget: GadgetMentionTarget? = nil, toAgent: Bool = false,
              file: DriveFileReference? = nil, mentions picked: [MemberMention] = []) -> Bool {
        let text = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        let named = isFamilyContext ? Set(MainChatMentions.sentMentions(text, picked: picked)) : []
        var seenMentions = Set<String>()
        let mentions = picked.filter { named.contains($0.userId) && seenMentions.insert($0.userId).inserted }
        guard !text.isEmpty || !attachments.isEmpty || !uploads.isEmpty else { return false }
        guard deliveryRecovery == nil else { composerNotice = OutgoingStoredJSON.recoveryMessage; return false }
        let target = gadgetMentionsAvailable ? gadget : nil
        let skill = isFamilyContext && text.first == "/" && SkillCommands.matches(text, in: keptDriveSkills?.skills ?? [])
        let route = GroupAskAgentState.route(family: isFamilyContext, explicit: toAgent, text: text, hasGadget: target != nil, matchesSkill: skill)
        guard text.utf16.count <= 32_768, !text.contains("\0") else {
            composerNotice = String(localized: "Please shorten this message to 32,768 characters or fewer and remove null characters.")
            return false
        }
        guard route != .members || GroupMessageText.fits(text) else {
            let limit = GroupMessageText.clipped(text).utf16.count.formatted()
            composerNotice = String(localized: "Keep this message under \(limit) characters.")
            return false
        }
        if useLiveBackend {
            guard let scope = listeningScope else {
                composerNotice = String(localized: "Your account is reconnecting. Keep your message here and try again in a moment.")
                return false
            }
            guard (try? endpoint()) != nil else {
                composerNotice = String(localized: "Use a loopback or private local-network server origin, such as http://192.168.1.10:3001, without a path or credentials.")
                return false
            }
            restoreOutbox(scope)
            let waitsForAccount = defersChatDelivery
            let waitsForNetwork = !waitsForAccount && networkOffline
            let waits = waitsForAccount || waitsForNetwork
            let id = UUID().uuidString
            var context = MessageClientContext.current()
            context.file = file
            let entry = ChatSend(delivery: OutgoingDelivery(scope: scope, clientId: id, text: text),
                                 context: context, files: attachments.map(ChatSend.File.ready) + uploads.map { .local($0.file) },
                                 mainRoute: route, gadget: target, afterSequence: conversation.messages.last?.sequence,
                                 waitsForAccount: waitsForAccount ? true : nil, waitsForNetwork: waitsForNetwork ? true : nil,
                                 mentions: mentions.isEmpty ? nil : mentions)
            let staged = waits ? uploads.map { ComposerUpload(scope: $0.scope, file: $0.file, bytes: $0.bytes, source: $0.source, job: nil) } : uploads
            guard capture(entry, uploads: staged, scope: scope) else { return false }
            ListeningDiagnostics.shared.record("chat.send_started", ["clientMessageId":id])
            if waits { uploads.forEach { $0.job?.cancel() } }
            else { sendFromOutbox(scope: scope) }
        } else {
            invalidateOperation()
            let token = operationID
            messages.append(ChatMessage(role: "user", text: text))
            composerNotice = nil
            isThinking = true
            saveDemoMessages()
            responseTask = Task {
                try? await Task.sleep(for: .milliseconds(650))
                guard !Task.isCancelled, operationID == token, !useLiveBackend else { return }
                messages.append(ChatMessage(role: "assistant", text: demoReply(to: text)))
                isThinking = false
                responseTask = nil
                saveDemoMessages()
            }
        }
        if useLiveBackend, route != .members { appReview.sent() }
        // A new message ends Auto read's wait for the previous reply (contracts/message-actions.md, Timing).
        ReadAloudPlayer.shared.cancelPendingRetries()
        return true
    }

    func sendReplyLink(_ label: String, of reply: ChatMessage, in scope: String?) -> Bool {
        guard scope == listeningScope else { return true }
        guard isFamilyContext else { _ = send(label, toAgent: true); return true }
        guard let scope, !usedReplyLinks.contains(reply.id),
              send(ReplyParts.groupMessage(label, answering: reply.text), toAgent: true) else { return false }
        usedReplyLinksByScope[scope, default: []].insert(reply.id)
        return true
    }

    private func capture(_ entry: ChatSend, uploads: [ComposerUpload] = [], voice: Data? = nil, scope: String) -> Bool {
        do { try chatOutbox.enqueue(entry, uploads: uploads, voice: voice, scope: scope, uploadScope: scope) }
        catch let full as ChatOutboxFull { composerNotice = full.errorDescription; return false }
        catch { composerNotice = String(localized: "Couldn't save your message on this device."); return false }
        composerNotice = nil
        showConversation("send")
        return true
    }

    private func refusedForFile(_ id: String, scope: String) -> PendingInput? {
        acceptedInputs[scope, default: []].first { $0.clientID == id && $0.delivery?.phase == .failed && $0.delivery?.failureCode == DriveFileReference.unavailableCode }
    }

    func canSendWithoutFile(_ id: String) -> Bool {
        guard let scope = listeningScope else { return false }
        if chatOutbox.entries(scope).contains(where: { $0.id == id }) { return true }
        return refusedForFile(id, scope: scope) != nil
    }

    func sendWithoutFile(_ id: String) {
        guard let scope = listeningScope, canSendWithoutFile(id) else { return }
        if chatOutbox.entries(scope).contains(where: { $0.id == id }) {
            guard chatOutbox.sendWithoutFile(id, scope: scope, after: conversation.messages.last?.sequence) else { composerNotice = String(localized: "Couldn't save your message on this device."); return }
            showConversation("outbox")
            sendFromOutbox(scope: scope)
            return
        }
        guard let refused = refusedForFile(id, scope: scope) else { return }
        let all = acceptedInputs[scope, default: []]
        acceptedInputs[scope] = all.filter { $0.clientID != id }
        feed.discard(id)
        let toAgent = refused.route == .familyAskAgent
        let sent = if let clip = refused.audio {
            sendVoice(VoiceClip(data: clip, mimeType: refused.audioMimeType ?? "audio/mp4"), attachments: refused.attachments ?? [], toAgent: toAgent)
        } else {
            send(refused.text, attachments: refused.attachments ?? [], gadget: refused.gadgetTarget, toAgent: toAgent)
        }
        if !sent { acceptedInputs[scope] = all; showConversation("failed") }
    }

    func canDeleteFailedChat(_ id: String) -> Bool {
        guard let scope = listeningScope else { return false }
        return chatOutbox.entries(scope).contains { $0.id == id && $0.delivery.phase == .failed }
            || acceptedInputs[scope, default: []].contains { $0.clientID == id && $0.delivery?.phase == .failed }
            || (pendingInputs[scope]?.clientID == id && pendingInputs[scope]?.delivery?.phase == .failed)
    }

    func deleteFailedChat(_ id: String) {
        guard let scope = listeningScope else { return }
        if chatOutbox.entries(scope).contains(where: { $0.id == id }) { handleQueuedMessage(id, delete: true); return }
        guard canDeleteFailedChat(id) else { return }
        acceptedInputs[scope] = acceptedInputs[scope, default: []].filter { $0.clientID != id || $0.delivery?.phase != .failed }
        if pendingInputs[scope]?.clientID == id, pendingInputs[scope]?.delivery?.phase == .failed { pendingInputs.removeValue(forKey: scope) }
        feed.discard(id)
        showConversation("delete")
    }

    func handleQueuedMessage(_ id: String, delete: Bool = false) {
        guard let scope = listeningScope else { return }
        restoreOutbox(scope)
        let changed = delete ? chatOutbox.delete(id, scope: scope) : chatOutbox.retry(id, scope: scope, after: conversation.messages.last?.sequence)
        guard changed else {
            if chatOutbox.entries(scope).contains(where: { $0.id == id && $0.voice?.durationMs != nil }) { Haptics.failure() }
            else { composerNotice = String(localized: "Couldn't save your message on this device.") }
            return
        }
        if delete { feed.discard(id) }
        showConversation(delete ? "delete" : "outbox")
        sendFromOutbox(scope: scope)
    }

    func networkChanged(available: Bool) {
        let returned = networkOffline && available
        networkOffline = !available
        guard returned, isForeground, useLiveBackend, let scope = listeningScope else { return }
        sendFromOutbox(scope: scope)
    }

    private func sendFromOutbox(scope: String) {
        guard !defersChatDelivery, !networkOffline, listeningScope == scope,
              let authorization = listeningAuthorizationID, let api = listeningClient(), let endpoint = try? endpoint() else { return }
        let tools = availableDeviceTools, installation = installationID
        let deviceScope = deviceScope(endpoint)
        let outbox = chatOutbox
        let check: ChatOutbox.Check = { [weak self] in
            try Task.checkCancellation()
            guard self?.listeningScope == scope, self?.listeningAuthorizationID == authorization,
                  self?.defersChatDelivery == false else { throw CancellationError() }
        }
        chatOutbox.drain(scope, client: api, check: check,
                         keep: uploadCache(scope: scope), prepare: { [weak self] entry, api, check in
            guard entry.mainRoute != .members, entry.deviceID == nil else { return entry }
            try check()
            var prepared = entry
            if let device = HeldDeviceRegistration.usableID(self?.heldDevice, scope: deviceScope, tools: tools) {
                prepared.deviceID = device
            } else {
                let device = try await api.registerDevice(installationId: installation, tools: tools)
                try check()
                self?.heldDevice = HeldDeviceRegistration(scope: deviceScope, deviceID: device.deviceId, tools: tools)
                prepared.deviceID = device.deviceId
            }
            return prepared
        }, queuesOffline: true, submit: { [weak self] entry, api, check in
            var failures = 0
            while true {
                do {
                    try check()
                    let clip: Data? = if entry.voice == nil { nil } else { try await outbox.voiceClip(entry) }
                    try check()
                    return try await Self.submitChat(entry, voice: clip, api: api)
                } catch {
                    failures += 1
                    let current = self?.listeningScope == scope
                    guard failures <= 3, isTransientNetworkError(error), !ChatOutbox.isOffline(error), !ChatOutbox.isCancellation(error) else {
                        if failures > 1, current, self?.connection == .reconnecting { self?.connection = nil }
                        throw error
                    }
                    ListeningDiagnostics.shared.record("chat.send_retry", ["attempt": String(failures), "clientMessageId": entry.id])
                    if current { self?.connection = .reconnecting }
                    try await Task.sleep(for: .seconds(1 << (failures - 1)))
                }
            }
        }, accepted: { [weak self] entry in
            guard let self, let receipt = entry.receipt, self.listeningAuthorizationID == authorization else { return }
            if let submission = receipt.submissionID { ChatTraceLinks.record(scope: scope, messageID: receipt.messageID, submissionID: submission, defaults: self.defaults) }
            ListeningDiagnostics.shared.record("chat.message_accepted", ["clientMessageId": entry.id, "messageId": receipt.messageID])
            guard self.listeningScope == scope, self.isForeground else { return }
            if let submission = receipt.submissionID {
                self.ownSubmissions.insert(submission)
                if entry.gadget == nil { self.questionAccepted(submission, spent: receipt.spentUsage) }
            }
            self.mainChatSync.interrupt()
            self.startLive(endpoint: endpoint, following: receipt.submissionID.map { [$0] } ?? [])
        }, failed: { [weak self] entry, error in
            guard let self, self.listeningScope == scope else { return }
            var fields: [String: String] = ["phase": "send", "clientMessageId": entry.id]
            if let refusal = error as? InstantAPIError {
                fields["status"] = String(refusal.statusCode)
                fields["reason"] = refusal.code
                fields["requestId"] = refusal.requestId
            }
            ListeningDiagnostics.shared.error("chat.request_failed", error, fields)
            if self.isForeground {
                self.mainChatSync.interrupt()
                self.startLive(endpoint: endpoint)
            } else { self.showConversation("failed") }
            if let notice = self.sendRefusalNotice(entry, error: error) { self.composerNotice = notice }
        })
    }

    private static func submitChat(_ entry: ChatSend, voice clip: Data?, api: InstantClient) async throws -> ChatSend.Receipt {
        let ids = entry.readyFiles.map(\.id)
        if entry.mainRoute == .members {
            let saved = if let clip, let voice = entry.voice {
                try await api.sendFamilyVoiceMessage(clientMessageId: entry.id, audio: clip, mimeType: voice.mimeType, attachmentIds: ids,
                                                     driveFile: entry.context.file, durationMs: voice.durationMs, text: voice.text)
            } else {
                try await api.sendFamilyMessage(clientMessageId: entry.id, text: entry.delivery.text, attachmentIds: ids, sticker: entry.sticker,
                                                driveFile: entry.context.file, mentions: (entry.mentions ?? []).map(\.userId))
            }
            return ChatSend.Receipt(messageID: saved.messageId, sequence: saved.sequence, text: entry.voice == nil ? nil : saved.text)
        }
        if let clip, let voice = entry.voice {
            let sent = try await api.sendVoiceMessage(clientMessageId: entry.id, audio: clip, mimeType: voice.mimeType, deviceId: entry.deviceID,
                clientContext: entry.context, attachmentIds: ids, steer: true, route: entry.mainRoute ?? .agent)
            return ChatSend.Receipt(messageID: sent.messageId, submissionID: sent.submissionId, text: sent.text, spentUsage: sent.spentUsage)
        }
        let receipt = try await api.sendMessage(clientMessageId: entry.id, text: entry.delivery.text, deviceId: entry.deviceID, clientContext: entry.context,
            attachmentIds: ids, steer: true, gadgetTarget: entry.gadget, route: entry.mainRoute ?? .agent, mentions: (entry.mentions ?? []).map(\.userId))
        return ChatSend.Receipt(messageID: receipt.messageId, submissionID: receipt.submissionId, spentUsage: receipt.spentUsage)
    }

    private func sendRefusalNotice(_ entry: ChatSend, error: any Error) -> String? {
        guard let refusal = error as? InstantAPIError else { return nil }
        if refusal.code == "empty_transcript", entry.voice != nil {
            return String(localized: "Didn't catch that. Hold the input field while you speak, then release.")
        }
        guard refusal.statusCode == 404, !refusal.retryable, !DriveFileReference.isUnavailable(error),
              (entry.mainRoute ?? .agent) != .agent || entry.gadget != nil else { return nil }
        if entry.gadget != nil { return String(localized: "That gadget isn't available to you here. Your message wasn't sent.") }
        applyChatAvailability(false, key: familyChatKey)
        return String(localized: "The group chat preview isn't available here anymore. Your message wasn't sent.")
    }

    func sendSticker(_ sticker: StickerCatalog.Sticker) -> Bool {
        guard familyChatActive, useLiveBackend, deliveryRecovery == nil, let scope = listeningScope,
              (try? endpoint()) != nil else { return false }
        restoreOutbox(scope)
        let waitsForAccount = defersChatDelivery
        let waitsForNetwork = !waitsForAccount && networkOffline
        let entry = ChatSend(delivery: OutgoingDelivery(scope: scope, clientId: UUID().uuidString, text: sticker.emoji),
                             context: MessageClientContext.current(), files: [], mainRoute: .members,
                             afterSequence: conversation.messages.last?.sequence,
                             waitsForAccount: waitsForAccount ? true : nil, waitsForNetwork: waitsForNetwork ? true : nil, sticker: sticker.id)
        guard capture(entry, scope: scope) else { return false }
        ListeningDiagnostics.shared.record("chat.send_started", ["clientMessageId":entry.id])
        StickerStore.shared.sent(sticker.id, account: accountScope)
        if !waitsForAccount && !waitsForNetwork { sendFromOutbox(scope: scope) }
        return true
    }

    /// Send a hold-to-talk clip with the files attached before the hold. A "…" bubble stands in
    /// for the words until the server returns its transcript; the server starts the reply from that same text.
    @discardableResult
    func sendVoice(_ clip: VoiceClip, attachments: [UploadedAttachment] = [], toAgent: Bool = false, file: DriveFileReference? = nil) -> Bool {
        let route = GroupAskAgentState.route(family: isFamilyContext, explicit: toAgent, text: "", hasGadget: false)
        guard useLiveBackend else {
            // Demo mode has no server to transcribe; UI tests supply the transcript.
            // Without a transcript the caller falls back to `transcribe`, which explains why.
            guard let text = clip.fixtureTranscript else { return false }
            var placeholder = ChatMessage(role: "user", text: "", files: attachments.map(\.deliveredFile))
            placeholder.spoken = true
            messages.append(placeholder)
            Task { [placeholder] in
                try? await Task.sleep(for: .milliseconds(1500))
                messages.removeAll { $0.id == placeholder.id }
                send(text, attachments: attachments, toAgent: toAgent, file: file)
            }
            ReadAloudPlayer.shared.cancelPendingRetries()
            return true
        }
        guard let scope = listeningScope else {
            composerNotice = String(localized: "Your account is reconnecting. Try again in a moment.")
            return false
        }
        guard (try? endpoint()) != nil else {
            composerNotice = String(localized: "Use a loopback or private local-network server origin, such as http://192.168.1.10:3001, without a path or credentials.")
            return false
        }
        guard deliveryRecovery == nil else { composerNotice = OutgoingStoredJSON.recoveryMessage; return false }
        restoreOutbox(scope)
        let waitsForAccount = defersChatDelivery
        let waitsForNetwork = !waitsForAccount && networkOffline
        var context = MessageClientContext.current()
        context.file = file
        let entry = ChatSend(delivery: OutgoingDelivery(scope: scope, clientId: UUID().uuidString, text: ""),
                             context: context, files: attachments.map(ChatSend.File.ready), mainRoute: route,
                             afterSequence: conversation.messages.last?.sequence,
                             waitsForAccount: waitsForAccount ? true : nil, waitsForNetwork: waitsForNetwork ? true : nil,
                             voice: ChatSend.Voice(mimeType: clip.mimeType, durationMs: route == .members ? clip.durationMs : nil, text: clip.text))
        guard capture(entry, voice: clip.data, scope: scope) else { return false }
        ListeningDiagnostics.shared.record("chat.voice_send_started", ["clientMessageId":entry.id,"bytes":String(clip.data.count)])
        if !waitsForAccount && !waitsForNetwork { sendFromOutbox(scope: scope) }
        if route != .members { appReview.sent() }
        // A new message ends Auto read's wait for the previous reply (contracts/message-actions.md, Timing).
        ReadAloudPlayer.shared.cancelPendingRetries()
        return true
    }

    func sendGroupVoice(_ clip: VoiceClip, scope: String, account: String, attachments: [UploadedAttachment], file: DriveFileReference?, sends: Bool) -> Bool {
        guard accountScope == account else { return false }
        let current = listeningScope == scope
        let waitsForAccount = defersChatDelivery
        let waitsForNetwork = !waitsForAccount && networkOffline
        var context = MessageClientContext.current()
        context.file = file
        var entry = ChatSend(delivery: OutgoingDelivery(scope: scope, clientId: UUID().uuidString, text: ""),
                             context: context, files: attachments.map(ChatSend.File.ready), mainRoute: .members,
                             afterSequence: current ? conversation.messages.last?.sequence : nil,
                             waitsForAccount: waitsForAccount ? true : nil, waitsForNetwork: waitsForNetwork ? true : nil,
                             voice: ChatSend.Voice(mimeType: "audio/mp4", durationMs: clip.durationMs, text: clip.text))
        if !sends || !current { entry.delivery.hold(ChatOutbox.voiceHeld) }
        chatOutbox.keepVoice(entry, audio: clip.data, scope: scope)
        guard current else { return true }
        ListeningDiagnostics.shared.record("chat.voice_send_started", ["clientMessageId":entry.id,"bytes":String(clip.data.count)])
        composerNotice = nil
        showConversation("send")
        if !waitsForAccount && !waitsForNetwork { sendFromOutbox(scope: scope) }
        ReadAloudPlayer.shared.cancelPendingRetries()
        return true
    }

    @discardableResult
    private func startLive(endpoint: URL, following runs: [String] = []) -> Task<Void, Never> {
        invalidateOperation()
        let context = LiveContext(operationID: operationID, endpoint: endpoint, identity: activeContextTag)
        responseScope = context.scope
        let api = contextClient(endpoint)
        registerSync()
        // History synchronization is not a reply. Only a saved outgoing command
        // or an active submission confirmed by history makes the chat busy.
        var admittedFollowing: [StoreEffect] = []
        for run in runs { admittedFollowing += conversation.followed(run) }
        showConversation("restore")
        isThinking = false
        liveSteps = []
        composerNotice = nil
        if connection != nil { connection = .reconnecting }
        isLoadingHistory = true
        let task = Task { [self] in
            defer {
                // Auth restoration can change the account while this read is in flight.
                // A finished task must still release its slot; it cannot strand all later restores.
                if operationID == context.operationID {
                    isThinking = false; isLoadingHistory = false
                    feed.settle(conversation)
                    chatEvent = "settle"
                    showTimeline()
                    responseTask = nil; responseScope = nil
                }
            }
            var failures = 0
            while true {
                do {
                    // Each pass may follow a pause; after a switch, this owner's input must not reach the next owner's chat.
                    try check(context)
                    try await recover(api: api, context: context, following: admittedFollowing)
                    return
                } catch {
                    guard isCurrent(context) else { return }
                    if error is CancellationError || (error as? URLError)?.code == .cancelled { return }
                    failures += 1
                    let unavailableHistory = Self.historyUnavailable(error) ||
                        (!conversation.working && (error as? InstantAPIError).map { (500...599).contains($0.statusCode) } == true)
                    if !unavailableHistory, isTransientNetworkError(error), failures <= 3 {
                        ListeningDiagnostics.shared.record("chat.stream_reconnect", ["attempt": String(failures)])
                        connection = (error as? URLError)?.code == .notConnectedToInternet ? .unreachable : .reconnecting
                        // A switch or sign-out cancels the pause; the operation ends there.
                        do { try await Task.sleep(for: .seconds(1 << (failures - 1))) } catch { return }
                        continue
                    }
                    var fields: [String:String] = ["phase": "send_or_recover"]
                    if let apiError = error as? InstantAPIError {
                        fields["status"] = String(apiError.statusCode)
                        fields["reason"] = apiError.code
                        fields["requestId"] = apiError.requestId
                    }
                    ListeningDiagnostics.shared.error("chat.request_failed", error, fields)
                    connection = .unreachable
                    return
                }
            }
        }
        responseTask = task
        return task
    }

    private func recover(api: InstantClient, context: LiveContext, following initial: [StoreEffect] = []) async throws {
        configureMessageSync()
        if mainChatSync.unsupported {
            try await recoverLegacy(api: api, context: context, following: initial)
            return
        }
        var follow = initial.compactMap { effect -> String? in if case .subscribe(let id) = effect { return id }; return nil }
        var followed = Set<String>()
        while true {
            try check(context)
            if !showSyncedChat(confirmActive: false), conversation.messages.isEmpty {
                showStoredConversation(ConversationStore(scope: context.scope, createIfMissing: false))
            }
            let operation = syncAccountMessages(followUpIfRunning: follow.isEmpty)
            if follow.isEmpty {
                isLoadingHistory = true
                await operation?.value
                try check(context)
                if mainChatSync.unsupported {
                    try await recoverLegacy(api: api, context: context, following: initial)
                    return
                }
                _ = showSyncedChat()
                isLoadingHistory = false
                follow = conversation.active.filter { !followed.contains($0) && conversation.brokenCount($0) < 5 }
                if follow.isEmpty {
                    if let failure = mainChatSync.failure { throw failure }
                    try await recoverUnhydratedChat(api: api, context: context)
                    refreshNewestMainChatAuthors()
                    connection = Self.connection(conversation.connection)
                    return
                }
            }
            isLoadingHistory = false
            for id in Set(follow).sorted() {
                try check(context)
                _ = conversation.followed(id)
                if !(try await consume(api: api, submissionID: id, context: context)).contains(.refresh(.streamBroken)) {
                    followed.insert(id)
                } else {
                    try await Task.sleep(for: .seconds(min(1.5 * pow(2, Double(conversation.brokenCount(id))), 30)))
                    try check(context)
                }
            }
            await operation?.value
            follow = []
        }
    }

    private func recoverUnhydratedChat(api: InstantClient, context: LiveContext) async throws {
        guard !conversation.working, let owner = messageOwner(activeOwnerID), let first = conversation.messages.first,
              conversation.messages.contains(where: { $0.role == "assistant" && $0.status == "completed" && !$0.bodyUnavailable && !$0.hasPartContent }),
              !messages.contains(where: \.hasContent) else { return }
        isLoadingHistory = true
        for delay in [1, 2, 4] {
            try await Task.sleep(for: .seconds(delay))
            try check(context)
            try await mainChatSync.recoverBodies(owner: owner, after: first.sequence - 1, using: api)
            try check(context)
            _ = showSyncedChat()
            if messages.contains(where: \.hasContent) { return }
        }
        throw InstantClientError.invalidResponse
    }

    private func recoverLegacy(api: InstantClient, context: LiveContext, following initial: [StoreEffect] = []) async throws {
        let store = ConversationStore(scope: context.scope)
        if let accountScope { store.markMainChat(account: accountScope) }
        var emptyHistoryReads = 0
        var effects = initial
        var replyRecoveryFloor: Int?
        while true {
            try check(context)
            isLoadingHistory = true
            await familyChatRead?.value
            try check(context)
            isLoadingHistory = true
            if conversation.messages.isEmpty { showStoredConversation(store) }
            var readCompletedReply = false
            var replaced = false
            let requestedVersion = sync.version
            var version: Int?
            let previousConfirmation = confirmedChatSequence
            var after = store.readAfter(conversation, confirmed: previousConfirmation)
            if let floor = replyRecoveryFloor, let cursor = after { after = min(floor, cursor) }
            let spaceRead = ReadStateRules.space(readState.spaces, owner: activeOwnerID)
            let serverTail: Int?
            if case .message(let message) = groupLastMessage(activeOwnerID, read: spaceRead) { serverTail = message.seq }
            else { serverTail = nil }
            var gap = store.historyGap
            var pass = MainChatHistoryPass(after: after, storedTail: previousConfirmation == nil ? store.latest(1).last : nil,
                                           serverTail: serverTail, confirmed: previousConfirmation, interrupted: gap)
            for _ in 0..<1000 {
                guard let request = pass.next else { break }
                let read = UUID().uuidString
                conversation.readStarted(read)
                let page: ConversationPage
                do {
                    let (result, readVersion) = try await chatPage(api, request, context: context)
                    page = result
                    if let readVersion { version = min(version ?? readVersion, readVersion) }
                } catch {
                    if isCurrent(context) { conversation.readFailed(read) }
                    throw error
                }
                try check(context)
                if let known = store.conversationId, known != page.conversationId {
                    store.reset()
                    resetConversation()
                    hasOlderMessages = false
                    replyRecoveryFloor = nil
                    effects = []
                    showConversation("reset")
                    replaced = true
                    break
                }
                do { try pass.received(page) }
                catch { conversation.readFailed(read); throw error }
                store.conversationId = page.conversationId
                let gapToWrite = pass.gap
                if request == .newest, let gapToWrite, gap != gapToWrite { store.historyGap = gapToWrite }
                store.store(page)
                if request != .newest || gapToWrite == nil, gap != gapToWrite { store.historyGap = gapToWrite }
                gap = gapToWrite
                chatHistoryGaps = gap.map { [.init(afterSequence: $0.after, beforeSequence: $0.before)] } ?? []
                readCompletedReply = readCompletedReply || page.messages.contains { $0.role == "assistant" && $0.status == "completed" }
                effects += conversation.pageRead(read, messages: page.messages.map(StoreMessage.init), activeSubmissions: page.activeSubmissions)
                switch request {
                case .newest:
                    confirmChatPage(page, after: nil)
                    if !page.hasMore { store.reachedStart = true }
                    hasOlderMessages = if let first = conversation.messages.first?.sequence {
                        !store.reachedStart || !store.before(first, limit: 1).isEmpty
                    } else { page.hasMore }
                case .forward(let after):
                    confirmChatPage(page, after: after)
                case .backward:
                    if !page.hasMore {
                        store.reachedStart = true
                        hasOlderMessages = false
                    }
                }
                connection = Self.connection(conversation.connection)
                showConversation("read")
            }
            if replaced { continue }
            guard pass.next == nil else { throw InstantClientError.invalidResponse }
            replyRecoveryFloor = nil
            sync.applied(SyncResource.mainChat, version: version ?? requestedVersion)
            if !conversation.working, !messages.contains(where: \.hasContent),
               readCompletedReply {
                // Provider history may lag the completed projection. An empty new
                // conversation and a card-only reply do not need this retry.
                emptyHistoryReads += 1
                if emptyHistoryReads <= 3 {
                    confirmedChatSequence = previousConfirmation
                    try await Task.sleep(for: .seconds(1 << (emptyHistoryReads - 1)))
                    try check(context)
                    continue
                }
                isLoadingHistory = false
                connection = .unreachable
                return
            }
            isLoadingHistory = false
            emptyHistoryScope = messages.isEmpty && !hasOlderMessages ? context.scope : nil
            connection = Self.connection(conversation.connection)
            // Follow each reply the store asks for, one at a time; each subscription has its own reducer.
            var follow: [String] = []
            for case .subscribe(let id) in effects where conversation.active.contains(id) && !follow.contains(id) { follow.append(id) }
            effects = []
            if follow.isEmpty {
                let pending = pendingChatVersion
                pendingChatVersion = nil
                if let pending, !sync.hasApplied(SyncResource.mainChat, through: pending) { continue }
                return
            }
            if let sequence = confirmedChatSequence { replyRecoveryFloor = conversation.syncAfter(sequence) }
            var broken: String?
            for id in follow {
                try check(context)
                let ended = try await consume(api: api, submissionID: id, context: context)
                if ended.contains(.refresh(.streamBroken)) { broken = id }
            }
            if let broken {
                try await Task.sleep(for: .seconds(min(1.5 * pow(2, Double(conversation.brokenCount(broken))), 30)))
                try check(context)
            }
            // Re-read history after the queue drains so later queued submissions are never left stranded.
        }
    }

    private static func connection(_ value: StoreConnection?) -> ChatConnection? {
        switch value {
        case .reconnecting: .reconnecting
        case .offline: .unreachable
        case nil: nil
        }
    }

    /// Shows the store's messages, then input not yet accepted. A message without
    /// anything to show is left out; its reply line appears once it has content.
    /// The open space's conversation on this iPhone, as `LiveContext.scope` names it.
    var conversationScope: String? { (try? endpoint()).map { $0.absoluteString + "|" + activeContextTag } }
    /// The stored tail of the conversation, shown at once: at a switch in the same step, and before each history read.
    private func showStoredConversation(_ store: ConversationStore) {
        ChatOpenMonitor.mark(.history)
        var cached = store.latest()
        if let gap = store.historyGap {
            chatHistoryGaps = [.init(afterSequence: gap.after, beforeSequence: gap.before)]
            if cached.allSatisfy({ $0.sequence >= gap.before }) { cached = store.before(gap.before) + cached }
        } else {
            chatHistoryGaps = []
        }
        if isFamilyContext { emptyHistoryScope = cached.isEmpty && store.reachedStart ? conversationScope : nil }
        cachedRows = Set(cached.map(\.id))
        conversation.restored(cached.map(StoreMessage.init))
        showConversation("stored")
        if let first = cached.first { hasOlderMessages = !store.reachedStart || !store.before(first.sequence, limit: 1).isEmpty }
    }
    /// What Main Chat draws now (`MainChatState`).
    var visibleChatMessages: [ChatMessage] {
        let photo = activeOwnerID == nil ? photoLife.outgoingMessage.map { [$0] } ?? [] : []
        var rows = ChatTimelineRows.rows(messages, slots: replySlots)
        if !useLiveBackend, isThinking {
            var thinking = ChatMessage(id: "chat.thinking", role: "assistant", text: "", status: "streaming", createdAt: nil)
            thinking.replyOpen = true
            rows.append(thinking)
        }
        guard let scope = listeningScope else { return ChatTimelineRows.overlay(rows, local: photo) }
        let projected = ChatTimelineRows.overlay(rows, local: chatOutbox.messages(scope) + photo)
        let pending = pendingChatDeletions[scope] ?? []
        return ChatTraceLinks.project(projected.filter { !pending.contains($0.delivery?.serverMessageId ?? $0.id) }, scope: scope, defaults: defaults)
    }
    var mainChatState: MainChatState { chatState(hasMessages: !visibleChatMessages.isEmpty) }

    private func chatDeletionSpace(for message: ChatMessage) -> MessageSyncSpace? {
        guard useLiveBackend, !draining, !mainChatSync.unsupported, mainChatSync.scope == accountScope,
              let owner = messageOwner(activeOwnerID), let space = mainChatSync.inventory.first(where: { $0.ownerId == owner }),
              message.sequence != nil, UUID(uuidString: message.id) != nil else { return nil }
        if space.kind == "personal" || space.role == "owner" || space.role == "admin" || (space.role == "member" && message.role == "user" && message.author?.isSelf == true) {
            return space
        }
        return nil
    }

    func canDeleteChatMessage(_ message: ChatMessage) -> Bool { chatDeletionSpace(for: message) != nil }

    func deleteChatMessage(_ message: ChatMessage) {
        guard let space = chatDeletionSpace(for: message), let scope = listeningScope, let account = accountScope,
              let authorization = listeningAuthorizationID, let sequence = message.sequence, let client = listeningClient(),
              visibleChatMessages.contains(where: { $0.id == message.id }) else { return }
        chatEvent = "delete"
        pendingChatDeletions[scope, default: []].insert(message.id)
        background { model in
            do { try await client.deleteMessage(message.id) }
            catch {
                model.pendingChatDeletions[scope]?.remove(message.id)
                if model.listeningScope == scope, model.listeningAuthorizationID == authorization, !Task.isCancelled {
                    model.composerNotice = String(localized: "Couldn't delete. Check your connection and try again.")
                }
                return
            }
            guard model.accountScope == account, model.listeningAuthorizationID == authorization else {
                model.pendingChatDeletions[scope]?.remove(message.id); return
            }
            do {
                try model.mainChatSync.noteMessageDeletion(in: space, id: message.id, sequence: sequence)
                model.pendingChatDeletions[scope]?.remove(message.id)
            } catch is CancellationError { model.pendingChatDeletions[scope]?.remove(message.id) }
            catch { }
            model.syncAccountMessages(followUpIfRunning: true)
        }
    }

    func chatImageItems() -> [ChatImageItem] {
        var deleted = activeChatTombstones
        if let scope = listeningScope { deleted.formUnion(pendingChatDeletions[scope] ?? []) }
        if mainChatSync.scope == accountScope, let owner = messageOwner(activeOwnerID),
           let stored = try? mainChatSync.database?.deletedMessages(owner: owner) { deleted.formUnion(stored) }
        return ChatImageList.items(visibleChatMessages, gaps: chatHistoryGaps, hasOlder: hasOlderMessages, deleted: deleted)
    }

    var chatHistoryMark: ChatHistoryMark {
        ChatHistoryMark(count: messages.count, oldest: messages.lazy.compactMap(\.sequence).first, gaps: chatHistoryGaps, hasOlder: hasOlderMessages)
    }

    func chatState(hasMessages: Bool, networkAvailable: Bool? = nil) -> MainChatState {
        MainChatState.of(live: useLiveBackend, scopeKnown: listeningScope != nil, hasMessages: hasMessages,
                         hasOlder: hasOlderMessages, loadingHistory: isLoadingHistory || mainChatSync.syncing || (isLoadingOlder && chatHistoryGapBefore != nil),
                         readEmpty: emptyHistoryScope != nil && emptyHistoryScope == conversationScope,
                         offline: chatConnectionStatus(networkAvailable: networkAvailable) != nil)
    }

    var accountNotConnected: Bool {
        useLiveBackend && (sync.accountConnectionAvailable == false || (requiresAccountSession && accountAccess.isRecovering))
    }

    func chatConnectionStatus(networkAvailable: Bool?) -> ChatConnection? {
        if useLiveBackend && (networkAvailable == false || accountNotConnected) { return .unreachable }
        return connection
    }

    func retryConnection(_ reload: () -> Void) {
        if requiresAccountSession && accountAccess.isRecovering {
            Task { await syncRealAuthFromClerkSession(retry: true) }
        } else {
            reload()
        }
    }

    func retryChatHistory() {
        guard useLiveBackend, responseTask == nil, !defersChatDelivery, let url = try? endpoint() else { return }
        startLive(endpoint: url)
    }

    func loadHistoryGap(before boundary: Int? = nil) {
        if mainChatSync.unsupported { retryChatHistory() }
        else if let boundary = boundary ?? chatHistoryGapBefore, let owner = messageOwner(activeOwnerID), let database = mainChatSync.database {
            loadOlderSyncedMessages(owner: owner, database: database, gapBoundary: boundary)
        }
    }

    func openUnreadHistory(after: Int, gap: MessageSyncGap?) -> Bool {
        guard !mainChatSync.unsupported, mainChatSync.scope == accountScope, let database = mainChatSync.database,
              let owner = messageOwner(activeOwnerID), syncedConversationID != nil else { return false }
        unreadHistoryStart = after
        if let gap {
            guard !failedChatHistoryGaps.contains(gap.beforeSequence) else { return false }
            loadOlderSyncedMessages(owner: owner, database: database, gapBoundary: gap.beforeSequence, after: after)
            return false
        }
        guard let oldest = syncedHistoryFloor, oldest > after else { return true }
        return expandChatHistory(database, owner: owner, after: after, before: oldest)
    }

    @discardableResult
    private func expandChatHistory(_ database: MainChatDatabase, owner: String, after: Int, before: Int) -> Bool {
        do {
            omittedChatHistory = try database.omittedHistory(owner: owner, after: after, before: before)
            syncedHistoryFloor = min(syncedHistoryFloor ?? before, after + 1)
            return showSyncedChat(confirmActive: false)
        } catch {
            return false
        }
    }

    private func showConversation(_ event: String = "update") {
        chatEvent = event
        let stored = feed.read(conversation)
        let scope = (try? endpoint()).map { $0.absoluteString + "|" + activeContextTag } ?? ""
        var local = acceptedInputs[scope, default: []].map { localMessage($0, scope: scope) }
        if let scope = listeningScope { restoreOutbox(scope) }
        if let pending = pendingInputs[scope] { local.append(localMessage(pending, scope: scope)) }
        if let scope = listeningScope {
            ChatTraceLinks.learn(stored, scope: scope, defaults: defaults)
            rememberReconciledPreview(local + chatOutbox.messages(scope), canonical: stored)
            chatOutbox.reconcile(stored, scope: scope, defaults: defaults)
        }
        let complete = Set(stored.filter { canonical in canonical.role == "user" && local.contains { item in
            item.delivery?.phase == .accepted && item.delivery?.matches(.init(scope: item.delivery!.scope, id: canonical.id, role: canonical.role, clientId: canonical.clientMessageId)) == true
                && (item.text.isEmpty || !canonical.text.isEmpty) && item.files.allSatisfy { file in canonical.files.contains { $0.id == file.id } }
        } }.map(\.id))
        if !complete.isEmpty {
            acceptedInputs[scope] = acceptedInputs[scope, default: []].filter { !complete.contains($0.delivery?.serverMessageId ?? "") }
            if let pending = pendingInputs[scope], pending.delivery?.phase == .accepted, complete.contains(pending.delivery?.serverMessageId ?? "") { pendingInputs.removeValue(forKey: scope) }
            local.removeAll { $0.delivery?.phase == .accepted && complete.contains($0.delivery?.serverMessageId ?? "") }
        }
        if let scope = listeningScope { local += chatOutbox.messages(scope) }
        feed.send(local, conversation)
        showTimeline()
        isThinking = conversation.working
        activeSubmission = conversation.active.sorted().first
    }

    private func showTimeline() {
        let shown = feed.rows()
        messages = shown.messages
        if replySlots != shown.slots { replySlots = shown.slots }
    }

    /// Loads the page before the oldest visible message, from this iPhone when
    /// it has it and from the server otherwise.
    func loadOlderMessages(retry: Bool = false) {
        if !mainChatSync.unsupported, let owner = messageOwner(activeOwnerID), let database = mainChatSync.database {
            loadOlderSyncedMessages(owner: owner, database: database, retry: retry)
            return
        }
        guard retry || !olderHistoryFailed else { return }
        loadOlderLegacyMessages()
    }

    private func loadOlderSyncedMessages(owner: String, database: MainChatDatabase, gapBoundary: Int? = nil, retry: Bool = false, after: Int? = nil) {
        guard useLiveBackend, !draining, hasOlderMessages, !isLoadingOlder, !isLoadingHistory, let client = liveClient(), let scope = listeningScope,
              let history = try? database.history(owner: owner, from: syncedHistoryFloor, omitted: omittedChatHistory) else { return }
        let oldest = history.messages.first?.sequence ?? syncedHistoryFloor ?? Int.max
        let gap = if let gapBoundary { history.gaps.first { $0.beforeSequence == gapBoundary } }
            else { history.gaps.last { $0.beforeSequence == oldest } }
        if let gap {
            guard retry || gapBoundary != nil || !failedChatHistoryGaps.contains(gap.beforeSequence) else { return }
            if gap == omittedChatHistory {
                expandChatHistory(database, owner: owner, after: after ?? gap.afterSequence, before: gap.beforeSequence)
                return
            }
            let forward = after ?? unreadHistoryStart.flatMap { $0 < gap.beforeSequence - 1 ? max(gap.afterSequence, $0) : nil }
            failedChatHistoryGaps.remove(gap.beforeSequence)
            isLoadingOlder = true
            loadingChatGapBefore = gap.beforeSequence
            let operation = operationID
            olderChatTask = Task { [weak self] in
                guard let model = self else { return }
                defer {
                    if model.operationID == operation { model.olderChatTask = nil; model.isLoadingOlder = false; model.loadingChatGapBefore = nil }
                }
                do {
                    try await model.mainChatSync.fill(owner: owner, gap: gap, using: client, usage: model.debugMode, after: forward)
                    guard model.operationID == operation, model.listeningScope == scope else { return }
                    if let forward {
                        if oldest > forward { model.expandChatHistory(database, owner: owner, after: forward, before: oldest) }
                        else { model.showSyncedChat(confirmActive: false) }
                        return
                    }
                    if gap.beforeSequence <= oldest, let older = try database.history(owner: owner, before: gap.beforeSequence).messages.first {
                        model.syncedHistoryFloor = min(oldest, older.sequence)
                    }
                    model.showSyncedChat()
                } catch {
                    guard !(error is CancellationError), !Task.isCancelled, model.operationID == operation, model.listeningScope == scope else { return }
                    if let error = error as? InstantAPIError, error.code == "owner_unavailable" { model.contextUnavailable() }
                    else { model.failedChatHistoryGaps.insert(gap.beforeSequence) }
                }
            }
        } else if gapBoundary == nil, let earlier = try? database.history(owner: owner, before: oldest), let older = earlier.messages.first {
            syncedHistoryFloor = min(oldest, older.sequence)
            showSyncedChat()
            background { await $0.mainChatSync.refreshAuthors(owner: owner, messages: earlier.messages, using: client) }
        }
    }

    private func loadOlderLegacyMessages() {
        guard useLiveBackend, hasOlderMessages, !isLoadingOlder, !isLoadingHistory, chatHistoryGapBefore == nil,
              let endpoint = try? endpoint(),
              let oldest = messages.compactMap(\.sequence).min() else { return }
        let scope = endpoint.absoluteString + "|" + activeContextTag
        let store = ConversationStore(scope: scope)
        let api = liveClient()
        let read = UUID().uuidString
        conversation.readStarted(read)
        isLoadingOlder = true
        olderHistoryFailed = false
        background { [self] _ in
            defer { isLoadingOlder = false }
            var older = store.before(oldest)
            let fromStore = !older.isEmpty
            if let api, older.count < ConversationStore.pageSize, !store.reachedStart {
                do {
                    let page = try await api.conversation(beforeSequence: older.first?.sequence ?? oldest, usage: debugMode)
                    store.store(page)
                    if !page.hasMore { store.reachedStart = true }
                    older = page.messages + older
                } catch {
                    if !Task.isCancelled, scope == endpoint.absoluteString + "|" + activeContextTag { olderHistoryFailed = true }
                    if older.isEmpty { conversation.olderRead(read, messages: []); return }
                }
            }
            guard scope == endpoint.absoluteString + "|" + activeContextTag, useLiveBackend else { return }
            conversation.olderRead(read, messages: older.map(StoreMessage.init))
            showConversation("older")
            let first = messages.compactMap(\.sequence).min() ?? oldest
            hasOlderMessages = !store.reachedStart || !store.before(first, limit: 1).isEmpty
            if let api, fromStore { refreshAuthors(below: oldest, store: store, api: api, scope: scope) }
        }
    }

    /// An older page shown from this iPhone is read once from the server, so the authors on it are current
    /// (contracts/conversation-cache.md, Older messages). The store changes only `author`; a failed read
    /// keeps the page as stored and is not retried.
    private func refreshAuthors(below sequence: Int, store: ConversationStore, api: InstantClient, scope: String) {
        let read = UUID().uuidString
        conversation.readStarted(read)
        background { [self] _ in
            let page = try? await api.conversation(beforeSequence: sequence, usage: debugMode)
            guard let endpoint = try? endpoint(), scope == endpoint.absoluteString + "|" + activeContextTag, useLiveBackend else { return }
            // Another conversation now: the next history read resets the store (contracts/conversation-cache.md, step 4).
            guard let page, page.conversationId == store.conversationId else { conversation.olderRead(read, messages: []); return }
            store.store(page)
            conversation.olderRead(read, messages: page.messages.map(StoreMessage.init))
            showConversation("older")
        }
    }

    /// Follows one reply. A stream that breaks is reported to the store, which asks for a
    /// fresh read; only cancelling this operation ends the recovery.
    private func consume(api: InstantClient, submissionID: String, context: LiveContext) async throws -> [StoreEffect] {
        followingChatReply = true
        defer { if isCurrent(context) { followingChatReply = false } }
        conversation.streamOpened(submissionID)
        let effects: [StoreEffect]
        do {
            for try await state in api.stream(submissionId: submissionID) {
                try check(context)
                if let id = state.messageId, activeChatTombstones.contains(id) {
                    _ = conversation.streamEnded(submissionID, outcome: .aborted)
                    return []
                }
                deviceToolStatus = state.status == "waiting_device" ? String(localized: "Waiting for your iPhone to read the requested data…") : nil
                liveSteps = state.done ? [] : state.steps
                conversation.streamUpdated(submissionID, now: Date().formatted(.iso8601), snapshot: StreamSnapshot(state))
                connection = Self.connection(conversation.connection)
                showConversation("stream")
                if !startedReplies.contains(submissionID), let last = messages.last, last.role != "user", !last.text.isEmpty {
                    startedReplies.insert(submissionID); replyStarted = UUID()
                }
                // A failed or stopped reply shows its line once history is re-read after the stream.
                if state.done {
                    if !mainChatSync.unsupported, let id = state.messageId,
                       state.status == "completed" || state.status == "failed" || state.status == "cancelled" {
                        finishedRuns[submissionID] = id
                    }
                    let own = ownSubmissions.remove(submissionID) != nil
                    if state.status != "cancelled" {
                        let failed = state.status == "failed" || !state.errors.isEmpty
                        replyEnded = ReplyEnd(failed: failed, autoRead: AutoRead.readable(own: own, messageID: state.messageId,
                            status: state.status, failed: failed, aborted: state.aborted, text: state.text))
                        if reviewingVisibleMainChat {
                            if failed { appReview.showedError() }
                            else if state.status == "completed", !state.aborted { appReview.completed(.chat) }
                        }
                    }
                }
            }
            try check(context)
            effects = conversation.streamEnded(submissionID, outcome: .finished)
        } catch {
            guard isCurrent(context) else { throw error }
            let cancelled = error is CancellationError || (error as? URLError)?.code == .cancelled || !isCurrent(context)
            effects = conversation.streamEnded(submissionID, outcome: cancelled ? .aborted : .broken)
            if cancelled { throw error }
            ListeningDiagnostics.shared.error("chat.stream_broken", error, ["submissionId": submissionID])
            connection = Self.connection(conversation.connection)
        }
        liveSteps = []
        deviceToolStatus = nil
        showConversation("streamEnd")
        return effects
    }

    func retry() {
        guard useLiveBackend, !defersChatDelivery else { return }
        ListeningDiagnostics.shared.record("chat.retry", ["reason":"recover_existing_attempt"])
        do { startLive(endpoint: try endpoint()) }
        catch { composerNotice = String(localized: "Use a loopback or private local-network server origin, such as http://192.168.1.10:3001, without a path or credentials.") }
    }

    @ObservationIgnored private var openedChatBinding: String?

    func openChatIfNeeded() async {
        guard !Task.isCancelled, let scope = listeningScope else { return }
        let binding = "\(scope)|\(listeningAuthorizationID ?? "")|\(defersChatDelivery)"
        guard openedChatBinding != binding else { return }
        openedChatBinding = binding
        await restoreConversation()
    }

    func restoreConversation() async {
        guard !draining, !Task.isCancelled else { return }
        isForeground = true
        configureConnectors()
        connectors.resume()
        deviceData.refreshAuthorizationStatus()
        guard useLiveBackend, let scope = listeningScope else { return }
        sync.configure(scope: scope)
        configureMessageSync()
        if responseScope != nil && responseScope != scope { invalidateOperation() }
        if defersChatDelivery {
            if conversation.messages.isEmpty, !showSyncedChat() { showStoredConversation(ConversationStore(scope: scope, createIfMissing: false)) }
            return
        }
        registerSync()
        restoreOutbox(scope)
        sendFromOutbox(scope: scope)
        // Cold-launch and foreground callbacks can overlap. Join the current
        // operation without mistaking an idle history read for model activity.
        if let responseTask {
            await responseTask.value
            return
        }
        do {
            let task = startLive(endpoint: try endpoint())
            await task.value
        } catch { composerNotice = String(localized: "Use a loopback or private local-network server origin, such as http://192.168.1.10:3001, without a path or credentials.") }
    }

    /// Reuse the phone's opted-in capabilities without requesting new native permissions.
    func registerWatchQuestionDevice(owner: String, client: InstantClient) async throws -> String {
        guard accountScope == owner else { throw CancellationError() }
        let device = try await client.registerDevice(installationId: installationID, tools: availableDeviceTools)
        guard accountScope == owner else { throw CancellationError() }
        return device.deviceId
    }

    /// A Watch receipt refreshes history without taking over a pending phone send.
    func watchQuestionWasSent(owner: String) {
        guard accountScope == owner, isForeground, !defersChatDelivery else { return }
        mainChatSync.interrupt()
        do { startLive(endpoint: try endpoint()) }
        catch { /* Foreground restoration will retry the history read. */ }
    }

    func suspendStream() {
        isForeground = false
        mainChatSync.stopBodyRetries()
        confirmedChatSequence = nil
        connectors.pause()
        stopDeviceConnection()
        guard useLiveBackend else { return }
        invalidateOperation()
        // The server owns the run; closing this subscription never cancels it.
    }

    func changeChatMode() {
        invalidateOperation()
        stopDeviceConnection()
        composerNotice = nil; connection = nil
        messages = []; resetConversation()
        if useLiveBackend { background { await $0.restoreConversation() } }
        else { loadDemoMessages() }
        persistProfile()
    }

    private func configureConnectors() {
        connectors.configure(endpoint: listeningAuthorizationID != nil ? (try? endpoint()) : nil, identityTag: activeContextTag, tokenProvider: activeTokenProvider, ownerID: activeOwnerID)
        connectors.applied = { [weak self] in self?.sync.applied(SyncResource.connectors, version: $0) }
        deviceRecoveries.configure(scope: listeningScope, client: listeningClient())
        if let scope = listeningScope, let device = sync.deviceID { deviceRecoveries.registered(deviceID: device, scope: scope) }
        if recoveryReconciliationScope != listeningScope {
            recoveryReconciliationScope = listeningScope
            reconciledRecoverySubmissions = []
        }
    }

    func refreshDeviceRecoveries() async {
        configureConnectors()
        guard isForeground, let owner = listeningScope else { return }
        let endedUnconfirmed = await deviceRecoveries.refresh()
        guard owner == listeningScope, isForeground else { return }
        // A lost response may already be waiting for another tap before this poll,
        // or have ended and left the list. Reconcile each accepted attempt once.
        let unseen = Set(deviceRecoveries.recoveries.compactMap(\.submissionId)).subtracting(reconciledRecoverySubmissions)
        if responseTask == nil, !unseen.isEmpty || endedUnconfirmed, let url = try? endpoint() {
            reconciledRecoverySubmissions.formUnion(unseen)
            startLive(endpoint: url)
        }
    }

    func deviceRecoveryCapabilityAvailable(_ recovery: DeviceRecovery) -> Bool {
        availableDeviceTools.contains(recovery.toolName)
    }

    func continueDeviceRecovery(_ recovery: DeviceRecovery) async {
        guard isForeground, preparingDeviceRecoveryID == nil,
              let owner = listeningScope, let api = listeningClient() else { return }
        preparingDeviceRecoveryID = recovery.id
        defer { if preparingDeviceRecoveryID == recovery.id { preparingDeviceRecoveryID = nil } }
        do {
            deviceData.refreshAuthorizationStatus()
            let deviceID = try await registerThisDevice(api, scope: deviceScope(endpoint()))
            guard listeningScope == owner, isForeground, !Task.isCancelled else { return }
            deviceRecoveries.registered(deviceID: deviceID, scope: owner)
            guard let continuation = await deviceRecoveries.continueRecovery(recovery, deviceID: deviceID, foreground: isForeground,
                capabilityAvailable: deviceRecoveryCapabilityAvailable(recovery)) else { return }
            guard listeningScope == owner, isForeground, let url = try? endpoint() else { return }
            // A run this iPhone did not send: Thinking shows until its stream finishes.
            startLive(endpoint: url, following: [continuation.submissionId])
        } catch {
            guard listeningScope == owner, !Task.isCancelled else { return }
            deviceRecoveries.report(error, for: recovery.id)
        }
    }

    func refreshConnectors(ifStale: Bool = false) async {
        configureConnectors()
        if isForeground { await connectors.reload(ifStale: ifStale)?.value }
    }

    @ObservationIgnored var heldDevice: HeldDeviceRegistration?
    private func deviceScope(_ endpoint: URL) -> String { endpoint.absoluteString + "|" + activeIdentityTag }

    private func registerThisDevice(_ api: InstantClient, scope: String) async throws -> String {
        let tools = availableDeviceTools
        let device = try await api.registerDevice(installationId: installationID, tools: tools)
        if let endpoint = try? endpoint(), deviceScope(endpoint) == scope {
            heldDevice = HeldDeviceRegistration(scope: scope, deviceID: device.deviceId, tools: tools)
        }
        return device.deviceId
    }

    private var installationID: String {
        if let value = defaults.string(forKey: "instant.installationID") { return value }
        let value = UUID().uuidString
        defaults.set(value, forKey: "instant.installationID")
        return value
    }

    var availableDeviceTools: [String] {
        var tools: [String] = ClientAction.capabilities
        if calendarEnabled && deviceData.canReadCalendar { tools.append("impo_list_calendar_events") }
        if remindersEnabled && deviceData.canUseReminders { tools += ["impo_list_reminders", "impo_create_reminder"] }
        if contactsEnabled && deviceData.canReadContacts { tools.append("impo_search_contacts") }
        // Location access is granted for the Today city or in Settings; precise "near me" answers reuse it.
        if CurrentLocationReader.authorized { tools.append("impo_get_current_location") }
        if photoToolsReady { tools += PhotoDeviceTools.names }
        return tools
    }

    /// The photo index of this iPhone (MyPhotosIndex); a test gives its own.
    @ObservationIgnored var photos: MyPhotosIndex = .shared
    /// The person's photo life: what the index shows, the evidence this iPhone sends and the profile (contracts/photo-life.md).
    /// Always the signed-in person's own, whatever context the app shows.
    @ObservationIgnored private(set) lazy var photoLife = PhotoLifeModel(index: photos, services: PhotoLifeServices(
        transport: { [unowned self] in accountClient().map(LivePhotoLifeTransport.init) },
        deviceID: { [unowned self] in sync.deviceID },
        aiConsent: { [unowned self] in aiConsent },
        // After a launch without a connection the account's profile was never read: read it again when a question
        // or the profile needs it. Opening Photo Recap registers this iPhone for the person's own agent.
        prepare: { [unowned self] in
            myPhotosShown()
            if aiConsent == nil { await refreshProfile() }
        }))
    /// Photo search is on, and the photo module belongs to the signed-in account: not still to the one before, or to
    /// none while `use` has not run yet (contracts/photo-intelligence.md).
    private var photoToolsReady: Bool {
        guard let scope = accountScope else { return false }
        return photos.isEnabled && photos.account?.scope == scope
    }
    /// Whether the connection's last registration listed the photo tools; nil before the first one.
    @ObservationIgnored private var advertisedPhotoTools: Bool?
    @ObservationIgnored private var photoToolsWatched = false

    /// The photo index loads after the connection starts, and search turns on and off: when that changes what the
    /// connection registered, it starts again and registers anew, like a Calendar or Health toggle.
    private func watchPhotoTools() {
        let ready = withObservationTracking { photoToolsReady } onChange: { [weak self] in
            Task { @MainActor [weak self] in self?.watchPhotoTools() }
        }
        guard let advertised = advertisedPhotoTools, advertised != ready, deviceTask != nil else { return }
        stopDeviceConnection()
        startDeviceConnection()
    }

    func connectDeviceData(_ kind: String) async {
        if kind == "calendar" {
            await deviceData.requestCalendarAccess()
            calendarEnabled = deviceData.canReadCalendar
        } else if kind == "reminders" {
            await deviceData.requestRemindersAccess()
            remindersEnabled = deviceData.canUseReminders
        } else if kind == "contacts" {
            await deviceData.requestContactsAccess()
            contactsEnabled = deviceData.canReadContacts
        }
        saveDevicePreferences()
        stopDeviceConnection()
        startDeviceConnection()
    }

    func disconnectDeviceData(_ kind: String) {
        if kind == "calendar" { calendarEnabled = false }
        if kind == "reminders" { remindersEnabled = false }
        if kind == "contacts" { contactsEnabled = false }
        saveDevicePreferences()
        stopDeviceConnection()
        startDeviceConnection()
    }

    private func saveDevicePreferences() {
        defaults.set(calendarEnabled, forKey: "instant.device.calendarEnabled")
        defaults.set(remindersEnabled, forKey: "instant.device.remindersEnabled")
        defaults.set(contactsEnabled, forKey: "instant.device.contactsEnabled")
    }

    /// Starts work that uses the session without anyone awaiting it, and keeps it until it ends.
    func background(_ work: @escaping @MainActor (AppModel) async -> Void) {
        guard !draining else { return }
        let id = UUID()
        backgroundWork[id] = Task { [weak self] in
            defer { self?.backgroundWork[id] = nil }
            if let self, !self.draining, !Task.isCancelled { await work(self) }
        }
    }

    private func retireSessionTask(_ task: Task<Void, Never>?) {
        guard let task else { return }
        task.cancel()
        let id = UUID()
        backgroundWork[id] = Task { [weak self] in
            await task.value
            self?.backgroundWork[id] = nil
        }
    }

    /// Stops the conversation and the device connection, then cancels and awaits everything this
    /// model started that uses its session, so whoever owns the session can close it.
    func drain() async {
        draining = true
        defer { draining = false }
        suspendStream()
        invalidateOperation()
        await mainChatSync.drain()
        await chatOutbox.stop()
        for work in backgroundWork.values { work.cancel() }
        while let work = backgroundWork.first {
            work.value.cancel()
            await work.value.value
            backgroundWork[work.key] = nil
        }
        await region.drain()
    }

    private func stopDeviceConnection() {
        deviceOperationID = UUID()
        deviceWake?.finish(); deviceWake = nil
        retireSessionTask(deviceTask)
        deviceTask = nil
        deviceToolStatus = nil
    }

    func startDeviceConnection() {
        // The connection reads pending tool calls once and then on each notice: the notice handler must exist.
        guard !draining, !Task.isCancelled else { return }
        if useLiveBackend { registerSync() }
        guard useLiveBackend, listeningAuthorizationID != nil, isForeground, deviceTask == nil, let url = try? endpoint() else { return }
        let token = deviceOperationID
        let identity = activeIdentityTag
        let api = InstantClient(baseURL: url, tokenProvider: activeTokenProvider, session: session)
        deviceConnectionStatus = String(localized: "Connecting your iPhone…")
        // Pending tool calls are read once per connection and then on each `deviceInvocations` notice.
        let (wakes, wake) = AsyncStream.makeStream(of: Void.self, bufferingPolicy: .bufferingNewest(1))
        deviceWake = wake
        if !photoToolsWatched { photoToolsWatched = true; watchPhotoTools() }
        deviceTask = Task { [self] in
            defer {
                if deviceOperationID == token { deviceTask = nil; deviceWake = nil }
            }
            do {
                advertisedPhotoTools = photoToolsReady
                let registration = url.absoluteString + "|" + identity
                let deviceID: String
                if let held = HeldDeviceRegistration.usableID(heldDevice, scope: registration, tools: availableDeviceTools) {
                    deviceID = held
                } else {
                    deviceID = try await registerThisDevice(api, scope: registration)
                }
                try Task.checkCancellation()
                guard deviceOperationID == token else { return }
                sync.deviceID = deviceID
                if let scope = listeningScope { deviceRecoveries.registered(deviceID: deviceID, scope: scope) }
                let scope = registration + "|" + deviceID
                let hash = SHA256.hash(data: Data(scope.utf8)).map { String(format: "%02x", $0) }.joined()
                let directory = try FileManager.default.url(for: .applicationSupportDirectory, in: .userDomainMask, appropriateFor: nil, create: true)
                let runner = try DeviceToolRunner(transport: api, deviceID: deviceID,
                    receiptFile: directory.appendingPathComponent("DeviceReceipts/\(hash).json"),
                    nonRepeatableTools: ["impo_create_reminder"], volatileTools: Set(PhotoDeviceTools.names))
                deviceConnectionStatus = String(localized: "iPhone connected · data is read only when you ask.")
                var backoff = SyncBackoff()
                var nextRead = ContinuousClock.now
                for await _ in wakes {
                    try await Task.sleep(until: nextRead)
                    try Task.checkCancellation()
                    guard deviceOperationID == token else { return }
                    RewindEnergyMonitor.shared.count("devicePolls")
                    do {
                        try await runner.poll(isEnabled: { [self] invocation in
                            await deviceToolAllowed(invocation, operation: token)
                        }) { [self] invocation in
                            try await executeDeviceInvocation(invocation, operation: token)
                        }
                        backoff.reset()
                    } catch is CancellationError { return }
                    catch { nextRead = .now + .seconds(backoff.next()) }
                }
            } catch {
                if !Task.isCancelled, deviceOperationID == token {
                    deviceConnectionStatus = String(localized: "iPhone connection paused. Reconnecting…")
                }
            }
        }
        if sync.accountConnected { wake.yield() }
    }

    /// Before a call runs and again before its result is sent. A photo tool also needs the person's own chat and
    /// their AI consent at that moment.
    func deviceToolAllowed(_ invocation: PendingInvocation, operation: UUID) -> Bool {
        guard deviceOperationID == operation, isForeground, useLiveBackend, availableDeviceTools.contains(invocation.toolName) else { return false }
        guard PhotoDeviceTools.tool(invocation.toolName) != nil else { return true }
        return aiConsent == true && PhotoDeviceTools.isPersonal(owner: invocation.ownerId, accountID: accountId)
    }

    private func executeDeviceInvocation(_ invocation: PendingInvocation, operation: UUID) async throws -> DeviceToolExecutionResult {
        guard deviceOperationID == operation, isForeground, useLiveBackend, !Task.isCancelled else {
            throw CancellationError()
        }
        if let tool = PhotoDeviceTools.tool(invocation.toolName) { return try await executePhotoInvocation(invocation, tool: tool, operation: operation) }
        guard availableDeviceTools.contains(invocation.toolName) else {
            return DeviceToolExecutionResult(success: false, error: "permission_required")
        }
        deviceToolStatus = switch invocation.toolName {
        case "impo_list_calendar_events": String(localized: "Reading your calendar…")
        case "impo_list_reminders": String(localized: "Reading your reminders…")
        case "impo_create_reminder": String(localized: "Adding a reminder…")
        case "impo_search_contacts": String(localized: "Looking up your contacts…")
        case "impo_get_current_location": String(localized: "Finding where you are…")
        default: nil
        }
        let result = await deviceData.execute(toolName: invocation.toolName, input: invocation.input)
        if deviceOperationID == operation { deviceToolStatus = nil }
        if !result.success && (Task.isCancelled || result.error == "cancelled") { throw CancellationError() }
        return result
    }

    /// A photo tool (contracts/photo-intelligence.md): the index of this account, for the person's own chat, with
    /// AI consent, before and after it reads. The account may already be another one in the app while the photo
    /// module still belongs to the one before (its `use` runs a moment later): then nothing is read, and a call
    /// whose account changed while it read is dropped, never sent with the next account's credentials.
    func executePhotoInvocation(_ invocation: PendingInvocation, tool: AgentToolName, operation: UUID) async throws -> DeviceToolExecutionResult {
        guard PhotoDeviceTools.isPersonal(owner: invocation.ownerId, accountID: accountId) else {
            return DeviceToolExecutionResult(success: false, error: "personal_tool_only")
        }
        guard let scope = accountScope, photos.account?.scope == scope else { throw CancellationError() }
        guard photos.isEnabled else { return DeviceToolExecutionResult(success: false, error: "photos_off") }
        guard aiConsent == true else { return DeviceToolExecutionResult(success: false, error: "ai_consent_required") }
        let arguments = (try? JSONSerialization.jsonObject(with: JSONEncoder().encode(invocation.input))) as? [String: Any] ?? [:]
        let owner = invocation.ownerId
        deviceToolStatus = AgentTools.progressText(tool: tool, arguments: arguments) + "…"
        let outcome = await photos.runTool(tool.rawValue, arguments: arguments, timeZone: .current, toolCallID: invocation.toolCallId) { [self] in
            deviceOperationID == operation && aiConsent == true && accountScope == scope && photos.account?.scope == scope
                && PhotoDeviceTools.isPersonal(owner: owner, accountID: accountId)
        }
        if deviceOperationID == operation { deviceToolStatus = nil }
        guard deviceOperationID == operation, accountScope == scope, photos.account?.scope == scope, !Task.isCancelled else { throw CancellationError() }
        switch outcome {
        case .result(let data):
            guard let output = try? JSONDecoder().decode(JSONValue.self, from: data) else { return DeviceToolExecutionResult(success: false, error: "photos_unavailable") }
            return DeviceToolExecutionResult(success: true, output: output)
        case .refused(let code): return DeviceToolExecutionResult(success: false, error: code)
        case .cancelled: throw CancellationError()
        }
    }

    private func loadDemoMessages() {
        if let data = defaults.data(forKey: "instant.demoChat"), let saved = try? JSONDecoder().decode([ChatMessage].self, from: data) { messages = saved }
    }

    private func saveDemoMessages() { defaults.set(try? JSONEncoder().encode(messages), forKey: "instant.demoChat") }

    private func demoReply(to text: String) -> String {
        let lower = text.lowercased()
        if text.range(of: "[\\p{Han}]", options: .regularExpression) != nil {
            if text.contains("通讯录") || text.contains("短信") { return String(localized: "In Demo mode, Impo doesn't read your contacts or send texts. You can try chat, calendar and tasks.") }
            return "我可以帮你梳理想法、安排一天，或者一起做个计划。这里先用示例回复体验流程。你想先从哪件事开始？"
        }
        if lower.contains("schedule") || lower.contains("calendar") { return String(localized: "Let's make a little room in your day. In the demo calendar, you have a design catch-up at 10:30 and a free afternoon. What would you like to make time for?") }
        if lower.contains("work") || lower.contains("project") { return String(localized: "Let's start with what matters most. What's one thing you'd like to move forward today? We can break it into a few small steps.") }
        if lower.contains("health") { return String(localized: "A gentler routine is a good place to start. Would you like to plan time for a walk, a workout, or a little more rest?") }
        if lower.contains("travel") { return String(localized: "Somewhere new, or somewhere familiar? Tell me where you're thinking of going and we'll sketch out a plan.") }
        if lower.contains("something else") { return String(localized: "Sure, what's on your mind?") }
        if lower.contains("hello") || lower == "hi" { return String(localized: "Hey! How's your day going?") }
        return String(localized: "I'm here. We can turn that into a plan, start a conversation, or just talk it through. What would feel most helpful?")
    }
}

/// Failures worth reconnecting automatically: network drops, a stream cut off before its
/// finish, and gateway/unavailable responses. Anything else is reported to the user.
enum VoiceTranscriptionError: LocalizedError {
    case needsServer
    var errorDescription: String? { String(localized: "Voice input needs the Impo server. Type your message instead.") }
}

func isTransientNetworkError(_ error: any Error) -> Bool {
    if let url = error as? URLError { return url.code != .cancelled }
    if let stream = error as? StreamProtocolError { return stream == .incompleteStream }
    if let api = error as? InstantAPIError { return [502, 503, 504].contains(api.statusCode) }
    return false
}
