import Foundation

// Family (contracts/family.md): a shared owner. A client shows none of this unless the
// profile says `family: true`; the active context travels as the `Impo-Owner` header.

/// A context the person can switch to: Personal, or one of their Families (`GET /contexts`).
public struct OwnerContext: Decodable, Equatable, Hashable, Identifiable, Sendable {
    public let ownerId: String
    /// "personal" or "family".
    public let kind: String
    public let name: String
    /// "owner" or "member" in a Family; nil for Personal.
    public let role: String?

    public var id: String { ownerId }
    public var isFamily: Bool { kind == "family" }

    public init(ownerId: String, kind: String, name: String, role: String? = nil) {
        self.ownerId = ownerId; self.kind = kind; self.name = name; self.role = role
    }

    private enum CodingKeys: String, CodingKey { case ownerId, kind, name, role }
    public init(from decoder: any Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        ownerId = try c.decode(String.self, forKey: .ownerId)
        kind = (try? c.decodeIfPresent(String.self, forKey: .kind)) ?? "personal"
        let name = (try? c.decodeIfPresent(String.self, forKey: .name))?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        self.name = name.isEmpty ? (kind == "family" ? FamilyText.familyFallbackName : FamilyText.personal) : name
        role = try? c.decodeIfPresent(String.self, forKey: .role)
    }
}

/// A person in a Family: a member, the Family owner, or who sent an invite.
public struct FamilyPerson: Decodable, Equatable, Hashable, Sendable {
    public let userId: String
    public let name: String
    public let imageUrl: String?
    public let isSelf: Bool

    public init(userId: String, name: String, imageUrl: String? = nil, isSelf: Bool = false) {
        self.userId = userId; self.name = name; self.imageUrl = imageUrl; self.isSelf = isSelf
    }

    private enum CodingKeys: String, CodingKey { case userId, name, imageUrl, isSelf = "self" }
    public init(from decoder: any Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        userId = (try? c.decodeIfPresent(String.self, forKey: .userId)) ?? ""
        let name = (try? c.decodeIfPresent(String.self, forKey: .name))?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        self.name = name.isEmpty ? FamilyText.impoUser : name
        imageUrl = (try? c.decodeIfPresent(String.self, forKey: .imageUrl)).flatMap { $0?.isEmpty == false ? $0 : nil }
        isSelf = (try? c.decodeIfPresent(Bool.self, forKey: .isSelf)) ?? false
    }
}

public struct Family: Decodable, Equatable, Identifiable, Sendable {
    /// The Family's ownerId: the value for `Impo-Owner`.
    public let id: String
    public let name: String
    /// The reader's role: "owner" (the Family owner) or "member".
    public let role: String
    public let owner: FamilyPerson
    public let members: Int
    public let pending: Int
    public let createdAt: String?
    /// Whether the reader shares where they are with this Family (contracts/family-everyday.md, Map).
    public let sharesLocation: Bool
    /// Which of the reader's photos their iPhone shares with this Family (contracts/family-everyday.md, Shared photos).
    public let photoSharing: FamilyPhotoSharing

    public init(id: String, name: String, role: String, owner: FamilyPerson, members: Int = 1, pending: Int = 0, createdAt: String? = nil, sharesLocation: Bool = true,
                photoSharing: FamilyPhotoSharing = .off) {
        self.id = id; self.name = name; self.role = role; self.owner = owner; self.members = members; self.pending = pending; self.createdAt = createdAt
        self.sharesLocation = sharesLocation; self.photoSharing = photoSharing
    }

    private enum CodingKeys: String, CodingKey { case id, name, role, owner, members, pending, createdAt, sharesLocation, photoSharing }
    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decode(String.self, forKey: .id); name = try c.decode(String.self, forKey: .name); role = try c.decode(String.self, forKey: .role)
        owner = try c.decode(FamilyPerson.self, forKey: .owner); members = try c.decode(Int.self, forKey: .members); pending = try c.decode(Int.self, forKey: .pending)
        createdAt = try c.decodeIfPresent(String.self, forKey: .createdAt)
        // Joining shares; a server from before the switch has no field.
        sharesLocation = try c.decodeIfPresent(Bool.self, forKey: .sharesLocation) ?? true
        // Off until the member turns it on; a server from before Shared photos has no field.
        photoSharing = (try? c.decodeIfPresent(FamilyPhotoSharing.self, forKey: .photoSharing)) ?? .off
    }

    /// The reader created this Family: they manage membership and may dissolve it, and cannot leave.
    public var isFamilyOwner: Bool { role == "owner" }
}

