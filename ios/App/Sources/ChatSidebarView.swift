import SwiftUI

/// A leading drawer that keeps the conversation mounted and follows the edge drag.
struct ChatDrawer<Sidebar: View, Content: View>: View {
    @Binding var isOpen: Bool
    var enabled: Bool
    @ViewBuilder var sidebar: () -> Sidebar
    @ViewBuilder var content: () -> Content
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @GestureState private var drag: CGFloat = 0

    var body: some View {
        GeometryReader { geometry in
            let width = min(360, geometry.size.width * 0.8)
            let offset = min(width, max(0, (isOpen ? width : 0) + drag))
            ZStack(alignment: .leading) {
                InstantStyle.paper.ignoresSafeArea()
                if offset > 0 {
                    sidebar().frame(width: width)
                        .accessibilityElement(children: .contain)
                        .accessibilityAddTraits(.isModal)
                }
                content()
                    .frame(width: geometry.size.width, height: geometry.size.height)
                    .background(InstantStyle.paper.ignoresSafeArea())
                    .clipShape(RoundedRectangle(cornerRadius: offset > 0 ? 28 : 0))
                    .allowsHitTesting(!isOpen)
                    .overlay {
                        if isOpen {
                            Button { isOpen = false } label: { Color.black.opacity(0.12) }
                                .buttonStyle(.plain)
                                .accessibilityLabel("Close sidebar")
                                .accessibilityIdentifier("chat.sidebar.close")
                        }
                    }
                    .offset(x: offset)
            }
            .clipped()
            .background(InstantStyle.sidebar.ignoresSafeArea())
            .contentShape(Rectangle())
            .simultaneousGesture(
                DragGesture(minimumDistance: 16)
                    .updating($drag) { value, state, _ in
                        guard enabled, isOpen || value.startLocation.x <= 28,
                              abs(value.translation.width) > abs(value.translation.height) * 1.3 else { return }
                        state = value.translation.width
                    }
                    .onEnded { value in
                        guard enabled, isOpen || value.startLocation.x <= 28,
                              abs(value.translation.width) > abs(value.translation.height) * 1.3 else { return }
                        isOpen = (isOpen ? width : 0) + value.predictedEndTranslation.width > width * 0.5
                    }, including: enabled ? .all : .subviews
            )
            .animation(reduceMotion ? nil : .easeOut(duration: 0.24), value: isOpen)
            .accessibilityAction(.escape) { isOpen = false }
            .onChange(of: enabled) { _, value in if !value { isOpen = false } }
        }
    }
}

struct ChatSidebarView: View {
    @Environment(AppModel.self) private var app
    @Environment(ConversationsModel.self) private var tasks
    @Environment(GadgetsModel.self) private var gadgets
    @State private var search = ""
    let onSelectTab: (Int) -> Void
    let onSettings: () -> Void
    let onSchedules: () -> Void
    var onBrowser: () -> Void = {}
    @State private var browserEnabled = false
    let onTask: (ConversationRoute) -> Void

    private var matchingTasks: [ConversationItem] {
        tasks.tasks.filter { !gadgets.conversationIDs.contains($0.id) && (search.isEmpty || $0.title.localizedCaseInsensitiveContains(search)) }
            .sorted { $0.lastModifiedAt > $1.lastModifiedAt }
    }

