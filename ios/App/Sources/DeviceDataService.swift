import Foundation
import Observation
import EventKit
import Contacts
@preconcurrency import CoreLocation
import InstantClient

/// Read-only device tools. Permission requests run only from an explicit UI action.
@MainActor @Observable
final class DeviceDataService {
    private(set) var calendarStatus = String(localized: "Not connected")
    private(set) var isRequestingCalendarAccess = false
    private(set) var remindersStatus = String(localized: "Not connected")
    private(set) var contactsStatus = String(localized: "Not connected")
    private(set) var isRequestingRemindersAccess = false
    private(set) var isRequestingContactsAccess = false

    @ObservationIgnored private let eventStore = EKEventStore()

    var canReadCalendar: Bool { EKEventStore.authorizationStatus(for: .event) == .fullAccess }
    var canUseReminders: Bool { DeviceRemindersContacts.canUseReminders }
    var canReadContacts: Bool { DeviceRemindersContacts.canReadContacts }

    init() {
        refreshAuthorizationStatus()
    }

    /// Refresh after returning from iOS Settings.
    func refreshAuthorizationStatus() {
        switch EKEventStore.authorizationStatus(for: .event) {
        case .fullAccess: calendarStatus = String(localized: "Connected · read-only in Impo")
        case .denied: calendarStatus = String(localized: "Access denied · review in Settings")
        case .restricted: calendarStatus = String(localized: "Access restricted by iOS")
        case .writeOnly: calendarStatus = String(localized: "Full access required to read events")
        case .notDetermined: calendarStatus = String(localized: "Not connected")
        @unknown default: calendarStatus = String(localized: "Calendar permission unknown")
        }
        switch EKEventStore.authorizationStatus(for: .reminder) {
        case .fullAccess: remindersStatus = String(localized: "Connected · reads, and adds only when you ask")
        case .denied: remindersStatus = String(localized: "Access denied · review in Settings")
        case .restricted: remindersStatus = String(localized: "Access restricted by iOS")
        case .writeOnly: remindersStatus = String(localized: "Full access required to read reminders")
        case .notDetermined: remindersStatus = String(localized: "Not connected")
        @unknown default: remindersStatus = String(localized: "Reminders permission unknown")
        }
        switch CNContactStore.authorizationStatus(for: .contacts) {
        case .authorized: contactsStatus = String(localized: "Connected · read-only in Impo")
        case .limited: contactsStatus = String(localized: "Connected to the contacts you selected · read-only")
        case .denied: contactsStatus = String(localized: "Access denied · review in Settings")
        case .restricted: contactsStatus = String(localized: "Access restricted by iOS")
        case .notDetermined: contactsStatus = String(localized: "Not connected")
        @unknown default: contactsStatus = String(localized: "Contacts permission unknown")
        }
    }

    func requestCalendarAccess() async {
        guard !isRequestingCalendarAccess else { return }
        isRequestingCalendarAccess = true
        defer { isRequestingCalendarAccess = false }
        do {
            _ = try await eventStore.requestFullAccessToEvents()
            refreshAuthorizationStatus()
        } catch { calendarStatus = String(localized: "Couldn't request Calendar access · try again") }
    }

    func requestRemindersAccess() async {
        guard !isRequestingRemindersAccess else { return }
        isRequestingRemindersAccess = true
        defer { isRequestingRemindersAccess = false }
        do {
            _ = try await eventStore.requestFullAccessToReminders()
            refreshAuthorizationStatus()
        } catch { remindersStatus = String(localized: "Couldn't request Reminders access · try again") }
    }

    func requestContactsAccess() async {
        guard !isRequestingContactsAccess else { return }
        isRequestingContactsAccess = true
        defer { isRequestingContactsAccess = false }
        do {
            _ = try await CNContactStore().requestAccess(for: .contacts)
            refreshAuthorizationStatus()
        } catch { refreshAuthorizationStatus() }
    }

