import AVFoundation
import Foundation
import InstantClient
#if !os(watchOS)
@testable import Instant
#endif

enum WatchRewindStartFailure: Error, Equatable {
    case notConnected, credentialRejected, subscriptionRequired, consentRequired, noConnection, refused, storage

    init(_ error: any Error) {
        guard let failure = error as? InstantAPIError else { self = .noConnection; return }
        switch failure.statusCode {
        case 401: self = .credentialRejected
        case 402: self = .subscriptionRequired
        case 403 where failure.code == "ai_consent_required": self = .consentRequired
        case 408, 429, 500...: self = .noConnection
        default: self = .refused
        }
    }

    var message: String {
        switch self {
        case .notConnected, .credentialRejected: String(localized: "Open Impo on your iPhone to connect your account.")
        case .subscriptionRequired: RewindCopy.freeLimit
        case .consentRequired: RewindCopy.watchConsentRequired
        case .noConnection: RewindCopy.startNeedsConnection
        case .refused: RewindCopy.startRefused
        case .storage: String(localized: "Couldn't start Rewind. Check watch storage.")
        }
    }
}

@MainActor
final class WatchUploader {
    enum Parts: Equatable { case sent, failing, closed, credentialRejected, consentRequired, subscriptionRequired }
    struct Finished: Equatable { let dropped: Int; let ended: Bool; var kept = false }
    private enum Delivery { case done, waiting, split(WatchRecording) }
    private enum PartResult { case uploaded, gone, closed, failed, credentialRejected, consentRequired, subscriptionRequired }

    private let store: WatchRecordingStore
    private let makeClient: (WatchCredential) -> InstantClient
    private var inUse: Set<String> = []
    private var unsavedStops: [String: (at: Date, reason: EchoSessionEndReason)] = [:]
    private var uploadingParts = false
    private var sendingEnds = false
    private let formatter: ISO8601DateFormatter = { let f = ISO8601DateFormatter(); f.formatOptions = [.withInternetDateTime, .withFractionalSeconds]; return f }()
    init(store: WatchRecordingStore, makeClient: @escaping (WatchCredential) -> InstantClient = { InstantClient(baseURL: $0.api, bearerToken: $0.token) }) {
        self.store = store; self.makeClient = makeClient
    }

    func start(length: TimeInterval, owner: String?, credential: WatchCredential?, now: Date = Date()) async -> Result<WatchRecording, WatchRewindStartFailure> {
        guard let credential, let owner, credential.owner == owner else { return .failure(.notConnected) }
        let recording = WatchRecording(startedAt: now, plannedEndAt: now.addingTimeInterval(length), timeZone: TimeZone.current.identifier, owner: owner)
        let client = makeClient(credential)
        do {
            _ = try await client.startEchoSession(id: recording.id, startedAt: recording.startedAt, plannedEndAt: recording.plannedEndAt, timeZone: recording.timeZone, source: "watch")
        } catch { return .failure(WatchRewindStartFailure(error)) }
        inUse.insert(recording.id)
        do { try store.save(recording) } catch {
            inUse.remove(recording.id)
            var unsaved = recording
            unsaved.endedAt = recording.startedAt
            _ = await end(unsaved, client: client)
            return .failure(.storage)
        }
        return .success(recording)
    }

    func uploadPending(_ id: String, credential: WatchCredential?) async -> Parts? {
        guard !uploadingParts else { return nil }
        uploadingParts = true; defer { uploadingParts = false }
        guard let recording = try? store.recording(id) else { return .failing }
        guard recording.pendingParts > 0 else { return .sent }
        guard let credential, credential.owner == recording.owner else { return .failing }
        return await uploadParts(id, client: makeClient(credential))
    }

    func closePart(_ id: String) throws -> WatchRecording {
        var recording = try store.recording(id)
        if let stop = unsavedStops[id] {
            recording.endedAt = stop.at
            recording.endReason = stop.reason.rawValue
            recording.complete = true
            try store.save(recording)
            unsavedStops[id] = nil
        }
        guard var part = recording.openPart else { return recording }
        let url = store.audio(id, part: part.sequence)
        let bytes: Int
        do { bytes = try url.resourceValues(forKeys: [.fileSizeKey]).fileSize ?? -1 }
        catch let error as CocoaError where error.code == .fileReadNoSuchFile { bytes = 0 }
        if bytes != 0 {
            let file = try AVAudioFile(forReading: url)
            guard file.length >= 0, file.processingFormat.sampleRate > 0 else { throw CocoaError(.fileReadCorruptFile) }
            if file.length > 0 {
                part.endedAt = part.startedAt.addingTimeInterval(Double(file.length) / file.processingFormat.sampleRate)
                recording.parts.append(part)
            }
        }
        recording.openPart = nil
        try store.save(recording)
        if recording.parts.last?.sequence != part.sequence { try? store.removeAudio(id, part: part.sequence) }
        return recording
    }

