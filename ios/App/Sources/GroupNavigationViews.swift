import SwiftUI
import InstantClient

enum ChatHeaderSpeechCue: Equatable {
    case hidden, still, animated

    init(phase: ReadAloudPlayer.Phase, reduceMotion: Bool) {
        switch phase {
        case .idle, .loading: self = .hidden
        case .playing: self = reduceMotion ? .still : .animated
        }
    }
}

struct ChatHeaderSpeechButton<Label: View>: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.scenePhase) private var scenePhase
    let identifier: String
    @ViewBuilder let label: () -> Label

    var body: some View {
        let speech = ReadAloudPlayer.shared
        let cue = ChatHeaderSpeechCue(phase: speech.phase, reduceMotion: reduceMotion || scenePhase != .active)
        if cue != .hidden {
            Button { speech.stop() } label: {
                label().frame(width: 44, height: 44)
            }
            .buttonStyle(GlassCircleButtonStyle(selected: true))
            .overlay {
                if cue == .animated {
                    Circle().strokeBorder(InstantStyle.forest, lineWidth: 1.5)
                        .phaseAnimator([false, true]) { ring, expanded in
                            ring.scaleEffect(expanded ? 1.12 : 0.98).opacity(expanded ? 0.32 : 0.95)
                        } animation: { _ in .easeInOut(duration: 0.55) }
                        .allowsHitTesting(false).accessibilityHidden(true)
                }
            }
            .accessibilityLabel("Stop reading")
            .accessibilityValue("Impo is speaking")
            .accessibilityIdentifier(identifier)
        }
    }
}

struct GroupWorkNotice: View {
    let access: GroupWorkAccess

    var body: some View {
        if let message = access.errorDescription {
            Text(message).font(AppFont.ui).foregroundStyle(InstantStyle.muted)
                .fixedSize(horizontal: false, vertical: true).accessibilityIdentifier("group.workNotice")
        }
    }
}

struct GroupListView: View {
    @Environment(AppModel.self) private var model
    @Environment(ConversationsModel.self) private var tasks
    @Environment(GadgetsModel.self) private var gadgets
    @Environment(ListeningModel.self) private var listening
    @Environment(ClientPermissions.self) private var permissions
    @Environment(\.openURL) private var openURL
    @Environment(\.scenePhase) private var phase
    @State private var notification: NotificationPermission?
    let selected: GroupRoute?
    let open: (ShareSpaceRules.Space) -> Void
    let destination: (GroupRoute) -> Void
    let openRewind: () -> Void
    let homeAsk: HomeAsk
    var showsMe = true
    var revealPendingInvites = false

    private var notificationAccount: String? {
        guard model.useLiveBackend, model.joinSignedIn || model.hasKeptAccountSession else { return nil }
        return model.accountScope
    }

    private var rows: [GroupListRules.Row] {
        let invitations = !model.family.invites.isEmpty || model.family.offeredSwitch != nil
        return GroupListRules.rows(model.shareSpaces, invitations: invitations)
    }

    var body: some View {
        let rows = rows
        let personal = rows.first.flatMap(\.space).flatMap { $0.ownerId == nil ? $0 : nil }
        let pinsInvitations = showsMe && !model.family.invites.isEmpty
        let circles = rows.dropFirst(personal == nil ? 0 : 1).filter { !pinsInvitations || $0 != .invitations }
        let showGuide = !model.familyOnly && personal != nil
            && GroupListRules.showsInvite(model.shareSpaces, known: model.shareSpacesKnown, canCreate: model.family.canCreate)
        let showsPersonal = !showsMe || model.familyOnly
        ScrollViewReader { proxy in
            VStack(spacing: 0) {
                if showsMe { strip } else { toolbar }
                if pinsInvitations {
                    invitationsRow.paperSurface(cornerRadius: AppRadii.xl).padding(.horizontal, AppSpace.s3)
                }
                ScrollView {
                    VStack(alignment: .leading, spacing: 0) {
                        Color.clear.frame(height: 0).id(Self.top)
                        if notificationAccount != nil, notification == .notDetermined || notification == .denied {
                            notificationRow.padding(.bottom, AppSpace.s2)
                        }
                        if let personal, showsPersonal {
                            chatRow(personal).paperSurface(cornerRadius: AppRadii.xl)
                        }
                        if showsMe {
                            circleHeader.padding(.top, showsPersonal && personal != nil ? AppSpace.s2 : 0)
                        } else if showGuide || !circles.isEmpty {
                            Text("Circle").font(AppFont.ui.weight(.semibold)).foregroundStyle(InstantStyle.muted)
                                .padding(.horizontal, AppSpace.s1).padding(.top, personal == nil ? AppSpace.s2 : AppSpace.s5)
                                .padding(.bottom, AppSpace.s2)
                                .accessibilityAddTraits(.isHeader).accessibilityIdentifier("groups.circle")
                        }
                        if !circles.isEmpty {
                            LazyVStack(spacing: 0) {
                                ForEach(circles) { row in
                                    if row.id != circles.first?.id {
                                        Divider().padding(.leading, 48 + 2 * AppSpace.s3)
                                    }
                                    switch row {
                                    case .space(let space):
                                        chatRow(space)
                                    case .invitations:
                                        invitationsRow
                                    }
                                }
                            }.paperSurface(cornerRadius: AppRadii.xl)
                        }
                        if showGuide {
                            CircleGuide(create: { destination(.create) }, join: join)
                                .padding(.top, circles.isEmpty ? 0 : AppSpace.s3)
                        }
                        if !model.familyOnly, personal != nil,
                           GroupListRules.showsGadgetShop(model.shareSpaces, known: model.shareSpacesKnown,
                                                          hasProducts: !GadgetShopStore.shared.products.isEmpty) {
                            GadgetShopOffer().padding(.top, AppSpace.s5)
                        }
                        if let error = model.family.loadError {
                            Text(error).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
                                .padding(AppSpace.s3)
                            Button("Try again") { Task { await model.family.refresh(using: model) } }
                                .buttonStyle(SecondaryButtonStyle())
                        }
                        if !model.stranded.isEmpty {
                            listAction(String(localized: "Unsynced Group work"), icon: "circle-alert") { destination(.groupWorkRecovery) }
                                .accessibilityIdentifier("groups.unsynced")
                        }
                    }.padding(.horizontal, AppSpace.s3).padding(.top, AppSpace.s2)
                }.scrollIndicators(.hidden)
                    .onChange(of: revealPendingInvites) {
                        withAnimation(.snappy) { proxy.scrollTo(Self.top, anchor: .top) }
                    }
                    .refreshable {
                        async let families: Void = model.family.refresh(using: model)
                        await model.syncAccountMessages(followUpIfRunning: true)?.value
                        await families
                    }
            }
            .safeAreaInset(edge: .bottom, spacing: 0) {
                VStack(spacing: AppSpace.s2) {
                    ListeningNoticeBanner(restart: {
                        openRewind()
                    }).padding(.horizontal, AppSpace.s3)
                    if showsMe {
                        GroupListDock(ask: homeAsk, settings: { destination(.me) })
                    }
                }
            }
        }
        .background(InstantBackground())
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("groups.list")
        .task(id: model.accountScope) { await model.family.refreshAccount(using: model, ifStale: true) }
        .task(id: GroupListRules.showsGadgetShop(model.shareSpaces, known: model.shareSpacesKnown, hasProducts: true)) {
            if GroupListRules.showsGadgetShop(model.shareSpaces, known: model.shareSpacesKnown, hasProducts: true) {
                await GadgetShopStore.shared.refresh(ifOlderThan: 600)
            }
        }
        .task(id: phase == .active ? notificationAccount : nil) {
            if phase == .active, let account = notificationAccount { await refreshNotification(for: account) }
        }
    }

