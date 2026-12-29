import InstantClient
import SwiftUI

/// Live with one gadget: the person talks, the gadget reports, the live voice
/// answers through the gadget's commands or hands bigger things to the agent.
/// The phone is the microphone and the speaker; the session runs on the gateway.
struct GadgetLiveView: View {
    @Environment(AppModel.self) private var app
    @Environment(\.dismiss) private var dismiss
    let gadget: Gadget
    /// Where the ended Live returns to: the gadget page, or Main Chat for the composer's Live tile.
    var backTitle = String(localized: "Back to gadget")
    @State private var model = LiveSessionModel()
    @State private var draft = ""
    @FocusState private var typing: Bool

    private var state: GadgetLiveState { model.state }
    private var acting: [GadgetLiveTool] { state.runningTools(lane: "gadget") }
    private var working: [GadgetLiveTool] { state.runningTools(lane: "agent") }

    var body: some View {
        VStack(spacing: 0) {
            TopBar(title: String(localized: "\(gadget.name) · Live"), onBack: { dismiss() }, backLabel: String(localized: "Leave Live")) {
                if state.phase != .ended {
                    Button("End") { model.end() }.font(AppFont.ui.weight(.medium)).frame(minHeight: 44).padding(.horizontal, AppSpace.s3)
                        .instantGlass(cornerRadius: 22).accessibilityIdentifier("gadget.live.end")
                }
            }
            ScrollView {
                VStack(alignment: .leading, spacing: AppSpace.s5) {
                    stage
                    lanes
                    if state.phase != .ended { composer }
                    LiveMicrophoneNotice(model: model)
                    if let error = model.error { StatusLine(text: error, tone: .attention).accessibilityIdentifier("gadget.live.error") }
                    if state.phase == .ended {
                        Button(backTitle) { dismiss() }.buttonStyle(PrimaryButtonStyle()).accessibilityIdentifier("gadget.live.back")
                    }
                    transcript
                    actions
                    if app.debugMode, let latency = state.latencyMs {
                        Text("Voice latency after you stop talking: \(String(describing: latency)) ms").font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                    }
                }.padding(.horizontal, AppLayout.pageInset).padding(.bottom, AppSpace.s6)
            }.scrollIndicators(.hidden).scrollDismissesKeyboard(.interactively)
        }
        .background(InstantStyle.paper).foregroundStyle(InstantStyle.ink).tint(InstantStyle.forest)
        .task { model.start(gadget: gadget, app: app) }
        .onDisappear { model.stop() }
        .accessibilityIdentifier("gadget.live")
    }

    // The orb breathes with whichever voice is active.
    private var stage: some View {
        TimelineView(.animation(minimumInterval: 1 / 30)) { _ in
            let speaking = model.isSpeaking
            let level = speaking ? model.voiceLevel : model.micLevel
            let phase = orbPhase(speaking: speaking)
            VStack(spacing: AppSpace.s3) {
                LiveOrb(phase: phase, level: CGFloat(level))
                    .frame(width: 168, height: 168).padding(.top, AppSpace.s4).accessibilityHidden(true)
                Text(phaseLabel(phase)).font(AppFont.meta.weight(.medium)).foregroundStyle(InstantStyle.muted)
                    .accessibilityIdentifier("gadget.live.phase")
                Text(state.said.isEmpty ? state.heard : state.said).font(AppFont.h3).multilineTextAlignment(.center)
                    .frame(maxWidth: .infinity, minHeight: 56, alignment: .top).fixedSize(horizontal: false, vertical: true)
            }.frame(maxWidth: .infinity)
        }
    }

    private typealias OrbPhase = GadgetLiveOrbPhase

    private func orbPhase(speaking: Bool) -> OrbPhase {
        switch state.phase {
        case .ended: return .ended
        case _ where model.reconnecting: return .connecting
        case .connecting: return .connecting
        default: return speaking ? .speaking : !acting.isEmpty ? .acting : state.phase == .thinking ? .thinking : .listening
        }
    }

