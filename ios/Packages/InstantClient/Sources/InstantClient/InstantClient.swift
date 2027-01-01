import Foundation

/// Supplies a bearer token for every request. The real app injects a
/// Clerk-backed provider; local development injects a static fixed identity.
/// InstantClient itself has no dependency on Clerk or any auth SDK.
public protocol InstantTokenProvider: Sendable {
    func token() async throws -> String
    /// Refresh only the credential rejected by the server. Providers can reuse
    /// a newer token when concurrent requests have already refreshed it.
    func refreshToken(rejectedToken: String) async throws -> String
}

public extension InstantTokenProvider {
    func refreshToken(rejectedToken: String) async throws -> String { try await token() }
}

/// A fixed token — the local-dev fixture identity, or any pre-obtained token.
public struct StaticInstantToken: InstantTokenProvider {
    private let value: String
    public init(_ value: String) { self.value = value }
    public func token() async throws -> String { value }
}

public struct InstantAPIError: LocalizedError, Decodable, Equatable, Sendable {
    public let statusCode: Int
    public let code: String
    public let message: String
    public let retryable: Bool
    public let requestId: String?

    public var errorDescription: String? { message }
}

public enum InstantClientError: LocalizedError, Sendable {
    case invalidResponse
    case invalidIdentifier
    case unexpectedHTTPStatus(Int)

    public var errorDescription: String? {
        switch self {
        case .invalidResponse, .unexpectedHTTPStatus:
            String(localized: "Impo couldn't complete the request. Try again.", bundle: .module)
        case .invalidIdentifier:
            String(localized: "Impo couldn't open this item.", bundle: .module)
        }
    }
}

/// Native background tasks may replace their Authorization header just before
/// sending. Carry the actual rejected credential back to the shared refresh
/// policy, rather than invalidating the token in an older request snapshot.
public struct InstantAuthorizationError: Error, Sendable, CustomStringConvertible {
    let rejectedToken: String?
    public var description: String { "HTTP 401" }
    public init(request: URLRequest?) {
        let header = request?.value(forHTTPHeaderField: "Authorization")
        rejectedToken = header?.hasPrefix("Bearer ") == true ? String(header!.dropFirst(7)) : nil
    }
}

public struct RegisteredDevice: Decodable, Sendable { public let deviceId: String }
public struct MessageReceipt: Codable, Equatable, Sendable {
    public let messageId: String
    public let submissionId: String
    public let spentUsage: SpentUsage?
    public init(messageId: String, submissionId: String, spentUsage: SpentUsage? = nil) {
        self.messageId = messageId; self.submissionId = submissionId; self.spentUsage = spentUsage
    }

    private enum CodingKeys: String, CodingKey { case messageId, submissionId, spentUsage }
    public init(from decoder: any Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        messageId = try c.decode(String.self, forKey: .messageId)
        submissionId = try c.decode(String.self, forKey: .submissionId)
        spentUsage = (try? c.decodeIfPresent(SpentUsage.self, forKey: .spentUsage)) ?? nil
    }
}
/// A voice message accepted after server transcription: the receipt plus the text it became.
public struct VoiceMessageReceipt: Decodable, Equatable, Sendable {
    public let messageId: String
    public let submissionId: String
    public let text: String
    public let spentUsage: SpentUsage?
    public init(messageId: String, submissionId: String, text: String, spentUsage: SpentUsage? = nil) {
        self.messageId = messageId; self.submissionId = submissionId; self.text = text; self.spentUsage = spentUsage
    }

    private enum CodingKeys: String, CodingKey { case messageId, submissionId, text, spentUsage }
    public init(from decoder: any Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        messageId = try c.decode(String.self, forKey: .messageId)
        submissionId = try c.decode(String.self, forKey: .submissionId)
        text = try c.decode(String.self, forKey: .text)
        spentUsage = (try? c.decodeIfPresent(SpentUsage.self, forKey: .spentUsage)) ?? nil
    }
}
/// A member message saved in the Family chat (contracts/family-main-chat.md). It starts no reply; `text` is what was
/// saved, also the transcript of a voice message and the first text when a retry repeats the command.
public struct FamilyChatReceipt: Decodable, Equatable, Sendable {
    public let messageId: String
    public let sequence: Int
    public let text: String
}
/// A gadget a message names (contracts/family-main-chat.md): "personal" for one of the sender's own gadgets,
/// "family" for one of the open Family's.
public struct GadgetMentionTarget: Codable, Equatable, Hashable, Sendable {
    public let pairingId: String
    public let scope: String
    public init(pairingId: String, scope: String) { self.pairingId = pairingId; self.scope = scope }
    var json: JSONValue { .object(["pairingId": .string(pairingId), "scope": .string(scope)]) }
}
/// Mentions in Main Chat, as contracts/main-chat-mentions.ts defines them for the server and Web.
public enum MainChatMentions {
    public static let agentName = "impo"

    private static let agentPattern = try! NSRegularExpression(
        pattern: "(?:^|[^\\p{L}\\p{N}_@]|\\p{Script=Han})@(?:impo|eno)(?![\\p{Script=Latin}\\p{N}_@-])", options: [.caseInsensitive])

    /// The words name the agent, @impo or @ENO in any case and not inside a longer name or an address. Quoted lines
    /// ("> " in front, a reply's quote) do not count, as on the server.
    public static func mentionsAgent(_ text: String) -> Bool {
        let body = text.components(separatedBy: "\n").filter { !$0.hasPrefix(">") }.joined(separator: "\n")
        return agentPattern.firstMatch(in: body, range: NSRange(body.startIndex..., in: body)) != nil
    }

    public static func startsWithAgentMention(_ text: String) -> Bool {
        let body = text.trimmingCharacters(in: .whitespacesAndNewlines)
        return body.first == "@" && agentPattern.firstMatch(in: body, range: NSRange(body.startIndex..., in: body))?.range.location == 0
    }

    /// What follows the "@" the draft ends with, for the mention choices; nil when the draft does not end in a mention
    /// being typed (an "@" after a letter or digit is an address).
    public static func query(in text: String) -> String? {
        guard let at = text.lastIndex(of: "@") else { return nil }
        let query = text[text.index(after: at)...]
        guard query.count <= 30, !query.contains(where: { $0.isWhitespace || $0 == "@" }) else { return nil }
        if at > text.startIndex {
            let before = text[text.index(before: at)]
            if (before.isLetter || before.isNumber || before == "_") && !before.unicodeScalars.contains(where: { $0.properties.isIdeographic }) { return nil }
        }
        return String(query)
    }

    /// The draft with the mention being typed replaced by `@name` and a space.
    public static func completing(_ text: String, with name: String) -> String {
        guard query(in: text) != nil, let at = text.lastIndex(of: "@") else { return text }
        return String(text[..<at]) + "@" + name + " "
    }

    public static func appendingAgent(to text: String, name: String) -> String {
        let last = text.components(separatedBy: "\n").last ?? ""
        if mentionsAgent(text) {
            let trailing = query(in: last)?.lowercased()
            return !last.hasPrefix(">") && (trailing == "impo" || trailing == "eno") ? text + " " : text
        }
        let mention = "@\(name) "
        if last.hasPrefix(">") { return text + "\n" + mention }
        if query(in: text) == "" {
            let completed = completing(text, with: name)
            if mentionsAgent(completed) { return completed }
        }
        let separator = text.isEmpty || text.last?.isWhitespace == true ? "" : " "
        return text + separator + mention
    }
}
/// Which Main Chat route a message takes (contracts/family-main-chat.md). `agent` is Main Chat's own route; in a Family
/// in the preview, `members` saves it for the members only and `familyAgent` asks the agent.
public enum MainChatRoute: String, Codable, Sendable {
    case agent, members, familyAgent, familyAskAgent

    public var addressedTo: String? { self == .familyAskAgent ? "agent" : nil }
    var isFamilyAgent: Bool { self == .familyAgent || self == .familyAskAgent }

    func messageBody(_ fields: [String: JSONValue]) -> JSONValue {
        var body = fields
        body["addressedTo"] = addressedTo.map(JSONValue.string)
        return .object(body)
    }
}
public struct Submission: Decodable, Sendable {
    public let submissionId: String
    public let messageId: String
    public let status: String
    public let resultCount: Int
    public let subscriberCount: Int
}
public struct TaskResultLink: Hashable, Sendable {
    public let taskId: String
    public let title: String
    public let scheduled: Bool
    public let countsAsUnread: Bool

    init?(_ part: JSONValue) {
        guard part["type"]?.string == "data-impo-task-result", let data = part["data"],
              let id = data["taskId"]?.string, UUID(uuidString: id) != nil,
              let title = data["title"]?.string?.trimmingCharacters(in: .whitespacesAndNewlines), !title.isEmpty else { return nil }
        taskId = id
        self.title = title
        scheduled = data["scheduleId"]?.string.flatMap(UUID.init(uuidString:)) != nil
        countsAsUnread = scheduled && data["followUp"] != .bool(true)
    }
}

