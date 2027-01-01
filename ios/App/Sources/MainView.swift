import SwiftUI
import ConversationUI
import InstantClient
import ManusUI

struct MainView: View {
    @Environment(AppModel.self) private var model
    @Environment(ConversationsModel.self) private var tasks
    @Environment(GadgetsModel.self) private var gadgets
    @Environment(ListeningModel.self) private var listening
    @Environment(ClientPermissions.self) private var permissions
    @Environment(\.scenePhase) private var phase
    #if DEBUG
    @State private var path: [GroupRoute] = ProcessInfo.processInfo.arguments.contains("--settings-screen") ? [.me] : []
    @State private var composerFocused = ProcessInfo.processInfo.arguments.contains("--composer-focused")
    @State private var showCall = ProcessInfo.processInfo.arguments.contains("--call-preview")
    @State private var attachmentPanel = ProcessInfo.processInfo.arguments.contains("--attachment-panel")
    @State private var stickerPanel = ProcessInfo.processInfo.arguments.contains("--sticker-panel")
    @State private var groupAsk = GroupAskAgentState(
        idleTimeout: ProcessInfo.processInfo.arguments.contains("--ask-impo-short-idle") ? 10 : GroupAskAgentState.idleLimit)
    #else
    @State private var path: [GroupRoute] = []
    @State private var composerFocused = false
    @State private var showCall = false
    @State private var attachmentPanel = false
    @State private var stickerPanel = false
    @State private var groupAsk = GroupAskAgentState()
    #endif
    @State private var ipad = IPadNavigationState(settingsPage: SettingsView.launchRoute)
    @State private var mainChatInput = ComposerTextView.Session()
    @State private var revealPendingInvites = false
    @State private var chatHeaderHeight: CGFloat = 0
    @State private var layout = IPadLayout.phone
    @State private var invite: FamilyInviteSheet.Presentation?
    @State private var personCard: PersonCardTarget?
    #if IMPO_STORY_PREVIEW
    @State private var story: StoryPresentation?
    #endif
    @State private var startGroupWith: FamilyPerson?
    @State private var showConnections = false
    @State private var composerScope: PrimaryPageScope?
    @State private var draft = MainChatComposerDraft()
    @State private var acceptedBody: String?
    @State private var mentionEdit: ComposerMentionEdit?
    @State private var mentionCaret: ComposerMentionCaret?
    @State private var skillQuery: String?
    @State private var mentionX: CGFloat?
    @State private var mentionRowX: CGFloat = 0
    @State private var attachments: [UploadedAttachment] = []
    @State private var keptAttachments: [String: [UploadedAttachment]] = [:]
    @State private var voice = VoiceInput()
    @State private var homeVoice = VoiceInput()
    @State private var groupAgentIntro = GroupAgentIntroVisit()
    @State private var boostIntro: BoostIntroVisit?
    @State private var showAskAgentHint = false
    @State private var replacementDraft: String?
    @State private var showLinksPrompt = false
    @State private var sharedFiles: [IncomingAttachment] = []
    @State private var choosingShareSpace = false
    @State private var shareChoice: String?
    @State private var sharePicked = false
    @State private var rewindPosition: CGPoint?
    @State private var openRewindAfterConversation = false
    @State private var shareProblem: String?
    /// The composer's Live tile: the gadget whose Live is open, the online gadgets to pick from, or why nothing opened.
    @State private var liveGadget: Gadget?
    @State private var livePicks: [Gadget]?
    @State private var liveNotice: String?
    @State private var forwarding = MessageForwarding()
    @AppStorage(AutoRead.key) private var autoRead = false
    @AppStorage(GroupAgentIntroVisit.seenKey) private var groupAgentIntroSeen = false
    @AppStorage("chat.askAgentHintSeen") private var askAgentHintSeen = false
    @ScaledMetric(relativeTo: .body) private var skillRowHeight: CGFloat = 60
    @ScaledMetric(relativeTo: .body) private var mentionRowHeight: CGFloat = 44

    private var composer: String {
        get { composerScope == pageScope ? draft.text : "" }
        nonmutating set {
            resetComposerForScope()
            acceptedBody = nil
            if draft.recoverableText == newValue { draft.recoverableText = nil }
            draft.text = newValue
            if let gadget = draft.gadget, !newValue.contains("@" + gadget.name) { draft.gadget = nil }
            if let picked = draft.mentions { draft.mentions = picked.filter { newValue.contains("@" + $0.name) }.nilIfEmpty }
            keepComposer()
        }
    }

    // A keyboard can deliver a whole final revision to the new first responder. Keep
    // ambiguous input recoverable, separate from the draft that enables Send.
    private func editComposer(_ value: String, in scope: PrimaryPageScope) {
        guard scope == pageScope else { return }
        resetComposerForScope()
        if draft.text.isEmpty, !mainChatInput.isPasting, let acceptedBody,
           MainChatComposerDraft.isFinalRevision(value, of: acceptedBody) {
            draft.recoverableText = value
            mainChatInput.clearHeldText(value)
            keepComposer()
            return
        }
        composer = value
    }

    private var composerFile: DriveFileReference? {
        get { composerScope == pageScope ? draft.file : nil }
        nonmutating set { resetComposerForScope(); draft.file = newValue; keepComposer() }
    }

    var body: some View {
        sharePresentations
        .familyNoticeAlert(model)
        .forwardSheet(forwarding, model: model)
        .onChange(of: forwarding.personalDraft?.id) { _, id in if id != nil { openForwardedDraft() } }
        .onChange(of: model.listeningScope) { _, _ in if forwarding.personalDraft != nil { openForwardedDraft() } }
        .onChange(of: forwarding.selection.isActive) { _, active in if active { closeComposerInputs() } }
        .environment(forwarding)
        #if os(iOS) && !targetEnvironment(macCatalyst)
        .modifier(MiniGameChatHost())
        #endif
        #if IMPO_STORY_PREVIEW
        .modifier(StoryTurnAlerts(route: $story, covered: autoReadScreen.covered) { owner, instance in
            closeComposerInputs()
            let destination = model.enterGroupChat(owner: owner)
            resetComposerForScope()
            showGroupChat(destination, animated: false)
            story = StoryPresentation(owner: owner, instanceId: instance)
        })
        #endif
        .onChange(of: model.openFamily, initial: true) { _, open in
            guard open else { return }
            model.openFamily = false; tasks.route = nil
            if model.isFamilyContext {
                openGroup(tab: .members)
            } else {
                path = [.manageGroups]
            }
        }
        .onChange(of: phase) { _, phase in
            if phase == .active { groupAsk.expire(); Task { await model.restoreConversation() }; deliverShares() }
            else if phase == .background { model.suspendStream(); DeliveredFileCache.trimSoon() }
        }
        .onChange(of: model.useLiveBackend) { _, _ in model.changeChatMode() }
        // An account that finished onboarding before links existed is asked once; a swipe away counts as Not now.
        .onChange(of: model.needsLinksPrompt, initial: true) { _, needed in if needed && path.last != .me { showLinksPrompt = true } }
        .sheet(isPresented: $showLinksPrompt, onDismiss: { if model.needsLinksPrompt { model.skipLinksPrompt() } }) {
            ProfileLinksPrompt().environment(model)
        }
        #if targetEnvironment(macCatalyst)
        .onReceive(NotificationCenter.default.publisher(for: .showImpoSettings)) { _ in openIPadSettings() }
        #endif
    }

    private var chatLifecycle: some View {
        skillAwareContent
        .task(id: "\(model.listeningScope ?? "")|\(model.defersChatDelivery)") { await model.openChatIfNeeded() }
        .task(id: model.listeningScope) {
            tasks.configure(scope: model.listeningScope)
            if !tasks.tasksLoaded { await tasks.refresh(using: model) }
        }
        // Device recoveries and the conversation list follow `deviceRecoveries` and `tasks` notices (contracts/sync.md).
        .onChange(of: listening.sessions.reviewCompleted) { _, completed in
            if completed != nil { model.appReview.completed(.rewindList) }
        }
        .onChange(of: model.replyStarted) { _, _ in Haptics.responseStarted() }
        .onChange(of: model.replyEnded) { _, end in
            if let end, phase == .active, model.viewing.mainChatOnScreen, model.viewing.conversationOnScreen == nil { Haptics.finished(failed: end.failed) }
            // Exactly the reply to this device's own message, ended completed with text while Main Chat is in front.
            if let id = AutoRead.message(for: end, enabled: autoRead, screen: autoReadScreen), let client = model.listeningClient() {
                ReadAloudPlayer.shared.autoStart(messageID: id, client: client, keepRecordingSession: listening.isRecording)
            }
        }
    }

    private var navigationLifecycle: some View {
        chatLifecycle
        .onChange(of: model.selectedTab) { _, tab in
            if tab != GroupTab.chat.rawValue { closeComposerInputs() }
        }
        .onChange(of: path) { old, new in
            groupAsk.changeGroup(from: old.first, to: new.first)
            if let circle = model.family.newCircle, old.first != new.first {
                if new.first == .entry(for: circle.id) { setGroupAsk(true) }
                else if old.first == .entry(for: circle.id) { model.family.newCircle = nil }
            }
            if new.last != .entry(for: model.activeOwnerID) {
                ChatOpenMonitor.cancel()
                closeComposerInputs()
            }
            if new == GroupRoute.path(owner: model.activeOwnerID) || new.isEmpty {
                model.selectedTab = GroupTab.chat.rawValue
            }
            if old.last == .me && new.last != .me {
                ipad.settingsPage = nil
                model.persistProfile(); Task { await model.restoreConversation() }
            }
        }
        .onChange(of: model.activeOwnerID) { _, owner in
            if case .group = path.first, path.first != .entry(for: owner) { path = [] }
        }
        .onChange(of: model.accountScope, initial: true) { old, current in
            if old != nil && old != current {
                path = []; ipad = IPadNavigationState(); invite = nil; sharedFiles = []
                listening.closeStartPage()
            }
        }
        .onChange(of: model.family.invites.map(\.id), initial: true) { _, ids in openWaitingInvite(ids) }
        .onChange(of: model.groupNavigationRequest, initial: true) { _, request in
            guard let request else { return }
            model.consumeGroupNavigationRequest(request)
            guard let destination = request.path(forAccount: model.accountScope, owner: model.activeOwnerID) else { return }
            model.selectedTab = request.tab.rawValue
            path = destination
        }
    }

    private func openWaitingInvite(_ ids: [String]) {
        guard let first = ids.first, let account = model.accountScope, !model.isFamilyContext,
              model.shareSpacesKnown, !model.shareSpaces.contains(where: { $0.ownerId != nil }) else { return }
        let key = "impo.invites.opened." + account
        var opened = UserDefaults.standard.stringArray(forKey: key) ?? []
        guard !opened.contains(first) else { return }
        opened.append(first)
        UserDefaults.standard.set(Array(opened.suffix(50)), forKey: key)
        model.openGroupPage(page: .invitations(first))
    }

    private var composerLifecycle: some View {
        navigationLifecycle
        .onChange(of: autoReadScreen.mainChat && !autoReadScreen.covered) { _, shown in model.mainChatOnScreen(shown) }
        .onAppear { model.mainChatOnScreen(autoReadScreen.mainChat && !autoReadScreen.covered) }
        .onDisappear { model.mainChatOnScreen(false) }
        .onChange(of: pageScope, initial: true) { _, _ in resetComposerForScope() }
        .task(id: groupAsk.deadline) {
            guard let deadline = groupAsk.deadline else { return }
            try? await Task.sleep(for: .seconds(max(0, deadline.timeIntervalSinceNow)))
            guard !Task.isCancelled, groupAsk.deadline == deadline else { return }
            groupAsk.expire()
        }
        .onChange(of: groupAsk.isOn) { _, isOn in
            if !isOn { showAskAgentHint = false }
        }
        .onChange(of: groupChatVisit) { previous, _ in
            if previous != nil {
                groupAgentIntro = GroupAgentIntroVisit()
                showAskAgentHint = false
            }
        }
        .task(id: showAskAgentHint) {
            guard showAskAgentHint else { return }
            try? await Task.sleep(for: .seconds(8))
            if !Task.isCancelled { showAskAgentHint = false }
        }
        .onChange(of: model.groupWorkAccess) { _, access in
            if !access.allowsWork {
                setGroupAsk(inNewCircle)
                closeComposerInputs()
                voice.leave(model.dictation)
                liveGadget = nil; livePicks = nil; replacementDraft = nil
            }
            deliverShares()
        }
        .onChange(of: model.pendingBriefDraft) { _, draft in
            guard let draft, model.groupWorkAccess.allowsWork else { return }
            model.pendingBriefDraft = nil
            offerDraft(draft)
        }
        .onChange(of: model.driveChatDraft?.id) { _, id in
            guard id != nil, let draft = model.driveChatDraft, draft.toAgent || model.groupWorkAccess.allowsWork else { return }
            openGroup()
            setGroupAsk(draft.toAgent)
            if let quote = draft.quote { composer = replyDraft(quote: quote, draft: composer) }
            composerFile = draft.file
            composerFocused = true
        }
        .alert("Use this suggestion?", isPresented: Binding(get: { replacementDraft != nil }, set: { if !$0 { replacementDraft = nil } }),
               presenting: replacementDraft) { draft in
            Button("Replace draft") { composer = draft; composerFocused = true; replacementDraft = nil }
            Button("Keep current draft", role: .cancel) { replacementDraft = nil }
        } message: { _ in Text("You already have a message in progress. Nothing will be sent automatically.") }
    }

    private var sharePresentations: some View {
        @Bindable var permissions = permissions
        return composerLifecycle
        .sheet(item: $permissions.presentation, onDismiss: { permissions.offerNotificationsIfNeeded() }) { sheet in
            Group {
                switch sheet {
                case .notifications: NotificationPermissionView()
                case .city: ManualCityView()
                }
            }.environment(model).environment(permissions).swipeToDismiss()
        }
        .task(id: model.listeningScope) { deliverShares() }
        .onChange(of: model.sharedInboxRequest) { _, _ in deliverShares() }
        .onChange(of: model.shareSpaces) { _, _ in Task { deliverShares() } }
        .onChange(of: model.shareSpacesKnown) { _, _ in Task { deliverShares() } }
        .sheet(isPresented: $choosingShareSpace, onDismiss: { if !sharePicked { cancelShares() }; sharePicked = false }) {
            ShareSpacePicker(spaces: model.shareSpaces, choose: chooseShareSpace, cancel: { choosingShareSpace = false })
                .environment(model)
                .presentationDetents([.medium, .large]).presentationDragIndicator(.visible).presentationBackground(InstantStyle.paper)
        }
    }

    private var skillAwareContent: some View {
        content
            .task(id: chatSkillsContext) {
                if chatSkillsContext != nil { _ = try? await model.refreshDriveSkills() }
            }
            .syncs(chatSkillsContext == nil ? [] : [SyncResource.drive]) {
                if chatSkillsContext != nil { _ = try? await model.refreshDriveSkills() }
            }
            .onChange(of: model.pendingSkillDraft) { _, context in
                guard let context else { return }
                model.pendingSkillDraft = nil
                guard model.driveLinkContext == context else { return }
                tasks.route = nil
                resetComposerForScope()
                openGroup()
                offerDraft(DriveText.newSkillDraft(inGroup: model.isFamilyContext))
            }
    }

