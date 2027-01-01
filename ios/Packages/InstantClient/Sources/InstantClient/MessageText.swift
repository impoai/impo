import Foundation

/// A link in a person's message (contracts/message-actions.md, Message text). `start` and `end` are UTF-16 offsets.
public struct MessageLink: Equatable, Sendable {
    public enum Kind: String, Sendable { case url, email, phone }
    public let start: Int
    public let end: Int
    public let text: String
    public let kind: Kind
    public let href: String
}

/// The links in a person's message, as Web `messageLinks` and Android `messageLinks` find them.
public enum MessageLinks {
    private static let urlChars = "A-Za-z0-9\\-._~:/?#\\[\\]@!$&'()*+,;=%"
    private static let label = "[A-Za-z0-9](?:[A-Za-z0-9\\-]*[A-Za-z0-9])?"
    private static let candidate = try! NSRegularExpression(pattern:
        "([Hh][Tt][Tt][Pp][Ss]?://[\(urlChars)]+)" +
        "|([A-Za-z0-9._%+\\-]+@\(label)(?:\\.\(label)){0,20}\\.[A-Za-z]{2,})" +
        "|((?:\(label)\\.){1,20}[A-Za-z]{2,}(?::[0-9]{1,5})?(?:[/?#][\(urlChars)]*)?)" +
        "|((?:\\+[0-9]{1,3}[ \\-]?)?\\([0-9]{2,4}\\)[ \\-]?[0-9](?:[ \\-]?[0-9]){0,29}|\\+?[0-9](?:[ \\-]?[0-9]){1,29})")

    public static let topLevelDomains: Set<String> = Set((
        "com net org edu gov mil info biz io ai app dev co me cn hk tw mo jp kr sg my th vn ph in au nz uk us ca de fr it es nl " +
        "se fi dk ch ru br mx eu asia xyz top site online store shop tech cloud link live news blog wiki page art vip club " +
        "ink work design email fm tv cc ly gg so to im la").split(separator: " ").map(String.init))

    private static let before = Set("@._-/+%&=~#$\\¥￥€£".utf16)
    private static let trailing = Set(".,;:!?'\"*".utf16)

    private static func isAlnum(_ c: UInt16?) -> Bool {
        guard let c else { return false }
        return (48...57).contains(c) || (65...90).contains(c) || (97...122).contains(c)
    }
    private static func isDigit(_ c: UInt16?) -> Bool { c.map { (48...57).contains($0) } ?? false }
    private static func joins(_ c: UInt16?) -> Bool { isAlnum(c) || c.map(before.contains) == true }

    public static func find(_ text: String) -> [MessageLink] {
        let units = Array(text.utf16)
        let string = text as NSString
        func at(_ i: Int) -> UInt16? { i >= 0 && i < units.count ? units[i] : nil }
        var links: [MessageLink] = []
        var start = 0
        while start < units.count {
            if joins(at(start - 1)) || !(isAlnum(units[start]) || units[start] == 43 || units[start] == 40) { start += 1; continue }
            var link: MessageLink?
            if let match = candidate.firstMatch(in: text, options: .anchored, range: NSRange(location: start, length: units.count - start)) {
                let kind: MessageLink.Kind = match.range(at: 2).location != NSNotFound ? .email : match.range(at: 4).location != NSNotFound ? .phone : .url
                var end = start + match.range.length
                if kind == .url { end = trimmedEnd(units, start, end) }
                link = accept(string, units, start, end, kind, scheme: match.range(at: 1).location != NSNotFound, at: at)
            }
            if let link { links.append(link); start = link.end } else { start += 1 }
        }
        return links
    }

    private static let replyAddress = try! NSRegularExpression(
        pattern: "^https?://(?:[\\w\\-]+\\.)+([\\w\\-]+)(?::[0-9]{1,5})?([/?#].*)?$", options: .caseInsensitive)

    /// The complete bare `http` and `https` addresses in a run of an agent reply's text (contracts/reply-parts.md, Bare
    /// web addresses). `joined` says that other inline content follows the run directly.
    public static func replyAddresses(_ text: String, joined: Bool = false) -> [MessageLink] {
        guard text.contains("://") else { return [] }
        let units = Array(text.utf16)
        return find(text).filter { link in
            guard link.kind == .url, let address = replyAddress.firstMatch(
                in: link.text, range: NSRange(location: 0, length: link.text.utf16.count)) else { return false }
            let complete = isAlnum(units[link.end - 1])
            guard link.end < units.count else { return complete || !joined }
            let next = units[link.end]
            if next == 92 || next == 123 { return false }
            guard next > 127, let letter = Unicode.Scalar(next), CharacterSet.alphanumerics.contains(letter) else { return true }
            let domain = (link.text as NSString).substring(with: address.range(at: 1)).lowercased()
            return next >= 0x2E80 && complete && (address.range(at: 2).location != NSNotFound || topLevelDomains.contains(domain))
        }
    }

