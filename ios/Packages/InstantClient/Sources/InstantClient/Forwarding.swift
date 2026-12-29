import Foundation

/// A file copied into another space (contracts/attachments.md, Copying into another space).
public struct CopiedAttachment: Decodable, Equatable, Sendable {
    public let sourceId: String
    public let attachment: UploadedAttachment
}

extension InstantClient {
    /// Copies ready files of `owner` (nil: the person's own space) into this client's space. A repeat answers the same
    /// files, in the order asked.
    public func copyAttachments(_ ids: [String], from owner: String?) async throws -> [CopiedAttachment] {
        struct Response: Decodable { let copies: [CopiedAttachment] }
        var body: [String: JSONValue] = ["attachmentIds": .array(ids.map(JSONValue.string))]
        if let owner { body["from"] = .string(owner) }
        let response: Response = try await send("POST", ["attachments", "copies"], body: .object(body))
        return response.copies
    }
}

/// The words of a message to a Circle's members (contracts/family-main-chat.md, Message length). The chat store counts bytes, so
/// text that needs three bytes a character reaches this limit before the 32,768 characters of every other message.
public enum GroupMessageText {
    public static let byteLimit = 60_000

    public static func fits(_ text: String) -> Bool { text.utf8.count <= byteLimit && text.utf16.count <= ForwardRules.textLimit }

    public static func clipped(_ text: String) -> String {
        guard !fits(text) else { return text }
        var units = 0, bytes = 0
        var end = text.startIndex
        for index in text.indices {
            units += text[index].utf16.count
            bytes += text[index].utf8.count
            guard units <= ForwardRules.textLimit, bytes <= byteLimit else { break }
            end = text.index(after: index)
        }
        return String(text[..<end])
    }
}

/// Forward and Select in Main Chat (contracts/message-actions.md, Forward and Select).
public enum ForwardRules {
    public static let maxMessages = 30
    public static let maxComposerFiles = 8
    public static let quoteLimit = 1500
    public static let textLimit = 32_768

    /// One Main Chat message as Forward sees it.
    public struct Item: Equatable, Sendable {
        public enum Kind: Equatable, Sendable {
            /// A person's message or an agent reply: its words and its uploads.
            case message
            case gameResult
            case sticker(String)
            /// A system line, a Call or Live record, a Files change card or a gadget event.
            case record
        }

        public let id: String
        public let kind: Kind
        /// What the destination receives as words: a person's words without a reply quote, a reply's readable text,
        /// a voice message's transcript, a sticker's emoji.
        public let text: String
        public let author: String
        /// Uploads, by attachment id (`upload_` file ids without the prefix).
        public let attachmentIds: [String]
        public let fileNames: [String]
        /// Accepted by the server and finished: not sending, failed, streaming or waiting for its transcript.
        public let placed: Bool

        public init(id: String, kind: Kind, text: String, author: String, attachmentIds: [String] = [], fileNames: [String] = [], placed: Bool) {
            self.id = id; self.kind = kind; self.text = text; self.author = author
            self.attachmentIds = attachmentIds; self.fileNames = fileNames; self.placed = placed
        }

        public var isSelectable: Bool {
            guard placed else { return false }
            switch kind {
            case .record: return false
            case .gameResult: return UUID(uuidString: id) != nil
            case .sticker: return true
            case .message: return !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || !attachmentIds.isEmpty
            }
        }
    }

    /// The upload behind a file part; nil for a file an agent delivered, which stays where it is.
    public static func attachmentID(fileId: String) -> String? {
        guard fileId.hasPrefix("upload_") else { return nil }
        let id = String(fileId.dropFirst("upload_".count))
        return UUID(uuidString: id) == nil ? nil : id.lowercased()
    }

    public struct Selection: Equatable, Sendable {
        public enum Change: Equatable, Sendable { case added, removed, full, refused }
        public private(set) var isActive = false
        /// In the order they were chosen; Forward sends in the conversation's order (`ordered`).
        public private(set) var ids: [String] = []

        public init() {}

