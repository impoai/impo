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
    private(set) var retrying = false
    private(set) var retryError: String?
    var loading = false
    var loadingDetail = false
    var savedSpeakerNames: [EchoSpeakerName] = []
    var speakerNamesError: String?
    var speakerSaveError: String?
    var loadingSpeakerNames = false
    var savingSpeaker = false
    var hasMore = false
    private(set) var cursor: String?
    private var includeUsage = false
    @ObservationIgnored private var client: InstantClient?
    @ObservationIgnored private var scope: String?
    private(set) var contextID = UUID()
    @ObservationIgnored private var refreshRequest = UUID()
    @ObservationIgnored private var detailRequest = UUID()
    @ObservationIgnored private var namesRequest = UUID()

    func setUsage(_ enabled: Bool) async {
        guard includeUsage != enabled else { return }
        includeUsage = enabled; detailRequest = UUID(); loadingDetail = false
        if let id = selectedSession?.id { await open(id, transcription: false) }
    }
    func configure(scope: String?, client: InstantClient?) {
        guard scope != self.scope else { self.client = client; return }
        self.scope = scope; self.client = client; contextID = UUID(); detailRequest = UUID()
        notes = []; selected = nil; selectedSession = nil; error = nil; moreError = nil; detailError = nil; cursor = nil
        loading = false; loadingDetail = false; hasMore = false
        savedSpeakerNames = []; speakerNamesError = nil; speakerSaveError = nil
        namesRequest = UUID(); loadingSpeakerNames = false; savingSpeaker = false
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
            let ready = page.notes.filter { $0.status == "ready" }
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
        guard let client, !savingSpeaker else { return }
        let token = contextID, request = UUID(); detailRequest = request
        if selectedSession?.id != id { selectedSession = nil; selected = nil }
        detailError = nil; retryError = nil; loadingDetail = selectedSession == nil || (selectedSession?.noteId != nil && selected == nil)
        defer { if token == contextID, request == detailRequest { loadingDetail = false } }
        do {
            RewindEnergyMonitor.shared.count("sessionReads")
            var session = try await client.echoSession(id: id, transcription: transcription, usage: includeUsage)
            guard token == contextID, request == detailRequest, !Task.isCancelled else { return }
            if !transcription, let previous = selectedSession, previous.id == id {
                session.transcription = previous.transcription
                session.live = session.live.map { EchoSessionLive(chapters: $0.chapters, transcription: previous.live?.transcription ?? [], coveredUntil: $0.coveredUntil, watermark: $0.watermark) }
            }
            selectedSession = session
            guard session.noteId != nil else { selected = nil; return }
            RewindEnergyMonitor.shared.count("noteReads")
            let note = try await client.echoNote(id)
            guard token == contextID, request == detailRequest, !Task.isCancelled else { return }
            guard note.status == "ready", note.document != nil else { detailError = String(localized: "This note is no longer available."); return }
            selected = note
        } catch {
            if token == contextID, request == detailRequest, !Task.isCancelled { detailError = String(localized: "This Rewind couldn't be loaded. Try again.") }
        }
    }
    func retry(_ id: String) async {
        guard let client, !retrying else { return }
        let token = contextID
        retrying = true; retryError = nil
        defer { retrying = false }
        do {
            _ = try await client.retryEchoSession(id: id)
        } catch let error as InstantAPIError where error.code == "nothing_to_retry" {
        } catch {
            if token == contextID { retryError = String(localized: "Couldn't start again. Please try later.") }
            return
        }
        guard token == contextID else { return }
        await open(id)
    }
    func findSpeakerNames(_ query: String) async {
        guard let client else { return }
        let token = contextID, request = UUID(); namesRequest = request
        loadingSpeakerNames = true; speakerNamesError = nil; savedSpeakerNames = []
        defer { if token == contextID, request == namesRequest { loadingSpeakerNames = false } }
        do {
            try await Task.sleep(for: .milliseconds(200))
            let names = try await client.echoSpeakerNames(query: String(query.prefix(80)))
            guard token == contextID, request == namesRequest, !Task.isCancelled else { return }
            savedSpeakerNames = names
        } catch {
            if token == contextID, request == namesRequest, !Task.isCancelled { speakerNamesError = String(localized: "Couldn't load saved names. Try again.") }
        }
    }
    func nameSpeaker(sessionId: String, speaker: String, name: String?, reject: Bool = false, labels: EchoSpeakerLabels) async -> Bool {
        guard let client, let session = selectedSession, session.id == sessionId, !savingSpeaker else { return false }
        let token = contextID, request = UUID(); detailRequest = request
        savingSpeaker = true; speakerSaveError = nil
        var committed = false
        defer { if token == contextID { savingSpeaker = false } }
        do {
            let updated = try await client.nameEchoSpeaker(sessionId: session.id, speaker: speaker, name: name, reject: reject, revision: labels.revision, passRevision: labels.passRevision)
            guard token == contextID, request == detailRequest, !Task.isCancelled else { return false }
            committed = true
            // Remove stale prose before fetching the note that uses the saved names.
            selectedSession = updated; selected = nil
            if updated.noteId != nil {
                let note = try await client.echoNote(session.id)
                guard token == contextID, request == detailRequest, !Task.isCancelled else { return false }
                selected = note
                if let index = notes.firstIndex(where: { $0.id == note.id }) { notes[index] = note }
            }
            detailError = nil
            return true
        } catch {
            guard token == contextID, request == detailRequest, !Task.isCancelled else { return false }
            if committed { speakerSaveError = String(localized: "Name saved. Refresh the Rewind to load the updated note.") }
            else if let apiError = error as? InstantAPIError, apiError.statusCode == 400 { speakerSaveError = apiError.message }
            else { speakerSaveError = String(localized: "Couldn't update this speaker. Refresh the Rewind and try again.") }
            return false
        }
    }
    func audioLoader(_ id: String) -> RewindAudioPlayer.Loader {
        let client = client
        return {
            guard let client else { throw CancellationError() }
            return try await client.rewindAudio(sessionID: id)
        }
    }
    func recording(_ id: String) async throws -> ListeningSegment {
        guard let client else { throw CancellationError() }
        let token = contextID
        let records = try await client.listeningRecords(ids: [id])
        guard token == contextID, !Task.isCancelled else { throw CancellationError() }
        guard let record = records.first else { throw InstantClientError.invalidResponse }
        return record
    }
}
