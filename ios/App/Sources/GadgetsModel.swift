import Foundation
import InstantClient
import Observation

/// A gadget page keeps the entry point separate from its selected pairing.
struct GadgetNavigation: Equatable {
    let pairingID: String
    var returnTab = 2
    var backLabel: String { returnTab == 4 ? String(localized: "Back to Home") : String(localized: "Back to Gadgets") }
}

/// Shared account-owned device state for navigation, notifications and the sidebar.
@MainActor @Observable
final class GadgetsModel {
    private(set) var gadgets: [Gadget] = []
    private(set) var loaded = false
    private(set) var loading = false
    private(set) var changingID: String?
    var error: String?
    var mutationError: String?
    var navigation: GadgetNavigation?
    var selectedID: String? {
        get { navigation?.pairingID }
        set { navigation = newValue.map { GadgetNavigation(pairingID: $0) } }
    }

    func openFromFamilyHome(_ pairingID: String) {
        navigation = GadgetNavigation(pairingID: pairingID, returnTab: 4)
    }

    func closePage() -> Int {
        let tab = navigation?.returnTab ?? 2
        navigation = nil
        return tab
    }
    /// Gadgets shared with this account and not yet answered (contracts/gadget-sharing.md).
    private(set) var invites: [GadgetInvite] = []
    private(set) var invitesLoaded = false
    private(set) var answeringInviteID: String?
    var inviteError: String?
    /// The members and pending invites of the owner's open gadget, `membersFor`.
    private(set) var members: [GadgetMember] = []
    private(set) var membersFor: String?
    private(set) var membersLoaded = false
    private(set) var removingMemberID: String?
    var membersError: String?
    @ObservationIgnored private var scope: String?
    @ObservationIgnored private var request = UUID()
    @ObservationIgnored private var generation = UUID()
    @ObservationIgnored private var inviteRequest = UUID()
    @ObservationIgnored private var membersRequest = UUID()

    var conversationIDs: Set<String> { Set(gadgets.compactMap { $0.conversation?.taskId }) }

    #if DEBUG
    private static let fixture: [Gadget]? = ["--family-map-fixture", "--gadgets-fixture"]
        .contains { ProcessInfo.processInfo.arguments.contains($0) } ? GadgetsFixture.sample() : nil
    init() { useFixture() }
    private func useFixture() {
        guard let fixture = Self.fixture else { return }
        gadgets = fixture; loaded = true; invitesLoaded = true
    }
    #endif

    func configure(scope: String?) {
        guard self.scope != scope else { return }
        shelfRefresh.cancelAll()
        shelfOpenedFor = nil
        self.scope = scope; request = UUID(); generation = UUID(); inviteRequest = UUID(); membersRequest = UUID()
        let kept = ConversationStore.kept([Gadget].self, named: "gadgets", scope: scope)
        gadgets = kept ?? []; loaded = kept != nil; loading = false; error = nil; mutationError = nil; selectedID = nil; changingID = nil
        invites = []; invitesLoaded = false; answeringInviteID = nil; inviteError = nil
        members = []; membersFor = nil; membersLoaded = false; removingMemberID = nil; membersError = nil
        #if DEBUG
        useFixture()
        #endif
    }

    func refresh(using app: AppModel, automatic: Bool = false, fromNotice: Bool = false) async {
        configure(scope: app.listeningScope)
        #if DEBUG
        if Self.fixture != nil { return }
        #endif
        guard changingID == nil else { return }
        guard let client = app.listeningClient() else { loaded = true; return }
        guard let scope, let login = app.listeningAuthorizationID else { return }
        let binding = login + "|" + scope
        if automatic {
            if app.isFamilyContext, !fromNotice {
                guard shelfOpenedFor != binding else { return }
                shelfOpenedFor = binding
            }
            if fromNotice, app.sync.hasApplied(SyncResource.gadgets, through: app.sync.version) { return }
            while let deadline = shelfBackoff.deadline(for: scope) {
                guard fromNotice else { return }
                do { try await Task.sleep(until: deadline) } catch { return }
                guard app.listeningScope == scope, app.listeningAuthorizationID == login,
                      !app.sync.hasApplied(SyncResource.gadgets, through: app.sync.version) else { return }
            }
        }
        let version = fromNotice ? app.sync.version : nil
        let applied = try? await shelfRefresh.run(binding) { await self.refreshShelf(using: app, client: client) }
        if let version, let applied, applied < version, app.listeningScope == scope,
           app.listeningAuthorizationID == login, !app.sync.hasApplied(SyncResource.gadgets, through: version) {
            _ = try? await shelfRefresh.run(binding) { await self.refreshShelf(using: app, client: client) }
        }
    }

    @ObservationIgnored private let shelfRefresh = SharedRefresh<Int?>()
    @ObservationIgnored private var shelfBackoff = ReadBackoff()
    @ObservationIgnored private var shelfOpenedFor: String?

