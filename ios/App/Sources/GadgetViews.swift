import SwiftUI
import InstantClient

/// A primary destination: the conversation belongs to the gadget's own space.
struct GadgetsView: View {
    @Environment(\.primaryPageActive) private var pageActive
    @Environment(AppModel.self) private var app
    @Environment(GadgetsModel.self) private var store
    @Environment(\.dismiss) private var dismiss
    var isTab = false
    var onBackToHome: (() -> Void)?
    @State private var setup: GadgetSetupModel?
    @State private var moved: MovedGadget?
    @State private var buildingOwn = false

    private var missingDetail: Bool {
        store.navigation != nil && !store.gadgets.contains { $0.id == store.selectedID }
    }

    var body: some View {
        ZStack {
            if let gadget = store.gadgets.first(where: { $0.id == store.selectedID }), setup == nil {
                GadgetDetailView(gadget: gadget, backLabel: store.navigation?.backLabel ?? String(localized: "Back to Gadgets"),
                                 onMoved: { moved = MovedGadget(gadget: gadget.name, groupID: $0, groupName: $1) }) { closeGadget() }.id(gadget.id)
            } else if let navigation = store.navigation, setup == nil {
                VStack(alignment: .leading, spacing: AppSpace.s4) {
                    TopBar(title: String(localized: "Gadget"), onBack: { closeGadget() }, space: app.activeFamilyName)
                    if !store.loaded && store.error == nil {
                        ProgressView("Loading gadget…")
                    } else {
                        StatusLine(text: store.error ?? String(localized: "This gadget is no longer in this space."), tone: .attention)
                        Button("Try again") { Task { await store.refresh(using: app) } }.buttonStyle(SecondaryButtonStyle())
                    }
                    Button(navigation.backLabel) { closeGadget() }.buttonStyle(SecondaryButtonStyle())
                    Spacer()
                }.padding(.horizontal, AppLayout.pageInset)
            } else {
                VStack(alignment: .leading, spacing: 0) {
                    TopBar(title: pageTitle,
                           onBack: setup != nil || buildingOwn || !isTab ? { back() } : nil, space: app.activeFamilyName) {
                        if setup == nil && !buildingOwn {
                            CircleButton(symbol: "plus", label: String(localized: "Set up a gadget"), action: beginSetup)
                                .disabled(app.listeningScope == nil).accessibilityIdentifier("gadgets.add")
                        }
                    }
                    ScrollView {
                        if let setup { GadgetSetupView(setup: setup, onDone: endSetup).padding(.horizontal, AppLayout.pageInset).padding(.top, AppSpace.s3).padding(.bottom, AppSpace.s6) }
                        else if buildingOwn { GadgetsIntroduction(signedIn: app.listeningScope != nil, setUp: nil).padding(.horizontal, AppLayout.pageInset).padding(.top, AppSpace.s3).padding(.bottom, AppSpace.s6) }
                        else { list.padding(.horizontal, AppLayout.pageInset).padding(.top, AppSpace.s3).padding(.bottom, AppSpace.s6) }
                    }.scrollIndicators(.hidden).refreshable {
                        async let shop: Void = GadgetShopStore.shared.refresh(ifOlderThan: 0)
                        await store.refresh(using: app)
                        await shop
                    }
                    .overlay(alignment: .top) { ScrollTopFade() }
                }
            }
        }
        // The tab shows the frosted background behind it (MainView's `InstantBackground`).
        .foregroundStyle(InstantStyle.ink).tint(InstantStyle.forest)
        .primaryPageTask(id: app.listeningScope) {
            store.configure(scope: app.listeningScope)
            if !app.isFamilyContext, !store.loaded { await store.refresh(using: app, automatic: true) }
            if !store.invitesLoaded && !Task.isCancelled { await store.refreshInvites(using: app) }
        }
        .primaryPageTask { await GadgetShopStore.shared.refresh(ifOlderThan: 30) }
        // Pairing, renames, online changes and sharing arrive as `gadgets` notices (contracts/sync.md).
        .syncs([SyncResource.gadgets]) {
            async let gadgets: Void = store.refresh(using: app, automatic: true, fromNotice: true)
            async let invites: Void = store.refreshInvites(using: app)
            _ = await (gadgets, invites)
        }
        .preference(key: GroupInPlaceBack.self, value: setup != nil || store.navigation != nil || buildingOwn)
        .swipeBack(enabled: setup != nil || missingDetail || buildingOwn, coordinateSpace: .local) {
            if setup != nil { endSetup() } else if missingDetail { closeGadget() } else { buildingOwn = false }
        }
        .onDisappear { setup?.stop(); setup = nil }
        .onChange(of: pageActive) { _, active in if !active { setup?.stop(); setup = nil } }
        .onChange(of: app.listeningScope) { _, _ in moved = nil }
        .onChange(of: store.selectedID) { _, id in if id != nil { buildingOwn = false } }
    }

    private var pageTitle: String {
        if setup != nil { return String(localized: "Set up a gadget") }
        return buildingOwn ? GadgetShopText.buildYourOwn : String(localized: "Gadgets")
    }

    private func back() {
        if setup != nil { endSetup() } else if buildingOwn { buildingOwn = false } else { dismiss() }
    }

    private struct MovedGadget { let gadget: String; let groupID: String; let groupName: String }

    private func movedNotice(_ moved: MovedGadget) -> some View {
        VStack(alignment: .leading, spacing: AppSpace.s2) {
            Text("\(moved.gadget) is now in \(moved.groupName).").font(AppFont.rowTitle).fixedSize(horizontal: false, vertical: true)
            Text("Everyone in the group can use and manage it.")
                .font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
            HStack(spacing: AppSpace.s3) {
                Button("Not now") { self.moved = nil }.buttonStyle(SecondaryButtonStyle())
                Button(String(localized: "Switch to \(moved.groupName)")) {
                    self.moved = nil
                    app.switchContext(to: moved.groupID)
                    app.openGroupPage()
                }.buttonStyle(PrimaryButtonStyle()).accessibilityIdentifier("gadget.moved.switch")
            }
        }
        .padding(AppSpace.s3).paperSurface(cornerRadius: AppRadii.lg)
        .accessibilityElement(children: .contain).accessibilityIdentifier("gadget.moved")
    }

    private func closeGadget() {
        let returnTab = store.closePage()
        if returnTab == GroupTab.members.rawValue, let onBackToHome { onBackToHome() }
    }

    private var heading: some View {
        PageHeading(eyebrow: String(localized: "Gadgets"), title: String(localized: "A space for each gadget."),
                    subtitle: String(localized: "Keep its task, connection and capabilities together."))
    }

    @ViewBuilder private var setUpAction: some View {
        if app.listeningScope != nil {
            Button(action: beginSetup) { ImpoLabel(String(localized: "Set up a gadget"), icon: "plus") }
                .buttonStyle(PrimaryButtonStyle())
                .accessibilityIdentifier("gadgets.setup")
        } else {
            Text("Sign in to set up a gadget.").font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
        }
    }

    private var buildYourOwnRow: some View {
        Button { buildingOwn = true } label: {
            ListRowLabel(icon: "wrench", title: GadgetShopText.buildYourOwn)
        }
        .buttonStyle(RowPressStyle()).paperSurface()
        .accessibilityIdentifier("gadgets.buildYourOwn")
    }

