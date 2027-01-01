import ClerkKit
import Foundation
import InstantClient

struct GroupCreationDraft {
    var scene = CircleScene.blank
    var typedName = "" {
        didSet { if typedName.count > FamilyRules.nameLimit { typedName = String(typedName.prefix(FamilyRules.nameLimit)) } }
    }
    var suggested: FamilyPerson?
    var people: Set<String> = []
    var contact = ""
    var region = PhoneNumbers.defaultRegion()
    var created: Family?
    var invited: [InviteOutcome] = []
    let requestID = UUID().uuidString.lowercased()

    var usesSceneName: Bool { typedName.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }
    var name: String? { usesSceneName ? scene.name : FamilyRules.validName(typedName) }

    @MainActor func choices(using app: AppModel) -> [KnownPerson] {
        var known = app.family.knownPeople.filter { app.canStartCircle(with: .person($0.person)) }
        if let suggested, app.canStartCircle(with: .person(suggested)) {
            let first = known.first { $0.id == suggested.userId } ?? KnownPerson(person: suggested, groups: [])
            known.removeAll { $0.id == suggested.userId }
            known.insert(first, at: 0)
        }
        return known
    }

    @MainActor func selection(using app: AppModel) -> (people: [InviteCandidate], error: String?) {
        if !invited.isEmpty { return (invited.map(\.candidate), nil) }
        var recipients = choices(using: app).filter { people.contains($0.id) }.map(InviteCandidate.known)
        guard !contact.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return (recipients, nil) }
        guard let typed = PersonInviteInput.parse(contact, region: region) else {
            return ([], String(localized: "Enter a valid email address or phone number."))
        }
        guard app.canStartCircle(with: typed) else { return ([], Self.cannotInviteSelf) }
        switch typed {
        case .email(let email): recipients.append(.typed(.email(email)))
        case .phone(let phone): recipients.append(.typed(.phone(phone)))
        case .person: break
        }
        return (recipients, nil)
    }

    static var inviteRequired: String { String(localized: "Invite at least one other person to create a Circle.") }
    static var cannotInviteSelf: String { String(localized: "You can’t invite yourself.") }
}

enum GroupWorkAccess: Equatable, LocalizedError {
    case available, inviteRequired

    init(role: String?, activeCount: Int?) {
        if role == "owner", let activeCount, activeCount < 2 { self = .inviteRequired }
        else { self = .available }
    }

    init(role: String, members: [FamilyMember]) {
        self.init(role: role, activeCount: members.filter { $0.status == "active" }.count)
    }

    var allowsWork: Bool { self == .available }
    var invitesFirstMember: Bool { self == .inviteRequired }

    var errorDescription: String? {
        switch self {
        case .available: nil
        case .inviteRequired: String(localized: "Invite someone to start chatting.")
        }
    }
}

struct GroupPermissions {
    let inGroup: Bool
    let role: String?

    var editsAgent: Bool { !inGroup || role == "owner" || role == "admin" }

    func editsOwnItem(_ author: FamilyAuthor?) -> Bool { !inGroup || author?.isSelf == true }
    func managesItem(_ author: FamilyAuthor?) -> Bool { editsAgent || editsOwnItem(author) }

    static func refusal(_ error: any Error, fallback: String) -> String {
        guard let api = error as? InstantAPIError, api.statusCode == 403,
              ["family_owner_only", "author_only"].contains(api.code), !api.message.isEmpty else { return fallback }
        return api.message
    }
}

extension AppModel {
    func canStartCircle(with contact: FamilyInviteContact) -> Bool {
        switch contact {
        case .person(let person):
            return !person.isSelf && !person.userId.isEmpty && person.userId.lowercased() != accountId?.lowercased()
        case .email(let address):
            guard usesRealAuth, ClerkConfig.isConfigured, let user = Clerk.shared.user else { return true }
            return !user.emailAddresses.contains { $0.emailAddress.caseInsensitiveCompare(address) == .orderedSame }
        case .phone(let number):
            guard usesRealAuth, ClerkConfig.isConfigured, let user = Clerk.shared.user else { return true }
            return !user.phoneNumbers.contains { $0.phoneNumber == number }
        }
    }

    var groupPermissions: GroupPermissions {
        let owner = activeOwnerID
        let role = family.openFamily(owner)?.role
            ?? family.familyContexts.first { $0.ownerId.lowercased() == owner?.lowercased() }?.role
            ?? owner.flatMap { accountSpaces?.looks[SpaceLookRules.key($0)]?.role }
        return GroupPermissions(inGroup: owner != nil, role: role)
    }

