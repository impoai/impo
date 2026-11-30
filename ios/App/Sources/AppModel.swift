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
    /// Where a gadget conversation message came from; never cached with the Demo chat.
    var gadget: GadgetOrigin? = nil
    /// A finished Call in Main Chat; never cached with the Demo chat.
    var call: CallRecord? = nil
    /// Who typed it in a shared gadget's conversation; never cached with the Demo chat.
    var author: MessageAuthor? = nil
    /// A local voice message: it waits for its transcript even when it carries files.
    var spoken = false
    var clientMessageId: String?
    var delivery: OutgoingDelivery?

    private enum CodingKeys: String, CodingKey { case id, role, text, createdAt }

    init(id: String = UUID().uuidString, role: String, text: String, files: [DeliveredFile] = [], actions: [ClientAction] = [], products: [ProductSelection] = [], browserViews: [BrowserCard] = [], sequence: Int? = nil, status: String? = nil, createdAt: Date? = Date(), usage: MessageUsage? = nil, gadget: GadgetOrigin? = nil, call: CallRecord? = nil, author: MessageAuthor? = nil) {
        self.id = id; self.role = role; self.text = text; self.files = files; self.actions = actions; self.products = products; self.browserViews = browserViews; self.sequence = sequence; self.status = status
        self.createdAt = createdAt; self.usage = usage; self.gadget = gadget; self.call = call; self.author = author
    }

    init(_ message: ConversationMessage) {
        self.init(id: message.id, role: message.role, text: message.text, files: message.files, actions: message.actions, products: message.products, browserViews: message.browserViews, sequence: message.sequence, status: message.status, createdAt: ChatDayContext.parse(message.createdAt), usage: message.usage, gadget: message.gadget, call: message.call, author: message.author)
        replyError = message.replyError
        clientMessageId = message.clientMessageId
    }

    init(_ message: StoreMessage) {
        self.init(id: message.id, role: message.role, text: message.text, files: message.files, actions: message.actions, products: message.products, browserViews: message.browserViews, sequence: message.sequence, status: message.status, createdAt: ChatDayContext.parse(message.createdAt), usage: message.usage, gadget: message.gadget, call: message.call, author: message.author)
        replyError = message.replyError
        clientMessageId = message.clientMessageId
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

    func unreadRole(othersCount: Bool) -> String { othersCount && othersAuthor != nil ? "assistant" : role }

    /// Finished replies with text show the action row (contracts/message-actions.md).
    var showsReplyActions: Bool { role == "assistant" && status == "completed" && !text.isEmpty }

    var actionText: String {
        text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? files.map(\.name).joined(separator: "\n") : text
    }

    var hasContent: Bool { !text.isEmpty || !files.isEmpty || !actions.isEmpty || !products.isEmpty || !browserViews.isEmpty }
    /// A reply that ended without finishing shows this line under it, with no action.
    var replyNotice: String? {
        guard role == "assistant" else { return nil }
        if status == "failed", replyError == "content_policy_violation" {
            return "The model blocked this reply after a content safety check."
        }
        return status == "failed" ? "Reply failed" : status == "cancelled" ? "Reply stopped" : nil
    }
    /// Kept in the list even without content, so its ending stays visible. A gadget event or
    /// Live session or Call is listed for its row; a finished empty reply is not (the gadget stayed quiet).
    var isListed: Bool { hasContent || replyNotice != nil || (role == "user" && (gadget != nil || call != nil)) }
    /// A sent voice message whose transcript has not arrived yet: shown as "…". A Call or a
    /// gadget's Live session is also a user message without text, but it is finished.
    var awaitsTranscript: Bool { delivery?.phase != .failed && role == "user" && text.isEmpty && call == nil && gadget == nil && (spoken || !hasContent) }
}

enum ChatDeliveryProjection {
    static func project(_ canonical: [ChatMessage], local: [ChatMessage]) -> [ChatMessage] {
        var shown = canonical
        for item in local {
            guard let delivery = item.delivery else { if !shown.contains(where: { $0.id == item.id }) { shown.append(item) }; continue }
            if let index = shown.firstIndex(where: { message in
                message.othersAuthor == nil && (OutgoingDelivery.project(activeScope: delivery.scope, outgoing: delivery,
                    canonical: [.init(scope: delivery.scope, id: message.id, role: message.role, clientId: message.clientMessageId)]).matchedServerId == message.id
                    || (message.delivery?.scope == delivery.scope && (message.delivery?.clientId == delivery.clientId
                        || (delivery.serverMessageId != nil && message.delivery?.serverMessageId == delivery.serverMessageId))))
            }) {
                var strongest = delivery
                if let previous = shown[index].delivery, previous.phase == .accepted || (delivery.phase != .accepted && previous.attempt > delivery.attempt) { strongest = previous }
                if shown[index].sequence != nil {
                    strongest = strongest.reduced(.init(.messageObserved, scope: strongest.scope, clientId: strongest.clientId,
                        messageId: shown[index].id, role: shown[index].role, messageClientId: shown[index].clientMessageId)) ?? strongest
                }
                shown[index].delivery = strongest
                let existing = Set(shown[index].files.map(\.id))
                shown[index].files += item.files.filter { !existing.contains($0.id) }
                if shown[index].text.isEmpty { shown[index].text = item.text }
            } else { shown.append(item) }
        }
        return shown
    }
}

/// Connection trouble, shown as one thin line above the composer.
enum ChatConnection: Equatable { case reconnecting, unreachable }

@MainActor @Observable
final class AppModel {
    let deviceData: DeviceDataService
    let deviceRecoveries: DeviceRecoveriesModel
    let readState = ReadStateModel()
    let viewing = SessionViewing()
    var viewedSession: String? { viewing.sessionId(mainChat: readState.state?.mainChat.conversationId) }
    /// The one `GET /events` stream and the screens it refreshes (contracts/sync.md).
    @ObservationIgnored let sync = SyncModel()
    private(set) var preparingDeviceRecoveryID: String?
    let connectors = ConnectorsModel()
    /// The Family, its members, invites and the contexts to switch to (contracts/family.md).
    let family = FamilyModel()

    // MARK: Someone who joined only for the Family

    /// The account set up Impo for itself or used it (the server's `onboarded`); joining a Family never sets it.
    private(set) var personalSetUp = UserDefaults.standard.bool(forKey: "instant.personalSetUp")
    /// Joined a Family and never set up Impo for themselves: the whole app is the Family's and there is nothing to
    /// switch to (contracts/family-everyday.md, One app, one owner at a time).
    /// Before this launch's profile answers it follows the kept state (`familyShown`), so a reopened Family opens at once.
    var familyOnly: Bool { useLiveBackend && familyShown && !personalSetUp }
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