    private var list: some View {
        let chinese = GadgetShopStore.chineseInterface
        let products = GadgetShopStore.shared.products
        return VStack(alignment: .leading, spacing: AppSpace.s5) {
            if let moved { movedNotice(moved) }
            if !chinese { heading }
            if !store.invites.isEmpty || store.inviteError != nil { GadgetInvitesSection() }
            if let error = store.error {
                VStack(alignment: .leading, spacing: AppSpace.s3) {
                    StatusLine(text: error, tone: .attention)
                    Button("Try again") { Task { await store.refresh(using: app) } }.buttonStyle(SecondaryButtonStyle()).fixedSize()
                }.padding(AppSpace.s5).frame(maxWidth: .infinity, alignment: .leading).paperSurface()
                    .accessibilityIdentifier("gadgets.error")
            }
            if !store.loaded && store.error == nil {
                ProgressView("Loading gadgets…").accessibilityIdentifier("gadgets.loading")
            } else if !chinese && store.loaded && store.gadgets.isEmpty && store.error == nil {
                // No gadget yet: introduce gadgets and the SDK instead of an empty list.
                // The identifier sits on the headline: on a container it would replace every child's own identifier.
                GadgetsIntroduction(signedIn: app.listeningScope != nil, setUp: beginSetup)
            }
            if chinese {
                if !products.isEmpty { GadgetShopSection(products: products) }
                setUpAction
                if !store.gadgets.isEmpty { heading }
            }
            // The gadgets in one frosted card, like Today's posts.
            if !store.gadgets.isEmpty {
            LazyVStack(spacing: 0) {
                ForEach(store.gadgets) { gadget in
                    Button { store.selectedID = gadget.id } label: {
                        HStack(spacing: AppSpace.s3) {
                            ImpoIcon("waypoints", size: 19)
                                .foregroundStyle(InstantStyle.icon)
                                .frame(width: 24).accessibilityHidden(true)
                            VStack(alignment: .leading, spacing: 3) {
                                Text(gadget.name).font(AppFont.rowTitle).foregroundStyle(InstantStyle.ink)
                                if let share = gadget.shareLabel {
                                    Text(share).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                                        .accessibilityIdentifier("gadget.row.share.\(gadget.id)")
                                }
                                if let line = gadget.locationLabel { Text(line).font(AppFont.meta).foregroundStyle(InstantStyle.muted) }
                                GadgetConnectionStatus(gadget: gadget, stale: store.error != nil)
                                Text("\(gadget.originLabel) · Task & device").font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                            }
                            Spacer(minLength: 4)
                            ImpoIcon("chevron.right", size: 14).foregroundStyle(InstantStyle.icon).accessibilityHidden(true)
                        }.frame(maxWidth: .infinity, minHeight: 64, alignment: .leading)
                            .padding(AppSpace.s3).contentShape(Rectangle())
                    }.buttonStyle(RowPressStyle()).accessibilityIdentifier("gadget.row.\(gadget.id)")
                }
            }.padding(AppSpace.s1).paperSurface()
            }
            if chinese { buildYourOwnRow }
        }
    }

    private func beginSetup() {
        guard let client = app.listeningClient() else { return }
        let next = GadgetSetupModel(client: client); setup = next; next.start()
    }

    private func endSetup() {
        setup?.stop(); setup = nil
        Task { await store.refresh(using: app) }
    }
}

/// The Gadgets tab until the account has a gadget: what a gadget is, the SDK that makes one, and setup.
struct GadgetsIntroduction: View {
    @Environment(\.openURL) private var openURL
    let signedIn: Bool
    let setUp: (() -> Void)?
    static let developersURL = URL(string: "https://impo.ai/developers/")!

    var body: some View {
        VStack(alignment: .leading, spacing: AppSpace.s5) {
            VStack(alignment: .leading, spacing: AppSpace.s3) {
                Text("agent around you").font(AppFont.h2).accessibilityIdentifier("gadgets.empty")
                Text("A gadget is a small device that listens, sees or speaks for your agent. Build one with the Impo Gadget SDK on an ESP32 board, or set up a gadget you already have. Each gadget gets its own task here, and you can talk to it live.")
                    .font(AppFont.body).foregroundStyle(InstantStyle.muted)
            }
            if let setUp {
                if signedIn {
                    Button(action: setUp) { ImpoLabel(String(localized: "Set up a gadget"), icon: "plus") }
                        .buttonStyle(PrimaryButtonStyle())
                        .accessibilityIdentifier("gadgets.setup")
                } else {
                    Text("Sign in to set up a gadget.").font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
                }
            }
            Button { openURL(Self.developersURL) } label: { ImpoLabel(String(localized: "Build a gadget with the SDK"), icon: "arrow-up-right") }
                .buttonStyle(TextButtonStyle())
                .accessibilityIdentifier("gadgets.sdk")
            GadgetDiscoveryLinks()
        }.padding(.top, AppSpace.s2)
    }
}

/// Hardware discovery is useful before pairing, including when Bluetooth is unavailable.
private struct GadgetDiscoveryLinks: View {
    @Environment(\.openURL) private var openURL

    var body: some View {
        VStack(alignment: .leading, spacing: AppSpace.s3) {
            Text("Find your hardware.").font(AppFont.h2)
            Text("Start with an ESP32 board, a Raspberry Pi or Linux device, or a ListenAI ARCS board. Explore displays, voice companions, buttons and sensors, then follow the setup guide for your device.")
                .font(AppFont.body).foregroundStyle(InstantStyle.muted)
            Button { openURL(URL(string: "https://impo.ai/hardware/#hardware")!) } label: { ImpoLabel(String(localized: "Browse hardware"), icon: "arrow-up-right") }
                .buttonStyle(SecondaryButtonStyle()).accessibilityIdentifier("gadgets.hardware")
            Button { openURL(URL(string: "https://impo.ai/hardware/#connect")!) } label: { ImpoLabel(String(localized: "Setup guides & SDK"), icon: "arrow-up-right") }
                .buttonStyle(TextButtonStyle())
            Button { openURL(URL(string: "https://impo.ai/hardware/#ideas")!) } label: { ImpoLabel(String(localized: "Explore project ideas"), icon: "arrow-up-right") }
                .buttonStyle(TextButtonStyle())
            Text("Check each device’s support status. Catalog entries marked “To review” have not been confirmed compatible with Impo. Project ideas are concepts to prototype.")
                .font(AppFont.meta).foregroundStyle(InstantStyle.muted)
        }
    }
}

private struct GadgetConnectionStatus: View {
    let gadget: Gadget
    var stale = false
    var body: some View {
        HStack(spacing: 7) {
            Circle().frame(width: 6, height: 6).accessibilityHidden(true)
            Text(stale ? String(localized: "Connection unknown") : gadget.connectionLabel)
        }.font(AppFont.meta.weight(.medium))
            .foregroundStyle(stale || !gadget.online ? InstantStyle.muted : InstantStyle.success)
            .accessibilityElement(children: .combine)
    }
}

