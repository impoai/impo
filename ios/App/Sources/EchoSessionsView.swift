import SwiftUI
import InstantClient

private struct EchoSelection: Identifiable { let id: String }

/// The Rewind tab: a toolbar, the Rewind mark and start action, then Rewinds grouped by day.
struct EchoSessionsLibrary<Lead: View>: View {
    @Environment(AppModel.self) private var app
    @Environment(ListeningModel.self) private var listening
    @Environment(\.primaryPageActive) private var pageActive
    @State private var selected: EchoSelection?
    @State private var selectedDevice: LocalRewind?
    @State private var deletingLocal: LocalEchoSession?
    @State private var showSettings = false
    /// The start/stop action, owned by the tab.
    @ViewBuilder var lead: Lead
    private var model: EchoSessionsModel { listening.sessions }
    /// The Rewind recording now stays a local row; every other Rewind the server lists opens from its server row,
    /// including one whose last audio is still uploading.
    private var visibleSessions: [EchoSession] {
        let recording = Set(listening.localSessions.map(\.id))
        return model.items.filter { $0.isVisibleRewind && !recording.contains($0.id) }
    }
    private var localRows: [LocalEchoSession] { listening.localSessions }
    /// Consecutive Rewinds of one calendar day share an eyebrow; order is unchanged.
    private var days: [(label: String, sessions: [EchoSession])] {
        var result: [(label: String, sessions: [EchoSession])] = []
        for session in visibleSessions {
            let label = ListeningSegment.parse(session.startedAt).map(Self.dayLabel) ?? ""
            if let last = result.last, last.label == label { result[result.count - 1].sessions.append(session) }
            else { result.append((label, [session])) }
        }
        return result
    }
    static func dayLabel(_ date: Date) -> String {
        let calendar = Calendar.current
        if calendar.isDateInToday(date) { return String(localized: "Today") }
        if calendar.isDateInYesterday(date) { return String(localized: "Yesterday") }
        return date.formatted(.dateTime.weekday(.wide).month(.wide).day())
    }
    var body: some View {
        VStack(spacing: 0) {
            if app.rewindAvailable {
                HStack {
                    SyncedRewindHistoryButton()
                    Spacer()
                    CircleButton(symbol: "sliders-horizontal", label: String(localized: "Rewind settings")) { showSettings = true }
                        .accessibilityIdentifier("rewind.settings")
                }.padding(.horizontal, AppLayout.pageInset)
            }
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 0) {
                    VStack(alignment: .leading, spacing: AppSpace.s4) {
                        if app.rewindAvailable, !listening.isListening {
                            HStack(alignment: .center, spacing: AppSpace.s3) {
                                ImpoFeature.rewind.image.resizable().scaledToFit().frame(width: 38, height: 38).accessibilityHidden(true)
                                Text("Start a Rewind now. Return to the details later.").font(AppFont.body).foregroundStyle(InstantStyle.muted)
                                    .fixedSize(horizontal: false, vertical: true)
                            }
                        }
                        lead
                    }.padding(.top, AppSpace.s3).padding(.bottom, AppSpace.s5)
                    if app.rewindAvailable {
                        DeviceRewindRows { selectedDevice = $0 }
                    }
                    if !localRows.isEmpty || !visibleSessions.isEmpty || model.error != nil || model.cursor != nil {
                        Text("Earlier Rewinds").font(AppFont.h2).accessibilityAddTraits(.isHeader)
                            .padding(.top, AppSpace.s5).padding(.bottom, AppSpace.s2)
                    }
                    ForEach(localRows) { session in
                        if session.endedAt == nil, session.isRegistered {
                            Button { selected = EchoSelection(id: session.id) } label: {
                                localRow(session, detail: listening.activeSyncStatus ?? String(localized: "Notes are written while Rewind is on. Open to follow along."))
                            }.buttonStyle(RowPressStyle()).accessibilityIdentifier("echo.local.\(session.id)")
                        } else {
                            HStack {
                                localRow(session, detail: session.delivery?.state == .unavailable ? RewindCopy.queuedUnavailable : RewindCopy.queuedToSync)
                                    .accessibilityIdentifier("echo.local.\(session.id)")
                                if session.delivery?.state == .unavailable {
                                    Button("Retry") { listening.retryUnavailableRewind(session.id) }
                                        .buttonStyle(TextButtonStyle()).accessibilityIdentifier("echo.local.retry")
                                    Button("Delete", role: .destructive) { deletingLocal = session }
                                        .buttonStyle(TextButtonStyle())
                                }
                            }
                        }
                    }
                    ForEach(days, id: \.sessions.first?.id) { day in
                        if !day.label.isEmpty { SectionEyebrow(text: day.label).padding(.top, AppSpace.s4).padding(.bottom, AppSpace.s1) }
                        // A day's Rewinds in one frosted card.
                        VStack(alignment: .leading, spacing: 0) {
                            ForEach(day.sessions) { session in
                                Button { selected = EchoSelection(id: session.id) } label: {
                                    row(icon: "book-open",
                                        caption: RewindReading.caption(session),
                                        title: session.title ?? String(localized: "Rewind"), usage: app.debugMode ? (session.transcriptionUsage?.displayText ?? String(localized: "Transcription audio: unavailable for this Rewind.")) : nil, detail: session.completionMessages.first ?? (listening.endingSessionID == session.id ? String(localized: "Sending the last audio…") : session.statusLabel), chevron: true)
                                }.buttonStyle(RowPressStyle()).accessibilityIdentifier("echo.session.\(session.id)")
                            }
                        }.padding(AppSpace.s1).paperSurface()
                    }
                    if listening.local.loaded && listening.local.records.isEmpty && listening.local.automatic.history.isEmpty && !listening.local.automatic.loading && visibleSessions.isEmpty && localRows.isEmpty && model.cursor == nil && !model.loading && model.error == nil {
                        VStack(alignment: .leading, spacing: AppSpace.s3) {
                            Text("A place for your conversations.").font(AppFont.h2)
                            Text("Audio and transcripts are saved on this device.")
                                .font(AppFont.body).foregroundStyle(InstantStyle.muted)
                        }.padding(.vertical, AppSpace.s6).accessibilityIdentifier("echo.sessions-empty")
                    }
                    // A background refresh (a `rewind` notice, a finished sync) keeps the list as it is.
                    if model.loading && (visibleSessions.isEmpty || model.loadingMore) { ProgressView("Loading Rewinds…").font(AppFont.ui).foregroundStyle(InstantStyle.muted).frame(maxWidth: .infinity).padding(.vertical, AppSpace.s5) }
                    if let error = model.error { Text(error).font(AppFont.ui).foregroundStyle(InstantStyle.muted).padding(.vertical, AppSpace.s4) }
                    if model.cursor != nil {
                        Button("Earlier Rewinds") { Task { await model.refresh(more: true) } }.buttonStyle(TextButtonStyle()).padding(.top, AppSpace.s4)
                    }
                }.padding(.horizontal, AppLayout.pageInset).padding(.bottom, AppSpace.s6)
            }.scrollIndicators(.hidden)
                .overlay(alignment: .top) { ScrollTopFade() }
                .accessibilityIdentifier("echo.sessions")
                .refreshable {
                    await listening.local.automatic.loadHistory()
                    await model.refresh()
                }
        }.foregroundStyle(InstantStyle.ink)
            .modifier(NoteHistoryLoader())
            .primaryPageTask { if !model.loaded { await model.refresh() } }
            // Sessions starting, ending and summarizing arrive as `rewind` notices (contracts/sync.md).
            .syncs([SyncResource.rewind]) { await model.refresh() }
            .onChange(of: pageActive, initial: true) { _, _ in openRequestedNote() }
            .onChange(of: app.rewindNoteToOpen) { _, _ in openRequestedNote() }
            .confirmationDialog("Delete this Rewind from this device?", isPresented: Binding(
                get: { deletingLocal != nil }, set: { if !$0 { deletingLocal = nil } }
            ), titleVisibility: .visible) {
                if let deletingLocal {
                    Button("Delete", role: .destructive) { listening.deleteUnavailableRewind(deletingLocal.id) }
                }
            } message: {
                Text("This permanently deletes the audio saved on this device.")
            }
            .sheet(isPresented: $showSettings) {
                SettingsPage(title: String(localized: "Rewind settings")) {
                    PanelScroll { RewindAudioSetting() }
                }.swipeToDismiss().primaryPagePresentation()
            }
            .sheet(item: $selectedDevice) { DeviceRewindDetail(record: $0) }
            .fullScreenCover(item: $selected) { EchoNoteReader(model: listening.notes, id: $0.id).swipeToDismiss().primaryPagePresentation(fullScreen: true) }
    }

    private func localRow(_ session: LocalEchoSession, detail: String) -> some View {
        row(icon: "audio-lines",
            caption: [session.startedAt.formatted(date: .abbreviated, time: .shortened), RewindReading.duration(session.startedAt, session.endedAt)].compactMap { $0 }.joined(separator: " · "),
            title: session.id == listening.listeningSessionID?.uuidString.lowercased() ? listening.microphone.label : String(localized: "Rewind"),
            detail: detail, chevron: session.endedAt == nil && session.isRegistered)
    }

    private func openRequestedNote() {
        guard pageActive, let id = app.rewindNoteToOpen,
              app.rewindAvailable || listening.activeRewind?.ownerID == app.activeOwnerID else { return }
        app.rewindNoteToOpen = nil
        if let local = listening.local.entry(id), app.rewindAvailable { selectedDevice = local; return }
        guard listening.localSessions.contains(where: { $0.id == id && $0.endedAt == nil && $0.isRegistered }) else { return }
        selected = EchoSelection(id: id)
    }

    private func row(icon: String, caption: String, title: String, usage: String? = nil, detail: String, chevron: Bool) -> some View {
        HStack(alignment: .top, spacing: AppSpace.s3) {
            ImpoIcon(icon, size: 19).frame(width: 24, height: 22).foregroundStyle(InstantStyle.icon).accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 3) {
                Text(title).font(AppFont.rowTitle).foregroundStyle(InstantStyle.ink).fixedSize(horizontal: false, vertical: true)
                Text(caption).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                if let usage { Text(usage).font(AppFont.meta).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true) }
                Text(detail).font(AppFont.meta).foregroundStyle(InstantStyle.muted).lineLimit(3).fixedSize(horizontal: false, vertical: true)
            }.frame(maxWidth: .infinity, alignment: .leading)
            if chevron { ImpoIcon("chevron.right", size: 14).foregroundStyle(InstantStyle.icon).padding(.top, 3).accessibilityHidden(true) }
        }
        .multilineTextAlignment(.leading)
        .padding(.vertical, AppSpace.s3).padding(.horizontal, AppSpace.s1).frame(minHeight: 56).contentShape(Rectangle())
    }
}