public struct FamilyMember: Decodable, Equatable, Identifiable, Sendable {
    public let id: String
    /// "active" or "pending".
    public let status: String
    /// "owner" only for the Family owner.
    public let role: String
    public let person: FamilyPerson?
    /// The masked email an invite went to; nil for the Family owner.
    public let contact: String?
    public let invitedAt: String?
    public let joinedAt: String?
    public let expiresAt: String?

    public init(id: String, status: String, role: String = "member", person: FamilyPerson? = nil, contact: String? = nil,
                invitedAt: String? = nil, joinedAt: String? = nil, expiresAt: String? = nil) {
        self.id = id; self.status = status; self.role = role; self.person = person; self.contact = contact
        self.invitedAt = invitedAt; self.joinedAt = joinedAt; self.expiresAt = expiresAt
    }

    private enum CodingKeys: String, CodingKey { case id, status, role, person, contact, invitedAt, joinedAt, expiresAt }
    public init(from decoder: any Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decode(String.self, forKey: .id)
        status = (try? c.decodeIfPresent(String.self, forKey: .status)) ?? "pending"
        role = (try? c.decodeIfPresent(String.self, forKey: .role)) ?? "member"
        person = try? c.decodeIfPresent(FamilyPerson.self, forKey: .person)
        contact = (try? c.decodeIfPresent(String.self, forKey: .contact)).flatMap { $0?.isEmpty == false ? $0 : nil }
        invitedAt = try? c.decodeIfPresent(String.self, forKey: .invitedAt)
        joinedAt = try? c.decodeIfPresent(String.self, forKey: .joinedAt)
        expiresAt = try? c.decodeIfPresent(String.self, forKey: .expiresAt)
    }

    public var isPending: Bool { status != "active" }
    public var isFamilyOwner: Bool { role == "owner" }
    /// The row's title: the person's name, else the address an invite went to (another client's email invite),
    /// else the plain name of an invite that is only a code.
    public var title: String { person?.name ?? contact ?? (isPending ? FamilyText.codeInvite : FamilyText.impoUser) }
}

public struct FamilyInvite: Decodable, Equatable, Identifiable, Sendable {
    public let id: String
    public let familyName: String
    public let from: FamilyPerson
    public let invitedAt: String?
    public let expiresAt: String?

    public init(id: String, familyName: String, from: FamilyPerson, invitedAt: String? = nil, expiresAt: String? = nil) {
        self.id = id; self.familyName = familyName; self.from = from; self.invitedAt = invitedAt; self.expiresAt = expiresAt
    }

    private enum CodingKeys: String, CodingKey { case id, family, from, invitedAt, expiresAt }
    private struct Named: Decodable { let name: String? }
    public init(from decoder: any Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decode(String.self, forKey: .id)
        let name = (try? c.decodeIfPresent(Named.self, forKey: .family))??.name?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        familyName = name.isEmpty ? FamilyText.familyFallbackName : name
        from = (try? c.decodeIfPresent(FamilyPerson.self, forKey: .from)) ?? FamilyPerson(userId: "", name: FamilyText.impoUser)
        invitedAt = try? c.decodeIfPresent(String.self, forKey: .invitedAt)
        expiresAt = try? c.decodeIfPresent(String.self, forKey: .expiresAt)
    }
}

public extension InstantClient {
    func contexts() async throws -> [OwnerContext] {
        struct Response: Decodable { let contexts: [OwnerContext] }
        let response: Response = try await send("GET", ["contexts"])
        return response.contexts
    }

    func family() async throws -> Family? { try await familyState().family }
    /// The Family `Impo-Owner` names (without it, the person's first Family) and whether this person may create one
    /// (`canCreate`: a super admin, also while in Families).
    func familyState() async throws -> FamilyState {
        try await send("GET", ["family"])
    }
    func createFamily(name: String) async throws -> Family {
        let response: FamilyResponse = try await send("POST", ["family"], body: .object(["name": .string(name)]))
        return response.family
    }
    func renameFamily(name: String) async throws -> Family {
        let response: FamilyResponse = try await send("PATCH", ["family"], body: .object(["name": .string(name)]))
        return response.family
    }
    /// Dissolving deletes every piece of Family data for every member; the body carries the confirmation.
    /// A repeat after the dissolve finished answers 404, which means it is done.
    func dissolveFamily() async throws {
        do { let _: FamilyStatus = try await send("DELETE", ["family"], body: .object(["confirm": .bool(true)])) }
        catch let error as InstantAPIError where error.statusCode == 404 && error.code == "not_found" {}
    }
    func leaveFamily() async throws {
        let _: FamilyStatus = try await send("POST", ["family", "leave"], body: .object([:]))
    }

