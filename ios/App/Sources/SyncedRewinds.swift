import InstantClient
import SwiftUI

struct SyncedRewinds: View {
    @Environment(ListeningModel.self) private var listening
    @Environment(AppModel.self) private var app
    @Environment(\.dismiss) private var dismiss
    @State private var items: [SyncedRewindPage.Recording] = []
    @State private var cursor: String?
    @State private var loading = false
    @State private var failed = false
    @State private var selected: String?
    @State private var confirming: String?
    @State private var player = RewindAudioPlayer()
    @State private var paging: Task<Void, Never>?
    let generation: UUID
    private var library: RewindLibrary { listening.local }
    private var valid: Bool {
        app.rewindAvailable && !app.familyOnly && library.generation == generation && library.current() &&
            library.client != nil && library.client?.ownerID == nil
    }
    private var deleting: Set<String> {
        let local = library.records.flatMap { $0.jobs.filter { $0.phase == .removing && $0.purpose == .audio }.map(\.id) }
        return Set(local + library.pendingCleanup.filter { $0.purpose == .audio }.map(\.id))
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                if valid {
                    LazyVStack(alignment: .leading, spacing: AppSpace.s4) {
                        Text("Play or remove audio you previously chose to sync.").font(AppFont.body)
                        Text("Long recordings may appear in several parts.").font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                        if !deleting.isEmpty {
                            Text("Cloud deletion pending")
                            Button("Retry") { library.retryCloudRemoval() }.buttonStyle(TextButtonStyle())
                        }
                        if let issue = library.issue { Text(issue).foregroundStyle(InstantStyle.destructive) }
                        ForEach(items) { item in
                            if !deleting.contains(item.id) { row(item) }
                        }
                        if loading { ProgressView() }
                        else if failed {
                            Text("Couldn’t load synced recordings. Check your connection or server support.")
                            Button("Try again") { more() }.buttonStyle(SecondaryButtonStyle())
                        } else if cursor != nil {
                            Button("Earlier Rewinds") { more() }.buttonStyle(SecondaryButtonStyle())
                        } else if items.isEmpty { Text("No synced recordings") }
                    }.padding(AppLayout.pageInset).readableColumn()
                }
            }
            .refreshable { await fetch(first: true) }
            .navigationTitle("Synced audio history")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
            .safeAreaInset(edge: .bottom) {
                if selected != nil && valid {
                    if player.phase == .unavailable {
                        Text("This recording is no longer available.").padding()
                    } else { RewindPlayerBar(player: player, zone: .current) }
                }
            }
            .background { InstantBackground() }
        }
        .task { await fetch(first: true) }
        .onChange(of: valid, initial: true) { _, current in if !current { close(); dismiss() } }
        .onChange(of: listening.isStarting) { _, starting in if starting { close() } }
        .onChange(of: deleting) { previous, now in
            items.removeAll { previous.contains($0.id) && !now.contains($0.id) }
        }
        .onDisappear { paging?.cancel(); close() }
        .confirmationDialog("Remove cloud copy?", isPresented: Binding(get: { confirming != nil },
            set: { if !$0 { confirming = nil } }), titleVisibility: .visible, presenting: confirming) { id in
            Button("Remove cloud copy", role: .destructive) {
                guard valid else { return }
                if selected == id { close() }
                if library.removeSyncedAudio(id) { items.removeAll { $0.id == id } }
            }
            Button("Cancel", role: .cancel) {}
        } message: { _ in Text("This removes only this cloud copy. Local recordings stay on your devices.") }
    }

    private func row(_ item: SyncedRewindPage.Recording) -> some View {
        VStack(alignment: .leading, spacing: AppSpace.s2) {
            Text(source(item.source)).font(AppFont.rowTitle)
            Text([item.startedAt, item.endedAt].compactMap { $0 }.map { value in
                ListeningSegment.parse(value)?.formatted(date: .abbreviated, time: .standard) ?? value
            }.joined(separator: " – ")).font(AppFont.meta)
            if !item.complete { Text("Partial recording").font(AppFont.meta).foregroundStyle(InstantStyle.attention) }
            HStack {
                Button(selected == item.id && player.playing ? String(localized: "Pause") : String(localized: "Play")) {
                    play(item.id)
                }
                .disabled(listening.isListening || listening.isStarting || listening.isFinishing)
                Spacer()
                Button("Remove cloud copy", role: .destructive) { confirming = item.id }
            }.frame(minHeight: 44)
        }.padding(AppSpace.s4).paperSurface()
    }

    private func source(_ value: String) -> String {
        switch value {
        case "watch": "Apple Watch"
        case "desktop": String(localized: "Computer")
        default: String(localized: "Phone or tablet")
        }
    }

    private func more() { paging = Task { await fetch(first: cursor == nil) } }

    private func fetch(first: Bool) async {
        guard valid, !loading, let client = library.client else { return }
        loading = true
        defer { loading = false }
        do {
            let page = try await client.syncedRewinds(cursor: first ? nil : cursor)
            guard valid, !Task.isCancelled else { return }
            var result = first ? [] : items
            var seen = Set(result.map(\.id))
            for item in page.sessions where UUID(uuidString: item.id) != nil && seen.insert(item.id).inserted { result.append(item) }
            items = result
            cursor = page.nextCursor
            failed = false
            if first && cursor == nil, let selected, !seen.contains(selected) { close() }
        } catch { if valid && !Task.isCancelled { failed = true } }
    }

    private func close() {
        player.close()
        selected = nil
    }

    private func play(_ id: String) {
        guard valid, let client = library.client, !deleting.contains(id) else { return }
        if selected == id && player.phase != .unavailable { player.toggle(); return }
        close()
        player = RewindAudioPlayer()
        selected = id
        let library = library, app = app, generation = generation, listening = listening
        player.open(times: [], autoplay: true, recording: { listening.isListening || listening.isStarting }) {
            guard await MainActor.run(body: { library.current() && library.generation == generation && app.rewindAvailable && !app.familyOnly }) else { throw CancellationError() }
            let playlist = try await client.rewindAudio(sessionID: id)
            guard playlist.sessionId == id else { throw InstantClientError.invalidResponse }
            return playlist
        }
    }
}

extension RewindLibrary {
    func removeSyncedAudio(_ id: String) -> Bool {
        guard current(), let archive, UUID(uuidString: id) != nil else { return false }
        cancelCloud()
        defer { sync() }
        do {
            if let record = records.first(where: { $0.jobs.contains { $0.id == id && $0.purpose == .audio } }),
               var job = record.jobs.first(where: { $0.id == id && $0.purpose == .audio }) {
                job.phase = .removing
                job.failures = 0
                job.retryAt = nil
                try record.replace(job)
            } else {
                let intent = RewindRemoval(id: id, purpose: .audio)
                try archive.write([intent], to: archive.marker("audio-" + id))
                if !pendingCleanup.contains(intent) { pendingCleanup.append(intent) }
            }
            retryCleanup = .distantPast
            return true
        } catch { storageIssue(); return false }
    }

    func retryCloudRemoval() {
        guard current() else { return }
        cancelCloud()
        retryCleanup = .distantPast
        for record in records {
            for var job in record.jobs where job.phase == .removing && job.purpose == .audio {
                job.retryAt = nil
                do { try record.replace(job) }
                catch { storageIssue() }
            }
        }
        sync()
    }
}
