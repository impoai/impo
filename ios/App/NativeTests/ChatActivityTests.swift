import Foundation
import CryptoKit
import InstantClient
import XCTest
@testable import Instant

enum MainChatSyncFixture {
    static let personal = "11111111-1111-4111-8111-111111111111"
    static let group = "7d0c2a8e-4a51-4d0e-9a55-0d7c7f1b2a10"

    static func page(_ request: URLRequest, personal history: [String: Any], group: [String: Any]? = nil,
                     version: Int? = nil,
                     gap: [String: Int]? = nil, groupGap: [String: Int]? = nil) -> [String: Any] {
        let since = URLComponents(url: request.url!, resolvingAgainstBaseURL: false)?.queryItems?
            .first { $0.name == "since" }?.value.flatMap(Int.init) ?? 0
        let conversations = [(personal, history, gap)] + (group.map { [(Self.group, $0, groupGap)] } ?? [])
        let spaces: [[String: Any]] = conversations.map { owner, history, _ in
            ["ownerId": owner, "kind": owner == personal ? "personal" : "family", "conversationId": history["conversationId"] ?? NSNull(),
             "membershipId": owner == personal ? NSNull() as Any : "grant", "lastReadSequence": 0, "unreadCount": 0]
        }
        let changes: [[String: Any]] = conversations.map { owner, history, gap in
            let rows = history["messages"] as? [[String: Any]] ?? []
            var change: [String: Any] = ["ownerId": owner, "conversationId": history["conversationId"] ?? "conversation",
                "messages": rows.sorted { ($0["sequence"] as? Int ?? 0) > ($1["sequence"] as? Int ?? 0) },
                "activeSubmissions": history["activeSubmissions"] ?? [], "deleted": []]
            if let gap { change["gap"] = gap }
            return change
        }
        return ["version": version ?? since + 1, "nextCursor": NSNull(), "spaces": spaces, "changes": changes]
    }
}

@MainActor final class ChatActivityTests: XCTestCase {
    func testUnreadableThreadPendingAndMixedDeliveryRecordsStillLoadHistoryWithoutPosting() async throws {
        let fixture = ActivityFixture(self)
        let scope = "corrupt-task-" + fixture.host
        let key = "instant.taskInput." + SHA256.hash(data: Data(scope.utf8)).map { String(format: "%02x", $0) }.joined() + ".task"
        let raw = Data("{unreadable".utf8)
        var delivery = OutgoingDelivery(scope: key, clientId: "accepted-original", text: "Original accepted")
        delivery.apply(.receiptAccepted, receiptKey: "run", serverMessageId: "other-canonical")
        let valid: [String: Any] = ["id": "accepted-original", "text": "Original accepted", "attachments": [],
            "context": try XCTUnwrap(OutgoingStoredJSON.encode(MessageClientContext.current())), "delivery": try XCTUnwrap(OutgoingStoredJSON.encode(delivery))]
        let opaque: [String: Any] = ["id": "opaque-original", "delivery": NSNull()]
        UserDefaults.standard.set(raw, forKey: key)
        UserDefaults.standard.set(try JSONSerialization.data(withJSONObject: [valid, opaque]), forKey: key + ".accepted")
        defer { UserDefaults.standard.removeObject(forKey: key); UserDefaults.standard.removeObject(forKey: key + ".accepted"); ConversationStore(scope: "\(scope)|task|task").reset() }
        let api = InstantClient(baseURL: URL(string: "http://\(fixture.host)")!, bearerToken: "test", session: fixture.session)
        let thread = fixture.adopt(ConversationThreadModel(taskId: "task", title: "Task", backend: .live(api), storeScope: scope))
        XCTAssertNotNil(thread.deliveryRecovery); XCTAssertFalse(thread.send("Keep draft"))
        thread.start()
        try await wait { ActivityProtocol.state(fixture.host).reads == 1 }
        ActivityProtocol.history(fixture.host, active: false)
        try await wait { thread.messages.contains { $0.id == "reply" } }
        XCTAssertTrue(thread.messages.contains { $0.id == "accepted-original" })
        XCTAssertEqual(ActivityProtocol.state(fixture.host).posts, 0); XCTAssertEqual(UserDefaults.standard.data(forKey: key), raw)
        let accepted = try XCTUnwrap(UserDefaults.standard.data(forKey: key + ".accepted"))
        XCTAssertTrue(OutgoingStoredJSON.array(accepted)?.contains { ($0 as? NSDictionary) == (opaque as NSDictionary) } == true)
    }

