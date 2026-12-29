import Foundation
import InstantClient

struct GameLink: Hashable, Sendable {
    let id: String
    let version: Int
}

struct ReplyLayout: Equatable {
    enum Card: Equatable {
        case sticker(label: String, id: String)
        case game(label: String, link: GameLink)
    }

    enum Segment: Equatable, Identifiable {
        case text(String, ordinal: Int)
        case widget(GeneratedUI, ordinal: Int)
        case map(places: [String], ordinal: Int)
        case trail(label: String, link: FamilyTrailLink, ordinal: Int)
        case photos(label: String, link: FamilyPhotosLink, ordinal: Int)
        case sticker(label: String, id: String, ordinal: Int)
        case game(label: String, link: GameLink, ordinal: Int)
        var id: String {
            switch self {
            case .text(_, let ordinal): "text.\(ordinal)"
            case .widget(let widget, let ordinal): "widget.\(ordinal).\(widget.surfaceId)"
            case .map(_, let ordinal): "map.\(ordinal)"
            case .trail(_, _, let ordinal): "trail.\(ordinal)"
            case .photos(_, _, let ordinal): "photos.\(ordinal)"
            case .sticker(_, _, let ordinal): "sticker.\(ordinal)"
            case .game(_, _, let ordinal): "game.\(ordinal)"
            }
        }
    }
    let segments: [Segment]

    var mapBeforeFirstText: Bool {
        for segment in segments {
            switch segment {
            case .map: return true
            case .text: return false
            default: continue
            }
        }
        return false
    }

    init(text: String, hostsGames: Bool = ReplyLayout.hostsGames) {
        guard text.contains("```" + GeneratedUI.blockInfo) || text.contains(Self.trailMarker) || text.contains(Self.photosMarker)
                || text.contains(Self.mapMarker)
                || text.contains(Self.stickerMarker) || (hostsGames && text.contains(Self.gameMarker)) else {
            segments = text.isEmpty ? [] : [.text(text, ordinal: 0)]; return
        }
        var segments: [Segment] = [], lines: [String] = [], fence: String?, shown: Set<String> = []
        func flush() {
            let joined = lines.joined(separator: "\n").trimmingCharacters(in: .newlines)
            if !joined.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { segments.append(.text(joined, ordinal: segments.count)) }
            lines = []
        }
        let source = text.components(separatedBy: "\n")
        var index = 0
        while index < source.count {
            let line = source[index], trimmed = line.trimmingCharacters(in: .whitespaces)
            if let open = fence {
                if trimmed.hasPrefix(open) && trimmed.allSatisfy({ $0 == open.first }) { fence = nil }
            } else if trimmed == "```" + GeneratedUI.blockInfo {
                var end = index + 1
                while end < source.count && source[end].trimmingCharacters(in: .whitespaces) != "```" { end += 1 }
                flush()
                let json = source[(index + 1)..<min(end, source.count)].joined(separator: "\n")
                if let widget = GeneratedUI(block: json) { segments.append(.widget(widget, ordinal: segments.count)) }
                index = end + 1
                continue
            } else if !shown.contains(Self.mapMarker), let first = Self.place(trimmed) {
                flush()
                shown.insert(Self.mapMarker)
                var places = [first]
                index += 1
                while index < source.count, places.count < 6, let place = Self.place(source[index].trimmingCharacters(in: .whitespacesAndNewlines)) {
                    places.append(place)
                    index += 1
                }
                segments.append(.map(places: places, ordinal: segments.count))
                continue
            } else if let trail = Self.trail(trimmed) {
                flush()
                segments.append(.trail(label: trail.label, link: trail.link, ordinal: segments.count))
                index += 1
                continue
            } else if let photos = Self.link(trimmed, marker: Self.photosMarker, FamilyPhotosLink.init) {
                flush()
                segments.append(.photos(label: photos.label, link: photos.link, ordinal: segments.count))
                index += 1
                continue
            } else if let found = Self.cards(line, games: hostsGames) {
                if let text = found.text { lines.append(text) }
                flush()
                for card in found.cards {
                    switch card {
                    case .sticker(let label, let id):
                        if shown.insert(id).inserted { segments.append(.sticker(label: label, id: id, ordinal: segments.count)) }
                    case .game(let label, let link):
                        if shown.insert("game/\(link.id)/\(link.version)").inserted {
                            segments.append(.game(label: label, link: link, ordinal: segments.count))
                        }
                    }
                }
                index += 1
                continue
            } else if trimmed.hasPrefix("```") || trimmed.hasPrefix("~~~") {
                fence = String(trimmed.prefix(3))
            }
            lines.append(line)
            index += 1
        }
        flush()
        self.segments = segments
    }

