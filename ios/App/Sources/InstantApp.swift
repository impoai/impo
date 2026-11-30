import SwiftUI
import ClerkKit
import InstantClient
import ResponseText

@main
struct InstantApp: App {
    @UIApplicationDelegateAdaptor(ListeningAppDelegate.self) private var delegate
    @AppStorage("impo.appearance") private var appearance = ImpoAppearance.system
    @State private var model: AppModel
    @State private var tasks: ConversationsModel
    @State private var gadgets: GadgetsModel
    @State private var listening: ListeningModel
    @State private var legacyRewind = ListeningModel(uploadsOnly: true)
    @State private var watch: WatchBridge
    @State private var today: TodayModel
    @State private var memories: MemoriesModel
    @State private var permissions = ClientPermissions.make()
    @State private var push = PushNotifications.shared
    @State private var quickActions = RewindQuickActionInbox.shared
    @State private var listeningReady: String?
    @State private var photos = MyPhotosIndex.shared
    /// Where this iPhone is, for the person's Family (contracts/family-everyday.md, Map).
    @State private var familyLocation = FamilyLocationReporter()
    @Environment(\.scenePhase) private var scenePhase

    init() {
        #if targetEnvironment(macCatalyst)
        if ProcessInfo.processInfo.arguments.contains("--check-catalyst-keychain") {
            exit(ClerkConfig.checkKeychain() ? EXIT_SUCCESS : EXIT_FAILURE)
        }
        #endif
        #if targetEnvironment(macCatalyst)
        CrashReporting.start()
        #endif
        MarkdownMenuIcons.imageProvider = { ImpoIcon.image(named: $0) }
        PushNotifications.shared.start()
        #if !targetEnvironment(macCatalyst)
        CrashReporting.start()
        #endif
        MobileTelemetry.shared.start()
        // Photo Recap's background index update: one launch handler per process, before launch ends.
        MyPhotosIndex.registerBackgroundTasks()
        UsageAnalytics.shared.start()
        if ClerkConfig.isConfigured {
            #if targetEnvironment(macCatalyst)
            Clerk.configure(publishableKey: ClerkConfig.publishableKey, options: .init(
                redirectConfig: .init(redirectUrl: "ai.impo://callback", callbackUrlScheme: "ai.impo")
            ))
            #else
            Clerk.configure(publishableKey: ClerkConfig.publishableKey)
            #endif
        }
        let model = AppModel(), listening = ListeningModel(), watch = WatchBridge()
        model.observeAIConsent()
        model.observeOwnerAvailability()
        model.readState.sessionRead = { session in Task { await PushNotifications.shared.alerts.clear(session: session) } }
        model.readState.refreshed = { sessions in Task { await PushNotifications.shared.alerts.clearRead(sessions) } }
        _model = State(initialValue: model)
        _listening = State(initialValue: listening)
        _watch = State(initialValue: watch)
        // The owner's lists follow a switch in the same change (`AppModel.followOwner`); the scope task below only
        // hands them the client afterwards.
        let tasks = ConversationsModel(), gadgets = GadgetsModel(), today = TodayModel(), memories = MemoriesModel()
        _tasks = State(initialValue: tasks); _gadgets = State(initialValue: gadgets)
        _today = State(initialValue: today); _memories = State(initialValue: memories)
        model.followOwner(tasks: tasks, gadgets: gadgets, today: today, memories: memories)
        // WatchConnectivity may launch the phone in the background without mounting
        // a SwiftUI scene. Install the receiver and restore authentication at launch.
        watch.attach(listening, model: model)
        Task {
            await model.recoverAccountDeletion(listening: listening)
            if model.savedDeletion != nil { model.showDeletionReceipt = true }
            await model.syncRealAuthFromClerkSession()
            ListeningDiagnostics.shared.record("auth.launch_route", ["route": model.requiresAccountSession ? "account" : "local",
                "reason": model.usesRealAuth ? "clerk" : "fixture", "status": ClerkConfig.isConfigured ? Clerk.shared.session.map { "\($0.status)" } ?? "none" : "none"])
            if let index = ProcessInfo.processInfo.arguments.firstIndex(of: "--sign-in-ticket"),
               ProcessInfo.processInfo.arguments.indices.contains(index + 1) {
                await model.signIn(launchTicket: ProcessInfo.processInfo.arguments[index + 1])
            }
            watch.authenticationRestored()
        }
    }
    @ViewBuilder private var appContent: some View {
        if model.requiresAccountSession {
            switch model.accountAccess.phase {
            case .ready, .loading where model.isOnboarded, .restoring where model.isOnboarded: signedInMain
            // A person who joined a Family and never set up Impo for themselves goes straight to the Family.
            // Also at a cold start, from the kept state, before the profile answers (`AppModel.familyShown`).
            case .needsSetup where model.useLiveBackend && model.familyShown: signedInMain
            // A Family that turned out unavailable at a cold start says so over setup.
            case .signedOut, .needsSetup: OnboardingView().familyNoticeAlert(model)
            case .loading, .restoring, .failed:
                AccountAccessView(phase: model.accountAccess.phase,
                                  retry: { await model.syncRealAuthFromClerkSession(retry: true) },
                                  signOut: { try await model.signOut() })
            }
        } else if model.isOnboarded || model.familyOnly { signedInMain } else { OnboardingView().familyNoticeAlert(model) }
    }