    private func chatRow(_ space: ShareSpaceRules.Space) -> some View {
        GroupListRow(space: space, name: groupName(space), status: status(space), showsStars: showsMe,
                     selected: !showsMe && selected == .entry(for: space.ownerId)) {
            Haptics.tap()
            if space.ownerId == nil && model.familyOnly { model.startPersonalSetup() }
            else { open(space) }
        }
    }

    private var invitationsRow: some View {
        listAction(String(localized: "Invitations"), icon: "mail", count: model.family.invites.count,
                   detail: model.family.invites.count == 1 ? model.family.invites.first.map(FamilyText.invitedBy) : nil) {
            destination(.invitations(nil))
        }
        .accessibilityIdentifier("groups.invitations")
    }

    private var notificationRow: some View {
        Button {
            guard let account = notificationAccount else { return }
            Task {
                await permissions.enableNotifications { openURL($0) }
                await refreshNotification(for: account)
            }
        } label: {
            HStack(spacing: AppSpace.s2) {
                ImpoIcon("bell.slash", size: 17).accessibilityHidden(true)
                Text("Notifications are off")
                Spacer(minLength: AppSpace.s2)
                Text("Turn on").fontWeight(.semibold).foregroundStyle(InstantStyle.forest)
            }
            .font(AppFont.ui).foregroundStyle(InstantStyle.ink)
            .padding(.horizontal, AppSpace.s3).frame(minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(RowPressStyle()).paperSurface()
        .disabled(permissions.requestingNotifications)
        .accessibilityIdentifier("groups.notificationsOff")
    }

    private func refreshNotification(for account: String) async {
        let status = await permissions.notificationStatus()
        guard !Task.isCancelled, notificationAccount == account, phase == .active else { return }
        notification = status
    }

    private func groupName(_ space: ShareSpaceRules.Space) -> String {
        space.ownerId == nil ? model.assistantName : space.name
    }

    private func status(_ space: ShareSpaceRules.Space) -> String? {
        if space.ownerId == nil, model.familyOnly { return OwnerSwitchText.setUp }
        if space.ownerId == nil, listening.isListening {
            return listening.pausedAt == nil ? String(localized: "Rewind recording") : String(localized: "Paused")
        }
        if space.active, tasks.tasks.contains(where: { $0.isRunning && !gadgets.conversationIDs.contains($0.id) }) {
            return String(localized: "\(model.assistantName) is working on a task")
        }
        return nil
    }

    private static let top = "groups.top"

    private var showsRewind: Bool { !model.familyOnly || listening.isListening }

    private var strip: some View {
        StarredGroupsStrip(showsRewind: showsRewind, open: open, create: { destination(.create) }, openRewind: openRewind)
    }

    private var circleHeader: some View {
        HStack(spacing: AppSpace.s2) {
            Text("Circle").font(AppFont.ui.weight(.semibold)).foregroundStyle(InstantStyle.muted)
                .accessibilityAddTraits(.isHeader).accessibilityIdentifier("groups.circle")
            Spacer(minLength: AppSpace.s2)
            GroupListSyncIndicator()
        }
        .padding(.horizontal, AppSpace.s1).frame(minHeight: 44)
    }

    private var toolbar: some View {
        HStack(spacing: AppSpace.s2) {
            if showsRewind { GroupListRewindButton(action: openRewind) }
            else { Color.clear.frame(width: 44, height: 44).allowsHitTesting(false) }
            GroupListSyncIndicator().frame(maxWidth: .infinity)
            Menu {
                Button { destination(.create) } label: {
                    ImpoLabel(OwnerSwitchText.create, icon: "users")
                }.disabled(!model.useLiveBackend)
                Button(action: join) { ImpoLabel(String(localized: "Join with a code"), icon: "key-round") }
                    .disabled(!model.useLiveBackend)
            } label: {
                toolbarIcon { ImpoIcon("plus", size: 19) }
            }.accessibilityLabel("Create or join a Circle").accessibilityIdentifier("groups.add")
        }.frame(minHeight: 44).padding(.horizontal, AppSpace.s3).padding(.top, AppSpace.s2)
    }

    private func toolbarIcon<Icon: View>(@ViewBuilder _ icon: () -> Icon) -> some View {
        icon().foregroundStyle(InstantStyle.iconStrong).frame(width: 44, height: 44)
            .instantGlass(cornerRadius: 22).contentShape(Circle())
    }

    private func join() {
        model.startFamilyJoin()
    }

    private func listAction(_ title: String, icon: String, count: Int = 0, detail: String? = nil, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack(alignment: .center, spacing: AppSpace.s3) {
                if count > 0 {
                    ImpoIcon(icon, size: 21).foregroundStyle(.white).frame(width: 40, height: 40)
                        .background(InstantStyle.unreadRed, in: Circle())
                        .overlay(alignment: .topTrailing) { GroupInvitationDot().offset(x: 2, y: -2) }
                        .accessibilityHidden(true)
                } else {
                    ImpoIcon(icon, size: 21).accessibilityHidden(true)
                }
                VStack(alignment: .leading, spacing: AppSpace.s1) {
                    Text(title).font(AppFont.rowTitle).fontWeight(count > 0 ? .semibold : nil)
                    if let detail { Text(detail).font(AppFont.meta).foregroundStyle(InstantStyle.muted) }
                }
                Spacer(minLength: AppSpace.s1)
                if let badge = ReadStateRules.badgeText(count: count) { SpaceMenuMarkView(mark: .count(badge)) }
                ImpoIcon("chevron-right", size: 15).accessibilityHidden(true)
            }.padding(.horizontal, AppSpace.s3).padding(.vertical, count > 0 ? AppSpace.s3 : 0)
                .frame(minHeight: 52).background(InstantStyle.unreadRed.opacity(count > 0 ? 0.08 : 0), in: RoundedRectangle(cornerRadius: AppRadii.lg))
                .contentShape(Rectangle())
        }.foregroundStyle(InstantStyle.ink).buttonStyle(RowPressStyle())
            .accessibilityValue(count > 0 ? String(count) : "")
    }
}

private struct CircleGuide: View {
    let create: () -> Void
    let join: () -> Void

