import SwiftUI
import InstantClient

struct EchoWatchView: View {
    @Environment(WatchSessionModel.self) private var session
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.isLuminanceReduced) private var dimmed
    @State private var showingEnergy = false
    @State private var confirmingStop = false
    @State private var stopRecordingID: String?
    @State private var showingLengths = false
    @State private var conversation: ConversationRoute?
    @State private var list: WatchConversationList?
    @State private var listCredential: WatchCredential?
    @State private var listFailed = false
    private let lengths: [TimeInterval] = [3600, 7200, 10800, 28800]

    private struct ConversationRoute: Hashable {
        let conversation: WatchConversation
        var alert: WatchConversationAlert?
    }
    var body: some View {
        NavigationStack { destinations }
            .onChange(of: session.active?.id) { _, _ in dismissStopConfirmation() }
            .onChange(of: session.conversationAlert, initial: true) { _, alert in
                guard let alert else { return }
                session.conversationAlert = nil
                session.showingQuestion = false
                conversation = ConversationRoute(conversation: alert.conversation, alert: alert)
            }
            .onChange(of: session.conversationCredential) { previous, current in
                if let previous, previous.owner != current?.owner {
                    conversation = nil
                    list = nil
                    listCredential = nil
                    listFailed = false
                }
            }
            .onChange(of: session.debugMode) { _, enabled in
                if !enabled { showingEnergy = false }
            }
            .onChange(of: scenePhase) { _, phase in
                if phase == .active {
                    session.refresh()
                    session.sceneBecameActive()
                    session.startQuestionIfRequested()
                    session.startRewindIfRequested()
                } else {
                    dismissStopConfirmation()
                    if phase == .background { session.scheduleBackgroundRefreshIfNeeded() }
                }
            }
            // The waveform samples the microphone only while it can be seen.
            .onChange(of: meterVisible, initial: true) { _, visible in session.meter(visible) }
            .task(id: listRequest) {
                if let listRequest { await refreshList(listRequest) }
            }
    }

    private var destinations: some View {
        @Bindable var session = session
        return home
            .containerBackground(for: .navigation) { WatchFrostedBackground() }
            .navigationTitle(session.active == nil ? ProductName.current : session.pause == nil ? "Rewind" : "Paused")
            .navigationDestination(isPresented: $session.showingQuestion) { AskImpoView() }
            .navigationDestination(item: $conversation) { selected in
                if let credential = session.conversationCredential {
                    WatchConversationReader(conversation: selected.conversation, credential: credential, alert: selected.alert)
                        .id(selected)
                } else {
                    Text("Open Impo on your iPhone to connect.")
                }
            }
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
    }

    private var home: some View {
        ScrollView {
            VStack(spacing: 12) {
                if let message = session.message {
                    Text(message).font(.footnote).foregroundStyle(.secondary).multilineTextAlignment(.center)
                        .accessibilityIdentifier("watch.rewind.message")
                }
                if let active = session.active { activeControls(active) }
                mainChat
                if session.aiAllowed || session.active != nil { askButton }
                if session.active == nil {
                    if session.aiAllowed {
                        Button { showingLengths.toggle() } label: {
                            HStack {
                                Label { Text("Rewind") } icon: { FeatureMark(feature: .rewind, size: 26) }
                                Spacer()
                                Image(systemName: showingLengths ? "chevron.up" : "chevron.down")
                                    .font(.caption2).accessibilityHidden(true)
                            }
                        }
                        .accessibilityIdentifier("watch.rewind")
                        if showingLengths { rewindLengths }
                    } else {
                        Text(WatchSessionModel.aiOffMessage).font(.footnote).multilineTextAlignment(.center)
                            .accessibilityIdentifier("watch.ai-off")
                    }
                }
                recentConversations
                if let status = session.accountStatus, status != session.message {
                    Text(status).font(.footnote).foregroundStyle(.secondary).multilineTextAlignment(.center)
                }
                if session.debugMode {
                    Button("Energy diagnostics") { showingEnergy = true }.font(.footnote)
                }
            }.padding(.horizontal, 4)
                .buttonBorderShape(.roundedRectangle(radius: 20))
        }
    }

    @ViewBuilder private func activeControls(_ active: WatchRecording) -> some View {
        if let pause = session.pause {
            pausedStatus(pause)
        } else {
            WatchWaveform().frame(height: 64).frame(maxWidth: .infinity)
        }
        VStack(spacing: 0) {
            Text(timerInterval: active.startedAt...active.plannedEndAt, countsDown: true)
                .font(.system(size: 20, weight: .medium, design: .rounded)).monospacedDigit()
                .frame(maxWidth: .infinity, alignment: .center)
                .multilineTextAlignment(.center)
                .accessibilityLabel("Time remaining").accessibilityIdentifier("watch.rewind.remaining")
            if session.partsFailing {
                Text(RewindCopy.partsFailing).font(.caption2).foregroundStyle(.orange).multilineTextAlignment(.center)
                    .accessibilityIdentifier("watch.rewind.failing")
            } else {
                Text("left · stops \(active.plannedEndAt.formatted(date: .omitted, time: .shortened))").font(.caption2).foregroundStyle(.secondary)
            }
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
        if !active.parts.isEmpty, !session.partsFailing {
            Text(active.pendingParts == 0
                 ? String(localized: "\(active.uploadedParts) parts uploaded")
                 : String(localized: "\(active.uploadedParts.formatted()) of \(active.parts.count) parts uploaded"))
                .font(.caption2).foregroundStyle(.secondary)
        }
    }

    private var meterVisible: Bool { session.active != nil && session.pause == nil && scenePhase == .active && !dimmed && conversation == nil }

    private var listRequest: WatchCredential? {
        scenePhase == .active && !dimmed && conversation == nil && !session.showingQuestion ? session.conversationCredential : nil
    }

    private var currentList: WatchConversationList? {
        guard let listCredential, listCredential == session.conversationCredential else { return nil }
        return list
    }

    private var mainChat: some View {
        WatchConversationLink.main(currentList, unread: unreadCount(currentList?.main.id)) {
            conversation = ConversationRoute(conversation: .main)
        }
            .accessibilityIdentifier("watch.conversations.main")
    }

    private func unreadCount(_ id: String?) -> Int {
        guard let credential = session.conversationCredential,
              let item = currentList?.reads.sessions.first(where: { $0.sessionId == id }) else { return 0 }
        let pending = session.conversationReadPosition(item.sessionId, for: credential)
        return ReadStateRules.pendingCount(lastRead: item.lastReadSeq, unreadCount: item.unreadCount,
                                           newestUnread: item.newestUnreadSeq, pending: pending)
    }

    @ViewBuilder private var recentConversations: some View {
        if let list = currentList {
            ForEach(list.tasks) { task in
                let target = WatchConversation.task(id: task.taskId, sessionID: task.conversationId, title: task.title)
                WatchConversationLink(conversation: target, preview: nil, date: task.updatedAt ?? task.createdAt, unread: unreadCount(task.conversationId)) {
                    conversation = ConversationRoute(conversation: target)
                }
            }
        }
        if listFailed, let credential = session.conversationCredential {
            Text("Couldn't refresh conversations.").font(.caption).foregroundStyle(.secondary)
            Button("Retry") { Task { await refreshList(credential) } }
        } else if currentList == nil && listRequest != nil {
            ProgressView()
        }
    }

    private func refreshList(_ credential: WatchCredential) async {
        do {
            let client = InstantClient(baseURL: credential.api, bearerToken: credential.token)
            let next = try await WatchConversationList.load(client)
            try Task.checkCancellation()
            guard credential == session.conversationCredential else { return }
            listCredential = credential
            list = next
            listFailed = false
            session.syncConversationReads()
        } catch {
            guard !Task.isCancelled, credential == session.conversationCredential else { return }
            session.conversationError(error, for: credential)
            listFailed = true
        }
    }

    @ViewBuilder private var rewindLengths: some View {
        Text(session.busy ? "Starting…" : "Start a Rewind on this watch. It uploads while it records.")
            .font(.footnote).foregroundStyle(.secondary).multilineTextAlignment(.center)
        ForEach(lengths.filter { session.isPro || $0 <= WatchSessionModel.freeMaxLength }, id: \.self) { length in
            Button { session.start(length: length) } label: {
                Label {
                    Text("\(Int(length / 3600)) hours")
                } icon: { FeatureMark(feature: .rewind, size: 26) }
                .frame(maxWidth: .infinity)
            }
            .primaryActionShortcut(length == lengths[0])
            .disabled(session.busy).accessibilityIdentifier("watch.length.\(Int(length / 3600))h")
        }
        if !session.isPro {
            Text("Longer Rewinds come with Impo Pro on iPhone.").font(.caption2).foregroundStyle(.secondary).multilineTextAlignment(.center)
        }
    }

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
