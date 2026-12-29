import SwiftUI
import InstantClient

struct TriggerRoute: Identifiable {
    let id = UUID()
    var value: ScheduledTask?
}

private func scheduleDate(_ value: String?) -> Date? {
    guard let value else { return nil }
    return ServerDate.parse(value)
}
enum TriggerPresentation {
    static func dateLabel(_ value: String?, zone: String, locale: Locale = Locale(identifier: InterfaceLanguage.current)) -> String {
        guard let date = scheduleDate(value) else { return String(localized: "No upcoming run") }
        return date.formatted(Date.FormatStyle(date: .abbreviated, time: .shortened, locale: locale,
                                                timeZone: TimeZone(identifier: zone) ?? .current))
    }

    static func runStatus(_ status: String, of action: ScheduledTaskAction?) -> String {
        switch status {
        case "queued": String(localized: "Queued")
        case "started": String(localized: "Started")
        case "running": String(localized: "Running")
        case "waiting_device": String(localized: "Waiting for your device")
        case "completed": String(localized: "Completed")
        case "failed": String(localized: "Failed")
        case "cancelled": String(localized: "Cancelled")
        case "notified": String(localized: "Reminder sent")
        case "missed": action == .notify ? String(localized: "Missed: no device could get the reminder")
            : String(localized: "Missed: Impo was paused while you were away")
        case "skipped_overlap": String(localized: "Skipped — previous run still working")
        default: String(localized: "Unavailable")
        }
    }
}

struct TriggerRow: View {
    let value: ScheduledTask
    let open: () -> Void

    private var missed: Bool { value.missedAt != nil && value.nextRunAt == nil }

    private var status: String {
        if missed { return String(localized: "Missed · \(TriggerPresentation.dateLabel(value.missedAt, zone: value.schedule.timeZone))") }
        guard value.enabled else { return String(localized: "Paused") }
        guard let next = value.nextRunAt else { return String(localized: "Completed") }
        let date = TriggerPresentation.dateLabel(next, zone: value.schedule.timeZone)
        return String(localized: "Next: \(String(describing: date))")
    }

    private var icon: String {
        if missed { return "exclamationmark.circle" }
        if !value.enabled { return "pause.circle" }
        if !value.hasUpcomingRun { return "circle-check" }
        return value.action == .notify ? "bell" : "clock"
    }

    var body: some View {
        Button(action: open) {
            HStack(alignment: .center, spacing: AppSpace.s3) {
                ImpoIcon(icon, size: 19)
                    .frame(width: 24, height: 24).foregroundStyle(InstantStyle.icon)
                    .accessibilityLabel(value.action == .notify ? String(localized: "Reminder") : String(localized: "Trigger"))
                VStack(alignment: .leading, spacing: AppSpace.s1) {
                    Text(value.title).font(AppFont.rowTitle).foregroundStyle(value.hasUpcomingRun ? InstantStyle.ink : InstantStyle.muted)
                    Text(status).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                    if let author = value.author { Text("Created by \(author.name)").font(AppFont.meta).foregroundStyle(InstantStyle.muted) }
                }.lineLimit(1).frame(maxWidth: .infinity, alignment: .leading)
                ImpoIcon("chevron.right", size: 14).foregroundStyle(InstantStyle.icon).accessibilityHidden(true)
            }.multilineTextAlignment(.leading).padding(.horizontal, AppSpace.s3).padding(.vertical, AppSpace.s1)
                .frame(minHeight: 48).contentShape(Rectangle())
        }.buttonStyle(RowPressStyle()).accessibilityIdentifier("schedule.\(value.id)")
    }
}

