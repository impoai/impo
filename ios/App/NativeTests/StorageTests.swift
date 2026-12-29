import Foundation
import InstantClient
import XCTest
@testable import Instant

final class StorageTests: XCTestCase {
    private var root: URL!
    private var created: [URL] = []

    override func setUpWithError() throws {
        root = FileManager.default.temporaryDirectory.appendingPathComponent("storage-" + UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
    }

    override func tearDownWithError() throws {
        try? FileManager.default.removeItem(at: root)
        for url in created { try? FileManager.default.removeItem(at: url) }
    }

    @discardableResult
    private func write(_ bytes: Int, to file: URL, used: Date? = nil) throws -> URL {
        try FileManager.default.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true)
        try Data(repeating: 7, count: bytes).write(to: file)
        if let used { try FileManager.default.setAttributes([.modificationDate: used], ofItemAtPath: file.path) }
        return file
    }

    @discardableResult
    private func write(_ bytes: Int, to path: String, used: Date? = nil) throws -> URL {
        try write(bytes, to: root.appendingPathComponent(path), used: used)
    }

    private func exists(_ url: URL) -> Bool { FileManager.default.fileExists(atPath: url.path) }

    private static let syncPage = """
        {"version":4,"nextCursor":null,"spaces":[{"ownerId":"personal","kind":"personal","conversationId":"main","lastReadSequence":0,"unreadCount":0}],"changes":[{"ownerId":"personal","conversationId":"main","messages":[{"id":"message-4","sequence":4,"role":"assistant","status":"completed","text":"Kept here","parts":[]}],"activeSubmissions":[],"deleted":[]}]}
        """

    func testSizesSplitChatHistoryDownloadsAndEverythingElse() throws {
        let support = root.appendingPathComponent("Library/Application Support", isDirectory: true)
        let caches = root.appendingPathComponent("Library/Caches", isDirectory: true)
        try write(200_000, to: support.appendingPathComponent("MainChatSync-1/a/messages.sqlite"))
        try write(50_000, to: support.appendingPathComponent("Conversations-3/b/messages/000000000001.json"))
        try write(300_000, to: caches.appendingPathComponent("DeliveredFiles/c/file-1/photo.jpg"))
        try write(100_000, to: caches.appendingPathComponent("Stickers/s.tgs"))
        try write(400_000, to: support.appendingPathComponent("Listening/r/audio.m4a"))
        try write(10_000, to: support.appendingPathComponent("ChatOutbox/q/index.json"))
        try write(5_000, to: "tmp/upload.jpg")
        let places = LocalStorage.Places(app: root, chat: [support.appendingPathComponent("MainChatSync-1"), support.appendingPathComponent("Conversations-3")],
                                         files: [caches])
        let use = LocalStorage.measure(places)
        XCTAssertTrue((250_000..<300_000).contains(use.chat), "\(use.chat)")
        XCTAssertTrue((400_000..<450_000).contains(use.files), "\(use.files)")
        XCTAssertTrue((415_000..<470_000).contains(use.other), "\(use.other)")
        XCTAssertEqual(use.total, LocalStorage.size(of: root))
        XCTAssertEqual(LocalStorage.measure(LocalStorage.Places(app: root.appendingPathComponent("missing"), chat: [], files: [])),
                       LocalStorage.Use(chat: 0, files: 0, other: 0))
        XCTAssertFalse(LocalStorage.label(0).isEmpty)
    }