extension EchoSession {
    var sourceIncomplete: Bool { transcriptionIncomplete == true || (missingBatchCount ?? 0) > 0 }
    var completionMessages: [String] {
        var messages: [String] = []
        if (missingBatchCount ?? 0) > 0 { messages.append(String(localized: "Some audio didn't reach Impo and wasn't saved.")) }
        else if sourceIncomplete { messages.append(String(localized: "Some audio couldn't be transcribed. This transcription is incomplete.")) }
        if chaptersIncomplete == true { messages.append(String(localized: "Some chapters couldn't be completed. The available transcription is still shown.")) }
        return messages
    }
    var isVisibleRewind: Bool {
        status != "empty" || !completionMessages.isEmpty || noteId != nil || summary?.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty == false
    }
    var emptyTranscriptionText: String { sourceIncomplete || status == "failed" ? String(localized: "No transcription is available yet.") : String(localized: "No speech was detected.") }
    var statusLabel: String {
        if let message = completionMessages.first { return message }
        return switch status {
        case "recording": String(localized: "Rewind is on · notes are written as you go")
        case "ended", "summarizing": String(localized: "Preparing the summary…")
        case "empty": String(localized: "No speech was detected.")
        case "failed": String(localized: "Summary couldn't be completed. Open to view the transcription.")
        default: String(localized: "Summary ready")
        }
    }
}