private struct GadgetDetailView: View {
    @Environment(AppModel.self) private var app
    @Environment(GadgetsModel.self) private var store
    @Environment(ConversationsModel.self) private var conversations
    let gadget: Gadget
    var backLabel = String(localized: "Back to Gadgets")
    var onMoved: (_ groupID: String, _ groupName: String) -> Void = { _, _ in }
    let onBack: () -> Void
    @State private var deviceDetails = false
    @State private var removing = false
    @State private var renaming = false
    @State private var opening = false
    @State private var openError: String?
    @State private var thread: ConversationThreadModel?
    @State private var live = false
    @State private var sharing = false
    @State private var leaving = false
    @State private var confirmingMember: GadgetMember?
    @State private var moving = false

    /// Person-to-person sharing is for Personal gadgets only (contracts/family.md, Gadgets).
    private var sharesPersonally: Bool { gadget.canManage && !app.isFamilyContext }
    /// The person's own Personal gadget can move into their Family without pairing again.
    private var movesToFamily: Bool { gadget.canManage && !app.isFamilyContext && app.familyEnabled && !app.switchFamilies.isEmpty }

    var body: some View {
        VStack(spacing: 0) {
            ZStack {
                Text(gadget.name).font(AppFont.navigationTitle).lineLimit(1).truncationMode(.tail)
                    .padding(.horizontal, ReadAloudPlayer.shared.phase == .playing ? 160 : 108).accessibilityAddTraits(.isHeader)
                HStack(spacing: AppSpace.s2) {
                CircleButton(symbol: "arrow-left", label: backLabel, action: onBack)
                    .fixedSize().accessibilityIdentifier("gadget.back")
                Spacer(minLength: AppSpace.s2)
                ChatHeaderSpeechButton(identifier: "gadget.header.stopReading") { ImpoIcon("volume-2", size: 19) }
                Menu {
                    Button("Refresh gadget") { Task { await store.refresh(using: app) } }
                        .accessibilityIdentifier("gadget.refresh")
                    // Only the owner renames, shares or unpairs; a member can leave (contracts/gadget-sharing.md).
                    if gadget.canManage {
                        if sharesPersonally { Button(GadgetSharingText.share, action: beginShare) }
                        if movesToFamily { Button("Move to group") { moving = true } }
                        Button("Rename gadget", action: beginRename)
                        Button("Remove gadget", role: .destructive, action: beginRemove)
                    } else {
                        Button(GadgetSharingText.leave, role: .destructive, action: beginLeave)
                    }
                } label: {
                    ImpoIcon("ellipsis", size: 19).frame(width: 44, height: 44)
                        .foregroundStyle(InstantStyle.iconStrong)
                        .instantGlass(cornerRadius: 22).clipShape(Circle())
                }.fixedSize().disabled(store.changingID != nil).accessibilityLabel("Gadget options").accessibilityIdentifier("gadget.options")
                if let target = ConversationCallTarget.page(taskId: gadget.conversation?.taskId, name: gadget.name, family: app.isFamilyContext) {
                    ConversationCallButton(target: target, onReturn: { thread?.changed() })
                }
                }
            }.padding(.horizontal, AppSpace.s4 + 2).frame(minHeight: AppLayout.headerHeight)
            if let line = gadget.locationLabel { Text(line).font(AppFont.meta).foregroundStyle(InstantStyle.muted).padding(.horizontal, AppSpace.s4 + 2) }
            HStack(spacing: AppSpace.s3) {
                GadgetConnectionStatus(gadget: gadget, stale: store.error != nil)
                Spacer(minLength: AppSpace.s2)
                if gadget.online, store.error == nil, app.groupWorkAccess.allowsWork {
                    // Live: talk with the gadget in real time (contracts/client-protocol.md, Gadget Live).
                    Button { live = true } label: { ImpoLabel(gadget.live != nil ? String(localized: "Join Live") : String(localized: "Go Live"), icon: "audio-lines") }
                        .buttonStyle(PrimaryButtonStyle()).fixedSize(horizontal: false, vertical: true).accessibilityIdentifier("gadget.live.open")
                }
            }.frame(maxWidth: .infinity, alignment: .leading)
                .padding(.horizontal, AppLayout.pageInset).padding(.bottom, AppSpace.s3)
            Picker("Gadget view", selection: $deviceDetails) {
                Text("Task").tag(false)
                Text("Device").tag(true)
            }.pickerStyle(.segmented).padding(.horizontal, AppLayout.pageInset).padding(.bottom, AppSpace.s3).accessibilityIdentifier("gadget.sections")
            if let error = store.mutationError, !renaming {
                Text(error).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
                    .padding(.horizontal, AppLayout.pageInset).padding(.bottom, AppSpace.s3)
                    .accessibilityIdentifier("gadget.edit.error")
            }
            if deviceDetails {
                if !app.groupWorkAccess.allowsWork { GroupWorkNotice(access: app.groupWorkAccess).padding(.horizontal, AppLayout.pageInset) }
                details
            }
            else {
                if app.groupWorkAccess.allowsWork && (!gadget.online || store.error != nil) {
                    Text(store.error != nil ? String(localized: "Connection status is unavailable. Device actions may fail.") : String(localized: "Offline · You can keep talking here. Device actions need this gadget online."))
                        .font(AppFont.meta).foregroundStyle(InstantStyle.muted).padding(.horizontal, AppLayout.pageInset).padding(.bottom, AppSpace.s2)
                        .accessibilityIdentifier("gadget.offline")
                }
                if let thread {
                    GeometryReader { viewport in
                        ConversationView(thread: thread, embedded: true, gadgetName: gadget.name).id(thread.taskId)
                            .frame(width: viewport.size.width, height: viewport.size.height)
                    }
                } else if gadget.conversation != nil {
                    ProgressView("Loading task…").frame(maxWidth: .infinity, maxHeight: .infinity)
                } else if !app.groupWorkAccess.allowsWork {
                    GroupWorkNotice(access: app.groupWorkAccess)
                        .padding(AppLayout.pageInset).frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
                } else {
                    VStack(alignment: .leading, spacing: AppSpace.s3) {
                        Text("A task for this gadget").font(AppFont.h2)
                        Text(gadget.hasConnected ? String(localized: "Start here or speak to your gadget. Its messages and events appear in this task.") : String(localized: "Finish connecting this gadget to start its task."))
                            .foregroundStyle(InstantStyle.muted)
                        if gadget.hasConnected {
                            Button(opening ? String(localized: "Opening…") : String(localized: "Open task"), action: openConversation)
                                .buttonStyle(PrimaryButtonStyle()).disabled(opening).accessibilityIdentifier("gadget.conversation.open")
                        }
                        if let openError { Text(openError).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted) }
                    }.padding(AppLayout.pageInset).frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
                        .accessibilityIdentifier("gadget.conversation.pending")
                }
            }
        }
        .primaryPageTask(id: gadget.conversation?.taskId) {
            guard let reference = gadget.conversation else { thread?.stop(); thread = nil; return }
            guard reference.taskId != thread?.taskId else { return }
            thread?.stop()
            thread = conversations.thread(for: reference.taskId, app: app)
        }
        .onChange(of: app.groupWorkAccess) { _, access in if !access.allowsWork { live = false } }
        // The owner's Sharing section; a member never reads who else uses the gadget.
        .primaryPageTask(id: sharesPersonally) {
            if sharesPersonally && (!store.membersLoaded || store.membersFor != gadget.id) {
                await store.loadMembers(of: gadget, using: app)
            }
        }
        // Invites accepted, declined or left arrive as `gadgets` notices (contracts/gadget-sharing.md).
        .syncs([SyncResource.gadgets]) {
            if sharesPersonally, let current = store.gadgets.first(where: { $0.id == gadget.id }), current.canManage { await store.loadMembers(of: current, using: app) }
        }
        .onChange(of: deviceDetails) { _, showing in
            if showing { UIApplication.shared.sendAction(#selector(UIResponder.resignFirstResponder), to: nil, from: nil, for: nil) }
        }
        .sheet(isPresented: $moving) {
            SettingsPage(title: String(localized: "Move \(gadget.name) to a group"), space: false) {
                PanelScroll {
                    VStack(alignment: .leading, spacing: AppSpace.s3) {
                        GroupRulesList(lines: FamilyText.moveRules)
                        ForEach(app.switchFamilies, id: \.id) { group in
                            Button(group.name) {
                                moving = false
                                Task {
                                    if await app.family.moveGadget(gadget, to: group.id, using: app) { await store.refresh(using: app); onMoved(group.id, group.name); onBack() }
                                    else { store.mutationError = app.family.actionError }
                                }
                            }
                            .buttonStyle(SecondaryButtonStyle())
                        }
                    }
                }
            }
        }
        .swipeBack(enabled: !renaming && !removing && !sharing && !leaving && !moving && confirmingMember == nil, coordinateSpace: .local) {
            UIApplication.shared.sendAction(#selector(UIResponder.resignFirstResponder), to: nil, from: nil, for: nil)
            onBack()
        }
        .alert("Remove \(gadget.name)?", isPresented: $removing) {
            Button("Remove gadget", role: .destructive) {
                Task { _ = await store.remove(gadget, using: app) }
            }
            Button("Cancel", role: .cancel) {}
        } message: { Text("This disconnects the gadget from \(app.isFamilyContext ? String(localized: "the group") : String(localized: "your account")). Its task is kept in Tasks. Set it up again to reconnect.") }
        .alert(GadgetSharingText.leaveTitle(gadget.name), isPresented: $leaving) {
            Button(GadgetSharingText.leave, role: .destructive) {
                Task { _ = await store.leave(gadget, using: app) }
            }
            Button("Cancel", role: .cancel) {}
        } message: { Text(GadgetSharingText.leaveMessage) }
        .alert(confirmingMember.map(GadgetSharingText.removeTitle) ?? "",
               isPresented: Binding(get: { confirmingMember != nil }, set: { if !$0 { confirmingMember = nil } }),
               presenting: confirmingMember) { member in
            Button(member.removeAction, role: .destructive) {
                Task { _ = await store.removeMember(member, of: gadget, using: app) }
            }
            Button("Cancel", role: .cancel) {}
        } message: { _ in Text(GadgetSharingText.removeMessage(gadget: gadget.name)) }
        .sheet(isPresented: $renaming) {
            GadgetRenameView(gadget: gadget)
                .primaryPagePresentation()
                .presentationDetents([.medium]).presentationDragIndicator(.visible).presentationBackground(InstantStyle.paper)
        }
        .sheet(isPresented: $sharing) {
            GadgetShareView(gadget: gadget)
                .primaryPagePresentation()
                .presentationDetents([.medium]).presentationDragIndicator(.visible).presentationBackground(InstantStyle.paper)
        }
        .fullScreenCover(isPresented: $live, onDismiss: { Task { await store.refresh(using: app) } }) {
            GadgetLiveView(gadget: gadget).swipeToDismiss().primaryPagePresentation(fullScreen: true)
        }
    }

    private func beginRename() { store.mutationError = nil; renaming = true }
    private func beginRemove() { store.mutationError = nil; removing = true }
    private func beginShare() { sharing = true }
    private func beginLeave() { store.mutationError = nil; leaving = true }

    private func openConversation() {
        guard app.groupWorkAccess.allowsWork, let client = app.listeningClient() else { return }
        let owner = app.listeningScope
        opening = true; openError = nil
        Task {
            defer { opening = false }
            do {
                guard app.groupWorkAccess.allowsWork, owner == app.listeningScope else { return }
                _ = try await client.openGadgetConversation(pairingId: gadget.pairingId)
                guard owner == app.listeningScope else { return }
                await store.refresh(using: app)
            } catch {
                if owner == app.listeningScope { openError = String(localized: "Couldn't open this task. Try again.") }
            }
        }
    }

    private var details: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: AppSpace.s6) {
                VStack(alignment: .leading, spacing: AppSpace.s3) {
                    SectionEyebrow(text: String(localized: "Connection"))
                    VStack(spacing: AppSpace.s3) {
                        LabeledContent(String(localized: "Status")) { GadgetConnectionStatus(gadget: gadget, stale: store.error != nil) }
                        LabeledContent(String(localized: "Type"), value: gadget.originLabel).accessibilityIdentifier("gadget.origin")
                        if let platform = gadget.platform { LabeledContent(String(localized: "Platform"), value: platform) }
                        if let version = gadget.version { LabeledContent(String(localized: "Version"), value: version) }
                    }.font(AppFont.bodySmall)
                    Text("Device actions use this gadget's connection and capabilities.").font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
                    if gadget.isShared, let share = gadget.shareLabel {
                        Text(share).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted).accessibilityIdentifier("gadget.sharedBy")
                    }
                    if !gadget.isSetUp && gadget.canManage {
                        Text("Describe this gadget on the [Impo developer platform](https://impo.ai/developers/) to give the agent its instructions.")
                            .font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted).accessibilityIdentifier("gadget.setup.hint")
                    }
                }
                if sharesPersonally { sharingSection }
                if let commands = gadget.commands, !commands.isEmpty {
                    VStack(alignment: .leading, spacing: 0) {
                        SectionEyebrow(text: String(localized: "Commands")).padding(.bottom, AppSpace.s1)
                        ForEach(commands, id: \.name) { command in
                            VStack(alignment: .leading, spacing: AppSpace.s1) {
                                Text(command.prototype)
                                    .font(AppFont.scaled(12, design: .monospaced, relativeTo: .caption))
                                    .fixedSize(horizontal: false, vertical: true)
                                    .textSelection(.enabled)
                                if !command.description.isEmpty {
                                    Text(command.description).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                                        .fixedSize(horizontal: false, vertical: true)
                                }
                            }.frame(maxWidth: .infinity, alignment: .leading).padding(.vertical, AppSpace.s3)
                            Rectangle().fill(InstantStyle.border).frame(height: 1)
                        }
                    }.accessibilityIdentifier("gadget.commands")
                }
                if let events = gadget.events, !events.isEmpty {
                    VStack(alignment: .leading, spacing: 0) {
                        SectionEyebrow(text: String(localized: "Event triggers")).padding(.bottom, AppSpace.s1)
                        ForEach(events, id: \.name) { event in
                            VStack(alignment: .leading, spacing: AppSpace.s1) {
                                Text(event.name.replacingOccurrences(of: "_", with: " ").capitalized).font(AppFont.rowTitle)
                                if !event.description.isEmpty { Text(event.description).font(AppFont.meta).foregroundStyle(InstantStyle.muted) }
                            }.frame(maxWidth: .infinity, alignment: .leading).padding(.vertical, AppSpace.s3)
                            Rectangle().fill(InstantStyle.border).frame(height: 1)
                        }
                    }
                }
                if let instructions = gadget.instructions, !instructions.isEmpty {
                    VStack(alignment: .leading, spacing: AppSpace.s2) {
                        SectionEyebrow(text: String(localized: "About this gadget"))
                        Text(instructions).font(AppFont.body).foregroundStyle(InstantStyle.muted).textSelection(.enabled)
                    }
                }
                if let error = store.error { Text(error).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted) }
            }.frame(maxWidth: .infinity, alignment: .leading).padding(AppLayout.pageInset)
        }.scrollIndicators(.hidden).accessibilityIdentifier("gadget.device")
        .safeAreaInset(edge: .bottom, spacing: 0) {
            VStack(spacing: AppSpace.s1) {
                if movesToFamily {
                    Button { moving = true } label: { ImpoLabel(String(localized: "Move to group"), icon: "users").frame(maxWidth: .infinity, minHeight: 44) }
                        .buttonStyle(SecondaryButtonStyle())
                        .accessibilityIdentifier("gadget.move.\(gadget.id)")
                }
                if gadget.canManage {
                    Button(action: beginRename) { Text("Rename gadget").frame(maxWidth: .infinity, minHeight: 44) }
                        .buttonStyle(SecondaryButtonStyle())
                        .accessibilityIdentifier("gadget.rename.\(gadget.id)")
                    Button(role: .destructive, action: beginRemove) { Text("Remove gadget").frame(maxWidth: .infinity, minHeight: 44) }
                        .buttonStyle(TextButtonStyle())
                        .accessibilityIdentifier("gadget.remove.\(gadget.id)")
                } else {
                    Button(role: .destructive, action: beginLeave) { Text(GadgetSharingText.leave).frame(maxWidth: .infinity, minHeight: 44) }
                        .buttonStyle(TextButtonStyle())
                        .accessibilityIdentifier("gadget.leave.\(gadget.id)")
                }
            }.disabled(store.changingID != nil)
                .padding(.horizontal, AppLayout.pageInset).padding(.vertical, AppSpace.s2)
                // The page's own background, faded in above the buttons, so the list fades out under them.
                .background {
                    InstantBackground()
                        .mask(LinearGradient(stops: [.init(color: .black.opacity(0), location: 0), .init(color: .black, location: 0.3)],
                                             startPoint: .top, endPoint: .bottom))
                        .padding(.top, -20)
                }
        }
    }

    /// The owner's members and pending invites, each with Remove or Cancel invite, then Share….
    private var sharingSection: some View {
        VStack(alignment: .leading, spacing: 0) {
            SectionEyebrow(text: GadgetSharingText.sharing).padding(.bottom, AppSpace.s1)
            ForEach(store.membersFor == gadget.id ? store.members : []) { member in
                GadgetMemberRow(member: member, removing: store.removingMemberID == member.id,
                                disabled: store.removingMemberID != nil) { confirmingMember = member }.equatable()
                Rectangle().fill(InstantStyle.border).frame(height: 1)
            }
            if let error = store.membersError {
                Text(error).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted).padding(.top, AppSpace.s2)
                    .accessibilityIdentifier("gadget.members.error")
            }
            Button(action: beginShare) { ImpoLabel(GadgetSharingText.share, icon: "users") }
                .buttonStyle(SecondaryButtonStyle()).fixedSize().padding(.top, AppSpace.s3)
                .accessibilityIdentifier("gadget.share.\(gadget.id)")
        }
    }
}

