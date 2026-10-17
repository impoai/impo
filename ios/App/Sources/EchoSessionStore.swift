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
    var batchIds: [String]?
    /// Parts sealed and uploaded while recording; the manifest written on stop includes them.
    var liveBatchIds: [String]? = nil
    /// The server has the session (contracts/echo-sessions.md, Starting). No part uploads before this is true.
    var registered = false
    var synced = false
    var source = "iPhone"
    /// The server's name for where the sound came from (contracts/echo-sessions.md, Sources).
    var serverSource: String { source == "Apple Watch" ? "watch" : "phone" }

    init(id: String, startedAt: Date, plannedEndAt: Date, timeZone: String, endedAt: Date? = nil, reason: EchoSessionEndReason = .manual,
         batchIds: [String]? = nil, liveBatchIds: [String]? = nil, registered: Bool = false, synced: Bool = false, source: String = "iPhone") {
        self.id = id; self.startedAt = startedAt; self.plannedEndAt = plannedEndAt; self.timeZone = timeZone; self.endedAt = endedAt; self.reason = reason
        self.batchIds = batchIds; self.liveBatchIds = liveBatchIds; self.registered = registered; self.synced = synced; self.source = source
    }

    private enum CodingKeys: String, CodingKey { case id, startedAt, plannedEndAt, timeZone, endedAt, reason, batchIds, liveBatchIds, registered, synced, source }
    /// A file written by an earlier build lacks the fields added since; each takes its default instead of failing the whole store.
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decode(String.self, forKey: .id)
        startedAt = try c.decode(Date.self, forKey: .startedAt)
        plannedEndAt = try c.decode(Date.self, forKey: .plannedEndAt)
        timeZone = try c.decode(String.self, forKey: .timeZone)
        endedAt = try c.decodeIfPresent(Date.self, forKey: .endedAt)
        reason = try c.decodeIfPresent(EchoSessionEndReason.self, forKey: .reason) ?? .manual
        batchIds = try c.decodeIfPresent([String].self, forKey: .batchIds)
        liveBatchIds = try c.decodeIfPresent([String].self, forKey: .liveBatchIds)
        registered = try c.decodeIfPresent(Bool.self, forKey: .registered) ?? false
        synced = try c.decodeIfPresent(Bool.self, forKey: .synced) ?? false
        source = try c.decodeIfPresent(String.self, forKey: .source) ?? "iPhone"
    }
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
    func save(_ session: LocalEchoSession) throws {
        try prepare()
        try JSONEncoder().encode(session).write(to: directory.appendingPathComponent(session.id + ".json"),
            options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
    }
    private func prepare() throws {
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true,
            attributes: [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication])
    }
    /// Recover an interrupted capture without opening a microphone or announcing a live session.
    func recover() throws {
        let batches = try ListeningBatchStore(store: store).batches()
        let legacyId = UUID().uuidString.lowercased()
        for var item in try store.recordings() where item.listeningSessionId == nil {
            item.listeningSessionId = batches.first(where: { $0.segmentIDs.contains(item.id) })?.sessionId ?? legacyId
            try store.save(item)
        }
        let recordings = try store.recordings()
        var known = try sessions()
        for id in Set(recordings.compactMap(\.listeningSessionId)) where !known.contains(where: { $0.id == id }) && !FileManager.default.fileExists(atPath: store.directory.appendingPathComponent(".importing-" + id).path) {
            let items = recordings.filter { $0.listeningSessionId == id }
            guard let start = items.map(\.startedAt).min(), let end = items.map(\.endedAt).max() else { continue }
            let session = LocalEchoSession(id: id, startedAt: start, plannedEndAt: max(start.addingTimeInterval(1), end),
                timeZone: TimeZone.current.identifier, endedAt: end, source: "Recovered")
            try save(session); known.append(session)
        }
        for var session in known where session.endedAt == nil {
            session.endedAt = min(session.plannedEndAt, max(session.startedAt, recordings.filter { $0.listeningSessionId == session.id }.map(\.endedAt).max() ?? session.startedAt))
            try save(session)
        }
    }
}
