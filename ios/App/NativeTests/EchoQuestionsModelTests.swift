import XCTest
import Foundation
import CryptoKit
import InstantClient
@testable import Instant

@MainActor final class EchoQuestionsModelTests: XCTestCase {
    private func fixture(_ scenario: String) -> (EchoQuestionsModel, UserDefaults, InstantClient, URLSession) {
        let defaults = UserDefaults(suiteName: "echo-question-test.\(UUID().uuidString)")!
        let config = URLSessionConfiguration.ephemeral; config.protocolClasses = [EchoQuestionProtocol.self]
        let session = URLSession(configuration: config)
        let api = InstantClient(baseURL: URL(string: "https://\(scenario)-\(UUID().uuidString).echo-question.invalid")!, bearerToken: "synthetic", session: session)
        let model = EchoQuestionsModel(defaults: defaults)
        model.configure(scope: "alice", noteID: EchoQuestionProtocol.noteID, client: api)
        return (model, defaults, api, session)
    }
    func testUnreadableQuestionKeepsDraftAndHistoryAndReloadRestoresOriginalIdentity() async throws {
        let (model, defaults, api, session) = fixture("retry"); defer { session.invalidateAndCancel() }
        model.draft = "What is next?"
        _ = await model.send()
        let key = try XCTUnwrap(defaults.dictionaryRepresentation().keys.first { $0.hasPrefix("instant.echoQuestion.") })
        let original = try XCTUnwrap(defaults.data(forKey: key)), raw = Data("{unreadable".utf8)
        defaults.set(raw, forKey: key)
        let reopened = EchoQuestionsModel(defaults: defaults)
        reopened.configure(scope: "alice", noteID: EchoQuestionProtocol.noteID, client: api)
        reopened.draft = "Keep later draft"
        XCTAssertNotNil(reopened.deliveryRecovery)
        let blocked = await reopened.send()
        XCTAssertNil(blocked); XCTAssertEqual(reopened.draft, "Keep later draft"); XCTAssertEqual(defaults.data(forKey: key), raw)
        await reopened.refresh(); XCTAssertFalse(reopened.conversations.isEmpty)
        defaults.set(original, forKey: key); reopened.reloadSavedMessages()
        XCTAssertNil(reopened.deliveryRecovery); XCTAssertEqual(reopened.outgoing.first?.id, model.outgoing.first?.id)
        XCTAssertEqual(reopened.draft, "Keep later draft")
    }

