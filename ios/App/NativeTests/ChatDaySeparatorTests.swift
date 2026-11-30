import Foundation
import InstantClient
import XCTest
import ConversationUI
@testable import Instant

final class ChatDaySeparatorTests: XCTestCase {
    func testSharedPlatformDateScenarios() throws {
        struct Fixture: Decodable {
            struct Scenario: Decodable {
                struct Message: Decodable { let id: String; let createdAt: String? }
                struct Header: Decodable { let beforeMessageId: String; let label: String }
                let name: String; let now: String; let timeZone: String
                let messages: [Message]; let headers: [Header]
            }
            let scenarios: [Scenario]
        }
        let url = try XCTUnwrap(Bundle(for: Self.self).url(forResource: "chat-day-separators", withExtension: "json"))
        let fixture = try JSONDecoder().decode(Fixture.self, from: Data(contentsOf: url))
        XCTAssertEqual(fixture.scenarios.count, 9)
        for scenario in fixture.scenarios {
            let rows = scenario.messages.map { message($0.id, $0.createdAt) }
            XCTAssertEqual(context(scenario.now, zone: scenario.timeZone).separators(for: rows),
                           Dictionary(uniqueKeysWithValues: scenario.headers.map { ($0.beforeMessageId, $0.label) }), scenario.name)
            XCTAssertEqual(rows.map(\.id), scenario.messages.map(\.id), scenario.name)
        }
    }

    private func date(_ value: String) -> Date { ChatDayContext.parse(value)! }
    private func message(_ id: String, _ timestamp: String?) -> ChatMessage {
        ChatMessage(id: id, role: "user", text: id, createdAt: ChatDayContext.parse(timestamp))
    }
    private func context(_ now: String, zone: String = "America/Los_Angeles") -> ChatDayContext {
        ChatDayContext(now: date(now), timeZone: TimeZone(identifier: zone)!)
    }

    func testLocalCalendarDaysAreDifferentFromUTCDays() {
        let rows = [message("older", "2026-10-15T06:59:00Z"), message("yesterday", "2026-10-16T06:59:00Z"),
                    message("today", "2026-10-16T07:00:00Z"), message("sameLocalDay", "2026-10-17T06:59:00Z")]
        XCTAssertEqual(context("2026-10-17T06:59:59Z").separators(for: rows),
                       ["older": "Oct 14, 2026", "yesterday": "Yesterday", "today": "Today"])
        XCTAssertEqual(context("2026-10-17T07:00:00Z").separators(for: rows),
                       ["older": "Oct 14, 2026", "yesterday": "Oct 15, 2026", "today": "Yesterday"])
        XCTAssertEqual(rows.map(\.id), ["older", "yesterday", "today", "sameLocalDay"])
    }

    func testYearBoundaryUsesGregorianEnglishDatesAndLocalYesterday() {
        let rows = [message("old", "2025-12-31T12:00:00Z"), message("yesterday", "2026-12-31T12:00:00Z"),
                    message("today", "2027-01-01T12:00:00Z")]
        XCTAssertEqual(context("2027-01-01T15:00:00Z", zone: "Asia/Tokyo").separators(for: rows),
                       ["old": "Dec 31, 2025", "yesterday": "Dec 31, 2026", "today": "Yesterday"])
        XCTAssertEqual(context("2027-01-01T14:59:00Z", zone: "Asia/Tokyo").separators(for: rows),
                       ["old": "Dec 31, 2025", "yesterday": "Yesterday", "today": "Today"])
    }

    func testDSTMidnightSchedulingUsesCalendarBoundariesNotTwentyFourHours() {
        let spring = context("2026-03-08T08:00:00Z")
        let fall = context("2026-11-01T07:00:00Z")
        XCTAssertEqual(spring.nextMidnight?.timeIntervalSince(spring.now), 23 * 3600)
        XCTAssertEqual(fall.nextMidnight?.timeIntervalSince(fall.now), 25 * 3600)
        let repeatedHour = [message("first", "2026-11-01T01:30:00-07:00"), message("second", "2026-11-01T01:30:00-08:00")]
        XCTAssertEqual(fall.separators(for: repeatedHour), ["first": "Today"])
        XCTAssertEqual(context("2026-11-02T08:01:00Z").separators(for: repeatedHour), ["first": "Yesterday"])
    }