    private var content: some View {
        @Bindable var model = model
        return navigation
        .overlay { rewindWindow }
        .overlay { RewindStartHost(seeAll: seeAllRewinds) }
        .task(id: model.gadgetMentionsAvailable && !model.isFamilyContext && mentionEdit != nil) {
            if model.gadgetMentionsAvailable, !model.isFamilyContext, mentionEdit != nil, !gadgets.loaded {
                await gadgets.refresh(using: model, automatic: true)
            }
        }
        .onChange(of: analyticsScreen, initial: true) { _, screen in UsageAnalytics.shared.screen(screen) }
        .onDisappear { UsageAnalytics.shared.screen(nil) }
        .sheet(item: $invite) { FamilyInviteFlow(presentation: $0) }
        .contentReportSheet()
        .fullScreenCover(isPresented: $showCall, onDismiss: { Task { await model.restoreConversation() } }) {
            CallView().readableColumn().id(model.listeningScope).swipeToDismiss()
        }
        .gadgetLive(gadget: $liveGadget, picks: $livePicks) { Task { await gadgets.refresh(using: model) } }
        .sheet(item: $model.paywall) { reason in ProPaywallView(reason: reason) }
        .onChange(of: listening.paywallRequested) { _, requested in
            if requested { listening.paywallRequested = false; model.paywall = .rewind }
        }
        .sheet(isPresented: $showConnections) { LibraryConnectionsView().swipeToDismiss() }
        .onChange(of: boostIntroVisit, initial: true) { _, visit in
            guard let visit, boostIntro == nil, BoostIntro.shouldShow(account: visit.account) else { return }
            boostIntro = visit
        }
        .sheet(item: $boostIntro) { visit in
            BoostIntroSheet(picture: model.spaceLook(visit.owner).picture,
                            shown: { BoostIntro.markSeen(account: visit.account) },
                            close: { boostIntro = nil },
                            openBoost: { boostIntro = nil; pushPage(.boost) })
        }
        .onChange(of: tasks.route) { _, route in
            ReadAloudPlayer.shared.stop()
            routeGadgetConversation()
            if layout.hasColumns {
                if route == nil { finishConversation() }
                else { closeComposerInputs() }
            }
        }
        .onChange(of: gadgets.gadgets) { _, _ in routeGadgetConversation() }
        .onChange(of: tabVisible(.locations), initial: true) { _, visible in model.familyHomeOnScreen = visible }
        .onDisappear { model.familyHomeOnScreen = false }
        .echoStopAlert(enabled: tasks.route == nil)
        .appReview(model.appReview, on: reviewScreen, moments: reviewMoments,
                   busy: reviewBusy, errors: reviewErrors)
    }

    private var reviewScreen: String {
        "\(model.accountScope ?? "")|\(path)|\(groupTab)|\(layout)|\(tasks.route?.id ?? "")"
    }

    private var reviewMoments: Set<AppReviewProgress.Moment> {
        var moments: Set<AppReviewProgress.Moment> = []
        if tabVisible(.chat) { moments.insert(.chat) }
        if tabVisible(.rewind) { moments.insert(.rewindList) }
        if let group = model.family.openFamily(model.activeOwnerID), group.isFamilyOwner,
           visibleTab(in: layout) != nil {
            moments.insert(.group(group.id))
        }
        return moments
    }

    private var reviewBusy: Bool {
        autoReadScreen.covered || composerFocused || attachmentPanel || stickerPanel || replacementDraft != nil
            || model.isThinking || model.familyNotice != nil
    }

    private var reviewErrors: [String?] {
        var errors = [model.familyNotice, shareProblem, listening.notice]
        if tabVisible(.chat) {
            errors += [model.composerNotice, model.deliveryRecovery,
                       model.connection == .unreachable ? "chatConnection" : nil]
        }
        if tabVisible(.rewind) { errors.append(listening.sessions.error) }
        if tabVisible(.members) { errors += [model.family.actionError, model.family.loadError] }
        return errors
    }

    private var navigation: some View {
        IPadNavigationHost(path: $path, ipad: $ipad, layout: $layout,
                           returnToGroups: returnToIPadGroups, openSettings: openIPadSettings, taskDismissed: finishConversation,
                           list: groupList, page: page) { route in
            conversationPage(route).swipeToDismiss().overlay { rewindWindow }.echoStopAlert()
        }
    }

    @ViewBuilder private func conversationPage(_ route: ConversationRoute) -> some View {
        Group {
            switch route {
            case .new(let prefill, let source): NewConversationView(prefill: prefill, feedSource: source)
            case .detail(let id): ConversationView(thread: tasks.thread(for: id, app: model))
            }
        }.readableColumn().id(route.id)
    }

    private func finishConversation() {
        if openRewindAfterConversation {
            openRewindAfterConversation = false
            openLiveRewind()
        }
        Task { await tasks.refresh(using: model) }
    }

    private func openIPadSettings(account: Bool = false) {
        if path.first != .me {
            ipad.rememberGroup(path)
            tasks.route = nil
            path = [.me]
        }
        if account { ipad.settingsPage = .account }
    }

    private func returnToIPadGroups() {
        if path.first == .me { path = ipad.restoreGroup(owner: model.activeOwnerID) }
        else if layout.hasColumns, !model.family.invites.isEmpty { revealPendingInvites.toggle() }
    }

    private func groupList(split: Bool) -> some View {
        GroupListView(selected: path.first, open: { space in
            let destination = model.enterGroupChat(owner: space.ownerId)
            resetComposerForScope()
            showGroupChat(destination, animated: !split)
            composerFocused = false
        }, destination: { path = [$0] }, openRewind: openListRewind,
                      homeAsk: HomeAsk(voice: homeVoice, open: { openImpo() }, type: { openImpo(typing: true) },
                                       ask: { words in
                                           guard openImpo() else { throw CancellationError() }
                                           if !model.send(words, toAgent: true) { composer = VoiceInput.joined(composer, words) }
                                       },
                                       keep: { words in
                                           guard openImpo() else { return }
                                           composer = VoiceInput.joined(composer, words)
                                       }),
                      showsMe: !split, revealPendingInvites: revealPendingInvites)
            #if IMPO_STORY_PREVIEW
            .environment(\.openStory, openStory)
            #endif
    }

    @discardableResult
    private func openImpo(typing: Bool = false) -> Bool {
        guard !model.familyOnly else { model.startPersonalSetup(); return false }
        let destination = model.enterGroupChat(owner: nil)
        resetComposerForScope()
        showGroupChat(destination, animated: true)
        composerFocused = typing
        return !model.isFamilyContext
    }

    private func showGroupChat(_ destination: [GroupRoute], animated: Bool) {
        tasks.route = nil
        var transaction = Transaction()
        transaction.disablesAnimations = !animated
        withTransaction(transaction) { path = destination }
    }

    @ViewBuilder private func page(_ route: GroupRoute, layout: IPadLayout) -> some View {
        let split = layout.hasColumns
        switch route {
        case .group(let owner):
            if owner == ShareSpaceRules.key(model.activeOwnerID) { groupContent(split: split) }
        case .me:
            if split { IPadEmptyDetail(settings: true) }
            else if layout == .compact { SettingsView(selection: compactSettings, onBack: returnToIPadGroups).readableColumn() }
            else { SettingsView { path = [] }.readableColumn() }
        case .setting(let setting):
            SettingsView(panel: setting, onBack: { ipad.settingsPage = nil }).readableColumn()
        case .conversation:
            if let route = tasks.route { conversationPage(route).echoStopAlert().environment(\.groupsListAlongside, split) }
        case .create:
            FamilySettingsView(creating: true, onCreated: didCreateGroup).readableColumn()
        case .manageGroups:
            FamilySettingsView(onOpenGroup: { showGroupChat($0, animated: !split) }).readableColumn()
        case .groupWorkRecovery:
            FamilySettingsView(recovery: true).readableColumn()
        case .details:
            groupDetails(split: split)
        case .moments:
            SettingsPage(title: FeatureNames.moments) {
                TodayView(openConnections: { pushPage(.connections) })
            }.readableColumn().id(model.listeningScope)
        case .photos:
            photoRecap.readableColumn()
        case .liveRewind:
            SettingsPage(title: String(localized: "Rewind")) { MemoriesView() }.readableColumn()
        case .invitations(let inviteID):
            FamilyInvitationsView(preferredInviteID: inviteID, onOpenGroup: { showGroupChat($0, animated: !split) }).readableColumn()
        case .memory:
            AboutYouView(openMainChat: { if path.last == .memory { openGroup() } },
                         onBack: { closePage(.memory) }).readableColumn()
        case .logins:
            SettingsPage(title: String(localized: "Saved logins"), space: true) { SavedLoginsView(embedded: true) }.readableColumn()
        case .model:
            ModelSettingsView(openBoost: { pushPage(.boost) }).readableColumn()
        case .instructions:
            CustomInstructionsView().readableColumn()
        case .usage:
            UsageSettingsView(openBoost: { pushPage(.boost) }).readableColumn()
        case .boost:
            GroupBoostView(owner: model.activeOwnerID).id(model.activeOwnerID).readableColumn()
        case .sharedLinks:
            SharedLinksView().readableColumn()
        case .connections:
            LibraryConnectionsView(externalServices: true).readableColumn()
        case .browser:
            let scope = model.listeningScope
            let close = { if model.listeningScope == scope { closePage(.browser) } }
            PersonalBrowserView(onClose: close).id(scope)
        }
    }

    private var compactSettings: Binding<SettingsView.Route?> {
        Binding(get: { ipad.settingsPage }, set: { if !layout.hasColumns { ipad.settingsPage = $0 } })
    }

    private func groupContent(split: Bool) -> some View {
        let selecting = forwarding.selection.isActive
        let topInset = selecting ? 0 : chatHeaderHeight
        return VStack(spacing: 0) {
            if selecting {
                ForwardSelectionHeader(count: forwarding.selection.ids.count) { forwarding.cancel() }
            }
            RetainedTabPages(selection: tabVisible(.chat) ? 0 : nil, scope: pageScope, count: 1,
                             topInset: topInset,
                             resetPageCaches: { GeneratedSurfaceSessions.configure(scope: pageScope) }) { _ in
                AnyView(chat(split: split))
            }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .overlay(alignment: .top) { ScrollTopFade(height: 44) }
                .overlay(alignment: .top) {
                    if !selecting {
                        groupHeader(split: split)
                            .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { chatHeaderHeight = $0 }
                    }
                }
                .overlay(alignment: .top) {
                    if tabVisible(.chat), model.messages.isEmpty,
                       model.chatConnectionStatus(networkAvailable: listening.networkPathAvailable) == nil,
                       model.mainChatState == .loading {
                        ProgressView("Loading messages…")
                            .font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                            .padding(.horizontal, AppSpace.s3).padding(.vertical, AppSpace.s1)
                            .paperSurface(cornerRadius: AppRadii.lg)
                            .padding(.top, topInset + AppSpace.s1)
                            .allowsHitTesting(false)
                            .accessibilityIdentifier("chat.history.loading")
                    }
                }
        }
        .safeAreaInset(edge: .bottom, spacing: 0) {
            bottomDock(split: split)
        }
        .readableColumn()
        .background(InstantBackground())
        .environment(\.groupsListAlongside, split)
    }

    private func chat(split: Bool) -> some View {
        ChatView(onReply: { quote, toAgent in
            guard model.groupWorkAccess.allowsWork else { return }
            setGroupAsk(toAgent)
            composer = replyDraft(quote: quote, draft: composer)
            composerFocused = true
        },
                 onConnections: { showConnections = true },
                 onStartRewind: { if model.rewindAvailable { listening.openStartPage() } },
                 onCreateGroup: { pushPage(.create) },
                 onJoinGroup: { closeComposerInputs(); model.startFamilyJoin() },
                 listAlongside: split,
                 onInvitePeople: { invite = .init(group: $0) },
                 onAskImpo: { text in
            guard model.send(text, toAgent: true) else { return false }
            setGroupAsk(true)
            return true
        },
                 onBoost: { pushPage(.boost) })
            .gesture(ConversationTapToClose(enabled: true, close: closeComposerInputs))
            .environment(\.mentionMember, model.isFamilyContext && model.groupWorkAccess.allowsWork ? MentionMemberAction(mention: { mention($0) }) : nil)
            .environment(\.personCard, model.isFamilyContext ? PersonCardAction { personCard = PersonCardTarget(person: $0) } : nil)
            #if IMPO_STORY_PREVIEW
            .environment(\.openStory, openStory)
            #endif
            .sheet(item: $personCard, onDismiss: startPendingGroup) { target in
                PersonCardSheet(person: target.person, presence: model.presence, client: { model.familyClient() }) { startGroupWith = target.person; personCard = nil }
            }
    }

    private var taskActivity: GroupTaskActivity? {
        GroupTaskActivity(tasks: tasks.tasks, gadgetTasks: gadgets.conversationIDs)
    }

    private func groupDetails(split: Bool) -> some View {
        let active = path.last == .details && tasks.route == nil
        return GroupDetailPanel(tab: groupTab, activity: taskActivity, close: { closePage(.details) },
                                select: selectGroupTab, invite: { invite = .init(group: $0) }, openBoost: { pushPage(.boost) }) {
            switch groupTab {
            case .tasks:
                GroupTasksView(scope: model.listeningScope) { tasks.route = .detail($0) }
            case .files:
                DriveView(onBack: { closePage(.details) }, embedded: true, openPhotos: openPhotos,
                          openSharedLinks: model.isFamilyContext ? { pushPage(.sharedLinks) } : nil)
            case .members:
                FamilySettingsView(embedded: true, onBoost: { pushPage(.boost) }, onStartGroup: startGroup)
            case .locations:
                FamilyMapView(actions: familyMapActions, embeddedInGroup: true)
            case .toymix:
                #if os(iOS) && !targetEnvironment(macCatalyst)
                if let owner = model.activeOwnerID {
                    ToymixView(owner: owner).id(model.listeningScope)
                }
                #else
                EmptyView()
                #endif
            case .rewind:
                MemoriesView()
            case .gadgets:
                GadgetsView(isTab: true)
            case .agent:
                GroupAgentSettingsView(scope: model.listeningScope, open: pushPage)
            case .chat, .moments:
                EmptyView()
            }
        }
        .readableColumn()
        .environment(\.primaryPageActive, active && phase == .active)
        .environment(\.primaryPageSelected, path.contains(.details))
        .environment(\.groupsListAlongside, split)
        .id(pageScope)
    }

    private var openPhotos: (() -> Void)? {
        #if targetEnvironment(macCatalyst)
        if !model.isFamilyContext { return nil }
        #endif
        return { pushPage(.photos) }
    }

    @ViewBuilder private var photoRecap: some View {
        let back = { closePage(.photos) }
        if model.isFamilyContext { FamilyPhotosPage(familyName: model.activeFamilyName ?? FamilyText.family, onBack: back) }
        else { MyPhotosSheet(onBack: back) }
    }

    private var groupTab: GroupTab { model.groupTab }

    private func selectGroupTab(_ tab: GroupTab) {
        guard path.last == .details, GroupTab.tabs(inFamily: model.isFamilyContext).contains(tab) else { return }
        if tab == .gadgets { gadgets.selectedID = nil }
        model.selectedTab = tab.rawValue
    }