    func testLostRecoveryReceiptReconcilesEndedAndPendingAttemptsOnlyOnce() async throws {
        let fixture = ActivityFixture(self)
        // A lost Continue receipt was saved as unconfirmed before relaunch. Its request then ends and leaves the list.
        let scope = try XCTUnwrap(fixture.model.listeningScope)
        fixture.defaults.set(try JSONSerialization.data(withJSONObject: [scope + "|device-read": ["id": "lost-command"]]), forKey: "instant.deviceRecovery.unconfirmed")
        let model = fixture.reopen()
        defer { model.suspendStream() }
        for (index, status) in [nil, "pending"].enumerated() {
            ActivityProtocol.recovery(fixture.host, status: status, submissionID: "recovery-run-\(index)")
            await model.refreshDeviceRecoveries()
            try await wait { ActivityProtocol.state(fixture.host).reads == index + 1 }
            ActivityProtocol.history(fixture.host, active: false)
            try await wait { !model.isLoadingHistory }
            XCTAssertEqual(model.messages.last?.text, "Finished reply")
            await model.refreshDeviceRecoveries()
            XCTAssertFalse(model.isLoadingHistory)
            XCTAssertEqual(ActivityProtocol.state(fixture.host).reads, index + 1)
        }
        XCTAssertEqual(ActivityProtocol.state(fixture.host).posts, 0, "Recovery reconciliation only reads history")
    }

    func testRegistrationKeepsOneInstallationIdentityAcrossReconnectAndRelaunch() async throws {
        let fixture = ActivityFixture(self), another = ActivityFixture(self)
        let api = InstantClient(baseURL: URL(string: "http://\(fixture.host)")!, bearerToken: "test", session: fixture.session)
        let owner = try XCTUnwrap(fixture.model.listeningScope)
        _ = try await fixture.model.registerWatchQuestionDevice(owner: owner, client: api)
        _ = try await fixture.model.registerWatchQuestionDevice(owner: owner, client: api)
        let reopened = fixture.reopen()
        defer { reopened.suspendStream() }
        _ = try await reopened.registerWatchQuestionDevice(owner: owner, client: api)
        _ = try await another.model.registerWatchQuestionDevice(owner: try XCTUnwrap(another.model.listeningScope), client: api)
        let ids = ActivityProtocol.state(fixture.host).registrationIDs
        XCTAssertEqual(ids.count, 4)
        XCTAssertEqual(Set(ids.prefix(3)).count, 1)
        XCTAssertNotEqual(ids[0], ids[3], "A different installation gets a different identity")
    }

    func testUnhydratedCompletedHistoryRefreshesWithoutReopeningOrResending() async throws {
        let fixture = ActivityFixture(self)
        let restore = Task { await fixture.model.restoreConversation() }
        try await wait { ActivityProtocol.state(fixture.host).reads == 1 }
        ActivityProtocol.history(fixture.host, active: false, unhydrated: true)
        try await wait { ActivityProtocol.state(fixture.host).reads == 2 }
        XCTAssertTrue(fixture.model.isLoadingHistory)
        XCTAssertTrue(fixture.model.messages.isEmpty)
        ActivityProtocol.history(fixture.host, active: false)
        await restore.value
        XCTAssertEqual(fixture.model.messages.last?.text, "Finished reply")
        XCTAssertFalse(fixture.model.isLoadingHistory)
        XCTAssertEqual(ActivityProtocol.state(fixture.host).posts, 0)
    }

    func testUnhydratedHistoryHasBoundedRetriesAndAnExplicitRetryState() async throws {
        let fixture = ActivityFixture(self)
        let restore = Task { await fixture.model.restoreConversation() }
        for read in 1...4 {
            try await wait(timeout: 5) { ActivityProtocol.state(fixture.host).reads == read }
            ActivityProtocol.history(fixture.host, active: false, unhydrated: true)
        }
        await restore.value
        XCTAssertFalse(fixture.model.isLoadingHistory)
        XCTAssertEqual(fixture.model.connection, .unreachable, "Unfinished hydration ends in the thin Reload line")
        XCTAssertEqual(ActivityProtocol.state(fixture.host).posts, 0)
        fixture.model.retry()
        try await wait { ActivityProtocol.state(fixture.host).reads == 5 }
        ActivityProtocol.history(fixture.host, active: false)
        await fixture.model.restoreConversation()
        XCTAssertEqual(fixture.model.messages.last?.text, "Finished reply")
        XCTAssertNil(fixture.model.connection)
        XCTAssertEqual(ActivityProtocol.state(fixture.host).posts, 0)
    }

    func testAnEmptyConversationDoesNotEnterHydrationRetries() async throws {
        let fixture = ActivityFixture(self)
        let restore = Task { await fixture.model.restoreConversation() }
        try await wait { ActivityProtocol.state(fixture.host).reads == 1 }
        ActivityProtocol.history(fixture.host, active: false, empty: true)
        await restore.value
        XCTAssertEqual(ActivityProtocol.state(fixture.host).reads, 1)
        XCTAssertTrue(fixture.model.messages.isEmpty)
        XCTAssertFalse(fixture.model.isLoadingHistory)
        XCTAssertNil(fixture.model.connection)
    }

