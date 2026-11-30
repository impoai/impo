import SwiftUI
import InstantClient

struct OwnerSwitch: View {
    @Environment(AppModel.self) private var model
    let onFamily: () -> Void
    var onChoose: () -> Void = {}
    var menuOpen: Binding<Bool>? = nil
    /// The list of spaces is open.
    @State private var ownOpen = false
    private var open: Bool {
        get { menuOpen?.wrappedValue ?? ownOpen }
        nonmutating set { if let menuOpen { menuOpen.wrappedValue = newValue } else { ownOpen = newValue } }
    }
    /// What a row opens once the list has gone.
    @State private var chosen: (() -> Void)?

    /// Someone in a Family (also while its list still loads), and someone who can start or join one; at a cold start,
    /// whoever had the switch at the last launch until this launch's reads say otherwise (`SpaceLookRules.switchShown`).
    static func shown(_ model: AppModel) -> Bool { model.ownerSwitchShown }

    var body: some View {
        Button { Haptics.tap(); open = true } label: { label }
            .buttonStyle(PressStyle())
            .dynamicTypeSize(...DynamicTypeSize.accessibility1)
            .accessibilityLabel(accessibilityLabel)
            .accessibilityHint(familyOwners.isEmpty ? "Group" : model.familyOnly ? "Your group and your own Impo"
                               : familyOwners.count > 1 ? "Switch between Personal and your groups" : "Switch between Personal and your group")
            .accessibilityIdentifier("owner.switch")
            .popover(isPresented: menuOpen ?? $ownOpen, arrowEdge: .top) {
                menu.presentationCompactAdaptation(.popover)
            }
    }

    /// One row (contracts/family-everyday.md, The switch's layout): the open space's picture, its name and a chevron.
    /// It draws only the open space's own look (`AppModel.switchLook`); what this device does not know yet stays empty.
    private var label: some View {
        // In a glass capsule, like Main Chat's other header controls.
        SwitchRow(look: model.switchLook, family: model.isFamilyContext, chevron: true)
            .padding(.leading, 8).padding(.trailing, 14)
            .instantGlass(cornerRadius: 22)
    }

    /// The spaces, each ending with its unread and the open one's check (contracts/read-state.md, Spaces), then the row
    /// about the Family's people. A system menu draws a row's one image beside the title and fits it into an icon's box,
    /// so it cannot end a row with a count before a check; this list draws them itself, in the system menu's shape.
    private var menu: some View {
        let inFamily = !familyOwners.isEmpty
        let familyRow = OwnerSwitchText.familyRow(inFamily: inFamily, invite: model.family.invites.first, canCreate: model.family.canCreate)
        let createAnother = OwnerSwitchText.createAnother(inFamily: inFamily, canCreate: model.family.canCreate)
        return VStack(alignment: .leading, spacing: 0) {
            if !model.familyOnly {
                spaceRow(FamilyText.personal, detail: OwnerSwitchText.onlyYou, selected: !model.isFamilyContext, unread: unread(nil)) { pick(nil) }
                    .accessibilityIdentifier("owner.personal")
            }
            ForEach(familyOwners, id: \.id) { family in
                spaceRow(family.name, detail: detail(family.id), selected: isActive(family.id), unread: unread(family.id)) { pick(family.id) }
                    .accessibilityIdentifier(familyOwners.count > 1 ? "owner.family.\(family.id)" : "owner.family")
            }
            if model.familyOnly || familyRow != nil || createAnother {
                Divider().padding(.vertical, AppSpace.s1)
            }
            if model.familyOnly {
                actionRow(OwnerSwitchText.setUp, icon: "user") { setUp() }
                    .accessibilityIdentifier("owner.setup")
            }
            if let familyRow {
                actionRow(familyRow, icon: "users") { close(then: { model.family.createRequested = false; onFamily() }) }
                    .accessibilityIdentifier("owner.familyPage")
            }
            if createAnother {
                actionRow(OwnerSwitchText.create, icon: "plus") { close(then: { model.family.createRequested = true; onFamily() }) }
                    .accessibilityIdentifier("owner.createFamily")
            }
        }
        .padding(.vertical, AppSpace.s2)
        .frame(width: Self.menuWidth)
        .dynamicTypeSize(...DynamicTypeSize.accessibility1)
        // What a row opens waits until the list has gone, so a sheet never meets the list on its way out.
        .onDisappear { if let chosen { self.chosen = nil; chosen() } }
    }