    var body: some View {
        VStack(spacing: AppSpace.s4) {
            HStack(spacing: -8) {
                scene("SceneTravel", fill: InstantStyle.orangePaper, angle: -12)
                ImpoHomeMark(size: 68).rotationEffect(.degrees(-3)).zIndex(1)
                    .shadow(color: InstantStyle.edgeShadow, radius: 6, y: 3)
                ToymixMark(size: 52).rotationEffect(.degrees(12)).offset(y: 6)
                    .shadow(color: InstantStyle.edgeShadow, radius: 5, y: 3)
            }
            .frame(height: 80).accessibilityHidden(true)
            VStack(spacing: AppSpace.s2) {
                Text("Better together")
                    .font(AppFont.h2).foregroundStyle(InstantStyle.ink).accessibilityAddTraits(.isHeader)
                Text("Each Circle has its own agent. You and your friends can ask one to plan a trip and another to host a quiz.")
                    .font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
            }
            .multilineTextAlignment(.center).fixedSize(horizontal: false, vertical: true)
            VStack(spacing: AppSpace.s1) {
                Button(action: create) {
                    ImpoLabel(String(localized: "Create a Circle"), icon: "user-plus")
                }
                .buttonStyle(PrimaryButtonStyle()).accessibilityIdentifier("groups.inviteFirst")
                Button(action: join) {
                    Text("Join with a code").font(AppFont.ui.weight(.semibold))
                        .frame(maxWidth: .infinity, minHeight: 44).contentShape(Rectangle())
                }
                .buttonStyle(.plain).foregroundStyle(InstantStyle.forest).accessibilityIdentifier("groups.joinByCode")
            }
        }
        .padding(.horizontal, AppSpace.s5).padding(.top, AppSpace.s6).padding(.bottom, AppSpace.s2)
        .frame(maxWidth: .infinity).paperSurface(cornerRadius: AppRadii.xl)
        .accessibilityElement(children: .contain).accessibilityIdentifier("groups.circleGuide")
    }

    private func scene(_ name: String, fill: Color, angle: Double) -> some View {
        Image(name).renderingMode(.original).resizable().scaledToFit()
            .frame(width: 43, height: 43)
            .frame(width: 56, height: 56)
            .background(fill, in: RoundedRectangle(cornerRadius: AppRadii.lg, style: .continuous))
            .overlay(RoundedRectangle(cornerRadius: AppRadii.lg).strokeBorder(InstantStyle.frostedCardEdge, lineWidth: 1))
            .rotationEffect(.degrees(angle)).offset(y: 6)
    }
}

enum GroupListSyncStatus: Equatable {
    case idle, receiving, notConnected

    static func of(live: Bool, networkAvailable: Bool?, accountConnectionAvailable: Bool?, showSync: Bool) -> Self {
        guard live else { return .idle }
        if networkAvailable == false || accountConnectionAvailable == false { return .notConnected }
        return showSync ? .receiving : .idle
    }
}

struct CatchUpSyncTiming {
    private(set) var shownAt: ContinuousClock.Instant?

    mutating func update(startedAt: ContinuousClock.Instant?, now: ContinuousClock.Instant) -> ContinuousClock.Instant? {
        let showAt = startedAt.map { $0 + .milliseconds(600) }
        if let showAt, now >= showAt {
            if shownAt == nil { shownAt = now }
            return nil
        }
        if let shownAt {
            let hideAt = shownAt + .seconds(1)
            if now < hideAt { return hideAt }
            self.shownAt = nil
        }
        return showAt
    }
}

struct CatchUpSyncIndicator<Content: View>: View {
    @Environment(AppModel.self) private var model
    let enabled: Bool
    @ViewBuilder let content: (Bool) -> Content
    @State private var timing = CatchUpSyncTiming()

    private struct Input: Equatable {
        let startedAt: ContinuousClock.Instant?
        let enabled: Bool
    }

    var body: some View {
        let startedAt = enabled ? model.mainChatSync.catchUpStartedAt : nil
        content(enabled && timing.shownAt != nil)
            .task(id: Input(startedAt: startedAt, enabled: enabled)) {
                guard !Task.isCancelled else { return }
                guard enabled else { timing = CatchUpSyncTiming(); return }
                while let deadline = timing.update(startedAt: model.mainChatSync.catchUpStartedAt, now: .now) {
                    do { try await Task.sleep(until: deadline) } catch { return }
                    guard !Task.isCancelled else { return }
                }
            }
    }
}

private struct GroupListSyncIndicator: View {
    @Environment(AppModel.self) private var model
    @Environment(ListeningModel.self) private var listening