    /// A join needs a signed-in person: the welcome screen moves on to the app's sign-in (phone first, Apple, Google
    /// or email), which says which Family is waiting.
    func showSignInForJoin() { if onboardingStep == 0 { onboardingStep = 1 } }
    /// Who invited the holder of this code, read before anyone signs in: no account and no token are sent.
    func checkInviteCode(_ code: String) async throws -> CodeInvite {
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
    var joinSignedIn: Bool { ClerkConfig.isConfigured ? (usesRealAuth && accountScope != nil) : accountScope != nil }



    /// `keepJoin`: an account change in the middle of a join (signing in as the invited person) keeps the
    /// join and its code; only a sign-out ends it.
    private func resetFamilyState(keepJoin: Bool = false) {
        showPersonalSetup = false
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
    /// The open space's agent name and picture are its own: kept on this device, read this launch, or just chosen.
    /// Until then the switch draws an empty slot, never another space's agent or the default one.
    private(set) var agentLookKnown = false
    /// Family as this device knows it now: this launch's gate once the profile answered; before that, what this account
    /// had at its last launch (a Family open, or the switch). Family entry points follow it, so a reopened Family never
    /// shows "Join a Family" or "You're not in a Family" for a moment, and an account that never had Family sees none.
    var familyShown: Bool { familyGateRead ? familyEnabled : (isFamilyContext || accountSpaces?.switchShown == true) }
    /// The agent's name and picture may be drawn: they are the open space's own (the offline Demo has only its own).
    var agentShown: Bool { !useLiveBackend || agentLookKnown }

    /// Lists that belong to one owner (Today, conversations and Triggers, Gadgets, Memories) follow a switch in the same
    /// change as the switch: they hold the new owner's data or nothing, so no frame draws the previous owner's lists.
    @ObservationIgnored private var ownerFollower: (@MainActor (AppModel) -> Void)?
    /// Once at launch, with the app's owner-bound models.
    func followOwner(tasks: ConversationsModel, gadgets: GadgetsModel, today: TodayModel, memories: MemoriesModel) {
        ownerFollower = { model in
            let scope = model.listeningScope, client = model.listeningClient()
            tasks.configure(scope: scope); gadgets.configure(scope: scope)
            today.configure(scope: scope, client: client); memories.configure(scope: scope, client: client)
        }
    }

    /// Main Chat's centre is the switch (`SpaceLookRules.switchShown`).
    var ownerSwitchShown: Bool {
        SpaceLookRules.switchShown(gate: familyGateRead ? familyEnabled : nil, keptShown: accountSpaces?.switchShown ?? false,
                                   familyOpen: isFamilyContext, loaded: family.contextsLoaded, rows: familySwitchRows)
    }
    var groupSettingsShown: Bool {
        OwnerSwitchText.groupSettingsShown(activeOwner: activeOwnerID, contexts: family.contextsLoaded ? family.contexts : nil,
                                           keptRole: accountSpaces?.looks[SpaceLookRules.key(activeOwnerID)]?.role, read: family.family)
    }
    /// Someone in a Family, or with an invite or a way to create one: the switch has something to list.
    private var familySwitchRows: Bool {
        family.family != nil || !family.familyContexts.isEmpty
            || OwnerSwitchText.familyRow(inFamily: false, invite: family.invites.first, canCreate: family.canCreate) != nil
    }
    /// Read state follows the open space; its list of spaces and the app badge follow the signed-in account.
    func configureReadState() {
        readState.configure(scope: listeningScope, account: accountScope, owner: activeOwnerID, client: listeningClient())
    }
    /// What the switch draws now: the open space only, from this launch's reads of that space or its kept look.
    var switchLook: SwitchLook {
        let owner = activeOwnerID?.lowercased()
        return SpaceLookRules.look(owner: owner, agent: agentShown ? (assistantName, avatarIndex) : nil,
                                   listedName: owner.flatMap { id in family.contexts.first { $0.ownerId.lowercased() == id }?.name },
                                   read: familyRead, kept: accountSpaces?.looks[SpaceLookRules.key(owner)])
    }
    /// The Family `FamilyModel` read last, with its people; another Family's look never comes from it.
    var familyRead: SpaceLookRules.ReadFamily? {
        family.family.map { SpaceLookRules.ReadFamily(id: $0.id, name: $0.name, people: SpaceLookRules.people(family.members)) }
    }
    /// How many people joined a Family, as far as this device knows: the read Family's, else its kept look's.
    func familyPeopleCount(_ owner: String) -> Int? {
        if let read = familyRead, read.id.lowercased() == owner.lowercased() { return read.people.count }
        return accountSpaces?.looks[SpaceLookRules.key(owner)]?.people?.count
    }
    /// The Families listed last, for the switch's menu before this launch's `GET /contexts` answers.
    var keptFamilies: [(id: String, name: String)] { SpaceLookRules.keptFamilies(accountSpaces) }
    var switchFamilies: [(id: String, name: String)] {
        let listed = family.familyContexts.map { (id: $0.ownerId, name: $0.name) }
        if !listed.isEmpty { return listed }
        if let read = family.family { return [(id: read.id, name: read.name)] }
        if !family.contextsLoaded, !keptFamilies.isEmpty { return keptFamilies }
        if let id = activeOwnerID { return [(id: id, name: activeFamilyName ?? FamilyText.family)] }
        return []
    }
    var shareSpaces: [ShareSpaceRules.Space] {
        ShareSpaceRules.spaces(personal: !familyOnly, families: familyShown ? switchFamilies : [], activeOwner: activeOwnerID)
    }
    var shareSpacesKnown: Bool {
        ShareSpaceRules.known(contextsRead: family.contextsLoaded || family.loadError != nil, keptFamily: !keptFamilies.isEmpty,
                              familyOff: familyGateRead && !familyEnabled)
    }
    func spaceLook(_ owner: String?) -> SwitchLook {
        let key = SpaceLookRules.key(owner)
        guard key != SpaceLookRules.key(activeOwnerID) else { return switchLook }
        let kept = accountSpaces?.looks[key]
        return SpaceLookRules.look(owner: owner, agent: owner == nil ? SpaceLookRules.keptAgent(kept) : nil,
                                   listedName: family.contexts.first { SpaceLookRules.key($0.ownerId) == key }?.name,
                                   read: familyRead, kept: kept)
    }

    private func updateKept(_ change: (KeptSpaces) -> KeptSpaces) {
        guard let account = accountScope else { return }
        let next = change(SpaceLookRules.kept(keptSpaces, account: account) ?? KeptSpaces(account: account))
        guard next != keptSpaces else { return }
        keptSpaces = next
        defaults.set(try? JSONEncoder().encode(next), forKey: Self.keptSpacesKey)
    }
    /// Keeps the open space's agent, when it is the space's own.
    private func keepAgentLook() {
        guard agentLookKnown else { return }
        let owner = activeOwnerID, name = assistantName, avatar = avatarIndex, mode = mode
        updateKept { SpaceLookRules.withAgent($0, owner: owner, name: name, avatar: avatar, mode: mode) }
    }
    /// The open space's kept agent and mode. `resetIfUnknown`: a switch to a space with no kept agent shows none (the
    /// default values stay behind the empty slot), never the previous space's.
    private func applyKeptLook(resetIfUnknown: Bool) {
        if let look = accountSpaces?.looks[SpaceLookRules.key(activeOwnerID)], look.agentName != nil, let avatar = look.avatarIndex {
            avatarIndex = avatar
            if let kept = look.mode, ["Balanced", "Power"].contains(kept) { mode = kept } else if resetIfUnknown { mode = "Balanced" }
            agentLookKnown = true
        } else if resetIfUnknown {
            avatarIndex = 3; mode = "Balanced"
            agentLookKnown = false
        }
    }
    /// `GET /contexts` and the Family reads answered (`FamilyModel.refresh`): keep every listed Family's name, the read
    /// Family's people, and whether the switch shows.
    func keepFamilyLooks() {
        let contexts = family.contexts, read = familyRead, shown = ownerSwitchShown
        updateKept { SpaceLookRules.updated($0, contexts: contexts, read: read, switchShown: shown) }
    }
    /// Shown once after the app fell back to Personal or the person left the Family.
    var familyNotice: String?
    var isFamilyContext: Bool { activeOwnerID != nil }
    private var familyChatRevision = 0
    private var familyChatOwners: Set<String> {
        get { _ = familyChatRevision; return Set(defaults.stringArray(forKey: "instant.familyChatOwners") ?? []) }
        set { defaults.set(newValue.sorted(), forKey: "instant.familyChatOwners"); familyChatRevision += 1 }
    }
    private var familyChatKey: String { activeOwnerID?.lowercased() ?? "" }
    var familyChatActive: Bool { isFamilyContext && familyChatOwners.contains(familyChatKey) }
    var gadgetMentionsAvailable: Bool { familyChatOwners.contains(familyChatKey) }
    var agentMentionName: String { assistantName }
    /// Voice Calls are Personal only: the server refuses `POST /calls` with a Family owner.
    var callsAvailable: Bool { !isFamilyContext }
    /// Rewind is Personal only (contracts/family-everyday.md, One app): a Family shows Main Chat, Today and Gadgets,
    /// with no Rewind tab, record button or Rewind row, so a recording never has to ask whose space it is in.
    var rewindAvailable: Bool { !isFamilyContext }
    /// A Family's Map tab: where its members are (contracts/family-everyday.md, Map).
    var familyMapAvailable: Bool { isFamilyContext }
    /// Settings opens on Family (a Family alert was tapped, or the deletion flow links to it).
    var openFamily = false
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
        keepAgentLook()
        invalidateOperation()
        stopDeviceConnection()
        activeOwnerID = owner
        if (!rewindAvailable && selectedTab == 3) || (!familyMapAvailable && selectedTab == 4) { selectedTab = 0 }
        if let owner { defaults.set(owner, forKey: Self.activeOwnerKey) } else { defaults.removeObject(forKey: Self.activeOwnerKey) }
        // Back in that Family: its pinned work resumes there, so it is no longer waiting.
        if let owner, stranded.contains(where: { $0.ownerId == owner }) { stranded.removeAll { $0.ownerId == owner } }
        messages = []; conversation = MessageStore(); shownMessages = [:]; hasOlderMessages = false; liveSteps = []
        composerNotice = nil; connection = nil; selectedScenario = nil
        profileResearch = nil
        pendingBriefDraft = nil; notificationBriefID = nil; notificationScheduleID = nil
        // Main Chat in the same step: the space's stored conversation, or the loading state until its history answers;
        // never the opening for a moment, nor the previous space's chat.
        if useLiveBackend, let scope = conversationScope {
            showStoredConversation(ConversationStore(scope: scope))
            isLoadingHistory = true
        }
        applyKeptLook(resetIfUnknown: true)
        modeRevision += 1; modeBusy = false; modeLoaded = false; modeError = nil
        agentModel = nil; debugModels = nil; debugModelBusy = false; debugModelError = nil
        configureReadState()
        ownerFollower?(self)
        configureConnectors()
        guard useLiveBackend else { return }
        background { model in
            await model.restoreConversation()
            _ = try? await model.restoreAccountProfile()
        }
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
                if let owner { self.refusedFamilies.insert(owner) }
                guard let active = self.activeOwnerID, owner == nil || owner == active.lowercased() else { return }
                self.contextUnavailable()
            }
        }
    }
    /// What the person is told when the open Family goes (contracts/family.md, Active context): it is no longer
    /// available, or they left it, and work of it that waits on this iPhone. Someone with only a Family has no
    /// Personal space to go back to, so their notice never says they are back in it.
    nonisolated static func lostFamilyNotice(unavailable: Bool, hasPersonal: Bool, waitingWork: Bool) -> String? {
        let lost = unavailable ? (hasPersonal ? FamilyText.unavailable : FamilyText.unavailableWithoutPersonal)
            : (hasPersonal && waitingWork ? FamilyText.familyLeft : nil)
        guard waitingWork else { return lost }
        return [lost, FamilyText.queuedWorkStays].compactMap { $0 }.joined(separator: " ")
    }

    /// The Family is gone for this person (no longer available, or left): Personal, with a notice.
    func contextUnavailable(unavailable: Bool = true) {
        guard let lost = activeOwnerID else { return }
        // Work started in the Family stays pinned to it: queued Rewind audio and an unsent message are never
        // re-routed to Personal and never deleted automatically. They wait for an explicit Retry or Delete.
        let waiting = waitingWork(owner: lost, name: activeFamilyName ?? FamilyText.family)
        // Refused (403 `owner_unavailable`, gate closed, no longer listed): not entered by itself again in this launch,
        // so someone with only a Family stays out with the notice instead of looping. Leaving is not a refusal.
        if unavailable { refusedFamilies.insert(lost.lowercased()) }
        switchContext(to: nil)
        if let waiting { stranded.removeAll { $0.ownerId == waiting.ownerId }; stranded.append(waiting) }
        familyNotice = Self.lostFamilyNotice(unavailable: unavailable, hasPersonal: personalSetUp, waitingWork: waiting != nil)
        background { model in await model.family.refresh(using: model) }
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
        familyNotice = Self.lostFamilyNotice(unavailable: false, hasPersonal: personalSetUp, waitingWork: true)
    }

    private func waitingWork(owner: String, name: String) -> StrandedFamilyWork? {
        guard let scope = accountScope, let url = try? endpoint() else { return nil }
        let rewinds = Self.hasQueuedRewinds(scope: scope + Self.ownerSuffix(owner))
        let message = pendingInputs[url.absoluteString + "|" + activeIdentityTag + Self.ownerSuffix(owner)] != nil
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
        return nil
    }

    /// Deletes the Family's waiting Rewind audio and unsent message from this iPhone, after the person confirmed.
    func deleteStranded(_ work: StrandedFamilyWork, listening: ListeningModel) async throws {
        guard let scope = accountScope, let url = try? endpoint() else { return }
        try await listening.deleteLocalAccountData(scope: scope + Self.ownerSuffix(work.ownerId))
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
    var deviceConnectionStatus = "Connect your iPhone to use its data."
    var deviceToolStatus: String?
    /// Intermediate steps of the reply in progress; shown while it runs, then dropped.
    var liveSteps: [StreamStep] = []
    @ObservationIgnored private var deviceTask: Task<Void, Never>?
    /// Wakes the device connection to read pending tool calls; fired by `deviceInvocations` notices.
    @ObservationIgnored private var deviceWake: AsyncStream<Void>.Continuation?
    @ObservationIgnored private(set) var deviceOperationID = UUID()
    @ObservationIgnored private var isForeground = true
    var onboardingStep = 0
    var showDeletionReceipt = false
    var deletionCleanupError: String?
    struct SavedDeletion: Codable {
        let receipt: AccountDeletionReceipt
        let endpoint: URL
        let scope: String
        let identity: String
        var localCleanupPending: Bool
    }
    var savedDeletion: SavedDeletion? {
        get { defaults.data(forKey: "impo.accountDeletion.receipt").flatMap { try? JSONDecoder().decode(SavedDeletion.self, from: $0) } }
        set { defaults.set(newValue.flatMap { try? JSONEncoder().encode($0) }, forKey: "impo.accountDeletion.receipt") }
    }
    var isOnboarded = false
    let accountAccess = AccountAccessRecovery()
    let assistantName = MainChatMentions.agentName
    var avatarIndex = 3
    /// The user's own name; empty until known (Clerk first name or edited in Memories).
    var displayName = ""
    /// The user's city on the account profile (`PATCH /profile` `location`), manual or from this iPhone.
    var profileLocation: TodayLocation?
    /// True once a profile was read in this session, so an unknown city is not shown as none.
    var profileLoaded = false
    /// "you" when the name is unknown, for phrases like "What I know about you".
    var nameOrYou: String { displayName.isEmpty ? "you" : displayName }
    var connectedServices: Set<String> = []
    var mode = "Balanced"
    var modeBusy = false
    var modeLoaded = false
    var modeError: String?
    private var modeRevision = 0
    /// Server model list and the active owner's saved Power choice.
    var debugModels: ModelCatalog?
    var agentModel: String?
    var modelSummary: String { debugModels?.summary(mode: mode, model: agentModel) ?? mode }
    var debugModelBusy = false
    var debugModelError: String?
    /// The account's plan from the server (contracts/subscriptions.md); nil until a profile loaded, which counts as Free.
    var plan: AccountPlan?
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
    var planError: String?
    var planSummary: String {
        guard let plan, plan.isPro else { return "Free · Pro adds Power mode, better images and Rewinds up to 8 hours" }
        guard let date = plan.expiresAt else { return "Impo Pro" }
        return "Impo Pro · \(plan.willRenew == false ? "Ends" : "Renews") \(date.formatted(date: .abbreviated, time: .omitted))"
    }
    func applyPlan(_ plan: AccountPlan?) {
        self.plan = plan
        defaults.set(plan?.isPro == true, forKey: "instant.planPro")
    }
    func applyProfile(_ profile: AccountProfile) {
        if let plan = profile.plan { applyPlan(plan) }
        if let name = profile.displayName?.trimmingCharacters(in: .whitespacesAndNewlines), !name.isEmpty { displayName = name }
        agentModel = profile.model
        profileLocation = profile.location
        profileLoaded = true
        if let id = profile.accountId { accountId = id }
        if let links = profile.links { profileLinks = links }
        if let prompted = profile.linksPrompted { linksPrompted = prompted }
        if let consent = profile.aiConsent { aiConsent = consent }
        if let consent = profile.photoConsent { photoConsent = consent }
        // The open space's agent: every answer of `GET /profile` updates it and its kept look (the switch's look).
        // Index 6 is a photo kept only on the device that chose it.
        if let index = profile.avatarIndex, index != 6 || defaults.data(forKey: "instant.avatarPhoto") != nil { avatarIndex = index }
        agentLookKnown = true
        keepAgentLook()
        if familyEnabled != profile.family { familyEnabled = profile.family }
        if !familyGateRead { familyGateRead = true }
        photoModelsAvailable = profile.photoModels
        if profile.familyChat != familyChatOwners.contains(familyChatKey) {
            if profile.familyChat { familyChatOwners.insert(familyChatKey) } else { familyChatOwners.remove(familyChatKey) }
        }
        if personalSetUp != profile.onboarded { personalSetUp = profile.onboarded; defaults.set(profile.onboarded, forKey: "instant.personalSetUp") }
        if !profile.family {
            // Outside the gate there is no Family context; the server would refuse its header anyway. A Family that was
            // open (also one a cold start reopened) falls back to Personal with the notice, and no Family look is kept.
            if activeOwnerID != nil { contextUnavailable() }
            updateKept(SpaceLookRules.gateClosed)
        }
        region.received(profile, scope: listeningScope, client: listeningClient())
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
                messages = []; conversation = MessageStore()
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
    /// Tools for anyone testing the app (usage under replies, model picker, performance overlay,
    /// demo plan screens, local server, Rewind logs). Tap the Settings version line seven times to toggle;
    /// stays on this device across sign-outs (contracts/internal/debug.md).
    var debugMode = false {
        didSet {
            guard oldValue != debugMode else { return }
            defaults.set(debugMode, forKey: Self.debugModeKey)
            if debugMode { background { await $0.refreshDebugModels() } } else { debugModelError = nil }
        }
    }
    /// The frame rate and memory readout, while Debug mode is on.
    var performanceOverlay = true
    nonisolated private static let debugModeKey = "instant.debugMode"
    /// The open tab: 0 Main Chat, 1 Today, 2 Gadgets, 3 Rewind, 4 Map. Rewind does not open in a Family and Map only
    /// opens in one; Main Chat opens instead.
    var selectedTab = 0 { didSet { if (selectedTab == 3 && !rewindAvailable) || (selectedTab == 4 && !familyMapAvailable) { selectedTab = 0 } } }
    var familyHomeOnScreen = false
    var sidebarOpen = false
    /// Public links the account shared for profile research (contracts/client-protocol.md); mirrored from the server profile.
    var profileLinks = ProfileLinks()
    /// What Impo found from the links; nil until read from the server (or on a server without research).
    var profileResearch: ProfileResearch?
    /// Whether the account answered the links prompt once (saved links or Not now); nil until a profile loaded or on an older server.
    var linksPrompted: Bool?
    /// An existing account that was never asked for links is asked once over Main Chat (ProfileLinksViews.swift).
    var needsLinksPrompt: Bool { useLiveBackend && isOnboarded && !isFamilyContext && linksPrompted == false && profileLinks.isEmpty }
    var pendingBriefDraft: String?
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
    var selectedScenario: String?
    var isThinking = false
    /// The current Main Chat reply finished (not stopped) in this session; drives the completion haptic and Auto read.
    struct ReplyEnd: Equatable {
        let id = UUID()
        let failed: Bool
        /// The reply's message ID when Auto read may read it: a reply to a message this device sent, ended `completed`
        /// with text (`AutoRead.readable`).
        var autoRead: String? = nil
    }
    private(set) var replyEnded: ReplyEnd?
    /// Submissions started by messages this device sent in this session (typed, hold to talk, with attachments).
    /// Only their replies can be read by Auto read; a reply already running at open, or another device's or another
    /// Family member's, is followed without ever being added here (contracts/message-actions.md, Auto read).
    @ObservationIgnored private var ownSubmissions: Set<String> = []
    /// The first words of a Main Chat reply arrived; a new value per reply, so the root view never reads `messages`.
    private(set) var replyStarted: UUID?
    @ObservationIgnored private var startedReplies: Set<String> = []
    var isSending = false
    private(set) var isLoadingHistory = false
    private(set) var emptyHistoryScope: String?
    var hasPendingChatInput: Bool {
        _ = pendingInputsRevision
        guard useLiveBackend, let url = try? endpoint() else { return false }
        return pendingInputs[url.absoluteString + "|" + activeContextTag] != nil
    }
    /// A problem with what the user is sending; shown above the composer input.
    var composerNotice: String?
    var connection: ChatConnection?
    var activeSubmission: String?
    /// Main Chat's messages and runs, and who may change each message (contracts/message-store.md).
    @ObservationIgnored private(set) var conversation = MessageStore()
    @ObservationIgnored private var shownMessages: [String: (source: StoreMessage, message: ChatMessage)] = [:]
    @ObservationIgnored private var responseTask: Task<Void, Never>?
    /// Requests this model starts by itself, such as suggestion and read-state refreshes; `drain()` ends them.
    @ObservationIgnored private var backgroundWork: [UUID: Task<Void, Never>] = [:]
    @ObservationIgnored private var responseScope: String?
    @ObservationIgnored private var recoveryReconciliationScope: String?
    @ObservationIgnored private var reconciledRecoverySubmissions: Set<String> = []
    @ObservationIgnored private var operationID = UUID()
    /// The local-dev identity. Debug builds take `--local-identity bob` to be the second development account (two-person hand checks).
    nonisolated private static let liveIdentity: String = {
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
    }
    private struct LiveContext {
        let operationID: UUID
        let endpoint: URL
        let identity: String
        var scope: String { endpoint.absoluteString + "|" + identity }
    }
    /// All features use account-bound providers over Clerk's own token cache.
    private var activeTokenProvider: any InstantTokenProvider {
        usesRealAuth ? ClerkTokenProvider() : StaticInstantToken(Self.liveIdentity)
    }
    /// The identity that account-bound local state (pending input, device receipts,
    /// connectors) is keyed by: the actual Clerk user, never just "some Clerk user".
    private var activeIdentityTag: String {
        guard usesRealAuth else { return Self.liveIdentity }
        return "clerk:" + (Clerk.shared.user?.id ?? "signed-out")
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
        try await Self.loadClerkIfNeeded()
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


    /// A one-time server-minted token (Backend API's /sign_in_tokens), used
    /// only by automated tests to sign in for real without any UI - there is
    /// no first-party UI path that calls this.
    func signIn(ticket: String) async throws {
        try requireAuthConfiguration()
        // Like every sign-in: Clerk loads first, so a client read still in flight cannot replace the signed-in client.
        try await Self.loadClerkIfNeeded()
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

    func finishCodeSignIn() throws {
        try requireAuthConfiguration()
        try didSignIn()
    }

    private func requireAuthConfiguration() throws {
        guard ClerkConfig.isConfigured else {
            throw NSError(domain: "ImpoConfiguration", code: 1,
                          userInfo: [NSLocalizedDescriptionKey: "Configure Clerk in Config.local.xcconfig to sign in. See the iOS setup guide."])
        }
    }

    private func didSignIn() throws {
        if let subject = Clerk.shared.user?.id, (defaults.stringArray(forKey: "impo.deletedIdentities") ?? []).contains(subject) {
            throw NSError(domain: "Impo", code: 410, userInfo: [NSLocalizedDescriptionKey: "This account has been deleted. Sign out before creating a new account."])
        }
        guard Clerk.shared.session?.status == .active, Clerk.shared.user != nil else { throw AuthTrace.notSignedIn("signin.session") }
        usesRealAuth = true
        adoptAccount(activeIdentityTag)
        // The account is known now: the space this launch reopened draws its kept look before any network answer.
        applyKeptLook(resetIfUnknown: false)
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
        configureConnectors()
        registerSync()
    }

    /// What the app always shows while signed in (contracts/sync.md, Resources). Screens register their own.
    /// Once per app run, whoever is signed in and however: a Clerk sign-in, or the local development identity, which
    /// never passes `didSignIn`. Without it nothing wakes the device connection for a new tool call.
    private func registerSync() {
        guard !syncRegistered else { return }
        syncRegistered = true
        readState.applied = { [weak self] version in self?.sync.applied(SyncResource.readState, version: version) }
        sync.onReadState = { [weak self] change in self?.readState.moved(change) }
        let always: [(String, @MainActor (AppModel) async -> Void)] = [
            (SyncResource.profile, { _ = await $0.refreshProfile() }),
            (SyncResource.profileResearch, { await $0.refreshProfileResearch() }),
            (SyncResource.readState, { await $0.readState.refresh() }),
            (SyncResource.mainChat, { $0.syncMainChat() }),
            (SyncResource.deviceInvocations, { $0.deviceWakes += 1; $0.deviceWake?.yield() }),
            (SyncResource.deviceRecoveries, { await $0.refreshDeviceRecoveries() }),
        ]
        for (resource, refresh) in always {
            sync.register(UUID(), resources: [resource]) { [weak self] in if let self { await refresh(self) } }
        }
    }

    /// Another device (or the server) changed Main Chat: read the new messages unless a send or a
    /// followed reply is running, which reads history itself when it ends.
    func syncMainChat() {
        guard useLiveBackend, isForeground, listeningScope != nil, !isSending, !hasPendingChatInput else { return }
        if responseTask != nil {
            if familyChatActive { readFamilyChatAside() }
            return
        }
        do { startLive(endpoint: try endpoint()) } catch {}
    }

    @ObservationIgnored private var familyChatReading = false
    private func readFamilyChatAside() {
        guard !familyChatReading, let url = try? endpoint() else { return }
        let context = LiveContext(operationID: operationID, endpoint: url, identity: activeContextTag)
        let api = contextClient(url)
        familyChatReading = true
        background { model in
            defer { model.familyChatReading = false }
            let store = ConversationStore(scope: context.scope)
            var after = store.readAfter(model.conversation)
            for _ in 0..<20 {
                guard model.isCurrent(context) else { return }
                let read = UUID().uuidString
                model.conversation.readStarted(read)
                let page: ConversationPage
                do {
                    if let after { page = try await api.conversation(afterSequence: after, usage: model.debugMode) }
                    else { page = try await api.conversation(beforeSequence: nil, usage: model.debugMode) }
                } catch {
                    if model.isCurrent(context) { model.conversation.readFailed(read) }
                    return
                }
                guard model.isCurrent(context), store.conversationId == nil || store.conversationId == page.conversationId else { return }
                store.conversationId = page.conversationId
                store.store(page)
                _ = model.conversation.pageRead(read, messages: page.messages.map(StoreMessage.init), activeSubmissions: page.activeSubmissions)
                model.showConversation()
                guard let current = after, page.hasMore, page.nextAfterSequence > current else { break }
                after = page.nextAfterSequence
            }
            await model.readState.refresh()
        }
    }

    /// Local account state belongs to exactly one identity. Sign-out clears it, but an
    /// identity can also change without it (an expired or revoked session followed by a
    /// different sign-in, or Clerk restoring another account), so every sign-in re-checks.
    func adoptAccount(_ identity: String) {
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
        profileLinks = ProfileLinks(); profileResearch = nil; linksPrompted = nil; aiConsent = nil; photoConsent = nil
        invalidateOperation()
        stopDeviceConnection()
        sync.forget()
        heldDevice = nil
        for key in defaults.dictionaryRepresentation().keys
        where key.hasPrefix("instant.") && !key.hasPrefix("instant.listening.") && !Self.deviceKeys.contains(key) {
            defaults.removeObject(forKey: key)
        }
        isOnboarded = false; onboardingStep = 0; selectedTab = 0; phonePromptClosed = false
        activeOwnerID = nil; familyEnabled = false; familyGateRead = false; familyNotice = nil; family.reset()
        keptSpaces = nil; agentLookKnown = false; FaceImages.shared.clear(); refusedFamilies = []
        modeRevision += 1; modeBusy = false; modeLoaded = false; modeError = nil
        agentModel = nil; debugModels = nil; debugModelBusy = false; debugModelError = nil
        displayName = ""; profileLocation = nil; profileLoaded = false; avatarIndex = 3; connectedServices = []; mode = "Balanced"
        messages = []; conversation = MessageStore(); liveSteps = []; selectedScenario = nil; isThinking = false; isSending = false; composerNotice = nil; connection = nil; activeSubmission = nil
        hasOlderMessages = false; ownSubmissions = []
        DeliveredFileCache.clear()
        ConversationStore.removeAll()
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
    var accountImageURL: URL? {
        guard usesRealAuth, ClerkConfig.isConfigured, let user = Clerk.shared.user, user.hasImage else { return nil }
        return URL(string: user.imageUrl)
    }
    var accountName: String {
        if !displayName.isEmpty { return displayName }
        guard usesRealAuth, ClerkConfig.isConfigured, let user = Clerk.shared.user else { return "" }
        return [user.firstName, user.lastName].compactMap { $0?.trimmingCharacters(in: .whitespaces) }.filter { !$0.isEmpty }.joined(separator: " ")
    }

    /// End the Clerk session and clear this device's per-user state, then return to sign-in.
    /// Queued Rewind audio stays on disk bound to its owner and resumes on that account's next sign-in.
    func signOut() async throws {
        let photosScope = accountScope
        try await PushNotifications.shared.revokeBeforeSignOut()
        // The photo index leaves this iPhone with the sign-in, so what it contributed to the profile is withdrawn
        // while the account can still be reached (contracts/photo-life.md, Incremental rules).
        await photoLife.withdrawBeforeRemoval()
        // The watch's own credential dies with this sign-in; the next sign-in hands it a new one.
        if let scope = accountScope { _ = try? await accountClient()?.revokeDeviceCredentials(device: "watch"); UserDefaults.standard.removeObject(forKey: "impo.watchCredential.issued." + scope) }
        do {
            if ClerkConfig.isConfigured, Clerk.shared.session != nil { try await Clerk.shared.auth.signOut() }
        } catch {
            PushNotifications.shared.configure(scope: accountScope, client: accountClient())
            throw error
        }
        usesRealAuth = false
        resetDemo()
        onboardingStep = 1
        accountAccess.signedOut()
        // Photo Recap's index, models and device credential go with the sign-in (contracts/photo-intelligence.md).
        if let photosScope { await MyPhotosIndex.shared.remove(scope: photosScope) }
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
        if let intent = pendingDeletion,
           let receipt = try? await InstantClient(baseURL: intent.endpoint, bearerToken: intent.challenge.token, session: session).accountDeletionStatus(intent.challenge.challengeId) {
            await acceptDeletion(receipt, intent: intent, listening: listening)
        }
        await finishLocalDeletion(listening: listening)
    }
    private func acceptDeletion(_ receipt: AccountDeletionReceipt, intent: PendingDeletion, listening: ListeningModel) async {
        savedDeletion = SavedDeletion(receipt: receipt, endpoint: intent.endpoint, scope: intent.scope, identity: intent.identity, localCleanupPending: true)
        pendingDeletion = nil
        await finishLocalDeletion(listening: listening)
        if ClerkConfig.isConfigured, "clerk:" + (Clerk.shared.user?.id ?? "") == intent.identity { try? await Clerk.shared.auth.signOut() }
        showDeletionReceipt = true
    }

    func finishLocalDeletion(listening: ListeningModel) async {
        guard var saved = savedDeletion, saved.localCleanupPending else { return }
        // Rewinds queued in the person's Family on this iPhone go with the account (its membership ends).
        let familyScopes = family.contexts.filter(\.isFamily).map { saved.scope + Self.ownerSuffix($0.ownerId) }
        if saved.identity.hasPrefix("clerk:") {
            let subject = String(saved.identity.dropFirst(6))
            defaults.set(Array(Set((defaults.stringArray(forKey: "impo.deletedIdentities") ?? []) + [subject])), forKey: "impo.deletedIdentities")
        }
        if activeIdentityTag == saved.identity || defaults.string(forKey: Self.accountOwnerKey) == saved.identity {
            dictation.cancel(); usesRealAuth = false; resetDemo(); onboardingStep = 1
            PushNotifications.shared.configure(scope: nil, client: nil)
        }
        await MyPhotosIndex.shared.remove(scope: saved.scope)
        await dictation.deleteLocal(scope: saved.scope)
        do {
            try await listening.deleteLocalAccountData(scope: saved.scope)
            for scope in familyScopes { try await listening.deleteLocalAccountData(scope: scope) }
            saved.localCleanupPending = false; savedDeletion = saved; deletionCleanupError = nil
        } catch { deletionCleanupError = "Your account is closed. Some Rewinds on this iPhone still need to be removed. Reopen Impo to retry." }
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
    private var savedClerkSession: Session? {
        let sessions = Clerk.shared.client?.activeSessions ?? []
        return Clerk.shared.session ?? (sessions.count == 1 ? sessions.first : nil)
    }

    /// Read by SwiftUI so late SDK restoration and session expiry update the route.
    var accountSessionSnapshot: AccountSessionSnapshot {
        guard requiresAccountSession else { return .init(loaded: true, active: false) }
        let session = savedClerkSession
        return .init(loaded: Clerk.shared.isLoaded, sessionID: session?.id,
                     userID: session?.user?.id, active: session?.status == .active)
    }

    func syncRealAuthFromClerkSession(retry: Bool = false) async {
        guard requiresAccountSession else { return }
        // A failed SDK bootstrap must provide a retry instead of waiting forever.
        if retry, !Clerk.shared.isLoaded {
            do {
                _ = try await Clerk.shared.refreshEnvironment()
                _ = try await Clerk.shared.refreshClient()
            } catch {
                ListeningDiagnostics.shared.error("auth.bootstrap_failed", error)
            }
        }
        // Only a saved session waits for the SDK. Without one (a fresh install or a
        // signed-out device) sign-in shows at once and each sign-in loads Clerk first.
        if accountSessionSnapshot.sessionID != nil {
            for _ in 0..<600 {
                if Clerk.shared.isLoaded { break }
                do { try await Task.sleep(for: .milliseconds(50)) }
                catch { return }
            }
        }
        guard !Task.isCancelled else { return }
        let snapshot = accountSessionSnapshot
        guard snapshot.loaded || snapshot.sessionID == nil else { accountAccess.loadingFailed(); return }
        if !snapshot.active || snapshot.userID == nil {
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
            return self.isOnboarded
        }, keptFamily: { self.opensKeptFamily }, restore: {
            try await self.restoreAccountProfile()
        })
        if usesRealAuth, displayName.isEmpty, let first = Clerk.shared.user?.firstName?.trimmingCharacters(in: .whitespacesAndNewlines), !first.isEmpty {
            displayName = String(first.prefix(40)); persistProfile()
        }
    }
    @ObservationIgnored private let defaults: UserDefaults
    @ObservationIgnored private let session: URLSession

    init(defaults: UserDefaults = .standard, session: URLSession = .shared) {
        deviceRecoveries = DeviceRecoveriesModel(defaults: defaults)
        region = LanguageRegionModel(defaults: defaults)
        self.defaults = defaults
        self.session = session
        #if DEBUG
        if ProcessInfo.processInfo.arguments.contains("--account-deletion-fixture") {
            for key in ["impo.accountDeletion.receipt", "impo.accountDeletion.pending", "impo.deletedIdentities"] { defaults.removeObject(forKey: key) }
        }
        #endif
        if ProcessInfo.processInfo.arguments.contains("--reset-demo") {
            for key in defaults.dictionaryRepresentation().keys where key.hasPrefix("instant.") && key != "instant.installationID" { defaults.removeObject(forKey: key) }
        }
        #if DEBUG
        if ProcessInfo.processInfo.arguments.contains("--scroll-continuity-probe")
            || ProcessInfo.processInfo.arguments.contains("--reset-conversation-cache") {
            // Each synthetic regression must exercise history paging, not a previous run's cache.
            ConversationStore.removeAll()
        }
        #endif
        debugMode = defaults.bool(forKey: Self.debugModeKey) || ProcessInfo.processInfo.arguments.contains("--debug-mode")
        deviceData = DeviceDataService()
        calendarEnabled = defaults.bool(forKey: "instant.device.calendarEnabled")
        remindersEnabled = defaults.bool(forKey: "instant.device.remindersEnabled")
        contactsEnabled = defaults.bool(forKey: "instant.device.contactsEnabled")
        isOnboarded = defaults.bool(forKey: "instant.onboarded")
        // A name saved on this device is the reopened space's agent (`persistProfile` saves only a known one).
        agentLookKnown = defaults.string(forKey: "instant.name") != nil
        keptSpaces = defaults.data(forKey: Self.keptSpacesKey).flatMap { try? JSONDecoder().decode(KeptSpaces.self, from: $0) }
        // "Demo" was the old placeholder default, never a name the user chose.
        displayName = defaults.string(forKey: "instant.displayName").flatMap { $0 == "Demo" ? nil : $0 } ?? ""
        avatarIndex = defaults.object(forKey: "instant.avatar") as? Int ?? 3
        connectedServices = Set(defaults.stringArray(forKey: "instant.connections") ?? [])
        mode = defaults.string(forKey: "instant.mode").flatMap { ["Balanced", "Power"].contains($0) ? $0 : nil } ?? "Balanced"
        if defaults.bool(forKey: "instant.planPro") { plan = AccountPlan(tier: "pro") }
        backendURL = defaults.string(forKey: "instant.backend") ?? "http://127.0.0.1:3001"
        useLiveBackend = defaults.bool(forKey: "instant.live")
        #if DEBUG
        if let buildServer = Bundle.main.object(forInfoDictionaryKey: "InstantDevelopmentServerURL") as? String,
           !buildServer.isEmpty, !buildServer.contains("$("), defaults.string(forKey: "instant.appliedBuildServer") != buildServer {
            backendURL = buildServer
            useLiveBackend = true
            defaults.set(buildServer, forKey: "instant.backend")
            defaults.set(true, forKey: "instant.live")
            defaults.set(buildServer, forKey: "instant.appliedBuildServer")
        }
        #endif
        if let index = ProcessInfo.processInfo.arguments.firstIndex(of: "--live-backend"), ProcessInfo.processInfo.arguments.indices.contains(index + 1) {
            backendURL = ProcessInfo.processInfo.arguments[index + 1]
            useLiveBackend = true
        }
        selectedScenario = defaults.string(forKey: "instant.scenario")
        // Restored at launch, then checked against `GET /contexts` (FamilyModel.refresh).
        activeOwnerID = defaults.string(forKey: Self.activeOwnerKey)
        if let owner = activeOwnerID, stranded.contains(where: { $0.ownerId == owner }) { stranded.removeAll { $0.ownerId == owner } }
        // Its kept look, when the account is already known (a Clerk account is known at `didSignIn`).
        applyKeptLook(resetIfUnknown: false)
        if let data = defaults.data(forKey: "instant.profileLinks"), let links = try? JSONDecoder().decode(ProfileLinks.self, from: data) { profileLinks = links }
        if !useLiveBackend { loadDemoMessages() }
        if ProcessInfo.processInfo.arguments.contains("--show-main") { isOnboarded = true }
        #if DEBUG
        // Screenshot and UI-test aid: start on a tab, e.g. `--open-tab gadgets`.
        if let index = ProcessInfo.processInfo.arguments.firstIndex(of: "--open-tab"), ProcessInfo.processInfo.arguments.indices.contains(index + 1),
           let tab = ["chat", "today", "gadgets", "memories", "map"].firstIndex(of: ProcessInfo.processInfo.arguments[index + 1]) { selectedTab = tab }
        #endif
        if let index = ProcessInfo.processInfo.arguments.firstIndex(of: "--onboarding-step"), ProcessInfo.processInfo.arguments.indices.contains(index + 1) {
            onboardingStep = Int(ProcessInfo.processInfo.arguments[index + 1]) ?? 0
            isOnboarded = false
        }
        configureConnectors()
        dictation.connect(self)
    }

    func persistProfile() {
        keepAgentLook()
        defaults.set(isOnboarded, forKey: "instant.onboarded")
        // Only the space's own agent is saved, never the default shown before it is known.
        if !useLiveBackend || agentLookKnown {
            defaults.set(assistantName, forKey: "instant.name")
            defaults.set(avatarIndex, forKey: "instant.avatar")
        }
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

    func saveAgentAvatar(_ avatar: Int, photo: Data? = nil) async throws {
        guard let scope = listeningScope, let client = liveClient() else { throw InstantClientError.invalidResponse }
        let ticket = region.profileOrder.start()
        let profile = try await client.updateProfile(avatarIndex: avatar)
        try Task.checkCancellation()
        guard listeningScope == scope else { throw CancellationError() }
        guard profile.avatarIndex == avatar else { throw InstantClientError.invalidResponse }
        guard region.profileOrder.confirm(ticket) else { return }
        if let photo { defaults.set(photo, forKey: "instant.avatarPhoto") }
        applyProfile(profile)
        persistProfile()
    }

    /// A returning account skips onboarding: restore what the server remembers and report
    /// whether this account already finished it. A failed read remains an error.
    func restoreAccountProfile() async throws -> Bool {
        let restoringModeRevision = modeRevision
        guard let scope = listeningScope, let client = liveClient() else {
            throw AuthTrace.notSignedIn("restore.client", ["live": String(useLiveBackend), "endpoint": String((try? endpoint()) != nil),
                                                           "realAuth": String(usesRealAuth), "scope": String(listeningScope != nil)])
        }
        let authSession = usesRealAuth ? Clerk.shared.session?.id : nil
        let ticket = region.profileOrder.start()
        let profile = try await client.profile()
        try Task.checkCancellation()
        guard listeningScope == scope, !usesRealAuth || Clerk.shared.session?.id == authSession else { throw CancellationError() }
        if let name = profile.displayName, !name.isEmpty { displayName = name }
        if region.profileOrder.accept(ticket) { applyProfile(profile) }
        if let selected = profile.mode, ["Balanced", "Power"].contains(selected), !modeBusy, modeRevision == restoringModeRevision { mode = selected }
        if profile.onboarded { isOnboarded = true }
        persistProfile()
        await refreshProfileResearch()
        return profile.onboarded
    }

    func accountSessionUnavailable() {
        usesRealAuth = false
        invalidateOperation()
        stopDeviceConnection()
        configureConnectors()
        // Keep cached data for its owner. An expired session must return to
        // sign-in even if setup finished earlier in this same app process.
        isOnboarded = false
        onboardingStep = min(onboardingStep, 1)
    }

    /// The plan at launch and after sign-in, so Rewind lengths and the Power choice are right before Settings is ever opened.
    func refreshPlan() async {
        guard await refreshProfile() else { return }
        await ProStore.shared.syncEntitlements(model: self)
    }

    /// Plan, account id, language and region at launch, sign-in and return to the foreground.
    @discardableResult func refreshProfile() async -> Bool {
        guard let scope = listeningScope, let client = liveClient() else { return false }
        let ticket = region.profileOrder.start()
        do {
            let (profile, version) = try await DataVersion.read { try await client.profile() }
            guard listeningScope == scope else { return false }
            // A read started before a confirmed profile write would put the old values back; the read still succeeded.
            if region.profileOrder.accept(ticket) { applyProfile(profile); sync.applied(SyncResource.profile, version: version) }
            return true
        } catch {
            if listeningScope == scope { region.loadFailed(scope: scope, client: listeningClient()) }
            return false
        }
    }

    /// Only acknowledged account preferences are shown as saved model choices.
    func refreshMode() async {
        guard !modeBusy, let scope = listeningScope, let client = liveClient() else { return }
        modeRevision += 1
        let revision = modeRevision
        modeBusy = true; modeError = nil
        defer { if modeRevision == revision { modeBusy = false } }
        let ticket = region.profileOrder.start()
        do {
            let profile = try await client.profile()
            guard !Task.isCancelled, listeningScope == scope, modeRevision == revision else { return }
            if region.profileOrder.accept(ticket) { applyProfile(profile) }
            guard let selected = profile.mode, ["Balanced", "Power"].contains(selected) else {
                modeLoaded = false; modeError = "Mode is not available for this account yet. Your current model stays active."; return
            }
            mode = selected; modeLoaded = true; persistProfile()
        } catch {
            guard !Task.isCancelled, listeningScope == scope, modeRevision == revision else { return }
            modeLoaded = false; modeError = "Couldn't load your mode. Please try again."
        }
        // A purchase the server has not seen yet (reinstall, new iPhone) is proven now, once.
        if listeningScope == scope { await ProStore.shared.syncEntitlements(model: self) }
        if listeningScope == scope { await refreshDebugModels() }
    }

    /// The Model page uses the same catalog in normal and Debug mode.
    func refreshDebugModels() async {
        guard !debugModelBusy, let scope = listeningScope, let client = liveClient() else { return }
        debugModelBusy = true; debugModelError = nil
        defer { if listeningScope == scope { debugModelBusy = false } }
        do {
            let models = try await client.models()
            guard !Task.isCancelled, listeningScope == scope else { return }
            debugModels = models
        } catch {
            guard !Task.isCancelled, listeningScope == scope else { return }
            debugModelError = "Couldn't load the model list. Please try again."
        }
    }

    /// A model is shown as selected only after the owner profile confirms it.
    func selectDebugModel(_ model: String?, debug: Bool = false) async {
        guard let current = debugModels, modeLoaded, !modeBusy, !debugModelBusy,
              let scope = listeningScope, let client = liveClient(),
              model == nil || (debug ? current.catalog : current.power).contains(where: { $0.id == model }) else { return }
        if !isPro { paywall = .power; return }
        modeRevision += 1
        let revision = modeRevision
        modeBusy = true; debugModelError = nil
        defer { if modeRevision == revision { modeBusy = false } }
        let ticket = region.profileOrder.start()
        do {
            let profile = try await client.updateProfile(mode: debug ? "Power" : nil, model: model, clearModel: model == nil)
            guard !Task.isCancelled, listeningScope == scope, modeRevision == revision else { return }
            if region.profileOrder.confirm(ticket) { applyProfile(profile) }
            guard profile.model == model, !debug || profile.mode == "Power" else {
                debugModelError = "Your model wasn't saved. Please try again."; return
            }
            if let selected = profile.mode { mode = selected }
            persistProfile()
        } catch let error as InstantAPIError where error.code == "subscription_required" {
            guard !Task.isCancelled, listeningScope == scope, modeRevision == revision else { return }
            applyPlan(AccountPlan(tier: "free")); paywall = .power
        } catch {
            guard !Task.isCancelled, listeningScope == scope, modeRevision == revision else { return }
            debugModelError = "Couldn't confirm your model. Retry to check your saved preference."
        }
    }

    func selectMode(_ selected: String) async {
        guard ["Balanced", "Power"].contains(selected), modeLoaded, !modeBusy, !debugModelBusy,
              let scope = listeningScope, let client = liveClient() else { return }
        // Power is part of Pro: a Free account sees the plan, not a request that would be refused.
        if selected == "Power", !isPro { paywall = .power; return }
        modeRevision += 1
        let revision = modeRevision
        modeBusy = true; modeError = nil
        defer { if modeRevision == revision { modeBusy = false } }
        let ticket = region.profileOrder.start()
        do {
            let profile = try await client.updateProfile(mode: selected)
            guard !Task.isCancelled, listeningScope == scope, modeRevision == revision else { return }
            if region.profileOrder.confirm(ticket) { applyProfile(profile) }
            guard profile.mode == selected else { modeError = "Your mode wasn't saved. Please try again."; return }
            mode = selected; persistProfile()
        } catch let error as InstantAPIError where error.code == "subscription_required" {
            guard !Task.isCancelled, listeningScope == scope, modeRevision == revision else { return }
            applyPlan(AccountPlan(tier: "free")); paywall = .power
        } catch {
            guard !Task.isCancelled, listeningScope == scope, modeRevision == revision else { return }
            modeError = "Couldn't confirm your mode. Retry to check your saved preference."
        }
    }

    func resetDemo() {
        resetFamilyState()
        pendingBriefDraft = nil
        rewindNoteToOpen = nil
        invalidateOperation()
        stopDeviceConnection()
        for key in defaults.dictionaryRepresentation().keys where key.hasPrefix("instant.") && !key.hasPrefix("instant.listening.") && key != "instant.installationID" && key != Self.debugModeKey { defaults.removeObject(forKey: key) }
        isOnboarded = false; onboardingStep = 0; selectedTab = 0; phonePromptClosed = false
        profileLinks = ProfileLinks(); profileResearch = nil; linksPrompted = nil; aiConsent = nil; photoConsent = nil
        displayName = ""; profileLocation = nil; profileLoaded = false; avatarIndex = 3; connectedServices = []; messages = []; conversation = MessageStore(); hasOlderMessages = false
        ConversationStore.removeAll()
        selectedScenario = nil; isThinking = false; isSending = false; composerNotice = nil; connection = nil; activeSubmission = nil
        activeOwnerID = nil; familyEnabled = false; familyGateRead = false; familyNotice = nil; family.reset()
        keptSpaces = nil; agentLookKnown = false; FaceImages.shared.clear(); refusedFamilies = []
        useLiveBackend = false; mode = "Balanced"; backendURL = "http://127.0.0.1:3001"; plan = nil; accountId = nil; paywall = nil
        agentModel = nil; debugModels = nil; debugModelBusy = false; debugModelError = nil
        calendarEnabled = false; remindersEnabled = false; contactsEnabled = false
    }

    func chooseScenario(_ title: String) {
        selectedScenario = title
        defaults.set(title, forKey: "instant.scenario")
        send(title == "Something else" ? "I have something else in mind" : "Let's start with \(title.lowercased()).", toAgent: true)
    }

    /// A first request Impo suggested from the user's links (ProfileLinksViews.swift): sent as the user's own message.
    func chooseSuggestion(_ suggestion: ProfileResearch.Suggestion) {
        if selectedScenario == nil {
            selectedScenario = suggestion.title
            defaults.set(suggestion.title, forKey: "instant.scenario")
        }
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
        guard useLiveBackend, let url = try? endpoint() else { return nil }
        return contextClient(url)
    }

    /// A client in the active context.
    private func contextClient(_ url: URL) -> InstantClient {
        InstantClient(baseURL: url, tokenProvider: activeTokenProvider, session: session, ownerID: activeOwnerID)
    }

    func downloadFile(_ file: DeliveredFile) async throws -> URL {
        guard let scope = listeningScope, let api = listeningClient() else { throw CancellationError() }
        let downloaded = try await api.downloadFile(file, into: Self.fileCache(scope)) { @MainActor in
            guard self.listeningScope == scope else { throw CancellationError() }
        }
        return try keptDownload(downloaded, scope: scope)
    }

    func downloadPreview(_ preview: AttachmentPreview) async throws -> URL {
        guard let scope = listeningScope, let api = listeningClient() else { throw CancellationError() }
        let downloaded = try await api.downloadPreview(preview, into: Self.fileCache(scope)) { @MainActor in
            guard self.listeningScope == scope else { throw CancellationError() }
        }
        return try keptDownload(downloaded, scope: scope)
    }

    func downloadThumbnail(_ file: DeliveredFile) async throws -> URL {
        switch file.thumbnailSource {
        case .preview(let preview): return try await downloadPreview(preview)
        case .original(let original): return try await downloadFile(original)
        }
    }

    func keepUpload(_ bytes: Data, as file: DeliveredFile, scope: String) {
        guard listeningScope == scope else { return }
        try? InstantClient.keepDownload(bytes, fileId: file.fileId, name: file.localName, in: Self.fileCache(scope))
    }

    func keepUpload(_ bytes: Data, as preview: AttachmentPreview, scope: String) {
        guard listeningScope == scope else { return }
        try? InstantClient.keepDownload(bytes, fileId: preview.fileId, name: AttachmentPreview.localName, in: Self.fileCache(scope))
    }

    func downloadMedia(_ media: TodayMedia) async throws -> URL {
        #if DEBUG
        if let preview = try TodayPreview.mediaFile(media) { return preview }
        #endif
        guard let scope = listeningScope, let api = listeningClient() else { throw CancellationError() }
        let downloaded = try await api.downloadMedia(media, into: Self.fileCache(scope)) { @MainActor in
            guard self.listeningScope == scope else { throw CancellationError() }
        }
        return try keptDownload(downloaded, scope: scope)
    }

    private static func fileCache(_ scope: String) -> URL {
        let hash = SHA256.hash(data: Data(scope.utf8)).map { String(format: "%02x", $0) }.joined()
        return DeliveredFileCache.directory.appendingPathComponent(hash, isDirectory: true)
    }

    private func keptDownload(_ downloaded: URL, scope: String) throws -> URL {
        guard listeningScope == scope else {
            try? FileManager.default.removeItem(at: downloaded)
            throw CancellationError()
        }
        return downloaded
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

    /// The signed-in account on this server, whatever the context: identity state such as push installations,
    /// the Watch's credential and account deletion.
    var accountScope: String? {
        guard useLiveBackend, let url = try? endpoint() else { return nil }
        if usesRealAuth {
            guard Clerk.shared.session?.status == .active, let id = Clerk.shared.user?.id else { return nil }
            return url.absoluteString + "|clerk:" + id
        }
        // A launch that needs the account (every Release launch, a Debug one with a saved session) waits for Clerk.
        // Never advertise the local fixture identity to a Watch, where an offline recording binds its owner permanently.
        guard !requiresAccountSession, Self.isLocalDevelopmentHost(url.host?.lowercased() ?? "") else { return nil }
        return url.absoluteString + "|" + Self.liveIdentity
    }

    /// A login binding for Rewind continuations, never a local storage namespace.
    /// Read directly at cleanup so a delayed UI reconfiguration cannot admit an old response.
    var listeningAuthorizationID: String? {
        guard let scope = accountScope else { return nil }
        if usesRealAuth {
            guard let identity = ClerkTokenProvider.clerkIdentity() else { return nil }
            return scope + "|session:" + identity.sessionID
        }
        return scope
    }

    var legacyRewindAuthorizationID: String? {
        guard let owner = activeOwnerID else { return nil }
        return listeningAuthorizationID.map { $0 + Self.ownerSuffix(owner) }
    }

    func configurePersonalRewind(_ listening: ListeningModel) {
        let authorizationID = listeningAuthorizationID
        listening.configure(scope: accountScope, client: accountClient(), authorizationID: authorizationID,
            isCurrent: { [weak self] in authorizationID != nil && self?.listeningAuthorizationID == authorizationID },
            canStart: { [weak self] in self?.rewindAvailable == true && self?.aiConsent != false })
    }

    func listeningClient() -> InstantClient? { accountClient()?.owner(activeOwnerID) }

    /// The client for reading one Family's routes (`/family/...`): the active Family by `Impo-Owner`; in Personal no
    /// header, which the server reads as the person's first Family (a super admin may be in several). A change to a
    /// Family always names it (`FamilyModel.run`).
    func familyClient() -> InstantClient? { accountClient()?.owner(activeOwnerID) }

    /// The signed-in account's client without a context header: Personal, and identity routes.
    func accountClient() -> InstantClient? {
        guard accountScope != nil, let url = try? endpoint() else { return nil }
        if usesRealAuth, let id = Clerk.shared.user?.id {
            return InstantClient(baseURL: url, tokenProvider: ClerkTokenProvider(userID: id), session: session)
        }
        return InstantClient(baseURL: url, bearerToken: Self.liveIdentity, session: session)
    }

    private func invalidateOperation() {
        operationID = UUID()
        responseTask?.cancel()
        responseTask = nil
        responseScope = nil
        isLoadingHistory = false
        isThinking = false
        isSending = false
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
    var deliveryRecovery: String? {
        _ = pendingInputsRevision
        guard useLiveBackend else { return nil }
        guard let pending = outgoingObject("instant.pendingLiveInputs"), let accepted = outgoingObject("instant.acceptedLiveInputs") else { return OutgoingStoredJSON.recoveryMessage }
        if pending.values.contains(where: { decodedInput($0) == nil }) || accepted.values.contains(where: { value in
            guard let rows = value as? [Any] else { return true }
            return rows.contains { decodedInput($0) == nil }
        }) { return OutgoingStoredJSON.recoveryMessage }
        return nil
    }
    func reloadSavedMessages() {
        pendingInputsRevision += 1
        if let url = try? endpoint() { startLive(endpoint: url) }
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
        message.spoken = pending.audio != nil
        message.delivery = pending.delivery ?? OutgoingDelivery(scope: scope, clientId: pending.clientID, text: pending.text)
        return message
    }
    private func acceptPending(_ pending: PendingInput, scope: String, messageID: String, submissionID: String?, text: String) {
        guard pendingInputs[scope]?.clientID == pending.clientID else { return }
        var accepted = pending
        accepted.delivery = accepted.delivery ?? OutgoingDelivery(scope: scope, clientId: pending.clientID, text: text)
        accepted.delivery?.text = text
        accepted.delivery?.apply(.receiptAccepted, receiptKey: submissionID ?? messageID, serverMessageId: messageID)
        acceptedInputs[scope] = acceptedInputs[scope, default: []].filter { $0.clientID != pending.clientID && $0.delivery?.serverMessageId != messageID } + [accepted]
        if pendingInputs[scope]?.clientID == pending.clientID {
            if acceptedInputs[scope, default: []].contains(where: { $0.clientID == pending.clientID }) { pendingInputs.removeValue(forKey: scope) }
            else { pendingInputs[scope] = accepted }
        }
    }
    private func rejectPending(_ pending: PendingInput, scope: String, code: String) {
        guard pendingInputs[scope]?.clientID == pending.clientID else { return }
        var rejected = pending
        rejected.delivery = rejected.delivery ?? OutgoingDelivery(scope: scope, clientId: pending.clientID, text: pending.text)
        let attempt = rejected.delivery?.attempt
        rejected.delivery?.apply(.attemptFailed, attempt: attempt, code: code, retryable: false)
        rejected.audio = nil; rejected.audioMimeType = nil
        acceptedInputs[scope, default: []].append(rejected)
        if pendingInputs[scope]?.clientID == pending.clientID { pendingInputs.removeValue(forKey: scope) }
    }

    @discardableResult
    func send(_ raw: String, attachments: [UploadedAttachment] = [], gadget: GadgetMentionTarget? = nil, toAgent: Bool = false) -> Bool {
        var text = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard (!text.isEmpty || !attachments.isEmpty), !isSending else { return false }
        guard deliveryRecovery == nil else { composerNotice = OutgoingStoredJSON.recoveryMessage; return false }
        let target = gadgetMentionsAvailable ? gadget : nil
        if familyChatActive, toAgent, target == nil, !MainChatMentions.mentionsAgent(text) { text = "@\(agentMentionName) " + text }
        let route: MainChatRoute = !familyChatActive ? .agent : target != nil || MainChatMentions.mentionsAgent(text) ? .familyAgent : .members
        guard text.utf16.count <= 32_768, !text.contains("\0") else {
            composerNotice = "Please shorten this message to 32,768 characters or fewer and remove null characters."
            return false
        }
        if useLiveBackend {
            guard listeningScope != nil else {
                composerNotice = "Your account is reconnecting. Keep your message here and try again in a moment."
                return false
            }
            do {
                let url = try endpoint()
                let scope = url.absoluteString + "|" + activeContextTag
                guard pendingInputs[scope] == nil else {
                    composerNotice = "Your last message isn't confirmed yet. Retry it before sending another."
                    return false
                }
                var pending = PendingInput(clientID: UUID().uuidString, text: text,
                    clientContext: MessageClientContext.current())
                pending.attachmentIds = attachments.isEmpty ? nil : attachments.map(\.id)
                pending.attachments = attachments.isEmpty ? nil : attachments
                pending.steer = route == .members ? nil : true
                pending.route = route == .agent ? nil : route
                pending.gadgetTarget = target
                pending.delivery = OutgoingDelivery(scope: scope, clientId: pending.clientID, text: text)
                // Save the retry identity before starting HTTP. Mode changes and
                // process termination must never turn a retry into a new input.
                pendingInputs[scope] = pending
                messages.append(ChatMessage(id: pending.clientID, role: "user", text: text, files: attachments.map(\.deliveredFile), createdAt: ChatDayContext.parse(pending.clientContext?.currentDate)))
                ListeningDiagnostics.shared.record("chat.send_started", ["clientMessageId":pending.clientID])
                startLive(endpoint: url, transmitPending: true)
            } catch {
                composerNotice = "Use a loopback or private local-network server origin, such as http://192.168.1.10:3001, without a path or credentials."
                return false
            }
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
        if selectedScenario == nil {
            selectedScenario = "Something else"
            defaults.set(selectedScenario, forKey: "instant.scenario")
        }
        // A new message ends Auto read's wait for the previous reply (contracts/message-actions.md, Timing).
        ReadAloudPlayer.shared.cancelPendingRetries()
        return true
    }

    /// A user message whose text is still being transcribed on the server.
    var awaitingTranscript: Bool { messages.last?.awaitsTranscript ?? false }

    /// Send a hold-to-talk clip with the files attached before the hold. A "…" bubble stands in
    /// for the words until the server returns its transcript; the server starts the reply from that same text.
    @discardableResult
    func sendVoice(_ clip: VoiceClip, attachments: [UploadedAttachment] = [], toAgent: Bool = false) -> Bool {
        guard !isSending, !awaitingTranscript else { return false }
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
                send(text, attachments: attachments)
            }
            ReadAloudPlayer.shared.cancelPendingRetries()
            return true
        }
        guard listeningScope != nil else {
            composerNotice = "Your account is reconnecting. Try again in a moment."
            return false
        }
        do {
            let url = try endpoint()
            let scope = url.absoluteString + "|" + activeContextTag
            guard deliveryRecovery == nil else { composerNotice = OutgoingStoredJSON.recoveryMessage; return false }
            guard pendingInputs[scope] == nil else {
                composerNotice = "Your last message isn't confirmed yet. Retry it before sending another."
                return false
            }
            let route: MainChatRoute = !familyChatActive ? .agent : toAgent ? .familyAgent : .members
            let pending = PendingInput(clientID: UUID().uuidString, text: "",
                clientContext: MessageClientContext.current(),
                audio: clip.data, audioMimeType: clip.mimeType,
                attachmentIds: attachments.isEmpty ? nil : attachments.map(\.id), attachments: attachments.isEmpty ? nil : attachments,
                steer: route == .members ? nil : true, route: route == .agent ? nil : route)
            pendingInputs[scope] = pending
            var message = ChatMessage(id: pending.clientID, role: "user", text: "", files: attachments.map(\.deliveredFile), createdAt: ChatDayContext.parse(pending.clientContext?.currentDate))
            message.spoken = true
            messages.append(message)
            ListeningDiagnostics.shared.record("chat.voice_send_started", ["clientMessageId":pending.clientID,"bytes":String(clip.data.count)])
            startLive(endpoint: url, transmitPending: true)
        } catch {
            composerNotice = "Use a loopback or private local-network server origin, such as http://192.168.1.10:3001, without a path or credentials."
            return false
        }
        if selectedScenario == nil {
            selectedScenario = "Something else"
            defaults.set(selectedScenario, forKey: "instant.scenario")
        }
        // A new message ends Auto read's wait for the previous reply (contracts/message-actions.md, Timing).
        ReadAloudPlayer.shared.cancelPendingRetries()
        return true
    }

    @discardableResult
    private func startLive(endpoint: URL, following initial: [StoreEffect] = [], transmitPending: Bool = false) -> Task<Void, Never> {
        invalidateOperation()
        let context = LiveContext(operationID: operationID, endpoint: endpoint, identity: activeContextTag)
        responseScope = context.scope
        let api = contextClient(endpoint)
        startDeviceConnection()
        // History synchronization is not a reply. Only a saved outgoing command
        // or an active submission confirmed by history makes the chat busy.
        var admittedFollowing = initial
        if let pending = pendingInputs[context.scope], pending.delivery?.phase == .accepted,
           let messageID = pending.delivery?.serverMessageId {
            if pending.route != .members, let receipt = pending.delivery?.receiptKey { admittedFollowing += conversation.followed(receipt) }
            acceptPending(pending, scope: context.scope, messageID: messageID, submissionID: pending.route == .members ? nil : pending.delivery?.receiptKey, text: pending.delivery?.text ?? pending.text)
        }
        if var pending = pendingInputs[context.scope] {
            var delivery = pending.delivery ?? OutgoingDelivery(scope: context.scope, clientId: pending.clientID, text: pending.text)
            if transmitPending { delivery.apply(.attemptStarted, attempt: delivery.attempt + 1) }
            else { delivery.apply(.restored) }
            pending.delivery = delivery; pendingInputs[context.scope] = pending
        }
        isSending = transmitPending && pendingInputs[context.scope] != nil
        showConversation()
        isThinking = isSending && pendingInputs[context.scope]?.route != .members
        liveSteps = []
        composerNotice = nil
        if connection != nil { connection = .reconnecting }
        isLoadingHistory = true
        let task = Task { [self] in
            defer {
                // Auth restoration can change the account while this read is in flight.
                // A finished task must still release its slot; it cannot strand all later restores.
                if operationID == context.operationID {
                    isThinking = false; isSending = false; isLoadingHistory = false
                    responseTask = nil; responseScope = nil
                }
            }
            var failures = 0
            var following = admittedFollowing
            var sendPending = transmitPending
            while true {
                do {
                    // Each pass may follow a pause; after a switch, this owner's input must not reach the next owner's chat.
                    try check(context)
                    if sendPending, let pending = pendingInputs[context.scope], pending.delivery?.phase == .accepted {
                        if pending.route != .members, let receipt = pending.delivery?.receiptKey { following += conversation.followed(receipt) }
                        sendPending = false; isSending = false
                    }
                    if sendPending, var pending = pendingInputs[context.scope] {
                        if !messages.contains(where: { $0.id == pending.clientID }) {
                            var message = ChatMessage(id: pending.clientID, role: "user", text: pending.text, files: pending.attachments?.map(\.deliveredFile) ?? [], createdAt: ChatDayContext.parse(pending.clientContext?.currentDate))
                            message.spoken = pending.audio != nil
                            messages.append(message)
                        }
                        if pending.route == .members {
                            let saved = if let audio = pending.audio {
                                try await api.sendFamilyVoiceMessage(clientMessageId: pending.clientID, audio: audio,
                                    mimeType: pending.audioMimeType ?? "audio/mp4", attachmentIds: pending.attachmentIds ?? [])
                            } else {
                                try await api.sendFamilyMessage(clientMessageId: pending.clientID, text: pending.text, attachmentIds: pending.attachmentIds ?? [])
                            }
                            acceptPending(pending, scope: context.scope, messageID: saved.messageId, submissionID: nil, text: saved.text)
                            try check(context)
                            ListeningDiagnostics.shared.record("chat.family_message_saved", ["clientMessageId":pending.clientID,"messageId":saved.messageId])
                            isSending = false
                            messages.removeAll { $0.id == pending.clientID }
                            var message = StoreMessage(id: saved.messageId, role: "user", sequence: saved.sequence, text: saved.text,
                                status: "completed", createdAt: pending.clientContext?.currentDate)
                            message.files = pending.attachments?.map(\.deliveredFile) ?? []
                            conversation.restored([message])
                            showConversation()
                            sendPending = false
                            continue
                        }
                        if pending.clientContext != nil && pending.deviceID == nil {
                            let scope = deviceScope(context.endpoint)
                            if let held = HeldDeviceRegistration.usableID(heldDevice, scope: scope, tools: availableDeviceTools) {
                                pending.deviceID = held
                            } else {
                                pending.deviceID = try await registerThisDevice(api, scope: scope)
                                try check(context)
                            }
                            pendingInputs[context.scope] = pending
                        }
                        let receipt: (messageId: String, submissionId: String, text: String)
                        if let audio = pending.audio {
                            // One request: the server transcribes, accepts that text and starts the reply.
                            let voice = try await api.sendVoiceMessage(clientMessageId: pending.clientID, audio: audio,
                                mimeType: pending.audioMimeType ?? "audio/mp4", deviceId: pending.deviceID, clientContext: pending.clientContext,
                                attachmentIds: pending.attachmentIds ?? [], steer: pending.steer ?? false, route: pending.route ?? .agent)
                            receipt = (voice.messageId, voice.submissionId, voice.text)
                        } else {
                            let sent = try await api.sendMessage(clientMessageId: pending.clientID, text: pending.text,
                                deviceId: pending.deviceID, clientContext: pending.clientContext, attachmentIds: pending.attachmentIds ?? [], steer: pending.steer ?? false,
                                gadgetTarget: pending.gadgetTarget, route: pending.route ?? .agent)
                            receipt = (sent.messageId, sent.submissionId, pending.text)
                        }
                        acceptPending(pending, scope: context.scope, messageID: receipt.messageId, submissionID: receipt.submissionId, text: receipt.text)
                        try check(context)
                        ListeningDiagnostics.shared.record("chat.message_accepted", ["clientMessageId":pending.clientID,"submissionId":receipt.submissionId])
                        ownSubmissions.insert(receipt.submissionId)
                        isSending = false
                        messages.removeAll { $0.id == pending.clientID }
                        following = conversation.followed(receipt.submissionId)
                        showConversation()
                    }
                    try await recover(api: api, context: context, following: following)
                    return
                } catch {
                    guard isCurrent(context) else { return }
                    if error is CancellationError || (error as? URLError)?.code == .cancelled { return }
                    if (error as? InstantAPIError)?.statusCode == 404, let pending = pendingInputs[context.scope], pending.route != nil || pending.gadgetTarget != nil {
                        rejectPending(pending, scope: context.scope, code: "target_unavailable")
                        showConversation()
                        if pending.gadgetTarget != nil {
                            composerNotice = "That gadget isn't available to you here. Your message wasn't sent."
                        } else {
                            familyChatOwners.remove(familyChatKey)
                            composerNotice = "The group chat preview isn't available here anymore. Your message wasn't sent."
                        }
                        isSending = false
                        sendPending = false
                        failures = 0
                        continue
                    }
                    if (error as? InstantAPIError)?.code == "empty_transcript", let pending = pendingInputs[context.scope], pending.audio != nil {
                        rejectPending(pending, scope: context.scope, code: "empty_transcript")
                        showConversation()
                        composerNotice = "Didn't catch that. Hold the input field while you speak, then release."
                        isSending = false
                        sendPending = false
                        failures = 0
                        continue
                    }
                    // Resending is safe (the pending input keeps its clientMessageId); a dropped
                    // stream or brief outage reconnects before asking the user to retry.
                    failures += 1
                    if isTransientNetworkError(error), failures <= 3 {
                        ListeningDiagnostics.shared.record("chat.stream_reconnect", ["attempt": String(failures)])
                        connection = .reconnecting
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
                    if sendPending, pendingInputs[context.scope] != nil {
                        // Keep the exact command for Retry, but still restore cached and server
                        // history. A rejected send must not hide the rest of this owner's chat.
                        if var pending = pendingInputs[context.scope] {
                            let attempt = pending.delivery?.attempt
                            pending.delivery?.apply(.attemptFailed, attempt: attempt, code: (error as? InstantAPIError)?.code ?? "unconfirmed", retryable: true)
                            pendingInputs[context.scope] = pending
                        }
                        sendPending = false
                        isSending = false
                        showConversation()
                        failures = 0
                        connection = nil
                        continue
                    }
                    connection = .unreachable
                    return
                }
            }
        }
        responseTask = task
        return task
    }

    /// Shows the stored tail of the conversation at once, reads the newest stored page
    /// again (authors can change) and what this iPhone has not seen, then follows every
    /// reply still running. The store
    /// decides what is shown and which replies to follow (contracts/message-store.md).
    private func recover(api: InstantClient, context: LiveContext, following initial: [StoreEffect] = []) async throws {
        let store = ConversationStore(scope: context.scope)
        var emptyHistoryReads = 0
        var effects = initial
        while true {
            try check(context)
            if conversation.messages.isEmpty { showStoredConversation(store) }
            var fetched: [ConversationMessage] = []
            var replaced = false
            var finishedPages = false
            var after = store.readAfter(conversation)
            for _ in 0..<1000 {
                let read = UUID().uuidString
                conversation.readStarted(read)
                let page: ConversationPage
                do {
                    if let after { page = try await api.conversation(afterSequence: after, usage: debugMode) }
                    else { page = try await api.conversation(beforeSequence: nil, usage: debugMode) }
                }
                catch {
                    // A read that a switch or sign-out cancelled is not a failure of the chat shown now.
                    if isCurrent(context) { conversation.readFailed(read) }
                    throw error
                }
                try check(context)
                if let known = store.conversationId, known != page.conversationId {
                    // The account's conversation was replaced; what this iPhone stored is another conversation's.
                    store.reset()
                    conversation = MessageStore()
                    showConversation()
                    replaced = true
                    break
                }
                store.conversationId = page.conversationId
                store.store(page)
                fetched.append(contentsOf: page.messages)
                effects += conversation.pageRead(read, messages: page.messages.map(StoreMessage.init), activeSubmissions: page.activeSubmissions)
                if after == nil {
                    // The first read is the newest page; its hasMore points backward.
                    if !page.hasMore { store.reachedStart = true }
                    hasOlderMessages = page.hasMore
                    finishedPages = true
                    break
                }
                if !page.hasMore { finishedPages = true; break }
                guard page.nextAfterSequence > after! else { throw InstantClientError.invalidResponse }
                after = page.nextAfterSequence
            }
            if replaced { continue }
            guard finishedPages else { throw InstantClientError.invalidResponse }
            showConversation()
            // Every history read can change what is unread on this and other devices.
            background { await $0.readState.refresh() }
            if !conversation.working, !messages.contains(where: \.hasContent),
               fetched.contains(where: { $0.role == "assistant" && $0.status == "completed" }) {
                // Provider history may lag the completed projection. An empty new
                // conversation and a card-only reply do not need this retry.
                emptyHistoryReads += 1
                if emptyHistoryReads <= 3 {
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
            guard !follow.isEmpty else { return }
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
        let cached = store.latest()
        conversation.restored(cached.map(StoreMessage.init))
        showConversation()
        if let first = cached.first { hasOlderMessages = !store.reachedStart || !store.before(first.sequence, limit: 1).isEmpty }
    }
    /// What Main Chat draws now (`MainChatState`).
    var visibleChatMessages: [ChatMessage] {
        let photo = activeOwnerID == nil ? photoLife.outgoingMessage.map { [$0] } ?? [] : []
        return ChatDeliveryProjection.project(messages, local: photo)
    }
    var mainChatState: MainChatState {
        MainChatState.of(live: useLiveBackend, scopeKnown: listeningScope != nil, hasMessages: !visibleChatMessages.isEmpty,
                         hasOlder: hasOlderMessages, loadingHistory: isLoadingHistory,
                         readEmpty: emptyHistoryScope != nil && emptyHistoryScope == conversationScope)
    }

    private func showConversation() {
        // A message the store did not change keeps its converted value, so a delta changes one element (docs/ios-rendering.md rule 5).
        var converted: [String: (source: StoreMessage, message: ChatMessage)] = [:]
        let stored = conversation.messages.map { source in
            let message = shownMessages[source.id].flatMap { $0.source == source ? $0.message : nil } ?? ChatMessage(source)
            converted[source.id] = (source, message)
            return message
        }
        shownMessages = converted
        let scope = (try? endpoint()).map { $0.absoluteString + "|" + activeContextTag } ?? ""
        var local = acceptedInputs[scope, default: []].map { localMessage($0, scope: scope) }
        if let pending = pendingInputs[scope] { local.append(localMessage(pending, scope: scope)) }
        messages = ChatDeliveryProjection.project(stored.filter(\.isListed), local: local)
        let complete = Set(stored.filter { canonical in canonical.role == "user" && local.contains { item in
            item.delivery?.phase == .accepted && item.delivery?.matches(.init(scope: item.delivery!.scope, id: canonical.id, role: canonical.role, clientId: canonical.clientMessageId)) == true
                && (item.text.isEmpty || !canonical.text.isEmpty) && item.files.allSatisfy { file in canonical.files.contains { $0.id == file.id } }
        } }.map(\.id))
        if !complete.isEmpty {
            acceptedInputs[scope] = acceptedInputs[scope, default: []].filter { !complete.contains($0.delivery?.serverMessageId ?? "") }
            if let pending = pendingInputs[scope], pending.delivery?.phase == .accepted, complete.contains(pending.delivery?.serverMessageId ?? "") { pendingInputs.removeValue(forKey: scope) }
        }
        isThinking = isSending || conversation.working
        activeSubmission = conversation.active.sorted().first
    }

    /// Loads the page before the oldest visible message, from this iPhone when
    /// it has it and from the server otherwise.
    func loadOlderMessages() {
        guard useLiveBackend, hasOlderMessages, !isLoadingOlder, let endpoint = try? endpoint(),
              let oldest = messages.compactMap(\.sequence).min() else { return }
        let scope = endpoint.absoluteString + "|" + activeContextTag
        let store = ConversationStore(scope: scope)
        let api = contextClient(endpoint)
        let read = UUID().uuidString
        conversation.readStarted(read)
        isLoadingOlder = true
        background { [self] _ in
            defer { isLoadingOlder = false }
            var older = store.before(oldest)
            let fromStore = !older.isEmpty
            if older.count < ConversationStore.pageSize, !store.reachedStart {
                do {
                    let page = try await api.conversation(beforeSequence: older.first?.sequence ?? oldest, usage: debugMode)
                    store.store(page)
                    if !page.hasMore { store.reachedStart = true }
                    older = page.messages + older
                } catch {
                    if older.isEmpty { conversation.olderRead(read, messages: []); return }
                }
            }
            guard scope == endpoint.absoluteString + "|" + activeContextTag, useLiveBackend else { return }
            conversation.olderRead(read, messages: older.map(StoreMessage.init))
            showConversation()
            let first = messages.compactMap(\.sequence).min() ?? oldest
            hasOlderMessages = !store.reachedStart || !store.before(first, limit: 1).isEmpty
            if fromStore { refreshAuthors(below: oldest, store: store, api: api, scope: scope) }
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
            showConversation()
        }
    }

    /// Follows one reply. A stream that breaks is reported to the store, which asks for a
    /// fresh read; only cancelling this operation ends the recovery.
    private func consume(api: InstantClient, submissionID: String, context: LiveContext) async throws -> [StoreEffect] {
        conversation.streamOpened(submissionID)
        let effects: [StoreEffect]
        do {
            for try await state in api.stream(submissionId: submissionID) {
                try check(context)
                deviceToolStatus = state.status == "waiting_device" ? "Waiting for your iPhone to read the requested data…" : nil
                liveSteps = state.done ? [] : state.steps
                conversation.streamUpdated(submissionID, now: Date().formatted(.iso8601), snapshot: StreamSnapshot(state))
                connection = Self.connection(conversation.connection)
                showConversation()
                if !startedReplies.contains(submissionID), let last = messages.last, last.role != "user", !last.text.isEmpty {
                    startedReplies.insert(submissionID); replyStarted = UUID()
                }
                // A failed or stopped reply shows its line once history is re-read after the stream.
                if state.done {
                    let own = ownSubmissions.remove(submissionID) != nil
                    if state.status != "cancelled" {
                        let failed = state.status == "failed" || !state.errors.isEmpty
                        replyEnded = ReplyEnd(failed: failed, autoRead: AutoRead.readable(own: own, messageID: state.messageId,
                            status: state.status, failed: failed, aborted: state.aborted, text: state.text))
                    }
                }
            }
            try check(context)
            effects = conversation.streamEnded(submissionID, outcome: .finished)
        } catch {
            let cancelled = error is CancellationError || (error as? URLError)?.code == .cancelled || !isCurrent(context)
            effects = conversation.streamEnded(submissionID, outcome: cancelled ? .aborted : .broken)
            if cancelled { throw error }
            ListeningDiagnostics.shared.error("chat.stream_broken", error, ["submissionId": submissionID])
            connection = Self.connection(conversation.connection)
        }
        liveSteps = []
        deviceToolStatus = nil
        showConversation()
        return effects
    }

    /// Resends an unconfirmed message under its durable clientMessageId, or
    /// re-reads history after a lost connection. It never creates new input.
    func retry() {
        guard useLiveBackend, !isSending else { return }
        ListeningDiagnostics.shared.record("chat.retry", ["reason":"recover_existing_attempt"])
        do { startLive(endpoint: try endpoint(), transmitPending: hasPendingChatInput) }
        catch { composerNotice = "Use a loopback or private local-network server origin, such as http://192.168.1.10:3001, without a path or credentials." }
    }

    func restoreConversation() async {
        isForeground = true
        configureConnectors()
        connectors.resume()
        deviceData.refreshAuthorizationStatus()
        guard useLiveBackend, let scope = listeningScope else { return }
        if responseScope != nil && responseScope != scope { invalidateOperation() }
        startDeviceConnection()
        // Cold-launch and foreground callbacks can overlap. Join the current
        // operation without mistaking an idle history read for model activity.
        if let responseTask {
            await responseTask.value
            return
        }
        do {
            let task = startLive(endpoint: try endpoint())
            await task.value
        } catch { composerNotice = "Use a loopback or private local-network server origin, such as http://192.168.1.10:3001, without a path or credentials." }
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
        guard accountScope == owner, isForeground, !isSending, !hasPendingChatInput else { return }
        do { startLive(endpoint: try endpoint()) }
        catch { /* Foreground restoration will retry the history read. */ }
    }

    func suspendStream() {
        isForeground = false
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
        messages = []; conversation = MessageStore()
        if useLiveBackend { Task { await restoreConversation() } }
        else { loadDemoMessages() }
        persistProfile()
    }

    private func configureConnectors() {
        connectors.configure(endpoint: listeningScope != nil ? (try? endpoint()) : nil, identityTag: activeContextTag, tokenProvider: activeTokenProvider, ownerID: activeOwnerID)
        deviceRecoveries.configure(scope: listeningScope, client: listeningClient())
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
        guard isForeground, preparingDeviceRecoveryID == nil, !isSending, !hasPendingChatInput,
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
            let following = conversation.followed(continuation.submissionId)
            showConversation()
            startLive(endpoint: url, following: following)
        } catch {
            guard listeningScope == owner, !Task.isCancelled else { return }
            deviceRecoveries.report(error, for: recovery.id)
        }
    }

    func refreshConnectors() {
        configureConnectors()
        if isForeground { connectors.reload() }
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
        let id = UUID()
        backgroundWork[id] = Task { [weak self] in
            if let self { await work(self) }
            self?.backgroundWork[id] = nil
        }
    }

    /// Stops the conversation and the device connection, then cancels and awaits everything this
    /// model started that uses its session, so whoever owns the session can close it.
    func drain() async {
        let operations = [responseTask, deviceTask].compactMap { $0 }
        suspendStream()
        for operation in operations { await operation.value }
        while let work = backgroundWork.first {
            work.value.cancel()
            await work.value.value
            backgroundWork[work.key] = nil
        }
    }

    private func stopDeviceConnection() {
        deviceOperationID = UUID()
        deviceWake?.finish(); deviceWake = nil
        deviceTask?.cancel()
        deviceTask = nil
        deviceToolStatus = nil
    }

    private func startDeviceConnection() {
        // The connection reads pending tool calls once and then on each notice: the notice handler must exist.
        if useLiveBackend { registerSync() }
        guard useLiveBackend, listeningScope != nil, isForeground, deviceTask == nil, let url = try? endpoint() else { return }
        let token = deviceOperationID
        let identity = activeIdentityTag
        let api = InstantClient(baseURL: url, tokenProvider: activeTokenProvider, session: session)
        deviceConnectionStatus = "Connecting your iPhone…"
        // Pending tool calls are read once per connection and then on each `deviceInvocations` notice.
        let (wakes, wake) = AsyncStream.makeStream(of: Void.self, bufferingPolicy: .bufferingNewest(1))
        deviceWake = wake
        if !photoToolsWatched { photoToolsWatched = true; watchPhotoTools() }
        deviceTask = Task { [self] in
            var wakeups = wakes.makeAsyncIterator()
            // A failing server or session is retried after 1, 2, 4 … 30 s, as the event stream reconnects.
            var backoff = SyncBackoff()
            while !Task.isCancelled && deviceOperationID == token && useLiveBackend {
                do {
                    advertisedPhotoTools = photoToolsReady
                    let deviceID = try await registerThisDevice(api, scope: url.absoluteString + "|" + identity)
                    try Task.checkCancellation()
                    guard deviceOperationID == token else { return }
                    deviceRecoveries.registered(deviceID: deviceID, scope: url.absoluteString + "|" + identity)
                    sync.deviceID = deviceID
                    let scope = url.absoluteString + "|" + identity + "|" + deviceID
                    let hash = SHA256.hash(data: Data(scope.utf8)).map { String(format: "%02x", $0) }.joined()
                    let directory = try FileManager.default.url(for: .applicationSupportDirectory, in: .userDomainMask, appropriateFor: nil, create: true)
                    let runner = try DeviceToolRunner(transport: api, deviceID: deviceID,
                        receiptFile: directory.appendingPathComponent("DeviceReceipts/\(hash).json"),
                        nonRepeatableTools: ["impo_create_reminder"], volatileTools: Set(PhotoDeviceTools.names))
                    deviceConnectionStatus = "iPhone connected · data is read only when you ask."
                    while !Task.isCancelled && deviceOperationID == token && useLiveBackend {
                        RewindEnergyMonitor.shared.count("devicePolls")
                        try await runner.poll(isEnabled: { [self] invocation in
                            await deviceToolAllowed(invocation, operation: token)
                        }) { [self] invocation in
                            try await executeDeviceInvocation(invocation, operation: token)
                        }
                        backoff.reset()
                        guard await wakeups.next() != nil else { return }
                    }
                } catch {
                    guard !Task.isCancelled, deviceOperationID == token else { return }
                    deviceConnectionStatus = "iPhone connection paused. Reconnecting…"
                    try? await Task.sleep(for: .seconds(backoff.next()))
                }
            }
        }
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
        case "impo_list_calendar_events": "Reading your calendar…"
        case "impo_list_reminders": "Reading your reminders…"
        case "impo_create_reminder": "Adding a reminder…"
        case "impo_search_contacts": "Looking up your contacts…"
        case "impo_get_current_location": "Finding where you are…"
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
            if text.contains("通讯录") || text.contains("短信") { return "现在是 Demo 模式，还没有读取你的通讯录，也不会发送短信。你可以先体验聊天、日程和任务的流程。" }
            return "我可以帮你梳理想法、安排一天，或者一起做个计划。这里先用示例回复体验流程。你想先从哪件事开始？"
        }
        if lower.contains("schedule") || lower.contains("calendar") { return "Let's make a little room in your day. In the demo calendar, you have a design catch-up at 10:30 and a free afternoon. What would you like to make time for?" }
        if lower.contains("work") || lower.contains("project") { return "Let's start with what matters most. What's one thing you'd like to move forward today? We can break it into a few small steps." }
        if lower.contains("health") { return "A gentler routine is a good place to start. Would you like to plan time for a walk, a workout, or a little more rest?" }
        if lower.contains("travel") { return "Somewhere new, or somewhere familiar? Tell me where you're thinking of going and we'll sketch out a plan." }
        if lower.contains("something else") { return "Sure, what's on your mind?" }
        if lower.contains("hello") || lower == "hi" { return "Hey! How's your day going?" }
        return "I'm here. We can turn that into a plan, start a conversation, or just talk it through. What would feel most helpful?"
    }
}

/// Failures worth reconnecting automatically: network drops, a stream cut off before its
/// finish, and gateway/unavailable responses. Anything else is reported to the user.
enum VoiceTranscriptionError: LocalizedError {
    case needsServer
    var errorDescription: String? { "Voice input needs the Impo server. Type your message instead." }
}

func isTransientNetworkError(_ error: any Error) -> Bool {
    if let url = error as? URLError { return url.code != .cancelled }
    if let stream = error as? StreamProtocolError { return stream == .incompleteStream }
    if let api = error as? InstantAPIError { return [502, 503, 504].contains(api.statusCode) }
    return false
}
