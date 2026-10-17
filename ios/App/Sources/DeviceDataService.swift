import Foundation
import Observation
import EventKit
import HealthKit
import Contacts
@preconcurrency import CoreLocation
import InstantClient

/// Read-only device tools. Permission requests run only from an explicit UI action.
@MainActor @Observable
final class DeviceDataService {
    private(set) var calendarStatus = "Not connected"
    private(set) var healthStatus = "Permission not requested"
    private(set) var healthAccessRequested = false
    /// True when HealthKit would still show its sheet: types never reviewed, or new ones added by an update.
    private(set) var healthReviewPending = false
    private(set) var isRequestingCalendarAccess = false
    private(set) var isRequestingHealthAccess = false
    private(set) var remindersStatus = "Not connected"
    private(set) var contactsStatus = "Not connected"
    private(set) var isRequestingRemindersAccess = false
    private(set) var isRequestingContactsAccess = false

    @ObservationIgnored private let eventStore = EKEventStore()
    @ObservationIgnored private var healthStore: HKHealthStore?
    @ObservationIgnored private let defaults: UserDefaults
    private static let healthReviewKey = "instant.healthPermissionReviewed.v1"
    static let sourceLimit = 50
    /// Set by the app once a live client exists; health results are files, so a missing uploader fails the call.
    @ObservationIgnored var uploader: (any DeviceDataUploader)?
    /// Part size for the health CSV; tests shrink it to exercise splitting.
    @ObservationIgnored var csvPartBytes = DeviceDataCSV.defaultPartBytes

