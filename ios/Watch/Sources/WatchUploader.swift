import Foundation
import InstantClient

/// The watch speaks the API itself (contracts/echo-sessions.md, Recording on Apple Watch): registers each
/// session before its first part, uploads the parts in sequence order, and ends the session once every
/// part has been acknowledged. One pass over every recording that still owes the server something.
@MainActor
final class WatchUploader {
    enum Outcome: Equatable { case idle, progressed, waitingForConnection, needsCredential, credentialRejected }
    private let store: WatchRecordingStore
    private var running = false
    private var retry = RewindUploadRetry()
    private let formatter: ISO8601DateFormatter = { let f = ISO8601DateFormatter(); f.formatOptions = [.withInternetDateTime, .withFractionalSeconds]; return f }()
    init(store: WatchRecordingStore) { self.store = store }

    /// Returns what stopped the pass; `.idle` when nothing was owed, `.progressed` when the server took something.
    func drain(credential: WatchCredential?, force: Bool = false, isCurrent: () -> Bool) async -> Outcome {
        guard !running else { return .idle }
        guard force || retry.allowsAttempt() else { return .waitingForConnection }
        running = true; defer { running = false }
        guard let recordings = try? store.recordings().filter({ !$0.closed && ($0.pendingParts > 0 || ($0.complete && !$0.registered) || ($0.complete && !$0.closed)) }), !recordings.isEmpty else { return .idle }
        guard let credential else { return .needsCredential }
        let client = InstantClient(baseURL: credential.api, bearerToken: credential.token)
        var progressed = false
        for var recording in recordings {
            guard isCurrent() else { break }
            // A recording made under another account stays on the watch until that account's credential is back.
            if let owner = recording.owner, owner != credential.owner { continue }
            if recording.owner == nil { recording.owner = credential.owner; try? store.save(recording) }
            do {
                if !recording.registered {
                    _ = try await client.startEchoSession(id: recording.id, startedAt: recording.startedAt, plannedEndAt: recording.plannedEndAt, timeZone: recording.timeZone, source: "watch")
                    recording.registered = true; try store.save(recording); progressed = true
                }
                for index in recording.parts.indices where !recording.parts[index].uploaded {
                    let part = recording.parts[index]
                    let file = store.audio(recording.id, part: part.sequence)
                    let audio = try Data(contentsOf: file)
                    guard !audio.isEmpty else { throw CocoaError(.fileReadCorruptFile) }
                    let payload: [String: Any] = ["batchId": part.batchId, "streamId": recording.id, "sequence": part.sequence, "sessionId": recording.id,
                        "items": [["segmentId": part.segmentId, "startedAt": formatter.string(from: part.startedAt), "endedAt": formatter.string(from: part.endedAt), "mimeType": "audio/mp4", "audio": audio.base64EncodedString()]]]
                    RewindEnergyMonitor.shared.count("uploadAttempts")
                    RewindEnergyMonitor.shared.count("uploadAudioBytes", by: audio.count)
                    do { _ = try await client.uploadListeningBatch(try JSONSerialization.data(withJSONObject: payload, options: [.sortedKeys])) }
                    catch let error as InstantAPIError where error.statusCode == 410 { /* deleted on the server: drop it here too */ }
                    recording.parts[index].uploaded = true; try store.save(recording); try store.removeAudio(recording.id, part: part.sequence)
                    progressed = true
                }
                // Capture may have appended or ended while a request was in flight.
                recording = try store.recording(recording.id)
                if recording.complete, recording.pendingParts == 0 {
                    _ = try await client.endEchoSession(id: recording.id, endedAt: recording.endedAt ?? recording.startedAt, reason: .manual)
                    recording.closed = true; try store.save(recording); try store.remove(recording.id)
                    progressed = true
                }
            } catch let error as InstantAPIError where error.statusCode == 401 {
                RewindEnergyMonitor.shared.count("uploadFailures")
                retry.failed()
                return .credentialRejected
            } catch {
                RewindEnergyMonitor.shared.count("uploadFailures")
                retry.failed()
                return .waitingForConnection
            }
        }
        retry.reset()
        return progressed ? .progressed : .idle
    }
}
