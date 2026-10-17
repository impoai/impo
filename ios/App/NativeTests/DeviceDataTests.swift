import XCTest
import CoreLocation
import EventKit
import HealthKit
import CryptoKit
import InstantClient
@testable import Instant

@MainActor
final class DeviceDataTests: XCTestCase {
    private func input(_ overrides: [String: JSONValue] = [:], health: Bool = false) -> JSONValue {
        var fields: [String: JSONValue] = [
            "start": .string("2026-09-01T00:00:00Z"), "end": .string("2026-09-02T00:00:00Z"),
            "time_zone": .string("Asia/Shanghai")
        ]
        if health { fields["metrics"] = .array([.string("steps"), .string("sleep")]) }
        fields.merge(overrides) { _, new in new }
        return .object(fields)
    }

    private func metrics(_ names: [String]) -> JSONValue { .array(names.map { .string($0) }) }

    func testDateRangeTimezoneAndLimits() throws {
        let accepted = try DeviceDataInput(input(["end": .string("2026-10-02T00:00:00Z"), "limit": .number(100)]), health: false)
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
        for arguments in invalid { XCTAssertThrowsError(try DeviceDataInput(input(arguments), health: false)) }
        _ = try DeviceDataInput(input(["start": .string("2024-02-29T00:00:00+08:00"), "end": .string("2024-03-01T00:00:00+08:00")]), health: false)
    }

    func testHealthMetricValidationAndHalfOpenInterval() throws {
        _ = try DeviceDataInput(input(health: true), health: true)
        XCTAssertEqual(DeviceDataInput.Metric.allCases.count, 30)
        let all = DeviceDataInput.Metric.allCases.map(\.rawValue)
        _ = try DeviceDataInput(input(["metrics": metrics(Array(all.prefix(10)))], health: true), health: true)
        for metrics: [JSONValue] in [[], [.string("steps"), .string("steps")], [.string("pulse")], [.number(1)], all.prefix(11).map { .string($0) }] {
            XCTAssertThrowsError(try DeviceDataInput(input(["metrics": .array(metrics)], health: true), health: true))
        }
        XCTAssertEqual(DeviceDataInput.Metric.steps.kind, .quantity)
        XCTAssertEqual(DeviceDataInput.Metric.heart_rate.kind, .quantity)
        XCTAssertEqual(DeviceDataInput.Metric.body_mass.kind, .quantity)
        XCTAssertEqual(DeviceDataInput.Metric.workouts.kind, .workouts)
        XCTAssertEqual(DeviceDataInput.Metric.allCases.filter { $0.kind == .quantity }.count, 25)
        // Version 3 has no bucket option: an interval key is rejected like any unknown field.
        XCTAssertThrowsError(try DeviceDataInput(input(["interval": .string("5m")], health: true), health: true)) { error in
            XCTAssertEqual((error as? DeviceDataInput.Invalid)?.code, "invalid_arguments")
        }
        let window = try DeviceDataInput(input(), health: false)
        XCTAssertFalse(window.overlaps(start: window.end, end: window.end.addingTimeInterval(1)))
        XCTAssertFalse(window.overlaps(start: window.start.addingTimeInterval(-1), end: window.start))
        XCTAssertFalse(window.overlaps(start: window.end, end: window.end))
        XCTAssertTrue(window.overlaps(start: window.start, end: window.start))
        XCTAssertTrue(window.overlaps(start: window.start.addingTimeInterval(-1), end: window.start.addingTimeInterval(1)))
    }

    /// Records every upload; throws when told to. Nothing leaves the test.
    @MainActor final class UploaderStub: DeviceDataUploader {
        var calls: [(name: String, mediaType: String, sizeBytes: Int, sha256: String, bytes: Data)] = []
        var fail = false
        func upload(fileURL: URL, name: String, mediaType: String, sizeBytes: Int, sha256: String) async throws -> (attachmentId: String, path: String) {
            calls.append((name, mediaType, sizeBytes, sha256, try Data(contentsOf: fileURL)))
            if fail { throw URLError(.cannotConnectToHost) }
            let id = "11111111-2222-4333-8444-55555555555\(calls.count)"
            return (id, "/workspace/attachments/\(id)/\(name)")
        }
    }

