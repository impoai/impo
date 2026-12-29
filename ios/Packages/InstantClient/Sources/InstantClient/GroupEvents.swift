import Foundation

public struct GroupEvent: Codable, Equatable, Hashable, Sendable {
    public enum Kind: String, Codable, Sendable { case joined, renamed, ownerChanged, boosted }

    public let kind: Kind
    public let userId: String?
    public let name: String?

    public init(kind: Kind, userId: String? = nil, name: String? = nil) {
        self.kind = kind; self.userId = userId; self.name = name
    }

    public init?(_ data: JSONValue?) {
        guard let kind = data?["kind"]?.string.flatMap(Kind.init(rawValue:)) else { return nil }
        let userId = data?["userId"]?.string.flatMap { $0.isEmpty ? nil : $0 }
        let name = data?["name"]?.string.flatMap { $0.isEmpty ? nil : $0 }
        switch kind {
        case .joined, .ownerChanged, .boosted: guard userId != nil else { return nil }
        case .renamed: guard name != nil else { return nil }
        }
        self.init(kind: kind, userId: userId, name: name)
    }

    public static let partType = "data-impo-group-event"

    public static func from(parts: [JSONValue]) -> GroupEvent? {
        parts.lazy.filter { $0["type"]?.string == partType }.compactMap { GroupEvent($0["data"]) }.first
    }
}

public enum ContentReportReason: String, CaseIterable, Sendable {
    case harassment, illegal, spam, other
}

public struct ContentReportReceipt: Decodable, Sendable {
    public struct Report: Decodable, Sendable { public let id: String; public let createdAt: String }
    public let report: Report
}

public extension InstantClient {
    func report(reason: ContentReportReason, note: String, messageID: String?) async throws -> ContentReportReceipt {
        let trimmed = note.trimmingCharacters(in: .whitespacesAndNewlines)
        var body: [String: JSONValue] = ["reason": .string(reason.rawValue)]
        if !trimmed.isEmpty { body["note"] = .string(String(trimmed.prefix(1000))) }
        if let messageID { body["messageId"] = .string(messageID) }
        return try await send("POST", ["reports"], body: .object(body))
    }
}
