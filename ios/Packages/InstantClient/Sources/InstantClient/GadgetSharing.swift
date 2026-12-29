import Foundation

/// How the signed-in account holds a gadget (contracts/gadget-sharing.md). Missing fields decode
/// to defaults, so an older or partial answer still lists the gadget.
public struct GadgetShare: Codable, Equatable, Sendable {
    /// "owner", "member", or a role this client does not know (the gadget then reads as before).
    public let role: String
    /// Owner only: active members and pending invites.
    public let members: Int
    public let pending: Int
    /// Member only: who shared it, and the membership the member leaves with.
    public let ownerName: String
    public let membershipId: String?

    public init(role: String, members: Int = 0, pending: Int = 0, ownerName: String = "", membershipId: String? = nil) {
        self.role = role; self.members = members; self.pending = pending; self.ownerName = ownerName; self.membershipId = membershipId
    }

    private enum CodingKeys: String, CodingKey { case role, members, pending, owner, membershipId }
    private struct Owner: Codable { let name: String? }

    public func encode(to encoder: any Encoder) throws {
        var container = encoder.container(keyedBy: CodingKeys.self)
        try container.encode(role, forKey: .role)
        try container.encode(members, forKey: .members)
        try container.encode(pending, forKey: .pending)
        try container.encode(Owner(name: ownerName), forKey: .owner)
        try container.encodeIfPresent(membershipId, forKey: .membershipId)
    }

    public init(from decoder: any Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        role = (try? container.decodeIfPresent(String.self, forKey: .role)) ?? ""
        members = max(0, (try? container.decodeIfPresent(Int.self, forKey: .members)) ?? 0)
        pending = max(0, (try? container.decodeIfPresent(Int.self, forKey: .pending)) ?? 0)
        let name = (try? container.decodeIfPresent(Owner.self, forKey: .owner))?.name?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        ownerName = name.isEmpty ? GadgetSharingText.someone : name
        membershipId = (try? container.decodeIfPresent(String.self, forKey: .membershipId)).flatMap { $0.isEmpty ? nil : $0 }
    }

    public var isMember: Bool { role == "member" }
    public var isOwner: Bool { role == "owner" }
}

public extension Gadget {
    /// The account uses a gadget someone else owns: it cannot rename, unpair, share or change it.
    var isShared: Bool { share?.isMember == true }
    /// Only the owner (or an older server without sharing) manages the gadget.
    var canManage: Bool { !isShared }
    /// The list's sharing line: "Shared by {owner}", "Shared with 1 person", "Shared with {n} people", or nil.
    var shareLabel: String? {
        guard let share else { return nil }
        if share.isMember { return GadgetSharingText.sharedBy(share.ownerName) }
        if share.isOwner, share.members > 0 { return GadgetSharingText.sharedWith(share.members) }
        return nil
    }
}

/// Someone the owner shared a gadget with, or an invite still pending.
public struct GadgetMember: Decodable, Equatable, Identifiable, Sendable {
    public let id: String
    /// "active" or "pending".
    public let status: String
    /// The member's profile name once known.
    public let name: String?
    /// The masked email or phone the invite went to.
    public let contact: String
    public let invitedAt: String?
    public let acceptedAt: String?

    public init(id: String, status: String, name: String?, contact: String, invitedAt: String? = nil, acceptedAt: String? = nil) {
        self.id = id; self.status = status; self.name = name; self.contact = contact; self.invitedAt = invitedAt; self.acceptedAt = acceptedAt
    }

    private enum CodingKeys: String, CodingKey { case id, status, name, contact, invitedAt, acceptedAt }

