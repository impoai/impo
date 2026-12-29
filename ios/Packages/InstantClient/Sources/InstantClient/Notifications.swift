import Foundation

public enum NotificationCategory: String, Codable, Sendable, CaseIterable {
    case chat, tasks, brief, scheduledTasks, reminders, gadgets, family
    /// Reminders were asked for at that time, and sharing and Family alerts come from another person
    /// (contracts/gadget-sharing.md, contracts/family.md), so these show while Impo is open too.
    public var showsInForeground: Bool { self == .reminders || self == .gadgets || self == .family }
    /// An alert about one session: a Main Chat, a Task conversation or a Trigger run's conversation.
    public var isSession: Bool { self == .chat || self == .tasks || self == .scheduledTasks }
}
public struct NotificationPreferences: Codable, Equatable, Sendable {
    public var chat: Bool
    public var tasks: Bool
    public var brief: Bool
    public var scheduledTasks: Bool
    public var reminders: Bool
    public var gadgets: Bool
    public var family: Bool
    public init(chat: Bool = true, tasks: Bool = true, brief: Bool = true, scheduledTasks: Bool = true, reminders: Bool = true, gadgets: Bool = true, family: Bool = true) {
        self.chat = chat; self.tasks = tasks; self.brief = brief; self.scheduledTasks = scheduledTasks; self.reminders = reminders; self.gadgets = gadgets; self.family = family
    }
    enum CodingKeys: String, CodingKey { case chat, tasks, brief, scheduledTasks, reminders, gadgets, family }
    public init(from decoder: any Decoder) throws {
        let values = try decoder.container(keyedBy: CodingKeys.self)
        chat = try values.decode(Bool.self, forKey: .chat); tasks = try values.decode(Bool.self, forKey: .tasks); brief = try values.decode(Bool.self, forKey: .brief)
        scheduledTasks = try values.decodeIfPresent(Bool.self, forKey: .scheduledTasks) ?? true
        reminders = try values.decodeIfPresent(Bool.self, forKey: .reminders) ?? true
        gadgets = try values.decodeIfPresent(Bool.self, forKey: .gadgets) ?? true
        family = try values.decodeIfPresent(Bool.self, forKey: .family) ?? true
    }
    public subscript(_ category: NotificationCategory) -> Bool {
        get { switch category { case .chat: chat; case .tasks: tasks; case .scheduledTasks: scheduledTasks; case .reminders: reminders; case .brief: brief; case .gadgets: gadgets; case .family: family } }
        set { switch category { case .chat: chat = newValue; case .tasks: tasks = newValue; case .scheduledTasks: scheduledTasks = newValue; case .reminders: reminders = newValue; case .brief: brief = newValue; case .gadgets: gadgets = newValue; case .family: family = newValue } }
    }
}
public struct PushRegistrationReceipt: Decodable, Sendable { public let registrationId: String }
public struct PushRoute: Codable, Equatable, Sendable, Identifiable {
    public let eventId: String
    public let registrationId: String
    public let category: NotificationCategory
    public let targetId: String
    public let expiresAt: String
    /// The owner whose content the alert shows (contracts/family.md, Notifications); nil from an older server.
    public let ownerId: String?
    /// The conversation a session alert (`chat`, `tasks`, `scheduledTasks`) is about; its notification thread.
    public let sessionId: String?
    public var id: String { eventId }
    public init?(data: [String: String]) {
        guard data["version"] == "1", let event = data["eventId"], UUID(uuidString: event) != nil,
              let registration = data["registrationId"], UUID(uuidString: registration) != nil,
              let target = data["targetId"], UUID(uuidString: target) != nil,
              let category = NotificationCategory(rawValue: data["category"] ?? ""), let expires = data["expiresAt"] else { return nil }
        eventId = event; registrationId = registration; targetId = target; self.category = category; expiresAt = expires
        ownerId = data["ownerId"].flatMap { UUID(uuidString: $0) != nil ? $0 : nil }
        sessionId = data["sessionId"].flatMap { UUID(uuidString: $0) != nil ? $0 : nil }
    }
    public func isCurrent(registration: String?, now: Date = Date()) -> Bool {
        let parser = ISO8601DateFormatter(); parser.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        return registrationId.lowercased() == registration?.lowercased() && (parser.date(from: expiresAt) ?? .distantPast) > now
    }
}
/// A background push that removes a session's delivered notifications: the person read it on another device
/// (contracts/notifications.md, Clear on read). Its custom keys are `{version, type: "clear", sessionId,
/// registrationId}`.
public struct PushClear: Equatable, Sendable {
    public let sessionId: String
    public init?(data: [AnyHashable: Any]) {
        guard data["type"] as? String == "clear", let session = data["sessionId"] as? String, !session.isEmpty else { return nil }
        sessionId = session
    }
}

