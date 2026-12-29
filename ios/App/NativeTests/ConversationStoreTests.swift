import CryptoKit
import Foundation
import InstantClient
import XCTest
@testable import Instant

final class ConversationStoreTests: XCTestCase {
    @MainActor func testARejoinedGroupUsesTheNewGrantReadPosition() throws {
        let read = ReadStateModel()
        read.badge = { _ in }
        read.configure(scope: "account|owner:group", account: "account", owner: "group", client: nil)
        func space(_ grant: String, _ position: Int, unread: Int) throws -> MessageSyncSpace {
            try JSONDecoder().decode(MessageSyncSpace.self, from: Data("""
                {"ownerId":"group","kind":"family","membershipId":"\(grant)","conversationId":"main","lastReadSequence":\(position),"unreadCount":\(unread)}
                """.utf8))
        }
        read.useMainChatInventory([try space("first", 3, unread: 2)])
        read.useMainChatInventory([try space("first", 5, unread: 0)])
        XCTAssertEqual(read.position(of: "main")?.lastReadSequence, 5)
        read.useMainChatInventory([try space("second", 2, unread: 4)])
        XCTAssertEqual(read.position(of: "main")?.lastReadSequence, 2)
        XCTAssertEqual(read.mainChatCount, 4)
    }

    func testAnEmptyBootstrapClearsUnconfirmedLegacyRowsAndGaps() throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let database = try MainChatDatabase(scope: "account", root: root)
        let legacy = try page(sequence: 15, text: "Kept offline", role: "user")
        try database.importHistory(owner: "group", conversation: legacy.conversationId, rows: Array(zip(legacy.messages, legacy.rawMessages)),
                                   gap: .init(afterSequence: 5, beforeSequence: 15), complete: false)
        let response = try JSONDecoder().decode(MessageSyncPage.self, from: Data("""
            {"version":1,"nextCursor":null,"spaces":[{"ownerId":"group","kind":"family","membershipId":"new-grant","conversationId":"main","lastReadSequence":0,"unreadCount":0}],"changes":[{"ownerId":"group","conversationId":"main","messages":[],"activeSubmissions":[],"deleted":[]}]}
            """.utf8))
        try database.apply(response)
        try database.importHistory(owner: "group", conversation: legacy.conversationId, rows: Array(zip(legacy.messages, legacy.rawMessages)),
                                   gap: .init(afterSequence: 5, beforeSequence: 15), complete: true)
        let held = try database.history(owner: "group")
        XCTAssertTrue(held.messages.isEmpty)
        XCTAssertNil(held.gap)
        XCTAssertFalse(held.hasOlder)
    }

    func testSQLiteKeepsTheLegacyBodyWhenTheFirstSyncCanOnlyResolveMetadata() throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let database = try MainChatDatabase(scope: "account", root: root)
        let cached = try page(sequence: 4, text: "An old answer.", parts: [["type": "text", "text": "An old answer."]])
        try database.importHistory(owner: "personal", conversation: cached.conversationId,
                                   rows: Array(zip(cached.messages, cached.rawMessages)), gap: nil, complete: false)
        let response = try JSONDecoder().decode(MessageSyncPage.self, from: Data("""
            {"version":1,"nextCursor":null,"spaces":[{"ownerId":"personal","kind":"personal","conversationId":"main","lastReadSequence":0,"unreadCount":0}],"changes":[{"ownerId":"personal","conversationId":"main","messages":[{"id":"message-4","sequence":4,"role":"assistant","status":"failed","text":"","parts":[]}],"activeSubmissions":[],"deleted":[]}]}
            """.utf8))
        try database.apply(response)
        let row = try XCTUnwrap(database.history(owner: "personal").messages.first)
        XCTAssertEqual(row.text, "An old answer.")
        XCTAssertTrue(row.hasPartContent)
        XCTAssertEqual(row.status, "failed")
        XCTAssertEqual(try database.checkpoint().version, 1)
    }

    func testRollbackBootstrapKeepsOlderRowsAndTombstonesAcrossRelaunch() throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let database = try MainChatDatabase(scope: "account", root: root)
        let space = Self.syncSpace("personal")
        try database.apply(Self.syncPage(17, spaces: [space], changes: [Self.syncChange("personal", rows: [Self.syncRow(4, text: "Older local body")],
            deleted: [["id": "message-6", "sequence": 6]])]))
        try database.restartFromZero()
        try database.apply(Self.syncPage(3, cursor: "rest", spaces: [space], changes: [Self.syncChange("personal", rows: [Self.syncRow(200, text: "Newest window"),
            Self.syncRow(6, text: "Stale deleted body")], gap: ["afterSequence": 0, "beforeSequence": 200])]))
        let reopened = try MainChatDatabase(scope: "account", root: root)
        XCTAssertEqual(try reopened.checkpoint().version, 0)
        XCTAssertEqual(try reopened.checkpoint().cursor, "rest")
        XCTAssertTrue(try reopened.checkpoint().ready)
        try reopened.apply(Self.syncPage(3, spaces: [space], changes: []))
        XCTAssertEqual(try reopened.checkpoint().version, 3)
        XCTAssertEqual(try reopened.history(owner: "personal", from: 1).messages.map(\.text), ["Older local body", "Newest window"])
        XCTAssertTrue(try reopened.isDeleted(owner: "personal", id: "message-6"))
    }

    func testOpeningFromUnreadKeepsGapsOnBothSidesAndChecksMembership() throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let db = try MainChatDatabase(scope: "account", root: root)
        let gap = MessageSyncGap(afterSequence: 0, beforeSequence: 451)
        try db.apply(Self.syncPage(1, spaces: [Self.syncSpace("group", grant: "member")], changes: [
            Self.syncChange("group", rows: [Self.syncRow(451, text: "Latest")], gap: ["afterSequence": 0, "beforeSequence": 451])
        ]))
        let forward = try page(sequence: 81, text: "First unread", hasMore: true)
        try db.fill(gap, page: forward, owner: "group", membership: "old", after: 80)
        XCTAssertEqual(try db.history(owner: "group").gaps, [gap])
        try db.fill(gap, page: forward, owner: "group", membership: "member", after: 80)
        let history = try db.history(owner: "group", from: 81)
        XCTAssertEqual(history.messages.map(\.sequence), [81, 451])
        XCTAssertEqual(history.gaps, [.init(afterSequence: 0, beforeSequence: 81), .init(afterSequence: 81, beforeSequence: 451)])
    }

    func testLocalUnreadWindowDoesNotPersistItsOmittedRowsAsMissingHistory() throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let db = try MainChatDatabase(scope: "account", root: root)
        let rows = (1...500).map { Self.syncRow($0, text: "Cached") }
        try db.apply(Self.syncPage(1, spaces: [Self.syncSpace("group", grant: "member")], changes: [Self.syncChange("group", rows: rows)]))
        let omitted = try XCTUnwrap(db.omittedHistory(owner: "group", after: 80, before: 451))
        let history = try db.history(owner: "group", from: 81, omitted: omitted)
        XCTAssertEqual(history.messages.map(\.sequence), Array(81...130) + Array(451...500))
        XCTAssertEqual(history.gaps, [MessageSyncGap(afterSequence: 130, beforeSequence: 451)])
        XCTAssertTrue(try db.history(owner: "group").gaps.isEmpty)
        XCTAssertNil(try db.omittedHistory(owner: "group", after: 400, before: 451))
    }

    func testSeveralSQLiteGapsSurviveRelaunchAndHaveMarkersWithoutAnchors() throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let database = try MainChatDatabase(scope: "account", root: root)
        let expected = [MessageSyncGap(afterSequence: 0, beforeSequence: 10), .init(afterSequence: 10, beforeSequence: 60),
                        .init(afterSequence: 60, beforeSequence: 120)]
        for (index, gap) in expected.enumerated() {
            try database.apply(Self.syncPage(index + 1, spaces: [Self.syncSpace("personal")], changes: [Self.syncChange("personal",
                rows: [Self.syncRow(gap.beforeSequence, text: "Window")], gap: ["afterSequence": gap.afterSequence, "beforeSequence": gap.beforeSequence])]))
        }
        let reopened = try MainChatDatabase(scope: "account", root: root)
        let gaps = try reopened.history(owner: "personal").gaps
        XCTAssertEqual(gaps, expected)
        XCTAssertEqual(MainChatGapPlacement.byRow(gaps, sequences: []), [0: expected])
        XCTAssertEqual(MainChatGapPlacement.byRow(gaps, sequences: [10, 120]), [0: [expected[0]], 1: Array(expected.suffix(2))])
        try reopened.fill(expected[1], page: page(sequence: 40, text: "Restored middle"), owner: "personal", membership: nil)
        XCTAssertEqual(try reopened.history(owner: "personal").gaps, [expected[0], expected[2]])
    }

    func testProviderBodyRetryRetainsCachedBodyAndTheCheckpointAcrossRelaunch() throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let db = try MainChatDatabase(scope: "account", root: root)
        let spaces = [Self.syncSpace("personal"), Self.syncSpace("group", grant: "member")]
        let cached = Self.syncRow(4, text: "Before outage", parts: [Self.delivered("old")])
        try db.apply(Self.syncPage(1, spaces: spaces, changes: [Self.syncChange("personal", rows: [cached])]))
        try db.apply(Self.syncPage(2, spaces: spaces, changes: [
            Self.syncChange("personal", rows: [Self.syncRow(4, text: "", retryable: true)]),
            Self.syncChange("group", rows: [Self.syncRow(7, text: "", retryable: false), Self.syncRow(8, text: "Group message")]),
        ]))
        let reopened = try MainChatDatabase(scope: "account", root: root)
        let before = try XCTUnwrap(reopened.history(owner: "personal").messages.first)
        XCTAssertEqual(before.text, "Before outage")
        XCTAssertEqual(before.files.map(\.fileId), ["old"])
        XCTAssertNil(ChatMessage(before).replyNotice)
        let group = try reopened.history(owner: "group").messages
        XCTAssertEqual(group.last?.text, "Group message")
        XCTAssertTrue(group[0].bodyUnavailable)
        XCTAssertEqual(ChatMessage(group[0]).replyNotice, String(localized: "Message unavailable"))
        XCTAssertNil(try reopened.nextBodyRetry(owner: "group"))
        let retry = try XCTUnwrap(reopened.nextBodyRetry(owner: "personal"))
        let personal = try XCTUnwrap(reopened.inventory().first { $0.kind == "personal" })
        XCTAssertFalse(try reopened.applyBodyRetry(retry, page: nil, space: personal))
        let backedOff = try XCTUnwrap(reopened.nextBodyRetry(owner: "personal"))
        XCTAssertEqual(backedOff.attempt, 1)
        XCTAssertTrue(try reopened.applyBodyRetry(backedOff, page: page(sequence: 4, text: "Recovered body"), space: personal))
        let after = try XCTUnwrap(reopened.history(owner: "personal").messages.first)
        XCTAssertEqual(after.text, "Recovered body")
        XCTAssertFalse(after.bodyUnavailable)
        XCTAssertNil(try reopened.nextBodyRetry(owner: "personal"))
        XCTAssertEqual(try reopened.checkpoint().version, 2)
    }

    func testDeliveredPurgeSurvivesRelaunchAndKeepsAReadablySharedFile() throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let disk = root.appendingPathComponent("files")
        let account = "account"
        let groupFolder = DeliveredFileCache.folder(account + "|owner:group", root: disk)
        let ownFolder = DeliveredFileCache.folder(account, root: disk)
        let db = try MainChatDatabase(scope: account, root: root)
        let spaces = [Self.syncSpace("personal"), Self.syncSpace("group", grant: "member")]
        try db.apply(Self.syncPage(1, spaces: spaces, changes: [Self.syncChange("group", rows: [
            Self.syncRow(1, text: "Removed message", parts: [Self.delivered("removed", preview: "removed-preview"), Self.delivered("shared")]),
            Self.syncRow(2, text: "Another message", parts: [Self.delivered("shared")]),
        ])]))
        try db.rememberDeliveredFile(scopeOwner: "group", messageID: "live-message", fileID: "live-file")
        for id in ["removed", "removed-preview", "shared", "live-file"] { try InstantClient.keepDownload(Data([1]), fileId: id, name: "file", in: groupFolder) }
        try InstantClient.keepDownload(Data([1]), fileId: "removed", name: "file", in: ownFolder)
        try db.apply(Self.syncPage(2, spaces: spaces, changes: [Self.syncChange("group", rows: [], deleted: [
            ["id": "message-1", "sequence": 1], ["id": "live-message", "sequence": 3],
        ])]))
        let reopened = try MainChatDatabase(scope: account, root: root)
        XCTAssertEqual(try reopened.pendingFilePurges().count, 4)
        var invalidated = Set<String>()
        DeliveredFileCache.processPurges(in: reopened, account: account, root: disk) { invalidated.insert($0) }
        XCTAssertEqual(invalidated, ["group"])
        for id in ["removed", "removed-preview", "live-file"] {
            XCTAssertFalse(FileManager.default.fileExists(atPath: groupFolder.appendingPathComponent(id).path))
            XCTAssertFalse(try reopened.permitsDeliveredFile(scopeOwner: "group", fileID: id))
        }
        XCTAssertTrue(FileManager.default.fileExists(atPath: groupFolder.appendingPathComponent("shared").path))
        XCTAssertTrue(try reopened.permitsDeliveredFile(scopeOwner: "group", fileID: "shared"))
        try reopened.apply(Self.syncPage(2, spaces: [spaces[0]], changes: []))
        DeliveredFileCache.processPurges(in: reopened, account: account, root: disk) { _ in }
        XCTAssertFalse(FileManager.default.fileExists(atPath: groupFolder.path))
        XCTAssertTrue(FileManager.default.fileExists(atPath: ownFolder.path))
        XCTAssertTrue(try reopened.pendingFilePurges().isEmpty)
    }

    func testADeletionReceiptAndBootstrapContinuationKeepOtherCachedRowsAndTheGap() throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let database = try MainChatDatabase(scope: "account", root: root)
        let legacy = try page(sequence: 4, text: "Older cached row")
        try database.importHistory(owner: "personal", conversation: "main", rows: Array(zip(legacy.messages, legacy.rawMessages)), gap: nil, complete: false)
        let spaces = [Self.syncSpace("personal")]
        try database.apply(Self.syncPage(3, cursor: "tombstones", spaces: spaces, changes: [Self.syncChange("personal",
            rows: [Self.syncRow(8, text: "Hide this", parts: [Self.delivered("file")]), Self.syncRow(9, text: "Keep this")],
            gap: ["afterSequence": 0, "beforeSequence": 8])]))
        try database.deleteMessage(owner: "personal", scopeOwner: "", id: "message-8", sequence: 8)
        XCTAssertEqual(try database.pendingFilePurges().map(\.fileID), ["file"])
        try database.apply(Self.syncPage(3, spaces: spaces, changes: [Self.syncChange("personal", rows: [],
            deleted: [["id": "message-2", "sequence": 2], ["id": "message-8", "sequence": 8]])]))
        let reopened = try MainChatDatabase(scope: "account", root: root)
        XCTAssertEqual(try reopened.history(owner: "personal", from: 1).messages.map(\.sequence), [4, 9])
        XCTAssertEqual(try reopened.history(owner: "personal").gap, .init(afterSequence: 0, beforeSequence: 8))
        XCTAssertEqual(try reopened.deletedMessages(owner: "personal"), ["message-2", "message-8"])
    }

    func testToymixRecognizesOnlySharedGameAddressesAndRemovesTracking() throws {
        let url = "https://games.toymix.app/orbit?ref=chat"
        XCTAssertEqual(ToymixShare.links(in: "https://toymix.app/agents/xiangqi?lang=zh").map(\.game), ["xiangqi"])
        XCTAssertEqual(ToymixShare.links(in: "https://toymix.app/play/u-0123456789abcdef0123").map(\.game), ["u-0123456789abcdef0123"])
        XCTAssertEqual(ToymixShare.links(in: "https://games.toymix.app/tofu-dash?s=297 https://games.toymix.app/orbit?ref=s").map(\.carriesScore), [true, false])
        XCTAssertEqual(ToymixShare.caption(in: url, game: "orbit"), "")
        XCTAssertEqual(ToymixShare.caption(in: "Orbit\r\nKeep flying!\r\n" + url, game: "orbit"), "Orbit\nKeep flying!")
        for text in ["Play " + url, "> quote\n" + url, url + "\nhttps://example.com", url + "\n" + url] {
            XCTAssertNil(ToymixShare.caption(in: text, game: "orbit"))
        }
        let links = "Play https://games.toymix.app/cat-bay?ref=x and https://toymix.app/play/brinefold/ or https://impo.ai/fiddle/g/orbit#old"
        let message = try page(sequence: 3, text: links, role: "user").messages[0]
        let games = ToymixShare.read(message)
        XCTAssertEqual(games.map(\.id), ["cat-bay", "brinefold", "orbit"])
        XCTAssertEqual(games.first?.source, .web(try XCTUnwrap(ToymixLink(try XCTUnwrap(URL(string: "https://games.toymix.app/cat-bay?ref=x"))))))
        for link in ["http://games.toymix.app/game", "https://games.toymix.app.invalid/game",
                     "https://person@games.toymix.app/game", "https://games.toymix.app:8888/game",
                     "https://impo.ai/fiddle/g/bad/path", "https://toymix.app/orbit", "https://games.toymix.app/Bad",
                     "https://games.toymix.app/sitemap.xml", "https://games.toymix.app/", "https://games.toymix.app/a%2Fb",
                     "https://games.toymix.app/u-other", "https://toymix.app/play/u-0123456789ABCDEF0123",
                     "https://toymix.app/drafts/u-0123456789abcdef0123"] {
            XCTAssertNil(ToymixLink(try XCTUnwrap(URL(string: link))), link)
        }
        let gadget: [String: Any] = ["name": "Kitchen", "self": false, "kind": "gadget"]
        XCTAssertTrue(ToymixShare.read(try page(sequence: 5, text: links, role: "user", author: gadget).messages[0]).isEmpty)
        XCTAssertTrue(ToymixShare.read(try page(sequence: 6, text: links).messages[0]).isEmpty)
    }

    private static func sharedGame(_ sequence: Int, data: [String: Any]) -> [String: Any] {
        var row = syncRow(sequence, text: "Game night", parts: [["type": "data-impo-mini-game", "data": data]])
        row["id"] = UUID().uuidString
        row["role"] = "user"
        return row
    }

    func testToymixUsesLatestPlayableShareAndDropsDeletedGames() async throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let db = try MainChatDatabase(scope: "account", root: root)
        let spaces = [Self.syncSpace("group", grant: "first"), Self.syncSpace("second", grant: "other")]
        let score: [String: Any] = ["version": 1, "kind": "score", "game": "orbit", "title": "Orbit", "score": 5]
        let first = Self.sharedGame(1, data: score)
        let invite = Self.sharedGame(2, data: ["version": 1, "kind": "invite", "game": "five", "round": UUID().uuidString])
        let latest = Self.sharedGame(3, data: score)
        let result = Self.sharedGame(4, data: ["version": 1, "kind": "result", "game": "five", "scores": [1, 0], "round": UUID().uuidString])
        let replay = Self.sharedGame(5, data: ["version": 1, "kind": "replay", "game": "sketch", "scores": [1, 1]])
        let other = Self.sharedGame(1, data: score.merging(["game": "outside"]) { _, value in value })
        let snapshot = try Self.syncPage(1, spaces: spaces, changes: [
            Self.syncChange("group", rows: [first, invite, latest, result, replay]),
            Self.syncChange("second", rows: [other])
        ])
        try db.apply(snapshot)
        let space = snapshot.spaces[0]
        let initial = try await MainChatDatabase.toymixHistory(file: db.file, space: space)
        XCTAssertEqual(initial.games.map(\.id), ["sketch", "orbit", "five"])
        XCTAssertEqual(initial.games.map(\.sequence), [5, 3, 2])
        XCTAssertEqual(initial.games[1].displayName, "Orbit")
        let id = try XCTUnwrap(latest["id"] as? String)
        guard case .message(let link, let source) = initial.games[1].source else { return XCTFail("Missing source") }
        XCTAssertEqual(link.kind, .score)
        XCTAssertEqual(source, id)
        try db.apply(Self.syncPage(2, spaces: spaces, changes: [
            Self.syncChange("group", rows: [], deleted: [["id": id, "sequence": 3]])
        ]))
        let afterDeletion = try await MainChatDatabase.toymixHistory(file: db.file, space: space)
        XCTAssertEqual(afterDeletion.games.map(\.sequence), [5, 2, 1])
        try db.apply(Self.syncPage(3, spaces: spaces, changes: [
            Self.syncChange("group", rows: [latest], deleted: [["id": try XCTUnwrap(first["id"]), "sequence": 1]])
        ]))
        let reopened = try MainChatDatabase(scope: "account", root: root)
        let remaining = try await MainChatDatabase.toymixHistory(file: reopened.file, space: space)
        XCTAssertEqual(remaining.games.map(\.id), ["sketch", "five"])
        let otherCircle = try await MainChatDatabase.toymixHistory(file: reopened.file, space: snapshot.spaces[1])
        XCTAssertEqual(otherCircle.games.map(\.id), ["outside"])
    }

    func testToymixLoadsOlderLinksWithoutReadingChatOrCrossingMemberships() async throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let db = try MainChatDatabase(scope: "account", root: root)
        var group = Self.syncSpace("group", grant: "first")
        group["lastReadSequence"] = 2
        group["unreadCount"] = 4
        let cached = try page(sequence: 3, text: "https://games.toymix.app/old", role: "user")
        try db.importHistory(owner: "group", conversation: "main", rows: Array(zip(cached.messages, cached.rawMessages)), gap: nil, complete: false)
        let snapshot = try Self.syncPage(1, spaces: [group], changes: [
            Self.syncChange("group", rows: [Self.syncRow(7, text: "Recent")], gap: ["afterSequence": 0, "beforeSequence": 7])
        ])
        try db.apply(snapshot)
        let space = snapshot.spaces[0]
        let pending = try await MainChatDatabase.toymixHistory(file: db.file, space: space)
        XCTAssertTrue(pending.games.isEmpty)
        let earlier = try page(sequence: 5, text: "https://impo.ai/fiddle/g/orbit", role: "user")
        try db.fill(XCTUnwrap(pending.gap), page: earlier, owner: "group", membership: "first")
        let history = try await MainChatDatabase.toymixHistory(file: db.file, space: space)
        XCTAssertEqual(history.games.map(\.id), ["orbit"])
        XCTAssertNil(history.gap)
        XCTAssertEqual(try db.inventory().first?.lastReadSequence, 2)
        XCTAssertEqual(try db.inventory().first?.unreadCount, 4)
        let newSpaces = [Self.syncSpace("group", grant: "new")]
        let old = try Self.syncPage(2, spaces: newSpaces, changes: [Self.syncChange("group", rows: [])])
        try db.apply(old)
        let rejoined = try await MainChatDatabase.toymixHistory(file: db.file, space: old.spaces[0])
        XCTAssertTrue(rejoined.games.isEmpty)
        var row = Self.syncRow(8, text: "https://games.toymix.app/after")
        row["role"] = "user"
        var unavailable = Self.syncRow(9, text: "https://games.toymix.app/hidden", retryable: false)
        unavailable["role"] = "user"
        try db.apply(Self.syncPage(3, spaces: newSpaces, changes: [Self.syncChange("group", rows: [row, unavailable])]))
        let stale = try await MainChatDatabase.toymixHistory(file: db.file, space: space)
        XCTAssertTrue(stale.games.isEmpty)
        let current = try await MainChatDatabase.toymixHistory(file: db.file, space: old.spaces[0])
        XCTAssertEqual(current.games.map(\.id), ["after"])
    }

    private static func syncSpace(_ id: String, grant: String? = nil) -> [String: Any] {
        ["ownerId": id, "kind": grant == nil ? "personal" : "family", "membershipId": grant as Any? ?? NSNull(),
         "conversationId": "main", "lastReadSequence": 0, "unreadCount": 0]
    }

    private static func syncRow(_ sequence: Int, text: String, parts: [[String: Any]] = [], retryable: Bool? = nil) -> [String: Any] {
        var row: [String: Any] = ["id": "message-\(sequence)", "sequence": sequence, "text": text, "role": "assistant", "status": "completed", "parts": parts]
        if let retryable { row["body"] = "unavailable"; row["retryable"] = retryable }
        return row
    }

    private static func syncChange(_ owner: String, rows: [[String: Any]], gap: [String: Int]? = nil, deleted: [[String: Any]] = []) -> [String: Any] {
        var change: [String: Any] = ["ownerId": owner, "conversationId": "main", "messages": rows, "activeSubmissions": [], "deleted": deleted]
        if let gap { change["gap"] = gap }
        return change
    }

    private static func syncPage(_ version: Int, cursor: String? = nil, spaces: [[String: Any]], changes: [[String: Any]]) throws -> MessageSyncPage {
        let value: [String: Any] = ["version": version, "nextCursor": cursor as Any? ?? NSNull(), "spaces": spaces, "changes": changes]
        return try JSONDecoder().decode(MessageSyncPage.self, from: JSONSerialization.data(withJSONObject: value))
    }

    private static func delivered(_ id: String, preview: String? = nil) -> [String: Any] {
        var data: [String: Any] = ["fileId": id, "schemaVersion": 1, "name": "photo.jpg", "mediaType": "image/jpeg", "sizeBytes": 1]
        if let preview { data["preview"] = ["fileId": preview, "width": 10, "height": 10] }
        return ["type": "data-instant-file", "data": data]
    }

    func testSQLiteImportSurvivesCatchUpAndRevocation() throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let database = try MainChatDatabase(scope: "signed-in-account", root: root)
        let legacy = try page(sequence: 4, text: "Stored before the upgrade", role: "user",
                              author: ["kind": "member", "name": "Old name", "self": false])
        let stale = try page(sequence: 6, text: "Removed before the upgrade", role: "user")
        let decode = JSONDecoder()
        func sync(_ version: Int, cursor: String?, spaces: [String], changes: [String]) throws -> MessageSyncPage {
            let next = cursor.map { "\"\($0)\"" } ?? "null"
            return try decode.decode(MessageSyncPage.self, from: Data("""
                {"version":\(version),"nextCursor":\(next),"spaces":[\(spaces.joined(separator: ","))],"changes":[\(changes.joined(separator: ","))]}
                """.utf8))
        }
        let group = """
            {"ownerId":"group","kind":"family","membershipId":"member","conversationId":"\(legacy.conversationId)","lastReadSequence":4,"unreadCount":1}
            """
        let new = """
            {"ownerId":"group","conversationId":"\(legacy.conversationId)","messages":[{"id":"new","sequence":10,"role":"user","status":"completed","text":"Newest"}],"activeSubmissions":[],"deleted":[],"gap":{"afterSequence":0,"beforeSequence":10}}
            """
        try database.importHistory(owner: "group", conversation: legacy.conversationId, rows: Array(zip(legacy.messages, legacy.rawMessages)), gap: nil, complete: false)
        XCTAssertFalse(try database.imported(owner: "group", conversation: legacy.conversationId))
        try database.apply(sync(50, cursor: "older", spaces: [group], changes: [new]))
        XCTAssertEqual(try database.checkpoint().version, 0)
        XCTAssertFalse(try database.checkpoint().ready)
        let imported = Array(zip(legacy.messages + stale.messages, legacy.rawMessages + stale.rawMessages))
        try database.importHistory(owner: "group", conversation: legacy.conversationId, rows: imported, gap: nil, complete: true)
        XCTAssertEqual(try database.history(owner: "group", from: 4).messages.map(\.sequence), [4, 6, 10])
        XCTAssertEqual(try database.history(owner: "group").gap, .init(afterSequence: 0, beforeSequence: 10))
        try database.apply(sync(50, cursor: nil, spaces: [group], changes: []))
        let reopened = try MainChatDatabase(scope: "signed-in-account", root: root)
        XCTAssertTrue(try reopened.checkpoint().ready)
        XCTAssertEqual(try reopened.checkpoint().version, 50)
        XCTAssertEqual(try reopened.inventory().first?.unreadCount, 1)
        let authorPage = try decode.decode(MainChatAuthorsPage.self, from: Data("""
            {"conversationId":"main","messages":[{"id":"message-4","sequence":4,"author":{"kind":"member","name":"Former member","self":false}}]}
            """.utf8))
        XCTAssertFalse(try reopened.updateAuthors(authorPage, owner: "group", membership: "previous-member"))
        XCTAssertTrue(try reopened.updateAuthors(authorPage, owner: "group", membership: "member"))
        let renamed = try XCTUnwrap(reopened.history(owner: "group", from: 4).messages.first)
        XCTAssertEqual(renamed.author?.name, "Former member")
        XCTAssertEqual(renamed.text, "Stored before the upgrade")
        let deleted = """
            {"ownerId":"group","conversationId":"\(legacy.conversationId)","messages":[],"activeSubmissions":[],"deleted":[{"id":"\(try XCTUnwrap(legacy.messages.first).id)","sequence":4}]}
            """
        try reopened.apply(sync(51, cursor: nil, spaces: [group], changes: [deleted]))
        try reopened.fill(.init(afterSequence: 0, beforeSequence: 10), page: legacy, owner: "group", membership: "member")
        XCTAssertEqual(try reopened.history(owner: "group", from: 4).messages.map(\.sequence), [10])
        try reopened.apply(sync(52, cursor: nil, spaces: [], changes: []))
        XCTAssertTrue(try reopened.inventory().isEmpty)
        XCTAssertTrue(try reopened.history(owner: "group").messages.isEmpty)
    }

    func testUnreadableCreationCannotBeReplacedOrClearedAndKeepsOtherLanes() throws {
        let suite = "creation-corrupt-\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let store = TaskCreationStore(defaults: defaults)
        let other = try store.prepare(scope: "bob", text: "Other lane", attachments: [], source: nil)
        let key = store.deliveryScope(scope: "alice", source: nil), raw = Data("{unreadable".utf8)
        defaults.set(raw, forKey: key)
        XCTAssertNotNil(store.recovery(scope: "alice", source: nil))
        XCTAssertThrowsError(try store.prepare(scope: "alice", text: "Keep draft", attachments: [], source: nil))
        store.clear(scope: "alice", source: nil)
        XCTAssertEqual(defaults.data(forKey: key), raw)
        XCTAssertEqual(store.read(scope: "bob", source: nil)?.id, other.id)
    }

    func testRepeatedAdmissionProjectionKeepsOneLocalOrCanonicalRow() throws {
        var original = ChatMessage(id: "intent", role: "user", text: "Hello")
        original.delivery = OutgoingDelivery(scope: "alice/main", clientId: "intent", text: "Hello")
        original.delivery?.apply(.attemptStarted, attempt: 1)
        var accepted = original
        accepted.delivery?.apply(.receiptAccepted, receiptKey: "run", serverMessageId: "canonical")
        var store = MessageStore()
        var feed = ChatTimelineFeed()
        func drawn(_ local: [ChatMessage]) -> [ChatMessage] {
            _ = feed.read(store)
            feed.send(local, store)
            return feed.rows().messages
        }
        let local = drawn([original, accepted, original, accepted])
        XCTAssertEqual(local.count, 1); XCTAssertEqual(local.first?.delivery?.phase, .accepted); XCTAssertNil(local.first?.sequence)
        var canonical = StoreMessage(id: "canonical", role: "user", sequence: 8, text: "Hello", status: "completed", createdAt: nil)
        canonical.clientMessageId = "intent"
        store.restored([canonical])
        let shown = drawn([accepted, accepted, original])
        XCTAssertEqual(shown.count, 1); XCTAssertEqual(shown.first?.id, "canonical"); XCTAssertEqual(shown.first?.delivery?.phase, .accepted)
    }
    func testCachedTerminalUserGainsIdentityWithoutRewritingImmutableFields() throws {
        let store = ConversationStore(scope: "identity-cache-\(UUID().uuidString)")
        defer { store.reset() }
        store.store(try page(sequence: 4, text: "Original", role: "user"))
        store.store(try page(sequence: 4, text: "Changed", role: "user", clientMessageId: "original-intent"))
        let enriched = try XCTUnwrap(store.latest().first)
        XCTAssertEqual(enriched.text, "Original"); XCTAssertEqual(enriched.sequence, 4); XCTAssertEqual(enriched.clientMessageId, "original-intent")
        store.store(try page(sequence: 4, text: "Changed again", role: "user", clientMessageId: "conflicting-intent"))
        store.store(try page(sequence: 4, text: "No identity in this read", role: "user"))
        XCTAssertEqual(store.latest().first?.clientMessageId, "original-intent")
    }

    func testCachedGroupQuestionKeepsItsAddressAndOriginalText() throws {
        let store = ConversationStore(scope: "ask-impo-cache-\(UUID().uuidString)")
        defer { store.reset() }
        store.store(try page(sequence: 4, text: "Original question", role: "user"))
        store.store(try page(sequence: 4, text: "Changed text", role: "user", addressedTo: "agent"))
        store.store(try page(sequence: 4, text: "Older projection", role: "user"))
        let stored = try XCTUnwrap(store.latest().first)
        XCTAssertEqual(stored.addressedTo, "agent")
        XCTAssertEqual(stored.text, "Original question")
        XCTAssertTrue(ChatMessage(stored).isAgentQuestion)
    }
    func testCorrelatedRowKeepsAdmissionRecoveryAndMissingAttachmentDescriptors() throws {
        let one = DeliveredFile(fileId: "one", name: "one.pdf", mediaType: "application/pdf", sizeBytes: 1)
        let two = DeliveredFile(fileId: "two", name: "two.pdf", mediaType: "application/pdf", sizeBytes: 2)
        var local = ChatMessage(id: "intent", role: "user", text: "Hello", files: [one, two])
        var delivery = OutgoingDelivery(scope: "alice/main", clientId: "intent", text: "Hello")
        delivery.apply(.attemptStarted, attempt: 1)
        delivery.apply(.attemptFailed, attempt: 1, code: "agent_unavailable", retryable: true)
        local.delivery = delivery
        var canonical = StoreMessage(id: "server", role: "user", sequence: 7, text: "Hello", status: "completed", createdAt: nil)
        canonical.clientMessageId = "intent"
        canonical.files = [one]
        var store = MessageStore()
        store.restored([canonical])
        var feed = ChatTimelineFeed()
        _ = feed.read(store)
        feed.send([local], store)
        let rows = feed.rows().messages
        XCTAssertEqual(rows.count, 1)
        let shown = try XCTUnwrap(rows.first)
        XCTAssertEqual(shown.sequence, 7); XCTAssertEqual(shown.files.map(\.id), ["one", "two"])
        XCTAssertEqual(shown.delivery?.phase, .failed); XCTAssertEqual(shown.delivery?.canRetry, true)
        XCTAssertEqual(shown.delivery?.serverMessageId, "server")
    }
    func testFirstMessageOutboxKeepsSourceAndClockAcrossRestart() throws {
        let suite = "creation-test-\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let source = FeedTaskSource(briefId: "brief", cardId: "item")
        let store = TaskCreationStore(defaults: defaults)
        XCTAssertNil(store.read(scope: "alice", source: source))
        let first = try store.prepare(scope: "alice", text: "Edited draft", attachments: [], source: source)
        let restarted = TaskCreationStore(defaults: defaults)
        let retry = try XCTUnwrap(restarted.read(scope: "alice", source: source))
        XCTAssertEqual(first.id, retry.id); XCTAssertEqual(first.context, retry.context); XCTAssertEqual(retry.source, source)
        XCTAssertThrowsError(try restarted.prepare(scope: "alice", text: "Edited draft", attachments: [], source: source))
        XCTAssertNil(restarted.read(scope: "bob", source: source))
        XCTAssertNil(restarted.read(scope: "alice", source: nil))
        XCTAssertThrowsError(try restarted.prepare(scope: "alice", text: "Changed draft", attachments: [], source: source))
        restarted.clear(scope: "alice", source: source)
        XCTAssertNil(store.read(scope: "alice", source: source))
        let next = try restarted.prepare(scope: "alice", text: "Edited draft", attachments: [], source: source)
        XCTAssertNotEqual(first.id, next.id)
    }

    func testCorruptAndMismatchedCacheFilesCannotAdvanceTheHistoryCursor() throws {
        let store = ConversationStore(scope: "cache-test-\(UUID().uuidString)")
        defer { store.reset() }
        store.store(try page(sequence: 1, text: "Saved reply"))
        let directory = store.directory.appendingPathComponent("messages")
        try Data("partial json".utf8).write(to: directory.appendingPathComponent("000000000003.json"))
        let mismatched = try page(sequence: 2, text: "Wrong filename").rawMessages[0]
        try mismatched.write(to: directory.appendingPathComponent("000000000004.json"))
        XCTAssertEqual(store.newestSequence, 1)
        XCTAssertEqual(store.latest(1).map(\.text), ["Saved reply"])
        XCTAssertEqual(store.before(5, limit: 1).map(\.sequence), [1])
        store.store(try page(sequence: 3, text: "Recovered from server"))
        XCTAssertEqual(store.newestSequence, 3)
        XCTAssertEqual(store.latest(1).map(\.text), ["Recovered from server"])
    }

    func testBlankTerminalRowsStayRefetchableAndCardOnlyRowsAreStored() throws {
        let store = ConversationStore(scope: "cache-test-\(UUID().uuidString)")
        defer { store.reset() }
        store.store(try page(sequence: 1, text: "", role: "user"))
        store.store(try page(sequence: 2, text: ""))
        XCTAssertNil(store.newestSequence)
        let part: [String: Any] = ["type": "data-instant-file", "data": [
            "schemaVersion": 1, "fileId": "file-a", "name": "Report.pdf", "mediaType": "application/pdf", "sizeBytes": 42,
        ]]
        let card = try page(sequence: 3, text: "", parts: [part])
        XCTAssertFalse(card.messages[0].files.isEmpty)
        store.store(card)
        XCTAssertEqual(store.newestSequence, 3)
        XCTAssertEqual(store.latest().first?.files.first?.fileId, "file-a")
    }

    func testGadgetLiveSessionIsStoredWithItsOrigin() throws {
        let store = ConversationStore(scope: "cache-test-\(UUID().uuidString)")
        defer { store.reset() }
        let part: [String: Any] = ["type": "data-impo-gadget", "data": [
            "origin": "live_session", "startedAt": "2026-10-16T00:00:00Z", "endedAt": "2026-10-16T00:06:00Z",
            "transcript": [["who": "person", "text": "Hi"], ["who": "gadget", "text": "Hello"]],
        ]]
        store.store(try page(sequence: 1, text: "", role: "user", parts: [part]))
        XCTAssertEqual(store.newestSequence, 1)
        guard case .liveSession(_, _, let transcript)? = store.latest().first?.gadget else { return XCTFail("Live session origin was not kept") }
        XCTAssertEqual(transcript.map(\.text), ["Hi", "Hello"])
    }

    /// F11: a Family message stored while its author was "QA Outsider" takes "Former member" once the account is deleted
    /// (contracts/family.md, Account deletion), on the next read and after a relaunch; its content stays as stored.
    func testAReadRewritesOnlyTheAuthorOfAStoredMessage() throws {
        let scope = "cache-test-\(UUID().uuidString)"
        let store = ConversationStore(scope: scope)
        defer { store.reset() }
        let outsider: [String: Any] = ["kind": "member", "userId": "user-outsider", "name": "QA Outsider", "imageUrl": "https://img.example/o", "self": false]
        let former: [String: Any] = ["kind": "member", "userId": NSNull(), "name": "Former member", "imageUrl": NSNull(), "self": false]
        store.store(try page(sequence: 4, text: "Hello Family", role: "user", author: outsider))
        XCTAssertEqual(store.latest().first?.author?.name, "QA Outsider")
        store.store(try page(sequence: 4, text: "Changed text", role: "user", author: former))
        let message = try XCTUnwrap(ConversationStore(scope: scope).latest().first, "a relaunch reads the same files")
        XCTAssertEqual(message.author?.name, "Former member")
        XCTAssertNil(message.author?.userId)
        XCTAssertNil(message.author?.imageUrl)
        XCTAssertEqual(message.text, "Hello Family", "stored content is never rewritten")
        store.store(try page(sequence: 4, text: "Hello Family", role: "user"))
        XCTAssertNil(store.latest().first?.author, "a read without an author removes it")
    }

    /// F11: with messages stored, the server read starts below the newest stored page, so a held message's changed
    /// author is read again on open, foreground resume and the sync event; with nothing stored, the newest page is read.
    func testReadsStartBelowTheNewestStoredPage() throws {
        let store = ConversationStore(scope: "cache-test-\(UUID().uuidString)")
        defer { store.reset() }
        var conversation = MessageStore()
        XCTAssertNil(store.readAfter(conversation))
        for sequence in 1...30 { store.store(try page(sequence: sequence, text: "Message \(sequence)")) }
        conversation.restored(store.latest().map(StoreMessage.init))
        XCTAssertEqual(store.readAfter(conversation), 20, "messages 21-30 are shown, so they are read again")
        XCTAssertEqual(store.readAfter(conversation, confirmed: 30), 30)
        conversation.restored([StoreMessage(id: "pending", role: "assistant", sequence: 29, text: "", status: "running", createdAt: nil)])
        XCTAssertEqual(store.readAfter(conversation, confirmed: 30), 28, "An unfinished reply must still be checked")
    }

    func testHistoryPlanStartsWithNewestWhenFarBehindAndReadsBackToTheOldestUnfinishedReply() throws {
        let cached = try XCTUnwrap(page(sequence: 380, text: "Cached").messages.last)
        let date = try XCTUnwrap(cached.createdAt.flatMap(ReadStateRules.date))
        let now = date.addingTimeInterval(60)
        var recent = MainChatHistoryPass(after: 360, storedTail: cached, serverTail: 390, confirmed: nil, interrupted: nil, now: now)
        XCTAssertEqual(recent.next, .forward(after: 360))
        try recent.received(page(sequence: 390, text: "First forward page", hasMore: true))
        XCTAssertEqual(recent.next, .forward(after: 390))
        XCTAssertNil(recent.gap)
        let stale = MainChatHistoryPass(after: 360, storedTail: cached, serverTail: nil, confirmed: nil, interrupted: nil, now: now.addingTimeInterval(300))
        XCTAssertEqual(stale.next, .newest)

        var largeGap = MainChatHistoryPass(after: 360, storedTail: cached, serverTail: 500, confirmed: nil, interrupted: nil, now: now)
        XCTAssertEqual(largeGap.next, .newest)
        try largeGap.received(page(sequence: 451, text: "Newest page", hasMore: true))
        XCTAssertEqual(largeGap.next, .backward(before: 451))
        XCTAssertEqual(largeGap.gap, MainChatHistoryGap(after: 360, before: 451))
        try largeGap.received(page(sequence: 401, text: "Gap page", hasMore: true))
        XCTAssertEqual(largeGap.next, .backward(before: 401))
        try largeGap.received(page(sequence: 351, text: "Covered the unfinished reply's sequence", hasMore: true))
        XCTAssertNil(largeGap.next)
        XCTAssertNil(largeGap.gap)

        let resumed = MainChatHistoryPass(after: 500, storedTail: nil, serverTail: 501, confirmed: 500, interrupted: MainChatHistoryGap(after: 360, before: 401), now: now)
        XCTAssertEqual(resumed.next, .newest)
    }

    private func page(sequence: Int, text: String, role: String = "assistant", parts: [[String: Any]] = [],
                      author: [String: Any]? = nil, clientMessageId: String? = nil, addressedTo: String? = nil, hasMore: Bool = false) throws -> ConversationPage {
        var message: [String: Any] = ["id": "message-\(sequence)", "role": role, "sequence": sequence,
            "text": text, "status": "completed", "createdAt": "2026-10-16T00:00:00Z", "parts": parts]
        if let author { message["author"] = author }
        if let clientMessageId { message["clientMessageId"] = clientMessageId }
        if let addressedTo { message["addressedTo"] = addressedTo }
        let data = try JSONSerialization.data(withJSONObject: ["conversationId": "main", "messages": [message],
            "activeSubmissions": [], "hasMore": hasMore, "nextAfterSequence": sequence])
        return try JSONDecoder().decode(ConversationPage.self, from: data)
    }
}