    func familyMembers() async throws -> [FamilyMember] {
        struct Response: Decodable { let members: [FamilyMember] }
        let response: Response = try await send("GET", ["family", "members"])
        return response.members
    }
    /// Removes a member or cancels a pending invite.
    func removeFamilyMember(id: String) async throws {
        let _: FamilyStatus = try await send("DELETE", ["family", "members", id])
    }

    func familyInvites() async throws -> [FamilyInvite] {
        struct Response: Decodable { let invites: [FamilyInvite] }
        let response: Response = try await send("GET", ["family", "invites"])
        return response.invites
    }
    func acceptFamilyInvite(id: String) async throws -> Family {
        let response: FamilyResponse = try await send("POST", ["family", "invites", id, "accept"], body: .object([:]))
        return response.family
    }
    func declineFamilyInvite(id: String) async throws {
        let _: FamilyStatus = try await send("POST", ["family", "invites", id, "decline"], body: .object([:]))
    }

    /// Moves a Personal gadget into the Family without pairing it again; returns it as the Family lists it.
    func moveGadget(pairingId: String, toOwner ownerId: String) async throws -> Gadget {
        struct Response: Decodable { let gadget: Gadget }
        let response: Response = try await send("POST", ["gadgets", "pairings", pairingId, "move"], body: .object(["ownerId": .string(ownerId)]))
        return response.gadget
    }
}

private struct FamilyResponse: Decodable { let family: Family }

public struct FamilyState: Decodable, Equatable, Sendable {
    public let family: Family?
    /// Only for a super admin, who may create a Family also while in others (contracts/family.md, Feature gate);
    /// false when absent.
    public let canCreate: Bool
    public let creationRequiresPro: Bool
    public init(family: Family?, canCreate: Bool, creationRequiresPro: Bool = false) {
        self.family = family; self.canCreate = canCreate; self.creationRequiresPro = creationRequiresPro
    }
    private enum CodingKeys: String, CodingKey { case family, canCreate, creationRequiresPro }
    public init(from decoder: any Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        family = try c.decodeIfPresent(Family.self, forKey: .family)
        canCreate = (try? c.decodeIfPresent(Bool.self, forKey: .canCreate)) == true
        creationRequiresPro = try c.decodeIfPresent(Bool.self, forKey: .creationRequiresPro) ?? false
    }
}
private struct FamilyStatus: Decodable { let status: String? }

/// What the person may do in the Family, by role (contracts/family.md, Roles and rules).
public enum FamilyRules {
    public static let nameLimit = 60
    /// Members and pending invites, the Family owner not counted.
    public static let memberLimit = 10

    /// The trimmed name to send, or nil when the server would answer `invalid_name`.
    public static func validName(_ raw: String) -> String? {
        let name = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !name.isEmpty, name.count <= nameLimit, !name.contains("\u{0}") else { return nil }
        return name
    }

    /// Only the Family owner invites (contracts/family.md, Roles and rules).
    public static func canInvite(_ family: Family?) -> Bool { family?.isFamilyOwner == true }
    /// The Family owner removes members and cancels invites; nobody removes the Family owner.
    public static func canRemove(_ member: FamilyMember, in family: Family?) -> Bool {
        family?.isFamilyOwner == true && !member.isFamilyOwner && member.person?.isSelf != true
    }
    public static func canLeave(_ family: Family?) -> Bool { family.map { !$0.isFamilyOwner } ?? false }
    public static func canDissolve(_ family: Family?) -> Bool { family?.isFamilyOwner == true }
    /// Members and pending invites the Family owner may still add.
    public static func seatsLeft(_ members: [FamilyMember]) -> Int {
        max(0, memberLimit - members.filter { !$0.isFamilyOwner }.count)
    }

    /// The context to show at launch: the saved one when the server still lists it, else Personal (nil).
    public static func restoredOwner(saved: String?, contexts: [OwnerContext]) -> String? {
        guard let saved, let context = contexts.first(where: { $0.ownerId.lowercased() == saved.lowercased() }), context.isFamily else { return nil }
        return context.ownerId
    }