    private static func trimmedEnd(_ units: [UInt16], _ start: Int, _ end: Int) -> Int {
        var end = end
        func count(_ c: UInt16) -> Int { units[start..<end].filter { $0 == c }.count }
        while end > start {
            let c = units[end - 1]
            if trailing.contains(c) || (c == 41 && count(40) < count(41)) || (c == 93 && count(91) < count(93)) { end -= 1 } else { break }
        }
        return end
    }

    private static func accept(_ string: NSString, _ units: [UInt16], _ start: Int, _ end: Int, _ kind: MessageLink.Kind,
                               scheme: Bool, at: (Int) -> UInt16?) -> MessageLink? {
        let value = string.substring(with: NSRange(location: start, length: end - start))
        let next = at(end)
        switch kind {
        case .phone:
            if isAlnum(next) || ((next == 46 || next == 44) && isDigit(at(end + 1))) { return nil }
            let plus = value.hasPrefix("+")
            let groups = value.dropFirst(plus ? 1 : 0).split(whereSeparator: { " -()".contains($0) })
            let digits = groups.joined()
            guard (7...15).contains(digits.count), groups.dropFirst().allSatisfy({ $0.count >= (plus ? 2 : 3) }) else { return nil }
            if digits == value {
                let mobile = digits.count == 11 && digits.hasPrefix("1") && digits.dropFirst().first.map { ("3"..."9").contains($0) } == true
                let service = digits.count == 10 && (digits.hasPrefix("400") || digits.hasPrefix("800"))
                let landline = (10...12).contains(digits.count) && digits.hasPrefix("0")
                guard mobile || service || landline else { return nil }
            }
            return MessageLink(start: start, end: end, text: value, kind: kind, href: "tel:\(plus ? "+" : "")\(digits)")
        case .email:
            if isAlnum(next) || next == 64 { return nil }
            return MessageLink(start: start, end: end, text: value, kind: kind, href: "mailto:\(value)")
        case .url:
            if isAlnum(next) || next == 64 { return nil }
            if scheme {
                guard let separator = value.range(of: "://") else { return nil }
                guard let first = value[separator.upperBound...].utf16.first, isAlnum(first) else { return nil }
                return MessageLink(start: start, end: end, text: value, kind: kind,
                                   href: value[..<separator.upperBound].lowercased() + value[separator.upperBound...])
            }
            let host = value.split(whereSeparator: { ":/?#".contains($0) }).first.map(String.init) ?? value
            let tld = host.split(separator: ".").last.map { $0.lowercased() } ?? ""
            guard host.lowercased().hasPrefix("www.") || topLevelDomains.contains(tld) else { return nil }
            return MessageLink(start: start, end: end, text: value, kind: kind, href: "https://\(value)")
        }
    }
}

/// A message or draft that starts with a Markdown quote, as Reply writes it: one or more `>` lines, then an empty line.
public struct MessageQuote: Equatable, Sendable {
    /// The quote block exactly as written, with the empty line after it; empty without a quote.
    public let prefix: String
    /// The quoted text without its `>` marks; nil without a quote.
    public let quote: String?
    /// The text under the quote.
    public let body: String

    public init(_ text: String) {
        guard text.hasPrefix(">"), let end = text.range(of: "\n\n"),
              text[..<end.lowerBound].split(separator: "\n", omittingEmptySubsequences: false).allSatisfy({ $0.hasPrefix(">") }) else {
            prefix = ""; quote = nil; body = text; return
        }
        prefix = String(text[..<end.upperBound])
        quote = text[..<end.lowerBound].split(separator: "\n", omittingEmptySubsequences: false)
            .map { String($0.dropFirst($0.hasPrefix("> ") ? 2 : 1)) }.joined(separator: "\n")
        body = String(text[end.upperBound...])
    }

    /// A sent message's own words and the quote shown under its bubble; a quote with nothing under it stays the words.
    public static func message(_ text: String) -> (quote: String?, body: String) {
        let split = MessageQuote(text)
        guard let quote = split.quote, !split.body.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return (nil, text) }
        return (quote, split.body)
    }
}

public enum MessageFold {
    public static let maxLines = 20
    public static let maxCharacters = 1000
    public static let shownRows = 12
    public static let rowWidth = 36

    public static func preview(_ text: String) -> String? {
        var lines = 1, characters = 0, row = 1, column = 0
        var cut: String.Index?
        var folds = false
        for index in text.indices {
            let character = text[index]
            characters += 1
            if character.isNewline {
                lines += 1
                row += 1
                column = 0
            } else {
                let width = character.unicodeScalars.first!.value >= 0x1100 ? 2 : 1
                if column + width > rowWidth { row += 1; column = 0 }
                column += width
            }
            if cut == nil && row > shownRows { cut = index }
            if lines > maxLines || characters > maxCharacters { folds = true; break }
        }
        guard folds, let cut else { return nil }
        let shown = text[..<cut]
        let end = shown.lastIndex { !$0.isWhitespace }.map(shown.index(after:)) ?? shown.startIndex
        return String(shown[..<end]) + "…"
    }
}
