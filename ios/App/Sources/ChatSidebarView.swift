import SwiftUI
import InstantClient

/// A leading drawer that keeps the conversation and the sidebar mounted and follows the edge drag.
/// Both are built once by the caller: a drag frame changes only this view's offset, never their bodies.
struct ChatDrawer<Sidebar: View, Content: View>: View {
    @Binding var isOpen: Bool
    var enabled: Bool
    /// The page draws under the status bar while the drawer is closed (the Family's Location map); every other page
    /// stays clipped to its frame.
    var bleedsTop = false
    let sidebar: Sidebar
    let content: Content
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @GestureState private var drag: CGFloat = 0

    init(isOpen: Binding<Bool>, enabled: Bool, bleedsTop: Bool = false, @ViewBuilder sidebar: () -> Sidebar, @ViewBuilder content: () -> Content) {
        _isOpen = isOpen; self.enabled = enabled; self.bleedsTop = bleedsTop; self.sidebar = sidebar(); self.content = content()
    }

    var body: some View {
        GeometryReader { geometry in
            let width = min(360, geometry.size.width * 0.8)
            let offset = min(width, max(0, (isOpen ? width : 0) + drag))
            // Both panes take exactly the drawer's height, top aligned. The sidebar's fixed rows are taller than the
            // space above a keyboard; sized by them, the stack grew and centered Main Chat lower, under the keyboard.
            ZStack(alignment: .topLeading) {
                InstantStyle.paper.ignoresSafeArea()
                // Hidden, not removed, while closed: opening never rebuilds the list or restarts its loading.
                sidebar.frame(width: width, height: geometry.size.height, alignment: .top)
                    .opacity(offset > 0 ? 1 : 0)
                    .allowsHitTesting(isOpen)
                    .accessibilityHidden(offset == 0)
                    .accessibilityElement(children: .contain)
                    .accessibilityAddTraits(.isModal)
                content
                    .frame(width: geometry.size.width, height: geometry.size.height)
                    .background(InstantBackground())
                    .allowsHitTesting(!isOpen)
                    .overlay {
                        // The page darkens with the drawer, following the finger while dragging.
                        Color.black.opacity(0.35 * offset / width).allowsHitTesting(false)
                        if isOpen {
                            Button { isOpen = false } label: { Color.clear.contentShape(Rectangle()) }
                                .buttonStyle(.plain)
                                .accessibilityLabel("Close sidebar")
                                .accessibilityIdentifier("chat.sidebar.close")
                        }
                    }
                    .clipShape(DrawerClip(radius: offset > 0 ? 28 : 0, above: bleedsTop && offset == 0 ? geometry.safeAreaInsets.top : 0))
                    .offset(x: offset)
            }
            .clipShape(DrawerClip(radius: 0, above: bleedsTop ? geometry.safeAreaInsets.top : 0))
            // Around the clipped panes: the frosted background while the page is in front, the sidebar's colour while
            // the drawer is open.
            .background {
                if offset > 0 { InstantStyle.sidebar.ignoresSafeArea() } else { InstantBackground() }
            }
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
            .onChange(of: isOpen) { _, _ in Haptics.tap() }
        }
    }
}

/// The drawer's clip: the page's frame, rounded while the drawer is open, reaching `above` points higher for a page that
/// runs under the status bar. With `above` 0 it is the plain rounded rectangle.
private struct DrawerClip: Shape {
    var radius: CGFloat
    var above: CGFloat
    var animatableData: CGFloat { get { radius } set { radius = newValue } }
    func path(in rect: CGRect) -> Path {
        RoundedRectangle(cornerRadius: radius).path(in: CGRect(x: rect.minX, y: rect.minY - above, width: rect.width, height: rect.height + above))
    }
}

struct ChatSidebarView: View {
    @Environment(AppModel.self) private var app
    @Environment(ConversationsModel.self) private var tasks
    @Environment(GadgetsModel.self) private var gadgets
    @Environment(ListeningModel.self) private var listening
    @AppStorage("impo.sidebar.conversations.expanded") private var conversationsExpanded = true
    @AppStorage(SidebarMoveNote.key) private var moveNoteDismissed = false
    @State private var search = ""
    @State private var searchOpen = false
    /// While the search field has the keyboard, only Conversations shows: the rows above it and the footer are
    /// taller than the space left above a keyboard on an iPhone, and would push the field under it.
    @FocusState private var searchFocused: Bool
    @State private var loadedScope: String??
    var isOpen = true
    let onSelectTab: (Int) -> Void
    let onSettings: () -> Void
    let onClose: () -> Void
    let onRewind: () -> Void
    let onSchedules: () -> Void
    var onConnections: () -> Void = {}
    /// Photo Recap on this iPhone (contracts/photo-intelligence.md).
    var onMyPhotos: () -> Void = {}
    var onJoinFamily: () -> Void = {}
    var onBrowser: () -> Void = {}
    var onFamily: () -> Void = {}
    @State private var browserEnabled = false
    @State private var spacesMenuOpen = false
    let onTask: (ConversationRoute) -> Void