    func execute(toolName: String, input: JSONValue) async -> DeviceToolExecutionResult {
        do {
            try Task.checkCancellation()
            switch toolName {
            case "impo_list_calendar_events":
                let arguments = try DeviceDataInput(input)
                refreshAuthorizationStatus()
                guard canReadCalendar else { return failure("permission_required") }
                return DeviceToolExecutionResult(success: true, output: try DeviceDataOutputBudget.bound(calendarEvents(arguments)))
            case "impo_list_reminders":
                return DeviceToolExecutionResult(success: true, output: try DeviceDataOutputBudget.bound(await DeviceRemindersContacts(eventStore: eventStore).listReminders(input)))
            case "impo_create_reminder":
                return DeviceToolExecutionResult(success: true, output: try DeviceRemindersContacts(eventStore: eventStore).createReminder(input))
            case "impo_search_contacts":
                return DeviceToolExecutionResult(success: true, output: try DeviceDataOutputBudget.bound(await DeviceRemindersContacts(eventStore: eventStore).searchContacts(input)))
            case "impo_get_current_location":
                guard case .object(let arguments) = input, arguments.isEmpty else { return failure("invalid_input") }
                return DeviceToolExecutionResult(success: true, output: try await CurrentLocationReader().read())
            default: return failure("unsupported_tool")
            }
        } catch let invalid as DeviceDataInput.Invalid { return failure(invalid.code) }
        catch DeviceRemindersContacts.Failure.invalid(let code) { return failure(code) }
        catch DeviceRemindersContacts.Failure.permissionRequired { return failure("permission_required") }
        catch DeviceRemindersContacts.Failure.listNotFound { return failure("reminder_list_not_found") }
        catch DeviceDataOutputBudget.Failure.tooLarge { return failure("result_too_large") }
        catch NativeReadError.permissionRevoked { return failure("permission_required") }
        catch CurrentLocationReader.Failure.permissionRequired { return failure("permission_required") }
        catch CurrentLocationReader.Failure.unavailable { return failure("location_unavailable") }
        catch is CancellationError { return failure("cancelled") }
        catch { return failure(Self.errorCode(error)) }
    }

