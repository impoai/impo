import SwiftUI

struct IPadNavigationHost<ListColumn: View, Page: View, Cover: View>: View {
    @Environment(ConversationsModel.self) private var tasks
    @Environment(ListeningModel.self) private var listening
    @Environment(\.horizontalSizeClass) private var sizeClass
    @State private var inPlaceBackRoute: GroupRoute?
    @State private var backGate = GroupBackGate()
    @Binding var path: [GroupRoute]
    @Binding var ipad: IPadNavigationState
    @Binding var layout: IPadLayout
    let returnToGroups: () -> Void
    let openSettings: (Bool) -> Void
    let taskDismissed: () -> Void
    @ViewBuilder let list: (Bool) -> ListColumn
    @ViewBuilder let page: (GroupRoute, IPadLayout) -> Page
    @ViewBuilder let cover: (ConversationRoute) -> Cover

    var body: some View {
        GeometryReader { geometry in
            let width = geometry.size.width
            let layout = IPadLayout.resolve(device: IPadLayout.device, width: width, regular: sizeClass == .regular)
            let split = layout.hasColumns
            let settings = path.first == .me
            let state = backState(for: layout)
            IPadNavigationLayout(layout: layout, width: width, showsSettings: settings, showGroups: returnToGroups,
                                 showSettings: { openSettings(false) }, showAccount: { openSettings(true) }) {
                if settings {
                    SettingsView(selection: Binding(get: { ipad.settingsPage ?? .account }, set: { ipad.settingsPage = $0 }),
                                 column: true, onBack: returnToGroups)
                }
                else { list(true) }
            } detail: {
                NavigationStack(path: detailPath(for: layout)) {
                    Group { if split { IPadEmptyDetail() } else { list(false) } }
                    .toolbar(.hidden, for: .navigationBar)
                    .navigationDestination(for: GroupRoute.self) { route in
                        destination(route, layout: layout)
                    }
                }
            }
            .onChange(of: layout, initial: true) { _, next in self.layout = next }
            .onChange(of: state.path.last) { _, next in
                if inPlaceBackRoute != next { inPlaceBackRoute = nil }
            }
            .onChange(of: state, initial: true) { _, next in backGate.state = next }
            .fullScreenCover(item: taskCover(for: layout), onDismiss: {
                if tasks.route == nil { taskDismissed() }
            }) { route in
                cover(route)
            }
            .onDisappear { backGate.restore() }
        }
    }

    private func destination(_ route: GroupRoute, layout: IPadLayout) -> some View {
        let state = backState(for: layout)
        return page(route, layout)
            .environment(\.hidesSpaceInPageHeader, route != .me)
            .overlay {
                if case .group = route, !layout.hasColumns {
                    SwipeBackBlur(gate: backGate).ignoresSafeArea().allowsHitTesting(false).accessibilityHidden(true)
                }
            }
            .modifier(IPadDetailBack(layout: layout, enabled: state.path.last == route && IPadNavigationState.pageBack(from: state) != nil) {
                let current = backState(for: layout)
                guard current.path.last == route, backGate.allowsPop,
                      let previous = IPadNavigationState.pageBack(from: current) else { return }
                detailPath(for: layout).wrappedValue = previous
            })
            .background {
                GroupBackGesture(gate: backGate).frame(width: 0, height: 0).allowsHitTesting(false).accessibilityHidden(true)
            }
            .toolbar(.hidden, for: .navigationBar)
            .onPreferenceChange(GroupInPlaceBack.self) { active in
                if active && backState(for: layout).path.last == route { inPlaceBackRoute = route }
                else if !active && inPlaceBackRoute == route { inPlaceBackRoute = nil }
            }
    }

    private func backState(for layout: IPadLayout) -> GroupBackState {
        GroupBackState(path: ipad.detailPath(path, layout: layout, hasTask: tasks.route != nil), split: layout.hasColumns,
                       inPlace: inPlaceBackRoute, showsRewindStart: listening.showStartPage)
    }

    private func detailPath(for layout: IPadLayout) -> Binding<[GroupRoute]> {
        Binding(get: { backState(for: layout).path }, set: { updated in
            guard layout.hasColumns == self.layout.hasColumns else { return }
            if layout.hasColumns {
                if updated.last != .conversation { tasks.route = nil }
                if updated.last == .me { ipad.settingsPage = nil }
            }
            path = updated.filter { if case .setting = $0 { false } else { $0 != .conversation } }
        })
    }

    private func taskCover(for layout: IPadLayout) -> Binding<ConversationRoute?> {
        Binding(get: { layout.hasColumns ? nil : tasks.route }, set: { route in
            if !self.layout.hasColumns { tasks.route = route }
        })
    }
}
