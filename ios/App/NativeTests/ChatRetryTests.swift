import Foundation
import InstantClient
import XCTest
@testable import Instant

@MainActor
final class ChatRetryTests: XCTestCase {
    private let family = "7d0c2a8e-4a51-4d0e-9a55-0d7c7f1b2a10"

    func testMalformedDeliveryNeighborsPreserveHistoryAndOriginalRetryWithoutAutomaticPost() async throws {
        let fixture = ChatFixture(self, scenario: .registrationHeld)
        XCTAssertTrue(fixture.model.send("Original recovery"))
        try await until("registration captured") { ChatRetryProtocol.state(fixture.host).registrations > 0 }
        fixture.model.suspendStream()
        let key = "instant.pendingLiveInputs"
        let saved = try XCTUnwrap(fixture.defaults.data(forKey: key))
        var records = try XCTUnwrap(OutgoingStoredJSON.object(saved))
        let originalScope = try XCTUnwrap(records.keys.first)
        let opaque: [String: Any] = ["clientID": "opaque-original", "text": NSNull()]
        records["unreadable-other-scope"] = opaque
        fixture.defaults.set(try JSONSerialization.data(withJSONObject: records), forKey: key)
        ChatRetryProtocol.allowRecovery(fixture.host)
        let reopened = fixture.reopen()
        await reopened.restoreConversation()
        XCTAssertNotNil(reopened.deliveryRecovery)
        XCTAssertTrue(reopened.messages.contains { $0.id == "original-assistant" })
        XCTAssertTrue(reopened.messages.contains { $0.text == "Original recovery" && $0.delivery?.canRetry == true })
        XCTAssertTrue(ChatRetryProtocol.state(fixture.host).posts.isEmpty)
        XCTAssertFalse(reopened.send("Must keep this draft"))
        reopened.retry(); try await settled(reopened)
        let posts = ChatRetryProtocol.state(fixture.host).posts
        XCTAssertEqual(posts.count, 1)
        let original = try XCTUnwrap(records[originalScope] as? [String: Any])
        XCTAssertEqual(posts.first?["clientMessageId"] as? String, original["clientID"] as? String)
        let retained = OutgoingStoredJSON.object(try XCTUnwrap(fixture.defaults.data(forKey: key)))
        XCTAssertEqual(retained?["unreadable-other-scope"] as? NSDictionary, opaque as NSDictionary)
    }
    func testAdmissionRemainsAcceptedWhenTheAcceptedLedgerIsUnreadableAndRetryNeverReposts() async throws {
        let fixture = ChatFixture(self, scenario: .registrationHeld)
        XCTAssertTrue(fixture.model.send("Receipt before storage"))
        try await until("registration captured") { ChatRetryProtocol.state(fixture.host).registrations > 0 }
        fixture.model.suspendStream()
        let raw = Data("{unreadable".utf8)
        fixture.defaults.set(raw, forKey: "instant.acceptedLiveInputs")
        ChatRetryProtocol.allowRecovery(fixture.host)
        let reopened = fixture.reopen()
        await reopened.restoreConversation()
        XCTAssertTrue(ChatRetryProtocol.state(fixture.host).posts.isEmpty)
        reopened.retry(); try await settled(reopened)
        XCTAssertEqual(ChatRetryProtocol.state(fixture.host).posts.count, 1)
        XCTAssertTrue(reopened.messages.contains { $0.id == "new-user" })
        XCTAssertTrue(reopened.messages.allSatisfy { $0.delivery?.phase != .failed })
        XCTAssertEqual(fixture.defaults.data(forKey: "instant.acceptedLiveInputs"), raw)
        reopened.retry(); try await settled(reopened)
        XCTAssertEqual(ChatRetryProtocol.state(fixture.host).posts.count, 1)
    }

