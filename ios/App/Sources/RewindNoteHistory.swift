import SwiftUI
import InstantClient

private struct CloudNoteSelection: Identifiable {
    let note: DeviceNote
    let generation: UUID
    var id: String { note.id }
}

private extension EnvironmentValues {
    @Entry var selectedCloudNote: Binding<CloudNoteSelection?> = .constant(nil)
}

struct NoteHistoryLoader: ViewModifier {
    @State private var selection: CloudNoteSelection?
    @Environment(ListeningModel.self) private var listening
    @Environment(AppModel.self) private var app
    @Environment(\.scenePhase) private var phase

    func body(content: Content) -> some View {
        let notes = listening.local.automatic
        let ready = app.rewindAvailable && !app.familyOnly && phase == .active && notes.supported == true && notes.current
        content.environment(\.selectedCloudNote, $selection)
            .task(id: ready ? notes.generation : nil) {
                if ready { await notes.loadHistory() }
            }
            .onChange(of: notes.generation) { _, _ in selection = nil }
            .sheet(item: $selection) { item in
                CloudNoteReader(note: item.note, notes: notes, generation: item.generation)
            }
    }
}

struct AutomaticNoteRows: View {
    @Environment(ListeningModel.self) private var listening
    @Environment(AppModel.self) private var app
    @Environment(\.selectedCloudNote) private var selected
    private var library: RewindLibrary { listening.local }
    private var notes: RewindAutomatic { library.automatic }
    private var available: Bool { app.rewindAvailable && !app.familyOnly && notes.current }

    var body: some View {
        if available {
            let rows = notes.history.filter { library.entry($0.id) == nil }
            if !rows.isEmpty {
                SectionEyebrow(text: String(localized: "Synced notes")).padding(.vertical, AppSpace.s2)
                ForEach(rows) { note in
                    Button { selected.wrappedValue = CloudNoteSelection(note: note, generation: notes.generation) } label: {
                        ListRowLabel(icon: "file-text", title: note.title ?? String(localized: "Rewind"),
                                     detail: note.dateLabel + " · " + note.statusLabel)
                    }.buttonStyle(RowPressStyle()).multilineTextAlignment(.leading).paperSurface().padding(.bottom, AppSpace.s2)
                }
            }
            VStack(alignment: .leading, spacing: AppSpace.s2) {
                if notes.loading { ProgressView("Loading Rewinds…") }
                else if notes.historyError {
                    Text("Couldn’t load synced notes.").font(AppFont.meta)
                    Button("Retry") { Task { await notes.loadHistory(more: notes.cursor != nil) } }
                } else if notes.cursor != nil {
                    Button("Load more") { Task { await notes.loadHistory(more: true) } }
                }
            }
            .buttonStyle(TextButtonStyle())
        }
    }
}

private struct CloudNoteReader: View {
    @Environment(AppModel.self) private var app
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var phase
    @State var note: DeviceNote
    @State private var refreshFailed = false
    let notes: RewindAutomatic
    let generation: UUID
    private var available: Bool {
        app.rewindAvailable && !app.familyOnly && notes.current && notes.generation == generation && !notes.removed(note.id)
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                if available {
                    VStack(alignment: .leading, spacing: AppSpace.s4) {
                        Text(note.dateLabel).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                        TranscriptLink {
                            SyncedTranscript(note: note, notes: notes, generation: generation)
                        }
                        Text("Summary").font(AppFont.h2).accessibilityAddTraits(.isHeader)
                        NoteSummary(note: note)
                        if refreshFailed { Text("Couldn’t load synced notes.").font(AppFont.meta).foregroundStyle(InstantStyle.muted) }
                        DeleteCloudNote(id: note.id, notes: notes)
                    }.padding(AppLayout.pageInset).readableColumn()
                }
            }
            .navigationTitle(available ? (note.title ?? String(localized: "Rewind")) : "")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
            .background { InstantBackground() }
        }
        .onChange(of: available, initial: true) { _, value in if !value { dismiss() } }
        .task(id: phase) {
            guard available, phase == .active else { return }
            await notes.follow(note.id) { update in
                refreshFailed = update == nil
                if let update, available, update.updatedAt >= note.updatedAt { note = update }
            }
        }
    }
}

private struct SyncedTranscript: View {
    @Environment(AppModel.self) private var app
    @Environment(\.scenePhase) private var phase
    let note: DeviceNote
    let notes: RewindAutomatic
    let generation: UUID
    @State private var parts: [DeviceNotePart] = []
    @State private var cursor: String?
    @State private var loading = false
    @State private var error = false
    @State private var request = UUID()
    private var available: Bool {
        app.rewindAvailable && !app.familyOnly && notes.current && notes.generation == generation && !notes.removed(note.id)
    }

    var body: some View {
        ScrollView {
            if available {
                LazyVStack(alignment: .leading, spacing: AppSpace.s4) {
                    if note.transcriptionIncomplete || parts.contains(where: \.failed) {
                        Text("Some speech is missing from the synced transcript.").font(AppFont.meta).foregroundStyle(InstantStyle.attention)
                    }
                    let visible = parts.filter { $0.text.contains(where: { !$0.isWhitespace }) }
                    ForEach(visible) { part in
                        VStack(alignment: .leading, spacing: AppSpace.s1) {
                            if let date = ListeningSegment.parse(part.startedAt) {
                                Text(date.formatted(date: .omitted, time: .standard)).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                            }
                            Text(part.text).font(AppFont.body).textSelection(.enabled)
                        }
                    }
                    if loading { ProgressView() }
                    else if error {
                        Text("Couldn’t load synced notes.")
                        Button("Retry") { Task { await load(more: cursor != nil) } }
                    } else if cursor != nil {
                        Button("Load more") { Task { await load(more: true) } }
                    } else if visible.isEmpty {
                        Text(note.finished ? String(localized: "No speech detected") : String(localized: "Waiting for transcription"))
                    }
                }.padding(AppLayout.pageInset).readableColumn()
            }
        }
        .navigationTitle("Transcript").navigationBarTitleDisplayMode(.inline)
        .background { InstantBackground() }
        .refreshable { await load() }
        .task(id: phase == .active ? note.partCount : nil) {
            guard phase == .active, available else { return }
            await load(keepPages: true)
        }
    }

    private func load(more: Bool = false, keepPages: Bool = false) async {
        guard available, !more || (!loading && cursor != nil) else { return }
        let token = UUID()
        request = token
        loading = true
        defer { if request == token { loading = false } }
        do {
            var result = more ? parts : []
            let limit = keepPages ? parts.count : 0
            var next = more ? cursor : nil
            var known = Set(result.map(\.id))
            var seen = Set<String>()
            repeat {
                if let next, !seen.insert(next).inserted { throw InstantClientError.invalidResponse }
                let page = try await notes.parts(note.id, after: next)
                guard available, token == request, !Task.isCancelled else { return }
                for part in page.parts where known.insert(part.id).inserted { result.append(part) }
                guard page.nextCursor != next || next == nil else { throw InstantClientError.invalidResponse }
                next = page.nextCursor
            } while next != nil && result.count < limit
            parts = result.sorted { $0.sequence < $1.sequence }
            cursor = next
            error = false
        } catch {
            if available, token == request, !Task.isCancelled { self.error = true }
        }
    }
}