    var groupOwnerName: String? {
        family.openFamily(activeOwnerID)?.owner.name
    }

    var ownedGroupID: String? {
        family.familyContexts.first { $0.role == "owner" }?.ownerId
            ?? (family.family?.isFamilyOwner == true ? family.family?.id : nil)
            ?? (family.contextsLoaded ? nil : accountSpaces?.families.first { accountSpaces?.looks[SpaceLookRules.key($0)]?.role == "owner" })
    }
}

/// The person's Family, its members, their invites and the contexts to switch to (contracts/family.md).
@MainActor @Observable
final class FamilyModel {
    private(set) var contexts: [OwnerContext] = []
    private(set) var contextsLoaded = false
    private(set) var family: Family?
    let locationReporter = FamilyLocationReporter()
    enum LocationError: Equatable { case permission, save(String) }
    private(set) var locationError: LocationError?
    /// Shares this person's recent photos with their Family while they have it on (contracts/family-everyday.md, Shared photos).
    let library = FamilyLibrarySharer()
    private(set) var canCreate = true
    var createRequested = false
    var createWith: FamilyPerson?
    var newCircle: Family?
    private(set) var members: [FamilyMember] = []
    private(set) var membersLoaded = false
    private(set) var memberError: String?
    private(set) var pendingInvites: [FamilyMember] = []
    private(set) var invites: [FamilyInvite] = []
    private(set) var knownPeople: [KnownPerson] = []
    @ObservationIgnored private var knownPeopleScope: String?
    private(set) var loaded = false
    private(set) var loading = false
    /// A failed read; the screen keeps what it had and offers Try again.
    var loadError: String? { groupError ?? accountError }
    private var groupError: String?
    private(set) var accountError: String?
    /// The action running now ("create", "rename", "invite", "leave", "dissolve", a member or invite id).
    private(set) var busy: String?
    /// The last action's failure, shown where the action was taken.
    var actionError: String?
    /// After create or accept: the Family the person may switch to now. Creating never switches by itself.
    var offeredSwitch: OwnerContext?
    @ObservationIgnored private var revision = 0
    @ObservationIgnored private let accountRefresh = SharedRefresh<Void>()
    @ObservationIgnored private let groupRefresh = SharedRefresh<Int?>()
    @ObservationIgnored private var groupBackoff = ReadBackoff()
    @ObservationIgnored private var groupOpenedFor: String?
    @ObservationIgnored private var accountRead: (scope: String, date: Date)?
    @ObservationIgnored private var accountInvalidation = 0

    var familyContext: OwnerContext? { FamilyRules.familyContext(contexts) }
    var familyContexts: [OwnerContext] { FamilyRules.familyContexts(contexts) }
    func readIsOpen(_ activeOwner: String?) -> Bool {
        loaded && (activeOwner == nil || family == nil || family?.id.lowercased() == activeOwner?.lowercased())
    }
    /// The open Family as read, or nil until it is (never the Family read before a switch).
    func openFamily(_ activeOwner: String?) -> Family? {
        guard let activeOwner, let family, family.id.lowercased() == activeOwner.lowercased() else { return nil }
        return family
    }

    func workAccess(for owner: String?, kept: SpaceLook? = nil) -> GroupWorkAccess {
        guard let owner else { return .available }
        if let group = openFamily(owner) {
            if membersLoaded { return GroupWorkAccess(role: group.role, members: members) }
            return GroupWorkAccess(role: group.role, activeCount: group.members)
        }
        let role = familyContexts.first { $0.ownerId.lowercased() == owner.lowercased() }?.role ?? kept?.role
        return GroupWorkAccess(role: role, activeCount: kept?.people?.count ?? kept?.memberCount)
    }

    func reset() {
        revision += 1
        contexts = []; contextsLoaded = false; family = nil; canCreate = true; members = []; pendingInvites = []; invites = []
        invalidateReads()
        loaded = false; groupError = nil; memberError = nil; membersLoaded = false
        accountError = nil; busy = nil; actionError = nil; offeredSwitch = nil
        createRequested = false; newCircle = nil; locationError = nil
        knownPeople = []; knownPeopleScope = nil
    }

