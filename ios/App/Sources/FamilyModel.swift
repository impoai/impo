import Foundation
import InstantClient

/// The person's Family, its members, their invites and the contexts to switch to (contracts/family.md).
/// A super admin may be in several Families: `family` and `members` are the active Family's, or in Personal the
/// first Family's. Their reads name the active Family in `Impo-Owner` (`AppModel.familyClient`; none in Personal),
/// and every change to a Family names the Family it is for: the server refuses one without it (409
/// `family_required`) from someone in several. The context list, invites, create and joining act on the person,
/// without the header. Every answer is dropped when the account or the active space changed while it was in flight.
@MainActor @Observable
final class FamilyModel {
    private(set) var contexts: [OwnerContext] = []
    /// True once `GET /contexts` answered for this account; a tapped alert waits for it.
    private(set) var contextsLoaded = false
    private(set) var family: Family?
    /// Shares this person's recent photos with their Family while they have it on (contracts/family-everyday.md, Shared photos).
    let library = FamilyLibrarySharer()
    /// "Create Family" shows only when the server says so (a super admin, also while in Families).
    private(set) var canCreate = false
    private(set) var creationRequiresPro = false
    /// The switch asked for the create form while a Family is open (a super admin making another one).
    var createRequested = false
    private(set) var members: [FamilyMember] = []
    private(set) var invites: [FamilyInvite] = []
    private(set) var loaded = false
    private(set) var loading = false
    /// A failed read; the screen keeps what it had and offers Try again.
    private(set) var loadError: String?
    /// The action running now ("create", "rename", "invite", "leave", "dissolve", a member or invite id).
    private(set) var busy: String?
    /// The last action's failure, shown where the action was taken.
    var actionError: String?
    /// After create or accept: the Family the person may switch to now. Creating never switches by itself.
    var offeredSwitch: OwnerContext?
    /// The code of the invite just made. The server shows a code once (contracts/family-everyday.md, Invite codes),
    /// so it lives only here, until the page closes or another code replaces it.
    struct ShownCode: Equatable { let memberId: String; let code: InviteCode }
    var shownCode: ShownCode?
    @ObservationIgnored private var revision = 0

    var familyContext: OwnerContext? { FamilyRules.familyContext(contexts) }
    /// Every Family the person is in, oldest first; more than one only for a super admin.
    var familyContexts: [OwnerContext] { FamilyRules.familyContexts(contexts) }
    /// Whether the person may join a Family now (one each, except a super admin).
    var mayJoin: Bool { FamilyRules.mayJoin(inFamily: family != nil, canCreate: canCreate) }
    /// What was read is the open space's: in a Family that Family, never the one read before a switch (a super admin in
    /// several); in Personal the first Family. The Family page waits for it instead of showing another Family.
    func readIsOpen(_ activeOwner: String?) -> Bool {
        loaded && (activeOwner == nil || family == nil || family?.id.lowercased() == activeOwner?.lowercased())
    }
    /// The open Family as read, or nil until it is (never the Family read before a switch).
    func openFamily(_ activeOwner: String?) -> Family? {
        guard let activeOwner, let family, family.id.lowercased() == activeOwner.lowercased() else { return nil }
        return family
    }

    func reset() {
        revision += 1
        contexts = []; contextsLoaded = false; family = nil; canCreate = false; creationRequiresPro = false; members = []; invites = []
        loaded = false; loading = false; loadError = nil; busy = nil; actionError = nil; offeredSwitch = nil
        shownCode = nil; createRequested = false
    }