    public init(from decoder: any Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        id = try container.decode(String.self, forKey: .id)
        status = (try? container.decodeIfPresent(String.self, forKey: .status)) ?? "pending"
        let name = (try? container.decodeIfPresent(String.self, forKey: .name))?.trimmingCharacters(in: .whitespacesAndNewlines)
        self.name = name?.isEmpty == false ? name : nil
        contact = (try? container.decodeIfPresent(String.self, forKey: .contact)) ?? ""
        invitedAt = try? container.decodeIfPresent(String.self, forKey: .invitedAt)
        acceptedAt = try? container.decodeIfPresent(String.self, forKey: .acceptedAt)
    }

    public var isPending: Bool { status != "active" }
    /// The person in a sentence: the name, else the contact.
    public var displayName: String { name ?? contact }
    /// The row's title: an active member's name, else the contact; a pending invite reads "Invited · {contact}".
    public var title: String { isPending ? GadgetSharingText.invited(contact) : displayName }
    /// The row's action: "Remove" an active member, "Cancel invite" for a pending one.
    public var removeAction: String { isPending ? GadgetSharingText.cancelInvite : GadgetSharingText.remove }
}

/// A gadget someone shared with the signed-in account, waiting for an answer.
public struct GadgetInvite: Decodable, Equatable, Identifiable, Sendable {
    public let id: String
    public let gadgetName: String
    public let fromName: String
    public let invitedAt: String?
    public let expiresAt: String?

    public init(id: String, gadgetName: String, fromName: String, invitedAt: String? = nil, expiresAt: String? = nil) {
        self.id = id; self.gadgetName = gadgetName; self.fromName = fromName; self.invitedAt = invitedAt; self.expiresAt = expiresAt
    }

    private enum CodingKeys: String, CodingKey { case id, gadget, from, invitedAt, expiresAt }
    private struct Named: Decodable { let name: String? }

    public init(from decoder: any Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        id = try container.decode(String.self, forKey: .id)
        let gadget = (try? container.decodeIfPresent(Named.self, forKey: .gadget))?.name?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        gadgetName = gadget.isEmpty ? String(localized: "a gadget", bundle: .module) : gadget
        let from = (try? container.decodeIfPresent(Named.self, forKey: .from))?.name?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        fromName = from.isEmpty ? GadgetSharingText.someone : from
        invitedAt = try? container.decodeIfPresent(String.self, forKey: .invitedAt)
        expiresAt = try? container.decodeIfPresent(String.self, forKey: .expiresAt)
    }

    /// "{from} shared {gadget} with you".
    public var title: String { String(localized: "\(String(describing: fromName)) shared \(String(describing: gadgetName)) with you", bundle: .module) }
}

/// Who an invite goes to, from the one field of the Share sheet: input with "@" is an email,
/// anything else a phone number without its spaces (the server checks E.164).
public enum GadgetInviteContact: Equatable, Sendable {
    case email(String)
    case phone(String)

    public init?(_ input: String) {
        let value = input.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !value.isEmpty else { return nil }
        self = value.contains("@") ? .email(value) : .phone(value.filter { !$0.isWhitespace })
    }

    var body: JSONValue {
        switch self {
        case .email(let email): .object(["email": .string(email)])
        case .phone(let phone): .object(["phone": .string(phone)])
        }
    }
}

/// A message's author in a shared gadget's conversation (contracts/gadget-sharing.md).
public struct MessageAuthor: Codable, Equatable, Hashable, Sendable {
    public let name: String
    /// The reader's own message: shown as before, without a name.
    public let isSelf: Bool
    /// "member" or "gadget" in a Family (contracts/family.md, Authorship); nil in a shared gadget's conversation.
    public let kind: String?
    /// The member's account; nil for a former member and for a gadget.
    public let userId: String?
    public let imageUrl: String?
    /// The gadget that spoke, for a gadget author.
    public let pairingId: String?
    /// A Group member who is Impo Pro now, on a Group conversation page (contracts/family.md, Pro mark).
    public let isPro: Bool

