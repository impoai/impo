import SwiftUI
import InstantClient

struct TriggerRoute: Identifiable {
    let id = UUID()
    var value: ScheduledTask?
}

private func scheduleDate(_ value: String?) -> Date? {
    guard let value else { return nil }
    let formatter = ISO8601DateFormatter(); formatter.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
    return formatter.date(from: value) ?? ISO8601DateFormatter().date(from: value)
}
private func scheduleDateLabel(_ value: String?, zone: String) -> String {
    guard let date = scheduleDate(value) else { return "No upcoming run" }
    let formatter = DateFormatter(); formatter.locale = Locale(identifier: "en_US")
    formatter.timeZone = TimeZone(identifier: zone); formatter.dateStyle = .medium; formatter.timeStyle = .short
    return formatter.string(from: date)
}

struct TriggersList: View {
    @Environment(ConversationsModel.self) private var tasks
    let open: (ScheduledTask?) -> Void
    var body: some View {
        VStack(alignment: .leading, spacing: AppSpace.s5) {
            PageHeading(eyebrow: "Triggers", title: "Make time for what matters",
                        subtitle: "Choose when a conversation starts. A trigger runs even when the app is closed.")
            if tasks.schedulesLoading { ProgressView("Loading triggers…").foregroundStyle(InstantStyle.muted) }
            if let error = tasks.scheduleError { Text(error).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted) }
            if !tasks.schedules.isEmpty {
                VStack(spacing: AppSpace.s1) {
                    ForEach(tasks.schedules) { value in
                        Button { open(value) } label: {
                            HStack(spacing: AppSpace.s3) {
                                ImpoIcon(value.enabled ? "clock" : "pause.circle", size: 19).frame(width: 24)
                                    .foregroundStyle(InstantStyle.icon).accessibilityHidden(true)
                                VStack(alignment: .leading, spacing: 3) {
                                    Text(value.title).font(AppFont.rowTitle).foregroundStyle(InstantStyle.ink)
                                    Text(value.enabled ? (value.nextRunAt == nil ? "Completed" : "Next: \(scheduleDateLabel(value.nextRunAt, zone: value.schedule.timeZone))") : "Paused")
                                        .font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                                    Text("\(value.schedule.frequency.capitalized) · \(value.schedule.timeZone)")
                                        .font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                                }.frame(maxWidth: .infinity, alignment: .leading)
                                ImpoIcon("chevron.right", size: 14).foregroundStyle(InstantStyle.icon).accessibilityHidden(true)
                            }.multilineTextAlignment(.leading).padding(AppSpace.s3).frame(minHeight: 56).contentShape(Rectangle())
                        }.buttonStyle(RowPressStyle()).accessibilityIdentifier("schedule.\(value.id)")
                    }
                }.padding(.horizontal, -AppSpace.s3)
            }
            Button { open(nil) } label: { ImpoLabel("New trigger", icon: "plus") }
                .buttonStyle(PrimaryButtonStyle())
                .accessibilityIdentifier("schedule.new")
        }.tint(InstantStyle.forest)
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
    private let dayNames = ["Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday"]