    func testHealthResultsAreFilesNeverRows() async throws {
        let suite = "instant-native-tests-\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        defaults.set(true, forKey: "instant.healthPermissionReviewed.v1")
        let service = DeviceDataService(defaults: defaults)
        XCTAssertTrue(service.healthAccessRequested)
        guard HKHealthStore.isHealthDataAvailable() else { throw XCTSkip("HealthKit is unavailable on this host") }
        let uploader = UploaderStub()
        service.uploader = uploader
        let result = await service.execute(toolName: "impo_get_health_summary", input: input(["metrics": metrics(["heart_rate", "sleep", "stand_minutes"])], health: true))
        if !result.success {
            // A host without HealthKit read access fails every metric the same way; the uploader is never asked.
            XCTAssertEqual(result.error, "permission_required", result.error ?? "")
            XCTAssertTrue(uploader.calls.isEmpty)
            throw XCTSkip("HealthKit read access is not granted to the test host")
        }
        let output = try XCTUnwrap(result.output)
        XCTAssertNil(output["metrics"], "No samples travel inline")
        XCTAssertEqual(output["source"], .string("ios.healthkit"))
        XCTAssertEqual(output["truncated"], .bool(false))
        guard case .array(let files) = output["files"], case .object(let file) = files.first else { return XCTFail("Missing files") }
        XCTAssertEqual(files.count, 1)
        XCTAssertEqual(file["media_type"], .string("text/csv"))
        XCTAssertEqual(file["name"], .string("health-multi-2026-09-01-2026-09-02.csv"))
        XCTAssertEqual(file["part"], .number(1)); XCTAssertEqual(file["parts"], .number(1))
        XCTAssertEqual(file["columns"], .array(DeviceDataCSV.columns.map { .string($0) }))
        XCTAssertEqual(file["path"], .string("/workspace/attachments/11111111-2222-4333-8444-555555555551/health-multi-2026-09-01-2026-09-02.csv"))
        XCTAssertEqual(uploader.calls.count, 1)
        XCTAssertEqual(uploader.calls[0].mediaType, "text/csv")
        XCTAssertEqual(uploader.calls[0].sizeBytes, uploader.calls[0].bytes.count)
        XCTAssertEqual(uploader.calls[0].sha256, SHA256.hash(data: uploader.calls[0].bytes).map { String(format: "%02x", $0) }.joined())
        XCTAssertTrue(uploader.calls[0].bytes.starts(with: Data((DeviceDataCSV.columns.joined(separator: ",") + "\r\n").utf8)))
        guard case .object(let summary) = output["summary"], case .object(let rows) = summary["rows_per_metric"] else { return XCTFail("Missing summary") }
        XCTAssertEqual(Set(rows.keys), ["heart_rate", "sleep", "stand_minutes"])
        XCTAssertEqual(summary["unavailable"], .array([]), "stand_minutes has a HealthKit type")
        XCTAssertNotNil(summary["sources"]); XCTAssertNotNil(summary["first_sample"]); XCTAssertNotNil(summary["last_sample"])
        let counted: Double = rows.values.reduce(0) { total, value in if case .number(let n) = value { total + n } else { total } }
        XCTAssertEqual(file["rows"], .number(counted))
        XCTAssertEqual(output["read_authorization"], .string("unknown"))
        XCTAssertEqual(try FileManager.default.contentsOfDirectory(atPath: FileManager.default.temporaryDirectory.path).filter { $0.hasPrefix("impo-health-") }, [], "Temporary parts are removed")

        uploader.fail = true
        let failed = await service.execute(toolName: "impo_get_health_summary", input: input(["metrics": metrics(["heart_rate"])], health: true))
        XCTAssertFalse(failed.success)
        XCTAssertEqual(failed.error, "upload_failed")
        XCTAssertNil(failed.output, "No inline fallback")
        XCTAssertEqual(try FileManager.default.contentsOfDirectory(atPath: FileManager.default.temporaryDirectory.path).filter { $0.hasPrefix("impo-health-") }, [])
    }