    var body: some View {
        let accountAvailable = model.accountNotConnected ? false : model.sync.accountConnectionAvailable
        let connected = listening.networkPathAvailable != false && accountAvailable != false
        CatchUpSyncIndicator(enabled: model.useLiveBackend && connected) { receiving in
            let status = GroupListSyncStatus.of(live: model.useLiveBackend, networkAvailable: listening.networkPathAvailable,
                                                accountConnectionAvailable: accountAvailable, showSync: receiving)
            line(status)
        }
        .id(model.accountScope)
    }

    private func line(_ status: GroupListSyncStatus) -> some View {
        ZStack {
            Label { Text("Not connected") } icon: { ImpoIcon("refresh-cw", size: 13) }.hidden().accessibilityHidden(true)
            Label { Text("Receiving…") } icon: { ImpoIcon("refresh-cw", size: 13) }.hidden().accessibilityHidden(true)
            switch status {
            case .idle:
                EmptyView()
            case .receiving:
                HStack(spacing: AppSpace.s1) {
                    ProgressView().controlSize(.mini).accessibilityHidden(true)
                    Text("Receiving…")
                }
                .accessibilityIdentifier("groups.syncStatus")
            case .notConnected:
                Button {
                    model.retryConnection { model.syncAccountMessages(followUpIfRunning: true) }
                } label: {
                    Label { Text("Not connected") } icon: { ImpoIcon("refresh-cw", size: 13) }
                        .frame(minWidth: 44, minHeight: 44)
                }
                .buttonStyle(.plain).accessibilityHint("Reload")
                .accessibilityIdentifier("groups.syncStatus")
            }
        }
        .font(AppFont.meta).foregroundStyle(InstantStyle.muted).lineLimit(2)
        .frame(minHeight: 44)
    }
}

private struct GroupListDock: View {
    @Environment(AppModel.self) private var model
    @State private var dock = ComposerPlace()
    let ask: HomeAsk
    let settings: () -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: AppSpace.s3) {
            if !model.familyOnly {
                HomeAskNotice(voice: ask.voice)
                HomeImpoBubble(open: ask.open)
            }
            HStack(alignment: .center, spacing: model.familyOnly ? AppSpace.s6 : AppSpace.s2) {
                impo
                if !model.familyOnly { HomeAskBar(ask: ask, dock: dock) }
                Button { Haptics.tap(); settings() } label: {
                    ImpoIcon("settings", size: 22).foregroundStyle(InstantStyle.iconStrong)
                        .frame(width: 52, height: 52).instantGlass(cornerRadius: 26)
                }.buttonStyle(DockPressStyle())
                    .accessibilityLabel("Me, Settings").accessibilityIdentifier("groups.me")
            }
            .frame(maxWidth: .infinity)
            .background(dock.allowsHitTesting(false).accessibilityHidden(true))
        }
        .frame(maxWidth: 560)
        .padding(.horizontal, AppSpace.s3).padding(.top, AppSpace.s1).padding(.bottom, AppSpace.s1)
        .frame(maxWidth: .infinity)
        .accessibilityElement(children: .contain).accessibilityIdentifier("groups.dock")
    }

    private var impo: some View {
        let unread = ReadStateRules.space(model.readState.spaces, owner: nil)
        return Button { Haptics.tap(); ask.open() } label: {
            ImpoHomeMark(size: 52).clipShape(Circle())
                .overlay(Circle().strokeBorder(InstantStyle.glassEdge, lineWidth: 1))
                .shadow(color: InstantStyle.floatShadow, radius: 8, y: 4)
                .overlay(alignment: .topTrailing) {
                    SpaceMenuMarkView(mark: ReadStateRules.spaceMark(unread)).offset(x: 4, y: -2).allowsHitTesting(false)
                }
        }.buttonStyle(DockPressStyle())
            .accessibilityLabel(ReadStateRules.spaceLabel(model.assistantName, unread))
            .accessibilityValue(model.familyOnly ? OwnerSwitchText.setUp : "")
            .accessibilityIdentifier("groups.dock.impo")
    }
}

private struct DockPressStyle: ButtonStyle {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    func makeBody(configuration: Configuration) -> some View {
        configuration.label.contentShape(.interaction, Circle())
            .scaleEffect(configuration.isPressed && !reduceMotion ? 0.86 : 1)
            .opacity(configuration.isPressed && reduceMotion ? 0.7 : 1)
            .animation(.spring(response: 0.3, dampingFraction: 0.55), value: configuration.isPressed)
    }
}

struct GroupListRewindButton: View {
    @Environment(ListeningModel.self) private var listening
    var inStrip = false
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            if inStrip {
                StripCell(dims: !listening.isListening) {
                    Group {
                        if listening.isStarting && !listening.isListening { ProgressView() }
                        else { RewindMark(size: 38) }
                    }
                    .frame(width: 50, height: 50).instantGlass(cornerRadius: 25)
                    .overlay(alignment: .topTrailing) {
                        if listening.isListening {
                            Circle().fill(listening.pausedAt == nil ? InstantStyle.record : InstantStyle.muted)
                                .frame(width: 14, height: 14)
                                .overlay(Circle().strokeBorder(InstantStyle.paperElevated, lineWidth: 2))
                                .accessibilityHidden(true)
                        }
                    }
                } label: {
                    if let countdown = listening.activeRewind?.countdown {
                        Text(timerInterval: countdown, countsDown: true).fontWeight(.semibold).monospacedDigit()
                            .multilineTextAlignment(.center).minimumScaleFactor(0.8)
                    } else { Text("Rewind") }
                }
            } else if let recording = listening.activeRewind {
                HStack(spacing: AppSpace.s1) {
                    Circle().fill(InstantStyle.record).frame(width: 8, height: 8).accessibilityHidden(true)
                    if let countdown = recording.countdown {
                        Text(timerInterval: countdown, countsDown: true).monospacedDigit()
                    } else { RewindMark(size: 22) }
                }
                .font(AppFont.meta.weight(.semibold)).fixedSize()
                .padding(.horizontal, AppSpace.s2).frame(minWidth: 44, minHeight: 44)
                .instantGlass(cornerRadius: 22)
            } else {
                Group {
                    if listening.isStarting { ProgressView().controlSize(.small) }
                    else { RewindMark(size: 28) }
                }.frame(width: 44, height: 44).instantGlass(cornerRadius: 22)
            }
        }.buttonStyle(PressStyle()).foregroundStyle(InstantStyle.ink)
            .disabled(listening.isStarting && !listening.isListening)
            .accessibilityLabel(title).accessibilityValue(timer)
            .accessibilityIdentifier("groups.rewind")
    }

    private var title: String {
        if listening.pausedAt != nil { return String(localized: "Rewind paused") }
        if listening.isListening { return String(localized: "Rewind in progress") }
        return listening.isStarting ? String(localized: "Starting…") : String(localized: "Rewind")
    }

    private var timer: Text {
        guard let countdown = listening.activeRewind?.countdown else { return Text("") }
        return Text(timerInterval: countdown, countsDown: true)
    }
}

