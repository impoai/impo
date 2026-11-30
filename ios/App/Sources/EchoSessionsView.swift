import SwiftUI
import InstantClient

private struct EchoSelection: Identifiable { let id: String }

/// The Rewind tab: a toolbar, the Rewind mark and start action, then Rewinds grouped by day.
struct EchoSessionsLibrary<Lead: View>: View {
    @Environment(AppModel.self) private var app
    @Environment(ListeningModel.self) private var listening
    @Environment(\.primaryPageActive) private var pageActive
    @State private var selected: EchoSelection?
    @State private var showSync = false
    /// The start/stop action, owned by the tab.
    @ViewBuilder var lead: Lead
    private var model: EchoSessionsModel { listening.sessions }
    /// The Rewind recording now stays a local row; every other Rewind the server lists opens from its server row,
    /// including one whose last audio is still uploading.
    private var visibleSessions: [EchoSession] {
        let recording = Set(listening.localSessions.filter { $0.endedAt == nil }.map(\.id))
        return model.items.filter { $0.isVisibleRewind && !recording.contains($0.id) }
    }
    /// Rewinds this iPhone has not finished sending; local rows only for those the server does not list yet.
    private var uploading: Set<String> { Set(listening.localSessions.filter { $0.endedAt != nil }.map(\.id)) }
    private var localRows: [LocalEchoSession] {
        let listed = Set(model.items.map(\.id))
        return listening.localSessions.filter { $0.endedAt == nil || !listed.contains($0.id) }
    }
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
        if calendar.isDateInToday(date) { return "Today" }
        if calendar.isDateInYesterday(date) { return "Yesterday" }
        return date.formatted(.dateTime.weekday(.wide).month(.wide).day())
    }
    var body: some View {
        VStack(spacing: 0) {
            TopBar(title: "Rewind") {
                NotificationPermissionButton()
                CircleButton(symbol: "sliders-horizontal", label: "Rewind settings") { showSync = true }
                    .accessibilityIdentifier("echo.sync-options")
            }
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 0) {
                    VStack(alignment: .leading, spacing: AppSpace.s4) {
                        // The mark and the lede share one row; the toolbar already names the tab.
                        HStack(alignment: .center, spacing: AppSpace.s3) {
                            ImpoFeature.rewind.image.resizable().scaledToFit().frame(width: 38, height: 38).accessibilityHidden(true)
                            Text("Start a Rewind now. Return to the details later.").font(AppFont.body).foregroundStyle(InstantStyle.muted)
                                .fixedSize(horizontal: false, vertical: true)
                        }
                        lead
                    }.padding(.top, AppSpace.s3).padding(.bottom, AppSpace.s5)
                    if !localRows.isEmpty { SectionEyebrow(text: "On this device").padding(.top, AppSpace.s2).padding(.bottom, AppSpace.s1) }
                    ForEach(localRows) { session in
                        // A recording in progress opens its live note; audio still waiting to upload stays a local row.
                        Button { if session.endedAt == nil { selected = EchoSelection(id: session.id) } } label: {
                            row(icon: session.endedAt == nil ? "audio-lines" : "arrow.up.circle",
                                caption: [session.startedAt.formatted(date: .abbreviated, time: .shortened), RewindReading.duration(session.startedAt, session.endedAt)].compactMap { $0 }.joined(separator: " · "),
                                title: session.endedAt == nil ? "Rewind in progress" : (session.source == "Recovered" ? "Recovered Rewind" : "Saved Rewind"),
                                detail: session.endedAt == nil ? "Notes are written while Rewind is on. Open to follow along." : "Saved locally · waiting to sync",
                                chevron: session.endedAt == nil)
                        }.buttonStyle(RowPressStyle()).disabled(session.endedAt != nil).accessibilityIdentifier("echo.local.\(session.id)")
                    }
                    ForEach(days, id: \.sessions.first?.id) { day in
                        if !day.label.isEmpty { SectionEyebrow(text: day.label).padding(.top, AppSpace.s4).padding(.bottom, AppSpace.s1) }
                        // A day's Rewinds in one frosted card.
                        VStack(alignment: .leading, spacing: 0) {
                            ForEach(day.sessions) { session in
                                Button { selected = EchoSelection(id: session.id) } label: {
                                    row(icon: "book-open",
                                        caption: RewindReading.caption(session),
                                        title: session.title ?? "Rewind", usage: app.debugMode ? (session.transcriptionUsage?.displayText ?? "Transcription audio: unavailable for this Rewind.") : nil, detail: session.completionMessages.first ?? session.summary ?? (uploading.contains(session.id) ? "Sending the last audio…" : session.statusLabel), chevron: true)
                                }.buttonStyle(RowPressStyle()).accessibilityIdentifier("echo.session.\(session.id)")
                            }
                        }.padding(AppSpace.s1).paperSurface()
                    }
                    if visibleSessions.isEmpty && localRows.isEmpty && model.cursor == nil && !model.loading && model.error == nil {
                        VStack(alignment: .leading, spacing: AppSpace.s3) {
                            Text("A place for your conversations.").font(AppFont.h2)
                            Text("Start a Rewind. When it ends, find the summary, key points and full transcription here.")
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
                .refreshable { await listening.sync(); await model.refresh() }
        }.foregroundStyle(InstantStyle.ink)
            .primaryPageTask { if !model.loaded { await model.refresh() } }
            // Sessions starting, ending and summarizing arrive as `rewind` notices (contracts/sync.md).
            .syncs([SyncResource.rewind]) { await model.refresh() }
            .onChange(of: pageActive, initial: true) { _, _ in openRequestedNote() }
            .onChange(of: app.rewindNoteToOpen) { _, _ in openRequestedNote() }
            .fullScreenCover(item: $selected) { EchoNoteReader(model: listening.notes, id: $0.id).swipeToDismiss().primaryPagePresentation(fullScreen: true) }
            .sheet(isPresented: $showSync) { EchoSyncSettings().swipeToDismiss().primaryPagePresentation() }
    }

    private func openRequestedNote() {
        guard pageActive, app.rewindAvailable, let id = app.rewindNoteToOpen else { return }
        app.rewindNoteToOpen = nil
        guard id == listening.listeningSessionID?.uuidString.lowercased() else { return }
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
        if (missingBatchCount ?? 0) > 0 { messages.append("Some audio hasn't reached Impo. Sync this Rewind from the device that recorded it.") }
        else if sourceIncomplete { messages.append("Some audio couldn't be transcribed. This transcription is incomplete.") }
        if chaptersIncomplete == true { messages.append("Some chapters couldn't be completed. The available transcription is still shown.") }
        if speakers?.fallbackReason == "empty_second_pass" { messages.append("Speaker processing could not preserve all available speech. The original transcription is shown.") }
        return messages
    }
    var isVisibleRewind: Bool { status != "empty" || !completionMessages.isEmpty }
    var emptyTranscriptionText: String { sourceIncomplete || status == "failed" ? "No transcription is available yet." : "No speech was detected." }
    var statusLabel: String {
        if let message = completionMessages.first { return message }
        return switch status {
        case "recording": "Rewind is on · notes are written as you go"
        case "ended", "summarizing": "Preparing the summary…"
        case "empty": "No speech was detected."
        case "failed": "Summary couldn't be completed. Open to view the transcription."
        default: "Summary ready"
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
    var body: some View {
        Group {
            EchoCompletionNotices(session: session)
            if let sources = session.transcription ?? session.live?.transcription {
                if session.transcription == nil {
                    Text(session.status == "recording" ? "Transcription so far. It continues while Rewind is on." : "Transcription so far. The rest is still being processed.")
                        .font(AppFont.ui).foregroundStyle(InstantStyle.muted).padding(.bottom, AppSpace.s4).accessibilityIdentifier("echo.transcription.partial")
                }
                if sources.isEmpty { Text(session.sourceIncomplete || !session.isProcessing ? session.emptyTranscriptionText : "Nothing transcribed yet.").foregroundStyle(InstantStyle.muted) }
                ForEach(RewindReading.paragraphs(session)) { paragraph in
                    VStack(alignment: .leading, spacing: AppSpace.s2) {
                        if paragraph.showSpeaker { EchoSpeakerBadge(label: RewindReading.speaker(paragraph.source, session)) }
                        Text(paragraph.text).font(AppFont.body).lineSpacing(9).fixedSize(horizontal: false, vertical: true)
                    }.frame(maxWidth: .infinity, alignment: .leading).padding(.bottom, AppSpace.s5)
                        .accessibilityIdentifier("echo.transcription.\(paragraph.id)")
                }
            } else { Text(session.sourceIncomplete || !session.isProcessing ? session.emptyTranscriptionText : "The full transcription will appear here when processing finishes.").foregroundStyle(InstantStyle.muted) }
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
