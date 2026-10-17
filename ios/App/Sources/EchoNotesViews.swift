import SwiftUI
import InstantClient

private struct NoteSelection: Identifiable { let id: String }
struct EchoNotesLibrary: View {
    let model: EchoNotesModel
    @State private var selected: NoteSelection?
    @State private var nearEnd = false
    @Environment(\.scenePhase) private var scenePhase
    var body: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 0) {
                if let error = model.error {
                    Text(error).foregroundStyle(InstantStyle.muted)
                    Button("Try again") { Task { await model.refresh() } }.frame(minHeight: 44)
                }
                if model.loading && model.notes.isEmpty { ProgressView("Loading notes…") }
                else if model.notes.isEmpty && model.error == nil {
                    Text("No notes yet.").foregroundStyle(InstantStyle.muted).accessibilityIdentifier("echo.notes-empty")
                }
                ForEach(model.notes) { note in
                    Button { selected = NoteSelection(id: note.id) } label: {
                        VStack(alignment: .leading, spacing: AppSpace.s2) {
                            Text(noteDate(note.startedAt)).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                            Text(note.title).font(AppFont.h2.weight(.semibold)).foregroundStyle(InstantStyle.ink)
                            if let summary = note.summary { Text(summary).font(AppFont.body).foregroundStyle(InstantStyle.muted).lineLimit(3) }
                        }.frame(maxWidth: .infinity, alignment: .leading).padding(.vertical, AppSpace.s5).contentShape(Rectangle())
                    }.buttonStyle(.plain).accessibilityIdentifier("echo.note.\(note.id)")
                    Divider()
                }
                if model.hasMore {
                    if let error = model.moreError {
                        Text(error).foregroundStyle(InstantStyle.muted)
                        Button("Try again") { Task { await model.refresh(more: true) } }
                            .frame(minHeight: 44).accessibilityIdentifier("echo.notes-retry")
                    } else if model.loading {
                        ProgressView("Loading earlier notes…").padding(.vertical, AppSpace.s5)
                    }
                }
            }.padding(AppSpace.s5)
        }.background(InstantStyle.paper).foregroundStyle(InstantStyle.ink)
            .accessibilityIdentifier("echo.notes")
            .onScrollGeometryChange(for: Bool.self) { geometry in
                geometry.contentOffset.y + geometry.containerSize.height >= geometry.contentSize.height - geometry.contentInsets.bottom - 300
            } action: { _, value in nearEnd = value }
            .onChange(of: nearEnd) { _, _ in loadNextPageIfNeeded() }
            .onChange(of: model.cursor) { _, _ in loadNextPageIfNeeded() }
            .refreshable { await model.refresh() }
            .task(id: scenePhase) { if scenePhase == .active { await model.refresh() } }
            .fullScreenCover(item: $selected, onDismiss: { Task { await model.refresh() } }) { selection in
                EchoNoteReader(model: model, id: selection.id).swipeToDismiss()
            }
    }
    private func loadNextPageIfNeeded() {
        guard scenePhase == .active, nearEnd, selected == nil else { return }
        // Scrolling away must not cancel and restart the same page in flight.
        Task { await model.loadMoreIfNeeded() }
    }
}

private struct SourceSelection: Identifiable { let id: String }