    /// An account that has not agreed to AI processing sees the disclosure, then the AI-off screen, in place of the app.
    @ViewBuilder private var signedInMain: some View {
        if model.showPersonalSetup || (model.familyOnly && !model.isFamilyContext) {
            consentedMain
        } else if model.useLiveBackend, model.aiConsent == false {
            AIConsentGate()
        } else {
            consentedMain
        }
    }

    /// The same app for Personal and the Family (contracts/family-everyday.md, One app, one owner at a time). Someone
    /// with only a Family waits for it here, or sets up their own Impo; with no Family either, they set up.
    @ViewBuilder private var consentedMain: some View {
        if model.showPersonalSetup {
            OnboardingView().environment(\.closeSetup, CloseSetupAction { model.closePersonalSetup() })
        } else if model.familyOnly && !model.isFamilyContext {
            // None to enter (no Family, or only ones that refused this launch): setup, with the notice.
            if model.family.loaded && model.familyOnlyOwner == nil { OnboardingView().familyNoticeAlert(model) }
            else { FamilyLoadingView() }
        } else {
            MainView().sheet(isPresented: Binding(get: { model.shouldPromptForPhone }, set: { if !$0 { model.phonePromptClosed = true } })) {
                AddPhoneView(origin: .prompt) { model.phonePromptClosed = true }
                    .environment(model)
            }
        }
    }

