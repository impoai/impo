import CryptoKit
import Foundation
import Observation
import InstantClient

@MainActor @Observable
final class DriveWritingStore {
    struct Space: Hashable, Sendable {
        let account: String
        let owner: String?

        init(account: String, owner: String?) {
            self.account = account
            self.owner = owner?.lowercased()
        }
    }

    private struct Key: Hashable {
        let space: Space
        let itemId: String
    }

    private struct Stored: Codable {
        let owner: String?
        let writing: DriveWriting
    }

    private var entries: [Space: [String: DriveWriting]] = [:]
    private var working: Set<Key> = []
    private var moved: [Key: String] = [:]
    @ObservationIgnored private var restored: Set<String> = []
    @ObservationIgnored private var unwritten: Set<Key> = []
    @ObservationIgnored private let root: URL

    init(root: URL = URL.applicationSupportDirectory.appendingPathComponent("DriveWriting", isDirectory: true)) {
        self.root = root
    }

    static func newId() -> String { UUID().uuidString.lowercased() }

    func writing(_ itemId: String, in space: Space?) -> DriveWriting? {
        guard let space else { return nil }
        return entries[space]?[moved[Key(space: space, itemId: itemId)] ?? itemId]
    }

    func isSending(_ itemId: String, in space: Space?) -> Bool {
        guard let space, let entry = writing(itemId, in: space) else { return false }
        return working.contains(Key(space: space, itemId: entry.itemId))
    }

    func newDocuments(in space: Space?, parentId: String?) -> [DriveWriting] {
        guard let space else { return [] }
        return (entries[space]?.values.filter { $0.isNew && $0.hasUnsaved && $0.parentId == parentId } ?? [])
            .sorted { ($0.name, $0.itemId) < ($1.name, $1.itemId) }
    }

    func keep(draft text: String, for seed: DriveWriting, shown: DriveVersion?, in space: Space) {
        restore(space.account)
        var entry = writing(seed.itemId, in: space) ?? seed
        entry.keep(draft: text, shown: shown)
        put(entry, in: space)
    }

    func finish(_ text: String, itemId: String, in space: Space) {
        change(itemId, in: space) { entry in
            guard entry.draft != nil else { return }
            entry.finish(text, id: Self.newId())
        }
    }

    func closeEditor(_ itemId: String, in space: Space) { change(itemId, in: space) { $0.closeEditor() } }
    func discard(_ itemId: String, in space: Space) { change(itemId, in: space) { $0.discard() } }
    func useMyText(_ itemId: String, in space: Space) { change(itemId, in: space) { $0.useMyText() } }
    func retry(_ itemId: String, in space: Space) { change(itemId, in: space) { $0.retry(id: Self.newId()) } }
    func acknowledge(_ itemId: String, in space: Space) { change(itemId, in: space) { $0.acknowledge() } }

    func restore(_ account: String) {
        guard restored.insert(account).inserted else { return }
        let files = (try? FileManager.default.contentsOfDirectory(at: directory(account), includingPropertiesForKeys: nil)) ?? []
        for url in files where url.pathExtension == "json" {
            guard let data = try? Data(contentsOf: url), let stored = try? JSONDecoder().decode(Stored.self, from: data),
                  UUID(uuidString: stored.writing.itemId) != nil else { continue }
            var writing = stored.writing
            writing.acknowledge()
            let space = Space(account: account, owner: stored.owner)
            guard !writing.isEmpty, entries[space]?[writing.itemId] == nil else {
                if writing.isEmpty { try? FileManager.default.removeItem(at: url) }
                continue
            }
            entries[space, default: [:]][writing.itemId] = writing
        }
    }

    func flush() {
        let keys = unwritten
        unwritten = []
        for key in keys { write(key) }
    }

    func drain(account: String, client: @escaping @MainActor (String?) -> InstantClient?, isCurrent: @escaping @MainActor () -> Bool) {
        restore(account)
        for (space, items) in entries where space.account == account {
            for (itemId, entry) in items where entry.request != nil {
                run(Key(space: space, itemId: itemId), client: client, isCurrent: isCurrent)
            }
        }
    }

