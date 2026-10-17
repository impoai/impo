import SwiftUI
import ClerkKit
import InstantClient
import ImpoMarkdown

@main
struct InstantApp: App {
    @UIApplicationDelegateAdaptor(ListeningAppDelegate.self) private var delegate
    @AppStorage("impo.appearance") private var appearance = ImpoAppearance.system
    @State private var model: AppModel
    @State private var tasks = ConversationsModel()
    @State private var gadgets = GadgetsModel()
    @State private var listening: ListeningModel
    @State private var watch: WatchBridge
    @State private var today = TodayModel()
    @State private var memories = MemoriesModel()
    @State private var permissions = ClientPermissions.make()
    @State private var push = PushNotifications.shared
    @Environment(\.scenePhase) private var scenePhase

    init() {
        MarkdownMenuIcons.imageProvider = { ImpoIcon.image(named: $0) }
        PushNotifications.shared.start()
        if ClerkConfig.isConfigured { Clerk.configure(publishableKey: ClerkConfig.publishableKey) }
        let model = AppModel(), listening = ListeningModel(), watch = WatchBridge()
        _model = State(initialValue: model)
        _listening = State(initialValue: listening)
        _watch = State(initialValue: watch)
        // WatchConnectivity may launch the phone in the background without mounting
        // a SwiftUI scene. Install the receiver and restore authentication at launch.
        watch.attach(listening, model: model)
        Task {
            await model.recoverAccountDeletion(listening: listening)
            if model.savedDeletion != nil { model.showDeletionReceipt = true }
            await model.syncRealAuthFromClerkSession()
            if let index = ProcessInfo.processInfo.arguments.firstIndex(of: "--sign-in-ticket"),
               ProcessInfo.processInfo.arguments.indices.contains(index + 1) {
                try? await model.signIn(ticket: ProcessInfo.processInfo.arguments[index + 1])
                model.isOnboarded = true
            }
            watch.authenticationRestored()
        }
    }
    @ViewBuilder private var appContent: some View {
        if model.isOnboarded { MainView() } else { OnboardingView() }
    }

    var body: some Scene {
        WindowGroup {
            Group {
                #if DEBUG
                if ProcessInfo.processInfo.arguments.contains("--shopping-fixture") { ShoppingFixture() }
                else if ProcessInfo.processInfo.arguments.contains("--appearance-fixture") { AppearanceFixture() }
                else if ProcessInfo.processInfo.arguments.contains("--manus-style-fixture") { ManusStyleFixture() }
                else if ProcessInfo.processInfo.arguments.contains("--generated-ui-fixture") { GeneratedUIFixture() }
                else if ProcessInfo.processInfo.arguments.contains("--browser-probe") { BrowserProbeFixture() }
                else if ProcessInfo.processInfo.arguments.contains("--client-actions-fixture") { ClientActionsFixture() }
                else if ProcessInfo.processInfo.arguments.contains("--device-recovery-fixture") { DeviceRecoveryFixture() }
                else if ProcessInfo.processInfo.arguments.contains("--conversation-unread-fixture") { ConversationUnreadFixture() }
                else if ProcessInfo.processInfo.arguments.contains("--response-render-fixture") { ResponseRenderingFixture() }
                else if ProcessInfo.processInfo.arguments.contains("--account-deletion-fixture") { DeleteAccountView() }
                else { appContent }
                #else
                appContent
                #endif
            }
            .environment(model)
            .environment(tasks)
            .environment(gadgets)
            .environment(listening)
            .environment(today)
            .environment(memories)
            .environment(permissions)
            .task(id: model.listeningScope) {
                push.configure(scope: model.listeningScope, client: model.listeningClient())
                push.setForeground(scenePhase == .active)
                while !Task.isCancelled {
                    if scenePhase == .active { await push.refresh(); routePush(); listening.flushSessionEnds() }
                    try? await Task.sleep(for: .seconds(20))
                }
            }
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
            .onChange(of: push.pendingRoute) { _, _ in routePush() }
            .task(id: "\(model.listeningScope ?? "offline")|\(model.isOnboarded)") {
                permissions.configure(scope: model.listeningScope)
                tasks.configure(scope: model.listeningScope)
                gadgets.configure(scope: model.listeningScope)
                today.configure(scope: model.listeningScope, client: model.listeningClient())
                memories.configure(scope: model.listeningScope, client: model.listeningClient())
                routePush()
                await today.syncContext(displayName: model.displayName)
                await today.refresh()
                if model.isOnboarded { await permissions.activate(context: today) }
            }
            .onChange(of: scenePhase) { _, phase in
                push.setForeground(phase == .active)
                if phase == .active { Task {
                    await permissions.refreshStatus()
                    await today.syncContext(displayName: model.displayName)
                    await today.refresh()
                    if model.isOnboarded { await permissions.activate(context: today) }
                } }
            }
            .onChange(of: model.isPro, initial: true) { _, pro in listening.isPro = pro }
            .task { ProStore.shared.startObserving(model: model) }
            .task(id: model.listeningScope) {
                listening.configure(scope: model.listeningScope, client: model.listeningClient())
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
            .font(AppFont.body)
            .foregroundStyle(InstantStyle.ink)
            .tint(InstantStyle.ink)
            .preferredColorScheme(appearance.colorScheme)
            .progressViewStyle(ImpoProgressStyle())
            .sheet(isPresented: $model.showDeletionReceipt) { AccountDeletionReceiptView().environment(model).environment(listening) }
            .onOpenURL { url in
                if url.scheme == "ai.impo", url.host == "listening" {
                    model.selectedTab = 3
                    model.transcriptNavigationID = UUID()
                }
            }
        }
    }
    private func routePush() {
        guard model.isOnboarded, model.listeningScope != nil, let route = push.pendingRoute,
              route.isCurrent(registration: push.registrationId) else { return }
        switch route.category {
        case .chat: model.selectedTab = 0
        case .tasks, .scheduledTasks:
            tasks.configure(scope: model.listeningScope)
            if let gadget = gadgets.gadgets.first(where: { $0.conversation?.taskId == route.targetId }) {
                tasks.route = nil; gadgets.selectedID = gadget.id; model.selectedTab = 2
            } else { model.selectedTab = 0; tasks.route = .detail(route.targetId) }
        case .brief: model.selectedTab = 1; model.notificationBriefID = route.targetId
        }
        push.pendingRoute = nil
    }
}
