import Foundation
import InstantClient
import Observation
import UIKit

struct DeviceNoteDelivery: Codable, Sendable {
    var registered = false
    var completed = Set<String>()
    var pending = [DeviceNotePart]()
    var acknowledged = 0
    var end: Date?
    var ended = false
    var blocked = false
    var note: DeviceNote?
    var retry = NoteRetry()
    var poll = NoteRetry()

    mutating func enqueue(_ clips: [RewindClip], start: Date) {
        for clip in clips {
            guard completed.insert(clip.id).inserted else { continue }
            let source = clip.failed ? "" : (clip.visibleText ?? "")
            let first = max(start, clip.audio.startedAt)
            let last = max(first.addingTimeInterval(0.002), clip.audio.endedAt)
            var piece = ""
            var length = 0
            var index = 0
            func append() {
                pending.append(DeviceNotePart(id: index == 0 ? clip.id : UUID().uuidString.lowercased(),
                    sequence: acknowledged + pending.count + 1, start: first, end: last, text: piece, failed: clip.failed))
                index += 1
                piece = ""
                length = 0
            }
            for character in source {
                let units = character.utf16.count
                if length > 0 && length + units > 40_000 { append() }
                if units <= 40_000 {
                    piece.append(character)
                    length += units
                } else {
                    for scalar in character.unicodeScalars {
                        if length + scalar.utf16.count > 40_000 { append() }
                        piece.unicodeScalars.append(scalar)
                        length += scalar.utf16.count
                    }
                }
            }
            append()
            if pending.count >= 64 { break }
        }
    }

    func batch() -> [DeviceNotePart] {
        var allowance = 1_048_576 - 512
        return Array(pending.prefix(64).prefix { part in
            allowance -= part.text.utf16.count * 6 + 512
            return allowance >= 0
        })
    }
}

struct NoteRetry: Codable, Sendable {
    var next: Date?
    var attempts = 0
    var network: Bool?

    mutating func later(minimum: Double = 3, network: Bool = false) {
        self.network = network
        attempts = min(8, attempts + 1)
        next = Date().addingTimeInterval(min(300, minimum * pow(2, Double(attempts - 1))))
    }
}

private struct NoteLedger: Codable {
    var grant: String?
    var grantedAt: String?
    var enabling: String?
    var revocations = Set<String>()
    var retired = Set<String>()
    var removals = Set<String>()
    var removed = Set<String>()
    var retry = NoteRetry()

    mutating func retire() {
        if let grant { retired.insert(grant) }
        grant = nil
        grantedAt = nil
    }
}

@MainActor @Observable
final class RewindAutomatic {
    private weak var library: RewindLibrary?
    private var ledger = NoteLedger()
    private var file: URL?
    private(set) var supported: Bool?
    private(set) var offline = false
    private(set) var failed = false
    private(set) var history = [DeviceNote]()
    private(set) var cursor: String?
    private(set) var loading = false
    private(set) var historyError = false
    private(set) var generation = UUID()
    @ObservationIgnored private var task: Task<Void, Never>?
    @ObservationIgnored private var sleeper: Task<Void, Never>?
    @ObservationIgnored private var lease = UIBackgroundTaskIdentifier.invalid
    @ObservationIgnored private var epoch = UUID()
    @ObservationIgnored private var verified = Date.distantPast
    private(set) var serverAI = false
    @ObservationIgnored private var readToken = UUID()
    @ObservationIgnored private var readers = [String: Int]()
    @ObservationIgnored private var nextRequest = Date.distantPast
    var personal: Bool { current && library?.personalNotesAllowed() == true }

    var current: Bool { library?.current() == true && library?.client?.ownerID == nil && file != nil }
    var captureGrant: String? {
        guard personal else { return nil }
        return watchGrant
    }
    var watchGrant: String? {
        guard current, library?.aiConsent() != false, ledger.enabling == nil else { return nil }
        return ledger.grant
    }
    var enabling: Bool { ledger.enabling != nil }
    var disabling: Bool { !ledger.revocations.isEmpty }
    var deleting: Bool { !ledger.removals.isEmpty }
    var enabled: Bool { captureGrant != nil }
    func removed(_ id: String) -> Bool { ledger.removed.contains(id) }

