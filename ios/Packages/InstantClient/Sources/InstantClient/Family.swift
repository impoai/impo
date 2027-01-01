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
    public let lastActivityAt: String?
    public let lastMessage: SpaceLastMessageState?
    /// A Group's own picture; nil draws its members' faces.
    public let picture: GroupPicture?
    /// A Group has a Boost that counts now (contracts/family.md, Boost); nil for Personal.
    public let boosted: Bool?

    public var id: String { ownerId }
    public var isFamily: Bool { kind == "family" }

    public init(ownerId: String, kind: String, name: String, role: String? = nil, lastActivityAt: String? = nil, lastMessage: SpaceLastMessageState? = nil,
                picture: GroupPicture? = nil, boosted: Bool? = nil) {
        self.ownerId = ownerId; self.kind = kind; self.name = name; self.role = role
        self.lastActivityAt = lastActivityAt; self.lastMessage = lastMessage; self.picture = picture; self.boosted = boosted
    }

    private enum CodingKeys: String, CodingKey { case ownerId, kind, name, role, lastActivityAt, lastMessage, picture, boosted }
    public init(from decoder: any Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        ownerId = try c.decode(String.self, forKey: .ownerId)
        kind = (try? c.decodeIfPresent(String.self, forKey: .kind)) ?? "personal"
        let name = (try? c.decodeIfPresent(String.self, forKey: .name))?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        self.name = name.isEmpty ? (kind == "family" ? FamilyText.familyFallbackName : FamilyText.personal) : name
        role = try? c.decodeIfPresent(String.self, forKey: .role)
        lastActivityAt = try c.decodeIfPresent(String.self, forKey: .lastActivityAt)
        lastMessage = c.contains(.lastMessage) ? try c.decode(SpaceLastMessageState.self, forKey: .lastMessage) : nil
        picture = (try? c.decodeIfPresent(GroupPicture.self, forKey: .picture)) ?? nil
        boosted = kind == "family" ? (try? c.decodeIfPresent(Bool.self, forKey: .boosted)) ?? nil : nil
    }
}

public struct GroupPicture: Codable, Equatable, Hashable, Sendable {
    public static let backgrounds = ["forest", "orange", "blue", "purple", "pink", "yellow", "teal", "gray"]

    public let sticker: String
    public let background: String

    public let photo: String?

    public init(sticker: String, background: String, photo: String? = nil) {
        self.sticker = sticker; self.background = background
        self.photo = photo
    }

    public var json: JSONValue {
        var value: [String: JSONValue] = ["sticker": .string(sticker), "background": .string(background)]
        if let photo { value["photo"] = .string(photo) }
        return .object(value)
    }
}

/// A person in a Family: a member, the Family owner, or who sent an invite.
public struct FamilyPerson: Codable, Equatable, Hashable, Sendable {
    public let userId: String
    public let name: String
    public let imageUrl: String?
    public let isSelf: Bool
    /// An active member of the Group who is Impo Pro now (contracts/family.md, Pro mark). Only a Group member list and
    /// message authors carry it; elsewhere it is false.
    public let isPro: Bool

    public init(userId: String, name: String, imageUrl: String? = nil, isSelf: Bool = false, isPro: Bool = false) {
        self.userId = userId; self.name = name; self.imageUrl = imageUrl; self.isSelf = isSelf; self.isPro = isPro
    }

    private enum CodingKeys: String, CodingKey { case userId, name, imageUrl, isSelf = "self", isPro = "pro" }
    public init(from decoder: any Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        userId = (try? c.decodeIfPresent(String.self, forKey: .userId)) ?? ""
        let name = (try? c.decodeIfPresent(String.self, forKey: .name))?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        self.name = name.isEmpty ? FamilyText.impoUser : name
        imageUrl = (try? c.decodeIfPresent(String.self, forKey: .imageUrl)).flatMap { $0?.isEmpty == false ? $0 : nil }
        isSelf = (try? c.decodeIfPresent(Bool.self, forKey: .isSelf)) ?? false
        isPro = (try? c.decodeIfPresent(Bool.self, forKey: .isPro)) ?? false
    }

    public func encode(to encoder: any Encoder) throws {
        var c = encoder.container(keyedBy: CodingKeys.self)
        try c.encode(userId, forKey: .userId); try c.encode(name, forKey: .name)
        try c.encodeIfPresent(imageUrl, forKey: .imageUrl); try c.encode(isSelf, forKey: .isSelf)
        if isPro { try c.encode(true, forKey: .isPro) }
    }
}

