import Foundation
import EventKit
import Contacts
import InstantClient

/// Apple Reminders (read and create on request) and Apple Contacts (read-only search).
/// Inputs are validated again on the device; results carry provenance and truncation.
@MainActor
struct DeviceRemindersContacts {
    enum Failure: Error { case invalid(String), permissionRequired, listNotFound }

    let eventStore: EKEventStore
    nonisolated static let contactLimit = 50
    nonisolated static let labeledLimit = 10
    nonisolated static let addressLimit = 5

    static var canUseReminders: Bool { EKEventStore.authorizationStatus(for: .reminder) == .fullAccess }
    static var canReadContacts: Bool {
        let status = CNContactStore.authorizationStatus(for: .contacts)
        return status == .authorized || status == .limited
    }

    // MARK: Reminders

    func listReminders(_ input: JSONValue) async throws -> JSONValue {
        guard case .object(let fields) = input else { throw Failure.invalid("invalid_arguments") }
        guard Set(fields.keys).isSubset(of: ["status", "limit", "due_start", "due_end", "time_zone", "list", "query"]) else { throw Failure.invalid("invalid_arguments") }
        guard let status = fields["status"]?.string, ["incomplete", "completed", "all"].contains(status) else { throw Failure.invalid("invalid_arguments") }
        let limit = try Self.integer(fields["limit"], in: 1...100)
        let range = try Self.dueRange(fields)
        let listName = try fields["list"].map { try Self.text($0, maximum: 150) }
        let query = try fields["query"].map { try Self.text($0, maximum: 100).trimmingCharacters(in: .whitespacesAndNewlines) }
        guard Self.canUseReminders else { throw Failure.permissionRequired }
        let zone = range?.zone ?? TimeZone.current

        let lists = eventStore.calendars(for: .reminder)
        let defaultList = eventStore.defaultCalendarForNewReminders()
        var scope: [EKCalendar]?
        if let listName {
            guard let list = lists.first(where: { $0.title.localizedCaseInsensitiveCompare(listName) == .orderedSame }) else { throw Failure.listNotFound }
            scope = [list]
        }
        let predicate = status == "incomplete"
            ? eventStore.predicateForIncompleteReminders(withDueDateStarting: range?.start, ending: range?.end, calendars: scope)
            : eventStore.predicateForReminders(in: scope)
        // EventKit hands results back on its own queue; they are only read on the main actor afterwards.
        struct Fetched: @unchecked Sendable { let reminders: [EKReminder] }
        let fetched = await withCheckedContinuation { (continuation: CheckedContinuation<Fetched, Never>) in
            eventStore.fetchReminders(matching: predicate) { continuation.resume(returning: Fetched(reminders: $0 ?? [])) }
        }.reminders
        try Task.checkCancellation()
        guard Self.canUseReminders else { throw Failure.permissionRequired }
        let matching = fetched.filter { reminder in
            if status == "completed" && !reminder.isCompleted { return false }
            if let query, !query.isEmpty, !(reminder.title ?? "").localizedCaseInsensitiveContains(query), !(reminder.notes ?? "").localizedCaseInsensitiveContains(query) { return false }
            guard let range else { return true }
            guard let due = reminder.dueDateComponents?.date else { return false }
            return due >= range.start && due < range.end
        }.sorted { first, second in
            switch (first.dueDateComponents?.date, second.dueDateComponents?.date) {
            case let (a?, b?) where a != b: return a < b
            case (_?, nil): return true
            case (nil, _?): return false
            default: return first.calendarItemIdentifier < second.calendarItemIdentifier
            }
        }
        let returned = matching.prefix(limit)
        let textTruncated = returned.contains { ($0.title?.count ?? 0) > 300 || ($0.notes?.count ?? 0) > 2000 || $0.calendar.title.count > 150 || ($0.alarms?.count ?? 0) > 10 }
        var output = envelope(source: "ios.eventkit.reminders", truncated: matching.count > limit || textTruncated || lists.count > 50, zone: zone)
        if let range { output["due_range"] = .object(["start": .string(DeviceDataInput.timestamp(range.start, in: zone)), "end": .string(DeviceDataInput.timestamp(range.end, in: zone)), "interval": .string("[start,end)"), "timezone": .string(zone.identifier)]) }
        output["lists"] = .array(lists.sorted { $0.title < $1.title }.prefix(50).map { list in
            .object(["name": Self.bounded(list.title, 150), "source": Self.bounded(list.source?.title, 150),
                     "is_default": .bool(list.calendarIdentifier == defaultList?.calendarIdentifier), "allows_modifications": .bool(list.allowsContentModifications)])
        })
        output["reminders"] = .array(returned.map { reminderJSON($0, zone: zone) })
        output["returned_count"] = .number(Double(returned.count))
        return .object(output)
    }