private struct GroupListRow: View {
    @Environment(AppModel.self) private var model
    let space: ShareSpaceRules.Space
    let name: String
    let status: String?
    let showsStars: Bool
    let selected: Bool
    let open: () -> Void
    @State private var saved: (scope: String, preview: GroupPreview?)?
    @ScaledMetric(relativeTo: .body) private var rowHeight: CGFloat = 76
    private var personal: Bool { space.ownerId == nil }
    private var scope: String? { model.groupPreviewScope(space.ownerId) }

    private var preview: GroupPreview? {
        if space.active, let current = GroupPreview(model.messages.last) { return current }
        if let scope, saved?.scope == scope { return saved?.preview }
        return nil
    }

    private struct CacheKey: Equatable {
        let scope: String?
        let active: Bool
        let hasLocalPreview: Bool
    }

    var body: some View {
        let unread = ReadStateRules.space(model.readState.spaces, owner: space.ownerId)
        let lastMessage = model.groupLastMessage(space.ownerId, read: unread)
        let preview = if let lastMessage {
            GroupPreview.projected(lastMessage, outgoing: scope.map { model.groupOutgoingPreviews(space.ownerId, scope: $0) } ?? [],
                                   personal: personal, viewerID: model.groupPreviewViewerID)
        } else { self.preview }
        let time = preview?.date.map { $0.formatted(Calendar.current.isDateInToday($0) ? .dateTime.hour().minute() : .dateTime.month(.abbreviated).day()) }
        let muted = !personal && unread?.muted == true
        let line = GroupRowPreview.of(mentioned: !personal && unread?.mentioned == true, draft: model.groupDraft(space.ownerId, active: space.active))
        let shownLine = GroupRowPreviewText.shows(line, message: preview?.text)
        let boosted = !personal && model.groupBoosted(space.ownerId) == true
        let starred = showsStars && model.isStarred(space.ownerId)
        return Button(action: open) {
            HStack(alignment: .center, spacing: AppSpace.s3) {
                if personal {
                    ImpoHomeMark(size: 48)
                } else {
                    GroupListPicture(picture: model.spaceLook(space.ownerId).picture, personal: false, boosted: boosted)
                }
                VStack(alignment: .leading, spacing: AppSpace.s1) {
                    HStack(alignment: .firstTextBaseline, spacing: AppSpace.s2) {
                        Text(name).font(AppFont.rowTitle).foregroundStyle(InstantStyle.ink).lineLimit(1)
                        if starred {
                            ImpoIcon("star.fill", size: 12).foregroundStyle(InstantStyle.attention)
                                .accessibilityHidden(true).accessibilityIdentifier("group.row.starred")
                        }
                        if muted {
                            ImpoIcon("bell-off", size: 13).foregroundStyle(InstantStyle.muted)
                                .accessibilityHidden(true).accessibilityIdentifier("group.row.muted")
                        }
                        Spacer(minLength: 0)
                        if let time {
                            Text(time)
                                .font(AppFont.meta).foregroundStyle(InstantStyle.muted).lineLimit(1)
                        }
                        if !shownLine { marks(unread, muted: muted) }
                    }
                    if shownLine {
                        HStack(spacing: AppSpace.s2) {
                            GroupRowPreviewText(preview: line, message: preview?.text)
                            Spacer(minLength: 0)
                            marks(unread, muted: muted)
                        }
                    }
                }
            }.padding(.horizontal, AppSpace.s3).padding(.vertical, AppSpace.s3)
                .frame(minHeight: rowHeight, alignment: .leading).contentShape(Rectangle())
        }.buttonStyle(RowPressStyle(cornerRadius: AppRadii.lg))
            .background(selected ? InstantStyle.hover : .clear,
                        in: RoundedRectangle(cornerRadius: AppRadii.lg))
            .accessibilityLabel([ReadStateRules.spaceLabel(boosted ? BoostText.pictureLabel(name) : name, unread),
                                 starred ? StarredGroupText.on : nil, muted ? GroupMuteText.muted : nil].compactMap { $0 }.joined(separator: ", "))
            .accessibilityValue([time, GroupRowPreviewText.spoken(line, message: preview?.text), status].compactMap { $0 }.joined(separator: ", "))
            .accessibilityAddTraits(selected ? .isSelected : [])
            .accessibilityIdentifier(personal ? "owner.personal" : "owner.family.\(space.key)")
            .contextMenu {
                if let owner = space.ownerId {
                    if showsStars { StarMenuButton(owner: owner) }
                    Button { model.setGroupMuted(owner, !muted) } label: {
                        ImpoLabel(muted ? GroupMuteText.unmute : GroupMuteText.mute, icon: muted ? "bell" : "bell-off")
                    }
                    .accessibilityIdentifier(muted ? "group.row.unmute" : "group.row.mute")
                }
            }
            .task(id: CacheKey(scope: scope, active: space.active, hasLocalPreview: lastMessage != nil)) {
                guard let scope else { saved = nil; return }
                if lastMessage != nil {
                    saved = nil
                    model.chatOutbox.restore(scope)
                    return
                }
                let result = await Task.detached(priority: .utility) { GroupPreview.cached(scope: scope) }.value
                if !Task.isCancelled, self.scope == scope { saved = (scope, result) }
            }
    }

