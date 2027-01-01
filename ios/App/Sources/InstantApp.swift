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
    @State private var linkNeedsUpdate = false
    @Environment(\.scenePhase) private var scenePhase

    init() {
        #if DEBUG
        if ProcessInfo.processInfo.arguments.contains("--reset-group-agent-intro") {
            UserDefaults.standard.removeObject(forKey: GroupAgentIntroVisit.seenKey)
        }
        if ProcessInfo.processInfo.arguments.contains("--reset-boost-intro") {
            BoostIntro.reset()
        }
        #endif
        #if targetEnvironment(macCatalyst)
        if ProcessInfo.processInfo.arguments.contains("--check-catalyst-keychain") {
            exit(ClerkConfig.checkKeychain() ? EXIT_SUCCESS : EXIT_FAILURE)
        }
        #endif
        #if targetEnvironment(macCatalyst)
        CrashReporting.start()
        #endif
        MarkdownMenuIcons.imageProvider = { ImpoIcon.menuImage(named: $0) }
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
        model.finishLocalSignOut()
        InstantNetworkMeter.shared.setEnabled(model.debugMode)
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
        PushNotifications.shared.syncMessages = { [weak model] in
            guard let model else { return false }
            if model.accountClient() == nil { await model.syncRealAuthFromClerkSession(retry: true) }
            let version = model.mainChatSync.version
            await model.syncAccountMessages(followUpIfRunning: true)?.value
            return model.mainChatSync.version != version
        }
        Task {
            await model.recoverAccountDeletion(listening: listening)
            await model.syncRealAuthFromClerkSession(retry: true)
            ListeningDiagnostics.shared.record("auth.launch_route", ["route": model.requiresAccountSession ? "account" : "local",
                "reason": model.usesRealAuth ? "clerk" : "fixture", "status": ClerkConfig.isConfigured ? Clerk.shared.session.map { "\($0.status)" } ?? "none" : "none"])
            #if DEBUG
            if let index = ProcessInfo.processInfo.arguments.firstIndex(of: "--sign-in-ticket"),
               ProcessInfo.processInfo.arguments.indices.contains(index + 1) {
                await model.signIn(launchTicket: ProcessInfo.processInfo.arguments[index + 1])
            }
            #endif
            watch.authenticationRestored()
        }
    }
    @ViewBuilder private var appContent: some View {
        if model.joinSignedIn, model.needsAccountName, model.familyJoin == nil, model.pendingJoin == nil {
            RequiredAccountNameView().id(model.listeningAuthorizationID)
        } else if model.requiresAccountSession {
            let phase = model.accountAccess.phase
            let keptApp = model.accountAccess.isRecovering && (model.isOnboarded || model.opensKeptFamily)
            if model.hasKeptAccountSession && (phase == .ready || keptApp || (phase == .needsSetup && model.familyShown)) {
                signedInMain
            } else if phase == .signedOut || phase == .needsSetup {
                OnboardingView().familyNoticeAlert(model)
            } else {
                AccountAccessView(phase: phase,
                                  retry: { await model.syncRealAuthFromClerkSession(retry: true) },
                                  signOut: model.signOut)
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
                .swipeBack { model.closePersonalSetup() }
        } else if model.familyOnly && !model.isFamilyContext {
            // None to enter (no Family, or only ones that refused this launch): setup, with the notice.
            if model.needsPersonalSetupWithoutGroup { OnboardingView().familyNoticeAlert(model) }
            else { FamilyLoadingView() }
        } else {
            MainView()
                .task(id: scenePhase) { if scenePhase == .active { model.appReview.used() } }
                .onReceive(NotificationCenter.default.publisher(for: .NSCalendarDayChanged)) { _ in
                    if scenePhase == .active { model.appReview.used() }
                }
                .sheet(isPresented: Binding(get: { model.shouldPromptForPhone }, set: { if !$0 { model.phonePromptClosed = true } })) {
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
                if let card = InviteCodeCard(code: GroupCode(value: "ABCD-EF23", link: "https://impo.ai/join/ABCD-EF23",
                                                            expiresAt: "2026-12-10T10:00:00Z"), family: "The Lins") {
                    card.padding(AppLayout.pageInset).frame(maxHeight: .infinity, alignment: .top).background(InstantStyle.paper)
                }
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
        .syncs([SyncResource.tasks]) {
            if !model.sync.hasApplied(SyncResource.tasks, through: model.sync.version) { await tasks.refresh(using: model) }
        }
        .syncs([SyncResource.todaySettings]) { await today.loadSettings() }
        .syncs([SyncResource.family]) {
            if model.isFamilyContext, !model.sync.hasApplied(SyncResource.family, through: model.sync.version) {
                await model.family.refreshGroup(using: model, automatic: true, fromNotice: true)
            }
        }
        .task(id: "\(ownerNetworkScope)|\(model.familyEnabled)") {
            model.sync.configure(scope: model.listeningScope)
            if model.isFamilyContext { await model.family.refreshGroup(using: model, automatic: true) }
        }
        .task(id: "\(model.listeningAuthorizationID ?? "")|\(model.familyEnabled)|\(scenePhase == .active)") {
            guard model.familyEnabled else { model.family.reset(); return }
            if scenePhase == .active { await model.family.refreshAccount(using: model) }
        }
        .task(id: "\(model.accountScope ?? "")|\(model.familyEnabled)|\(model.activeOwnerID ?? "")|\(model.family.family?.id ?? "")|\(model.family.family?.sharesLocation == true)|\(model.groupWorkAccess.allowsWork)|\(scenePhase == .active)|\(model.familyHomeOnScreen)|\(model.needsAccountName)") {
            let group = model.family.openFamily(model.activeOwnerID)
            let groupID = scenePhase == .active && model.familyEnabled && !model.needsAccountName && model.groupWorkAccess.allowsWork && group?.sharesLocation == true ? group?.id : nil
            let client = groupID.flatMap { model.accountClient()?.owner($0) }
            let key = groupID.map { "\(model.accountScope ?? "")|\($0)" }
            model.family.locationReporter.use(model.familyHomeOnScreen ? client : nil, key: key)
            model.family.locationReporter.checkIn(client, key: key)
        }
        // A member who shares their photos keeps the Family's copy current while Impo is open: chosen photos upload,
        // a range follows the library.
        .task(id: "\(model.accountScope ?? "")|\(model.familyEnabled)|\(model.family.family?.id ?? "")|\(model.family.family?.photoSharing.rawValue ?? "off")|\(model.family.workAccess(for: model.family.family?.id).allowsWork)|\(scenePhase == .active)") {
            let group = model.family.family
            let familyID = model.familyEnabled && (group?.photoSharing ?? .off) != .off && model.family.workAccess(for: group?.id).allowsWork ? group?.id : nil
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
        .modifier(CopiedInviteLookout(model: model))
        .environment(model)
        .environment(tasks)
        .environment(gadgets)
        .environment(listening)
        .environment(today)
        .environment(memories)
        .environment(permissions)
        .environment(photos)
    }

    private var ownerNetworkScope: String {
        "\(model.listeningScope ?? "offline")|\(model.listeningAuthorizationID ?? "")"
    }

    private var sessionContent: some View {
        accountContent
        .onAppear { MobileTelemetry.shared.finishStartup() }
        #if targetEnvironment(macCatalyst)
        .modifier(MacWindowContent())
        #else
        .modifier(AppUpdatePrompt())
        #endif
        .task(id: model.accountSessionSnapshot) {
            await model.syncRealAuthFromClerkSession()
        }
        .task(id: model.restoredSignedOutSessions) {
            OfflineSignOut.shared.retryRestoredSessions(model.restoredSignedOutSessions)
        }
        .onChange(of: listening.networkPathAvailable) { _, available in
            if available == false { model.mainChatSync.noteOffline() }
        }
        .onChange(of: listening.networkPathAvailable, initial: true) { _, available in
            model.networkChanged(available: available != false)
        }
        .task(id: [listening.networkAvailable, OfflineSignOut.shared.hasPendingWork, scenePhase == .active]) {
            guard listening.networkAvailable else { return }
            var backoff = SyncBackoff()
            while !Task.isCancelled, OfflineSignOut.shared.hasPendingWork {
                await OfflineSignOut.shared.flush()
                guard OfflineSignOut.shared.hasPendingWork else { return }
                do { try await Task.sleep(for: .seconds(backoff.next())) } catch { return }
            }
        }
        .task(id: [scenePhase == .active, model.accountAccess.phase == .reconnecting, listening.networkAvailable]) {
            guard scenePhase == .active else { return }
            var backoff = SyncBackoff()
            while !Task.isCancelled, model.accountAccess.phase == .reconnecting {
                await model.syncRealAuthFromClerkSession(retry: true)
                guard model.accountAccess.phase == .reconnecting else { return }
                do { try await Task.sleep(for: .seconds(backoff.next())) }
                catch { return }
            }
        }
        .task(id: "\(model.listeningAuthorizationID ?? "")|\(scenePhase == .active)|\(model.sync.connected)") {
            if scenePhase == .active { model.resumeDriveWriting() } else { model.driveWriting.flush() }
        }
        // Photo Recap follows the signed-in account, whatever the context (contracts/photo-intelligence.md).
        .task(id: "\(model.listeningAuthorizationID ?? "")|\(scenePhase == .active)") {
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
        .onChange(of: PhotoLifeProgress(photos.state, device: PhotoRecapPresentation.currentDevice)) { _, progress in
            switch progress {
            case .paused, .unfinished, .upToDate: model.photoLife.indexChanged(.runEnded)
            case .needsAccess: model.photoLife.indexUnavailable()
            default: break
            }
        }
        .onChange(of: photos.libraryVersion) { _, _ in model.photoLife.indexChanged(.library) }
        // Push installations belong to the person, whatever the context (contracts/family.md).
        .task(id: "\(model.listeningAuthorizationID ?? "")|\(scenePhase == .active)") {
            push.configure(scope: model.accountScope, client: model.accountClient())
            guard scenePhase == .active, let scope = model.accountScope, let client = model.accountClient() else { return }
            model.syncAccountMessages()
            model.startDeviceConnection()
            model.sync.configure(scope: model.listeningScope)
            await model.sync.runAccount(scope: scope, client: client, device: push.presenceDevice)
        }
        .task(id: "\(ownerNetworkScope)|\(scenePhase == .active)") {
            guard scenePhase == .active, model.isFamilyContext,
                  let scope = model.listeningScope, let client = model.listeningClient() else { return }
            await model.sync.runGroup(scope: scope, client: client)
        }
    }

    private var windowContent: some View {
        sessionContent
        .background(SessionPresenceHost(model: model, push: push))
        .task(id: ownerNetworkScope) {
            gadgets.configure(scope: model.listeningScope)
            if model.isFamilyContext { await gadgets.refresh(using: model, automatic: true) }
            routePush()
        }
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
        .onChange(of: model.aiConsent) { _, allowed in
            if allowed == false {
                listening.local.automatic.disable()
                listening.local.withdrawSummaries()
            }
            if allowed == true { listening.local.automatic.refresh() }
            if allowed == true { listening.local.sync() }
            watch.phoneBecameActive()
        }
        .onChange(of: model.rewindAvailable && !model.familyOnly) { _, _ in listening.local.automatic.contextChanged() }
        .onChange(of: listening.local.automatic.captureGrant) { _, _ in watch.phoneBecameActive() }
        .onChange(of: push.pendingRoute) { _, _ in routePush() }
        .onChange(of: quickActions.pendingType) { _, _ in routeQuickAction() }
        .onChange(of: model.isOnboarded && model.listeningScope != nil && model.rewindAvailable, initial: true) { _, available in
            listening.quickActionAvailable = available
            routeQuickAction()
        }
        .onChange(of: [model.family.contextsLoaded, model.familyGateRead, model.familyEnabled]) { _, _ in routePush() }
        .onChange(of: push.received) { _, _ in
            model.syncAccountMessages(followUpIfRunning: true)
            Task { await model.readState.refresh() }
        }
        .onChange(of: push.receivedFamily) { _, _ in Task { await model.family.refreshAccount(using: model, invalidated: true) } }
        .onChange(of: ReadAloudPlayer.shared.failedMessageID) { _, failed in
            if failed != nil, scenePhase == .active { model.appReview.showedError() }
        }
        .task(id: "\(ownerNetworkScope)|\(model.isOnboarded)") {
            permissions.configure(scope: model.listeningScope)
            tasks.configure(scope: model.listeningScope)
            gadgets.configure(scope: model.listeningScope)
            model.region.configure(scope: model.listeningScope, client: model.listeningClient())
            today.configure(scope: model.listeningScope, client: model.listeningClient())
            model.configureReadState()
            memories.configure(scope: model.listeningScope, client: model.listeningClient())
            routePush()
            if model.isOnboarded, model.profileLoaded { await permissions.activate(context: model) }
        }
        .task(id: model.listeningAuthorizationID ?? "") { model.connectHangProbe() }
        .task(id: "\(model.listeningAuthorizationID ?? "")|\(model.isOnboarded)") {
            if model.isOnboarded, await model.refreshAccountProfile(ifKept: true) { await permissions.activate(context: model) }
        }
        .onChange(of: scenePhase) { _, phase in
            push.setForeground(phase == .active)
            HangProbe.shared.setForeground(phase == .active)
            if phase != .active {
                ChatOpenMonitor.cancel()
                model.readState.suspend()
            }
            if phase == .active { Task {
                // What changed in the background arrives with the stream's first `version` event.
                routePush(); listening.flushSessionEnds(); legacyRewind.flushSessionEnds()
                await model.syncRealAuthFromClerkSession()
                await permissions.refreshStatus()
                if model.isOnboarded, model.profileLoaded { await permissions.activate(context: model) }
            } }
        }
        .onChange(of: model.personalRewindIsPro, initial: true) { _, pro in
            listening.isPro = pro
            watch.phoneBecameActive()
        }
        .task { ProStore.shared.startObserving(model: model) }
        .task(id: model.listeningAuthorizationID) { await syncListening() }
        .task(id: model.legacyRewindAuthorizationID) { await syncLegacyRewind() }
        .font(AppFont.body)
        .foregroundStyle(InstantStyle.ink)
        .tint(InstantStyle.ink)
        .preferredColorScheme(appearance.colorScheme)
        .progressViewStyle(ImpoProgressStyle())
        .sheet(item: $model.deletionNotice) { notice in
            AccountDeletionReceiptView(saved: notice).environment(model).environment(listening)
        }
        .alert("You may need to update Impo to open this link.", isPresented: $linkNeedsUpdate) {}
        .onOpenURL(perform: openURL)
    }

    private var windowWithWatchHandoff: some View {
        windowContent
            .onChange(of: push.registrationId) { _, _ in watch.phoneBecameActive() }
            .onContinueUserActivity(WatchMessageHandoff.activityType) { activity in
                if let message = WatchMessageHandoff(activity) { receiveWatchMessage(message) }
            }
            .onChange(of: push.watchMessage) { _, message in
                guard let message else { return }
                push.watchMessage = nil
                receiveWatchMessage(message)
            }
    }

    private func receiveWatchMessage(_ message: WatchMessageHandoff) {
        guard !model.familyOnly else { return }
        model.switchContext(to: nil)
        if let task = message.taskID {
            tasks.configure(scope: model.listeningScope)
            model.openGroupPage(tab: .tasks)
            tasks.route = .detail(task)
        } else {
            tasks.route = nil
            model.chatMessageRequest = message.messageID
            model.openGroupPage()
        }
    }

    var body: some Scene {
        WindowGroup { windowWithWatchHandoff }
        #if targetEnvironment(macCatalyst)
        .defaultSize(MacWindow.sceneSize(onScreen: MacWindow.defaultOnScreen))
        .commands { ImpoMacCommands(settingsAvailable: model.isOnboarded || model.familyOnly) }
        #endif
    }

    private func syncListening() async {
        model.configurePersonalRewind(listening)
        listening.isPro = model.personalRewindIsPro
        listeningReady = model.listeningAuthorizationID
        routeQuickAction()
        watch.phoneBecameActive()
        await ProStore.shared.syncEntitlements(model: model)
        #if DEBUG
        if ProcessInfo.processInfo.arguments.contains("--preview-listening-activity") {
            listening.previewListeningActivity()
            if ProcessInfo.processInfo.arguments.contains("--preview-listening-paused") { listening.audioInterrupted() }
        }
        #endif
        while !Task.isCancelled {
            watch.retryQuestions()
            try? await Task.sleep(for: .seconds(15))
        }
    }

    private func syncLegacyRewind() async {
        let model = model
        let authorizationID = model.legacyRewindAuthorizationID
        legacyRewind.configure(scope: authorizationID == nil ? nil : model.listeningScope,
            client: authorizationID == nil ? nil : model.listeningClient(), authorizationID: authorizationID,
            isCurrent: { [weak model] in authorizationID != nil && model?.legacyRewindAuthorizationID == authorizationID })
    }

    private func openURL(_ url: URL) {
        // A Family invite link (https://impo.ai/join/…, or the page's ai.impo://join?code=…) opens the join screen.
        if let code = FamilyEverydayRules.inviteCode(in: url) { model.openInvite(code: code) }
        guard url.scheme?.lowercased() == "ai.impo" else { return }
        switch url.host?.lowercased() {
        // Share to Impo: Main Chat delivers the inbox when the app becomes active (MainView.deliverShares).
        case "share": model.sharedInboxRequest = UUID()
        case "photos":
            tasks.route = nil
            model.openGroupPage(tab: .files, page: .photos)
        case "triggers":
            let id = url.pathComponents.dropFirst().first
            openTriggers(id: id)
        case "listening":
            guard !model.familyOnly else { return }
            tasks.route = nil
            model.switchContext(to: nil)
            model.openGroupPage(tab: .rewind)
            model.transcriptNavigationID = UUID()
        default:
            if ResponseDocument.needsUpdate(url.absoluteString) { linkNeedsUpdate = true }
        }
    }

    private func openTriggers(id: String?) {
        tasks.route = nil
        model.openGroupPage(tab: .tasks)
        model.notificationScheduleID = id
    }

    private func routeQuickAction() {
        guard let pending = quickActions.pending, pending.action == .stop || listening.quickActionAvailable,
              let ready = listeningReady, ready == model.listeningAuthorizationID,
              let action = quickActions.take() else { return }
        switch action {
        case .start:
            guard listening.quickActionAvailable, model.rewindAvailable, !listening.isListening, !listening.isStarting else { return }
            model.openGroupPage(tab: .rewind)
            if listening.canRecord { listening.start() } else { tasks.route = nil; listening.openStartPage() }
        case .stop:
            guard listening.isListening || listening.isStarting else { return }
            if model.rewindAvailable { model.openGroupPage(tab: .rewind) }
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
            let addressedToPersonal = route.ownerId == nil || model.family.contexts.contains {
                !$0.isFamily && $0.ownerId.lowercased() == route.ownerId?.lowercased()
            }
            if route.category == .family && addressedToPersonal {
                push.pendingRoute = nil; tasks.route = nil
                model.openGroupPage(page: .invitations(route.targetId))
                return
            }
        }
        // An alert of another context switches to it first, if it is still listed; the scope change routes again.
        switch model.family.contextForPush(route, app: model, switched: push.switchedRoute == route.id) {
        case .current: break
        case .waiting: return
        case .switchTo(let owner): push.switchedRoute = route.id; model.switchContext(to: owner); return
        case .unavailable: push.pendingRoute = nil; return
        }
        switch route.category {
        case .chat: tasks.route = nil; model.openGroupPage()
        case .tasks, .scheduledTasks:
            tasks.route = nil
            if let gadget = gadgets.gadgets.first(where: { $0.conversation?.taskId.lowercased() == route.targetId.lowercased() }) {
                gadgets.selectedID = gadget.id
                model.openGroupPage(tab: .gadgets)
            } else { model.openGroupPage() }
        case .brief: tasks.route = nil; model.openGroupPage(tab: .moments); model.notificationBriefID = route.targetId
        case .reminders: openTriggers(id: route.targetId)
        // A sharing alert opens the gadget when it is in the list (someone joined it), else Gadgets with its invites.
        case .gadgets:
            tasks.route = nil
            gadgets.selectedID = gadgets.gadgets.contains { $0.id == route.targetId } ? route.targetId : nil
            model.openGroupPage(tab: .gadgets)
        case .family:
            tasks.route = nil
            if model.isFamilyContext { model.openFamily = true }
            else { model.openGroupPage(page: .invitations(route.targetId)) }
        }
        push.pendingRoute = nil
    }
}

#if targetEnvironment(macCatalyst)
extension Notification.Name {
    static let showImpoSettings = Self("ai.impo.showSettings")
}
#endif