    func reset() {
        cancel()
        generation = UUID()
        readToken = UUID()
        readers.removeAll()
        nextRequest = .distantPast
        library = nil
        file = nil
        ledger = NoteLedger()
        history = []
        cursor = nil
        supported = nil
        serverAI = false
        offline = false
        failed = false
        loading = false
        historyError = false
        verified = .distantPast
    }

    func bind(_ library: RewindLibrary, archive: RewindArchive) {
        self.library = library
        let url = archive.root.appendingPathComponent("note-consent-v2")
        do {
            if FileManager.default.fileExists(atPath: url.path) {
                ledger = try JSONDecoder().decode(NoteLedger.self, from: Data(contentsOf: url))
            }
            file = url
            let revoked = UserDefaults.standard.stringArray(forKey: archive.noteRevocationKey) ?? []
            ledger.revocations.formUnion(revoked)
            ledger.retired.formUnion(revoked)
            if library.aiConsent() == false || !revoked.isEmpty { disable() }
            else { wake() }
        } catch { library.storageIssue() }
    }

    private func save(_ update: (inout NoteLedger) -> Void) throws {
        guard current, let file, let archive = library?.archive else { throw CancellationError() }
        var next = ledger
        update(&next)
        try archive.write(next, to: file)
        ledger = next
    }

    func enable() {
        guard personal, library?.aiConsent() == true, !enabled, !enabling, !disabling else { return }
        cancel()
        do {
            try save { $0.enabling = UUID().uuidString.lowercased(); $0.retry = NoteRetry() }
            failed = false
            verified = .distantPast
            wake()
        } catch { library?.storageIssue() }
    }

    func disable() {
        guard current else { return }
        cancel()
        nextRequest = .distantPast
        let revoked = [ledger.grant, ledger.enabling].compactMap { $0 }
        ledger.retire()
        ledger.retired.formUnion(revoked)
        ledger.revocations.formUnion(revoked)
        ledger.enabling = nil
        ledger.retry = NoteRetry()
        if let archive = library?.archive {
            UserDefaults.standard.set(Array(ledger.revocations), forKey: archive.noteRevocationKey)
            do {
                try save { _ in }
                UserDefaults.standard.removeObject(forKey: archive.noteRevocationKey)
            } catch { library?.storageIssue() }
        }
        wake()
    }

    func remove(_ id: String) throws {
        guard personal else { throw CancellationError() }
        guard !removed(id) else { return }
        try save { $0.removals.insert(id); $0.removed.insert(id); $0.retry = NoteRetry() }
        history.removeAll { $0.id == id }
        cancel()
        nextRequest = .distantPast
        wake()
    }

    func retry(_ record: LocalRewind? = nil) {
        guard current else { return }
        do {
            if let record, library?.entry(record.id) === record {
                try record.updateDelivery { $0.retry = NoteRetry(); $0.poll = NoteRetry() }
            }
            try save { $0.retry = NoteRetry() }
            refresh()
        } catch { library?.storageIssue() }
    }

    func contextChanged() {
        cancel()
        readToken = UUID()
        loading = false
        history = []
        cursor = nil
        readers.removeAll()
        generation = UUID()
        if personal { refresh() }
    }

    func connected() {
        guard personal, let library else { return }
        do {
            if ledger.retry.network == true { try save { $0.retry = NoteRetry() } }
            for record in library.records where record.delivery.retry.network == true && !removed(record.id) {
                try record.updateDelivery { $0.retry = NoteRetry() }
            }
        } catch { library.storageIssue() }
        refresh()
    }

    func refresh() {
        verified = .distantPast
        wake()
    }

    private func releaseLease() {
        if lease != .invalid { UIApplication.shared.endBackgroundTask(lease); lease = .invalid }
    }

    private func cancel() {
        releaseLease()
        epoch = UUID()
        task?.cancel()
        task = nil
        sleeper?.cancel()
        sleeper = nil
    }

    func wake(flushing: Bool = false) {
        guard personal, library?.client != nil else { return }
        if flushing && lease == .invalid {
            let generation = epoch
            lease = UIApplication.shared.beginBackgroundTask(withName: "Finish Rewind notes") { [weak self] in
                Task { @MainActor in
                    guard let self, self.epoch == generation else { return }
                    self.releaseLease()
                }
            }
        }
        sleeper?.cancel()
        guard task == nil else { return }
        let token = epoch
        task = Task { [weak self] in await self?.run(token) }
    }

