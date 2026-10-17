import SwiftUI
import InstantClient

private struct EchoSelection: Identifiable { let id: String }

/// The Rewind tab: a toolbar, the Rewind mark and start action, then Rewinds grouped by day.
struct EchoSessionsLibrary<Lead: View>: View {
    @Environment(ListeningModel.self) private var listening
    @Environment(\.scenePhase) private var scenePhase
    @State private var selected: EchoSelection?
    @State private var showSync = false
    /// The start/stop action, owned by the tab.
    @ViewBuilder var lead: Lead
    private var model: EchoSessionsModel { listening.sessions }
    private var localIDs: Set<String> { Set(listening.localSessions.map(\.id)) }
    private var visibleSessions: [EchoSession] {
        model.items.filter { $0.status != "empty" && !localIDs.contains($0.id) }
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
                        ImpoFeature.rewind.image.resizable().scaledToFit().frame(width: 38, height: 38).accessibilityHidden(true)
                        Text("Start a Rewind now. Return to the details later.").font(AppFont.body).foregroundStyle(InstantStyle.muted)
                            .fixedSize(horizontal: false, vertical: true)
                        lead
                    }.padding(.top, AppSpace.s3).padding(.bottom, AppSpace.s5)
                    if !listening.localSessions.isEmpty { SectionEyebrow(text: "On this iPhone").padding(.top, AppSpace.s2).padding(.bottom, AppSpace.s1) }
                    ForEach(listening.localSessions) { session in
                        // A recording in progress opens its live note; audio still waiting to upload stays a local row.
                        Button { if session.endedAt == nil { selected = EchoSelection(id: session.id) } } label: {
                            row(icon: session.endedAt == nil ? "audio-lines" : "arrow.up.circle",
                                caption: session.startedAt.formatted(date: .abbreviated, time: .shortened),
                                title: session.endedAt == nil ? "Rewind on \(session.source)" : (session.source == "Recovered" ? "Recovered Rewind" : "Rewind from \(session.source)"),
                                detail: session.endedAt == nil ? "Notes are written while Rewind is on. Open to follow along." : "Saved locally · waiting to sync",
                                chevron: session.endedAt == nil)
                        }.buttonStyle(RowPressStyle()).disabled(session.endedAt != nil).accessibilityIdentifier("echo.local.\(session.id)")
                    }
                    ForEach(Array(days.enumerated()), id: \.offset) { _, day in
                        if !day.label.isEmpty { SectionEyebrow(text: day.label).padding(.top, AppSpace.s4).padding(.bottom, AppSpace.s1) }
                        ForEach(day.sessions) { session in
                            Button { selected = EchoSelection(id: session.id) } label: {
                                row(icon: "book-open",
                                    caption: ListeningSegment.parse(session.startedAt)?.formatted(date: .omitted, time: .shortened) ?? session.startedAt,
                                    title: session.title ?? "Rewind", detail: session.summary ?? session.statusLabel, chevron: true)
                            }.buttonStyle(RowPressStyle()).accessibilityIdentifier("echo.session.\(session.id)")
                        }
                    }
                    if visibleSessions.isEmpty && listening.localSessions.isEmpty && model.cursor == nil && !model.loading && model.error == nil {
                        VStack(alignment: .leading, spacing: AppSpace.s3) {
                            Text("A place for your conversations.").font(AppFont.h2)
                            Text("Start a Rewind on your iPhone or Apple Watch. When it ends, find the summary, key points and full transcription here.")
                                .font(AppFont.body).foregroundStyle(InstantStyle.muted)
                        }.padding(.vertical, AppSpace.s6).accessibilityIdentifier("echo.sessions-empty")
                    }
                    if model.loading { ProgressView("Loading Rewinds…").font(AppFont.ui).foregroundStyle(InstantStyle.muted).frame(maxWidth: .infinity).padding(.vertical, AppSpace.s5) }
                    if let error = model.error { Text(error).font(AppFont.ui).foregroundStyle(InstantStyle.muted).padding(.vertical, AppSpace.s4) }
                    if model.cursor != nil {
                        Button("Earlier Rewinds") { Task { await model.refresh(more: true) } }.buttonStyle(TextButtonStyle()).padding(.top, AppSpace.s4)
                    }
                }.padding(.horizontal, AppLayout.pageInset).padding(.bottom, AppSpace.s6)
            }.scrollIndicators(.hidden)
                .accessibilityIdentifier("echo.sessions")
                .refreshable { await listening.sync(); await model.refresh() }
        }.background(InstantStyle.paper).foregroundStyle(InstantStyle.ink)
            .task(id: scenePhase) {
                guard scenePhase == .active else { return }
                repeat {
                    await model.refresh()
                    try? await Task.sleep(for: .seconds(30))
                } while !Task.isCancelled
            }
            .fullScreenCover(item: $selected) { EchoNoteReader(model: listening.notes, id: $0.id).swipeToDismiss() }
            .sheet(isPresented: $showSync) { EchoSyncSettings().swipeToDismiss() }
    }

    private func row(icon: String, caption: String, title: String, detail: String, chevron: Bool) -> some View {
        HStack(alignment: .top, spacing: AppSpace.s3) {
            ImpoIcon(icon, size: 19).frame(width: 24, height: 22).foregroundStyle(InstantStyle.icon).accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 3) {
                Text(title).font(AppFont.rowTitle).foregroundStyle(InstantStyle.ink).fixedSize(horizontal: false, vertical: true)
                Text(caption).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                Text(detail).font(AppFont.meta).foregroundStyle(InstantStyle.muted).lineLimit(3).fixedSize(horizontal: false, vertical: true)
            }.frame(maxWidth: .infinity, alignment: .leading)
            if chevron { ImpoIcon("chevron.right", size: 14).foregroundStyle(InstantStyle.icon).padding(.top, 3).accessibilityHidden(true) }
        }
        .multilineTextAlignment(.leading)
        .padding(.vertical, AppSpace.s3).padding(.horizontal, AppSpace.s1).frame(minHeight: 56).contentShape(Rectangle())
    }
}