    var canReadCalendar: Bool { EKEventStore.authorizationStatus(for: .event) == .fullAccess }
    var canUseReminders: Bool { DeviceRemindersContacts.canUseReminders }
    var canReadContacts: Bool { DeviceRemindersContacts.canReadContacts }

    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
        refreshAuthorizationStatus()
    }

    /// Refresh after returning from iOS Settings. Health read authorization is
    /// intentionally opaque; a reviewed sheet is never reported as a read grant.
    func refreshAuthorizationStatus() {
        switch EKEventStore.authorizationStatus(for: .event) {
        case .fullAccess: calendarStatus = "Connected · read-only in Impo"
        case .denied: calendarStatus = "Access denied · review in Settings"
        case .restricted: calendarStatus = "Access restricted by iOS"
        case .writeOnly: calendarStatus = "Full access required to read events"
        case .notDetermined: calendarStatus = "Not connected"
        @unknown default: calendarStatus = "Calendar permission unknown"
        }
        switch EKEventStore.authorizationStatus(for: .reminder) {
        case .fullAccess: remindersStatus = "Connected · reads, and adds only when you ask"
        case .denied: remindersStatus = "Access denied · review in Settings"
        case .restricted: remindersStatus = "Access restricted by iOS"
        case .writeOnly: remindersStatus = "Full access required to read reminders"
        case .notDetermined: remindersStatus = "Not connected"
        @unknown default: remindersStatus = "Reminders permission unknown"
        }
        switch CNContactStore.authorizationStatus(for: .contacts) {
        case .authorized: contactsStatus = "Connected · read-only in Impo"
        case .limited: contactsStatus = "Connected to the contacts you selected · read-only"
        case .denied: contactsStatus = "Access denied · review in Settings"
        case .restricted: contactsStatus = "Access restricted by iOS"
        case .notDetermined: contactsStatus = "Not connected"
        @unknown default: contactsStatus = "Contacts permission unknown"
        }
        healthAccessRequested = defaults.bool(forKey: Self.healthReviewKey)
        if !HKHealthStore.isHealthDataAvailable() { healthStatus = "Health data unavailable on this device" }
        else if healthAccessRequested { healthStatus = healthReviewPending ? "New data types need review" : "Permission reviewed · manage in the Health app" }
        else { healthStatus = "Permission not requested" }
        Task { await refreshHealthRequestStatus() }
    }

    /// HealthKit shows its permission sheet once per data type. Asking again does nothing visible,
    /// so the card only offers "Review access" while a request would still present the sheet.
    func refreshHealthRequestStatus() async {
        guard HKHealthStore.isHealthDataAvailable() else { healthReviewPending = false; return }
        let pending = (try? await availableHealthStore().statusForAuthorizationRequest(toShare: [], read: Self.healthReadTypes)) == .shouldRequest
        guard pending != healthReviewPending else { return }
        healthReviewPending = pending
        if healthAccessRequested { healthStatus = pending ? "New data types need review" : "Permission reviewed · manage in the Health app" }
    }

    func requestCalendarAccess() async {
        guard !isRequestingCalendarAccess else { return }
        isRequestingCalendarAccess = true
        defer { isRequestingCalendarAccess = false }
        do {
            _ = try await eventStore.requestFullAccessToEvents()
            refreshAuthorizationStatus()
        } catch { calendarStatus = "Couldn't request Calendar access · try again" }
    }

    func requestRemindersAccess() async {
        guard !isRequestingRemindersAccess else { return }
        isRequestingRemindersAccess = true
        defer { isRequestingRemindersAccess = false }
        do {
            _ = try await eventStore.requestFullAccessToReminders()
            refreshAuthorizationStatus()
        } catch { remindersStatus = "Couldn't request Reminders access · try again" }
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

    /// Every HealthKit type a metric can read; the sheet lists all of them once.
    static var healthReadTypes: Set<HKObjectType> {
        var types = Set<HKObjectType>()
        for metric in DeviceDataInput.Metric.allCases {
            if let quantity = HealthMetricCatalog.quantity(for: metric) { types.insert(HKQuantityType(quantity.identifier)) }
        }
        types.formUnion([HKQuantityType(.bloodPressureSystolic), HKQuantityType(.bloodPressureDiastolic),
                         HKCategoryType(.sleepAnalysis), HKCategoryType(.mindfulSession),
                         HKCategoryType(.highHeartRateEvent), HKCategoryType(.lowHeartRateEvent), HKCategoryType(.irregularHeartRhythmEvent),
                         HKWorkoutType.workoutType()])
        return types
    }

    func requestHealthAccess() async {
        guard !isRequestingHealthAccess else { return }
        guard HKHealthStore.isHealthDataAvailable() else { refreshAuthorizationStatus(); return }
        isRequestingHealthAccess = true
        defer { isRequestingHealthAccess = false }
        do {
            let store = availableHealthStore()
            try await store.requestAuthorization(toShare: [], read: Self.healthReadTypes)
            // This records completion of the request, not granted read access.
            defaults.set(true, forKey: Self.healthReviewKey)
            refreshAuthorizationStatus()
        } catch { healthStatus = "Couldn't review Health permissions · try again" }
    }

    func execute(toolName: String, input: JSONValue) async -> DeviceToolExecutionResult {
        do {
            try Task.checkCancellation()
            switch toolName {
            case "impo_list_calendar_events":
                let arguments = try DeviceDataInput(input, health: false)
                refreshAuthorizationStatus()
                guard canReadCalendar else { return failure("permission_required") }
                return DeviceToolExecutionResult(success: true, output: try DeviceDataOutputBudget.bound(calendarEvents(arguments)))
            case "impo_get_health_summary":
                let arguments = try DeviceDataInput(input, health: true)
                refreshAuthorizationStatus()
                guard HKHealthStore.isHealthDataAvailable() else { return failure("health_unavailable") }
                guard healthAccessRequested else { return failure("permission_required") }
                return DeviceToolExecutionResult(success: true, output: try DeviceDataOutputBudget.bound(await healthFiles(arguments)))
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
        catch { return failure(Self.toolErrorCode(error)) }
    }

    enum HealthReadError: Error { case allMetricsFailed(String), uploadFailed }

    /// Codes for the health path: the CSV budget, the upload, then HealthKit itself.
    nonisolated static func toolErrorCode(_ error: any Error) -> String {
        switch error {
        case DeviceDataCSV.Failure.tooLarge: return "result_too_large"
        case HealthReadError.uploadFailed: return "upload_failed"
        case HealthReadError.allMetricsFailed(let code): return code
        default: return healthErrorCode(error)
        }
    }

    /// A short, data-free code: the HealthKit case by name, or domain and code for anything else.
    /// Never the localized description, which can carry database paths.
    nonisolated static func healthErrorCode(_ error: any Error) -> String {
        let nsError = error as NSError
        guard nsError.domain == HKErrorDomain else {
            let domain = nsError.domain.replacingOccurrences(of: #"[^A-Za-z0-9]"#, with: "_", options: .regularExpression)
            return "device_data_unavailable_\(String(domain.prefix(40)))_\(nsError.code)"
        }
        switch HKError.Code(rawValue: nsError.code) {
        case .errorAuthorizationNotDetermined: return "permission_required"
        case .errorAuthorizationDenied: return "health_read_denied"
        case .errorDatabaseInaccessible: return "health_locked"
        case .errorInvalidArgument: return "health_query_invalid"
        case .errorNoData: return "health_no_data"
        case .errorUserCanceled: return "cancelled"
        default: return "health_error_\(nsError.code)"
        }
    }

    private func failure(_ code: String) -> DeviceToolExecutionResult {
        DeviceToolExecutionResult(success: false, error: code)
    }

    private func availableHealthStore() -> HKHealthStore {
        if let healthStore { return healthStore }
        let store = HKHealthStore()
        healthStore = store
        return store
    }

    private func envelope(_ input: DeviceDataInput, source: String, truncated: Bool) -> [String: JSONValue] {
        ["source": .string(source), "observed_at": .string(input.timestamp(Date())),
         "timezone": .string(input.timezone.identifier), "range": input.rangeJSON, "truncated": .bool(truncated)]
    }

    // MARK: Calendar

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

    // MARK: Health

    /// Raw records leave as a CSV attachment and the model analyses the file; nothing is bucketed,
    /// summed or averaged here. One failing metric is reported and the others still ship.
    private func healthFiles(_ input: DeviceDataInput) async throws -> JSONValue {
        let store = availableHealthStore()
        var rows: [HealthCSVRow] = []
        var rowsPerMetric: [String: JSONValue] = [:]
        var sourceOrder: [String] = []
        var sources: [String: (name: String, rows: Int)] = [:]
        var unavailable: [String] = []
        var failures: [String: String] = [:]
        for metric in input.metrics {
            try Task.checkCancellation()
            rowsPerMetric[metric.rawValue] = .number(0)
            if metric.kind == .quantity, HealthMetricCatalog.quantity(for: metric) == nil { unavailable.append(metric.rawValue); continue }
            let read: [HealthCSVRow]
            do { read = try await metricRows(metric, input: input, store: store) }
            catch is CancellationError { throw CancellationError() }
            catch { failures[metric.rawValue] = Self.healthErrorCode(error); continue }
            rowsPerMetric[metric.rawValue] = .number(Double(read.count))
            for row in read {
                if sources[row.sourceId] == nil { sourceOrder.append(row.sourceId); sources[row.sourceId] = (row.sourceName, 0) }
                sources[row.sourceId]!.rows += 1
            }
            rows += read
        }
        if failures.count == input.metrics.count, let code = failures.values.first { throw HealthReadError.allMetricsFailed(code) }
        try Task.checkCancellation()
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent("impo-health-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        // Parts are gone after the upload whatever happens; the attachment is the only copy.
        defer { try? FileManager.default.removeItem(at: directory) }
        let metricNames = input.metrics.map(\.rawValue)
        let parts = try DeviceDataCSV.write(rows: rows, metrics: metricNames, start: input.start, end: input.end, zone: input.timezone,
                                            directory: directory, partBytes: csvPartBytes)
        guard let uploader else { throw HealthReadError.uploadFailed }
        var files: [JSONValue] = []
        for part in parts {
            try Task.checkCancellation()
            let uploaded: (attachmentId: String, path: String)
            do { uploaded = try await uploader.upload(fileURL: part.url, name: part.name, mediaType: DeviceDataCSV.mediaType, sizeBytes: part.bytes, sha256: part.sha256) }
            catch is CancellationError { throw CancellationError() }
            catch { throw HealthReadError.uploadFailed }
            files.append(.object([
                "attachment_id": .string(uploaded.attachmentId), "path": .string(uploaded.path), "name": .string(part.name),
                "media_type": .string(DeviceDataCSV.mediaType), "bytes": .number(Double(part.bytes)), "sha256": .string(part.sha256),
                "rows": .number(Double(part.rows)), "columns": .array(DeviceDataCSV.columns.map { .string($0) }),
                "metrics": .array(part.metrics.map { .string($0) }), "part": .number(Double(part.index)), "parts": .number(Double(parts.count)),
            ]))
        }
        var summary: [String: JSONValue] = [
            "rows_per_metric": .object(rowsPerMetric),
            "sources": .array(sourceOrder.prefix(Self.sourceLimit).map { id in
                .object(["name": text(sources[id]!.name, maximum: 150), "bundle_id": text(id, maximum: 256), "rows": .number(Double(sources[id]!.rows))])
            }),
            "first_sample": rows.map(\.start).min().map { .string(input.timestamp($0)) } ?? .null,
            "last_sample": rows.map(\.end).max().map { .string(input.timestamp($0)) } ?? .null,
            "unavailable": .array(unavailable.map { .string($0) }),
        ]
        if !failures.isEmpty { summary["errors"] = .object(failures.mapValues { .string($0) }) }
        var output = envelope(input, source: "ios.healthkit", truncated: false)
        output["files"] = .array(files)
        output["summary"] = .object(summary)
        output["read_authorization"] = .string("unknown")
        output["availability_note"] = .string("The CSV holds every raw record intersecting the range, in ascending start order, with original timestamps and its source; nothing is bucketed, summed or averaged. Zero rows for a metric means unknown availability (no records, denied or limited read access, or unsynced data), never zero activity. Analyse the file with code; do not read rows into the conversation.")
        return .object(output)
    }

    /// Samples intersecting [start,end); instantaneous samples count when their instant is inside.
    private func overlapPredicate(_ input: DeviceDataInput) -> NSPredicate {
        NSCompoundPredicate(andPredicateWithSubpredicates: [
            HKQuery.predicateForSamples(withStart: input.start, end: input.end, options: []),
            NSPredicate(format: "%K < %@ AND %K > %@", HKPredicateKeyPathStartDate, input.end as NSDate, HKPredicateKeyPathEndDate, input.start as NSDate)
        ])
    }

    private func row(_ metric: DeviceDataInput.Metric, _ sample: HKSample) -> HealthCSVRow {
        HealthCSVRow(metric: metric.rawValue, start: sample.startDate, end: sample.endDate,
                     sourceName: sample.sourceRevision.source.name.replacingOccurrences(of: "\0", with: ""),
                     sourceId: sample.sourceRevision.source.bundleIdentifier, device: sample.device?.name)
    }

    private func finite(_ value: Double?) -> Double? { value.flatMap { $0.isFinite ? $0 : nil } }

    /// Every record of one metric intersecting the range, no limit, ascending by start.
    private func metricRows(_ metric: DeviceDataInput.Metric, input: DeviceDataInput, store: HKHealthStore) async throws -> [HealthCSVRow] {
        switch metric.kind {
        case .quantity:
            guard let catalog = HealthMetricCatalog.quantity(for: metric) else { return [] }
            let descriptor = HKSampleQueryDescriptor(
                predicates: [.quantitySample(type: HKQuantityType(catalog.identifier), predicate: overlapPredicate(input))],
                sortDescriptors: [SortDescriptor(\.startDate, order: .forward)], limit: nil)
            let samples: [HKQuantitySample]
            do { samples = try await descriptor.result(for: store) } catch where isNoHealthData(error) { samples = [] }
            return samples.filter { input.overlaps(start: $0.startDate, end: $0.endDate) }.map { sample in
                var row = row(metric, sample)
                row.value = finite(sample.quantity.doubleValue(for: catalog.unit) * catalog.scale)
                row.unit = catalog.unitName
                return row
            }
        case .bloodPressure:
            let descriptor = HKSampleQueryDescriptor(
                predicates: [.correlation(type: HKCorrelationType(.bloodPressure), predicate: overlapPredicate(input))],
                sortDescriptors: [SortDescriptor(\.startDate, order: .forward)], limit: nil)
            let samples: [HKCorrelation]
            do { samples = try await descriptor.result(for: store) } catch where isNoHealthData(error) { samples = [] }
            let unit = HKUnit.millimeterOfMercury()
            return samples.filter { input.overlaps(start: $0.startDate, end: $0.endDate) }.map { correlation in
                var row = row(metric, correlation)
                let reading = { (identifier: HKQuantityTypeIdentifier) -> Double? in
                    (correlation.objects(for: HKQuantityType(identifier)).first as? HKQuantitySample)?.quantity.doubleValue(for: unit)
                }
                row.systolic = finite(reading(.bloodPressureSystolic))
                row.diastolic = finite(reading(.bloodPressureDiastolic))
                row.unit = "mmHg"
                return row
            }
        case .sleep:
            let descriptor = HKSampleQueryDescriptor(
                predicates: [.categorySample(type: HKCategoryType(.sleepAnalysis), predicate: overlapPredicate(input))],
                sortDescriptors: [SortDescriptor(\.startDate, order: .forward)], limit: nil)
            let samples: [HKCategorySample]
            do { samples = try await descriptor.result(for: store) } catch where isNoHealthData(error) { samples = [] }
            return samples.filter { input.overlaps(start: $0.startDate, end: $0.endDate) && $0.startDate < $0.endDate }.map { sample in
                var row = row(metric, sample)
                row.stage = sleepStage(sample.value)
                return row
            }
        case .mindfulSessions:
            return try await categoryRows(metric, kinds: [(HKCategoryType(.mindfulSession), nil)], input: input, store: store)
        case .heartRateEvents:
            return try await categoryRows(metric, kinds: [(HKCategoryType(.highHeartRateEvent), "high"), (HKCategoryType(.lowHeartRateEvent), "low"),
                                                         (HKCategoryType(.irregularHeartRhythmEvent), "irregular")], input: input, store: store)
        case .workouts:
            let descriptor = HKSampleQueryDescriptor(
                predicates: [.workout(overlapPredicate(input))], sortDescriptors: [SortDescriptor(\.startDate, order: .forward)], limit: nil)
            let workouts: [HKWorkout]
            do { workouts = try await descriptor.result(for: store) } catch where isNoHealthData(error) { workouts = [] }
            let distanceTypes: [HKQuantityTypeIdentifier] = [.distanceWalkingRunning, .distanceCycling, .distanceSwimming, .distanceWheelchair, .distanceDownhillSnowSports]
            return workouts.filter { input.overlaps(start: $0.startDate, end: $0.endDate) }.map { workout in
                var row = row(metric, workout)
                row.activity = HealthMetricCatalog.activityName(workout.workoutActivityType)
                row.durationSeconds = workout.duration.rounded()
                // The workout's own recorded totals, not computed here.
                row.activeEnergyKcal = finite(workout.statistics(for: HKQuantityType(.activeEnergyBurned))?.sumQuantity()?.doubleValue(for: .kilocalorie()))
                row.distanceMeters = finite(distanceTypes.lazy.compactMap { workout.statistics(for: HKQuantityType($0))?.sumQuantity() }.first?.doubleValue(for: .meter()))
                return row
            }
        }
    }

    private func categoryRows(_ metric: DeviceDataInput.Metric, kinds: [(HKCategoryType, String?)], input: DeviceDataInput, store: HKHealthStore) async throws -> [HealthCSVRow] {
        var collected: [(HKCategorySample, String?)] = []
        for (type, kind) in kinds {
            let descriptor = HKSampleQueryDescriptor(
                predicates: [.categorySample(type: type, predicate: overlapPredicate(input))],
                sortDescriptors: [SortDescriptor(\.startDate, order: .forward)], limit: nil)
            do { collected += try await descriptor.result(for: store).map { ($0, kind) } } catch where isNoHealthData(error) {}
        }
        return collected.filter { input.overlaps(start: $0.0.startDate, end: $0.0.endDate) }.sorted { $0.0.startDate < $1.0.startDate }.map { sample, kind in
            var row = row(metric, sample)
            row.stage = kind
            return row
        }
    }

    private func sleepStage(_ value: Int) -> String {
        switch HKCategoryValueSleepAnalysis(rawValue: value) {
        case .inBed: "in_bed"
        case .awake: "awake"
        case .asleepUnspecified: "asleep_unspecified"
        case .asleepCore: "asleep_core"
        case .asleepDeep: "asleep_deep"
        case .asleepREM: "asleep_rem"
        default: "unknown"
        }
    }

    private func text(_ value: String?, maximum: Int) -> JSONValue {
        value.map { .string(String($0.replacingOccurrences(of: "\0", with: "").prefix(maximum))) } ?? .null
    }

    private func number(_ value: Double?) -> JSONValue {
        guard let value, value.isFinite else { return .null }
        return .number(value)
    }

    private func isNoHealthData(_ error: any Error) -> Bool {
        (error as NSError).domain == HKErrorDomain && (error as NSError).code == HKError.Code.errorNoData.rawValue
    }

    private enum NativeReadError: Error { case permissionRevoked }
}

/// The app's uploader: prepare → signed PUT → complete, the same path as composer attachments.
/// Provider credentials and the Impo authorization header never go to the signed URL.
@MainActor final class InstantAttachmentUploader: DeviceDataUploader {
    private let client: () -> InstantClient?
    init(client: @escaping () -> InstantClient?) { self.client = client }

    func upload(fileURL: URL, name: String, mediaType: String, sizeBytes: Int, sha256: String) async throws -> (attachmentId: String, path: String) {
        guard let client = client() else { throw InstantClientError.invalidResponse }
        let id = UUID().uuidString.lowercased()
        let ticket = try await client.prepareAttachment(id: id, name: name, mediaType: mediaType, sizeBytes: sizeBytes, sha256: sha256)
        try Task.checkCancellation()
        if ticket.status == "upload" {
            guard let url = ticket.url, url.scheme == "https", let headers = ticket.headers else { throw InstantClientError.invalidResponse }
            var request = URLRequest(url: url); request.httpMethod = "PUT"; request.timeoutInterval = 300
            for (header, value) in headers {
                guard !["authorization", "cookie", "proxy-authorization", "host"].contains(header.lowercased()) else { throw InstantClientError.invalidResponse }
                request.setValue(value, forHTTPHeaderField: header)
            }
            let config = URLSessionConfiguration.ephemeral
            config.httpShouldSetCookies = false; config.urlCredentialStorage = nil
            let session = URLSession(configuration: config, delegate: DeviceUploadRedirectBlocker(), delegateQueue: nil)
            defer { session.invalidateAndCancel() }
            let (_, response) = try await session.upload(for: request, fromFile: fileURL)
            guard let http = response as? HTTPURLResponse, (200..<300).contains(http.statusCode) else { throw InstantClientError.invalidResponse }
        } else if ticket.status != "uploaded" && ticket.status != "ready" { throw InstantClientError.invalidResponse }
        let file = try await client.completeAttachment(id)
        guard file.id == id, file.status == "ready" else { throw InstantClientError.invalidResponse }
        return (id, "/workspace/attachments/\(id)/\(name)")
    }
}

private final class DeviceUploadRedirectBlocker: NSObject, URLSessionTaskDelegate, Sendable {
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping @Sendable (URLRequest?) -> Void) { completionHandler(nil) }
}

/// HealthKit types, units and scales behind the metric table in the contract.
enum HealthMetricCatalog {
    struct Quantity { let identifier: HKQuantityTypeIdentifier; let unit: HKUnit; let unitName: String; let scale: Double }

    static func quantity(for metric: DeviceDataInput.Metric) -> Quantity? {
        let perMinute = HKUnit.count().unitDivided(by: .minute())
        switch metric {
        case .steps: return Quantity(identifier: .stepCount, unit: .count(), unitName: "count", scale: 1)
        case .active_energy: return Quantity(identifier: .activeEnergyBurned, unit: .kilocalorie(), unitName: "kcal", scale: 1)
        case .basal_energy: return Quantity(identifier: .basalEnergyBurned, unit: .kilocalorie(), unitName: "kcal", scale: 1)
        case .distance: return Quantity(identifier: .distanceWalkingRunning, unit: .meter(), unitName: "m", scale: 1)
        case .flights_climbed: return Quantity(identifier: .flightsClimbed, unit: .count(), unitName: "count", scale: 1)
        case .exercise_minutes: return Quantity(identifier: .appleExerciseTime, unit: .minute(), unitName: "min", scale: 1)
        case .stand_minutes: return Quantity(identifier: .appleStandTime, unit: .minute(), unitName: "min", scale: 1)
        case .water: return Quantity(identifier: .dietaryWater, unit: .literUnit(with: .milli), unitName: "mL", scale: 1)
        case .dietary_energy: return Quantity(identifier: .dietaryEnergyConsumed, unit: .kilocalorie(), unitName: "kcal", scale: 1)
        case .heart_rate: return Quantity(identifier: .heartRate, unit: perMinute, unitName: "beats/min", scale: 1)
        case .resting_heart_rate: return Quantity(identifier: .restingHeartRate, unit: perMinute, unitName: "beats/min", scale: 1)
        case .walking_heart_rate_average: return Quantity(identifier: .walkingHeartRateAverage, unit: perMinute, unitName: "beats/min", scale: 1)
        case .heart_rate_variability: return Quantity(identifier: .heartRateVariabilitySDNN, unit: .secondUnit(with: .milli), unitName: "ms", scale: 1)
        case .respiratory_rate: return Quantity(identifier: .respiratoryRate, unit: perMinute, unitName: "breaths/min", scale: 1)
        case .oxygen_saturation: return Quantity(identifier: .oxygenSaturation, unit: .percent(), unitName: "%", scale: 100)
        case .body_temperature: return Quantity(identifier: .bodyTemperature, unit: .degreeCelsius(), unitName: "°C", scale: 1)
        case .wrist_temperature: return Quantity(identifier: .appleSleepingWristTemperature, unit: .degreeCelsius(), unitName: "°C", scale: 1)
        case .walking_speed: return Quantity(identifier: .walkingSpeed, unit: .meter().unitDivided(by: .second()), unitName: "m/s", scale: 1)
        case .environmental_audio_exposure: return Quantity(identifier: .environmentalAudioExposure, unit: .decibelAWeightedSoundPressureLevel(), unitName: "dBASPL", scale: 1)
        case .headphone_audio_exposure: return Quantity(identifier: .headphoneAudioExposure, unit: .decibelAWeightedSoundPressureLevel(), unitName: "dBASPL", scale: 1)
        case .blood_glucose: return Quantity(identifier: .bloodGlucose, unit: .gramUnit(with: .milli).unitDivided(by: .literUnit(with: .deci)), unitName: "mg/dL", scale: 1)
        case .body_mass: return Quantity(identifier: .bodyMass, unit: .gramUnit(with: .kilo), unitName: "kg", scale: 1)
        case .body_fat_percentage: return Quantity(identifier: .bodyFatPercentage, unit: .percent(), unitName: "%", scale: 100)
        case .vo2_max: return Quantity(identifier: .vo2Max, unit: .literUnit(with: .milli).unitDivided(by: .gramUnit(with: .kilo).unitMultiplied(by: .minute())), unitName: "mL/kg/min", scale: 1)
        case .cardio_recovery: return Quantity(identifier: .heartRateRecoveryOneMinute, unit: perMinute, unitName: "beats/min", scale: 1)
        case .blood_pressure, .sleep, .workouts, .mindful_sessions, .heart_rate_events: return nil
        }
    }

    /// Lower snake case names for the activity types Apple Watch records most; others carry their raw code.
    static func activityName(_ type: HKWorkoutActivityType) -> String {
        switch type {
        case .running: "running"
        case .walking: "walking"
        case .cycling: "cycling"
        case .swimming: "swimming"
        case .hiking: "hiking"
        case .yoga: "yoga"
        case .functionalStrengthTraining: "functional_strength_training"
        case .traditionalStrengthTraining: "traditional_strength_training"
        case .highIntensityIntervalTraining: "high_intensity_interval_training"
        case .elliptical: "elliptical"
        case .rowing: "rowing"
        case .stairClimbing: "stair_climbing"
        case .coreTraining: "core_training"
        case .pilates: "pilates"
        case .dance: "dance"
        case .cooldown: "cooldown"
        case .flexibility: "flexibility"
        case .mindAndBody: "mind_and_body"
        case .soccer: "soccer"
        case .basketball: "basketball"
        case .tennis: "tennis"
        case .tableTennis: "table_tennis"
        case .badminton: "badminton"
        case .golf: "golf"
        case .baseball: "baseball"
        case .volleyball: "volleyball"
        case .americanFootball: "american_football"
        case .boxing: "boxing"
        case .kickboxing: "kickboxing"
        case .martialArts: "martial_arts"
        case .climbing: "climbing"
        case .crossTraining: "cross_training"
        case .mixedCardio: "mixed_cardio"
        case .jumpRope: "jump_rope"
        case .skatingSports: "skating"
        case .snowSports: "snow_sports"
        case .downhillSkiing: "downhill_skiing"
        case .crossCountrySkiing: "cross_country_skiing"
        case .snowboarding: "snowboarding"
        case .surfingSports: "surfing"
        case .paddleSports: "paddle_sports"
        case .sailing: "sailing"
        case .waterFitness: "water_fitness"
        case .wheelchairWalkPace: "wheelchair_walk_pace"
        case .wheelchairRunPace: "wheelchair_run_pace"
        case .handCycling: "hand_cycling"
        case .taiChi: "tai_chi"
        case .barre: "barre"
        case .pickleball: "pickleball"
        case .squash: "squash"
        case .racquetball: "racquetball"
        case .other: "other"
        default: "activity_\(type.rawValue)"
        }
    }
}

/// One precise fix for `impo_get_current_location`. Only reads with location access the user
/// already granted (Brief city, Rewind places or Settings); a tool call never opens a prompt.
@MainActor
final class CurrentLocationReader {
    enum Failure: Error { case permissionRequired, unavailable }

    static var authorized: Bool {
        [.authorizedWhenInUse, .authorizedAlways].contains(CLLocationManager().authorizationStatus)
    }

    func read() async throws -> JSONValue {
        let manager = CLLocationManager()
        guard [.authorizedWhenInUse, .authorizedAlways].contains(manager.authorizationStatus) else { throw Failure.permissionRequired }
        // Approximate Location never gets closer than kilometers; its first fix is the answer.
        let fix = try await locate(goodEnough: manager.accuracyAuthorization == .fullAccuracy ? 100 : .infinity)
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
    private func locate(goodEnough: CLLocationAccuracy) async throws -> CLLocation {
        let best = BestLocation()
        let search = Task { @MainActor () throws -> CLLocation? in
            // Cancellation ends the update sequence; the best fix so far is still returned.
            for try await update in CLLocationUpdate.liveUpdates() {
                if update.authorizationDenied || update.authorizationDeniedGlobally { throw Failure.permissionRequired }
                guard let location = update.location, location.horizontalAccuracy >= 0,
                      abs(location.timestamp.timeIntervalSinceNow) < 120 else { continue }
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