    func testQuestionSendsOnlyUserTextAndStructuredNoteReference() async throws {
        let (model, _, _, session) = fixture("ok"); defer { session.invalidateAndCancel() }
        model.draft = "What is next?"
        let result = await model.send()
        XCTAssertEqual(result?.id, "created-task"); XCTAssertEqual(result?.title, "What is next?")
        XCTAssertTrue(model.draft.isEmpty); XCTAssertTrue(model.outgoing.allSatisfy { $0.delivery?.phase == .accepted }); XCTAssertNil(model.error)
        await model.refresh()
        XCTAssertEqual(model.conversations.first?.taskId, "created-task")
    }
    func testUncertainAdmissionSurvivesReopeningAndRetriesTheExactCommand() async throws {
        let (model, defaults, api, session) = fixture("retry"); defer { session.invalidateAndCancel() }
        model.draft = "What is next?"
        let first = await model.send()
        XCTAssertNil(first); XCTAssertEqual(model.outgoing.first?.delivery?.canRetry, true); XCTAssertTrue(model.draft.isEmpty)
        XCTAssertEqual(model.outgoing.first?.text, "What is next?")
        let reopened = EchoQuestionsModel(defaults: defaults)
        reopened.configure(scope: "alice", noteID: EchoQuestionProtocol.noteID, client: api)
        XCTAssertEqual(reopened.outgoing.first?.delivery?.canRetry, true); XCTAssertTrue(reopened.draft.isEmpty)
        XCTAssertEqual(reopened.outgoing.first?.text, "What is next?")
        let nothing = await reopened.send()
        XCTAssertNil(nothing, "an unconfirmed question is not sent again without Retry")
        let retried = await reopened.retry(try XCTUnwrap(reopened.outgoing.first?.id))
        XCTAssertEqual(retried?.id, "created-task"); XCTAssertEqual(reopened.outgoing.first?.delivery?.phase, .accepted)
        let again = EchoQuestionsModel(defaults: defaults)
        again.configure(scope: "alice", noteID: EchoQuestionProtocol.noteID, client: api)
        XCTAssertTrue(again.outgoing.allSatisfy { $0.delivery?.phase == .accepted }); XCTAssertTrue(again.draft.isEmpty)
    }
    func testAnotherAccountCannotRestoreOrReceiveTheFirstAccountsQuestion() async throws {
        let (model, defaults, api, session) = fixture("slow"); defer { session.invalidateAndCancel() }
        model.draft = "What is next?"
        let sending = Task { await model.send() }
        while !model.sending { await Task.yield() }
        model.configure(scope: "bob", noteID: EchoQuestionProtocol.noteID, client: api)
        let result = await sending.value
        XCTAssertNil(result); XCTAssertTrue(model.draft.isEmpty); XCTAssertTrue(model.outgoing.isEmpty); XCTAssertFalse(model.sending)
        let sameAccountDifferentNote = EchoQuestionsModel(defaults: defaults)
        sameAccountDifferentNote.configure(scope: "alice", noteID: UUID().uuidString, client: api)
        XCTAssertTrue(sameAccountDifferentNote.outgoing.isEmpty)
    }
    func testUnavailableNoteKeepsDraftAndReleasesRejectedCommand() async throws {
        let (model, _, _, session) = fixture("missing"); defer { session.invalidateAndCancel() }
        model.draft = "What is next?"
        let result = await model.send()
        XCTAssertNil(result); XCTAssertEqual(model.outgoing.first?.delivery?.phase, .failed); XCTAssertEqual(model.outgoing.first?.delivery?.canRetry, false)
        XCTAssertTrue(model.draft.isEmpty); XCTAssertEqual(model.outgoing.first?.text, "What is next?"); XCTAssertTrue(model.error?.contains("no longer available") == true)
        model.delete(try XCTUnwrap(model.outgoing.first?.id))
        XCTAssertTrue(model.outgoing.isEmpty)
    }

    func testAFailedQuestionNeverBlocksTheNextAndRetryMovesItToTheEnd() async throws {
        let (model, defaults, api, session) = fixture("retry"); defer { session.invalidateAndCancel() }
        model.draft = "What is next?"
        let lost = await model.send()
        XCTAssertNil(lost)
        let failed = try XCTUnwrap(model.outgoing.first?.id)
        XCTAssertEqual(model.outgoing.first?.delivery?.canRetry, true)
        model.draft = "And after that?"
        let second = await model.send()
        XCTAssertEqual(second?.id, "created-task", "a failed question never holds back the next")
        XCTAssertEqual(model.outgoing.map(\.text), ["What is next?", "And after that?"])
        XCTAssertEqual(model.outgoing.first?.delivery?.phase, .failed, "the failed question keeps its row and mark")
        let retried = await model.retry(failed)
        XCTAssertEqual(retried?.id, "created-task")
        XCTAssertEqual(model.outgoing.last?.id, failed, "Retry moves the question to the end")
        XCTAssertEqual(EchoQuestionProtocol.attempts(failed), 2, "Retry keeps the clientMessageId")
        let reopened = EchoQuestionsModel(defaults: defaults)
        reopened.configure(scope: "alice", noteID: EchoQuestionProtocol.noteID, client: api)
        XCTAssertEqual(reopened.outgoing.map(\.id), model.outgoing.map(\.id))
    }