    @ViewBuilder private func marks(_ unread: SpaceReadState?, muted: Bool) -> some View {
        if let status {
            Text(status).font(AppFont.meta).lineLimit(1).foregroundStyle(InstantStyle.muted)
                .padding(.horizontal, AppSpace.s2).background(InstantStyle.secondary, in: Capsule())
                .layoutPriority(-1).accessibilityHidden(true)
        }
        SpaceMenuMarkView(mark: ReadStateRules.spaceMark(unread), muted: muted)
    }
}

struct ImpoHomeMark: View {
    let size: CGFloat

    var body: some View {
        Image("ImpoHomeAvatar").renderingMode(.original).resizable()
            .frame(width: size, height: size).agentPictureShape(size: size)
            .accessibilityHidden(true)
    }
}

struct ToymixMark: View {
    let size: CGFloat

    var body: some View {
        Image("ToymixMark").renderingMode(.original).resizable()
            .frame(width: size, height: size)
            .clipShape(RoundedRectangle(cornerRadius: size * 0.23, style: .continuous))
            .accessibilityHidden(true)
    }
}

struct GroupListPicture: View {
    let picture: SwitchLook.Picture
    let personal: Bool
    var size: CGFloat = 48
    var boosted = false
    var moment: Int?

    var body: some View {
        let kind = SpacePagePicture.kind(picture, family: !personal)
        drawn(kind).modifier(BoostRing(boosted: boosted && !personal, size: size, round: Self.isOneFace(kind), moment: personal ? nil : moment))
    }

    private static func isOneFace(_ kind: SpacePagePicture.Kind) -> Bool {
        if case .faces(let people) = kind { return people.count == 1 }
        return false
    }

    @ViewBuilder private func drawn(_ kind: SpacePagePicture.Kind) -> some View {
        switch kind {
        case .agent: AssistantAvatar(size: size).accessibilityHidden(true)
        case .faces(let people): GroupFaces(people: people, size: size)
        case .sticker(let picture): GroupStickerPicture(picture: picture, size: size)
        case .personalMark: PersonalMark(size: size)
        case .groupMark: FamilyMark(size: size / 2).frame(width: size, height: size).accessibilityHidden(true)
        }
    }
}

extension GroupTab {
    var title: String {
        switch self {
        case .chat: String(localized: "Chat")
        case .moments: FeatureNames.moments
        case .tasks: String(localized: "Tasks")
        case .files: String(localized: "Files")
        case .members: String(localized: "Members")
        case .locations: String(localized: "Member locations")
        case .toymix: String(localized: "Toymix")
        case .rewind: String(localized: "Rewind")
        case .gadgets: String(localized: "Gadgets")
        case .agent: String(localized: "Agent")
        }
    }

    @ViewBuilder func icon(size: CGFloat) -> some View {
        switch self {
        case .tasks: ImpoIcon("square-check-big", size: size)
        case .files: ImpoIcon("folder", size: size)
        case .members: ImpoIcon("users", size: size)
        case .locations: ImpoIcon("map-pin", size: size)
        case .toymix: ToymixMark(size: size + 6)
        case .rewind: RewindMark(size: size + 4)
        case .gadgets: ImpoIcon("waypoints", size: size)
        case .agent: ImpoHomeMark(size: size + 6)
        case .chat, .moments: EmptyView()
        }
    }
}

extension ChatAgentStatus {
    @MainActor static func read(_ model: AppModel, network: Bool?, activity: GroupTaskActivity?) -> Self {
        let connected = model.chatConnectionStatus(networkAvailable: network) == nil ? model.sync.accountConnectionAvailable : false
        return current(connected: connected, access: model.groupWorkAccess,
                       working: model.isThinking || model.activeSubmission != nil || (activity?.running ?? 0) > 0)
    }

    var label: String {
        switch self {
        case .ready: String(localized: "Online")
        case .disconnected: String(localized: "Not connected")
        case .unavailable: String(localized: "Invite someone to start chatting.")
        case .working: String(localized: "Working…")
        case .unknown: String(localized: "Connecting…")
        }
    }

    var color: Color {
        switch self {
        case .ready: InstantStyle.success
        case .working: InstantStyle.attention
        default: InstantStyle.tertiary
        }
    }
}

struct ChatAgentPicture: View {
    let size: CGFloat

    var body: some View { ImpoHomeMark(size: size) }
}

struct ChatAgentButton: View {
    @Environment(AppModel.self) private var model
    @Environment(ListeningModel.self) private var listening
    @Environment(\.verticalSizeClass) private var height
    @Environment(\.dynamicTypeSize) private var typeSize
    let activity: GroupTaskActivity?
    let open: () -> Void

    var body: some View {
        let status = ChatAgentStatus.read(model, network: listening.networkPathAvailable, activity: activity)
        let name = model.activeFamilyName ?? model.groupAgentName
        let boosted = model.isFamilyContext ? model.groupBoosted(model.activeOwnerID) : nil
        let boostLabel = boosted.map { $0 ? BoostText.boosted : BoostText.notBoosted } ?? BoostText.boost
        let compact = height == .compact
        let stack = compact ? AnyLayout(HStackLayout(spacing: -4)) : AnyLayout(VStackLayout(spacing: -7))
        let size: CGFloat = compact ? 48 : 70
        return Button(action: open) {
            stack {
                ChatAgentPicture(size: size)
                    .clipShape(Circle())
                    .overlay(Circle().strokeBorder(InstantStyle.glassEdge, lineWidth: 1))
                    .overlay { if boosted == true { BoostRingStroke(drawn: 1, round: true, size: size) } }
                    .shadow(color: InstantStyle.floatShadow, radius: 8, y: 4)
                    .overlay(alignment: .bottomTrailing) {
                        Group {
                            if status == .working {
                                ProgressView().controlSize(.mini).tint(InstantStyle.forest)
                                    .frame(width: 20, height: 20).background(InstantStyle.paperElevated, in: Circle())
                            } else {
                                Circle().fill(status.color).frame(width: 16, height: 16)
                                    .overlay(Circle().strokeBorder(InstantStyle.paperElevated, lineWidth: 2))
                            }
                        }.offset(x: compact ? -3 : -2, y: compact ? 0 : -8)
                    }
                title(name, boosted: boosted, boostLabel: boostLabel)
                    .padding(.horizontal, AppSpace.s3).padding(.vertical, AppSpace.s1)
                    .frame(minWidth: 80, minHeight: 34)
                    .instantGlass(cornerRadius: 24)
            }
            .fixedSize(horizontal: false, vertical: true)
            .foregroundStyle(InstantStyle.ink).contentShape(Rectangle())
        }
        .buttonStyle(PressStyle())
        .accessibilityLabel([name, String(localized: "Settings")].joined(separator: ", "))
        .accessibilityValue([model.isFamilyContext ? boostLabel : nil, status.label, activity?.label].compactMap { $0 }.joined(separator: ", "))
        .accessibilityIdentifier("group.header.details")
    }