    public init(name: String, isSelf: Bool, kind: String? = nil, userId: String? = nil, imageUrl: String? = nil, pairingId: String? = nil, isPro: Bool = false) {
        self.name = name; self.isSelf = isSelf; self.kind = kind; self.userId = userId; self.imageUrl = imageUrl; self.pairingId = pairingId
        self.isPro = isPro
    }

    public var isGadget: Bool { kind == "gadget" }

    private enum CodingKeys: String, CodingKey { case name, isSelf = "self", kind, userId, imageUrl, pairingId, isPro = "pro" }

    public func encode(to encoder: any Encoder) throws {
        var c = encoder.container(keyedBy: CodingKeys.self)
        try c.encode(name, forKey: .name); try c.encode(isSelf, forKey: .isSelf)
        try c.encodeIfPresent(kind, forKey: .kind); try c.encodeIfPresent(userId, forKey: .userId)
        try c.encodeIfPresent(imageUrl, forKey: .imageUrl); try c.encodeIfPresent(pairingId, forKey: .pairingId)
        if isPro { try c.encode(true, forKey: .isPro) }
    }

    public init(from decoder: any Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        let name = (try? container.decodeIfPresent(String.self, forKey: .name))?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        self.name = name.isEmpty ? GadgetSharingText.someoneInConversation : name
        // Unknown means own: a name is shown only when the server says it is someone else's.
        isSelf = (try? container.decodeIfPresent(Bool.self, forKey: .isSelf)) ?? true
        kind = try? container.decodeIfPresent(String.self, forKey: .kind)
        userId = (try? container.decodeIfPresent(String.self, forKey: .userId)).flatMap { $0 }
        imageUrl = (try? container.decodeIfPresent(String.self, forKey: .imageUrl)).flatMap { $0?.isEmpty == false ? $0 : nil }
        pairingId = (try? container.decodeIfPresent(String.self, forKey: .pairingId)).flatMap { $0 }
        isPro = (try? container.decodeIfPresent(Bool.self, forKey: .isPro)) ?? false
    }
}

/// The reader's role in a shared gadget's conversation; absent while the gadget has no members.
public struct ConversationAccess: Decodable, Equatable, Hashable, Sendable {
    /// "owner" or "member".
    public let role: String

    public init(role: String) { self.role = role }

    private enum CodingKeys: String, CodingKey { case role }

    public init(from decoder: any Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        role = (try? container.decodeIfPresent(String.self, forKey: .role)) ?? "owner"
    }

    /// A member may not attach files here.
    public var isMember: Bool { role == "member" }
}

/// Gadget sharing copy. iOS is the copy reference; Android and Web use these strings.
public enum GadgetSharingText {
    static let someone = String(localized: "An Impo user", bundle: .module)
    static let someoneInConversation = String(localized: "Someone", bundle: .module)

    public static func sharedBy(_ owner: String) -> String { String(localized: "Shared by \(String(describing: owner))", bundle: .module) }
    public static func sharedWith(_ count: Int) -> String { String(localized: "Shared with \(count) people", bundle: .module) }
    public static func invited(_ contact: String) -> String { String(localized: "Invited · \(String(describing: contact))", bundle: .module) }

    public static let invites = String(localized: "Invites", bundle: .module)
    public static let accept = String(localized: "Accept", bundle: .module)
    public static let decline = String(localized: "Decline", bundle: .module)
    public static let inviteFailed = String(localized: "Couldn't answer this invite. Check your connection and try again.", bundle: .module)

    public static let sharing = String(localized: "Sharing", bundle: .module)
    public static let share = String(localized: "Share…", bundle: .module)
    public static let remove = String(localized: "Remove", bundle: .module)
    public static let cancelInvite = String(localized: "Cancel invite", bundle: .module)
    public static let membersFailed = String(localized: "Couldn't load who uses this gadget. Check your connection and try again.", bundle: .module)
    public static func removeTitle(_ member: GadgetMember) -> String { String(localized: "Remove \(String(describing: member.displayName))?", bundle: .module) }
    public static func removeMessage(gadget: String) -> String { String(localized: "They lose access to \(String(describing: gadget)) and its task.", bundle: .module) }
    public static let removeFailed = String(localized: "Couldn't remove them. Check your connection and try again.", bundle: .module)