    private func valid(_ token: UUID) -> Bool {
        token == epoch && personal && !Task.isCancelled
    }

    private func wait(until date: Date) async {
        let delay = max(0.1, date.timeIntervalSinceNow)
        if delay > 2 { releaseLease() }
        let pause = Task<Void, Never> { try? await Task.sleep(for: .seconds(delay)) }
        sleeper = pause
        await pause.value
    }

    private func reconcile(_ receipt: DeviceNoteConsent) throws {
        if let id = receipt.grantId {
            guard UUID(uuidString: id)?.uuidString.lowercased() == id, receipt.grantedAt != nil else { throw InstantClientError.invalidResponse }
        }
        try save { next in
            if next.grant != receipt.grantId { next.retire() }
            if let id = receipt.grantId, !next.retired.contains(id) {
                next.grant = id
                next.grantedAt = receipt.grantedAt
                next.enabling = nil
            }
            next.retry = NoteRetry()
        }
    }

    private var hasPendingWork: Bool {
        library?.records.contains { record in
            guard let grant = record.header.noteGrant, grant == captureGrant, !record.damaged, !record.deleted,
                  !record.delivery.blocked, record.delivery.note?.finished != true else { return false }
            return !removed(record.id)
        } == true
    }

    private func run(_ token: UUID) async {
        defer { if epoch == token { task = nil; sleeper = nil; releaseLease() } }
        while valid(token), let library, let client = library.client, client.ownerID == nil {
            if nextRequest > Date() {
                await wait(until: nextRequest)
                continue
            }
            if let next = ledger.retry.next, next > Date() {
                await wait(until: next)
                continue
            }
            do {
                if let id = ledger.revocations.first {
                    nextRequest = Date().addingTimeInterval(0.25)
                    do { try await client.disableDeviceNotes(grant: id) }
                    catch where Self.status(error) == 410 {}
                    guard valid(token) else { return }
                    try save { $0.revocations.remove(id); $0.retry = NoteRetry() }
                    if let archive = library.archive { UserDefaults.standard.removeObject(forKey: archive.noteRevocationKey) }
                    continue
                }
                if let id = ledger.removals.first {
                    nextRequest = Date().addingTimeInterval(0.25)
                    do { try await client.deleteDeviceNote(id: id) }
                    catch where Self.status(error) == 410 {}
                    guard valid(token) else { return }
                    try save { $0.removals.remove(id); $0.retry = NoteRetry() }
                    continue
                }
                if verified <= Date() {
                    let profile = try await client.profile()
                    guard valid(token) else { return }
                    supported = profile.deviceNotes
                    serverAI = profile.aiConsent == true
                    offline = false
                    if profile.aiConsent == false && (ledger.grant != nil || enabling) { disable(); return }
                    guard profile.deviceNotes else {
                        verified = Date().addingTimeInterval(300)
                        if enabling || hasPendingWork {
                            await wait(until: verified)
                            continue
                        }
                        return
                    }
                    let consent = try await client.deviceNoteConsent()
                    guard valid(token) else { return }
                    try reconcile(consent)
                    if !enabling { failed = false }
                    if profile.aiConsent == false || library.aiConsent() == false {
                        if ledger.grant != nil || enabling { disable(); return }
                    }
                    verified = Date().addingTimeInterval(300)
                }
                guard supported == true else {
                    if verified > Date() && (enabling || hasPendingWork) { await wait(until: verified); continue }
                    return
                }
                if !serverAI, enabling || hasPendingWork {
                    await wait(until: verified)
                    continue
                }
                if let grant = ledger.enabling, serverAI, library.aiConsent() == true {
                    let receipt: DeviceNoteConsent
                    do { receipt = try await client.enableDeviceNotes(grant: grant) }
                    catch where Self.status(error) == 409 {
                        guard valid(token) else { return }
                        receipt = try await client.deviceNoteConsent()
                    }
                    guard valid(token), library.aiConsent() == true else { return }
                    try reconcile(receipt)
                    if enabling {
                        try save { $0.enabling = nil }
                        failed = true
                    }
                    continue
                }
            } catch {
                guard valid(token) else { return }
                if error is CocoaError { library.storageIssue(); return }
                offline = true
                let terminal = [400, 403, 409, 410, 422].contains(Self.status(error))
                if terminal && enabling {
                    failed = true
                    do { try save { $0.enabling = nil } } catch { library.storageIssue() }
                    return
                }
                let throttled = Self.status(error) == 429
                do { try save { $0.retry.later(minimum: throttled ? 30 : 3, network: error is URLError) } }
                catch { library.storageIssue(); return }
                continue
            }
            guard valid(token), supported == true else { return }
            var next: Date?
            var didWork = false
            for record in library.records {
                guard let grant = record.header.noteGrant, !record.deleted, !removed(record.id),
                      !record.delivery.blocked, !record.damaged, record.delivery.note?.finished != true else { continue }
                if !record.delivery.ended && (grant != captureGrant || !serverAI) { continue }
                do {
                    if let due = try ready(record) {
                        if due <= Date() {
                            nextRequest = Date().addingTimeInterval(0.25)
                            try await deliver(record, grant: grant, client: client, token: token)
                            didWork = true
                            break
                        }
                        next = min(next ?? due, due)
                    }
                } catch {
                    guard valid(token), !record.deleted, !removed(record.id) else { return }
                    do {
                        let code = Self.status(error)
                        if [404, 410].contains(code) && record.delivery.ended {
                            try forget(record.id)
                        }
                        if [403, 410].contains(code) { verified = .distantPast }
                        if [400, 403, 404, 409, 410, 413, 422].contains(code) || error is DecodingError {
                            try record.updateDelivery { $0.blocked = true }
                        } else if error is CocoaError {
                            library.storageIssue()
                            return
                        } else {
                            try record.updateDelivery { $0.retry.later(minimum: code == 429 ? 30 : 3, network: error is URLError) }
                            if code == 429 { nextRequest = record.delivery.retry.next ?? Date().addingTimeInterval(30) }
                        }
                    } catch { library.storageIssue(); return }
                    didWork = true
                    break
                }
            }
            if didWork { continue }
            guard let next else { return }
            await wait(until: next)
        }
    }