    private func tabVisible(_ tab: GroupTab) -> Bool {
        visibleTab(in: layout) == tab
    }

    private func visibleTab(in layout: IPadLayout) -> GroupTab? {
        ipad.visibleTab(groupTab, owner: model.activeOwnerID, path: path, layout: layout, hasTask: tasks.route != nil)
    }

    private var groupChatVisit: String? {
        tabVisible(.chat) ? model.activeOwnerID : nil
    }

    private var boostIntroVisit: BoostIntroVisit? {
        guard model.isFamilyContext, let owner = model.activeOwnerID, let account = model.accountId,
              visibleTab(in: layout) != nil, !autoReadScreen.covered else { return nil }
        return BoostIntroVisit(account: account, owner: owner)
    }

    private var chatSkillsContext: DriveLinkContext? {
        tabVisible(.chat) ? model.driveLinkContext : nil
    }

    private func openGroup(tab: GroupTab = .chat, page: GroupRoute? = nil) {
        model.selectedTab = tab.rawValue
        path = GroupRoute.path(owner: model.activeOwnerID, tab: tab, page: page)
    }

    private func startPendingGroup() {
        guard let person = startGroupWith else { return }
        startGroupWith = nil
        startGroup(with: person)
    }

    private func startGroup(with person: FamilyPerson) {
        model.family.createWith = person
        pushPage(.create)
    }

    private func pushPage(_ route: GroupRoute) {
        guard GroupRoute.canPush(route, from: path, owner: model.activeOwnerID, tab: groupTab) else { return }
        path.append(route)
    }

    private func popPage() {
        guard !path.isEmpty else { return }
        path.removeLast()
    }

    private func closePage(_ route: GroupRoute) {
        if path.last == route { popPage() }
    }

    private func didCreateGroup(_ group: Family, invited: [InviteOutcome]) {
        guard path.last == .create else { return }
        model.family.offeredSwitch = nil
        model.switchContext(to: group.id)
        openGroup()
        if !invited.isEmpty { invite = .init(group: group, afterCreation: true, invited: invited) }
    }

    private var rewindWindow: some View {
        FloatingRewind(position: $rewindPosition, overGroupList: path.isEmpty, split: layout.hasColumns) {
            if tasks.route != nil {
                openRewindAfterConversation = true
                tasks.route = nil
            } else {
                openLiveRewind()
            }
        }
    }

    private func openListRewind() {
        Haptics.tap()
        if listening.isListening {
            tasks.route = nil
            openLiveRewind(showsNote: false)
        } else {
            guard !model.familyOnly, !listening.isStarting, !listening.showStartPage else { return }
            tasks.route = nil
            closeComposerInputs()
            if model.isFamilyContext {
                model.switchContext(to: nil)
                if layout.hasColumns { openGroup() }
            }
            model.configurePersonalRewind(listening)
            listening.isPro = model.personalRewindIsPro
            listening.openStartPage()
        }
    }

    private var seeAllRewinds: (() -> Void)? {
        model.familyOnly ? nil : { openRewindList() }
    }

    private func openRewindList() {
        tasks.route = nil
        closeComposerInputs()
        model.switchContext(to: nil)
        openGroup(tab: .rewind)
    }

    private func openLiveRewind(showsNote: Bool = true) {
        guard let recording = listening.activeRewind, recording.ownerID != nil || !model.familyOnly else { return }
        closeComposerInputs()
        model.switchContext(to: recording.ownerID)
        if recording.ownerID == nil {
            openGroup(tab: .rewind)
        } else {
            openGroup(page: .liveRewind)
        }
        model.rewindNoteToOpen = showsNote ? recording.id.uuidString.lowercased() : nil
    }

    /// A backend/mode change can have a nil listening scope on both sides.
    private var pageScope: PrimaryPageScope {
        PrimaryPageScope(account: model.listeningScope, live: model.useLiveBackend, debug: model.debugMode, backend: model.backendURL)
    }

    /// One Call per account, and the microphone can serve Rewind or the Call, not both.
    /// The composer's Call tile; none in a Family context.
    private var callAction: (() -> Void)? {
        guard model.callsAvailable else { return nil }
        return { startCall() }
    }

    private func startCall() {
        guard model.callsAvailable else { return }
        composerFocused = false; attachmentPanel = false
        if listening.isListening { listening.notice = CallText.rewindBusy(model.assistantName); return }
        ReadAloudPlayer.shared.stop()
        showCall = true
    }

    /// Gadget Live from the composer: one online gadget starts at once, several are picked, none says why.
    private func startGadgetLive() {
        guard model.groupWorkAccess.allowsWork else { return }
        let scope = model.listeningScope
        composerFocused = false; attachmentPanel = false; liveNotice = nil
        Task {
            await gadgets.refresh(using: model)
            guard scope == model.listeningScope, model.groupWorkAccess.allowsWork else { return }
            if gadgets.error != nil, !gadgets.loaded { liveNotice = gadgets.error; return }
            switch GadgetLiveChoice(gadgets.gadgets) {
            case .start(let gadget): liveGadget = gadget
            case .pick(let online): livePicks = online
            case .noneOnline: liveNotice = GadgetLiveChoice.noneOnlineNotice
            case .nonePaired: liveNotice = GadgetLiveChoice.nonePairedNotice
            }
        }
    }

    private func routeGadgetConversation() {
        guard case .detail(let id) = tasks.route,
              let gadget = gadgets.gadgets.first(where: { $0.conversation?.taskId == id }) else { return }
        tasks.route = nil; gadgets.selectedID = gadget.id; openGroup(tab: .gadgets)
    }

    private var analyticsScreen: UsageAnalytics.Screen? {
        guard model.useLiveBackend && !model.debugMode else { return nil }
        if path.last == .me { return .settings }
        if path.last == .browser { return .browser }
        if tasks.route != nil { return .conversation }
        switch visibleTab(in: layout) {
        case .locations: return .map
        case .moments: return .today
        case .rewind: return .rewind
        case .gadgets: return .gadgets
        case .chat: return .mainChat
        case .tasks: return .triggers
        default: return nil
        }
    }

    private func openGroupDetails() {
        guard let first = GroupTab.tabs(inFamily: model.isFamilyContext).first else { return }
        closeComposerInputs()
        openGroup(tab: first)
    }

    #if IMPO_STORY_PREVIEW
    private var openStory: StoryOpenAction {
        StoryOpenAction { owner, instance in
            guard model.useLiveBackend, model.activeOwnerID == owner else { return }
            closeComposerInputs()
            story = StoryPresentation(owner: owner, instanceId: instance)
        }
    }
    #endif

    private func groupHeader(split: Bool) -> some View {
        HStack(alignment: .top, spacing: AppSpace.s2) {
            if split { Color.clear.frame(width: 44, height: 44) }
            else { backToList }
            VStack(spacing: 0) {
                ChatAgentButton(activity: taskActivity, open: openGroupDetails)
                GroupHeaderSubtitle()
            }
            .frame(maxWidth: .infinity, alignment: .center)
            VStack(alignment: .trailing, spacing: AppSpace.s2) {
                HStack(spacing: AppSpace.s2) {
                    if !model.isFamilyContext {
                        CircleButton(symbol: "settings", label: String(localized: "Settings"), action: openGroupDetails)
                            .accessibilityIdentifier("group.header.settings")
                    }
                    #if IMPO_STORY_PREVIEW
                    if let owner = model.activeOwnerID {
                        StoryDoor { openStory.open(owner, nil) }
                    }
                    #else
                    if model.isFamilyContext { Color.clear.frame(width: 44, height: 1) }
                    #endif
                }
                ChatHeaderSpeechButton(identifier: "group.header.stopReading") { ImpoIcon("volume-2", size: 19) }
            }
        }
        .padding(.horizontal, AppSpace.s4).padding(.top, AppSpace.s1).padding(.bottom, AppSpace.s2)
    }

    private var backToList: some View {
        let others = model.readState.marks
        let othersMark = ReadStateRules.otherSpacesMark(others)
        let invitations = model.family.invites.count
        let otherLabel = othersMark == .none ? "" : ReadStateRules.otherSpacesLabel(count: others.otherSpaces, new: others.otherSpacesNew)
        let inviteLabel = GroupInvitationDot.label(invitations)
        return CircleButton(symbol: "chevron-left", label: String(localized: "Back"), action: popPage)
            .overlay(alignment: .topTrailing) {
                if invitations == 0 || othersMark != .dot {
                    SpaceMenuMarkView(mark: othersMark).offset(x: 4, y: -2).allowsHitTesting(false)
                }
            }
            .overlay(alignment: others.otherSpaces > 0 ? .bottomTrailing : .topTrailing) {
                if invitations > 0 { GroupInvitationDot() }
            }
            .accessibilityValue([otherLabel, inviteLabel].filter { !$0.isEmpty }.joined(separator: ", "))
            .accessibilityIdentifier("group.back")
    }

    private var storyPresented: Bool {
        #if IMPO_STORY_PREVIEW
        story != nil
        #else
        false
        #endif
    }

    private var autoReadScreen: AutoRead.Screen {
        AutoRead.Screen(foreground: phase == .active,
                        mainChat: tabVisible(.chat),
                        covered: storyPresented || tasks.route != nil || showCall || liveGadget != nil || livePicks != nil
                            || showConnections || showLinksPrompt || model.paywall != nil || permissions.presentation != nil
                            || listening.showStartPage || model.familyJoin != nil || invite != nil || choosingShareSpace,
                        listening: model.dictation.isActive)
    }

    private var familyMapActions: FamilyMapActions {
        FamilyMapActions(
            openFamily: { selectGroupTab(.members) },
            ask: { question in
                guard model.groupWorkAccess.allowsWork else { return }
                setGroupAsk(true)
                var kept = composer
                while kept.last?.isWhitespace == true { kept.removeLast() }
                composer = kept.isEmpty ? question : kept + "\n" + question
                openGroup()
                composerFocused = true
            })
    }

    private var chatSendLabel: String {
        if model.isFamilyContext {
            let group = model.activeFamilyName ?? FamilyText.family
            return String(localized: "Send to group “\(group)”")
        }
        if composerScope == pageScope, let gadget = draft.gadget, gadget.target != nil, composer.contains("@" + gadget.name) {
            return String(localized: "Send to \(gadget.name)")
        }
        return String(localized: "Send to \(model.assistantName)")
    }

    private func bottomDock(split: Bool) -> some View {
        let scope = pageScope
        let access = model.groupWorkAccess
        let composerMode = MainChatComposerMode(inGroup: model.isFamilyContext)
        let mayUseLive: (() -> Void)? = if access.allowsWork { { startGadgetLive() } } else { nil }
        let askOnce: (([ComposerUpload]) -> Bool)? = if composerMode == .group {
            { send(uploads: $0, askOnce: true) }
        } else { nil }
        let showsAgentIntro = groupAgentIntro.shouldShow(seen: groupAgentIntroSeen, inGroupChat: groupChatVisit != nil, access: access)
        let skills = skillChoices
        let selecting = forwarding.selection.isActive
        let selectionBar = selecting ? ForwardSelectionBar(count: forwarding.selection.ids.count, canDelete: forwarding.canDeleteSelected(model: model),
                                                           limitReached: forwarding.limitReached, forward: { forwarding.forwardSelected(model: model) },
                                                           delete: { forwarding.deleteSelected(model: model) }) : nil
        return VStack(spacing: 10) {
            if !split {
                ListeningNoticeBanner(restart: openListRewind)
            }
            if let recovery = model.deliveryRecovery { OutgoingStorageRecoveryNotice(message: recovery, reload: model.reloadSavedMessages) }
            if !mentionChoices.isEmpty { mentionMenu(mentionChoices) }
            if !skills.isEmpty { skillMenu(skills) }
            if let file = composerFile { DriveComposerFile(file: file) { composerFile = nil } }
            if composerScope == scope, let held = draft.recoverableText, !selecting {
                recoverableInput(held, in: scope)
            }
            ChatComposer(text: Binding(get: { composer }, set: { editComposer($0, in: scope) }), focused: $composerFocused, mainChatInput: mainChatInput,
                         attachments: $attachments, incoming: $sharedFiles,
                         keepsAttachmentsBySpace: true,
                         placeholder: model.isFamilyContext ? String(localized: "Message the group…") : String(localized: "Say something to Impo…"),
                         agentTarget: model.isFamilyContext ? Binding(get: { groupAsk.isOn }, set: { setGroupAsk($0) }) : nil,
                         mainChatMode: composerMode, sendLabel: chatSendLabel,
                         acknowledgeAgentIntro: showsAgentIntro ? { groupAgentIntro.acknowledge(seen: &groupAgentIntroSeen) } : nil,
                         sendDisabled: model.deliveryRecovery != nil || unavailableGadget != nil, notice: composerNotice, panel: $attachmentPanel,
                         stickers: model.familyChatActive && !groupAsk.isOn ? $stickerPanel : nil,
                         voice: voice, onCall: access.allowsWork ? callAction : nil, onLive: mayUseLive,
                         onMention: { mentionEdit = $0; mentionX = $1 }, mentionCaret: mentionCaret,
                         onSkillQuery: { skillQuery = $0 },
                         onStopReply: model.canStopReply ? { model.stopReply() } : nil, stoppingReply: model.stoppingReply,
                         onSticker: { model.sendSticker($0) }, onSend: .queued { send(uploads: $0) },
                         onAskOnce: askOnce, onSpoken: sendSpoken, onVoice: model.familyChatActive ? { voiceNoteSender() } : nil)
                         .padding(.horizontal, 4)
                         .opacity(selecting ? 0 : 1).allowsHitTesting(!selecting).accessibilityHidden(selecting)
                         .overlay { if let selectionBar { selectionBar } }
        }
        .padding(.horizontal, 14).padding(.top, 8).padding(.bottom, 4)
        .overlay(alignment: .top) {
            VStack(spacing: AppSpace.s2) {
                if !split, model.messages.isEmpty,
                   let state = model.chatConnectionStatus(networkAvailable: listening.networkPathAvailable) {
                    ConversationConnectionPill(state: state) { model.retryConnection(model.retryChatHistory) }
                }
                if model.isFamilyContext && showAskAgentHint {
                    ComposerFloatingHint(text: FamilyText.askActive)
                }
                if let notice = forwarding.notice {
                    ForwardNoticePill(notice: notice, open: {
                        forwarding.notice = nil
                        showGroupChat(model.enterGroupChat(owner: notice.owner), animated: !split)
                    }, dismiss: { if forwarding.notice?.id == notice.id { forwarding.notice = nil } })
                }
            }
            .padding(.horizontal, 18)
            .alignmentGuide(.top) { $0[.bottom] }
        }
        .background {
            InstantBackground()
                .mask(LinearGradient(stops: [.init(color: .black.opacity(0), location: 0), .init(color: .black, location: 0.32)],
                                     startPoint: .top, endPoint: .bottom).ignoresSafeArea(edges: .bottom))
                .padding(.top, -24)
        }
    }

