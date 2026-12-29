import Foundation

/// One Boost that counts on the Family the request names (contracts/family.md, Boost).
public struct GroupBoost: Decodable, Equatable, Identifiable, Sendable {
    public let id: String
    /// The booster.
    public let person: FamilyPerson
    public let since: String
    /// Nil while it goes on; else the Group's weekly reset at which it ends.
    public let endsAt: String?

    public init(id: String, person: FamilyPerson, since: String, endsAt: String? = nil) {
        self.id = id; self.person = person; self.since = since; self.endsAt = endsAt
    }
}

/// Where a Boost goes at its Group's weekly reset. Stop with this `id` cancels the move.
public struct BoostMove: Decodable, Equatable, Identifiable, Sendable {
    public let id: String
    public let ownerId: String
    public let name: String?

    public init(id: String, ownerId: String, name: String?) { self.id = id; self.ownerId = ownerId; self.name = name }
    public func isTo(_ group: String) -> Bool { ownerId.lowercased() == group.lowercased() }
}

/// One of the reader's own Boosts that is in use, on any Group.
public struct PlacedBoost: Decodable, Equatable, Identifiable, Sendable {
    public let id: String
    /// The Group it is on.
    public let ownerId: String
    /// The Group's name; nil once that Group was deleted.
    public let name: String?
    public let picture: GroupPicture?
    public let since: String
    /// Nil while it goes on; else when it is free again, or when it moves to `next`.
    public let endsAt: String?
    /// The Group it moves to at `endsAt`.
    public let next: BoostMove?

    public init(id: String, ownerId: String, name: String?, picture: GroupPicture? = nil, since: String, endsAt: String? = nil, next: BoostMove? = nil) {
        self.id = id; self.ownerId = ownerId; self.name = name; self.picture = picture; self.since = since; self.endsAt = endsAt; self.next = next
    }

    private enum CodingKeys: String, CodingKey { case id, ownerId, name, picture, since, endsAt, next }
    public init(from decoder: any Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decode(String.self, forKey: .id)
        ownerId = try c.decode(String.self, forKey: .ownerId)
        name = try c.decodeIfPresent(String.self, forKey: .name)
        picture = (try? c.decodeIfPresent(GroupPicture.self, forKey: .picture)) ?? nil
        since = try c.decode(String.self, forKey: .since)
        endsAt = try c.decodeIfPresent(String.self, forKey: .endsAt)
        next = try c.decodeIfPresent(BoostMove.self, forKey: .next)
    }

    public var stoppable: Bool { endsAt == nil }
    public func isOn(_ group: String) -> Bool { ownerId.lowercased() == group.lowercased() }
}

/// The reader's own Boosts: 2 on Pro, none on Free.
public struct MyBoosts: Decodable, Equatable, Sendable {
    public let total: Int
    /// How many the reader can put on a Group now.
    public let free: Int
    /// The Boosts in use, newest first; empty on Free.
    public let placed: [PlacedBoost]

    public init(total: Int, free: Int, placed: [PlacedBoost] = []) {
        self.total = total; self.free = free; self.placed = placed
    }
}

/// `GET /family/boosts` and `POST /family/boosts`: the Boosts on the Group, oldest first, and the reader's own.
public struct FamilyBoosts: Decodable, Equatable, Sendable {
    public let boosts: [GroupBoost]
    public let mine: MyBoosts

    public init(boosts: [GroupBoost], mine: MyBoosts) { self.boosts = boosts; self.mine = mine }
}

/// What the reader's part of a Boost page offers (contracts/family.md, What people see).
public enum BoostOffer: Equatable, Sendable {
    /// Free: Boost this group opens the Pro paywall.
    case paywall
    /// Pro with a free Boost: Boost this group, with how many are free.
    case boost(free: Int, total: Int)
    /// Pro with no free Boost: All your Boosts are in use, then Your Boosts.
    case allInUse

    public init(_ mine: MyBoosts) {
        if mine.total <= 0 { self = .paywall }
        else if mine.free > 0 { self = .boost(free: mine.free, total: mine.total) }
        else { self = .allInUse }
    }
}

public enum BoostRules {
    /// The reader's own Boosts on this Group, ending ones included, in the server's order.
    public static func mine(_ mine: MyBoosts, on group: String) -> [PlacedBoost] {
        mine.placed.filter { $0.isOn(group) }
    }

    /// The reader's own Boosts on other Groups, which can move to this one.
    public static func movable(_ mine: MyBoosts, to group: String) -> [PlacedBoost] {
        mine.placed.filter { !$0.isOn(group) }
    }

    /// The reader's Boost that moves to this Group at the next reset.
    public static func coming(_ mine: MyBoosts, to group: String) -> PlacedBoost? {
        mine.placed.first { $0.next?.isTo(group) == true }
    }

    /// How many Boosts a booster has on the Group: a person with both shows "2 Boosts".
    public static func boosters(_ boosts: [GroupBoost]) -> [(person: FamilyPerson, count: Int, endsAt: String?)] {
        var order: [String] = []
        var grouped: [String: (person: FamilyPerson, count: Int, endsAt: String?)] = [:]
        for boost in boosts {
            let key = boost.person.userId.isEmpty ? boost.id : boost.person.userId
            if var entry = grouped[key] {
                entry.count += 1
                if entry.endsAt != nil { entry.endsAt = boost.endsAt }
                grouped[key] = entry
            } else {
                order.append(key)
                grouped[key] = (boost.person, 1, boost.endsAt)
            }
        }
        return order.compactMap { grouped[$0] }
    }
}

public extension InstantClient {
    /// The Boosts on the Group the client names, and the reader's own.
    func familyBoosts() async throws -> FamilyBoosts { try await send("GET", ["family", "boosts"]) }

    /// Puts one of the reader's free Boosts on the Group the client names. Only after the person's tap.
    /// With `expected`, the server answers 409 `boost_changed` and uses no Boost when the Group changed since that read.
    func boostFamily(expected: ExpectedBoosts? = nil) async throws -> FamilyBoosts {
        let body: [String: JSONValue] = expected.map {
            ["expected": .object(["boosts": .number(Double($0.boosts)), "resetsAt": .string($0.resetsAt)])]
        } ?? [:]
        return try await send("POST", ["family", "boosts"], body: .object(body))
    }

    /// Moves one of the reader's Boosts to the Group the client names, at the weekly reset of the Group it is on.
    func moveBoost(id: String) async throws -> FamilyBoosts {
        try await send("POST", ["family", "boosts", "move"], body: .object(["boostId": .string(id)]))
    }

    /// The reader's own Boosts, whichever space is open.
    func myBoosts() async throws -> MyBoosts {
        struct Response: Decodable { let mine: MyBoosts }
        let response: Response = try await owner(nil).send("GET", ["boosts"])
        return response.mine
    }

    /// Stop: the Boost keeps counting until the Group's weekly reset. Repeating it answers the same `endsAt`.
    func stopBoost(id: String) async throws -> MyBoosts {
        struct Response: Decodable { let mine: MyBoosts }
        let response: Response = try await owner(nil).send("DELETE", ["boosts", id])
        return response.mine
    }
}