    func markEnded(_ id: String, at endedAt: Date, reason: EchoSessionEndReason) {
        unsavedStops[id] = (endedAt, reason)
        do { _ = try closePart(id) }
        catch { ListeningDiagnostics.shared.error("watch.rewind.stop_save_failed", error, ["sessionId": id]) }
    }

    func finish(_ id: String, credential: WatchCredential?, uploadBudget: TimeInterval = RewindStopBudget.uploads,
                endTimeout: TimeInterval = RewindStopBudget.end) async -> Finished {
        inUse.insert(id); defer { inUse.remove(id) }
        guard let recording = try? closePart(id) else { return Finished(dropped: 0, ended: false, kept: true) }
        let client = credential.flatMap { $0.owner == recording.owner ? makeClient($0) : nil }
        var dropped = 0
        if recording.pendingParts > 0 {
            var outcome = Parts.failing
            if let client { outcome = await RewindDeadline.run(seconds: uploadBudget) { await self.uploadParts(id, client: client, keepIfClosed: true) } }
            switch outcome {
            case .sent: break
            case .consentRequired, .subscriptionRequired:
                dropped = (try? store.recording(id).pendingParts) ?? recording.pendingParts
            case .failing, .closed, .credentialRejected:
                return Finished(dropped: 0, ended: false, kept: true)
            }
        }
        var ended = false
        if let client { ended = await RewindDeadline.run(seconds: endTimeout) { await self.end(recording, client: client) } }
        try? store.removeAudio(id)
        if ended { try? store.remove(id) }
        return Finished(dropped: dropped, ended: ended)
    }

    @discardableResult
    func sendPendingEnds(credential: WatchCredential?, now: Date = Date()) async -> Int {
        guard !sendingEnds else { return 1 }
        sendingEnds = true
        defer { sendingEnds = false }
        var waiting = 0
        var queue = (try? store.recordings()) ?? []
        while !queue.isEmpty {
            var recording = queue.removeFirst()
            guard !inUse.contains(recording.id) else { continue }
            let window = recording.pendingParts > 0 || recording.openPart != nil ? RewindStopBudget.registrationWindow : RewindStopBudget.endRetryWindow
            guard recording.owner != nil, now < recording.plannedEndAt.addingTimeInterval(window) else {
                unsavedStops[recording.id] = nil
                try? store.remove(recording.id); continue
            }
            do {
                recording = try closePart(recording.id)
                if recording.endedAt == nil || !recording.complete {
                    recording.endedAt = recording.endedAt ?? min(now, recording.plannedEndAt)
                    recording.complete = true
                    try store.save(recording)
                }
            } catch { waiting += 1; continue }
            guard let credential, credential.owner == recording.owner else { waiting += 1; continue }
            switch await deliver(recording, client: makeClient(credential)) {
            case .done: try? store.remove(recording.id)
            case .waiting: waiting += 1
            case .split(let rest): queue.append(rest)
            }
        }
        return waiting
    }

    private func deliver(_ recording: WatchRecording, client: InstantClient) async -> Delivery {
        if var recovery = recording.recovery, !recovery.registered {
            guard let registered = await session(recording, client: client) else { return .waiting }
            guard case .open(let retention) = registered else { return .done }
            guard !recovery.deletesAudio || retention == RewindAudioChoice.delete.rawValue else {
                return await end(recording, client: client) ? .done : .waiting
            }
            recovery.registered = true
            var current = recording
            current.recovery = recovery
            do { try store.save(current) } catch { return .waiting }
        }
        switch await uploadParts(recording.id, client: client, keepIfClosed: true) {
        case .sent: break
        case .failing, .credentialRejected: return .waiting
        case .consentRequired, .subscriptionRequired: try? store.removeAudio(recording.id)
        case .closed:
            guard let closed = await session(recording, client: client) else { return .waiting }
            guard case .abandoned(let retention) = closed else { return .done }
            do {
                return try store.splitUnsent(recording.id, deletesAudio: retention == RewindAudioChoice.delete.rawValue).map { Delivery.split($0) } ?? .done
            } catch { return .waiting }
        }
        return await end(recording, client: client) ? .done : .waiting
    }