    private func recoverableInput(_ held: String, in scope: PrimaryPageScope) -> some View {
        HStack(spacing: AppSpace.s2) {
            Text("This looks like the message you just sent.")
                .font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                .fixedSize(horizontal: false, vertical: true)
                .frame(maxWidth: .infinity, alignment: .leading)
            Button("Restore") {
                guard pageScope == scope, draft.recoverableText == held else { return }
                offerDraft(held)
            }.frame(minHeight: 44)
            Button {
                guard pageScope == scope, draft.recoverableText == held else { return }
                draft.recoverableText = nil
                acceptedBody = nil
                keepComposer()
            } label: {
                ImpoIcon("xmark").frame(width: 44, height: 44).contentShape(Rectangle())
            }.accessibilityLabel("Discard")
        }
        .font(AppFont.meta.weight(.semibold)).foregroundStyle(InstantStyle.ink)
        .padding(.leading, 14).paperSurface(cornerRadius: AppRadii.lg)
    }

    private var unavailableGadget: String? {
        guard composerScope == pageScope, gadgets.loaded,
              let gadget = draft.gadget, let target = gadget.target, composer.contains("@" + gadget.name),
              !model.gadgetMentionsAvailable || !gadgets.gadgets.contains(where: { $0.pairingId == target.pairingId }) else { return nil }
        return gadget.name
    }

    private var composerNotice: ComposerNotice? {
        if let liveNotice {
            return ComposerNotice(text: liveNotice, action: .init(title: String(localized: "OK")) { self.liveNotice = nil })
        }
        if let unavailableGadget {
            return ComposerNotice(text: String(localized: "\(unavailableGadget) is unavailable. Choose a gadget from the @ list or delete its mention."))
        }
        if let problem = model.composerNotice ?? shareProblem { return ComposerNotice(text: problem) }
        return nil
    }

    private func setGroupAsk(_ on: Bool) {
        let wasOn = groupAsk.isOn
        groupAsk.set(on && model.isFamilyContext)
        if groupAsk.isOn {
            stickerPanel = false
            if !wasOn && groupAgentIntro.allowsHintAfterTurningOn(seen: &groupAgentIntroSeen) && !askAgentHintSeen {
                askAgentHintSeen = true
                showAskAgentHint = true
            }
        }
    }

    private func sendSpoken(_ text: String, toAgent: Bool) {
        if model.send(text, attachments: attachments, toAgent: toAgent, file: composerFile) {
            groupAsk.sent()
            composerFile = nil
            attachments = []; shareProblem = nil
        } else {
            composer = VoiceInput.joined(composer, text)
        }
    }

    private func voiceNoteSender() -> VoiceInput.SendClip? {
        guard let account = model.accountScope, let scope = model.listeningScope else { return nil }
        let held = Set(attachments.map(\.id)), heldFile = composerFile
        return { clip, sends in
            let here = model.listeningScope == scope && composerScope == pageScope
            let files = here ? attachments.filter { held.contains($0.id) } : []
            let file = here && composerFile == heldFile ? heldFile : nil
            guard model.sendGroupVoice(clip, scope: scope, account: account, attachments: files, file: file, sends: sends), here else { return }
            attachments.removeAll { files.contains($0) }
            if file != nil { composerFile = nil }
            shareProblem = nil
        }
    }

    private func send(uploads: [ComposerUpload] = [], askOnce: Bool = false) -> Bool {
        let files = attachments
        guard !composer.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || !files.isEmpty || !uploads.isEmpty,
              unavailableGadget == nil else { return false }
        let gadget = composerScope != pageScope ? nil : draft.gadget.flatMap { composer.contains("@" + $0.name) ? $0.target : nil }
        let toAgent = groupAsk.addressesAgent(once: askOnce)
        let mentions = composerScope != pageScope ? [] : draft.mentions ?? []
        let sending = composer
        guard model.send(sending, attachments: files, uploads: uploads, gadget: gadget, toAgent: toAgent, file: composerFile, mentions: mentions) else { return false }
        acceptedBody = QuotedDraft(sending).body.trimmingCharacters(in: .whitespacesAndNewlines)
        groupAsk.sent()
        draft = MainChatComposerDraft(recoverableText: draft.recoverableText)
        keepComposer()
        attachments = []; shareProblem = nil
        return true
    }

    private func resetComposerForScope() {
        let scope = pageScope
        guard composerScope != scope else { return }
        let changingSpace = composerScope != nil
        if let old = composerScope?.account { keptAttachments[old] = attachments.isEmpty ? nil : attachments }
        composerScope = scope
        acceptedBody = nil
        draft = ConversationStore.kept(MainChatComposerDraft.self, named: "chat-draft", scope: scope.account) ?? MainChatComposerDraft()
        if changingSpace { closeComposerInputs() }
        attachments = scope.account.flatMap { keptAttachments.removeValue(forKey: $0) } ?? []
        sharedFiles = []; shareProblem = nil
        showConnections = false; replacementDraft = nil; mentionEdit = nil; mentionCaret = nil; skillQuery = nil; setGroupAsk(inNewCircle)
    }

    private var inNewCircle: Bool {
        guard let circle = model.family.newCircle, let owner = model.activeOwnerID else { return false }
        return circle.id.lowercased() == owner.lowercased()
    }

    private func keepComposer() {
        guard composerScope == pageScope, let scope = pageScope.account else { return }
        if draft.text.isEmpty && draft.file == nil && draft.recoverableText == nil { ConversationStore.dropKept("chat-draft", scope: scope) }
        else { ConversationStore.keep(draft, named: "chat-draft", scope: scope) }
        model.groupDraftChanged(scope: scope, text: draft.preview)
    }

    private func mention(_ person: MemberMention) {
        let quoted = QuotedDraft(composer)
        composer = quoted.with(body: MainChatMentions.inserting(quoted.body, name: person.name))
        pick(person)
        mentionCaret = nil
        composerFocused = true
    }

    private func pick(_ person: MemberMention) {
        draft.mentions = ((draft.mentions ?? []).filter { $0.userId != person.userId } + [person])
        keepComposer()
    }

    private func closeComposerInputs() {
        mainChatInput.endEditing()
        if composerFocused { composerFocused = false }
        if stickerPanel { stickerPanel = false }
        if attachmentPanel { attachmentPanel = false }
    }

    private func offerDraft(_ draft: String) {
        if composer.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || composer == draft {
            composer = draft
            composerFocused = true
        } else {
            replacementDraft = draft
        }
    }

    private var skillChoices: [DriveSkill] {
        guard composerFocused, let skillQuery, composer == skillQuery else { return [] }
        return SkillCommands.choices(for: skillQuery, in: model.keptDriveSkills?.skills ?? [])
    }

    private func skillMenu(_ choices: [DriveSkill]) -> some View {
        ScrollView {
            VStack(spacing: 0) {
                ForEach(choices) { skill in
                    Button {
                        Haptics.action()
                        composer = SkillCommands.completing(composer, with: skill.command)
                        composerFocused = true
                    } label: {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(skill.command).font(AppFont.rowTitle).foregroundStyle(InstantStyle.ink).lineLimit(1)
                            if !skill.description.isEmpty {
                                Text(skill.description).font(AppFont.meta).foregroundStyle(InstantStyle.muted).lineLimit(2)
                            }
                        }
                        .multilineTextAlignment(.leading)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .padding(.horizontal, AppSpace.s3)
                        .frame(height: skillRowHeight)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(RowPressStyle())
                    .accessibilityElement(children: .combine)
                    .accessibilityIdentifier("chat.skill.\(skill.command)")
                }
            }
        }
        .frame(height: min(240, CGFloat(choices.count) * skillRowHeight))
        .paperSurface(cornerRadius: AppRadii.lg)
        .padding(.horizontal, 4)
        .accessibilityIdentifier("chat.skills")
    }

    private var mentionChoices: [ComposerMention] {
        guard model.gadgetMentionsAvailable, composerFocused, let mentionEdit,
              mentionEdit.text == QuotedDraft(composer).body else { return [] }
        return ComposerMention.choices(agent: model.familyChatActive ? model.agentMentionName : nil, gadgets: gadgets.gadgets,
                                       family: model.isFamilyContext, query: mentionEdit.query,
                                       members: model.isFamilyContext ? model.mentionableMembers : [])
    }

    private func mentionMenu(_ choices: [ComposerMention]) -> some View {
        MentionMenuLayout(leading: (mentionX.map { $0 - mentionRowX } ?? 0) - AppSpace.s3 - 4) {
            VStack(alignment: .leading, spacing: 0) {
                ForEach(choices) { choice in
                    Button {
                        let quoted = QuotedDraft(composer)
                        guard let mentionEdit, mentionEdit.text == quoted.body, let edit = mentionEdit.completing(choice) else { return }
                        Haptics.action()
                        composer = quoted.with(body: edit.text)
                        mentionCaret = edit
                        if let member = choice.member {
                            pick(member)
                        } else if choice.target != nil {
                            draft.gadget = choice
                        } else {
                            draft.gadget = nil
                            setGroupAsk(true)
                        }
                        keepComposer()
                        composerFocused = true
                    } label: {
                        HStack(spacing: AppSpace.s2) {
                            if let member = choice.member { PersonAvatar(name: member.name, imageURL: choice.imageUrl, size: 26) }
                            else if choice.target == nil { AssistantAvatar(size: 26) }
                            else { ImpoIcon("waypoints", size: 17).foregroundStyle(InstantStyle.icon).frame(width: 26, height: 26) }
                            Text(choice.name).font(AppFont.ui).foregroundStyle(InstantStyle.ink).lineLimit(1)
                            Text(choice.detail).font(AppFont.meta).foregroundStyle(InstantStyle.muted).lineLimit(1).layoutPriority(-1)
                        }
                        .padding(.horizontal, AppSpace.s3).frame(height: mentionRowHeight)
                        .frame(maxWidth: .infinity, alignment: .leading).contentShape(Rectangle())
                    }
                    .buttonStyle(RowPressStyle())
                    .accessibilityLabel("Mention \(choice.name), \(choice.detail)")
                    .accessibilityIdentifier("chat.mention.\(choice.member.map { "member.\($0.userId)" } ?? choice.target?.pairingId ?? "agent")")
                }
            }
            .padding(4)
            .frame(minWidth: 180)
            .scrollableMenu(rows: choices.count, rowHeight: mentionRowHeight)
            .paperSurface(cornerRadius: AppRadii.lg)
            .accessibilityIdentifier("chat.mentions")
        }
        .onGeometryChange(for: CGFloat.self, of: { $0.frame(in: .global).minX.rounded() }) { mentionRowX = $0 }
        .padding(.horizontal, 4)
    }

    private func deliverShares() {
        guard model.listeningScope != nil, model.liveClient() != nil, !SharedInbox.pending().isEmpty else { return }
        let step = ShareSpaceRules.step(chosen: shareChoice, asking: choosingShareSpace, spaces: model.shareSpaces, known: model.shareSpacesKnown,
                                        activeOwner: model.activeOwnerID)
        if step == .take, !model.groupWorkAccess.allowsWork || (model.activeOwnerID == nil && model.familyOnly) {
            shareChoice = nil; choosingShareSpace = true
            return
        }
        if step != .ask, choosingShareSpace { sharePicked = true; choosingShareSpace = false }
        switch step {
        case .wait: break
        case .ask: if !choosingShareSpace { shareChoice = nil; choosingShareSpace = true }
        case .take: takeShares()
        }
    }

    private func chooseShareSpace(_ space: ShareSpaceRules.Space) {
        let open = space.key == ShareSpaceRules.key(model.activeOwnerID)
        guard (space.ownerId != nil || !model.familyOnly), model.groupWorkAccess(for: space.ownerId).allowsWork else { return }
        shareChoice = space.key
        sharePicked = true
        choosingShareSpace = false
        if open { deliverShares() } else { model.switchContext(to: space.ownerId) }
    }

    private func cancelShares() {
        shareChoice = nil
        for share in SharedInbox.pending() { SharedInbox.remove(share.id) }
    }

    /// Share to Impo (contracts/share-to-impo.md): what the extension left in the inbox goes into the Main Chat composer,
    /// files as uploads and text into the draft, with the keyboard up. Nothing is sent until the person sends.
    private func takeShares() {
        shareChoice = nil
        let shares = SharedInbox.pending()
        guard !shares.isEmpty else { return }
        resetComposerForScope()
        openGroup()
        var problem: String?
        for share in shares {
            if !share.item.text.isEmpty { composer = [composer.trimmingCharacters(in: .whitespacesAndNewlines), share.item.text].filter { !$0.isEmpty }.joined(separator: "\n") }
            for file in share.item.files {
                let url = share.folder.appendingPathComponent(file.path)
                if VideoSendRules.isVideo(mediaType: file.mediaType) {
                    if let video = try? VideoWork.adopt(url, name: file.name) { sharedFiles.append(IncomingAttachment(name: file.name, mediaType: file.mediaType, video: video)) }
                    else { problem = String(localized: "Couldn't open a shared file. Share it to Impo again.") }
                    continue
                }
                guard let source = try? LocalAttachment(copying: url, inbox: true) else { problem = String(localized: "Couldn't open a shared file. Share it to Impo again."); continue }
                sharedFiles.append(IncomingAttachment(name: file.name, mediaType: file.mediaType, original: source))
            }
            problem = share.item.problem ?? problem
            SharedInbox.remove(share.id)
        }
        model.composerNotice = nil; shareProblem = problem
        composerFocused = true
    }

    private func openForwardedDraft() {
        guard let forwarded = forwarding.personalDraft else { return }
        guard forwarded.account == model.accountScope, !model.familyOnly else { forwarding.personalDraft = nil; return }
        if model.isFamilyContext {
            showGroupChat(model.enterGroupChat(owner: nil), animated: !layout.hasColumns)
            if model.isFamilyContext { return }
        }
        forwarding.personalDraft = nil
        resetComposerForScope()
        openGroup()
        if !forwarded.quote.isEmpty { composer = replyDraft(quote: forwarded.quote, draft: composer) }
        let fresh = forwarded.attachments.filter { file in !attachments.contains { $0.id == file.id } }
        let room = max(0, ForwardRules.maxComposerFiles - attachments.count)
        attachments += fresh.prefix(room)
        let dropped = forwarded.dropped + max(0, fresh.count - room)
        model.composerNotice = nil
        shareProblem = dropped > 0 ? String(localized: "Only the first 8 files were added.") : nil
        composerFocused = true
    }
}

func earlierHistoryTitle(failed: Bool) -> String {
    failed ? String(localized: "Retry earlier messages") : String(localized: "Load earlier messages")
}