    /// A short, data-free code: domain and code, never the localized description, which can carry database paths.
    nonisolated static func errorCode(_ error: any Error) -> String {
        let nsError = error as NSError
        let domain = nsError.domain.replacingOccurrences(of: #"[^A-Za-z0-9]"#, with: "_", options: .regularExpression)
        return "device_data_unavailable_\(String(domain.prefix(40)))_\(nsError.code)"
    }

    private func failure(_ code: String) -> DeviceToolExecutionResult {
        DeviceToolExecutionResult(success: false, error: code)
    }

    private func envelope(_ input: DeviceDataInput, source: String, truncated: Bool) -> [String: JSONValue] {
        ["source": .string(source), "observed_at": .string(input.timestamp(Date())),
         "timezone": .string(input.timezone.identifier), "range": input.rangeJSON, "truncated": .bool(truncated)]
    }


    private func calendarEvents(_ input: DeviceDataInput) throws -> JSONValue {
        let predicate = eventStore.predicateForEvents(withStart: input.start, end: input.end, calendars: nil)
        let events = eventStore.events(matching: predicate).filter { event in
            guard let start = event.startDate, let end = event.endDate else { return false }
            return input.overlaps(start: start, end: end)
        }.sorted { first, second in
            if first.startDate != second.startDate { return first.startDate < second.startDate }
            return (first.eventIdentifier ?? "") < (second.eventIdentifier ?? "")
        }
        let calendars = eventStore.calendars(for: .event).sorted { $0.title < $1.title }
        try Task.checkCancellation()
        // Re-check revocation after the synchronous EventKit read.
        guard canReadCalendar else { throw NativeReadError.permissionRevoked }
        let returned = events.prefix(input.limit)
        let textTruncated = returned.contains { event in
            (event.title?.count ?? 0) > 300 || (event.location?.count ?? 0) > 300 || (event.notes?.count ?? 0) > 2000
                || (event.url?.absoluteString.count ?? 0) > 2000 || (event.eventIdentifier?.count ?? 0) > 512
                || (event.calendar?.title.count ?? 0) > 150 || (event.calendar?.source?.title.count ?? 0) > 150
                || (event.attendees?.count ?? 0) > 50 || (event.alarms?.count ?? 0) > 10
        }
        var output = envelope(input, source: "ios.eventkit", truncated: events.count > input.limit || textTruncated || calendars.count > 50)
        output["calendars"] = .array(calendars.prefix(50).map { calendar in
            .object(["name": text(calendar.title, maximum: 150), "source": text(calendar.source?.title, maximum: 150),
                     "type": .string(Self.calendarType(calendar.type)), "allows_modifications": .bool(calendar.allowsContentModifications)])
        })
        output["events"] = .array(returned.map { event in
            let attendees = event.attendees ?? []
            let alarms = (event.alarms ?? []).filter { $0.absoluteDate == nil }
            return .object([
                "id": text(event.eventIdentifier, maximum: 512),
                "title": text(event.title, maximum: 300),
                "start": .string(input.timestamp(event.startDate)),
                "end": .string(input.timestamp(event.endDate)),
                "overlap_start": .string(input.timestamp(max(event.startDate, input.start))),
                "overlap_end": .string(input.timestamp(min(event.endDate, input.end))),
                "all_day": .bool(event.isAllDay),
                "calendar": text(event.calendar?.title, maximum: 150),
                "calendar_type": .string(Self.calendarType(event.calendar?.type)),
                "source": text(event.calendar?.source?.title, maximum: 150),
                "event_timezone": event.timeZone.map { .string($0.identifier) } ?? .null,
                "location": text(event.location, maximum: 300),
                "notes": text(event.notes, maximum: 2000),
                "url": text(event.url?.absoluteString, maximum: 2000),
                "status": .string(Self.eventStatus(event.status)),
                "availability": .string(Self.availability(event.availability)),
                "organizer": event.organizer.map { participant($0) } ?? .null,
                "attendees": .array(attendees.prefix(50).map { participant($0) }),
                "attendee_count": .number(Double(attendees.count)),
                "is_recurring": .bool(event.hasRecurrenceRules),
                "recurrence": event.recurrenceRules?.first.map { .string(Self.recurrenceText($0, zone: input.timezone)) } ?? .null,
                "alarms": .array(alarms.prefix(10).map { .object(["minutes_before": .number((-$0.relativeOffset / 60).rounded())]) }),
                "created_at": event.creationDate.map { .string(input.timestamp($0)) } ?? .null,
                "last_modified_at": event.lastModifiedDate.map { .string(input.timestamp($0)) } ?? .null,
            ])
        })
        output["returned_count"] = .number(Double(returned.count))
        output["notes_included"] = .bool(true)
        output["text_fields_truncated"] = .bool(textTruncated)
        return .object(output)
    }

    private func participant(_ participant: EKParticipant) -> JSONValue {
        let email = participant.url.scheme?.lowercased() == "mailto" ? participant.url.absoluteString.dropFirst("mailto:".count) : nil
        return .object([
            "name": text(participant.name, maximum: 150),
            "email": text(email.map(String.init), maximum: 150),
            "status": .string(Self.participantStatus(participant.participantStatus)),
            "role": .string(Self.participantRole(participant.participantRole)),
            "is_me": .bool(participant.isCurrentUser),
        ])
    }

    static func calendarType(_ type: EKCalendarType?) -> String {
        switch type {
        case .local: "local"
        case .calDAV: "caldav"
        case .exchange: "exchange"
        case .subscription: "subscription"
        case .birthday: "birthday"
        default: "unknown"
        }
    }

    static func eventStatus(_ status: EKEventStatus) -> String {
        switch status {
        case .confirmed: "confirmed"
        case .tentative: "tentative"
        case .canceled: "canceled"
        default: "none"
        }
    }

    static func availability(_ availability: EKEventAvailability) -> String {
        switch availability {
        case .busy: "busy"
        case .free: "free"
        case .tentative: "tentative"
        case .unavailable: "unavailable"
        default: "unknown"
        }
    }

    static func participantStatus(_ status: EKParticipantStatus) -> String {
        switch status {
        case .accepted, .completed, .inProcess: "accepted"
        case .declined: "declined"
        case .tentative, .delegated: "tentative"
        case .pending: "pending"
        default: "unknown"
        }
    }

    static func participantRole(_ role: EKParticipantRole) -> String {
        switch role {
        case .required: "required"
        case .optional: "optional"
        case .chair: "chair"
        case .nonParticipant: "non_participant"
        default: "unknown"
        }
    }

    /// RRULE text from an EventKit rule; readers already know the iCalendar vocabulary.
    static func recurrenceText(_ rule: EKRecurrenceRule, zone: TimeZone) -> String {
        var parts: [String] = []
        switch rule.frequency {
        case .daily: parts.append("FREQ=DAILY")
        case .weekly: parts.append("FREQ=WEEKLY")
        case .monthly: parts.append("FREQ=MONTHLY")
        case .yearly: parts.append("FREQ=YEARLY")
        @unknown default: parts.append("FREQ=UNKNOWN")
        }
        parts.append("INTERVAL=\(rule.interval)")
        if let days = rule.daysOfTheWeek, !days.isEmpty {
            let names = ["", "SU", "MO", "TU", "WE", "TH", "FR", "SA"]
            parts.append("BYDAY=" + days.map { day in
                let name = names[max(0, min(7, day.dayOfTheWeek.rawValue))]
                return day.weekNumber == 0 ? name : "\(day.weekNumber)\(name)"
            }.joined(separator: ","))
        }
        if let days = rule.daysOfTheMonth, !days.isEmpty { parts.append("BYMONTHDAY=" + days.map { "\($0)" }.joined(separator: ",")) }
        if let months = rule.monthsOfTheYear, !months.isEmpty { parts.append("BYMONTH=" + months.map { "\($0)" }.joined(separator: ",")) }
        if let weeks = rule.weeksOfTheYear, !weeks.isEmpty { parts.append("BYWEEKNO=" + weeks.map { "\($0)" }.joined(separator: ",")) }
        if let positions = rule.setPositions, !positions.isEmpty { parts.append("BYSETPOS=" + positions.map { "\($0)" }.joined(separator: ",")) }
        if let end = rule.recurrenceEnd {
            if let date = end.endDate { parts.append("UNTIL=" + DeviceDataInput.timestamp(date, in: zone)) }
            else if end.occurrenceCount > 0 { parts.append("COUNT=\(end.occurrenceCount)") }
        }
        return parts.joined(separator: ";")
    }

    private func text(_ value: String?, maximum: Int) -> JSONValue {
        value.map { .string(String($0.replacingOccurrences(of: "\0", with: "").prefix(maximum))) } ?? .null
    }

    private enum NativeReadError: Error { case permissionRevoked }
}

@MainActor
final class CurrentLocationReader {
    enum Failure: Error { case permissionRequired, unavailable }
    private let manager = CLLocationManager()

