import SwiftUI

enum EchoSpeakerDisplay {
    static func placeholder(_ identifier: String) -> String {
        let digits = identifier.hasPrefix("S") ? String(identifier.dropFirst()) : String(identifier.split(separator: ":").last ?? "")
        guard let index = Int(digits), index >= 0, index < Int.max else { return String(localized: "Unknown speaker") }
        return String(localized: "Speaker \(String(describing: index + 1))")
    }
}

struct EchoSpeakerBadge: View {
    let label: String
    var body: some View {
        Text(label).font(AppFont.scaled(13))
            .foregroundStyle(InstantStyle.ink)
            .padding(.horizontal, 7).padding(.vertical, 3)
            .background(InstantStyle.secondary, in: RoundedRectangle(cornerRadius: 6, style: .continuous))
    }
}

/// Tokenize before styling so a speaker's attributes cannot extend into adjacent prose.
enum EchoSpeakerText {
    struct Segment: Equatable {
        let text: String
        let isSpeaker: Bool
    }

    static func segments(_ text: String, speakers: [String]) -> [Segment] {
        let pattern = try! NSRegularExpression(pattern: "(?<![A-Za-z0-9_])Speaker [0-9]+(?![A-Za-z0-9_])")
        var ranges = pattern.matches(in: text, range: NSRange(text.startIndex..., in: text)).compactMap { Range($0.range, in: text) }
        for name in Set(speakers) where !name.isEmpty && !name.hasPrefix("Speaker ") {
            var cursor = text.startIndex
            while let range = text.range(of: name, range: cursor..<text.endIndex) {
                // Latin names must not match fragments of another word, such as Ann in Annual.
                let before = range.lowerBound > text.startIndex ? text[text.index(before: range.lowerBound)] : nil
                let after = range.upperBound < text.endIndex ? text[range.upperBound] : nil
                if !(isWordCharacter(name.first) && isWordCharacter(before)) && !(isWordCharacter(name.last) && isWordCharacter(after)) {
                    ranges.append(range)
                }
                cursor = range.upperBound
            }
        }
        ranges.sort { $0.lowerBound == $1.lowerBound ? $0.upperBound > $1.upperBound : $0.lowerBound < $1.lowerBound }
        var result: [Segment] = []
        var cursor = text.startIndex
        for range in ranges where range.lowerBound >= cursor {
            if cursor < range.lowerBound { result.append(Segment(text: String(text[cursor..<range.lowerBound]), isSpeaker: false)) }
            result.append(Segment(text: String(text[range]), isSpeaker: true))
            cursor = range.upperBound
        }
        if cursor < text.endIndex { result.append(Segment(text: String(text[cursor...]), isSpeaker: false)) }
        return result
    }

    private static func isWordCharacter(_ value: Character?) -> Bool {
        guard let value, value.isASCII else { return false }
        return value.isLetter || value.isNumber || value == "_"
    }

    static func text(_ value: String, speakers: [String]) -> Text {
        segments(value, speakers: speakers).reduce(Text("")) { result, segment in
            guard segment.isSpeaker else { return result + Text(verbatim: segment.text) }
            let label = segment.text.hasPrefix("Speaker ") ? segment.text.replacingOccurrences(of: " ", with: "\u{00a0}") : segment.text
            let badge = Text(verbatim: "\u{00a0}\(label)\u{00a0}")
                .fontWeight(.regular).foregroundColor(InstantStyle.ink)
                .customAttribute(EchoSpeakerAttribute())
                .accessibilityLabel(Text(segment.text))
            return result + Text("\u{2009}") + badge + Text("\u{2009}")
        }
    }
}

private struct EchoSpeakerAttribute: TextAttribute { let id = UUID() }
/// A Note citation number, drawn inside a ring by `EchoSpeakerRenderer`.
struct EchoCitationAttribute: TextAttribute { let id = UUID() }

/// The citation number on its own, as in the source sheet; the same ring as inline citations.
struct EchoCitationBadge: View {
    let number: Int
    var body: some View {
        Text(verbatim: "\(number)").font(AppFont.meta.weight(.semibold)).monospacedDigit().foregroundStyle(InstantStyle.forest)
            .padding(.horizontal, 6).frame(minWidth: 24, minHeight: 24)
            .overlay(Capsule().stroke(InstantStyle.forest, lineWidth: 1))
            .accessibilityLabel("Source \(String(describing: number))")
    }
}

/// SwiftUI's text renderer keeps inline badges, wrapping and source links in one text layout.
struct EchoSpeakerRenderer: TextRenderer {
    func draw(layout: Text.Layout, in context: inout GraphicsContext) {
        for line in layout {
            var backgrounds: [UUID: CGRect] = [:], rings: [UUID: CGRect] = [:]
            for run in line {
                let rect = run.typographicBounds.rect
                if let badge = run[EchoSpeakerAttribute.self] {
                    backgrounds[badge.id] = backgrounds[badge.id].map { $0.union(rect) } ?? rect
                }
                if let citation = run[EchoCitationAttribute.self] {
                    rings[citation.id] = rings[citation.id].map { $0.union(rect) } ?? rect
                }
            }
            for rect in backgrounds.values {
                context.fill(Path(roundedRect: rect, cornerRadius: 4), with: .color(InstantStyle.secondary))
            }
            // One ring per number: as tall as the digits' line, never narrower than a circle.
            for rect in rings.values {
                let ring = CGRect(x: rect.midX - max(rect.width, rect.height) / 2, y: rect.minY, width: max(rect.width, rect.height), height: rect.height).insetBy(dx: 0.5, dy: 0.5)
                context.stroke(Path(roundedRect: ring, cornerRadius: ring.height / 2), with: .color(InstantStyle.forest), lineWidth: 1)
            }
            for run in line { context.draw(run) }
        }
    }
}
