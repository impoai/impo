import SwiftUI

struct EchoWatchView: View {
    @Environment(WatchSessionModel.self) private var session
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.isLuminanceReduced) private var dimmed
    @State private var showingEnergy = false
    @State private var confirmingStop = false
    @State private var stopRecordingID: String?
    private let lengths: [TimeInterval] = [3600, 7200, 10800, 28800]
    var body: some View {
        @Bindable var session = session
        NavigationStack {
            ScrollView {
                VStack(spacing: 12) {
                    if let active = session.active {
                        if let pause = session.pause {
                            // Nothing records while paused: no waveform, and the screen says so.
                            pausedStatus(pause)
                        } else {
                            // The same dot waveform as the iPhone, Lock Screen and Dynamic Island.
                            WatchWaveform().frame(height: 64).frame(maxWidth: .infinity)
                        }
                        VStack(spacing: 0) {
                            Text(timerInterval: active.startedAt...active.plannedEndAt, countsDown: true)
                                .font(.system(size: 20, weight: .medium, design: .rounded)).monospacedDigit()
                                .frame(maxWidth: .infinity, alignment: .center)
                                .multilineTextAlignment(.center)
                                .accessibilityLabel("Time remaining").accessibilityIdentifier("watch.rewind.remaining")
                            Text("left · stops \(active.plannedEndAt.formatted(date: .omitted, time: .shortened))").font(.caption2).foregroundStyle(.secondary)
                        }
                        if session.pause != nil {
                            Button { session.resume() } label: { Label("Resume", systemImage: "mic.fill").frame(maxWidth: .infinity) }
                                .disabled(session.resuming)
                                .accessibilityIdentifier("watch.resume")
                        }
                        Button(role: .destructive) {
                            stopRecordingID = active.id
                            confirmingStop = true
                        } label: { Label("Stop", systemImage: "stop.fill").frame(maxWidth: .infinity) }
                            .accessibilityIdentifier("watch.stop")
                        if !active.parts.isEmpty {
                            Text(active.pendingParts == 0 ? "\(active.uploadedParts) parts uploaded" : "\(active.uploadedParts) of \(active.parts.count) parts uploaded").font(.caption2).foregroundStyle(.secondary)
                        }
                        askButton
                    } else if !session.aiAllowed {
                        Text(WatchSessionModel.aiOffMessage).font(.footnote).multilineTextAlignment(.center)
                            .accessibilityIdentifier("watch.ai-off")
                    } else {
                        askButton
                        Text("Rewind").font(.headline)
                        Text("Start a Rewind on this watch. It uploads on its own.").font(.footnote).foregroundStyle(.secondary).multilineTextAlignment(.center)
                        ForEach(lengths.filter { session.isPro || $0 <= WatchSessionModel.freeMaxLength }, id: \.self) { length in
                            Button { session.start(length: length) } label: {
                                Label {
                                    Text(length == 3600 ? "1 hour" : "\(Int(length / 3600)) hours")
                                } icon: { FeatureMark(feature: .rewind, size: 26) }
                                .frame(maxWidth: .infinity)
                            }
                                .primaryActionShortcut(length == lengths[0])
                                .disabled(session.busy).accessibilityIdentifier("watch.length.\(Int(length / 3600))h")
                        }
                        if !session.isPro { Text("Longer Rewinds come with Impo Pro on iPhone.").font(.caption2).foregroundStyle(.secondary).multilineTextAlignment(.center) }
                    }
                    if !session.saved.isEmpty {
                        Text("\(session.saved.count) finishing upload").font(.footnote).foregroundStyle(.secondary)
                        ForEach(session.saved.reversed()) { recording in
                            HStack {
                                Text(recording.startedAt.formatted(date: .abbreviated, time: .shortened)); Spacer()
                                Text(recording.pendingParts == 0 ? "ending" : "\(recording.pendingParts) left")
                            }.font(.caption).foregroundStyle(.secondary)
                        }
                        Button("Upload now") { session.drain(force: true) }.font(.footnote).accessibilityIdentifier("watch.upload")
                    }
                    if let status = session.uploadStatus { Text(status).font(.footnote).foregroundStyle(.secondary).multilineTextAlignment(.center) }
                    if let message = session.message { Text(message).font(.footnote).foregroundStyle(.secondary).multilineTextAlignment(.center) }
                    if session.debugMode {
                        Button("Energy diagnostics") { showingEnergy = true }.font(.footnote)
                    }
                }.padding(.horizontal, 4)
            // While recording, the title names the Rewind so Stop fits on the first screen.
            }.containerBackground(for: .navigation) { WatchFrostedBackground() }
                .navigationTitle(session.active == nil ? ProductName.current : session.pause == nil ? "Rewind" : "Paused")
                .navigationDestination(isPresented: $session.showingQuestion) { AskImpoView() }
                .navigationDestination(isPresented: $showingEnergy) { WatchEnergyView() }
                .alert("Stop Rewind?", isPresented: $confirmingStop, presenting: stopRecordingID) { recordingID in
                    Button("Keep Rewind on", role: .cancel) { stopRecordingID = nil }
                        .accessibilityIdentifier("watch.stop.cancel")
                    Button("Stop Rewind", role: .destructive) {
                        // A confirmation for a finished Rewind must never stop a newer one.
                        if session.active?.id == recordingID { session.stop() }
                        stopRecordingID = nil
                    }.accessibilityIdentifier("watch.stop.confirm")
                } message: { _ in
                    Text("Your Rewind stays on until you confirm.")
                }
                .onChange(of: session.active?.id) { _, _ in dismissStopConfirmation() }
                .onChange(of: session.debugMode) { _, enabled in
                    if !enabled { showingEnergy = false }
                }
                .onChange(of: scenePhase) { _, phase in
                    if phase == .active { session.refresh(); session.sceneBecameActive(); session.startQuestionIfRequested() }
                    else {
                        dismissStopConfirmation()
                        if phase == .background { session.scheduleBackgroundRefreshIfNeeded() }
                    }
                }
                // The waveform samples the microphone only while it can be seen.
                .onChange(of: meterVisible, initial: true) { _, visible in session.meter(visible) }
        }
    }

    private var meterVisible: Bool { session.active != nil && session.pause == nil && scenePhase == .active && !dimmed }

    /// What a paused Rewind waits for. Saved audio is kept either way.
    private func pausedStatus(_ pause: WatchRewindInterruptionPolicy.Pause) -> some View {
        VStack(spacing: 4) {
            Label("Rewind paused", systemImage: "pause.circle.fill").font(.headline)
                .accessibilityIdentifier("watch.rewind.paused")
            Text(session.resuming ? "Resuming…"
                 : pause.manualOnly ? "Not recording. Tap Resume to continue. Saved audio is kept."
                 : pause.systemHolds ? "Not recording while audio is in use. Resumes when it is available."
                 : "Not recording. Trying to resume…")
                .font(.footnote).foregroundStyle(.secondary).multilineTextAlignment(.center)
        }.frame(maxWidth: .infinity)
    }

    private func dismissStopConfirmation() {
        confirmingStop = false
        stopRecordingID = nil
    }

    private var askButton: some View {
        Button { session.openQuestion() } label: {
            Label { Text("Ask Impo") } icon: { FeatureMark(feature: .impo, size: 26) }
                .frame(maxWidth: .infinity)
        }.accessibilityIdentifier("watch.ask")
    }
}

/// Reads only the levels, so the rest of the screen does not redraw ten times a second.
private struct WatchWaveform: View {
    @Environment(WatchSessionModel.self) private var session
    var body: some View {
        EchoWaveform(levels: session.levels, isRecording: true, isSpeaking: true)
    }
}

private extension View {
    /// Double tap (Series 9, Ultra 2 and later) presses this button while the screen shows it.
    @ViewBuilder func primaryActionShortcut(_ enabled: Bool = true) -> some View {
        if #available(watchOS 11.0, *) { handGestureShortcut(.primaryAction, isEnabled: enabled) } else { self }
    }
}