    /// Reads the Family, its members, the person's invites and the context list, then checks the active
    /// context against that list (a Family the person no longer has falls back to Personal).
    func refresh(using app: AppModel) async {
        guard app.familyEnabled, let scope = app.accountScope, let api = app.accountClient(), let familyAPI = app.familyClient() else {
            if !app.familyEnabled { reset() }
            return
        }
        revision += 1
        let token = revision, owner = app.activeOwnerID
        loading = true
        defer { if token == revision { loading = false } }
        // With several Families the answer is the Family that was active; a switch since then reads again.
        var several = false
        let current = { token == self.revision && app.accountScope == scope && (!several || app.activeOwnerID == owner) }
        do {
            async let contextList = api.contexts()
            async let familyRead = familyAPI.familyState()
            async let inviteList = api.familyInvites()
            let (contexts, invites) = try await (contextList, inviteList)
            several = FamilyRules.familyContexts(contexts).count > 1
            let gone = owner.map { FamilyRules.restoredOwner(saved: $0, contexts: contexts) == nil } ?? false
            let state: FamilyState
            do { state = try await familyRead }
            catch let error as InstantAPIError where gone && [403, 404].contains(error.statusCode) {
                // The active Family is no longer the person's: its own read is refused (403 `owner_unavailable`).
                // Back to Personal, which reads again.
                guard current() else { return }
                self.contexts = contexts; self.invites = invites; contextsLoaded = true
                app.contextUnavailable()
                app.keepFamilyLooks()
                return
            }
            let family = state.family
            let members = family == nil ? [] : try await familyAPI.familyMembers()
            guard current() else { return }
            self.contexts = contexts; self.family = family; canCreate = state.canCreate; self.invites = invites; self.members = members
            creationRequiresPro = state.creationRequiresPro
            contextsLoaded = true; loaded = true; loadError = nil
            if gone { app.contextUnavailable() }
            // The switch's look of every listed Family, and of the one read now with its people.
            app.keepFamilyLooks()
        } catch {
            guard current(), !(error is CancellationError) else { return }
            // 404 from every Family route means the gate is gone (a leave, removal or declined invite): read the profile.
            if let api = error as? InstantAPIError, api.statusCode == 404, api.code == "not_found" { await app.refreshProfile(); if !app.familyEnabled { return } }
            loadError = FamilyText.message(for: error, fallback: "Couldn't load your group. Please try again.")
        }
    }

    // MARK: Actions. Each returns whether it succeeded; a failure is in `actionError`.

    @discardableResult func create(name raw: String, using app: AppModel) async -> Bool {
        guard let name = FamilyRules.validName(raw) else { actionError = FamilyText.invalidName; return false }
        return await run("create", app, inFamily: false) { api in
            let family = try await api.createFamily(name: name)
            self.createRequested = false
            self.offeredSwitch = OwnerContext(ownerId: family.id, kind: "family", name: family.name, role: family.role)
        }
    }

    @discardableResult func rename(_ raw: String, using app: AppModel) async -> Bool {
        guard let name = FamilyRules.validName(raw) else { actionError = FamilyText.invalidName; return false }
        return await run("rename", app, inFamily: true) { api in self.family = try await api.renameFamily(name: name) }
    }

    /// Turns the person's own location sharing with their Family on or off (contracts/family-everyday.md, Map).
    @discardableResult func setLocationSharing(_ sharing: Bool, using app: AppModel) async -> Bool {
        await run("sharing", app, inFamily: true) { api in try await api.setFamilyLocationSharing(sharing) }
    }

    /// Turns sharing the person's last 3 months of photos on or off; off removes what they shared from the Family.
    @discardableResult func setPhotoSharing(_ range: FamilyPhotoSharing, using app: AppModel) async -> Bool {
        await run("photos", app, inFamily: true) { api in try await api.setFamilyPhotoSharing(range) }
    }

    /// Makes an invite that is only a code, for one person; whoever enters it joins, signed in any way.
    @discardableResult func invite(using app: AppModel) async -> Bool {
        guard FamilyRules.canInvite(family), FamilyRules.seatsLeft(members) > 0 else { return false }
        return await run("invite", app, inFamily: true) { api in
            let invite = try await api.createFamilyInvite()
            if !self.members.contains(where: { $0.id == invite.member.id }) { self.members.append(invite.member) }
            // An invite whose code never arrived (a failed answer) still waits in the list; "New code" gives it one.
            self.shownCode = invite.code.map { ShownCode(memberId: invite.member.id, code: $0) }
        }
    }