/// F11 on the real conversation model: a deleted member's message shows "Former member" on the newest stored page
/// after the next read, and on an older page as soon as that page is opened from this iPhone. The stored content
/// stays as it was; only `author` changes (contracts/conversation-cache.md).
@MainActor final class ConversationAuthorsTests: XCTestCase {
    private let outsider: [String: Any] = ["kind": "member", "userId": "user-outsider", "name": "QA Outsider", "imageUrl": "https://img.example/o", "self": false]
    private let former: [String: Any] = ["kind": "member", "userId": NSNull(), "name": "Former member", "imageUrl": NSNull(), "self": false]

    func testTheNewestStoredPageAndAnOpenedOlderPageTakeTheServersAuthors() async throws {
        let scope = "authors-test-\(UUID().uuidString)"
        let store = ConversationStore(scope: "\(scope)|task|task-a")
        defer { store.reset() }
        // What this iPhone stored while the outsider was still a member: messages 1-30.
        AuthorsServer.reset(authors: [15: outsider, 25: outsider])
        for sequence in 1...30 { store.store(try XCTUnwrap(AuthorsServer.page(sequence...sequence))) }
        XCTAssertEqual(store.latest(30).first { $0.sequence == 15 }?.author?.name, "QA Outsider")
        // contracts/family.md, Account deletion: the server now answers "Former member" for both messages.
        AuthorsServer.reset(authors: [15: former, 25: former])
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [AuthorsServer.self]
        let session = URLSession(configuration: config)
        addTeardownBlock { session.invalidateAndCancel() }
        let api = InstantClient(baseURL: URL(string: "http://127.0.0.1:39301")!, bearerToken: "test", session: session)
        let model = ConversationThreadModel(taskId: "task-a", title: "Family", backend: .live(api), storeScope: scope)
        model.start()
        let author = { (sequence: Int) in model.messages.first { $0.id == "said-\(sequence)" }?.author?.name }
        await waitUntil { author(25) == "Former member" }
        XCTAssertEqual(author(25), "Former member", "the newest stored page is read again")
        XCTAssertEqual(AuthorsServer.requests, ["after=20"])
        model.loadOlder()
        await waitUntil { author(15) != nil }
        await waitUntil { author(15) == "Former member" }
        XCTAssertEqual(author(15), "Former member", "an older page opened from the cache is read once for its authors")
        XCTAssertEqual(AuthorsServer.requests, ["after=20", "before=21"])
        XCTAssertEqual(model.messages.map(\.id).first, "said-11")
        let stored = try XCTUnwrap(ConversationStore(scope: "\(scope)|task|task-a").latest(30).first { $0.sequence == 15 })
        XCTAssertEqual(stored.author?.name, "Former member")
        XCTAssertNil(stored.author?.userId)
        XCTAssertEqual(stored.text, "Said 15", "stored content is never rewritten")
        await model.drain()
    }