    func admitted(_ group: Family) {
        revision += 1
        invalidateReads()
        groupError = nil; accountError = nil
        guard contextsLoaded else { return }
        if let index = contexts.firstIndex(where: { $0.ownerId.lowercased() == group.id.lowercased() }) {
            let previous = contexts[index]
            let known = OwnerContext(ownerId: group.id, kind: "family", name: group.name, role: group.role,
                                     lastActivityAt: previous.lastActivityAt, lastMessage: previous.lastMessage, picture: group.picture,
                                     boosted: group.boosted)
            if previous != known { contexts[index] = known }
        } else {
            contexts.append(OwnerContext(ownerId: group.id, kind: "family", name: group.name, role: group.role, picture: group.picture,
                                         boosted: group.boosted))
        }
    }

    func refresh(using app: AppModel) async {
        guard app.familyEnabled else { reset(); return }
        async let account: Void = refreshAccount(using: app)
        async let group: Void = refreshGroup(using: app)
        _ = await (account, group)
    }

    func refreshAccount(using app: AppModel, ifStale: Bool = false, invalidated: Bool = false) async {
        guard app.familyEnabled, let scope = app.accountScope, let login = app.listeningAuthorizationID,
              let api = app.accountClient() else { return }
        if ifStale, accountRead?.scope == scope, let date = accountRead?.date, Date().timeIntervalSince(date) < 60 { return }
        if invalidated { accountInvalidation += 1 }
        try? await accountRefresh.run(login + "|" + scope) {
            var read: Int
            repeat {
                read = self.accountInvalidation
                await self.readAccount(app: app, api: api, scope: scope, login: login)
            } while !Task.isCancelled && read != self.accountInvalidation
        }
    }

    private func readAccount(app: AppModel, api: InstantClient, scope: String, login: String) async {
        guard app.accountScope == scope, app.listeningAuthorizationID == login else { return }
        do {
            async let contexts = api.contexts()
            async let invites = api.familyInvites()
            let (listed, incoming) = try await (contexts, invites)
            guard !Task.isCancelled, app.accountScope == scope, app.listeningAuthorizationID == login else { return }
            self.contexts = listed; self.invites = incoming; self.contextsLoaded = true
            self.accountRead = (scope, .now)
            self.accountError = nil
            if let owner = app.activeOwnerID, FamilyRules.restoredOwner(saved: owner, contexts: listed) == nil {
                app.contextUnavailable()
            }
            app.keepFamilyLooks()
        } catch {
            guard !Task.isCancelled, app.accountScope == scope, app.listeningAuthorizationID == login else { return }
            self.accountError = FamilyText.message(for: error, fallback: String(localized: "Couldn't load your group. Please try again."))
        }
    }

    func refreshGroup(using app: AppModel, automatic: Bool = false, fromNotice: Bool = false) async {
        guard app.familyEnabled, let scope = app.listeningScope, let login = app.listeningAuthorizationID,
              let api = app.familyClient() else { return }
        let binding = login + "|" + scope
        if automatic {
            guard app.isFamilyContext else { return }
            if !fromNotice {
                guard groupOpenedFor != binding else { return }
                groupOpenedFor = binding
            }
            while let deadline = groupBackoff.deadline(for: scope) {
                guard fromNotice else { return }
                do { try await Task.sleep(until: deadline) } catch { return }
                guard app.listeningScope == scope, app.listeningAuthorizationID == login,
                      !app.sync.hasApplied(SyncResource.family, through: app.sync.version) else { return }
            }
        }
        let noticeVersion = fromNotice ? app.sync.version : nil
        let applied = try? await groupRefresh.run(binding) { await self.readGroup(app: app, api: api, scope: scope, login: login) }
        if let noticeVersion, let applied, applied < noticeVersion, app.listeningScope == scope,
           app.listeningAuthorizationID == login, !app.sync.hasApplied(SyncResource.family, through: noticeVersion) {
            _ = try? await groupRefresh.run(binding) { await self.readGroup(app: app, api: api, scope: scope, login: login) }
        }
    }

