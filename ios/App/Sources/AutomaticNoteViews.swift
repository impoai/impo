import SwiftUI
import InstantClient

struct AutomaticNotesSetting: View {
    @Environment(AppModel.self) private var app
    @Environment(ListeningModel.self) private var listening
    @State private var confirmationOwner: UUID?
    @State private var confirm = false
    @State private var disclose = false
    private var notes: RewindAutomatic { listening.local.automatic }

    var body: some View {
        if app.rewindAvailable && !app.familyOnly && notes.current {
            VStack(alignment: .leading, spacing: AppSpace.s2) {
                Text("Automatic notes").font(AppFont.rowTitle).accessibilityAddTraits(.isHeader)
                Text("For new recordings, including Apple Watch, Impo syncs text and times to your personal account for live and final AI summaries. Synced text and notes stay until you delete them. Audio sync is separate.")
                    .font(AppFont.bodySmall).fixedSize(horizontal: false, vertical: true)
                if notes.enabled || notes.enabling {
                    if notes.enabled {
                        Text("On for new recordings. Turning off stops unfinished notes and keeps synced history.")
                    } else {
                        Text("Waiting for confirmation. Recordings started now stay local.")
                    }
                    Button(notes.enabled ? String(localized: "Turn off automatic notes") : String(localized: "Cancel")) {
                        notes.disable()
                    }.buttonStyle(TextButtonStyle())
                } else if notes.disabling {
                    Text("Off here. Impo will finish turning it off when connected.")
                } else {
                    Text("Local only. You can start without sharing text.")
                    if notes.supported == true {
                        Button("Turn on automatic notes") {
                            if app.aiConsent == true { confirmationOwner = notes.generation; confirm = true } else { disclose = true }
                        }.buttonStyle(SecondaryButtonStyle()).accessibilityIdentifier("rewind.notes.enable")
                    }
                }
                if notes.supported == false {
                    Text("This server does not yet support device Rewinds. Saved locally.")
                } else if notes.failed || notes.offline || listening.networkPathAvailable == false || (notes.enabled && !notes.serverAI) {
                    Text("Cloud sync unavailable. Saved on this device.")
                }
                if notes.failed || notes.offline || notes.supported == false {
                    Button("Retry") { notes.retry() }.buttonStyle(TextButtonStyle())
                }
                if notes.deleting { Text("Cloud deletion pending") }
            }
            .font(AppFont.meta)
            .sheet(isPresented: $disclose) {
                AIDisclosurePrompt(onAllowed: { disclose = false }, onNotNow: { disclose = false })
            }
            .confirmationDialog("Turn on automatic notes?", isPresented: $confirm, titleVisibility: .visible) {
                Button("Turn on automatic notes") {
                    guard confirmationOwner == notes.generation, app.rewindAvailable, !app.familyOnly, app.aiConsent == true else { return }
                    notes.enable()
                }
                Button("Keep local only", role: .cancel) {}
            } message: {
                Text("Sync future transcripts and times for AI summaries across your devices? Turn this off anytime in Rewind settings. Earlier recordings stay as they are.")
            }
            .id(notes.generation)
        }
    }
}

struct TranscriptLink<Destination: View>: View {
    @ViewBuilder let destination: () -> Destination

    var body: some View {
        NavigationLink(destination: destination) {
            ListRowLabel(icon: "file-text", title: String(localized: "Transcript"))
        }.buttonStyle(RowPressStyle()).paperSurface().accessibilityIdentifier("rewind.transcript.open")
    }
}

extension DeviceNote {
    var statusLabel: String {
        switch status {
        case "summarized": String(localized: "Summary ready")
        case "failed": String(localized: "Couldn’t finish the summary.")
        case "empty": String(localized: "No speech detected")
        case "stopped": String(localized: "Automatic sync stopped")
        case "ended": String(localized: "Waiting for the remaining transcript")
        case "summarizing": String(localized: "Preparing the summary…")
        default: String(localized: "Live notes")
        }
    }

