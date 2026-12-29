import Foundation

public struct MemberMention: Codable, Equatable, Hashable, Sendable {
    public let userId: String
    public let name: String
    public init(userId: String, name: String) { self.userId = userId; self.name = name }
}

public struct MessageMention: Codable, Equatable, Hashable, Sendable {
    public let userId: String
    public let name: String
    public let isSelf: Bool
    public init(userId: String, name: String, isSelf: Bool) { self.userId = userId; self.name = name; self.isSelf = isSelf }
    private enum CodingKeys: String, CodingKey { case userId, name, isSelf = "self" }
    public init(from decoder: any Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        userId = try c.decode(String.self, forKey: .userId)
        name = try c.decode(String.self, forKey: .name)
        isSelf = (try? c.decodeIfPresent(Bool.self, forKey: .isSelf)) ?? false
    }
}

public struct MentionRange: Equatable, Sendable {
    public let start: Int
    public let end: Int
    public let name: String
    public var range: NSRange { NSRange(location: start, length: end - start) }
}

public extension MainChatMentions {
    private static let startPattern = try! NSRegularExpression(pattern: "^(?:[^\\p{L}\\p{N}_@]|\\p{Script=Han})$")
    private static let latinPattern = try! NSRegularExpression(pattern: "^[\\p{Script=Latin}\\p{N}_]$")

    static func memberChoices<T>(_ members: [T], query: String, name: (T) -> String) -> [T] {
        let typed = fold(query.trimmingCharacters(in: .whitespacesAndNewlines))
        let named = members.compactMap { member -> (member: T, folded: String)? in
            let text = name(member)
            return text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? nil : (member, fold(text))
        }
        guard !typed.isEmpty else { return named.map { $0.member } }
        let starts = named.map { entry in entry.folded.components(separatedBy: .whitespacesAndNewlines).contains { $0.hasPrefix(typed) } }
        let first = named.indices.filter { starts[$0] }.map { named[$0].member }
        let then = named.indices.filter { !starts[$0] && named[$0].folded.contains(typed) }.map { named[$0].member }
        return first + then
    }

    static func mentionRanges(_ text: String, names: [String]) -> [MentionRange] {
        var seen = Set<String>()
        let ordered = names.filter { !$0.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty && seen.insert($0).inserted }
            .enumerated().sorted { $0.element.utf16.count != $1.element.utf16.count ? $0.element.utf16.count > $1.element.utf16.count : $0.offset < $1.offset }
            .map(\.element)
        let units = Array(text.utf16)
        let at = UInt16(UInt8(ascii: "@"))
        var ranges: [MentionRange] = []
        var index = 0
        while index < units.count {
            guard units[index] == at, let name = ordered.first(where: { mention(units, at: index, name: $0) }) else { index += 1; continue }
            let length = name.utf16.count
            ranges.append(MentionRange(start: index, end: index + 1 + length, name: name))
            index += 1 + length
        }
        return ranges
    }

    static func sentMentions(_ text: String, picked: [MemberMention]) -> [String] {
        let body = text.components(separatedBy: "\n").filter { !$0.hasPrefix(">") }.joined(separator: "\n")
        let found = Set(mentionRanges(body, names: picked.map(\.name)).map(\.name))
        var seen = Set<String>()
        return picked.filter { found.contains($0.name) }.map(\.userId).filter { seen.insert($0).inserted }
    }

    static func inserting(_ text: String, name: String) -> String {
        if query(in: text) == "" { return completing(text, with: name) }
        let separator = text.isEmpty || text.last?.isWhitespace == true ? "" : " "
        return text + separator + "@" + name + " "
    }

    static func unreadMention<Message>(_ messages: [Message], lastRead: Int?, seen: Set<String>, id: (Message) -> String,
                                       sequence: (Message) -> Int?, mentionsReader: (Message) -> Bool) -> Message? {
        guard let lastRead, lastRead != .max else { return nil }
        return messages.first { message in
            guard let at = sequence(message), at > lastRead, mentionsReader(message) else { return false }
            return !seen.contains(id(message))
        }
    }

    private static func fold(_ value: String) -> String {
        String(String.UnicodeScalarView(value.decomposedStringWithCompatibilityMapping.unicodeScalars.filter {
            switch $0.properties.generalCategory {
            case .nonspacingMark, .spacingMark, .enclosingMark: false
            default: true
            }
        })).lowercased()
    }

    private static func matches(_ pattern: NSRegularExpression, _ scalar: Unicode.Scalar?) -> Bool {
        guard let scalar else { return false }
        let value = String(scalar)
        return pattern.firstMatch(in: value, range: NSRange(value.startIndex..., in: value)) != nil
    }

    private static func mention(_ units: [UInt16], at index: Int, name: String) -> Bool {
        let nameUnits = Array(name.utf16)
        guard !nameUnits.isEmpty, index + 1 + nameUnits.count <= units.count,
              Array(units[(index + 1)..<(index + 1 + nameUnits.count)]) == nameUnits else { return false }
        if index > 0, !matches(startPattern, String(decoding: units[..<index], as: UTF16.self).unicodeScalars.last) { return false }
        guard matches(latinPattern, name.unicodeScalars.last) else { return true }
        let rest = String(decoding: units[(index + 1 + nameUnits.count)...], as: UTF16.self)
        return !matches(latinPattern, rest.unicodeScalars.first)
    }
}

public enum GroupRowPreview: Equatable, Sendable {
    case mentioned
    case draft(String)
    case message

    public static func of(mentioned: Bool, draft: String?) -> GroupRowPreview {
        if mentioned { return .mentioned }
        let line = draft.flatMap { text in
            text.components(separatedBy: .newlines).lazy.map { $0.trimmingCharacters(in: .whitespaces) }.first { !$0.isEmpty }
        }
        return line.map(GroupRowPreview.draft) ?? .message
    }
}
