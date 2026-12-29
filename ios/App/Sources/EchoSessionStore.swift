import Foundation
import InstantClient

/// A durable recording intent. Audio parts are transport details of one session.
struct LocalEchoSession: Codable, Identifiable, Equatable {
    let id: String
    let startedAt: Date
    let plannedEndAt: Date
    let timeZone: String
    var endedAt: Date?
    var reason: EchoSessionEndReason = .manual
    var delivery: RewindLocalDelivery?
    var isRegistered: Bool { delivery.map { $0.state == .registered } ?? true }
}

struct RewindLocalDelivery: Codable, Equatable {
    enum State: String, Codable { case waiting, registered, unavailable }
    var state: State = .waiting
    let audioChoice: RewindAudioChoice?
    var confirmAudioChoice: Bool?
    var recovered: Bool?
}

struct EchoSessionStore {
    let store: ListeningStore
    private var directory: URL { store.directory.appendingPathComponent("Sessions", isDirectory: true) }
    func sessions() throws -> [LocalEchoSession] {
        try prepare()
        return try FileManager.default.contentsOfDirectory(at: directory, includingPropertiesForKeys: nil)
            .filter { $0.pathExtension == "json" }
            .map { try JSONDecoder().decode(LocalEchoSession.self, from: Data(contentsOf: $0)) }
            .sorted { $0.startedAt < $1.startedAt }
    }
    func session(_ id: String) throws -> LocalEchoSession {
        try JSONDecoder().decode(LocalEchoSession.self, from: Data(contentsOf: directory.appendingPathComponent(id + ".json")))
    }

    func recoverInterrupted() throws -> Bool {
        let keptSessions = try sessions()
        let queued = Set(keptSessions.filter { $0.delivery != nil }.map(\.id))
        let recordings = try store.recordings()
        let retained = recordings.filter { $0.listeningSessionId.map(queued.contains) == true }
        try ListeningBatchStore(store: store).discardAll(except: queued)
        store.discardAll(except: Set(retained.map(\.id)))
        _ = finalizePending(retained)
        let recovered = try store.recordings()
        for var session in keptSessions where session.endedAt == nil {
            if session.delivery != nil {
                let lastEnd = recovered.filter { $0.listeningSessionId == session.id }.map(\.endedAt).max()
                session.endedAt = min(max(lastEnd ?? session.startedAt, session.startedAt), session.plannedEndAt)
            } else {
                session.endedAt = min(Date(), session.plannedEndAt)
            }
            try save(session)
        }
        return keptSessions.contains { $0.endedAt == nil }
    }

    func finalizePending(_ recordings: [PendingRecording]) -> Bool {
        var complete = true
        for var item in recordings where !item.ready {
            do { try ListeningSegmentWriter.finalize(&item, store: store) }
            catch {
                complete = false
                ListeningDiagnostics.shared.error("segment.recovery_failed", error, ["segmentId": item.id])
            }
        }
        return complete
    }

    func splitUnsent(_ session: LocalEchoSession, audioChoice: RewindAudioChoice?) throws -> LocalEchoSession? {
        let recordings = try store.recordings().filter { $0.listeningSessionId == session.id }
        guard recordings.allSatisfy(\.ready),
              let first = recordings.map(\.startedAt).min(), let last = recordings.map(\.endedAt).max(), last > first,
              session.delivery?.recovered != true, Date() < last.addingTimeInterval(RewindStopBudget.registrationWindow) else { return nil }
        let rest = LocalEchoSession(id: UUID().uuidString.lowercased(), startedAt: first, plannedEndAt: last, timeZone: session.timeZone,
            endedAt: last, reason: session.reason, delivery: RewindLocalDelivery(audioChoice: audioChoice, recovered: true))
        try save(rest)
        ListeningBatchStore(store: store).discard(sessionID: session.id)
        for var recording in recordings {
            recording.listeningSessionId = rest.id
            try store.save(recording)
        }
        try remove(session.id)
        return rest
    }

    func save(_ session: LocalEchoSession) throws {
        try prepare()
        try JSONEncoder().encode(session).write(to: directory.appendingPathComponent(session.id + ".json"),
            options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
    }
    private func prepare() throws {
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true,
            attributes: [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication])
    }
    func remove(_ id: String) throws {
        let url = directory.appendingPathComponent(id + ".json")
        if FileManager.default.fileExists(atPath: url.path) { try FileManager.default.removeItem(at: url) }
    }
}