public struct ConversationMessage: Decodable, Sendable {
    public let id: String
    public let clientMessageId: String?
    public let role: String
    public let sequence: Int
    public let text: String
    public let status: String
    public let replyError: String?
    public let createdAt: String?
    /// Files delivered with an assistant reply, from its `data-instant-file` parts.
    public let files: [DeliveredFile]
    public let actions: [ClientAction]
    public let browserViews: [BrowserCard]
    public let products: [ProductSelection]
    /// What the reply's Turn used; present only when the read asked for it (Debug mode).
    public let usage: MessageUsage?
    /// The run that wrote the reply; present only when the read asked for usage (Debug mode).
    public let trace: MessageTrace?
    /// Where a gadget conversation message came from, from its `data-impo-gadget` part (contracts/gadget-conversation.md).
    public let gadget: GadgetOrigin?
    /// A finished Call in Main Chat, from a user message's `data-impo-call` part (contracts/client-protocol.md, Call).
    public let call: CallRecord?
    /// Who typed this user message in a shared gadget's conversation (contracts/gadget-sharing.md).
    public let author: MessageAuthor?
    /// The catalog id of a Group member's sticker (contracts/stickers.md); `text` is then its emoji.
    public let sticker: String?
    /// The file in Files a member message points at, from its `data-impo-drive-file` part (contracts/group-drive.md).
    public let driveFile: DriveFileReference?
    public let voiceNote: VoiceNote?
    public let miniGameMessage: MiniGameMessage?
    public let miniGameTitle: String?
    public var miniGame: MiniGameLink? { miniGameMessage?.link }
    public let groupEvent: GroupEvent?
    public let taskResult: TaskResultLink?
    public let addressedTo: String?
    public let mentions: [MessageMention]
    public let spoken: Bool
    public let bodyUnavailable: Bool
    public let bodyRetryable: Bool
    /// Any part other than an empty text part, including parts this client does not show
    /// (contracts/message-store.md: a completed reply without content is recovered again).
    public let hasPartContent: Bool

    private enum CodingKeys: String, CodingKey { case id, clientMessageId, role, sequence, text, status, replyError, createdAt, parts, usage, trace, author, sticker, addressedTo, mentions, spoken, body, retryable }

    public init(from decoder: any Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        id = try container.decode(String.self, forKey: .id)
        role = try container.decode(String.self, forKey: .role)
        clientMessageId = role == "user" ? try container.decodeIfPresent(String.self, forKey: .clientMessageId) : nil
        sequence = try container.decode(Int.self, forKey: .sequence)
        text = try container.decode(String.self, forKey: .text)
        status = try container.decode(String.self, forKey: .status)
        replyError = try container.decodeIfPresent(String.self, forKey: .replyError)
        createdAt = try container.decodeIfPresent(String.self, forKey: .createdAt)
        usage = try? container.decodeIfPresent(MessageUsage.self, forKey: .usage)
        trace = (try? container.decodeIfPresent(MessageTrace.self, forKey: .trace)) ?? nil
        author = role == "user" || role == "system" ? (try? container.decodeIfPresent(MessageAuthor.self, forKey: .author)) : nil
        sticker = role == "user" ? (try? container.decodeIfPresent(String.self, forKey: .sticker)) ?? nil : nil
        addressedTo = role == "user" ? try container.decodeIfPresent(String.self, forKey: .addressedTo) : nil
        mentions = role == "user" ? (try? container.decodeIfPresent([MessageMention].self, forKey: .mentions)) ?? [] : []
        spoken = try container.decodeIfPresent(Bool.self, forKey: .spoken) ?? false
        bodyUnavailable = try container.decodeIfPresent(String.self, forKey: .body) == "unavailable"
        bodyRetryable = bodyUnavailable && ((try? container.decode(Bool.self, forKey: .retryable)) == true)
        let parts = try container.decodeIfPresent([JSONValue].self, forKey: .parts) ?? []
        hasPartContent = parts.contains { $0["type"]?.string != "text" || !($0["text"]?.string ?? "").trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }
        var files: [DeliveredFile] = []
        for part in parts where part["type"]?.string == "data-instant-file" {
            if let file = DeliveredFile(part["data"]), !files.contains(where: { $0.fileId == file.fileId }) { files.append(file) }
        }
        self.files = files
        var seen = Set<String>()
        self.actions = role == "assistant" ? parts.compactMap(ClientAction.from).filter { seen.insert($0.id).inserted } : []
        seen = []
        self.browserViews = role == "assistant" ? BrowserCard.unique(parts.compactMap(BrowserCard.from)) : []
        self.products = role == "assistant" ? parts.compactMap(ProductSelection.from).filter { seen.insert($0.id).inserted } : []
        let messageRole = role
        self.gadget = parts.lazy.filter { $0["type"]?.string == "data-impo-gadget" }.compactMap { GadgetOrigin($0["data"], role: messageRole) }.first
        self.call = role == "user" ? parts.lazy.filter { $0["type"]?.string == "data-impo-call" }.compactMap { CallRecord($0["data"]) }.first : nil
        self.driveFile = role == "user" ? parts.lazy.filter { $0["type"]?.string == "data-impo-drive-file" }.compactMap { DriveFileReference($0["data"]) }.first : nil
        self.voiceNote = role == "user" ? parts.lazy.filter { $0["type"]?.string == "data-impo-voice" }.compactMap { VoiceNote($0["data"]) }.first : nil
        self.miniGameMessage = role == "user" && status == "completed" && !text.isEmpty && !bodyUnavailable &&
            UUID(uuidString: id) != nil && gadget == nil && call == nil && sticker == nil && driveFile == nil &&
            addressedTo == nil && files.isEmpty ? MiniGameMessage(parts: parts) : nil
        self.miniGameTitle = miniGameMessage?.link?.kind == .score
            ? parts.first { $0["type"]?.string == "data-impo-mini-game" }?["data"]?["title"]?.string : nil
        self.groupEvent = role == "system" ? GroupEvent.from(parts: parts) : nil
        taskResult = role == "assistant" && status == "completed" && !bodyUnavailable ? parts.lazy.compactMap(TaskResultLink.init).first : nil
    }
}
/// A reply's Turn usage on the Rebyte API (contracts/message-actions.md).
public struct MessageUsage: Codable, Sendable, Equatable {
    public let model: String?
    public let inputTokens: Int
    public let cachedInputTokens: Int
    public let outputTokens: Int
    public let reasoningTokens: Int
    public let credits: Int?
    public let costUsd: Double?

    public init(model: String?, inputTokens: Int, cachedInputTokens: Int, outputTokens: Int, reasoningTokens: Int, credits: Int?, costUsd: Double?) {
        self.model = model; self.inputTokens = inputTokens; self.cachedInputTokens = cachedInputTokens
        self.outputTokens = outputTokens; self.reasoningTokens = reasoningTokens; self.credits = credits; self.costUsd = costUsd
    }
}
/// A reply's run: the Rebyte Turn id, null until Rebyte accepts the input, and Impo's submission (contracts/message-actions.md).
public struct MessageTrace: Codable, Sendable, Equatable {
    public let turnId: String?
    public let submissionId: String

    public init(turnId: String?, submissionId: String) {
        self.turnId = turnId; self.submissionId = submissionId
    }
}
/// A short-lived link to a reply's speech; `url` is relative to the API origin.
public struct MessageSpeech: Decodable, Sendable {
    public let url: String
    public let mimeType: String
    public let expiresAt: String
}
public struct ActiveSubmission: Codable, Sendable {
    public let submissionId: String
    public let messageId: String
    public let status: String
}
/// One page of a conversation in ascending sequence order. `hasMore` refers to
/// the direction the page was read in.
public struct ConversationPage: Decodable, Sendable {
    public let conversationId: String
    public let messages: [ConversationMessage]
    /// Each message exactly as the server sent it, in `messages` order, so a
    /// client can store finished messages and decode them again later.
    public let rawMessages: [Data]
    public let activeSubmissions: [ActiveSubmission]
    public let hasMore: Bool
    public let nextAfterSequence: Int
    /// The first sequence on the page; read older messages below it.
    public let nextBeforeSequence: Int

    private enum CodingKeys: String, CodingKey { case conversationId, messages, activeSubmissions, hasMore, nextAfterSequence, nextBeforeSequence }

    public init(from decoder: any Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        conversationId = try container.decode(String.self, forKey: .conversationId)
        let values = try container.decode([JSONValue].self, forKey: .messages)
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys, .withoutEscapingSlashes]
        let decoder = JSONDecoder()
        var raw: [Data] = [], decoded: [ConversationMessage] = []
        for value in values {
            let data = try encoder.encode(value)
            raw.append(data)
            decoded.append(try decoder.decode(ConversationMessage.self, from: data))
        }
        rawMessages = raw
        messages = decoded
        activeSubmissions = try container.decode([ActiveSubmission].self, forKey: .activeSubmissions)
        hasMore = try container.decode(Bool.self, forKey: .hasMore)
        nextAfterSequence = try container.decode(Int.self, forKey: .nextAfterSequence)
        // Older servers do not send it; the first message's sequence is the same bound.
        nextBeforeSequence = try container.decodeIfPresent(Int.self, forKey: .nextBeforeSequence) ?? decoded.first?.sequence ?? nextAfterSequence + 1
    }
}
public struct TaskSummary: Decodable, Equatable, Sendable, Identifiable {
    public let taskId: String
    public let conversationId: String
    public let title: String
    /// idle before the first submission; otherwise queued, in_progress, completed, failed or cancelled.
    public let status: String
    public let createdAt: String
    /// Latest task change, including follow-ups and execution updates. Optional for older servers.
    public let updatedAt: String?
    public let lastRunStartedAt: String?
    public let lastRunCompletedAt: String?
    /// The Trigger whose run created this conversation; nil for an ordinary conversation and on older servers.
    public let scheduleId: String?
    /// Who started the Task in a Family (contracts/family.md, Authorship); absent in Personal.
    public let author: MessageAuthor?
    public var id: String { taskId }