    /// A space: its name, who it is for under it, then at the trailing end its unread chat count (or a dot for new Today
    /// posts alone) and the open space's check. Every space row keeps the check's place, so the counts line up.
    private func spaceRow(_ title: String, detail: String, selected: Bool, unread: SpaceReadState?, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack(spacing: AppSpace.s2) {
                VStack(alignment: .leading, spacing: 1) {
                    Text(title).font(AppFont.scaled(17)).foregroundStyle(InstantStyle.ink).lineLimit(1).truncationMode(.tail)
                    Text(detail).font(AppFont.ui).foregroundStyle(InstantStyle.muted).lineLimit(1).truncationMode(.tail)
                }
                Spacer(minLength: AppSpace.s2)
                SpaceMenuMarkView(mark: ReadStateRules.spaceMark(unread))
                ImpoIcon("check", size: 17).foregroundStyle(InstantStyle.ink).opacity(selected ? 1 : 0).accessibilityHidden(true)
            }
            .padding(.horizontal, AppSpace.s4).padding(.vertical, AppSpace.s2)
            .frame(minHeight: 56).contentShape(Rectangle())
        }
        .buttonStyle(SpaceMenuRowStyle())
        .accessibilityLabel(ReadStateRules.spaceLabel("\(title), \(detail)", unread))
        .accessibilityAddTraits(selected ? .isSelected : [])
    }

    /// A row about the Family's people or the person's own Impo: an icon and its title.
    private func actionRow(_ title: String, icon: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack(spacing: AppSpace.s3) {
                ImpoIcon(icon, size: 20).foregroundStyle(InstantStyle.ink).accessibilityHidden(true)
                Text(title).font(AppFont.scaled(17)).foregroundStyle(InstantStyle.ink).lineLimit(2)
                Spacer(minLength: 0)
            }
            .padding(.horizontal, AppSpace.s4).frame(minHeight: 48).contentShape(Rectangle())
        }
        .buttonStyle(SpaceMenuRowStyle())
    }

    /// Who a Family is for: its own people, as this device knows them; "Family" while it knows none.
    private func detail(_ owner: String) -> String {
        model.familyPeopleCount(owner).map(OwnerSwitchText.people) ?? FamilyText.family
    }

    /// A space's unread as the last read said (nil is Personal).
    private func unread(_ owner: String?) -> SpaceReadState? { ReadStateRules.space(model.readState.spaces, owner: owner) }

    private static let menuWidth: CGFloat = 288

    /// The Families to switch to: the listed contexts, else the Family read from `/family`, else (before this launch's
    /// list answers) the ones listed last time, else the open one.
    private var familyOwners: [(id: String, name: String)] { model.switchFamilies }

    private func isActive(_ id: String) -> Bool { model.activeOwnerID?.lowercased() == id.lowercased() }

    private var accessibilityLabel: String {
        let look = model.switchLook
        if model.isFamilyContext {
            return [look.name ?? FamilyText.family, look.people.map(OwnerSwitchText.people)].compactMap { $0 }.joined(separator: ", ")
        }
        return look.name.map { "\(FamilyText.personal), only you, with \($0)" } ?? "\(FamilyText.personal), only you"
    }

    private func pick(_ owner: String?) {
        open = false
        model.switchContext(to: owner)
        onChoose()
    }

    private func setUp() {
        close(then: { model.startPersonalSetup(); onChoose() })
    }

    /// Closes the list and then does what the row opens.
    private func close(then action: @escaping () -> Void) {
        chosen = action
        open = false
    }
}

/// The switch's one row, in the centre of Main Chat's top bar and in the sidebar's header (contracts/family-everyday.md,
/// The switch's layout): the picture, 8 pt, the name, 4 pt, the chevron. The name is the only part that gives way: it
/// ends with "…" on one line in the top bar's title style and never shrinks; the picture, the chevron and the gaps keep
/// their size. It carries no unread mark (contracts/family-everyday.md, No unread mark on the switch).
struct SwitchRow: View {
    let look: SwitchLook
    /// A Family draws up to three 24 pt faces; Personal its agent in a 28 pt circle.
    let family: Bool
    var chevron = false