    private func title(_ name: String, boosted: Bool?, boostLabel: String) -> some View {
        let layout = typeSize.isAccessibilitySize && model.isFamilyContext
            ? AnyLayout(VStackLayout(spacing: 0)) : AnyLayout(HStackLayout(spacing: AppSpace.s1))
        return layout {
            Text(name).font(AppFont.navigationTitle).lineLimit(1).truncationMode(.tail)
            if model.isFamilyContext {
                HStack(spacing: 2) {
                    BoostBadge(boosted: boosted == true, size: 15).accessibilityHidden(true)
                    Text(boostLabel).font(AppFont.meta.weight(.semibold)).lineLimit(1).minimumScaleFactor(0.8)
                        .foregroundStyle(boosted == true ? InstantStyle.accent : InstantStyle.iconStrong)
                }
                .layoutPriority(1)
            } else {
                ImpoIcon("chevron-down", size: 14).foregroundStyle(InstantStyle.iconStrong)
            }
        }
    }
}

struct GroupDetailPanel<Content: View>: View {
    @Environment(AppModel.self) private var model
    @Environment(ListeningModel.self) private var listening
    @Environment(\.verticalSizeClass) private var height
    @State private var inPlace = false
    let tab: GroupTab
    let activity: GroupTaskActivity?
    let close: () -> Void
    let select: (GroupTab) -> Void
    let invite: (Family) -> Void
    let openBoost: () -> Void
    @ViewBuilder var content: Content

    var body: some View {
        VStack(spacing: 0) {
            if !inPlace {
                header
                if model.isFamilyContext {
                    GroupBoostView(owner: model.activeOwnerID, card: .init(short: tab != .members || height == .compact, openDetails: openBoost))
                        .id(model.activeOwnerID)
                        .padding(.horizontal, AppSpace.s4).padding(.bottom, AppSpace.s3)
                }
                tabs
                    .padding(.bottom, AppSpace.s2)
                    .accessibilityElement(children: .contain).accessibilityIdentifier("group.tabs")
            }
            content.frame(maxWidth: .infinity, maxHeight: .infinity)
        }
        .onPreferenceChange(GroupInPlaceBack.self) { inPlace = $0 }
        .background(InstantBackground()).foregroundStyle(InstantStyle.ink)
        .accessibilityElement(children: .contain).accessibilityIdentifier("group.details")
    }

    private var header: some View {
        let name = model.activeFamilyName ?? model.groupAgentName
        let status = ChatAgentStatus.read(model, network: listening.networkPathAvailable, activity: activity)
        let unread = model.readState.mainChatCount
        return HStack(alignment: .top, spacing: AppSpace.s2) {
            CircleButton(symbol: "x", label: String(localized: "Back to chat"), action: close)
                .overlay(alignment: .topTrailing) {
                    if let badge = ReadStateRules.badgeText(count: unread) { UnreadBadge(text: badge).offset(x: 4, y: -2) }
                }
                .accessibilityValue(unread > 0 ? String(unread) : "")
                .accessibilityIdentifier("group.details.close")
            VStack(spacing: AppSpace.s1) {
                if height != .compact {
                    ChatAgentPicture(size: 60)
                        .overlay { if model.isFamilyContext, model.groupBoosted(model.activeOwnerID) == true { BoostRingStroke(drawn: 1, round: false, size: 60) } }
                }
                Text(name).font(AppFont.navigationTitle).foregroundStyle(InstantStyle.ink).lineLimit(1).accessibilityAddTraits(.isHeader)
                if height != .compact {
                    HStack(spacing: AppSpace.s1) {
                        Circle().fill(status.color).frame(width: 8, height: 8)
                        Text(model.isFamilyContext ? "\(model.groupAgentName) · \(status.label)" : status.label)
                            .font(AppFont.meta).foregroundStyle(InstantStyle.muted).lineLimit(2)
                    }.accessibilityElement(children: .combine)
                }
            }
            .frame(maxWidth: .infinity, minHeight: 44)
            Group {
                if tab != .members, let owner = model.activeOwnerID, let group = model.groupForInvite(owner),
                   model.family.canInvite(to: group, using: model) {
                    CircleButton(symbol: "user-plus", label: String(localized: "Invite people")) { invite(group) }
                        .disabled(model.family.busy != nil)
                        .accessibilityIdentifier("group.details.invite")
                } else if !model.isFamilyContext && tab != .agent {
                    CircleButton(symbol: "settings", label: String(localized: "Agent settings")) { select(.agent) }
                        .accessibilityIdentifier("group.details.agent")
                } else {
                    Color.clear.frame(width: 44, height: 44)
                }
            }
        }
        .padding(.horizontal, AppSpace.s4).padding(.top, AppSpace.s2)
        .padding(.bottom, height == .compact ? AppSpace.s1 : AppSpace.s3)
    }

    private var tabs: some View {
        let items = GroupTab.tabs(inFamily: model.isFamilyContext)
        let minimum = CGFloat(items.count) * 44 + 6
        let bar = HStack(spacing: 0) {
            ForEach(items, id: \.self) { item in tabButton(item) }
        }
        .padding(3)
        .background(InstantStyle.hover, in: Capsule())
        .overlay(Capsule().strokeBorder(InstantStyle.border, lineWidth: 1).allowsHitTesting(false))
        return GeometryReader { area in
            if area.size.width < minimum {
                ScrollView(.horizontal) { bar.frame(width: minimum) }.scrollIndicators(.hidden)
            } else {
                bar.padding(.horizontal, min(AppSpace.s4, (area.size.width - minimum) / 2))
            }
        }
        .frame(maxWidth: 500, minHeight: 50, maxHeight: 50)
    }

