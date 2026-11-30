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
    /// `--settings-screen` opens Settings at launch for hand-check screenshots (Debug only).
    @State private var showSettings = ProcessInfo.processInfo.arguments.contains("--settings-screen")
    /// The Settings panel to open with Settings; the agent's name in Main Chat opens Your agent.
    @State private var settingsStart: SettingsView.Route?
    @State private var showConnections = false
    @State private var showMyPhotos = false
    @State private var composer = ""
    @State private var mentionX: CGFloat?
    @State private var mentionRowX: CGFloat = 0
    @State private var attachments: [UploadedAttachment] = []
    @State private var voice = VoiceInput()
    @State private var mentionGadget: ComposerMention?
    @State private var voiceToAgent = false
    /// `--composer-focused` opens Main Chat with the keyboard up, for keyboard hand checks.
    @State private var composerFocused = ProcessInfo.processInfo.arguments.contains("--composer-focused")
    @State private var chooseBriefDraft = false
    #if DEBUG
    /// Opens the real drawer for hand-check screenshots without a UI test runner.
    @State private var showSidebar = ProcessInfo.processInfo.arguments.contains("--sidebar-preview")
    #else
    @State private var showSidebar = false
    #endif
    @State private var showSchedules = false
    @State private var showBrowser = false
    @State private var showLinksPrompt = false
    @State private var sharedFiles: [IncomingAttachment] = []
    @State private var choosingShareSpace = false
    @State private var shareChoice: String?
    @State private var sharePicked = false
    @State private var rewindPosition: CGPoint?
    @State private var openRewindAfterConversation = false
    @State private var shareProblem: String?
    /// `--call-preview` opens the Call screen at launch for hand-check screenshots (Debug only).
    @State private var showCall = ProcessInfo.processInfo.arguments.contains("--call-preview")
    @State private var attachmentPanel = ProcessInfo.processInfo.arguments.contains("--attachment-panel")
    /// The composer's Live tile: the gadget whose Live is open, the online gadgets to pick from, or why nothing opened.
    @State private var liveGadget: Gadget?
    @State private var livePicks: [Gadget]?
    @State private var liveNotice: String?
    /// Auto read (contracts/message-actions.md): the top bar's speaker switch, remembered on this device, default off.
    @AppStorage(AutoRead.key) private var autoRead = false
    /// "Replies will be read aloud" / "won't be", about 2 s after a tap on the switch.
    @State private var autoReadNotice: String?

    var body: some View {
        @Bindable var model = model
        @Bindable var permissions = permissions
        content
        .task(id: model.listeningScope) { permissions.enteredToday(!showSettings && model.selectedTab == 1); await model.restoreConversation() }
        // Device recoveries and the conversation list follow `deviceRecoveries` and `tasks` notices (contracts/sync.md).
        .onChange(of: model.replyStarted) { _, _ in Haptics.responseStarted() }
        .onChange(of: model.replyEnded) { _, end in
            if let end, phase == .active, model.viewing.mainChatOnScreen, model.viewing.conversationOnScreen == nil { Haptics.finished(failed: end.failed) }
            // Exactly the reply to this device's own message, ended completed with text while Main Chat is in front.
            if let id = AutoRead.message(for: end, enabled: autoRead, screen: autoReadScreen), let client = model.listeningClient() {
                ReadAloudPlayer.shared.autoStart(messageID: id, client: client, keepRecordingSession: listening.isRecording)
            }
        }
        .task(id: autoReadNotice) {
            guard autoReadNotice != nil else { return }
            try? await Task.sleep(for: .seconds(2))
            if !Task.isCancelled { autoReadNotice = nil }
        }
        .onChange(of: model.selectedTab) { _, tab in showSidebar = false; composerFocused = false; attachmentPanel = false; permissions.enteredToday(!showSettings && tab == 1) }
        .onChange(of: autoReadScreen.mainChat && !autoReadScreen.covered) { _, shown in model.viewing.mainChatOnScreen = shown }
        .onAppear { model.viewing.mainChatOnScreen = autoReadScreen.mainChat && !autoReadScreen.covered }
        .onDisappear { model.viewing.mainChatOnScreen = false }
        .onChange(of: pageScope) { _, _ in composer = ""; composerFocused = false; attachments = []; shareProblem = nil; showSidebar = false; showSchedules = false; showBrowser = false; chooseBriefDraft = false; model.pendingBriefDraft = nil }
        .onChange(of: model.pendingBriefDraft) { _, draft in
            guard let draft else { return }
            if composer.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || composer == draft {
                composer = draft; model.pendingBriefDraft = nil; composerFocused = true
            } else { chooseBriefDraft = true }
        }
        .alert("Use this suggestion?", isPresented: $chooseBriefDraft) {
            Button("Replace draft") { composer = model.pendingBriefDraft ?? composer; model.pendingBriefDraft = nil; composerFocused = true }
            Button("Keep current draft", role: .cancel) { model.pendingBriefDraft = nil }
        } message: { Text("You already have a message in progress. Nothing will be sent automatically.") }
        .sheet(item: $permissions.presentation, onDismiss: { permissions.offerNotificationsIfNeeded() }) { sheet in
            Group {
                switch sheet {
                case .notifications: NotificationPermissionView()
                case .city: ManualCityView()
                }
            }.environment(model).environment(permissions).swipeToDismiss()
        }
        .task(id: model.listeningScope) { deliverShares() }
        .onChange(of: model.shareSpaces) { _, _ in Task { deliverShares() } }
        .onChange(of: model.shareSpacesKnown) { _, _ in Task { deliverShares() } }
        .sheet(isPresented: $choosingShareSpace, onDismiss: { if !sharePicked { cancelShares() }; sharePicked = false }) {
            ShareSpacePicker(spaces: model.shareSpaces, choose: chooseShareSpace, cancel: { choosingShareSpace = false })
                .environment(model)
                .presentationDetents([.medium, .large]).presentationDragIndicator(.visible).presentationBackground(InstantStyle.paper)
        }
        .familyNoticeAlert(model)
        .onChange(of: model.openFamily, initial: true) { _, open in
            guard open else { return }
            model.openFamily = false; showSidebar = false; tasks.route = nil
            settingsStart = .family; showSettings = false
            DispatchQueue.main.async { showSettings = true }
        }
        .onChange(of: phase) { _, phase in
            if phase == .active { Task { await model.restoreConversation() }; deliverShares() }
            else if phase == .background { model.suspendStream() }
        }
        .onChange(of: model.useLiveBackend) { _, _ in model.changeChatMode() }
        // An account that finished onboarding before links existed is asked once; a swipe away counts as Not now.
        .onChange(of: model.needsLinksPrompt, initial: true) { _, needed in if needed && !showSettings { showLinksPrompt = true } }
        .sheet(isPresented: $showLinksPrompt, onDismiss: { if model.needsLinksPrompt { model.skipLinksPrompt() } }) {
            ProfileLinksPrompt().environment(model)
        }
        .onChange(of: showSettings) { old, new in
            permissions.enteredToday(!new && model.selectedTab == 1)
            if old && !new { model.persistProfile(); Task { await model.restoreConversation() } }
        }
        #if targetEnvironment(macCatalyst)
        .onReceive(NotificationCenter.default.publisher(for: .showImpoSettings)) { _ in
            showSidebar = false
            settingsStart = nil
            showSettings = true
        }
        #endif
    }

    /// The drawer, its pages and their sheets; split from `body` so each part type-checks quickly.
    private var content: some View {
        @Bindable var model = model
        @Bindable var listening = listening
        @Bindable var tasks = tasks
        return ChatDrawer(isOpen: $showSidebar, enabled: !showSettings && !model.dictation.isActive, bleedsTop: !showSettings && model.selectedTab == 4) {
            ChatSidebarView(isOpen: showSidebar, onSelectTab: { tab in
                if tab == 2 { gadgets.selectedID = nil }; model.selectedTab = tab; showSidebar = false
            }, onSettings: { showSidebar = false; settingsStart = nil; showSettings = true }, onClose: { showSidebar = false }, onRewind: {
                showSidebar = false; listening.toggle()
            }, onSchedules: {
                showSidebar = false; showSchedules = true
            }, onConnections: { showSidebar = false; showConnections = true }, onMyPhotos: { showSidebar = false; showMyPhotos = true }, onJoinFamily: { showSidebar = false; model.familyJoin = FamilyJoinFlow() }, onBrowser: { showSidebar = false; showBrowser = true },
               onFamily: { showSidebar = false; composerFocused = false; settingsStart = .family; showSettings = true },
               onTask: { route in showSidebar = false; tasks.route = route })
        } content: {
            ZStack {
                InstantBackground()
                ZStack {
                    VStack(spacing: 0) {
                        if !showSettings && model.selectedTab == 0 {
                            chatHeader
                            if model.familyChatActive && model.connection == nil && (model.sync.reconnecting || model.debugMode) {
                                Text(model.sync.connected ? "Connected" : model.sync.reconnecting ? "Reconnecting…" : "Connecting…")
                                    .font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                                    .accessibilityIdentifier("chat.syncStatus")
                            }
                        }
                        RetainedTabPages(selection: showSettings ? nil : model.selectedTab, scope: pageScope,
                                         resetPageCaches: { GeneratedSurfaceSessions.configure(scope: pageScope) }) { tab in
                            switch tab {
                            case 1: return AnyView(TodayView())
                            case 2: return AnyView(GadgetsView(isTab: true))
                            case 3: return AnyView(MemoriesView())
                            case 4: return AnyView(FamilyMapView(actions: familyMapActions))
                            default: return AnyView(ChatView(onReply: { quote in composer = replyDraft(quote: quote, draft: composer); composerFocused = true },
                                onStarter: { model.pendingBriefDraft = $0 },
                                onConnections: { showConnections = true },
                                onStartRewind: { listening.toggle(); model.selectedTab = 3 }))
                            }
                        }
                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                        // Main Chat's replies fade into the background under its bar instead of being cut off.
                        .overlay(alignment: .top) {
                            if !showSettings && model.selectedTab == 0 { ScrollTopFade(height: 28) }
                        }
                        .ignoresSafeArea(edges: !showSettings && model.selectedTab == 4 ? .top : [])
                    }
                    .safeAreaInset(edge: .bottom, spacing: 0) { if !showSettings { bottomDock } }
                    if showSettings {
                        SettingsView(start: settingsStart) { withAnimation(.easeOut(duration: 0.2)) { showSettings = false } }
                            .swipeBack { withAnimation(.easeOut(duration: 0.2)) { showSettings = false } }
                    }
                }.readableColumn()
            }
        }
        .overlay { rewindWindow }
        .task(id: model.gadgetMentionsAvailable ? model.listeningScope : nil) {
            voiceToAgent = false; mentionGadget = nil
            guard model.gadgetMentionsAvailable else { return }
            if !gadgets.loaded { await gadgets.refresh(using: model) }
        }
        .onChange(of: analyticsScreen, initial: true) { _, screen in UsageAnalytics.shared.screen(screen) }
        .onDisappear { UsageAnalytics.shared.screen(nil) }
        .fullScreenCover(item: $tasks.route, onDismiss: {
            if openRewindAfterConversation {
                openRewindAfterConversation = false
                openLiveRewind()
            }
            Task { await tasks.refresh(using: model) }
        }) { route in
            Group {
                switch route {
                case .new(let prefill, let source): NewConversationView(prefill: prefill, feedSource: source)
                case .detail(let id): ConversationView(thread: tasks.thread(for: id, app: model))
                }
            }.readableColumn().swipeToDismiss()
                .overlay { rewindWindow }
                .echoStopAlert()
        }
        .sheet(isPresented: $showBrowser) { PersonalBrowserView().id(model.listeningScope) }
        .fullScreenCover(isPresented: $showCall, onDismiss: { Task { await model.restoreConversation() } }) {
            CallView().readableColumn().id(model.listeningScope)
        }
        .gadgetLive(gadget: $liveGadget, picks: $livePicks) { Task { await gadgets.refresh(using: model) } }
        .sheet(item: $model.paywall) { reason in ProPaywallView(reason: reason) }
        .onChange(of: listening.paywallRequested) { _, requested in
            if requested { listening.paywallRequested = false; model.paywall = .rewind }
        }
        .triggersSheet(isPresented: $showSchedules, sidebar: $showSidebar)
        .sheet(isPresented: $showConnections) { LibraryConnectionsView().swipeToDismiss() }
        .sheet(isPresented: $showMyPhotos) {
            // In a Family always its Photos, also before the Family is read: never Photo Recap for a moment.
            if model.isFamilyContext { FamilyPhotosPage(familyName: model.activeFamilyName ?? FamilyText.family).swipeToDismiss() }
            else { MyPhotosSheet().swipeToDismiss() }
        }
        .onChange(of: tasks.route) { _, route in
            if route != nil { showSidebar = false }
            // The conversation changes: a Main Chat reply reading stops (contracts/message-actions.md, Read aloud).
            ReadAloudPlayer.shared.stop()
            routeGadgetConversation()
        }
        .onChange(of: gadgets.gadgets) { _, _ in routeGadgetConversation() }
        .onChange(of: showSidebar, initial: true) { _, open in
            model.sidebarOpen = open
            if open {
                composerFocused = false; attachmentPanel = false
                UIApplication.shared.sendAction(#selector(UIResponder.resignFirstResponder), to: nil, from: nil, for: nil)
            }
        }
        .onChange(of: !showSettings && model.selectedTab == 4, initial: true) { _, onScreen in model.familyHomeOnScreen = onScreen }
        .onDisappear { model.familyHomeOnScreen = false }
        .sheet(isPresented: $listening.showIntroduction) { ListeningIntroduction().swipeToDismiss() }
        .echoStopAlert(enabled: tasks.route == nil)
    }

    private var rewindWindow: some View {
        FloatingRewind(position: $rewindPosition) {
            if tasks.route != nil {
                openRewindAfterConversation = true
                tasks.route = nil
            } else {
                openLiveRewind()
            }
        }
    }

    private func openLiveRewind() {
        guard let id = listening.listeningSessionID else { return }
        composerFocused = false
        showSidebar = false
        showSettings = false
        model.switchContext(to: nil)
        model.selectedTab = 3
        model.rewindNoteToOpen = id.uuidString.lowercased()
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
        composerFocused = false; attachmentPanel = false; liveNotice = nil
        Task {
            await gadgets.refresh(using: model)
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
        tasks.route = nil; gadgets.selectedID = gadget.id; model.selectedTab = 2
    }

    private var analyticsScreen: UsageAnalytics.Screen? {
        guard model.useLiveBackend && !model.debugMode else { return nil }
        if showSettings { return .settings }
        if showBrowser { return .browser }
        if showSchedules { return .triggers }
        if tasks.route != nil { return .conversation }
        switch model.selectedTab {
        case 1: return .today
        case 2: return .gadgets
        case 3: return .rewind
        case 4: return .map
        default: return .mainChat
        }
    }

    /// Main Chat's top bar: the sidebar at the leading edge, Auto read at the trailing edge, and in the centre the agent's
    /// picture and name in one row. For someone in a Family, or who can start or join one, the centre is the switch
    /// between Personal and the Family (`OwnerSwitch`), the same row with a chevron. Call is in the composer, Settings in
    /// the sidebar, notification permission on Today and in Settings.
    ///
    /// Two layers, as in `TopBar`: the row sits on the centre line, which is the screen's centre, and stays 8 pt clear
    /// of the buttons on both sides (contracts/family-everyday.md, The switch's layout). Both sides hold one 44 pt
    /// button, so the screen's centre is also the centre of the space between them; the name gives way first.
    private var chatHeader: some View {
        ZStack {
            Group {
                if OwnerSwitch.shown(model) {
                    HStack(spacing: AppSpace.s2) {
                        OwnerSwitch(onFamily: openFamilyPage)
                        if model.groupSettingsShown { GroupSettingsButton(onFamily: openFamilyPage) }
                    }
                } else { agentButton }
            }.padding(.horizontal, model.callsAvailable ? Self.headerSideInset + 52 : Self.headerSideInset)
            HStack(spacing: AppSpace.s2) {
                SidebarButton(id: "chat.sidebar") { showSidebar = true }
                Spacer(minLength: 0)
                autoReadButton
                if let callAction {
                    CircleButton(symbol: "phone", label: CallText.button(model.assistantName), action: callAction)
                        .accessibilityIdentifier("chat.call")
                }
            }.frame(maxWidth: .infinity, alignment: .leading)
        }.padding(.horizontal, AppSpace.s4 + 2).padding(.vertical, AppSpace.s2)
    }

    private func openFamilyPage() {
        composerFocused = false; settingsStart = .family; showSettings = true
    }

    /// Auto read's switch, the only trailing button: `volume-x` off; on, `volume-2` on the selected (forest) circle.
    private var autoReadButton: some View {
        CircleButton(symbol: autoRead ? "volume-2" : "volume-x", label: AutoRead.label, selected: autoRead) { toggleAutoRead() }
            .accessibilityValue(autoRead ? "On" : "Off")
            .accessibilityAddTraits(autoRead ? .isSelected : [])
            .accessibilityIdentifier("chat.autoRead")
    }

    /// Turning it on reads nothing already on screen; turning it off stops a reply that is reading.
    private func toggleAutoRead() {
        Haptics.tap()
        autoRead.toggle()
        if !autoRead { ReadAloudPlayer.shared.stop() }
        let notice = AutoRead.notice(on: autoRead)
        autoReadNotice = notice
        UIAccessibility.post(notification: .announcement, argument: notice)
    }

    /// What is in front of Main Chat now, for Auto read: anything presented over it, or a microphone in use, stops it.
    private var autoReadScreen: AutoRead.Screen {
        AutoRead.Screen(foreground: phase == .active,
                        mainChat: model.selectedTab == 0 && !showSettings,
                        covered: tasks.route != nil || showCall || liveGadget != nil || livePicks != nil || showBrowser || showSchedules
                            || showConnections || showMyPhotos || showLinksPrompt || model.paywall != nil || permissions.presentation != nil
                            || listening.showIntroduction || model.familyJoin != nil,
                        listening: model.dictation.isActive)
    }

    /// The agent's picture and name in the switch's row, without a chevron; opens Your agent. Like the switch, it draws
    /// the space's own agent only, and an empty slot while this device does not know it yet (contracts/family-everyday.md,
    /// The switch's look).
    private var agentButton: some View {
        Button { composerFocused = false; settingsStart = .agent; showSettings = true } label: {
            SwitchRow(look: model.switchLook, family: model.isFamilyContext)
                .padding(.leading, 8).padding(.trailing, 16)
                .instantGlass(cornerRadius: 22)
        }.buttonStyle(PressStyle())
            .dynamicTypeSize(...DynamicTypeSize.accessibility1)
            .accessibilityLabel(model.activeFamilyName.map { "Agent, \(model.assistantName), in \($0)" } ?? "Agent, \(model.assistantName)")
            .accessibilityIdentifier("chat.assistant")
    }

    /// What the Family's Location tab opens: the sidebar, the Family page, Main Chat with a question ready to send,
    /// the Family's photos and its gadgets.
    private var familyMapActions: FamilyMapActions {
        FamilyMapActions(
            openSidebar: { composerFocused = false; showSidebar = true },
            openFamily: { composerFocused = false; settingsStart = .family; showSettings = true },
            ask: { question in
                composer = model.familyChatActive && !MainChatMentions.mentionsAgent(question) ? "@\(model.agentMentionName) " + question : question
                model.selectedTab = 0; composerFocused = true
            },
            openPhotos: { showMyPhotos = true },
            openGadgets: { gadgets.selectedID = nil; model.selectedTab = 2 },
            openGadget: { id in gadgets.openFromFamilyHome(id); model.selectedTab = 2 })
    }

    /// A side button (a 44 pt circle) and the 8 pt the centre row keeps clear of it.
    private static let headerSideInset: CGFloat = 44 + AppSpace.s2

    private var bottomDock: some View {
        VStack(spacing: 10) {
            ListeningNoticeBanner()
            if model.selectedTab == 0, let state = model.connection {
                ConversationConnectionLine(state: state) { model.retry() }
            }
            if model.selectedTab == 0, let recovery = model.deliveryRecovery { OutgoingStorageRecoveryNotice(message: recovery, reload: model.reloadSavedMessages) }
            if model.selectedTab == 0, !mentionChoices.isEmpty { mentionMenu(mentionChoices) }
            // The covered composer must not reclaim focus during the drawer transition.
            if model.selectedTab == 0 { ChatComposer(text: $composer, focused: Binding(
                         get: { composerFocused && !showSidebar },
                         set: { composerFocused = $0 && !showSidebar }), attachments: $attachments, incoming: $sharedFiles,
                         placeholder: model.familyChatActive ? "Message or @\(model.agentMentionName)" : "Chat or Hold to Speak",
                         agentTarget: model.familyChatActive ? $voiceToAgent : nil, agentName: model.agentMentionName,
                         sendDisabled: model.isSending || model.hasPendingChatInput || model.deliveryRecovery != nil, notice: composerNotice, panel: $attachmentPanel,
                         voice: voice, onCall: callAction, onLive: startGadgetLive, onMentionAnchor: { mentionX = $0 }, onSend: send, onSpoken: sendSpoken).padding(.horizontal, 4) }

            // The attachment panel takes the keyboard's place, so the dock steps aside for both.
            if model.selectedTab != 0 || (!composerFocused && !attachmentPanel) {
                MainDock { composerFocused = false }
            }
        }
        .padding(.horizontal, 14).padding(.top, 8).padding(.bottom, 4)
        // The composer and dock sit on the background itself, faded in above them: replies fade out under them and
        // never show through the gaps. The art lines up with the page's (`InstantBackground`).
        .background {
            InstantBackground()
                .mask(LinearGradient(stops: [.init(color: .black.opacity(0), location: 0), .init(color: .black, location: 0.32)],
                                     startPoint: .top, endPoint: .bottom).ignoresSafeArea(edges: .bottom))
                .padding(.top, -24)
        }
    }

    private var composerNotice: ComposerNotice? {
        if let autoReadNotice { return ComposerNotice(text: autoReadNotice) }
        if let liveNotice {
            return ComposerNotice(text: liveNotice, action: .init(title: "OK") { self.liveNotice = nil })
        }
        return (model.composerNotice ?? shareProblem).map { ComposerNotice(text: $0) }
    }

    private func sendSpoken(_ text: String) {
        model.selectedTab = 0
        let toAgent = model.familyChatActive && voiceToAgent
        if model.send(text, attachments: attachments, toAgent: toAgent) { attachments = []; voiceToAgent = false; shareProblem = nil; return }
        let spoken = toAgent && !MainChatMentions.mentionsAgent(composer) ? "@\(model.agentMentionName) " + text : text
        if toAgent { voiceToAgent = false }
        composer = VoiceInput.joined(composer, spoken)
    }

    private func send() {
        guard !composer.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || !attachments.isEmpty,
              !model.isSending else { return }
        model.selectedTab = 0
        let gadget = mentionGadget.flatMap { composer.contains("@" + $0.name) ? $0.target : nil }
        if model.send(composer, attachments: attachments, gadget: gadget) { composer = ""; attachments = []; composerFocused = false; mentionGadget = nil; shareProblem = nil }
    }

    private var mentionChoices: [ComposerMention] {
        guard model.gadgetMentionsAvailable, let query = MainChatMentions.query(in: composer) else { return [] }
        return ComposerMention.choices(agent: model.familyChatActive ? model.agentMentionName : nil, gadgets: gadgets.gadgets,
                                       family: model.isFamilyContext, query: query)
    }

    private func mentionMenu(_ choices: [ComposerMention]) -> some View {
        MentionMenuLayout(leading: (mentionX.map { $0 - mentionRowX } ?? 0) - AppSpace.s3 - 4) {
            VStack(alignment: .leading, spacing: 0) {
                ForEach(choices) { choice in
                    Button {
                        Haptics.action()
                        composer = MainChatMentions.completing(composer, with: choice.name)
                        if choice.target != nil { mentionGadget = choice }
                        composerFocused = true
                    } label: {
                        HStack(spacing: AppSpace.s2) {
                            if choice.target == nil { AssistantAvatar(index: model.avatarIndex, size: 26) }
                            else { ImpoIcon("waypoints", size: 17).foregroundStyle(InstantStyle.icon).frame(width: 26, height: 26) }
                            Text(choice.name).font(AppFont.ui).foregroundStyle(InstantStyle.ink).lineLimit(1)
                            Text(choice.detail).font(AppFont.meta).foregroundStyle(InstantStyle.muted).lineLimit(1).layoutPriority(-1)
                        }
                        .padding(.horizontal, AppSpace.s3).frame(minHeight: 44)
                        .frame(maxWidth: .infinity, alignment: .leading).contentShape(Rectangle())
                    }
                    .buttonStyle(RowPressStyle())
                    .accessibilityLabel("Mention \(choice.name), \(choice.detail)")
                    .accessibilityIdentifier("chat.mention.\(choice.target?.pairingId ?? "agent")")
                }
            }
            .padding(4)
            .frame(minWidth: 180)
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
        if step != .ask, choosingShareSpace { sharePicked = true; choosingShareSpace = false }
        switch step {
        case .wait: break
        case .ask: if !choosingShareSpace { shareChoice = nil; choosingShareSpace = true }
        case .take: takeShares()
        }
    }

    private func chooseShareSpace(_ space: ShareSpaceRules.Space) {
        let open = space.key == ShareSpaceRules.key(model.activeOwnerID)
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
        showSettings = false; model.selectedTab = 0
        var problem: String?
        for share in shares {
            if !share.item.text.isEmpty { composer = [composer.trimmingCharacters(in: .whitespacesAndNewlines), share.item.text].filter { !$0.isEmpty }.joined(separator: "\n") }
            for file in share.item.files {
                guard let bytes = try? Data(contentsOf: share.folder.appendingPathComponent(file.path)) else { problem = "Couldn't open a shared file. Share it to Impo again."; continue }
                sharedFiles.append(IncomingAttachment(name: file.name, mediaType: file.mediaType, bytes: bytes))
            }
            problem = share.item.problem ?? problem
            SharedInbox.remove(share.id)
        }
        model.composerNotice = nil; shareProblem = problem
        composerFocused = true
    }
}

private struct ChatView: View {
    @Environment(AppModel.self) private var model
    @Environment(ListeningModel.self) private var listening
    @Environment(\.primaryPageActive) private var pageActive
    var onReply: (String) -> Void
    var onStarter: (String) -> Void
    var onConnections: () -> Void
    var onStartRewind: () -> Void
    @Environment(\.scenePhase) private var phase
    @State private var scenarioPage = 0
    @State private var showingWatchHelp = false
    @State private var dayContext = ChatDayContext()
    /// This visit of Main Chat: the read position when it opened and the rows on screen (contracts/read-state.md).
    @State private var visit = ChatUnreadVisit()
    @State private var visibleRows: [String] = []
    @State private var callTranscript: GadgetLiveTranscriptSheet?
    private let scenarios: [(String, String, String)] = [
        ("Work & Projects", "Move your ideas and everyday projects forward", "folder"),
        ("Schedule & To-dos", "Make room for what matters in your day", "calendar.badge.clock"),
        ("Health & Fitness", "Build a routine for movement and recovery", "dumbbell"),
        ("Investing & Personal Finance", "Research options and organize your goals", "chart.xyaxis.line")
    ]
    var body: some View {
        let displayed = model.visibleChatMessages
        let separators = dayContext.separators(for: displayed)
        let familyChat = model.familyChatActive
        let unreadID = visit.firstUnread(in: model.messages, hasOlder: model.hasOlderMessages, othersCount: familyChat)
        let replyLinksID = ReplyParts.activeMessageID(in: model.messages,
            running: model.isSending || model.isThinking || model.activeSubmission != nil || model.hasPendingChatInput)
        var rows: [ConversationListRow] = []
        let state = model.mainChatState
        if state == .connecting || state == .loading {
            rows.append(ConversationListRow(id: "chat.history.loading") {
                ProgressView(state == .connecting ? "Connecting your account…" : "Loading your conversation…")
                    .font(AppFont.ui).foregroundStyle(InstantStyle.muted)
                    .frame(maxWidth: .infinity, minHeight: 60)
                    .accessibilityIdentifier("chat.history.loading")
            })
        }
        // The opening shows only while Main Chat is empty (contracts/main-chat-opening.md).
        if showsOpening {
            rows.append(ConversationListRow(id: "chat.greeting") { greetingCard })
            if model.selectedScenario == nil { rows.append(ConversationListRow(id: "chat.research") { ProfileResearchSuggestions() }) }
            rows.append(ConversationListRow(id: "chat.scenario", revision: [model.selectedScenario ?? "", setupRevision]) {
                if let selected = model.selectedScenario {
                    VStack(alignment: .leading, spacing: 8) {
                        Text("What should we start with?").font(AppFont.h3)
                        ImpoLabel("Answered: \(selected)", icon: "checkmark").font(AppFont.body).foregroundStyle(InstantStyle.muted)
                    }.padding(AppSpace.s5).frame(maxWidth: .infinity, alignment: .leading).paperSurface()
                } else { scenarioCard }
            })
        }
        if model.hasOlderMessages || model.isLoadingOlder {
            // Older messages load as the reader nears the top of the list.
            rows.append(ConversationListRow(id: "chat.loadingOlder", revision: model.isLoadingOlder) {
                Group {
                    if model.isLoadingOlder {
                        HStack(spacing: 8) {
                            ProgressView().controlSize(.mini)
                            Text("Loading earlier messages…")
                        }.accessibilityIdentifier("chat.loadingOlder")
                    } else {
                        // More history is available, but no request is running.
                        // A failed automatic load must also leave a way to try again.
                        Button("Load earlier messages") { model.loadOlderMessages() }
                            .buttonStyle(.plain)
                            .frame(minHeight: 44)
                            .accessibilityIdentifier("chat.loadOlder")
                    }
                }.font(AppFont.scaled(13)).foregroundStyle(InstantStyle.muted)
                    .frame(maxWidth: .infinity, minHeight: 44).padding(.vertical, 6)
            })
        }
        for message in displayed {
            let separator = separators[message.id]
            let linksActive = message.id == replyLinksID
            if message.id == unreadID {
                rows.append(ConversationListRow(id: ChatUnreadVisit.separatorID) { NewMessagesSeparator() })
            }
            rows.append(ConversationListRow(id: message.id, revision: [message.text.utf8.count, message.files.count,
                message.showsReplyActions ? 1 : 0, separator == nil ? 0 : 1, linksActive ? 1 : 0, message.call == nil ? 0 : 1,
                message.othersAuthor == nil ? 0 : 1, familyChat ? 1 : 0, message.delivery?.hashValueForRow ?? 0]) {
                ChatMessageRow(message: message, separator: separator, linksActive: linksActive, agentHeader: familyChat, onReply: onReply) { call in
                    callTranscript = GadgetLiveTranscriptSheet(id: message.id, title: CallText.title(model.assistantName),
                                                               lines: CallText.transcript(call, assistantName: model.assistantName))
                }.equatable()
            })
        }
        if model.isThinking && !model.awaitingTranscript {
            rows.append(ConversationListRow(id: "chat.thinking") {
                LiveReplyActivity(steps: model.liveSteps, fallback: model.deviceToolStatus ?? "Thinking…")
                    .accessibilityIdentifier("chat.thinking")
            })
        }
        return ImpoConversationScrollView(rows: rows, unreadMessages: ConversationUnreadMessages(displayed, othersCount: familyChat),
            enabled: true, identifier: "chat.scrollToBottom",
            onReachTop: { model.loadOlderMessages() },
            reveal: unreadID == nil || visit.preservesViewport ? nil : ConversationListReveal(id: ChatUnreadVisit.separatorID, request: visit.number),
            followRequest: visit.follows,
            onVisibleRows: { rows in
                visibleRows = rows
                if rows.contains(ChatUnreadVisit.separatorID) { visit.revealed = true }
            })
        .accessibilityIdentifier("chat.scroll")
        .onChange(of: ChatUnreadVisit.sending(in: displayed)) { _, sending in if sending != nil { visit.sent() } }
        .sheet(item: $callTranscript) { sheet in GadgetLiveTranscriptView(sheet: sheet).primaryPagePresentation() }
        .onChange(of: pageActive, initial: true) { _, active in
            guard active else { return }
            // Each visible visit has a new read snapshot; only the first opens at the separator.
            visit.begin(model.readState.state?.mainChat, preservingViewport: visit.number > 0)
        }
        .onChange(of: phase) { _, phase in
            if phase == .active && pageActive { visit.begin(nil, preservingViewport: visit.number > 0) }
        }
        // The position is kept when the visit opens, or when the first state arrives during it.
        .onChange(of: model.readState.reads) { _, _ in if pageActive { visit.snapshot(model.readState.state?.mainChat) } }
        // A first unread message older than the loaded history: load at most three older pages.
        // The opening's Rewind row needs to know whether the account has any Rewind yet.
        .primaryPageTask(id: model.listeningScope) { if !listening.sessions.loaded { await listening.sessions.refresh() } }
        .onChange(of: pageActive && visit.needsOlder(in: model.messages, hasOlder: model.hasOlderMessages, loading: model.isLoadingOlder), initial: true) { _, needed in
            if needed { visit.olderLoads += 1; model.loadOlderMessages() }
        }
        .onChange(of: readTarget(displayed, separated: unreadID != nil), initial: true) { _, target in
            if let target, phase == .active { model.readState.readMainChat(sequence: target, messages: model.messages, othersCount: model.familyChatActive) }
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

    /// The highest finished sequence on screen, when it moves the read position.
    /// Nothing is read before the visit knows its position, or before the list moved to the separator.
    private func readTarget(_ displayed: [ChatMessage], separated: Bool) -> Int? {
        guard pageActive, phase == .active, model.viewing.mainChatOnScreen, model.viewing.conversationOnScreen == nil,
              visit.lastRead != nil, !separated || visit.revealed else { return nil }
        let shown = Set(visibleRows)
        return ReadStateRules.chatReadTarget(visible: displayed.filter { shown.contains($0.id) }.map { ($0.sequence, $0.status) },
                                             known: model.readState.state?.mainChat.lastReadSequence ?? .max)
    }

    private var greetingCard: some View {
        HStack(alignment: .bottom, spacing: 10) {
            VStack(alignment: .leading, spacing: AppSpace.s3) {
                Text("\(model.displayName.isEmpty ? "Hey" : "Hey \(model.displayName)")! I’m \(model.assistantName), your agent.")
                    .font(AppFont.body)
                    .foregroundStyle(InstantStyle.muted)
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityIdentifier("chat.message.assistant")
                Text("What's on your mind today?")
                    .font(AppFont.h1)
                    .foregroundStyle(InstantStyle.ink)
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityIdentifier("chat.message.assistant")
            }.frame(maxWidth: .infinity, alignment: .leading)
                .textSelection(.enabled)
            Image("GreetingOrb").resizable().scaledToFit()
                .frame(width: 96, height: 96).padding(.bottom, 10)
                .accessibilityHidden(true)
        }
        .padding(.top, AppSpace.s8).padding(.bottom, AppSpace.s2)
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    private var showsOpening: Bool { model.mainChatState == .opening }

    /// The set-up rows before the scenarios (contracts/main-chat-opening.md, The list); nil while what they depend on is unknown.
    private enum SetupRow: Equatable { case connect(gmail: Bool, calendar: Bool), rewind, watch }
    private var setupRows: [SetupRow] {
        var rows: [SetupRow] = []
        let connectors = model.connectors
        if connectors.loaded {
            let gmail = [.connected, .expired].contains(connectors.connector("gmail")?.status)
            let calendar = [.connected, .expired].contains(connectors.connector("googlecalendar")?.status) || model.calendarEnabled
            if !gmail || !calendar { rows.append(.connect(gmail: gmail, calendar: calendar)) }
        }
        // Rewind and the Watch that records it are Personal only, so a Family's chat offers neither.
        guard model.rewindAvailable else { return rows }
        let sessions = listening.sessions
        if sessions.loaded && sessions.items.allSatisfy({ $0.status == "empty" }) && listening.pending.isEmpty
            && !listening.isListening && !listening.isStarting { rows.append(.rewind) }
        // Only an iPhone paired with an Apple Watch that does not have Impo yet.
        if model.watchAppMissing { rows.append(.watch) }
        return rows
    }
    private var setupRevision: String { setupRows.map { "\($0)" }.joined(separator: ",") }

    @ViewBuilder private func setupRow(_ row: SetupRow, number: Int) -> some View {
        switch row {
        case .connect(let gmail, let calendar):
            let title = !gmail && !calendar ? "Connect Gmail and Calendar" : !gmail ? "Connect Gmail" : "Connect your calendar"
            let line = !gmail && !calendar ? "Let Impo read your inbox and schedule when you ask"
                : !gmail ? "Let Impo read your inbox when you ask" : "Let Impo read your schedule when you ask"
            actionRow(title: title, subtitle: line, number: number, action: onConnections) {
                ImpoIcon("plug", size: 27).foregroundStyle(InstantStyle.forest, InstantStyle.accent)
            }.accessibilityIdentifier("scenario.setup.connect")
        case .rewind:
            actionRow(title: "Start a Rewind", subtitle: "Capture every second of your day. Impo turns it into notes.", number: number, action: onStartRewind) {
                ImpoFeature.rewind.image.resizable().renderingMode(.original).scaledToFit().frame(width: 34, height: 34)
            }.accessibilityIdentifier("scenario.setup.rewind")
        case .watch:
            // No product glyph for a watch yet; the system's Apple Watch symbol stands in.
            actionRow(title: "Get Impo on your Apple Watch", subtitle: "Start a Rewind or ask Impo from your wrist", number: number,
                      action: { showingWatchHelp = true }) {
                ImpoIcon("watch", size: 24).foregroundStyle(InstantStyle.forest)
            }.accessibilityIdentifier("scenario.setup.watch")
        }
    }

    private var scenarioCard: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                Button { scenarioPage = 0 } label: { ImpoIcon("chevron.left").frame(width: 44, height: 34) }.disabled(scenarioPage == 0)
                Spacer()
                Text("\(scenarioPage + 1) / 2").font(AppFont.meta).monospacedDigit().foregroundStyle(InstantStyle.muted)
                Spacer()
                Button { scenarioPage = 1 } label: { ImpoIcon("chevron.right").frame(width: 44, height: 34) }.disabled(scenarioPage == 1)
                    .accessibilityIdentifier("scenario.next")
            }.font(AppFont.meta).foregroundStyle(InstantStyle.icon)
            Text("What should we start with?").font(AppFont.h3).foregroundStyle(InstantStyle.ink).padding(.bottom, 2)
            // Both pages always occupy the taller page's height. The chat is anchored to the
            // bottom, so a shorter page would move the page arrows out from under the finger.
            ZStack(alignment: .top) {
                scenarioPageContent(0) {
                    let setup = setupRows
                    ForEach(Array(setup.enumerated()), id: \.offset) { index, row in setupRow(row, number: index + 1) }
                    let starterCount = model.isFamilyContext ? 1 : 2
                    if model.isFamilyContext {
                        outingStarter(number: setup.count + 1)
                    } else {
                        mediaStarter("Generate an image", "Describe the image you want to make", icon: "image",
                                     prompt: "Help me generate an image. Ask what I want it to show.", number: setup.count + 1)
                        mediaStarter("Make a short video", "Start with a script and a shot list", icon: "file-video",
                                     prompt: "Help me make a short video. Ask about my idea, then draft a script and a shot list.", number: setup.count + 2)
                    }
                    ForEach(Array(scenarios.enumerated()), id: \.offset) { index, scenario in
                        scenarioRow(title: scenario.0, subtitle: scenario.1, icon: scenario.2, number: setup.count + starterCount + index + 1)
                            .accessibilityIdentifier("scenario.\(index)")
                    }
                }
                scenarioPageContent(1) {
                    scenarioRow(title: "Everyday Life", subtitle: "A little more space for the things you love", icon: "sun.max")
                    scenarioRow(title: "Learning & Ideas", subtitle: "Explore a question, a book, or something new", icon: "book")
                    scenarioRow(title: "Something else", subtitle: "I have something else in mind", icon: "bubble.left")
                        .accessibilityIdentifier("scenario.other")
                }
            }
        }.padding(.top, 2)
            .alert("Get Impo on your Apple Watch", isPresented: $showingWatchHelp) {
                Button("OK", role: .cancel) {}
            } message: { Text("Open the Watch app on your iPhone, find Impo under Available Apps, and tap Install.") }
    }

    private func scenarioPageContent<Rows: View>(_ page: Int, @ViewBuilder rows: () -> Rows) -> some View {
        let visible = scenarioPage == page
        return VStack(alignment: .leading, spacing: 2) { rows() }
            .opacity(visible ? 1 : 0)
            .allowsHitTesting(visible)
            .accessibilityHidden(!visible)
    }

    private func outingStarter(number: Int?) -> some View {
        actionRow(title: "Plan a group outing", subtitle: "Ask @\(model.agentMentionName) to suggest ideas for everyone", number: number,
                  action: { onStarter("@\(model.agentMentionName) Help us plan an outing together. Ask what dates and activities work for everyone.") }) {
            ScenarioIllustration(symbol: "airplane.ticket")
        }.accessibilityIdentifier("scenario.group.outing")
    }

    private func mediaStarter(_ title: String, _ subtitle: String, icon: String, prompt: String, number: Int) -> some View {
        actionRow(title: title, subtitle: subtitle, number: number, action: { onStarter(prompt) }) {
            ScenarioIllustration(symbol: icon)
        }
    }

    private func scenarioRow(title: String, subtitle: String, icon: String, number: Int? = nil) -> some View {
        actionRow(title: title, subtitle: subtitle, number: number, action: { model.chooseScenario(title) }) {
            ScenarioIllustration(symbol: icon)
        }
    }

    /// One study row: art, title and muted line, then the quiet number and a chevron.
    private func actionRow<Art: View>(title: String, subtitle: String, number: Int?, action: @escaping () -> Void, @ViewBuilder art: () -> Art) -> some View {
        Button(action: action) {
            HStack(spacing: AppSpace.s3) {
                art().frame(width: 40, height: 40)
                VStack(alignment: .leading, spacing: 3) {
                    Text(title).font(AppFont.rowTitle).foregroundStyle(InstantStyle.ink)
                    Text(subtitle).font(AppFont.meta).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
                }.multilineTextAlignment(.leading)
                Spacer(minLength: 0)
                if let number {
                    Text(String(format: "%02d", number)).font(AppFont.meta).monospacedDigit()
                        .foregroundStyle(InstantStyle.tertiary).accessibilityHidden(true)
                }
                ImpoIcon("chevron.right", size: 14).foregroundStyle(InstantStyle.icon).accessibilityHidden(true)
            }.padding(.horizontal, AppSpace.s3).padding(.vertical, AppSpace.s2).frame(minHeight: 60).contentShape(Rectangle())
        }.buttonStyle(RowPressStyle()).disabled(model.isSending)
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

struct ComposerMention: Identifiable, Equatable {
    let name: String
    let detail: String
    let target: GadgetMentionTarget?
    var id: String { target.map { "\($0.scope):\($0.pairingId)" } ?? "agent" }

    static func choices(agent: String?, gadgets: [Gadget], family: Bool, query: String) -> [ComposerMention] {
        let query = query.lowercased()
        let choices = (agent.map { [ComposerMention(name: $0, detail: "Agent", target: nil)] } ?? []) + gadgets.map {
            ComposerMention(name: $0.name, detail: family ? "Group gadget" : "Your gadget",
                            target: GadgetMentionTarget(pairingId: $0.pairingId, scope: family ? "family" : "personal"))
        }
        return Array(choices.filter { !$0.name.isEmpty && (query.isEmpty || $0.name.lowercased().contains(query)) }.prefix(6))
    }
}

/// One Main Chat message with what it delivered. Equal values skip the body, so a stream
/// delta renders only the streaming row (docs/ios-rendering.md rule 6).
private struct ChatMessageRow: View, Equatable {
    @Environment(AppModel.self) private var model
    let message: ChatMessage
    let separator: String?
    let linksActive: Bool
    var agentHeader = false
    let onReply: (String) -> Void
    let onCall: (CallRecord) -> Void

    nonisolated static func == (a: Self, b: Self) -> Bool {
        a.message == b.message && a.separator == b.separator && a.linksActive == b.linksActive && a.agentHeader == b.agentHeader
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            if let separator { ChatDaySeparator(label: separator) }
            // A voice message shows "…" until the server returns its transcript.
            Group {
                if message.role == "user", let call = message.call {
                    GadgetLiveRow(title: CallText.row(minutes: GadgetConversationText.liveMinutes(startedAt: call.startedAt, endedAt: call.endedAt)),
                                  identifier: "chat.message.call") { onCall(call) }
                } else if message.awaitsTranscript {
                    VStack(alignment: .leading, spacing: 8) { TranscribingBubble(); messageExtras(message, linksActive: linksActive) }
                }
                else {
                    VStack(alignment: .leading, spacing: 8) {
                        if agentHeader && message.role == "assistant" {
                            HStack(spacing: 8) {
                                AssistantAvatar(index: model.avatarIndex, size: 24)
                                Text(model.assistantName).font(AppFont.scaled(12, relativeTo: .caption)).foregroundStyle(InstantStyle.muted)
                                    .lineLimit(1).truncationMode(.tail)
                            }
                            .accessibilityElement(children: .ignore).accessibilityLabel("From \(model.assistantName)")
                            .accessibilityIdentifier("chat.message.agent")
                        }
                        if message.role == "assistant" && !message.text.isEmpty {
                            ConversationAssistantMessage(id: message.id, text: message.text, showsActions: message.showsReplyActions,
                                                         branchable: true, usage: message.usage, identifier: "chat.message.assistant", spacing: 8,
                                                         onReplyLink: linksActive ? { [scope = model.listeningScope] label in
                                if scope == model.listeningScope { _ = model.send(label, toAgent: true) }
                            } : nil, widgetsEnabled: !model.isSending && !model.hasPendingChatInput,
                                                         onWidgetAction: { [scope = model.listeningScope] text in
                                if scope == model.listeningScope { _ = model.send(text, toAgent: true) }
                            }) { onReply(message.text) } attachments: {
                                messageExtras(message, linksActive: linksActive)
                            }
                        } else {
                            MessageActionSurface(text: { message.actionText }, reply: { [scope = model.listeningScope] in
                                if model.listeningScope == scope { onReply(message.actionText) }
                            }) {
                                if let author = message.othersAuthor {
                                    // Someone else's message in a Family: on the left with their picture and name (contracts/family.md).
                                    OthersMessage(author: author, text: message.text, identifier: "chat.message") {
                                        messageExtras(message, linksActive: linksActive)
                                    }
                                } else {
                                    VStack(alignment: .leading, spacing: 8) {
                                        if !message.text.isEmpty { ConversationUserMessage(text: message.text, sending: message.delivery?.presentation == .indicator).accessibilityIdentifier("chat.message.user") }
                                        messageExtras(message, linksActive: linksActive)
                                    }
                                }
                            }
                        }
                    }
                }
            }
            .padding(.top, (message.role == "user" ? ConversationStyle.turnGap : ConversationStyle.replyGap) - ConversationStyle.rowGap)
        }
    }

    /// Files, cards and status delivered with a message, below its text and widgets.
    @ViewBuilder private func messageExtras(_ message: ChatMessage, linksActive: Bool) -> some View {
        if !message.files.isEmpty {
            DeliveredFilesView(files: message.files, trailing: message.role == "user" && message.othersAuthor == nil,
                               sending: message.text.isEmpty && message.delivery?.presentation == .indicator)
        }
        if message.role == "assistant" && !message.actions.isEmpty { ClientActionsView(actions: message.actions) }
        if !message.browserViews.isEmpty {
            BrowserCards(cards: message.browserViews, onSignIn: linksActive ? { [scope = model.listeningScope] text in
                if scope == model.listeningScope { _ = model.send(text, toAgent: true) }
            } : nil)
        }
        if !message.products.isEmpty { ProductResultsView(messageID: message.id, selections: message.products) }
        if let delivery = message.delivery {
            OutgoingDeliveryLine(delivery: delivery) {
                if delivery.clientId.hasPrefix("photos-ask:") { _ = model.photoLife.retryAsk() } else { model.retry() }
            }
            if delivery.phase == .accepted, delivery.clientId.hasPrefix("photos-ask:"), model.photoLife.asked?.failed != nil {
                Button("Reload reply") { _ = model.photoLife.retryAsk() }.buttonStyle(TextButtonStyle())
            }
        }
        if let notice = message.replyNotice { ReplyStatusLine(text: notice) }
        ForEach(model.deviceRecoveries.recoveries.filter { $0.messageId == message.id }) { DeviceRequestLine(recovery: $0) }
    }
}

/// UITextView keeps native multiline editing while its Send key submits rather
/// than inserting a newline. Pasted multiline text remains intact.
struct ComposerTextView: UIViewRepresentable {
    @Binding var text: String
    @Binding var focused: Bool
    var identifier = "chat.input"
    var onSend: () -> Void
    var onMentionAnchor: ((CGFloat?) -> Void)?

    func makeUIView(context: Context) -> UITextView {
        let view = UITextView()
        view.delegate = context.coordinator
        view.font = UIFontMetrics(forTextStyle: .subheadline).scaledFont(for: .systemFont(ofSize: AppFont.ui.size))
        view.adjustsFontForContentSizeCategory = true
        view.backgroundColor = .clear
        view.textColor = UIColor(InstantStyle.ink)
        view.tintColor = UIColor(InstantStyle.forest)
        view.textContainerInset = UIEdgeInsets(top: 11, left: 0, bottom: 11, right: 0)
        view.textContainer.lineFragmentPadding = 0
        view.returnKeyType = .send
        view.enablesReturnKeyAutomatically = true
        view.setContentCompressionResistancePriority(.defaultLow, for: .horizontal)
        view.accessibilityIdentifier = identifier
        view.accessibilityLabel = "Message"
        view.text = text
        return view
    }

    func updateUIView(_ view: UITextView, context: Context) {
        let coordinator = context.coordinator
        coordinator.parent = self
        if text != coordinator.synchronizedText {
            // A screen-owned clear or replacement supersedes native composition.
            // Unmarking may call the delegate with the old text; do not restore it
            // into the binding after an accepted send or account change.
            coordinator.applyingText = true
            view.unmarkText()
            view.text = text
            coordinator.synchronizedText = text
            coordinator.applyingText = false
        } else if view.text != text && view.markedTextRange == nil && !view.isFirstResponder {
            view.text = text
        }
        coordinator.placeMention(view)
        // Ordinary renders keep the native buffer, marked text and selection.
        if !focused && view.isFirstResponder { view.resignFirstResponder() }
        // Focus requested by the screen, e.g. after choosing a suggestion to edit.
        if focused && !view.isFirstResponder && view.window != nil {
            DispatchQueue.main.async { [weak view, weak coordinator = context.coordinator] in
                if coordinator?.parent.focused == true { view?.becomeFirstResponder() }
            }
        }
    }

    func sizeThatFits(_ proposal: ProposedViewSize, uiView: UITextView, context: Context) -> CGSize? {
        let width = proposal.width ?? 240
        let height = uiView.sizeThatFits(CGSize(width: width, height: .greatestFiniteMagnitude)).height
        return CGSize(width: width, height: min(110, max(42, height)))
    }

    func makeCoordinator() -> Coordinator { Coordinator(self) }

    final class Coordinator: NSObject, UITextViewDelegate {
        var parent: ComposerTextView
        var synchronizedText: String
        var applyingText = false
        private var mentionX: CGFloat?
        init(_ parent: ComposerTextView) { self.parent = parent; synchronizedText = parent.text }
        func textViewDidBeginEditing(_ textView: UITextView) { if !parent.focused { parent.focused = true } }
        func textViewDidEndEditing(_ textView: UITextView) { if parent.focused { parent.focused = false } }
        func textViewDidChange(_ textView: UITextView) {
            guard !applyingText else { return }
            synchronizedText = textView.text
            if parent.text != textView.text { parent.text = textView.text }
            placeMention(textView)
        }
        func placeMention(_ textView: UITextView) {
            guard parent.onMentionAnchor != nil else { return }
            DispatchQueue.main.async { [weak self, weak textView] in
                guard let self, let textView, let report = self.parent.onMentionAnchor else { return }
                let text = textView.text ?? ""
                var x: CGFloat?
                if MainChatMentions.query(in: text) != nil, let at = text.lastIndex(of: "@"),
                   let position = textView.position(from: textView.beginningOfDocument, offset: text.utf16.distance(from: text.startIndex, to: at)) {
                    x = textView.convert(textView.caretRect(for: position), to: nil).minX.rounded()
                }
                guard x != self.mentionX else { return }
                self.mentionX = x
                report(x)
            }
        }
        func textView(_ textView: UITextView, shouldChangeTextIn range: NSRange, replacementText text: String) -> Bool {
            if text == "\n" { parent.onSend(); return false }
            return true
        }
    }
}

/// Live progress replaces one summary in place; completed replies keep only their content.
/// Liquid dock (iOS 26 tab bar feel): one pill slides to the chosen tab on a soft spring, stretches and thins as it travels,
/// and turns to lit glass while a finger is down. The pill heads for the pressed tab on finger-down, before the tap lands.
/// The tab bar and the Rewind button. Its press and frame state are its own, and it reads the
/// Rewind state itself, so a press or a Rewind resume renders the dock, not MainView (docs/ios-rendering.md).
private struct MainDock: View {
    @Environment(AppModel.self) private var model
    @Environment(ListeningModel.self) private var listening
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    /// Liquid dock: each tab's frame in the dock, and the tab under a finger.
    @State private var dockFrames: [Int: CGRect] = [:]
    @State private var pressedTab: Int?
    let leaveComposer: () -> Void

    var body: some View {
        HStack(spacing: 0) {
            tab(0, title: "Main Chat", symbol: "message-circle", count: model.readState.mainChatCount)
            if model.familyMapAvailable { locationButton } else { recordButton }
            tab(1, title: FeatureNames.moments, symbol: "aperture", dot: model.readState.todayUnread)
        }
        .fixedSize(horizontal: false, vertical: true)
        .padding(.horizontal, 8).padding(.vertical, 6)
        .coordinateSpace(.named("dock"))
        .background { GeometryReader { dock in
            // Only a tab shown in this dock has a pill; one opened from the sidebar (Gadgets in a Family) has none.
            DockPill(frame: dockTabs.contains(pressedTab ?? model.selectedTab) ? dockFrames[pressedTab ?? model.selectedTab] : nil,
                     pressed: pressedTab != nil, dockWidth: dock.size.width)
        } }
        .instantGlass(cornerRadius: 32)
        .scaleEffect(pressedTab != nil && !reduceMotion ? 1.03 : 1)
        .animation(.spring(response: 0.28, dampingFraction: 0.55), value: pressedTab != nil)
    }

    /// The tabs with a place in this dock, and so a pill; the Family's Home button shows its own selection.
    private var dockTabs: Set<Int> { [0, 1] }

    /// A Family's middle button, raised like Rewind's in Personal: the Home tab, the Family's home page and where its
    /// people are (contracts/family-everyday.md, Map). The owner named it Home on 2026-11-20 ("Home Page" and "Family Home").
    private var locationButton: some View {
        let selected = model.selectedTab == 4
        return Button {
            leaveComposer()
            withAnimation(.easeOut(duration: 0.16)) { model.selectedTab = 4 }
        } label: {
            ImpoIcon("house", size: 22)
                .foregroundStyle(InstantStyle.onForest)
                .frame(width: 48, height: 48)
                .background(InstantStyle.forest, in: Circle())
                .padding(3)
                .background(Circle().fill(InstantStyle.forest.opacity(selected ? 0.22 : 0)))
                .shadow(color: InstantStyle.forest.opacity(0.3), radius: selected ? 6 : 3, y: 2)
                .scaleEffect(selected ? 1.04 : 1)
                .animation(.spring(response: 0.3, dampingFraction: 0.6), value: selected)
                .frame(maxWidth: .infinity, minHeight: 50).contentShape(Rectangle())
        }.buttonStyle(PressStyle())
            .accessibilityLabel("Home").accessibilityIdentifier("tab.map")
            .accessibilityAddTraits(selected ? .isSelected : [])
            .accessibilityShowsLargeContentViewer { Label { Text("Home") } icon: { ImpoIcon("house", size: 32) } }
    }

    /// Rewind stays in the middle, as before: one tap starts or stops a recording.
    private var recordButton: some View {
        Button { leaveComposer(); listening.toggle() } label: {
            Group {
                if listening.isStarting || listening.isListening {
                    ImpoIcon(listening.isStarting ? "x" : "square", size: 20)
                        .foregroundStyle(InstantStyle.onForest)
                } else {
                    ImpoFeature.rewind.image
                        .resizable()
                        .renderingMode(.original)
                        .scaledToFit()
                        .frame(width: 32, height: 32)
                        .accessibilityHidden(true)
                }
            }
            .frame(width: 44, height: 44)
            .background(listening.isStarting || listening.isListening ? InstantStyle.forest : InstantStyle.rewindMarkSurface, in: Circle())
            .frame(maxWidth: .infinity, minHeight: 50).contentShape(Rectangle())
        }.buttonStyle(PressStyle())
            .accessibilityLabel(listening.isStarting ? "Cancel microphone setup" : listening.isListening ? "Stop Rewind" : "Start Rewind")
            .accessibilityIdentifier("listening.toggle")
            // Anchored to the button, so the menu opens next to it. The dock no longer renders per
            // stream delta (docs/ios-rendering.md); a dialog closed with its button is reopened by toggle().
            .echoLengthDialog()
    }

    /// A tab: its icon with its name under it (the frosted-green Draft; names from contracts/feature-names.md). Main Chat
    /// carries its unread count, Today a dot for new posts and never a number (contracts/read-state.md, Unread marks).
    private func tab(_ index: Int, title: String, symbol: String, dot newPosts: Bool = false, count unreadCount: Int = 0) -> some View {
        let ids = ["chat", "today", "gadgets", "memories", "map"]
        let selected = model.selectedTab == index
        // A surface on screen is being read; its mark shows only from elsewhere (contracts/read-state.md).
        let count = selected ? 0 : unreadCount
        let dot = newPosts && !selected
        return Button {
            leaveComposer()
            withAnimation(.easeOut(duration: 0.16)) { model.selectedTab = index }
        } label: {
            VStack(spacing: 2) {
                ImpoIcon(symbol, size: 21)
                    .frame(width: 44, height: 26)
                    .overlay(alignment: .topTrailing) {
                        if let badge = ReadStateRules.badgeText(count: count) {
                            UnreadBadge(text: badge).offset(x: 2, y: -4).accessibilityIdentifier("tab.\(ids[index]).unread")
                        } else if dot { UnreadDot().offset(x: -6, y: 0).accessibilityIdentifier("tab.\(ids[index]).unread") }
                    }
                Text(title).font(.system(size: 10.5, weight: selected ? .semibold : .medium)).lineLimit(1)
                    .minimumScaleFactor(0.8)
            }
            .foregroundStyle(selected ? InstantStyle.ink : InstantStyle.iconStrong)
            .frame(maxWidth: .infinity, minHeight: 52)
            .contentShape(Rectangle())
        }.buttonStyle(DockTabStyle { pressed in pressedTab = pressed ? index : pressedTab == index ? nil : pressedTab })
            .onGeometryChange(for: CGRect.self) { $0.frame(in: .named("dock")) } action: { dockFrames[index] = $0 }
            .accessibilityLabel(count > 0 ? ReadStateRules.countLabel(title, count: count) : ReadStateRules.todayLabel(title, new: dot))
            .accessibilityIdentifier("tab.\(ids[index])")
            .accessibilityAddTraits(selected ? .isSelected : [])
            .accessibilityShowsLargeContentViewer {
                Label { Text(title) } icon: { ImpoIcon(symbol, size: 32) }
            }
    }
}

/// A Rewind notice above the composer; read here so a notice does not render MainView.
private struct ListeningNoticeBanner: View {
    @Environment(ListeningModel.self) private var listening

    var body: some View {
        if let notice = listening.notice {
            HStack(alignment: .top, spacing: 8) {
                Text(notice).font(AppFont.meta).frame(maxWidth: .infinity, alignment: .leading)
                Button { listening.notice = nil } label: { ImpoIcon("xmark").frame(width: 44, height: 44) }
                    .accessibilityLabel("Dismiss listening notice")
            }.foregroundStyle(InstantStyle.muted).padding(.leading, 14).padding(.trailing, 4)
                .paperSurface(cornerRadius: AppRadii.lg, shadow: false)
        }
    }
}

private struct DockPill: View {
    var frame: CGRect?
    var pressed: Bool
    var dockWidth: CGFloat
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    private struct Stretch { var x = 1.0, y = 1.0, lit = 0.0 }

    var body: some View {
        if let frame {
            Capsule().fill(InstantStyle.accentMuted)
                .keyframeAnimator(initialValue: Stretch(), trigger: reduceMotion ? 0 : frame.midX) { pill, stretch in
                    pill.overlay {
                        Capsule().fill(InstantStyle.ink.opacity(0.07))
                            .overlay(Capsule().strokeBorder(InstantStyle.ink.opacity(0.16), lineWidth: 1))
                            .opacity(max(pressed ? 1 : 0, stretch.lit))
                    }.scaleEffect(x: stretch.x, y: stretch.y)
                } keyframes: { _ in
                    KeyframeTrack(\.x) { CubicKeyframe(1.3, duration: 0.14); SpringKeyframe(1, duration: 0.4, spring: .bouncy) }
                    KeyframeTrack(\.y) { CubicKeyframe(0.82, duration: 0.14); SpringKeyframe(1, duration: 0.4, spring: .bouncy) }
                    KeyframeTrack(\.lit) { CubicKeyframe(1, duration: 0.1); CubicKeyframe(0, duration: 0.4) }
                }
                .scaleEffect(pressed && !reduceMotion ? 1.06 : 1)
                .frame(width: frame.width, height: min(frame.height, 54))
                .modifier(DockSlide(x: frame.midX, y: frame.midY, half: frame.width / 2, limit: dockWidth))
                .animation(reduceMotion ? .easeOut(duration: 0.16) : .spring(response: 0.4, dampingFraction: 0.62), value: frame)
                .animation(.spring(response: 0.28, dampingFraction: 0.55), value: pressed)
                .allowsHitTesting(false)
        }
    }
}

/// The spring's overshoot stays inside the dock.
private struct DockSlide: ViewModifier, Animatable {
    var x: CGFloat
    var y: CGFloat
    var half: CGFloat
    var limit: CGFloat
    nonisolated var animatableData: CGFloat { get { x } set { x = newValue } }
    func body(content: Content) -> some View { content.position(x: min(max(x, half), limit - half), y: y) }
}

/// Dock tabs show their press through the pill, so the label itself stays still.
private struct DockTabStyle: ButtonStyle {
    var onPress: (Bool) -> Void
    func makeBody(configuration: Configuration) -> some View {
        configuration.label.contentShape(.interaction, Rectangle()).onChange(of: configuration.isPressed) { _, pressed in onPress(pressed) }
    }
}

struct LiveReplyActivity: View {
    let steps: [StreamStep]
    var fallback = "Thinking…"

    var body: some View {
        let activity = ReplyActivity(steps: steps, fallback: fallback)
        HStack(spacing: AppSpace.s2) {
            Circle().fill(InstantStyle.forest).frame(width: 6, height: 6)
                .accessibilityHidden(true)
            Text(activity.summary).font(AppFont.meta.weight(.medium)).foregroundStyle(InstantStyle.forest)
                .lineLimit(1).truncationMode(.middle)
                .modifier(ActivityShimmer())
                .accessibilityIdentifier("reply.activity.summary")
            Spacer(minLength: 0)
        }
        .frame(minHeight: 32)
        .accessibilityElement(children: .combine).accessibilityLabel(activity.summary)
    }
}

/// A dim band sweeps across the live activity line, then rests; same cycle on Android and Web.
struct ActivityShimmer: ViewModifier {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.primaryPageActive) private var pageActive
    @Environment(\.scenePhase) private var phase

    func body(content: Content) -> some View {
        if reduceMotion { content } else {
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
    init(steps: [StreamStep], fallback: String = "Thinking…") {
        let current = steps.last(where: { $0.status == "in_progress" }) ?? steps.last
        let label = current?.activitySummary ?? ""
        summary = label.isEmpty ? fallback : label
        kind = current?.kind ?? "reasoning"
    }
}

/// The user's voice message while its transcript is being finalized.
struct TranscribingBubble: View {
    var body: some View {
        HStack {
            Spacer(minLength: 55)
            ImpoLoadingMark(size: 24)
            .padding(.horizontal, 16).padding(.vertical, 15)
            .background(InstantStyle.peach, in: RoundedRectangle(cornerRadius: 16))
            .overlay(RoundedRectangle(cornerRadius: 16).strokeBorder(InstantStyle.border.opacity(0.8), lineWidth: 0.7))
        }
        .frame(maxWidth: .infinity, alignment: .trailing)
        .accessibilityElement().accessibilityLabel("Transcribing your message")
        .accessibilityIdentifier("chat.voice.transcribing")
    }
}

/// What Main Chat draws: the conversation (with what is stored on this iPhone), the loading state while a live
/// conversation with nothing to show is read, or the opening of an empty chat (contracts/main-chat-opening.md). A switch
/// shows the space's stored conversation, else the loading state, in the same step (contracts/family-everyday.md).
enum MainChatState: Equatable {
    case connecting, loading, opening, chat
    static func of(live: Bool, scopeKnown: Bool, hasMessages: Bool, hasOlder: Bool, loadingHistory: Bool, readEmpty: Bool = false) -> MainChatState {
        if live, !hasMessages, !scopeKnown || (loadingHistory && !readEmpty) { return scopeKnown ? .loading : .connecting }
        return !hasMessages && !hasOlder ? .opening : .chat
    }
}

extension OutgoingDelivery {
    var hashValueForRow: Int { "\(phase.rawValue)/\(attempt)/\(failureCode ?? "")".hashValue }
}
struct OutgoingDeliveryLine: View {
    let delivery: OutgoingDelivery
    let retry: () -> Void
    var body: some View {
        if delivery.presentation == .line {
            HStack(spacing: 8) {
                Text(delivery.failureCode == "empty_transcript" ? "No speech detected." : "Couldn't confirm this message.").font(AppFont.meta)
                if delivery.canRetry {
                    Button("Retry message", action: retry).font(AppFont.meta.weight(.semibold)).frame(minHeight: 44)
                }
            }.foregroundStyle(InstantStyle.muted).frame(maxWidth: .infinity, alignment: .trailing)
                .accessibilityElement(children: .contain)
        }
    }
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
