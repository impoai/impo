import struct ResponseText.ResponseMath
import Foundation
import InstantClient
import Markdown

/// One parsed snapshot supplies both the visual response and cross-paragraph selection.
/// Protect TeX before CommonMark consumes backslashes such as \( and \[.
struct ResponseDocument: Equatable {
    struct Inline: Equatable {
        let markdown: String
        let plain: String
        let latex: String?
    }
    struct ListEntry: Equatable {
        let marker: String
        let blocks: [Block]
    }
    enum Column: Equatable { case leading, center, trailing }
    indirect enum Block: Equatable {
        case paragraph(Inline), heading(Int, Inline), code(String, String), math(String)
        case quote([Block]), list([ListEntry]), table([Inline], [Column], [[Inline]]), divider
    }
    let blocks: [Block]
    let plainText: String
    /// Labels of the trailing list when its every item is only a reply link.
    let replyChoices: [String]
    /// The source without that list.
    let replyBody: String
    let linkNeedsUpdate: Bool

    init(_ source: String) {
        let math = ResponseMath(source)
        let document = Document(parsing: math.protected, options: [.disableSmartOpts])
        func plain(_ node: any Markup) -> String {
            if let text = node as? Markdown.Text { return math.restore(text.string) }
            if let code = node as? InlineCode { return math.restore(code.code) }
            if node is SoftBreak { return " " }
            if node is LineBreak { return "\n" }
            if let html = node as? InlineHTML { return math.restore(html.rawHTML) }
            return node.children.map(plain).joined()
        }
        func inline(_ node: any Markup) -> Inline {
            let formatted = node.children.map { $0.detachedFromParent.format() }.joined().trimmingCharacters(in: .whitespacesAndNewlines)
            return Inline(markdown: math.hasIncomplete(formatted) ? "" : math.restore(formatted), plain: plain(node), latex: math.hasIncomplete(formatted) ? nil : math.latex(formatted))
        }
        func convert(_ node: any Markup) -> [Block] {
            if let code = node as? CodeBlock { return [.code(code.language ?? "", math.restore(code.code).trimmingTrailingNewline)] }
            if let heading = node as? Heading { return [.heading(heading.level, Inline(markdown: math.restore(heading.children.map { $0.detachedFromParent.format() }.joined()), plain: plain(heading), latex: math.latex(heading.children.map { $0.detachedFromParent.format() }.joined())))] }
            if let paragraph = node as? Paragraph {
                let formatted = paragraph.detachedFromParent.format().trimmingCharacters(in: .whitespacesAndNewlines)
                var remaining = formatted, result: [Block] = []
                while let next = math.equations.compactMap({ key, equation -> (Range<String.Index>, String)? in
                    guard equation.display, equation.complete, let range = remaining.range(of: key) else { return nil }
                    return (range, equation.source)
                }).min(by: { $0.0.lowerBound < $1.0.lowerBound }) {
                    let prefix = String(remaining[..<next.0.lowerBound]).trimmingCharacters(in: .whitespacesAndNewlines)
                    if !prefix.isEmpty {
                        let parsed = Document(parsing: prefix, options: [.disableSmartOpts])
                        result.append(.paragraph(Inline(markdown: math.restore(prefix), plain: parsed.children.map(plain).joined(), latex: math.latex(prefix))))
                    }
                    result.append(.math(next.1))
                    remaining = String(remaining[next.0.upperBound...]).trimmingCharacters(in: .whitespacesAndNewlines)
                }
                if result.isEmpty { return [.paragraph(inline(paragraph))] }
                if !remaining.isEmpty {
                    let parsed = Document(parsing: remaining, options: [.disableSmartOpts])
                    result.append(.paragraph(Inline(markdown: math.restore(remaining), plain: parsed.children.map(plain).joined(), latex: math.latex(remaining))))
                }
                return result
            }
            if let quote = node as? BlockQuote { return [.quote(quote.children.flatMap(convert))] }
            if node is OrderedList || node is UnorderedList {
                let start = (node as? OrderedList)?.startIndex
                let entries = node.children.enumerated().map { index, item in
                    let marker: String
                    if let checkbox = (item as? ListItem)?.checkbox { marker = checkbox == .checked ? "☑" : "☐" }
                    else { marker = start.map { "\($0 + UInt(index))." } ?? "•" }
                    return ListEntry(marker: marker, blocks: item.children.flatMap(convert))
                }
                return [.list(entries)]
            }
            if let table = node as? Markdown.Table {
                let columns: [Column] = table.columnAlignments.map {
                    switch $0 { case .center: .center; case .right: .trailing; default: .leading }
                }
                return [.table(table.head.cells.map(inline), columns, table.body.rows.map { $0.cells.map(inline) })]
            }
            if node is ThematicBreak { return [.divider] }
            if let html = node as? HTMLBlock { return [.paragraph(Inline(markdown: "", plain: math.restore(html.rawHTML), latex: nil))] }
            return node.children.flatMap(convert)
        }
        func unsupported(_ node: any Markup) -> Bool {
            if let link = node as? Markdown.Link, let destination = link.destination {
                return Self.needsUpdate(destination)
            }
            return !(node is Markdown.Image) && node.children.contains(where: unsupported)
        }
        linkNeedsUpdate = source.localizedCaseInsensitiveContains("ai.impo://") && document.children.contains(where: unsupported)
        blocks = document.children.flatMap(convert)
        plainText = Self.text(blocks)
        // A trailing list made only of reply links becomes chips (contracts/reply-parts.md).
        func replyLabel(_ item: ListItem) -> String? {
            guard item.checkbox == nil, item.childCount == 1, let paragraph = item.child(at: 0) as? Paragraph else { return nil }
            let content = paragraph.children.filter { node in
                !(node is SoftBreak) && !((node as? Markdown.Text)?.string.allSatisfy(\.isWhitespace) ?? false)
            }
            guard content.count == 1, let link = content.first as? Markdown.Link, ReplyParts.isReplyLink(link.destination) else { return nil }
            let label = plain(link).trimmingCharacters(in: .whitespacesAndNewlines)
            return label.isEmpty ? nil : label
        }
        if document.childCount > 0, let list = document.child(at: document.childCount - 1) as? ListItemContainer,
           case let labels = Array(list.listItems).map(replyLabel), !labels.isEmpty, labels.allSatisfy({ $0 != nil }),
           let line = list.range?.lowerBound.line {
            replyChoices = labels.compactMap { $0 }
            let before = math.protected.components(separatedBy: "\n").prefix(line - 1).joined(separator: "\n")
            replyBody = math.restore(before).replacingOccurrences(of: "\\s+$", with: "", options: .regularExpression)
        } else {
            replyChoices = []
            replyBody = source
        }
    }