    func createReminder(_ input: JSONValue) throws -> JSONValue {
        guard case .object(let fields) = input else { throw Failure.invalid("invalid_arguments") }
        guard Set(fields.keys).isSubset(of: ["title", "notes", "due", "time_zone", "list"]) else { throw Failure.invalid("invalid_arguments") }
        let title = try Self.text(fields["title"], maximum: 300)
        let notes = try fields["notes"].map { try Self.text($0, maximum: 2000) }
        let listName = try fields["list"].map { try Self.text($0, maximum: 150) }
        guard (fields["due"] == nil) == (fields["time_zone"] == nil) else { throw Failure.invalid("invalid_arguments") }
        guard Self.canUseReminders else { throw Failure.permissionRequired }

        let reminder = EKReminder(eventStore: eventStore)
        reminder.title = title
        reminder.notes = notes
        if let listName {
            guard let list = eventStore.calendars(for: .reminder).first(where: { $0.title.localizedCaseInsensitiveCompare(listName) == .orderedSame && $0.allowsContentModifications })
            else { throw Failure.listNotFound }
            reminder.calendar = list
        } else {
            guard let list = eventStore.defaultCalendarForNewReminders() else { throw Failure.listNotFound }
            reminder.calendar = list
        }
        var zone = TimeZone.current
        if let rawDue = fields["due"]?.string, let rawZone = fields["time_zone"]?.string {
            guard let due = Self.date(rawDue), let requested = Self.zone(rawZone) else { throw Failure.invalid("invalid_date_range") }
            zone = requested
            var calendar = Calendar(identifier: .gregorian)
            calendar.timeZone = zone
            var components = calendar.dateComponents([.year, .month, .day, .hour, .minute], from: due)
            components.timeZone = zone
            reminder.dueDateComponents = components
            reminder.addAlarm(EKAlarm(absoluteDate: due))
        }
        try eventStore.save(reminder, commit: true)
        var output = envelope(source: "ios.eventkit.reminders", truncated: false, zone: zone)
        output["created"] = reminderJSON(reminder, zone: zone)
        return .object(output)
    }

    private func reminderJSON(_ reminder: EKReminder, zone: TimeZone) -> JSONValue {
        let due = reminder.dueDateComponents
        let start = reminder.startDateComponents
        let stamp = { (date: Date?) -> JSONValue in date.map { .string(DeviceDataInput.timestamp($0, in: zone)) } ?? .null }
        return .object([
            "id": Self.bounded(reminder.calendarItemIdentifier, 512),
            "title": Self.bounded(reminder.title, 300),
            "notes": Self.bounded(reminder.notes, 2000),
            "start": stamp(start?.date),
            "start_all_day": start.map { .bool($0.hour == nil) } ?? .null,
            "due": stamp(due?.date),
            "due_all_day": due.map { .bool($0.hour == nil) } ?? .null,
            "completed": .bool(reminder.isCompleted),
            "completed_at": stamp(reminder.completionDate),
            "priority": .number(Double(reminder.priority)),
            "priority_label": .string(Self.priorityLabel(reminder.priority)),
            "list": Self.bounded(reminder.calendar?.title, 150),
            "url": Self.bounded(reminder.url?.absoluteString, 2000),
            "has_recurrence": .bool(reminder.hasRecurrenceRules),
            "recurrence": reminder.recurrenceRules?.first.map { .string(DeviceDataService.recurrenceText($0, zone: zone)) } ?? .null,
            "alarms": .array((reminder.alarms ?? []).prefix(10).map { Self.alarmJSON($0, zone: zone) }),
            "created_at": stamp(reminder.creationDate),
            "last_modified_at": stamp(reminder.lastModifiedDate),
        ])
    }

    static func priorityLabel(_ priority: Int) -> String {
        switch priority {
        case 0: "none"
        case 1...4: "high"
        case 5: "medium"
        default: "low"
        }
    }

    private static func alarmJSON(_ alarm: EKAlarm, zone: TimeZone) -> JSONValue {
        if let location = alarm.structuredLocation {
            return .object(["location": .object(["name": bounded(location.title, 150), "proximity": .string(alarm.proximity == .leave ? "leave" : "enter")])])
        }
        if let date = alarm.absoluteDate { return .object(["at": .string(DeviceDataInput.timestamp(date, in: zone))]) }
        return .object(["minutes_before": .number((-alarm.relativeOffset / 60).rounded())])
    }