    private func waitUntil(_ condition: () -> Bool) async {
        for _ in 0..<300 where !condition() { try? await Task.sleep(for: .milliseconds(10)) }
    }
}

/// A Conversation of 30 user messages whose authors the test sets; it pages like the API.
private final class AuthorsServer: URLProtocol, @unchecked Sendable {
    private static let lock = NSLock()
    nonisolated(unsafe) private static var authors: [Int: [String: Any]] = [:]
    nonisolated(unsafe) private static var log: [String] = []
    static var requests: [String] { lock.withLock { log } }
    static func reset(authors: [Int: [String: Any]]) { lock.withLock { self.authors = authors; log = [] } }

    static func body(_ sequences: [Int], hasMore: Bool, after: Int, before: Int) -> Data {
        let authors = lock.withLock { self.authors }
        let messages: [[String: Any]] = sequences.map { sequence in
            var message: [String: Any] = ["id": "said-\(sequence)", "role": "user", "sequence": sequence, "text": "Said \(sequence)",
                "status": "completed", "createdAt": "2026-11-13T00:00:00Z", "parts": [["type": "text", "text": "Said \(sequence)"]]]
            if let author = authors[sequence] { message["author"] = author }
            return message
        }
        return try! JSONSerialization.data(withJSONObject: ["taskId": "task-a", "title": "Family", "conversationId": "c", "messages": messages,
            "activeSubmissions": [], "hasMore": hasMore, "nextAfterSequence": sequences.last ?? after, "nextBeforeSequence": sequences.first ?? before])
    }