    private func readGroup(app: AppModel, api: InstantClient, scope: String, login: String) async -> Int? {
        let token = self.revision
        let current = { !Task.isCancelled && self.revision == token && app.listeningScope == scope && app.listeningAuthorizationID == login }
        self.loading = true
        defer { if current() { self.loading = false } }
        do {
            let (state, groupVersion) = try await DataVersion.read { try await api.familyState() }
            var roster: [FamilyMember]? = []
            var memberError: String?
            var version = groupVersion
            if state.family != nil {
                guard current() else { return nil }
                do {
                    let (members, memberVersion) = try await DataVersion.read { try await api.familyMembers() }
                    roster = members
                    if let memberVersion { version = min(groupVersion ?? memberVersion, memberVersion) }
                } catch {
                    guard current(), !(error is CancellationError) else { return nil }
                    if let failure = error as? InstantAPIError, failure.statusCode == 404, failure.code == "not_found" {
                        await app.refreshProfile()
                        guard current(), app.familyEnabled else { return nil }
                    }
                    roster = nil
                    memberError = FamilyText.message(for: error, fallback: String(localized: "Couldn't load group members. Please try again."))
                }
            }
            guard current() else { return nil }
            let family = state.family
            let sameGroup = self.family?.id.lowercased() == family?.id.lowercased()
            let previousMembers = Set(self.members.filter { $0.status == "active" }.map(\.id))
            let joined = family?.isFamilyOwner == true && sameGroup && membersLoaded
                && roster?.contains { $0.status == "active" && $0.role != "owner" && !previousMembers.contains($0.id) } == true
            if !sameGroup {
                self.locationError = nil
                self.members = []; self.pendingInvites = []; self.membersLoaded = false
            }
            self.family = family; self.canCreate = state.canCreate; self.memberError = memberError
            if let roster {
                self.members = roster.filter { !$0.isPending }
                self.pendingInvites = roster.filter(\.isPending)
                self.membersLoaded = family != nil
            }
            if !FamilyRules.canInvite(family) { self.pendingInvites = [] }
            if let family, let index = self.contexts.firstIndex(where: { $0.ownerId.lowercased() == family.id.lowercased() }),
               self.contexts[index].role != family.role || self.contexts[index].boosted != family.boosted {
                let context = self.contexts[index]
                self.contexts[index] = OwnerContext(ownerId: context.ownerId, kind: context.kind, name: context.name, role: family.role,
                                                    lastActivityAt: context.lastActivityAt, lastMessage: context.lastMessage, picture: context.picture,
                                                    boosted: family.boosted)
            }
            self.loaded = true; self.groupError = nil
            if memberError != nil {
                self.groupBackoff.failed(scope)
                app.keepFamilyLooks()
                return nil
            }
            self.groupBackoff.succeeded(scope)
            app.sync.applied(SyncResource.family, version: version)
            if joined, let family { app.appReview.completed(.group(family.id)) }
            app.keepFamilyLooks()
            return version
        } catch {
            guard current(), !(error is CancellationError) else { return nil }
            self.groupBackoff.failed(scope)
            if let api = error as? InstantAPIError, api.statusCode == 404, api.code == "not_found" {
                await app.refreshProfile()
                if !current() || !app.familyEnabled { return nil }
            }
            self.groupError = FamilyText.message(for: error, fallback: String(localized: "Couldn't load your group. Please try again."))
            return nil
        }
    }

    func prepareGroupRead() {
        groupRefresh.cancelAll()
        groupOpenedFor = nil
        groupError = nil
        memberError = nil
        loading = false
    }

    private func invalidateReads() {
        accountRefresh.cancelAll()
        groupRefresh.cancelAll()
        groupOpenedFor = nil
        accountRead = nil
        loading = false
    }

    // MARK: Actions. Each returns whether it succeeded; a failure is in `actionError`.

    @discardableResult func create(name raw: String, inviting contact: FamilyInviteContact,
                                   template: FamilyCreateInput.Template? = nil, using app: AppModel,
                                   onCreated: ((FamilyCreation) -> Void)? = nil) async -> Bool {
        guard let name = FamilyRules.validName(raw) else { actionError = FamilyText.invalidName; return false }
        guard app.canStartCircle(with: contact) else { actionError = GroupCreationDraft.cannotInviteSelf; return false }
        let input = FamilyCreateInput(name: name, initialInvite: contact, template: template)
        let login = app.listeningAuthorizationID
        var created: FamilyCreation?
        let succeeded = await run("create", app, inFamily: false, refreshAfter: false) { api in
            let result = try await api.createFamily(input)
            guard app.listeningAuthorizationID == login else { throw CancellationError() }
            created = result
            let family = result.family
            self.createRequested = false
            self.offeredSwitch = OwnerContext(ownerId: family.id, kind: "family", name: family.name, role: family.role)
        }
        guard succeeded, app.listeningAuthorizationID == login, let created else { return false }
        app.rememberAdmittedGroup(created.family)
        onCreated?(created)
        app.background { app in
            guard app.listeningAuthorizationID == login else { return }
            await app.family.refresh(using: app)
        }
        return true
    }