    func testResetMovesChatStorageAsideAndAFreshDatabaseStartsEmpty() throws {
        let support = root.appendingPathComponent("Support", isDirectory: true)
        let databaseRoot = support.appendingPathComponent("MainChatSync-1", isDirectory: true)
        let legacy = support.appendingPathComponent("Conversations-3", isDirectory: true)
        let open = try MainChatDatabase(scope: "account", root: databaseRoot)
        try open.apply(JSONDecoder().decode(MessageSyncPage.self, from: Data(Self.syncPage.utf8)))
        XCTAssertEqual(try open.checkpoint().version, 4)
        let legacyChat = try write(1_000, to: legacy.appendingPathComponent("0123456789abcdef/messages/000000000004.json"))
        let kept = try write(100, to: legacy.appendingPathComponent("SpaceLists/fedcba9876543210/browser-enabled"))
        let outbox = try write(500, to: support.appendingPathComponent("ChatOutbox/q/index.json"))
        let outboxBytes = try Data(contentsOf: outbox)

        let bin = LocalStorage.moveChatsAside(database: databaseRoot, legacy: legacy, trash: root.appendingPathComponent("tmp", isDirectory: true))

        XCTAssertFalse(exists(databaseRoot))
        XCTAssertFalse(exists(legacyChat))
        XCTAssertTrue(exists(kept))
        XCTAssertEqual(try Data(contentsOf: outbox), outboxBytes)
        XCTAssertEqual(try open.history(owner: "personal").messages.map(\.text), ["Kept here"])
        let fresh = try MainChatDatabase(scope: "account", root: databaseRoot)
        XCTAssertEqual(try fresh.checkpoint().version, 0)
        XCTAssertFalse(try fresh.checkpoint().ready)
        XCTAssertTrue(try fresh.inventory().isEmpty)
        XCTAssertTrue(try fresh.history(owner: "personal").messages.isEmpty)
        try FileManager.default.removeItem(at: bin)
        XCTAssertEqual(try Data(contentsOf: outbox), outboxBytes)
        XCTAssertNoThrow(LocalStorage.moveChatsAside(database: databaseRoot.appendingPathComponent("none"), legacy: legacy.appendingPathComponent("none"),
                                                     trash: root.appendingPathComponent("tmp", isDirectory: true)))
    }

    @MainActor func testResetChatStorageKeepsUnsentMessages() async throws {
        let marker = UUID().uuidString.lowercased()
        let database = MainChatDatabase.root.appendingPathComponent("storage-test-" + marker)
        let legacyChat = ConversationStore.base.appendingPathComponent(String(marker.replacingOccurrences(of: "-", with: "").prefix(16)))
        let kept = ConversationStore.base.appendingPathComponent("SpaceLists/storage-test-" + marker)
        let outbox = URL.applicationSupportDirectory.appendingPathComponent("ChatOutbox/storage-test-" + marker)
        created = [database, legacyChat, kept, outbox]
        try write(100, to: database.appendingPathComponent("messages.sqlite"))
        try write(100, to: legacyChat.appendingPathComponent("messages/000000000001.json"))
        try write(100, to: kept.appendingPathComponent("browser-enabled"))
        try write(100, to: outbox.appendingPathComponent("index.json"))
        let defaults = try XCTUnwrap(UserDefaults(suiteName: "StorageTests.\(UUID().uuidString)"))
        let pending = Data(#"{"account":{"clientID":"client-1"}}"#.utf8)
        defaults.set(pending, forKey: "instant.pendingLiveInputs")
        let model = AppModel(defaults: defaults)

        await model.resetChatStorage()

        XCTAssertFalse(exists(database))
        XCTAssertFalse(exists(legacyChat))
        XCTAssertTrue(exists(kept.appendingPathComponent("browser-enabled")))
        XCTAssertTrue(exists(outbox.appendingPathComponent("index.json")))
        XCTAssertEqual(defaults.data(forKey: "instant.pendingLiveInputs"), pending)
        XCTAssertTrue(model.visibleChatMessages.isEmpty)
    }

    func testTrimDropsTheLeastRecentlyUsedDownloadsFirst() throws {
        let cache = root.appendingPathComponent("DeliveredFiles", isDirectory: true)
        let now = Date()
        let old = try write(400_000, to: "DeliveredFiles/s/old/a.jpg", used: now.addingTimeInterval(-3_000))
        let middle = try write(400_000, to: "DeliveredFiles/s/middle/b.jpg", used: now.addingTimeInterval(-2_000))
        let recent = try write(400_000, to: "DeliveredFiles/s/recent/c.pdf", used: now.addingTimeInterval(-1_000))
        DeliveredFileCache.markUsed(old)

        DeliveredFileCache.trim(to: 900_000, root: cache)

        XCTAssertTrue(exists(old))
        XCTAssertFalse(exists(middle))
        XCTAssertFalse(exists(middle.deletingLastPathComponent()))
        XCTAssertTrue(exists(recent))
        DeliveredFileCache.trim(to: 2_000_000, root: cache)
        XCTAssertTrue(exists(old))
        XCTAssertTrue(exists(recent))
        XCTAssertEqual(DeliveredFileCache.limit, 1_000_000_000)
    }
}
