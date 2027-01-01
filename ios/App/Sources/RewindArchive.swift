import AVFoundation
import CryptoKit
import Foundation
import InstantClient
import Observation

struct RewindHeader: Codable, Identifiable, Sendable {
    let id: String
    let start: Date
    let timeZone: String
    let watch: Bool
    var language: String
    var noteGrant: String?
    var end: Date?
    var interrupted = false
    var expected: Int?
    var manifest: String?
    var received = false
    var frozen = false
    var complete: Bool { end != nil && (!watch || received) }
}

struct RewindClip: Identifiable, Sendable {
    let audio: PendingRecording
    var result: RewindText?
    var id: String { audio.id }
    var visibleText: String? {
        guard let text = result?.text, text.contains(where: { !$0.isWhitespace }) else { return nil }
        return text
    }
    var pending: Bool { audio.ready && (result == nil || result?.replacing == true) }
    var failed: Bool { result?.failed == true || (result != nil && result?.text == nil && !pending) }
    var seconds: Double { max(0, audio.endedAt.timeIntervalSince(audio.startedAt)) }
}

struct RewindSnapshot: Sendable {
    var header: RewindHeader
    var clips: [RewindClip]
    var detached: [RewindClip] = []
    var damaged = false
}

@MainActor @Observable
final class LocalRewind: Identifiable {
    nonisolated let id: String
    let archive: RewindArchive
    private(set) var header: RewindHeader
    private(set) var clips: [RewindClip]
    private(set) var detached: [RewindClip]
    var transcriptClips: [RewindClip] {
        let readable = clips.filter { $0.visibleText != nil }
        guard !detached.isEmpty else { return readable }
        return (readable + detached).sorted { $0.audio.startedAt < $1.audio.startedAt }
    }
    private(set) var duration: Double
    var damaged: Bool
    var jobs: [RewindGrant] = []
    private(set) var delivery = DeviceNoteDelivery()
    private(set) var deliveryUnreadable = false
    var recognizing: String?
    var unavailable: RewindSpeech.State?
    var deleted = false
    var summaryJobs: [RewindGrant] {
        let all = jobs.filter { $0.purpose == .summary }
        guard let last = all.last else { return [] }
        return all.filter { $0.summaryBatch == last.summaryBatch }
    }
    var summary: String { summaryJobs.compactMap(\.savedSummary).joined(separator: "\n\n") }
    var earlierSummaries: [String] {
        let all = jobs.filter { $0.purpose == .summary }
        guard let last = all.last else { return [] }
        var previous = [String]()
        var batch: String?
        for job in all where job.summaryBatch != last.summaryBatch {
            guard let text = job.savedSummary else { continue }
            if batch == job.summaryBatch, !previous.isEmpty { previous[previous.count - 1] += "\n\n" + text }
            else { previous.append(text); batch = job.summaryBatch }
        }
        return Array(previous.reversed())
    }
    var summaryComplete: Bool {
        let latest = summaryJobs
        return !latest.isEmpty && latest.allSatisfy { $0.savedSummary != nil && $0.summaryPartial != true && $0.phase != .failed }
    }
    var title: String? {
        delivery.note?.title ?? summaryJobs.first(where: { $0.title != nil })?.title ?? jobs.last(where: { $0.title != nil })?.title
    }
    var failed: Bool { clips.contains(where: \.failed) }
    var pending: Bool { clips.contains(where: \.pending) }
    var audio: ListeningStore { archive.audio(id) }

    init(_ snapshot: RewindSnapshot, in archive: RewindArchive) {
        id = snapshot.header.id
        header = snapshot.header
        self.archive = archive
        clips = snapshot.clips
        detached = snapshot.detached
        damaged = snapshot.damaged
        duration = snapshot.clips.reduce(0) { $0 + $1.seconds }
    }

