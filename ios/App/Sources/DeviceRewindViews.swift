import SwiftUI
import InstantClient

extension LocalRewind {
    var status: String {
        if damaged { return String(localized: "Some audio needs recovery. Reopen Impo after freeing storage.") }
        if header.watch && !header.received { return String(localized: "Waiting for Apple Watch") }
        if !header.complete { return String(localized: "Finishing your last Rewind…") }
        if let unavailable { return unavailable.label }
        if recognizing != nil || pending { return String(localized: "Transcribing on this device…") }
        if failed { return String(localized: "Couldn’t transcribe some audio. Retry on this device.") }
        if clips.isEmpty { return String(localized: "No audio recorded") }
        if !clips.contains(where: { $0.visibleText != nil }) { return String(localized: "No speech detected") }
        return String(localized: "Transcript saved on this device")
    }

    var caption: String {
        let source = header.watch ? "Apple Watch" : ""
        return [source, header.start.formatted(date: .abbreviated, time: .shortened),
                Duration.seconds(duration).formatted(.time(pattern: .hourMinuteSecond))].filter { !$0.isEmpty }.joined(separator: " · ")
    }
}

struct SyncedRewindHistoryButton: View {
    @Environment(ListeningModel.self) private var listening
    @State private var presented = false

    var body: some View {
        Button { presented = true } label: {
            HStack(spacing: AppSpace.s2) {
                ImpoIcon("history", size: 17).accessibilityHidden(true)
                Text("Synced audio history").font(AppFont.bodySmall).multilineTextAlignment(.leading)
            }
            .frame(minHeight: 44).contentShape(Rectangle())
        }
        .buttonStyle(PressStyle()).foregroundStyle(InstantStyle.muted)
        .accessibilityHint("Play or remove audio you previously chose to sync.")
        .accessibilityIdentifier("rewind.synced-history")
        .disabled(!listening.local.loaded || !listening.local.current())
        .sheet(isPresented: $presented) { SyncedRewinds(generation: listening.local.generation) }
    }
}

struct DeviceRewindRows: View {
    @Environment(ListeningModel.self) private var listening
    let open: (LocalRewind) -> Void
    private var library: RewindLibrary { listening.local }

    var body: some View {
        let currentID = listening.listeningSessionID?.uuidString.lowercased()
        let records = library.current() ? library.records : []
        let saved = records.filter { $0.id != currentID }
        if let current = records.first(where: { $0.id == currentID }) {
            SectionEyebrow(text: String(localized: "Current Rewind")).padding(.vertical, AppSpace.s2)
            row(current, active: true)
        }
        if let issue = library.issue {
            Text(issue).font(AppFont.meta).foregroundStyle(InstantStyle.destructive)
        } else if !library.loaded && library.current() {
            ProgressView("Opening recordings on this device…").padding(.vertical, AppSpace.s2)
        }
        if !library.pendingCleanup.isEmpty || library.automatic.deleting {
            Text("Cloud deletion pending").font(AppFont.meta).foregroundStyle(InstantStyle.muted)
        }
        if !saved.isEmpty {
            SectionEyebrow(text: String(localized: "On this device")).padding(.vertical, AppSpace.s2)
            ForEach(saved) { record in row(record, active: false) }
        }
        AutomaticNoteRows().id(library.automatic.generation)
    }

    private func row(_ record: LocalRewind, active: Bool) -> some View {
        Button { open(record) } label: {
            HStack(spacing: AppSpace.s3) {
                if active { RewindIndicator(state: listening.microphone, size: 21) }
                else { ImpoIcon("audio-lines", size: 19).foregroundStyle(InstantStyle.forest) }
                VStack(alignment: .leading, spacing: 3) {
                    Text(active ? listening.microphone.label : (record.title ?? String(localized: "Rewind"))).font(AppFont.rowTitle)
                    Text(record.caption).font(AppFont.meta)
                    if let preview = record.delivery.note?.summary, !preview.isEmpty {
                        Text(preview).font(AppFont.bodySmall).lineLimit(2)
                    }
                    if !active || record.damaged {
                        Text(record.status).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                    } else if let reason = listening.pauseReason {
                        Text(reason).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                    }
                    if record.header.interrupted { Text("Recording interrupted").font(AppFont.meta) }
                }.frame(maxWidth: .infinity, alignment: .leading)
                ImpoIcon("chevron-right", size: 16)
            }.padding(AppSpace.s4).contentShape(Rectangle())
        }.buttonStyle(RowPressStyle()).multilineTextAlignment(.leading).paperSurface().padding(.bottom, AppSpace.s2)
    }
}