    private func refreshShelf(using app: AppModel, client: InstantClient) async -> Int? {
        let owner = scope
        let token = UUID(); request = token; loading = true
        defer { if request == token { loading = false } }
        do {
            let (list, version) = try await DataVersion.read { try await client.gadgetList() }
            guard owner == app.listeningScope, token == request, !Task.isCancelled else { return nil }
            let partial = list.incomplete == true
            let read = Set(list.gadgets.map(\.pairingId))
            let values = partial ? list.gadgets + gadgets.filter { !read.contains($0.pairingId) } : list.gadgets
            // Only real changes: MainView observes this list, so an equal assignment would redraw the whole page.
            if !loaded || gadgets != values {
                ConversationStore.keep(values, named: "gadgets", scope: scope)
                if gadgets != values { gadgets = values }
            }
            if !loaded { loaded = true }
            let problem = partial ? String(localized: "Some gadgets couldn't be loaded, so this list may not be complete.") : nil
            if error != problem { error = problem }
            if partial { return nil }
            if let owner { shelfBackoff.succeeded(owner) }
            app.sync.applied(SyncResource.gadgets, version: version)
            return version
        } catch {
            guard owner == app.listeningScope, token == request, !Task.isCancelled else { return nil }
            if let owner { shelfBackoff.failed(owner) }
            self.error = String(localized: "Couldn't refresh your gadgets. Check your connection and try again.")
            return nil
        }
    }

    func rename(_ gadget: Gadget, name: String, using app: AppModel) async -> Bool {
        let name = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard Self.validName(name) else {
            mutationError = String(localized: "Use a name with 1–80 characters.")
            return false
        }
        return await change(gadget, using: app) { client in
            try await client.renameGadget(pairingId: gadget.pairingId, name: name)
        }
    }

    static func validName(_ input: String) -> Bool {
        let value = input.trimmingCharacters(in: .whitespacesAndNewlines)
        return !value.isEmpty && value.unicodeScalars.count <= 80
            && value.unicodeScalars.allSatisfy { $0.value > 0x1f && !(0x7f...0x9f).contains($0.value) }
    }

    func remove(_ gadget: Gadget, using app: AppModel) async -> Bool {
        await change(gadget, using: app) { client in
            try await client.removeGadget(pairingId: gadget.pairingId)
            return nil
        }
    }

    /// A member leaves a shared gadget: it leaves the list, and the page returns to Gadgets.
    func leave(_ gadget: Gadget, using app: AppModel) async -> Bool {
        guard gadget.isShared, let membershipId = gadget.share?.membershipId else { return false }
        return await change(gadget, using: app, failure: GadgetSharingText.leaveFailed) { client in
            try await client.removeGadgetMember(pairingId: gadget.pairingId, memberId: membershipId)
            return nil
        }
    }

    /// Serializes edits with refreshes so an earlier list response cannot undo an edit.
    private func change(_ gadget: Gadget, using app: AppModel, failure: String = String(localized: "Couldn't update this gadget. Check your connection and try again."),
                        operation: (InstantClient) async throws -> Gadget?) async -> Bool {
        configure(scope: app.listeningScope)
        guard changingID == nil, gadgets.contains(where: { $0.id == gadget.id }), let client = app.listeningClient() else { return false }
        let owner = scope
        let epoch = generation
        request = UUID(); loading = false; changingID = gadget.id; mutationError = nil
        defer { if epoch == generation { changingID = nil } }
        do {
            let updated = try await operation(client)
            guard owner == app.listeningScope, epoch == generation, !Task.isCancelled else { return false }
            if let updated {
                guard updated.id == gadget.id, let index = gadgets.firstIndex(where: { $0.id == gadget.id }) else { return false }
                gadgets[index] = updated.keepingShare(of: gadgets[index])
            } else {
                gadgets.removeAll { $0.id == gadget.id }
                if selectedID == gadget.id { selectedID = nil }
            }
            ConversationStore.keep(gadgets, named: "gadgets", scope: scope)
            return true
        } catch {
            guard owner == app.listeningScope, epoch == generation, !Task.isCancelled, !(error is CancellationError) else { return false }
            mutationError = failure
            return false
        }
    }

    // MARK: Sharing (contracts/gadget-sharing.md)

    /// Reads the invites waiting for this account; a failed read keeps the last list.
    func refreshInvites(using app: AppModel) async {
        configure(scope: app.listeningScope)
        #if DEBUG
        if Self.fixture != nil { return }
        #endif
        guard let client = app.listeningClient() else { return }
        let owner = scope
        let token = UUID(); inviteRequest = token
        guard let values = try? await client.gadgetInvites(),
              owner == app.listeningScope, token == inviteRequest, !Task.isCancelled else { return }
        if invites != values { invites = values }
        invitesLoaded = true
    }