    private func run(_ key: Key, client: @MainActor (String?) -> InstantClient?, isCurrent: @escaping @MainActor () -> Bool) {
        guard !working.contains(key), let api = client(key.space.owner) else { return }
        working.insert(key)
        Task { [weak self] in
            var current = key
            while isCurrent(), let request = self?.entries[current.space]?[current.itemId]?.request {
                let answer = await Self.perform(request, client: api)
                guard let self, let answer, answer != .unanswered, isCurrent(), var entry = entries[current.space]?[current.itemId],
                      entry.request == request else { break }
                entry.answer(answer) { Self.newId() }
                if entry.itemId != current.itemId {
                    let next = Key(space: current.space, itemId: entry.itemId)
                    entries[current.space]?[current.itemId] = nil
                    moved[current] = entry.itemId
                    unwritten.insert(current)
                    working.remove(current)
                    working.insert(next)
                    current = next
                }
                put(entry, in: current.space)
            }
            self?.working.remove(current)
        }
    }

    private static func perform(_ request: DriveWriting.Request, client: InstantClient) async -> DriveWriting.Answer? {
        do {
            switch request {
            case .create(let itemId, let name, let parentId, let text):
                let item = try await client.createDriveDocument(id: itemId, name: name, text: text, parentId: parentId)
                return item.currentVersion.map { .saved($0, text: nil) } ?? .rejected(nil)
            case .save(let itemId, let id, let base, let text):
                let receipt = try await client.saveDriveText(itemId: itemId, id: id, baseVersionId: base.versionId, baseSha256: base.sha256, text: text)
                return .saved(receipt.version, text: receipt.text)
            case .replace(let itemId, let id, let text):
                guard let current = try await client.driveItem(itemId).item.currentVersion else { return .gone }
                let receipt = try await client.replaceDriveText(itemId: itemId, id: id, baseVersionId: current.id, text: text)
                return .saved(receipt.version, text: receipt.text)
            }
        } catch is CancellationError {
            return nil
        } catch {
            return DriveWriting.answer(to: error)
        }
    }

    private func change(_ itemId: String, in space: Space, _ update: (inout DriveWriting) -> Void) {
        restore(space.account)
        guard var entry = writing(itemId, in: space) else { return }
        let before = entry
        update(&entry)
        if entry != before { put(entry, in: space) }
    }

    private func put(_ entry: DriveWriting, in space: Space) {
        entries[space, default: [:]][entry.itemId] = entry.isEmpty ? nil : entry
        unwritten.insert(Key(space: space, itemId: entry.itemId))
        flush()
    }

    private func write(_ key: Key) {
        guard UUID(uuidString: key.itemId) != nil else { return }
        let folder = directory(key.space.account)
        let url = folder.appendingPathComponent(Self.hash((key.space.owner ?? "") + "|" + key.itemId) + ".json")
        guard let entry = entries[key.space]?[key.itemId] else {
            try? FileManager.default.removeItem(at: url)
            return
        }
        do {
            try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
            var excluded = root
            var values = URLResourceValues()
            values.isExcludedFromBackup = true
            try excluded.setResourceValues(values)
            try JSONEncoder().encode(Stored(owner: key.space.owner, writing: entry))
                .write(to: url, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
        } catch {
            unwritten.insert(key)
        }
    }

    private func directory(_ account: String) -> URL {
        root.appendingPathComponent(Self.hash(account), isDirectory: true)
    }

    private static func hash(_ value: String) -> String {
        SHA256.hash(data: Data(value.utf8)).map { String(format: "%02x", $0) }.joined()
    }
}

struct DriveChatDraft: Equatable {
    let id = UUID()
    let quote: String?
    let file: DriveFileReference
    let toAgent: Bool
}

extension AppModel {
    var driveWritingSpace: DriveWritingStore.Space? {
        accountScope.map { DriveWritingStore.Space(account: $0, owner: activeOwnerID) }
    }

    func resumeDriveWriting() {
        guard let account = accountScope else { return }
        driveWriting.restore(account)
        guard let authorization = listeningAuthorizationID else { return }
        driveWriting.drain(account: account, client: { [weak self] owner in self?.accountClient()?.owner(owner) }, isCurrent: { [weak self] in
            self?.accountScope == account && self?.listeningAuthorizationID == authorization
        })
    }
}