    func testToolErrorCodesForTheFilePath() {
        XCTAssertEqual(DeviceDataService.toolErrorCode(DeviceDataCSV.Failure.tooLarge), "result_too_large")
        XCTAssertEqual(DeviceDataService.toolErrorCode(DeviceDataService.HealthReadError.uploadFailed), "upload_failed")
        XCTAssertEqual(DeviceDataService.toolErrorCode(DeviceDataService.HealthReadError.allMetricsFailed("health_locked")), "health_locked")
        XCTAssertEqual(DeviceDataService.toolErrorCode(NSError(domain: HKErrorDomain, code: HKError.Code.errorInvalidArgument.rawValue)), "health_query_invalid")
        XCTAssertEqual(DeviceDataCSV.mediaType, "text/csv")
        XCTAssertEqual(DeviceDataService().csvPartBytes, 10 * 1024 * 1024)
    }

    func testTimestampsUseTheRequestZone() throws {
        let request = try DeviceDataInput(input(["start": .string("2026-09-01T10:30:00Z"), "end": .string("2026-09-02T00:00:00Z")]), health: false)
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
        // A health result is files plus a summary; it passes through untouched.
        let health = JSONValue.object(["files": .array([.object(["name": .string("health-heart_rate-2026-09-01-2026-09-02.csv"), "rows": .number(1412)])]),
                                       "summary": .object(["rows_per_metric": .object(["heart_rate": .number(1412)])]), "truncated": .bool(false)])
        XCTAssertEqual(try DeviceDataOutputBudget.bound(health, maximumBytes: 48 * 1024), health)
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
        XCTAssertEqual(HealthMetricCatalog.activityName(.traditionalStrengthTraining), "traditional_strength_training")
        XCTAssertEqual(HealthMetricCatalog.quantity(for: .oxygen_saturation)?.scale, 100)
        XCTAssertNil(HealthMetricCatalog.quantity(for: .sleep))
        XCTAssertEqual(DeviceDataService.healthReadTypes.count, 33, "25 quantity types, blood pressure pair, five category types and workouts")
    }

    func testHandlersNeverRequestPermissionDuringExecution() async throws {
        let suite = "instant-native-tests-\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let service = DeviceDataService(defaults: defaults)
        XCTAssertFalse(service.healthAccessRequested)
        let health = await service.execute(toolName: "impo_get_health_summary", input: input(health: true))
        XCTAssertFalse(health.success)
        XCTAssertEqual(health.error, HKHealthStore.isHealthDataAvailable() ? "permission_required" : "health_unavailable")
        XCTAssertFalse(service.healthAccessRequested)
        let badInterval = await service.execute(toolName: "impo_get_health_summary", input: input(["interval": .string("5m")], health: true))
        XCTAssertEqual(badInterval.error, "invalid_arguments")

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
    }

    func testHealthErrorCodesNameTheFailureWithoutData() {
        XCTAssertEqual(DeviceDataService.healthErrorCode(NSError(domain: HKErrorDomain, code: HKError.Code.errorDatabaseInaccessible.rawValue)), "health_locked")
        XCTAssertEqual(DeviceDataService.healthErrorCode(NSError(domain: HKErrorDomain, code: HKError.Code.errorAuthorizationNotDetermined.rawValue)), "permission_required")
        XCTAssertEqual(DeviceDataService.healthErrorCode(NSError(domain: HKErrorDomain, code: HKError.Code.errorInvalidArgument.rawValue)), "health_query_invalid")
        XCTAssertEqual(DeviceDataService.healthErrorCode(NSError(domain: HKErrorDomain, code: 999)), "health_error_999")
        let foreign = DeviceDataService.healthErrorCode(NSError(domain: "com.apple.Foo/Bar", code: 7, userInfo: [NSLocalizedDescriptionKey: "/private/var/mobile/Library/Health/healthdb.sqlite"]))
        XCTAssertEqual(foreign, "device_data_unavailable_com_apple_Foo_Bar_7")
        XCTAssertFalse(foreign.contains("healthdb"))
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