    @discardableResult func rename(_ raw: String, using app: AppModel, owner requestedOwner: String? = nil) async -> Bool {
        guard let owner = requestedOwner ?? family?.id ?? app.activeOwnerID,
              app.canRenameGroup(owner), let login = app.listeningAuthorizationID else { return false }
        guard let name = FamilyRules.validName(raw) else { actionError = FamilyText.invalidName; return false }
        return await run("rename", app, inFamily: true, owner: owner) { api in
            let renamed = try await api.renameFamily(name: name)
            guard app.listeningAuthorizationID == login else { throw CancellationError() }
            app.keepGroupName(renamed)
            if self.family?.id == renamed.id { self.family = renamed }
            if let index = self.contexts.firstIndex(where: { $0.ownerId == renamed.id }) {
                let previous = self.contexts[index]
                self.contexts[index] = OwnerContext(ownerId: previous.ownerId, kind: previous.kind, name: renamed.name,
                                                    role: previous.role, lastActivityAt: previous.lastActivityAt, picture: renamed.picture,
                                                    boosted: renamed.boosted)
            }
        }
    }

    @discardableResult func setPicture(_ picture: GroupPicture?, using app: AppModel, owner requestedOwner: String? = nil) async -> Bool {
        guard let owner = requestedOwner ?? family?.id ?? app.activeOwnerID,
              app.canRenameGroup(owner), let login = app.listeningAuthorizationID else { return false }
        return await run("picture", app, inFamily: true, owner: owner) { api in
            let changed = try await api.setGroupPicture(picture)
            guard app.listeningAuthorizationID == login else { throw CancellationError() }
            self.applied(changed, using: app)
        }
    }

    func setUp(_ input: GroupSetupInput, owner: String, using app: AppModel) async -> GroupSetupResult? {
        guard let login = app.listeningAuthorizationID else { return nil }
        var result: GroupSetupResult?
        _ = await run("setup", app, inFamily: true, owner: owner) { api in
            let done = try await api.setUpGroup(input)
            guard app.listeningAuthorizationID == login else { throw CancellationError() }
            result = done
            self.applied(done.family, using: app)
        }
        return result
    }

    func use(_ scene: CircleScene, replacing previous: CircleScene?, name: String?, requestID: String,
             owner: String, using app: AppModel) async -> Bool {
        guard let login = app.listeningAuthorizationID else { return false }
        return await run("setup", app, inFamily: true, owner: owner) { api in
            let personality = try await previous == nil ? "" : (api.profile().customInstructions ?? "")
            let isOurs = CircleScene.isRole(personality)
            var changed: Family
            var template = scene.template
            if template == nil, scene.role == nil { template = try await api.groupTemplates().first { $0.id == scene.id } }
            if let template {
                changed = try await api.setUpGroup(GroupSetupInput(
                    clientRequestId: requestID, template: template.id, personality: true, skills: template.skills.map(\.id), schedules: [],
                    picture: .some(scene.picture), name: name, timeZone: TimeZone.current.identifier)).family
                if isOurs { _ = try await api.updateProfile(customInstructions: "") }
            } else {
                if let role = scene.role, previous != nil || scene != .blank, personality.isEmpty || isOurs {
                    _ = try await api.updateProfile(customInstructions: role)
                }
                changed = try await api.setGroupPicture(scene.picture)
                if let name { changed = try await api.renameFamily(name: name) }
            }
            guard app.listeningAuthorizationID == login else { throw CancellationError() }
            self.applied(changed, using: app)
        }
    }

    private func applied(_ changed: Family, using app: AppModel) {
        app.keepGroupName(changed)
        if self.family?.id == changed.id { self.family = changed }
        if let index = self.contexts.firstIndex(where: { $0.ownerId == changed.id }) {
            let previous = self.contexts[index]
            self.contexts[index] = OwnerContext(ownerId: previous.ownerId, kind: previous.kind, name: changed.name,
                                                role: previous.role, lastActivityAt: previous.lastActivityAt, lastMessage: previous.lastMessage,
                                                picture: changed.picture, boosted: changed.boosted)
        }
    }