private struct ChatView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.primaryPageActive) private var pageActive
    var onReply: (String, Bool) -> Void
    var onConnections: () -> Void
    var onStartRewind: () -> Void
    var onCreateGroup: () -> Void
    var onJoinGroup: () -> Void
    var listAlongside = false
    var onInvitePeople: (Family) -> Void
    var onAskImpo: (String) -> Bool
    var onBoost: () -> Void
    @Environment(\.scenePhase) private var phase
    @State private var dayContext = ChatDayContext()
    /// This visit of Main Chat: the read position when it opened and the rows on screen (contracts/read-state.md).
    @State private var visit = ChatUnreadVisit()
    @State private var callTranscript: GadgetLiveTranscriptSheet?
    @State private var messageToDelete: ChatMessage?
    @State private var changingScene = false
    @State private var images = ChatImageRoute()
    @State private var shownMessage: ShownMessage?
    @State private var highlighted: String?
    @State private var seenMentions: Set<String> = []
    @Environment(MessageForwarding.self) private var forwarding: MessageForwarding?

    private struct ShownMessage: Equatable {
        let reveal: ConversationListReveal
        let visit: Int
    }

    var body: some View {
        let displayed = model.visibleChatMessages
        let _ = ChatOpenMonitor.mark(.rows, String(displayed.count))
        let timeLabels = dayContext.timeLabels(for: displayed)
        let decoratesGroupChat = model.isFamilyContext
        let questions = decoratesGroupChat ? GroupAskAgentState.replyQuestions(in: displayed) : [:]
        let gaps = MainChatGapPlacement.byRow(model.chatHistoryGaps, sequences: displayed.map(\.sequence))
        let hasGap = !gaps.isEmpty
        let opening = visit.opening(in: displayed, hasOlder: model.hasOlderMessages, gaps: model.chatHistoryGaps, othersCount: decoratesGroupChat)
        let unreadID = opening.messageID
        let canOpen = pageActive && visit.canInterruptOpening && !model.isLoadingHistory && !model.isLoadingOlder
        let signInID = ReplyParts.oneShotMessageID(in: model.messages,
            running: model.isThinking || model.activeSubmission != nil || model.hasSendingChatInput)
        var rows: [ConversationListRow] = []
        let state = model.chatState(hasMessages: !displayed.isEmpty)
        if model.groupWorkAccess.invitesFirstMember {
            let group = model.activeOwnerID.flatMap(model.groupForInvite)
            let scene = CircleScene(look: model.switchLook, templates: CircleCatalog.shared.templates)
            let used = Set(displayed.filter { $0.role == "user" }.map(\.text)).intersection(scene.openers)
            let boosted = displayed.isEmpty && model.family.newCircle?.boosted == true && model.family.newCircle?.id.lowercased() == model.activeOwnerID?.lowercased()
            let failed = model.family.loadError != nil
            let showsStart = !hasGap && !model.hasOlderMessages && !model.isLoadingOlder
            rows.append(ConversationListRow(id: "chat.inviteRequired", revision: [scene.id, scene.name, scene.help, String(showsStart), String(group != nil), String(boosted), String(failed)] + scene.openers + used.sorted()) {
                if showsStart {
                    CircleWelcome(scene: scene, used: used, boosted: boosted, ask: onAskImpo, change: { changingScene = true },
                                  invite: group.map { group in { onInvitePeople(group) } },
                                  retry: failed ? { Task { await model.family.refresh(using: model) } } : nil)
                        .id(scene)
                } else {
                    invitePeopleButton(group).frame(maxWidth: .infinity, alignment: .leading)
                }
            })
        } else if state == .opening && (!model.useLiveBackend || model.emptyHistoryScope == model.conversationScope && model.emptyHistoryScope != nil) {
            if model.isFamilyContext {
                if model.groupWorkAccess.allowsWork {
                    rows.append(ConversationListRow(id: "chat.groupOpening") {
                        Text("Send the first message").font(AppFont.h3).foregroundStyle(InstantStyle.ink)
                            .frame(maxWidth: .infinity, alignment: .leading)
                    })
                }
            } else {
                let connection = personalConnectionOffer
                let canCreate = model.family.canCreate && model.familyShown
                let canJoin = model.useLiveBackend
                let listOffersGadgets = listAlongside && !model.familyOnly
                    && GroupListRules.showsGadgetShop(model.shareSpaces, known: model.shareSpacesKnown, hasProducts: true)
                let offersGadgets = !GadgetShopStore.shared.products.isEmpty && !listOffersGadgets
                rows.append(ConversationListRow(id: "chat.personalOpening", revision: [connection?.title ?? "", String(canCreate), String(canJoin), String(offersGadgets)]
                    + (connection?.logos.map { $0.logoURL ?? $0.toolkit } ?? [])) {
                    VStack(alignment: .leading, spacing: AppSpace.s3) {
                        Text("This is your own Impo.").font(AppFont.h3).foregroundStyle(InstantStyle.ink)
                            .accessibilityAddTraits(.isHeader)
                        Text("Just you and Impo here. Tell it what you need to do, or start Rewind to capture your day.")
                            .font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
                        VStack(alignment: .leading, spacing: AppSpace.s1) {
                            openingRow(String(localized: "Capture your day with Rewind"), id: "scenario.setup.rewind", action: onStartRewind)
                            if let connection {
                                openingRow(connection.title, connectors: connection.logos, id: "scenario.setup.connect", action: onConnections)
                            }
                            if canCreate {
                                openingRow(String(localized: "Create a Circle"), icon: "users", id: "chat.createGroup", action: onCreateGroup)
                            }
                            if canJoin { openingRow(String(localized: "Join with invite code"), icon: "user-plus", id: "chat.joinGroup", action: onJoinGroup) }
                        }
                        if offersGadgets { GadgetShopOffer().padding(.top, AppSpace.s2) }
                    }
                    .task { await GadgetShopStore.shared.refresh(ifOlderThan: 600) }
                })
            }
        }
        if !hasGap && (model.hasOlderMessages || model.isLoadingOlder) {
            // Older messages load as the reader nears the top of the list.
            rows.append(ConversationListRow(id: "chat.loadingOlder", revision: [model.isLoadingOlder, model.isLoadingHistory, model.olderHistoryFailed]) {
                Group {
                    if model.isLoadingOlder {
                        HStack(spacing: 8) {
                            ProgressView().controlSize(.mini)
                            Text("Loading earlier messages…")
                        }.accessibilityIdentifier("chat.loadingOlder")
                    } else {
                        // More history is available, but no request is running.
                        // A failed automatic load must also leave a way to try again.
                        Button(earlierHistoryTitle(failed: model.olderHistoryFailed)) { model.loadOlderMessages(retry: true) }
                            .buttonStyle(.plain)
                            .disabled(model.isLoadingHistory)
                            .frame(minHeight: 44)
                            .accessibilityIdentifier("chat.loadOlder")
                    }
                }.font(AppFont.scaled(13)).foregroundStyle(InstantStyle.muted)
                    .frame(maxWidth: .infinity, minHeight: 44).padding(.vertical, 6)
            })
        }
        let rowIDs = ChatRowIdentity.rowIDs(displayed)
        let usageNote = model.usageNote
        for (index, message) in displayed.enumerated() {
            rows.append(contentsOf: gapRows(gaps[index] ?? []))
            let timeLabel = timeLabels[message.id]
            let signInActive = !message.browserViews.isEmpty && message.id == signInID
            let linksActive = ReplyParts.offersMainChatLinks(message)
            let question = questions[message.id]
            let canDelete = model.canDeleteChatMessage(message)
            let forwardMark = forwarding?.mark(for: message, model: model)
            let forwardMenu = forwardMark == nil ? forwarding?.menu(for: message, model: model) : nil
            let forwardRevision = forwardMark?.revision ?? 0
            if message.id == unreadID {
                rows.append(ConversationListRow(id: ChatUnreadVisit.separatorID) { NewMessagesSeparator() })
            }
            rows.append(ConversationListRow(id: rowIDs[index], revision: [message.text.utf8.count, message.files.count,
                message.showsReplyActions ? 1 : 0, timeLabel == nil ? 0 : 1, linksActive ? 1 : 0, signInActive ? 1 : 0, message.call == nil ? 0 : 1,
                message.othersAuthor?.hashValue ?? 0, decoratesGroupChat ? 1 : 0, message.delivery?.hashValueForRow ?? 0, message.traceRevision,
                message.localFileRevision, message.sticker == nil ? 0 : 1, message.driveFile == nil ? 0 : 1, message.voiceNote?.hashValue ?? 0, message.miniGameMessage?.hashValue ?? 0, message.bodyUnavailable ? 1 : 0,
                message.taskResult?.hashValue ?? 0,
                decoratesGroupChat && message.isAgentQuestion ? 1 : 0, question?.hashValue ?? 0, canDelete ? 1 : 0,
                message.replyOpen ? 1 : 0, message.isReplyPlaceholder ? 1 : 0, message.replyNotice?.utf8.count ?? 0, message.mentions.hashValue, forwardRevision]) {
                ChatMessageRow(message: message, timeLabel: timeLabel, linksActive: linksActive, signInActive: signInActive, familyChat: decoratesGroupChat, question: question, onReply: onReply,
                               delete: canDelete ? { messageToDelete = message } : nil) { call in
                    callTranscript = GadgetLiveTranscriptSheet(id: message.id, title: CallText.title(model.assistantName),
                                                               lines: CallText.transcript(call, assistantName: model.assistantName))
                }.equatable()
                .background {
                    if highlighted == message.id {
                        RoundedRectangle(cornerRadius: AppRadii.lg, style: .continuous).fill(InstantStyle.accentMuted)
                            .padding(.horizontal, -AppSpace.s2).transition(.opacity)
                    }
                }
                .animation(.easeInOut(duration: 0.35), value: highlighted == message.id)
                .environment(\.messageForward, forwardMenu)
                .forwardSelection(forwardMark, label: message.actionText, identifier: "chat.message.select") { forwarding?.toggle(message.id, model: model) }
            })
            if let usageNote, usageNote.replyID == message.id, message.status == "completed", forwardMark == nil {
                let linked = GroupUsageRules.noteLinks(model.groupUsage.noteBoosts, resetsAt: usageNote.note.spent.resetsAt, now: .now)
                rows.append(ConversationListRow(id: "chat.usageNote", revision: [usageNote.note.submissionID, String(linked)]) {
                    UsageNoteRow(note: usageNote.note, openBoost: onBoost)
                })
            }
        }
        rows.append(contentsOf: gapRows(gaps[displayed.count] ?? []))
        let mentionRows = decoratesGroupChat ? displayed.indices.filter { displayed[$0].mentionsReader }.map { (id: displayed[$0].id, row: rowIDs[$0]) } : []
        let mentionTarget = mentionRows.isEmpty ? nil : MainChatMentions.unreadMention(displayed, lastRead: visit.lastRead, seen: seenMentions,
            id: { $0.id }, sequence: { $0.sequence }, mentionsReader: { $0.mentionsReader })
        return ImpoConversationScrollView(rows: rows, unreadMessages: ConversationUnreadMessages(displayed.filter { !$0.isReplyPlaceholder }, othersCount: decoratesGroupChat),
            enabled: true, identifier: "chat.scrollToBottom",
            onReachTop: {
                if case .history = opening, !visit.preservesViewport { return }
                model.loadOlderMessages()
            },
            reveal: shownMessage.flatMap { $0.visit == visit.number ? $0.reveal : nil }
                ?? openingReveal(opening),
            followRequest: visit.follows,
            onVisibleRows: { rows in
                if rows.contains(ChatUnreadVisit.separatorID) { visit.revealed = true }
                let shown = Set(rows)
                for mention in mentionRows where shown.contains(mention.row) && !seenMentions.contains(mention.id) { seenMentions.insert(mention.id) }
            }, jumpCause: model.debugMode ? model.chatEvent : nil)
        .ignoresSafeArea(.container, edges: .top)
        .overlay(alignment: .topTrailing) {
            if let mentionTarget {
                MentionJumpButton {
                    seenMentions.insert(mentionTarget.id)
                    showInChat(mentionTarget.id, in: displayed)
                }
                .padding(.trailing, AppSpace.s3).padding(.top, AppSpace.s3)
                .transition(.opacity)
            }
        }
        .environment(images)
        .fullScreenCover(item: $images.opened, onDismiss: {
            if let id = images.shown { images.shown = nil; showInChat(id, in: displayed) }
        }) { opened in
            ChatImageViewer(items: opened.items, start: opened.id, scope: opened.scope) { images.shown = $0 }
        }
        .accessibilityIdentifier("chat.scroll")
        .gesture(UnreadScrollGesture(enabled: pageActive && visit.canInterruptOpening) {
            visit.keepReadingPosition()
        })
        .primaryPageTask(id: state == .opening && !model.isFamilyContext ? model.listeningScope : nil) {
            if state == .opening && !model.isFamilyContext { await model.refreshConnectors(ifStale: true) }
        }
        .primaryPageTask(id: model.groupWorkAccess.invitesFirstMember ? model.listeningScope : nil) {
            if model.groupWorkAccess.invitesFirstMember { await CircleCatalog.shared.load(using: model) }
        }
        .primaryPageTask(id: model.isFamilyContext && phase == .active ? model.listeningScope : nil) {
            if phase == .active { await model.groupUsage.refresh(using: model, ifStale: true) }
        }
        .syncs(model.isFamilyContext ? [SyncResource.profile, SyncResource.family] : []) { await model.groupUsage.refresh(using: model) }
        .onChange(of: ChatUnreadVisit.sending(in: displayed)) { _, sending in if sending != nil { visit.sent() } }
        .sheet(item: $callTranscript) { sheet in GadgetLiveTranscriptView(sheet: sheet).primaryPagePresentation() }
        .sheet(isPresented: $changingScene) {
            if let owner = model.activeOwnerID {
                CircleSceneSheet(owner: owner, name: model.groupForInvite(owner)?.name ?? model.switchLook.name ?? "",
                                 current: CircleScene(look: model.switchLook, templates: CircleCatalog.shared.templates))
            }
        }
        .confirmationDialog("Delete this message?", isPresented: Binding(get: { messageToDelete != nil }, set: { if !$0 { messageToDelete = nil } }),
                            titleVisibility: .visible, presenting: messageToDelete) { message in
            Button("Delete", role: .destructive) { model.deleteChatMessage(message) }
            Button("Cancel", role: .cancel) {}
        } message: { _ in
            Text("After deletion, no one will be able to see this message.")
        }
        .onChange(of: model.listeningScope) { _, _ in messageToDelete = nil; changingScene = false }
        .onChange(of: model.chatMessageRequest.flatMap { id in
            pageActive && !model.isFamilyContext && displayed.contains { $0.id == id } ? id : nil
        }, initial: true) { _, id in
            guard let id else { return }
            model.chatMessageRequest = nil
            Task { @MainActor in showInChat(id, in: model.visibleChatMessages) }
        }
        .task(id: model.chatMessageRequest) {
            guard let id = model.chatMessageRequest else { return }
            try? await Task.sleep(for: .seconds(15))
            if model.chatMessageRequest == id { model.chatMessageRequest = nil }
        }
        .onChange(of: model.listeningScope) { _, _ in forwarding?.cancel() }
        .onChange(of: model.selectedTab) { _, _ in forwarding?.cancel() }
        .onChange(of: pageActive, initial: true) { _, active in
            guard active else { return }
            ChatOpenMonitor.mark(.visible)
            visit.begin(model.readState.mainChat, preservingViewport: visit.number > 0)
        }
        .onChange(of: phase) { _, phase in
            if phase == .active && pageActive {
                visit.begin(nil, preservingViewport: visit.number > 0)
            }
        }
        // The position is kept when the visit opens, or when the first state arrives during it.
        .onChange(of: model.readState.reads) { _, _ in if pageActive { visit.snapshot(model.readState.mainChat) } }
        .onChange(of: canOpen ? opening : .none, initial: true) { _, request in
            guard case let .history(after, gap) = request else { return }
            if model.mainChatSync.unsupported {
                if visit.needsOlder(in: model.messages, hasOlder: model.hasOlderMessages, loading: false) {
                    visit.olderLoads += 1
                    model.loadOlderMessages()
                }
            } else if model.openUnreadHistory(after: after, gap: gap) {
                visit.checkedLocalHistory = true
            }
        }
        .onChange(of: readTarget(), initial: true) { _, target in
            if let target, phase == .active { model.readState.readMainChat(sequence: target, messages: model.messages, othersCount: decoratesGroupChat) }
        }
        #if DEBUG
        .overlay(alignment: .topTrailing) {
            if ProcessInfo.processInfo.arguments.contains("--history-page-control") {
                Button("Load earlier") { model.loadOlderMessages() }
                    .accessibilityIdentifier("chat.test.loadOlder")
                    .accessibilityValue(String(model.messages.count))
                    .padding(8).background(InstantStyle.paperElevated)
            }
        }
        .background {
            let arguments = ProcessInfo.processInfo.arguments
            if let index = arguments.firstIndex(of: "--scroll-soak"), arguments.indices.contains(index + 1) {
                ScrollSoakProbe(output: arguments[index + 1]).frame(width: 1, height: 1)
            }
        }
        #endif
        .refreshChatDays($dayContext)
    }

    private func showInChat(_ id: String, in displayed: [ChatMessage]) {
        visit.keepReadingPosition()
        let request = (shownMessage?.reveal.request ?? 0) - 1
        let rowID = displayed.firstIndex { $0.id == id }.map { ChatRowIdentity.rowIDs(displayed)[$0] } ?? id
        shownMessage = ShownMessage(reveal: ConversationListReveal(id: rowID, request: request), visit: visit.number)
        highlighted = id
        Task { @MainActor in
            try? await Task.sleep(for: .seconds(2))
            if highlighted == id { highlighted = nil }
        }
    }

    private func openingReveal(_ opening: ChatUnreadVisit.Opening) -> ConversationListReveal? {
        if visit.preservesViewport { return nil }
        switch opening {
        case .message:
            return ConversationListReveal(id: ChatUnreadVisit.separatorID, request: visit.number * 2)
        case .history(_, let gap?) where model.failedChatHistoryGaps.contains(gap.beforeSequence):
            return ConversationListReveal(id: gapRowID(gap), request: visit.number * 2 - 1)
        default: return nil
        }
    }

    private func gapRowID(_ gap: MessageSyncGap) -> String { "chat.history.gap.\(gap.beforeSequence)" }

    private func gapRows(_ gaps: [MessageSyncGap]) -> [ConversationListRow] {
        gaps.map { gap in
            let active = model.loadingChatGapBefore == gap.beforeSequence
            let failed = model.failedChatHistoryGaps.contains(gap.beforeSequence)
            return ConversationListRow(id: gapRowID(gap), revision: [active, model.isLoadingHistory, model.isLoadingOlder, failed]) {
                Group {
                    if active || (model.mainChatSync.unsupported && model.isLoadingHistory) {
                        HStack(spacing: AppSpace.s2) {
                            ProgressView().controlSize(.mini).accessibilityHidden(true)
                            Text("Loading earlier messages…")
                        }
                    } else {
                        Button(earlierHistoryTitle(failed: failed)) { model.loadHistoryGap(before: gap.beforeSequence) }
                            .buttonStyle(.plain).frame(minHeight: 44)
                            .disabled(model.isLoadingHistory || model.isLoadingOlder)
                    }
                }
                .font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                .frame(maxWidth: .infinity, minHeight: 44)
                .accessibilityIdentifier("chat.history.gap")
            }
        }
    }

    @ViewBuilder private func invitePeopleButton(_ group: Family?) -> some View {
        if let group {
            Button("Invite people") { onInvitePeople(group) }
                .buttonStyle(SecondaryButtonStyle()).accessibilityIdentifier("chat.invite.share")
        } else if model.family.loadError != nil {
            Button("Try again") { Task { await model.family.refresh(using: model) } }.buttonStyle(TextButtonStyle())
        }
    }

    private func readTarget() -> Int? {
        guard pageActive, phase == .active, model.viewing.mainChatOnScreen, model.viewing.conversationOnScreen == nil,
              visit.lastRead != nil, let chat = model.readState.mainChat else { return nil }
        return ReadStateRules.openTarget(messages: model.messages.map { ($0.sequence, $0.status) },
                                         newestUnread: model.readState.newestUnread(of: chat.conversationId), known: chat.lastReadSequence)
    }

    private var personalConnectionOffer: (title: String, logos: [ConnectorSummary])? {
        let connectors = model.connectors
        guard !model.isFamilyContext, connectors.loaded else { return nil }
        let gmail = connectors.connector("gmail") ?? ConnectorSummary(toolkit: "gmail", name: "Gmail", status: .disconnected)
        let calendar = connectors.connector("googlecalendar") ?? ConnectorSummary(toolkit: "googlecalendar", name: "Google Calendar", status: .disconnected)
        let needsGmail = ![.connected, .expired].contains(gmail.status)
        let needsCalendar = ![.connected, .expired].contains(calendar.status) && !model.calendarEnabled
        if needsGmail && needsCalendar { return (String(localized: "Connect Gmail or Calendar"), [gmail, calendar]) }
        if needsGmail { return (String(localized: "Connect Gmail"), [gmail]) }
        if needsCalendar { return (String(localized: "Connect your calendar"), [calendar]) }
        return nil
    }

    private func openingRow(_ title: String, detail: String? = nil, icon: String? = nil, connectors: [ConnectorSummary] = [],
                            id: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack(spacing: AppSpace.s3) {
                Group {
                    if !connectors.isEmpty {
                        HStack(spacing: -6) {
                            ForEach(connectors) { ConnectorLogo(connector: $0, size: connectors.count > 1 ? 21 : 28) }
                        }
                    } else if let icon { ImpoIcon(icon, size: 22).foregroundStyle(InstantStyle.icon) }
                    else { ImpoFeature.rewind.image.resizable().renderingMode(.original).scaledToFit().frame(width: 28, height: 28) }
                }.frame(width: 36, height: 36).accessibilityHidden(true)
                VStack(alignment: .leading, spacing: 3) {
                    Text(title).font(AppFont.rowTitle).foregroundStyle(InstantStyle.ink)
                    if let detail { Text(detail).font(AppFont.meta).foregroundStyle(InstantStyle.muted) }
                }.multilineTextAlignment(.leading)
                Spacer(minLength: 0)
                ImpoIcon("chevron.right", size: 14).foregroundStyle(InstantStyle.icon).accessibilityHidden(true)
            }
            .padding(.horizontal, AppSpace.s2).padding(.vertical, AppSpace.s1)
            .frame(minHeight: 48).contentShape(Rectangle())
        }.buttonStyle(RowPressStyle()).accessibilityIdentifier(id)
    }
}