    private var accountContent: some View {
        Group {
            #if DEBUG
            if ProcessInfo.processInfo.arguments.contains("--photo-recap-fixture") { PhotoRecapFixture() }
            else if ProcessInfo.processInfo.arguments.contains("--account-access-fixture") { AccountAccessFixture() }
            else if ProcessInfo.processInfo.arguments.contains("--shopping-fixture") { ShoppingFixture() }
            else if ProcessInfo.processInfo.arguments.contains("--appearance-fixture") { AppearanceFixture() }
            else if ProcessInfo.processInfo.arguments.contains("--manus-style-fixture") { ManusStyleFixture() }
            else if ProcessInfo.processInfo.arguments.contains("--generated-ui-fixture") { GeneratedUIFixture() }
            else if ProcessInfo.processInfo.arguments.contains("--browser-probe") { BrowserProbeFixture() }
            else if ProcessInfo.processInfo.arguments.contains("--client-actions-fixture") { ClientActionsFixture() }
            else if ProcessInfo.processInfo.arguments.contains("--device-recovery-fixture") { DeviceRecoveryFixture() }
            else if ProcessInfo.processInfo.arguments.contains("--conversation-unread-fixture") { ConversationUnreadFixture() }
            else if ProcessInfo.processInfo.arguments.contains("--response-render-fixture") { ResponseRenderingFixture() }
            else if ProcessInfo.processInfo.arguments.contains("--account-deletion-fixture") { DeleteAccountView() }
            else if ProcessInfo.processInfo.arguments.contains("--profile-links-fixture") { ProfileLinksFixture() }
            else if ProcessInfo.processInfo.arguments.contains("--custom-instructions-fixture") { CustomInstructionsView() }
            else if ProcessInfo.processInfo.arguments.contains("--saved-logins-fixture") { SavedLoginsView() }
            else if ProcessInfo.processInfo.arguments.contains("--ai-consent-fixture") { AIConsentGate() }
            else if ProcessInfo.processInfo.arguments.contains("--invite-code-fixture") {
                // The code card can't be reached without making a real invite; this shows it for hand checks.
                InviteCodeCard(code: InviteCode(value: "ABCD-EF23", expiresAt: "2026-11-30T10:00:00Z"), from: "Lin", family: "The Lins")
                    .padding(AppLayout.pageInset).frame(maxHeight: .infinity, alignment: .top).background(InstantStyle.paper)
            }
            else if ProcessInfo.processInfo.arguments.contains("--ai-data-sharing-fixture") { AIDataSharingView() }
            else if ProcessInfo.processInfo.arguments.contains("--gadgets-fixture") { GadgetsView(isTab: true).background(InstantBackground()) }
            else if ProcessInfo.processInfo.arguments.contains("--family-map-fixture") {
                // The Location tab needs a Family with members who reported; this shows it with fixed points and
                // trails for hand checks.
                FamilyMapView(fixture: FamilyMapFixture.sample())
            }
            else { appContent }
            #else
            appContent
            #endif
        }
        .background(PerformanceOverlay(active: model.debugMode && model.performanceOverlay))
        // Account-wide data every screen relies on (contracts/sync.md, Resources); screens register the rest.
        .syncs([SyncResource.tasks]) { await tasks.refresh(using: model) }
        .syncs([SyncResource.todaySettings]) { await today.loadSettings() }
        .syncs([SyncResource.notificationSettings]) { await push.refresh() }
        // The sidebar's Connections mark follows every connection change, not only the open page.
        .syncs([SyncResource.connectors]) { model.refreshConnectors() }
        // The Family, its members, invites and the context list (contracts/family.md, Sync).
        .syncs([SyncResource.family, SyncResource.familyInvites]) { await model.family.refresh(using: model) }
        // Again at each switch for a super admin in several Families: the page, its people and the switch's faces
        // are the active Family's. With one Family they are the same in every space.
        .task(id: "\(model.accountScope ?? "offline")|\(model.familyEnabled)|\(model.family.familyContexts.count > 1 ? model.activeOwnerID ?? "personal" : "")") {
            await model.family.refresh(using: model)
        }
        .task(id: "\(model.accountScope ?? "")|\(model.familyEnabled)|\(model.family.family?.id ?? "")|\(model.family.family?.sharesLocation == true)|\(scenePhase == .active && model.familyHomeOnScreen)") {
            let familyID = model.familyEnabled && model.family.family?.sharesLocation == true ? model.family.family?.id : nil
            familyLocation.use(scenePhase == .active && model.familyHomeOnScreen && familyID != nil ? model.accountClient() : nil,
                               key: familyID.map { "\(model.accountScope ?? "")|\($0)" })
        }
        .task(id: "\(model.accountScope ?? "")|\(model.familyEnabled)|\(model.activeOwnerID ?? "")|\(model.family.family?.id ?? "")|\(model.family.family?.sharesLocation == true)|\(scenePhase == .active)") {
            let family = model.family.family
            let openID = scenePhase == .active && model.familyEnabled && family?.sharesLocation == true
                && family?.id.lowercased() == model.activeOwnerID?.lowercased() ? family?.id : nil
            familyLocation.checkIn(openID == nil ? nil : model.accountClient(), key: openID.map { "\(model.accountScope ?? "")|\($0)" })
        }
        // A member who shares their photos keeps the Family's copy current while Impo is open: chosen photos upload,
        // a range follows the library.
        .task(id: "\(model.accountScope ?? "")|\(model.familyEnabled)|\(model.family.family?.id ?? "")|\(model.family.family?.photoSharing.rawValue ?? "off")|\(scenePhase == .active)") {
            let familyID = model.familyEnabled && (model.family.family?.photoSharing ?? .off) != .off ? model.family.family?.id : nil
            model.family.library.use(scenePhase == .active && familyID != nil ? model.accountClient() : nil, familyID: familyID,
                                     key: familyID.map { FamilyLibrarySharer.key(account: model.accountScope, family: $0) })
        }
        // Someone with only a Family is always in it; the space saved on this iPhone opens otherwise.
        .onChange(of: "\(model.familyOnly)|\(model.familyOnlyOwner ?? "-")|\(model.activeOwnerID ?? "-")|\(model.showPersonalSetup)", initial: true) { _, _ in
            model.enterFamilyIfOnly()
        }
        .onChange(of: model.personalSetUp) { _, done in if done { model.personalSetupFinished() } }
        // Joining with a code, over whatever shows below; a join that waited for sign-in resumes after it.
        .fullScreenCover(item: Binding(get: { model.familyJoin }, set: { model.familyJoin = $0 })) { flow in
            FamilyJoinView(flow: flow).environment(model).environment(listening).environment(permissions)
        }
        .onChange(of: model.joinSignedIn) { _, signedIn in
            guard signedIn, let pending = model.pendingJoin else { return }
            model.pendingJoin = nil
            pending.resumeAfterSignIn()
            model.familyJoin = pending
        }
        .environment(model)
        .environment(tasks)
        .environment(gadgets)
        .environment(listening)
        .environment(today)
        .environment(memories)
        .environment(permissions)
        .environment(photos)
    }