    func testAnAheadOfServerCheckpointRebootsWithoutHidingTheCachedConversation() async throws {
        let fixture = ActivityFixture(self)
        let first = Task { await fixture.model.restoreConversation() }
        try await wait { ActivityProtocol.state(fixture.host).syncSince == [0] }
        ActivityProtocol.history(fixture.host, active: false, version: 17)
        await first.value
        XCTAssertEqual(fixture.model.mainChatSync.version, 17)

        fixture.model.retry()
        try await wait { ActivityProtocol.state(fixture.host).syncSince == [0, 17] }
        ActivityProtocol.serverBehind(fixture.host)
        try await wait { ActivityProtocol.state(fixture.host).syncSince == [0, 17, 0] }
        XCTAssertEqual(fixture.model.messages.last?.text, "Finished reply")
        ActivityProtocol.history(fixture.host, active: false, empty: true, version: 3)
        await fixture.model.restoreConversation()
        XCTAssertEqual(fixture.model.mainChatSync.version, 3)
        XCTAssertEqual(fixture.model.messages.last?.text, "Finished reply")
        XCTAssertEqual(ActivityProtocol.state(fixture.host).posts, 0)
    }

    func testIdentityChangeDuringInitialHistoryCannotStrandFutureRestoration() async throws {
        let fixture = ActivityFixture(self)
        let old = Task { await fixture.model.restoreConversation() }
        try await wait { ActivityProtocol.state(fixture.host).reads == 1 }
        fixture.model.usesRealAuth = true
        ActivityProtocol.history(fixture.host, active: false)
        await old.value
        XCTAssertFalse(fixture.model.isLoadingHistory)
        fixture.model.usesRealAuth = false
        let restored = Task { await fixture.model.restoreConversation() }
        try await wait { ActivityProtocol.state(fixture.host).reads == 2 }
        ActivityProtocol.history(fixture.host, active: false)
        await restored.value
        XCTAssertEqual(fixture.model.messages.last?.text, "Finished reply")
        XCTAssertNil(fixture.model.connection)
    }

    func testHistoryWaitsForAnAuthenticatedScopeInsteadOfUsingTheLocalIdentity() async throws {
        let fixture = ActivityFixture(self)
        fixture.model.usesRealAuth = true
        guard fixture.model.listeningScope == nil else { throw XCTSkip("This check requires no signed-in Clerk account") }
        await fixture.model.restoreConversation()
        XCTAssertEqual(ActivityProtocol.state(fixture.host).reads, 0)
        fixture.model.usesRealAuth = false
        let restored = Task { await fixture.model.restoreConversation() }
        try await wait { ActivityProtocol.state(fixture.host).reads == 1 }
        ActivityProtocol.history(fixture.host, active: false)
        await restored.value
        XCTAssertEqual(fixture.model.messages.last?.text, "Finished reply")
    }

    func testColdRestoreStaysIdleAndOverlappingRestoresShareOneRead() async throws {
        let fixture = ActivityFixture(self)
        let first = Task { await fixture.model.restoreConversation() }
        try await wait { ActivityProtocol.state(fixture.host).reads == 1 }
        XCTAssertFalse(fixture.model.isThinking)
        let second = Task { await fixture.model.restoreConversation() }
        await Task.yield()
        XCTAssertFalse(fixture.model.isThinking)
        ActivityProtocol.history(fixture.host, active: false)
        await first.value
        await second.value
        XCTAssertEqual(ActivityProtocol.state(fixture.host).reads, 1)
        XCTAssertFalse(fixture.model.isThinking)
        XCTAssertEqual(fixture.model.messages.last?.text, "Finished reply")
    }

    func testWarmResumeAndCachedColdRestoreStayIdleDuringNetworkReads() async throws {
        let fixture = ActivityFixture(self)
        let initial = Task { await fixture.model.restoreConversation() }
        try await wait { ActivityProtocol.state(fixture.host).reads == 1 }
        ActivityProtocol.history(fixture.host, active: false)
        await initial.value
        fixture.model.suspendStream()
        let warm = Task { await fixture.model.restoreConversation() }
        try await wait { ActivityProtocol.state(fixture.host).reads == 2 }
        XCTAssertFalse(fixture.model.isThinking)
        ActivityProtocol.history(fixture.host, active: false)
        await warm.value
        fixture.model.suspendStream()

        let reopened = fixture.reopen()
        defer { reopened.suspendStream() }
        let cold = Task { await reopened.restoreConversation() }
        try await wait { ActivityProtocol.state(fixture.host).reads == 3 }
        XCTAssertEqual(reopened.messages.last?.text, "Finished reply")
        XCTAssertFalse(reopened.isThinking)
        ActivityProtocol.history(fixture.host, active: false)
        await cold.value
        XCTAssertEqual(ActivityProtocol.state(fixture.host).posts, 0)
    }