    private enum CodingKeys: String, CodingKey { case taskId, conversationId, title, status, createdAt, updatedAt, lastRunStartedAt, lastRunCompletedAt, scheduleId, author }
    public init(from decoder: any Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        taskId = try c.decode(String.self, forKey: .taskId); conversationId = try c.decode(String.self, forKey: .conversationId)
        title = try c.decode(String.self, forKey: .title); status = try c.decode(String.self, forKey: .status)
        createdAt = try c.decode(String.self, forKey: .createdAt); updatedAt = try c.decodeIfPresent(String.self, forKey: .updatedAt)
        lastRunStartedAt = try c.decodeIfPresent(String.self, forKey: .lastRunStartedAt)
        lastRunCompletedAt = try c.decodeIfPresent(String.self, forKey: .lastRunCompletedAt)
        scheduleId = try c.decodeIfPresent(String.self, forKey: .scheduleId)
        author = try? c.decodeIfPresent(MessageAuthor.self, forKey: .author)
    }
}
public struct TaskReceipt: Codable, Equatable, Sendable {
    public let taskId: String
    public let conversationId: String
    public let messageId: String
    public let submissionId: String
}
public struct TaskConversationPage: Decodable, Sendable {
    public let taskId: String
    public let title: String
    public let conversationId: String
    public let messages: [ConversationMessage]
    /// Each message exactly as the server sent it, in `messages` order, so a
    /// client can store finished messages and decode them again later.
    public let rawMessages: [Data]
    public let activeSubmissions: [ActiveSubmission]
    public let hasMore: Bool
    public let nextAfterSequence: Int
    /// The first sequence on the page; read older messages below it.
    public let nextBeforeSequence: Int
    /// Set when the conversation is a branch of a Main Chat reply (contracts/branches.md).
    public let branch: ConversationBranch?
    /// The reader's role while the conversation's gadget has members (contracts/gadget-sharing.md).
    public let access: ConversationAccess?

    private enum CodingKeys: String, CodingKey { case taskId, title, conversationId, messages, activeSubmissions, hasMore, nextAfterSequence, nextBeforeSequence, branch, access }

    public init(from decoder: any Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        taskId = try container.decode(String.self, forKey: .taskId)
        title = try container.decode(String.self, forKey: .title)
        conversationId = try container.decode(String.self, forKey: .conversationId)
        let values = try container.decode([JSONValue].self, forKey: .messages)
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys, .withoutEscapingSlashes]
        let decoder = JSONDecoder()
        var raw: [Data] = [], decoded: [ConversationMessage] = []
        for value in values {
            let data = try encoder.encode(value)
            raw.append(data)
            decoded.append(try decoder.decode(ConversationMessage.self, from: data))
        }
        rawMessages = raw
        messages = decoded
        activeSubmissions = try container.decode([ActiveSubmission].self, forKey: .activeSubmissions)
        hasMore = try container.decode(Bool.self, forKey: .hasMore)
        nextAfterSequence = try container.decode(Int.self, forKey: .nextAfterSequence)
        nextBeforeSequence = try container.decodeIfPresent(Int.self, forKey: .nextBeforeSequence) ?? decoded.first?.sequence ?? nextAfterSequence + 1
        branch = try? container.decodeIfPresent(ConversationBranch.self, forKey: .branch)
        access = try? container.decodeIfPresent(ConversationAccess.self, forKey: .access)
    }
}

/// Where a branch started and what it is about (contracts/branches.md). Missing fields decode to defaults.
public struct ConversationBranch: Decodable, Hashable, Sendable {
    public let sourceMessageId: String
    /// `summarizing`, `ready` or `failed`.
    public let status: String
    public let summary: String?
    public let excerpt: String

    public init(sourceMessageId: String, status: String, summary: String?, excerpt: String) {
        self.sourceMessageId = sourceMessageId; self.status = status; self.summary = summary; self.excerpt = excerpt
    }

    private enum CodingKeys: String, CodingKey { case sourceMessageId, status, summary, excerpt }

    public init(from decoder: any Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        sourceMessageId = (try? container.decodeIfPresent(String.self, forKey: .sourceMessageId)) ?? ""
        status = (try? container.decodeIfPresent(String.self, forKey: .status)) ?? "summarizing"
        summary = (try? container.decodeIfPresent(String.self, forKey: .summary))?.flatMap { $0.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? nil : $0 }
        excerpt = (try? container.decodeIfPresent(String.self, forKey: .excerpt)) ?? ""
    }

    /// What the header shows under "Branched from Main Chat".
    public enum Body: Hashable, Sendable { case summarizing, text(String), none }

    public var body: Body {
        if let summary { return .text(summary) }
        switch status {
        case "summarizing": return .summarizing
        default: return excerpt.isEmpty ? .none : .text(excerpt)
        }
    }
}

public struct BranchReceipt: Decodable, Equatable, Sendable {
    public let taskId: String
}
/// A public link to one reply, Rewind Note or Today post (contracts/shares.md).
public struct Share: Decodable, Equatable, Identifiable, Sendable {
    public let id: String
    public let url: String
    /// "reply", "rewind" or "post".
    public let kind: String
    public let title: String
    public let createdAt: String
    public init(id: String, url: String, kind: String, title: String, createdAt: String) {
        self.id = id; self.url = url; self.kind = kind; self.title = title; self.createdAt = createdAt
    }
}
struct ShareResponse: Decodable, Sendable { let share: Share; let omittedFiles: Int? }
struct SharesResponse: Decodable, Sendable { let shares: [Share] }
public struct PendingInvocation: Decodable, Sendable {
    public let invocationId: String
    public let toolCallId: String
    public let deviceId: String
    public let expiresAt: String
    public let toolName: String
    public let input: JSONValue
    /// The owner whose turn asked (contracts/family.md, Device tools); files for the result upload there. Nil from an older server.
    public let ownerId: String?
}
public struct ToolClaim: Decodable, Equatable, Sendable {
    public let executionId: String
    public let expiresAt: String
}
public struct ToolResultReceipt: Decodable, Equatable, Sendable {
    public let accepted: Bool
    public let duplicate: Bool
}

public struct MessageClientContext: Codable, Equatable, Sendable {
    public let timeZone: String
    public let currentDate: String
    public let language: String?
    public let country: String?
    public let currency: String?
    /// The file in Files this message is asked from or comments on (contracts/group-drive.md, In the Group's chat).
    public var file: DriveFileReference?
    public init(timeZone: String, currentDate: String, language: String? = nil, country: String? = nil, currency: String? = nil,
                file: DriveFileReference? = nil) {
        self.timeZone = timeZone
        self.currentDate = currentDate
        self.language = language; self.country = country; self.currency = currency
        self.file = file
    }
    public static func current() -> Self {
        Self(timeZone: TimeZone.current.identifier, currentDate: ISO8601DateFormatter().string(from: Date()),
             language: Locale.preferredLanguages.first, country: Locale.current.region?.identifier, currency: Locale.current.currency?.identifier)
    }
    var json: JSONValue {
        var values: [String: JSONValue] = ["timeZone": .string(timeZone), "currentDate": .string(currentDate)]
        if let language { values["language"] = .string(language) }
        if let country { values["country"] = .string(country) }
        if let currency { values["currency"] = .string(currency) }
        if let file { values["file"] = file.json }
        return .object(values)
    }
}

public struct MessageFeedback: Codable, Equatable, Sendable {
    public let id: String
    public let rating: String
    public let createdAt: Double
}
public struct MessageFeedbackResponse: Decodable, Sendable { public let feedback: MessageFeedback? }

/// ICA commands and UI stream transport. No Rebyte organization key belongs here.
public struct InstantClient: Sendable {
    public typealias DownloadPublisher = @Sendable (URL, URL) async throws -> Void
    private let baseURL: URL
    private let tokenProvider: any InstantTokenProvider
    private let localMainChat: Bool
    let session: URLSession
    /// The active context's owner, sent as `Impo-Owner` (contracts/family.md); nil acts in Personal, as before.
    public let ownerID: String?

    /// The same client acting in another owner's context; nil is Personal.
    public func owner(_ id: String?) -> InstantClient {
        InstantClient(baseURL: baseURL, tokenProvider: tokenProvider, session: session, ownerID: id, localMainChat: localMainChat)
    }

    /// Starts a new conversation from a finished Main Chat reply (contracts/branches.md). A retried tap reuses its request ID.
    public func branchMessage(messageID: String, clientRequestID: String) async throws -> String {
        let receipt: BranchReceipt = try await send("POST", ["conversation", "messages", messageID, "branch"], body: .object([
            "clientRequestId": .string(clientRequestID)
        ]))
        return receipt.taskId
    }

