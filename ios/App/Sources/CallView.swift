import InstantClient
import SwiftUI

/// How a Call reads in a conversation and on its screen (contracts/client-protocol.md, Call).
/// iOS is the copy reference; Web and Android use these strings.
enum CallText {
    static func row(minutes: Int) -> String { String(localized: "Call · \(String(describing: minutes)) min") }
    static func title(_ assistantName: String) -> String { String(localized: "Call with \(assistantName)") }
    static func button(_ assistantName: String) -> String { String(localized: "Call \(assistantName)") }
    static func rewindBusy(_ assistantName: String) -> String { String(localized: "Rewind is using the microphone. Stop Rewind to call \(assistantName).") }

    static func transcriptLine(_ line: CallTranscriptLine, assistantName: String) -> String {
        "\(line.fromAgent ? assistantName : String(localized: "You")): \(line.text)"
    }

    static func transcript(_ call: CallRecord, assistantName: String) -> [String] {
        call.transcript.map { transcriptLine($0, assistantName: assistantName) }
    }

    /// Who said a line on the Call screen: the live voice is the agent; `agent` lines are results of handed-off tasks.
    static func speaker(_ who: String, assistantName: String) -> String {
        switch who { case "you": String(localized: "You"); case "live": assistantName; case "agent": String(localized: "Result"); default: who }
    }
}

/// A Call with the agent: the person talks, the live voice answers at once and
/// hands bigger things to the agent in the source conversation. Voice only; the phone is the
/// microphone and the speaker, and the Call runs on the gateway.
struct CallView: View {
    @Environment(AppModel.self) private var app
    @Environment(\.dismiss) private var dismiss
    var taskId: String? = nil
    var conversationName: String? = nil
    @State private var model = LiveSessionModel()

    private var state: GadgetLiveState { model.state }
    private var working: [GadgetLiveTool] { state.runningTools(lane: "agent") }
    private var name: String { state.name.isEmpty ? (conversationName ?? app.assistantName) : state.name }

