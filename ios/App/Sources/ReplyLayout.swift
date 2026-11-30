import Foundation
import InstantClient

struct ReplyLayout: Equatable {
    enum Segment: Equatable, Identifiable {
        case text(String, ordinal: Int)
        case widget(GeneratedUI, ordinal: Int)
        case trail(label: String, link: FamilyTrailLink, ordinal: Int)
        case photos(label: String, link: FamilyPhotosLink, ordinal: Int)
        var id: String {
            switch self {
            case .text(_, let ordinal): "text.\(ordinal)"
            case .widget(let widget, let ordinal): "widget.\(ordinal).\(widget.surfaceId)"
            case .trail(_, _, let ordinal): "trail.\(ordinal)"
            case .photos(_, _, let ordinal): "photos.\(ordinal)"
            }
        }
    }
    let segments: [Segment]

    init(text: String) {
        guard text.contains("```" + GeneratedUI.blockInfo) || text.contains(Self.trailMarker) || text.contains(Self.photosMarker) else {
            segments = text.isEmpty ? [] : [.text(text, ordinal: 0)]; return
        }
        var segments: [Segment] = [], lines: [String] = [], fence: String?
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
            } else if trimmed.hasPrefix("```") || trimmed.hasPrefix("~~~") {
                fence = String(trimmed.prefix(3))
            }
            lines.append(line)
            index += 1
        }
        flush()
        self.segments = segments
    }

    static let trailMarker = "](ai.impo://family/trail/"
    static let photosMarker = "](ai.impo://family/photos/"

    static func trail(_ line: String) -> (label: String, link: FamilyTrailLink)? { link(line, marker: trailMarker, FamilyTrailLink.init) }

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