    func setLocationSharing(_ sharing: Bool, in groupID: String, using app: AppModel,
                            requestPermission: (@MainActor () async -> Bool)? = nil) async {
        guard !sharing || workAccess(for: groupID).allowsWork else { return }
        guard busy == nil, family?.id == groupID, let scope = app.listeningAuthorizationID, let account = app.accountClient() else { return }
        let current = { app.listeningAuthorizationID == scope && self.family?.id == groupID && !Task.isCancelled }
        let api = account.owner(groupID)
        busy = "sharing"
        locationError = nil
        defer { if busy == "sharing" { busy = nil } }
        if sharing {
            let request = requestPermission ?? locationReporter.requestPermission
            let authorized = await request()
            guard current(), workAccess(for: groupID).allowsWork else { return }
            guard authorized else { locationError = .permission; return }
        }
        do {
            let saved = try await api.setFamilyLocationSharing(sharing)
            guard current() else { return }
            family = family?.withLocationSharing(saved)
            if !saved {
                locationReporter.use(nil, key: nil)
                locationReporter.checkIn(nil, key: nil)
            }
            await refresh(using: app)
        } catch is CancellationError {
        } catch {
            if current() {
                locationError = .save(FamilyText.message(for: error, fallback: String(localized: "Couldn't update location sharing. Please try again.")))
            }
        }
    }

    /// Turns sharing the person's last 3 months of photos on or off; off removes what they shared from the Family.
    @discardableResult func setPhotoSharing(_ range: FamilyPhotoSharing, using app: AppModel) async -> Bool {
        guard openFamily(app.activeOwnerID) != nil, range == .off || app.groupWorkAccess.allowsWork else { return false }
        return await run("photos", app, inFamily: true) { api in try await api.setFamilyPhotoSharing(range) }
    }

    func canInvite(to group: Family, using app: AppModel) -> Bool {
        let id = group.id.lowercased()
        guard group.managesGroup, app.accountScope != nil, !app.refusedFamilies.contains(id),
              !app.familyGateRead || app.familyEnabled else { return false }
        let context = familyContexts.first { $0.ownerId.lowercased() == id }
        if contextsLoaded && context == nil { return false }
        if let role = context?.role, role != "owner" && role != "admin" { return false }
        return openFamily(id)?.managesGroup ?? true
    }

    func loadKnownPeople(using app: AppModel) async {
        guard let scope = app.accountScope, let api = app.accountClient() else { return }
        if knownPeopleScope != scope {
            knownPeople = ConversationStore.kept([KnownPerson].self, named: "known-people", scope: scope) ?? []
            knownPeopleScope = scope
        }
        guard let people = try? await api.knownPeople(), app.accountScope == scope, knownPeopleScope == scope else { return }
        if knownPeople != people { knownPeople = people }
        ConversationStore.keep(people, named: "known-people", scope: scope)
    }

    func invite(_ candidates: [InviteCandidate], to group: Family, initialInvite: FamilyMember? = nil, using app: AppModel) async -> [InviteOutcome] {
        guard !candidates.isEmpty, busy == nil, let login = app.listeningAuthorizationID,
              let api = app.accountClient()?.owner(group.id) else { return [] }
        busy = "invitePeople"
        actionError = nil
        defer { if busy == "invitePeople" { busy = nil } }
        var outcomes: [InviteOutcome] = []
        for (index, candidate) in candidates.enumerated() {
            guard app.listeningAuthorizationID == login else { return outcomes }
            do {
                let member: FamilyMember
                if index == 0, let initialInvite { member = initialInvite }
                else { member = try await api.inviteFamilyMember(candidate.inviteContact, awaitAccount: candidate.method?.isPhone == true) }
                guard app.listeningAuthorizationID == login else { return outcomes }
                outcomes.append(Self.outcome(candidate, member: member))
                if case .phone(let phone) = candidate.method, member.isPending {
                    InviteTextBook.remember(member.id, name: candidate.name, phone: phone, group: group.id, app: app)
                }
                if member.isPending, openFamily(group.id) != nil {
                    pendingInvites.removeAll { $0.id == member.id }
                    pendingInvites.insert(member, at: 0)
                }
            } catch is CancellationError {
                return outcomes
            } catch {
                outcomes.append(InviteOutcome(candidate: candidate, result: Self.failure(candidate, error)))
            }
        }
        app.background { app in
            guard app.listeningAuthorizationID == login else { return }
            await app.family.refresh(using: app)
        }
        return outcomes
    }

    nonisolated static func failure(_ candidate: InviteCandidate, _ error: any Error) -> InviteOutcome.Result {
        if let api = error as? InstantAPIError {
            if api.statusCode == 404, api.code == "account_not_found", case .phone(let phone) = candidate.method { return .needsText(phone) }
            if api.statusCode == 409, api.code != "member_limit" { return .already(FamilyText.message(for: api)) }
        }
        return .failed(FamilyText.message(for: error))
    }