    var body: some View {
        HStack(spacing: 0) {
            SwitchPicture(picture: look.picture, size: family ? Self.faceSize : Self.agentSize, faces: Self.faceLimit)
                .fixedSize()
            // An empty or unknown name leaves only the picture and the chevron.
            if let name = look.name?.trimmingCharacters(in: .whitespacesAndNewlines), !name.isEmpty {
                Text(name).font(AppFont.navigationTitle).foregroundStyle(InstantStyle.ink)
                    .lineLimit(1).truncationMode(.tail)
                    .padding(.leading, AppSpace.s2)
                if chevron { chevronIcon.padding(.leading, AppSpace.s1) }
            } else if chevron {
                chevronIcon.padding(.leading, AppSpace.s2)
            }
        }
        .frame(minHeight: 44).contentShape(Rectangle())
    }

    private var chevronIcon: some View {
        ImpoIcon("chevron-down", size: 12).foregroundStyle(InstantStyle.icon).fixedSize().accessibilityHidden(true)
    }

    static let agentSize: CGFloat = 28
    static let faceSize: CGFloat = 24
    /// The look keeps up to four faces; the bar draws the first three.
    static let faceLimit = 3
}

/// The switch's picture: the agent, the Family's faces, or an empty slot of the same size while this device knows none.
struct SwitchPicture: View {
    let picture: SwitchLook.Picture
    var size: CGFloat = 28
    /// How many faces a Family draws; each overlaps the one before by half.
    var faces = 4
    var body: some View {
        switch picture {
        case .none: Color.clear.frame(width: size, height: size).accessibilityHidden(true)
        case .agent(let index): AssistantAvatar(index: index, size: size)
        case .faces(let people):
            FacePile(names: people.map(\.name), images: people.map(\.imageUrl), size: size, limit: faces, overlap: 0.5)
        }
    }
}

/// A space row's unread in the switch's menu: its unread chat count as a red badge with a white number ("99+" above
/// 99), or a red dot when nothing is unread in chat and Today has new posts (contracts/read-state.md, Spaces).
struct SpaceMenuMarkView: View {
    let mark: ReadStateRules.SpaceMark
    var body: some View {
        switch mark {
        case .none: EmptyView()
        case .dot: Circle().fill(InstantStyle.unreadRed).frame(width: 8, height: 8).accessibilityHidden(true)
        case .count(let text):
            Text(text).font(.system(size: 12, weight: .semibold).monospacedDigit()).foregroundStyle(.white)
                .lineLimit(1).fixedSize()
                .padding(.horizontal, 6).frame(minWidth: 20, minHeight: 20)
                .background(Capsule().fill(InstantStyle.unreadRed))
                .accessibilityHidden(true)
        }
    }
}

/// A menu row's press: the row's background shows while it is held, as in a system menu.
struct SpaceMenuRowStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label.background(configuration.isPressed ? InstantStyle.hover : Color.clear).contentShape(.interaction, Rectangle())
    }
}

struct GroupSettingsButton: View {
    @Environment(AppModel.self) private var model
    let onFamily: () -> Void

    var body: some View {
        CircleButton(symbol: "settings", label: OwnerSwitchText.groupSettings) {
            Haptics.tap()
            model.family.createRequested = false
            onFamily()
        }
        .accessibilityIdentifier("owner.settings")
    }
}

enum OwnerSwitchText {
    static let onlyYou = "Only you"
    static let setUp = "Set up your own Impo"
    static let create = "Create a group"
    static let groupSettings = "Group settings"
    static func people(_ count: Int) -> String {
        switch count {
        case 0: return "Everyone in it"
        case 1: return "1 person"
        default: return "\(count) people"
        }
    }
    static func familyRow(inFamily: Bool, invite: FamilyInvite?, canCreate: Bool) -> String? {
        if inFamily { return nil }
        if let invite { return FamilyText.invitedBy(invite) }
        return canCreate ? create : nil
    }
    /// A second row to create another Family: a super admin who is in one already (in none, `familyRow` creates).
    static func createAnother(inFamily: Bool, canCreate: Bool) -> Bool { inFamily && canCreate }
    static func groupSettingsShown(activeOwner: String?, contexts: [OwnerContext]?, keptRole: String?, read: Family?) -> Bool {
        guard let owner = activeOwner?.lowercased() else { return false }
        let listed: String? = if let contexts { contexts.first { $0.isFamily && $0.ownerId.lowercased() == owner }?.role } else { keptRole }
        let readRole = read?.id.lowercased() == owner ? read?.role : nil
        return (listed ?? readRole)?.lowercased() == "owner"
    }
}