/// A notification in Notification Center, as the clear rules see it.
public struct DeliveredAlert: Equatable, Sendable {
    public let identifier: String
    /// The session it belongs to; nil for an alert that is not about a session (Today, reminders, sharing, Rewind).
    public let sessionId: String?
    public init(identifier: String, sessionId: String?) { self.identifier = identifier; self.sessionId = sessionId }
    /// Only an alert whose `category` is a session alert's belongs to a session: the one its data names, else its
    /// thread. Every other notification (another category's thread is `impo-<category>`, a local alert has no
    /// category) belongs to none and is never cleared by a read.
    public init(identifier: String, threadIdentifier: String, data: [AnyHashable: Any]) {
        self.identifier = identifier
        let category = (data["category"] as? String).flatMap(NotificationCategory.init(rawValue:))
        let named = (data["sessionId"] as? String ?? "").trimmingCharacters(in: .whitespaces)
        let session = named.isEmpty ? threadIdentifier.trimmingCharacters(in: .whitespaces) : named
        sessionId = category?.isSession == true && !session.isEmpty ? session : nil
    }
}

/// Which delivered notifications leave Notification Center (contracts/notifications.md, Clear on read).
public enum NotificationClearRules {
    /// A `clear` for `sessionId`: every delivered notification of that session.
    public static func identifiers(clearing sessionId: String, in delivered: [DeliveredAlert]) -> [String] {
        let session = sessionId.lowercased()
        return delivered.filter { $0.sessionId?.lowercased() == session }.map(\.identifier)
    }

    /// After a read of the read state: the notifications of sessions that are already read. A session is read when
    /// the answer does not list it (a listed session holds unread items). Alerts that are not about a session stay.
    public static func identifiers(read sessions: [SessionReadState], in delivered: [DeliveredAlert]) -> [String] {
        let waiting = Set(sessions.filter(\.unread).map { $0.sessionId.lowercased() })
        return delivered.filter { alert in alert.sessionId.map { !waiting.contains($0.lowercased()) } ?? false }.map(\.identifier)
    }
}

public extension InstantClient {
    func notificationPreferences() async throws -> NotificationPreferences { try await send("GET", ["notifications", "settings"]) }
    func updateNotificationPreference(_ category: NotificationCategory, enabled: Bool) async throws -> NotificationPreferences {
        try await send("PATCH", ["notifications", "settings"], body: .object([category.rawValue: .bool(enabled)]))
    }
    func registerPush(installationId: String, installationSecret: String, revision: Int, registrationId: String, token: String?, enabled: Bool,
                      language: String = InterfaceLanguage.current) async throws -> PushRegistrationReceipt {
        try await send("PUT", ["notifications", "installations", installationId], body: .object([
            "installationSecret": .string(installationSecret), "revision": .number(Double(revision)), "registrationId": .string(registrationId),
            "platform": .string("ios"), "token": token.map(JSONValue.string) ?? .null, "enabled": .bool(enabled),
            "language": .string(InterfaceLanguage.match([language])),
        ]))
    }
    func revokePush(installationId: String, installationSecret: String, revision: Int, registrationId: String) async throws {
        struct Receipt: Decodable { let revoked: Bool }
        let _: Receipt = try await send("DELETE", ["notifications", "installations", installationId], body: .object([
            "installationSecret": .string(installationSecret), "revision": .number(Double(revision)), "registrationId": .string(registrationId),
        ]))
    }
}