    var dateLabel: String {
        ListeningSegment.parse(startedAt)?.formatted(date: .abbreviated, time: .shortened) ?? startedAt
    }
}

struct NoteSummary: View {
    let note: DeviceNote
    var showStatus = true

    var body: some View {
        if let text = note.summary, text.contains(where: { !$0.isWhitespace }) {
            Text(text).font(AppFont.body).textSelection(.enabled)
                .frame(maxWidth: .infinity, alignment: .leading).padding(AppSpace.s4).paperSurface()
        }
        if showStatus { Text(note.statusLabel).font(AppFont.meta).foregroundStyle(InstantStyle.muted) }
        if note.transcriptionIncomplete {
            Text("Some speech is missing from the synced transcript.").font(AppFont.meta).foregroundStyle(InstantStyle.attention)
        }
    }
}

struct AutomaticSummary: View {
    @Environment(\.scenePhase) private var phase
    @Environment(ListeningModel.self) private var listening
    let record: LocalRewind
    private var notes: RewindAutomatic { listening.local.automatic }
    @State private var refreshFailed = false
    private var stopped: Bool { notes.captureGrant != record.header.noteGrant && !record.delivery.ended }
    private var polling: Bool {
        phase == .active && record.delivery.registered && !notes.removed(record.id) && !stopped &&
            notes.supported == true && !record.delivery.blocked
    }

    var body: some View {
        VStack(alignment: .leading, spacing: AppSpace.s2) {
            if let note = record.delivery.note {
                NoteSummary(note: note, showStatus: !notes.removed(record.id) && (!stopped || note.finished))
            }
            if notes.removed(record.id) {
                Text(notes.deleting ? String(localized: "Cloud deletion pending") : String(localized: "Cloud note removed"))
            } else if record.delivery.note?.finished != true {
                if stopped {
                    Text("Automatic sync stopped")
                } else if record.delivery.blocked {
                    Text("Sync stopped. Your recording is safe on this device.")
                } else if notes.supported == false {
                    Text("This server does not yet support device Rewinds. Saved locally.")
                } else if refreshFailed || notes.offline || !notes.serverAI || listening.networkPathAvailable == false || record.delivery.retry.next != nil {
                    Text("Cloud sync unavailable. Saved on this device.")
                    Button("Retry") { notes.retry(record) }.buttonStyle(TextButtonStyle())
                } else if record.damaged {
                    Text(record.status)
                } else if let unavailable = record.unavailable {
                    Text(unavailable.label)
                } else if record.failed {
                    Text("Couldn’t transcribe some audio. Retry on this device.")
                } else if record.pending || record.recognizing != nil {
                    Text("Transcribing on this device…")
                } else if record.header.watch && record.header.end != nil && !record.header.received {
                    Text("Waiting for Apple Watch")
                } else if record.delivery.note == nil {
                    Text(record.delivery.ended ? String(localized: "Preparing the summary…") : String(localized: "Waiting for transcription"))
                }
            }
        }
        .font(AppFont.bodySmall)
        .task(id: polling) {
            guard polling else { return }
            await notes.follow(record.id) { note in refreshFailed = note == nil }
        }
    }
}

struct DeleteCloudNote: View {
    let id: String
    let notes: RewindAutomatic
    @State private var confirming = false
    @State private var owner: UUID?
    @State private var failed = false
    var body: some View {
        if notes.current && !notes.removed(id) {
            if failed { Text("Couldn’t save this Rewind. Check iPhone storage.").foregroundStyle(InstantStyle.destructive) }
            Button("Delete cloud note", role: .destructive) { owner = notes.generation; confirming = true }
                .confirmationDialog("Delete cloud note?", isPresented: $confirming, titleVisibility: .visible) {
                    Button("Delete cloud note", role: .destructive) {
                        guard owner == notes.generation else { return }
                        do { try notes.remove(id) } catch { failed = true }
                    }
                    Button("Cancel", role: .cancel) {}
                } message: {
                    Text("Remove the synced transcript and summary from your account. Local files and synced audio stay unchanged.")
                }
        }
    }
}