    func testWhollyUnreadableDeliveryStorageKeepsBytesAndNormalHistoryUntilLocalReload() async throws {
        let fixture = ChatFixture(self, scenario: .failedHistory)
        let raw = Data("{unreadable".utf8)
        fixture.defaults.set(raw, forKey: "instant.pendingLiveInputs")
        fixture.defaults.set(raw, forKey: "instant.acceptedLiveInputs")
        let reopened = fixture.reopen()
        await reopened.restoreConversation()
        XCTAssertNotNil(reopened.deliveryRecovery)
        XCTAssertTrue(reopened.messages.contains { $0.id == "original-assistant" })
        XCTAssertFalse(reopened.send("Keep draft"))
        XCTAssertEqual(fixture.defaults.data(forKey: "instant.pendingLiveInputs"), raw)
        XCTAssertEqual(fixture.defaults.data(forKey: "instant.acceptedLiveInputs"), raw)
        fixture.defaults.set(Data("{}".utf8), forKey: "instant.pendingLiveInputs")
        fixture.defaults.set(Data("{}".utf8), forKey: "instant.acceptedLiveInputs")
        reopened.reloadSavedMessages(); try await settled(reopened)
        XCTAssertNil(reopened.deliveryRecovery)
        XCTAssertTrue(ChatRetryProtocol.state(fixture.host).posts.isEmpty)
    }

    func testFailedReplyShowsItsLineAndRetryNeverCreatesInput() async throws {
        let fixture = ChatFixture(self, scenario: .failedHistory)
        let model = fixture.model
        await model.restoreConversation()
        XCTAssertEqual(model.messages.last?.replyNotice, "Reply failed")
        XCTAssertNil(model.connection)
        XCTAssertNil(model.composerNotice)
        model.retry()
        model.retry()
        try await settled(model)
        XCTAssertTrue(ChatRetryProtocol.state(fixture.host).posts.isEmpty, "A failed reply is never resent; the user sends a new message")
    }

    func testLostAcknowledgementRetryKeepsOriginalIdentityAcrossReopen() async throws {
        let fixture = ChatFixture(self, scenario: .lostAcknowledgement)
        XCTAssertTrue(fixture.model.send("看看我的日历"))
        try await settled(fixture.model)
        XCTAssertTrue(fixture.model.hasPendingChatInput && !fixture.model.isSending, "The composer offers Retry for the unconfirmed message")
        XCTAssertNil(fixture.model.connection, "An unconfirmed message is a composer problem, not a connection line")
        let first = ChatRetryProtocol.state(fixture.host).posts
        XCTAssertEqual(first.count, 4, "Initial submission and three automatic retries")
        ChatRetryProtocol.allowRecovery(fixture.host)
        fixture.model.suspendStream()
        let reopened = fixture.reopen()
        defer { reopened.suspendStream() }
        reopened.retry()
        try await settled(reopened)
        let all = ChatRetryProtocol.state(fixture.host).posts
        XCTAssertEqual(all.count, 5)
        let original = try JSONSerialization.data(withJSONObject: all[0], options: .sortedKeys)
        for post in all.dropFirst() {
            XCTAssertEqual(try JSONSerialization.data(withJSONObject: post, options: .sortedKeys), original,
                           "Automatic retries and a manual retry after reopening must preserve the entire command")
        }
        XCTAssertFalse(reopened.hasPendingChatInput)
        XCTAssertNil(reopened.connection)
    }

    func testHistoryConnectionFailureShowsReloadThatOnlyReconnects() async throws {
        let fixture = ChatFixture(self, scenario: .historyUnavailable)
        await fixture.model.restoreConversation()
        XCTAssertEqual(fixture.model.connection, .unreachable)
        ChatRetryProtocol.allowRecovery(fixture.host)
        fixture.model.retry()
        XCTAssertEqual(fixture.model.connection, .reconnecting)
        await fixture.model.restoreConversation()
        try await settled(fixture.model)
        XCTAssertTrue(ChatRetryProtocol.state(fixture.host).posts.isEmpty)
        XCTAssertNil(fixture.model.connection)
    }