struct EchoCompletionNotices: View {
    let session: EchoSession
    var body: some View {
        ForEach(session.completionMessages, id: \.self) { message in
            Text(message).font(AppFont.ui).foregroundStyle(InstantStyle.attention).fixedSize(horizontal: false, vertical: true)
        }
    }
}

/// The existing Rewind timeline typography and spacing, with unabridged text in reading order.
/// Rows of the reader's lazy stack: readable paragraphs with speaker changes.
struct EchoTranscription: View {
    let session: EchoSession
    var paragraphs: [RewindParagraph]? = nil
    var player: RewindAudioPlayer? = nil
    var audible = false
    var body: some View {
        Group {
            EchoCompletionNotices(session: session)
            if let sources = session.transcription ?? session.live?.transcription {
                if session.transcription == nil {
                    Text(session.status == "recording" ? String(localized: "Transcription so far. It continues while Rewind is on.") : String(localized: "Transcription so far. The rest is still being processed."))
                        .font(AppFont.ui).foregroundStyle(InstantStyle.muted).padding(.bottom, AppSpace.s4).accessibilityIdentifier("echo.transcription.partial")
                }
                if sources.isEmpty { Text(session.sourceIncomplete || !session.isProcessing ? session.emptyTranscriptionText : String(localized: "Nothing transcribed yet.")).foregroundStyle(InstantStyle.muted) }
                ForEach(paragraphs ?? RewindReading.paragraphs(session)) { paragraph in
                    RewindParagraphRow(paragraph: paragraph, speaker: paragraph.showSpeaker ? RewindReading.speaker(paragraph.source, session) : nil,
                                       player: player, audible: audible)
                }
            } else { Text(session.sourceIncomplete || !session.isProcessing ? session.emptyTranscriptionText : String(localized: "The full transcription will appear here when processing finishes.")).foregroundStyle(InstantStyle.muted) }
        }.textSelection(.enabled)
    }

}

struct EchoTimedText: View {
    let date: Date
    let caption: String
    let text: String
    var lineLimit: Int? = nil
    var body: some View {
        VStack(alignment: .leading, spacing: AppSpace.s2) {
            ViewThatFits(in: .horizontal) {
                HStack(alignment: .firstTextBaseline, spacing: AppSpace.s2) {
                    timestamp
                    speaker
                }.fixedSize(horizontal: true, vertical: false)
                VStack(alignment: .leading, spacing: AppSpace.s1) {
                    timestamp
                    speaker
                }
            }
            Text(text).font(AppFont.body).lineLimit(lineLimit).fixedSize(horizontal: false, vertical: true)
        }.frame(maxWidth: .infinity, alignment: .leading)
    }
    private var timestamp: some View {
        Text(date.formatted(date: .omitted, time: .standard)).font(AppFont.meta.weight(.semibold)).monospacedDigit()
    }
    private var speaker: some View { Text(caption).font(AppFont.meta).foregroundStyle(InstantStyle.muted) }
}
