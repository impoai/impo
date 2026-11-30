import struct ResponseText.ResponseMath
import Foundation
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
        if let list = document.child(at: document.childCount - 1) as? ListItemContainer,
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

typealias ResponseMath = ResponseText.ResponseMath