struct MentionMenuLayout: Layout {
    var leading: CGFloat
    var widest: CGFloat = 340

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        guard let menu = subviews.first else { return .zero }
        let width = proposal.width ?? menu.sizeThatFits(.unspecified).width
        return CGSize(width: width, height: menu.sizeThatFits(ProposedViewSize(width: menuWidth(menu, in: width), height: nil)).height)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        guard let menu = subviews.first else { return }
        let width = menuWidth(menu, in: bounds.width)
        let x = min(max(0, leading), max(0, bounds.width - width))
        menu.place(at: CGPoint(x: bounds.minX + x, y: bounds.minY), anchor: .topLeading, proposal: ProposedViewSize(width: width, height: nil))
    }

    private func menuWidth(_ menu: LayoutSubview, in available: CGFloat) -> CGFloat {
        min(menu.sizeThatFits(.unspecified).width, widest, available)
    }
}

private struct MainChatComposerDraft: Codable {
    var text = ""
    var recoverableText: String?
    var file: DriveFileReference?
    var gadget: ComposerMention?
    var mentions: [MemberMention]?

    static func isFinalRevision(_ value: String, of body: String) -> Bool {
        let incoming = value.trimmingCharacters(in: .whitespacesAndNewlines)
        // A single key is an ordinary next edit, even if the last message was one character.
        guard !body.isEmpty, incoming.count > 1, incoming.hasPrefix(body) else { return false }
        let suffix = incoming.dropFirst(body.count)
        guard let ending = suffix.first else { return true }
        return suffix.count == 1 && ".!?\u{3002}\u{FF01}\u{FF1F}".contains(ending)
    }

    var preview: String? {
        let body = QuotedDraft(text).body.trimmingCharacters(in: .whitespacesAndNewlines)
        return body.isEmpty ? nil : body
    }
}

enum MainChatDraftPreview {
    static func text(scope: String) -> String? {
        ConversationStore.kept(MainChatComposerDraft.self, named: "chat-draft", scope: scope)?.preview
    }
}

struct ComposerMentionCaret: Equatable {
    let text: String
    let offset: Int
}

struct ComposerMentionEdit: Equatable {
    let text: String
    let query: String
    let range: NSRange

    init?(text: String, caret: NSRange) {
        guard caret.length == 0, let selection = Range(caret, in: text) else { return nil }
        let prefix = text[..<selection.lowerBound]
        guard let query = MainChatMentions.query(in: String(prefix)), let at = prefix.lastIndex(of: "@") else { return nil }
        let suffix = text[selection.upperBound...].prefix { $0.isLetter || $0.isNumber || $0 == "-" || $0 == "_" }
        self.text = text
        self.query = query
        self.range = NSRange(at..<suffix.endIndex, in: text)
    }

    func completing(_ choice: ComposerMention) -> ComposerMentionCaret? {
        guard let replacement = Range(range, in: text) else { return nil }
        let prefix = text[..<replacement.lowerBound]
        if choice.member == nil && choice.target == nil {
            let full = text[replacement].lowercased()
            let end = full == "@impo" || full == "@eno" ? replacement.upperBound : text.index(replacement.lowerBound, offsetBy: query.count + 1)
            var tail = text[end...]
            if (prefix.last?.isWhitespace ?? true) && tail.first == " " { tail = tail.dropFirst() }
            return ComposerMentionCaret(text: String(prefix) + tail, offset: range.location)
        }
        let remaining = text[replacement.upperBound...]
        let token = "@\(choice.name)" + (remaining.isEmpty || remaining.first == " " ? " " : "")
        let suffix = remaining.first == " " ? remaining.dropFirst() : remaining[...]
        return ComposerMentionCaret(text: String(prefix) + token + suffix,
                                    offset: range.location + token.utf16.count)
    }
}

struct ComposerMention: Identifiable, Equatable, Codable {
    let name: String
    let detail: String
    let target: GadgetMentionTarget?
    var userId: String? = nil
    var imageUrl: String? = nil
    var id: String { target.map { "\($0.scope):\($0.pairingId)" } ?? userId.map { "member:\($0)" } ?? "agent" }
    var member: MemberMention? { userId.map { MemberMention(userId: $0, name: name) } }

    static func choices(agent: String?, gadgets: [Gadget], family: Bool, query: String, members: [FamilyPerson] = []) -> [ComposerMention] {
        let lowered = query.lowercased()
        let matches = { (choice: ComposerMention) in
            !choice.name.isEmpty && (lowered.isEmpty || choice.name.lowercased().contains(lowered)
                || (choice.target == nil && ("impo".hasPrefix(lowered) || "eno".hasPrefix(lowered))))
        }
        let agents = (agent.map { [ComposerMention(name: $0, detail: String(localized: "Agent"), target: nil)] } ?? []).filter(matches)
        let people = MainChatMentions.memberChoices(members, query: query) { $0.name }.map {
            ComposerMention(name: $0.name, detail: String(localized: "Member"), target: nil, userId: $0.userId, imageUrl: $0.imageUrl)
        }
        let devices = gadgets.map {
            ComposerMention(name: $0.name, detail: family ? String(localized: "Group gadget") : String(localized: "Your gadget"),
                            target: GadgetMentionTarget(pairingId: $0.pairingId, scope: family ? "family" : "personal"))
        }.filter(matches)
        return agents + people + devices
    }
}

private extension Array {
    var nilIfEmpty: Self? { isEmpty ? nil : self }
}

private extension View {
    @ViewBuilder func scrollableMenu(rows: Int, rowHeight: CGFloat) -> some View {
        if rows > 6 {
            ScrollView { self }.frame(height: 6 * rowHeight + 8).scrollIndicators(.visible)
        } else {
            self
        }
    }
}

/// One Main Chat message with what it delivered. Equal values skip the body, so a stream
/// delta renders only the streaming row (docs/ios-rendering.md rule 6).
struct ChatMessageRow: View, Equatable {
    @Environment(AppModel.self) private var model
    let message: ChatMessage
    let timeLabel: String?
    let linksActive: Bool
    var signInActive = false
    let familyChat: Bool
    let question: String?
    let onReply: (String, Bool) -> Void
    let delete: (() -> Void)?
    let onCall: (CallRecord) -> Void

    nonisolated static func == (a: Self, b: Self) -> Bool {
        a.message == b.message && a.timeLabel == b.timeLabel && a.linksActive == b.linksActive && a.signInActive == b.signInActive && a.familyChat == b.familyChat
            && a.question == b.question && (a.delete == nil) == (b.delete == nil)
    }