    static func page(_ sequences: ClosedRange<Int>) throws -> TaskConversationPage {
        try JSONDecoder().decode(TaskConversationPage.self, from: body(Array(sequences), hasMore: false, after: 0, before: 31))
    }

    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func startLoading() {
        let items = URLComponents(url: request.url!, resolvingAgainstBaseURL: false)?.queryItems ?? []
        let value = { (name: String) in items.first { $0.name == name }?.value.flatMap { Int($0) } }
        let limit = value("limit") ?? 10
        let all = Array(1...30)
        let data: Data
        if let after = value("afterSequence") {
            Self.lock.withLock { Self.log.append("after=\(after)") }
            let rest = all.filter { $0 > after }
            data = Self.body(Array(rest.prefix(limit)), hasMore: rest.count > limit, after: after, before: 31)
        } else {
            let before = value("beforeSequence") ?? 31
            Self.lock.withLock { Self.log.append("before=\(min(before, 31))") }
            let below = all.filter { $0 < before }
            data = Self.body(Array(below.suffix(limit)), hasMore: below.count > limit, after: 0, before: before)
        }
        client?.urlProtocol(self, didReceive: HTTPURLResponse(url: request.url!, statusCode: 200, httpVersion: nil,
            headerFields: ["Content-Type": "application/json"])!, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: data)
        client?.urlProtocolDidFinishLoading(self)
    }
    override func stopLoading() {}
}

