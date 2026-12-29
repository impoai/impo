import CryptoKit
import Foundation

/// The retry identity and account of a short Watch recording never change after transfer.
struct WatchQuestion: Codable, Equatable, Identifiable, Sendable {
    let id: String
    var owner: String?
    let createdAt: Date
    let timeZone: String

    init(owner: String?, id: String = UUID().uuidString.lowercased(), createdAt: Date = Date(), timeZone: String = TimeZone.current.identifier) {
        self.id = id; self.owner = owner; self.createdAt = createdAt; self.timeZone = timeZone
    }
    var isValid: Bool {
        UUID(uuidString: id) != nil && (owner == nil || (!owner!.isEmpty && owner!.utf16.count <= 2048)) &&
        createdAt.timeIntervalSince1970.isFinite && TimeZone(identifier: timeZone) != nil
    }
    var metadata: [String: Any] { ["watchVoiceQuestion": (try? JSONEncoder().encode(self)) ?? Data()] }
    init?(metadata: [String: Any]) {
        guard let data = metadata["watchVoiceQuestion"] as? Data, data.count <= 8192,
              let question = try? JSONDecoder().decode(Self.self, from: data), question.isValid, question.owner != nil else { return nil }
        self = question
    }
    func isNewer(than other: Self) -> Bool {
        createdAt == other.createdAt ? id > other.id : createdAt > other.createdAt
    }
}

struct StoredWatchQuestion: Codable, Equatable, Identifiable, Sendable {
    var question: WatchQuestion
    var audioDigest: String?
    var acceptedAt: Date?
    var deviceID: String?
    var incomingDigest: String?
    var incomingBytes: Int?
    var failure: WatchQuestionFailure?
    var direct: Bool?
    var id: String { question.id }
    var isPending: Bool { audioDigest != nil && acceptedAt == nil }
    var needsDelivery: Bool { isPending && failure?.stopsAutomaticRetry != true }
}

enum WatchQuestionFailure: String, Codable, Sendable {
    case connection, signIn, noSpeech, rejected
    var stopsAutomaticRetry: Bool { self == .noSpeech || self == .rejected }
}

struct WatchQuestionStatus: Codable, Equatable, Sendable {
    enum Phase: String, Codable, Sendable { case receiving, sending, waiting, sent, signIn, noSpeech, rejected }
    let id: String
    let owner: String
    let phase: Phase
    var offset: Int = 0
    var updatedAt: Date = Date()
    var metadata: [String: Any] { ["watchVoiceStatus": (try? JSONEncoder().encode(self)) ?? Data()] }
    init(id: String, owner: String, phase: Phase, offset: Int = 0) {
        self.id = id; self.owner = owner; self.phase = phase; self.offset = offset
    }
    init?(metadata: [String: Any]) {
        guard let data = metadata["watchVoiceStatus"] as? Data, data.count <= 8192,
              let status = try? JSONDecoder().decode(Self.self, from: data),
              UUID(uuidString: status.id) != nil, !status.owner.isEmpty,
              (0...WatchQuestionStore.maxAudioBytes).contains(status.offset), status.updatedAt.timeIntervalSince1970.isFinite else { return nil }
        self = status
    }
}

/// Bounded live messages bypass the OS-scheduled file queue. Each reply confirms
/// a durable prefix; only a separate server receipt confirms a Main Chat send.
struct WatchQuestionChunk: Sendable {
    static let maxBytes = 32 * 1024
    let question: WatchQuestion
    let offset: Int
    let total: Int
    let digest: String
    let audio: Data
    var metadata: [String: Any] {
        question.metadata.merging(["watchVoiceChunk": audio, "offset": offset, "total": total, "digest": digest]) { _, new in new }
    }
    init(question: WatchQuestion, offset: Int, total: Int, digest: String, audio: Data) {
        self.question = question; self.offset = offset; self.total = total; self.digest = digest; self.audio = audio
    }
    init?(metadata: [String: Any]) {
        guard let question = WatchQuestion(metadata: metadata), let offset = metadata["offset"] as? Int,
              let total = metadata["total"] as? Int, let digest = metadata["digest"] as? String,
              let audio = metadata["watchVoiceChunk"] as? Data else { return nil }
        self.init(question: question, offset: offset, total: total, digest: digest, audio: audio)
        guard isValid else { return nil }
    }
    var isValid: Bool {
        question.isValid && question.owner != nil && offset >= 0 && total > 0 && total <= WatchQuestionStore.maxAudioBytes &&
        !audio.isEmpty && audio.count <= Self.maxBytes && offset <= total - audio.count &&
        digest.count == 64 && digest.allSatisfy { "0123456789abcdef".contains($0) }
    }
}

