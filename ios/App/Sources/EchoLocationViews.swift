import SwiftUI
import InstantClient

extension EchoLocationSpan {
    var placeLabel: String { [district, city].compactMap { $0 }.joined(separator: ", ") }
    var timeLabel: String {
        let formatter = ISO8601DateFormatter(); formatter.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        guard let start = formatter.date(from: from) ?? ISO8601DateFormatter().date(from: from),
              let end = formatter.date(from: to) ?? ISO8601DateFormatter().date(from: to) else { return String(localized: "Rewind time") }
        let first = start.formatted(date: .omitted, time: .shortened), last = end.formatted(date: .omitted, time: .shortened)
        return first == last ? first : "\(first) – \(last)"
    }
}

extension EchoLocationContext {
    /// nil when there is nothing to say: missing location is simply not shown.
    var displayLabel: String? {
        if let label, !label.isEmpty { return label }
        let places = Set(spans.map { $0.placeLabel + ", " + $0.country })
        if places.count > 1 { return String(localized: "Multiple locations") }
        return spans.first.map { String(localized: "Near \($0.placeLabel)") }
    }
    /// One entry per stay: consecutive samples of the same area merge even across pauses in speech.
    var displaySpans: [EchoLocationSpan] {
        var result: [EchoLocationSpan] = []
        for span in spans {
            if let last = result.last, last.placeLabel == span.placeLabel, last.country == span.country {
                result[result.count - 1] = EchoLocationSpan(from: last.from, to: span.to, capturedAt: last.capturedAt,
                    accuracyMeters: max(last.accuracyMeters, span.accuracyMeters), granularity: span.granularity,
                    city: span.city, country: span.country, district: span.district)
            } else { result.append(span) }
        }
        return result
    }
}

struct EchoLocationDetail: View {
    let location: EchoLocationContext?
    var body: some View {
        VStack(alignment: .leading, spacing: AppSpace.s2) {
            HStack(alignment: .firstTextBaseline) {
                if let text = location?.displayLabel {
                    ImpoLabel(text, icon: "mappin.and.ellipse").font(AppFont.rowTitle)
                        .accessibilityIdentifier("echo.detail.location")
                }
            }
            if location?.label != nil { Text(String(localized: "Your label").uppercased()).font(AppFont.eyebrow).foregroundStyle(InstantStyle.muted).accessibilityLabel("Your label") }
            // A single place is already the heading; list stays only when there is more to tell.
            if let spans = location?.displaySpans, spans.count > 1 || (location?.label != nil && !spans.isEmpty) {
                ForEach(Array(spans.enumerated()), id: \.offset) { _, span in
                    VStack(alignment: .leading, spacing: AppSpace.s1) {
                        Text("Near \(span.placeLabel), \(span.country)")
                        Text(span.timeLabel).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                    }
                }
            }
        }.font(AppFont.ui)
    }
}