struct DeviceRewindDetail: View {
    @Environment(ListeningModel.self) private var listening
    @Environment(AppModel.self) private var app
    @Environment(\.dismiss) private var dismiss
    @State private var playback = RewindPlayback()
    @State private var seek: Double?
    @State private var deleting = false
    @State private var stopping = false
    @State private var confirmingAudio = false
    @State private var removing: DeviceRewindPurpose?
    @State private var showConsent = false
    let record: LocalRewind
    private var library: RewindLibrary { listening.local }
    private var available: Bool { library.current() && library.entry(record.id) === record && !record.deleted && app.rewindAvailable }
    private var active: Bool { listening.listeningSessionID?.uuidString.lowercased() == record.id }
    private var canPlay: Bool { !listening.isListening && !listening.isStarting && !listening.isFinishing }
    private var saving: Bool { library.saving == record.id || library.freezing.contains(record.id) }

    var body: some View {
        NavigationStack {
            ScrollView {
                if available {
                    LazyVStack(alignment: .leading, spacing: AppSpace.s4) {
                        Text(record.caption).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                        if let issue = library.issue { Text(issue).foregroundStyle(InstantStyle.destructive) }
                        if record.header.interrupted { Text("Recording interrupted").font(AppFont.meta) }
                        if active { captureActions }
                        TranscriptLink {
                            ScrollView {
                                if available {
                                    LazyVStack(alignment: .leading, spacing: AppSpace.s4) {
                                        if !record.clips.isEmpty && canPlay { player }
                                        transcript
                                    }.padding(AppLayout.pageInset).readableColumn()
                                }
                            }
                            .navigationTitle("Transcript").navigationBarTitleDisplayMode(.inline)
                            .background { InstantBackground() }
                        }
                        Text("Summary").font(AppFont.h2).accessibilityAddTraits(.isHeader)
                        if record.header.noteGrant != nil { AutomaticSummary(record: record) }
                        else { summary }
                        if !record.clips.isEmpty && canPlay { player }
                        if !record.header.watch && record.header.complete && !record.header.frozen &&
                            record.header.noteGrant == nil && canPlay {
                            Button("Continue recording") {
                                playback.stop()
                                listening.continueRecording(record.id)
                                dismiss()
                            }.buttonStyle(SecondaryButtonStyle()).disabled(saving)
                        }
                        if record.header.complete && !record.clips.isEmpty { audioSync }
                        if record.header.noteGrant != nil {
                            DeleteCloudNote(id: record.id, notes: library.automatic)
                        }
                        if record.header.complete || record.header.watch {
                            Button("Delete", role: .destructive) { deleting = true }.disabled(saving)
                        }
                    }.padding(AppLayout.pageInset).readableColumn()
                }
            }
            .navigationTitle(available ? (record.title ?? String(localized: "Rewind")) : "")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
            .background { InstantBackground() }
        }
        .sheet(isPresented: $showConsent) {
            AIDisclosurePrompt(onAllowed: { showConsent = false }, onNotNow: { showConsent = false })
        }
        .onAppear { library.playing = playback }
        .onDisappear { playback.stop(); if library.playing === playback { library.playing = nil } }
        .onChange(of: available, initial: true) { _, value in if !value { playback.stop(); dismiss() } }
        .onChange(of: canPlay) { _, value in if !value { playback.stop() } }
        .confirmationDialog("Delete this Rewind?", isPresented: $deleting, titleVisibility: .visible) {
            if record.jobs.contains(where: { $0.purpose == .audio && $0.phase == .done }) {
                Button("Delete here and keep synced audio", role: .destructive) { library.remove(record, keepSyncedAudio: true) }
            }
            if record.header.noteGrant != nil || record.jobs.contains(where: { $0.phase != .cleared }) {
                Button("Delete local and cloud copies", role: .destructive) { library.remove(record) }
            } else {
                Button("Delete", role: .destructive) { library.remove(record) }
            }
            Button("Cancel", role: .cancel) {}
        } message: {
            if record.jobs.contains(where: { $0.purpose == .audio && $0.phase == .done }) {
                Text("Choose whether to keep synced audio. This device’s audio, transcript and summary will be deleted.")
                if record.header.noteGrant != nil { Text("The cloud note will also be deleted.") }
            } else {
                Text("Delete local audio, text and summaries. Impo will also remove any cloud copies when connected.")
            }
        }
        .confirmationDialog("Remove cloud copy?", isPresented: Binding(get: { removing != nil },
            set: { if !$0 { removing = nil } }), titleVisibility: .visible, presenting: removing) { purpose in
            Button("Remove cloud copy", role: .destructive) { library.revoke(purpose, for: record) }
            Button("Cancel", role: .cancel) {}
        } message: { _ in Text("This removes only this cloud copy. Local recordings stay on your devices.") }
        .confirmationDialog("Sync audio", isPresented: $confirmingAudio, titleVisibility: .visible) {
            Button("Sync audio") {
                guard available, !app.familyOnly, !saving else { return }
                library.grant(.audio, for: record)
            }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("Upload only the audio to your personal account. It stays there until removed. The local copy stays here.")
        }
    }

