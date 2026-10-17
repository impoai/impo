import ActivityKit
import AppIntents
import SwiftUI
import WidgetKit

@main
struct ListeningWidgetBundle: WidgetBundle {
    var body: some Widget { ListeningActivityWidget() }
}

struct ListeningActivityWidget: Widget {
    private let forest = EchoWaveform.surface
    private let orange = Color(red: 0.94, green: 0.64, blue: 0.004)

    var body: some WidgetConfiguration {
        ActivityConfiguration(for: ListeningActivityAttributes.self) { context in
            HStack(spacing: 16) {
                FeatureMark(feature: .rewind, size: 34)
                VStack(alignment: .leading, spacing: 5) {
                    Text(title(context)).font(.title3.weight(.medium))
                    if context.isStale {
                        Text("Open Impo to check").font(.caption)
                    } else if !context.state.isRecording {
                        Text("Microphone paused").font(.caption)
                    } else {
                        Text(context.state.timerStartedAt ?? context.attributes.startedAt, style: .timer)
                            .monospacedDigit().font(.system(size: 14, weight: .medium))
                            .frame(width: 85, alignment: .leading)
                    }
                }.foregroundStyle(EchoWaveform.paper).layoutPriority(1)
                waveform(context).frame(maxWidth: .infinity).frame(height: 64)
                stopButton(context)
            }.padding(18).foregroundStyle(EchoWaveform.paper)
                .activityBackgroundTint(forest)
                .activitySystemActionForegroundColor(EchoWaveform.paper)
                .widgetURL(URL(string: "ai.impo://listening"))
        } dynamicIsland: { context in
            DynamicIsland {
                DynamicIslandExpandedRegion(.leading) {
                    Label { Text(title(context)) } icon: { FeatureMark(feature: .rewind, size: 24) }
                        .font(.headline).foregroundStyle(EchoWaveform.paper)
                }
                DynamicIslandExpandedRegion(.center) {
                    waveform(context).frame(width: 95, height: 32)
                }
                DynamicIslandExpandedRegion(.trailing) {
                    if !context.isStale && context.state.isRecording { timer(context).font(.title3) }
                }
                DynamicIslandExpandedRegion(.bottom) {
                    HStack {
                        Link(context.isStale ? "Check Rewind" : "Open Rewind", destination: URL(string: "ai.impo://listening")!)
                        Spacer()
                        stopButton(context)
                    }.padding(.top, 6)
                }
            } compactLeading: {
                compactWaveform(context)
            } compactTrailing: {
                if context.isStale { ImpoIcon("circle-alert").foregroundStyle(orange) }
                else if !context.state.isRecording { ImpoIcon("pause").foregroundStyle(orange) }
                else { timer(context).frame(width: 54).font(.caption.monospacedDigit()) }
            } minimal: {
                compactWaveform(context)
            }
            .widgetURL(URL(string: "ai.impo://listening"))
            .keylineTint(orange)
        }
    }

    private func title(_ context: ActivityViewContext<ListeningActivityAttributes>) -> String {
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
            ImpoIcon(symbol(context)).foregroundStyle(orange)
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