/// Someone in one of the reader's Groups (contracts/family.md, People you know).
public struct KnownPerson: Codable, Equatable, Identifiable, Sendable {
    public let person: FamilyPerson
    public let groups: [String]
    public var id: String { person.userId }

    public init(person: FamilyPerson, groups: [String]) {
        self.person = person; self.groups = groups
    }

    private enum CodingKeys: String, CodingKey { case person, groups }
    public init(from decoder: any Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        person = try c.decode(FamilyPerson.self, forKey: .person)
        groups = (try? c.decodeIfPresent([String].self, forKey: .groups)) ?? []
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
    /// The Group's own picture; nil draws its members' faces.
    public let picture: GroupPicture?
    public let memberLimit: Int
    /// The Group has a Boost that counts now (contracts/family.md, Boost).
    public let boosted: Bool
    /// How many Boosts count on it now; 0 when Not boosted.
    public let boosts: Int

    public init(id: String, name: String, role: String, owner: FamilyPerson, members: Int = 1, pending: Int = 0, createdAt: String? = nil, sharesLocation: Bool = false,
                photoSharing: FamilyPhotoSharing = .off, picture: GroupPicture? = nil, memberLimit: Int = FamilyRules.memberLimit,
                boosted: Bool = false, boosts: Int = 0) {
        self.id = id; self.name = name; self.role = role; self.owner = owner; self.members = members; self.pending = pending; self.createdAt = createdAt
        self.sharesLocation = sharesLocation; self.photoSharing = photoSharing; self.picture = picture; self.memberLimit = memberLimit
        self.boosted = boosted; self.boosts = boosts
    }

    private enum CodingKeys: String, CodingKey { case id, name, role, owner, members, pending, createdAt, sharesLocation, photoSharing, picture, memberLimit, boosted, boosts }
    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decode(String.self, forKey: .id); name = try c.decode(String.self, forKey: .name); role = try c.decode(String.self, forKey: .role)
        owner = try c.decode(FamilyPerson.self, forKey: .owner); members = try c.decode(Int.self, forKey: .members); pending = try c.decode(Int.self, forKey: .pending)
        createdAt = try c.decodeIfPresent(String.self, forKey: .createdAt)
        sharesLocation = try c.decodeIfPresent(Bool.self, forKey: .sharesLocation) ?? false
        // Off until the member turns it on; a server from before Shared photos has no field.
        photoSharing = (try? c.decodeIfPresent(FamilyPhotoSharing.self, forKey: .photoSharing)) ?? .off
        picture = (try? c.decodeIfPresent(GroupPicture.self, forKey: .picture)) ?? nil
        memberLimit = (try? c.decodeIfPresent(Int.self, forKey: .memberLimit)).flatMap { $0 } ?? FamilyRules.memberLimit
        boosts = try max(0, c.decodeIfPresent(Int.self, forKey: .boosts) ?? 0)
        boosted = try c.decodeIfPresent(Bool.self, forKey: .boosted) ?? (boosts > 0)
    }

    public func withLocationSharing(_ sharing: Bool) -> Family {
        Family(id: id, name: name, role: role, owner: owner, members: members, pending: pending, createdAt: createdAt,
               sharesLocation: sharing, photoSharing: photoSharing, picture: picture, memberLimit: memberLimit, boosted: boosted, boosts: boosts)
    }

    public var placesLeft: Int { max(0, memberLimit - max(0, members - 1) - pending) }

    /// The reader created this Family: they manage membership and may dissolve it, and cannot leave.
    public var isFamilyOwner: Bool { role == "owner" }
    public var managesGroup: Bool { role == "owner" || role == "admin" }
}

public struct FamilyMember: Decodable, Equatable, Identifiable, Sendable {
    public let id: String
    /// "active" or "pending".
    public let status: String
    /// "owner" only for the Family owner.
    public let role: String
    public let person: FamilyPerson?
    /// The masked contact an invite went to; nil for the Family owner.
    public let contact: String?
    public let invitedAt: String?
    public let joinedAt: String?
    public let expiresAt: String?
    /// How a pending invite reaches the person: "app", "email" or "text" (the owner texts the link); nil when active.
    public let delivery: String?
    /// This member's Boosts that count on the Group now: 0, 1 or 2.
    public let boosts: Int

    public init(id: String, status: String, role: String = "member", person: FamilyPerson? = nil, contact: String? = nil,
                invitedAt: String? = nil, joinedAt: String? = nil, expiresAt: String? = nil, delivery: String? = nil, boosts: Int = 0) {
        self.id = id; self.status = status; self.role = role; self.person = person; self.contact = contact
        self.invitedAt = invitedAt; self.joinedAt = joinedAt; self.expiresAt = expiresAt; self.delivery = delivery; self.boosts = boosts
    }

