import Foundation
import InstantClient
import XCTest
@testable import Instant

final class ConversationStoreTests: XCTestCase {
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
        let local = ChatDeliveryProjection.project([], local: [original, accepted, original, accepted])
        XCTAssertEqual(local.count, 1); XCTAssertEqual(local.first?.delivery?.phase, .accepted); XCTAssertNil(local.first?.sequence)
        var canonical = ChatMessage(id: "canonical", role: "user", text: "Hello", sequence: 8)
        canonical.clientMessageId = "intent"
        let shown = ChatDeliveryProjection.project([canonical], local: [accepted, accepted, original])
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
    func testCorrelatedRowKeepsAdmissionRecoveryAndMissingAttachmentDescriptors() throws {
        let one = DeliveredFile(fileId: "one", name: "one.pdf", mediaType: "application/pdf", sizeBytes: 1)
        let two = DeliveredFile(fileId: "two", name: "two.pdf", mediaType: "application/pdf", sizeBytes: 2)
        var local = ChatMessage(id: "intent", role: "user", text: "Hello", files: [one, two])
        var delivery = OutgoingDelivery(scope: "alice/main", clientId: "intent", text: "Hello")
        delivery.apply(.attemptStarted, attempt: 1)
        delivery.apply(.attemptFailed, attempt: 1, code: "agent_unavailable", retryable: true)
        local.delivery = delivery
        var canonical = ChatMessage(id: "server", role: "user", text: "Hello", files: [one], sequence: 7)
        canonical.clientMessageId = "intent"
        let rows = ChatDeliveryProjection.project([canonical], local: [local])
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
    }

    private func page(sequence: Int, text: String, role: String = "assistant", parts: [[String: Any]] = [],
                      author: [String: Any]? = nil, clientMessageId: String? = nil) throws -> ConversationPage {
        var message: [String: Any] = ["id": "message-\(sequence)", "role": role, "sequence": sequence,
            "text": text, "status": "completed", "createdAt": "2026-10-16T00:00:00Z", "parts": parts]
        if let author { message["author"] = author }
        if let clientMessageId { message["clientMessageId"] = clientMessageId }
        let data = try JSONSerialization.data(withJSONObject: ["conversationId": "main", "messages": [message],
            "activeSubmissions": [], "hasMore": false, "nextAfterSequence": sequence])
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