    @ViewBuilder private var transcript: some View {
        let clips = record.transcriptClips
        if record.damaged {
            Text("Some audio needs recovery. Reopen Impo after freeing storage.").foregroundStyle(InstantStyle.attention)
        } else if record.header.watch && !record.header.received {
            Text("Waiting for Apple Watch")
        } else if !active && !record.header.complete {
            Text("Finishing your last Rewind…")
        }
        if let unavailable = record.unavailable {
            Text(unavailable.label).foregroundStyle(InstantStyle.muted)
        } else if record.pending || record.recognizing != nil {
            ProgressView("Transcribing on this device…")
        } else if !record.failed && !record.damaged && clips.isEmpty {
            if active { Text("Waiting for transcription").foregroundStyle(InstantStyle.muted) }
            else if record.header.complete { Text(record.status).foregroundStyle(InstantStyle.muted) }
        }
        if record.failed {
            Text("Couldn’t transcribe some audio. Retry on this device.").foregroundStyle(InstantStyle.attention)
        }
        if record.failed || record.unavailable != nil || (record.pending && record.recognizing == nil) {
            RewindAudioSetting(showNotes: false)
            Button("Retry transcription") { library.retry(record) }
                .buttonStyle(SecondaryButtonStyle())
                .disabled(saving || record.recognizing != nil || library.model != .ready)
        }
        ForEach(clips) { clip in
            if let text = clip.visibleText {
                VStack(alignment: .leading, spacing: AppSpace.s1) {
                    timecode(clip)
                    Text(text).font(AppFont.body).textSelection(.enabled)
                }
            }
        }
    }

    private func timecode(_ clip: RewindClip) -> some View {
        Button {
            playback.play(record, clip: clip)
        } label: {
            HStack {
                ImpoIcon(playback.clipID == clip.id && playback.playing ? "volume-2" : "play", size: 16)
                Text(clip.audio.startedAt.formatted(date: .omitted, time: .standard)).monospacedDigit()
                if clip.failed { ImpoIcon("circle-alert", size: 16).foregroundStyle(InstantStyle.attention) }
            }.font(AppFont.meta).frame(minHeight: 44).contentShape(Rectangle())
        }
        .disabled(!canPlay || !clip.audio.ready || record.detached.contains(where: { $0.id == clip.id }))
        .accessibilityLabel("Play")
        .accessibilityValue(clip.audio.startedAt.formatted(date: .omitted, time: .standard))
    }

