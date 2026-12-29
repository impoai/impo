import Foundation

public struct TaskSchedule: Codable, Equatable, Sendable {
    public var frequency: String
    public var timeZone: String
    public var runAt: String?
    public var time: String?
    public var weekdays: [Int]
    public init(frequency: String = "daily", timeZone: String = TimeZone.current.identifier, runAt: String? = nil, time: String? = "09:00", weekdays: [Int] = []) {
        self.frequency = frequency; self.timeZone = timeZone; self.runAt = runAt; self.time = time; self.weekdays = weekdays
    }
    var json: JSONValue { .object(["frequency": .string(frequency), "timeZone": .string(timeZone), "runAt": runAt.map(JSONValue.string) ?? .null,
                                  "time": time.map(JSONValue.string) ?? .null, "weekdays": .array(weekdays.sorted().map { .number(Double($0)) })]) }
}
/// `run` starts a Task that carries out the goal; `notify` is a reminder whose push shows the title and goal.
public enum ScheduledTaskAction: String, Codable, Equatable, Sendable { case run, notify }
public struct ScheduledTaskInput: Equatable, Sendable {
    public var title: String
    public var goal: String
    public var action: ScheduledTaskAction
    public var schedule: TaskSchedule
    public var enabled: Bool
    public init(title: String, goal: String, action: ScheduledTaskAction = .run, schedule: TaskSchedule, enabled: Bool = true) {
        self.title = title; self.goal = goal; self.action = action; self.schedule = schedule; self.enabled = enabled
    }
    var fields: [String: JSONValue] {
        ["title": .string(title), "goal": .string(goal), "action": .string(action.rawValue), "schedule": schedule.json, "enabled": .bool(enabled)]
    }
}
public struct ScheduledTask: Codable, Equatable, Sendable, Identifiable {
    public let id: String
    public var title: String
    public var goal: String
    public var action: ScheduledTaskAction
    public var schedule: TaskSchedule
    public var enabled: Bool
    public let revision: String
    public let nextRunAt: String?
    public var missedAt: String? = nil
    public let createdAt: String
    public let updatedAt: String
    /// Who created the Trigger in a Family (contracts/family.md, Authorship); absent in Personal.
    public var author: FamilyAuthor? = nil
    public var input: ScheduledTaskInput { .init(title: title, goal: goal, action: action, schedule: schedule, enabled: enabled) }
    enum CodingKeys: String, CodingKey { case id, title, goal, action, schedule, enabled, revision, nextRunAt, missedAt, createdAt, updatedAt, author }
    public init(from decoder: any Decoder) throws {
        let values = try decoder.container(keyedBy: CodingKeys.self)
        id = try values.decode(String.self, forKey: .id); title = try values.decode(String.self, forKey: .title)
        goal = try values.decode(String.self, forKey: .goal)
        // A plan from a server before reminders carries no action; every such plan runs a Task.
        action = try values.decodeIfPresent(ScheduledTaskAction.self, forKey: .action) ?? .run
        schedule = try values.decode(TaskSchedule.self, forKey: .schedule); enabled = try values.decode(Bool.self, forKey: .enabled)
        revision = try values.decode(String.self, forKey: .revision); nextRunAt = try values.decodeIfPresent(String.self, forKey: .nextRunAt)
        createdAt = try values.decode(String.self, forKey: .createdAt); updatedAt = try values.decode(String.self, forKey: .updatedAt)
        author = try? values.decodeIfPresent(FamilyAuthor.self, forKey: .author)
        missedAt = try values.decodeIfPresent(String.self, forKey: .missedAt)
    }
}
/// `taskId` is null for an overlap skip, a missed run and a reminder, whose status is `notified`.
public struct ScheduledTaskRun: Codable, Equatable, Sendable, Identifiable {
    public let id: String
    public let taskId: String?
    public let scheduledAt: String
    public let createdAt: String
    public let status: String
    public var notified: Bool { status == "notified" }
}
public struct ScheduledTaskRunPage: Codable, Sendable { public let runs: [ScheduledTaskRun]; public let nextCursor: String? }
public extension InstantClient {
    func scheduledTasks() async throws -> [ScheduledTask] {
        struct Page: Decodable { let schedules: [ScheduledTask] }
        let page: Page = try await send("GET", ["scheduled-tasks"]); return page.schedules
    }
    func scheduledTask(_ id: String) async throws -> ScheduledTask { try await send("GET", ["scheduled-tasks", id]) }
    func createScheduledTask(_ value: ScheduledTaskInput, clientRequestId: String) async throws -> ScheduledTask {
        var body = value.fields; body["clientRequestId"] = .string(clientRequestId)
        return try await send("POST", ["scheduled-tasks"], body: .object(body))
    }
    func updateScheduledTask(_ id: String, revision: String, value: ScheduledTaskInput) async throws -> ScheduledTask {
        var body = value.fields; body["revision"] = .string(revision)
        return try await send("PUT", ["scheduled-tasks", id], body: .object(body))
    }
    func deleteScheduledTask(_ id: String, revision: String) async throws {
        struct Receipt: Decodable { let deleted: Bool }
        let _: Receipt = try await send("DELETE", ["scheduled-tasks", id], body: .object(["revision": .string(revision)]))
    }
    func scheduledTaskRuns(_ id: String, before: String? = nil) async throws -> ScheduledTaskRunPage {
        try await send("GET", ["scheduled-tasks", id, "runs"], query: before.map { [URLQueryItem(name: "before", value: $0)] } ?? [])
    }
}
