import CryptoKit
import Foundation
import InstantClient

enum OutgoingStoredJSON {
    static let recoveryMessage = "Some saved messages could not be read. The original data is kept. You can still read available history. Reload saved messages before sending a new message."
    static func object(_ data: Data) -> [String: Any]? { (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] }
    static func array(_ data: Data) -> [Any]? { (try? JSONSerialization.jsonObject(with: data)) as? [Any] }
    static func decode<T: Decodable>(_ type: T.Type, _ value: Any) -> T? {
        guard let data = try? JSONSerialization.data(withJSONObject: value, options: .fragmentsAllowed) else { return nil }
        return try? JSONDecoder().decode(type, from: data)
    }
    static func encode<T: Encodable>(_ value: T) -> Any? {
        guard let data = try? JSONEncoder().encode(value) else { return nil }
        return try? JSONSerialization.jsonObject(with: data, options: .fragmentsAllowed)
    }
}

struct ConversationStore {
    static let terminalStatuses: Set<String> = ["completed", "failed", "cancelled"]
    /// Below this many pages the chat scrolls fine; older ones load on demand.
    static let pageSize = 10

    let directory: URL
    private let decoder = JSONDecoder()

    init(scope: String) {
        _ = Self.obsoleteRemoved
        directory = Self.base.appendingPathComponent(Self.name(for: scope), isDirectory: true)
        try? FileManager.default.createDirectory(at: directory.appendingPathComponent("messages", isDirectory: true), withIntermediateDirectories: true)
    }

    /// Scopes carry a URL and an account subject; the directory name must not.
    private static func name(for scope: String) -> String {
        SHA256.hash(data: Data(scope.utf8)).prefix(16).map { String(format: "%02x", $0) }.joined()
    }

