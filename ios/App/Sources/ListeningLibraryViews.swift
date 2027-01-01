import SwiftUI
import InstantClient

struct EchoRecordingsLibrary: View {
    @Environment(ListeningModel.self) private var listening
    @Environment(AppModel.self) private var app
    @State private var selected: ListeningSegment?
    @State private var showDates = false
    @State private var visibleDate: String?
    @State private var targetDay: String?
    @State private var navigation = UUID()
    @ScaledMetric(relativeTo: .body) private var rowHeight: CGFloat = 166
    @ScaledMetric(relativeTo: .title2) private var headerHeight: CGFloat = 62
    private var timeline: EchoTimelineModel { listening.timeline }
    var body: some View {
        VStack(spacing: 0) {
            HStack(spacing: AppSpace.s3) {
                Button { showDates = true } label: {
                    HStack(spacing: AppSpace.s2) {
                        ImpoIcon("calendar").foregroundStyle(InstantStyle.icon)
                        Text(visibleDate.map { EchoDates.label($0) } ?? String(localized: "Your days, in echoes."))
                            .font(AppFont.navigationTitle).lineLimit(1).minimumScaleFactor(0.8)
                        ImpoIcon("chevron.down", size: 11).foregroundStyle(InstantStyle.icon)
                    }.frame(minHeight: 44)
                }.accessibilityLabel("Browse Rewind by date").accessibilityIdentifier("listening.by-date")
                Spacer(minLength: 0)
                if visibleDate != nil && visibleDate != timeline.days.first?.date || targetDay != nil {
                    Button("Latest") { jump(nil) }.font(AppFont.ui)
                        .accessibilityIdentifier("echo.latest").frame(minHeight: 44)
                }
            }.padding(.leading, AppSpace.s5).padding(.trailing, AppSpace.s2)
            if let stop = listening.plannedEndAt, listening.isListening {
                Text("Stops \(stop.formatted(date: .abbreviated, time: .shortened))")
                    .font(AppFont.meta).foregroundStyle(InstantStyle.muted).frame(maxWidth: .infinity, alignment: .leading).padding(.horizontal, AppLayout.pageInset).padding(.bottom, AppSpace.s2)
            }
            if let error = timeline.indexError {
                Button { Task { await timeline.refresh() } } label: {
                    ImpoLabel(error, icon: "arrow.clockwise").font(AppFont.meta).padding(.horizontal, AppLayout.pageInset).padding(.bottom, AppSpace.s2)
                }.accessibilityIdentifier("echo.retry-dates")
            }
            ZStack(alignment: .trailing) {
                EchoTimelineList(model: timeline, indexVersion: timeline.indexVersion, contentVersion: timeline.contentVersion,
                                 navigation: navigation, targetDay: targetDay, rowHeight: rowHeight, headerHeight: headerHeight,
                                 visibleDay: { visibleDate = $0 }, select: { selected = $0 })
                if !timeline.days.isEmpty {
                    EchoDateRail(days: timeline.calendar, visibleDate: visibleDate, jump: { jump($0) })
                } else if timeline.loadingIndex && !timeline.loaded {
                    // Only the first load shows a spinner; background refreshes after each
                    // Rewind sync keep the current content instead of flashing.
                    ProgressView("Loading your timeline…").frame(maxWidth: .infinity)
                } else if timeline.loaded || !app.useLiveBackend {
                    VStack(alignment: .leading, spacing: AppSpace.s4) {
                        ImpoIcon("rewind", size: 34).foregroundStyle(InstantStyle.accent)
                        Text("Your words, kept in order.").font(AppFont.h1)
                        Text(app.useLiveBackend ? String(localized: "Start Rewind to keep the conversations and little moments you want to return to.") : String(localized: "Sign in or connect your server in Settings to start Rewind."))
                            .font(AppFont.body).foregroundStyle(InstantStyle.muted)
                    }.padding(AppSpace.s5).frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
                        .allowsHitTesting(false).accessibilityIdentifier("listening.library-empty")
                }
            }
        }.foregroundStyle(InstantStyle.ink)
            .task { await timeline.refresh() }
            .fullScreenCover(item: $selected) { ListeningTranscriptDetail(segment: $0).swipeToDismiss() }
            .sheet(isPresented: $showDates) {
                EchoDateBrowser(days: timeline.calendar) { jump($0.isEmpty ? nil : $0) }.swipeToDismiss()
            }
    }
    private func jump(_ day: String?) {
        targetDay = day; visibleDate = day ?? timeline.days.first?.date; navigation = UUID()
    }
}