    var body: some View {
        VStack(spacing: 0) {
            TopBar(title: name, onBack: { dismiss() }, backLabel: String(localized: "Leave call")) { EmptyView() }
            ScrollView {
                VStack(alignment: .leading, spacing: AppSpace.s5) {
                    stage
                    if let task = working.last {
                        VStack(alignment: .leading, spacing: AppSpace.s1) {
                            Text("Working on it").textCase(.uppercase).font(AppFont.eyebrow).foregroundStyle(InstantStyle.forest)
                            Text(task.task ?? "").font(AppFont.bodySmall)
                            if let partial = task.text, !partial.isEmpty { Text(partial).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted).lineLimit(3) }
                        }.frame(maxWidth: .infinity, alignment: .leading).padding(AppSpace.s3).paperSurface(cornerRadius: AppRadii.lg, shadow: false)
                            .accessibilityIdentifier("call.working")
                    }
                    LiveMicrophoneNotice(model: model)
                    if let error = model.error { StatusLine(text: error, tone: .attention).accessibilityIdentifier("call.error") }
                    transcript
                }.padding(.horizontal, AppLayout.pageInset).padding(.bottom, AppSpace.s6)
            }.scrollIndicators(.hidden)
            controls.padding(.bottom, AppSpace.s4)
        }
        .background(InstantStyle.paper).foregroundStyle(InstantStyle.ink).tint(InstantStyle.forest)
        .task { if !Self.preview { model.startCall(app: app, taskId: taskId, name: conversationName) } }
        .onDisappear { model.stop() }
        .accessibilityIdentifier("call")
    }

    /// `--call-preview` shows the screen without a gateway, for hand-check screenshots (Debug only).
    private static var preview: Bool {
        #if DEBUG
        ProcessInfo.processInfo.arguments.contains("--call-preview")
        #else
        false
        #endif
    }

    private var stage: some View {
        TimelineView(.animation(minimumInterval: 1 / 30)) { _ in
            let speaking = model.isSpeaking
            let phase = orbPhase(speaking: speaking)
            VStack(spacing: AppSpace.s3) {
                LiveOrb(phase: phase, level: CGFloat(speaking ? model.voiceLevel : model.micLevel))
                    .frame(width: 168, height: 168).padding(.top, AppSpace.s6).accessibilityHidden(true)
                Text(phaseLabel(phase)).font(AppFont.meta.weight(.medium)).foregroundStyle(InstantStyle.muted)
                    .accessibilityIdentifier("call.phase")
                Text(state.said.isEmpty ? state.heard : state.said).font(AppFont.h3).multilineTextAlignment(.center)
                    .frame(maxWidth: .infinity, minHeight: 56, alignment: .top).fixedSize(horizontal: false, vertical: true)
            }.frame(maxWidth: .infinity)
        }
    }

    private func orbPhase(speaking: Bool) -> GadgetLiveOrbPhase {
        switch state.phase {
        case .ended: return .ended
        case _ where model.reconnecting: return .connecting
        case .connecting: return Self.preview ? .listening : .connecting
        default: return speaking ? .speaking : state.phase == .thinking ? .thinking : .listening
        }
    }

    private func phaseLabel(_ phase: GadgetLiveOrbPhase) -> String {
        switch phase {
        case .ended: return GadgetLiveState.callEndedLabel(state.endedReason)
        case .connecting: return model.reconnecting ? String(localized: "Reconnecting…") : String(localized: "Calling…")
        case .speaking: return String(localized: "Speaking")
        case .thinking, .acting: return String(localized: "Thinking")
        case .listening: return model.listeningLabel
        }
    }

    @ViewBuilder private var transcript: some View {
        if !state.transcript.isEmpty {
            VStack(alignment: .leading, spacing: AppSpace.s2) {
                ForEach(state.transcript.reversed()) { entry in
                    HStack(alignment: .firstTextBaseline, spacing: AppSpace.s2) {
                        Text(CallText.speaker(entry.who, assistantName: name)).textCase(.uppercase).font(AppFont.eyebrow)
                            .foregroundStyle(entry.who == "you" ? InstantStyle.muted : InstantStyle.forest)
                            .lineLimit(1).frame(width: 72, alignment: .leading)
                        Text(entry.text).font(AppFont.bodySmall).frame(maxWidth: .infinity, alignment: .leading)
                    }
                }
            }.accessibilityIdentifier("call.transcript")
        }
    }

    /// Mute and End sit where a phone call keeps them; once it ends, one button goes back to the source conversation.
    @ViewBuilder private var controls: some View {
        if state.phase == .ended {
            Button(taskId == nil ? String(localized: "Back to chat") : String(localized: "Back to task")) { dismiss() }.buttonStyle(PrimaryButtonStyle()).padding(.horizontal, AppLayout.pageInset)
                .accessibilityIdentifier("call.back")
        } else {
            HStack(spacing: AppSpace.s8) {
                callControl(icon: model.muted ? "mic-off" : "mic", label: model.muted ? String(localized: "Unmute") : String(localized: "Mute"),
                            fill: model.muted ? InstantStyle.ink : InstantStyle.secondary,
                            tint: model.muted ? InstantStyle.paper : InstantStyle.ink) { model.muted.toggle() }
                    .accessibilityIdentifier("call.mute")
                callControl(icon: "phone", label: String(localized: "End call"), fill: Color(red: 0.80, green: 0.22, blue: 0.18), tint: .white, rotated: true) { model.end() }
                    .accessibilityIdentifier("call.end")
            }.frame(maxWidth: .infinity)
        }
    }

    private func callControl(icon: String, label: String, fill: Color, tint: Color, rotated: Bool = false, action: @escaping () -> Void) -> some View {
        Button { Haptics.action(); action() } label: {
            VStack(spacing: AppSpace.s2) {
                ImpoIcon(icon, size: 24).rotationEffect(.degrees(rotated ? 135 : 0))
                    .foregroundStyle(tint).frame(width: 64, height: 64).background(fill, in: Circle())
                Text(label).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
            }
        }.buttonStyle(PressStyle()).accessibilityLabel(label)
    }
}

struct LiveMicrophoneNotice: View {
    let model: LiveSessionModel

    var body: some View {
        if model.state.phase == .ended { EmptyView() }
        else if model.micStopped {
            HStack(spacing: AppSpace.s3) {
                StatusLine(text: String(localized: "The microphone stopped."), tone: .attention)
                Button("Try again") { model.restartMicrophone() }.font(AppFont.bodySmall.weight(.medium)).frame(minHeight: 44)
            }.accessibilityIdentifier("live.mic.stopped")
        } else if model.state.mic == .taken {
            StatusLine(text: String(localized: "Another device is using the microphone."), tone: .attention).accessibilityIdentifier("live.mic.taken")
        } else if let micError = model.micError {
            Text(micError).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
        }
    }
}

extension LiveSessionModel {
    var listeningLabel: String {
        if muted { return String(localized: "Muted") }
        return micStopped || micError != nil || state.mic == .taken ? String(localized: "Not listening") : String(localized: "Listening")
    }
}

/// Shared entry for an existing Task or gadget conversation; Main Chat uses its composer action.
struct ConversationCallButton: View {
    @Environment(AppModel.self) private var app
    @Environment(ListeningModel.self) private var listening
    let target: ConversationCallTarget
    var onReturn: () -> Void = {}
    @State private var presented = false

    var body: some View {
        CircleButton(symbol: "phone", label: CallText.button(target.name)) {
            guard app.callsAvailable else { return }
            if listening.isListening { listening.notice = CallText.rewindBusy(target.name); return }
            ReadAloudPlayer.shared.stop()
            presented = true
        }.accessibilityIdentifier("conversation.call")
        .fullScreenCover(isPresented: $presented, onDismiss: onReturn) {
            CallView(taskId: target.taskId, conversationName: target.name).readableColumn().id(app.listeningScope)
        }
    }
}
