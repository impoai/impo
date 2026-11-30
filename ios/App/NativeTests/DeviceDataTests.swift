import XCTest
import CoreLocation
import EventKit
import InstantClient
@testable import Instant

@MainActor
final class DeviceDataTests: XCTestCase {
    private func input(_ overrides: [String: JSONValue] = [:]) -> JSONValue {
        var fields: [String: JSONValue] = [
            "start": .string("2026-09-01T00:00:00Z"), "end": .string("2026-09-02T00:00:00Z"),
            "time_zone": .string("Asia/Shanghai")
        ]
        fields.merge(overrides) { _, new in new }
        return .object(fields)
    }

    func testDateRangeTimezoneAndLimits() throws {
        let accepted = try DeviceDataInput(input(["end": .string("2026-10-02T00:00:00Z"), "limit": .number(100)]))
        XCTAssertEqual(accepted.end.timeIntervalSince(accepted.start), 31 * 86_400)
        XCTAssertEqual(accepted.limit, 100)
        XCTAssertEqual(accepted.timezone.identifier, "Asia/Shanghai")
        let invalid: [[String: JSONValue]] = [
            ["end": .string("2026-10-02T00:00:01Z")],
            ["end": .string("2026-09-01T00:00:00Z")],
            ["start": .string("2026-02-30T00:00:00Z")],
            ["start": .string("2026-09-01T00:00:00")],
            ["time_zone": .string("Invalid/Zone")],
            ["limit": .number(0)], ["limit": .number(101)], ["limit": .number(1.5)],
            ["unexpected": .bool(true)], ["interval": .string("5m")]
        ]
        for arguments in invalid { XCTAssertThrowsError(try DeviceDataInput(input(arguments))) }
        _ = try DeviceDataInput(input(["start": .string("2024-02-29T00:00:00+08:00"), "end": .string("2024-03-01T00:00:00+08:00")]))
    }

    func testHalfOpenInterval() throws {
        let window = try DeviceDataInput(input())
        XCTAssertFalse(window.overlaps(start: window.end, end: window.end.addingTimeInterval(1)))
        XCTAssertFalse(window.overlaps(start: window.start.addingTimeInterval(-1), end: window.start))
        XCTAssertFalse(window.overlaps(start: window.end, end: window.end))
        XCTAssertTrue(window.overlaps(start: window.start, end: window.start))
        XCTAssertTrue(window.overlaps(start: window.start.addingTimeInterval(-1), end: window.start.addingTimeInterval(1)))
    }

    func testTimestampsUseTheRequestZone() throws {
        let request = try DeviceDataInput(input(["start": .string("2026-09-01T10:30:00Z"), "end": .string("2026-09-02T00:00:00Z")]))
        XCTAssertEqual(request.timestamp(request.start), "2026-09-01T18:30:00+08:00")
        XCTAssertEqual(DeviceDataInput.timestamp(request.start, in: TimeZone(identifier: "America/New_York")!), "2026-09-01T06:30:00-04:00")
        XCTAssertEqual(DeviceDataInput.timestamp(request.start, in: TimeZone(identifier: "UTC")!), "2026-09-01T10:30:00Z")
        XCTAssertEqual(request.rangeJSON["start"], .string("2026-09-01T18:30:00+08:00"))
    }

    func testUTF8BudgetTrimsEventsAndSleepWithoutFabricatingTotals() throws {
        let text = String(repeating: "中文日历", count: 180)
        let events = (0..<100).map { JSONValue.object(["title": .string(text), "id": .number(Double($0))]) }
        let result = try DeviceDataOutputBudget.bound(.object(["events": .array(events), "returned_count": .number(100), "truncated": .bool(false)]), maximumBytes: 48 * 1024)
        XCTAssertLessThanOrEqual(try JSONEncoder().encode(result).count, 48 * 1024)
        XCTAssertEqual(result["truncated"], .bool(true))
        guard case .array(let kept) = result["events"] else { return XCTFail("Missing events") }
        XCTAssertGreaterThan(kept.count, 0)
        XCTAssertLessThan(kept.count, 100)
        XCTAssertEqual(result["returned_count"], .number(Double(kept.count)))
        XCTAssertEqual(DeviceDataOutputBudget.maximumBytes, 256 * 1024)
        XCTAssertThrowsError(try DeviceDataOutputBudget.bound(.object(["unbounded": .string(String(repeating: text, count: 200))])))
    }