struct TriggerEditor: View {
    @Environment(AppModel.self) private var app
    @Environment(ConversationsModel.self) private var tasks
    @Environment(\.dismiss) private var dismiss
    let initial: ScheduledTask?
    @State private var source: ScheduledTask?
    @State private var title = ""
    @State private var goal = ""
    @State private var action = ScheduledTaskAction.run
    @State private var frequency = "daily"
    @State private var zone = TimeZone.current.identifier
    @State private var date = Date().addingTimeInterval(3600)
    @State private var clockTime = "09:00"
    @State private var days: Set<Int> = [1, 2, 3, 4, 5]
    @State private var enabled = true
    @State private var ready = false
    @State private var saving = false
    @State private var error: String?
    @State private var deleting = false
    @State private var requestId = UUID().uuidString
    @State private var pending: ScheduledTaskInput?
    @State private var runs: [ScheduledTaskRun] = []
    @State private var cursor: String?
    @State private var historyError: String?
    @State private var loadingHistory = false
    @State private var runRoute: ConversationRoute?
    private let dayNames = [String(localized: "Monday"), String(localized: "Tuesday"), String(localized: "Wednesday"), String(localized: "Thursday"), String(localized: "Friday"), String(localized: "Saturday"), String(localized: "Sunday")]

    private var input: ScheduledTaskInput {
        return .init(title: title.trimmingCharacters(in: .whitespacesAndNewlines), goal: goal.trimmingCharacters(in: .whitespacesAndNewlines), action: action,
                     schedule: .init(frequency: frequency, timeZone: zone, runAt: frequency == "once" ? ISO8601DateFormatter().string(from: date) : nil,
                                     time: frequency == "once" ? nil : clockTime, weekdays: frequency == "weekly" ? days.sorted() : []), enabled: enabled)
    }
    private var recurringClock: Binding<Date> {
        Binding(get: { scheduledClockDate(clockTime, timeZone: zone) }, set: { clockTime = scheduledClockString($0, timeZone: zone) })
    }
    private var valid: Bool {
        !input.title.isEmpty && input.title.utf16.count <= 120 && !input.goal.isEmpty && input.goal.utf16.count <= 4000
        && TimeZone(identifier: zone) != nil && (frequency != "weekly" || !days.isEmpty)
        && (!enabled || frequency != "once" || date > Date() || input == source?.input)
    }
    private var reminder: Bool { action == .notify }
    private var deleteLabel: String {
        source?.action == .notify ? String(localized: "Delete reminder") : String(localized: "Delete trigger")
    }
    private var canEdit: Bool {
        guard let trigger = source ?? initial else { return true }
        return app.groupPermissions.managesItem(trigger.author)
    }
    private var maySave: Bool { canEdit && (app.groupWorkAccess.allowsWork || (source != nil && !(pending ?? input).enabled)) }
    var body: some View {
        NavigationStack {
            Form {
                if !app.groupWorkAccess.allowsWork {
                    Section { GroupWorkNotice(access: app.groupWorkAccess) }.listRowBackground(InstantStyle.paperElevated)
                }
                if canEdit {
                    Section {
                        Picker("Action", selection: $action) { Text("Start a task").tag(ScheduledTaskAction.run); Text("Remind me").tag(ScheduledTaskAction.notify) }
                            .pickerStyle(.segmented).labelsHidden().accessibilityIdentifier("schedule.action")
                    } footer: {
                        Text(reminder ? String(localized: "At each time, Impo sends you a notification with this title and text. Nothing else runs.")
                             : String(localized: "At each time, Impo carries out your instructions in a new task."))
                    }.disabled(saving || pending != nil).listRowBackground(InstantStyle.paperElevated)
                    Section(reminder ? String(localized: "Reminder") : String(localized: "Instructions")) {
                        TextField(reminder ? String(localized: "Notification title") : String(localized: "A short title"), text: $title).accessibilityIdentifier("schedule.title")
                        TextField(reminder ? String(localized: "What should Impo remind you of?") : String(localized: "What should Impo do?"), text: $goal, axis: .vertical)
                            .lineLimit(reminder ? 2...6 : 4...10).accessibilityIdentifier("schedule.goal")
                        if !reminder {
                            Text("Include the details each run will need. Each result gets its own task.").font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
                        }
                    }.disabled(saving || pending != nil).listRowBackground(InstantStyle.paperElevated)
                    Section {
                        Picker("Repeat", selection: $frequency) { Text("Once").tag("once"); Text("Every day").tag("daily"); Text("Every week").tag("weekly") }
                            .accessibilityIdentifier("schedule.frequency")
                        if frequency == "once" {
                            DatePicker(reminder ? String(localized: "Remind at") : String(localized: "Run at"), selection: $date, displayedComponents: [.date, .hourAndMinute])
                        } else {
                            DatePicker(String(localized: "Time"), selection: recurringClock, displayedComponents: [.hourAndMinute])
                        }
                        if frequency == "weekly" {
                            ForEach(1...7, id: \.self) { day in
                                Toggle(dayNames[day - 1], isOn: Binding(get: { days.contains(day) }, set: { if $0 { days.insert(day) } else { days.remove(day) } }))
                            }
                            if days.isEmpty { Text("Choose at least one day.").foregroundStyle(.red) }
                        }
                        NavigationLink { ScheduleTimeZones(selected: $zone) } label: { LabeledContent(String(localized: "Time zone"), value: zone.replacingOccurrences(of: "_", with: " ")) }
                        Toggle(reminder ? String(localized: "Reminder enabled") : String(localized: "Trigger enabled"), isOn: $enabled).accessibilityIdentifier("schedule.enabled")
                    } header: { Text(reminder ? String(localized: "When") : String(localized: "Trigger")) } footer: {
                        Text(reminder ? String(localized: "The reminder keeps this time zone when you travel. A one-time reminder is removed after it is sent.")
                             : String(localized: "The trigger keeps this time zone when you travel. If a run is still working, the next occurrence is skipped."))
                    }
                        .disabled(saving || pending != nil).listRowBackground(InstantStyle.paperElevated)
                } else if let trigger = source ?? initial {
                    Section {
                        Text(trigger.title).font(AppFont.rowTitle)
                        Text(trigger.goal)
                        if let author = trigger.author { Text("Created by \(author.name)").font(AppFont.meta).foregroundStyle(InstantStyle.muted) }
                    }.listRowBackground(InstantStyle.paperElevated)
                }
                if let source {
                    Section(source.action == .notify ? String(localized: "Next reminder") : String(localized: "Next run")) { Text(source.enabled ? TriggerPresentation.dateLabel(source.nextRunAt, zone: source.schedule.timeZone) : String(localized: "Paused")) }
                        .listRowBackground(InstantStyle.paperElevated)
                    history.listRowBackground(InstantStyle.paperElevated)
                    if canEdit {
                        Section {
                            Button(deleteLabel, role: .destructive) { deleting = true }.disabled(saving).accessibilityIdentifier("schedule.delete")
                            Text(source.action == .notify ? String(localized: "Pausing or deleting stops future reminders.") : String(localized: "Pausing or deleting stops future runs. Tasks already started keep their results."))
                                .font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
                        }.listRowBackground(InstantStyle.paperElevated)
                    }
                }
                Section { Text(reminder ? String(localized: "Control reminder alerts in Settings → Notifications → Reminders.") : String(localized: "Control completion alerts in Settings → Notifications → Triggers."))
                        .font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted) }
                    .listRowBackground(InstantStyle.paperElevated)
                if let error {
                    Section {
                        Text(error).foregroundStyle(.red)
                        if source != nil && pending == nil { Button(reminder ? String(localized: "Reload reminder") : String(localized: "Reload trigger")) { Task { await reload() } }.disabled(saving) }
                    }.listRowBackground(InstantStyle.paperElevated)
                }
                if !ready { ProgressView(reminder ? String(localized: "Loading reminder…") : String(localized: "Loading trigger…")) }
            }
            .scrollContentBackground(.hidden).background(InstantStyle.paper).foregroundStyle(InstantStyle.ink)
            .swipeBack(enabled: !saving) { dismiss() }
            .environment(\.timeZone, TimeZone(identifier: zone) ?? .current)
            .navigationTitle(initial == nil ? (reminder ? String(localized: "New reminder") : String(localized: "New trigger"))
                             : canEdit ? (reminder ? String(localized: "Edit reminder") : String(localized: "Edit trigger"))
                             : (reminder ? String(localized: "Reminder") : String(localized: "Trigger"))).navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Close") { dismiss() }.disabled(saving) }
                if canEdit {
                    ToolbarItem(placement: .confirmationAction) {
                        Button(saving ? String(localized: "Saving…") : pending == nil ? String(localized: "Save") : String(localized: "Retry save")) { Task { await save() } }
                            .disabled(!maySave || !ready || saving || (!valid && pending == nil)).accessibilityIdentifier("schedule.save")
                    }
                }
            }
            .confirmationDialog(source?.action == .notify ? String(localized: "Delete this reminder?") : String(localized: "Delete this trigger?"),
                                isPresented: $deleting, titleVisibility: .visible) {
                Button(deleteLabel, role: .destructive) { Task { await remove() } }
            } message: { Text(source?.action == .notify ? String(localized: "Future reminders will stop.") : String(localized: "Future runs will stop. Existing results will stay in Tasks.")) }
            .fullScreenCover(item: $runRoute) { route in
                if case .detail(let id) = route { ConversationView(thread: tasks.thread(for: id, app: app)).swipeToDismiss() }
            }
        }.tint(InstantStyle.forest).interactiveDismissDisabled(saving)
            .task {
                if let initial { source = initial; await reload() }
                else { apply(nil); ready = app.liveClient() != nil; if !ready { error = String(localized: "Sign in to create triggers.") } }
            }
    }
    private var history: some View {
        Section(source?.action == .notify ? String(localized: "History") : String(localized: "Run history")) {
            if runs.isEmpty && !loadingHistory { Text(source?.action == .notify ? String(localized: "Nothing sent yet") : String(localized: "No runs yet")).foregroundStyle(InstantStyle.muted) }
            ForEach(runs) { run in
                Button { if let id = run.taskId { runRoute = .detail(id) } } label: {
                    VStack(alignment: .leading, spacing: AppSpace.s1) {
                        Text(TriggerPresentation.dateLabel(run.scheduledAt, zone: zone))
                        Text(TriggerPresentation.runStatus(run.status, of: source?.action))
                            .font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                    }
                }.disabled(run.taskId == nil)
            }
            if loadingHistory { ProgressView() }
            if let historyError { Text(historyError).foregroundStyle(.red); Button("Retry history") { Task { await loadHistory(reset: false) } } }
            if cursor != nil { Button("Load earlier runs") { Task { await loadHistory(reset: false) } }.disabled(loadingHistory) }
        }
    }
    private func apply(_ value: ScheduledTask?) {
        title = value?.title ?? ""; goal = value?.goal ?? ""; action = value?.action ?? .run; frequency = value?.schedule.frequency ?? "daily"
        zone = value?.schedule.timeZone ?? TimeZone.current.identifier; enabled = value?.enabled ?? true
        days = Set(value?.schedule.weekdays.isEmpty == false ? value!.schedule.weekdays : [1, 2, 3, 4, 5])
        var calendar = Calendar(identifier: .gregorian); calendar.timeZone = TimeZone(identifier: zone) ?? .current
        clockTime = value?.schedule.time ?? "09:00"
        let clock = clockTime.split(separator: ":").compactMap { Int($0) }
        date = scheduleDate(value?.schedule.runAt) ?? calendar.date(bySettingHour: clock.first ?? 9, minute: clock.last ?? 0, second: 0, of: Date().addingTimeInterval(86400))!
    }
    private func reload() async {
        guard let id = source?.id, let api = app.liveClient() else { return }
        let owner = app.listeningScope; ready = false
        do {
            let value = try await api.scheduledTask(id)
            guard !Task.isCancelled, owner == app.listeningScope else { return }
            source = value; apply(value); error = nil; ready = true; await loadHistory(reset: true)
        } catch { if !Task.isCancelled, owner == app.listeningScope { self.error = String(localized: "Couldn't load this trigger. Close and try again.") } }
    }
    private func save() async {
        guard maySave, !saving, let api = app.liveClient() else { return }
        let owner = app.listeningScope; saving = true; error = nil
        let value = pending ?? input; pending = value
        defer { saving = false }
        do {
            if let source { _ = try await api.updateScheduledTask(source.id, revision: source.revision, value: value) }
            else { _ = try await api.createScheduledTask(value, clientRequestId: requestId) }
            guard !Task.isCancelled, owner == app.listeningScope else { return }; pending = nil; dismiss()
        } catch {
            guard !Task.isCancelled, owner == app.listeningScope else { return }
            if let apiError = error as? InstantAPIError, (400..<500).contains(apiError.statusCode) {
                pending = nil; requestId = UUID().uuidString
                self.error = apiError.code == "schedule_changed" ? String(localized: "This trigger changed on another device. Reload before saving.") : apiError.message
            } else { self.error = String(localized: "Couldn't confirm the save. Retry to safely recover the same request.") }
        }
    }
    private func remove() async {
        guard canEdit, !saving, let source, let api = app.liveClient() else { return }
        let owner = app.listeningScope; saving = true; defer { saving = false }
        do { try await api.deleteScheduledTask(source.id, revision: source.revision); if owner == app.listeningScope { dismiss() } }
        catch { if owner == app.listeningScope {
            self.error = GroupPermissions.refusal(error, fallback: String(localized: "Couldn't delete this trigger. Reload it and try again."))
        } }
    }
    private func loadHistory(reset: Bool) async {
        guard !loadingHistory, let source, let api = app.liveClient() else { return }
        let owner = app.listeningScope; loadingHistory = true; defer { loadingHistory = false }
        do {
            let page = try await api.scheduledTaskRuns(source.id, before: reset ? nil : cursor)
            guard !Task.isCancelled, owner == app.listeningScope else { return }
            runs = reset ? page.runs : runs + page.runs.filter { incoming in !runs.contains { $0.id == incoming.id } }; cursor = page.nextCursor; historyError = nil
        } catch { if !Task.isCancelled, owner == app.listeningScope { historyError = String(localized: "Couldn't load run history.") } }
    }
}