/// One member or pending invite in the owner's Sharing section. The screen presents the confirmation.
private struct GadgetMemberRow: View, Equatable {
    let member: GadgetMember
    let removing: Bool
    let disabled: Bool
    let onRemove: () -> Void

    nonisolated static func == (a: Self, b: Self) -> Bool {
        a.member == b.member && a.removing == b.removing && a.disabled == b.disabled
    }

    var body: some View {
        HStack(spacing: AppSpace.s3) {
            Text(member.title).font(AppFont.ui).foregroundStyle(member.isPending ? InstantStyle.muted : InstantStyle.ink)
                .lineLimit(2).fixedSize(horizontal: false, vertical: true)
            Spacer(minLength: AppSpace.s2)
            if removing {
                ProgressView().controlSize(.small).tint(InstantStyle.forest).frame(minWidth: 44, minHeight: 44)
            } else {
                Button(action: onRemove) {
                    Text(member.removeAction).font(AppFont.bodySmall.weight(.medium)).foregroundStyle(InstantStyle.destructive)
                        .frame(minHeight: 44).contentShape(Rectangle())
                }
                .buttonStyle(.plain).disabled(disabled)
                .accessibilityLabel("\(member.removeAction), \(member.displayName)")
                .accessibilityIdentifier("gadget.member.remove.\(member.id)")
            }
        }.frame(maxWidth: .infinity, minHeight: 48, alignment: .leading)
    }
}