    func testUnknownDatesDoNotInventAHeaderOrResetThePreviousKnownDay() {
        let rows = [message("missingFirst", nil), message("first", "2026-10-16T12:00:00Z"),
                    message("invalid", "not-a-date"), message("sameDay", "2026-10-16T23:00:00Z"),
                    message("earlier", "2026-10-15T12:00:00Z"), message("return", "2026-10-16T12:01:00Z")]
        XCTAssertEqual(context("2026-10-16T16:00:00Z").separators(for: rows),
                       ["first": "Today", "earlier": "Yesterday", "return": "Today"])
        XCTAssertNil(ChatDayContext.parse("2026-10-16"))
        XCTAssertNil(ChatDayContext.parse("2026-02-30T12:00:00Z"))
        XCTAssertNil(ChatDayContext.parse("2026-01-01T24:00:00Z"))
        XCTAssertNil(ChatDayContext.parse("2026-02-29T12:00:00Z"))
        XCTAssertNotNil(ChatDayContext.parse("2028-02-29T12:00:00+09:00"))
        XCTAssertNil(ChatDayContext.parse(""))
        XCTAssertEqual(context("2026-10-16T16:00:00Z").separators(for: [rows[0], rows[2]]), [:])
    }

    func testPrependingMovesOnlyTheSameDayHeaderAndDoesNotCreateUnreadMessages() {
        let older = message("older", "2026-10-15T09:00:00Z")
        let first = message("first", "2026-10-15T10:00:00Z")
        let last = message("last", "2026-10-16T10:00:00Z")
        let clock = context("2026-10-16T16:00:00Z")
        XCTAssertEqual(clock.separators(for: [first, last]), ["first": "Yesterday", "last": "Today"])
        XCTAssertEqual(clock.separators(for: [older, first, last]), ["older": "Yesterday", "last": "Today"])
        var unread = ConversationUnreadTracker()
        unread.update([first.id, last.id], following: true)
        unread.update([older.id, first.id, last.id], following: false)
        XCTAssertTrue(unread.unread.isEmpty)
        XCTAssertEqual(clock.separators(for: [first]), ["first": "Yesterday"], "A filtered result begins with its own first visible date")
    }

    func testTimezoneRefreshChangesLabelsWithoutChangingMessageTimes() {
        let row = message("row", "2026-10-16T23:30:00Z")
        let before = row.createdAt
        XCTAssertEqual(context("2026-10-17T01:00:00Z", zone: "America/Los_Angeles").separators(for: [row]), ["row": "Today"])
        XCTAssertEqual(context("2026-10-17T01:00:00Z", zone: "UTC").separators(for: [row]), ["row": "Yesterday"])
        XCTAssertEqual(row.createdAt, before)
    }

    func testServerAndCachedTimesSurviveConversionAndUnknownDatesStayUnknown() throws {
        let messages: [[String: Any]] = [
            ["id": "server", "role": "assistant", "sequence": 1, "text": "Saved reply", "status": "completed", "createdAt": "2026-10-15T23:30:00.123-07:00"],
            ["id": "missing", "role": "user", "sequence": 2, "text": "Old message", "status": "completed"],
            ["id": "invalid", "role": "user", "sequence": 3, "text": "Unknown date", "status": "completed", "createdAt": "invalid"],
        ]
        let bytes = try JSONSerialization.data(withJSONObject: ["conversationId": "main", "messages": messages,
            "activeSubmissions": [], "hasMore": false, "nextAfterSequence": 3])
        let page = try JSONDecoder().decode(ConversationPage.self, from: bytes)
        let store = ConversationStore(scope: "date-test-\(UUID().uuidString)")
        defer { store.reset() }
        store.store(page)
        let restored = store.latest().map(ChatMessage.init)
        XCTAssertEqual(restored.map(\.id), ["server", "missing", "invalid"])
        XCTAssertEqual(restored[0].createdAt, date("2026-10-16T06:30:00.123Z"))
        XCTAssertNil(restored[1].createdAt)
        XCTAssertNil(restored[2].createdAt)
        XCTAssertEqual(context("2026-10-16T16:00:00Z").separators(for: restored), ["server": "Yesterday"])
    }

    func testPersistedDemoAndOptimisticMessageTimeDoesNotResetOnRestoreOrTextUpdate() throws {
        var optimistic = message("pending", "2026-10-15T23:59:59-07:00")
        optimistic.text = "The transcript arrived later"
        let restored = try JSONDecoder().decode(ChatMessage.self, from: JSONEncoder().encode(optimistic))
        XCTAssertEqual(restored.createdAt, optimistic.createdAt)
        XCTAssertEqual(context("2026-10-16T07:01:00Z").separators(for: [restored]), ["pending": "Yesterday"])
        let legacy = try JSONDecoder().decode(ChatMessage.self, from: Data(#"{"id":"legacy","role":"user","text":"Older demo"}"#.utf8))
        XCTAssertNil(legacy.createdAt, "A legacy saved message must not become today's message on every launch")
    }
}
