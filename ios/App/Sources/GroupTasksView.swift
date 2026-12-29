import SwiftUI
import InstantClient

struct GroupTasksView: View {
    @Environment(AppModel.self) private var app
    @Environment(ConversationsModel.self) private var tasks
    @Environment(GadgetsModel.self) private var gadgets
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @AppStorage private var triggersExpanded: Bool
    @AppStorage private var pausedTriggersExpanded: Bool
    @State private var triggerRoute: TriggerRoute?
    private let scope: String?
    let onTask: (String) -> Void

    init(scope: String?, onTask: @escaping (String) -> Void) {
        self.scope = scope
        self.onTask = onTask
        _triggersExpanded = AppStorage(wrappedValue: false, "impo.group.triggersExpanded.\(scope ?? "demo")")
        _pausedTriggersExpanded = AppStorage(wrappedValue: false, "impo.group.pausedTriggersExpanded.\(scope ?? "demo")")
    }

    private var visibleTasks: [ConversationItem] {
        tasks.tasks.filter { !gadgets.conversationIDs.contains($0.id) }
            .sorted { $0.lastModifiedAt > $1.lastModifiedAt }
    }

    var body: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 0) {
                HStack {
                    Text("Tasks").font(AppFont.h2).accessibilityAddTraits(.isHeader)
                    Spacer()
                    if !app.isFamilyContext {
                        CircleButton(symbol: "plus", label: String(localized: "New task")) {
                            tasks.route = .new(prefill: "")
                        }.accessibilityIdentifier("task.new")
                    }
                }.padding(.horizontal, AppSpace.s3)
                if !app.groupWorkAccess.allowsWork {
                    GroupWorkNotice(access: app.groupWorkAccess).padding(.horizontal, AppSpace.s3)
                }
                GoalSection().padding(.top, AppSpace.s2)
                Divider().padding(.horizontal, AppSpace.s3).padding(.vertical, AppSpace.s2)
                triggerSection
                Divider().padding(.horizontal, AppSpace.s3).padding(.vertical, AppSpace.s2)
                conversationRows
            }.padding(.horizontal, AppSpace.s3)
                .animation(reduceMotion ? nil : .easeInOut(duration: 0.2), value: triggersExpanded)
        }
        .scrollIndicators(.hidden)
        .refreshable {
            async let conversations: Void = tasks.refresh(using: app)
            async let schedules: Void = tasks.refreshSchedules(using: app)
            async let goals: Void = tasks.refreshGoals(using: app)
            _ = await (conversations, schedules, goals)
        }
        .accessibilityIdentifier("group.tasks")
        .primaryPageTask(id: app.listeningScope) {
            if !tasks.tasksLoaded && !tasks.tasksLoading { await tasks.refresh(using: app) }
        }
        .primaryPageTask(id: app.listeningScope) { await tasks.refreshSchedules(using: app) }
        .primaryPageTask(id: app.listeningScope) { await tasks.refreshGoals(using: app) }
        .syncs([SyncResource.userModel]) { await tasks.refreshGoals(using: app) }
        .primaryPageTask(id: app.notificationScheduleID) { await openNotificationTrigger() }
        .syncs([SyncResource.schedules]) { await tasks.refreshSchedules(using: app) }
        .sheet(item: $triggerRoute, onDismiss: {
            guard scope == app.listeningScope else { return }
            Task { await tasks.refreshSchedules(using: app) }
        }) { route in
            TriggerEditor(initial: route.value).id(scope).primaryPagePresentation()
        }
    }

    private func openNotificationTrigger() async {
        guard let id = app.notificationScheduleID, let api = app.liveClient(), scope == app.listeningScope else { return }
        let value: ScheduledTask? = if let kept = tasks.schedules.first(where: { $0.id == id }) { kept }
            else { try? await api.scheduledTask(id) }
        guard !Task.isCancelled, scope == app.listeningScope, app.notificationScheduleID == id else { return }
        app.notificationScheduleID = nil
        if let value { triggerRoute = TriggerRoute(value: value) }
    }

    private var triggerSection: some View {
        let list = GroupTriggerList(tasks.schedules)
        let foldLabel = triggersExpanded ? String(localized: "Show less") : String(localized: "Show all \(list.count) triggers")
        return VStack(alignment: .leading, spacing: 0) {
            HStack(alignment: .center, spacing: AppSpace.s2) {
                HStack(alignment: .center, spacing: AppSpace.s2) {
                    Text("Triggers").textCase(.uppercase)
                    Text(list.count, format: .number).monospacedDigit()
                }.font(AppFont.eyebrow).foregroundStyle(InstantStyle.muted)
                    .accessibilityElement(children: .combine).accessibilityAddTraits(.isHeader)
                Spacer(minLength: 0)
                if list.canFold {
                    Button { triggersExpanded.toggle() } label: {
                        ImpoIcon("chevron-down", size: 17).rotationEffect(.degrees(triggersExpanded ? 180 : 0))
                            .frame(width: 44, height: 44).accessibilityHidden(true)
                    }.buttonStyle(ToolbarButtonStyle()).accessibilityLabel(foldLabel)
                        .accessibilityIdentifier("schedule.fold")
                }
                if !app.isFamilyContext {
                    CircleButton(symbol: "plus", label: String(localized: "New trigger")) { triggerRoute = TriggerRoute(value: nil) }
                        .accessibilityIdentifier("schedule.new")
                }
            }.frame(minHeight: 44).padding(.horizontal, AppSpace.s3)
            if let error = tasks.scheduleError {
                Text(error).triggerStatusRow().accessibilityIdentifier("schedule.error")
            } else if list.count == 0 {
                if !tasks.schedulesLoaded {
                    ProgressView("Loading triggers…").triggerStatusRow().accessibilityIdentifier("schedule.loading")
                } else {
                    Text(list.paused.isEmpty ? String(localized: "No triggers yet") : String(localized: "No active triggers"))
                        .triggerStatusRow().accessibilityIdentifier("schedule.empty")
                }
            }
            ForEach(list.rows(expanded: triggersExpanded)) { value in
                TriggerRow(value: value) { triggerRoute = TriggerRoute(value: value) }
            }
            if list.canFold {
                Button { triggersExpanded.toggle() } label: {
                    Text(foldLabel).font(AppFont.ui.weight(.medium)).foregroundStyle(InstantStyle.forest)
                        .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                        .padding(.horizontal, AppSpace.s3).contentShape(Rectangle())
                }.buttonStyle(RowPressStyle()).accessibilityIdentifier("schedule.foldRow")
            }
            if !list.paused.isEmpty {
                DisclosureGroup(isExpanded: $pausedTriggersExpanded) {
                    ForEach(list.paused) { value in
                        TriggerRow(value: value) { triggerRoute = TriggerRoute(value: value) }
                    }
                } label: {
                    Text("Paused (\(list.paused.count))").font(AppFont.ui).foregroundStyle(InstantStyle.muted)
                        .frame(minHeight: 44)
                }.tint(InstantStyle.muted).padding(.horizontal, AppSpace.s3)
                    .accessibilityIdentifier("schedule.paused")
            }
        }
    }

    @ViewBuilder private var conversationRows: some View {
        let rows = visibleTasks
        if !tasks.tasksLoaded && tasks.loadError == nil {
            ProgressView("Loading tasks…").padding(AppSpace.s3).accessibilityIdentifier("task.loading")
        }
        if let error = tasks.loadError {
            Text(error).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted).padding(.horizontal, AppSpace.s3)
                .accessibilityIdentifier("task.error")
            Button("Try again") { Task { await tasks.refresh(using: app) } }
                .frame(minHeight: 44).padding(.horizontal, AppSpace.s3).accessibilityIdentifier("task.retry")
        }
        if tasks.tasksLoaded && rows.isEmpty && tasks.loadError == nil {
            Text("No tasks yet").font(AppFont.ui).foregroundStyle(InstantStyle.muted).padding(AppSpace.s3)
                .accessibilityIdentifier("task.empty")
        }
        ForEach(rows) { task in
            Button { onTask(task.id) } label: {
                HStack(alignment: .center, spacing: AppSpace.s2) {
                    Text(task.title).font(AppFont.body).lineLimit(1).truncationMode(.tail).foregroundStyle(InstantStyle.ink)
                    Spacer(minLength: 0)
                    if task.scheduleId != nil {
                        ImpoIcon("clock", size: 14).foregroundStyle(InstantStyle.icon).accessibilityLabel("Trigger")
                    }
                    TaskActivityTime(date: task.lastModifiedAt)
                        .layoutPriority(1)
                }.frame(maxWidth: .infinity, minHeight: 48, alignment: .leading)
                    .padding(.horizontal, AppSpace.s3).contentShape(Rectangle())
            }.buttonStyle(RowPressStyle()).accessibilityIdentifier("task.row")
        }
    }
}

private struct TaskActivityTime: View {
    @Environment(\.primaryPageActive) private var pageActive
    let date: Date

    var body: some View {
        Group {
            if pageActive {
                TimelineView(.periodic(from: .now, by: 60)) { context in label(now: context.date) }
            } else {
                label(now: .now)
            }
        }.font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted).lineLimit(1).minimumScaleFactor(0.9)
            .accessibilityIdentifier("task.row.activity")
    }

    private func label(now: Date) -> some View { Text(TaskActivityLabel.text(for: date, now: now)) }
}

private extension View {
    func triggerStatusRow() -> some View {
        font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
            .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
            .padding(.horizontal, AppSpace.s3)
    }
}

extension GroupTaskActivity {
    var label: String {
        if running == 1 { return String(localized: "1 task running · \(title)") }
        return String(localized: "\(running) tasks running · \(title)")
    }
}
