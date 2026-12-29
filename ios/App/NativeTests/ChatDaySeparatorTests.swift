import Foundation
import InstantClient
import XCTest
import ConversationUI
@testable import Instant

final class ChatDaySeparatorTests: XCTestCase {
    func testSharedPlatformTimeLabelScenarios() throws {
        struct Fixture: Decodable {
            struct Scenario: Decodable {
                struct Message: Decodable { let id: String; let createdAt: String? }
                struct Label: Decodable { let beforeMessageId: String; let label: String }
                let name: String; let now: String; let timeZone: String; let hourCycle: String
                let messages: [Message]; let labels: [Label]
            }
            let schemaVersion: Int
            let scenarios: [Scenario]
        }
        let url = try XCTUnwrap(Bundle(for: Self.self).url(forResource: "chat-day-separators", withExtension: "json"))
        let fixture = try JSONDecoder().decode(Fixture.self, from: Data(contentsOf: url))
        XCTAssertEqual(fixture.schemaVersion, 2)
        XCTAssertGreaterThanOrEqual(fixture.scenarios.count, 14)
        for scenario in fixture.scenarios {
            let rows = scenario.messages.map { message($0.id, $0.createdAt) }
            let hourCycle = try XCTUnwrap(ChatDayContext.HourCycle(rawValue: scenario.hourCycle), scenario.name)
            XCTAssertEqual(context(scenario.now, zone: scenario.timeZone, hourCycle: hourCycle).timeLabels(for: rows),
                           Dictionary(uniqueKeysWithValues: scenario.labels.map { ($0.beforeMessageId, $0.label) }), scenario.name)
            XCTAssertEqual(rows.map(\.id), scenario.messages.map(\.id), scenario.name)
        }
    }

    private func date(_ value: String) -> Date { ChatDayContext.parse(value)! }
    private func message(_ id: String, _ timestamp: String?) -> ChatMessage {
        ChatMessage(id: id, role: "user", text: id, createdAt: ChatDayContext.parse(timestamp))
    }
    private func context(_ now: String, zone: String = "America/Los_Angeles", hourCycle: ChatDayContext.HourCycle = .h23,
                         language: String = "en-US") -> ChatDayContext {
        ChatDayContext(now: date(now), timeZone: TimeZone(identifier: zone)!, hourCycle: hourCycle, language: language)
    }

    func testOtherLanguagesUseTheirOwnTimeAndDateFormat() {
        let rows = [message("today", "2026-11-30T12:14:00Z"), message("old", "2025-10-22T23:10:00Z")]
        XCTAssertEqual(context("2026-11-30T12:44:00Z", zone: "Asia/Shanghai", hourCycle: .h12, language: "zh-CN").timeLabels(for: rows),
                       ["old": "2025/10/23 上午7:10", "today": "下午8:14"])
        XCTAssertEqual(context("2026-11-30T12:44:00Z", zone: "Asia/Shanghai", hourCycle: .h23, language: "zh-CN").timeLabels(for: rows),
                       ["old": "2025/10/23 07:10", "today": "20:14"])
    }

    func testLocalCalendarDaysAreDifferentFromUTCDays() {
        let rows = [message("older", "2026-10-15T06:59:00Z"), message("yesterday", "2026-10-16T06:59:00Z"),
                    message("today", "2026-10-16T07:00:00Z"), message("sameLocalDay", "2026-10-17T06:59:00Z")]
        XCTAssertEqual(context("2026-10-17T06:59:59Z").timeLabels(for: rows),
                       ["older": "Wednesday 23:59", "yesterday": "Yesterday 23:59", "today": "00:00", "sameLocalDay": "23:59"])
        XCTAssertEqual(context("2026-10-17T07:00:00Z").timeLabels(for: rows),
                       ["older": "Wednesday 23:59", "yesterday": "Thursday 23:59", "today": "Yesterday 00:00", "sameLocalDay": "Yesterday 23:59"])
        XCTAssertEqual(rows.map(\.id), ["older", "yesterday", "today", "sameLocalDay"])
    }