    private var windowContent: some View {
        accountContent
        .onAppear { MobileTelemetry.shared.finishStartup() }
        // An App Store installation offers a newer App Store release once per cold launch (contracts/app-releases.md).
        .modifier(AppUpdatePrompt())
        .task(id: model.accountSessionSnapshot) {
            await model.syncRealAuthFromClerkSession()
        }
        // Photo Recap follows the signed-in account, whatever the context (contracts/photo-intelligence.md).
        .task(id: "\(model.accountScope ?? "")|\(scenePhase == .active)") {
            photos.use(model.photosAccount)
            model.photoLife.use(model.photosAccount)
            if scenePhase == .active {
                await photos.continueIfNeeded()
                // A withdrawal or an upload that waited for a connection goes out; the server's view is read again.
                model.photoLife.refresh(); model.photoLife.indexChanged(.foreground)
                // Last: a profile read that hangs on a bad connection must not hold back the steps above.
                await model.recheckPhotoModels()
            }
        }
        // The profile follows the index wherever the person is in the app (contracts/photo-life.md, Incremental
        // rules): evidence goes out when a run ends and each time the indexed count doubled; without the index
        // or the access to Photos, what this iPhone contributed is withdrawn.
        .onChange(of: photos.batchCount) { _, _ in model.photoLife.indexChanged(.batch) }
        .onChange(of: PhotoLifeProgress(photos.state)) { _, progress in
            switch progress {
            case .paused, .unfinished, .upToDate: model.photoLife.indexChanged(.runEnded)
            case .needsAccess: model.photoLife.indexUnavailable()
            default: break
            }
        }
        .onChange(of: photos.libraryVersion) { _, _ in model.photoLife.indexChanged(.library) }
        // Push installations belong to the person, whatever the context (contracts/family.md).
        .task(id: model.accountScope) {
            push.configure(scope: model.accountScope, client: model.accountClient())
            push.setForeground(scenePhase == .active)
        }
        .task(id: "\(model.listeningScope ?? "offline")|\(scenePhase == .active)|\(push.presenceDevice ?? "")") {
            guard scenePhase == .active, let scope = model.listeningScope, let client = model.listeningClient() else { return }
            await model.sync.run(scope: scope, client: client, device: push.presenceDevice)
        }
        .background(SessionPresenceHost(model: model, push: push))
        .task(id: model.listeningScope) { await gadgets.refresh(using: model); routePush() }
        #if DEBUG
        .task {
            if ProcessInfo.processInfo.arguments.contains("--watch-notification-test") {
                await WatchBridge.scheduleNotificationTest()
            }
        }
        #endif
        .onChange(of: scenePhase) { _, phase in if phase == .active { watch.phoneBecameActive() } }
        .onChange(of: model.debugMode) { _, _ in watch.phoneBecameActive() }
        .task(id: model.debugMode) {
            await listening.sessions.setUsage(model.debugMode)
            await listening.notes.setUsage(model.debugMode)
        }
        .onChange(of: model.aiConsent) { _, _ in watch.phoneBecameActive() }
        .onChange(of: push.pendingRoute) { _, _ in routePush() }
        .onChange(of: quickActions.pendingType) { _, _ in routeQuickAction() }
        .onChange(of: model.isOnboarded && model.listeningScope != nil && model.rewindAvailable, initial: true) { _, available in
            listening.quickActionAvailable = available
            routeQuickAction()
        }
        .onChange(of: model.family.contextsLoaded) { _, _ in routePush() }
        .onChange(of: push.received) { _, _ in Task { await model.readState.refresh() } }
        .task(id: "\(model.listeningScope ?? "offline")|\(model.isOnboarded)") {
            permissions.configure(scope: model.listeningScope)
            tasks.configure(scope: model.listeningScope)
            gadgets.configure(scope: model.listeningScope)
            model.region.configure(scope: model.listeningScope, client: model.listeningClient())
            today.configure(scope: model.listeningScope, client: model.listeningClient())
            model.configureReadState()
            memories.configure(scope: model.listeningScope, client: model.listeningClient())
            routePush()
            // Read state, Today settings, notification settings and the rest come with the stream's first `version`.
            // The device city is written only over a known profile, so a chosen city is never replaced.
            if model.isOnboarded, await model.refreshProfile() { await permissions.activate(context: model) }
        }
        .onChange(of: scenePhase) { _, phase in
            push.setForeground(phase == .active)
            if phase != .active { model.readState.suspend() }
            if phase == .active { Task {
                // What changed in the background arrives with the stream's first `version` event.
                routePush(); listening.flushSessionEnds(); legacyRewind.flushSessionEnds()
                await model.syncRealAuthFromClerkSession(retry: true)
                await permissions.refreshStatus()
                if model.isOnboarded, model.profileLoaded { await permissions.activate(context: model) }
            } }
        }
        .onChange(of: model.isPro, initial: true) { _, pro in listening.isPro = pro }
        .task { ProStore.shared.startObserving(model: model) }
        .task(id: model.listeningAuthorizationID) { await syncListening() }
        .task(id: model.legacyRewindAuthorizationID) { await syncLegacyRewind() }
        .font(AppFont.body)
        .foregroundStyle(InstantStyle.ink)
        .tint(InstantStyle.ink)
        .preferredColorScheme(appearance.colorScheme)
        .progressViewStyle(ImpoProgressStyle())
        .sheet(isPresented: $model.showDeletionReceipt) { AccountDeletionReceiptView().environment(model).environment(listening) }
        .onOpenURL(perform: openURL)
    }