    /// Makes the reply's public link, or returns the one it already has (contracts/shares.md).
    public func shareReply(messageID: String) async throws -> (share: Share, omittedFiles: Int) {
        let response: ShareResponse = try await send("POST", ["messages", messageID, "share"], body: .object([:]))
        return (response.share, response.omittedFiles ?? 0)
    }
    /// Makes the Rewind Note's public link, or returns the one it already has. A Note's id is its session's id.
    public func shareRewind(noteID: String) async throws -> Share {
        let response: ShareResponse = try await send("POST", ["echo", "notes", noteID, "share"], body: .object([:]))
        return response.share
    }
    /// Makes the Today post's public link, or returns the one it already has.
    public func sharePost(briefID: String) async throws -> Share {
        let response: ShareResponse = try await send("POST", ["today", "briefs", briefID, "share"], body: .object([:]))
        return response.share
    }
    /// The account's public links, newest first.
    public func shares() async throws -> [Share] {
        let response: SharesResponse = try await send("GET", ["shares"])
        return response.shares
    }
    /// Stops one link: it answers 404 from then on.
    public func stopSharing(id: String) async throws {
        try await sendWithoutContent("DELETE", ["shares", id])
    }

    public func deleteMessage(_ id: String) async throws {
        try await sendWithoutContent("DELETE", ["messages", id])
    }

    public func messageFeedback(messageID: String) async throws -> MessageFeedbackResponse {
        try await send("GET", ["messages", messageID, "feedback"])
    }
    public func submitMessageFeedback(messageID: String, rating: String, clientRequestID: String) async throws -> MessageFeedbackResponse {
        try await send("POST", ["messages", messageID, "feedback"], body: .object([
            "rating": .string(rating), "clientRequestId": .string(clientRequestID)
        ]))
    }

    /// Opens a speech link for a finished reply. The player fetches the
    /// resolved URL with a plain GET, without the Authorization header.
    public func messageSpeech(messageID: String) async throws -> (speech: MessageSpeech, url: URL) {
        let speech: MessageSpeech = try await send("POST", ["messages", messageID, "speech"])
        return (speech, try resolve(apiPath: speech.url))
    }

    /// A link the API returned as a path on its own origin. A link to any other origin is refused.
    func resolve(apiPath: String) throws -> URL {
        guard let url = URL(string: apiPath, relativeTo: baseURL)?.absoluteURL,
              url.scheme == baseURL.scheme, url.host == baseURL.host, url.port == baseURL.port else { throw InstantClientError.invalidResponse }
        return url
    }

    /// Whether the configured API base is plain HTTP, as a local fixture is. Only then may a link the API returned be
    /// plain HTTP too.
    public var usesPlainHTTP: Bool { baseURL.scheme?.lowercased() == "http" }

    public func shoppingProducts(messageId: String, selectionId: String, productId: String? = nil) async throws -> ShoppingProducts {
        var query = [URLQueryItem(name: "selectionId", value: selectionId)]
        if let productId { query.append(URLQueryItem(name: "productId", value: productId)) }
        return try await send("GET", ["messages", messageId, "products"], query: query)
    }

    public init(baseURL: URL, tokenProvider: any InstantTokenProvider, session: URLSession = .shared, ownerID: String? = nil, localMainChat: Bool = false) {
        self.baseURL = baseURL
        self.tokenProvider = tokenProvider
        self.session = session
        self.ownerID = ownerID
        self.localMainChat = localMainChat
    }

    public init(baseURL: URL, bearerToken: String, session: URLSession = .shared, ownerID: String? = nil) {
        self.init(baseURL: baseURL, tokenProvider: StaticInstantToken(bearerToken), session: session, ownerID: ownerID)
    }

    /// The current bearer token without the `Bearer ` prefix, for a credential sent outside an HTTP header,
    /// such as the voice/v1 start message.
    public func bearerToken() async throws -> String { try await tokenProvider.token() }

    public func registerDevice(installationId: String, tools: [String] = ["instant_test_echo"]) async throws -> RegisteredDevice {
        try await send("POST", ["devices", "register"], body: .object([
            "installationId": .string(installationId), "tools": .array(tools.map(JSONValue.string)),
        ]))
    }

    public func sendMessage(clientMessageId: String, text: String, scenario: String? = nil, deviceId: String? = nil, clientContext: MessageClientContext? = nil, attachmentIds: [String] = [], steer: Bool = false,
                            gadgetTarget: GadgetMentionTarget? = nil, route: MainChatRoute = .agent, mentions: [String] = []) async throws -> MessageReceipt {
        var body: [String: JSONValue] = ["clientMessageId": .string(clientMessageId), "text": .string(text)]
        if route.isFamilyAgent, !mentions.isEmpty { body["mentions"] = .array(mentions.map(JSONValue.string)) }
        if !attachmentIds.isEmpty { body["attachmentIds"] = .array(attachmentIds.map(JSONValue.string)) }
        if let scenario { body["scenario"] = .string(scenario) }
        if steer { body["steer"] = .bool(true) }
        if let deviceId { body["deviceId"] = .string(deviceId) }
        if let clientContext {
            body["clientContext"] = clientContext.json
        }
        if let gadgetTarget { body["gadgetTarget"] = gadgetTarget.json }
        return try await send("POST", route.isFamilyAgent ? ["family", "main-chat", "agent"] : ["conversation", "messages"], body: route.messageBody(body))
    }

    /// A member message in a Family in the preview (contracts/family-main-chat.md): saved for the members, no reply.
    /// Retrying the same `clientMessageId` returns the first receipt.
    /// A `sticker` (contracts/stickers.md) is sent on its own: no text and no files; the receipt's `text` is its emoji.
    /// `driveFile` points the message at a file in Files, as a comment on it does; never with a sticker.
    public func sendFamilyMessage(clientMessageId: String, text: String, attachmentIds: [String] = [], sticker: String? = nil,
                                  driveFile: DriveFileReference? = nil, mentions: [String] = []) async throws -> FamilyChatReceipt {
        var body: [String: JSONValue] = ["clientMessageId": .string(clientMessageId)]
        if let sticker { body["sticker"] = .string(sticker) } else { body["text"] = .string(text) }
        if sticker == nil, !mentions.isEmpty { body["mentions"] = .array(mentions.map(JSONValue.string)) }
        if sticker == nil, !attachmentIds.isEmpty { body["attachmentIds"] = .array(attachmentIds.map(JSONValue.string)) }
        if sticker == nil, let driveFile { body["driveFile"] = driveFile.json }
        return try await send("POST", ["family", "main-chat", "messages"], body: .object(body))
    }

    /// A spoken member message: the server transcribes the clip and saves the words for the members. A retry with
    /// the same `clientMessageId` and clip returns the saved words without transcribing again.
    public func sendFamilyVoiceMessage(clientMessageId: String, audio: Data, mimeType: String, attachmentIds: [String] = [],
                                       driveFile: DriveFileReference? = nil, durationMs: Int? = nil, text: String? = nil) async throws -> FamilyChatReceipt {
        var body: [String: JSONValue] = ["clientMessageId": .string(clientMessageId), "audio": .string(audio.base64EncodedString()), "mimeType": .string(mimeType)]
        if let durationMs {
            body["keepAudio"] = .bool(true)
            body["durationMs"] = .number(Double(durationMs))
            if let text, !text.isEmpty { body["text"] = .string(text) }
        }
        if !attachmentIds.isEmpty { body["attachmentIds"] = .array(attachmentIds.map(JSONValue.string)) }
        if let driveFile { body["driveFile"] = driveFile.json }
        return try await send("POST", ["family", "main-chat", "voice-messages"], body: .object(body))
    }

    /// Upload a hold-to-talk clip; the server transcribes it, accepts the text as this message and
    /// starts the reply. Retrying the same `clientMessageId` returns the original text.
    public func sendVoiceMessage(clientMessageId: String, audio: Data, mimeType: String, deviceId: String? = nil, clientContext: MessageClientContext? = nil, attachmentIds: [String] = [], steer: Bool = false,
                                 route: MainChatRoute = .agent) async throws -> VoiceMessageReceipt {
        var body: [String: JSONValue] = ["clientMessageId": .string(clientMessageId), "audio": .string(audio.base64EncodedString()), "mimeType": .string(mimeType)]
        if !attachmentIds.isEmpty { body["attachmentIds"] = .array(attachmentIds.map(JSONValue.string)) }
        if steer { body["steer"] = .bool(true) }
        if let deviceId { body["deviceId"] = .string(deviceId) }
        if let clientContext {
            body["clientContext"] = clientContext.json
        }
        return try await send("POST", route.isFamilyAgent ? ["family", "main-chat", "agent", "voice-messages"] : ["conversation", "voice-messages"], body: route.messageBody(body))
    }

    /// Transcribe a clip without sending it anywhere.
    public func transcribeVoice(audio: Data, mimeType: String) async throws -> String {
        struct Transcription: Decodable { let text: String }
        let result: Transcription = try await send("POST", ["voice", "transcriptions"], body: .object(["audio": .string(audio.base64EncodedString()), "mimeType": .string(mimeType)]))
        return result.text
    }

    public func submission(_ id: String) async throws -> Submission {
        try await send("GET", ["submissions", id])
    }

    /// Messages after a sequence, oldest first: the incremental sync.
    public func conversation(afterSequence: Int = 0, limit: Int = 100, usage: Bool = false) async throws -> ConversationPage {
        try await send("GET", ["conversation"], query: [
            URLQueryItem(name: "afterSequence", value: String(afterSequence)),
            URLQueryItem(name: "limit", value: String(limit)),
        ] + Self.usageQuery(usage))
    }