    private func phaseLabel(_ phase: OrbPhase) -> String {
        switch phase {
        case .ended: return GadgetLiveState.endedLabel(state.endedReason)
        case .connecting: return model.reconnecting ? String(localized: "Reconnecting…") : String(localized: "Connecting…")
        case .speaking: return String(localized: "Speaking")
        case .thinking: return String(localized: "Thinking")
        case .acting: return String(localized: "Using \(acting.first?.name ?? String(localized: "the gadget"))")
        case .listening: return model.listeningLabel
        }
    }

    private var lanes: some View {
        HStack(alignment: .top, spacing: AppSpace.s3) {
            lane(String(localized: "Gadget"), tint: InstantStyle.attention) {
                let readings = state.readings.keys.sorted().map { "\($0) \(GadgetLiveState.describe(state.readings[$0]!))" }
                Text(readings.isEmpty ? (state.name.isEmpty ? gadget.name : state.name) : readings.joined(separator: " · "))
                if !acting.isEmpty { Text("Running \(acting.map(\.name).formatted(.list(type: .and)))").foregroundStyle(InstantStyle.muted) }
            }
            lane(String(localized: "Agent"), tint: InstantStyle.forest) {
                Text(working.last.map { String(localized: "Working: \($0.task ?? "")") } ?? String(localized: "Idle"))
                if let partial = working.last?.text, !partial.isEmpty { Text(partial).foregroundStyle(InstantStyle.muted).lineLimit(3) }
            }
        }
    }

    private func lane(_ title: String, tint: Color, @ViewBuilder content: () -> some View) -> some View {
        VStack(alignment: .leading, spacing: AppSpace.s1) {
            Text(title).textCase(.uppercase).font(AppFont.eyebrow).foregroundStyle(tint)
            content().font(AppFont.bodySmall)
        }.frame(maxWidth: .infinity, minHeight: 62, alignment: .topLeading).padding(AppSpace.s3).paperSurface(cornerRadius: AppRadii.lg, shadow: false)
    }

    private var tooLong: Bool { draft.trimmingCharacters(in: .whitespacesAndNewlines).utf16.count > LiveSessionModel.maxText }

    @ViewBuilder private var composer: some View {
        if tooLong {
            StatusLine(text: String(localized: "Use 2,000 characters or fewer."), tone: .attention).accessibilityIdentifier("gadget.live.tooLong")
        }
        HStack(spacing: AppSpace.s2) {
            TextField("Type to the gadget", text: $draft).font(AppFont.body).focused($typing)
                .submitLabel(.send).onSubmit(sendDraft)
                .padding(.horizontal, AppSpace.s3).frame(minHeight: 44).fieldSurface(focused: typing)
                .disabled(state.phase == .connecting).accessibilityIdentifier("gadget.live.text")
            CircleButton(symbol: model.muted ? "mic.slash" : "mic", label: model.muted ? String(localized: "Unmute") : String(localized: "Mute"), selected: model.muted) { model.muted.toggle() }
                .accessibilityIdentifier("gadget.live.mute")
        }
    }

    private func sendDraft() {
        if model.send(text: draft) { draft = "" }
    }

    @ViewBuilder private var transcript: some View {
        if !state.transcript.isEmpty {
            VStack(alignment: .leading, spacing: AppSpace.s2) {
                ForEach(state.transcript.reversed()) { entry in
                    HStack(alignment: .firstTextBaseline, spacing: AppSpace.s2) {
                        Text(speaker(entry.who)).textCase(.uppercase).font(AppFont.eyebrow).foregroundStyle(speakerTint(entry.who))
                            .frame(width: 64, alignment: .leading)
                        Text(entry.text).font(AppFont.bodySmall).frame(maxWidth: .infinity, alignment: .leading)
                    }
                }
            }.accessibilityIdentifier("gadget.live.transcript")
        }
    }