/// The Gadgets page's invites: who shared which gadget, with Accept and Decline.
private struct GadgetInvitesSection: View {
    @Environment(AppModel.self) private var app
    @Environment(GadgetsModel.self) private var store

    var body: some View {
        VStack(alignment: .leading, spacing: AppSpace.s2) {
            SectionEyebrow(text: GadgetSharingText.invites)
            if !store.invites.isEmpty {
                VStack(spacing: 0) {
                    ForEach(Array(store.invites.enumerated()), id: \.element.id) { index, invite in
                        if index > 0 { Rectangle().fill(InstantStyle.border).frame(height: 1) }
                        VStack(alignment: .leading, spacing: AppSpace.s3) {
                            Text(invite.title).font(AppFont.body).foregroundStyle(InstantStyle.ink)
                                .fixedSize(horizontal: false, vertical: true)
                            HStack(spacing: AppSpace.s2) {
                                Button(GadgetSharingText.accept) { answer(invite, accept: true) }
                                    .buttonStyle(PrimaryButtonStyle()).fixedSize()
                                    .accessibilityIdentifier("gadget.invite.accept.\(invite.id)")
                                Button(GadgetSharingText.decline) { answer(invite, accept: false) }
                                    .buttonStyle(SecondaryButtonStyle()).fixedSize()
                                    .accessibilityIdentifier("gadget.invite.decline.\(invite.id)")
                                if store.answeringInviteID == invite.id { ProgressView().controlSize(.small).tint(InstantStyle.forest) }
                            }.disabled(store.answeringInviteID != nil)
                        }.padding(AppSpace.s4).frame(maxWidth: .infinity, alignment: .leading)
                    }
                }.paperSurface(cornerRadius: AppRadii.lg)
            }
            if let error = store.inviteError {
                StatusLine(text: error, tone: .attention).accessibilityIdentifier("gadgets.invites.error")
            }
        }
    }

    private func answer(_ invite: GadgetInvite, accept: Bool) {
        Task { _ = await store.answer(invite, accept: accept, using: app) }
    }
}