    private enum CodingKeys: String, CodingKey { case id, status, role, person, contact, invitedAt, joinedAt, expiresAt, delivery, boosts }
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
        delivery = (try? c.decodeIfPresent(String.self, forKey: .delivery)).flatMap { $0 }
        boosts = max(0, (try? c.decodeIfPresent(Int.self, forKey: .boosts)).flatMap { $0 } ?? 0)
    }

    public var isPending: Bool { status != "active" }
    public var awaitsText: Bool { isPending && delivery == "text" }
    public var isFamilyOwner: Bool { role == "owner" }
    public var isGroupAdmin: Bool { role == "admin" }
    public var isBooster: Bool { !isPending && boosts > 0 }
    public var isPro: Bool { !isPending && person?.isPro == true }
    public var title: String { person?.name ?? contact ?? FamilyText.impoUser }
}

public enum FamilyInviteContact: Equatable, Sendable {
    case email(String)
    case phone(String)
    case person(FamilyPerson)

    fileprivate func json(awaitAccount: Bool) -> JSONValue {
        switch self {
        case .email(let value): .object(["email": .string(value)])
        case .phone(let value): awaitAccount ? .object(["phone": .string(value), "awaitAccount": .bool(true)]) : .object(["phone": .string(value)])
        case .person(let person): .object(["userId": .string(person.userId)])
        }
    }
}

public struct FamilyInvite: Decodable, Equatable, Identifiable, Sendable {
    public let id: String
    public let familyName: String
    public let from: FamilyPerson
    public let invitedAt: String?
    public let expiresAt: String?
    public let people: [GroupInvitePreview.Group.Person]
    public let picture: GroupPicture?

    public init(id: String, familyName: String, from: FamilyPerson, invitedAt: String? = nil, expiresAt: String? = nil,
                people: [GroupInvitePreview.Group.Person] = [], picture: GroupPicture? = nil) {
        self.id = id; self.familyName = familyName; self.from = from; self.invitedAt = invitedAt; self.expiresAt = expiresAt
        self.people = people; self.picture = picture
    }

    private enum CodingKeys: String, CodingKey { case id, family, from, invitedAt, expiresAt }
    private struct Named: Decodable {
        let name: String?
        let people: [GroupInvitePreview.Group.Person]?
        let picture: GroupPicture?
        private enum CodingKeys: String, CodingKey { case name, people, picture }
        init(from decoder: any Decoder) throws {
            let c = try decoder.container(keyedBy: CodingKeys.self)
            name = try? c.decodeIfPresent(String.self, forKey: .name)
            people = try? c.decodeIfPresent([GroupInvitePreview.Group.Person].self, forKey: .people)
            picture = (try? c.decodeIfPresent(GroupPicture.self, forKey: .picture)) ?? nil
        }
    }
    public init(from decoder: any Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decode(String.self, forKey: .id)
        let group = (try? c.decodeIfPresent(Named.self, forKey: .family)) ?? nil
        let name = group?.name?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        people = group?.people ?? []
        picture = group?.picture
        familyName = name.isEmpty ? FamilyText.familyFallbackName : name
        from = (try? c.decodeIfPresent(FamilyPerson.self, forKey: .from)) ?? FamilyPerson(userId: "", name: FamilyText.impoUser)
        invitedAt = try? c.decodeIfPresent(String.self, forKey: .invitedAt)
        expiresAt = try? c.decodeIfPresent(String.self, forKey: .expiresAt)
    }
}

public struct GroupTemplate: Codable, Equatable, Identifiable, Sendable {
    public struct Skill: Codable, Equatable, Identifiable, Sendable {
        public let id: String
        public let file: String
        public let command: String
        public let description: String
    }

    /// A Trigger the template offers; it runs in the Group's time zone.
    public struct Schedule: Codable, Equatable, Identifiable, Sendable {
        public struct When: Codable, Equatable, Sendable {
            /// "daily" or "weekly".
            public let frequency: String
            /// Local "HH:mm".
            public let time: String
            /// ISO weekdays, Monday 1 through Sunday 7; empty for daily.
            public let weekdays: [Int]
        }
        public let id: String
        public let title: String
        public let goal: String
        /// "run" (Impo does the goal and posts to the Feed) or "notify" (a reminder).
        public let action: String
        public let schedule: When
    }

    public struct Section: Codable, Equatable, Sendable {
        public let id: String
        public let name: String

        public init(id: String, name: String) { self.id = id; self.name = name }
    }

