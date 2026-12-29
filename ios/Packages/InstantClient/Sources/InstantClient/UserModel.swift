import Foundation

/// The structured model of the user (contracts/user-model.md): the threads they are working on,
/// the commitments still open between them and others, and the people who matter to them.
public struct UserModel: Decodable, Equatable, Sendable {
    public struct Thread: Codable, Equatable, Identifiable, Sendable {
        public let id: String
        public let title: String
        public let summary: String?
        /// `active` or `paused`.
        public let status: String
        public let lastActivityAt: String
        public let endsAt: String?
        public let goal: Bool?
        public init(id: String, title: String, summary: String? = nil, status: String = "active", lastActivityAt: String, endsAt: String? = nil, goal: Bool? = nil) {
            self.id = id; self.title = title; self.summary = summary; self.status = status; self.lastActivityAt = lastActivityAt; self.endsAt = endsAt; self.goal = goal
        }
    }
    public struct Commitment: Decodable, Equatable, Identifiable, Sendable {
        public let id: String
        /// `mine` (the user owes the counterpart) or `theirs` (the counterpart owes the user).
        public let direction: String
        public let counterpart: String?
        public let what: String
        public let dueAt: String?
        /// `open`, `done` or `dropped`.
        public let status: String
        public let closedAt: String?
        public var isOpen: Bool { status == "open" }
        public init(id: String, direction: String, counterpart: String? = nil, what: String, dueAt: String? = nil, status: String = "open", closedAt: String? = nil) {
            self.id = id; self.direction = direction; self.counterpart = counterpart; self.what = what; self.dueAt = dueAt; self.status = status; self.closedAt = closedAt
        }
    }
    public struct Person: Decodable, Equatable, Identifiable, Sendable {
        public let id: String
        public let name: String
        public let relation: String?
        public init(id: String, name: String, relation: String? = nil) { self.id = id; self.name = name; self.relation = relation }
    }

    public let portrait: String
    public let threads: [Thread]
    public let commitments: [Commitment]
    public let people: [Person]
    public var isEmpty: Bool { threads.isEmpty && commitments.isEmpty && people.isEmpty }

    public init(portrait: String = "", threads: [Thread] = [], commitments: [Commitment] = [], people: [Person] = []) {
        self.portrait = portrait; self.threads = threads; self.commitments = commitments; self.people = people
    }

    private enum CodingKeys: String, CodingKey { case portrait, threads, commitments, people }
    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        portrait = try c.decodeIfPresent(String.self, forKey: .portrait) ?? ""
        threads = try c.decodeIfPresent([Thread].self, forKey: .threads) ?? []
        commitments = try c.decodeIfPresent([Commitment].self, forKey: .commitments) ?? []
        people = try c.decodeIfPresent([Person].self, forKey: .people) ?? []
    }

    /// What a user can close an open commitment as.
    public enum Closing: String, Sendable { case done, dropped }
    /// The rows a user can remove; the raw value is the path segment.
    public enum Kind: String, Sendable { case people, threads, commitments }
}

public extension InstantClient {
    /// `GET /user-model`: reading never creates anything.
    func userModel() async throws -> UserModel { try await send("GET", ["user-model"]) }

    /// Closes an open commitment and returns the whole model again; a commitment that is not open answers 404.
    func closeCommitment(_ id: String, as status: UserModel.Closing) async throws -> UserModel {
        try await send("PATCH", ["user-model", "commitments", id], body: .object(["status": .string(status.rawValue)]))
    }

    /// Checks a goal (thread) off and returns the whole model again.
    func finishGoal(_ id: String) async throws -> UserModel {
        try await send("PATCH", ["user-model", "threads", id], body: .object(["status": .string("done")]))
    }

    /// Removes a person, thread or commitment; the agent no longer sees it.
    func forgetUserModel(_ kind: UserModel.Kind, id: String) async throws {
        struct Receipt: Decodable { let status: String }
        let _: Receipt = try await send("DELETE", ["user-model", kind.rawValue, id])
    }
}