    func testRestoredReplyThinksOnlyAfterConfirmationAndStopsBeforeFinalHistory() async throws {
        let fixture = ActivityFixture(self)
        let restore = Task { await fixture.model.restoreConversation() }
        try await wait { ActivityProtocol.state(fixture.host).reads == 1 }
        XCTAssertFalse(fixture.model.isThinking)
        ActivityProtocol.history(fixture.host, active: true)
        try await wait { ActivityProtocol.state(fixture.host).streams == 1 }
        XCTAssertTrue(fixture.model.isThinking)
        XCTAssertEqual(fixture.model.activeSubmission, "run")
        ActivityProtocol.finish(fixture.host)
        try await wait { ActivityProtocol.state(fixture.host).reads == 2 }
        XCTAssertFalse(fixture.model.isThinking, "A terminal stream must not look busy during final synchronization")
        XCTAssertNil(fixture.model.activeSubmission)
        ActivityProtocol.history(fixture.host, active: false)
        await restore.value
        XCTAssertFalse(fixture.model.isThinking)
    }

    func testSendingDuringIdleRestoreReplacesTheReadWithoutLosingBusyState() async throws {
        let fixture = ActivityFixture(self)
        let restore = Task { await fixture.model.restoreConversation() }
        try await wait { ActivityProtocol.state(fixture.host).reads == 1 }
        XCTAssertTrue(fixture.model.send("New request"))
        XCTAssertTrue(fixture.model.hasSendingChatInput)
        try await wait { ActivityProtocol.state(fixture.host).reads == 2 }
        await restore.value
        XCTAssertEqual(fixture.model.activeSubmission, "run", "Cancelled restoration must not clear the new send's state")
        XCTAssertEqual(ActivityProtocol.state(fixture.host).posts, 1)
        ActivityProtocol.history(fixture.host, active: true)
        try await wait { ActivityProtocol.state(fixture.host).streams == 1 }
        ActivityProtocol.finish(fixture.host)
        try await wait { ActivityProtocol.state(fixture.host).reads == 3 }
        ActivityProtocol.history(fixture.host, active: false)
        await fixture.model.restoreConversation()
        XCTAssertFalse(fixture.model.isThinking)
        XCTAssertNil(fixture.model.connection)
    }

    func testSuspendedActiveReplyIsReconfirmedOnForegroundWithoutResending() async throws {
        let fixture = ActivityFixture(self)
        let initial = Task { await fixture.model.restoreConversation() }
        try await wait { ActivityProtocol.state(fixture.host).reads == 1 }
        ActivityProtocol.history(fixture.host, active: true)
        try await wait { ActivityProtocol.state(fixture.host).streams == 1 }
        fixture.model.suspendStream()
        await initial.value
        XCTAssertFalse(fixture.model.isThinking)
        let resumed = Task { await fixture.model.restoreConversation() }
        try await wait { ActivityProtocol.state(fixture.host).reads == 2 }
        XCTAssertFalse(fixture.model.isThinking)
        ActivityProtocol.history(fixture.host, active: true)
        try await wait { ActivityProtocol.state(fixture.host).streams == 2 }
        XCTAssertTrue(fixture.model.isThinking)
        XCTAssertEqual(ActivityProtocol.state(fixture.host).posts, 0)
        ActivityProtocol.finish(fixture.host)
        try await wait { ActivityProtocol.state(fixture.host).reads == 3 }
        ActivityProtocol.history(fixture.host, active: false)
        await resumed.value
        XCTAssertFalse(fixture.model.isThinking)
    }

    func testActiveReplyAcceptsSteeringWithoutWaitingForItsStreamToEnd() async throws {
        let fixture = ActivityFixture(self)
        let old = Task { await fixture.model.restoreConversation() }
        try await wait { ActivityProtocol.state(fixture.host).reads == 1 }
        ActivityProtocol.history(fixture.host, active: true)
        try await wait { ActivityProtocol.state(fixture.host).streams == 1 }
        XCTAssertTrue(fixture.model.isThinking)
        XCTAssertFalse(fixture.model.hasSendingChatInput)
        XCTAssertTrue(fixture.model.send("Updated request"))
        try await wait { ActivityProtocol.state(fixture.host).posts == 1 }
        XCTAssertEqual(ActivityProtocol.state(fixture.host).bodies.last?["steer"] as? Bool, true)
        try await wait { ActivityProtocol.state(fixture.host).reads == 2 }
        await old.value
        XCTAssertFalse(fixture.model.hasSendingChatInput)
        ActivityProtocol.history(fixture.host, active: true)
        try await wait { ActivityProtocol.state(fixture.host).streams == 2 }
        ActivityProtocol.finish(fixture.host)
        try await wait { ActivityProtocol.state(fixture.host).reads == 3 }
        ActivityProtocol.history(fixture.host, active: false)
        await fixture.model.restoreConversation()
        XCTAssertNil(fixture.model.connection)
    }