    /// The newest messages below a sequence; `nil` reads the end of the conversation.
    public func conversation(beforeSequence: Int?, limit: Int = 10, usage: Bool = false) async throws -> ConversationPage {
        try await send("GET", ["conversation"], query: [
            URLQueryItem(name: "beforeSequence", value: beforeSequence.map(String.init) ?? "9007199254740991"),
            URLQueryItem(name: "limit", value: String(limit)),
        ] + Self.usageQuery(usage))
    }

    public func listeningSegments(from: Date, to: Date) async throws -> [ListeningSegment] {
        struct Page: Decodable { let segments: [ListeningSegment] }
        let formatter = ISO8601DateFormatter()
        let page: Page = try await send("GET", ["listening", "segments"], query: [
            URLQueryItem(name: "from", value: formatter.string(from: from)),
            URLQueryItem(name: "to", value: formatter.string(from: to)),
        ])
        return page.segments
    }

    public func echoNotes(cursor: String? = nil) async throws -> EchoNotePage {
        try await send("GET", ["echo", "notes"], query: cursor.map { [URLQueryItem(name: "cursor", value: $0)] } ?? [])
    }
    public func echoNote(_ id: String) async throws -> EchoNote {
        struct Response: Decodable { let note: EchoNote }
        let response: Response = try await send("GET", ["echo", "notes", id])
        return response.note
    }

    public func listeningHistory(cursor: String? = nil, limit: Int = 30, before: Date? = nil, newer: Bool = false) async throws -> ListeningHistoryPage {
        var query = [URLQueryItem(name: "limit", value: String(limit))]
        if let cursor { query.append(URLQueryItem(name: "cursor", value: cursor)) }
        if let before { query.append(URLQueryItem(name: "before", value: ISO8601DateFormatter().string(from: before))) }
        if newer { query.append(URLQueryItem(name: "direction", value: "newer")) }
        return try await send("GET", ["listening", "segments"], query: query)
    }

    public func listeningCalendar(timeZone: String) async throws -> ListeningCalendar {
        try await send("GET", ["listening", "calendar"], query: [URLQueryItem(name: "timeZone", value: timeZone)])
    }

    public func listeningTimeline(timeZone: String) async throws -> ListeningTimeline {
        try await send("GET", ["listening", "timeline"], query: [URLQueryItem(name: "timeZone", value: timeZone)])
    }

    public func listeningRecords(ids: [String]) async throws -> [ListeningSegment] {
        guard !ids.isEmpty else { return [] }
        struct Page: Decodable { let segments: [ListeningSegment] }
        let page: Page = try await send("GET", ["listening", "segments"], query: [URLQueryItem(name: "ids", value: ids.joined(separator: ","))])
        return page.segments
    }

    public func listeningBatchUploadRequest() async throws -> URLRequest {
        var request = try await makeRequest("POST", ["listening", "batches"])
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.timeoutInterval = 60
        return request
    }

    public func uploadListeningBatch(_ payload: Data) async throws -> ListeningBatchReceipt {
        var request = try await listeningBatchUploadRequest(); request.httpBody = payload
        let (data, response) = try await authorizedData(for: request)
        guard let http = response as? HTTPURLResponse else { throw InstantClientError.invalidResponse }
        guard http.statusCode == 202 else { throw decodeError(data: data, statusCode: http.statusCode) }
        return try JSONDecoder().decode(ListeningBatchReceipt.self, from: data)
    }

    /// The API receives metadata only. Audio is uploaded to the returned S3 URL separately.
    public func prepareListeningUpload(_ manifest: Data) async throws -> ListeningUploadTicket {
        var request = try await makeRequest("POST", ["listening", "uploads"])
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.httpBody = manifest
        let (data, response) = try await authorizedData(for: request)
        guard let http = response as? HTTPURLResponse else { throw InstantClientError.invalidResponse }
        guard http.statusCode == 200 else { throw decodeError(data: data, statusCode: http.statusCode) }
        return try JSONDecoder().decode(ListeningUploadTicket.self, from: data)
    }

    /// `purpose: "familyPhoto"` stages a Family photo: nobody else sees it until an album publishes it (contracts/attachments.md).
    public func prepareAttachment(id: String, name: String, mediaType: String, sizeBytes: Int, sha256: String, purpose: String? = nil) async throws -> AttachmentUploadTicket {
        let limit = switch purpose {
        case "preview": ImageEncoder.previewBytes
        case "familyPhoto" where !mediaType.lowercased().hasPrefix("image/"): ImageEncoder.sendBytes
        default: VideoSendRules.maxFileBytes
        }
        guard (1...limit).contains(sizeBytes) else { throw InstantClientError.invalidResponse }
        var body: [String: JSONValue] = [
            "id": .string(id), "name": .string(name), "mediaType": .string(mediaType), "sizeBytes": .number(Double(sizeBytes)), "sha256": .string(sha256),
        ]
        if let purpose { body["purpose"] = .string(purpose) }
        return try await send("POST", ["attachments", "prepare"], body: .object(body))
    }

    /// Completes an upload. An image names its finished `purpose: "preview"` upload (contracts/attachments.md, Images); a
    /// video also describes its duration and upright size (Videos).
    public func completeAttachment(_ id: String, preview: (id: String, width: Int, height: Int)? = nil, video: AttachmentVideo? = nil) async throws -> UploadedAttachment {
        var body: [String: JSONValue] = [:]
        if let preview {
            body["preview"] = .object(["id": .string(preview.id), "width": .number(Double(preview.width)), "height": .number(Double(preview.height))])
        }
        if let video {
            body["video"] = .object(["durationMs": .number(Double(video.durationMs)), "width": .number(Double(video.width)), "height": .number(Double(video.height))])
        }
        return try await send("POST", ["attachments", id, "complete"], body: .object(body))
    }

    /// A signed link to play an uploaded video from storage, valid about an hour (contracts/attachments.md, Videos).
    public func videoStream(fileId: String) async throws -> VideoStreamLink {
        try await send("GET", ["files", fileId, "stream"])
    }

    public func completeListeningUpload(_ batchId: String) async throws -> ListeningBatchReceipt {
        try await send("POST", ["listening", "uploads", batchId, "complete"], body: .object([:]))
    }

    public func setListeningLocationLabel(_ id: String, label: String?) async throws -> ListeningSegment {
        struct Response: Decodable { let segment: ListeningSegment }
        let response: Response = try await send("PATCH", ["listening", "segments", id, "location"],
                                               body: .object(["label": label.map(JSONValue.string) ?? .null]))
        return response.segment
    }

    public func deleteListeningSegment(_ id: String) async throws {
        struct Receipt: Decodable { let status: String }
        let _: Receipt = try await send("DELETE", ["listening", "segments", id])
    }

    public func reviewListeningSpeakers(_ id: String, review: EchoSpeakerReview) async throws -> ListeningSegment {
        struct Response: Decodable { let segment: ListeningSegment }
        let body = try JSONDecoder().decode(JSONValue.self, from: JSONEncoder().encode(review))
        let response: Response = try await send("PATCH", ["listening", "segments", id, "speakers"], body: body)
        return response.segment
    }

    public func tasks(echoNoteId: String? = nil) async throws -> [TaskSummary] {
        struct Response: Decodable { let tasks: [TaskSummary] }
        let response: Response = try await send("GET", ["tasks"], query: echoNoteId.map { [URLQueryItem(name: "echoNoteId", value: $0)] } ?? [])
        return response.tasks
    }

    public func todaySettings() async throws -> TodaySettingsResponse {
        try await send("GET", ["today", "settings"])
    }
    /// Whether the Scheduling check adds to Today: the Feed's one switch. The user's name and city belong to the profile (`updateProfile`).
    public func configureToday(enabled: Bool? = nil) async throws -> TodaySettingsResponse {
        var body: [String: JSONValue] = ["briefClientVersion": .number(3)]
        if let enabled { body["enabled"] = .bool(enabled) }
        return try await send("PUT", ["today", "settings"], body: .object(body))
    }
    /// The card shape this client renders: 5 adds `media` (contracts/moments.md, Card version 5), 6 adds game cards
    /// whose action is `open_game` (contracts/mini-games.md, Games in Moments).
    public static let todayCardVersion = "6"
    public func todayBriefs(cursor: String? = nil, date: String? = nil) async throws -> TodayPage {
        var query = [URLQueryItem(name: "limit", value: "10"), URLQueryItem(name: "cardVersion", value: Self.todayCardVersion)]
        if let cursor { query.append(URLQueryItem(name: "cursor", value: cursor)) }
        if let date { query.append(URLQueryItem(name: "date", value: date)) }
        return try await send("GET", ["today", "briefs"], query: query)
    }
    public func todayBrief(_ id: String) async throws -> TodayBrief { try await send("GET", ["today", "briefs", id], query: [URLQueryItem(name: "cardVersion", value: Self.todayCardVersion)]) }
    public func todaySource(briefID: String, recordID: String) async throws -> TodaySource { try await send("GET", ["today", "briefs", briefID, "sources", recordID]) }
    public func deleteTodayBrief(_ id: String) async throws {
        struct Response: Decodable { let status: String }
        let _: Response = try await send("DELETE", ["today", "briefs", id])
    }
    public func todayCardAction(briefID: String, cardID: String) async throws -> TodayActionResponse {
        try await send("POST", ["today", "briefs", briefID, "cards", cardID, "action"], body: .object([:]))
    }
    /// Discuss: a read-only `task_draft` that quotes the card (contracts/brief.md, Discuss and Star).
    public func todayCardDiscuss(briefID: String, cardID: String) async throws -> TodayActionResponse {
        try await send("POST", ["today", "briefs", briefID, "cards", cardID, "discuss"], body: .object([:]))
    }
    /// Sets the card's star; returns the saved value.
    public func starTodayCard(briefID: String, cardID: String, starred: Bool) async throws -> Bool {
        struct Response: Decodable { let starred: Bool }
        let response: Response = try await send("POST", ["today", "briefs", briefID, "cards", cardID, "feedback"],
            body: .object(["action": .string(starred ? "star" : "unstar")]))
        return response.starred
    }
    public func completeTodayItem(briefID: String, cardID: String, completed: Bool, revision: Int) async throws -> TodayItemState {
        try await send("PATCH", ["today", "briefs", briefID, "cards", cardID, "state"],
            body: .object(["completed": .bool(completed), "revision": .number(Double(revision))]))
    }
    public func todayCardFeedback(briefID: String, cardID: String, action: String) async throws {
        struct Response: Decodable { let status: String }
        let _: Response = try await send("POST", ["today", "briefs", briefID, "cards", cardID, "feedback"], body: .object(["action": .string(action)]))
    }
    public func resetTodayTopics() async throws {
        struct Response: Decodable { let status: String }
        let _: Response = try await send("POST", ["today", "topics", "reset"], body: .object([:]))
    }