@MainActor enum WatchQuestionLiveTransfer {
    static func send(_ record: StoredWatchQuestion, audio: Data, isCurrent: () -> Bool,
                     exchange: (WatchQuestionChunk) async throws -> WatchQuestionStatus,
                     progress: (WatchQuestionStatus) -> Void) async throws {
        guard let owner = record.question.owner, let digest = record.audioDigest,
              !audio.isEmpty, audio.count <= WatchQuestionStore.maxAudioBytes else { throw CocoaError(.fileReadCorruptFile) }
        var offset = 0
        while offset < audio.count {
            guard !Task.isCancelled, isCurrent() else { return }
            let end = min(offset + WatchQuestionChunk.maxBytes, audio.count)
            let chunk = WatchQuestionChunk(question: record.question, offset: offset, total: audio.count,
                digest: digest, audio: audio.subdata(in: offset..<end))
            let status = try await exchange(chunk)
            guard !Task.isCancelled, isCurrent() else { return }
            guard status.id == record.id, status.owner == owner else { throw CocoaError(.fileReadCorruptFile) }
            progress(status)
            if status.phase == .sent { return }
            guard status.offset > offset, status.offset <= audio.count else { throw CocoaError(.fileReadCorruptFile) }
            offset = status.offset
        }
    }
}