/// The owner invites someone by email or phone number (contracts/gadget-sharing.md).
private struct GadgetShareView: View {
    @Environment(AppModel.self) private var app
    @Environment(GadgetsModel.self) private var store
    @Environment(\.dismiss) private var dismiss
    @Environment(\.dynamicTypeSize) private var textSize
    let gadget: Gadget
    @State private var contact = ""
    @State private var sending = false
    @State private var error: String?
    @State private var sent = false
    @FocusState private var focused: Bool

    private var canSend: Bool { !sending && !contact.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }

    var body: some View {
        VStack(alignment: .leading, spacing: AppSpace.s4) {
            TopBarLayout(mayStack: true, mustStack: textSize.isAccessibilitySize) {
                Text(GadgetSharingText.shareTitle(gadget.name)).font(AppFont.navigationTitle)
                    .multilineTextAlignment(.center).accessibilityAddTraits(.isHeader)
                Button { dismiss() } label: {
                    Text(sent ? String(localized: "Done") : String(localized: "Cancel")).frame(minWidth: 44, minHeight: 44)
                }.disabled(sending).accessibilityIdentifier("gadget.share.close")
                Color.clear.frame(width: 0, height: 0).accessibilityHidden(true)
            }
            VStack(alignment: .leading, spacing: AppSpace.s2) {
                TextField(GadgetSharingText.contactPlaceholder, text: $contact)
                    .font(AppFont.body).focused($focused)
                    .keyboardType(.emailAddress).textInputAutocapitalization(.never).autocorrectionDisabled()
                    .submitLabel(.send).onSubmit { if canSend { send() } }
                    .padding(.horizontal, AppSpace.s3).frame(minHeight: 44).fieldSurface(focused: focused)
                    .disabled(sending).accessibilityIdentifier("gadget.share.contact")
                Text(GadgetSharingText.shareHelp(gadget.name)).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                    .fixedSize(horizontal: false, vertical: true)
            }
            Button(action: send) { Text(GadgetSharingText.sendInvite).frame(maxWidth: .infinity, minHeight: 44) }
                .buttonStyle(PrimaryButtonStyle()).disabled(!canSend)
                .accessibilityIdentifier("gadget.share.send")
            if let error {
                StatusLine(text: error, tone: .attention).accessibilityIdentifier("gadget.share.error")
            } else if sent {
                StatusLine(text: GadgetSharingText.inviteSent).accessibilityIdentifier("gadget.share.sent")
            }
            Spacer(minLength: 0)
        }
        .padding(.horizontal, AppLayout.pageInset).padding(.vertical, AppSpace.s4)
        .foregroundStyle(InstantStyle.ink).tint(InstantStyle.forest)
        .interactiveDismissDisabled(sending)
        .onAppear { focused = true }
        .onChange(of: contact) { _, _ in if error != nil { error = nil } }
    }

    private func send() {
        guard canSend else { return }
        sending = true; error = nil; sent = false
        let input = contact
        Task {
            let refused = await store.invite(input, to: gadget, using: app)
            sending = false
            if let refused { error = refused } else { sent = true; contact = "" }
        }
    }
}

private struct GadgetRenameView: View {
    @Environment(AppModel.self) private var app
    @Environment(GadgetsModel.self) private var store
    @Environment(\.dismiss) private var dismiss
    let gadget: Gadget
    @State private var name: String
    @FocusState private var focused: Bool

    init(gadget: Gadget) {
        self.gadget = gadget
        _name = State(initialValue: gadget.name)
    }

    private var validName: Bool {
        GadgetsModel.validName(name)
    }

    var body: some View {
        VStack(alignment: .leading, spacing: AppSpace.s4) {
            HStack {
                Button { dismiss() } label: { Text("Cancel").frame(minWidth: 44, minHeight: 44) }.disabled(store.changingID != nil)
                Spacer()
                Text("Rename gadget").font(AppFont.navigationTitle)
                Spacer()
                Button {
                    Task { if await store.rename(gadget, name: name, using: app) { dismiss() } }
                } label: { Text(store.changingID != nil ? String(localized: "Saving…") : String(localized: "Save")).frame(minWidth: 44, minHeight: 44) }
                    .disabled(!validName || store.changingID != nil).accessibilityIdentifier("gadget.rename.save")
            }
            VStack(alignment: .leading, spacing: AppSpace.s2) {
                Text("Gadget name").font(AppFont.body).foregroundStyle(InstantStyle.muted)
                TextField("Gadget name", text: $name).font(AppFont.body).focused($focused)
                    .padding(.horizontal, AppSpace.s3).frame(minHeight: 44).fieldSurface(focused: focused)
                    .disabled(store.changingID != nil).accessibilityIdentifier("gadget.rename.name")
                Text("Use a name with 1–80 characters.").font(AppFont.meta).foregroundStyle(InstantStyle.muted)
            }
            if let error = store.mutationError {
                Text(error).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted).accessibilityIdentifier("gadget.rename.error")
            }
            Spacer(minLength: 0)
        }.padding(.horizontal, AppLayout.pageInset).padding(.vertical, AppSpace.s4).foregroundStyle(InstantStyle.ink).tint(InstantStyle.forest)
            .interactiveDismissDisabled(store.changingID != nil).onAppear { focused = true }
    }
}

private struct GadgetSetupView: View {
    @Environment(AppModel.self) private var app
    let setup: GadgetSetupModel
    let onDone: () -> Void
    @State private var ssid = ""
    @State private var password = ""

    var body: some View {
        VStack(alignment: .leading, spacing: AppSpace.s4) {
            switch setup.step {
            case .unavailable(let message):
                heading(String(localized: "Bluetooth is needed"), message)
            case .searching:
                heading(String(localized: "Looking for your gadget"), String(localized: "Turn it on and keep it nearby. A gadget that has been used before must be reset first: hold its button for 5 seconds."))
                if setup.nearby.isEmpty {
                    progress(String(localized: "Searching…"))
                } else {
                    VStack(spacing: 0) {
                        ForEach(Array(setup.nearby.enumerated()), id: \.element.id) { index, gadget in
                            Button { setup.connect(gadget) } label: {
                                ListRowLabel(icon: "bluetooth", title: gadget.name, detail: gadget.isSetUp ? String(localized: "Already set up · reset it to pair") : nil)
                            }.buttonStyle(RowPressStyle()).disabled(gadget.isSetUp).accessibilityIdentifier("gadget.nearby.\(gadget.name)")
                        }
                    }
                }
            case .connecting:
                heading(String(localized: "Connecting to \(setup.gadgetName)"), String(localized: "Keep your iPhone close to the gadget."))
                progress(String(localized: "Opening a secure setup session…"))
            case .confirm:
                heading(String(localized: "Press the button on your gadget"), String(localized: "A short press on \(setup.gadgetName) confirms that this is the gadget you're holding."))
                progress(String(localized: "Waiting for the press…"))
            case .wifi:
                heading(String(localized: "Choose Wi-Fi for \(setup.gadgetName)"), String(localized: "The gadget uses this network on its own. The password goes straight to the gadget over the encrypted session."))
                if let error = setup.wifiError {
                    StatusLine(text: error, tone: .attention).accessibilityIdentifier("gadget.wifi.error")
                }
                wifiForm
            case .joining(let stage):
                heading(String(localized: "Setting up \(setup.gadgetName)"), String(localized: "This takes up to a minute."))
                progress(joining(stage))
            case .done:
                heading(String(localized: "\(setup.gadgetName) is ready"), app.activeFamilyName.map { String(localized: "It's connected to \($0). Everyone in the group can use it. Try saying something to it.") } ?? String(localized: "It's connected to your account. Try saying something to it."))
                GadgetActionButton(title: String(localized: "Done"), symbol: "checkmark", action: onDone).accessibilityIdentifier("gadget.setup.done")
            case .failed(let message):
                heading(String(localized: "Setup didn't finish"), message)
                GadgetActionButton(title: String(localized: "Try again"), symbol: "arrow.clockwise") { setup.start() }.accessibilityIdentifier("gadget.setup.retry")
            }
            switch setup.step {
            case .searching, .unavailable:
                GadgetDiscoveryLinks().padding(.top, AppSpace.s5)
            default:
                EmptyView()
            }
        }
    }