    public let id: String
    public let name: String
    public let description: String
    public let icon: String
    public let instructions: String
    public let skills: [Skill]
    public let googleDrive: Bool
    public let picture: GroupPicture?
    public let names: [String]
    /// App connections the Group would use, as toolkit slugs (e.g. "googlecalendar").
    public let connectors: [String]
    public let schedules: [Schedule]
    public let section: Section?
    public let help: String?
    public let openers: [String]

    private enum CodingKeys: String, CodingKey {
        case id, name, description, icon, instructions, skills, googleDrive, picture, names, connectors, schedules, section, help, openers
    }
    public init(from decoder: any Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decode(String.self, forKey: .id); name = try c.decode(String.self, forKey: .name)
        description = try c.decode(String.self, forKey: .description); icon = try c.decode(String.self, forKey: .icon)
        instructions = try c.decode(String.self, forKey: .instructions); skills = try c.decode([Skill].self, forKey: .skills)
        googleDrive = try c.decode(Bool.self, forKey: .googleDrive)
        picture = (try? c.decodeIfPresent(GroupPicture.self, forKey: .picture)) ?? nil
        names = (try? c.decodeIfPresent([String].self, forKey: .names)) ?? []
        connectors = (try? c.decodeIfPresent([String].self, forKey: .connectors)) ?? []
        schedules = (try? c.decodeIfPresent([Schedule].self, forKey: .schedules)) ?? []
        section = (try? c.decodeIfPresent(Section.self, forKey: .section)) ?? nil
        help = (try? c.decodeIfPresent(String.self, forKey: .help)) ?? nil
        openers = (try? c.decodeIfPresent([String].self, forKey: .openers)) ?? []
    }

    public init(id: String, name: String, description: String, icon: String, instructions: String, skills: [Skill], googleDrive: Bool,
                picture: GroupPicture? = nil, names: [String] = [], connectors: [String] = [], schedules: [Schedule] = [],
                section: Section? = nil, help: String? = nil, openers: [String] = []) {
        self.id = id; self.name = name; self.description = description; self.icon = icon; self.instructions = instructions
        self.skills = skills; self.googleDrive = googleDrive; self.picture = picture; self.names = names
        self.connectors = connectors; self.schedules = schedules
        self.section = section; self.help = help; self.openers = openers
    }
}

/// `POST /family/setup`: what to apply from a template to the Group the client names.
public struct GroupSetupInput: Equatable, Sendable {
    public let clientRequestId: String
    public let template: String
    public let personality: Bool
    public let skills: [String]
    public let schedules: [String]
    /// nil leaves the picture; `.some(nil)` clears it.
    public let picture: GroupPicture??
    public let name: String?
    public let timeZone: String

    public init(clientRequestId: String, template: String, personality: Bool, skills: [String], schedules: [String],
                picture: GroupPicture?? = nil, name: String? = nil, timeZone: String) {
        self.clientRequestId = clientRequestId; self.template = template; self.personality = personality; self.skills = skills
        self.schedules = schedules; self.picture = picture; self.name = name; self.timeZone = timeZone
    }

    public var json: JSONValue {
        var body: [String: JSONValue] = [
            "clientRequestId": .string(clientRequestId), "template": .string(template), "personality": .bool(personality),
            "skills": .array(skills.map(JSONValue.string)), "schedules": .array(schedules.map(JSONValue.string)), "timeZone": .string(timeZone),
        ]
        if let picture { body["picture"] = picture?.json ?? .null }
        if let name { body["name"] = .string(name) }
        return .object(body)
    }
}

public struct GroupSetupResult: Decodable, Equatable, Sendable {
    public struct Skill: Decodable, Equatable, Sendable {
        public let id: String
        public let file: String
        /// False when the Group already had a skill file of that name.
        public let added: Bool
    }
    public struct Schedule: Decodable, Equatable, Sendable {
        public let id: String
        public let scheduleId: String?
        /// e.g. "schedule_limit" when the space already has 10 upcoming Triggers.
        public let error: String?
    }
    public let family: Family
    public let personality: Bool
    public let skills: [Skill]
    public let schedules: [Schedule]
    public let connectors: [String]
}

public struct FamilyCreateInput: Equatable, Sendable {
    public struct Template: Equatable, Sendable {
        public let id: String
        public let instructions: String?
        public let skills: [String]?

        public init(id: String, instructions: String? = nil, skills: [String]? = nil) {
            self.id = id
            self.instructions = instructions
            self.skills = skills
        }
    }