    func restoreDelivery() throws {
        let file = archive.directory(id).appendingPathComponent("automatic")
        guard header.noteGrant != nil, FileManager.default.fileExists(atPath: file.path) else { return }
        deliveryUnreadable = true
        delivery.blocked = true
        let saved = try JSONDecoder().decode(DeviceNoteDelivery.self, from: Data(contentsOf: file))
        guard saved.note == nil || saved.note?.id == id else { throw CocoaError(.fileReadCorruptFile) }
        guard saved.acknowledged >= 0, saved.acknowledged <= Int.max - saved.pending.count,
              saved.pending.enumerated().allSatisfy({ index, part in
                  part.sequence == saved.acknowledged + index + 1 && UUID(uuidString: part.id) != nil && part.text.utf16.count <= 40_000
              }) else { throw CocoaError(.fileReadCorruptFile) }
        delivery = saved
        deliveryUnreadable = false
    }

    func updateDelivery(_ update: (inout DeviceNoteDelivery) -> Void) throws {
        guard !deleted, header.noteGrant != nil, !deliveryUnreadable else { throw CancellationError() }
        var next = delivery
        update(&next)
        try archive.write(next, to: archive.directory(id).appendingPathComponent("automatic"))
        delivery = next
    }

    func change(_ update: (inout RewindHeader) -> Void) throws {
        guard !deleted else { throw CancellationError() }
        var next = header
        update(&next)
        try archive.save(next)
        header = next
    }

    func insert(_ part: PendingRecording) {
        guard !deleted, !clips.contains(where: { $0.id == part.id }) else { return }
        var clip = RewindClip(audio: part)
        if let index = detached.firstIndex(where: { $0.id == part.id && $0.audio.checksum == part.checksum }) {
            clip.result = detached.remove(at: index).result
        }
        if let sequence = part.watchSequence, let index = clips.firstIndex(where: { ($0.audio.watchSequence ?? 0) > sequence }) {
            clips.insert(clip, at: index)
        } else {
            clips.append(clip)
            if clips.count > 1 && !header.watch && clips[clips.count - 2].audio.startedAt > part.startedAt {
                clips.sort { $0.audio.startedAt < $1.audio.startedAt }
            }
        }
        duration += clip.seconds
    }

    func setText(_ result: RewindText, for clip: String) throws {
        guard !deleted, let index = clips.firstIndex(where: { $0.id == clip }) else { return }
        var next = result
        if let previous = clips[index].visibleText,
           result.failed == true || result.text?.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty != false {
            next = RewindText(language: clips[index].result?.language ?? result.language, text: previous, failed: true)
        }
        next.finalizedAt = Date()
        try archive.write(next, to: archive.text(id, clip))
        clips[index].result = next
    }

    func retry(language: String) throws {
        try change { $0.language = language }
        unavailable = nil
        for index in clips.indices {
            guard var previous = clips[index].result else { continue }
            if !clips[index].failed && !clips[index].pending { continue }
            previous.replacing = true
            previous.failed = nil
            try archive.write(previous, to: archive.text(id, clips[index].id))
            clips[index].result = previous
        }
    }
}

struct RewindArchive: Sendable, Equatable {
    let root: URL
    let owner: String
    var noteRevocationKey: String { "rewind.notes.revoked." + owner }
    var languageKey: String { "rewind.local.language." + owner }

    init(scope: String, base: URL?) throws {
        let parent = try base ?? FileManager.default.url(for: .applicationSupportDirectory, in: .userDomainMask, appropriateFor: nil, create: true)
        owner = SHA256.hash(data: Data(scope.utf8)).map { String(format: "%02x", $0) }.joined()
        root = parent.appendingPathComponent("RewindLocal/" + owner, isDirectory: true)
        try Self.prepare(root)
    }

    static func prepare(_ url: URL) throws {
        try FileManager.default.createDirectory(at: url, withIntermediateDirectories: true,
                                               attributes: [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication])
        var folder = url
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        try folder.setResourceValues(values)
    }

    static func checkCapacity(_ url: URL) throws {
        if let capacity = try url.resourceValues(forKeys: [.volumeAvailableCapacityKey]).volumeAvailableCapacity,
           capacity < 32 * 1_024 * 1_024 { throw ListeningCaptureError.storageFull }
    }