@MainActor final class TaskCreationHandoffTests: XCTestCase {
    private let feed = FeedTaskSource(briefId: "brief", cardId: "card")

    func testASuccessfulCreateEmptiesNewTaskAndHandsTheMessageToItsTask() async throws {
        try await withLiveApp { app, scope, host in
            let tasks = ConversationsModel()
            let id = try await tasks.create("Plan my week", using: app)
            XCTAssertEqual(id, "created-task")
            XCTAssertEqual(TaskCreationServer.posts(host), 1)
            XCTAssertNil(TaskCreationStore().read(scope: scope, source: nil))
            XCTAssertNil(tasks.pendingCreation(using: app, source: nil))
            XCTAssertEqual(acceptedTexts(scope, id), ["Plan my week"])
            XCTAssertEqual(tasks.thread(for: id, app: app).messages.filter { $0.text == "Plan my week" }.map(\.delivery?.phase), [.accepted])
        }
    }

    func testAStoredReceiptMovesToItsTaskAndNewTaskOpensEmpty() async throws {
        try await withLiveApp { app, scope, host in
            let store = TaskCreationStore()
            try accept(store.prepare(scope: scope, text: "Earlier task", attachments: [], source: nil), taskId: "earlier-task", scope: scope)
            try accept(store.prepare(scope: scope, text: "Card task", attachments: [], source: feed), taskId: "card-task", scope: scope)
            let tasks = ConversationsModel()
            XCTAssertNil(tasks.pendingCreation(using: app, source: nil))
            XCTAssertNil(tasks.pendingCreation(using: app, source: feed))
            XCTAssertNil(store.read(scope: scope, source: nil))
            XCTAssertNil(store.read(scope: scope, source: feed))
            XCTAssertEqual(acceptedTexts(scope, "earlier-task"), ["Earlier task"])
            XCTAssertEqual(acceptedTexts(scope, "card-task"), ["Card task"])
            XCTAssertEqual(TaskCreationServer.posts(host), 0)
            XCTAssertNoThrow(try store.prepare(scope: scope, text: "Next task", attachments: [], source: nil))
        }
    }