    /// The first Family in a context list, if any: the one Family routes act on without `Impo-Owner`.
    public static func familyContext(_ contexts: [OwnerContext]) -> OwnerContext? { contexts.first(where: \.isFamily) }
    /// Every Family in a context list, oldest first, as the server lists them. Only a super admin has more than one.
    public static func familyContexts(_ contexts: [OwnerContext]) -> [OwnerContext] { contexts.filter(\.isFamily) }
    /// Whether the person may join a Family now: each person is in one Family, except a super admin (who may also
    /// create one, `canCreate`), who may be in several.
    public static func mayJoin(inFamily: Bool, canCreate: Bool) -> Bool { !inFamily || canCreate }

    /// Where a tapped alert opens (contracts/family.md, Notifications): in the active context, after a switch
    /// to the context it names (nil is Personal), nowhere when that context is gone, or later once the
    /// context list has loaded.
    public static func pushContext(routeOwner: String?, activeOwner: String?, contexts: [OwnerContext]?) -> PushContextDecision {
        guard let routeOwner = routeOwner?.lowercased() else { return .current }
        if routeOwner == activeOwner?.lowercased() { return .current }
        guard let contexts else { return .waiting }
        guard let context = contexts.first(where: { $0.ownerId.lowercased() == routeOwner }) else { return .unavailable }
        if context.isFamily { return .switchTo(context.ownerId) }
        return activeOwner == nil ? .current : .switchTo(nil)
    }
}

public enum PushContextDecision: Equatable, Sendable {
    case current, waiting, unavailable
    /// The owner to switch to; nil is Personal.
    case switchTo(String?)
}

/// Product copy for Family, shared by views and tests.
public enum FamilyText {
    public static let personal = "Personal"
    public static let family = "Group"
    public static let familyFallbackName = "Group"
    public static let impoUser = "Impo user"
    public static let formerMember = "Former member"
    public static let invalidName = "Enter a name of 1 to 60 characters."
    /// A waiting invite that is only a code: nobody is named until someone joins with it.
    public static let codeInvite = "Invite with a code"
    public static let inviteHint = "You get a code to send to one person, any way you like. They enter it in Impo and join, however they sign in. A code works once and lasts 14 days."
    public static let codeShownOnce = "This code is shown only now. If it gets lost, open Options beside the invite and choose New code."
    public static func expires(_ date: String) -> String { "Expires \(date)" }
    /// What the Family owner sends to the person they invite, in any app. It has to make sense on its own to someone
    /// who has never heard of Impo.
    public static func inviteMessage(from: String, family: String, code: String, expires: String?) -> String {
        let who = from.trimmingCharacters(in: .whitespacesAndNewlines)
        let lines = ["\(who.isEmpty ? "You're invited" : "\(who) invited you") to join “\(family)” on Impo. Your group has a shared chat, Moments and an agent.", "",
                     "Tap to join: \(FamilyEverydayRules.inviteLink(code))", "",
                     "No Impo yet? The link shows how to get it. Then open Impo: it finds this invite, or tap “I have an invite code” and type \(code).",
                     "Sign in any way: phone number, Apple, Google or email.", "",
                     "The code works once\(expires.map { " and is good until \($0)" } ?? "")."]
        return lines.joined(separator: "\n")
    }
    public static let unavailable = "This group is no longer available. You're back in Personal."
    /// For someone with only a Family: there is no Personal space to be back in.
    public static let unavailableWithoutPersonal = "This group is no longer available."
    public static let familyLeft = "You're back in Personal."
    public static let queuedWorkStays = "Rewinds or a message from the group that hadn't finished sending stay on this iPhone. They weren't moved to Personal. Retry or delete them in Settings > Group."
    public static func stillUnavailable(_ name: String) -> String { "\(name) is still unavailable. Its waiting items stay on this iPhone." }
    public static func strandedDetail(rewinds: Bool, message: Bool) -> String {
        let what = [rewinds ? "Rewind audio" : nil, message ? "a message" : nil].compactMap { $0 }.joined(separator: " and ")
        return "\(what.prefix(1).uppercased() + what.dropFirst()) waiting to upload. It can't upload until you're in this group again."
    }
    public static let deleteStrandedWarning = "This deletes the waiting items from this iPhone. They were never uploaded, so they can't be recovered."