    private func joining(_ stage: GadgetSetupModel.Joining) -> String {
        switch stage {
        case .preparing: String(localized: "Preparing your gadget…")
        case .wifi: String(localized: "Joining Wi-Fi…")
        case .impo: String(localized: "Connecting to Impo…")
        case .online: String(localized: "Waiting for \(setup.gadgetName) to come online…")
        }
    }

    @ViewBuilder private var wifiForm: some View {
        VStack(spacing: AppSpace.s3) {
            TextField("Network name", text: $ssid)
                .textInputAutocapitalization(.never).autocorrectionDisabled()
                .padding(.horizontal, AppSpace.s3).frame(minHeight: 44).fieldSurface().accessibilityIdentifier("gadget.wifi.ssid")
            SecureField("Password", text: $password)
                .padding(.horizontal, AppSpace.s3).frame(minHeight: 44).fieldSurface().accessibilityIdentifier("gadget.wifi.password")
        }
        GadgetActionButton(title: String(localized: "Connect"), symbol: "wifi") { setup.join(ssid: ssid, password: password) }
            .disabled(ssid.trimmingCharacters(in: .whitespaces).isEmpty || password.isEmpty)
            .accessibilityIdentifier("gadget.wifi.connect")
        HStack {
            SectionEyebrow(text: String(localized: "Networks the gadget can see"))
            Spacer()
            if setup.isScanningWiFi { ProgressView().controlSize(.small).tint(InstantStyle.forest) }
            else { Button("Scan again") { setup.scanWiFi() }.font(AppFont.bodySmall).frame(minHeight: 44) }
        }.padding(.top, AppSpace.s1)
        if !setup.networks.isEmpty {
            VStack(spacing: 0) {
                ForEach(Array(setup.networks.enumerated()), id: \.element.id) { index, network in
                    if index > 0 { Rectangle().fill(InstantStyle.border).frame(height: 1).padding(.leading, AppSpace.s3) }
                    Button { ssid = network.ssid } label: {
                        HStack {
                            Text(network.ssid).font(AppFont.body)
                            Spacer()
                            if ssid == network.ssid { ImpoIcon("checkmark").foregroundStyle(InstantStyle.forest) }
                            if network.secure { ImpoIcon("lock.fill", size: 12).foregroundStyle(InstantStyle.muted) }
                        }.padding(.horizontal, AppSpace.s3).frame(minHeight: 48).contentShape(Rectangle())
                    }.buttonStyle(RowPressStyle())
                }
            }.paperSurface(cornerRadius: AppRadii.lg)
        }
    }

    private func heading(_ title: String, _ detail: String) -> some View {
        PageHeading(title: title, subtitle: detail)
    }

    private func progress(_ text: String) -> some View {
        HStack(spacing: AppSpace.s2) {
            ProgressView().controlSize(.small).tint(InstantStyle.forest)
            Text(text).font(AppFont.meta.weight(.medium)).foregroundStyle(InstantStyle.forest)
        }.accessibilityIdentifier("gadget.setup.progress")
    }
}

private struct GadgetActionButton: View {
    let title: String
    let symbol: String
    let action: () -> Void
    var body: some View {
        Button(action: action) { ImpoLabel(title, icon: symbol) }
            .buttonStyle(PrimaryButtonStyle())
    }
}

/// The composer's Live tile with several gadgets online: choose the one to go Live with.
struct GadgetLivePicker: View {
    let gadgets: [Gadget]
    let choose: (Gadget) -> Void
    #if targetEnvironment(macCatalyst)
    @Environment(\.dismiss) private var dismiss
    #endif

    var body: some View {
        VStack(alignment: .leading, spacing: AppSpace.s2) {
            Text("Go Live with").font(AppFont.rowTitle).foregroundStyle(InstantStyle.ink)
                .padding(.horizontal, AppSpace.s3).padding(.top, AppSpace.s5)
            ScrollView {
                LazyVStack(spacing: 0) {
                    ForEach(gadgets) { gadget in
                        Button { Haptics.action(); choose(gadget) } label: {
                            HStack(spacing: AppSpace.s3) {
                                ImpoIcon("waypoints", size: 19).foregroundStyle(InstantStyle.icon)
                                    .frame(width: 24).accessibilityHidden(true)
                                VStack(alignment: .leading, spacing: 3) {
                                    Text(gadget.name).font(AppFont.rowTitle).foregroundStyle(InstantStyle.ink)
                                    if gadget.live != nil {
                                        Text("Live now").font(AppFont.meta.weight(.medium)).foregroundStyle(InstantStyle.success)
                                    } else {
                                        GadgetConnectionStatus(gadget: gadget)
                                    }
                                }
                                Spacer(minLength: 4)
                                ImpoIcon("audio-lines", size: 18).foregroundStyle(InstantStyle.icon).accessibilityHidden(true)
                            }.frame(maxWidth: .infinity, minHeight: 64, alignment: .leading)
                                .padding(AppSpace.s3).contentShape(Rectangle())
                        }.buttonStyle(RowPressStyle())
                            .accessibilityLabel(gadget.live != nil ? String(localized: "Join Live on \(gadget.name)") : String(localized: "Go Live with \(gadget.name)"))
                            .accessibilityIdentifier("live.pick.\(gadget.id)")
                    }
                }
            }
            #if targetEnvironment(macCatalyst)
            Button("Cancel") { dismiss() }.buttonStyle(TextButtonStyle(fills: false)).fixedSize()
                .keyboardShortcut(.cancelAction).padding(.horizontal, AppSpace.s3).padding(.bottom, AppSpace.s3)
            #endif
        }.padding(.horizontal, AppSpace.s2).frame(maxWidth: .infinity, alignment: .leading)
            .accessibilityIdentifier("live.picker")
    }
}

extension View {
    /// Gadget Live opened from the composer's Live tile: the picker when several gadgets are online, then the Live.
    func gadgetLive(gadget: Binding<Gadget?>, picks: Binding<[Gadget]?>, onDismiss: @escaping () -> Void) -> some View {
        fullScreenCover(item: gadget, onDismiss: onDismiss) { gadget in
            GadgetLiveView(gadget: gadget, backTitle: String(localized: "Back to chat")).swipeToDismiss()
        }
        .sheet(isPresented: Binding(get: { picks.wrappedValue != nil }, set: { if !$0 { picks.wrappedValue = nil } })) {
            GadgetLivePicker(gadgets: picks.wrappedValue ?? []) { chosen in picks.wrappedValue = nil; gadget.wrappedValue = chosen }
                .presentationDetents([.medium]).presentationDragIndicator(.visible).presentationBackground(InstantStyle.paper)
        }
    }
}