/// A latest-recording pointer is committed before obsolete audio is removed. The phone keeps a
/// per-account high-water mark, so late files and receipts cannot resurrect an older recording.
struct WatchQuestionStore: Sendable {
    private static let lock = NSLock()
    static let maxAudioBytes = 2 * 1024 * 1024
    let directory: URL
    init(directory: URL? = nil) throws {
        self.directory = try directory ?? FileManager.default.url(for: .applicationSupportDirectory, in: .userDomainMask, appropriateFor: nil, create: true)
            .appendingPathComponent("WatchVoiceQuestions", isDirectory: true)
        try FileManager.default.createDirectory(at: self.directory, withIntermediateDirectories: true,
            attributes: [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication])
        var url = self.directory; var values = URLResourceValues(); values.isExcludedFromBackup = true; try url.setResourceValues(values)
        // Complete cleanup if the process stopped after committing a replacement or a receipt.
        try Self.lock.withLock { try prune(read()) }
    }
    func audio(_ id: String) -> URL {
        precondition(UUID(uuidString: id) != nil)
        return directory.appendingPathComponent(id + ".m4a")
    }
    private var manifest: URL { directory.appendingPathComponent("latest.json") }
    private func read() throws -> [StoredWatchQuestion] {
        guard FileManager.default.fileExists(atPath: manifest.path) else { return [] }
        let records = try JSONDecoder().decode([StoredWatchQuestion].self, from: Data(contentsOf: manifest))
        guard records.allSatisfy({ $0.question.isValid }) else { throw CocoaError(.fileReadCorruptFile) }
        return records
    }
    private func save(_ records: [StoredWatchQuestion]) throws {
        try JSONEncoder().encode(records).write(to: manifest, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
        try prune(records)
    }
    private func prune(_ records: [StoredWatchQuestion]) throws {
        let retained = Set(records.filter { $0.acceptedAt == nil }.map { $0.id + ".m4a" })
        for file in try FileManager.default.contentsOfDirectory(at: directory, includingPropertiesForKeys: nil)
            where file.pathExtension == "m4a" && !retained.contains(file.lastPathComponent) {
            try FileManager.default.removeItem(at: file)
        }
    }
    func allRecords() throws -> [StoredWatchQuestion] { try Self.lock.withLock { try read() } }
    func records(owner: String) throws -> [StoredWatchQuestion] { try allRecords().filter { $0.question.owner == owner } }

    /// Watch-only: an unsent recording of this account stays first until `finish` replaces it.
    @discardableResult func begin(_ question: WatchQuestion) throws -> StoredWatchQuestion? {
        guard question.isValid else { throw CocoaError(.fileReadCorruptFile) }
        return try Self.lock.withLock {
            let waiting = try read().last { $0.needsDelivery && ($0.question.owner == nil || $0.question.owner == question.owner) }
            try save([waiting, StoredWatchQuestion(question: question)].compactMap { $0 })
            return waiting
        }
    }
    func finish(_ question: WatchQuestion, file: URL) throws {
        guard let record = try receive(question, file: file) else { return }
        try Self.lock.withLock { try save([record]) }
    }
    /// Phone: a start announcement fences delayed transfers before the new audio is ready.
    @discardableResult func announce(_ question: WatchQuestion) throws -> StoredWatchQuestion? {
        guard question.isValid else { throw CocoaError(.fileReadCorruptFile) }
        return try Self.lock.withLock {
            var records = try read()
            if let existing = records.first(where: { $0.id == question.id }) {
                guard existing.question == question else { throw CocoaError(.fileWriteFileExists) }
                return existing
            }
            if let existing = records.first(where: { $0.question.owner == question.owner }), !question.isNewer(than: existing.question) { return nil }
            records.removeAll { $0.question.owner == question.owner }
            let record = StoredWatchQuestion(question: question); records.append(record)
            try save(records); return record
        }
    }
    /// WCSession's temporary file must be copied before its delegate returns.
    @discardableResult func receive(_ question: WatchQuestion, file: URL) throws -> StoredWatchQuestion? {
        guard question.isValid else { throw CocoaError(.fileReadCorruptFile) }
        return try Self.lock.withLock {
            var records = try read()
            if let existing = records.first(where: { $0.question.owner == question.owner }), existing.id != question.id,
               !question.isNewer(than: existing.question) { return nil }
            let existing = records.first { $0.id == question.id }
            if let existing, existing.question != question { throw CocoaError(.fileWriteFileExists) }
            if let existing, existing.acceptedAt != nil { return existing }
            let size = try file.resourceValues(forKeys: [.fileSizeKey]).fileSize ?? 0
            guard size > 0, size <= Self.maxAudioBytes else { throw CocoaError(.fileReadCorruptFile) }
            let data = try Data(contentsOf: file)
            let digest = SHA256.hash(data: data).map { String(format: "%02x", $0) }.joined()
            if let previous = existing?.audioDigest, previous != digest { throw CocoaError(.fileWriteFileExists) }
            if let previous = existing?.incomingDigest, previous != digest { throw CocoaError(.fileWriteFileExists) }
            try data.write(to: audio(question.id), options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
            var record = existing ?? StoredWatchQuestion(question: question); record.audioDigest = digest
            records.removeAll { $0.question.owner == question.owner }; records.append(record)
            try save(records); return record
        }
    }
    @discardableResult func receive(_ chunk: WatchQuestionChunk) throws -> StoredWatchQuestion? {
        guard chunk.isValid else { throw CocoaError(.fileReadCorruptFile) }
        return try Self.lock.withLock {
            let question = chunk.question
            var records = try read()
            if let latest = records.first(where: { $0.question.owner == question.owner }), latest.id != question.id,
               !question.isNewer(than: latest.question) { return nil }
            var record = records.first(where: { $0.id == question.id }) ?? StoredWatchQuestion(question: question)
            guard record.question == question,
                  record.incomingDigest == nil || record.incomingDigest == chunk.digest,
                  record.incomingBytes == nil || record.incomingBytes == chunk.total,
                  record.audioDigest == nil || record.audioDigest == chunk.digest else { throw CocoaError(.fileWriteFileExists) }
            if record.acceptedAt != nil || record.audioDigest != nil { return record }
            record.incomingDigest = chunk.digest; record.incomingBytes = chunk.total
            let url = audio(question.id)
            let previous = FileManager.default.fileExists(atPath: url.path) ? try Data(contentsOf: url) : Data()
            // A lost reply can resend a prefix. Never append duplicates or accept a hole.
            guard previous.count >= chunk.offset else { throw CocoaError(.fileReadCorruptFile) }
            let end = chunk.offset + chunk.audio.count
            if previous.count >= end {
                guard previous[chunk.offset..<end] == chunk.audio else { throw CocoaError(.fileWriteFileExists) }
            } else {
                guard previous.count == chunk.offset else { throw CocoaError(.fileReadCorruptFile) }
                let next = previous + chunk.audio
                if next.count == chunk.total {
                    guard SHA256.hash(data: next).map({ String(format: "%02x", $0) }).joined() == chunk.digest else { throw CocoaError(.fileReadCorruptFile) }
                    record.audioDigest = chunk.digest
                }
                // Commit identity before audio, so cleanup after a crash retains this clip.
                records.removeAll { $0.question.owner == question.owner }; records.append(record)
                var preparing = record; preparing.audioDigest = nil
                try save(records.map { $0.id == record.id ? preparing : $0 })
                try next.write(to: url, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
            }
            // Recover a final chunk whose bytes committed before its receipt manifest.
            let current = try Data(contentsOf: url)
            if current.count == chunk.total {
                guard SHA256.hash(data: current).map({ String(format: "%02x", $0) }).joined() == chunk.digest else { throw CocoaError(.fileReadCorruptFile) }
                record.audioDigest = chunk.digest
            }
            records.removeAll { $0.question.owner == question.owner }; records.append(record)
            try save(records); return record
        }
    }
    func status(id: String, owner: String) throws -> WatchQuestionStatus? {
        try Self.lock.withLock {
            guard let record = try read().first(where: { $0.id == id && $0.question.owner == owner }) else { return nil }
            let phase: WatchQuestionStatus.Phase
            if record.acceptedAt != nil { phase = .sent }
            else if let failure = record.failure {
                phase = switch failure { case .connection: .waiting; case .signIn: .signIn; case .noSpeech: .noSpeech; case .rejected: .rejected }
            } else { phase = record.isPending ? .sending : .receiving }
            let bytes = (try? audio(id).resourceValues(forKeys: [.fileSizeKey]).fileSize) ?? 0
            return WatchQuestionStatus(id: id, owner: owner, phase: phase, offset: bytes)
        }
    }
    func setFailure(id: String, owner: String, failure: WatchQuestionFailure?) throws {
        try Self.lock.withLock {
            var records = try read()
            guard let index = records.firstIndex(where: { $0.id == id && $0.question.owner == owner }), records[index].acceptedAt == nil else { return }
            records[index].failure = failure; try save(records)
        }
    }
    func sendDirectly(id: String) throws {
        try Self.lock.withLock {
            var records = try read()
            guard let index = records.firstIndex(where: { $0.id == id }), records[index].acceptedAt == nil else { return }
            records[index].direct = true; try save(records)
        }
    }
    func discard(id: String) throws {
        try Self.lock.withLock { try save(read().filter { $0.id != id }) }
    }
    func bindOwner(id: String, owner: String) throws {
        guard !owner.isEmpty else { throw CocoaError(.fileReadCorruptFile) }
        try Self.lock.withLock {
            var records = try read()
            guard let index = records.firstIndex(where: { $0.id == id }), records[index].question.owner == nil else { return }
            records[index].question.owner = owner
            try save(records)
        }
    }
    func audioData(id: String, owner: String) throws -> Data? {
        try Self.lock.withLock {
            guard let record = try read().first(where: { $0.id == id && $0.question.owner == owner }), record.isPending else { return nil }
            return try Data(contentsOf: audio(id))
        }
    }
    @discardableResult func accept(id: String, owner: String) throws -> Bool {
        try Self.lock.withLock {
            var records = try read()
            guard let index = records.firstIndex(where: { $0.id == id && $0.question.owner == owner }), records[index].acceptedAt == nil else { return false }
            records[index].acceptedAt = Date(); try save(records); return true
        }
    }
    @discardableResult func bindDevice(id: String, owner: String, deviceID: String) throws -> Bool {
        guard !deviceID.isEmpty else { throw CocoaError(.fileReadCorruptFile) }
        return try Self.lock.withLock {
            var records = try read()
            guard let index = records.firstIndex(where: { $0.id == id && $0.question.owner == owner }) else { return false }
            guard records[index].deviceID == nil || records[index].deviceID == deviceID else { throw CocoaError(.fileWriteFileExists) }
            records[index].deviceID = deviceID; try save(records); return true
        }
    }
}

/// Ignore the production development identity accidentally broadcast before auth
/// restoration by older builds. Real account scopes and explicit local servers stay intact.
enum WatchQuestionAccount {
    static func owner(_ value: String?) -> String? {
        guard let value, !value.isEmpty else { return nil }
        let suffix = "|instant-dev-alice"
        if value.hasSuffix(suffix) {
            let endpoint = String(value.dropLast(suffix.count))
            guard let host = URL(string: endpoint)?.host?.lowercased(), isLocalHost(host) else { return nil }
        }
        return value
    }
    static func isLocalHost(_ host: String) -> Bool {
        if ["localhost", "127.0.0.1", "::1", "[::1]"].contains(host) { return true }
        if host.hasSuffix(".local") {
            let labels = host.split(separator: ".", omittingEmptySubsequences: false)
            let allowed = CharacterSet(charactersIn: "abcdefghijklmnopqrstuvwxyz0123456789-")
            return host.count <= 253 && labels.count >= 2 && labels.allSatisfy { label in
                !label.isEmpty && label.count <= 63 && label.first != "-" && label.last != "-"
                    && label.unicodeScalars.allSatisfy(allowed.contains)
            }
        }
        let labels = host.split(separator: ".", omittingEmptySubsequences: false)
        guard labels.count == 4 else { return false }
        var bytes: [Int] = []
        for label in labels {
            guard let value = Int(label), (0...255).contains(value), String(value) == label else { return false }
            bytes.append(value)
        }
        return bytes[0] == 10 || (bytes[0] == 172 && (16...31).contains(bytes[1]))
            || (bytes[0] == 192 && bytes[1] == 168)
    }
}