    // MARK: Contacts

    func searchContacts(_ input: JSONValue) async throws -> JSONValue {
        guard case .object(let fields) = input, Set(fields.keys) == ["query", "limit"] else { throw Failure.invalid("invalid_arguments") }
        let query = try Self.text(fields["query"], maximum: 100)
        let limit = try Self.integer(fields["limit"], in: 1...Self.contactLimit)
        guard Self.canReadContacts else { throw Failure.permissionRequired }
        let (items, total, fieldsTruncated) = try await Task.detached(priority: .userInitiated) { try Self.matchingContacts(query, limit: limit) }.value
        try Task.checkCancellation()
        var output = envelope(source: "ios.contacts", truncated: total > limit || fieldsTruncated, zone: .current)
        output["contacts"] = .array(items)
        output["returned_count"] = .number(Double(items.count))
        output["notes_included"] = .bool(false)
        output["text_fields_truncated"] = .bool(fieldsTruncated)
        return .object(output)
    }

    /// Runs off the main actor; only Sendable JSON leaves it. Returns the JSON and whether a list was cut.
    nonisolated private static func contactJSON(_ contact: CNContact) -> (JSONValue, Bool) {
        var cut = false
        func capped<T>(_ values: [T], _ limit: Int) -> ArraySlice<T> {
            if values.count > limit { cut = true }
            return values.prefix(limit)
        }
        let optional = { (value: String, maximum: Int) -> JSONValue in value.isEmpty ? .null : bounded(value, maximum) }
        let json = JSONValue.object([
            "id": bounded(contact.identifier, 512),
            "name": bounded(CNContactFormatter.string(from: contact, style: .fullName) ?? contact.nickname, 200),
            "given_name": optional(contact.givenName, 100),
            "family_name": optional(contact.familyName, 100),
            "nickname": optional(contact.nickname, 100),
            "organization": optional(contact.organizationName, 150),
            "department": optional(contact.departmentName, 150),
            "job_title": optional(contact.jobTitle, 150),
            "phones": .array(capped(contact.phoneNumbers, labeledLimit).map { .object(["label": label($0.label), "number": bounded($0.value.stringValue, 64)]) }),
            "emails": .array(capped(contact.emailAddresses, labeledLimit).map { .object(["label": label($0.label), "address": bounded($0.value as String, 254)]) }),
            "postal_addresses": .array(capped(contact.postalAddresses, addressLimit).map { entry in
                .object(["label": label(entry.label), "street": optional(entry.value.street, 300), "city": optional(entry.value.city, 150),
                         "state": optional(entry.value.state, 150), "postal_code": optional(entry.value.postalCode, 50), "country": optional(entry.value.country, 150)])
            }),
            "urls": .array(capped(contact.urlAddresses, addressLimit).map { .object(["label": label($0.label), "url": bounded($0.value as String, 2000)]) }),
            "social_profiles": .array(capped(contact.socialProfiles, addressLimit).map { entry in
                .object(["service": optional(entry.value.service, 50), "username": optional(entry.value.username, 150), "url": optional(entry.value.urlString, 2000)])
            }),
            "instant_messages": .array(capped(contact.instantMessageAddresses, addressLimit).map { entry in
                .object(["service": optional(entry.value.service, 50), "username": optional(entry.value.username, 150)])
            }),
            "dates": .array(capped(contact.dates, addressLimit).map { entry in
                .object(["label": label(entry.label), "date": birthday(entry.value as DateComponents)])
            }),
            "relations": .array(capped(contact.contactRelations, labeledLimit).map { .object(["label": label($0.label), "name": bounded($0.value.name, 200)]) }),
            "birthday": contact.birthday.map(birthday) ?? .null,
        ])
        return (json, cut)
    }