    private enum Session { case open(retention: String?), abandoned(retention: String?), refused }

    private func session(_ recording: WatchRecording, client: InstantClient) async -> Session? {
        do {
            let stored = try await client.startEchoSession(id: recording.id, startedAt: recording.startedAt, plannedEndAt: recording.plannedEndAt,
                                                           timeZone: recording.timeZone, source: "watch")
            if stored.status == "recording" { return .open(retention: stored.audioRetention) }
            return stored.endReason == "abandoned" ? .abandoned(retention: stored.audioRetention) : .refused
        } catch let error as InstantAPIError where (400..<500).contains(error.statusCode) && ![401, 408, 429].contains(error.statusCode) {
            return .refused
        } catch { return nil }
    }

    private func uploadParts(_ id: String, client: InstantClient, keepIfClosed: Bool = false) async -> Parts {
        while !Task.isCancelled {
            guard let recording = try? store.recording(id) else { return .failing }
            if keepIfClosed, recording.openPart != nil { return .failing }
            guard let part = recording.parts.first(where: { !$0.uploaded }) else { return .sent }
            switch await upload(part, of: recording, client: client) {
            case .closed where Task.isCancelled: return .failing
            case .closed where keepIfClosed: return .closed
            case .uploaded, .gone, .closed:
                do { try settle(part, of: id) } catch { return .failing }
            case .failed: return .failing
            case .credentialRejected: return .credentialRejected
            case .consentRequired: return .consentRequired
            case .subscriptionRequired: return .subscriptionRequired
            }
        }
        return .failing
    }

    private func settle(_ part: WatchRecording.Part, of id: String) throws {
        var recording = try store.recording(id)
        guard let index = recording.parts.firstIndex(where: { $0.sequence == part.sequence }) else { return }
        recording.parts[index].uploaded = true
        try store.save(recording)
        try store.removeAudio(id, part: part.sequence)
    }

    private func upload(_ part: WatchRecording.Part, of recording: WatchRecording, client: InstantClient) async -> PartResult {
        let audio: Data
        do { audio = try Data(contentsOf: store.audio(recording.id, part: part.sequence)) }
        catch let error as CocoaError where error.code == .fileReadNoSuchFile { return .gone }
        catch { return .failed }
        guard !audio.isEmpty else { return .gone }
        let payload: [String: Any] = ["batchId": part.batchId, "streamId": recording.id, "sequence": part.sequence, "sessionId": recording.id,
            "items": [["segmentId": part.segmentId, "startedAt": formatter.string(from: part.startedAt), "endedAt": formatter.string(from: part.endedAt), "mimeType": "audio/mp4", "audio": audio.base64EncodedString()]]]
        guard let body = try? JSONSerialization.data(withJSONObject: payload, options: [.sortedKeys]) else { return .failed }
        RewindEnergyMonitor.shared.count("uploadAttempts")
        RewindEnergyMonitor.shared.count("uploadAudioBytes", by: audio.count)
        do {
            let receipt = try await client.uploadListeningBatch(body)
            guard receipt.status == "accepted", receipt.batchId == part.batchId,
                  receipt.streamId == recording.id, receipt.sequence == part.sequence else { throw InstantClientError.invalidResponse }
            return .uploaded
        } catch let error as InstantAPIError where error.statusCode == 410 && error.code == "batch_deleted" {
            return .closed
        } catch {
            RewindEnergyMonitor.shared.count("uploadFailures")
            guard let failure = error as? InstantAPIError else { return .failed }
            if failure.statusCode == 401 { return .credentialRejected }
            if failure.statusCode == 403, failure.code == "ai_consent_required" { return .consentRequired }
            if failure.statusCode == 402 { return .subscriptionRequired }
            return .failed
        }
    }

    private func end(_ recording: WatchRecording, client: InstantClient) async -> Bool {
        let reason = recording.endReason.flatMap(EchoSessionEndReason.init(rawValue:)) ?? .manual
        do {
            _ = try await client.endEchoSession(id: recording.id, endedAt: recording.endedAt ?? min(Date(), recording.plannedEndAt), reason: reason)
            return true
        } catch let error as InstantAPIError where (400..<500).contains(error.statusCode) && ![401, 408, 429].contains(error.statusCode) {
            return true
        } catch { return false }
    }
}