    /// A new code for an invite that still waits; the earlier code stops working.
    @discardableResult func newCode(for member: FamilyMember, using app: AppModel) async -> Bool {
        guard FamilyRules.canInvite(family), member.isPending else { return false }
        return await run(member.id, app, inFamily: true) { api in
            let code = try await api.newInviteCode(memberId: member.id)
            self.shownCode = ShownCode(memberId: member.id, code: code)
        }
    }

    /// Removes a member or cancels an invite (Family owner only).
    @discardableResult func remove(_ member: FamilyMember, using app: AppModel) async -> Bool {
        guard FamilyRules.canRemove(member, in: family) else { return false }
        return await run(member.id, app, inFamily: true) { api in
            try await api.removeFamilyMember(id: member.id)
            self.members.removeAll { $0.id == member.id }
            if self.shownCode?.memberId == member.id { self.shownCode = nil }
        }
    }

    @discardableResult func leave(using app: AppModel) async -> Bool {
        guard FamilyRules.canLeave(family), let id = family?.id else { return false }
        return await run("leave", app, inFamily: true) { api in
            try await api.leaveFamily()
            self.dropFamily(id, app: app)
        }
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
    @discardableResult func moveGadget(_ gadget: Gadget, using app: AppModel) async -> Bool {
        guard !app.isFamilyContext, let familyID = familyContext?.ownerId ?? family?.id else { return false }
        return await run(gadget.pairingId, app, inFamily: false) { api in _ = try await api.moveGadget(pairingId: gadget.pairingId, toOwner: familyID) }
    }

    func switchToOffered(using app: AppModel) {
        guard let offered = offeredSwitch else { return }
        offeredSwitch = nil
        app.switchContext(to: offered.ownerId)
    }


    /// The person no longer has this Family: clear it, and leave its context if it is active.
    private func dropFamily(_ id: String, app: AppModel) {
        let name = family?.name ?? FamilyText.family
        family = nil; members = []
        contexts.removeAll { $0.ownerId.lowercased() == id.lowercased() }
        offeredSwitch = nil
        if app.activeOwnerID?.lowercased() == id.lowercased() { app.contextUnavailable(unavailable: false) }
        else { app.noteWaitingWork(owner: id, name: name) }
    }

    /// `inFamily`: the action changes the shown Family, so it names that Family in `Impo-Owner` (also from Personal);
    /// else it acts on the person.
    private func run(_ action: String, _ app: AppModel, inFamily: Bool, _ work: @escaping @MainActor (InstantClient) async throws -> Void) async -> Bool {
        guard busy == nil, let scope = app.accountScope, let account = app.accountClient() else { return false }
        let api = inFamily ? account.owner(family?.id ?? app.activeOwnerID) : account
        busy = action; actionError = nil
        defer { if busy == action { busy = nil } }
        do {
            try await work(api)
            guard app.accountScope == scope else { return false }
            // Counts, contexts and invites change with every action; the list is read again.
            await refresh(using: app)
            return true
        } catch {
            guard app.accountScope == scope, !(error is CancellationError) else { return false }
            if action == "create", let api = error as? InstantAPIError, api.code == "subscription_required" {
                creationRequiresPro = true
                return false
            }
            actionError = FamilyText.message(for: error)
            // A Family that is gone or changed elsewhere: show the current state.
            if let api = error as? InstantAPIError, [403, 404, 409].contains(api.statusCode) { await refresh(using: app) }
            return false
        }
    }
}

extension FamilyModel {
    /// Where a tapped alert opens (contracts/family.md, Notifications).
    func contextForPush(_ route: PushRoute, app: AppModel) -> PushContextDecision {
        // Outside the gate there is only Personal: every alert opens where the app is.
        guard app.familyEnabled else { return .current }
        return FamilyRules.pushContext(routeOwner: route.ownerId, activeOwner: app.activeOwnerID, contexts: contextsLoaded ? contexts : nil)
    }
}