    func testBudgetShortensNotesAndAttendeesBeforeDroppingEvents() throws {
        let notes = String(repeating: "n", count: 2000)
        let attendees = (0..<50).map { JSONValue.object(["name": .string("Attendee \($0)"), "email": .string("a\($0)@example.com")]) }
        let events = (0..<20).map { JSONValue.object(["id": .number(Double($0)), "notes": .string(notes), "attendees": .array(attendees), "attendee_count": .number(50)]) }
        // 20 events with full notes and attendees are ~90 KB; shortened notes alone fit under 40 KB.
        let result = try DeviceDataOutputBudget.bound(.object(["events": .array(events), "returned_count": .number(20), "truncated": .bool(false)]), maximumBytes: 40 * 1024)
        guard case .array(let kept) = result["events"] else { return XCTFail("Missing events") }
        XCTAssertEqual(kept.count, 20, "Events survive when shortening notes and attendees is enough")
        XCTAssertEqual(result["truncated"], .bool(true))
        XCTAssertEqual(result["text_fields_truncated"], .bool(true))
        XCTAssertEqual(kept[0]["notes"]?.string?.count, 300)
        guard case .array(let keptAttendees) = kept[0]["attendees"] else { return XCTFail("Missing attendees") }
        XCTAssertEqual(keptAttendees.count, 10)
        XCTAssertEqual(kept[0]["attendee_count"], .number(50))
        // Only when that is not enough are events dropped, from the end.
        let tight = try DeviceDataOutputBudget.bound(.object(["events": .array(events), "returned_count": .number(20), "truncated": .bool(false)]), maximumBytes: 8 * 1024)
        guard case .array(let fewer) = tight["events"] else { return XCTFail("Missing events") }
        XCTAssertLessThan(fewer.count, 20)
        XCTAssertEqual(fewer.first?["id"], .number(0))
        XCTAssertEqual(tight["returned_count"], .number(Double(fewer.count)))
    }

    func testRecurrenceAndPriorityLabels() {
        let rule = EKRecurrenceRule(recurrenceWith: .weekly, interval: 2, daysOfTheWeek: [EKRecurrenceDayOfWeek(.monday), EKRecurrenceDayOfWeek(.wednesday)],
                                    daysOfTheMonth: nil, monthsOfTheYear: nil, weeksOfTheYear: nil, daysOfTheYear: nil, setPositions: nil,
                                    end: EKRecurrenceEnd(occurrenceCount: 5))
        XCTAssertEqual(DeviceDataService.recurrenceText(rule, zone: TimeZone(identifier: "UTC")!), "FREQ=WEEKLY;INTERVAL=2;BYDAY=MO,WE;COUNT=5")
        let until = EKRecurrenceRule(recurrenceWith: .daily, interval: 1, end: EKRecurrenceEnd(end: Date(timeIntervalSince1970: 1_788_192_000)))
        XCTAssertEqual(DeviceDataService.recurrenceText(until, zone: TimeZone(identifier: "Asia/Shanghai")!), "FREQ=DAILY;INTERVAL=1;UNTIL=2026-09-01T00:00:00+08:00")
        XCTAssertEqual(DeviceRemindersContacts.priorityLabel(0), "none")
        XCTAssertEqual(DeviceRemindersContacts.priorityLabel(1), "high")
        XCTAssertEqual(DeviceRemindersContacts.priorityLabel(5), "medium")
        XCTAssertEqual(DeviceRemindersContacts.priorityLabel(9), "low")
        XCTAssertEqual(DeviceDataService.calendarType(.calDAV), "caldav")
        XCTAssertEqual(DeviceDataService.participantStatus(.accepted), "accepted")
    }