    func testTaskSteeringRestoresTheExactUnconfirmedRequestAndAcceptsAnotherWhileRunning() async throws {
        let fixture = ActivityFixture(self)
        let scope = try XCTUnwrap(fixture.model.listeningScope)
        let outbox = scope + "|task|task"
        let api = InstantClient(baseURL: URL(string: "http://\(fixture.host)")!, bearerToken: "test", session: fixture.session)
        let unsent = { fixture.model.chatOutbox.entries(outbox).filter { $0.delivery.phase != .accepted } }
        let first = fixture.adopt(ConversationThreadModel(taskId: "task", title: "Task", backend: .live(api), storeScope: scope, app: fixture.model))
        defer { first.stop(); ConversationStore(scope: outbox).reset() }
        ActivityProtocol.failNextTaskPost(fixture.host)
        XCTAssertTrue(first.send("Original task correction"))
        try await wait { unsent().first?.delivery.phase == .failed }
        let original = try XCTUnwrap(unsent().first?.id)
        XCTAssertTrue(first.send("A later correction is not held back"))
        try await wait { ActivityProtocol.state(fixture.host).posts == 2 && unsent().map(\.id) == [original] }
        first.stop()
        // Recreate after the first command was saved, as on a cold return to the task.
        let retry = fixture.adopt(ConversationThreadModel(taskId: "task", title: "Task", backend: .live(api), storeScope: scope, app: fixture.model))
        defer { retry.stop() }
        XCTAssertTrue(retry.isQueued(original))
        retry.handleQueuedMessage(original)
        XCTAssertEqual(fixture.model.chatOutbox.entries(outbox).last?.id, original, "Retry moves the message to the end")
        try await wait { ActivityProtocol.state(fixture.host).posts == 3 && unsent().isEmpty }
        let posts = ActivityProtocol.state(fixture.host).bodies
        XCTAssertEqual(posts[0] as NSDictionary, posts[2] as NSDictionary)
        XCTAssertEqual(posts[2]["steer"] as? Bool, true)
        retry.start()
        try await wait { ActivityProtocol.state(fixture.host).reads == 1 }
        ActivityProtocol.history(fixture.host, active: true)
        try await wait { ActivityProtocol.state(fixture.host).streams == 1 }
        XCTAssertTrue(retry.isRunning)
        XCTAssertTrue(retry.send("Another correction during the reply"))
        try await wait { ActivityProtocol.state(fixture.host).reads == 2 }
        XCTAssertNotEqual(ActivityProtocol.state(fixture.host).bodies[3]["clientMessageId"] as? String, posts[2]["clientMessageId"] as? String)
        ActivityProtocol.history(fixture.host, active: false)
        try await wait { !retry.isRunning }
        XCTAssertNil(retry.connection)
    }

    func testAnOldSavedTaskMessageMovesToTheQueueAndKeepsItsIdentity() async throws {
        let fixture = ActivityFixture(self)
        let scope = try XCTUnwrap(fixture.model.listeningScope)
        let outbox = scope + "|task|task"
        let key = "instant.taskInput." + SHA256.hash(data: Data(scope.utf8)).map { String(format: "%02x", $0) }.joined() + ".task"
        let id = UUID().uuidString
        var delivery = OutgoingDelivery(scope: key, clientId: id, text: "Saved by the older app")
        delivery.apply(.attemptStarted, attempt: 1)
        let saved: [String: Any] = ["id": id, "text": "Saved by the older app", "attachments": [],
            "context": try XCTUnwrap(OutgoingStoredJSON.encode(MessageClientContext.current())), "delivery": try XCTUnwrap(OutgoingStoredJSON.encode(delivery))]
        UserDefaults.standard.set(try JSONSerialization.data(withJSONObject: saved), forKey: key)
        defer { UserDefaults.standard.removeObject(forKey: key); ConversationStore(scope: outbox).reset() }
        let api = InstantClient(baseURL: URL(string: "http://\(fixture.host)")!, bearerToken: "test", session: fixture.session)
        let thread = fixture.adopt(ConversationThreadModel(taskId: "task", title: "Task", backend: .live(api), storeScope: scope, app: fixture.model))
        defer { thread.stop() }
        thread.start()
        XCTAssertNil(UserDefaults.standard.object(forKey: key))
        XCTAssertEqual(fixture.model.chatOutbox.entries(outbox).map(\.id), [id])
        XCTAssertEqual(fixture.model.chatOutbox.entries(outbox).first?.delivery.canRetry, true)
        XCTAssertEqual(thread.messages.filter { $0.delivery?.clientId == id }.count, 1)
        XCTAssertEqual(ActivityProtocol.state(fixture.host).posts, 0)
        thread.handleQueuedMessage(id)
        try await wait { ActivityProtocol.state(fixture.host).posts == 1 }
        XCTAssertEqual(ActivityProtocol.state(fixture.host).bodies.first?["clientMessageId"] as? String, id)
        ActivityProtocol.history(fixture.host, active: false)
    }