    private var matchingTasks: [ConversationItem] {
        tasks.tasks.filter { !gadgets.conversationIDs.contains($0.id) && (search.isEmpty || $0.title.localizedCaseInsensitiveContains(search)) }
            .sorted { $0.lastModifiedAt > $1.lastModifiedAt }
    }

    var body: some View {
        VStack(spacing: 0) {
            HStack(spacing: AppSpace.s2) {
                // The header is the space switch, the same as Main Chat's (contracts/family-everyday.md, One app, one
                // owner at a time), so every tab that opens the sidebar can switch. Choosing a space closes the
                // sidebar, as choosing a conversation does. Without the switch, a Family still says whose it is.
                if OwnerSwitch.shown(app) {
                    OwnerSwitch(onFamily: onFamily, onChoose: onClose, menuOpen: $spacesMenuOpen)
                    if app.groupSettingsShown { GroupSettingsButton(onFamily: onFamily) }
                } else if let family = app.activeFamilyName {
                    FamilyMark(size: 20).frame(width: 30, height: 30)
                    Text(family).font(AppFont.navigationTitle).foregroundStyle(InstantStyle.ink).lineLimit(1)
                        .accessibilityIdentifier("sidebar.space")
                } else {
                    AssistantAvatar(index: 3, size: 30)
                    Text(ProductName.current).font(AppFont.navigationTitle).foregroundStyle(InstantStyle.ink).lineLimit(1)
                }
                Spacer(minLength: 0)
                if OwnerSwitch.shown(app) && app.readState.marks.otherSpaces > 0 { otherSpaces }
                CircleButton(symbol: "chevron.left", label: "Close sidebar", glass: false, action: onClose)
                    .accessibilityIdentifier("sidebar.close")
            }.padding(.leading, AppSpace.s4).padding(.trailing, AppSpace.s2).frame(minHeight: AppLayout.headerHeight)

            // The navigation and the Conversations header stay put; only the conversation list scrolls.
            VStack(alignment: .leading, spacing: AppSpace.s1) {
                if !searchFocused {
                    navigationRow("Main Chat", icon: "message-circle", selected: true, count: app.selectedTab != 0 ? app.readState.mainChatCount : 0, id: "sidebar.chat") { onSelectTab(0) }
                    navigationRow("Gadgets", icon: "waypoints", count: app.selectedTab != 2 ? app.readState.marks.gadgets : 0, hint: gadgetsHint, id: "sidebar.gadgets") { openMoved(2) }
                    if app.rewindAvailable { navigationRow("Rewind", icon: "history", hint: rewindHint, id: "sidebar.memories") { openMoved(3) } }
                    if SidebarMoveNote.shows(inFamily: app.isFamilyContext, dismissed: moveNoteDismissed) { moveNote }
                    if app.familyMapAvailable { navigationRow("Home", icon: "house", id: "sidebar.map") { onSelectTab(4) } }
                    navigationRow(FeatureNames.moments, icon: "aperture", dot: app.selectedTab != 1 && app.readState.todayUnread, id: "sidebar.feed") { onSelectTab(1) }
                    if browserEnabled { navigationRow("Browser", icon: "globe", id: "sidebar.browser", action: onBrowser) }
                    Text(app.isFamilyContext ? "Group space" : "Your space").font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
                        .padding(.horizontal, AppSpace.s3).padding(.top, AppSpace.s4).padding(.bottom, AppSpace.s2)
                        .accessibilityAddTraits(.isHeader)
                    navigationRow("Triggers", icon: "clock", id: "sidebar.scheduled", action: onSchedules)
                    navigationRow("Connections", icon: "link", attention: app.connectors.expiredCount, id: "sidebar.connections", action: onConnections)
                    // The same place in both spaces: the person's own Photo Recap, or in a Family its shared Photo Recap (what members
                    // share, and the person's own choice to share).
                    navigationRow(FeatureNames.photoRecap, icon: "image", id: "sidebar.photos", action: onMyPhotos)
                    // Anyone in no Family can join one with a code, as in Settings (contracts/family-everyday.md).
                    if SettingsText.showsJoin(live: app.useLiveBackend, familyEnabled: app.familyShown) {
                        navigationRow("Join a group", icon: "users", id: "sidebar.joinFamily", action: onJoinFamily)
                    }
                }
                conversationsHeader.padding(.top, searchFocused ? 0 : AppSpace.s4)
                if conversationsExpanded && searchOpen { searchField.padding(.horizontal, AppSpace.s3).padding(.bottom, AppSpace.s2) }
            }.padding(.horizontal, AppSpace.s2).padding(.top, AppSpace.s2)

            ScrollView {
                LazyVStack(alignment: .leading, spacing: AppSpace.s1) {
                    if conversationsExpanded { conversationRows }
                }.padding(.horizontal, AppSpace.s2).padding(.bottom, AppSpace.s4)
            }.scrollIndicators(.hidden).scrollDismissesKeyboard(.interactively)
                .refreshable { await tasks.refresh(using: app) }
                .frame(maxHeight: .infinity)

            if !searchFocused { footer }
        }.background(InstantStyle.sidebar)
            .task(id: "\(app.listeningScope ?? "offline")|\(isOpen)") {
                // Wait for the drawer to settle before updating its rows.
                if isOpen { do { try await Task.sleep(for: .milliseconds(300)) } catch { return } }
                else if loadedScope == .some(app.listeningScope) { return }
                loadedScope = .some(app.listeningScope)
                let enabled = (try? await app.listeningClient()?.browserStatus().enabled) == true
                if browserEnabled != enabled { browserEnabled = enabled }
                await gadgets.refresh(using: app)
                await tasks.refresh(using: app)
            }
    }

