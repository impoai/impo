import SwiftUI

enum IPadLayout: Equatable {
    enum Device { case phone, pad, catalyst }

    case phone, compact, columns

    @MainActor static var device: Device {
        #if targetEnvironment(macCatalyst)
        .catalyst
        #else
        UIDevice.current.userInterfaceIdiom == .pad ? .pad : .phone
        #endif
    }

    static func resolve(device: Device, width: CGFloat, regular: Bool) -> Self {
        if device == .phone { return .phone }
        return width >= 660 && (regular || device == .catalyst) ? .columns : .compact
    }

    static let railWidth: CGFloat = 68
    static func listWidth(for width: CGFloat) -> CGFloat {
        min(320, (width - railWidth) * 0.44)
    }

    var hasColumns: Bool { self == .columns }

}

struct IPadNavigationState {
    var settingsPage: SettingsView.Route?
    private(set) var groupPath: [GroupRoute] = []

    mutating func rememberGroup(_ path: [GroupRoute]) {
        if case .group = path.first { groupPath = path }
    }

    func restoreGroup(owner: String?) -> [GroupRoute] {
        groupPath.first == .entry(for: owner) ? groupPath : []
    }

    func detailPath(_ path: [GroupRoute], layout: IPadLayout, hasTask: Bool) -> [GroupRoute] {
        guard layout.hasColumns else { return path }
        if path == [.me] { return path + [.setting(settingsPage ?? .account)] }
        if hasTask && path.first != .me { return path + [.conversation] }
        return path
    }

    func visibleTab(_ tab: GroupTab, owner: String?, path: [GroupRoute], layout: IPadLayout, hasTask: Bool) -> GroupTab? {
        let visible = detailPath(path, layout: layout, hasTask: hasTask)
        if visible == GroupRoute.path(owner: owner) { return .chat }
        guard tab.available(inFamily: owner != nil), visible == GroupRoute.path(owner: owner, tab: tab) else { return nil }
        return tab
    }

    static func pageBack(from state: GroupBackState) -> [GroupRoute]? {
        guard state.split, GroupRoute.allowsInteractivePop(state.path, split: true, inPlace: state.inPlace),
              !state.showsRewindStart else { return nil }
        return Array(state.path.dropLast())
    }
}

struct IPadNavigationLayout<ListColumn: View, Detail: View>: View {
    @Environment(AppModel.self) private var model
    let layout: IPadLayout
    let width: CGFloat
    let showsSettings: Bool
    let showGroups: () -> Void
    let showSettings: () -> Void
    let showAccount: () -> Void
    @ViewBuilder var list: ListColumn
    @ViewBuilder var detail: Detail

    var body: some View {
        HStack(spacing: 0) {
            if layout.hasColumns {
                rail
                    .frame(width: IPadLayout.railWidth)
                    .frame(maxHeight: .infinity)
                    .background(InstantStyle.sidebar.ignoresSafeArea(edges: .vertical))
                Divider()
                list.frame(width: IPadLayout.listWidth(for: width))
                Divider()
            }
            detail.frame(maxWidth: .infinity, maxHeight: .infinity)
        }
        .background(InstantBackground())
    }

    private var rail: some View {
        let name = model.accountName.isEmpty ? String(localized: "Account") : model.accountName
        return VStack(spacing: AppSpace.s3) {
            Button(action: showAccount) {
                PersonAvatar(name: name, imageURL: nil, size: 36, isSelf: true)
                    .frame(width: 48, height: 48)
            }
            .buttonStyle(PressStyle())
            .accessibilityLabel(name)
            .accessibilityIdentifier("ipad.rail.account")
            railItem(String(localized: "Impo"), icon: "message-circle", selected: !showsSettings, id: "ipad.rail.groups", action: showGroups)
                .overlay(alignment: .topTrailing) {
                    if !model.family.invites.isEmpty {
                        GroupInvitationDot().padding(.top, 5).padding(.trailing, 9)
                    }
                }
                .accessibilityValue(GroupInvitationDot.label(model.family.invites.count))
            Spacer(minLength: AppSpace.s2)
            railItem(String(localized: "Settings"), icon: "settings", selected: showsSettings, id: "ipad.rail.settings", action: showSettings)
        }
        .padding(.vertical, AppSpace.s3)
        .padding(.horizontal, AppSpace.s1)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("impo.ipad.navigation.rail")
    }

    private func railItem(_ title: String, icon: String, selected: Bool, id: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            ImpoIcon(icon, size: 22)
                .foregroundStyle(selected ? InstantStyle.ink : InstantStyle.muted)
                .frame(maxWidth: .infinity).frame(height: 48)
                .background(selected ? InstantStyle.accentMuted : .clear, in: RoundedRectangle(cornerRadius: AppRadii.md))
                .contentShape(Rectangle())
        }
        .buttonStyle(PressStyle())
        .accessibilityLabel(title)
        .help(title)
        .accessibilityAddTraits(selected ? .isSelected : [])
        .accessibilityIdentifier(id)
        .accessibilityShowsLargeContentViewer { ImpoLabel(title, icon: icon) }
    }
}

struct IPadEmptyDetail: View {
    var settings = false

    var body: some View {
        VStack(spacing: AppSpace.s3) {
            ImpoIcon(settings ? "settings" : "message-circle", size: 28).accessibilityHidden(true)
            Text(settings ? String(localized: "Select a setting") : String(localized: "Select a group")).font(AppFont.body)
        }
        .foregroundStyle(InstantStyle.muted)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(InstantBackground())
    }
}

struct IPadDetailBack: ViewModifier {
    let layout: IPadLayout
    let enabled: Bool
    let action: () -> Void

    func body(content: Content) -> some View {
        content
            .frame(maxWidth: layout.hasColumns ? .infinity : nil, maxHeight: layout.hasColumns ? .infinity : nil)
            .modifier(SwipeBack(enabled: enabled, coordinateSpace: .local, handlesEscape: false, action: action))
            .background {
                if enabled {
                    Button(action: action) { Color.clear }
                        .keyboardShortcut("[", modifiers: .command)
                        .frame(width: 0, height: 0)
                        .accessibilityHidden(true)
                }
            }
    }
}
