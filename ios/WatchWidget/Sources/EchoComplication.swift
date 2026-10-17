import SwiftUI
import WidgetKit

/// One tap on the watch face starts a one-hour Rewind: the complication deep-links into the watch app,
/// which starts recording as soon as it opens. While a Rewind records, the same complication shows its
/// remaining time; the app reloads the timeline when a recording starts or stops.
struct EchoComplicationEntry: TimelineEntry { let date: Date; let countdown: WatchRewindCountdown? }

struct EchoComplicationProvider: TimelineProvider {
    private func entry() -> EchoComplicationEntry {
        let now = Date()
        return EchoComplicationEntry(date: now, countdown: WatchComplicationState.countdown(at: now))
    }
    func placeholder(in context: Context) -> EchoComplicationEntry { EchoComplicationEntry(date: .now, countdown: nil) }
    func getSnapshot(in context: Context, completion: @escaping (EchoComplicationEntry) -> Void) { completion(entry()) }
    func getTimeline(in context: Context, completion: @escaping (Timeline<EchoComplicationEntry>) -> Void) {
        let current = entry()
        var entries = [current]
        if let countdown = current.countdown {
            // Return to the start button at the deadline even if the app cannot reload us then.
            entries.append(EchoComplicationEntry(date: countdown.plannedEndAt, countdown: nil))
        }
        completion(Timeline(entries: entries, policy: .never))
    }
}

struct EchoComplicationView: View {
    @Environment(\.widgetFamily) private var family
    @Environment(\.displayScale) private var displayScale
    @Environment(\.widgetRenderingMode) private var renderingMode
    let entry: EchoComplicationEntry
    var body: some View {
        Group {
            if let countdown = entry.countdown { recording(countdown: countdown) } else { idle }
        }
        .widgetURL(EchoDeepLink.start(hours: 1))
        .containerBackground(for: .widget) { Color.clear }
    }

    @ViewBuilder private var idle: some View {
        switch family {
        case .accessoryCircular:
            ZStack {
                AccessoryWidgetBackground()
                mark(size: 42)
            }
            .accessibilityElement(children: .ignore)
            .accessibilityLabel("Start a one-hour Rewind")
        case .accessoryCorner:
            mark(size: 28).widgetLabel { Text("Rewind 1h") }
        case .accessoryInline:
            Label { Text("Rewind 1 hour") } icon: { inlineMark }
        default:
            HStack(spacing: 8) {
                mark(size: 36)
                VStack(alignment: .leading, spacing: 2) {
                    Text("Rewind").font(.headline)
                    Text("Rewind 1 hour").font(.caption).foregroundStyle(.secondary)
                }
            }
        }
    }

    /// SwiftUI updates this bounded countdown without waking the app each second.
    @ViewBuilder private func recording(countdown: WatchRewindCountdown) -> some View {
        switch family {
        case .accessoryCircular:
            ZStack {
                AccessoryWidgetBackground()
                VStack(spacing: 1) {
                    mark(size: 22)
                    remaining(countdown).font(.system(size: 11, weight: .semibold, design: .rounded)).monospacedDigit().minimumScaleFactor(0.6).lineLimit(1)
                }
            }
        case .accessoryCorner:
            mark(size: 28).widgetLabel { remaining(countdown).monospacedDigit() }
        case .accessoryInline:
            Label { remaining(countdown).monospacedDigit() } icon: { inlineMark }
        default:
            HStack(spacing: 8) {
                mark(size: 36)
                VStack(alignment: .leading, spacing: 2) {
                    Text("Rewind").font(.headline)
                    remaining(countdown).font(.caption).monospacedDigit().foregroundStyle(.secondary)
                }
            }
        }
    }

    private func remaining(_ countdown: WatchRewindCountdown) -> Text {
        Text(timerInterval: countdown.interval, countsDown: true)
    }

    private func mark(size: CGFloat) -> some View {
        FeatureMark(feature: .rewind, size: size, showsBackground: renderingMode == .fullColor)
    }

    @ViewBuilder private var inlineMark: some View {
        let image = ImpoFeature.rewind.image(size: 16, scale: displayScale)
        if #available(watchOS 11.0, *) {
            image.widgetAccentedRenderingMode(.fullColor)
        } else {
            image
        }
    }
}

struct EchoComplication: Widget {
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: WatchComplicationState.kind, provider: EchoComplicationProvider()) { entry in EchoComplicationView(entry: entry) }
            .configurationDisplayName("Rewind 1 hour")
            .description("Start a one-hour Rewind from your watch face and see the time remaining.")
            .supportedFamilies([.accessoryCircular, .accessoryRectangular, .accessoryInline, .accessoryCorner])
    }
}


struct AskImpoComplicationView: View {
    @Environment(\.widgetFamily) private var family
    @Environment(\.widgetRenderingMode) private var renderingMode
    var body: some View {
        Group {
            switch family {
            case .accessoryCircular:
                ZStack {
                    AccessoryWidgetBackground()
                    mark(size: 42)
                }
            case .accessoryCorner:
                mark(size: 28).widgetLabel { Text("Ask Impo") }
            case .accessoryInline:
                Label { Text("Ask Impo") } icon: { ImpoFeature.impo.image }
            default:
                HStack(spacing: 8) {
                    mark(size: 36)
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Ask Impo").font(.headline)
                        Text("Tap to talk").font(.caption).foregroundStyle(.secondary)
                    }
                }
            }
        }
        .widgetURL(EchoDeepLink.question)
        .containerBackground(for: .widget) { Color.clear }
        .accessibilityLabel("Ask Impo. Start a voice message.")
    }

    private func mark(size: CGFloat) -> some View {
        FeatureMark(feature: .impo, size: size, showsBackground: renderingMode == .fullColor)
    }
}

struct AskImpoComplication: Widget {
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: "ai.impo.ask.record", provider: EchoComplicationProvider()) { _ in AskImpoComplicationView() }
            .configurationDisplayName("Ask Impo")
            .description("Tap to send a voice message to Main Chat.")
            .supportedFamilies([.accessoryCircular, .accessoryRectangular, .accessoryInline, .accessoryCorner])
    }
}

@main
struct ImpoWatchWidgets: WidgetBundle {
    var body: some Widget {
        EchoComplication()
        AskImpoComplication()
    }
}
