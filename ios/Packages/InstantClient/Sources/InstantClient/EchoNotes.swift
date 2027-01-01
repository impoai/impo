import Foundation

public struct EchoNotePage: Codable, Equatable, Sendable {
    public let notes: [EchoNote]
    public let nextCursor: String?
}
public struct EchoNote: Codable, Equatable, Identifiable, Sendable {
    public let id: String
    /// The session the Note summarizes; the same value as `id` for Notes written per session.
    public var sessionId: String? = nil
    public let status: String
    public let title: String
    public let summary: String?
    public let startedAt: String
    public let endedAt: String
    public let updatedAt: String
    public let document: EchoNoteDocument?
    public let sources: [EchoNoteSource]?
}
public struct EchoNoteDocument: Codable, Equatable, Sendable {
    public let title: String
    public let overview: [EchoNoteParagraph]
    /// Two to six outcome bullets; absent on documents written before highlights.
    public var highlights: [EchoNoteItem]? = nil
    /// The timeline written live while the session ran, in capture order; absent without live entries.
    public var chapters: [EchoNoteChapter]? = nil
    public let sections: [EchoNoteSection]
    public var highlightItems: [EchoNoteItem] { highlights ?? [] }
    public var chapterItems: [EchoNoteChapter] { chapters ?? [] }
    public var plainText: String {
        ([title] + overview.map(\.text) + EchoNoteItem.bullets(highlightItems)
            + chapterItems.flatMap { [$0.heading] + EchoNoteItem.bullets($0.bulletItems) }
            + sections.flatMap { [$0.heading] + EchoNoteItem.bullets($0.bulletItems) + ($0.table?.lines ?? []) }).joined(separator: "\n\n")
    }
}
/// One chapter of the live timeline: a heading, its capture range and the entries' bullets.
public struct EchoNoteChapter: Codable, Equatable, Sendable {
    public let heading: String
    public let startedAt: String
    public let endedAt: String
    public let items: [EchoNoteChapterItem]
    public init(heading: String, startedAt: String, endedAt: String, items: [EchoNoteChapterItem]) { self.heading = heading; self.startedAt = startedAt; self.endedAt = endedAt; self.items = items }
    public var bulletItems: [EchoNoteItem] { items.map { EchoNoteItem(lead: $0.lead, text: $0.text, sourceIds: $0.sourceIds, children: $0.children, widget: $0.widget) } }
}
public struct EchoNoteChapterItem: Codable, Equatable, Sendable {
    public var lead: String? = nil
    public let text: String
    public let sourceIds: [String]
    public var children: [EchoNoteItem]? = nil
    /// A display-only widget drawn below the bullet (contracts/echo-notes.md, Widgets).
    public var widget: JSONValue? = nil
    public let startedAt: String
    public let endedAt: String
    public init(lead: String? = nil, text: String, sourceIds: [String], children: [EchoNoteItem]? = nil, widget: JSONValue? = nil, startedAt: String, endedAt: String) {
        self.lead = lead; self.text = text; self.sourceIds = sourceIds; self.children = children; self.widget = widget; self.startedAt = startedAt; self.endedAt = endedAt
    }
}
public struct EchoNoteParagraph: Codable, Equatable, Sendable {
    public let text: String
    public let sourceIds: [String]
}
/// One bullet: an optional short bold lead, its text, up to one level of sub-bullets, and a widget below it.
public struct EchoNoteItem: Codable, Equatable, Sendable {
    public var lead: String? = nil
    public let text: String
    public let sourceIds: [String]
    public var children: [EchoNoteItem]? = nil
    /// Kept as JSON so a widget this build cannot read leaves the rest of the Note readable.
    public var widget: JSONValue? = nil
    public init(lead: String? = nil, text: String, sourceIds: [String], children: [EchoNoteItem]? = nil, widget: JSONValue? = nil) {
        self.lead = lead; self.text = text; self.sourceIds = sourceIds; self.children = children; self.widget = widget
    }
    public var subitems: [EchoNoteItem] { children ?? [] }
    /// The display-only widget drawn below the bullet, when it is one this build can draw.
    public var widgetCard: GeneratedUI? { GeneratedUI(widget).flatMap { $0.isSupported ? $0 : nil } }
    static func bullets(_ items: [EchoNoteItem], depth: Int = 0) -> [String] {
        items.flatMap { item in
            ["\(String(repeating: "  ", count: depth))\(depth == 0 ? "•" : "–") \(item.lead.map { "\($0): " } ?? "")\(item.text)"] + bullets(item.subitems, depth: depth + 1)
                + (item.widgetCard.map { ["\(String(repeating: "  ", count: depth + 1))[\($0.summary)]"] } ?? [])
        }
    }
}
/// One table cell: short text with its citations; empty text is an empty cell.
public struct EchoNoteTableCell: Codable, Equatable, Sendable {
    public let text: String
    public let sourceIds: [String]
    public init(text: String, sourceIds: [String]) { self.text = text; self.sourceIds = sourceIds }
}
/// A comparison table under a section: items as rows sharing the same few columns (contracts/echo-notes.md).
public struct EchoNoteTable: Codable, Equatable, Sendable {
    public var caption: String? = nil
    public let columns: [String]
    public let rows: [[EchoNoteTableCell]]
    public init(caption: String? = nil, columns: [String], rows: [[EchoNoteTableCell]]) { self.caption = caption; self.columns = columns; self.rows = rows }
    /// A row as one line: the first cell, then each filled column as "column: text".
    public func rowText(_ row: [EchoNoteTableCell]) -> String {
        let rest = row.dropFirst().enumerated().compactMap { index, cell in cell.text.isEmpty ? nil : "\(columns[index + 1]): \(cell.text)" }
        let name = row.first?.text ?? ""
        return rest.isEmpty ? name : "\(name) — \(rest.joined(separator: " · "))"
    }
    public var lines: [String] { (caption.map { [$0] } ?? []) + rows.map { "• \(rowText($0))" } }
}
public struct EchoNoteSection: Codable, Equatable, Sendable {
    public let heading: String
    public let kind: String
    public var items: [EchoNoteItem]? = nil
    /// A comparison table below the bullets, or alone.
    public var table: EchoNoteTable? = nil
    /// Flattened bullets for readers written before items; a server before items sends only these.
    public var paragraphs: [EchoNoteParagraph]? = nil
    /// A section with a table draws it; the rows flattened into `paragraphs` are for readers without tables.
    public var bulletItems: [EchoNoteItem] {
        if let items, !items.isEmpty { return items }
        if table != nil { return [] }
        return (paragraphs ?? []).map { EchoNoteItem(text: $0.text, sourceIds: $0.sourceIds) }
    }
}
public struct EchoNoteSource: Codable, Equatable, Identifiable, Sendable {
    public let id: String
    public let recordingId: String
    public let utteranceId: String?
    public let speaker: String?
    public var speakerName: String? = nil
    public let isSelf: Bool
    public let excludedFromMemory: Bool
    public let text: String
    public let startedAt: String
    public let endedAt: String
    public let timePrecision: String
}