    func directory(_ id: String) -> URL { root.appendingPathComponent(id, isDirectory: true) }
    func audio(_ id: String) -> ListeningStore { ListeningStore(existingDirectory: directory(id).appendingPathComponent("Audio", isDirectory: true)) }
    func text(_ id: String, _ clip: String) -> URL { directory(id).appendingPathComponent(clip + ".text") }
    func marker(_ id: String) -> URL { root.appendingPathComponent(id + ".removed") }
    func removed(_ id: String) -> Bool { FileManager.default.fileExists(atPath: marker(id).path) }
    func write<T: Encodable>(_ item: T, to url: URL) throws {
        try JSONEncoder().encode(item).write(to: url, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
    }
    func save(_ header: RewindHeader) throws { try write(header, to: directory(header.id).appendingPathComponent("record")) }
    func create(_ header: RewindHeader) throws {
        guard UUID(uuidString: header.id) != nil, !removed(header.id),
              !FileManager.default.fileExists(atPath: directory(header.id).appendingPathComponent("record").path)
        else { throw CocoaError(.fileWriteFileExists) }
        try Self.checkCapacity(root)
        try Self.prepare(audio(header.id).directory)
        try save(header)
    }
    func load() throws -> ([RewindSnapshot], Bool) {
        var snapshots: [RewindSnapshot] = []
        var errorFound = false
        let folders = try FileManager.default.contentsOfDirectory(at: root, includingPropertiesForKeys: nil)
        for folder in folders {
            try Task.checkCancellation()
            let id = folder.lastPathComponent
            guard UUID(uuidString: id) != nil else { continue }
            do {
                if removed(id) { try FileManager.default.removeItem(at: folder); continue }
                var header = try JSONDecoder().decode(RewindHeader.self, from: Data(contentsOf: folder.appendingPathComponent("record")))
                guard header.id == id else { throw CocoaError(.fileReadCorruptFile) }
                var snapshot = RewindSnapshot(header: header, clips: [])
                let store = audio(id)
                let files = try FileManager.default.contentsOfDirectory(at: store.directory, includingPropertiesForKeys: nil)
                for url in files where url.pathExtension == "json" {
                    guard var part = try? JSONDecoder().decode(PendingRecording.self, from: Data(contentsOf: url)),
                          part.id == url.deletingPathExtension().lastPathComponent else { snapshot.damaged = true; continue }
                    try Task.checkCancellation()
                    guard part.listeningSessionId == id, UUID(uuidString: part.id) != nil else { snapshot.damaged = true; continue }
                    if !part.ready && !header.watch {
                        do { try ListeningSegmentWriter.finalize(&part, store: store) }
                        catch { snapshot.damaged = true }
                    }
                    var clip = RewindClip(audio: part)
                    let transcript = text(id, part.id)
                    if FileManager.default.fileExists(atPath: transcript.path) {
                        do { clip.result = try JSONDecoder().decode(RewindText.self, from: Data(contentsOf: transcript)) }
                        catch { clip.result = RewindText(language: header.language, text: nil, failed: true) }
                    }
                    if !FileManager.default.fileExists(atPath: store.audioURL(part.id).path) {
                        snapshot.damaged = true
                        if clip.visibleText != nil { snapshot.detached.append(clip) }
                        continue
                    }
                    if part.ready && !header.watch && FileManager.default.fileExists(atPath: store.rawURL(part.id).path) {
                        try? FileManager.default.removeItem(at: store.rawURL(part.id))
                    }
                    snapshot.clips.append(clip)
                }
                snapshot.clips.sort { $0.audio.startedAt < $1.audio.startedAt }
                if header.watch {
                    snapshot.clips.sort { ($0.audio.watchSequence ?? 0) < ($1.audio.watchSequence ?? 0) }
                    if header.received {
                        let items = snapshot.clips.map { ($0.audio.watchSequence ?? 0, $0.id, $0.audio.checksum ?? "") }
                        if items.count != header.expected || RewindHandoff.digest(items) != header.manifest {
                            snapshot.damaged = true
                            header.received = false
                            snapshot.header = header
                            try save(header)
                        }
                    }
                } else if header.end == nil {
                    header.end = snapshot.clips.last?.audio.endedAt ?? header.start
                    header.interrupted = true
                    do { try save(header) } catch { errorFound = true }
                    snapshot.header = header
                }
                snapshots.append(snapshot)
            } catch is CancellationError { throw CancellationError() }
            catch { errorFound = true }
        }
        return (snapshots.sorted { $0.header.start > $1.header.start }, errorFound)
    }
}