struct ListeningTranscriptDetail: View {
    let segment: ListeningSegment
    @Environment(ListeningModel.self) private var listening
    @Environment(\.dismiss) private var dismiss
    @State private var confirmingDelete = false
    private var current: ListeningSegment { listening.timeline.records[segment.id] ?? listening.history.first { $0.id == segment.id } ?? segment }
    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: AppSpace.s5) {
                    VStack(alignment: .leading, spacing: AppSpace.s1) {
                        Text(current.recordedAt.formatted(.dateTime.weekday(.wide).month(.wide).day()))
                            .font(AppFont.h1).accessibilityAddTraits(.isHeader)
                        ImpoLabel("\(current.recordedAt.formatted(date: .omitted, time: .shortened)) · \(current.durationLabel)", icon: "rewind")
                            .font(AppFont.body).foregroundStyle(InstantStyle.muted)
                    }
                    Rectangle().fill(InstantStyle.border).frame(height: 1).accessibilityHidden(true)
                    EchoLocationDetail(location: current.location)
                    if let count = current.segmentCount { Text("\(count) speech segments in this batch").font(AppFont.meta).foregroundStyle(InstantStyle.muted) }
                    Text(current.displayTranscript).lineSpacing(9).textSelection(.enabled)
                        .frame(maxWidth: .infinity, alignment: .leading)
                    if let error = listening.loadError { Text(error).font(AppFont.bodySmall).foregroundStyle(InstantStyle.accent) }
                }.padding(.horizontal, AppLayout.pageInset).padding(.vertical, AppSpace.s5)
            }.background(InstantStyle.paper).foregroundStyle(InstantStyle.ink).scrollIndicators(.hidden)
                .navigationTitle("Rewind").navigationBarTitleDisplayMode(.inline)
                .task(id: segment.id) { await listening.refreshRecording(segment.id) }
                .toolbar {
                    ToolbarItem(placement: .topBarLeading) { Button { dismiss() } label: { ImpoIcon("arrow-left", size: 19) }.accessibilityLabel("Back").accessibilityIdentifier("echo.detail-back") }
                    ToolbarItem(placement: .topBarTrailing) {
                        Button(role: .destructive) { confirmingDelete = true } label: { ImpoIcon("trash-2", size: 19) }
                            .accessibilityLabel("Delete Rewind").accessibilityIdentifier("listening.delete")
                    }
                }
                .confirmationDialog("Delete this Rewind and its transcript?", isPresented: $confirmingDelete, titleVisibility: .visible) {
                    Button("Delete Rewind", role: .destructive) {
                        Task { if await listening.delete(current) { dismiss() } }
                    }
                }
        }.tint(InstantStyle.forest)
    }
}

extension ListeningSegment {
    private var readableTranscript: String {
        let excluded = Set(speakerReview?.excludedUtteranceIds ?? [])
        guard !excluded.isEmpty else { return transcript }
        return (utterances ?? []).filter { !excluded.contains($0.id) }.map(\.text).joined(separator: "\n\n")
    }

    /// Transcribed with nothing said: hidden from Rewind lists.
    var isSilent: Bool { status == "transcribed" && readableTranscript.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }
    var recordedAt: Date { Self.parse(startedAt) ?? .distantPast }
    var durationLabel: String {
        let seconds = max(0, audioMilliseconds.map { $0 / 1000 } ?? Int((Self.parse(endedAt) ?? recordedAt).timeIntervalSince(recordedAt)))
        return seconds < 60 ? String(localized: "\(String(describing: seconds)) sec") : String(localized: "\(String(describing: seconds / 60)) min \(String(describing: seconds % 60)) sec")
    }
    var displayTranscript: String {
        let text = readableTranscript
        return status == "transcribed" ? (text.isEmpty ? String(localized: "No speech was detected.") : text)
            : status == "failed" ? String(localized: "Couldn't transcribe this Rewind") : status == "pending" ? String(localized: "Queued for transcription…") : String(localized: "Transcribing…")
    }
    static func parse(_ value: String) -> Date? {
        (try? Date.ISO8601FormatStyle(includingFractionalSeconds: true).parse(value))
            ?? (try? Date.ISO8601FormatStyle().parse(value))
    }
}