    func testRejectedVoiceStillLoadsHistoryAndKeepsTheSameRetryAcrossReopen() async throws {
        let fixture = ChatFixture(self, scenario: .rejectedVoice)
        XCTAssertTrue(fixture.model.sendVoice(VoiceClip(data: Data("voice clip".utf8), mimeType: "audio/mp4")))
        await fixture.model.restoreConversation()
        XCTAssertTrue(fixture.model.hasPendingChatInput)
        XCTAssertFalse(fixture.model.isSending)
        XCTAssertTrue(fixture.model.messages.contains { $0.id == "new-assistant" && !$0.text.isEmpty }, "A rejected voice send must not block server history")
        XCTAssertNil(fixture.model.connection, "Readable history is not a connection failure")
        XCTAssertEqual(ChatRetryProtocol.state(fixture.host).posts.count, 1, "A permanent send error is not automatically retried")
        XCTAssertGreaterThan(ChatRetryProtocol.state(fixture.host).reads, 0)

        fixture.model.suspendStream()
        let reopened = fixture.reopen()
        await reopened.restoreConversation()
        XCTAssertTrue(reopened.hasPendingChatInput)
        XCTAssertTrue(reopened.messages.contains { $0.id == "new-assistant" && !$0.text.isEmpty }, "Reopening with a pending voice still restores the conversation")
        let posts = ChatRetryProtocol.state(fixture.host).posts
        XCTAssertEqual(posts.count, 1, "Reopen restores the failed row without posting")

        ChatRetryProtocol.allowRecovery(fixture.host)
        reopened.retry()
        await reopened.restoreConversation()
        XCTAssertFalse(reopened.hasPendingChatInput)
        XCTAssertEqual(reopened.messages.filter { $0.id == "new-user" }.count, 1)
        XCTAssertEqual(ChatRetryProtocol.state(fixture.host).posts.count, 2)
        XCTAssertEqual(try JSONSerialization.data(withJSONObject: posts[0], options: .sortedKeys),
                       try JSONSerialization.data(withJSONObject: ChatRetryProtocol.state(fixture.host).posts[1], options: .sortedKeys))
    }

    func testOldFailedReplyKeepsItsLineBeforeANewSuccessfulReply() async throws {
        let fixture = ChatFixture(self, scenario: .successAfterFailure)
        await fixture.model.restoreConversation()
        XCTAssertNil(fixture.model.connection)
        XCTAssertEqual(fixture.model.messages.last?.text, "今天没有日历安排。")
        XCTAssertEqual(fixture.model.messages.first(where: { $0.id == "original-assistant" })?.replyNotice, "Reply failed")
        XCTAssertTrue(ChatRetryProtocol.state(fixture.host).posts.isEmpty)
    }

    func testStoppedReplyShowsItsLineAndRetryNeverCreatesInput() async throws {
        let fixture = ChatFixture(self, scenario: .cancelledHistory)
        await fixture.model.restoreConversation()
        XCTAssertEqual(fixture.model.messages.last?.replyNotice, "Reply stopped")
        fixture.model.retry()
        try await settled(fixture.model)
        XCTAssertTrue(ChatRetryProtocol.state(fixture.host).posts.isEmpty)
        XCTAssertNil(fixture.model.connection)
    }

    func testStoppedReplyLineSurvivesReopeningFromTheStore() async throws {
        let fixture = ChatFixture(self, scenario: .cancelledHistory)
        await fixture.model.restoreConversation()
        fixture.model.suspendStream()
        let reopened = fixture.reopen()
        defer { reopened.suspendStream() }
        await reopened.restoreConversation()
        XCTAssertEqual(reopened.messages.filter { $0.id == "original-assistant" }.count, 1)
        XCTAssertEqual(reopened.messages.last?.replyNotice, "Reply stopped")
    }