    var body: some View {
        let _ = ChatOpenMonitor.mark(.message, "\(message.sequence ?? -1)\(message.role.prefix(1))\(message.text.utf8.count)")
        let fromGadget = message.gadget != nil || message.author?.isGadget == true
        let fromAgent = message.role == "assistant" && !fromGadget
        let decorated = familyChat && fromAgent
        let card = message.role == "assistant" && !message.text.isEmpty
        let footed = fromAgent && !card && message.taskResult == nil && !message.isReplyPlaceholder
        let failure = deliveryFailure
        let mark = OutgoingDelivery.Presentation.mark(message.delivery, failure: failure)
        let voice = message.awaitsTranscript || message.voiceFailed
        let report: (() -> Void)? = ContentReportRules.reportable(message, fromAgent: fromAgent) ? { [owner = model.activeOwnerID] in
            ContentReportRoute.shared.report(message: message.id, in: owner)
        } : nil
        VStack(alignment: .leading, spacing: 0) {
            if let timeLabel { ChatTimeLabel(label: timeLabel) }
            // A voice message shows "…" until the server returns its transcript.
            Group {
                if let event = message.groupEvent {
                    GroupEventLine(event: event, author: message.author)
                } else if message.isReplyPlaceholder {
                    ReplyFooterLine(footer: .activity)
                } else if message.role == "user", let call = message.call {
                    GadgetLiveRow(title: CallText.row(minutes: GadgetConversationText.liveMinutes(startedAt: call.startedAt, endedAt: call.endedAt)),
                                  identifier: "chat.message.call") { onCall(call) }
                        .messageMenu(delete.map { MessageMenu(text: { "" }, reply: nil, delete: $0) }, in: RoundedRectangle(cornerRadius: AppRadii.lg))
                } else if message.role == "user", let file = message.driveFile, file.change != nil {
                    DriveChangeLine(file: file, author: message.othersAuthor)
                } else if voice {
                    VStack(alignment: .leading, spacing: 8) {
                        questionBadge
                        VStack(alignment: .leading, spacing: 8) {
                            TranscribingBubble(failed: message.voiceFailed)
                                .messageMenu(delete.map { MessageMenu(text: { "" }, reply: nil, delete: $0) }, in: RoundedRectangle(cornerRadius: AppRadii.lg))
                            messageExtras(message, mark: message.voiceFailed ? .none : mark)
                        }
                        .ownPicture(message.isOwn)
                    }
                }
                else {
                    VStack(alignment: .leading, spacing: 8) {
                        if familyChat && message.role == "assistant" {
                            HStack(spacing: 8) {
                                AssistantAvatar(size: 24).accessibilityHidden(true)
                                Text(model.assistantName).font(AppFont.scaled(12, relativeTo: .caption)).foregroundStyle(InstantStyle.muted)
                                    .lineLimit(1).truncationMode(.tail)
                                if decorated { agentBadge("AI") }
                            }
                            .accessibilityElement(children: .combine)
                            .accessibilityIdentifier("chat.message.agent")
                        }
                        if decorated, let question { MessageQuoteBox(quote: question) }
                        questionBadge
                        if card {
                            ConversationAssistantMessage(id: message.id, text: message.text, showsActions: message.showsReplyActions,
                                                         footer: message.replyFooter, taskResult: message.taskResult,
                                                         branchable: true, usage: message.usage, trace: message.trace, identifier: "chat.message.assistant", spacing: 8,
                                                         onReplyLink: linksActive ? { [scope = model.listeningScope] label in
                                guard let scope, scope == model.listeningScope else { return }
                                model.send(familyChat ? ReplyParts.groupMessage(label, answering: message.text) : label, toAgent: true)
                            } : nil, widgetsEnabled: message.taskResult == nil, delete: delete,
                                                         onWidgetAction: { [scope = model.listeningScope] text in
                                if scope == model.listeningScope { _ = model.send(text, toAgent: true) }
                            }) { onReply(message.text, fromAgent) } attachments: {
                                messageExtras(message, notice: false, mark: mark)
                            }
                        } else {
                            let scope = model.listeningScope
                            let allowsWork = model.groupWorkAccess.allowsWork
                            let fromMember = message.role == "user" && !fromGadget
                            let askAgent: MessageMenu.AskAgent? = allowsWork && familyChat && fromMember
                                ? .init(title: String(localized: "Ask Impo"), perform: {
                                    if model.listeningScope == scope && model.isFamilyContext { onReply(message.actionText, true) }
                                }) : nil
                            PersonMessage(message: message, identifier: "chat.message", reply: allowsWork ? {
                                if model.listeningScope == scope { onReply(message.actionText, fromAgent) }
                            } : nil, askAgent: askAgent, delete: delete, gameLinks: (!model.isFamilyContext || familyChat) && fromMember && allowsWork) {
                                messageExtras(message, notice: !footed, mark: mark)
                            }
                            if let taskResult = message.taskResult { TaskResultButton(link: taskResult, scope: scope) }
                        }
                    }
                    .padding(.leading, decorated ? 9 : 0)
                    .overlay(alignment: .leading) {
                        if decorated { Capsule().fill(InstantStyle.forest).frame(width: 3).padding(.vertical, 3) }
                    }
                }
            }
            .padding(.top, timeLabel != nil ? 0 : (message.role == "user" ? ConversationStyle.turnGap : ConversationStyle.replyGap) - ConversationStyle.rowGap)
            .environment(\.deliveryFailure, failure)
            .environment(\.messageReport, report)
            .chatInviteLinks()
            if footed {
                ReplyFooterLine(footer: message.replyFooter).padding(.top, message.hasContent ? ConversationStyle.rowGap : 0)
            } else if message.replyOpen && !message.isReplyPlaceholder && !card {
                ReplyActivityLine().padding(.top, ConversationStyle.rowGap)
            }
        }
    }

    @ViewBuilder private var questionBadge: some View {
        if familyChat && message.isAgentQuestion {
            agentBadge("Summoned Impo")
                .frame(maxWidth: .infinity, alignment: message.othersAuthor == nil ? .trailing : .leading)
                .padding(.trailing, message.isOwn ? ConversationStyle.pictureSize + ConversationStyle.pictureGap : 0)
                .accessibilityIdentifier("chat.message.askAgent")
        }
    }

    private func agentBadge(_ label: LocalizedStringKey) -> some View {
        Text(label).font(AppFont.meta.weight(.semibold)).foregroundStyle(InstantStyle.forest)
            .padding(.horizontal, 7).padding(.vertical, 2).background(InstantStyle.accentMuted, in: Capsule())
    }

    /// Files, cards and status delivered with a message, below its text and widgets.
    private var deliveryFailure: DeliveryFailure? {
        guard let delivery = message.delivery else { return nil }
        if delivery.phase == .accepted {
            guard delivery.clientId.hasPrefix("photos-ask:"), model.photoLife.asked?.failed != nil else { return nil }
            return DeliveryFailure(reason: String(localized: "Reply failed"), retryTitle: String(localized: "Reload reply"),
                                   retry: { _ = model.photoLife.retryAsk() })
        }
        if delivery.phase == .failed, delivery.failureCode == DriveFileReference.unavailableCode {
            let id = delivery.clientId
            return DeliveryFailure(reason: String(localized: "This file is no longer in Files."), retryTitle: String(localized: "Send without the file"),
                                   retryIcon: "send", retry: model.canSendWithoutFile(id) ? { model.sendWithoutFile(id) } : nil,
                                   delete: { model.deleteFailedChat(id) })
        }
        let queued = model.listeningScope.map { model.chatOutbox.entries($0).contains { $0.id == delivery.clientId } } ?? false
        return DeliveryFailure(delivery, retry: {
            if queued { model.handleQueuedMessage(delivery.clientId) }
            else if delivery.clientId.hasPrefix("photos-ask:") { _ = model.photoLife.retryAsk() }
            else { model.retry() }
        }, delete: model.canDeleteFailedChat(delivery.clientId) ? { model.deleteFailedChat(delivery.clientId) } : nil)
    }

    @ViewBuilder private func messageExtras(_ message: ChatMessage, notice: Bool = true,
                                            mark: OutgoingDelivery.Presentation) -> some View {
        if let file = message.driveFile, file.change == nil {
            DriveMessageFile(file: file, trailing: message.role == "user" && message.othersAuthor == nil)
        }
        if !message.files.isEmpty {
            DeliveredFilesView(files: message.files, trailing: message.role == "user" && message.othersAuthor == nil,
                               mark: message.text.isEmpty ? mark : .none, messageID: message.id,
                               imageActions: message.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
        }
        if !message.localFiles.isEmpty {
            ChatLocalFilesView(files: message.localFiles, failed: mark == .failed && message.text.isEmpty && message.files.isEmpty)
        }
        if message.role == "user" { OutgoingTraceLine(message: message) }
        if message.role == "assistant", message.text.isEmpty, model.debugMode, let trace = message.trace { ReplyTraceLine(trace: trace) }
        if message.role == "assistant" && !message.actions.isEmpty { ClientActionsView(actions: message.actions) }
        if !message.browserViews.isEmpty {
            BrowserCards(cards: message.browserViews, onSignIn: signInActive ? { [scope = model.listeningScope] text in
                if scope == model.listeningScope { _ = model.send(text, toAgent: true) }
            } : nil)
        }
        if !message.products.isEmpty { ProductResultsView(messageID: message.id, selections: message.products) }
        if notice, let text = message.replyNotice { ReplyStatusLine(text: text) }
        ForEach(model.deviceRecoveries.recoveries.filter { $0.messageId == message.id }) { DeviceRequestLine(recovery: $0) }
    }
}

/// UITextView keeps native multiline editing while its Send key submits rather
/// than inserting a newline. Pasted multiline text remains intact.
struct ComposerTextView: UIViewRepresentable {
    @Binding var text: String
    @Binding var focused: Bool
    let session: Session
    var placeholder = ""
    var placeholderColor = InstantStyle.tertiary
    var identifier = "chat.input"
    var onSend: () -> Void
    var onMention: ((ComposerMentionEdit?, CGFloat?) -> Void)?
    var mentionCaret: ComposerMentionCaret?
    var onSkillQuery: ((String?) -> Void)?

    @MainActor final class Session {
        fileprivate weak var coordinator: Coordinator?
        var isPasting: Bool { coordinator?.input.isPasting == true }

        // Leave TextKit's editing notification before changing storage. The model
        // has already declined this edit, even if no SwiftUI render follows.
        func clearHeldText(_ held: String) {
            DispatchQueue.main.async { [weak self, weak coordinator, weak input = coordinator?.input] in
                guard let coordinator, coordinator === self?.coordinator, let input,
                      input === coordinator.input, coordinator.parent.text.isEmpty,
                      input.textStorage.string == held else { return }
                input.show("")
            }
        }

        func endEditing() {
            guard let input = coordinator?.input, input.isFirstResponder else { return }
            input.resignFirstResponder()
        }

        func onAcceptance() -> () -> Void {
            { [weak self, weak coordinator, weak input = coordinator?.input] in
                guard let coordinator, coordinator === self?.coordinator, let input else { return }
                coordinator.finish(input)
            }
        }
    }

    func makeUIView(context: Context) -> UIView {
        let host = UIView()
        let coordinator = context.coordinator
        session.coordinator = coordinator
        install(coordinator.input, in: host, coordinator: coordinator)
        coordinator.input.show(text, caret: onSkillQuery == nil ? nil : text.utf16.count)
        return host
    }

    private func install(_ view: DraftTextView, in host: UIView, coordinator: Coordinator) {
        view.frame = host.bounds
        view.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        view.delegate = coordinator
        view.font = UIFontMetrics(forTextStyle: .body).scaledFont(for: .systemFont(ofSize: ChatType.text.size))
        view.adjustsFontForContentSizeCategory = true
        view.backgroundColor = .clear
        view.textColor = UIColor(InstantStyle.ink)
        view.tintColor = UIColor(InstantStyle.forest)
        view.textContainerInset = UIEdgeInsets(top: 10, left: 0, bottom: 10, right: 0)
        view.textContainer.lineFragmentPadding = 0
        view.returnKeyType = .send
        view.enablesReturnKeyAutomatically = true
        view.setContentCompressionResistancePriority(.defaultLow, for: .horizontal)
        view.accessibilityIdentifier = identifier
        view.accessibilityLabel = String(localized: "Message")
        view.placeholder = placeholder
        view.placeholderColor = UIColor(placeholderColor)
        view.onTextChange = { [weak view, weak coordinator] text in
            if let view { coordinator?.nativeTextChanged(text, in: view) }
        }
        view.onAttach = { [weak coordinator] in coordinator?.syncFocus() }
        host.addSubview(view)
    }

    func updateUIView(_ host: UIView, context: Context) {
        let coordinator = context.coordinator
        coordinator.parent = self
        let view = coordinator.input
        view.placeholder = placeholder
        view.placeholderColor = UIColor(placeholderColor)
        var caret: Int?
        if onSkillQuery != nil { caret = mentionCaret?.text == text ? mentionCaret?.offset ?? text.utf16.count : text.utf16.count }
        view.show(text, caret: caret)
        coordinator.placeMention(view)
        coordinator.placeSkillQuery(view)
        coordinator.syncFocus()
    }

    func sizeThatFits(_ proposal: ProposedViewSize, uiView: UIView, context: Context) -> CGSize? {
        let width = proposal.width ?? 240
        let height = context.coordinator.input.sizeThatFits(CGSize(width: width, height: .greatestFiniteMagnitude)).height
        return CGSize(width: width, height: min(110, max(42, height)))
    }

    func makeCoordinator() -> Coordinator { Coordinator(self) }

    static func dismantleUIView(_ host: UIView, coordinator: Coordinator) {
        coordinator.input.delegate = nil
        coordinator.input.onTextChange = nil
        coordinator.input.onAttach = nil
        let session = coordinator.parent.session
        if session.coordinator === coordinator { session.coordinator = nil }
    }

    final class Coordinator: NSObject, UITextViewDelegate {
        var parent: ComposerTextView
        private(set) var input = DraftTextView()
        private var mentionX: CGFloat?
        private var mention: ComposerMentionEdit?
        private var skillQuery: String?
        init(_ parent: ComposerTextView) { self.parent = parent }
        func syncFocus() {
            let wantsFocus = parent.focused
            guard input.window != nil, input.isFirstResponder != wantsFocus else { return }
            DispatchQueue.main.async { [weak self, weak view = input] in
                guard let self, let view, view === input, view.window != nil,
                      parent.session.coordinator === self, parent.focused == wantsFocus,
                      view.isFirstResponder != wantsFocus else { return }
                if wantsFocus { view.becomeFirstResponder() }
                else { view.resignFirstResponder() }
            }
        }
        func finish(_ sent: DraftTextView) {
            guard sent === input, let host = sent.superview else { return }
            let keepKeyboard = sent.isFirstResponder && parent.focused
            sent.delegate = nil
            sent.onTextChange = nil
            sent.onAttach = nil
            // Finish marked text while its editor still owns the keyboard and is disconnected.
            sent.unmarkText()
            sent.text = ""
            input = DraftTextView()
            parent.install(input, in: host, coordinator: self)
            if keepKeyboard { input.becomeFirstResponder() }
            sent.removeFromSuperview()
            placeMention(input)
            placeSkillQuery(input)
        }
        func nativeTextChanged(_ text: String, in textView: DraftTextView) {
            guard textView === input, parent.session.coordinator === self else { return }
            if parent.text != text { parent.text = text }
            placeMention(textView)
            placeSkillQuery(textView)
        }
        func textViewDidBeginEditing(_ textView: UITextView) {
            guard textView === input, parent.session.coordinator === self else { return }
            if !parent.focused { parent.focused = true }
            placeMention(textView)
            placeSkillQuery(textView)
        }
        func textViewDidEndEditing(_ textView: UITextView) {
            guard textView === input, parent.session.coordinator === self else { return }
            if parent.focused { parent.focused = false }
            placeMention(textView)
            placeSkillQuery(textView)
        }
        func textViewDidChangeSelection(_ textView: UITextView) {
            placeMention(textView)
            placeSkillQuery(textView)
        }
        func placeSkillQuery(_ textView: UITextView) {
            guard parent.onSkillQuery != nil, (textView as? DraftTextView)?.isApplyingDraft != true else { return }
            DispatchQueue.main.async { [weak self, weak textView] in
                guard let self, let textView, textView === self.input, let report = self.parent.onSkillQuery, textView.window != nil else { return }
                let query = textView.isFirstResponder && textView.markedTextRange == nil
                    ? SkillCommands.query(in: textView.text ?? "", caret: textView.selectedRange) : nil
                guard self.skillQuery != query else { return }
                self.skillQuery = query
                report(query)
            }
        }
        func placeMention(_ textView: UITextView) {
            guard parent.onMention != nil, (textView as? DraftTextView)?.isApplyingDraft != true else { return }
            DispatchQueue.main.async { [weak self, weak textView] in
                guard let self, let textView, textView === self.input, let report = self.parent.onMention, textView.window != nil else { return }
                let text = textView.text ?? ""
                let mention = textView.isFirstResponder && textView.markedTextRange == nil
                    ? ComposerMentionEdit(text: text, caret: textView.selectedRange) : nil
                var x: CGFloat?
                if let mention, let position = textView.position(from: textView.beginningOfDocument, offset: mention.range.location) {
                    x = textView.convert(textView.caretRect(for: position), to: nil).minX.rounded()
                }
                guard x != self.mentionX || mention != self.mention else { return }
                self.mentionX = x
                self.mention = mention
                report(mention, x)
            }
        }
        func textView(_ textView: UITextView, shouldChangeTextIn range: NSRange, replacementText text: String) -> Bool {
            guard textView === input, parent.session.coordinator === self else { return false }
            if text == "\n" { parent.onSend(); return false }
            return true
        }
    }
}

class DraftTextView: UITextView {
    var onTextChange: ((String) -> Void)?
    var onAttach: (() -> Void)?
    private(set) var isPasting = false