    func testYearBoundaryUsesTheYearOnlyForDatesOlderThanAWeek() {
        let rows = [message("old", "2025-12-31T12:00:00Z"), message("lastYear", "2026-12-20T12:00:00Z"),
                    message("yesterday", "2026-12-31T12:00:00Z"), message("today", "2027-01-01T12:00:00Z")]
        XCTAssertEqual(context("2027-01-01T15:00:00Z", zone: "Asia/Tokyo").timeLabels(for: rows),
                       ["old": "12/31/2025 21:00", "lastYear": "12/20/2026 21:00", "yesterday": "Thursday 21:00", "today": "Yesterday 21:00"])
        XCTAssertEqual(context("2027-01-01T14:59:00Z", zone: "Asia/Tokyo").timeLabels(for: rows),
                       ["old": "12/31/2025 21:00", "lastYear": "12/20/2026 21:00", "yesterday": "Yesterday 21:00", "today": "21:00"])
    }

    func testTwelveHourClockKeepsDayWordsAndDates() {
        let rows = [message("earlierYear", "2025-10-22T23:10:00Z"), message("thisYear", "2026-10-22T23:10:00Z"),
                    message("weekday", "2026-11-24T01:00:00Z"), message("yesterday", "2026-11-29T12:14:00Z")]
        XCTAssertEqual(context("2026-11-30T12:44:00Z", zone: "Asia/Shanghai", hourCycle: .h12).timeLabels(for: rows),
                       ["earlierYear": "10/23/2025 7:10 AM", "thisYear": "10/23 7:10 AM", "weekday": "Tuesday 9:00 AM", "yesterday": "Yesterday 8:14 PM"])
    }

    func testDSTMidnightSchedulingUsesCalendarBoundariesNotTwentyFourHours() {
        let spring = context("2026-03-08T08:00:00Z")
        let fall = context("2026-11-01T07:00:00Z")
        XCTAssertEqual(spring.nextMidnight?.timeIntervalSince(spring.now), 23 * 3600)
        XCTAssertEqual(fall.nextMidnight?.timeIntervalSince(fall.now), 25 * 3600)
        let repeatedHour = [message("first", "2026-11-01T01:30:00-07:00"), message("second", "2026-11-01T01:30:00-08:00")]
        XCTAssertEqual(fall.timeLabels(for: repeatedHour), ["first": "01:30", "second": "01:30"])
        XCTAssertEqual(context("2026-11-02T08:01:00Z").timeLabels(for: repeatedHour), ["first": "Yesterday 01:30", "second": "Yesterday 01:30"])
        let clockMovesBack = [message("before", "2026-11-01T01:58:00-07:00"), message("after", "2026-11-01T01:01:00-08:00")]
        XCTAssertEqual(fall.timeLabels(for: clockMovesBack), ["before": "01:58"])
    }

    func testDayCountUsesLocalDatesWhenTheDayStartsAfterMidnight() {
        let rows = [message("before", "2024-04-25T12:00:00Z"), message("firstHour", "2024-04-25T22:30:00Z")]
        XCTAssertEqual(context("2024-04-27T21:10:00Z", zone: "Africa/Cairo").timeLabels(for: rows),
                       ["before": "Thursday 14:00", "firstHour": "Friday 01:30"])
    }