    public func memorySummary() async throws -> MemorySummary { try await send("GET", ["memories", "summary"]) }
    /// The open space's weekly usage; a Family's when this client carries its `Impo-Owner`.
    public func usage() async throws -> SpaceUsage { try await send("GET", ["usage"]) }
    public func memories(category: String? = nil, cursor: String? = nil, limit: Int = 30) async throws -> MemoryPage {
        var query = [URLQueryItem(name: "limit", value: String(limit))]
        if let category { query.append(URLQueryItem(name: "category", value: category)) }
        if let cursor { query.append(URLQueryItem(name: "cursor", value: cursor)) }
        return try await send("GET", ["memories"], query: query)
    }
    public func deleteMemory(_ id: String) async throws {
        struct Response: Decodable { let status: String }
        let _: Response = try await send("DELETE", ["memories", id])
    }

    /// Retrying with the same clientMessageId returns the same task instead of creating another.
    public func createTask(clientMessageId: String, text: String, clientContext: MessageClientContext? = nil, attachmentIds: [String] = [], echoNoteId: String? = nil, feedSource: FeedTaskSource? = nil) async throws -> TaskReceipt {
        var body = messageBody(clientMessageId: clientMessageId, text: text, clientContext: clientContext, attachmentIds: attachmentIds)
        if let echoNoteId { body["echoNoteId"] = .string(echoNoteId) }
        if let feedSource { body["feedSource"] = .object(["briefId": .string(feedSource.briefId), "cardId": .string(feedSource.cardId)]) }
        return try await send("POST", ["tasks"], body: .object(body))
    }

    public func taskConversation(_ taskId: String, afterSequence: Int = 0, limit: Int = 100, usage: Bool = false) async throws -> TaskConversationPage {
        try await send("GET", ["tasks", taskId, "conversation"], query: [
            URLQueryItem(name: "afterSequence", value: String(afterSequence)),
            URLQueryItem(name: "limit", value: String(limit)),
        ] + Self.usageQuery(usage))
    }

    /// The newest messages of a task below a sequence; `nil` reads the end of the conversation.
    public func taskConversation(_ taskId: String, beforeSequence: Int?, limit: Int = 10, usage: Bool = false) async throws -> TaskConversationPage {
        try await send("GET", ["tasks", taskId, "conversation"], query: [
            URLQueryItem(name: "beforeSequence", value: beforeSequence.map(String.init) ?? "9007199254740991"),
            URLQueryItem(name: "limit", value: String(limit)),
        ] + Self.usageQuery(usage))
    }

    public func sendTaskMessage(_ taskId: String, clientMessageId: String, text: String, clientContext: MessageClientContext? = nil, attachmentIds: [String] = [], steer: Bool = false) async throws -> MessageReceipt {
        var body = messageBody(clientMessageId: clientMessageId, text: text, clientContext: clientContext, attachmentIds: attachmentIds)
        if steer { body["steer"] = .bool(true) }
        return try await send("POST", ["tasks", taskId, "messages"], body: .object(body))
    }

    private func messageBody(clientMessageId: String, text: String, clientContext: MessageClientContext?, attachmentIds: [String] = []) -> [String: JSONValue] {
        var body: [String: JSONValue] = ["clientMessageId": .string(clientMessageId), "text": .string(text)]
        if !attachmentIds.isEmpty { body["attachmentIds"] = .array(attachmentIds.map(JSONValue.string)) }
        if let clientContext {
            body["clientContext"] = clientContext.json
        }
        return body
    }

    public func profile() async throws -> AccountProfile {
        try await send("GET", ["profile"])
    }

    /// Partial update; omitted fields are unchanged. `onboarded` can only become true. `links` replaces the whole set and starts profile research.
    /// `displayName` (at most 100 characters) travels with the links, because research reads it; `location` sets the city and `clearLocation` removes it.
    /// `aiConsent` true agrees to the AI data disclosure and false withdraws it (contracts/client-protocol.md, AI data consent).
    /// `photoConsent` true records that the person allowed Photo Recap (contracts/client-protocol.md, Photo Recap consent).
    /// `rewindAudio` records whether new Rewinds keep their audio; it cannot be cleared.
    public func updateProfile(aiConsent: Bool? = nil, photoConsent: Bool? = nil, onboarded: Bool? = nil, mode: String? = nil, model: String? = nil, clearModel: Bool = false, region: LanguageRegionUpdate? = nil, links: ProfileLinks? = nil, linksPrompted: Bool? = nil, customInstructions: String? = nil,
                              displayName: String? = nil, location: TodayLocation? = nil, clearLocation: Bool = false, speechInput: String? = nil, rewindAudio: RewindAudioChoice? = nil) async throws -> AccountProfile {
        var body = region?.json ?? [:]
        if let aiConsent { body["aiConsent"] = .bool(aiConsent) }
        if let photoConsent { body["photoConsent"] = .bool(photoConsent) }
        if let displayName { body["displayName"] = .string(String(displayName.prefix(100))) }
        if clearLocation { body["location"] = .null }
        else if let location { body["location"] = location.json }
        if let mode { body["mode"] = .string(mode) }
        if clearModel { body["model"] = .null }
        else if let model { body["model"] = .string(model) }
        if let onboarded { body["onboarded"] = .bool(onboarded) }
        if let links { body["links"] = links.json }
        if let linksPrompted { body["linksPrompted"] = .bool(linksPrompted) }
        if let customInstructions { body["customInstructions"] = .string(customInstructions) }
        if let speechInput { body["speechInput"] = .string(speechInput) }
        if let rewindAudio { body["rewindAudio"] = .string(rewindAudio.rawValue) }
        return try await send("PATCH", ["profile"], body: .object(body))
    }

    /// Debug mode asks each read for every reply's Rebyte usage (contracts/message-actions.md).
    private static func usageQuery(_ usage: Bool) -> [URLQueryItem] { usage ? [URLQueryItem(name: "usage", value: "true")] : [] }

    /// Power shortlist and full Debug catalog. Choices are saved through updateProfile.
    public func models() async throws -> ModelCatalog {
        try await send("GET", ["models"])
    }

    /// What Impo found from the account's links (contracts/client-protocol.md, Profile links and research).
    public func profileResearch() async throws -> ProfileResearch {
        try await send("GET", ["profile", "research"])
    }

    /// Looks the user up again with the links they have now; 409 `profile_links_required` without any link.
    public func requestProfileResearch() async throws -> ProfileResearch {
        try await send("POST", ["profile", "research"])
    }

    /// Proves an App Store purchase to the server (contracts/subscriptions.md): the StoreKit 2
    /// transaction's `jwsRepresentation`. The server verifies it and answers with the account's plan.
    /// Subscriptions belong to the person (contracts/family.md): never sent with a Family's `Impo-Owner`.
    public func submitAppleTransaction(_ signedTransaction: String) async throws -> AccountPlan {
        let response: PlanResponse = try await owner(nil).send("POST", ["subscription", "apple"], body: .object(["signedTransaction": .string(signedTransaction)]))
        return response.plan
    }

    public func connectors() async throws -> ConnectorList {
        do { return try await send("GET", ["connectors"], query: [URLQueryItem(name: "include", value: "custom_mcp")]) }
        catch let error as InstantAPIError where error.statusCode == 400 && error.code == "invalid_request" {
            // Older APIs reject all shelf queries. Their legacy response keeps custom UI unavailable.
            return try await send("GET", ["connectors"])
        }
    }