    override func paste(_ sender: Any?) {
        isPasting = true
        defer { isPasting = false }
        super.paste(sender)
    }

    override func didMoveToWindow() {
        super.didMoveToWindow()
        if window != nil { onAttach?() }
    }

    var placeholder = "" {
        didSet {
            guard placeholder != oldValue else { return }
            accessibilityHint = placeholder.isEmpty ? nil : placeholder
            stylePlaceholder()
        }
    }
    var placeholderColor = UIColor.placeholderText {
        didSet { placeholderLabel.textColor = placeholderColor }
    }
    var placeholderLines = 1 {
        didSet { if placeholderLines != oldValue { stylePlaceholder() } }
    }
    var lineSpacing: CGFloat = 0 {
        didSet {
            guard lineSpacing != oldValue else { return }
            typingAttributes = draftAttributes
            stylePlaceholder()
        }
    }
    var showsPlaceholder: Bool { !placeholderLabel.isHidden }
    private(set) var isApplyingDraft = false
    private var reportedText = ""
    private let placeholderLabel = UILabel()
    private var placeholderFont: UIFont?
    private weak var observedStorage: NSTextStorage?

    override init(frame: CGRect, textContainer: NSTextContainer?) {
        super.init(frame: frame, textContainer: textContainer)
        addPlaceholder()
    }

    required init?(coder: NSCoder) {
        super.init(coder: coder)
        addPlaceholder()
    }

    @discardableResult func show(_ draft: String, caret: Int? = nil) -> Bool {
        guard draft != reportedText else { return false }
        isApplyingDraft = true
        replaceText(with: draft)
        if textStorage.string != draft { replaceText(with: draft) }
        if let caret { selectedRange = NSRange(location: min(caret, textStorage.length), length: 0) }
        isApplyingDraft = false
        reportedText = draft
        placeholderLabel.isHidden = textStorage.length > 0
        if textStorage.string != draft {
            // Failed rendering is not a user edit. Retry only while neither side has changed.
            let residual = textStorage.string
            DispatchQueue.main.async { [weak self] in
                guard let self, reportedText == draft, textStorage.string == residual else { return }
                isApplyingDraft = true
                replaceText(with: draft)
                isApplyingDraft = false
                placeholderLabel.isHidden = textStorage.length > 0
            }
        }
        return true
    }

    override func layoutSubviews() {
        super.layoutSubviews()
        if observedStorage !== textStorage { observeStorage() }
        if placeholderFont != font { stylePlaceholder() }
        let inset = textContainerInset
        let padding = textContainer.lineFragmentPadding
        let width = max(0, bounds.width - inset.left - inset.right - padding * 2)
        let height = placeholderLabel.sizeThatFits(CGSize(width: width, height: .greatestFiniteMagnitude)).height
        placeholderLabel.frame = CGRect(x: inset.left + padding, y: inset.top, width: width, height: ceil(height))
        placeholderLabel.isHidden = textStorage.length > 0
    }

    private func replaceText(with draft: String) {
        unmarkText()
        if lineSpacing > 0 {
            attributedText = NSAttributedString(string: draft, attributes: draftAttributes)
            typingAttributes = draftAttributes
        } else {
            text = draft
        }
    }

    private var draftAttributes: [NSAttributedString.Key: Any] {
        let style = NSMutableParagraphStyle()
        style.lineSpacing = lineSpacing
        var attributes: [NSAttributedString.Key: Any] = [.paragraphStyle: style]
        if let font { attributes[.font] = font }
        if let textColor { attributes[.foregroundColor] = textColor }
        return attributes
    }

    private func addPlaceholder() {
        placeholderLabel.isAccessibilityElement = false
        addSubview(placeholderLabel)
        stylePlaceholder()
        observeStorage()
    }

    private func stylePlaceholder() {
        let style = NSMutableParagraphStyle()
        style.lineSpacing = lineSpacing
        style.lineBreakMode = placeholderLines == 1 ? .byTruncatingTail : .byWordWrapping
        var attributes: [NSAttributedString.Key: Any] = [.paragraphStyle: style]
        if let font { attributes[.font] = font }
        placeholderFont = font
        placeholderLabel.numberOfLines = placeholderLines
        placeholderLabel.attributedText = NSAttributedString(string: placeholder, attributes: attributes)
        placeholderLabel.textColor = placeholderColor
        setNeedsLayout()
    }

    private func observeStorage() {
        if let observedStorage {
            NotificationCenter.default.removeObserver(self, name: NSTextStorage.didProcessEditingNotification, object: observedStorage)
        }
        observedStorage = textStorage
        NotificationCenter.default.addObserver(self, selector: #selector(textStorageDidProcessEditing(_:)),
                                               name: NSTextStorage.didProcessEditingNotification, object: textStorage)
    }

    @objc private func textStorageDidProcessEditing(_ notification: Notification) {
        placeholderLabel.isHidden = textStorage.length > 0
        if !isApplyingDraft, textStorage.editedMask.contains(.editedCharacters) { reportNativeText() }
    }

    private func reportNativeText() {
        let current = textStorage.string
        guard current != reportedText else { return }
        reportedText = current
        onTextChange?(current)
    }
}

/// Live progress replaces one summary in place; completed replies keep only their content.
/// Liquid dock (iOS 26 tab bar feel): one pill slides to the chosen tab on a soft spring, stretches and thins as it travels,
/// and turns to lit glass while a finger is down. The pill heads for the pressed tab on finger-down, before the tap lands.
/// The tab bar and the Rewind button. Its press and frame state are its own, and it reads the
/// Rewind state itself, so a press or a Rewind resume renders the dock, not MainView (docs/ios-rendering.md).
struct ListeningNoticeBanner: View {
    @Environment(ListeningModel.self) private var listening
    var restart: (() -> Void)?

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: AppRadii.xl, style: .continuous)
        Group {
            if let notice = listening.notice {
                HStack(alignment: .top, spacing: AppSpace.s3) {
                    RewindMark(size: 30).padding(.top, AppSpace.s2)
                    VStack(alignment: .leading, spacing: AppSpace.s2) {
                        Text(notice).font(AppFont.bodySmall).foregroundStyle(InstantStyle.ink)
                            .fixedSize(horizontal: false, vertical: true)
                            .frame(maxWidth: .infinity, alignment: .leading)
                        if let restart, notice == RewindCopy.stoppedWhenClosed, !listening.isListening {
                            Button {
                                listening.notice = nil
                                restart()
                            } label: {
                                Text("Start Rewind").font(AppFont.meta.weight(.semibold)).foregroundStyle(InstantStyle.onForest)
                                    .padding(.horizontal, AppSpace.s3).frame(minHeight: 34)
                                    .background(InstantStyle.forest, in: Capsule())
                            }.buttonStyle(PressStyle()).accessibilityIdentifier("rewind.notice.start")
                        }
                    }.padding(.vertical, AppSpace.s3)
                    Button { listening.notice = nil } label: {
                        ImpoIcon("x", size: 15).foregroundStyle(InstantStyle.muted).frame(width: 44, height: 44)
                    }.buttonStyle(ToolbarButtonStyle()).accessibilityLabel("Dismiss listening notice")
                }
                .padding(.leading, AppSpace.s3)
                .background(InstantStyle.card, in: shape)
                .overlay(shape.strokeBorder(InstantStyle.border, lineWidth: 1).allowsHitTesting(false))
                .shadow(color: .black.opacity(0.12), radius: 16, y: 6)
                .accessibilityElement(children: .contain).accessibilityIdentifier("rewind.notice")
                .transition(.move(edge: .bottom).combined(with: .opacity))
            }
        }
        .animation(.snappy, value: listening.notice)
    }
}

struct ReplyActivityLine: View {
    @Environment(AppModel.self) private var model
    @Environment(ConversationThreadModel.self) private var thread: ConversationThreadModel?

    var body: some View {
        let steps = thread?.steps ?? model.liveSteps
        let fallback = (thread == nil ? model.deviceToolStatus : nil) ?? String(localized: "Thinking…")
        LiveReplyActivity(steps: steps, fallback: fallback)
            .accessibilityIdentifier(thread == nil ? "chat.thinking" : "task.thinking")
    }
}

struct LiveReplyActivity: View {
    let steps: [StreamStep]
    var fallback = String(localized: "Thinking…")
    var live = true

    var body: some View {
        let activity = ReplyActivity(steps: steps, fallback: fallback)
        HStack(spacing: AppSpace.s2) {
            Circle().fill(InstantStyle.forest).frame(width: 6, height: 6)
                .accessibilityHidden(true)
            Text(activity.summary).font(AppFont.meta.weight(.medium)).foregroundStyle(InstantStyle.forest)
                .lineLimit(1).truncationMode(.middle)
                .modifier(ActivityShimmer(active: live))
                .accessibilityIdentifier("reply.activity.summary")
            Spacer(minLength: 0)
        }
        .frame(minHeight: 32)
        .accessibilityElement(children: .combine).accessibilityLabel(activity.summary)
    }
}

/// A dim band sweeps across the live activity line, then rests; same cycle on Android and Web.
struct ActivityShimmer: ViewModifier {
    var active = true
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.primaryPageActive) private var pageActive
    @Environment(\.scenePhase) private var phase

    func body(content: Content) -> some View {
        if reduceMotion || !active { content } else {
            TimelineView(.animation(paused: !pageActive || phase != .active)) { context in
                let center = ActivityShimmer.bandCenter(at: context.date.timeIntervalSinceReferenceDate)
                content.mask(LinearGradient(colors: [.black, .black.opacity(0.35), .black],
                                            startPoint: UnitPoint(x: center - 0.15, y: 0.5),
                                            endPoint: UnitPoint(x: center + 0.15, y: 0.5)))
            }
        }
    }

    /// Band center in unit width: sweeps -0.2 → 1.2 in the first 1.44 s of each 2.4 s cycle.
    static func bandCenter(at time: TimeInterval) -> Double {
        let progress = min(time.truncatingRemainder(dividingBy: 2.4) / 1.44, 1)
        return -0.2 + 1.4 * (1 - cos(progress * .pi)) / 2
    }
}

struct ReplyActivity: Equatable {
    let summary: String
    let kind: String
    init(steps: [StreamStep], fallback: String = String(localized: "Thinking…")) {
        let current = steps.last(where: { $0.status == "in_progress" }) ?? steps.last
        let label = current?.activitySummary ?? ""
        summary = label.isEmpty ? fallback : label
        kind = current?.kind ?? "reasoning"
    }
}

/// The user's voice message while its transcript is being finalized.
struct TranscribingBubble: View {
    var failed = false

    var body: some View {
        HStack(spacing: 0) {
            Spacer(minLength: ConversationStyle.senderInset)
            MessageBubble(text: "…").hidden()
                .overlay {
                    RoundedRectangle(cornerRadius: 16).fill(InstantStyle.peach)
                        .overlay(RoundedRectangle(cornerRadius: 16).strokeBorder(InstantStyle.border.opacity(0.8), lineWidth: 0.7))
                        .overlay { if failed { ImpoIcon("mic", size: 18) } else { ImpoLoadingMark(size: 24) } }
                }
                .accessibilityElement().accessibilityLabel(failed ? Text("Not sent") : Text("Transcribing your message"))
                .accessibilityIdentifier("chat.voice.transcribing")
                .deliveryMark(failed ? .failed : .none)
        }
        .frame(maxWidth: .infinity, alignment: .trailing)
    }
}

enum MainChatGapPlacement {
    static func byRow(_ gaps: [MessageSyncGap], sequences: [Int?]) -> [Int: [MessageSyncGap]] {
        Dictionary(grouping: gaps) { gap in
            sequences.firstIndex { ($0 ?? 0) >= gap.beforeSequence } ?? sequences.count
        }
    }
}

/// What Main Chat draws: the conversation (with what is stored on this iPhone), the loading state while a live
/// conversation with nothing to show is read, or the opening of an empty chat (contracts/main-chat-opening.md). A switch
/// shows the space's stored conversation, else the loading state, in the same step (contracts/family-everyday.md).
enum MainChatState: Equatable {
    case connecting, loading, opening, chat, catchingUp, notConnected

    static func of(live: Bool, scopeKnown: Bool, hasMessages: Bool, hasOlder: Bool, loadingHistory: Bool,
                   readEmpty: Bool = false, offline: Bool = false) -> MainChatState {
        if live, hasMessages {
            if offline { return .notConnected }
            if loadingHistory { return .catchingUp }
        }
        if live, !hasMessages, !scopeKnown || (loadingHistory && !readEmpty) { return scopeKnown ? .loading : .connecting }
        return !hasMessages && !hasOlder ? .opening : .chat
    }
}

struct GroupHeaderStatusPill: ViewModifier {
    func body(content: Content) -> some View {
        content.padding(.horizontal, AppSpace.s2).padding(.vertical, AppSpace.s1)
            .instantGlass(cornerRadius: 16).padding(.top, AppSpace.s1)
    }
}

private struct GroupHeaderSubtitle: View {
    @Environment(AppModel.self) private var model
    @Environment(ListeningModel.self) private var listening
    @Environment(\.groupsListAlongside) private var groupsListAlongside
    var body: some View {
        let hasMessages = !groupsListAlongside && !model.messages.isEmpty
        let offline = hasMessages && model.chatState(hasMessages: true, networkAvailable: listening.networkPathAvailable) == .notConnected
        CatchUpSyncIndicator(enabled: model.useLiveBackend && hasMessages && !offline) { receiving in
            if offline {
                Button { model.retryConnection(model.retryChatHistory) } label: { Text("Not connected") }
                    .buttonStyle(.plain).accessibilityHint("Reload").accessibilityIdentifier("chat.history.status")
                    .modifier(GroupHeaderStatusPill())
            } else if receiving {
                HStack(spacing: AppSpace.s1) {
                    ProgressView().controlSize(.mini).accessibilityHidden(true)
                    Text("Receiving messages")
                }.accessibilityIdentifier("chat.history.status")
                    .modifier(GroupHeaderStatusPill())
            } else if model.isFamilyContext, let usage = model.groupUsage.usage(in: model.listeningScope), usage.usesLighterModel {
                GroupHeaderLightMode(usage: usage)
            }
        }
        .id(model.listeningScope)
        .font(AppFont.meta).foregroundStyle(InstantStyle.muted).lineLimit(1)
        .onChange(of: listening.networkPathAvailable) { previous, available in
            if previous == false, available == true, model.connection == .unreachable {
                model.retryChatHistory()
            }
        }
    }
}

extension EnvironmentValues {
    @Entry var groupsListAlongside = false
}

extension OutgoingDelivery {
    var hashValueForRow: Int { "\(phase.rawValue)/\(attempt)/\(failureCode ?? "")".hashValue }
}
struct OutgoingStorageRecoveryNotice: View {
    let message: String
    let reload: () -> Void
    var body: some View {
        VStack(alignment: .leading, spacing: AppSpace.s1) {
            Text(message).font(AppFont.meta).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
            Button("Reload saved messages", action: reload).buttonStyle(TextButtonStyle()).frame(minHeight: 44)
        }
    }
}