    func testAnUnconfirmedCreationStaysOnNewTaskWithRetry() async throws {
        try await withLiveApp(failing: true) { app, scope, host in
            let tasks = ConversationsModel()
            do { _ = try await tasks.create("Not confirmed", using: app); XCTFail("The server refused the create") } catch {}
            XCTAssertEqual(TaskCreationServer.posts(host), 1)
            let shown = try XCTUnwrap(tasks.pendingCreation(using: app, source: nil))
            XCTAssertEqual(shown.text, "Not confirmed")
            XCTAssertNil(shown.receipt)
            XCTAssertEqual(shown.delivery?.phase, .failed)
            XCTAssertEqual(shown.delivery?.canRetry, true)
            XCTAssertEqual(TaskCreationStore().read(scope: scope, source: nil)?.id, shown.id)
            XCTAssertEqual(tasks.pendingCreation(using: app, source: nil)?.id, shown.id)
            XCTAssertTrue(acceptedTexts(scope, "created-task").isEmpty)
        }
    }

    private func withLiveApp(failing: Bool = false, _ body: (AppModel, String, String) async throws -> Void) async throws {
        let suite = "TaskCreationHandoffTests.\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [TaskCreationServer.self]
        let session = URLSession(configuration: config)
        addTeardownBlock { session.invalidateAndCancel() }
        let app = AppModel(defaults: defaults, session: session)
        addTeardownBlock { await app.drain() }
        let host = (failing ? "failing-" : "") + "creation-" + UUID().uuidString.lowercased() + ".local"
        app.useLiveBackend = true; app.backendURL = "http://\(host)"
        let scope = try XCTUnwrap(app.listeningScope)
        let store = TaskCreationStore()
        let keys = [store.deliveryScope(scope: scope, source: nil), store.deliveryScope(scope: scope, source: feed)]
            + ["created-task", "earlier-task", "card-task"].flatMap { [threadKey(scope, $0), threadKey(scope, $0) + ".accepted"] }
        defer { for key in keys { UserDefaults.standard.removeObject(forKey: key) } }
        try await body(app, scope, host)
    }

