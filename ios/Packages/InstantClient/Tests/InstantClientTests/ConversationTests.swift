import Foundation
import XCTest
@testable import InstantClient

final class ConversationTests: XCTestCase {
    func testUnknownMessageTimestampsDoNotDiscardConversationHistory() throws {
        for value in [nil, NSNull(), "not-a-date", "2026-10-16T23:30:00.123-07:00"] as [Any?] {
            var message: [String: Any] = ["id": "message", "role": "user", "sequence": 1, "text": "Keep this message", "status": "completed"]
            if let value { message["createdAt"] = value }
            let decoded = try JSONDecoder().decode(ConversationMessage.self, from: JSONSerialization.data(withJSONObject: message))
            XCTAssertEqual(decoded.id, "message")
            XCTAssertEqual(decoded.createdAt, value as? String)
        }
    }

    func testHistoryPaginationPreservesUnicodeIdentityAndTerminalStates() async throws {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.protocolClasses = [ConversationURLProtocol.self]
        let session = URLSession(configuration: configuration)
        defer { session.invalidateAndCancel() }
        let client = InstantClient(baseURL: URL(string: "http://instant-history.test")!, bearerToken: "history-test", session: session)

        let first = try await client.conversation(limit: 2)
        XCTAssertEqual(first.conversationId, "conversation-1")
        XCTAssertEqual(first.messages.map(\.id), ["user-1", "assistant-1"])
        XCTAssertEqual(first.messages.map(\.sequence), [1, 2])
        XCTAssertEqual(first.messages[0].text, "你好 👋")
        XCTAssertEqual(first.messages[1].status, "failed")
        XCTAssertTrue(first.hasMore)
        XCTAssertEqual(first.nextAfterSequence, 2)

        let second = try await client.conversation(afterSequence: first.nextAfterSequence, limit: 2)
        XCTAssertEqual(second.conversationId, first.conversationId)
        XCTAssertEqual(second.messages.map(\.id), ["user-2", "assistant-2"])
        XCTAssertEqual(second.messages[1].status, "cancelled")
        XCTAssertEqual(second.activeSubmissions.map(\.submissionId), ["run-3", "run-4"])
        XCTAssertEqual(second.activeSubmissions.map(\.status), ["running", "queued"])
        XCTAssertEqual(second.activeSubmissions[0].messageId, "assistant-3")
        XCTAssertFalse(second.hasMore)
        XCTAssertEqual(second.nextAfterSequence, 4)
        // Older servers omit nextBeforeSequence; the page's first sequence stands in.
        XCTAssertEqual(second.nextBeforeSequence, 3)
        // Raw messages decode back to the same message, so finished ones can be stored as sent.
        XCTAssertEqual(second.rawMessages.count, 2)
        let restored = try JSONDecoder().decode(ConversationMessage.self, from: second.rawMessages[1])
        XCTAssertEqual(restored.id, "assistant-2")
        XCTAssertEqual(restored.text, "Partial reply")
        XCTAssertEqual(restored.status, "cancelled")

        // Only Debug mode asks for each reply's usage.
        ConversationURLProtocol.usage = []
        _ = try await client.conversation(limit: 2)
        _ = try await client.conversation(afterSequence: 0, limit: 2, usage: true)
        XCTAssertEqual(ConversationURLProtocol.usage, [nil, "true"])
    }

    func testTheNewestPageReadsBackward() async throws {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.protocolClasses = [ConversationURLProtocol.self]
        let session = URLSession(configuration: configuration)
        defer { session.invalidateAndCancel() }
        let client = InstantClient(baseURL: URL(string: "http://instant-history.test")!, bearerToken: "history-test", session: session)
        let tail = try await client.conversation(beforeSequence: nil, limit: 2)
        XCTAssertEqual(tail.messages.map(\.sequence), [3, 4], "the newest page, still oldest first")
        XCTAssertTrue(tail.hasMore, "older messages remain")
        XCTAssertEqual(tail.nextBeforeSequence, 3)
        XCTAssertEqual(tail.nextAfterSequence, 4)
    }
}

/// Deterministic transport fixture with no shared mutable URLProtocol state.
private final class ConversationURLProtocol: URLProtocol, @unchecked Sendable {
    override class func canInit(with request: URLRequest) -> Bool { request.url?.host == "instant-history.test" }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func stopLoading() {}
    nonisolated(unsafe) static var usage: [String?] = []

    override func startLoading() {
        if let url = request.url { Self.usage.append(URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems?.first { $0.name == "usage" }?.value) }
        guard let url = request.url,
              request.httpMethod == "GET", url.path == "/api/v1/conversation",
              request.value(forHTTPHeaderField: "Authorization") == "Bearer history-test",
              let components = URLComponents(url: url, resolvingAgainstBaseURL: false),
              components.queryItems?.first(where: { $0.name == "limit" })?.value == "2",
              let after = components.queryItems?.first(where: { $0.name == "afterSequence" })?.value
                ?? components.queryItems?.first(where: { $0.name == "beforeSequence" }).map({ _ in "tail" }),
              ["0", "2", "tail"].contains(after) else {
            client?.urlProtocol(self, didFailWithError: InstantClientError.invalidResponse)
            return
        }
        let body: String
        if after == "0" {
            body = #"{"conversationId":"conversation-1","messages":[{"id":"user-1","role":"user","sequence":1,"text":"你好 👋","status":"completed","createdAt":"2026-09-22T00:00:00.000Z"},{"id":"assistant-1","role":"assistant","sequence":2,"text":"","status":"failed","createdAt":"2026-09-22T00:00:00.000Z","parts":[]}],"activeSubmissions":[],"hasMore":true,"nextAfterSequence":2}"#
        } else if after == "tail" {
            body = #"{"conversationId":"conversation-1","messages":[{"id":"user-2","role":"user","sequence":3,"text":"Try again","status":"completed","createdAt":"2026-09-22T00:01:00.000Z"},{"id":"assistant-2","role":"assistant","sequence":4,"text":"Partial reply","status":"cancelled","createdAt":"2026-09-22T00:01:00.000Z"}],"activeSubmissions":[],"hasMore":true,"nextAfterSequence":4,"nextBeforeSequence":3}"#
        } else {
            body = #"{"conversationId":"conversation-1","messages":[{"id":"user-2","role":"user","sequence":3,"text":"Try again","status":"completed","createdAt":"2026-09-22T00:01:00.000Z"},{"id":"assistant-2","role":"assistant","sequence":4,"text":"Partial reply","status":"cancelled","createdAt":"2026-09-22T00:01:00.000Z"}],"activeSubmissions":[{"submissionId":"run-3","messageId":"assistant-3","status":"running"},{"submissionId":"run-4","messageId":"assistant-4","status":"queued"}],"hasMore":false,"nextAfterSequence":4}"#
        }
        let response = HTTPURLResponse(url: url, statusCode: 200, httpVersion: nil, headerFields: ["Content-Type": "application/json"])!
        client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: Data(body.utf8))
        client?.urlProtocolDidFinishLoading(self)
    }
}