private struct ScheduleTimeZones: View {
    @Binding var selected: String
    @Environment(\.dismiss) private var dismiss
    @State private var search = ""
    var body: some View {
        List {
            Button("Use this iPhone's time zone") { selected = TimeZone.current.identifier; dismiss() }
                .listRowBackground(InstantStyle.paperElevated)
            ForEach(TimeZone.knownTimeZoneIdentifiers.filter { search.isEmpty || $0.localizedCaseInsensitiveContains(search) }, id: \.self) { zone in
                Button { selected = zone; dismiss() } label: { HStack { Text(zone.replacingOccurrences(of: "_", with: " ")); Spacer(); if selected == zone { ImpoIcon("checkmark") } } }
            }.listRowBackground(InstantStyle.paperElevated)
        }.searchable(text: $search).navigationTitle("Time zone").scrollContentBackground(.hidden).background(InstantStyle.paper)
    }
}

// Recurring schedules store wall-clock fields; a zone change must never convert 09:00 into another hour.
func scheduledClockDate(_ value: String, timeZone: String) -> Date {
    var calendar = Calendar(identifier: .gregorian); calendar.timeZone = TimeZone(identifier: timeZone) ?? .current
    let clock = value.split(separator: ":").compactMap { Int($0) }
    return calendar.date(from: DateComponents(year: 2020, month: 1, day: 15, hour: clock.first ?? 9, minute: clock.last ?? 0))!
}
func scheduledClockString(_ date: Date, timeZone: String) -> String {
    CachedFormatter.date("HH:mm", zone: TimeZone(identifier: timeZone), locale: Locale(identifier: "en_US_POSIX")) { $0.dateFormat = "HH:mm" }
        .string(from: date)
}
