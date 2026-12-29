import ActivityKit
import AppIntents
import SwiftUI
import WidgetKit

@main
struct ListeningWidgetBundle: WidgetBundle {
    init() { ExtensionCrashReporting.start(surface: "ios_listening") }
    var body: some Widget { ListeningActivityWidget() }
}

struct ListeningActivityWidget: Widget {
    private let forest = EchoWaveform.surface
    /// Rewind's accent on the Dynamic Island and the watch's Smart Stack: Impo green, not the orange of Apple's Alarm and
    /// Timer (the owner, 2026-11-24). A light green reads on the island's black.
    private let green = Color(red: 0.486, green: 0.827, blue: 0.643)

    var body: some WidgetConfiguration {
        ActivityConfiguration(for: ListeningActivityAttributes.self) { context in
            HStack(spacing: 16) {
                FeatureMark(feature: .rewind, size: 34)
                VStack(alignment: .leading, spacing: 5) {
                    Text(title(context)).font(.title3.weight(.medium)).lineLimit(2).minimumScaleFactor(0.8)
                    if context.isStale {
                        Text("Open Impo to check").font(.caption)
                    } else if !context.state.isRecording {
                        Text("Microphone paused").font(.caption)
                    } else {
                        Text(context.state.timerStartedAt ?? context.attributes.startedAt, style: .timer)
                            .monospacedDigit().font(.system(size: 14, weight: .medium))
                            .frame(width: 85, alignment: .leading)
                    }
                }.foregroundStyle(EchoWaveform.paper).fixedSize(horizontal: false, vertical: true).layoutPriority(1)
                waveform(context).frame(maxWidth: .infinity).frame(height: 64)
                stopButton(context)
            }.padding(18).foregroundStyle(EchoWaveform.paper)
                .activityBackgroundTint(forest)
                .activitySystemActionForegroundColor(EchoWaveform.paper)
                .widgetURL(URL(string: "ai.impo://listening"))
        } dynamicIsland: { context in
            DynamicIsland {
                DynamicIslandExpandedRegion(.leading) {
                    Label { Text(title(context)).lineLimit(2).minimumScaleFactor(0.8) } icon: { FeatureMark(feature: .rewind, size: 24) }
                        .font(.headline).foregroundStyle(EchoWaveform.paper)
                }
                DynamicIslandExpandedRegion(.center) {
                    waveform(context).frame(maxWidth: 95).frame(height: 32)
                }
                DynamicIslandExpandedRegion(.trailing) {
                    if !context.isStale && context.state.isRecording { timer(context).font(.title3) }
                }
                DynamicIslandExpandedRegion(.bottom) {
                    HStack {
                        Link(context.isStale ? "Check Rewind" : "Open Rewind", destination: URL(string: "ai.impo://listening")!)
                            .lineLimit(2).minimumScaleFactor(0.8)
                        Spacer()
                        stopButton(context)
                    }.padding(.top, 6)
                }
            } compactLeading: {
                compactWaveform(context)
            } compactTrailing: {
                if context.isStale { ImpoIcon("circle-alert").foregroundStyle(green) }
                else if !context.state.isRecording { ImpoIcon("pause").foregroundStyle(green) }
                else { timer(context).frame(width: 54).font(.caption.monospacedDigit()) }
            } minimal: {
                compactWaveform(context)
            }
            .widgetURL(URL(string: "ai.impo://listening"))
            .keylineTint(green)
        }
    }

    private func title(_ context: ActivityViewContext<ListeningActivityAttributes>) -> LocalizedStringKey {
        context.isStale ? "Check Rewind" : !context.state.isRecording ? "Rewind paused" : context.attributes.isPreview ? "Rewind preview" : "Rewind"
    }
    private func symbol(_ context: ActivityViewContext<ListeningActivityAttributes>) -> String {
        context.isStale ? "mic-off" : "circle-pause"
    }
    private func timer(_ context: ActivityViewContext<ListeningActivityAttributes>) -> some View {
        Text(context.state.timerStartedAt ?? context.attributes.startedAt, style: .timer).monospacedDigit().foregroundStyle(.primary)
    }
    private func waveform(_ context: ActivityViewContext<ListeningActivityAttributes>) -> some View {
        EchoWaveform(levels: context.state.waveform ?? [], isRecording: context.state.isRecording && !context.isStale,
                     isSpeaking: context.state.isSpeaking ?? false)
            .accessibilityLabel(context.state.isSpeaking == true ? "Speech detected" : "Microphone level")
    }
    @ViewBuilder private func compactWaveform(_ context: ActivityViewContext<ListeningActivityAttributes>) -> some View {
        if context.isStale || !context.state.isRecording {
            ImpoIcon(symbol(context)).foregroundStyle(green)
        } else {
            FeatureMark(feature: .rewind, size: 22)
        }
    }
    private func stopButton(_ context: ActivityViewContext<ListeningActivityAttributes>) -> some View {
        Button(intent: StopListeningIntent(sessionID: context.attributes.sessionID)) {
            ImpoIcon("square", size: 14).frame(width: 44, height: 44)
        }.buttonStyle(.plain).foregroundStyle(forest).background(EchoWaveform.paper, in: Circle())
            .accessibilityLabel("Stop Rewind")
    }
}