/// A Note reads like a meeting summary: overview, highlights, then bullets by topic.
/// Citations are small numbered markers after each bullet; one opens its source in place.
struct EchoNoteReader: View {
    let model: EchoNotesModel
    let id: String
    @Environment(AppModel.self) private var app
    @Environment(ConversationsModel.self) private var tasks
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var scenePhase
    @State private var selectedSource: SourceSelection?
    @State private var recording: ListeningSegment?
    @State private var sourceError: String?
    @State private var questions = EchoQuestionsModel()
    @State private var focused = false
    @State private var voice = VoiceInput()
    @State private var conversation: SourceSelection?
    @State private var conversationTitle = ""
    var body: some View {
        // Keep the composer outside the navigation viewport so every reader can scroll fully above it.
        VStack(spacing: 0) {
            NavigationStack {
                ScrollView {
                    VStack(alignment: .leading, spacing: AppSpace.s6) {
                        if model.loadingDetail { ProgressView("Loading Rewind…") }
                        if let error = model.detailError {
                            Text(error).foregroundStyle(InstantStyle.muted)
                            Button("Try again") { Task { await model.open(id) } }
                        }
                        EchoPeopleView(model: model)
                        if let note = model.selected, note.id == id {
                            NoteHeading(title: note.title, startedAt: note.startedAt, endedAt: note.endedAt)
                            if let document = note.document {
                                let citations = NoteCitations(document: document, speakers: (model.selectedSession?.speakerLabels?.items ?? []).compactMap { $0.displayName ?? $0.name })
                                VStack(alignment: .leading, spacing: AppSpace.s3) {
                                    ForEach(Array(document.overview.enumerated()), id: \.offset) { _, paragraph in
                                        citations.text(paragraph.text, lead: nil, sourceIds: paragraph.sourceIds).font(AppFont.body).lineSpacing(9)
                                    }
                                }
                                if !document.highlightItems.isEmpty {
                                    VStack(alignment: .leading, spacing: AppSpace.s2) {
                                        ForEach(Array(document.highlightItems.enumerated()), id: \.offset) { _, item in NoteBullet(item: item, depth: 0, citations: citations) }
                                    }.padding(AppSpace.s4).frame(maxWidth: .infinity, alignment: .leading)
                                        .background(InstantStyle.secondary, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
                                        .accessibilityIdentifier("echo.note.highlights")
                                }
                                NoteChapters(chapters: document.chapterItems, sessionStart: note.startedAt, citations: citations)
                                ForEach(Array(document.sections.enumerated()), id: \.offset) { index, section in
                                    VStack(alignment: .leading, spacing: AppSpace.s3) {
                                        Text(section.heading).font(AppFont.h2).accessibilityAddTraits(.isHeader)
                                        ForEach(Array(section.bulletItems.enumerated()), id: \.offset) { _, item in NoteBullet(item: item, depth: 0, citations: citations) }
                                        if let table = section.table { NoteTableView(table: table, citations: citations).accessibilityIdentifier("echo.note.table.\(index)") }
                                    }
                                }
                                Text("From your Rewinds · Updated \(noteDate(note.updatedAt))").font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                            }
                        }
                        if let session = model.selectedSession, session.id == id {
                            if model.selected == nil {
                                NoteHeading(title: session.title ?? "Rewind", startedAt: session.startedAt, endedAt: nil)
                                StatusLine(text: session.statusLabel, tone: session.status == "failed" ? .attention : .normal)
                                    .accessibilityElement(children: .combine).accessibilityIdentifier("echo.session.status")
                                if let live = session.live {
                                    // The note written so far: chapters grow while the recording runs (contracts/echo-notes.md, Reading while live).
                                    NoteChapters(chapters: live.chapters, sessionStart: session.startedAt, citations: NoteCitations(chapters: live.chapters, speakers: (session.speakerLabels?.items ?? []).compactMap { $0.displayName ?? $0.name }), live: session.status == "recording")
                                        .accessibilityIdentifier("echo.note.live")
                                }
                            }
                            Rectangle().fill(InstantStyle.border).frame(height: 1).accessibilityHidden(true)
                            if !(session.failedBatchIds ?? []).isEmpty {
                                Button(model.retryingTranscription ? "Retrying…" : "Retry transcription") { Task { await model.retryTranscription() } }
                                    .buttonStyle(SecondaryButtonStyle()).disabled(model.retryingTranscription)
                            }
                            NavigationLink {
                                EchoTranscriptReader(model: model, id: id)
                            } label: {
                                ListRowLabel(icon: "file-text", title: "Transcript", detail: "Read the full conversation")
                            }.buttonStyle(RowPressStyle()).padding(.horizontal, -AppSpace.s3).padding(.top, -AppSpace.s3)
                                .accessibilityIdentifier("echo.note.transcript")
                        }
                        if model.selected?.id == id, !questions.conversations.isEmpty || questions.historyError != nil {
                            VStack(alignment: .leading, spacing: AppSpace.s1) {
                                SectionEyebrow(text: "Conversations")
                                ForEach(questions.conversations) { item in
                                    Button { openConversation(item.id, title: item.title) } label: {
                                        ListRowLabel(icon: "message-circle", title: item.title, detail: nil)
                                    }.buttonStyle(RowPressStyle()).padding(.horizontal, -AppSpace.s3)
                                        .accessibilityIdentifier("echo.conversation.\(item.id)")
                                }
                                if let error = questions.historyError {
                                    Text(error).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                                    Button("Try again") { Task { await questions.refresh() } }.buttonStyle(TextButtonStyle())
                                }
                            }
                        }
                    }.frame(maxWidth: 680, alignment: .leading).padding(.horizontal, AppLayout.pageInset).padding(.top, AppSpace.s4).padding(.bottom, AppSpace.s6).frame(maxWidth: .infinity)
                }.scrollDismissesKeyboard(.interactively).scrollIndicators(.hidden).background(InstantStyle.paper).foregroundStyle(InstantStyle.ink)
                    .accessibilityIdentifier("echo.note.reader")
                    .navigationTitle("Rewinds").navigationBarTitleDisplayMode(.inline)
                    .toolbar {
                        ToolbarItem(placement: .topBarLeading) { Button { dismiss() } label: { ImpoIcon("arrow-left", size: 19) }.accessibilityLabel("Back") }
                        ToolbarItem(placement: .topBarTrailing) {
                            if let document = model.selected?.document { ShareLink(item: document.plainText) { ImpoIcon("share-2", size: 19) }.accessibilityLabel("Share note") }
                        }
                    }
                    .environment(\.openURL, OpenURLAction { url in
                        guard url.scheme == "impo-source", let host = url.host, let source = host.removingPercentEncoding else { return .systemAction }
                        selectedSource = SourceSelection(id: source); sourceError = nil
                        return .handled
                    })
                    .refreshable { selectedSource = nil; await model.open(id) }
                    .sheet(item: $selectedSource) { selection in
                        sourceSheet(selection.id).presentationDetents([.medium, .large]).presentationDragIndicator(.visible).presentationBackground(InstantStyle.paper)
                    }
                    .sheet(item: $recording, onDismiss: { Task { await model.open(id) } }) { ListeningTranscriptDetail(segment: $0) }
            }
            if model.selected?.id == id {
                VStack(alignment: .leading, spacing: AppSpace.s2) {
                    if let error = questions.error {
                        Text(error).font(AppFont.meta).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
                            .accessibilityIdentifier("echo.question.error")
                        if questions.hasPending {
                            Button(questions.sending ? "Sending…" : "Retry question", action: submitQuestion)
                                .buttonStyle(TextButtonStyle()).disabled(questions.sending).accessibilityIdentifier("echo.question.retry")
                        }
                    }
                    ChatComposer(text: $questions.draft, focused: $focused, attachments: $questions.attachments,
                                 placeholder: "Ask about this note…", identifier: "echo.question",
                                 sendDisabled: questions.sending || questions.hasPending, voice: voice, onSend: submitQuestion) { clip in
                        let token = questions.contextID
                        let spoken = try await app.transcribe(clip)
                        guard token == questions.contextID else { return }
                        questions.draft = questions.draft.isEmpty ? spoken : questions.draft + " " + spoken
                        if !questions.hasPending { submitQuestion() }
                    }
                }.padding(.horizontal, 18).padding(.top, AppSpace.s2).padding(.bottom, AppSpace.s3).background(InstantStyle.paper)
            }
        }
        .background(InstantStyle.paper)
        .overlay { VoiceOverlay(voice: voice) }
        .task(id: scenePhase) {
            guard scenePhase == .active else { return }
            selectedSource = nil
            repeat {
                await model.open(id)
                guard let session = model.selectedSession, session.isProcessing else { break }
                // Live entries land every couple of minutes; avoid frequent reads between entries.
                try? await Task.sleep(for: .seconds(30))
            } while !Task.isCancelled
        }
        .task(id: model.contextID) {
            questions.configure(scope: app.listeningScope, noteID: id, client: app.liveClient())
            // Conversations hang off the Note; a session still recording or summarizing has none yet.
            if model.selected?.id == id { await questions.refresh() }
        }
        .onChange(of: model.contextID) { _, _ in voice.cancel(app.dictation); dismiss() }
        .fullScreenCover(item: $conversation, onDismiss: { Task { await questions.refresh(); await tasks.refresh(using: app) } }) { selection in
            if let api = app.liveClient() {
                ConversationView(thread: ConversationThreadModel(taskId: selection.id, title: conversationTitle, backend: .live(api), storeScope: app.listeningScope)).swipeToDismiss()
            }
        }
        .tint(InstantStyle.forest)
    }

    private func openConversation(_ id: String, title: String) {
        focused = false; conversationTitle = title; conversation = SourceSelection(id: id)
    }
    private func submitQuestion() {
        focused = false
        let token = model.contextID
        Task {
            if let result = await questions.send(), token == model.contextID { openConversation(result.id, title: result.title) }
        }
    }

    @ViewBuilder private func sourceSheet(_ sourceId: String) -> some View {
        if let note = model.selected, let source = note.sources?.first(where: { $0.id == sourceId }) {
            let citations = note.document.map { NoteCitations(document: $0) }
            ScrollView {
                VStack(alignment: .leading, spacing: AppSpace.s3) {
                    HStack(spacing: AppSpace.s2) {
                        if let number = citations?.number(of: source.id) { Text(NoteCitations.glyph(number)).font(AppFont.h2).foregroundStyle(InstantStyle.forest) }
                        EchoSpeakerBadge(label: source.speakerName ?? (source.isSelf ? "You" : source.speaker == nil ? "Unknown speaker" : speakerName(source, in: note)))
                    }
                    Text("\(source.timePrecision == "utterance" ? "Around" : "Rewind") · \(noteDate(source.startedAt)) – \(noteDate(source.endedAt))").font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                    Text(source.text).font(AppFont.body).lineSpacing(9).textSelection(.enabled)
                    Button {
                        Task {
                            do { let segment = try await model.recording(source.recordingId); selectedSource = nil; recording = segment }
                            catch { sourceError = "This Rewind couldn't be loaded."; await model.open(id) }
                        }
                    } label: { ImpoLabel("Open original Rewind", icon: "rewind") }.buttonStyle(SecondaryButtonStyle()).padding(.top, AppSpace.s2)
                        .accessibilityIdentifier("echo.note.open-source")
                    if let sourceError { Text(sourceError).font(AppFont.meta).foregroundStyle(InstantStyle.muted) }
                }.padding(.horizontal, AppLayout.pageInset).padding(.vertical, AppSpace.s6).frame(maxWidth: .infinity, alignment: .leading)
            }.foregroundStyle(InstantStyle.ink).accessibilityIdentifier("echo.note.source")
        } else {
            Text("This source is no longer part of the note.").padding(AppSpace.s6).foregroundStyle(InstantStyle.muted)
        }
    }
}

/// Citation numbers follow first appearance in reading order, so the same words keep one number everywhere.
private struct NoteCitations {
    private let order: [String: Int]
    /// Speaker names to show as badges: assigned names from the labels, and the "Speaker N" placeholders.
    private let speakers: [String]
    init(document: EchoNoteDocument, speakers: [String] = []) {
        self.speakers = speakers
        var seen: [String: Int] = [:]
        func visit(_ ids: [String]) { for id in ids where seen[id] == nil { seen[id] = seen.count + 1 } }
        func visit(_ items: [EchoNoteItem]) { for item in items { visit(item.sourceIds); visit(item.subitems) } }
        document.overview.forEach { visit($0.sourceIds) }
        visit(document.highlightItems)
        document.chapterItems.forEach { visit($0.bulletItems) }
        document.sections.forEach { section in visit(section.bulletItems); section.table?.rows.forEach { row in row.forEach { visit($0.sourceIds) } } }
        order = seen
    }
    /// Live chapters before the Note exists: numbered in reading order like the document.
    init(chapters: [EchoNoteChapter], speakers: [String] = []) {
        self.speakers = speakers
        var seen: [String: Int] = [:]
        func visit(_ ids: [String]) { for id in ids where seen[id] == nil { seen[id] = seen.count + 1 } }
        func visit(_ items: [EchoNoteItem]) { for item in items { visit(item.sourceIds); visit(item.subitems) } }
        chapters.forEach { visit($0.bulletItems) }
        order = seen
    }
    func number(of id: String) -> Int? { order[id] }
    /// Lead in bold, then the text, then one small marker per cited source (first four, then "+N").
    func text(_ text: String, lead: String?, sourceIds: [String]) -> some View {
        var result = Text("")
        if let lead, !lead.isEmpty {
            result = EchoSpeakerText.text("\(lead)\(lead.last.map { ":：".contains($0) } == true ? " " : "：")", speakers: speakers)
                .fontWeight(.semibold)
        }
        result = result + EchoSpeakerText.text(text, speakers: speakers).fontWeight(.regular)
        var attributed = AttributedString()
        let numbers = sourceIds.compactMap { number(of: $0) }
        for (index, number) in numbers.prefix(4).enumerated() {
            var marker = AttributedString(index == 0 ? " \(Self.glyph(number))" : "\u{2009}\(Self.glyph(number))")
            marker.link = URL(string: "impo-source://\(sourceIds[index].addingPercentEncoding(withAllowedCharacters: .urlHostAllowed) ?? sourceIds[index])")
            marker.foregroundColor = InstantStyle.forest; marker.font = .footnote.weight(.medium)
            attributed += marker
        }
        if numbers.count > 4 {
            var more = AttributedString("\u{2009}+\(numbers.count - 4)")
            more.link = URL(string: "impo-source://\(sourceIds[4].addingPercentEncoding(withAllowedCharacters: .urlHostAllowed) ?? sourceIds[4])")
            more.foregroundColor = InstantStyle.forest; more.font = .footnote.weight(.medium)
            attributed += more
        }
        return (result + Text(attributed)).textRenderer(EchoSpeakerRenderer())
    }