    public let name: String
    public let initialInvite: FamilyInviteContact
    public let template: Template?

    public init(name: String, initialInvite: FamilyInviteContact, template: Template? = nil) {
        self.name = name
        self.initialInvite = initialInvite
        self.template = template
    }

    public var json: JSONValue {
        var body: [String: JSONValue] = ["name": .string(name), "initialInvite": initialInvite.json(awaitAccount: true)]
        if let template {
            var selection: [String: JSONValue] = ["id": .string(template.id)]
            if let instructions = template.instructions { selection["instructions"] = .string(instructions) }
            if let skills = template.skills { selection["skills"] = .array(skills.map(JSONValue.string)) }
            body["template"] = .object(selection)
        }
        return .object(body)
    }
}

public struct FamilyCreation: Decodable, Sendable {
    public let family: Family
    public let initialInvite: FamilyMember?
}

public extension InstantClient {
    func contexts() async throws -> [OwnerContext] {
        struct Response: Decodable { let contexts: [OwnerContext] }
        let response: Response = try await send("GET", ["contexts"])
        return response.contexts
    }

    func family() async throws -> Family? { try await familyState().family }
    /// The Family `Impo-Owner` names (without it, the person's first Family) and whether this person may create one
    func familyState() async throws -> FamilyState {
        try await send("GET", ["family"])
    }
    func createFamily(_ input: FamilyCreateInput) async throws -> FamilyCreation {
        try await owner(nil).send("POST", ["family"], body: input.json)
    }
    func groupTemplates() async throws -> [GroupTemplate] {
        struct Response: Decodable { let templates: [GroupTemplate] }
        let response: Response = try await owner(nil).send("GET", ["group-templates"])
        return response.templates
    }
    func renameFamily(name: String) async throws -> Family {
        let response: FamilyResponse = try await send("PATCH", ["family"], body: .object(["name": .string(name)]))
        return response.family
    }
    /// Sets the Group's picture, or with nil draws its members' faces again (any member may).
    func setGroupPicture(_ picture: GroupPicture?) async throws -> Family {
        let response: FamilyResponse = try await send("PATCH", ["family"], body: .object(["picture": picture?.json ?? .null]))
        return response.family
    }
    /// Applies a template to the Group this client names (the Group owner only).
    func setUpGroup(_ input: GroupSetupInput) async throws -> GroupSetupResult {
        try await send("POST", ["family", "setup"], body: input.json)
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

    @discardableResult
    func setGroupMuted(_ muted: Bool) async throws -> Bool {
        struct Response: Decodable { let muted: Bool }
        let response: Response = try await send("PUT", ["family", "mute"], body: .object(["muted": .bool(muted)]))
        return response.muted
    }

    func transferFamily(to memberId: String) async throws {
        let _: JSONValue = try await send("POST", ["family", "transfer"], body: .object(["memberId": .string(memberId)]))
    }

    func familyMembers() async throws -> [FamilyMember] {
        struct Response: Decodable { let members: [FamilyMember] }
        let response: Response = try await send("GET", ["family", "members"])
        return response.members
    }
    func inviteFamilyMember(_ contact: FamilyInviteContact, awaitAccount: Bool = false) async throws -> FamilyMember {
        struct Response: Decodable { let member: FamilyMember }
        let body = contact.json(awaitAccount: awaitAccount)
        let response: Response = try await send("POST", ["family", "members"], body: body)
        return response.member
    }
    func knownPeople() async throws -> [KnownPerson] {
        struct Response: Decodable { let people: [KnownPerson] }
        let response: Response = try await owner(nil).send("GET", ["family", "people"])
        return response.people
    }
    @discardableResult
    func setFamilyMemberRole(id: String, admin: Bool) async throws -> FamilyMember {
        struct Response: Decodable { let member: FamilyMember }
        let response: Response = try await send("PATCH", ["family", "members", id], body: .object(["role": .string(admin ? "admin" : "member")]))
        return response.member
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
    public let canCreate: Bool
    public init(family: Family?, canCreate: Bool) {
        self.family = family; self.canCreate = canCreate
    }
    private enum CodingKeys: String, CodingKey { case family, canCreate }
    public init(from decoder: any Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        family = try c.decodeIfPresent(Family.self, forKey: .family)
        canCreate = (try? c.decodeIfPresent(Bool.self, forKey: .canCreate)) == true
    }
}
private struct FamilyStatus: Decodable { let status: String? }

/// What the person may do in the Family, by role (contracts/family.md, Roles and rules).
public enum FamilyRules {
    public static let nameLimit = 60
    /// Members and pending invites, the Family owner not counted.
    public static let memberLimit = 100

    /// The trimmed name to send, or nil when the server would answer `invalid_name`.
    public static func validName(_ raw: String) -> String? {
        let name = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !name.isEmpty, name.count <= nameLimit, !name.contains("\u{0}") else { return nil }
        return name
    }

    /// The Family owner and admins invite (contracts/family.md, Roles and rules).
    public static func canInvite(_ family: Family?) -> Bool { family?.managesGroup == true }
    /// The Family owner and admins remove members and cancel invites; nobody removes the Family owner.
    public static func canRemove(_ member: FamilyMember, in family: Family?) -> Bool {
        family?.managesGroup == true && !member.isFamilyOwner && member.person?.isSelf != true
    }
    public static func canLeave(_ family: Family?) -> Bool { family.map { !$0.isFamilyOwner } ?? false }
    public static func canSetAdmin(_ member: FamilyMember, in family: Family?) -> Bool {
        canRemove(member, in: family) && member.status == "active" && member.person != nil
    }
    public static func canTransfer(to member: FamilyMember, in family: Family?) -> Bool {
        family?.isFamilyOwner == true && canSetAdmin(member, in: family)
    }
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
    /// Every Family in a context list, oldest first, as the server lists them.
    public static func familyContexts(_ contexts: [OwnerContext]) -> [OwnerContext] { contexts.filter(\.isFamily) }

    /// Where a tapped alert opens (contracts/family.md, Notifications): in the active context, after a switch
    /// to the context it names (nil is Personal), nowhere when that context is gone, or later once the
    /// context list has loaded.
    /// When the signed-in account's kept contexts name the target, callers can pass that match with `familyGate`
    /// enabled while the profile refreshes. Otherwise, the decision waits for this launch's profile and context list.
    /// `personalOpen` is false for someone with only a Family, who has no Personal space to open.
    /// `switched`: this alert already switched once and the app is not in its context now (a refusal moved it
    /// back), so it opens nothing instead of switching again.
    public static func pushContext(routeOwner: String?, activeOwner: String?, contexts: [OwnerContext]?, familyGate: Bool? = true,
                                   personalOpen: Bool = true, switched: Bool = false) -> PushContextDecision {
        guard let routeOwner = routeOwner?.lowercased() else { return .current }
        if routeOwner == activeOwner?.lowercased() { return .current }
        guard let familyGate else { return .waiting }
        guard familyGate else { return activeOwner == nil ? .current : .waiting }
        guard let contexts else { return .waiting }
        guard let context = contexts.first(where: { $0.ownerId.lowercased() == routeOwner }) else { return .unavailable }
        if !context.isFamily, !personalOpen { return .unavailable }
        if !context.isFamily, activeOwner == nil { return .current }
        return switched ? .unavailable : .switchTo(context.isFamily ? context.ownerId : nil)
    }
}

public enum PushContextDecision: Equatable, Sendable {
    case current, waiting, unavailable
    /// The owner to switch to; nil is Personal.
    case switchTo(String?)
}

/// Product copy for Family, shared by views and tests.
public enum FamilyText {
    public static let personal = String(localized: "Personal", bundle: .module)
    public static let family = String(localized: "Group", bundle: .module)
    public static let familyFallbackName = String(localized: "Group", bundle: .module)
    public static let impoUser = String(localized: "Impo user", bundle: .module)
    public static let formerMember = String(localized: "Former member", bundle: .module)
    public static let invalidName = String(localized: "Enter a name of 1 to 60 characters.", bundle: .module)
    public static func expires(_ date: String) -> String { String(localized: "Expires \(String(describing: date))", bundle: .module) }

    public static func inviteMessage(family: String, code: GroupCode) -> String {
        String(localized: "groupInvite.message", defaultValue: "Download or open Impo\n\(code.link)\nJoin “\(family)” with code \(code.value)", bundle: .module)
    }
    public static let unavailable = String(localized: "This group is no longer available. You're back in Personal.", bundle: .module)
    /// For someone with only a Family: there is no Personal space to be back in.
    public static let unavailableWithoutPersonal = String(localized: "This group is no longer available.", bundle: .module)
    public static let familyLeft = String(localized: "You're back in Personal.", bundle: .module)
    public static func stillUnavailable(_ name: String) -> String { String(localized: "\(String(describing: name)) is still unavailable. Its waiting items stay on this iPhone.", bundle: .module) }
    public static func strandedDetail(rewinds: Bool, message: Bool) -> String {
        let what = [rewinds ? String(localized: "Rewind audio", bundle: .module) : nil, message ? String(localized: "a message", bundle: .module) : nil].compactMap { $0 }.formatted(.list(type: .and))
        return String(localized: "Waiting to send: \(what). Rejoin the group to send.", bundle: .module)
    }
    public static let deleteStrandedWarning = String(localized: "Permanently deletes unsent work from this device.", bundle: .module)

    public static let dissolveTitle = String(localized: "Delete this group?", bundle: .module)
    public static func inviteAccess(_ date: String) -> String { String(localized: "groupRules.inviteAccess", defaultValue: "Anyone with this code can join until \(date).", bundle: .module) }
    public static let noGroup = String(localized: "groupRules.noGroup", defaultValue: "Circle invitations appear here.", bundle: .module)
    public static let joinPrompt = String(localized: "groupRules.joinPrompt", defaultValue: "Enter or paste your invite code.", bundle: .module)
    public static let joinSignIn = String(localized: "groupRules.joinSignIn", defaultValue: "After checking the code, sign in to join.", bundle: .module)
    public static let photosVisible = String(localized: "groupRules.photosVisible", defaultValue: "Everyone in the group sees the photos you share", bundle: .module)
    public static let sharedChat = String(localized: "groupRules.sharedChat", defaultValue: "Everyone in this Circle can see its messages and files", bundle: .module)
    public static let ownerOnly = String(localized: "groupRules.ownerOnly", defaultValue: "Only the owner and admins can change this", bundle: .module)
    public static let connections = String(localized: "groupRules.connections", defaultValue: "Everyone in the group can use these apps through Impo", bundle: .module)
    public static let logins = String(localized: "groupRules.logins", defaultValue: "Everyone in the group can have Impo sign in with these", bundle: .module)
    public static let language = String(localized: "groupRules.language", defaultValue: "Only for this group", bundle: .module)
    public static let knowledge = String(localized: "groupRules.knowledge", defaultValue: "Everyone in the group can read and edit this", bundle: .module)
    public static let momentsEmpty = String(localized: "groupRules.momentsEmpty", defaultValue: "What matters in this group shows up here.", bundle: .module)
    public static let momentsConnect = String(localized: "groupRules.momentsConnect", defaultValue: "Connect a calendar or mailbox", bundle: .module)
    public static let ownUsage = String(localized: "groupRules.ownUsage", defaultValue: "This Circle has its own weekly allowance", bundle: .module)
    public static let askActive = String(localized: "groupRules.askActive", defaultValue: "Your next message goes to Impo.", bundle: .module)
    public static let createRules = [
        String(localized: "groupRules.inviteOnly", defaultValue: "Only people you invite can join", bundle: .module),
        sharedChat,
        String(localized: "groupRules.privateCreate", defaultValue: "Your own chats and Rewind stay private", bundle: .module),
        ownUsage,
    ]
    public static let joinRules = [
        sharedChat,
        String(localized: "groupRules.privateJoin", defaultValue: "Your own chats, photos and Rewind stay private", bundle: .module),
        String(localized: "groupRules.locationPrivate", defaultValue: "Your location is off until you share it", bundle: .module),
        ownUsage,
    ]
    public static let askRules = [
        String(localized: "groupRules.askLogo", defaultValue: "Tap the Impo logo to ask Impo", bundle: .module),
        String(localized: "groupRules.askVisible", defaultValue: "Everyone sees the question and the answer", bundle: .module),
        String(localized: "groupRules.askReturn", defaultValue: "Tap it again to go back to the group chat", bundle: .module),
    ]
    public static let moveRules = [
        String(localized: "groupRules.moveUse", defaultValue: "Everyone in the group can use it", bundle: .module),
        String(localized: "groupRules.moveShares", defaultValue: "People you shared it with lose access", bundle: .module),
        String(localized: "groupRules.moveBack", defaultValue: "You can't move it back", bundle: .module),
    ]
    public static func photoRules(onPhone: Bool) -> [String] {
        [photosVisible, String(localized: "groupRules.photosAsk", defaultValue: "They can ask Impo about them", bundle: .module),
         onPhone ? String(localized: "groupRules.photosOriginals", defaultValue: "Originals stay on your phone", bundle: .module)
             : String(localized: "groupRules.photosDevice", defaultValue: "Originals stay on your device", bundle: .module)]
    }

    public static func locationSharingDetail(sharing: Bool) -> String {
        sharing ? String(localized: "groupRules.locationOn", defaultValue: "Everyone in the group sees you on the map", bundle: .module)
            : String(localized: "groupRules.locationOff", defaultValue: "Nobody in the group sees where you are", bundle: .module)
    }
    public static let dissolveWarning = String(localized: "groupRules.delete", defaultValue: "Deletes everything in this group for everyone. You can't undo this.", bundle: .module)
    public static let leaveWarning = String(localized: "You lose access at once. Everything you wrote stays in the group.", bundle: .module)

    /// Who made a listed item, for its caption: someone else's name in a Family; nil for the reader's own and in Personal.
    public static func byline(_ author: MessageAuthor?) -> String? {
        guard let author, !author.isSelf else { return nil }
        return author.name
    }

    /// Who recorded a Rewind, in its list row and its detail header alike: "Recorded by Alice" for someone else's Family
    /// Rewind; nil for the reader's own and in Personal. The same copy as Android and Web (contracts/family.md, Authorship).
    public static func recordedBy(_ author: MessageAuthor?) -> String? { byline(author).map { String(localized: "Recorded by \(String(describing: $0))", bundle: .module) } }

    public static func open(_ name: String) -> String { String(localized: "Open \(String(describing: name))", bundle: .module) }
    public static func joinedOffer(_ name: String) -> String { String(localized: "You joined \(String(describing: name)).", bundle: .module) }
    /// The member list's heading: the people who joined, without invites that still wait.
    public static func people(_ count: Int) -> String { String(localized: "\(count) people", bundle: .module) }
    public static func invitedBy(_ invite: FamilyInvite) -> String { String(localized: "\(String(describing: invite.from.name)) invited you to \(String(describing: invite.familyName))", bundle: .module) }

    // What a page says while a Family is open, where the person could otherwise share something without knowing.
    public static func agentNote(_ family: String) -> String { String(localized: "This agent belongs to \(String(describing: family)). Everyone in the group talks to it, and a change here changes it for all of you.", bundle: .module) }
    public static func photosNote(_ family: String) -> String { String(localized: "Only you see your photos. \(String(describing: family)) and its agent never do.", bundle: .module) }
    public static func roleLabel(_ member: FamilyMember) -> String {
        roleLabel(role: member.role, pending: member.isPending)
    }
    public static func roleLabel(role: String?, pending: Bool = false) -> String {
        if role == "owner" { return String(localized: "Group owner", bundle: .module) }
        if pending { return String(localized: "Invited", bundle: .module) }
        return role == "admin" ? String(localized: "Admin", bundle: .module) : String(localized: "Member", bundle: .module)
    }

    /// The person-facing message for a Family route's error (contracts/family.md, Errors).
    public static func message(for error: any Error, fallback: String? = nil) -> String {
        let fallback = fallback ?? String(localized: "Something went wrong. Please try again.", bundle: .module)
        guard let error = error as? InstantAPIError else {
            if error is URLError { return String(localized: "Couldn't reach Impo. Check your connection and try again.", bundle: .module) }
            return fallback
        }
        switch error.code {
        case "invalid_name": return invalidName
        case "family_owner_only": return error.message.isEmpty ? String(localized: "Only the group owner or an admin can do that.", bundle: .module) : error.message
        case "owner_unavailable": return unavailable
        case "not_found": return String(localized: "This is no longer available.", bundle: .module)
        case "family_exists": return String(localized: "You're already in a group.", bundle: .module)
        case "already_member": return String(localized: "That person is already in the group or has an invite.", bundle: .module)
        case "already_in_family": return String(localized: "You're already in a group. Leave it before you join another.", bundle: .module)
        case "family_creation_limit": return String(localized: "You can own up to 30 groups.", bundle: .module)
        case "no_free_boost": return String(localized: "All your Boosts are in use.", bundle: .module)
        case "member_limit": return String(localized: "A group can have up to 100 members and invites.", bundle: .module)
        case "family_owner_cannot_leave": return error.message.isEmpty ? String(localized: "Make another member the owner before leaving the group.", bundle: .module) : error.message
        case "family_owner": return String(localized: "You own a group. Transfer ownership or delete the group before deleting your account.", bundle: .module)
        case "already_family_gadget": return String(localized: "This gadget already belongs to the group.", bundle: .module)
        case "family_gadget": return String(localized: "Group gadgets can't be shared person to person.", bundle: .module)
        case "family_unavailable": return String(localized: "Group is unavailable right now. Please try again.", bundle: .module)
        default: return error.message.isEmpty ? fallback : error.message
        }
    }
}

public extension Notification.Name {
    /// A request answered 403 `owner_unavailable`: the app falls back to Personal (contracts/family.md, Active context).
    static let instantOwnerUnavailable = Notification.Name("ai.impo.ownerUnavailable")
}
