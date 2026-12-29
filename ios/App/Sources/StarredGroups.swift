import SwiftUI
import InstantClient

enum StarredGroupRules {
    static let cell: CGFloat = 60
    static let narrowestCell: CGFloat = 54

    static func toggled(_ owners: [String], _ owner: String) -> [String] {
        let owner = owner.lowercased()
        return owners.contains(owner) ? owners.filter { $0 != owner } : owners + [owner]
    }

    static func restored(_ owners: [String], _ owner: String, at index: Int) -> [String] {
        let owner = owner.lowercased()
        guard !owners.contains(owner) else { return owners }
        var next = owners
        next.insert(owner, at: min(max(0, index), next.count))
        return next
    }

    static func shown(_ owners: [String], in spaces: [ShareSpaceRules.Space]) -> [ShareSpaceRules.Space] {
        owners.compactMap { owner in spaces.first { $0.ownerId?.lowercased() == owner } }
    }

    static func cellWidth(available: CGFloat, count: Int) -> CGFloat {
        guard available > 0, CGFloat(count) * cell > available else { return cell }
        let whole = max(1, (available / narrowestCell - 0.5).rounded(.down))
        return available / (whole + 0.5)
    }
}

@MainActor @Observable
final class StarredGroups {
    struct Removed: Equatable {
        let account: String
        let owner: String
        let index: Int
    }

    static let undoTime: Duration = .seconds(5)
    private var kept: [String: [String]] = [:]
    private(set) var removed: Removed?
    @ObservationIgnored private let defaults: UserDefaults
    @ObservationIgnored private var forgetting: Task<Void, Never>?

    init(defaults: UserDefaults = .standard) { self.defaults = defaults }

    static func key(_ account: String) -> String { "impo.starredGroups." + account }

    func owners(account: String) -> [String] {
        kept[account] ?? defaults.stringArray(forKey: Self.key(account)) ?? []
    }

    func toggle(_ owner: String, account: String) {
        let owner = owner.lowercased(), before = owners(account: account)
        save(StarredGroupRules.toggled(before, owner), account: account)
        forgetting?.cancel()
        removed = before.firstIndex(of: owner).map { Removed(account: account, owner: owner, index: $0) }
        guard removed != nil else { return }
        forgetting = Task { [weak self] in
            try? await Task.sleep(for: Self.undoTime)
            if !Task.isCancelled { self?.removed = nil }
        }
    }

    func undo() {
        guard let removed else { return }
        forgetting?.cancel()
        self.removed = nil
        save(StarredGroupRules.restored(owners(account: removed.account), removed.owner, at: removed.index), account: removed.account)
    }

    private func save(_ owners: [String], account: String) {
        kept[account] = owners
        defaults.set(owners, forKey: Self.key(account))
    }
}

extension AppModel {
    private var starAccount: String { accountScope ?? "local" }

    var starredSpaces: [ShareSpaceRules.Space] {
        StarredGroupRules.shown(starredGroups.owners(account: starAccount), in: shareSpaces)
    }

    var removedStar: StarredGroups.Removed? {
        starredGroups.removed.flatMap { $0.account == starAccount ? $0 : nil }
    }

    func isStarred(_ owner: String?) -> Bool {
        guard let owner else { return false }
        return starredGroups.owners(account: starAccount).contains(owner.lowercased())
    }

    func toggleStar(_ owner: String) {
        withAnimation(.snappy) { starredGroups.toggle(owner, account: starAccount) }
    }

    func undoStarRemoval() {
        withAnimation(.snappy) { starredGroups.undo() }
    }
}

enum StarredGroupText {
    static let star = String(localized: "Star")
    static let unstar = String(localized: "Remove star")
    static let title = String(localized: "Starred Circles")
    static let detail = String(localized: "You choose these Circles, and they stay in this order.")
    static let emptyTitle = String(localized: "Keep your Circles here")
    static let emptyDetail = String(localized: "Tap to choose starred Circles")
    static let add = String(localized: "starStrip.new")
    static let on = String(localized: "Starred")
    static let putBack = String(localized: "starStrip.putBack")