    /// contracts/family.md, Active context: a switch never shows one owner's data in another. A message the Family could
    /// not send yet stays the Family's: a switch to Personal during its retry pause never shows it there, and back in
    /// the Family it is shown and sent again with the same identity.
    func testASwitchDuringASendRetryKeepsTheUnsentMessageInItsOwnContext() async throws {
        let fixture = ChatFixture(self, scenario: .familySendRetry)
        let model = fixture.model
        model.switchContext(to: family)
        try await until("the Family's chat is read") { ChatRetryProtocol.state(fixture.host).familyReads > 0 && !model.isThinking && !model.isLoadingHistory }
        XCTAssertTrue(model.send("family secret"))
        // The first send is lost on the way; the chat waits 1 s before it tries again.
        try await until("the send waits to retry") { ChatRetryProtocol.state(fixture.host).posts.count == 1 && model.connection == .reconnecting }
        let first = ChatRetryProtocol.state(fixture.host)
        let clientID = try XCTUnwrap(first.posts.first?["clientMessageId"] as? String)
        XCTAssertEqual(first.postOwners, [family])

        model.switchContext(to: nil)
        try await until("Personal is shown") { model.messages.contains { $0.text == "Personal reply" } && !model.isThinking && !model.isLoadingHistory }
        // Longer than the retry pause, so a send that was still waiting has had its turn.
        try await Task.sleep(for: .milliseconds(1500))
        XCTAssertFalse(model.messages.contains { $0.id == clientID || $0.text == "family secret" }, "The Family's unsent message never shows in Personal")
        XCTAssertFalse(model.hasPendingChatInput, "Personal offers no Retry for the Family's message")
        XCTAssertFalse(ChatRetryProtocol.state(fixture.host).postOwners.contains(nil), "Nothing is sent in Personal")

        model.switchContext(to: family)
        try await until("the Family restores its unconfirmed row") { model.hasPendingChatInput && !model.isLoadingHistory && !model.isSending }
        XCTAssertEqual(ChatRetryProtocol.state(fixture.host).posts.count, 1)
        model.retry()
        try await until("the Family sends it again") { !model.hasPendingChatInput && !model.isThinking && model.messages.contains { $0.text == "Family reply" } }
        let all = ChatRetryProtocol.state(fixture.host)
        XCTAssertGreaterThanOrEqual(all.posts.count, 2)
        XCTAssertEqual(Set(all.posts.compactMap { $0["clientMessageId"] as? String }), [clientID], "A resend keeps the message's identity")
        XCTAssertTrue(all.postOwners.allSatisfy { $0 == family }, "Every send carries the Family's Impo-Owner")
        XCTAssertEqual(model.messages.filter { $0.text == "family secret" }.count, 1, "Shown once, in the Family")
        XCTAssertFalse(model.messages.contains { $0.text == "Personal reply" })
    }

    /// A history read that a switch cancelled belongs to the owner that started it: it is not a failed read of the
    /// next owner's chat (contracts/message-store.md, Connection counts that chat's own reads).
    func testAHistoryReadCancelledByASwitchIsNotAFailedReadOfTheNextContext() async throws {
        let fixture = ChatFixture(self, scenario: .familyReadInFlight)
        let model = fixture.model
        model.switchContext(to: family)
        try await until("the Family's history read is in flight") { ChatRetryProtocol.state(fixture.host).familyReads == 1 && model.isLoadingHistory }
        model.switchContext(to: nil)
        try await until("Personal's history read is in flight") { ChatRetryProtocol.state(fixture.host).personalReads == 1 }
        // The cancelled Family read has ended by now; Personal's own read is still held by the server.
        try await Task.sleep(for: .milliseconds(500))
        XCTAssertNil(model.conversation.connection, "The Family's cancelled read is not a failure of Personal's chat")
        ChatRetryProtocol.allowRecovery(fixture.host)
        try await until("Personal is shown") { model.messages.contains { $0.text == "Personal reply" } && !model.isThinking && !model.isLoadingHistory }
        XCTAssertNil(model.connection)
        XCTAssertNil(model.conversation.connection)
    }

    func testOutgoingRowExistsBeforeDevicePreparationAndRestoresWithoutPosting() async throws {
        let fixture = ChatFixture(self, scenario: .registrationHeld)
        XCTAssertTrue(fixture.model.send("Captured before registration"))
        let local = try XCTUnwrap(fixture.model.messages.last)
        XCTAssertEqual(local.text, "Captured before registration")
        XCTAssertNil(local.sequence)
        XCTAssertEqual(local.delivery?.phase, .sending)
        try await until("registration waiting") { ChatRetryProtocol.state(fixture.host).registrations > 0 }
        XCTAssertTrue(ChatRetryProtocol.state(fixture.host).posts.isEmpty)
        fixture.model.suspendStream()
        let reopened = fixture.reopen()
        ChatRetryProtocol.allowRecovery(fixture.host)
        await reopened.restoreConversation()
        XCTAssertTrue(ChatRetryProtocol.state(fixture.host).posts.isEmpty)
        let restored = try XCTUnwrap(reopened.messages.first { $0.delivery?.clientId == local.delivery?.clientId })
        XCTAssertEqual(restored.delivery?.phase, .failed)
        XCTAssertEqual(restored.delivery?.canRetry, true)
    }