    var body: some View {
        VStack(spacing: 0) {
            HStack(spacing: AppSpace.s2) {
                AssistantAvatar(index: app.avatarIndex, size: 26)
                Text(app.assistantName).font(AppFont.navigationTitle).foregroundStyle(InstantStyle.ink).lineLimit(1)
                Spacer(minLength: 0)
                CircleButton(symbol: "gearshape", label: "Settings", action: onSettings)
                    .accessibilityIdentifier("sidebar.settings")
            }.padding(.horizontal, AppLayout.pageInset).frame(minHeight: AppLayout.headerHeight)

            Rectangle().fill(InstantStyle.border).frame(height: AppLayout.hairline)

            ScrollView {
                VStack(alignment: .leading, spacing: AppSpace.s1) {
                    navigationRow("Main Chat", icon: "message-circle", selected: true, id: "sidebar.chat") { onSelectTab(0) }
                    navigationRow("Today", icon: "newspaper", id: "sidebar.feed") { onSelectTab(1) }
                    navigationRow("Gadgets", icon: "waypoints", id: "sidebar.gadgets") { onSelectTab(2) }
                    if browserEnabled { navigationRow("Browser", icon: "globe", id: "sidebar.browser", action: onBrowser) }
                    navigationRow("Rewind", icon: "history", id: "sidebar.memories") { onSelectTab(3) }
                    Rectangle().fill(InstantStyle.border).frame(height: AppLayout.hairline)
                        .padding(.top, AppSpace.s4).padding(.bottom, AppSpace.s2).padding(.horizontal, AppSpace.s3)
                    HStack {
                        // Rendered uppercase; the accessible text stays "Conversations".
                        Text("Conversations").font(AppFont.eyebrow).textCase(.uppercase).accessibilityLabel("Conversations")
                            .frame(maxWidth: .infinity, alignment: .leading).accessibilityAddTraits(.isHeader)
                        CircleButton(symbol: "arrow.clockwise", label: "Refresh conversations", glass: false) {
                            Task { await tasks.refresh(using: app) }
                        }.accessibilityIdentifier("sidebar.refresh")
                    }.foregroundStyle(InstantStyle.muted).padding(.leading, AppSpace.s3)
                    navigationRow("Triggers", icon: "clock", id: "sidebar.scheduled", action: onSchedules)
                    if !tasks.tasksLoaded && tasks.loadError == nil {
                        ProgressView("Loading conversations…").padding(AppSpace.s3).accessibilityIdentifier("task.loading")
                    }
                    if let error = tasks.loadError {
                        Text(error).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted).padding(.horizontal, AppSpace.s3)
                            .accessibilityIdentifier("task.error")
                        Button("Try again") { Task { await tasks.refresh(using: app) } }
                            .frame(minHeight: 44).padding(.horizontal, AppSpace.s3).accessibilityIdentifier("task.retry")
                    }
                    if tasks.tasksLoaded && tasks.tasks.allSatisfy({ gadgets.conversationIDs.contains($0.id) }) && tasks.loadError == nil {
                        Text("Start a conversation to explore something new.")
                            .font(AppFont.ui).foregroundStyle(InstantStyle.muted).padding(AppSpace.s3)
                            .accessibilityIdentifier("sidebar.empty")
                    } else if matchingTasks.isEmpty && !search.isEmpty {
                        Text("No matching conversations").foregroundStyle(InstantStyle.muted).padding(AppSpace.s3)
                    }
                    ForEach(matchingTasks) { task in
                        Button { onTask(.detail(task.id)) } label: {
                            HStack(spacing: AppSpace.s3) {
                                ImpoIcon("message-circle", size: 19).frame(width: 24).foregroundStyle(InstantStyle.icon)
                                    .accessibilityHidden(true)
                                VStack(alignment: .leading, spacing: 3) {
                                    Text(task.title).font(AppFont.rowTitle).lineLimit(2).foregroundStyle(InstantStyle.ink)
                                    Text(task.isRunning ? "In progress" : task.lastModifiedLabel())
                                        .font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                                }
                                Spacer(minLength: 0)
                                if task.isRunning { Circle().fill(InstantStyle.forest).frame(width: 6, height: 6) }
                                if task.status == "failed" { ImpoIcon("circle-alert", size: 16).foregroundStyle(InstantStyle.attention).accessibilityLabel("Failed") }
                            }.frame(maxWidth: .infinity, minHeight: 52, alignment: .leading)
                                .padding(.horizontal, AppSpace.s3).padding(.vertical, AppSpace.s2).contentShape(Rectangle())
                        }.buttonStyle(RowPressStyle()).multilineTextAlignment(.leading).accessibilityIdentifier("task.row")
                    }
                }.padding(.horizontal, AppSpace.s2).padding(.top, AppSpace.s2).padding(.bottom, AppSpace.s4)
            }.scrollIndicators(.hidden).scrollDismissesKeyboard(.interactively)
                .refreshable { await tasks.refresh(using: app) }

            HStack(spacing: AppSpace.s2) {
                HStack(spacing: AppSpace.s2) {
                    ImpoIcon("magnifyingglass", size: 18).foregroundStyle(InstantStyle.icon).accessibilityHidden(true)
                    TextField(text: $search, prompt: Text("Search conversations").foregroundStyle(InstantStyle.tertiary)) {
                        Text("Search conversations")
                    }.font(AppFont.ui)
                        .accessibilityIdentifier("sidebar.search")
                    if !search.isEmpty {
                        Button { search = "" } label: { ImpoIcon("x", size: 16).frame(width: 44, height: 44) }
                            .buttonStyle(ToolbarButtonStyle())
                            .accessibilityLabel("Clear conversation search")
                    }
                }.padding(.horizontal, AppSpace.s3).frame(minHeight: 44)
                    .fieldSurface()
                CircleButton(symbol: "square.and.pencil", label: "New conversation") { onTask(.new(prefill: "")) }
                    .accessibilityIdentifier("sidebar.newTask")
            }.padding(AppSpace.s4)
        }.background(InstantStyle.sidebar)
            .task(id: app.listeningScope) {
                browserEnabled = (try? await app.listeningClient()?.browserStatus().enabled) == true
                await gadgets.refresh(using: app)
                await tasks.refresh(using: app)
            }
    }

    private func navigationRow(_ title: String, icon: String, selected: Bool = false, id: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack(spacing: AppSpace.s3) {
                ImpoIcon(icon, size: 19).frame(width: 24).accessibilityHidden(true)
                    .foregroundStyle(selected ? InstantStyle.iconStrong : InstantStyle.icon)
                Text(title).font(selected ? AppFont.rowTitle : AppFont.ui).frame(maxWidth: .infinity, alignment: .leading)
            }.foregroundStyle(InstantStyle.ink).padding(.horizontal, AppSpace.s3).padding(.vertical, AppSpace.s2)
                .frame(minHeight: AppLayout.touchTarget).background(selected ? InstantStyle.accentMuted : .clear, in: RoundedRectangle(cornerRadius: AppRadii.md, style: .continuous))
        }.buttonStyle(RowPressStyle()).accessibilityIdentifier(id)
            .accessibilityAddTraits(selected ? .isSelected : [])
    }
}

struct TriggersView: View {
    @Environment(AppModel.self) private var app
    @Environment(ConversationsModel.self) private var tasks
    @Environment(\.dismiss) private var dismiss
    @State private var route: TriggerRoute?

    var body: some View {
        VStack(spacing: 0) {
            TopBar(title: "Triggers") {
                CircleButton(symbol: "x", label: "Close") { dismiss() }
            }.padding(.top, AppSpace.s2)
            ScrollView { TriggersList { route = TriggerRoute(value: $0) }.padding(.horizontal, AppLayout.pageInset).padding(.vertical, AppSpace.s4) }
                .scrollIndicators(.hidden)
                .refreshable { await tasks.refreshSchedules(using: app) }
        }.background(InstantStyle.paper)
            .task(id: app.listeningScope) { await tasks.refreshSchedules(using: app) }
            .sheet(item: $route, onDismiss: { Task { await tasks.refreshSchedules(using: app) } }) { value in
                TriggerEditor(initial: value.value).id(app.listeningScope)
            }
    }
}