    public static let dissolveTitle = "Delete this group?"
    public static let deleteHint = "Deletes everything in the group for everyone in it."
    /// What a Family is, on its page and before creating one.
    public static let about = "Everyone here shares one chat, Moments, gadgets and connections, and each message shows who sent it. Rewind and your Personal space stay only yours."
    public static let createIntro = "A group is an invite-only space with shared chat, Moments, gadgets and connections. Start one for your family. Your Personal space and Rewind stay yours."
    public static let sharedBilling = "Your Personal space and every group you own share the same subscription and weekly usage allowance."
    /// Joining or creating a Family turns location sharing on (contracts/family-everyday.md, Map), so the join and
    /// create screens say so, with where to turn it off. The same copy as Android and Web.
    public static let locationTitle = "Your location:"
    public static func locationDetail(_ family: String) -> String {
        "everyone in \(family) sees where you are when you open \(family) on your phone, and where you went while its Home is open. You can turn off Share my location in Group settings."
    }
    public static let dissolveWarning = "All Group Main Chat messages, Conversations, Memories, Rewinds, Gadgets, Connections and files will be deleted for every member. This cannot be undone."
    public static let leaveWarning = "You lose access at once. Everything you wrote stays in the group."
    public static let moveGadgetWarning = "Everyone in the group can use and manage it. People you shared it with lose access. Its earlier conversation stays in Personal."

    /// Who made a listed item, for its caption: someone else's name in a Family; nil for the reader's own and in Personal.
    public static func byline(_ author: MessageAuthor?) -> String? {
        guard let author, !author.isSelf else { return nil }
        return author.name
    }

    /// Who recorded a Rewind, in its list row and its detail header alike: "Recorded by Alice" for someone else's Family
    /// Rewind; nil for the reader's own and in Personal. The same copy as Android and Web (contracts/family.md, Authorship).
    public static func recordedBy(_ author: MessageAuthor?) -> String? { byline(author).map { "Recorded by \($0)" } }

    public static func open(_ name: String) -> String { "Open \(name)" }
    public static func joinedOffer(_ name: String) -> String { "You're in \(name). Open it now, or later from the top of Main Chat." }
    /// The member list's heading: the people who joined, without invites that still wait.
    public static func people(_ count: Int) -> String { count == 1 ? "1 person" : "\(count) people" }
    public static func invitedBy(_ invite: FamilyInvite) -> String { "\(invite.from.name) invited you to \(invite.familyName)" }

    // What a page says while a Family is open, where the person could otherwise share something without knowing.
    public static func connectionsNote(_ family: String) -> String { "Connections made here belong to \(family). Everyone in it can ask the agent to use them, also an account you connect yourself." }
    public static func loginsNote(_ family: String) -> String { "These logins belong to \(family). Its agent can sign in with them for anyone in the group." }
    public static func photosNote(_ family: String) -> String { "Only you see your photos. \(family) and its agent never do." }
    public static func agentNote(_ family: String) -> String { "This agent belongs to \(family). Everyone in the group talks to it, and a change here changes it for all of you." }
    public static func aboutNote(_ family: String) -> String { "What the agent knows about \(family), and the group's languages, time zone and city. Everyone in the group can read and change them. Only your name under Profile is your own." }
    public static func roleLabel(_ member: FamilyMember) -> String {
        if member.isFamilyOwner { return "Group owner" }
        return member.isPending ? "Invited" : "Member"
    }

    /// The person-facing message for a Family route's error (contracts/family.md, Errors).
    public static func message(for error: any Error, fallback: String = "Something went wrong. Please try again.") -> String {
        guard let error = error as? InstantAPIError else {
            if error is URLError { return "Couldn't reach Impo. Check your connection and try again." }
            return fallback
        }
        switch error.code {
        case "invalid_name": return invalidName
        case "family_owner_only": return "Only the group owner can do that."
        case "owner_unavailable": return unavailable
        case "not_found": return "This is no longer available."
        case "family_exists": return "You're already in a group."
        case "already_member": return "That person is already in the group or has an invite."
        case "already_in_family": return "You're already in a group. Leave it before you join another."
        case "member_limit": return "A group can have up to 10 members and invites."
        case "family_owner_cannot_leave": return "The group owner can't leave. Delete the group instead."
        case "family_owner": return "You own a group. Delete it in Settings > Group before you delete your account."
        case "already_family_gadget": return "This gadget already belongs to the group."
        case "family_gadget": return "Group gadgets can't be shared person to person."
        case "family_unavailable": return "Group is unavailable right now. Please try again."
        default: return error.message.isEmpty ? fallback : error.message
        }
    }
}

public extension Notification.Name {
    /// A request answered 403 `owner_unavailable`: the app falls back to Personal (contracts/family.md, Active context).
    static let instantOwnerUnavailable = Notification.Name("ai.impo.ownerUnavailable")
}