    nonisolated static func outcome(_ candidate: InviteCandidate, member: FamilyMember) -> InviteOutcome {
        let result: InviteOutcome.Result = switch (candidate.method, member.person) {
        case (.phone(let phone), nil): .needsText(phone)
        case (.email(let email), nil): .emailSent(email)
        default: .invited
        }
        return InviteOutcome(candidate: candidate, result: result, memberId: member.id)
    }

    func withdraw(memberId: String, in group: Family, using app: AppModel) async -> Bool {
        guard let api = app.accountClient()?.owner(group.id), let scope = app.accountScope else { return false }
        do {
            try await api.removeFamilyMember(id: memberId)
            guard app.accountScope == scope else { return false }
            pendingInvites.removeAll { $0.id == memberId }
            app.background { app in
                guard app.accountScope == scope else { return }
                await app.family.refresh(using: app)
            }
            return true
        } catch {
            actionError = FamilyText.message(for: error)
            return false
        }
    }

    func reusableCode(for group: Family, using app: AppModel) async throws -> GroupCode {
        guard canInvite(to: group, using: app), let account = app.accountScope, let api = app.accountClient()?.owner(group.id) else { throw CancellationError() }
        let scope = account + AppModel.ownerSuffix(group.id)
        if let kept = KeptInviteCode.read(scope) { return kept }
        let code = try await api.createFamilyCode()
        guard app.accountScope == account, canInvite(to: group, using: app) else { throw CancellationError() }
        return KeptInviteCode.keep(code, scope: scope)
    }

    @discardableResult func remove(_ member: FamilyMember, using app: AppModel) async -> Bool {
        guard FamilyRules.canRemove(member, in: family) else { return false }
        return await run(member.id, app, inFamily: true) { api in
            try await api.removeFamilyMember(id: member.id)
            self.members.removeAll { $0.id == member.id }
            self.pendingInvites.removeAll { $0.id == member.id }
        }
    }

    @discardableResult func setAdmin(_ member: FamilyMember, admin: Bool, using app: AppModel) async -> Bool {
        guard FamilyRules.canSetAdmin(member, in: family) else { return false }
        return await run("role", app, inFamily: true) { api in
            let updated = try await api.setFamilyMemberRole(id: member.id, admin: admin)
            if let index = self.members.firstIndex(where: { $0.id == updated.id }) { self.members[index] = updated }
        }
    }

    @discardableResult func leave(using app: AppModel) async -> Bool {
        guard FamilyRules.canLeave(family), let id = family?.id else { return false }
        return await run("leave", app, inFamily: true) { api in
            try await api.leaveFamily()
            self.dropFamily(id, app: app)
        }
    }

    @discardableResult func transfer(to member: FamilyMember, leaving: Bool, using app: AppModel) async -> Bool {
        guard FamilyRules.canTransfer(to: member, in: family), let group = family else { return false }
        let scope = app.accountScope
        return await run("transfer", app, inFamily: true, owner: group.id) { api in
            do {
                try await api.transferFamily(to: member.id)
            } catch let error as InstantAPIError where error.code == "family_creation_limit" {
                throw TransferLimit(name: member.title)
            }
            guard app.accountScope == scope else { throw CancellationError() }
            if leaving {
                do { try await api.leaveFamily() }
                catch {
                    if app.accountScope == scope, app.activeOwnerID == group.id { await self.refreshGroup(using: app) }
                    throw error
                }
                guard app.accountScope == scope else { throw CancellationError() }
                self.dropFamily(group.id, app: app)
            }
        }
    }

    private struct TransferLimit: LocalizedError {
        let name: String
        var errorDescription: String? { String(localized: "\(name) already owns the maximum of 30 groups.") }
    }

    /// Deletes all Family data for every member. The view asks first, with `FamilyText.dissolveWarning`.
    @discardableResult func dissolve(using app: AppModel) async -> Bool {
        guard FamilyRules.canDissolve(family), let id = family?.id else { return false }
        return await run("dissolve", app, inFamily: true) { api in
            try await api.dissolveFamily()
            self.dropFamily(id, app: app)
        }
    }

    @discardableResult func accept(_ invite: FamilyInvite, using app: AppModel) async -> Bool {
        await run(invite.id, app, inFamily: false) { api in
            let family = try await api.acceptFamilyInvite(id: invite.id)
            self.invites.removeAll { $0.id == invite.id }
            self.offeredSwitch = OwnerContext(ownerId: family.id, kind: "family", name: family.name, role: family.role)
        }
    }

    @discardableResult func decline(_ invite: FamilyInvite, using app: AppModel) async -> Bool {
        await run(invite.id, app, inFamily: false) { api in
            try await api.declineFamilyInvite(id: invite.id)
            self.invites.removeAll { $0.id == invite.id }
        }
    }