    private var gadgetsHint: String? {
        SidebarHints.gadgets(total: gadgets.gadgets.count, online: gadgets.gadgets.filter(\.online).count, loaded: gadgets.loaded)
    }

    private var rewindHint: String {
        SidebarHints.rewind(running: listening.isListening, paused: listening.pausedAt != nil,
                            waiting: listening.localSessions.filter { $0.endedAt != nil }.count + listening.pending.count)
    }

    private func openMoved(_ tab: Int) {
        if !app.isFamilyContext { SidebarMoveNote.dismiss() }
        onSelectTab(tab)
    }

    private var moveNote: some View {
        HStack(alignment: .center, spacing: AppSpace.s1) {
            Text(SidebarMoveNote.text).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                .fixedSize(horizontal: false, vertical: true)
                .frame(maxWidth: .infinity, alignment: .leading)
            Button { SidebarMoveNote.dismiss() } label: { ImpoIcon("x", size: 16).frame(width: 44, height: 44) }
                .buttonStyle(ToolbarButtonStyle())
                .accessibilityLabel("Dismiss")
                .accessibilityIdentifier("sidebar.moved.dismiss")
        }.padding(.leading, AppSpace.s3).padding(.trailing, AppSpace.s1)
            .background(InstantStyle.secondary, in: RoundedRectangle(cornerRadius: AppRadii.md, style: .continuous))
            .padding(.vertical, AppSpace.s1)
            .accessibilityElement(children: .contain)
            .accessibilityIdentifier("sidebar.moved")
    }

    private var conversationsHeader: some View {
        HStack(spacing: 0) {
            Button { conversationsExpanded.toggle() } label: {
                HStack(spacing: AppSpace.s1) {
                    Text("Conversations").font(AppFont.bodySmall)
                    ImpoIcon(conversationsExpanded ? "chevron.down" : "chevron.right", size: 14).accessibilityHidden(true)
                    if let badge = ReadStateRules.badgeText(count: collapsedCount) {
                        UnreadBadge(text: badge).accessibilityIdentifier("sidebar.conversations.unread")
                    }
                    Spacer(minLength: 0)
                }.frame(minHeight: 44).contentShape(Rectangle())
            }.buttonStyle(RowPressStyle())
                .accessibilityLabel(conversationsExpanded ? "Collapse conversations" : ReadStateRules.countLabel("Expand conversations", count: collapsedCount))
                .accessibilityIdentifier("sidebar.conversations.toggle")
            CircleButton(symbol: "magnifyingglass", label: "Search conversations", glass: false) {
                searchOpen.toggle(); search = ""
                if searchOpen { conversationsExpanded = true }
            }.accessibilityIdentifier("sidebar.search.toggle")
            CircleButton(symbol: "plus", label: "New conversation", glass: false) { onTask(.new(prefill: "")) }
                .accessibilityIdentifier("sidebar.conversations.new")
        }.foregroundStyle(InstantStyle.muted).padding(.leading, AppSpace.s3)
    }