        public mutating func start(with item: Item) {
            isActive = true
            ids = item.isSelectable ? [item.id] : []
        }

        @discardableResult
        public mutating func toggle(_ item: Item) -> Change {
            guard isActive, item.isSelectable else { return .refused }
            if let index = ids.firstIndex(of: item.id) { ids.remove(at: index); return .removed }
            guard ids.count < maxMessages else { return .full }
            ids.append(item.id)
            return .added
        }

        public mutating func keep(_ visible: Set<String>) { ids.removeAll { !visible.contains($0) } }

        public mutating func end() { isActive = false; ids = [] }

        public func contains(_ id: String) -> Bool { ids.contains(id) }
    }

    /// The chosen messages that can still go, in the conversation's order.
    public static func ordered(_ ids: [String], in items: [Item]) -> [Item] {
        let chosen = Set(ids)
        return items.filter { chosen.contains($0.id) && $0.isSelectable }
    }

    /// Delete in the selection bar: every chosen message is one this person may delete.
    public static func canDelete(_ ids: [String], deletable: (String) -> Bool) -> Bool {
        !ids.isEmpty && ids.allSatisfy(deletable)
    }

    /// One new message in the destination.
    public struct Outgoing: Equatable, Sendable {
        public let clientMessageId: String
        public let text: String
        public let sticker: String?
        public var gameMessageID: String? = nil
        /// The source's uploads; they are copied into the destination before the message is sent.
        public let attachmentIds: [String]
    }

    /// The same forward always has the same ids, so a retry repeats it without sending anything twice.
    public static func clientMessageID(batch: String, index: Int) -> String { "forward-\(batch.lowercased())-\(index)" }

    public static func outgoing(_ items: [Item], batch: String) -> [Outgoing] {
        items.enumerated().compactMap { pair -> Outgoing? in
            let (index, item) = pair
            let id = clientMessageID(batch: batch, index: index)
            switch item.kind {
            case .record: return nil
            case .gameResult:
                return Outgoing(clientMessageId: id, text: "", sticker: nil, gameMessageID: item.id, attachmentIds: [])
            case .sticker(let sticker): return Outgoing(clientMessageId: id, text: "", sticker: sticker, attachmentIds: [])
            case .message:
                let text = GroupMessageText.clipped(item.text.trimmingCharacters(in: .whitespacesAndNewlines))
                guard !text.isEmpty || !item.attachmentIds.isEmpty else { return nil }
                return Outgoing(clientMessageId: id, text: text, sticker: nil, attachmentIds: Array(item.attachmentIds.prefix(maxComposerFiles)))
            }
        }
    }

    /// The quote Forward to my Impo puts in the composer: one message's words, or "Name: words" lines for several,
    /// at most `limit` characters.
    public static func quote(_ items: [Item], line: (_ author: String, _ text: String) -> String, limit: Int = quoteLimit) -> String {
        let quoted: String
        if items.count == 1, let item = items.first {
            quoted = item.text.trimmingCharacters(in: .whitespacesAndNewlines)
        } else {
            quoted = items.compactMap { item -> String? in
                let words = oneLine(item.text)
                let shown = words.isEmpty ? item.fileNames.joined(separator: ", ") : words
                return shown.isEmpty ? nil : line(item.author, shown)
            }.joined(separator: "\n")
        }
        guard quoted.count > limit else { return quoted }
        return String(quoted.prefix(max(0, limit - 1))) + "…"
    }

    /// The uploads Forward to my Impo adds to the composer, after the `existing` ones, and how many did not fit.
    public static func composerFiles(_ items: [Item], existing: Int = 0) -> (ids: [String], dropped: Int) {
        var seen = Set<String>()
        let all = items.flatMap(\.attachmentIds).filter { seen.insert($0).inserted }
        let room = max(0, maxComposerFiles - existing)
        return (Array(all.prefix(room)), max(0, all.count - room))
    }

    static func oneLine(_ text: String) -> String {
        text.split(whereSeparator: \.isWhitespace).joined(separator: " ")
    }
}