    static let mapMarker = "](ai.impo://map)"

    static func place(_ line: String) -> String? {
        let body = line.hasPrefix("- ") || line.hasPrefix("* ") ? String(line.dropFirst(2)) : line
        guard body.hasPrefix("["), body.hasSuffix(mapMarker) else { return nil }
        let raw = body.dropFirst().dropLast(mapMarker.count)
        guard raw.utf16.count <= 160, raw.range(of: #"[\[\]\x00-\x1f\x7f-\x9f|:<>\\`\u200b-\u200f\u202a-\u202e\u2060-\u206f]"#, options: .regularExpression) == nil,
              raw.range(of: #"\p{L}"#, options: .regularExpression) != nil else { return nil }
        return raw.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    static let trailMarker = "](ai.impo://family/trail/"
    static let photosMarker = "](ai.impo://family/photos/"
    static let stickerMarker = "](ai.impo://sticker/"
    static let gameMarker = "](ai.impo://game/"

    #if os(iOS) && !targetEnvironment(macCatalyst)
    static let hostsGames = true
    #else
    static let hostsGames = false
    #endif

    static func trail(_ line: String) -> (label: String, link: FamilyTrailLink)? { link(line, marker: trailMarker, FamilyTrailLink.init) }

    private static let stickerLink = try! NSRegularExpression(pattern: #"!?\[([^\[\]\n]+)\]\(ai\.impo://sticker/(made/[0-9a-f]{24})\)"#)
    private static let cardLink = try! NSRegularExpression(
        pattern: #"!?\[([^\[\]\n]+)\]\(ai\.impo://(?:sticker/(made/[0-9a-f]{24})|game/([a-z][a-z0-9-]{0,39})/([1-9][0-9]{0,5}))\)"#)

    static func cards(_ line: String, games: Bool) -> (text: String?, cards: [Card])? {
        guard line.contains(stickerMarker) || (games && line.contains(gameMarker)) else { return nil }
        let pattern = games ? cardLink : stickerLink
        let whole = NSRange(line.startIndex..., in: line)
        let matches = pattern.matches(in: line, range: whole)
        guard !matches.isEmpty else { return nil }
        func group(_ match: NSTextCheckingResult, _ index: Int) -> String? {
            index < match.numberOfRanges ? Range(match.range(at: index), in: line).map { String(line[$0]) } : nil
        }
        let cards = matches.compactMap { match -> Card? in
            guard let label = group(match, 1) else { return nil }
            if let id = group(match, 2) { return .sticker(label: label, id: id) }
            guard let id = group(match, 3), let version = group(match, 4).flatMap({ Int($0) }) else { return nil }
            return .game(label: label, link: GameLink(id: id, version: version))
        }
        let text = pattern.stringByReplacingMatches(in: line, range: whole, withTemplate: "$1")
        var rest = text
        for card in cards {
            switch card {
            case .sticker(let label, _), .game(let label, _): rest = rest.replacingOccurrences(of: label, with: "")
            }
        }
        let meaningful = rest.unicodeScalars.contains { !CharacterSet.whitespaces.union(.punctuationCharacters).union(.symbols).contains($0) }
        return (meaningful ? text : nil, cards)
    }

    static func link<Link>(_ line: String, marker: String, _ parse: (String) -> Link?) -> (label: String, link: Link)? {
        guard line.contains(marker) else { return nil }
        let body = line.hasPrefix("- ") || line.hasPrefix("* ") ? String(line.dropFirst(2)) : line
        guard body.hasPrefix("["), body.hasSuffix(")"), let close = body.range(of: marker) else { return nil }
        let label = String(body[body.index(after: body.startIndex)..<close.lowerBound])
        let address = String(marker.dropFirst(2)) + body[close.upperBound..<body.index(before: body.endIndex)]
        guard !label.isEmpty, !label.contains("]("), !address.contains(" "), let link = parse(address) else { return nil }
        return (label, link)
    }
}