    @ViewBuilder private var actions: some View {
        if !state.tools.isEmpty {
            VStack(alignment: .leading, spacing: AppSpace.s1) {
                SectionEyebrow(text: String(localized: "Actions"))
                ForEach(state.tools.reversed().prefix(8)) { tool in
                    Text(actionLabel(tool)).font(AppFont.meta)
                        .foregroundStyle(tool.state == "failed" ? InstantStyle.destructive : InstantStyle.muted)
                }
            }
        }
    }

    private func actionLabel(_ tool: GadgetLiveTool) -> String {
        let mark = tool.state == "running" ? "⏳" : tool.state == "done" ? "✓" : "✕"
        let what = tool.lane == "agent" ? String(localized: "Agent") : tool.name
        let args = tool.lane == "gadget" ? tool.args.map { " \(GadgetLiveState.describe(.object($0)))" } ?? "" : ""
        let time = (app.debugMode ? tool.ms : nil).map { milliseconds in
            if milliseconds < 1000 { return String(localized: " · \(milliseconds) ms") }
            let seconds = (Double(milliseconds) / 1000).formatted(.number.precision(.fractionLength(1)))
            return String(localized: " · \(seconds) s")
        } ?? ""
        return "\(mark) \(what)\(args)\(time)"
    }

    private func speaker(_ who: String) -> String {
        switch who { case "you": String(localized: "You"); case "live": String(localized: "Live"); case "gadget": String(localized: "Gadget"); case "agent": String(localized: "Agent"); default: who }
    }

    private func speakerTint(_ who: String) -> Color {
        switch who { case "gadget": InstantStyle.attention; case "agent": InstantStyle.forest; default: InstantStyle.muted }
    }
}

/// The Live orb: forest while listening, turning while thinking, bright while
/// speaking, an amber ring while the gadget works, grey when there is nothing.
struct LiveOrb: View {
    let phase: GadgetLiveOrbPhase
    let level: CGFloat
    @State private var turn = false

    var body: some View {
        ZStack {
            if phase == .acting {
                Circle().stroke(InstantStyle.attention, style: StrokeStyle(lineWidth: 4, dash: [40, 24]))
                    .padding(-10).rotationEffect(.degrees(turn ? 360 : 0))
            }
            Circle().fill(fill)
                .shadow(color: glow, radius: 24, y: 10)
                .overlay(thinking)
                .saturation(phase == .ended || phase == .connecting ? 0 : 1)
                .opacity(phase == .ended || phase == .connecting ? 0.45 : 1)
        }
        .scaleEffect(1 + min(0.25, level * 0.6))
        .animation(.linear(duration: 0.08), value: level)
        .onAppear { withAnimation(.linear(duration: 1.4).repeatForever(autoreverses: false)) { turn = true } }
    }

    private var fill: some ShapeStyle {
        phase == .speaking
            ? RadialGradient(colors: [.white, InstantStyle.accentMuted, InstantStyle.forest], center: UnitPoint(x: 0.4, y: 0.35), startRadius: 0, endRadius: 110)
            : RadialGradient(colors: [InstantStyle.accentMuted, InstantStyle.forest, InstantStyle.forest.opacity(0.85)], center: UnitPoint(x: 0.35, y: 0.3), startRadius: 0, endRadius: 120)
    }

    private var glow: Color { InstantStyle.forest.opacity(phase == .speaking ? 0.55 : 0.3) }

    @ViewBuilder private var thinking: some View {
        if phase == .thinking {
            Circle().fill(AngularGradient(colors: [InstantStyle.forest, InstantStyle.link, InstantStyle.accentMuted, InstantStyle.forest], center: .center))
                .rotationEffect(.degrees(turn ? 360 : 0))
        }
    }
}

enum GadgetLiveOrbPhase { case connecting, listening, thinking, speaking, acting, ended }
