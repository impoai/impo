import Foundation

public struct MessageSyncPage: Decodable, Sendable {
    public let version: Int
    public let nextCursor: String?
    public let spaces: [MessageSyncSpace]
    public let changes: [MessageSyncChange]
}

public struct MessageSyncSpace: Codable, Equatable, Sendable {
    public let ownerId: String
    public let kind: String
    public let name: String?
    public let role: String?
    public let membershipId: String?
    public let conversationId: String?
    public let lastReadSequence: Int
    public let unreadCount: Int
    /// The sequence of the newest unread message, 0 when nothing is unread; nil from a server before this field
    /// (contracts/message-sync.md).
    public let newestUnreadSequence: Int?
}

public struct MessageSyncGap: Codable, Equatable, Sendable {
    public let afterSequence: Int
    public let beforeSequence: Int

    public init(afterSequence: Int, beforeSequence: Int) {
        self.afterSequence = afterSequence
        self.beforeSequence = beforeSequence
    }
}

public struct MessageSyncDeletion: Decodable, Sendable {
    public let id: String
    public let sequence: Int
}

public struct MainChatAuthorsPage: Decodable, Sendable {
    public struct Entry: Decodable, Sendable {
        public let id: String
        public let sequence: Int
        public let author: MessageAuthor
    }

    public let conversationId: String?
    public let messages: [Entry]
}

public struct MessageSyncChange: Decodable, Sendable {
    public let ownerId: String
    public let conversationId: String
    public let messages: [ConversationMessage]
    public let rawMessages: [Data]
    public let activeSubmissions: [ActiveSubmission]
    public let deleted: [MessageSyncDeletion]
    public let gap: MessageSyncGap?

    private enum CodingKeys: String, CodingKey {
        case ownerId, conversationId, messages, activeSubmissions, deleted, gap
    }

    public init(from decoder: any Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        ownerId = try container.decode(String.self, forKey: .ownerId)
        conversationId = try container.decode(String.self, forKey: .conversationId)
        activeSubmissions = try container.decode([ActiveSubmission].self, forKey: .activeSubmissions)
        deleted = try container.decode([MessageSyncDeletion].self, forKey: .deleted)
        gap = try container.decodeIfPresent(MessageSyncGap.self, forKey: .gap)
        let encoder = JSONEncoder()
        let encoded = try container.decode([JSONValue].self, forKey: .messages).map { try encoder.encode($0) }
        rawMessages = encoded
        let messageDecoder = JSONDecoder()
        messages = try encoded.map { try messageDecoder.decode(ConversationMessage.self, from: $0) }
    }
}

public extension InstantClient {
    func mainChatAuthors(sequences: [Int]) async throws -> MainChatAuthorsPage {
        try await send("GET", ["conversation"], query: [.init(name: "authorSequences", value: sequences.map(String.init).joined(separator: ","))])
    }

    func messageSync(since: Int, cursor: String? = nil, usage: Bool = false) async throws -> MessageSyncPage {
        var query = [URLQueryItem(name: "since", value: String(since))]
        if let cursor { query.append(.init(name: "cursor", value: cursor)) }
        if usage { query.append(.init(name: "usage", value: "true")) }
        return try await send("GET", ["sync"], query: query)
    }
}