    public static func shareTitle(_ gadget: String) -> String { String(localized: "Share \(String(describing: gadget))", bundle: .module) }
    public static let contactPlaceholder = String(localized: "Email or phone number", bundle: .module)
    public static func shareHelp(_ gadget: String) -> String {
        String(localized: "They can talk to \(String(describing: gadget)), use Live and control it. Only you can rename, share or remove it.", bundle: .module)
    }
    public static let sendInvite = String(localized: "Send invite", bundle: .module)
    public static let inviteSent = String(localized: "Invite sent.", bundle: .module)

    public static let leave = String(localized: "Leave", bundle: .module)
    public static func leaveTitle(_ gadget: String) -> String { String(localized: "Leave \(String(describing: gadget))?", bundle: .module) }
    public static let leaveMessage = String(localized: "You lose access to it and its task.", bundle: .module)
    public static let leaveFailed = String(localized: "Couldn't leave this gadget. Check your connection and try again.", bundle: .module)

    /// Also what the Share sheet says for an empty field, without asking the server.
    public static let invalidContact = String(localized: "Enter an email address or a phone number with its country code.", bundle: .module)
    public static let inviteUnsent = String(localized: "Couldn't send the invite. Check your connection and try again.", bundle: .module)

    /// What the Share sheet says when an invite is refused.
    public static func inviteError(_ error: any Error) -> String {
        guard let error = error as? InstantAPIError else { return inviteUnsent }
        switch error.code {
        case "invalid_contact": return invalidContact
        case "account_not_found": return String(localized: "No Impo account uses this phone number yet.", bundle: .module)
        case "already_member": return String(localized: "They already use this gadget or have an invite.", bundle: .module)
        case "member_limit": return String(localized: "A gadget can be shared with at most 10 people.", bundle: .module)
        case "cannot_invite_self": return String(localized: "You already own this gadget.", bundle: .module)
        default: return error.message
        }
    }
}

private struct GadgetMemberList: Decodable { let members: [GadgetMember] }
private struct GadgetMemberCreated: Decodable { let member: GadgetMember }
private struct GadgetInviteList: Decodable { let invites: [GadgetInvite] }
private struct GadgetSharingStatus: Decodable {}

public extension InstantClient {
    /// The owner's members and pending invites of one gadget: active first, then pending.
    func gadgetMembers(pairingId: String) async throws -> [GadgetMember] {
        let list: GadgetMemberList = try await send("GET", ["gadgets", "pairings", pairingId, "members"])
        return list.members
    }

    /// The owner invites someone by email or phone number.
    func inviteGadgetMember(pairingId: String, contact: GadgetInviteContact) async throws -> GadgetMember {
        let created: GadgetMemberCreated = try await send("POST", ["gadgets", "pairings", pairingId, "members"], body: contact.body)
        return created.member
    }

    /// The owner removes a member or cancels an invite; a member passes its own membership to leave.
    func removeGadgetMember(pairingId: String, memberId: String) async throws {
        let _: GadgetSharingStatus = try await send("DELETE", ["gadgets", "pairings", pairingId, "members", memberId])
    }

    /// Gadgets shared with this account and not yet answered, newest first.
    func gadgetInvites() async throws -> [GadgetInvite] {
        let list: GadgetInviteList = try await send("GET", ["gadgets", "invites"])
        return list.invites
    }

    /// Accepts or declines an invite; an accepted gadget then appears in `gadgets()`.
    func answerGadgetInvite(_ inviteId: String, accept: Bool) async throws {
        let _: GadgetSharingStatus = try await send("POST", ["gadgets", "invites", inviteId, accept ? "accept" : "decline"], body: .object([:]))
    }
}
