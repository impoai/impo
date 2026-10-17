import XCTest
import InstantClient
@testable import Instant

final class ReplyActivityTests: XCTestCase {
    private func step(_ id: String, title: String, status: String, kind: String = "tool", detail: String = "Private command arguments") throws -> StreamStep {
        var reducer = UIMessageReducer()
        _ = try reducer.consume(#"{"type":"start","messageId":"activity-test"}"#)
        let json: [String: Any] = ["type": "data-instant-step", "id": id,
            "data": ["schemaVersion": 1, "kind": kind, "title": title, "status": status,
                     "detail": detail, "result": "Raw tool output"]]
        _ = try reducer.consume(String(decoding: JSONSerialization.data(withJSONObject: json), as: UTF8.self))
        return try XCTUnwrap(reducer.state.steps.first)
    }

    func testOnlyTheLatestRunningSummaryIsPresented() throws {
        let steps = try [
            step("first", title: "First tool", status: "completed"),
            step("active", title: "Searching\n the calendar", status: "in_progress"),
            step("finished-later", title: "Reading email", status: "completed"),
        ]
        XCTAssertEqual(ReplyActivity(steps: steps).summary, "Searching the calendar")
        XCTAssertEqual(steps.count, 3, "Presentation must leave reconciliation history intact")
    }

    func testACompletedOrFailedToolNeverExposesItsRawOutput() throws {
        for status in ["completed", "failed"] {
            let steps = try [step("first", title: "Earlier tool", status: "completed"),
                             step("last", title: "Checking available dates", status: status)]
            XCTAssertEqual(ReplyActivity(steps: steps).summary, "Checking available dates")
        }
    }

    func testWaitingAndEmptySummariesUseOneFallback() throws {
        XCTAssertEqual(ReplyActivity(steps: []).summary, "Thinking…")
        let blank = try step("blank", title: " \n ", status: "in_progress")
        XCTAssertEqual(ReplyActivity(steps: [blank], fallback: "Reading your calendar…").summary, "Reading your calendar…")
    }

    func testLegacyCategoryTitlesRevealTheActionSummary() throws {
        let cases = [
            ("tool", "Use tool", "calendar.search_events", "Using calendar.search_events"),
            ("command", "Run command", "\n npm test\nsecond command", "Running npm test"),
            ("search", "Search the web", "quiet\n walking routes", "Searching the web: quiet walking routes"),
            ("reasoning", "Thinking", "Checking available\n dates", "Checking available dates"),
            ("note", "Update", "Comparing two options", "Comparing two options"),
        ]
        for (kind, title, detail, expected) in cases {
            let current = try step("current", title: title, status: "in_progress", kind: kind, detail: detail)
            XCTAssertEqual(ReplyActivity(steps: [current]).summary, expected)
        }
    }

    func testSpecificTitlesTakePrecedenceAndMissingDetailsStayReadable() throws {
        let specific = try step("current", title: "Running npm test", status: "in_progress", kind: "command", detail: "npm test")
        XCTAssertEqual(ReplyActivity(steps: [specific]).summary, "Running npm test")
        let empty = try step("current", title: "Use tool", status: "in_progress", detail: " \n ")
        XCTAssertEqual(ReplyActivity(steps: [empty]).summary, "Use tool")
    }

    func testSummaryGrowsInPlaceWhenDetailsArrive() throws {
        var reducer = UIMessageReducer()
        try reducer.consume(#"{"type":"start","messageId":"reply"}"#)
        try reducer.consume(#"{"type":"data-instant-step","id":"cmd","data":{"schemaVersion":1,"kind":"command","title":"Run command","status":"in_progress"}}"#)
        XCTAssertEqual(ReplyActivity(steps: reducer.state.steps).summary, "Run command")
        try reducer.consume(#"{"type":"data-instant-step","id":"cmd","data":{"schemaVersion":1,"kind":"command","title":"Run command","detail":"npm test","status":"in_progress"}}"#)
        XCTAssertEqual(reducer.state.steps.count, 1)
        XCTAssertEqual(ReplyActivity(steps: reducer.state.steps).summary, "Running npm test")
    }
}