    private var collapsedCount: Int { conversationsExpanded ? 0 : app.readState.marks.conversations }

    private var otherSpaces: some View {
        let count = app.readState.marks.otherSpaces
        return Button { Haptics.tap(); spacesMenuOpen = true } label: {
            HStack(spacing: AppSpace.s1) {
                Text("Other spaces").font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted).lineLimit(1)
                if let badge = ReadStateRules.badgeText(count: count) { UnreadBadge(text: badge) }
            }.fixedSize().frame(minHeight: 44).padding(.horizontal, AppSpace.s1).contentShape(Rectangle())
        }.buttonStyle(RowPressStyle()).layoutPriority(1)
            .accessibilityLabel(ReadStateRules.otherSpacesLabel(count: count))
            .accessibilityIdentifier("sidebar.otherSpaces")
    }

    @ViewBuilder private var conversationRows: some View {
        let rows = matchingTasks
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
            Text("No conversations yet").font(AppFont.ui).foregroundStyle(InstantStyle.muted).padding(AppSpace.s3)
                .accessibilityIdentifier("sidebar.empty")
        } else if rows.isEmpty && !search.isEmpty {
            Text("No matching conversations").font(AppFont.ui).foregroundStyle(InstantStyle.muted).padding(AppSpace.s3)
        }
        let unread = app.readState.sessionsByTask, onScreen = app.viewing.conversationOnScreen?.lowercased()
        ForEach(rows) { task in
            let session = unread[task.id.lowercased()].flatMap { $0.sessionId.lowercased() == onScreen ? nil : $0 }
            Button { onTask(.detail(task.id)) } label: {
                VStack(alignment: .leading, spacing: 2) {
                    HStack(spacing: AppSpace.s2) {
                        ImpoIcon("message-circle", size: 20).frame(width: 20).foregroundStyle(InstantStyle.icon).accessibilityHidden(true)
                        Text(task.title).font(AppFont.ui).lineLimit(1).foregroundStyle(InstantStyle.ink)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .accessibilityLabel(ReadStateRules.sessionLabel(task.title, session))
                        if task.scheduleId != nil {
                            ImpoIcon("clock", size: 14).foregroundStyle(InstantStyle.icon).accessibilityLabel("Trigger")
                        }
                        SessionUnreadMark(session: session).accessibilityIdentifier("task.row.unread")
                    }
                    Text(ConversationRowText.meta(task)).font(AppFont.meta).foregroundStyle(InstantStyle.muted).padding(.leading, 28)
                }.frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                    .padding(.horizontal, AppSpace.s3).padding(.vertical, AppSpace.s1).contentShape(Rectangle())
            }.buttonStyle(RowPressStyle()).multilineTextAlignment(.leading).accessibilityIdentifier("task.row")
        }
    }

    private var searchField: some View {
        HStack(spacing: AppSpace.s2) {
            ImpoIcon("magnifyingglass", size: 18).foregroundStyle(InstantStyle.icon).accessibilityHidden(true)
            TextField(text: $search, prompt: Text("Search conversations").foregroundStyle(InstantStyle.tertiary)) {
                Text("Search conversations")
            }.font(AppFont.ui).focused($searchFocused).accessibilityIdentifier("sidebar.search")
            if !search.isEmpty {
                Button { search = "" } label: { ImpoIcon("x", size: 16).frame(width: 44, height: 44) }
                    .buttonStyle(ToolbarButtonStyle()).accessibilityLabel("Clear conversation search")
            }
        }.padding(.horizontal, AppSpace.s3).frame(minHeight: 44).fieldSurface()
    }

    private var footer: some View {
        VStack(spacing: AppSpace.s2) {
            if app.rewindAvailable { Button(action: onRewind) {
                HStack(spacing: AppSpace.s2) {
                    if listening.isStarting || listening.isListening { ImpoIcon(listening.isStarting ? "x" : "square", size: 20) }
                    else { ImpoFeature.rewind.image.resizable().renderingMode(.original).scaledToFit().frame(width: 26, height: 26).accessibilityHidden(true) }
                    Text(listening.isStarting ? "Cancel microphone setup" : listening.isListening ? "Stop Rewind" : "Start Rewind").font(AppFont.ui)
                }.frame(maxWidth: .infinity, minHeight: 44).foregroundStyle(InstantStyle.ink)
                    .instantGlass()
            }.buttonStyle(PressStyle()).accessibilityIdentifier("sidebar.rewind") }
            navigationRow(app.displayName.isEmpty ? "Settings" : "\(app.displayName) · Settings", icon: "sliders-horizontal", id: "sidebar.settings", action: onSettings)
        }.padding(.horizontal, AppSpace.s2).padding(.top, AppSpace.s2).padding(.bottom, AppSpace.s1)
    }

    /// A navigation row; Main Chat ends with its unread count, Today with a dot for new posts and never a number
    /// (contracts/read-state.md, Unread marks).
    private func navigationRow(_ title: String, icon: String, selected: Bool = false, count: Int = 0, dot: Bool = false, attention: Int = 0, hint: String? = nil, id: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack(spacing: AppSpace.s2) {
                ImpoIcon(icon, size: 20).frame(width: 20).accessibilityHidden(true)
                    .foregroundStyle(selected ? InstantStyle.iconStrong : InstantStyle.icon)
                VStack(alignment: .leading, spacing: 0) {
                    Text(title).font(AppFont.ui).lineLimit(1)
                    if let hint {
                        Text(hint).font(AppFont.meta).foregroundStyle(InstantStyle.muted).lineLimit(1)
                    }
                }.frame(maxWidth: .infinity, alignment: .leading)
                if let badge = ReadStateRules.badgeText(count: count) { UnreadBadge(text: badge).accessibilityIdentifier("\(id).unread") }
                else if dot { UnreadDot().accessibilityIdentifier("\(id).unread") }
                if attention > 0 { AttentionBadge(count: attention).accessibilityIdentifier("\(id).attention") }
            }.foregroundStyle(InstantStyle.ink).padding(.horizontal, AppSpace.s3).padding(.vertical, AppSpace.s2)
                .frame(minHeight: AppLayout.touchTarget).background(selected ? InstantStyle.accentMuted : .clear, in: RoundedRectangle(cornerRadius: AppRadii.md, style: .continuous))
        }.buttonStyle(RowPressStyle()).accessibilityIdentifier(id)
            .accessibilityLabel(attention > 0 ? "\(title), \(attention) \(attention == 1 ? "needs" : "need") reconnecting" : count > 0 ? ReadStateRules.countLabel(title, count: count) : ReadStateRules.todayLabel(title, new: dot))
            .accessibilityValue(hint ?? "")
            .accessibilityAddTraits(selected ? .isSelected : [])
    }
}