    private func ready(_ record: LocalRewind) throws -> Date? {
        let state = record.delivery
        if let retry = state.retry.next, retry > Date() { return retry }
        if state.ended { return readers[record.id] == nil ? (state.poll.next ?? .distantPast) : nil }
        if !state.registered || !state.pending.isEmpty || state.end != nil { return .distantPast }
        var clips = [RewindClip]()
        var oldest = Date.distantFuture
        var characters = 0
        for (index, clip) in record.clips.enumerated() {
            if record.header.watch && clip.audio.watchSequence != index + 1 { break }
            if state.completed.contains(clip.id) { continue }
            guard clip.audio.ready, !clip.pending, let result = clip.result else { break }
            oldest = min(oldest, result.finalizedAt ?? clip.audio.endedAt)
            characters += clip.visibleText?.count ?? 0
            clips.append(clip)
            if clips.count >= 64 && characters >= 500 { break }
        }
        if clips.isEmpty {
            guard record.header.complete, let end = record.header.end, state.completed.count == record.clips.count,
                  !record.pending, record.recognizing == nil else { return nil }
            let last = record.clips.reduce(end) { max($0, $1.audio.endedAt, $1.audio.startedAt.addingTimeInterval(0.002)) }
            try record.updateDelivery { $0.end = max(last, record.header.start.addingTimeInterval(0.002)) }
            return .distantPast
        }
        let due = oldest.addingTimeInterval(60)
        if record.header.end == nil && library?.saving != record.id && characters < 500 && due > Date() { return due }
        try record.updateDelivery { $0.enqueue(clips, start: record.header.start) }
        return .distantPast
    }