private struct EchoExclusions {
    let ids: Set<String>

    func allows(_ references: [String]) -> Bool {
        !references.isEmpty && ids.isDisjoint(with: references)
    }

    func items(_ source: [EchoNoteItem]) -> [EchoNoteItem] {
        source.compactMap { item in
            guard allows(item.sourceIds) else { return nil }
            return EchoNoteItem(lead: item.lead, text: item.text, sourceIds: item.sourceIds,
                                children: items(item.subitems))
        }
    }

    func chapters(_ source: [EchoNoteChapter]) -> [EchoNoteChapter] {
        source.compactMap { chapter in
            let kept = chapter.items.compactMap { item -> EchoNoteChapterItem? in
                guard allows(item.sourceIds) else { return nil }
                return EchoNoteChapterItem(lead: item.lead, text: item.text, sourceIds: item.sourceIds,
                    children: items(item.children ?? []), startedAt: item.startedAt, endedAt: item.endedAt)
            }
            guard !kept.isEmpty else { return nil }
            return EchoNoteChapter(heading: chapter.heading, startedAt: chapter.startedAt, endedAt: chapter.endedAt, items: kept)
        }
    }

    func section(_ section: EchoNoteSection) -> EchoNoteSection? {
        let bullets = items(section.bulletItems)
        let table = section.table.flatMap { table -> EchoNoteTable? in
            let rows = table.rows.filter { row in row.allSatisfy { $0.text.isEmpty || allows($0.sourceIds) } }
            return rows.isEmpty ? nil : EchoNoteTable(columns: table.columns, rows: rows)
        }
        guard !bullets.isEmpty || table != nil else { return nil }
        return EchoNoteSection(heading: section.heading, kind: section.kind, items: bullets, table: table)
    }
}

public extension EchoNote {
    func readable(excluding ids: Set<String> = []) -> EchoNote {
        let excluded = ids.union((sources ?? []).filter(\.excludedFromMemory).map(\.id))
        guard !excluded.isEmpty else { return self }
        let filter = EchoExclusions(ids: excluded)
        let visible = document.map { document in
            EchoNoteDocument(title: document.title, overview: document.overview.filter { filter.allows($0.sourceIds) },
                highlights: filter.items(document.highlightItems), chapters: filter.chapters(document.chapterItems),
                sections: document.sections.compactMap(filter.section))
        }
        return EchoNote(id: id, sessionId: sessionId, status: status, title: title, summary: nil, startedAt: startedAt,
            endedAt: endedAt, updatedAt: updatedAt, document: visible, sources: sources?.filter { !excluded.contains($0.id) })
    }
}

public extension EchoSession {
    var excludedSourceIDs: Set<String> {
        Set(((transcription ?? []) + (live?.transcription ?? [])).filter(\.excludedFromMemory).map(\.id))
    }

    func readable(excluding ids: Set<String>) -> EchoSession {
        let excluded = ids.union(excludedSourceIDs)
        guard !excluded.isEmpty else { return self }
        var result = self
        result.summary = nil
        result.audioAvailable = false
        result.transcription = transcription?.filter { !excluded.contains($0.id) }
        if let live {
            result.live = EchoSessionLive(chapters: EchoExclusions(ids: excluded).chapters(live.chapters),
                transcription: live.transcription.filter { !excluded.contains($0.id) },
                coveredUntil: live.coveredUntil, watermark: live.watermark)
        }
        return result
    }
}
