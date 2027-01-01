import SwiftUI
import InstantClient

@MainActor @Observable
final class EchoNotesModel {
    var notes: [EchoNote] = []
    var selectedSession: EchoSession?
    var selected: EchoNote?
    var error: String?
    var moreError: String?
    var detailError: String?
    var loading = false
    var loadingDetail = false
    var hasMore = false
    private(set) var cursor: String?
    private var includeUsage = false
    private var excluded = Set<String>()
    private var restrictedRecordings = Set<String>()
    @ObservationIgnored private var client: InstantClient?
    @ObservationIgnored private var scope: String?
    private(set) var contextID = UUID()
    @ObservationIgnored private var refreshRequest = UUID()
    @ObservationIgnored private var detailRequest = UUID()

    func setUsage(_ enabled: Bool) async {
        guard includeUsage != enabled else { return }
        includeUsage = enabled; detailRequest = UUID(); loadingDetail = false
        if let id = selectedSession?.id { await open(id, transcription: false) }
    }
    func configure(scope: String?, client: InstantClient?) {
        guard scope != self.scope else { self.client = client; return }
        self.scope = scope; self.client = client; contextID = UUID(); detailRequest = UUID()
        excluded = []; restrictedRecordings = []
        notes = []; selected = nil; selectedSession = nil; error = nil; moreError = nil; detailError = nil; cursor = nil
        loading = false; loadingDetail = false; hasMore = false
    }
    func refresh(more: Bool = false) async {
        guard let client, !Task.isCancelled, !more || (!loading && hasMore) else { return }
        let token = contextID, request = UUID(); refreshRequest = request
        loading = true
        let requestedCursor = more ? cursor : nil
        moreError = nil
        defer { if token == contextID, request == refreshRequest { loading = false } }
        do {
            let page = try await client.echoNotes(cursor: requestedCursor)
            guard token == contextID, request == refreshRequest, !Task.isCancelled else { return }
            let known = Set(notes.map(\.id))
            let ready = page.notes.filter { $0.status == "ready" }.map { $0.readable() }
            notes = more ? notes + ready.filter { !known.contains($0.id) } : ready
            cursor = page.nextCursor == requestedCursor ? nil : page.nextCursor
            hasMore = cursor != nil; error = nil
        } catch {
            if token == contextID, request == refreshRequest, !Task.isCancelled {
                if more { moreError = String(localized: "Couldn't load earlier notes. Try again.") }
                else { self.error = String(localized: "Couldn't load your Rewind notes. Try again.") }
            }
        }
    }
    func loadMoreIfNeeded() async {
        guard moreError == nil else { return }
        await refresh(more: true)
    }
    /// Without `transcription` the speech is not downloaded again; the session keeps what was already read.
    func open(_ id: String, transcription: Bool = true) async {
        guard let client else { return }
        let token = contextID, request = UUID(); detailRequest = request
        if selectedSession?.id != id { selectedSession = nil; selected = nil; excluded = []; restrictedRecordings = [] }
        detailError = nil; loadingDetail = selectedSession == nil || (selectedSession?.noteId != nil && selected == nil)
        defer { if token == contextID, request == detailRequest { loadingDetail = false } }
        do {
            RewindEnergyMonitor.shared.count("sessionReads")
            var session = try await client.echoSession(id: id, transcription: transcription, usage: includeUsage)
            guard token == contextID, request == detailRequest, !Task.isCancelled else { return }
            if !transcription, let previous = selectedSession, previous.id == id {
                session.transcription = previous.transcription
                session.live = session.live.map { EchoSessionLive(chapters: $0.chapters, transcription: previous.live?.transcription ?? [], coveredUntil: $0.coveredUntil, watermark: $0.watermark) }
            }
            excluded.formUnion(session.excludedSourceIDs)
            let sources = (session.transcription ?? []) + (session.live?.transcription ?? [])
            restrictedRecordings.formUnion(sources.filter(\.excludedFromMemory).map(\.recordingId))
            selectedSession = session.readable(excluding: excluded)
            selected = selected?.readable(excluding: excluded)
            guard session.noteId != nil else { selected = nil; return }
            RewindEnergyMonitor.shared.count("noteReads")
            let note = try await client.echoNote(id)
            guard token == contextID, request == detailRequest, !Task.isCancelled else { return }
            guard note.status == "ready", note.document != nil || note.summary?.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty == false else { detailError = String(localized: "This note is no longer available."); return }
            let omitted = (note.sources ?? []).filter(\.excludedFromMemory)
            excluded.formUnion(omitted.map(\.id))
            restrictedRecordings.formUnion(omitted.map(\.recordingId))
            selectedSession = session.readable(excluding: excluded)
            selected = note.readable(excluding: excluded)
        } catch {
            if token == contextID, request == detailRequest, !Task.isCancelled { detailError = String(localized: "This Rewind couldn't be loaded. Try again.") }
        }
    }
    func audioLoader(_ id: String) -> RewindAudioPlayer.Loader {
        let client = client
        return {
            guard let client else { throw CancellationError() }
            return try await client.rewindAudio(sessionID: id)
        }
    }
    func canOpenRecording(_ id: String) -> Bool { !restrictedRecordings.contains(id) }

    func recording(_ id: String) async throws -> ListeningSegment {
        guard let client else { throw CancellationError() }
        let token = contextID
        let records = try await client.listeningRecords(ids: [id])
        guard token == contextID, !Task.isCancelled else { throw CancellationError() }
        guard canOpenRecording(id), let record = records.first, record.id == id else { throw InstantClientError.invalidResponse }
        return record
    }
}