    /// The readable text of each blockquote that no other blockquote encloses, in order.
    var quotes: [String] { Self.quotes(in: blocks) }

    static func needsUpdate(_ address: String, hostsGames: Bool = ReplyLayout.hostsGames) -> Bool {
        guard let url = URLComponents(string: address), url.scheme?.lowercased() == "ai.impo",
              url.user == nil, url.password == nil, url.port == nil, let host = url.percentEncodedHost?.lowercased(),
              host.range(of: "^[a-z][a-z0-9._-]*$", options: .regularExpression) != nil else { return false }
        switch host {
        case "family":
            guard let route = url.percentEncodedPath.split(separator: "/").first else { return false }
            return !["trail", "photos"].contains(route.lowercased())
        case "reply":
            return address.lowercased() != "ai.impo://reply"
        case "game":
            return !hostsGames
        case "rewind", "files", "sticker", "photos", "phone", "join", "callback", "share", "triggers", "listening":
            return false
        default:
            return true
        }
    }

    static func driveLinks(in markdown: String) -> [DriveReplyFile] {
        guard markdown.range(of: DriveLink.prefix, options: .caseInsensitive) != nil else { return [] }
        let document = Document(parsing: ResponseMath(markdown).protected, options: [.disableSmartOpts])
        func links(_ node: any Markup) -> [DriveReplyFile] {
            if let link = node as? Markdown.Link, let address = link.destination,
               let url = URL(string: address), let target = DriveLink(url) {
                return [DriveReplyFile(url: url, target: target, label: link.plainText)]
            }
            return node.children.flatMap(links)
        }
        return document.children.flatMap(links)
    }

    static func quotes(in blocks: [Block]) -> [String] {
        blocks.flatMap { block -> [String] in
            switch block {
            case .quote(let children): [text(children)]
            case .list(let entries): entries.flatMap { quotes(in: $0.blocks) }
            default: []
            }
        }
    }

    static func text(_ blocks: [Block]) -> String {
        blocks.map { block in
            switch block {
            case .paragraph(let inline), .heading(_, let inline): inline.plain
            case .code(_, let text), .math(let text): text
            case .quote(let children): text(children)
            case .list(let entries): entries.map { "\($0.marker) \(text($0.blocks))" }.joined(separator: "\n")
            case .table(let head, _, let rows): ([head] + rows).map { $0.map(\.plain).joined(separator: "\t") }.joined(separator: "\n")
            case .divider: "—"
            }
        }.joined(separator: "\n\n")
    }
}

private extension String {
    var trimmingTrailingNewline: String { hasSuffix("\n") ? String(dropLast()) : self }
}

enum ReplyTextLinks {
    struct Match {
        let range: NSRange
        let link: MessageLink
    }

