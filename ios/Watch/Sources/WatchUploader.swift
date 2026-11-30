import Foundation
import InstantClient
#if !os(watchOS)
@testable import Instant
#endif

/// One pass over the owner-bound recordings. A session failure does not block another session.
@MainActor
final class WatchUploader {
    enum Outcome: Equatable { case idle, progressed, waitingForConnection, needsCredential, credentialRejected, recoveryRequired, ownerUnknown }
    private let store: WatchRecordingStore
    private let makeClient: (WatchCredential) -> InstantClient
    private var running = false
    private var retry = RewindUploadRetry()
    private let formatter: ISO8601DateFormatter = { let f = ISO8601DateFormatter(); f.formatOptions = [.withInternetDateTime, .withFractionalSeconds]; return f }()
    init(store: WatchRecordingStore, makeClient: @escaping (WatchCredential) -> InstantClient = { InstantClient(baseURL: $0.api, bearerToken: $0.token) }) {
        self.store = store; self.makeClient = makeClient
    }

    func drain(credential: WatchCredential?, force: Bool = false, isCurrent: () -> Bool) async -> Outcome {
        guard !running else { return .idle }
        guard force || retry.allowsAttempt() else { return .waitingForConnection }
        running = true; defer { running = false }
        let recordings: [WatchRecording]
        do { recordings = try store.recordings().filter { !$0.closed } }
        catch { return .recoveryRequired }
        guard !recordings.isEmpty else { return .idle }
        guard let credential else { return .needsCredential }
        let client = makeClient(credential)
        var progressed = false, failed = false, recovery = false, unknownOwner = false
        func checkCurrent() throws { guard isCurrent(), !Task.isCancelled else { throw CancellationError() } }
        for var recording in recordings {
            guard isCurrent(), !Task.isCancelled else { return .idle }
            // Never assign unknown historical ownership to the currently signed-in account.
            guard let owner = recording.owner else { unknownOwner = true; continue }
            guard owner == credential.owner else { continue }
            do {
                if !recording.registered {
                    _ = try await client.startEchoSession(id: recording.id, startedAt: recording.startedAt, plannedEndAt: recording.plannedEndAt, timeZone: recording.timeZone, source: "watch")
                    try checkCurrent()
                    recording.registered = true; try store.save(recording); progressed = true
                }
                // A crash may leave audio after the uploaded marker. Reconcile the same
                // batch again before unlinking; older builds did not validate that marker.
                for index in recording.parts.indices {
                    let part = recording.parts[index]
                    let file = store.audio(recording.id, part: part.sequence)
                    if part.uploaded && !FileManager.default.fileExists(atPath: file.path) { continue }
                    try checkCurrent()
                    let audio = try Data(contentsOf: file)
                    guard !audio.isEmpty else { throw CocoaError(.fileReadCorruptFile) }
                    let payload: [String: Any] = ["batchId": part.batchId, "streamId": recording.id, "sequence": part.sequence, "sessionId": recording.id,
                        "items": [["segmentId": part.segmentId, "startedAt": formatter.string(from: part.startedAt), "endedAt": formatter.string(from: part.endedAt), "mimeType": "audio/mp4", "audio": audio.base64EncodedString()]]]
                    RewindEnergyMonitor.shared.count("uploadAttempts")
                    RewindEnergyMonitor.shared.count("uploadAudioBytes", by: audio.count)
                    do {
                        let receipt = try await client.uploadListeningBatch(try JSONSerialization.data(withJSONObject: payload, options: [.sortedKeys]))
                        try checkCurrent()
                        guard receipt.status == "accepted", receipt.batchId == part.batchId,
                              receipt.streamId == recording.id, receipt.sequence == part.sequence else { throw InstantClientError.invalidResponse }
                    } catch let error as InstantAPIError where error.statusCode == 410 && error.code == "batch_deleted" {
                        try checkCurrent()
                    }
                    try checkCurrent()
                    recording.parts[index].uploaded = true
                    try store.save(recording)
                    try store.removeAudio(recording.id, part: part.sequence)
                    progressed = true
                }
                // Capture may have appended or ended while a request was in flight.
                recording = try store.recording(recording.id)
                try checkCurrent()
                if recording.complete, recording.pendingParts == 0 {
                    let known = Set(recording.parts.map { store.audio(recording.id, part: $0.sequence).lastPathComponent } + [recording.id + ".json"])
                    let files = try FileManager.default.contentsOfDirectory(at: store.directory, includingPropertiesForKeys: nil)
                    guard !files.contains(where: { $0.lastPathComponent.hasPrefix(recording.id + "-") && !known.contains($0.lastPathComponent) }) else {
                        recovery = true; continue
                    }
                    _ = try await client.endEchoSession(id: recording.id, endedAt: recording.endedAt ?? recording.startedAt, reason: .manual)
                    try checkCurrent()
                    recording.closed = true; try store.save(recording); try store.remove(recording.id)
                    progressed = true
                }
            } catch {
                guard isCurrent(), !Task.isCancelled, !(error is CancellationError) else { return .idle }
                RewindEnergyMonitor.shared.count("uploadFailures")
                if let failure = error as? InstantAPIError, failure.statusCode == 401 { retry.failed(); return .credentialRejected }
                failed = true
                if let failure = error as? InstantAPIError, ["session_unknown", "session_deleted", "session_conflict"].contains(failure.code) { recovery = true }
            }
        }
        if failed { retry.failed() } else { retry.reset() }
        if unknownOwner { return .ownerUnknown }
        if recovery { return .recoveryRequired }
        return failed ? .waitingForConnection : progressed ? .progressed : .idle
    }
}