/// Someone with only a Family while it loads, or with a way to try again when it didn't.
struct FamilyLoadingView: View {
    @Environment(AppModel.self) private var model
    var body: some View {
        ZStack {
            InstantBackground().ignoresSafeArea()
            VStack(spacing: AppSpace.s3) {
                if let error = model.family.loadError {
                    Text(error).font(AppFont.body).foregroundStyle(InstantStyle.ink).multilineTextAlignment(.center)
                    Button("Try again") { Task { await model.family.refresh(using: model) } }
                        .buttonStyle(TextButtonStyle()).accessibilityIdentifier("family.loading.retry")
                } else {
                    ProgressView().accessibilityLabel("Opening your group")
                }
            }.padding(AppLayout.pageInset)
        }
    }
}

/// Closes the own-Impo setup that the space switch opened, back to the Family.
struct CloseSetupAction {
    let close: () -> Void
    func callAsFunction() { close() }
}

extension EnvironmentValues {
    @Entry var closeSetup: CloseSetupAction? = nil
}

struct ShareSpacePicker: View {
    @Environment(AppModel.self) private var model
    let spaces: [ShareSpaceRules.Space]
    let choose: (ShareSpaceRules.Space) -> Void
    let cancel: () -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: AppSpace.s2) {
            HStack(alignment: .firstTextBaseline, spacing: AppSpace.s2) {
                Text(ShareSpaceText.title).font(AppFont.rowTitle).foregroundStyle(InstantStyle.ink)
                Spacer(minLength: AppSpace.s2)
                Button(ShareSpaceText.cancel, action: cancel).buttonStyle(TextButtonStyle(fills: false)).fixedSize()
                    .accessibilityIdentifier("share.space.cancel")
            }
            .padding(.horizontal, AppSpace.s3).padding(.top, AppSpace.s5)
            Text(ShareSpaceText.detail).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                .fixedSize(horizontal: false, vertical: true).padding(.horizontal, AppSpace.s3)
            ScrollView {
                LazyVStack(spacing: 0) {
                    ForEach(spaces, id: \.key) { space in row(space) }
                }
            }
        }
        .padding(.horizontal, AppSpace.s2).frame(maxWidth: .infinity, alignment: .leading)
        .dynamicTypeSize(...DynamicTypeSize.accessibility1)
        .accessibilityElement(children: .contain).accessibilityIdentifier("share.space.picker")
    }

    private func row(_ space: ShareSpaceRules.Space) -> some View {
        let look = model.spaceLook(space.ownerId)
        let subtitle = detail(space)
        return Button { Haptics.action(); choose(space) } label: {
            HStack(spacing: AppSpace.s3) {
                SwitchPicture(picture: look.picture, size: space.ownerId == nil ? SwitchRow.agentSize : SwitchRow.faceSize, faces: SwitchRow.faceLimit)
                    .frame(width: Self.pictureWidth, alignment: .leading)
                VStack(alignment: .leading, spacing: 1) {
                    Text(space.name).font(AppFont.scaled(17)).foregroundStyle(InstantStyle.ink).lineLimit(1).truncationMode(.tail)
                    Text(subtitle).font(AppFont.ui).foregroundStyle(InstantStyle.muted).lineLimit(1).truncationMode(.tail)
                }
                Spacer(minLength: AppSpace.s2)
                ImpoIcon("check", size: 17).foregroundStyle(InstantStyle.ink).opacity(space.active ? 1 : 0).accessibilityHidden(true)
            }
            .padding(.horizontal, AppSpace.s3).frame(minHeight: 64).contentShape(Rectangle())
        }
        .buttonStyle(RowPressStyle())
        .accessibilityLabel("\(space.name), \(subtitle)")
        .accessibilityAddTraits(space.active ? .isSelected : [])
        .accessibilityIdentifier(space.ownerId.map { "share.space.\($0.lowercased())" } ?? "share.space.personal")
    }

    private func detail(_ space: ShareSpaceRules.Space) -> String {
        guard let owner = space.ownerId else { return OwnerSwitchText.onlyYou }
        return model.familyPeopleCount(owner).map(OwnerSwitchText.people) ?? FamilyText.family
    }

    private static let pictureWidth = SwitchRow.faceSize * 2
}