    static func action(_ starred: Bool) -> String { starred ? unstar : star }
}

struct StarMenuButton: View {
    @Environment(AppModel.self) private var model
    let owner: String

    var body: some View {
        let starred = model.isStarred(owner)
        Button { model.toggleStar(owner) } label: {
            ImpoLabel(StarredGroupText.action(starred), icon: starred ? "star-off" : "star")
        }
        .accessibilityIdentifier(starred ? "group.row.unstar" : "group.row.star")
    }
}

struct RoundGroupPicture: View {
    let picture: SwitchLook.Picture
    let size: CGFloat

    var body: some View {
        GroupListPicture(picture: picture, personal: false, size: grid ? size * 0.72 : size)
            .frame(width: size, height: size)
            .background(InstantStyle.secondary, in: Circle())
            .clipShape(Circle())
            .overlay(Circle().strokeBorder(InstantStyle.border, lineWidth: 0.5))
    }

    private var grid: Bool {
        if case .faces(let people) = SpacePagePicture.kind(picture, family: true) { return people.count > 1 }
        return false
    }
}

struct StripCell<Face: View, Label: View>: View {
    var dims = false
    @ViewBuilder let face: Face
    @ViewBuilder let label: Label

    var body: some View {
        VStack(spacing: 6) {
            face.frame(width: 50, height: 50)
            label.font(AppFont.meta).lineLimit(1).truncationMode(.tail)
                .foregroundStyle(dims ? InstantStyle.muted : InstantStyle.ink)
        }
        .padding(.top, 6)
        .frame(maxWidth: .infinity, minHeight: 82, alignment: .top)
        .contentShape(Rectangle())
    }
}

struct StarredGroupsStrip: View {
    static let height: CGFloat = 84

    private enum Entry: Identifiable {
        case group(ShareSpaceRules.Space)
        case undo(String)
        case add

        var id: String {
            switch self {
            case .group(let space): space.key
            case .undo(let owner): "undo:" + owner
            case .add: "add"
            }
        }
    }

    private struct Edges: Equatable {
        var leading = false
        var trailing = false
    }

    @Environment(AppModel.self) private var model
    let showsRewind: Bool
    let open: (ShareSpaceRules.Space) -> Void
    let create: () -> Void
    let openRewind: () -> Void
    @State private var choosing = false
    @State private var width: CGFloat = 0
    @State private var edges = Edges()

    var body: some View {
        let groups = model.shareSpaces.filter { $0.ownerId != nil }
        HStack(alignment: .top, spacing: 0) {
            addMenu.frame(width: 55)
            if showsRewind { GroupListRewindButton(inStrip: true, action: openRewind).frame(width: 55) }
            if groups.isEmpty {
                Spacer(minLength: 0)
            } else {
                Capsule().fill(InstantStyle.borderStrong).opacity(0.6)
                    .frame(width: 1, height: 30).padding(.top, 16).padding(.leading, 5)
                    .accessibilityHidden(true)
                if model.starredSpaces.isEmpty && model.removedStar == nil { empty } else { starred }
            }
        }
        .padding(.leading, AppSpace.s2)
        .frame(maxWidth: .infinity, alignment: .leading)
        .frame(height: Self.height, alignment: .top)
        .dynamicTypeSize(...DynamicTypeSize.xLarge)
        .sheet(isPresented: $choosing) {
            StarredGroupsPicker(groups: groups).environment(model)
                .presentationDetents([.medium, .large]).presentationDragIndicator(.visible).presentationBackground(InstantStyle.paper)
        }
        .accessibilityElement(children: .contain).accessibilityIdentifier("groups.strip")
    }

    private var entries: [Entry] {
        var entries = model.starredSpaces.map(Entry.group)
        if let removed = model.removedStar { entries.insert(.undo(removed.owner), at: min(removed.index, entries.count)) }
        return entries + [.add]
    }

