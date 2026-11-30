import Foundation
import CryptoKit
import InstantClient
import XCTest
@testable import Instant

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
        XCTAssertTrue(fixture.model.isThinking)
        XCTAssertFalse(fixture.model.send("Duplicate request"))
        try await wait { ActivityProtocol.state(fixture.host).reads == 2 }
        await restore.value
        XCTAssertTrue(fixture.model.isThinking, "Cancelled restoration must not clear the new send's state")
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
        XCTAssertFalse(fixture.model.isSending)
        XCTAssertTrue(fixture.model.send("Updated request"))
        XCTAssertFalse(fixture.model.send("Duplicate admission"))
        try await wait { ActivityProtocol.state(fixture.host).posts == 1 }
        XCTAssertEqual(ActivityProtocol.state(fixture.host).bodies.last?["steer"] as? Bool, true)
        try await wait { ActivityProtocol.state(fixture.host).reads == 2 }
        await old.value
        XCTAssertFalse(fixture.model.isSending)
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
        let scope = "task-steering-" + fixture.host
        let api = InstantClient(baseURL: URL(string: "http://\(fixture.host)")!, bearerToken: "test", session: fixture.session)
        let first = fixture.adopt(ConversationThreadModel(taskId: "task", title: "Task", backend: .live(api), storeScope: scope))
        defer { first.stop(); ConversationStore(scope: "\(scope)|task|task").reset() }
        ActivityProtocol.failNextTaskPost(fixture.host)
        XCTAssertTrue(first.send("Original task correction"))
        try await wait { first.hasPendingInput && !first.isSending }
        XCTAssertTrue(first.hasPendingInput)
        XCTAssertFalse(first.send("Must not replace an unconfirmed message"))
        first.stop()
        // Recreate after the first command was saved, as on a cold return to the task.
        let retry = fixture.adopt(ConversationThreadModel(taskId: "task", title: "Task", backend: .live(api), storeScope: scope))
        defer { retry.stop() }
        XCTAssertTrue(retry.hasPendingInput)
        retry.retryPending()
        try await wait { ActivityProtocol.state(fixture.host).reads == 1 }
        let posts = ActivityProtocol.state(fixture.host).bodies
        XCTAssertEqual(posts.count, 2)
        XCTAssertEqual(posts[0] as NSDictionary, posts[1] as NSDictionary)
        XCTAssertEqual(posts[1]["steer"] as? Bool, true)
        XCTAssertFalse(retry.isSending); XCTAssertFalse(retry.hasPendingInput)
        ActivityProtocol.history(fixture.host, active: true)
        try await wait { ActivityProtocol.state(fixture.host).streams == 1 }
        XCTAssertTrue(retry.isRunning)
        XCTAssertTrue(retry.send("Another correction during the reply"))
        try await wait { ActivityProtocol.state(fixture.host).reads == 2 }
        XCTAssertNotEqual(ActivityProtocol.state(fixture.host).bodies[2]["clientMessageId"] as? String, posts[1]["clientMessageId"] as? String)
        ActivityProtocol.history(fixture.host, active: false)
        try await wait { !retry.isRunning }
        XCTAssertNil(retry.connection)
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
        model = AppModel(defaults: defaults, session: session)
        models = [model]
        test.addTeardownBlock { [self] in await close() }
    }
    /// The same account opened again, as after a relaunch.
    func reopen() -> AppModel {
        let reopened = AppModel(defaults: defaults, session: session)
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
    static func history(_ host: String, active: Bool, unhydrated: Bool = false, empty: Bool = false) {
        let requests = storage.lock.withLock {
            let value = storage.hosts[host]?.histories ?? []
            storage.hosts[host]?.histories = []
            return value
        }
        let messages: [[String: Any]] = empty ? [] : [
            ["id": "user", "role": "user", "sequence": 1, "text": unhydrated ? "" : "New request", "status": "completed", "createdAt": "2026-10-09T00:00:00Z"],
            ["id": "reply", "role": "assistant", "sequence": 2, "text": active || unhydrated ? "" : "Finished reply", "status": active ? "running" : "completed", "createdAt": "2026-10-09T00:00:00Z"],
        ]
        for request in requests {
            request.json(["taskId": "task", "title": "Task", "conversationId": "conversation", "messages": messages, "hasMore": false, "nextAfterSequence": 2,
                          "activeSubmissions": active ? [["submissionId": "run", "messageId": "reply", "status": "running"]] : []])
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
        if path == "/api/v1/conversation" || path == "/api/v1/tasks/task/conversation" {
            Self.storage.lock.withLock { Self.storage.hosts[host]?.reads += 1; Self.storage.hosts[host]?.histories.append(self) }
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
    private func json(_ value: [String: Any]) {
        respond(try! JSONSerialization.data(withJSONObject: value), type: "application/json")
    }
    private func respond(_ data: Data, type: String) {
        lock.withLock {
            guard !stopped else { return }
            client?.urlProtocol(self, didReceive: HTTPURLResponse(url: request.url!, statusCode: 200, httpVersion: nil,
                headerFields: ["Content-Type": type, "x-vercel-ai-ui-message-stream": "v1"])!, cacheStoragePolicy: .notAllowed)
            client?.urlProtocol(self, didLoad: data)
            client?.urlProtocolDidFinishLoading(self)
            stopped = true
        }
    }
}