    static var authorized: Bool {
        [.authorizedWhenInUse, .authorizedAlways].contains(CLLocationManager().authorizationStatus)
    }

    func currentFix(maximumAge: TimeInterval) async throws -> CLLocation {
        guard [.authorizedWhenInUse, .authorizedAlways].contains(manager.authorizationStatus) else { throw Failure.permissionRequired }
        // Approximate Location never gets closer than kilometers; its first fix is the answer.
        return try await locate(goodEnough: manager.accuracyAuthorization == .fullAccuracy ? 100 : .infinity, maximumAge: maximumAge)
    }

    func read() async throws -> JSONValue {
        let fix = try await currentFix(maximumAge: 120)
        let place = try? await CLGeocoder().reverseGeocodeLocation(fix).first
        let rounded = { (value: Double) in (value * 100_000).rounded() / 100_000 }
        let optional = { (value: Double, valid: Bool) -> JSONValue in valid && value.isFinite ? .number((value * 10).rounded() / 10) : .null }
        var output: [String: JSONValue] = [
            "source": .string("ios.core_location"),
            "observed_at": .string(DeviceDataInput.timestamp(fix.timestamp)),
            "timezone": .string(TimeZone.current.identifier),
            "latitude": .number(rounded(fix.coordinate.latitude)),
            "longitude": .number(rounded(fix.coordinate.longitude)),
            "horizontal_accuracy_m": .number(fix.horizontalAccuracy.rounded()),
            "altitude_m": optional(fix.altitude, fix.verticalAccuracy >= 0),
            "vertical_accuracy_m": optional(fix.verticalAccuracy, fix.verticalAccuracy >= 0),
            "speed_mps": optional(fix.speed, fix.speed >= 0),
            "course_deg": optional(fix.course, fix.course >= 0),
            // Approximate Location in Settings gives a fix several kilometers wide.
            "precise": .bool(manager.accuracyAuthorization == .fullAccuracy),
        ]
        if let place {
            let field = { (value: String?) -> JSONValue in value.map { .string(String($0.prefix(200))) } ?? .null }
            output["place"] = .object([
                "name": field(place.name), "street": field([place.subThoroughfare, place.thoroughfare].compactMap { $0 }.joined(separator: " ").nilIfEmpty),
                "neighborhood": field(place.subLocality), "city": field(place.locality),
                "region": field(place.administrativeArea), "country": field(place.country), "postal_code": field(place.postalCode),
            ])
        } else {
            output["place"] = .null
        }
        return .object(output)
    }

    /// The first fix within `goodEnough`, else the best one after five seconds; fails after fifteen.
    private func locate(goodEnough: CLLocationAccuracy, maximumAge: TimeInterval) async throws -> CLLocation {
        let best = BestLocation()
        let search = Task { @MainActor () throws -> CLLocation? in
            // Cancellation ends the update sequence; the best fix so far is still returned.
            for try await update in CLLocationUpdate.liveUpdates() {
                if update.authorizationDenied || update.authorizationDeniedGlobally { throw Failure.permissionRequired }
                guard let location = update.location, location.horizontalAccuracy >= 0,
                      abs(location.timestamp.timeIntervalSinceNow) < maximumAge else { continue }
                if best.location.map({ location.horizontalAccuracy < $0.horizontalAccuracy }) ?? true { best.location = location }
                if location.horizontalAccuracy <= goodEnough { break }
            }
            return best.location
        }
        // A stationary device may send a single fix, so stop on time rather than on the next update.
        let deadline = Task { @MainActor in
            for _ in 0..<15 {
                try? await Task.sleep(for: .seconds(1))
                if Task.isCancelled { return }
                if best.location != nil && best.age >= 5 { break }
            }
            search.cancel()
        }
        defer { deadline.cancel() }
        let location = try await withTaskCancellationHandler { try await search.value } onCancel: { search.cancel() }
        try Task.checkCancellation()
        guard let location else { throw Failure.unavailable }
        return location
    }
}

@MainActor private final class BestLocation {
    private let started = Date()
    var location: CLLocation?
    var age: TimeInterval { Date().timeIntervalSince(started) }
}

private extension String {
    var nilIfEmpty: String? { isEmpty ? nil : self }
}