    var body: some Scene {
        WindowGroup { windowContent }
        #if targetEnvironment(macCatalyst)
        .defaultSize(width: 1080, height: 780)
        .commands {
            CommandGroup(after: .appInfo) {
                Button("Settings…") { NotificationCenter.default.post(name: .showImpoSettings, object: nil) }
                    .keyboardShortcut(",", modifiers: .command)
                    .disabled(!model.isOnboarded && !model.familyOnly)
            }
        }
        #endif
    }

    private func syncListening() async {
        model.configurePersonalRewind(listening)
        listeningReady = model.listeningAuthorizationID
        routeQuickAction()
        watch.phoneBecameActive()
        await model.refreshPlan()
        #if DEBUG
        if ProcessInfo.processInfo.arguments.contains("--preview-listening-activity") {
            listening.previewListeningActivity()
            if ProcessInfo.processInfo.arguments.contains("--preview-listening-paused") { listening.audioInterrupted() }
        }
        #endif
        while !Task.isCancelled {
            watch.retryQuestions()
            await listening.sync(force: false)
            try? await Task.sleep(for: .seconds(15))
        }
    }

    private func syncLegacyRewind() async {
        let model = model
        let authorizationID = model.legacyRewindAuthorizationID
        legacyRewind.configure(scope: authorizationID == nil ? nil : model.listeningScope,
            client: authorizationID == nil ? nil : model.listeningClient(), authorizationID: authorizationID,
            isCurrent: { [weak model] in authorizationID != nil && model?.legacyRewindAuthorizationID == authorizationID })
        guard authorizationID != nil else { return }
        while !Task.isCancelled {
            await legacyRewind.sync(force: false)
            try? await Task.sleep(for: .seconds(15))
        }
    }