    func testCommittedMessageKeepsInlineAdmissionRecoveryUntilSuccessfulReceipt() async throws {
        let fixture = ChatFixture(self, scenario: .committedSignalFailure)
        XCTAssertTrue(fixture.model.send("Signal recovery"))
        try await until("canonical persistence with failed admission") {
            fixture.model.messages.contains { $0.id == "new-user" && $0.delivery?.canRetry == true } && !fixture.model.isSending
        }
        XCTAssertEqual(fixture.model.messages.filter { $0.text == "Signal recovery" }.count, 1)
        let frozen = try XCTUnwrap(ChatRetryProtocol.state(fixture.host).posts.first)
        XCTAssertTrue(fixture.model.hasPendingChatInput)
        ChatRetryProtocol.allowRecovery(fixture.host)
        fixture.model.retry()
        try await until("admission receipt recovered") { !fixture.model.hasPendingChatInput && !fixture.model.isSending }
        for request in ChatRetryProtocol.state(fixture.host).posts {
            XCTAssertEqual(NSDictionary(dictionary: request), NSDictionary(dictionary: frozen))
        }
        XCTAssertEqual(fixture.model.messages.filter { $0.id == "new-user" }.count, 1)
        XCTAssertNotEqual(fixture.model.messages.first { $0.id == "new-user" }?.delivery?.phase, .failed)
    }

    func testASendReusesTheHeldRegistrationAndRegistersOnlyWhenItCannot() async throws {
        let fixture = ChatFixture(self, scenario: .successAfterFailure)
        func send(_ text: String) async throws {
            let count = ChatRetryProtocol.state(fixture.host).posts.count
            XCTAssertTrue(fixture.model.send(text))
            try await until("\(text) posted") { ChatRetryProtocol.state(fixture.host).posts.count == count + 1 }
            try await settled(fixture.model)
        }
        try await send("First message")
        let held = try XCTUnwrap(fixture.model.heldDevice, "the first send holds its registration")
        XCTAssertEqual(held.deviceID, "device")
        let registered = ChatRetryProtocol.state(fixture.host).registrations

        try await send("Second message")
        XCTAssertEqual(ChatRetryProtocol.state(fixture.host).registrations, registered, "a send with a held registration makes no registration request")

        fixture.model.heldDevice = HeldDeviceRegistration(scope: held.scope, deviceID: "device", tools: held.tools + ["impo_search_contacts"])
        try await send("After a permission changed")
        XCTAssertEqual(ChatRetryProtocol.state(fixture.host).registrations, registered + 1, "changed capabilities register again")
        XCTAssertEqual(fixture.model.heldDevice?.tools, held.tools)

        fixture.model.heldDevice = HeldDeviceRegistration(scope: "http://other.local|clerk:bob", deviceID: "other-device", tools: held.tools)
        try await send("After another account")
        XCTAssertEqual(ChatRetryProtocol.state(fixture.host).registrations, registered + 2, "another account's registration is not reused")
        XCTAssertEqual(ChatRetryProtocol.state(fixture.host).posts.map { $0["deviceId"] as? String }, ["device", "device", "device", "device"])
    }

    private func until(_ what: String, _ condition: () -> Bool) async throws {
        for _ in 0..<1500 {
            if condition() { return }
            try await Task.sleep(for: .milliseconds(10))
        }
        XCTFail("Timed out: \(what)")
        throw CancellationError()
    }

    private func settled(_ model: AppModel) async throws {
        for _ in 0..<1500 {
            if !model.isThinking { return }
            try await Task.sleep(for: .milliseconds(10))
        }
        XCTFail("Chat did not settle")
    }
}