    func testAnOldSingleSavedQuestionIsKeptAndRetriedWithItsIdentity() async throws {
        let (model, defaults, api, session) = fixture("ok"); defer { session.invalidateAndCancel() }
        let key = "instant.echoQuestion." + SHA256.hash(data: Data("alice".utf8)).map { String(format: "%02x", $0) }.joined() + "." + EchoQuestionProtocol.noteID
        let id = UUID().uuidString
        var delivery = OutgoingDelivery(scope: key, clientId: id, text: "What is next?")
        delivery.apply(.attemptStarted, attempt: 1)
        let saved: [String: Any] = ["id": id, "text": "What is next?", "attachments": [],
            "context": try XCTUnwrap(OutgoingStoredJSON.encode(MessageClientContext.current())), "delivery": try XCTUnwrap(OutgoingStoredJSON.encode(delivery))]
        defaults.set(try JSONSerialization.data(withJSONObject: saved), forKey: key)
        let reopened = EchoQuestionsModel(defaults: defaults)
        reopened.configure(scope: "alice", noteID: EchoQuestionProtocol.noteID, client: api)
        XCTAssertNil(reopened.deliveryRecovery)
        XCTAssertEqual(reopened.outgoing.map(\.id), [id])
        XCTAssertEqual(reopened.outgoing.first?.delivery?.canRetry, true)
        let retried = await reopened.retry(id)
        XCTAssertEqual(retried?.id, "created-task")
        XCTAssertEqual(EchoQuestionProtocol.attempts(id), 1)
        let stored = try XCTUnwrap(defaults.data(forKey: key))
        XCTAssertEqual((try JSONSerialization.jsonObject(with: stored) as? [[String: Any]])?.first?["id"] as? String, id)
        _ = model
    }
}

private final class EchoQuestionProtocol: URLProtocol, @unchecked Sendable {
    static let noteID = "a0000000-0000-4000-a000-000000000003"
    private static let lock = NSLock()
    nonisolated(unsafe) private static var commands: [String: [[String: Any]]] = [:]
    static func attempts(_ id: String) -> Int {
        lock.withLock { commands.values.joined().filter { $0["clientMessageId"] as? String == id }.count }
    }
    override class func canInit(with request: URLRequest) -> Bool { request.url?.host?.hasSuffix(".echo-question.invalid") == true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func startLoading() {
        if request.url!.host!.hasPrefix("slow-") { DispatchQueue.global().asyncAfter(deadline: .now() + 0.3) { self.respond() } }
        else { respond() }
    }
    private func respond() {
        let host = request.url!.host!
        var status = 200
        let body: [String: Any]
        if request.httpMethod == "POST" {
            var data = request.httpBody ?? Data()
            if let stream = request.httpBodyStream {
                stream.open(); defer { stream.close() }; var buffer = [UInt8](repeating: 0, count: 4096)
                while stream.hasBytesAvailable { let count = stream.read(&buffer, maxLength: buffer.count); if count <= 0 { break }; data.append(buffer, count: count) }
            }
            let sent = try! JSONSerialization.jsonObject(with: data) as! [String: Any]
            XCTAssertEqual(request.url!.path, "/api/v1/tasks")
            XCTAssertEqual(sent["echoNoteId"] as? String, Self.noteID)
            XCTAssertNotNil(sent["text"] as? String)
            XCTAssertEqual(Set(sent.keys), ["clientMessageId", "text", "clientContext", "echoNoteId"])
            Self.lock.lock()
            let previous = Self.commands[host, default: []]
            Self.commands[host, default: []].append(sent)
            Self.lock.unlock()
            if let original = previous.first(where: { $0["clientMessageId"] as? String == sent["clientMessageId"] as? String }) {
                XCTAssertEqual(NSDictionary(dictionary: original), NSDictionary(dictionary: sent))
            }
            if host.hasPrefix("retry-") && previous.isEmpty { status = 503 }
            if host.hasPrefix("missing-") { status = 404 }
            body = status == 200 ? ["taskId": "created-task", "conversationId": "conversation", "messageId": "message", "submissionId": "submission"]
                : ["error": ["code": "not_available", "message": "Unavailable", "retryable": status == 503]]
        } else {
            XCTAssertEqual(request.url!.query, "echoNoteId=\(Self.noteID)")
            body = ["tasks": [["taskId": "created-task", "conversationId": "conversation", "title": "What is next?", "status": "completed", "createdAt": "2026-10-14T10:00:00Z"]]]
        }
        client?.urlProtocol(self, didReceive: HTTPURLResponse(url: request.url!, statusCode: status, httpVersion: nil, headerFields: ["Content-Type": "application/json"])!, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: try! JSONSerialization.data(withJSONObject: body)); client?.urlProtocolDidFinishLoading(self)
    }
    override func stopLoading() {}
}