    @ViewBuilder private var summary: some View {
        let text = record.summary
        let previous = record.earlierSummaries
        let latest = record.summaryJobs
        let processing = latest.filter(\.generating)
        let removingText = record.jobs.filter { $0.purpose == .summary && $0.phase == .removing }
        if !text.isEmpty {
            Text(record.summaryComplete ? String(localized: "Summary ready") : String(localized: "Partial summary"))
                .font(AppFont.rowTitle)
            summaryText(text)
        }
        if text.isEmpty, let latestSaved = previous.first {
            Text("Previous summary").font(AppFont.rowTitle)
            summaryText(latestSaved)
        }
        let older = previous.dropFirst(text.isEmpty ? 1 : 0)
        if !older.isEmpty {
            DisclosureGroup("Previous summaries") {
                ForEach(Array(older.enumerated()), id: \.offset) { _, item in summaryText(item) }
            }
        }
        if !processing.isEmpty {
            summaryProgress(processing)
        } else if !record.summaryComplete {
            if !latest.isEmpty && text.isEmpty {
                Text("Couldn’t finish the summary.").foregroundStyle(InstantStyle.attention)
            }
            if latest.isEmpty {
                Text("This recording stays local unless you sync its audio. Automatic notes apply only to new recordings.")
                    .font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
                if !library.automatic.enabled { AutomaticNotesSetting() }
            }
        }
        if !removingText.isEmpty {
            HStack {
                Text("Cloud deletion pending")
                if removingText.contains(where: { $0.retryAt != nil }) {
                    Button("Retry") { library.retryCloud(record, purpose: .summary, removalOnly: true) }
                        .buttonStyle(TextButtonStyle())
                }
            }.font(AppFont.meta).foregroundStyle(InstantStyle.muted)
        }
        if latest.contains(where: { $0.generating || $0.phase == .failed }) {
            Button("Remove cloud copy", role: .destructive) { removing = .summary }.disabled(saving)
        }
    }

    private func summaryText(_ text: String) -> some View {
        Text(text).font(AppFont.body).textSelection(.enabled)
            .frame(maxWidth: .infinity, alignment: .leading).padding(AppSpace.s4).paperSurface()
    }

    private func summaryProgress(_ jobs: [RewindGrant]) -> some View {
        VStack(alignment: .leading, spacing: AppSpace.s2) {
            if app.aiConsent != true {
                Text("Cloud summaries need your permission to use AI. You choose which transcripts to send.")
                Button("AI data sharing") { showConsent = true }.buttonStyle(SecondaryButtonStyle())
            } else if jobs.contains(where: { $0.waitingForSupport == true }) {
                Text("This server does not yet support device Rewinds. Saved locally.")
            } else if listening.networkPathAvailable == false || jobs.contains(where: { $0.failures > 0 && $0.waitingForResult != true }) {
                Text("Waiting for cloud processing or a connection")
            } else if jobs.allSatisfy({ $0.phase == .processing }) {
                ProgressView("Preparing the summary…")
            } else {
                Text("Sending the transcript…")
                ProgressView(value: Double(jobs.reduce(0) { $0 + $1.sent }), total: Double(max(1, jobs.reduce(0) { $0 + $1.count })))
            }
            if jobs.contains(where: { $0.retryAt != nil && $0.failures > 0 && $0.waitingForResult != true }) {
                Button("Retry") { library.retryCloud(record, purpose: .summary) }.buttonStyle(TextButtonStyle())
            }
        }
    }

    private var captureActions: some View {
        VStack(alignment: .leading, spacing: AppSpace.s2) {
            HStack {
                RewindIndicator(state: listening.microphone)
                Text(listening.microphone.label).font(AppFont.rowTitle)
            }
            if let reason = listening.pauseReason { Text(reason).font(AppFont.meta) }
            HStack {
                if listening.isRecording { Button("Pause") { listening.pauseRecording() } }
                else { Button("Resume") { listening.resume() }.disabled(listening.isStarting) }
                Spacer()
                Button("Stop Rewind", role: .destructive) { stopping = true }
            }.frame(minHeight: 44)
        }
        .confirmationDialog("Stop Rewind?", isPresented: $stopping, titleVisibility: .visible) {
            Button("Stop Rewind", role: .destructive) {
                if listening.activeRewind?.id.uuidString.lowercased() == record.id { listening.stop() }
            }
            Button("Keep going", role: .cancel) {}
        }
    }

