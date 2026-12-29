import SwiftUI
import InstantClient

enum SpacePagePicture {

    enum Kind: Equatable {
        case agent
        case faces([LookPerson])
        case sticker(GroupPicture)
        case personalMark
        case groupMark
    }

    static func kind(_ picture: SwitchLook.Picture, family: Bool) -> Kind {
        switch picture {
        case .agent: .agent
        case .sticker(let picture) where family: .sticker(picture)
        case .faces(let people) where family && !people.isEmpty: .faces(people)
        default: family ? .groupMark : .personalMark
        }
    }
}

struct PersonalMark: View {
    var size: CGFloat

    var body: some View {
        InstantStyle.secondary
            .overlay { ImpoIcon("user", size: (size * 0.46).rounded()).foregroundStyle(InstantStyle.icon) }
            .frame(width: size, height: size)
            .agentPictureShape(size: size)
            .accessibilityHidden(true)
    }
}

struct GroupFaces: View {
    let people: [LookPerson]
    let size: CGFloat

    var body: some View {
        if people.count == 1, let person = people.first {
            PersonAvatar(name: person.name, imageURL: person.imageUrl, size: size, isSelf: person.isSelf == true)
        } else {
            let columns = people.count <= 4 ? 2 : 3
            let rows = (people.count + columns - 1) / columns
            let gap = size / 36
            let side = (size - gap * CGFloat(columns + 1)) / CGFloat(columns)
            VStack(spacing: gap) {
                ForEach(0..<rows, id: \.self) { row in
                    let end = people.count - (rows - row - 1) * columns
                    HStack(spacing: gap) {
                        ForEach(max(0, end - columns)..<end, id: \.self) { index in
                            let person = people[index]
                            PersonAvatar(name: person.name, imageURL: person.imageUrl, size: side, isSelf: person.isSelf == true, tile: true)
                        }
                    }
                }
            }
            .frame(width: size, height: size)
            .background(InstantStyle.secondary)
            .clipShape(RoundedRectangle(cornerRadius: size * 0.2, style: .continuous))
            .accessibilityHidden(true)
        }
    }
}

/// A space row's unread in the switch's menu: its unread chat count as a red badge with a white number ("99+" above
/// 99), or a red dot when nothing is unread in chat and Today has new posts (contracts/read-state.md, Spaces).
struct SpaceMenuMarkView: View {
    let mark: ReadStateRules.SpaceMark
    var muted = false
    var body: some View {
        let fill = muted ? InstantStyle.muted : InstantStyle.unreadRed
        switch mark {
        case .none: EmptyView()
        case .dot: Circle().fill(fill).frame(width: 8, height: 8).accessibilityHidden(true)
        case .count(let text):
            Text(text).font(.system(size: 12, weight: .semibold).monospacedDigit()).foregroundStyle(.white)
                .lineLimit(1).fixedSize()
                .padding(.horizontal, 6).frame(minWidth: 20, minHeight: 20)
                .background(Capsule().fill(fill))
                .accessibilityHidden(true)
        }
    }
}

struct GroupInvitationDot: View {
    static func label(_ count: Int) -> String {
        count > 0 ? String(localized: "Invitations") + " " + String(count) : ""
    }

    var body: some View {
        Circle().fill(InstantStyle.unreadRed).frame(width: 10, height: 10)
            .padding(2).background(InstantStyle.paper, in: Circle())
            .allowsHitTesting(false).accessibilityHidden(true)
    }
}

enum OwnerSwitchText {
    static let join = String(localized: "Join with invite code")
    static let setUp = String(localized: "Set up your own Impo")
    static let create = String(localized: "Create a Circle")
    static let groupSettings = String(localized: "Group settings")
    static func familyRow(inFamily: Bool, invite: FamilyInvite?, canCreate: Bool) -> String? {
        if inFamily { return nil }
        if let invite { return FamilyText.invitedBy(invite) }
        return canCreate ? create : nil
    }
    static func createAnother(inFamily: Bool, canCreate: Bool) -> Bool { inFamily && canCreate }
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
        let access = model.groupWorkAccess(for: space.ownerId)
        let needsPersonal = space.ownerId == nil && model.familyOnly
        let reason = needsPersonal ? OwnerSwitchText.setUp : access.errorDescription
        let unread = ReadStateRules.space(model.readState.spaces, owner: space.ownerId)
        return Button { Haptics.action(); choose(space) } label: {
            HStack(spacing: AppSpace.s3) {
                Group {
                    if Self.showsPersonalMark(space, look: look) {
                        PersonalMark(size: 28)
                    } else {
                        GroupListPicture(picture: look.picture, personal: space.ownerId == nil, size: space.ownerId == nil ? 28 : 40)
                    }
                }
                .frame(width: Self.pictureWidth, alignment: .leading)
                VStack(alignment: .leading, spacing: 1) {
                    Text(space.name).font(AppFont.scaled(17)).foregroundStyle(InstantStyle.ink).lineLimit(1).truncationMode(.tail)
                    if let reason { Text(reason).font(AppFont.ui).foregroundStyle(InstantStyle.muted).lineLimit(2) }
                }
                Spacer(minLength: AppSpace.s2)
                SpaceMenuMarkView(mark: ReadStateRules.spaceMark(unread), muted: unread?.muted == true)
            }
            .padding(.horizontal, AppSpace.s3).frame(minHeight: 64).contentShape(Rectangle())
        }
        .buttonStyle(RowPressStyle(cornerRadius: AppRadii.lg))
        .background(space.active ? InstantStyle.hover : .clear, in: RoundedRectangle(cornerRadius: AppRadii.lg))
        .disabled(needsPersonal || !access.allowsWork)
        .accessibilityLabel(ReadStateRules.spaceLabel(space.name, unread))
        .accessibilityHint(reason ?? "")
        .accessibilityAddTraits(space.active ? .isSelected : [])
        .accessibilityIdentifier(space.ownerId.map { "share.space.\($0.lowercased())" } ?? "share.space.personal")
    }

    static func showsPersonalMark(_ space: ShareSpaceRules.Space, look: SwitchLook) -> Bool {
        space.ownerId == nil && SpacePagePicture.kind(look.picture, family: false) == .personalMark
    }

    private static let pictureWidth: CGFloat = 48
}
