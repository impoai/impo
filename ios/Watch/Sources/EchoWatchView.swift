import SwiftUI

struct EchoWatchView: View {
    @Environment(WatchSessionModel.self) private var session
    @Environment(\.scenePhase) private var scenePhase
    @State private var showingEnergy = false
    private let lengths: [TimeInterval] = [3600, 7200, 10800, 28800]
    var body: some View {
        @Bindable var session = session
        NavigationStack {
            ScrollView {
                VStack(spacing: 12) {
                    if let active = session.active {
                        HStack(spacing: 6) {
                            FeatureMark(feature: .rewind, size: 22)
                            Text("Rewind").font(.headline)
                        }
                        VStack(spacing: 2) {
                            Text("Time remaining").font(.caption).foregroundStyle(.secondary)
                            Text(timerInterval: active.startedAt...active.plannedEndAt, countsDown: true)
                                .font(.system(size: 34, weight: .medium, design: .rounded)).monospacedDigit()
                                .accessibilityIdentifier("watch.rewind.remaining")
                        }
                        Text("Stops \(active.plannedEndAt.formatted(date: .omitted, time: .shortened))").font(.caption).foregroundStyle(.secondary)
                        Button(role: .destructive) { session.stop() } label: { Label("Stop", systemImage: "stop.fill").frame(maxWidth: .infinity) }
                            .accessibilityIdentifier("watch.stop")
                        Text("Rewind on this watch").font(.footnote).foregroundStyle(.secondary)
                        if !active.parts.isEmpty {
                            Text(active.pendingParts == 0 ? "\(active.uploadedParts) parts uploaded" : "\(active.uploadedParts) of \(active.parts.count) parts uploaded").font(.caption2).foregroundStyle(.secondary)
                        }
                        askButton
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
            }.navigationTitle("Impo")
                .navigationDestination(isPresented: $session.showingQuestion) { AskImpoView() }
                .navigationDestination(isPresented: $showingEnergy) { WatchEnergyView() }
                .onChange(of: session.debugMode) { _, enabled in
                    if !enabled { showingEnergy = false }
                }
                .onChange(of: scenePhase) { _, phase in
                    if phase == .active { session.refresh(); session.startQuestionIfRequested() }
                    else if phase == .background { session.scheduleBackgroundRefreshIfNeeded() }
                }
        }
    }

    private var askButton: some View {
        Button { session.openQuestion() } label: {
            Label { Text("Ask Impo") } icon: { FeatureMark(feature: .impo, size: 26) }
                .frame(maxWidth: .infinity)
        }.accessibilityIdentifier("watch.ask")
    }
}