extension EchoSession {
    var statusLabel: String {
        switch status {
        case "recording": "Rewind is on · notes are written as you go"
        case "ended", "summarizing": "Preparing the summary…"
        case "empty": "No speech was detected."
        case "failed": "Summary couldn't be completed. Open to view the transcription."
        default: "Summary and transcription ready"
        }
    }
}

/// The existing Rewind timeline typography and spacing, with unabridged text in reading order.
struct EchoTranscription: View {
    let session: EchoSession
    var body: some View {
        LazyVStack(alignment: .leading, spacing: 0) {
            if let sources = session.transcription ?? session.live?.transcription {
                if session.transcription == nil {
                    Text(session.status == "recording" ? "Transcription so far. It continues while Rewind is on." : "Transcription so far. The rest is still being processed.")
                        .font(AppFont.ui).foregroundStyle(InstantStyle.muted).padding(.bottom, AppSpace.s4).accessibilityIdentifier("echo.transcription.partial")
                }
                if session.transcriptionIncomplete == true {
                    Text("Some audio couldn't be transcribed. This transcription is incomplete.").font(AppFont.ui).foregroundStyle(InstantStyle.attention).padding(.bottom, AppSpace.s4)
                }
                if sources.isEmpty { Text(session.transcription == nil ? "Nothing transcribed yet." : session.transcriptionIncomplete == true ? "No transcription is available yet." : "No speech was detected.").foregroundStyle(InstantStyle.muted) }
                ForEach(sources) { source in
                    VStack(alignment: .leading, spacing: AppSpace.s2) {
                        ViewThatFits(in: .horizontal) {
                            HStack(alignment: .firstTextBaseline, spacing: AppSpace.s3) {
                                speaker(source)
                                timestamp(source)
                            }.fixedSize(horizontal: true, vertical: false)
                            VStack(alignment: .leading, spacing: AppSpace.s1) { speaker(source); timestamp(source) }
                        }
                        Text(source.text).font(AppFont.body).lineSpacing(9).fixedSize(horizontal: false, vertical: true)
                    }.frame(maxWidth: .infinity, alignment: .leading).padding(.bottom, AppSpace.s5)
                        .accessibilityIdentifier("echo.transcription.\(source.id)")
                }
            } else { Text("The full transcription will appear here when processing finishes.").foregroundStyle(InstantStyle.muted) }
        }.textSelection(.enabled).accessibilityIdentifier("echo.transcription")
    }
    private func speaker(_ source: EchoNoteSource) -> some View {
        EchoSpeakerBadge(label: speakerLabel(source))
    }
    private func timestamp(_ source: EchoNoteSource) -> some View {
        let start = ListeningSegment.parse(session.startedAt) ?? .distantPast
        let date = ListeningSegment.parse(source.startedAt) ?? start
        let seconds = max(0, Int(date.timeIntervalSince(start)))
        return Text(String(format: "%02d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60))
            .font(AppFont.meta).monospacedDigit().foregroundStyle(InstantStyle.muted)
    }
    private func speakerLabel(_ source: EchoNoteSource) -> String {
        if let name = source.speakerName { return name }
        if source.isSelf { return "You" }
        guard session.speakers?.status == "done", let speaker = source.speaker, speaker != "S?" else { return "Unknown speaker" }
        if speaker.hasPrefix("S"), Int(speaker.dropFirst()) != nil { return EchoSpeakerDisplay.placeholder(speaker) }
        if let number = Int(speaker.split(separator: ":").last ?? "") { return "Speaker \(number + 1)" }
        return "Speaker \(speaker)"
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