    private var addMenu: some View {
        Menu {
            Button(action: create) { ImpoLabel(OwnerSwitchText.create, icon: "users") }.disabled(!model.useLiveBackend)
            Button { model.startFamilyJoin() } label: { ImpoLabel(String(localized: "Join with a code"), icon: "key-round") }
                .disabled(!model.useLiveBackend)
        } label: {
            StripCell(dims: true) {
                ImpoIcon("plus", size: 20).foregroundStyle(InstantStyle.iconStrong)
                    .frame(width: 50, height: 50).instantGlass(cornerRadius: 25)
            } label: { Text(StarredGroupText.add) }
        }
        .accessibilityLabel("Create or join a Circle").accessibilityIdentifier("groups.add")
    }

    private var empty: some View {
        Button { choosing = true } label: {
            HStack(spacing: 10) {
                StarPlaceholder()
                VStack(alignment: .leading, spacing: 1) {
                    Text(StarredGroupText.emptyTitle).font(AppFont.bodySmall.weight(.semibold)).foregroundStyle(InstantStyle.ink)
                    Text(StarredGroupText.emptyDetail).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                }
                .lineLimit(1).minimumScaleFactor(0.8)
                Spacer(minLength: 0)
            }
            .padding(.leading, 6).padding(.trailing, AppSpace.s2).frame(height: 62).contentShape(Rectangle())
        }
        .buttonStyle(PressStyle()).accessibilityIdentifier("groups.strip.empty")
    }

    private var starred: some View {
        let entries = entries, cell = StarredGroupRules.cellWidth(available: width - 6, count: entries.count)
        return ScrollViewReader { proxy in
            ScrollView(.horizontal) {
                HStack(spacing: 0) {
                    ForEach(entries) { entry in
                        view(entry).frame(width: cell).id(entry.id)
                    }
                }
                .padding(.horizontal, 3)
            }
            .scrollIndicators(.hidden)
            .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { width = $0 }
            .onScrollGeometryChange(for: Edges.self) { geometry in
                Edges(leading: geometry.contentOffset.x > 1,
                      trailing: geometry.contentSize.width - geometry.containerSize.width - geometry.contentOffset.x > 1)
            } action: { _, next in edges = next }
            .mask {
                HStack(spacing: 0) {
                    LinearGradient(colors: [edges.leading ? .clear : .black, .black], startPoint: .leading, endPoint: .trailing).frame(width: 20)
                    Rectangle()
                    LinearGradient(colors: [.black, edges.trailing ? .clear : .black], startPoint: .leading, endPoint: .trailing).frame(width: 28)
                }
            }
            .onChange(of: model.starredSpaces.map(\.key)) { old, new in
                guard new.count > old.count, let added = new.first(where: { !old.contains($0) }) else { return }
                withAnimation(.snappy) { proxy.scrollTo(added, anchor: .center) }
            }
        }
    }

    @ViewBuilder private func view(_ entry: Entry) -> some View {
        switch entry {
        case .group(let space):
            StarredGroupCell(space: space) { open(space) }
        case .undo:
            Button { model.undoStarRemoval() } label: {
                StripCell(dims: true) { StarPlaceholder() } label: { Text(StarredGroupText.putBack).fontWeight(.semibold) }
            }
            .buttonStyle(PressStyle()).accessibilityIdentifier("groups.strip.undo")
        case .add:
            Button { choosing = true } label: {
                StripCell(dims: true) { StarPlaceholder() } label: { Text(StarredGroupText.star) }
            }
            .buttonStyle(PressStyle()).accessibilityLabel(StarredGroupText.title).accessibilityIdentifier("groups.strip.star")
        }
    }
}

private struct StarPlaceholder: View {
    var body: some View {
        Circle().strokeBorder(InstantStyle.borderStrong, style: StrokeStyle(lineWidth: 1.5, dash: [4, 4]))
            .frame(width: 50, height: 50)
            .overlay { ImpoIcon("star", size: 20).foregroundStyle(InstantStyle.attention) }
            .accessibilityHidden(true)
    }
}

