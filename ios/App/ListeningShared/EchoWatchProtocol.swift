import Foundation
import CryptoKit

/// Wraps Foundation callback values for a single explicit hop to their owning actor.
struct UncheckedSendable<T>: @unchecked Sendable { let value: T }

/// Phone ownership is authoritative even while its matching credential is in transit.
/// With no newer explicit context, a previously paired credential still permits offline use.
struct WatchRewindAccount: Equatable, Sendable {
    let hasPhoneContext: Bool
    let phoneOwner: String?
    let credentialOwner: String?

    var recordingOwner: String? { hasPhoneContext ? phoneOwner : credentialOwner }
    var credentialIsCurrent: Bool { credentialOwner != nil && credentialOwner == recordingOwner }
    var needsCredential: Bool { !credentialIsCurrent && (!hasPhoneContext || phoneOwner != nil) }
    func acceptsCredential(owner: String) -> Bool { !hasPhoneContext || owner == phoneOwner }
    /// A paused Rewind may record again only for the account it started with.
    func mayContinue(recordingOwnedBy owner: String?) -> Bool { owner == recordingOwner }
}

struct WatchRecording: Codable, Sendable, Identifiable, Equatable {
    struct Part: Codable, Sendable, Equatable {
        let sequence: Int
        let batchId: String
        let segmentId: String
        let startedAt: Date
        var endedAt: Date
        var uploaded = false
        var byteCount: Int?
        var checksum: String?
        init(sequence: Int, startedAt: Date, endedAt: Date) {
            self.sequence = sequence; self.batchId = UUID().uuidString.lowercased(); self.segmentId = UUID().uuidString.lowercased()
            self.startedAt = startedAt; self.endedAt = endedAt
        }
    }
    struct Recovery: Codable, Sendable, Equatable {
        var registered = false
        let deletesAudio: Bool
    }
    let id: String
    let startedAt: Date
    let plannedEndAt: Date
    let timeZone: String
    /// The verified account at capture start; unknown historical ownership is retained, never guessed later.
    var owner: String?
    var noteGrant: String?
    var endedAt: Date?
    var endReason: String?
    /// The microphone is done: no more parts will be added.
    var complete = false
    var parts: [Part] = []
    var openPart: Part?
    var recovery: Recovery?

    var duration: TimeInterval { parts.reduce(0) { $0 + $1.endedAt.timeIntervalSince($1.startedAt) } }
    var pendingParts: Int { parts.filter { !$0.uploaded }.count }
    var uploadedParts: Int { parts.count - pendingParts }

    init(id: String = UUID().uuidString.lowercased(), startedAt: Date, plannedEndAt: Date, timeZone: String, owner: String?) {
        self.id = id; self.startedAt = startedAt; self.plannedEndAt = plannedEndAt; self.timeZone = timeZone; self.owner = owner
    }
    private enum CodingKeys: String, CodingKey { case id, startedAt, plannedEndAt, timeZone, owner, noteGrant, endedAt, endReason, complete, parts, openPart, recovery }
    /// A file from an earlier build lacks the fields added since; each takes its default.
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decode(String.self, forKey: .id)
        startedAt = try c.decode(Date.self, forKey: .startedAt)
        plannedEndAt = try c.decode(Date.self, forKey: .plannedEndAt)
        timeZone = try c.decode(String.self, forKey: .timeZone)
        owner = try c.decodeIfPresent(String.self, forKey: .owner)
        noteGrant = try c.decodeIfPresent(String.self, forKey: .noteGrant)
        endedAt = try c.decodeIfPresent(Date.self, forKey: .endedAt)
        endReason = try c.decodeIfPresent(String.self, forKey: .endReason)
        complete = try c.decodeIfPresent(Bool.self, forKey: .complete) ?? false
        parts = try c.decodeIfPresent([Part].self, forKey: .parts) ?? []
        openPart = try c.decodeIfPresent(Part.self, forKey: .openPart)
        recovery = try c.decodeIfPresent(Recovery.self, forKey: .recovery)
    }
}