/// How many things here need the user now, such as expired connections: urgent and counted. It sits only on the
/// Settings row, never on an entry that carries an unread count.
private struct AttentionBadge: View {
    let count: Int
    var body: some View {
        Text(count > 99 ? "99+" : "\(count)").font(AppFont.meta.weight(.semibold)).monospacedDigit()
            .foregroundStyle(.white).padding(.horizontal, 6).frame(minWidth: 20, minHeight: 20)
            .background(InstantStyle.record, in: Capsule())
            .accessibilityHidden(true)
    }
}

struct TriggersView: View {
    @Environment(AppModel.self) private var app
    @Environment(ConversationsModel.self) private var tasks
    @Environment(\.dismiss) private var dismiss
    @State private var route: TriggerRoute?

    var body: some View {
        VStack(spacing: 0) {
            TopBar(title: "Triggers", space: app.activeFamilyName) {
                CircleButton(symbol: "x", label: "Close") { dismiss() }
            }.padding(.top, AppSpace.s2)
            ScrollView { TriggersList { route = TriggerRoute(value: $0) }.padding(.horizontal, AppLayout.pageInset).padding(.vertical, AppSpace.s4) }
                .scrollIndicators(.hidden)
                .refreshable { await tasks.refreshSchedules(using: app) }
        }.background(InstantStyle.paper)
            .task(id: app.listeningScope) { await tasks.refreshSchedules(using: app) }
            .syncs([SyncResource.schedules]) { await tasks.refreshSchedules(using: app) }
            .sheet(item: $route, onDismiss: { Task { await tasks.refreshSchedules(using: app) } }) { value in
                TriggerEditor(initial: value.value).id(app.listeningScope)
            }
    }
}