private struct StarredGroupCell: View {
    @Environment(AppModel.self) private var model
    let space: ShareSpaceRules.Space
    let open: () -> Void

    var body: some View {
        let unread = ReadStateRules.space(model.readState.spaces, owner: space.ownerId)
        let muted = unread?.muted == true
        Button { Haptics.tap(); open() } label: {
            StripCell {
                RoundGroupPicture(picture: model.spaceLook(space.ownerId).picture, size: 50)
                    .overlay(alignment: .topTrailing) {
                        SpaceMenuMarkView(mark: ReadStateRules.spaceMark(unread), muted: muted)
                            .padding(1.5).background(InstantStyle.paper, in: Capsule()).fixedSize()
                            .opacity(ReadStateRules.spaceMark(unread) == .none ? 0 : 1)
                            .offset(x: 5, y: -4)
                    }
            } label: {
                Text(space.name).fontWeight(unread?.isUnread == true ? .semibold : .regular).padding(.horizontal, 2)
            }
        }
        .buttonStyle(PressStyle())
        .accessibilityLabel([ReadStateRules.spaceLabel(space.name, unread), muted ? GroupMuteText.muted : nil].compactMap { $0 }.joined(separator: ", "))
        .accessibilityIdentifier("groups.strip.\(space.key)")
        .contextMenu {
            if let owner = space.ownerId {
                StarMenuButton(owner: owner)
                Button { model.setGroupMuted(owner, !muted) } label: {
                    ImpoLabel(muted ? GroupMuteText.unmute : GroupMuteText.mute, icon: muted ? "bell" : "bell-off")
                }
            }
        }
    }
}

private struct StarredGroupsPicker: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let groups: [ShareSpaceRules.Space]

    var body: some View {
        VStack(alignment: .leading, spacing: AppSpace.s2) {
            HStack(alignment: .firstTextBaseline, spacing: AppSpace.s2) {
                Text(StarredGroupText.title).font(AppFont.h3).foregroundStyle(InstantStyle.ink).accessibilityAddTraits(.isHeader)
                Spacer(minLength: AppSpace.s2)
                Button("Done") { dismiss() }.buttonStyle(TextButtonStyle(fills: false)).fixedSize()
                    .accessibilityIdentifier("groups.strip.done")
            }
            .padding(.top, AppSpace.s5)
            Text(StarredGroupText.detail).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                .fixedSize(horizontal: false, vertical: true)
            ScrollView {
                LazyVStack(spacing: 0) { ForEach(groups, id: \.key, content: row) }.padding(.bottom, AppSpace.s6)
            }
            .scrollIndicators(.hidden)
        }
        .padding(.horizontal, AppSpace.s5)
        .accessibilityElement(children: .contain).accessibilityIdentifier("groups.strip.picker")
    }

    private func row(_ space: ShareSpaceRules.Space) -> some View {
        let starred = model.isStarred(space.ownerId)
        return Button {
            guard let owner = space.ownerId else { return }
            Haptics.tap()
            model.toggleStar(owner)
        } label: {
            HStack(spacing: AppSpace.s3) {
                RoundGroupPicture(picture: model.spaceLook(space.ownerId).picture, size: 44)
                Text(space.name).font(AppFont.rowTitle).foregroundStyle(InstantStyle.ink).lineLimit(1)
                Spacer(minLength: AppSpace.s2)
                ImpoIcon(starred ? "star.fill" : "star", size: 22)
                    .foregroundStyle(starred ? InstantStyle.attention : InstantStyle.icon)
                    .frame(width: 44, height: 44)
            }
            .frame(minHeight: 60).contentShape(Rectangle())
        }
        .buttonStyle(RowPressStyle())
        .accessibilityLabel(space.name).accessibilityValue(starred ? StarredGroupText.on : "")
        .accessibilityAddTraits(starred ? [.isButton, .isSelected] : .isButton)
        .accessibilityIdentifier("groups.strip.pick.\(space.key)")
    }
}