struct WatchRecordingStore: Sendable {
    let directory: URL
    init(directory: URL? = nil) throws {
        self.directory = try directory ?? FileManager.default.url(for: .applicationSupportDirectory, in: .userDomainMask, appropriateFor: nil, create: true)
            .appendingPathComponent("WatchRecordings", isDirectory: true)
        try FileManager.default.createDirectory(at: self.directory, withIntermediateDirectories: true,
            attributes: [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication])
        var url = self.directory; var values = URLResourceValues(); values.isExcludedFromBackup = true; try url.setResourceValues(values)
    }
    /// One AAC file per part.
    func audio(_ id: String, part sequence: Int) -> URL { directory.appendingPathComponent("\(id)-\(sequence).m4a") }
    private func metadata(_ id: String) -> URL { directory.appendingPathComponent(id + ".json") }
    func recording(_ id: String) throws -> WatchRecording {
        try JSONDecoder().decode(WatchRecording.self, from: Data(contentsOf: metadata(id)))
    }
    /// Both writers run on MainActor, but an uploader holds a snapshot across
    /// network awaits. Merge monotonic progress before replacing the record.
    func save(_ recording: WatchRecording) throws {
        var merged = recording
        if FileManager.default.fileExists(atPath: metadata(recording.id).path) {
            let current = try self.recording(recording.id)
            if let owner = current.owner {
                guard recording.owner == nil || recording.owner == owner else { throw CocoaError(.fileWriteNoPermission) }
                merged.owner = owner
            }
            merged.complete = current.complete || recording.complete
            merged.endedAt = [current.endedAt, recording.endedAt].compactMap { $0 }.max()
            merged.endReason = recording.endReason ?? current.endReason
            var parts = Dictionary(uniqueKeysWithValues: current.parts.map { ($0.sequence, $0) })
            for var part in recording.parts {
                if let existing = parts[part.sequence] {
                    guard existing.batchId == part.batchId, existing.segmentId == part.segmentId else { throw CocoaError(.fileWriteUnknown) }
                    part.uploaded = part.uploaded || existing.uploaded
                    part.checksum = existing.checksum ?? part.checksum
                    part.byteCount = existing.byteCount ?? part.byteCount
                }
                parts[part.sequence] = part
            }
            merged.parts = parts.values.sorted { $0.sequence < $1.sequence }
        }
        try JSONEncoder().encode(merged).write(to: metadata(recording.id), options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
    }
    func splitUnsent(_ id: String, deletesAudio: Bool) throws -> WatchRecording? {
        let closed = try recording(id)
        let unsent = closed.parts.filter { !$0.uploaded && FileManager.default.fileExists(atPath: audio(id, part: $0.sequence).path) }
        guard closed.recovery == nil, let first = unsent.map(\.startedAt).min(), let last = unsent.map(\.endedAt).max(), last > first else { return nil }
        var rest = WatchRecording(startedAt: first, plannedEndAt: last, timeZone: closed.timeZone, owner: closed.owner)
        rest.endedAt = last; rest.endReason = closed.endReason; rest.complete = true
        rest.parts = unsent.map { .init(sequence: $0.sequence, startedAt: $0.startedAt, endedAt: $0.endedAt) }
        rest.recovery = .init(deletesAudio: deletesAudio)
        try save(rest)
        for part in unsent { try FileManager.default.moveItem(at: audio(id, part: part.sequence), to: audio(rest.id, part: part.sequence)) }
        try remove(id)
        return rest
    }
    func recordings() throws -> [WatchRecording] {
        try FileManager.default.contentsOfDirectory(at: directory, includingPropertiesForKeys: nil)
            .filter { $0.pathExtension == "json" }.map { try JSONDecoder().decode(WatchRecording.self, from: Data(contentsOf: $0)) }
            .sorted { $0.startedAt < $1.startedAt }
    }
    /// The audio of an uploaded part goes at once; the record keeps the part's times.
    func removeAudio(_ id: String, part sequence: Int) throws {
        let url = audio(id, part: sequence)
        if FileManager.default.fileExists(atPath: url.path) { try FileManager.default.removeItem(at: url) }
    }
    func removeAudio(_ id: String) throws {
        let files = try FileManager.default.contentsOfDirectory(at: directory, includingPropertiesForKeys: nil)
            .filter { $0.lastPathComponent.hasPrefix(id + "-") }
        for url in files { try FileManager.default.removeItem(at: url) }
    }
    func remove(_ id: String) throws {
        let files = try FileManager.default.contentsOfDirectory(at: directory, includingPropertiesForKeys: nil)
            .filter { $0.lastPathComponent == id + ".json" || $0.lastPathComponent.hasPrefix(id + "-") }
        for url in files { try FileManager.default.removeItem(at: url) }
    }
}

/// The bounded timer never turns into an elapsed-time counter after the deadline.
struct WatchRewindCountdown: Equatable, Sendable {
    let startedAt: Date
    let plannedEndAt: Date
    var interval: ClosedRange<Date> { startedAt...plannedEndAt }

    init?(startedAt: Date, plannedEndAt: Date) {
        guard startedAt.timeIntervalSince1970.isFinite, plannedEndAt.timeIntervalSince1970.isFinite,
              plannedEndAt > startedAt else { return nil }
        self.startedAt = startedAt; self.plannedEndAt = plannedEndAt
    }
}

/// What the watch-face complication reads: the active Rewind's timer bounds, and whether it is paused.
/// Written by the watch app and read by its widget through `group.ai.impo.watch`.
/// Both watch targets must retain the matching App Groups entitlement and provisioning profile.
/// State written before pausing existed has no `paused` key and reads as recording.
enum WatchComplicationState {
    static let group = "group.ai.impo.watch"
    static let kind = "ai.impo.echo.start"
    private static let key = "rewind.countdown"