    private func tabButton(_ item: GroupTab) -> some View {
        let active = tab == item
        let recording = item == .rewind && listening.isRecording
        let attention = item == .agent ? model.connectors.attentionNotice : nil
        return Button {
            if !active { Haptics.tap(); select(item) }
        } label: {
            item.icon(size: 21)
                .frame(width: 28, height: 28)
                .overlay(alignment: .topTrailing) {
                    if recording || attention != nil {
                        Circle().fill(recording ? InstantStyle.record : InstantStyle.attention).frame(width: 8, height: 8)
                            .offset(x: 4, y: -2).accessibilityHidden(true)
                    }
                }
                .foregroundStyle(active ? InstantStyle.forest : InstantStyle.icon)
                .frame(maxWidth: .infinity).frame(height: 44)
                .background(active ? InstantStyle.paperElevated : .clear, in: Capsule())
                .contentShape(Rectangle())
        }
        .buttonStyle(PressStyle()).help(item.title)
        .accessibilityLabel(item.title)
        .accessibilityValue(recording ? String(localized: "Rewind recording") : attention ?? "")
        .accessibilityAddTraits(active ? .isSelected : [])
        .accessibilityIdentifier("group.tab.\(item)")
        .accessibilityShowsLargeContentViewer {
            Label { Text(item.title) } icon: { item.icon(size: 36) }
        }
    }
}

struct GroupAgentSettingsView: View {
    @Environment(AppModel.self) private var model
    @State private var browserEnabled: Bool
    @State private var settingUp: Family?
    let scope: String?
    let open: (GroupRoute) -> Void

    init(scope: String?, open: @escaping (GroupRoute) -> Void) {
        self.scope = scope
        self.open = open
        _browserEnabled = State(initialValue: ConversationStore.kept(Bool.self, named: "browser-enabled", scope: scope) ?? false)
    }

    static func title(inGroup: Bool) -> String {
        inGroup ? String(localized: "Group agent settings") : String(localized: "Agent settings")
    }

    var body: some View {
        SettingsPage(title: Self.title(inGroup: model.isFamilyContext), groupAgent: true, groupNote: FamilyText.ownerOnly, embedded: true) {
            PanelScroll {
                row(String(localized: "Memory"), icon: "book-open", route: .memory).paperSurface()
                AgentLanguageRegionRow()
                VStack(spacing: 0) {
                    row(String(localized: "Model"), icon: "gauge", route: .model, detail: model.modelSummary)
                    row(String(localized: "Personality"), icon: "smile", route: .instructions)
                }.paperSurface()
                if let group = model.family.openFamily(model.activeOwnerID), group.managesGroup {
                    Button { settingUp = group } label: {
                        HStack(spacing: 0) {
                            ListRowLabel(icon: "sparkles", title: String(localized: "Set up with a scene"), trailing: nil)
                            ImpoIcon("chevron-right", size: 14).foregroundStyle(InstantStyle.icon)
                                .padding(.horizontal, AppSpace.s3).accessibilityHidden(true)
                        }.contentShape(Rectangle())
                    }.buttonStyle(RowPressStyle()).paperSurface()
                        .disabled(model.listeningAuthorizationID == nil)
                        .accessibilityIdentifier("family.setup.open")
                }
                VStack(spacing: 0) {
                    row(String(localized: "Apps"), icon: "plug", route: .connections, attention: model.connectors.expiredCount)
                    if browserEnabled { row(String(localized: "Browser"), icon: "globe", route: .browser) }
                    row(String(localized: "Saved logins"), icon: "key-round", route: .logins)
                    row(String(localized: "Usage"), icon: "chart-pie", route: .usage)
                    if !model.isFamilyContext {
                        row(String(localized: "Shared links"), icon: "link-2", route: .sharedLinks)
                    }
                }.paperSurface()
            }
        }
        .sheet(item: $settingUp) { GroupSetupSheet(group: $0).primaryPagePresentation() }
        .primaryPageTask(id: scope) { await model.refreshConnectors(ifStale: true) }
        .syncs([SyncResource.connectors]) { await model.refreshConnectors() }
        .task(id: scope) { await refreshBrowserStatus() }
        .task(id: "\(InterfaceLanguage.current)|\(model.mode)") {
            if model.mode == "Power" && model.availableModelCatalog?.power.isEmpty != false { await model.refreshModelCatalog() }
        }
    }

    private func refreshBrowserStatus() async {
        guard let scope, scope == model.listeningScope, let client = model.listeningClient() else { return }
        let enabled: Bool
        do { enabled = try await client.browserStatus().enabled }
        catch let error as InstantAPIError where [401, 403].contains(error.statusCode) { enabled = false }
        catch { return }
        guard !Task.isCancelled, scope == model.listeningScope, enabled != browserEnabled else { return }
        browserEnabled = enabled
        ConversationStore.keep(enabled, named: "browser-enabled", scope: scope)
    }

    private func row(_ title: String, icon: String, route: GroupRoute, detail: String? = nil, attention: Int = 0) -> some View {
        Button { open(route) } label: {
            HStack(spacing: 0) {
                ListRowLabel(icon: icon, title: title, detail: detail, trailing: nil)
                if let count = ReadStateRules.badgeText(count: attention) { UnreadBadge(text: count) }
                ImpoIcon("chevron-right", size: 14).foregroundStyle(InstantStyle.icon)
                    .padding(.horizontal, AppSpace.s3).accessibilityHidden(true)
            }.contentShape(Rectangle())
        }.buttonStyle(RowPressStyle())
            .accessibilityLabel(attention > 0 ? String(localized: "\(title), \(attention) need reconnecting") : title)
            .accessibilityValue(detail ?? "")
            .accessibilityIdentifier("group.agent.\(route)")
    }
}