    public func customConnector(_ id: String) async throws -> ConnectorSummary {
        try await send("GET", ["connectors", "custom", id])
    }
    public func saveCustomConnector(_ id: String, draft: CustomConnectorDraft, requestID: String, revision: Int?) async throws -> ConnectorSummary {
        try await send("PUT", ["connectors", "custom", id], body: draft.body(requestID: requestID, revision: revision))
    }
    public func controlCustomConnector(_ id: String, authorize: Bool, revision: Int) async throws -> CustomConnectorControl {
        try await send("POST", ["connectors", "custom", id, authorize ? "authorize" : "test"], body: .object(["expectedRevision": .number(Double(revision))]))
    }
    public func deleteCustomConnector(_ id: String, revision: Int) async throws {
        struct Receipt: Decodable { let deleted: Bool }
        let receipt: Receipt = try await send("DELETE", ["connectors", "custom", id], body: .object(["expectedRevision": .number(Double(revision))]))
        guard receipt.deleted else { throw URLError(.badServerResponse) }
    }

    public func connectorStatus(_ toolkit: String) async throws -> ConnectorStatus {
        try await send("GET", ["connectors", toolkit])
    }

    public func connectConnector(_ toolkit: String) async throws -> ConnectorConnectResponse {
        try await send("POST", ["connectors", toolkit, "connect"], body: .object([:]))
    }

    public func refreshConnector(_ toolkit: String) async throws -> ConnectorStatus {
        try await send("POST", ["connectors", toolkit, "refresh"], body: .object([:]))
    }

    public func disconnectConnector(_ toolkit: String) async throws -> ConnectorStatus {
        try await send("DELETE", ["connectors", toolkit])
    }

    /// Explicit cancellation is separate from cancelling an SSE subscription.
    public func cancelSubmission(_ id: String) async throws -> Submission {
        try await send("POST", ["submissions", id, "cancel"], body: .object([:]))
    }

    public func pendingInvocations(deviceId: String) async throws -> [PendingInvocation] {
        struct Response: Decodable { let invocations: [PendingInvocation] }
        let response: Response = try await send("GET", ["devices", deviceId, "tool-invocations"], query: [URLQueryItem(name: "status", value: "pending")])
        return response.invocations
    }

    public func claimInvocation(_ id: String, deviceId: String) async throws -> ToolClaim {
        try await send("POST", ["device-tool-invocations", id, "claim"], body: .object(["deviceId": .string(deviceId)]))
    }

    public func submitResult(_ id: String, deviceId: String, executionId: String, success: Bool, output: JSONValue? = nil, error: String? = nil) async throws -> ToolResultReceipt {
        var body: [String: JSONValue] = [
            "deviceId": .string(deviceId), "executionId": .string(executionId), "success": .bool(success),
        ]
        if let output { body["output"] = output }
        if let error { body["error"] = .string(error) }
        return try await send("POST", ["device-tool-invocations", id, "result"], body: .object(body))
    }

    /// Each subscription uses a fresh reducer. Cancel its consuming Task to close
    /// the HTTP subscription; this never invokes the server's cancel command.
    public func stream(submissionId: String) -> AsyncThrowingStream<UIMessageState, any Error> {
        AsyncThrowingStream(bufferingPolicy: .bufferingNewest(16)) { continuation in
            let task = Task {
                do {
                    var request = try await makeRequest("GET", ["submissions", submissionId, "stream"])
                    request.setValue("text/event-stream", forHTTPHeaderField: "Accept")
                    // The server sends idle keepalives every 15–20 s. The ordinary 15 s
                    // request timeout can expire first while the agent is still working.
                    request.timeoutInterval = 60
                    let (bytes, response) = try await retryingAuthorization(for: request) { request in
                        let (bytes, response) = try await session.impoBytes(for: request)
                        if (response as? HTTPURLResponse)?.statusCode == 401 {
                            // Drain the small rejection before replacing this subscription.
                            var data = Data()
                            for try await byte in bytes {
                                data.append(byte)
                                if data.count > 65_536 { break }
                            }
                            throw decodeError(data: data, statusCode: 401)
                        }
                        return (bytes, response)
                    }
                    guard let http = response as? HTTPURLResponse else { throw InstantClientError.invalidResponse }
                    guard (200..<300).contains(http.statusCode) else {
                        var data = Data()
                        for try await byte in bytes {
                            data.append(byte)
                            if data.count > 65_536 { break }
                        }
                        throw decodeError(data: data, statusCode: http.statusCode)
                    }
                    guard http.value(forHTTPHeaderField: "x-vercel-ai-ui-message-stream") == "v1",
                          http.value(forHTTPHeaderField: "content-type")?.lowercased().contains("text/event-stream") == true else {
                        throw StreamProtocolError.unsupportedStream
                    }
                    var parser = SSEParser()
                    var reducer = UIMessageReducer()
                    for try await byte in bytes {
                        try Task.checkCancellation()
                        if let event = try parser.feed(byte: byte) {
                            let state = try reducer.consume(event)
                            continuation.yield(state)
                            if state.done { break }
                        }
                    }
                    try reducer.validateEOF()
                    continuation.finish()
                } catch {
                    continuation.finish(throwing: error)
                }
            }
            continuation.onTermination = { @Sendable _ in task.cancel() }
        }
    }

    func send<Response: Decodable>(_ method: String, _ path: [String], body: JSONValue? = nil, query: [URLQueryItem] = [], gameSDK: String? = nil) async throws -> Response {
        var request = try await makeRequest(method, path, query: query)
        if let gameSDK { request.setValue(gameSDK, forHTTPHeaderField: "X-Toymix-SDK") }
        if let body { request.httpBody = try JSONEncoder().encode(body) }
        let (data, response) = try await authorizedData(for: request)
        guard let http = response as? HTTPURLResponse else { throw InstantClientError.invalidResponse }
        guard (200..<300).contains(http.statusCode) else { throw decodeError(data: data, statusCode: http.statusCode) }
        let value = try JSONDecoder().decode(Response.self, from: data)
        if let version = DataVersion.parse(http) { DataVersion.reading?.record(version) }
        return value
    }

    /// A request whose success has no body (`204 No Content`).
    func sendWithoutContent(_ method: String, _ path: [String]) async throws {
        let request = try await makeRequest(method, path, query: [])
        let (data, response) = try await authorizedData(for: request)
        guard let http = response as? HTTPURLResponse else { throw InstantClientError.invalidResponse }
        guard (200..<300).contains(http.statusCode) else { throw decodeError(data: data, statusCode: http.statusCode) }
    }

    /// Used by HTTP, SSE and native file uploads. A 401 is rejected before the
    /// server executes a command, so retry the exact body/IDs once, never other
    /// failures or an already-started stream. Cancellation must not start a retry.
    public func retryingAuthorization<Value: Sendable>(for request: URLRequest,
        operation: @Sendable (URLRequest) async throws -> Value) async throws -> Value {
        do { return try await operation(request) }
        catch {
            let unauthorized = (error as? InstantAPIError)?.statusCode == 401
                || error is InstantAuthorizationError
                || { if case InstantClientError.unexpectedHTTPStatus(401) = error { return true }; return false }()
            guard unauthorized else { throw error }
            try Task.checkCancellation()
            guard let header = request.value(forHTTPHeaderField: "Authorization"), header.hasPrefix("Bearer ") else { throw error }
            let rejected = (error as? InstantAuthorizationError)?.rejectedToken ?? String(header.dropFirst(7))
            let token = try await tokenProvider.refreshToken(rejectedToken: rejected)
            try Task.checkCancellation()
            guard token != rejected else { throw error }
            var retry = request
            retry.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
            return try await operation(retry)
        }
    }

    func authorizedData(for request: URLRequest) async throws -> (Data, URLResponse) {
        try await retryingAuthorization(for: request) { request in
            try Task.checkCancellation()
            let (data, response) = try await session.impoData(for: request)
            if (response as? HTTPURLResponse)?.statusCode == 401 {
                throw decodeError(data: data, statusCode: 401)
            }
            return (data, response)
        }
    }

    /// Downloads a delivered file once into `directory/<fileId>/<name>` and returns its local URL.
    /// The caller owns the directory and clears it when the account changes.
    public func downloadFile(_ file: DeliveredFile, into directory: URL, validateAccount: @Sendable () async throws -> Void = {}) async throws -> URL {
        try await downloadFile(file, into: directory, publish: nil, validateAccount: validateAccount)
    }

    public func downloadFile(_ file: DeliveredFile, into directory: URL, publish: DownloadPublisher?,
                             validateAccount: @Sendable () async throws -> Void) async throws -> URL {
        guard (0...(file.isVideo || file.fileId.hasPrefix("upload_") ? VideoSendRules.maxFileBytes : 104_857_600)).contains(file.sizeBytes) else { throw InstantClientError.invalidResponse }
        return try await download(fileId: file.fileId, name: file.localName, sizeBytes: file.sizeBytes, into: directory, publish: publish, validateAccount: validateAccount)
    }

    /// Downloads a card's picture the way `downloadFile` downloads a delivered file, into the same directory. Its size
    /// is not in the card, so the copy must be complete, not empty, at most 100 MB, and as long as the response's
    /// `Content-Length` when the body is not re-encoded.
    public func downloadMedia(_ media: TodayMedia, into directory: URL, validateAccount: @Sendable () async throws -> Void = {}) async throws -> URL {
        try await downloadMedia(media, into: directory, publish: nil, validateAccount: validateAccount)
    }