    private static var support: URL { FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0] }
    /// Versioned: earlier caches hold widget tool parts that are no longer read (contracts/generated-ui.md).
    private static var base: URL { support.appendingPathComponent("Conversations-3", isDirectory: true) }
    /// Earlier caches are removed once per launch; their messages are read from the server again.
    private static let obsoleteRemoved: Void = {
        for name in ["Conversations", "Conversations-2"] { try? FileManager.default.removeItem(at: support.appendingPathComponent(name, isDirectory: true)) }
    }()

    /// Every account's stored conversation; used when the signed-in account changes.
    static func removeAll() { try? FileManager.default.removeItem(at: base) }

    /// Drops this conversation's messages; the next read starts from the server again.
    func reset() {
        try? FileManager.default.removeItem(at: directory)
        try? FileManager.default.createDirectory(at: directory.appendingPathComponent("messages", isDirectory: true), withIntermediateDirectories: true)
    }

    /// The server conversation these messages belong to.
    var conversationId: String? {
        get { try? String(contentsOf: directory.appendingPathComponent("conversation"), encoding: .utf8) }
        nonmutating set { try? newValue?.write(to: directory.appendingPathComponent("conversation"), atomically: true, encoding: .utf8) }
    }


    /// Every stored sequence, ascending.
    private var sequences: [Int] {
        let names = (try? FileManager.default.contentsOfDirectory(atPath: directory.appendingPathComponent("messages").path)) ?? []
        return names.compactMap { $0.hasSuffix(".json") ? Int($0.dropLast(5)) : nil }.sorted()
    }

    // A filename is not a cursor: a partial or obsolete cache entry must not
    // cause the next server read to skip messages this device never decoded.
    var newestSequence: Int? { newestValid(in: sequences, limit: 1).last?.sequence }

    /// Where the server read starts: the newest stored page again, because a message's `author` can change after
    /// it was sent (contracts/family.md: a rename, a deleted account), and a reply still to recover (`syncAfter`).
    /// Nil when nothing is stored: read the newest page.
    func readAfter(_ conversation: MessageStore) -> Int? {
        latest().first.map { conversation.syncAfter($0.sequence - 1) }
    }

    /// The newest `limit` messages, oldest first.
    func latest(_ limit: Int = pageSize) -> [ConversationMessage] {
        newestValid(in: sequences, limit: limit)
    }

    /// Up to `limit` messages below `sequence`, oldest first.
    func before(_ sequence: Int, limit: Int = pageSize) -> [ConversationMessage] {
        newestValid(in: sequences.filter { $0 < sequence }, limit: limit)
    }

    private func newestValid(in selected: [Int], limit: Int) -> [ConversationMessage] {
        guard limit > 0 else { return [] }
        var messages: [ConversationMessage] = []
        for sequence in selected.reversed() {
            guard let data = try? Data(contentsOf: file(sequence)),
                  let message = try? decoder.decode(ConversationMessage.self, from: data),
                  message.sequence == sequence, Self.isStorable(message) else { continue }
            messages.append(message)
            if messages.count == limit { break }
        }
        return messages.reversed()
    }

    private func file(_ sequence: Int) -> URL {
        directory.appendingPathComponent("messages", isDirectory: true).appendingPathComponent(String(format: "%012d.json", sequence))
    }

    /// Whether the oldest message of the conversation has been stored, so there
    /// is nothing older to fetch.
    var reachedStart: Bool {
        get { FileManager.default.fileExists(atPath: directory.appendingPathComponent("start").path) }
        nonmutating set {
            let marker = directory.appendingPathComponent("start")
            if newValue { FileManager.default.createFile(atPath: marker.path, contents: Data()) } else { try? FileManager.default.removeItem(at: marker) }
        }
    }


    /// Stores the finished messages of a page. A completed message with
    /// no content was not hydrated and may fill in later, so it is not stored.
    /// A failed or stopped reply is final even when empty.
    func store(_ page: ConversationPage) { store(messages: page.messages, raw: page.rawMessages) }
    func store(_ page: TaskConversationPage) { store(messages: page.messages, raw: page.rawMessages) }

    func store(messages: [ConversationMessage], raw: [Data]) {
        for (message, raw) in zip(messages, raw) where Self.isStorable(message) {
            let destination = file(message.sequence)
            if let existing = try? Data(contentsOf: destination),
               let decoded = try? decoder.decode(ConversationMessage.self, from: existing),
               decoded.sequence == message.sequence, Self.isStorable(decoded) {
                if decoded.author != message.author || (decoded.id == message.id && decoded.clientMessageId == nil && message.clientMessageId != nil),
                   let updated = Self.author(of: raw, in: existing) {
                    try? updated.write(to: destination, options: .atomic)
                }
                continue
            }
            try? raw.write(to: destination, options: .atomic)
        }
    }

    /// The stored JSON with the `author` the server sent in `read`, or without one when `read` has none.
    private static func author(of read: Data, in stored: Data) -> Data? {
        guard var message = (try? JSONSerialization.jsonObject(with: stored)) as? [String: Any],
              let source = (try? JSONSerialization.jsonObject(with: read)) as? [String: Any] else { return nil }
        message["author"] = source["author"]
        if message["id"] as? String == source["id"] as? String, message["role"] as? String == "user", source["role"] as? String == "user", message["clientMessageId"] as? String == nil,
           let clientMessageId = source["clientMessageId"] as? String { message["clientMessageId"] = clientMessageId }
        return try? JSONSerialization.data(withJSONObject: message)
    }

    static func isStorable(_ message: ConversationMessage) -> Bool {
        guard terminalStatuses.contains(message.status) else { return false }
        if message.role == "assistant" && message.status != "completed" { return true }
        // A gadget's Live session has no text; its origin is its content.
        if message.role == "user" && message.gadget != nil { return true }
        return !message.text.isEmpty || !message.files.isEmpty || !message.actions.isEmpty || !message.products.isEmpty || !message.browserViews.isEmpty
    }
}
