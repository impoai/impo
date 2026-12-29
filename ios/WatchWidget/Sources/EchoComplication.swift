import AppIntents
import SwiftUI
import WidgetKit

/// One tap on the watch face starts a one-hour Rewind: the complication deep-links into the watch app,
/// which starts recording as soon as it opens. While a Rewind records, the same complication shows its
/// remaining time; the app reloads the timeline when a recording starts, pauses, resumes or stops.
/// A paused Rewind shows "Paused" and opens the app; it never offers to start another Rewind.
struct EchoComplicationEntry: TimelineEntry { let date: Date; let display: WatchComplicationState.Display }

struct EchoComplicationProvider: TimelineProvider {
    private func entry() -> EchoComplicationEntry {
        let now = Date()
        return EchoComplicationEntry(date: now, display: WatchComplicationState.display(at: now))
    }
    func placeholder(in context: Context) -> EchoComplicationEntry { EchoComplicationEntry(date: .now, display: .idle) }
    func getSnapshot(in context: Context, completion: @escaping (EchoComplicationEntry) -> Void) { completion(entry()) }
    func getTimeline(in context: Context, completion: @escaping (Timeline<EchoComplicationEntry>) -> Void) {
        let current = entry()
        var entries = [current]
        if let countdown = current.display.countdown {
            // Return to the start button at the deadline even if the app cannot reload us then.
            entries.append(EchoComplicationEntry(date: countdown.plannedEndAt, display: .idle))
        }
        completion(Timeline(entries: entries, policy: .never))
    }
}

struct EchoComplicationView: View {
    @Environment(\.widgetFamily) private var family
    @Environment(\.widgetRenderingMode) private var renderingMode
    let entry: EchoComplicationEntry
    var body: some View {
        Group {
            switch entry.display {
            case .idle: idle
            case .recording(let countdown): recording(countdown: countdown)
            case .paused: paused
            }
        }
        .widgetURL(entry.display == .idle ? EchoDeepLink.start(hours: 1) : EchoDeepLink.open)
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
            mark(size: 28).widgetLabel { Text("Rewind 1h").minimumScaleFactor(0.7) }
        case .accessoryInline:
            Label { Text("Rewind 1 hour").minimumScaleFactor(0.7) } icon: { InlineFeatureMark(feature: .rewind) }
        default:
            HStack(spacing: 8) {
                mark(size: 36)
                VStack(alignment: .leading, spacing: 2) {
                    Text("Rewind").font(.headline)
                    Text("Rewind 1 hour").font(.caption).foregroundStyle(.secondary).lineLimit(2).minimumScaleFactor(0.8)
                }
            }
        }
    }

    /// Not recording: no countdown, and a tap only opens the app.
    @ViewBuilder private var paused: some View {
        switch family {
        case .accessoryCircular:
            ZStack {
                AccessoryWidgetBackground()
                VStack(spacing: 1) {
                    mark(size: 22)
                    Text("Paused").font(.system(size: 10, weight: .semibold, design: .rounded)).minimumScaleFactor(0.7).lineLimit(2)
                }
            }
            .accessibilityElement(children: .ignore)
            .accessibilityLabel("Rewind paused. Open Impo")
        case .accessoryCorner:
            mark(size: 28).widgetLabel { Text("Paused").minimumScaleFactor(0.7) }
        case .accessoryInline:
            Label { Text("Rewind paused").minimumScaleFactor(0.7) } icon: { InlineFeatureMark(feature: .rewind) }
        default:
            HStack(spacing: 8) {
                mark(size: 36)
                VStack(alignment: .leading, spacing: 2) {
                    Text("Rewind").font(.headline)
                    Text("Paused · open Impo").font(.caption).foregroundStyle(.secondary).lineLimit(2).minimumScaleFactor(0.8)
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
            Label { remaining(countdown).monospacedDigit() } icon: { InlineFeatureMark(feature: .rewind) }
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

    private func remaining(_ countdown: WatchRewindCountdown) -> some View {
        Text(timerInterval: countdown.interval, countsDown: true)
            // Widget timers keep their archived width when the hour component disappears.
            .multilineTextAlignment(.center)
    }

    private func mark(size: CGFloat) -> some View {
        FeatureMark(feature: .rewind, size: size, showsBackground: renderingMode == .fullColor)
    }

}

private struct InlineFeatureMark: View {
    @Environment(\.displayScale) private var displayScale
    let feature: ImpoFeature

    var body: some View {
        let image = feature.image(size: 16, scale: displayScale)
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
                mark(size: 28).widgetLabel { Text("Ask Impo").minimumScaleFactor(0.7) }
            case .accessoryInline:
                Label { Text("Ask Impo").minimumScaleFactor(0.7) } icon: { InlineFeatureMark(feature: .impo) }
            default:
                HStack(spacing: 8) {
                    mark(size: 36)
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Ask Impo").font(.headline).lineLimit(2).minimumScaleFactor(0.8)
                        Text("Tap to talk").font(.caption).foregroundStyle(.secondary).lineLimit(2).minimumScaleFactor(0.8)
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

@available(watchOS 26.0, *)
struct AskImpoControl: ControlWidget {
    var body: some ControlWidgetConfiguration {
        StaticControlConfiguration(kind: "ai.impo.control.ask") {
            ControlWidgetButton(action: OpenWatchCaptureIntent(.ask)) {
                Label("Ask Impo", systemImage: "mic.fill")
            }
            .tint(.green)
        }
        .displayName("Ask Impo")
        .description("Ask with your voice. Impo sends it when you stop talking.")
    }
}

@available(watchOS 26.0, *)
struct StartRewindControl: ControlWidget {
    var body: some ControlWidgetConfiguration {
        StaticControlConfiguration(kind: "ai.impo.control.rewind") {
            ControlWidgetButton(action: OpenWatchCaptureIntent(.rewind)) {
                Label("Record with Rewind", systemImage: "backward.fill")
            }
            .tint(.red)
        }
        .displayName("Record with Rewind")
        .description("Start a one-hour Rewind on this watch.")
    }
}

@main
struct ImpoWatchWidgets: WidgetBundle {
    var body: some Widget {
        EchoComplication()
        AskImpoComplication()
        if #available(watchOS 26.0, *) {
            AskImpoControl()
            StartRewindControl()
        }
    }
}