    func testHandlersNeverRequestPermissionDuringExecution() async throws {
        let service = DeviceDataService()
        let before = EKEventStore.authorizationStatus(for: .event)
        let calendar = await service.execute(toolName: "impo_list_calendar_events", input: input())
        XCTAssertEqual(EKEventStore.authorizationStatus(for: .event), before)
        if before != .fullAccess {
            XCTAssertFalse(calendar.success)
            XCTAssertEqual(calendar.error, "permission_required")
        } else {
            XCTAssertTrue(calendar.success)
            XCTAssertEqual(calendar.output?["notes_included"], .bool(true))
            XCTAssertNotNil(calendar.output?["calendars"])
        }
        let unsupported = await service.execute(toolName: "impo_read_messages", input: .object([:]))
        XCTAssertEqual(unsupported.error, "unsupported_tool")
        // The iOS app has no Health connection: a Health call is never answered from this device.
        let health = await service.execute(toolName: "impo_get_health_summary", input: input(["metrics": .array([.string("steps")])]))
        XCTAssertEqual(health.error, "unsupported_tool")
    }

    func testErrorCodesNameTheFailureWithoutData() {
        let foreign = DeviceDataService.errorCode(NSError(domain: "com.apple.Foo/Bar", code: 7, userInfo: [NSLocalizedDescriptionKey: "/private/var/mobile/Library/Calendar/Calendar.sqlitedb"]))
        XCTAssertEqual(foreign, "device_data_unavailable_com_apple_Foo_Bar_7")
        XCTAssertFalse(foreign.contains("sqlitedb"))
    }

    func testCancelledExecutionCannotStartARead() async {
        let service = DeviceDataService()
        let arguments = input()
        let task = Task { await service.execute(toolName: "impo_list_calendar_events", input: arguments) }
        task.cancel()
        let result = await task.value
        XCTAssertFalse(result.success)
        XCTAssertEqual(result.error, "cancelled")
    }
}

@MainActor
final class CurrentLocationReaderTests: XCTestCase {
    /// Needs location access granted to the host app and a simulated position, e.g.
    /// `xcrun simctl privacy <device> grant location <bundle>` and `xcrun simctl location <device> set 31.2397,121.4998`.
    func testReadsFixAndPlaceWithGrantedAccess() async throws {
        guard CurrentLocationReader.authorized else { throw XCTSkip("Location access is not granted to the test host") }
        let started = Date()
        guard case .object(let output) = try await CurrentLocationReader().read() else { return XCTFail("Expected an object") }
        XCTAssertLessThan(Date().timeIntervalSince(started), 10, "A fix settles within five seconds plus geocoding")
        XCTAssertEqual(output["source"], .string("ios.core_location"))
        guard case .number(let latitude) = output["latitude"], case .number(let longitude) = output["longitude"],
              case .number(let accuracy) = output["horizontal_accuracy_m"], case .bool(let precise) = output["precise"] else { return XCTFail("Missing coordinates") }
        // Approximate Location deliberately blurs the fix by kilometers and must say so.
        let tolerance = precise ? 0.01 : 0.1
        XCTAssertEqual(latitude, 31.2397, accuracy: tolerance)
        XCTAssertEqual(longitude, 121.4998, accuracy: tolerance)
        if !precise { XCTAssertGreaterThan(accuracy, 500) }
        for key in ["altitude_m", "vertical_accuracy_m", "speed_mps", "course_deg"] { XCTAssertNotNil(output[key], key) }
        if case .object(let place) = output["place"] { XCTAssertNotEqual(place["country"], .null) }
    }

    func testDispatcherRejectsArgumentsForCurrentLocation() async {
        let result = await DeviceDataService().execute(toolName: "impo_get_current_location", input: .object(["precise": .bool(true)]))
        XCTAssertFalse(result.success)
        XCTAssertEqual(result.error, "invalid_input")
    }
}