    private func accept(_ command: PendingTaskCreation, taskId: String, scope: String) throws {
        var accepted = command
        let receipt = try JSONDecoder().decode(TaskReceipt.self, from: JSONSerialization.data(withJSONObject: [
            "taskId": taskId, "conversationId": "conversation-\(taskId)", "messageId": "message-\(taskId)", "submissionId": "submission-\(taskId)"]))
        accepted.receipt = receipt
        accepted.delivery?.apply(.receiptAccepted, receiptKey: receipt.submissionId, serverMessageId: receipt.messageId)
        try TaskCreationStore().update(accepted, scope: scope)
    }

    private func threadKey(_ scope: String, _ taskId: String) -> String {
        "instant.taskInput." + SHA256.hash(data: Data(scope.utf8)).map { String(format: "%02x", $0) }.joined() + "." + taskId
    }

    private func acceptedTexts(_ scope: String, _ taskId: String) -> [String] {
        guard let data = UserDefaults.standard.data(forKey: threadKey(scope, taskId) + ".accepted"),
              let values = try? JSONSerialization.jsonObject(with: data) as? [[String: Any]] else { return [] }
        return values.compactMap { $0["text"] as? String }
    }
}

private final class TaskCreationServer: URLProtocol, @unchecked Sendable {
    private static let lock = NSLock()
    nonisolated(unsafe) private static var created: [String: Int] = [:]
    static func posts(_ host: String) -> Int { lock.withLock { created[host] ?? 0 } }
    override class func canInit(with request: URLRequest) -> Bool { request.url?.host?.hasSuffix(".local") == true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func startLoading() {
        let url = request.url!, host = url.host!
        guard request.httpMethod == "POST", url.path == "/api/v1/tasks" else { client?.urlProtocol(self, didFailWithError: URLError(.unsupportedURL)); return }
        Self.lock.withLock { Self.created[host, default: 0] += 1 }
        let failing = host.hasPrefix("failing-")
        let body: [String: Any] = failing ? ["error": ["code": "agent_unavailable", "message": "Unavailable", "retryable": true]]
            : ["taskId": "created-task", "conversationId": "conversation", "messageId": "message", "submissionId": "submission"]
        client?.urlProtocol(self, didReceive: HTTPURLResponse(url: url, statusCode: failing ? 503 : 200, httpVersion: nil,
            headerFields: ["Content-Type": "application/json"])!, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: try! JSONSerialization.data(withJSONObject: body))
        client?.urlProtocolDidFinishLoading(self)
    }
    override func stopLoading() {}
}