    /// Accepts or declines an invite, then reads gadgets and invites again.
    func answer(_ invite: GadgetInvite, accept: Bool, using app: AppModel) async -> Bool {
        configure(scope: app.listeningScope)
        guard answeringInviteID == nil, let client = app.listeningClient() else { return false }
        let owner = scope
        let epoch = generation
        answeringInviteID = invite.id; inviteError = nil
        defer { if epoch == generation { answeringInviteID = nil } }
        var answered = false
        do {
            try await client.answerGadgetInvite(invite.id, accept: accept)
            answered = true
        } catch {
            guard owner == app.listeningScope, epoch == generation, !Task.isCancelled, !(error is CancellationError) else { return false }
            inviteError = (error as? InstantAPIError)?.message ?? GadgetSharingText.inviteFailed
        }
        guard owner == app.listeningScope, epoch == generation else { return false }
        if answered { invites = invites.filter { $0.id != invite.id } }
        await refreshInvites(using: app)
        await refresh(using: app)
        return answered
    }

    /// The owner's view of who uses `gadget`; a member never reads it.
    func loadMembers(of gadget: Gadget, using app: AppModel) async {
        configure(scope: app.listeningScope)
        guard gadget.canManage, let client = app.listeningClient() else { return }
        if membersFor != gadget.id { membersFor = gadget.id; members = []; membersLoaded = false; membersError = nil }
        let owner = scope
        let token = UUID(); membersRequest = token
        do {
            let values = try await client.gadgetMembers(pairingId: gadget.pairingId)
            guard owner == app.listeningScope, token == membersRequest, membersFor == gadget.id, !Task.isCancelled else { return }
            if members != values { members = values }
            membersLoaded = true
            if membersError != nil { membersError = nil }
        } catch {
            guard owner == app.listeningScope, token == membersRequest, membersFor == gadget.id, !Task.isCancelled, !(error is CancellationError) else { return }
            membersError = GadgetSharingText.membersFailed
        }
    }

    /// Sends one invite from the Share sheet's field. Nil when it was sent; else what to tell the owner.
    func invite(_ input: String, to gadget: Gadget, using app: AppModel) async -> String? {
        guard let contact = GadgetInviteContact(input) else { return GadgetSharingText.invalidContact }
        configure(scope: app.listeningScope)
        guard gadget.canManage, let client = app.listeningClient() else { return GadgetSharingText.inviteUnsent }
        let owner = scope
        do {
            _ = try await client.inviteGadgetMember(pairingId: gadget.pairingId, contact: contact)
        } catch {
            return GadgetSharingText.inviteError(error)
        }
        if owner == app.listeningScope { await loadMembers(of: gadget, using: app) }
        return nil
    }

    /// The owner removes a member or cancels an invite.
    func removeMember(_ member: GadgetMember, of gadget: Gadget, using app: AppModel) async -> Bool {
        configure(scope: app.listeningScope)
        guard gadget.canManage, removingMemberID == nil, let client = app.listeningClient() else { return false }
        let owner = scope
        let epoch = generation
        removingMemberID = member.id; membersError = nil
        defer { if epoch == generation { removingMemberID = nil } }
        do {
            try await client.removeGadgetMember(pairingId: gadget.pairingId, memberId: member.id)
        } catch {
            guard owner == app.listeningScope, epoch == generation, !Task.isCancelled, !(error is CancellationError) else { return false }
            membersError = (error as? InstantAPIError)?.message ?? GadgetSharingText.removeFailed
            return false
        }
        guard owner == app.listeningScope, epoch == generation else { return false }
        if membersFor == gadget.id { members = members.filter { $0.id != member.id } }
        await loadMembers(of: gadget, using: app)
        // The list's "Shared with" line counts active members.
        if !member.isPending { await refresh(using: app) }
        return true
    }
}

#if DEBUG
enum GadgetsFixture {
    static func sample() -> [Gadget] {
        let rows = [("kitchen", String(localized: "Kitchen robot"), String(localized: "Desk robot")), ("mei", String(localized: "Mei's desk robot"), String(localized: "Desk robot")),
                    ("hallway", String(localized: "Hallway display"), String(localized: "Touch display")), ("living-room", String(localized: "Living room speaker"), String(localized: "Speaker"))]
        let json = "[" + rows.map { id, name, product in
            #"{"pairingId":"fixture-\#(id)","nodeId":"\#(id)","name":"\#(name)","platform":"esp32","online":true,"origin":"custom","product":{"id":"\#(id)","name":"\#(product)"}}"#
        }.joined(separator: ",") + "]"
        return (try? JSONDecoder().decode([Gadget].self, from: Data(json.utf8))) ?? []
    }
}
#endif