    private func deliver(_ record: LocalRewind, grant: String, client: InstantClient, token: UUID) async throws {
        guard valid(token), !record.deleted, !removed(record.id) else { return }
        let id = record.id
        let state = record.delivery
        if state.ended {
            let note = try await client.deviceNote(id: id)
            guard valid(token), !record.deleted, !removed(id) else { return }
            try store(note, on: record)
            try record.updateDelivery { $0.retry = NoteRetry(); $0.poll.later(minimum: 8) }
            return
        }
        guard grant == captureGrant, serverAI else { return }
        if !state.registered {
            try await client.beginDeviceNote(id: id, grant: grant, watch: record.header.watch,
                                             start: record.header.start, zone: record.header.timeZone)
            guard valid(token), !record.deleted else { return }
            try record.updateDelivery { $0.registered = true; $0.retry = NoteRetry() }
        } else if !state.pending.isEmpty {
            let parts = state.batch()
            try await client.appendDeviceNote(id: id, grant: grant, parts: parts)
            guard valid(token), !record.deleted else { return }
            try record.updateDelivery {
                $0.acknowledged += parts.count
                $0.pending.removeFirst(parts.count)
                $0.retry = NoteRetry()
            }
        } else if let end = state.end {
            try await client.finishDeviceNote(id: id, grant: grant, end: end, count: state.acknowledged)
            guard valid(token), !record.deleted else { return }
            try record.updateDelivery { $0.ended = true; $0.retry = NoteRetry() }
        }
    }

    private static func status(_ error: Error) -> Int {
        if let api = error as? InstantAPIError { return api.statusCode }
        if case InstantClientError.unexpectedHTTPStatus(let code) = error { return code }
        return 0
    }

    private func store(_ note: DeviceNote, on record: LocalRewind) throws {
        guard record.header.noteGrant != nil, !record.deliveryUnreadable, note.id == record.id, record.delivery.note != note,
              (record.delivery.note?.updatedAt ?? "") <= note.updatedAt else { return }
        try record.updateDelivery { $0.note = note }
    }

    func loadHistory(more: Bool = false) async {
        guard personal, let library, let client = library.client, supported == true,
              !more || (!loading && cursor != nil) else { return }
        let token = UUID()
        readToken = token
        loading = true
        defer { if readToken == token { loading = false } }
        do {
            let page = try await client.deviceNotes(cursor: more ? cursor : nil)
            guard personal, readToken == token, !Task.isCancelled else { return }
            var rows = more ? history : []
            for note in page.sessions where !removed(note.id) {
                if let record = library.entry(note.id) {
                    try store(note, on: record)
                } else if !rows.contains(where: { $0.id == note.id }) { rows.append(note) }
            }
            history = rows
            cursor = more && page.nextCursor == cursor ? nil : page.nextCursor
            historyError = false
        } catch {
            if current, readToken == token, !Task.isCancelled { historyError = true }
        }
    }

    private func forget(_ id: String) throws {
        try save { $0.removed.insert(id) }
        history.removeAll { $0.id == id }
    }

    private func read<T: Sendable>(_ id: String, fetch: (InstantClient) async throws -> T) async throws -> T {
        guard personal, !removed(id), let client = library?.client else { throw CancellationError() }
        let token = generation
        do {
            let result = try await fetch(client)
            guard personal, generation == token, !removed(id), !Task.isCancelled else { throw CancellationError() }
            return result
        } catch {
            if personal, generation == token, [404, 410].contains(Self.status(error)), !removed(id) {
                try forget(id)
            }
            throw error
        }
    }

    func follow(_ id: String, receive: (DeviceNote?) -> Void) async {
        let session = generation
        readers[id, default: 0] += 1
        defer {
            if session == generation, let count = readers[id] {
                readers[id] = count > 1 ? count - 1 : nil
                if library?.entry(id)?.delivery.ended == true { wake() }
            }
        }
        var delay = 6
        while personal, generation == session, !removed(id), !Task.isCancelled {
            do {
                let note = try await latest(id)
                receive(note)
                if note.finished { return }
                delay = 8
            } catch {
                if error is CancellationError || removed(id) || generation != session || !personal || Task.isCancelled { return }
                receive(nil)
                delay = min(max(Self.status(error) == 429 ? 30 : 0, delay * 2), 120)
            }
            do { try await Task.sleep(for: .seconds(delay)) } catch { return }
        }
    }

    func latest(_ id: String) async throws -> DeviceNote {
        let note = try await read(id) { try await $0.deviceNote(id: id) }
        if let record = library?.entry(id) { try store(note, on: record) }
        if let index = history.firstIndex(where: { $0.id == id }), history[index].updatedAt <= note.updatedAt { history[index] = note }
        return note
    }

    func parts(_ id: String, after cursor: String?) async throws -> DeviceNoteParts {
        try await read(id) { try await $0.deviceNoteParts(id: id, cursor: cursor) }
    }
}