    /// Moves a Personal gadget into the Family; it stays paired. Called from Personal.
    @discardableResult func moveGadget(_ gadget: Gadget, to familyID: String, using app: AppModel) async -> Bool {
        guard !app.isFamilyContext, app.switchFamilies.contains(where: { $0.id == familyID }) else { return false }
        return await run(gadget.pairingId, app, inFamily: false) { api in _ = try await api.moveGadget(pairingId: gadget.pairingId, toOwner: familyID) }
    }

    @discardableResult func switchToOffered(using app: AppModel) -> [GroupRoute]? {
        guard let offered = offeredSwitch else { return nil }
        offeredSwitch = nil
        return app.enterGroupChat(owner: offered.ownerId)
    }


    /// The person no longer has this Family: clear it, and leave its context if it is active.
    private func dropFamily(_ id: String, app: AppModel) {
        let read = openFamily(id)
        let name = read?.name ?? contexts.first { $0.ownerId.lowercased() == id.lowercased() }?.name ?? FamilyText.family
        if read != nil { family = nil; members = []; pendingInvites = [] }
        contexts.removeAll { $0.ownerId.lowercased() == id.lowercased() }
        offeredSwitch = nil
        if app.activeOwnerID?.lowercased() == id.lowercased() { app.contextUnavailable(unavailable: false) }
        else { app.dropGroupCache(id); app.noteWaitingWork(owner: id, name: name) }
    }

    /// `inFamily`: the action changes the shown Family, so it names that Family in `Impo-Owner` (also from Personal);
    /// else it acts on the person.
    private func run(_ action: String, _ app: AppModel, inFamily: Bool, owner: String? = nil, refreshAfter: Bool = true,
                     _ work: @escaping @MainActor (InstantClient) async throws -> Void) async -> Bool {
        guard busy == nil, let scope = app.accountScope, let account = app.accountClient() else { return false }
        let api = inFamily ? account.owner(owner ?? family?.id ?? app.activeOwnerID) : account
        busy = action; actionError = nil
        defer { if busy == action { busy = nil } }
        do {
            try await work(api)
            guard app.accountScope == scope else { return false }
            // Counts, contexts and invites change with every action; the list is read again.
            if refreshAfter { invalidateReads(); await refresh(using: app) }
            return true
        } catch {
            guard app.accountScope == scope, !(error is CancellationError) else { return false }
            actionError = (error as? TransferLimit)?.errorDescription ?? FamilyText.message(for: error)
            if let api = error as? InstantAPIError, action == "create", ["cannot_invite_self", "initial_invite_required"].contains(api.code) {
                actionError = api.code == "cannot_invite_self" ? GroupCreationDraft.cannotInviteSelf : GroupCreationDraft.inviteRequired
                return false
            }
            if let api = error as? InstantAPIError, action == "create", api.code == "family_creation_limit" {
                canCreate = false
                return false
            }
            // A Family that is gone or changed elsewhere: show the current state.
            if let api = error as? InstantAPIError, [403, 404, 409].contains(api.statusCode) { await refresh(using: app) }
            return false
        }
    }
}

extension FamilyModel {
    /// Where a tapped alert opens (contracts/family.md, Notifications).
    func contextForPush(_ route: PushRoute, app: AppModel, switched: Bool) -> PushContextDecision {
        guard app.useLiveBackend else { return .current }
        let familyGate = app.familyGateRead ? app.familyEnabled : nil
        if switched, let owner = route.ownerId?.lowercased(), app.refusedFamilies.contains(owner) { return .unavailable }
        if !contextsLoaded, familyGate != false, let owner = route.ownerId?.lowercased(),
           !app.refusedFamilies.contains(owner), let spaces = app.accountSpaces,
           spaces.families.contains(owner), let look = spaces.looks[owner] {
            let kept = OwnerContext(ownerId: owner, kind: "family", name: look.familyName ?? FamilyText.family, role: look.role, boosted: look.boosted)
            return FamilyRules.pushContext(routeOwner: owner, activeOwner: app.activeOwnerID, contexts: [kept],
                                           personalOpen: !app.familyOnly, switched: switched)
        }
        return FamilyRules.pushContext(routeOwner: route.ownerId, activeOwner: app.activeOwnerID, contexts: contextsLoaded ? contexts : nil,
                                       familyGate: familyGate, personalOpen: !app.familyOnly, switched: switched)
    }
}