    enum Display: Equatable, Sendable {
        case idle
        case recording(WatchRewindCountdown)
        /// A Rewind is on but not recording: the complication opens the app instead of offering a new one.
        case paused(WatchRewindCountdown)

        var countdown: WatchRewindCountdown? {
            switch self {
            case .idle: nil
            case .recording(let countdown), .paused(let countdown): countdown
            }
        }
    }

    static func display(at now: Date = .now, defaults: UserDefaults? = UserDefaults(suiteName: group)) -> Display {
        guard let values = defaults?.dictionary(forKey: key),
              let start = values["startedAt"] as? Double, let end = values["plannedEndAt"] as? Double,
              let countdown = WatchRewindCountdown(startedAt: Date(timeIntervalSince1970: start), plannedEndAt: Date(timeIntervalSince1970: end)),
              countdown.startedAt <= now, now < countdown.plannedEndAt else { return .idle }
        return values["paused"] as? Bool == true ? .paused(countdown) : .recording(countdown)
    }

    /// The countdown of a Rewind that is recording now; nil while idle or paused.
    static func countdown(at now: Date = .now, defaults: UserDefaults? = UserDefaults(suiteName: group)) -> WatchRewindCountdown? {
        if case .recording(let countdown) = display(at: now, defaults: defaults) { return countdown }
        return nil
    }

    static func write(recording: WatchRecording?, paused: Bool = false, defaults: UserDefaults? = UserDefaults(suiteName: group)) {
        guard let defaults else { return }
        defaults.removeObject(forKey: "rewind.startedAt")
        guard let recording, !recording.complete, recording.endedAt == nil,
              let countdown = WatchRewindCountdown(startedAt: recording.startedAt, plannedEndAt: recording.plannedEndAt) else {
            defaults.removeObject(forKey: key)
            return
        }
        // Publish the bounds and the pause together so another process cannot read a mixed session.
        var values: [String: Any] = ["startedAt": countdown.startedAt.timeIntervalSince1970,
                                     "plannedEndAt": countdown.plannedEndAt.timeIntervalSince1970]
        if paused { values["paused"] = true }
        defaults.set(values, forKey: key)
    }
}

struct RewindHandoff: Codable, Equatable, Sendable {
    static let version = 1
    static let fileKey = "localRewindFileV1"
    static let finalKey = "localRewindManifestV1"
    static let ackKey = "localRewindReceiptV1"
    static let deletedKey = "localRewindRemovedV1"

    let noteGrant: String?
    let owner: String
    let id: String
    let start: Date
    let zone: String
    let sequence: Int
    let segment: String?
    let from: Date
    let to: Date
    let bytes: Int
    let checksum: String
    let count: Int?
    var key: String { id + "-" + String(sequence) }
    var valid: Bool {
        guard owner.count == 64, UUID(uuidString: id)?.uuidString.lowercased() == id,
              TimeZone(identifier: zone) != nil, checksum.count == 64, to >= from else { return false }
        if sequence == 0 { return segment == nil && bytes == 0 && (count ?? 0) > 0 && from == start }
        guard let segment else { return false }
        return UUID(uuidString: segment)?.uuidString.lowercased() == segment && count == nil &&
            sequence > 0 && bytes > 0 && bytes <= 1_048_576 && to > from && to.timeIntervalSince(from) <= 301
    }
    static func hash(_ bytes: Data) -> String {
        SHA256.hash(data: bytes).map { String(format: "%02x", $0) }.joined()
    }
    static func digest(_ parts: [(Int, String, String)]) -> String {
        hash(Data(parts.map { "\($0.0):\($0.1):\($0.2)" }.joined(separator: "\n").utf8))
    }
    static func read(_ metadata: [String: Any]?, key: String) -> Self? {
        guard let data = metadata?[key] as? Data, data.count <= 4_096,
              let value = try? JSONDecoder().decode(Self.self, from: data), value.valid else { return nil }
        return value
    }
    func metadata(_ key: String) throws -> [String: Any] { [key: try JSONEncoder().encode(self)] }

    init?(_ recording: WatchRecording, part: WatchRecording.Part?) {
        guard let account = recording.owner else { return nil }
        owner = Self.hash(Data(account.utf8))
        noteGrant = recording.noteGrant
        id = recording.id
        start = recording.startedAt
        zone = recording.timeZone
        if let part {
            guard let size = part.byteCount, let sha = part.checksum else { return nil }
            sequence = part.sequence
            segment = part.segmentId
            from = part.startedAt
            to = part.endedAt
            bytes = size
            checksum = sha
            count = nil
        } else {
            guard recording.complete, let end = recording.endedAt, recording.openPart == nil,
                  recording.parts.allSatisfy({ $0.checksum != nil }) else { return nil }
            sequence = 0
            segment = nil
            from = start
            to = max(end, recording.parts.last?.endedAt ?? start)
            bytes = 0
            checksum = Self.digest(recording.parts.map { ($0.sequence, $0.segmentId, $0.checksum ?? "") })
            count = recording.parts.count
        }
        guard valid else { return nil }
    }
}