    public func downloadMedia(_ media: TodayMedia, into directory: URL, publish: DownloadPublisher?,
                              validateAccount: @Sendable () async throws -> Void) async throws -> URL {
        try await download(fileId: media.fileId, name: media.fileName, sizeBytes: media.sizeBytes, into: directory, publish: publish, validateAccount: validateAccount)
    }

    /// Downloads an uploaded image's preview into the same directory as its original. Its size is not in the part,
    /// so the copy must be complete, not empty, and as long as the response's `Content-Length`.
    public func downloadPreview(_ preview: AttachmentPreview, into directory: URL, validateAccount: @Sendable () async throws -> Void = {}) async throws -> URL {
        try await downloadPreview(preview, into: directory, publish: nil, validateAccount: validateAccount)
    }

    public func downloadPreview(_ preview: AttachmentPreview, into directory: URL, publish: DownloadPublisher?,
                                validateAccount: @Sendable () async throws -> Void) async throws -> URL {
        try await download(fileId: preview.fileId, name: AttachmentPreview.localName, sizeBytes: nil, into: directory, publish: publish, validateAccount: validateAccount)
    }

    /// Where the downloads above keep `fileId` in `directory`.
    public static func downloadLocation(in directory: URL, fileId: String, name: String) -> URL {
        directory.appendingPathComponent(fileId, isDirectory: true).appendingPathComponent(name)
    }

    /// Keeps bytes this device already holds, such as an upload it just finished, as the downloaded copy of `fileId`,
    /// so showing that file never downloads it.
    public static func keepDownload(_ data: Data, fileId: String, name: String, in directory: URL) throws {
        guard fileId.range(of: "^[A-Za-z0-9_-]{1,256}$", options: .regularExpression) != nil else { throw InstantClientError.invalidIdentifier }
        guard !data.isEmpty, !name.isEmpty, !name.contains("/"), name != ".", name != ".." else { throw InstantClientError.invalidResponse }
        let destination = downloadLocation(in: directory, fileId: fileId, name: name)
        try FileManager.default.createDirectory(at: destination.deletingLastPathComponent(), withIntermediateDirectories: true)
        try data.write(to: destination, options: .atomic)
    }

    /// Keeps a copy of a local file the same way, without reading it into memory.
    public static func keepDownload(copying source: URL, fileId: String, name: String, in directory: URL) throws {
        guard fileId.range(of: "^[A-Za-z0-9_-]{1,256}$", options: .regularExpression) != nil else { throw InstantClientError.invalidIdentifier }
        guard !name.isEmpty, !name.contains("/"), name != ".", name != ".." else { throw InstantClientError.invalidResponse }
        let destination = downloadLocation(in: directory, fileId: fileId, name: name)
        let folder = destination.deletingLastPathComponent()
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        let staged = folder.appendingPathComponent(".\(UUID().uuidString).part")
        defer { try? FileManager.default.removeItem(at: staged) }
        try FileManager.default.copyItem(at: source, to: staged)
        try publishDownload(staged, to: destination)
    }

    public static func publishDownload(_ staged: URL, to destination: URL) throws {
        try FileManager.default.createDirectory(at: destination.deletingLastPathComponent(), withIntermediateDirectories: true)
        if FileManager.default.fileExists(atPath: destination.path) { try? FileManager.default.removeItem(at: staged); return }
        try FileManager.default.moveItem(at: staged, to: destination)
    }

    private static func verifyDownload(_ local: URL, size: Int?, announced: Int?) throws {
        let bytes = (try FileManager.default.attributesOfItem(atPath: local.path)[.size] as? NSNumber)?.intValue
        if let expected = size ?? announced, bytes != expected { throw InstantClientError.invalidResponse }
        if size == nil, !(bytes.map { (1...104_857_600).contains($0) } ?? false) { throw InstantClientError.invalidResponse }
    }

    private func download(fileId: String, name: String, sizeBytes: Int?, into directory: URL, publish: DownloadPublisher?,
                          validateAccount: @Sendable () async throws -> Void) async throws -> URL {
        guard fileId.range(of: "^[A-Za-z0-9_-]{1,256}$", options: .regularExpression) != nil else { throw InstantClientError.invalidIdentifier }
        try Task.checkCancellation()
        try await validateAccount()
        let destination = Self.downloadLocation(in: directory, fileId: fileId, name: name)
        func complete(_ bytes: Int?, expected: Int?) -> Bool {
            guard let bytes else { return false }
            if let expected { return bytes == expected }
            return (1...104_857_600).contains(bytes)
        }
        if FileManager.default.fileExists(atPath: destination.path) {
            let bytes = try FileManager.default.attributesOfItem(atPath: destination.path)[.size] as? NSNumber
            if complete(bytes?.intValue, expected: sizeBytes) { return destination }
            try FileManager.default.removeItem(at: destination)
        }
        var request = try await makeRequest("GET", ["files", fileId])
        request.timeoutInterval = 120
        request.setValue(nil, forHTTPHeaderField: "Content-Type")
        let (downloaded, announced): (URL?, Int?) = try await retryingAuthorization(for: request) { request in
            let (location, response) = try await session.impoDownload(for: request)
            guard let http = response as? HTTPURLResponse else { throw InstantClientError.invalidResponse }
            guard (200..<300).contains(http.statusCode) else {
                let body = (try? Data(contentsOf: location)) ?? Data()
                try? FileManager.default.removeItem(at: location)
                throw decodeError(data: body, statusCode: http.statusCode)
            }
            let plain = http.value(forHTTPHeaderField: "Content-Encoding").map { $0.isEmpty || $0.lowercased() == "identity" } ?? true
            let length: Int? = plain && http.expectedContentLength >= 0 ? Int(http.expectedContentLength) : nil
            if let publish {
                defer { try? FileManager.default.removeItem(at: location) }
                try Self.verifyDownload(location, size: sizeBytes, announced: length)
                try Task.checkCancellation()
                try await publish(location, destination)
                return (nil, length)
            }
            // The system deletes its temporary file when this closure returns.
            let staged = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
            try FileManager.default.moveItem(at: location, to: staged)
            return (staged, length)
        }
        guard let downloaded else { return destination }
        do {
            try Task.checkCancellation()
            try await validateAccount()
            try Self.verifyDownload(downloaded, size: sizeBytes, announced: announced)
            try Self.publishDownload(downloaded, to: destination)
        } catch {
            try? FileManager.default.removeItem(at: downloaded)
            throw error
        }
        return destination
    }

    func makeRequest(_ method: String, _ path: [String], query: [URLQueryItem] = []) async throws -> URLRequest {
        let safe = CharacterSet(charactersIn: "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789-_")
        guard path.allSatisfy({ !$0.isEmpty && $0.unicodeScalars.allSatisfy(safe.contains) }) else {
            throw InstantClientError.invalidIdentifier
        }
        var url = baseURL.appendingPathComponent("api/v1")
        for part in path { url.appendPathComponent(part) }
        guard var components = URLComponents(url: url, resolvingAgainstBaseURL: false) else { throw InstantClientError.invalidResponse }
        if !query.isEmpty { components.queryItems = query }
        guard let requestURL = components.url else { throw InstantClientError.invalidResponse }
        var request = URLRequest(url: requestURL)
        request.httpMethod = method
        request.timeoutInterval = path.prefix(2) == ["connectors", "custom"] ? 160 : path.first == "attachments" && path.last == "complete" ? 610 : 15
        let token = try await tokenProvider.token()
        request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.setValue(InterfaceLanguage.current, forHTTPHeaderField: InterfaceLanguage.header)
        request.setValue("1", forHTTPHeaderField: "Impo-Group-Chat")
        request.setValue("2", forHTTPHeaderField: "Impo-AI-Disclosure")
        if method == "GET", path == ["sync"] || (path == ["conversation"] && query.contains { $0.name == "authorSequences" })
            || (localMainChat && [["contexts"], ["read-state"], ["events"], ["conversation"]].contains(path)) {
            request.setValue("1", forHTTPHeaderField: "Impo-Message-Sync")
            request.setValue("1", forHTTPHeaderField: "Impo-System-Messages")
        }
        if let ownerID { request.setValue(ownerID, forHTTPHeaderField: "Impo-Owner") }
        return request
    }

    func decodeError(data: Data, statusCode: Int) -> any Error {
        struct Envelope: Decodable {
            struct Detail: Decodable { let code: String; let message: String; let retryable: Bool }
            let error: Detail
            let requestId: String?
        }
        guard let body = try? JSONDecoder().decode(Envelope.self, from: data) else {
            return InstantClientError.unexpectedHTTPStatus(statusCode)
        }
        // The account withdrew or never agreed to AI processing on another device: the app shows the disclosure again.
        if body.error.code == "ai_consent_required" { NotificationCenter.default.post(name: .instantAIConsentRequired, object: nil) }
        // The active Family is gone for this person (left, removed, dissolved): the app returns to Personal.
        if statusCode == 403, body.error.code == "owner_unavailable" { NotificationCenter.default.post(name: .instantOwnerUnavailable, object: ownerID) }
        return InstantAPIError(statusCode: statusCode, code: body.error.code, message: body.error.message, retryable: body.error.retryable, requestId: body.requestId)
    }
}

public extension Notification.Name {
    /// A request was refused with `ai_consent_required` (contracts/client-protocol.md, AI data consent).
    static let instantAIConsentRequired = Notification.Name("ai.impo.aiConsentRequired")
}