enum GadgetShopText {
    static var official: String { String(localized: "Official gadgets") }
    static var buildYourOwn: String { String(localized: "Build your own gadget") }
    static var offer: String { String(localized: "You can buy a gadget") }
    static func offer(_ products: [GadgetShopCatalog.Product]) -> String {
        guard products.count == 1, let name = products.first?.name else { return offer }
        return String(localized: "You can buy \(name)")
    }
}

@MainActor @Observable
final class GadgetShopStore {
    static let shared = GadgetShopStore()

    private(set) var catalog: GadgetShopCatalog?
    private(set) var images: [URL: UIImage] = [:]
    @ObservationIgnored private var running: Task<Void, Never>?
    @ObservationIgnored private var readKept = false
    @ObservationIgnored private var refreshedAt: Date?
    @ObservationIgnored private var imageLoads: [URL: Task<Void, Never>] = [:]
    @ObservationIgnored private var checkedImages: Set<URL> = []

    nonisolated static var chineseInterface: Bool { InterfaceLanguage.isChinese(InterfaceLanguage.current) }

    var products: [GadgetShopCatalog.Product] {
        guard Self.chineseInterface else { return [] }
        return catalog?.products(for: InterfaceLanguage.current) ?? []
    }

    nonisolated private static var folder: URL { URL.cachesDirectory.appending(path: "GadgetShop", directoryHint: .isDirectory) }
    nonisolated private static var catalogFile: URL { folder.appending(path: "shop.v1.json") }
    nonisolated private static func imageFile(_ url: URL) -> URL { folder.appending(path: GadgetShopCatalog.keptName(for: url)) }

    func refresh(ifOlderThan age: TimeInterval) async {
        guard Self.chineseInterface else { return }
        if let running { return await running.value }
        let task = Task { await fill(age: age) }
        running = task
        await task.value
        running = nil
    }

    private func fill(age: TimeInterval) async {
        if !readKept {
            readKept = true
            if let kept = await Task.detached(priority: .utility, operation: { Self.keptCatalog() }).value {
                if catalog == nil { catalog = kept.catalog }
                if refreshedAt == nil { refreshedAt = kept.saved }
            }
        }
        if let refreshedAt, Date().timeIntervalSince(refreshedAt) < age { return }
        guard let fresh = try? await GadgetShopCatalog.fetch() else { return }
        catalog = fresh.catalog
        refreshedAt = Date()
        let data = fresh.data
        Task.detached(priority: .utility) { Self.keep(data, at: Self.catalogFile) }
    }

    func loadImage(_ url: URL) async {
        if let load = imageLoads[url] { return await load.value }
        guard images[url] == nil || !checkedImages.contains(url) else { return }
        let task = Task { await fillImage(url) }
        imageLoads[url] = task
        await task.value
        imageLoads[url] = nil
    }

    private func fillImage(_ url: URL) async {
        let file = Self.imageFile(url)
        if images[url] == nil, let data = await Task.detached(priority: .utility, operation: { try? Data(contentsOf: file) }).value,
           let image = UIImage(data: data) {
            images[url] = image
        }
        let fetched = try? await GadgetShopCatalog.fetchImage(url)
        checkedImages.insert(url)
        guard let fetched, let image = UIImage(data: fetched) else { return }
        images[url] = image
        await Task.detached(priority: .utility) { Self.keep(fetched, at: file) }.value
    }

    nonisolated private static func keptCatalog() -> (catalog: GadgetShopCatalog, saved: Date)? {
        guard let data = try? Data(contentsOf: catalogFile),
              let catalog = try? JSONDecoder().decode(GadgetShopCatalog.self, from: data) else { return nil }
        let saved = (try? catalogFile.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate) ?? .distantPast
        return (catalog, saved)
    }

    nonisolated private static func keep(_ data: Data, at file: URL) {
        try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        try? data.write(to: file, options: .atomic)
    }
}

private struct GadgetShopPicture: View {
    let url: URL

    var body: some View {
        let store = GadgetShopStore.shared
        Color.clear
            .aspectRatio(1, contentMode: .fit)
            .overlay {
                if let image = store.images[url] {
                    Image(uiImage: image).resizable().aspectRatio(contentMode: .fill)
                }
            }
            .background(InstantStyle.secondary)
            .clipped()
            .task(id: url) { await store.loadImage(url) }
            .accessibilityHidden(true)
    }
}

struct GadgetShopOffer: View {
    var inCard = false

    var body: some View {
        let products = GadgetShopStore.shared.products
        if !products.isEmpty { GadgetShopSection(products: products, title: GadgetShopText.offer(products), inCard: inCard) }
    }
}

private struct GadgetShopSection: View {
    let products: [GadgetShopCatalog.Product]
    var title = GadgetShopText.official
    var inCard = false
    @Environment(\.openURL) private var openURL
    @State private var opening: String?

    var body: some View {
        VStack(alignment: .leading, spacing: AppSpace.s3) {
            SectionEyebrow(text: title)
            if inCard { cards } else { cards.padding(AppSpace.s1).paperSurface() }
        }
    }

    private var cards: some View {
        VStack(spacing: 0) {
            ForEach(products) { product in
                Button { buy(product) } label: { card(product) }
                    .buttonStyle(RowPressStyle()).disabled(opening != nil)
                    .accessibilityIdentifier("gadgets.shop.\(product.id)")
            }
        }
    }

    private func buy(_ product: GadgetShopCatalog.Product) {
        Haptics.tap()
        guard let address = product.openlink else { return openURL(product.url) }
        opening = product.id
        Task {
            defer { opening = nil }
            if let link = try? await GadgetShopCatalog.fetchOpenlink(address), await UIApplication.shared.open(link) { return }
            openURL(product.url)
        }
    }

    private func card(_ product: GadgetShopCatalog.Product) -> some View {
        HStack(alignment: .center, spacing: AppSpace.s3) {
            GadgetShopPicture(url: product.image)
                .frame(width: 88, height: 88)
                .clipShape(RoundedRectangle(cornerRadius: AppRadii.md, style: .continuous))
            VStack(alignment: .leading, spacing: 3) {
                Text(product.name).font(AppFont.rowTitle).foregroundStyle(InstantStyle.ink)
                if !product.summary.isEmpty {
                    Text(product.summary).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted).lineLimit(2)
                }
                if !product.price.isEmpty {
                    Text(product.price).font(AppFont.rowTitle).foregroundStyle(InstantStyle.accent)
                }
                if !product.seller.isEmpty {
                    Text(product.seller).font(AppFont.meta).foregroundStyle(InstantStyle.muted).lineLimit(1)
                }
            }.frame(maxWidth: .infinity, alignment: .leading).multilineTextAlignment(.leading)
            if opening == product.id { ProgressView().controlSize(.small) }
            else { ImpoIcon("arrow-up-right", size: 14).foregroundStyle(InstantStyle.icon).accessibilityHidden(true) }
        }
        .padding(.horizontal, inCard ? 0 : AppSpace.s3).padding(.vertical, AppSpace.s3).contentShape(Rectangle())
    }
}