    static func markdown(_ source: String) -> String {
        guard source.contains("://") else { return source }
        let text = NSMutableString(string: source)
        for match in matches(in: source, find: addresses).reversed() where keepsEmphasis(around: match.range, in: source as NSString) {
            text.replaceCharacters(in: match.range, with: "<\(shown(match.link))>")
        }
        return text as String
    }

    private static func shown(_ link: MessageLink) -> String { link.text.replacingOccurrences(of: "&amp;", with: "&") }

    private static func addresses(_ raw: String, _ node: Markdown.Text) -> [MessageLink] {
        guard raw.contains("://") else { return [] }
        let next = node.parent?.child(at: node.indexInParent + 1)
        let joined = next != nil && !(next is SoftBreak) && !(next is LineBreak)
        let found = MessageLinks.replyAddresses(raw, joined: joined)
        guard found.map(shown) == MessageLinks.replyAddresses(node.string, joined: joined).map(\.text) else { return [] }
        return found.filter { !$0.text.contains("$") }
    }

    private static let emphasisMarks = CharacterSet(charactersIn: "*_~")
    private static let emphasisEdges = CharacterSet.whitespacesAndNewlines.union(.punctuationCharacters).union(CharacterSet(charactersIn: "$+<=>^`|"))

    private static func keepsEmphasis(around range: NSRange, in text: NSString) -> Bool {
        func closes(_ edge: Int, step: Int) -> Bool {
            var index = edge
            while index >= 0, index < text.length, let mark = Unicode.Scalar(text.character(at: index)), emphasisMarks.contains(mark) { index += step }
            guard index != edge, index >= 0, index < text.length else { return true }
            return Unicode.Scalar(text.character(at: index)).map(emphasisEdges.contains) ?? false
        }
        return closes(range.location - 1, step: -1) && closes(NSMaxRange(range), step: 1)
    }

    static func matches(in source: String, find: @escaping (_ raw: String, _ node: Markdown.Text) -> [MessageLink]) -> [Match] {
        let math = ResponseMath(source)
        let bytes = Array(math.protected.utf8)
        let lineStarts = [0] + bytes.indices.filter { bytes[$0] == 10 }.map { $0 + 1 }
        func offset(_ location: SourceLocation) -> Int? {
            guard lineStarts.indices.contains(location.line - 1), location.column > 0 else { return nil }
            return lineStarts[location.line - 1] + location.column - 1
        }
        var found: [(Range<Int>, MessageLink)] = []
        func scan(_ node: any Markup) {
            if node is Markdown.Link || node is Markdown.Image || node is InlineCode || node is CodeBlock || node is InlineHTML { return }
            guard let leaf = node as? Markdown.Text else { node.children.forEach(scan); return }
            guard let range = leaf.range, let start = offset(range.lowerBound), let end = offset(range.upperBound),
                  start < end, end <= bytes.count else { return }
            let text = String(decoding: bytes[start..<end], as: UTF8.self)
            for link in find(text, leaf) where math.restore(link.text) == link.text {
                let prefix = String.Index(utf16Offset: link.start, in: text)
                let first = start + text[..<prefix].utf8.count
                found.append((first..<first + link.text.utf8.count, link))
            }
        }
        scan(Document(parsing: math.protected, options: [.disableSmartOpts]))
        var result: [Match] = []
        var cursor = 0, location = 0
        for (range, link) in found.sorted(by: { $0.0.lowerBound < $1.0.lowerBound }) where range.lowerBound >= cursor {
            location += math.restore(String(decoding: bytes[cursor..<range.lowerBound], as: UTF8.self)).utf16.count
            let length = link.text.utf16.count
            result.append(Match(range: NSRange(location: location, length: length), link: link))
            cursor = range.upperBound
            location += length
        }
        return result
    }
}

struct ReplyPhoneLinks {
    let matches: [ReplyTextLinks.Match]

    init(_ source: String) {
        guard source.range(of: "[0-9](?:[ ()-]*[0-9]){6,}", options: .regularExpression) != nil else { matches = []; return }
        matches = ReplyTextLinks.matches(in: source) { text, _ in MessageLinks.find(text).filter { $0.kind == .phone } }
    }

    func markdown(_ source: String) -> (text: String, contacts: [String: MessageLink]) {
        guard !matches.isEmpty else { return (source, [:]) }
        let text = NSMutableString(string: source)
        var route = "ai.impo://phone"
        while source.localizedCaseInsensitiveContains(route) { route += "x" }
        var contacts: [String: MessageLink] = [:]
        for (index, match) in matches.enumerated().reversed() {
            let address = "\(route)/\(index)"
            text.replaceCharacters(in: match.range, with: "[\(match.link.text)](<\(address)>)")
            contacts[address] = match.link
        }
        return (text as String, contacts)
    }
}

typealias ResponseMath = ResponseText.ResponseMath