    static func glyph(_ number: Int) -> String {
        (1...20).contains(number) ? String(UnicodeScalar(0x2460 + number - 1)!) : "(\(number))"
    }

}
/// The timeline: chapter headings with the time they began, then the entries' bullets in capture order.
private struct NoteChapters: View {
    let chapters: [EchoNoteChapter]
    let sessionStart: String
    let citations: NoteCitations
    var live = false
    var body: some View {
        // Each chapter is a tinted heading chip in its own tone, with a rail in that tone down the left of its bullets.
        ForEach(Array(chapters.enumerated()), id: \.offset) { index, chapter in
            VStack(alignment: .leading, spacing: AppSpace.s3) {
                HStack(alignment: .center, spacing: AppSpace.s3) {
                    Text(chapter.heading).font(AppFont.scaled(16)).foregroundStyle(InstantStyle.tone(index))
                        .padding(.horizontal, 10).padding(.vertical, 6)
                        .background(InstantStyle.toneTint(index), in: RoundedRectangle(cornerRadius: 8, style: .continuous))
                        .fixedSize(horizontal: false, vertical: true)
                        .accessibilityAddTraits(.isHeader)
                    Spacer(minLength: 0)
                    Text(offset(chapter.startedAt)).font(AppFont.scaled(10)).monospacedDigit().foregroundStyle(InstantStyle.muted)
                }
                VStack(alignment: .leading, spacing: AppSpace.s3) {
                    ForEach(Array(chapter.bulletItems.enumerated()), id: \.offset) { _, item in NoteBullet(item: item, depth: 0, citations: citations, size: 15) }
                }.padding(.leading, AppSpace.s4).padding(.vertical, 2)
                    .overlay(alignment: .leading) { RoundedRectangle(cornerRadius: 1).fill(InstantStyle.tone(index)).frame(width: 2) }
                    .padding(.leading, AppSpace.s3)
            }.accessibilityIdentifier("echo.note.chapter.\(index)")
        }
        if live {
            HStack(spacing: AppSpace.s2) {
                ProgressView().controlSize(.mini)
                Text(chapters.isEmpty ? "Listening. The first notes appear after a couple of minutes of conversation." : "Still listening. New notes are added as the conversation goes on.")
                    .font(AppFont.meta).foregroundStyle(InstantStyle.muted)
            }.accessibilityIdentifier("echo.note.live.listening")
        }
    }
    private func offset(_ value: String) -> String {
        let start = ListeningSegment.parse(sessionStart) ?? .distantPast
        let seconds = max(0, Int((ListeningSegment.parse(value) ?? start).timeIntervalSince(start)))
        return String(format: "%02d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
    }
}
/// A comparison table: a header row, then one row per item. Wider tables scroll sideways; an empty cell is a dash.
private struct NoteTableView: View {
    let table: EchoNoteTable
    let citations: NoteCitations
    private let cellWidth: ClosedRange<CGFloat> = 112...260
    var body: some View {
        VStack(alignment: .leading, spacing: AppSpace.s2) {
            if let caption = table.caption { Text(caption).font(AppFont.ui.weight(.medium)) }
            ScrollView(.horizontal, showsIndicators: false) {
                Grid(alignment: .topLeading, horizontalSpacing: 0, verticalSpacing: 0) {
                    GridRow {
                        ForEach(Array(table.columns.enumerated()), id: \.offset) { _, column in
                            Text(column).font(AppFont.meta.weight(.medium)).foregroundStyle(InstantStyle.muted).lineLimit(2)
                                .padding(.horizontal, AppSpace.s3).padding(.vertical, AppSpace.s2)
                                .frame(minWidth: cellWidth.lowerBound, maxWidth: cellWidth.upperBound, alignment: .topLeading)
                        }
                    }.background(InstantStyle.secondary)
                    ForEach(Array(table.rows.enumerated()), id: \.offset) { _, row in
                        Divider().overlay(InstantStyle.border)
                        GridRow {
                            ForEach(Array(row.enumerated()), id: \.offset) { cellIndex, cell in
                                Group {
                                    if cell.text.isEmpty {
                                        Text("–").foregroundStyle(InstantStyle.muted).accessibilityLabel("Not said")
                                    } else {
                                        citations.text(cell.text, lead: nil, sourceIds: cell.sourceIds).font(cellIndex == 0 ? AppFont.body.weight(.medium) : AppFont.body)
                                    }
                                }.padding(.horizontal, AppSpace.s3).padding(.vertical, AppSpace.s2)
                                    .frame(minWidth: cellWidth.lowerBound, maxWidth: cellWidth.upperBound, alignment: .topLeading)
                            }
                        }
                    }
                }
            }.clipShape(RoundedRectangle(cornerRadius: AppRadii.md, style: .continuous))
                .overlay(RoundedRectangle(cornerRadius: AppRadii.md, style: .continuous).strokeBorder(InstantStyle.border, lineWidth: 1))
        }
    }
}
/// One bullet and its sub-bullets. A separate view so the recursion has a concrete type.
private struct NoteBullet: View {
    let item: EchoNoteItem
    let depth: Int
    let citations: NoteCitations
    var size: CGFloat = 16
    var body: some View {
        VStack(alignment: .leading, spacing: AppSpace.s2) {
            HStack(alignment: .firstTextBaseline, spacing: AppSpace.s2) {
                Text(depth == 0 ? "•" : "◦").font(AppFont.scaled(size)).foregroundStyle(depth == 0 ? InstantStyle.ink : InstantStyle.muted)
                citations.text(item.text, lead: item.lead, sourceIds: item.sourceIds).font(AppFont.scaled(size)).lineSpacing(size * 0.6)
            }.padding(.leading, CGFloat(depth) * 22)
            ForEach(Array(item.subitems.enumerated()), id: \.offset) { _, child in NoteBullet(item: child, depth: depth + 1, citations: citations, size: size) }
        }
    }
}
private func speakerName(_ source: EchoNoteSource, in note: EchoNote) -> String {
    if let name = source.speakerName, !name.isEmpty { return name }
    if let speaker = source.speaker, speaker.hasPrefix("S"), let index = Int(speaker.dropFirst()) { return "Speaker \(index + 1)" }
    let speakers = (note.sources ?? []).filter { $0.recordingId == source.recordingId }.compactMap(\.speaker).reduce(into: [String]()) { result, speaker in if !result.contains(speaker) { result.append(speaker) } }
    return "Speaker \((speakers.firstIndex(of: source.speaker ?? "") ?? 0) + 1)"
}
/// Date eyebrow, title and the time span: the order of the mockup's Rewind notes.
private struct NoteHeading: View {
    let title: String
    let startedAt: String
    let endedAt: String?
    var body: some View {
        let start = ListeningSegment.parse(startedAt), end = endedAt.flatMap(ListeningSegment.parse)
        VStack(alignment: .leading, spacing: AppSpace.s1) {
            if let start { SectionEyebrow(text: start.formatted(.dateTime.weekday(.wide).month(.wide).day())).padding(.bottom, 2) }
            Text(title).font(AppFont.h1).fixedSize(horizontal: false, vertical: true).accessibilityAddTraits(.isHeader)
            Text(span(start, end)).font(AppFont.body).foregroundStyle(InstantStyle.muted)
        }.frame(maxWidth: .infinity, alignment: .leading)
    }
    private func span(_ start: Date?, _ end: Date?) -> String {
        guard let start else { return noteDate(startedAt) }
        let first = start.formatted(date: .omitted, time: .shortened)
        guard let end else { return first }
        return Calendar.current.isDate(start, inSameDayAs: end) ? "\(first) – \(end.formatted(date: .omitted, time: .shortened))"
            : "\(first) – \(end.formatted(date: .abbreviated, time: .shortened))"
    }
}
private func noteDate(_ value: String) -> String { ListeningSegment.parse(value)?.formatted(date: .abbreviated, time: .standard) ?? value }