    func testATaskReplyIsOneRowFromThinkingToItsText() async throws {
        let fixture = ActivityFixture(self)
        let scope = "task-thinking-" + fixture.host
        let api = InstantClient(baseURL: URL(string: "http://\(fixture.host)")!, bearerToken: "test", session: fixture.session)
        let thread = fixture.adopt(ConversationThreadModel(taskId: "task", title: "Task", backend: .live(api), storeScope: scope))
        defer { thread.stop(); ConversationStore(scope: "\(scope)|task|task").reset() }
        thread.start()
        try await wait { ActivityProtocol.state(fixture.host).reads == 1 }
        ActivityProtocol.history(fixture.host, active: true)
        try await wait { ActivityProtocol.state(fixture.host).streams == 1 }
        let rows = ChatRowIdentity.rowIDs(thread.visibleMessages)
        XCTAssertEqual(rows, ["user", "reply"])
        XCTAssertEqual(thread.visibleMessages.last?.isReplyPlaceholder, true, "Thinking is the reply row")
        ActivityProtocol.finish(fixture.host)
        try await wait { ActivityProtocol.state(fixture.host).reads == 2 }
        XCTAssertFalse(thread.isRunning, "The run is over")
        XCTAssertFalse(thread.messages.contains { $0.id == "reply" }, "The reply has nothing to show yet")
        XCTAssertEqual(ChatRowIdentity.rowIDs(thread.visibleMessages), rows)
        XCTAssertEqual(thread.visibleMessages.last?.isReplyPlaceholder, true, "The row keeps Thinking until its text is here")
        ActivityProtocol.history(fixture.host, active: false)
        try await wait { thread.messages.contains { $0.id == "reply" } }
        XCTAssertEqual(ChatRowIdentity.rowIDs(thread.visibleMessages), rows, "The text arrives in the same row")
        XCTAssertEqual(thread.visibleMessages.last?.replyOpen, false)
        XCTAssertTrue(thread.replySlots.isEmpty)
    }

    func testWatchReceiptRefreshesTheSameMainChatWithoutPostingAgain() async throws {
        let fixture = ActivityFixture(self)
        let initial = Task { await fixture.model.restoreConversation() }
        try await wait { ActivityProtocol.state(fixture.host).reads == 1 }
        ActivityProtocol.history(fixture.host, active: true)
        try await wait { ActivityProtocol.state(fixture.host).streams == 1 }
        fixture.model.watchQuestionWasSent(owner: "another-account")
        XCTAssertEqual(ActivityProtocol.state(fixture.host).reads, 1)
        fixture.model.watchQuestionWasSent(owner: try XCTUnwrap(fixture.model.listeningScope))
        try await wait { ActivityProtocol.state(fixture.host).reads == 2 }
        await initial.value
        ActivityProtocol.history(fixture.host, active: false)
        await fixture.model.restoreConversation()
        XCTAssertEqual(ActivityProtocol.state(fixture.host).posts, 0)
        XCTAssertFalse(fixture.model.isThinking)
        XCTAssertEqual(fixture.model.messages.last?.text, "Finished reply")
    }

    private func wait(timeout: Int = 3, _ condition: () -> Bool) async throws {
        for _ in 0..<(timeout * 100) {
            if condition() { return }
            try await Task.sleep(for: .milliseconds(10))
        }
        throw NSError(domain: "ChatActivityTests", code: 1,
                      userInfo: [NSLocalizedDescriptionKey: "Controlled conversation request did not arrive"])
    }

    /// A finished Call or Live session is a user message without text, but it is not a voice
    /// message waiting for its transcript; treating it as one made every later hold transcribe only.
    func testFinishedCallIsNotAPendingVoiceMessage() {
        XCTAssertTrue(ChatMessage(role: "user", text: "").awaitsTranscript)
        XCTAssertFalse(ChatMessage(role: "user", text: "Hello").awaitsTranscript)
        XCTAssertFalse(ChatMessage(role: "assistant", text: "").awaitsTranscript)
        let call = CallRecord(startedAt: "2026-10-25T13:30:00Z", endedAt: "2026-10-25T13:39:35Z", transcript: [])
        XCTAssertFalse(ChatMessage(role: "user", text: "", call: call).awaitsTranscript)
        XCTAssertFalse(ChatMessage(role: "user", text: "", gadget: .liveSession(startedAt: "a", endedAt: "b", transcript: [])).awaitsTranscript)
    }
}