    private var input: ScheduledTaskInput {
        return .init(title: title.trimmingCharacters(in: .whitespacesAndNewlines), goal: goal.trimmingCharacters(in: .whitespacesAndNewlines),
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
    var body: some View {
        NavigationStack {
            Form {
                Section("Instructions") {
                    TextField("A short title", text: $title).accessibilityIdentifier("schedule.title")
                    TextField("What should Impo do?", text: $goal, axis: .vertical).lineLimit(4...10).accessibilityIdentifier("schedule.goal")
                    Text("Include the details each run will need. Each result gets its own conversation.").font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
                }.disabled(saving || pending != nil).listRowBackground(InstantStyle.paperElevated)
                Section {
                    Picker("Repeat", selection: $frequency) { Text("Once").tag("once"); Text("Every day").tag("daily"); Text("Every week").tag("weekly") }
                        .accessibilityIdentifier("schedule.frequency")
                    if frequency == "once" {
                        DatePicker("Run at", selection: $date, displayedComponents: [.date, .hourAndMinute])
                    } else {
                        DatePicker("Time", selection: recurringClock, displayedComponents: [.hourAndMinute])
                    }
                    if frequency == "weekly" {
                        ForEach(1...7, id: \.self) { day in
                            Toggle(dayNames[day - 1], isOn: Binding(get: { days.contains(day) }, set: { if $0 { days.insert(day) } else { days.remove(day) } }))
                        }
                        if days.isEmpty { Text("Choose at least one day.").foregroundStyle(.red) }
                    }
                    NavigationLink { ScheduleTimeZones(selected: $zone) } label: { LabeledContent("Time zone", value: zone.replacingOccurrences(of: "_", with: " ")) }
                    Toggle("Trigger enabled", isOn: $enabled).accessibilityIdentifier("schedule.enabled")
                } header: { Text("Trigger") } footer: { Text("The trigger keeps this time zone when you travel. If a run is still working, the next occurrence is skipped.") }
                    .disabled(saving || pending != nil).listRowBackground(InstantStyle.paperElevated)
                if let source {
                    Section("Next run") { Text(source.enabled ? scheduleDateLabel(source.nextRunAt, zone: source.schedule.timeZone) : "Paused") }
                        .listRowBackground(InstantStyle.paperElevated)
                    history.listRowBackground(InstantStyle.paperElevated)
                    Section {
                        Button("Delete trigger", role: .destructive) { deleting = true }.disabled(saving).accessibilityIdentifier("schedule.delete")
                        Text("Pausing or deleting stops future runs. Conversations already started keep their results.").font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
                    }.listRowBackground(InstantStyle.paperElevated)
                }
                Section { Text("Control completion alerts in Settings → Notifications → Triggers.").font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted) }
                    .listRowBackground(InstantStyle.paperElevated)
                if let error {
                    Section {
                        Text(error).foregroundStyle(.red)
                        if source != nil && pending == nil { Button("Reload trigger") { Task { await reload() } }.disabled(saving) }
                    }.listRowBackground(InstantStyle.paperElevated)
                }
                if !ready { ProgressView("Loading trigger…") }
            }
            .scrollContentBackground(.hidden).background(InstantStyle.paper).foregroundStyle(InstantStyle.ink)
            .environment(\.timeZone, TimeZone(identifier: zone) ?? .current)
            .navigationTitle(initial == nil ? "New trigger" : "Trigger").navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Close") { dismiss() }.disabled(saving) }
                ToolbarItem(placement: .confirmationAction) {
                    Button(saving ? "Saving…" : pending == nil ? "Save" : "Retry save") { Task { await save() } }
                        .disabled(!ready || saving || (!valid && pending == nil)).accessibilityIdentifier("schedule.save")
                }
            }
            .confirmationDialog("Delete this trigger?", isPresented: $deleting, titleVisibility: .visible) {
                Button("Delete trigger", role: .destructive) { Task { await remove() } }
            } message: { Text("Future runs will stop. Existing results will stay in Conversations.") }
            .fullScreenCover(item: $runRoute) { route in
                if case .detail(let id) = route { ConversationView(thread: tasks.thread(for: id, app: app)) }
            }
        }.tint(InstantStyle.forest).interactiveDismissDisabled(saving)
            .task {
                if let initial { source = initial; await reload() }
                else { apply(nil); ready = app.liveClient() != nil; if !ready { error = "Sign in to create triggers." } }
            }
    }
    private var history: some View {
        Section("Run history") {
            if runs.isEmpty && !loadingHistory { Text("No runs yet").foregroundStyle(InstantStyle.muted) }
            ForEach(runs) { run in
                Button { if let id = run.taskId { runRoute = .detail(id) } } label: {
                    VStack(alignment: .leading, spacing: AppSpace.s1) {
                        Text(scheduleDateLabel(run.scheduledAt, zone: zone))
                        Text(run.status == "skipped_overlap" ? "Skipped — previous run still working" : run.status.replacingOccurrences(of: "_", with: " ").capitalized)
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
        title = value?.title ?? ""; goal = value?.goal ?? ""; frequency = value?.schedule.frequency ?? "daily"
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
        } catch { if !Task.isCancelled, owner == app.listeningScope { self.error = "Couldn't load this trigger. Close and try again." } }
    }
    private func save() async {
        guard !saving, let api = app.liveClient() else { return }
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
                self.error = apiError.code == "schedule_changed" ? "This trigger changed on another device. Reload before saving." : apiError.message
            } else { self.error = "Couldn't confirm the save. Retry to safely recover the same request." }
        }
    }
    private func remove() async {
        guard !saving, let source, let api = app.liveClient() else { return }
        let owner = app.listeningScope; saving = true; defer { saving = false }
        do { try await api.deleteScheduledTask(source.id, revision: source.revision); if owner == app.listeningScope { dismiss() } }
        catch { if owner == app.listeningScope { self.error = "Couldn't delete this trigger. Reload it and try again." } }
    }
    private func loadHistory(reset: Bool) async {
        guard !loadingHistory, let source, let api = app.liveClient() else { return }
        let owner = app.listeningScope; loadingHistory = true; defer { loadingHistory = false }
        do {
            let page = try await api.scheduledTaskRuns(source.id, before: reset ? nil : cursor)
            guard !Task.isCancelled, owner == app.listeningScope else { return }
            runs = reset ? page.runs : runs + page.runs.filter { incoming in !runs.contains { $0.id == incoming.id } }; cursor = page.nextCursor; historyError = nil
        } catch { if !Task.isCancelled, owner == app.listeningScope { historyError = "Couldn't load run history." } }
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
    let formatter = DateFormatter(); formatter.locale = Locale(identifier: "en_US_POSIX")
    formatter.timeZone = TimeZone(identifier: timeZone); formatter.dateFormat = "HH:mm"
    return formatter.string(from: date)
}
