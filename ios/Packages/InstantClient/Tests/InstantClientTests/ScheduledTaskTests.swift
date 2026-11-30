import Foundation
import XCTest
@testable import InstantClient

final class ScheduledTaskTests: XCTestCase {
    func testScheduleWireFieldsAndBackwardCompatibleNotificationPreference() throws {
        let daily = ScheduledTaskInput(title: "News", goal: "Research news", schedule: .init(timeZone: "UTC"))
        let body = try JSONSerialization.jsonObject(with: JSONEncoder().encode(JSONValue.object(daily.fields))) as! [String: Any]
        let schedule = body["schedule"] as! [String: Any]
        XCTAssertTrue(schedule["runAt"] is NSNull)
        XCTAssertEqual(schedule["time"] as? String, "09:00")
        XCTAssertEqual(schedule["weekdays"] as? [Int], [])
        let legacy = try JSONDecoder().decode(NotificationPreferences.self, from: Data(#"{"chat":true,"tasks":false,"brief":true}"#.utf8))
        XCTAssertTrue(legacy.scheduledTasks); XCTAssertFalse(legacy.tasks)
        var preferences = legacy; preferences[.scheduledTasks] = false
        XCTAssertFalse(preferences.scheduledTasks); XCTAssertTrue(preferences.chat)
        let id = UUID().uuidString
        let route = try XCTUnwrap(PushRoute(data: ["version": "1", "category": "scheduledTasks", "eventId": id, "registrationId": id, "targetId": id, "expiresAt": "2027-01-01T00:00:00.000Z"]))
        XCTAssertEqual(route.category, .scheduledTasks)
    }

    func testReminderActionWireFieldsAndDecoding() throws {
        let reminder = ScheduledTaskInput(title: "Stretch", goal: "Stand up and stretch", action: .notify, schedule: .init(timeZone: "UTC"))
        let body = try JSONSerialization.jsonObject(with: JSONEncoder().encode(JSONValue.object(reminder.fields))) as! [String: Any]
        XCTAssertEqual(body["action"] as? String, "notify")
        let run = ScheduledTaskInput(title: "News", goal: "Research news", schedule: .init(timeZone: "UTC"))
        XCTAssertEqual(run.fields["action"], .string("run"))

        let plan = #"{"id":"p1","title":"Stretch","goal":"Stand up","action":"notify","schedule":{"frequency":"daily","timeZone":"UTC","runAt":null,"time":"09:00","weekdays":[]},"enabled":true,"revision":"r1","nextRunAt":null,"createdAt":"2026-10-26T00:00:00.000Z","updatedAt":"2026-10-26T00:00:00.000Z"}"#
        let decoded = try JSONDecoder().decode(ScheduledTask.self, from: Data(plan.utf8))
        XCTAssertEqual(decoded.action, .notify); XCTAssertEqual(decoded.input.action, .notify); XCTAssertNil(decoded.nextRunAt)
        let older = try JSONDecoder().decode(ScheduledTask.self, from: Data(plan.replacingOccurrences(of: #""action":"notify","#, with: "").utf8))
        XCTAssertEqual(older.action, .run)

        let history = try JSONDecoder().decode(ScheduledTaskRunPage.self, from: Data(#"{"runs":[{"id":"h1","taskId":null,"scheduledAt":"2026-10-26T09:00:00.000Z","createdAt":"2026-10-26T09:00:01.000Z","status":"notified"}],"nextCursor":null}"#.utf8))
        XCTAssertTrue(history.runs[0].notified); XCTAssertNil(history.runs[0].taskId)

        let preferences = try JSONDecoder().decode(NotificationPreferences.self, from: Data(#"{"chat":true,"tasks":true,"brief":true,"scheduledTasks":true,"reminders":false}"#.utf8))
        XCTAssertFalse(preferences[.reminders]); XCTAssertTrue(preferences.scheduledTasks)
        XCTAssertTrue(try JSONDecoder().decode(NotificationPreferences.self, from: Data(#"{"chat":true,"tasks":true,"brief":true}"#.utf8)).reminders)
        let id = UUID().uuidString
        let route = try XCTUnwrap(PushRoute(data: ["version": "1", "category": "reminders", "eventId": id, "registrationId": id, "targetId": id, "expiresAt": "2027-01-01T00:00:00.000Z"]))
        XCTAssertEqual(route.category, .reminders)
    }
}