@MainActor private final class ActivityFixture {
    let host = "activity-" + UUID().uuidString.lowercased() + ".local"
    let suite = "chat-activity-" + UUID().uuidString
    let defaults: UserDefaults
    let session: URLSession
    let model: AppModel
    /// Everything that uses `session`; teardown drains each one before the session closes.
    private var models: [AppModel] = []
    private var threads: [ConversationThreadModel] = []
    init(_ test: XCTestCase) {
        defaults = UserDefaults(suiteName: suite)!
        defaults.set(true, forKey: "instant.live")
        defaults.set("http://\(host)", forKey: "instant.backend")
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [ActivityProtocol.self]
        session = URLSession(configuration: config)
        ActivityProtocol.prepare(host)
        model = AppModel(defaults: defaults, session: session, appliesLaunchServerOverrides: false)
        models = [model]
        test.addTeardownBlock { [self] in await close() }
    }
    /// The same account opened again, as after a relaunch.
    func reopen() -> AppModel {
        let reopened = AppModel(defaults: defaults, session: session, appliesLaunchServerOverrides: false)
        models.append(reopened)
        return reopened
    }
    func adopt(_ thread: ConversationThreadModel) -> ConversationThreadModel {
        threads.append(thread)
        return thread
    }
    private func close() async {
        for model in models { await model.drain() }
        for thread in threads { await thread.drain() }
        session.invalidateAndCancel()
        ActivityProtocol.remove(host)
        ConversationStore(scope: "http://\(host)|instant-dev-alice").reset()
        defaults.removePersistentDomain(forName: suite)
    }
}

