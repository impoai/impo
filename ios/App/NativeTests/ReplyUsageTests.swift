import XCTest
import InstantClient
@testable import Instant

final class ReplyUsageTests: XCTestCase {
    func testUsageLineMatchesTheContract() throws {
        let usage = MessageUsage(model: "gpt-5.6-luna", inputTokens: 12_412, cachedInputTokens: 10_105, outputTokens: 850, reasoningTokens: 120, credits: 3, costUsd: 0.03)
        XCTAssertEqual(usageLine(usage), "gpt-5.6-luna · 12.4k in (10.1k cached) · 850 out (120 reasoning) · 3 credits · $0.03")
        let plain = MessageUsage(model: nil, inputTokens: 2_360_000, cachedInputTokens: 0, outputTokens: 999, reasoningTokens: 0, credits: nil, costUsd: nil)
        XCTAssertEqual(usageLine(plain), "2.4M in · 999 out")
    }

    func testConversationMessageDecodesUsageOnlyWhenPresent() throws {
        let base = #"{"id":"m1","role":"assistant","sequence":1,"text":"Hi","status":"completed""#
        let without = try JSONDecoder().decode(ConversationMessage.self, from: Data((base + "}").utf8))
        XCTAssertNil(without.usage)
        let with = try JSONDecoder().decode(ConversationMessage.self, from: Data((base + #","usage":{"model":null,"inputTokens":5,"cachedInputTokens":0,"outputTokens":2,"reasoningTokens":0,"credits":null,"costUsd":null}}"#).utf8))
        XCTAssertEqual(with.usage?.inputTokens, 5)
        XCTAssertEqual(ChatMessage(with).usage, with.usage)
        XCTAssertTrue(ChatMessage(with).showsReplyActions)
    }
}