    func testUnknownDatesDoNotInventALabelOrResetTheLastLabel() {
        let rows = [message("missingFirst", nil), message("first", "2026-10-16T12:00:00Z"),
                    message("invalid", "not-a-date"), message("later", "2026-10-16T23:00:00Z"),
                    message("olderSameDay", "2026-10-16T12:03:00Z"), message("earlier", "2026-10-15T12:00:00Z"),
                    message("return", "2026-10-16T12:01:00Z")]
        XCTAssertEqual(context("2026-10-16T16:00:00Z").timeLabels(for: rows),
                       ["first": "05:00", "later": "16:00", "earlier": "Yesterday 05:00", "return": "05:01"])
        XCTAssertEqual(context("2026-10-16T16:00:00Z").timeLabels(for: [rows[1], rows[2], message("soon", "2026-10-16T12:04:00Z")]), ["first": "05:00"])
        XCTAssertNil(ChatDayContext.parse("2026-10-16"))
        XCTAssertNil(ChatDayContext.parse("2026-02-30T12:00:00Z"))
        XCTAssertNil(ChatDayContext.parse("2026-01-01T24:00:00Z"))
        XCTAssertNil(ChatDayContext.parse("2026-02-29T12:00:00Z"))
        XCTAssertNotNil(ChatDayContext.parse("2028-02-29T12:00:00+09:00"))
        XCTAssertNil(ChatDayContext.parse(""))
        XCTAssertEqual(context("2026-10-16T16:00:00Z").timeLabels(for: [rows[0], rows[2]]), [:])
    }

    func testPrependingMovesLabelsAndDoesNotCreateUnreadMessages() {
        let older = message("older", "2026-10-15T09:58:00Z")
        let first = message("first", "2026-10-15T10:00:00Z")
        let next = message("next", "2026-10-15T10:04:00Z")
        let last = message("last", "2026-10-16T10:00:00Z")
        let clock = context("2026-10-16T16:00:00Z")
        XCTAssertEqual(clock.timeLabels(for: [first, next, last]), ["first": "Yesterday 03:00", "last": "03:00"])
        XCTAssertEqual(clock.timeLabels(for: [older, first, next, last]),
                       ["older": "Yesterday 02:58", "next": "Yesterday 03:04", "last": "03:00"])
        var unread = ConversationUnreadTracker()
        unread.update([first.id, next.id, last.id], following: true)
        unread.update([older.id, first.id, next.id, last.id], following: false)
        XCTAssertTrue(unread.unread.isEmpty)
        XCTAssertEqual(clock.timeLabels(for: [next]), ["next": "Yesterday 03:04"], "A filtered result begins with its own first visible time")
    }

    func testTimezoneRefreshChangesLabelsWithoutChangingMessageTimes() {
        let row = message("row", "2026-10-16T23:30:00Z")
        let before = row.createdAt
        XCTAssertEqual(context("2026-10-17T01:00:00Z", zone: "America/Los_Angeles").timeLabels(for: [row]), ["row": "16:30"])
        XCTAssertEqual(context("2026-10-17T01:00:00Z", zone: "UTC").timeLabels(for: [row]), ["row": "Yesterday 23:30"])
        XCTAssertEqual(context("2026-10-17T01:00:00Z", zone: "UTC", hourCycle: .h12).timeLabels(for: [row]), ["row": "Yesterday 11:30 PM"])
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
        XCTAssertEqual(context("2026-10-16T16:00:00Z").timeLabels(for: restored), ["server": "Yesterday 23:30"])
    }

    func testPersistedDemoAndOptimisticMessageTimeDoesNotResetOnRestoreOrTextUpdate() throws {
        var optimistic = message("pending", "2026-10-15T23:59:59-07:00")
        optimistic.text = "The transcript arrived later"
        let restored = try JSONDecoder().decode(ChatMessage.self, from: JSONEncoder().encode(optimistic))
        XCTAssertEqual(restored.createdAt, optimistic.createdAt)
        XCTAssertEqual(context("2026-10-16T07:01:00Z").timeLabels(for: [restored]), ["pending": "Yesterday 23:59"])
        let legacy = try JSONDecoder().decode(ChatMessage.self, from: Data(#"{"id":"legacy","role":"user","text":"Older demo"}"#.utf8))
        XCTAssertNil(legacy.createdAt, "A legacy saved message must not become today's message on every launch")
    }
}