    nonisolated private static func matchingContacts(_ query: String, limit: Int) throws -> ([JSONValue], Int, Bool) {
        let keys: [CNKeyDescriptor] = [
            CNContactFormatter.descriptorForRequiredKeys(for: .fullName),
            CNContactGivenNameKey as CNKeyDescriptor, CNContactFamilyNameKey as CNKeyDescriptor,
            CNContactNicknameKey as CNKeyDescriptor, CNContactOrganizationNameKey as CNKeyDescriptor,
            CNContactDepartmentNameKey as CNKeyDescriptor, CNContactJobTitleKey as CNKeyDescriptor,
            CNContactPhoneNumbersKey as CNKeyDescriptor, CNContactEmailAddressesKey as CNKeyDescriptor,
            CNContactPostalAddressesKey as CNKeyDescriptor, CNContactUrlAddressesKey as CNKeyDescriptor,
            CNContactSocialProfilesKey as CNKeyDescriptor, CNContactInstantMessageAddressesKey as CNKeyDescriptor,
            CNContactDatesKey as CNKeyDescriptor, CNContactRelationsKey as CNKeyDescriptor, CNContactBirthdayKey as CNKeyDescriptor,
        ]
        let needle = query.trimmingCharacters(in: .whitespacesAndNewlines)
        let digits = needle.filter(\.isNumber)
        var found: [CNContact] = []
        let request = CNContactFetchRequest(keysToFetch: keys)
        request.sortOrder = .userDefault
        try CNContactStore().enumerateContacts(with: request) { contact, stop in
            let name = [contact.givenName, contact.middleName, contact.familyName, contact.nickname].joined(separator: " ")
            let hit = name.localizedCaseInsensitiveContains(needle)
                || contact.organizationName.localizedCaseInsensitiveContains(needle)
                || contact.departmentName.localizedCaseInsensitiveContains(needle)
                || contact.jobTitle.localizedCaseInsensitiveContains(needle)
                || contact.emailAddresses.contains { ($0.value as String).localizedCaseInsensitiveContains(needle) }
                || (digits.count >= 4 && contact.phoneNumbers.contains { $0.value.stringValue.filter(\.isNumber).contains(digits) })
            if hit { found.append(contact) }
            if found.count > 200 { stop.pointee = true }
        }
        var cut = false
        let items = found.prefix(limit).map { contact -> JSONValue in
            let (json, fieldsCut) = contactJSON(contact)
            cut = cut || fieldsCut
            return json
        }
        return (items, found.count, cut)
    }

    // MARK: Helpers

    private func envelope(source: String, truncated: Bool, zone: TimeZone) -> [String: JSONValue] {
        ["source": .string(source), "observed_at": .string(DeviceDataInput.timestamp(Date(), in: zone)), "timezone": .string(zone.identifier), "truncated": .bool(truncated)]
    }

    private static func dueRange(_ fields: [String: JSONValue]) throws -> (start: Date, end: Date, zone: TimeZone)? {
        let keys = ["due_start", "due_end", "time_zone"].filter { fields[$0] != nil }
        if keys.isEmpty { return nil }
        guard keys.count == 3, let start = fields["due_start"]?.string.flatMap(date), let end = fields["due_end"]?.string.flatMap(date),
              let zone = fields["time_zone"]?.string.flatMap(zone), start < end, end.timeIntervalSince(start) <= 366 * 86_400
        else { throw Failure.invalid("invalid_date_range") }
        return (start, end, zone)
    }

    private static func date(_ raw: String) -> Date? {
        guard raw.count <= 40 else { return nil }
        let formatter = ISO8601DateFormatter()
        formatter.formatOptions = raw.contains(".") ? [.withInternetDateTime, .withFractionalSeconds] : [.withInternetDateTime]
        return formatter.date(from: raw)
    }

    private static func zone(_ raw: String) -> TimeZone? {
        guard raw.count <= 100, TimeZone.knownTimeZoneIdentifiers.contains(raw) || ["UTC", "GMT"].contains(raw) else { return nil }
        return TimeZone(identifier: raw)
    }

    private static func integer(_ value: JSONValue?, in range: ClosedRange<Int>) throws -> Int {
        guard case .number(let number)? = value, number.isFinite, number.rounded(.towardZero) == number, range.contains(Int(number)) else { throw Failure.invalid("invalid_limit") }
        return Int(number)
    }

    private static func text(_ value: JSONValue?, maximum: Int) throws -> String {
        guard let raw = value?.string, !raw.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty, raw.count <= maximum, !raw.contains("\0") else { throw Failure.invalid("invalid_arguments") }
        return raw
    }

    nonisolated private static func bounded(_ value: String?, _ maximum: Int) -> JSONValue {
        value.map { .string(String($0.replacingOccurrences(of: "\0", with: "").prefix(maximum))) } ?? .null
    }

    nonisolated private static func label(_ raw: String?) -> JSONValue {
        guard let raw else { return .null }
        return bounded(CNLabeledValue<NSString>.localizedString(forLabel: raw), 50)
    }

    nonisolated private static func birthday(_ components: DateComponents) -> JSONValue {
        guard let month = components.month, let day = components.day else { return .null }
        if let year = components.year { return .string(String(format: "%04d-%02d-%02d", year, month, day)) }
        return .string(String(format: "--%02d-%02d", month, day))
    }
}