    private func openURL(_ url: URL) {
        // A Family invite link (https://impo.ai/join/…, or the page's ai.impo://join?code=…) opens the join screen.
        if let code = FamilyEverydayRules.inviteCode(in: url) { model.openInvite(code: code) }
        guard url.scheme == "ai.impo" else { return }
        switch url.host {
        // Share to Impo: Main Chat delivers the inbox when the app becomes active (MainView.deliverShares).
        case "share": model.selectedTab = 0
        case "listening":
            model.selectedTab = 3
            model.transcriptNavigationID = UUID()
        default: break
        }
    }

    private func routeQuickAction() {
        guard let pending = quickActions.pending, pending.action == .stop || listening.quickActionAvailable,
              let ready = listeningReady, ready == model.listeningAuthorizationID,
              let action = quickActions.take() else { return }
        switch action {
        case .start:
            guard listening.quickActionAvailable, model.rewindAvailable, !listening.isListening, !listening.isStarting else { return }
            model.selectedTab = 3
            if listening.canRecord { listening.start(length: RewindQuickAction.length) } else { listening.toggle() }
        case .stop:
            guard listening.isListening || listening.isStarting else { return }
            if model.rewindAvailable { model.selectedTab = 3 }
            listening.stop()
        }
    }

    private func routePush() {
        guard model.isOnboarded || model.familyOnly, model.listeningScope != nil, let route = push.pendingRoute,
              route.isCurrent(registration: push.registrationId) else { return }
        // Someone with only a Family has no Personal space to open: an alert of theirs (an invite) opens Family
        // settings when it is a Family alert, and nothing otherwise; it waits while the app puts them into their Family.
        // Out of every Family because each one listed refused this launch, the app does not put them back, but a tap on
        // an alert still opens its Family: the routing below switches to it (contracts/family.md, Active context).
        if model.familyOnly, model.isFamilyContext || model.familyOnlyOwner != nil {
            guard model.isFamilyContext else { return }
            if route.category == .family { push.pendingRoute = nil; tasks.route = nil; model.openFamily = true; return }
            if route.ownerId?.lowercased() != model.activeOwnerID?.lowercased() { push.pendingRoute = nil; return }
        }
        // An alert of another context switches to it first, if it is still listed; the scope change routes again.
        switch model.family.contextForPush(route, app: model) {
        case .current: break
        case .waiting: return
        case .switchTo(let owner): model.switchContext(to: owner); return
        case .unavailable: push.pendingRoute = nil; return
        }
        switch route.category {
        case .chat: tasks.route = nil; model.selectedTab = 0
        case .tasks, .scheduledTasks:
            tasks.configure(scope: model.listeningScope)
            if let gadget = gadgets.gadgets.first(where: { $0.conversation?.taskId == route.targetId }) {
                tasks.route = nil; gadgets.selectedID = gadget.id; model.selectedTab = 2
            } else { model.selectedTab = 0; tasks.route = .detail(route.targetId) }
        case .brief: model.selectedTab = 1; model.notificationBriefID = route.targetId
        case .reminders: tasks.route = nil; model.selectedTab = 0; model.notificationScheduleID = route.targetId
        // A sharing alert opens the gadget when it is in the list (someone joined it), else Gadgets with its invites.
        case .gadgets:
            tasks.route = nil
            gadgets.selectedID = gadgets.gadgets.contains { $0.id == route.targetId } ? route.targetId : nil
            model.selectedTab = 2
        case .family: tasks.route = nil; model.openFamily = true
        }
        push.pendingRoute = nil
    }
}

#if targetEnvironment(macCatalyst)
extension Notification.Name {
    static let showImpoSettings = Self("ai.impo.showSettings")
}
#endif