    private var player: some View {
        VStack(alignment: .leading) {
            HStack {
                Button { playback.toggle(record) } label: {
                    ImpoIcon(playback.playing ? "pause" : "play", size: 20).frame(width: 44, height: 44)
                }.accessibilityLabel(playback.playing ? String(localized: "Pause") : String(localized: "Play"))
                Slider(value: Binding(get: { min(record.duration, seek ?? playback.position) }, set: { seek = $0 }),
                       in: 0...max(0.01, record.duration), onEditingChanged: { editing in
                    if !editing, let target = seek { playback.play(record, at: target); seek = nil }
                }).accessibilityLabel("Playback position")
                Text(Duration.seconds(seek ?? playback.position).formatted(.time(pattern: .minuteSecond))).monospacedDigit()
            }
            if playback.error { Text("Couldn’t play this audio.") }
            DisclosureGroup("Audio timestamps") {
                LazyVStack(alignment: .leading) {
                    ForEach(record.clips) { clip in timecode(clip) }
                }
            }.font(AppFont.meta)
        }.padding(AppSpace.s3).paperSurface()
    }

    @ViewBuilder private var audioSync: some View {
        let jobs = record.jobs.filter { $0.purpose == .audio && $0.phase != .cleared }
        let name = String(localized: "Sync audio")
        if !jobs.isEmpty {
            VStack(alignment: .leading, spacing: AppSpace.s2) {
                Text(name).font(AppFont.rowTitle)
                if jobs.contains(where: { $0.phase == .removing }) { Text("Cloud deletion pending") }
                else if jobs.contains(where: { $0.waitingForSupport == true }) {
                    Text("This server does not yet support device Rewinds. Saved locally.")
                } else if jobs.contains(where: { $0.phase == .failed }) {
                    Text("Cloud request failed. Remove the cloud copy before trying again.")
                } else if jobs.allSatisfy({ $0.phase == .done }) { Text("Audio synced") }
                else {
                    Text("Waiting for cloud processing or a connection")
                    ProgressView(value: Double(jobs.reduce(0) { $0 + $1.sent }), total: Double(jobs.reduce(0) { $0 + $1.count }))
                }
                if jobs.contains(where: { $0.active && $0.retryAt != nil }) {
                    Button("Retry") { library.retryCloud(record, purpose: .audio) }
                }
                if !jobs.allSatisfy({ $0.phase == .removing }) {
                    Button("Remove cloud copy", role: .destructive) { removing = .audio }
                }
            }.font(AppFont.meta).padding(AppSpace.s3).paperSurface()
        } else if !record.damaged {
            Button(name) { confirmingAudio = true }.buttonStyle(SecondaryButtonStyle()).disabled(saving)
        }
    }
}

struct OfflineRewindPage: View {
    @Environment(ListeningModel.self) private var listening
    @Environment(\.dismiss) private var dismiss
    @State private var selected: LocalRewind?
    var body: some View {
        ZStack {
            InstantBackground()
            VStack {
                BackHeader(title: String(localized: "Rewind"), onBack: { dismiss() })
                SyncedRewindHistoryButton().frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.horizontal, AppLayout.pageInset)
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: AppSpace.s3) {
                        if let notice = listening.notice { Text(notice) }
                        if listening.isListening {
                            if listening.isRecording { Button("Pause") { listening.pauseRecording() } }
                            else { Button("Resume") { listening.resume() }.disabled(listening.isStarting) }
                            Button("Stop Rewind") { listening.toggle() }.buttonStyle(PrimaryButtonStyle())
                        } else if listening.isStarting {
                            ProgressView("Starting…")
                        } else { Button("Start Rewind") { listening.openStartPage() }.buttonStyle(PrimaryButtonStyle()) }
                        DeviceRewindRows { selected = $0 }
                    }.padding(AppLayout.pageInset)
                }.refreshable { await listening.local.automatic.loadHistory() }
            }
            RewindStartHost()
        }.echoStopAlert().modifier(NoteHistoryLoader()).sheet(item: $selected) { DeviceRewindDetail(record: $0) }
    }
}