private final class ActivityProtocol: URLProtocol, @unchecked Sendable {
    struct State {
        var reads = 0, posts = 0, streams = 0
        var syncSince: [Int] = []
        var failTaskPost = false
        var bodies: [[String: Any]] = []
        var registrationIDs: [String] = []
        var recoveries: [[String: Any]] = []
        var histories: [ActivityProtocol] = []
        var subscriptions: [ActivityProtocol] = []
    }
    private final class Storage: @unchecked Sendable {
        let lock = NSLock()
        var hosts: [String: State] = [:]
    }
    private static let storage = Storage()
    private let lock = NSRecursiveLock()
    private var stopped = false
    static func prepare(_ host: String) { storage.lock.withLock { storage.hosts[host] = State() } }
    static func failNextTaskPost(_ host: String) { storage.lock.withLock { storage.hosts[host]?.failTaskPost = true } }
    static func state(_ host: String) -> State { storage.lock.withLock { storage.hosts[host] ?? State() } }
    static func remove(_ host: String) { _ = storage.lock.withLock { storage.hosts.removeValue(forKey: host) } }
    /// A nil status models a request that ended and left the list.
    static func recovery(_ host: String, status: String?, submissionID: String) {
        storage.lock.withLock {
            guard let status else { storage.hosts[host]?.recoveries = []; return }
            storage.hosts[host]?.recoveries = [["id": "device-read", "conversationId": "conversation", "messageId": "original", "deviceId": "device",
                "toolName": "impo_list_calendar_events", "title": "Read your calendar", "detail": "Keep Impo open.", "status": status,
                "createdAt": "2026-10-16T00:00:00Z", "expiresAt": "2026-10-23T00:00:00Z", "submissionId": submissionID]]
        }
    }
    private static func takeHistory(_ host: String) -> [ActivityProtocol] {
        storage.lock.withLock {
            let value = storage.hosts[host]?.histories ?? []
            storage.hosts[host]?.histories = []
            return value
        }
    }
    static func serverBehind(_ host: String) {
        for request in takeHistory(host) { request.json(["error": ["code": "invalid_sync_cursor", "message": "Invalid cursor", "retryable": false]], status: 400) }
    }
    static func history(_ host: String, active: Bool, unhydrated: Bool = false, empty: Bool = false, version: Int? = nil) {
        let requests = takeHistory(host)
        let messages: [[String: Any]] = empty ? [] : [
            ["id": "user", "role": "user", "sequence": 1, "text": unhydrated ? "" : "New request", "status": "completed", "createdAt": "2026-10-09T00:00:00Z"],
            ["id": "reply", "role": "assistant", "sequence": 2, "text": active || unhydrated ? "" : "Finished reply", "status": active ? "running" : "completed", "createdAt": "2026-10-09T00:00:00Z"],
        ]
        for request in requests {
            let history: [String: Any] = ["taskId": "task", "title": "Task", "conversationId": "conversation", "messages": messages, "hasMore": false,
                "nextAfterSequence": 2, "activeSubmissions": active ? [["submissionId": "run", "messageId": "reply", "status": "running"]] : []]
            request.json(request.request.url?.path == "/api/v1/sync" ? MainChatSyncFixture.page(request.request, personal: history, version: version) : history)
        }
    }
    static func finish(_ host: String) {
        let requests = storage.lock.withLock {
            let value = storage.hosts[host]?.subscriptions ?? []
            storage.hosts[host]?.subscriptions = []
            return value
        }
        let chunks = [#"{"type":"start","messageId":"reply"}"#,
                      #"{"type":"data-instant-submission","data":{"schemaVersion":1,"submissionId":"run","status":"completed"}}"#,
                      #"{"type":"finish"}"#, "[DONE]"]
        for request in requests {
            request.respond(Data(chunks.map { "data: \($0)\n\n" }.joined().utf8), type: "text/event-stream")
        }
    }
    override class func canInit(with request: URLRequest) -> Bool { request.url?.host?.hasPrefix("activity-") == true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func stopLoading() { lock.withLock { stopped = true } }
    override func startLoading() {
        let host = request.url!.host!, path = request.url!.path
        if ["/api/v1/sync", "/api/v1/conversation", "/api/v1/tasks/task/conversation"].contains(path) {
            Self.storage.lock.withLock {
                Self.storage.hosts[host]?.reads += 1; Self.storage.hosts[host]?.histories.append(self)
                if path == "/api/v1/sync", let since = URLComponents(url: request.url!, resolvingAgainstBaseURL: false)?.queryItems?
                    .first(where: { $0.name == "since" })?.value.flatMap(Int.init) { Self.storage.hosts[host]?.syncSince.append(since) }
            }
        } else if path == "/api/v1/submissions/run/stream" {
            Self.storage.lock.withLock { Self.storage.hosts[host]?.streams += 1; Self.storage.hosts[host]?.subscriptions.append(self) }
        } else if path == "/api/v1/conversation/messages" || path == "/api/v1/tasks/task/messages" {
            let value = body()
            Self.storage.lock.withLock { Self.storage.hosts[host]?.posts += 1; Self.storage.hosts[host]?.bodies.append(value) }
            let fail = Self.storage.lock.withLock {
                let value = path.contains("/tasks/") && Self.storage.hosts[host]?.failTaskPost == true
                if value { Self.storage.hosts[host]?.failTaskPost = false }
                return value
            }
            if fail { client?.urlProtocol(self, didFailWithError: URLError(.networkConnectionLost)); return }
            json(["messageId": "user", "submissionId": "run"])
        } else if path == "/api/v1/devices/register" {
            let value = body()
            if let id = value["installationId"] as? String { Self.storage.lock.withLock { Self.storage.hosts[host]?.registrationIDs.append(id) } }
            json(["deviceId": "device"])
        }
        else if path == "/api/v1/device-recoveries" { json(["recoveries": Self.state(host).recoveries]) }
        else if path.contains("tool-invocations") { json(["invocations": []]) }
        else if path == "/api/v1/connectors" { json(["connectors": []]) }
        else { client?.urlProtocol(self, didFailWithError: URLError(.unsupportedURL)) }
    }
    private func body() -> [String: Any] {
        var body = request.httpBody
        if body == nil, let stream = request.httpBodyStream {
            stream.open(); defer { stream.close() }
            var bytes = Data(), buffer = [UInt8](repeating: 0, count: 4096)
            while stream.hasBytesAvailable { let count = stream.read(&buffer, maxLength: buffer.count); if count <= 0 { break }; bytes.append(buffer, count: count) }
            body = bytes
        }
        return (try? JSONSerialization.jsonObject(with: body ?? Data())) as? [String: Any] ?? [:]
    }
    private func json(_ value: [String: Any], status: Int = 200) {
        respond(try! JSONSerialization.data(withJSONObject: value), type: "application/json", status: status)
    }
    private func respond(_ data: Data, type: String, status: Int = 200) {
        lock.withLock {
            guard !stopped else { return }
            client?.urlProtocol(self, didReceive: HTTPURLResponse(url: request.url!, statusCode: status, httpVersion: nil,
                headerFields: ["Content-Type": type, "x-vercel-ai-ui-message-stream": "v1"])!, cacheStoragePolicy: .notAllowed)
            client?.urlProtocol(self, didLoad: data)
            client?.urlProtocolDidFinishLoading(self)
            stopped = true
        }
    }
}