@MainActor
private final class ChatFixture {
    let host = "chat-" + UUID().uuidString.lowercased() + ".local"
    let suite = "chat-retry-" + UUID().uuidString
    let defaults: UserDefaults
    let session: URLSession
    let model: AppModel
    /// Every model that uses `session`; teardown drains each one before the session closes.
    private var models: [AppModel] = []
    init(_ test: XCTestCase, scenario: ChatRetryProtocol.Scenario) {
        defaults = UserDefaults(suiteName: suite)!
        defaults.set(true, forKey: "instant.live")
        defaults.set("http://\(host)", forKey: "instant.backend")
        let configuration = URLSessionConfiguration.ephemeral
        configuration.protocolClasses = [ChatRetryProtocol.self]
        session = URLSession(configuration: configuration)
        ChatRetryProtocol.prepare(host, scenario: scenario)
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
    private func close() async {
        // A held answer (familyReadInFlight) ends even when its test failed before releasing it.
        ChatRetryProtocol.allowRecovery(host)
        for model in models { await model.drain() }
        session.invalidateAndCancel()
        defaults.removePersistentDomain(forName: suite)
    }
}

private final class ChatRetryProtocol: URLProtocol, @unchecked Sendable {
    enum Scenario { case registrationHeld, committedSignalFailure, failedHistory, cancelledHistory, lostAcknowledgement, historyUnavailable, successAfterFailure, familySendRetry, familyReadInFlight, rejectedVoice }
    struct State {
        let scenario: Scenario; var posts: [[String:Any]] = []; var reads = 0; var recoveryAllowed = false; var registrations = 0
        /// The `Impo-Owner` of each post (nil is Personal) and the number of Family and Personal history reads.
        var postOwners: [String?] = []; var familyReads = 0; var personalReads = 0
    }
    private final class Storage: @unchecked Sendable { let lock = NSLock(); var values: [String:State] = [:] }
    private static let storage = Storage()
    static func prepare(_ host: String, scenario: Scenario) { storage.lock.withLock { storage.values[host] = State(scenario: scenario) } }
    static func state(_ host: String) -> State { storage.lock.withLock { storage.values[host]! } }
    static func allowRecovery(_ host: String) { storage.lock.withLock { storage.values[host]!.recoveryAllowed = true } }
    override class func canInit(with request: URLRequest) -> Bool { request.url?.host?.hasPrefix("chat-") == true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    /// Set when the client cancels this request; a held answer is then never sent.
    private let stopLock = NSLock()
    private var stopped = false
    private var isStopped: Bool { stopLock.withLock { stopped } }
    override func stopLoading() { stopLock.withLock { stopped = true } }
    override func startLoading() {
        let url = request.url!, host = url.host!, path = url.path
        let owner = request.value(forHTTPHeaderField: "Impo-Owner")
        let json: [String:Any]
        if path == "/api/v1/conversation/messages" || path == "/api/v1/conversation/voice-messages" {
            let payload = readBody(request)
            let current = Self.storage.lock.withLock {
                Self.storage.values[host]!.posts.append(payload); Self.storage.values[host]!.postOwners.append(owner)
                return Self.storage.values[host]!
            }
            if (current.scenario == .lostAcknowledgement && !current.recoveryAllowed) || (current.scenario == .familySendRetry && current.posts.count == 1) {
                client?.urlProtocol(self, didFailWithError: URLError(.networkConnectionLost)); return
            }
            if current.scenario == .committedSignalFailure && !current.recoveryAllowed {
                respond(url, ["error": ["code": "agent_unavailable", "message": "Workflow signal failed", "retryable": true]], status: 503)
                return
            }
            if current.scenario == .rejectedVoice && !current.recoveryAllowed {
                respond(url, ["error": ["code": "invalid_request", "message": "Invalid message ID or text length", "retryable": false]], status: 400)
                return
            }
            json = current.scenario == .rejectedVoice ? ["messageId":"new-user", "submissionId":"new-submission", "text":"Voice transcript"]
                : current.scenario == .familySendRetry ? ["messageId":"family-user", "submissionId":"family-submission"]
                : ["messageId":"new-user", "submissionId":"new-submission"]
        } else if path == "/api/v1/conversation", Self.state(host).scenario == .familyReadInFlight {
            // The Family's read never answers (the switch cancels it); Personal's answers once the test allows it.
            let personal = Self.storage.lock.withLock {
                if owner != nil { Self.storage.values[host]!.familyReads += 1 } else { Self.storage.values[host]!.personalReads += 1 }
                return owner == nil
            }
            guard personal else { return }
            // The waiter ends when the request is cancelled, when the test allows the answer, or after about 15 s.
            DispatchQueue.global().async { [self] in
                let deadline = Date().addingTimeInterval(15)
                while !isStopped, !Self.state(host).recoveryAllowed, Date() < deadline { usleep(10_000) }
                guard Self.state(host).recoveryAllowed, !isStopped else { return }
                respond(url, Self.history(owner: nil, sent: false))
            }
            return
        } else if path == "/api/v1/conversation", Self.state(host).scenario == .familySendRetry {
            // Personal and the Family are two conversations; the Family's shows the message once a send arrived.
            let current = Self.storage.lock.withLock {
                if owner != nil { Self.storage.values[host]!.familyReads += 1 }
                return Self.storage.values[host]!
            }
            json = Self.history(owner: owner, sent: current.posts.count >= 2)
        } else if path == "/api/v1/conversation" {
            let current = Self.storage.lock.withLock { Self.storage.values[host]!.reads += 1; return Self.storage.values[host]! }
            if current.scenario == .historyUnavailable && !current.recoveryAllowed {
                client?.urlProtocol(self, didFailWithError: URLError(.notConnectedToInternet)); return
            }
            let succeeded = current.scenario == .successAfterFailure || current.scenario == .historyUnavailable || !current.posts.isEmpty
            let cancelled = current.scenario == .cancelledHistory && current.posts.isEmpty
            func message(_ id: String, _ role: String, _ sequence: Int, _ text: String, _ status: String) -> [String:Any] {
                ["id":id,"role":role,"sequence":sequence,"text":text,"status":status,"createdAt":"2026-09-29T01:00:00Z"]
            }
            var messages = [message("original-user","user",1,"看看我的日历","completed"),message("original-assistant","assistant",2,"",cancelled ? "cancelled" : "failed")]
            if succeeded {
                var user = message("new-user", "user", 3, current.scenario == .committedSignalFailure ? "Signal recovery" : "看看我的日历", "completed")
                if current.scenario == .committedSignalFailure { user["clientMessageId"] = current.posts.first?["clientMessageId"] }
                messages += [user, message("new-assistant","assistant",4,"今天没有日历安排。","completed")]
            }
            json = ["conversationId":"conversation","messages":messages,"activeSubmissions":[],"hasMore":false,"nextAfterSequence":succeeded ? 4 : 2]
        } else if path == "/api/v1/devices/register" {
            Self.storage.lock.withLock { Self.storage.values[host]!.registrations += 1 }
            if Self.state(host).scenario == .registrationHeld && !Self.state(host).recoveryAllowed {
                DispatchQueue.global().async { [self] in
                    let deadline = Date().addingTimeInterval(10)
                    while !isStopped, !Self.state(host).recoveryAllowed, Date() < deadline { usleep(10_000) }
                    if !isStopped, Self.state(host).recoveryAllowed { respond(url, ["deviceId": "device"]) }
                }
                return
            }
            json = ["deviceId":"device"]
        }
        else if path.contains("tool-invocations") { json = ["invocations":[]] }
        else if path == "/api/v1/connectors" { json = ["connectors":[]] }
        else { client?.urlProtocol(self, didFailWithError: URLError(.unsupportedURL)); return }
        respond(url, json)
    }
    private func respond(_ url: URL, _ json: [String:Any], status: Int = 200) {
        client?.urlProtocol(self, didReceive: HTTPURLResponse(url: url, statusCode: status, httpVersion: nil, headerFields: ["Content-Type":"application/json"])!, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: try! JSONSerialization.data(withJSONObject: json))
        client?.urlProtocolDidFinishLoading(self)
    }
    /// Personal's conversation, or the Family's (empty until a send arrived).
    private static func history(owner: String?, sent: Bool) -> [String:Any] {
        func message(_ id: String, _ role: String, _ sequence: Int, _ text: String) -> [String:Any] {
            ["id":id,"role":role,"sequence":sequence,"text":text,"status":"completed","createdAt":"2026-11-13T01:00:00Z"]
        }
        let messages = owner == nil ? [message("personal-user","user",1,"Personal note"), message("personal-assistant","assistant",2,"Personal reply")]
            : sent ? [message("family-user","user",1,"family secret"), message("family-assistant","assistant",2,"Family reply")] : []
        return ["conversationId": owner == nil ? "personal-conversation" : "family-conversation", "messages":messages,
                "activeSubmissions":[], "hasMore":false, "nextAfterSequence":messages.count]
    }
    private func readBody(_ request: URLRequest) -> [String:Any] {
        var data = request.httpBody ?? Data()
        if data.isEmpty, let stream = request.httpBodyStream {
            stream.open(); defer { stream.close() }
            var buffer = [UInt8](repeating:0,count:4096)
            while true { let n = stream.read(&buffer,maxLength:buffer.count); if n <= 0 { break }; data.append(contentsOf:buffer.prefix(n)) }
        }
        return (try? JSONSerialization.jsonObject(with:data)) as? [String:Any] ?? [:]
    }
}
