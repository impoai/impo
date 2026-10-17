import SwiftUI
import InstantClient
import CryptoKit
import ClerkKit

struct ChatMessage: Identifiable, Codable, Equatable {
    var id: String = UUID().uuidString
    var role: String
    var text: String
    /// Files delivered with an assistant reply; never saved with the offline Demo chat.
    var files: [DeliveredFile] = []
    var actions: [ClientAction] = []
    var products: [ProductSelection] = []
    var browserViews: [BrowserCard] = []
    var generatedUI: [GeneratedUI] = []
    /// Server order; nil for input not yet accepted and for the offline Demo.
    var sequence: Int?
    var status: String?
    var createdAt: Date?

    private enum CodingKeys: String, CodingKey { case id, role, text, createdAt }

    init(id: String = UUID().uuidString, role: String, text: String, files: [DeliveredFile] = [], actions: [ClientAction] = [], products: [ProductSelection] = [], generatedUI: [GeneratedUI] = [], browserViews: [BrowserCard] = [], sequence: Int? = nil, status: String? = nil, createdAt: Date? = Date()) {
        self.id = id; self.role = role; self.text = text; self.files = files; self.actions = actions; self.products = products; self.generatedUI = generatedUI; self.browserViews = browserViews; self.sequence = sequence; self.status = status
        self.createdAt = createdAt
    }

    init(_ message: ConversationMessage) {
        self.init(id: message.id, role: message.role, text: message.text, files: message.files, actions: message.actions, products: message.products, generatedUI: message.generatedUI, browserViews: message.browserViews, sequence: message.sequence, status: message.status, createdAt: ChatDayContext.parse(message.createdAt))
    }

    var hasContent: Bool { !text.isEmpty || !files.isEmpty || !actions.isEmpty || !products.isEmpty || !generatedUI.isEmpty || !browserViews.isEmpty }
    /// A reply that ended without finishing shows this line under it, with no action.
    var replyNotice: String? {
        guard role == "assistant" else { return nil }
        return status == "failed" ? "Reply failed" : status == "cancelled" ? "Reply stopped" : nil
    }
    /// Kept in the list even without content, so its ending stays visible.
    var isListed: Bool { hasContent || replyNotice != nil }
}

/// Connection trouble, shown as one thin line above the composer.
enum ChatConnection: Equatable { case reconnecting, unreachable }

@MainActor @Observable
final class AppModel {
    let deviceData: DeviceDataService
    let deviceRecoveries: DeviceRecoveriesModel
    private(set) var preparingDeviceRecoveryID: String?
    let connectors = ConnectorsModel()
    let dictation = VoiceDictation()
    var calendarEnabled = false
    var healthEnabled = false
    var remindersEnabled = false
    var contactsEnabled = false
    var deviceConnectionStatus = "Connect your iPhone to use its data."
    var deviceToolStatus: String?
    /// Intermediate steps of the reply in progress; shown while it runs, then dropped.
    var liveSteps: [StreamStep] = []
    @ObservationIgnored private var deviceTask: Task<Void, Never>?
    @ObservationIgnored private var deviceOperationID = UUID()
    @ObservationIgnored private var isForeground = true
    var onboardingStep = 0
    var showDeletionReceipt = false
    var deletionCleanupError: String?
    struct SavedDeletion: Codable {
        let receipt: AccountDeletionReceipt
        let endpoint: URL
        let scope: String
        let identity: String
        var localCleanupPending: Bool
    }
    var savedDeletion: SavedDeletion? {
        get { defaults.data(forKey: "impo.accountDeletion.receipt").flatMap { try? JSONDecoder().decode(SavedDeletion.self, from: $0) } }
        set { defaults.set(newValue.flatMap { try? JSONEncoder().encode($0) }, forKey: "impo.accountDeletion.receipt") }
    }
    var isOnboarded = false
    var assistantName = "Momo"
    var avatarIndex = 3
    /// The user's own name; empty until known (Clerk first name or edited in Memories).
    var displayName = ""
    /// "you" when the name is unknown, for phrases like "What I know about you".
    var nameOrYou: String { displayName.isEmpty ? "you" : displayName }
    var connectedServices: Set<String> = []
    var mode = "Balanced"
    var modeBusy = false
    var modeLoaded = false
    var modeError: String?
    private var modeRevision = 0
    /// The account's plan from the server (contracts/subscriptions.md); nil until a profile loaded, which counts as Free.
    var plan: AccountPlan?
    var isPro: Bool { plan?.isPro == true }
    /// The account id, carried as the App Store `appAccountToken` at purchase.
    var accountId: String?
    /// The paywall opens only for a reason: a Pro thing a Free user reached for.
    var paywall: ProPaywallReason?
    var planError: String?
    var planSummary: String {
        guard let plan, plan.isPro else { return "Free · Pro adds Power mode and Rewinds up to 8 hours" }
        guard let date = plan.expiresAt else { return "Impo Pro" }
        return "Impo Pro · \(plan.willRenew == false ? "Ends" : "Renews") \(date.formatted(date: .abbreviated, time: .omitted))"
    }
    func applyPlan(_ plan: AccountPlan?) {
        self.plan = plan
        defaults.set(plan?.isPro == true, forKey: "instant.planPro")
    }
    func applyProfile(_ profile: AccountProfile) {
        if let plan = profile.plan { applyPlan(plan) }
        if let id = profile.accountId { accountId = id }
    }
    var backendURL = "http://127.0.0.1:3001" {
        didSet {
            if oldValue != backendURL { configureConnectors() }
            if oldValue != backendURL && useLiveBackend {
                stopDeviceConnection()
                invalidateOperation()
                messages = []
                composerNotice = nil; connection = nil
            }
        }
    }
    var useLiveBackend = false {
        didSet { if oldValue != useLiveBackend { invalidateOperation(); stopDeviceConnection(); configureConnectors() } }
    }
    /// True once a real Clerk sign-in has completed; switches the token provider
    /// away from the fixed local-dev fixture identity. Settings → Development's
    /// live-backend toggle keeps working independently, for local testing against
    /// a server running in local-dev auth mode.
    var usesRealAuth = false
    /// Hidden tools (demo plan screens, local server, Rewind logs). Tap the Settings
    /// avatar seven times to toggle; stays on this device across sign-outs.
    var debugMode = false {
        didSet { if oldValue != debugMode { defaults.set(debugMode, forKey: Self.debugModeKey) } }
    }
    nonisolated private static let debugModeKey = "instant.debugMode"
    var selectedTab = 0
    var pendingBriefDraft: String?
    var notificationBriefID: String?
    var transcriptNavigationID = UUID() { didSet { echoNavigationPending = true } }
    var echoNavigationPending = false
    var messages: [ChatMessage] = []
    /// Older messages exist that are not loaded; the chat offers to load them at its top.
    private(set) var hasOlderMessages = false
    private(set) var isLoadingOlder = false
    var selectedScenario: String?
    var isThinking = false
    var isSending = false
    private(set) var isLoadingHistory = false
    var hasPendingChatInput: Bool {
        guard useLiveBackend, let url = try? endpoint() else { return false }
        return pendingInputs[url.absoluteString + "|" + activeIdentityTag] != nil
    }
    /// A problem with what the user is sending; shown above the composer input.
    var composerNotice: String?
    var connection: ChatConnection?
    var activeSubmission: String?
    @ObservationIgnored private var responseTask: Task<Void, Never>?
    @ObservationIgnored private var responseScope: String?
    @ObservationIgnored private var recoveryReconciliationScope: String?
    @ObservationIgnored private var reconciledRecoverySubmissions: Set<String> = []
    @ObservationIgnored private var operationID = UUID()
    nonisolated private static let liveIdentity = "instant-dev-alice"
    nonisolated static let productionServerURL = ClerkConfig.apiBaseURL
    nonisolated private static let productionHost = URLComponents(string: productionServerURL)?.host?.lowercased()
    nonisolated private static let productionPath = URLComponents(string: productionServerURL)?.path ?? ""
    private struct PendingInput: Codable {
        let clientID: String
        let text: String
        var deviceID: String?
        var clientContext: MessageClientContext?
        /// A voice message keeps its clip until the server accepts it; `text` stays empty.
        var audio: Data?
        var audioMimeType: String?
        var attachmentIds: [String]?
        var attachments: [UploadedAttachment]?
        var steer: Bool?
    }
    private struct LiveContext {
        let operationID: UUID
        let endpoint: URL
        let identity: String
        var scope: String { endpoint.absoluteString + "|" + identity }
    }
    /// All features use scope-bound handles to the same refreshable token store.
    private var activeTokenProvider: any InstantTokenProvider {
        usesRealAuth ? ClerkTokenProvider() : StaticInstantToken(Self.liveIdentity)
    }
    /// The identity that account-bound local state (pending input, device receipts,
    /// connectors) is keyed by: the actual Clerk user, never just "some Clerk user".
    private var activeIdentityTag: String {
        guard usesRealAuth else { return Self.liveIdentity }
        return "clerk:" + (Clerk.shared.user?.id ?? "signed-out")
    }
    nonisolated static let accountOwnerKey = "instant.accountOwner"
    /// Keys that describe this device or app build, not an account. Every other
    /// unscoped `instant.` key is account state and is cleared when the owner changes;
    /// `instant.listening.` keys already carry their account scope.
    nonisolated private static let deviceKeys: Set<String> = ["instant.installationID", debugModeKey, accountOwnerKey,
        "instant.backend", "instant.live", "instant.appliedBuildServer"]

    /// Drives the existing onboarding login buttons with a real Clerk sign-in;
    /// on success this app talks to the real deployed backend under the signed-in
    /// user's identity instead of the fixed local-dev fixture.
    func signIn(with brand: LoginBrand) async throws {
        try requireAuthConfiguration()
        let provider: OAuthProvider = switch brand {
        case .google: .google
        case .apple: .apple
        }
        if provider == .apple {
            try await Clerk.shared.auth.signInWithApple()
        } else {
            try await Clerk.shared.auth.signInWithOAuth(provider: provider)
        }
        try didSignIn()
    }

    /// Production is a private beta: Clerk's access mode is Waitlist, so a
    /// Google or Apple sign-in that would create a new account is refused.
    static let waitlistURL = URL(string: "https://accounts.impo.ai/waitlist")!
    static func isWaitlisted(_ error: Error) -> Bool {
        (error as? ClerkAPIError)?.code == "sign_up_restricted_waitlist"
    }

    /// A one-time server-minted token (Backend API's /sign_in_tokens), used
    /// only by automated tests to sign in for real without any UI - there is
    /// no first-party UI path that calls this.
    func signIn(ticket: String) async throws {
        try requireAuthConfiguration()
        _ = try await Clerk.shared.auth.signInWithTicket(ticket)
        try didSignIn()
    }

    func finishPasswordSignIn() throws {
        try requireAuthConfiguration()
        try didSignIn()
    }

    private func requireAuthConfiguration() throws {
        guard ClerkConfig.isConfigured else {
            throw NSError(domain: "ImpoConfiguration", code: 1,
                          userInfo: [NSLocalizedDescriptionKey: "Configure Clerk in Config.local.xcconfig to sign in. See the iOS setup guide."])
        }
    }

    private func didSignIn() throws {
        if let subject = Clerk.shared.user?.id, (defaults.stringArray(forKey: "impo.deletedIdentities") ?? []).contains(subject) {
            throw NSError(domain: "Impo", code: 410, userInfo: [NSLocalizedDescriptionKey: "This account has been deleted. Sign out before creating a new account."])
        }
        guard Clerk.shared.session != nil, Clerk.shared.user != nil else { throw ClerkTokenError.notSignedIn }
        usesRealAuth = true
        adoptAccount(activeIdentityTag)
        #if !DEBUG
        // Release pairs the production Clerk instance with the deployed
        // production backend (see ClerkConfig). A Debug build's real sign-in
        // uses the Dev Clerk instance instead - its tokens only verify against
        // a locally-run server in clerk auth mode with matching Dev keys, not
        // the deployed production server, so backendURL/useLiveBackend are
        // deliberately left alone there (whatever local/LAN target the
        // developer already configured in Settings).
        if !useLiveBackend || backendURL == "http://127.0.0.1:3001" {
            backendURL = Self.productionServerURL
        }
        useLiveBackend = true
        #endif
        configureConnectors()
    }

    /// Local account state belongs to exactly one identity. Sign-out clears it, but an
    /// identity can also change without it (an expired or revoked session followed by a
    /// different sign-in, or Clerk restoring another account), so every sign-in re-checks.
    func adoptAccount(_ identity: String) {
        let owner = defaults.string(forKey: Self.accountOwnerKey)
        guard owner != identity else { return }
        if owner != nil { clearAccountState() }
        else if identity.hasPrefix("clerk:") {
            // Before owners were recorded, every Clerk account shared the "|clerk" input slot.
            // Its only possible owner is the account this install was already signed in to.
            var inputs = pendingInputs
            for key in inputs.keys where key.hasSuffix("|clerk") {
                inputs[String(key.dropLast("clerk".count)) + identity] = inputs.removeValue(forKey: key)
            }
            pendingInputs = inputs
        }
        defaults.set(identity, forKey: Self.accountOwnerKey)
    }

    /// Drop another account's profile, pending input, device consent and visible chat.
    private func clearAccountState() {
        pendingBriefDraft = nil
        invalidateOperation()
        stopDeviceConnection()
        for key in defaults.dictionaryRepresentation().keys
        where key.hasPrefix("instant.") && !key.hasPrefix("instant.listening.") && !Self.deviceKeys.contains(key) {
            defaults.removeObject(forKey: key)
        }
        isOnboarded = false; selectedTab = 0
        modeRevision += 1; modeBusy = false; modeLoaded = false; modeError = nil
        assistantName = "Momo"; displayName = ""; avatarIndex = 3; connectedServices = []; mode = "Balanced"
        messages = []; liveSteps = []; selectedScenario = nil; isThinking = false; isSending = false; composerNotice = nil; connection = nil; activeSubmission = nil
        hasOlderMessages = false
        DeliveredFileCache.clear()
        ConversationStore.removeAll()
        calendarEnabled = false; healthEnabled = false; remindersEnabled = false; contactsEnabled = false
    }

    /// Clerk restores a signed-in session from the Keychain on launch (it
    /// survives app reinstalls), but `usesRealAuth` starts false every fresh
    /// process. Call once at startup so a returning signed-in user's requests
    /// use their real session token instead of silently falling back to the
    /// local-dev fixture identity.
    /// The signed-in account, for Settings. Nil in offline Demo or local-dev identity.
    var accountEmail: String? { usesRealAuth && ClerkConfig.isConfigured ? Clerk.shared.user?.primaryEmailAddress?.emailAddress : nil }
    var accountImageURL: URL? {
        guard usesRealAuth, ClerkConfig.isConfigured, let user = Clerk.shared.user, user.hasImage else { return nil }
        return URL(string: user.imageUrl)
    }
    var accountName: String {
        if !displayName.isEmpty { return displayName }
        guard usesRealAuth, ClerkConfig.isConfigured, let user = Clerk.shared.user else { return "" }
        return [user.firstName, user.lastName].compactMap { $0?.trimmingCharacters(in: .whitespaces) }.filter { !$0.isEmpty }.joined(separator: " ")
    }

    /// End the Clerk session and clear this device's per-user state, then return to sign-in.
    /// Queued Rewind audio stays on disk bound to its owner and resumes on that account's next sign-in.
    func signOut() async throws {
        try await PushNotifications.shared.revokeBeforeSignOut()
        // The watch's own credential dies with this sign-in; the next sign-in hands it a new one.
        if let scope = listeningScope { _ = try? await listeningClient()?.revokeDeviceCredentials(device: "watch"); UserDefaults.standard.removeObject(forKey: "impo.watchCredential.issued." + scope) }
        do {
            if ClerkConfig.isConfigured, Clerk.shared.session != nil { try await Clerk.shared.auth.signOut() }
        } catch {
            PushNotifications.shared.configure(scope: listeningScope, client: listeningClient())
            throw error
        }
        usesRealAuth = false
        resetDemo()
        onboardingStep = 1
    }

    struct PendingDeletion: Codable {
        let challenge: AccountDeletionChallenge
        let endpoint: URL
        let scope: String
        let identity: String
    }
    private var pendingDeletion: PendingDeletion? {
        get { defaults.data(forKey: "impo.accountDeletion.pending").flatMap { try? JSONDecoder().decode(PendingDeletion.self, from: $0) } }
        set { defaults.set(newValue.flatMap { try? JSONEncoder().encode($0) }, forKey: "impo.accountDeletion.pending") }
    }
    func deleteAccount(challenge: AccountDeletionChallenge, confirmation: String, appleAuthorizationCode: String? = nil, listening: ListeningModel) async throws {
        guard let client = listeningClient(), let scope = listeningScope else { throw CancellationError() }
        let intent = PendingDeletion(challenge: challenge, endpoint: try endpoint(), scope: scope, identity: activeIdentityTag)
        pendingDeletion = intent
        let receipt: AccountDeletionReceipt
        do { receipt = try await client.deleteAccount(challenge: challenge, confirmation: confirmation, appleAuthorizationCode: appleAuthorizationCode) }
        catch {
            // The server may have committed just before the connection failed or Clerk signed out.
            guard let recovered = try? await InstantClient(baseURL: intent.endpoint, bearerToken: challenge.token, session: session).accountDeletionStatus(challenge.challengeId) else {
                if let error = error as? InstantAPIError, [400, 403, 409].contains(error.statusCode) { pendingDeletion = nil }
                throw error
            }
            receipt = recovered
        }
        await acceptDeletion(receipt, intent: intent, listening: listening)
    }
    func recoverAccountDeletion(listening: ListeningModel) async {
        if let intent = pendingDeletion,
           let receipt = try? await InstantClient(baseURL: intent.endpoint, bearerToken: intent.challenge.token, session: session).accountDeletionStatus(intent.challenge.challengeId) {
            await acceptDeletion(receipt, intent: intent, listening: listening)
        }
        await finishLocalDeletion(listening: listening)
    }
    private func acceptDeletion(_ receipt: AccountDeletionReceipt, intent: PendingDeletion, listening: ListeningModel) async {
        savedDeletion = SavedDeletion(receipt: receipt, endpoint: intent.endpoint, scope: intent.scope, identity: intent.identity, localCleanupPending: true)
        pendingDeletion = nil
        await finishLocalDeletion(listening: listening)
        if ClerkConfig.isConfigured, "clerk:" + (Clerk.shared.user?.id ?? "") == intent.identity { try? await Clerk.shared.auth.signOut() }
        showDeletionReceipt = true
    }

    func finishLocalDeletion(listening: ListeningModel) async {
        guard var saved = savedDeletion, saved.localCleanupPending else { return }
        if saved.identity.hasPrefix("clerk:") {
            let subject = String(saved.identity.dropFirst(6))
            defaults.set(Array(Set((defaults.stringArray(forKey: "impo.deletedIdentities") ?? []) + [subject])), forKey: "impo.deletedIdentities")
        }
        if activeIdentityTag == saved.identity || defaults.string(forKey: Self.accountOwnerKey) == saved.identity {
            dictation.cancel(); usesRealAuth = false; resetDemo(); onboardingStep = 1
            PushNotifications.shared.configure(scope: nil, client: nil)
        }
        do {
            try await listening.deleteLocalAccountData(scope: saved.scope)
            saved.localCleanupPending = false; savedDeletion = saved; deletionCleanupError = nil
        } catch { deletionCleanupError = "Your account is closed. Some Rewinds on this iPhone still need to be removed. Reopen Impo to retry." }
    }

    func syncRealAuthFromClerkSession() async {
        guard ClerkConfig.isConfigured else { return }
        while !Clerk.shared.isLoaded {
            guard !Task.isCancelled else { return }
            try? await Task.sleep(for: .milliseconds(50))
        }
        if Clerk.shared.session != nil { try? didSignIn() }
        // A saved session can outlive local state (reinstall, sign-out on another build).
        if usesRealAuth && !isOnboarded { _ = await restoreAccountProfile() }
        if usesRealAuth, displayName.isEmpty, let first = Clerk.shared.user?.firstName?.trimmingCharacters(in: .whitespacesAndNewlines), !first.isEmpty {
            displayName = String(first.prefix(40)); persistProfile()
        }
    }
    @ObservationIgnored private let defaults: UserDefaults
    @ObservationIgnored private let session: URLSession

    init(defaults: UserDefaults = .standard, session: URLSession = .shared) {
        deviceRecoveries = DeviceRecoveriesModel(defaults: defaults)
        self.defaults = defaults
        self.session = session
        #if DEBUG
        if ProcessInfo.processInfo.arguments.contains("--account-deletion-fixture") {
            for key in ["impo.accountDeletion.receipt", "impo.accountDeletion.pending", "impo.deletedIdentities"] { defaults.removeObject(forKey: key) }
        }
        #endif
        if ProcessInfo.processInfo.arguments.contains("--reset-demo") {
            for key in defaults.dictionaryRepresentation().keys where key.hasPrefix("instant.") && key != "instant.installationID" { defaults.removeObject(forKey: key) }
        }
        #if DEBUG
        if ProcessInfo.processInfo.arguments.contains("--scroll-continuity-probe")
            || ProcessInfo.processInfo.arguments.contains("--reset-conversation-cache") {
            // Each synthetic regression must exercise history paging, not a previous run's cache.
            ConversationStore.removeAll()
        }
        #endif
        debugMode = defaults.bool(forKey: Self.debugModeKey) || ProcessInfo.processInfo.arguments.contains("--debug-mode")
        deviceData = DeviceDataService(defaults: defaults)
        calendarEnabled = defaults.bool(forKey: "instant.device.calendarEnabled")
        healthEnabled = defaults.bool(forKey: "instant.device.healthEnabled")
        remindersEnabled = defaults.bool(forKey: "instant.device.remindersEnabled")
        contactsEnabled = defaults.bool(forKey: "instant.device.contactsEnabled")
        isOnboarded = defaults.bool(forKey: "instant.onboarded")
        assistantName = defaults.string(forKey: "instant.name") ?? "Momo"
        // "Demo" was the old placeholder default, never a name the user chose.
        displayName = defaults.string(forKey: "instant.displayName").flatMap { $0 == "Demo" ? nil : $0 } ?? ""
        avatarIndex = defaults.object(forKey: "instant.avatar") as? Int ?? 3
        connectedServices = Set(defaults.stringArray(forKey: "instant.connections") ?? [])
        mode = defaults.string(forKey: "instant.mode").flatMap { ["Balanced", "Power"].contains($0) ? $0 : nil } ?? "Balanced"
        if defaults.bool(forKey: "instant.planPro") { plan = AccountPlan(tier: "pro") }
        backendURL = defaults.string(forKey: "instant.backend") ?? "http://127.0.0.1:3001"
        useLiveBackend = defaults.bool(forKey: "instant.live")
        #if DEBUG
        if let buildServer = Bundle.main.object(forInfoDictionaryKey: "InstantDevelopmentServerURL") as? String,
           !buildServer.isEmpty, !buildServer.contains("$("), defaults.string(forKey: "instant.appliedBuildServer") != buildServer {
            backendURL = buildServer
            useLiveBackend = true
            defaults.set(buildServer, forKey: "instant.backend")
            defaults.set(true, forKey: "instant.live")
            defaults.set(buildServer, forKey: "instant.appliedBuildServer")
        }
        #endif
        if let index = ProcessInfo.processInfo.arguments.firstIndex(of: "--live-backend"), ProcessInfo.processInfo.arguments.indices.contains(index + 1) {
            backendURL = ProcessInfo.processInfo.arguments[index + 1]
            useLiveBackend = true
        }
        selectedScenario = defaults.string(forKey: "instant.scenario")
        if !useLiveBackend { loadDemoMessages() }
        if ProcessInfo.processInfo.arguments.contains("--show-main") { isOnboarded = true }
        #if DEBUG
        // Screenshot and UI-test aid: start on a tab, e.g. `--open-tab gadgets`.
        if let index = ProcessInfo.processInfo.arguments.firstIndex(of: "--open-tab"), ProcessInfo.processInfo.arguments.indices.contains(index + 1),
           let tab = ["chat", "today", "gadgets", "memories", "assistant"].firstIndex(of: ProcessInfo.processInfo.arguments[index + 1]) { selectedTab = tab }
        #endif
        if let index = ProcessInfo.processInfo.arguments.firstIndex(of: "--onboarding-step"), ProcessInfo.processInfo.arguments.indices.contains(index + 1) {
            onboardingStep = Int(ProcessInfo.processInfo.arguments[index + 1]) ?? 0
            isOnboarded = false
        }
        configureConnectors()
    }

    func persistProfile() {
        defaults.set(isOnboarded, forKey: "instant.onboarded")
        defaults.set(assistantName, forKey: "instant.name")
        defaults.set(displayName, forKey: "instant.displayName")
        defaults.set(avatarIndex, forKey: "instant.avatar")
        defaults.set(Array(connectedServices), forKey: "instant.connections")
        defaults.set(mode, forKey: "instant.mode")
        defaults.set(backendURL, forKey: "instant.backend")
        defaults.set(useLiveBackend, forKey: "instant.live")
    }

    func completeOnboarding() {
        assistantName = assistantName.trimmingCharacters(in: .whitespacesAndNewlines)
        if assistantName.isEmpty { assistantName = "Momo" }
        isOnboarded = true
        persistProfile()
        syncAccountProfile(onboarded: true)
    }

    /// A returning account skips onboarding: restore what the server remembers and report
    /// whether this account already finished it. Offline or Demo returns false.
    func restoreAccountProfile() async -> Bool {
        let restoringModeRevision = modeRevision
        guard let scope = listeningScope, let client = liveClient(), let profile = try? await client.profile(),
              !Task.isCancelled, listeningScope == scope else { return false }
        if let name = profile.assistantName { assistantName = name }
        // Index 6 is a photo kept only on the device that chose it.
        if let index = profile.avatarIndex, index != 6 || defaults.data(forKey: "instant.avatarPhoto") != nil { avatarIndex = index }
        if let name = profile.displayName, !name.isEmpty { displayName = name }
        applyProfile(profile)
        if let selected = profile.mode, ["Balanced", "Power"].contains(selected), !modeBusy, modeRevision == restoringModeRevision { mode = selected }
        if profile.onboarded { isOnboarded = true }
        persistProfile()
        return profile.onboarded
    }

    /// Save the assistant's name and look to the account. Best effort; local state stays authoritative on this device.
    func syncAccountProfile(onboarded: Bool = false) {
        guard let client = liveClient() else { return }
        let name = assistantName, avatar = avatarIndex
        Task { _ = try? await client.updateProfile(assistantName: name, avatarIndex: avatar, onboarded: onboarded ? true : nil) }
    }

    /// The plan at launch and after sign-in, so Rewind lengths and the Power choice are right before Settings is ever opened.
    func refreshPlan() async {
        guard let scope = listeningScope, let client = liveClient(), let profile = try? await client.profile(), listeningScope == scope else { return }
        applyProfile(profile)
        await ProStore.shared.syncEntitlements(model: self)
    }

    /// Only acknowledged account preferences are shown as saved model choices.
    func refreshMode() async {
        guard !modeBusy, let scope = listeningScope, let client = liveClient() else { return }
        modeRevision += 1
        let revision = modeRevision
        modeBusy = true; modeError = nil
        defer { if modeRevision == revision { modeBusy = false } }
        do {
            let profile = try await client.profile()
            guard !Task.isCancelled, listeningScope == scope, modeRevision == revision else { return }
            applyProfile(profile)
            guard let selected = profile.mode, ["Balanced", "Power"].contains(selected) else {
                modeLoaded = false; modeError = "Model switching is coming soon. Your current model stays active."; return
            }
            mode = selected; modeLoaded = true; persistProfile()
        } catch {
            guard !Task.isCancelled, listeningScope == scope, modeRevision == revision else { return }
            modeLoaded = false; modeError = "Couldn't load your mode. Please try again."
        }
        // A purchase the server has not seen yet (reinstall, new iPhone) is proven now, once.
        if listeningScope == scope { await ProStore.shared.syncEntitlements(model: self) }
    }

    func selectMode(_ selected: String) async {
        guard ["Balanced", "Power"].contains(selected), modeLoaded, !modeBusy,
              let scope = listeningScope, let client = liveClient() else { return }
        // Power is part of Pro: a Free account sees the plan, not a request that would be refused.
        if selected == "Power", !isPro { paywall = .power; return }
        modeRevision += 1
        let revision = modeRevision
        modeBusy = true; modeError = nil
        defer { if modeRevision == revision { modeBusy = false } }
        do {
            let profile = try await client.updateProfile(mode: selected)
            guard !Task.isCancelled, listeningScope == scope, modeRevision == revision else { return }
            applyProfile(profile)
            guard profile.mode == selected else { modeError = "Your mode wasn't saved. Please try again."; return }
            mode = selected; persistProfile()
        } catch let error as InstantAPIError where error.code == "subscription_required" {
            guard !Task.isCancelled, listeningScope == scope, modeRevision == revision else { return }
            applyPlan(AccountPlan(tier: "free")); paywall = .power
        } catch {
            guard !Task.isCancelled, listeningScope == scope, modeRevision == revision else { return }
            modeError = "Couldn't confirm your mode. Retry to check your saved preference."
        }
    }

    func resetDemo() {
        pendingBriefDraft = nil
        invalidateOperation()
        stopDeviceConnection()
        for key in defaults.dictionaryRepresentation().keys where key.hasPrefix("instant.") && !key.hasPrefix("instant.listening.") && key != "instant.installationID" && key != Self.debugModeKey { defaults.removeObject(forKey: key) }
        isOnboarded = false; onboardingStep = 0; selectedTab = 0
        assistantName = "Momo"; displayName = ""; avatarIndex = 3; connectedServices = []; messages = []; hasOlderMessages = false
        ConversationStore.removeAll()
        selectedScenario = nil; isThinking = false; isSending = false; composerNotice = nil; connection = nil; activeSubmission = nil
        useLiveBackend = false; mode = "Balanced"; backendURL = "http://127.0.0.1:3001"; plan = nil; accountId = nil; paywall = nil
        calendarEnabled = false; healthEnabled = false; remindersEnabled = false; contactsEnabled = false
    }

    func chooseScenario(_ title: String) {
        selectedScenario = title
        defaults.set(title, forKey: "instant.scenario")
        send(title == "Something else" ? "I have something else in mind" : "Let's start with \(title.lowercased()).")
    }

    /// The local-dev identity only talks to a loopback/private-network origin
    /// with no path. The locally configured production origin is also allowed
    /// at its configured path.
    /// The API the watch should speak to: the same server this iPhone uses.
    func apiEndpointString() -> String? { (try? endpoint())?.absoluteString }

    private func endpoint() throws -> URL {
        guard var parts = URLComponents(string: backendURL.trimmingCharacters(in: .whitespacesAndNewlines)),
              ["http", "https"].contains(parts.scheme?.lowercased() ?? ""),
              parts.user == nil, parts.password == nil, parts.query == nil, parts.fragment == nil
        else { throw URLError(.badURL) }
        let host = parts.host?.lowercased() ?? ""
        let isProduction = host == Self.productionHost
        guard isProduction ? parts.path == Self.productionPath
            : Self.isLocalDevelopmentHost(host) && (parts.path.isEmpty || parts.path == "/")
        else { throw URLError(.badURL) }
        parts.scheme = parts.scheme?.lowercased()
        parts.host = host
        parts.path = isProduction ? Self.productionPath : ""
        if (parts.scheme == "http" && parts.port == 80) || (parts.scheme == "https" && parts.port == 443) { parts.port = nil }
        guard let url = parts.url else { throw URLError(.badURL) }
        return url
    }

    nonisolated private static func isLocalDevelopmentHost(_ host: String) -> Bool {
        WatchQuestionAccount.isLocalHost(host)
    }

    /// A client for live features outside the main chat (such as Tasks), or nil in offline Demo.
    func liveClient() -> InstantClient? {
        guard useLiveBackend, let url = try? endpoint() else { return nil }
        return InstantClient(baseURL: url, tokenProvider: activeTokenProvider, session: session)
    }

    func downloadFile(_ file: DeliveredFile) async throws -> URL {
        guard let scope = listeningScope, let api = listeningClient() else { throw CancellationError() }
        let hash = SHA256.hash(data: Data(scope.utf8)).map { String(format: "%02x", $0) }.joined()
        let directory = DeliveredFileCache.directory.appendingPathComponent(hash, isDirectory: true)
        let downloaded = try await api.downloadFile(file, into: directory) { @MainActor in
            guard self.listeningScope == scope else { throw CancellationError() }
        }
        guard listeningScope == scope else {
            try? FileManager.default.removeItem(at: downloaded)
            throw CancellationError()
        }
        return downloaded
    }

    func shoppingProducts(messageID: String, selectionID: String, productID: String? = nil) async throws -> ShoppingProducts {
        guard let scope = listeningScope, let api = listeningClient() else { throw CancellationError() }
        let result = try await api.shoppingProducts(messageId: messageID, selectionId: selectionID, productId: productID)
        try Task.checkCancellation()
        guard listeningScope == scope else { throw CancellationError() }
        return result
    }

    /// Audio queues are isolated by endpoint AND the actual signed-in account.
    var listeningScope: String? {
        guard useLiveBackend, let url = try? endpoint() else { return nil }
        if usesRealAuth {
            guard let id = Clerk.shared.user?.id else { return nil }
            return url.absoluteString + "|clerk:" + id
        }
        // A production cold launch waits for Clerk. Never advertise the local fixture
        // identity to a Watch, where an offline recording binds its owner permanently.
        guard Self.isLocalDevelopmentHost(url.host?.lowercased() ?? "") else { return nil }
        return url.absoluteString + "|" + Self.liveIdentity
    }

    func listeningClient() -> InstantClient? {
        guard listeningScope != nil, let url = try? endpoint() else { return nil }
        if usesRealAuth, let id = Clerk.shared.user?.id {
            return InstantClient(baseURL: url, tokenProvider: ListeningTokenProvider(userID: id), session: session)
        }
        return InstantClient(baseURL: url, bearerToken: Self.liveIdentity, session: session)
    }

    private func invalidateOperation() {
        operationID = UUID()
        responseTask?.cancel()
        responseTask = nil
        responseScope = nil
        isLoadingHistory = false
        isThinking = false
        isSending = false
        activeSubmission = nil
    }

    private func isCurrent(_ context: LiveContext) -> Bool {
        !Task.isCancelled && useLiveBackend && operationID == context.operationID && (try? endpoint()) == context.endpoint
            && activeIdentityTag == context.identity
    }

    private func check(_ context: LiveContext) throws {
        guard isCurrent(context) else { throw CancellationError() }
    }

    private var pendingInputs: [String: PendingInput] {
        get {
            guard let data = defaults.data(forKey: "instant.pendingLiveInputs"),
                  let inputs = try? JSONDecoder().decode([String: PendingInput].self, from: data) else { return [:] }
            return inputs
        }
        set { defaults.set(try? JSONEncoder().encode(newValue), forKey: "instant.pendingLiveInputs") }
    }

    @discardableResult
    func send(_ raw: String, attachments: [UploadedAttachment] = []) -> Bool {
        let text = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard (!text.isEmpty || !attachments.isEmpty), !isSending else { return false }
        guard text.utf16.count <= 32_768, !text.contains("\0") else {
            composerNotice = "Please shorten this message to 32,768 characters or fewer and remove null characters."
            return false
        }
        if useLiveBackend {
            guard listeningScope != nil else {
                composerNotice = "Your account is reconnecting. Keep your message here and try again in a moment."
                return false
            }
            do {
                let url = try endpoint()
                let scope = url.absoluteString + "|" + activeIdentityTag
                guard pendingInputs[scope] == nil else {
                    composerNotice = "Your last message isn't confirmed yet. Retry it before sending another."
                    return false
                }
                var pending = PendingInput(clientID: UUID().uuidString, text: text,
                    clientContext: MessageClientContext.current())
                pending.attachmentIds = attachments.isEmpty ? nil : attachments.map(\.id)
                pending.attachments = attachments.isEmpty ? nil : attachments
                pending.steer = true
                // Save the retry identity before starting HTTP. Mode changes and
                // process termination must never turn a retry into a new input.
                pendingInputs[scope] = pending
                messages.append(ChatMessage(id: pending.clientID, role: "user", text: text, files: attachments.map(\.deliveredFile), createdAt: ChatDayContext.parse(pending.clientContext?.currentDate)))
                ListeningDiagnostics.shared.record("chat.send_started", ["clientMessageId":pending.clientID])
                startLive(endpoint: url)
            } catch {
                composerNotice = "Use a loopback or private local-network server origin, such as http://192.168.1.10:3001, without a path or credentials."
                return false
            }
        } else {
            invalidateOperation()
            let token = operationID
            messages.append(ChatMessage(role: "user", text: text))
            composerNotice = nil
            isThinking = true
            saveDemoMessages()
            responseTask = Task {
                try? await Task.sleep(for: .milliseconds(650))
                guard !Task.isCancelled, operationID == token, !useLiveBackend else { return }
                messages.append(ChatMessage(role: "assistant", text: demoReply(to: text)))
                isThinking = false
                responseTask = nil
                saveDemoMessages()
            }
        }
        if selectedScenario == nil {
            selectedScenario = "Something else"
            defaults.set(selectedScenario, forKey: "instant.scenario")
        }
        return true
    }

    /// A user message whose text is still being transcribed on the server.
    var awaitingTranscript: Bool { messages.last.map { $0.role == "user" && $0.text.isEmpty } ?? false }

    /// Send a hold-to-talk clip. A "…" bubble stands in for the message until the server
    /// returns its transcript; the server starts the reply from that same text.
    @discardableResult
    func sendVoice(_ clip: VoiceClip) -> Bool {
        guard !isSending, !awaitingTranscript else { return false }
        guard useLiveBackend else {
            // Demo mode has no server to transcribe; UI tests supply the transcript.
            // Without a transcript the caller falls back to `transcribe`, which explains why.
            guard let text = clip.fixtureTranscript else { return false }
            let placeholder = ChatMessage(role: "user", text: "")
            messages.append(placeholder)
            Task {
                try? await Task.sleep(for: .milliseconds(1500))
                messages.removeAll { $0.id == placeholder.id }
                send(text)
            }
            return true
        }
        guard listeningScope != nil else {
            composerNotice = "Your account is reconnecting. Try again in a moment."
            return false
        }
        do {
            let url = try endpoint()
            let scope = url.absoluteString + "|" + activeIdentityTag
            guard pendingInputs[scope] == nil else {
                composerNotice = "Your last message isn't confirmed yet. Retry it before sending another."
                return false
            }
            let pending = PendingInput(clientID: UUID().uuidString, text: "",
                clientContext: MessageClientContext.current(),
                audio: clip.data, audioMimeType: clip.mimeType, steer: true)
            pendingInputs[scope] = pending
            messages.append(ChatMessage(id: pending.clientID, role: "user", text: "", createdAt: ChatDayContext.parse(pending.clientContext?.currentDate)))
            ListeningDiagnostics.shared.record("chat.voice_send_started", ["clientMessageId":pending.clientID,"bytes":String(clip.data.count)])
            startLive(endpoint: url)
        } catch {
            composerNotice = "Use a loopback or private local-network server origin, such as http://192.168.1.10:3001, without a path or credentials."
            return false
        }
        if selectedScenario == nil {
            selectedScenario = "Something else"
            defaults.set(selectedScenario, forKey: "instant.scenario")
        }
        return true
    }

    /// Text for a clip without sending it, e.g. to start a task from speech.
    func transcribe(_ clip: VoiceClip) async throws -> String {
        guard useLiveBackend else {
            guard let text = clip.fixtureTranscript else { throw VoiceTranscriptionError.needsServer }
            // Same simulated latency as a demo voice message in Chat.
            try await Task.sleep(for: .milliseconds(1500))
            return text
        }
        let api = InstantClient(baseURL: try endpoint(), tokenProvider: activeTokenProvider, session: session)
        return try await api.transcribeVoice(audio: clip.data, mimeType: clip.mimeType)
    }

    @discardableResult
    private func startLive(endpoint: URL) -> Task<Void, Never> {
        invalidateOperation()
        let context = LiveContext(operationID: operationID, endpoint: endpoint, identity: activeIdentityTag)
        responseScope = context.scope
        let api = InstantClient(baseURL: endpoint, tokenProvider: activeTokenProvider, session: session)
        startDeviceConnection()
        // History synchronization is not a reply. Only a saved outgoing command
        // or an active submission confirmed by history makes the chat busy.
        isSending = pendingInputs[context.scope] != nil
        isThinking = isSending
        liveSteps = []
        composerNotice = nil
        if connection != nil { connection = .reconnecting }
        isLoadingHistory = true
        let task = Task { [self] in
            defer {
                // Auth restoration can change the account while this read is in flight.
                // A finished task must still release its slot; it cannot strand all later restores.
                if operationID == context.operationID {
                    isThinking = false; isSending = false; isLoadingHistory = false
                    responseTask = nil; responseScope = nil
                }
            }
            var failures = 0
            while true {
                do {
                    if var pending = pendingInputs[context.scope] {
                        if !messages.contains(where: { $0.id == pending.clientID }) {
                            messages.append(ChatMessage(id: pending.clientID, role: "user", text: pending.text, files: pending.attachments?.map(\.deliveredFile) ?? [], createdAt: ChatDayContext.parse(pending.clientContext?.currentDate)))
                        }
                        if pending.clientContext != nil && pending.deviceID == nil {
                            let device = try await api.registerDevice(installationId: installationID, tools: availableDeviceTools)
                            try check(context)
                            pending.deviceID = device.deviceId
                            pendingInputs[context.scope] = pending
                        }
                        let receipt: (messageId: String, submissionId: String)
                        if let audio = pending.audio {
                            // One request: the server transcribes, accepts that text and starts the reply.
                            let voice = try await api.sendVoiceMessage(clientMessageId: pending.clientID, audio: audio,
                                mimeType: pending.audioMimeType ?? "audio/mp4", deviceId: pending.deviceID, clientContext: pending.clientContext, steer: pending.steer ?? false)
                            try check(context)
                            if let index = messages.firstIndex(where: { $0.id == pending.clientID }) { messages[index].text = voice.text }
                            receipt = (voice.messageId, voice.submissionId)
                        } else {
                            let sent = try await api.sendMessage(clientMessageId: pending.clientID, text: pending.text,
                                deviceId: pending.deviceID, clientContext: pending.clientContext, attachmentIds: pending.attachmentIds ?? [], steer: pending.steer ?? false)
                            try check(context)
                            receipt = (sent.messageId, sent.submissionId)
                        }
                        ListeningDiagnostics.shared.record("chat.message_accepted", ["clientMessageId":pending.clientID,"submissionId":receipt.submissionId])
                        if pendingInputs[context.scope]?.clientID == pending.clientID { pendingInputs.removeValue(forKey: context.scope) }
                        isSending = false
                        if let index = messages.firstIndex(where: { $0.id == pending.clientID }) { messages[index].id = receipt.messageId }
                    }
                    try await recover(api: api, context: context)
                    return
                } catch {
                    guard isCurrent(context) else { return }
                    if error is CancellationError || (error as? URLError)?.code == .cancelled { return }
                    if (error as? InstantAPIError)?.code == "empty_transcript", let pending = pendingInputs[context.scope], pending.audio != nil {
                        // Nothing was accepted; drop the clip and its "…" bubble instead of offering a retry.
                        pendingInputs.removeValue(forKey: context.scope)
                        messages.removeAll { $0.id == pending.clientID }
                        composerNotice = "Didn't catch that. Hold the input field while you speak, then release."
                        return
                    }
                    // Resending is safe (the pending input keeps its clientMessageId); a dropped
                    // stream or brief outage reconnects before asking the user to retry.
                    failures += 1
                    if isTransientNetworkError(error), failures <= 3 {
                        ListeningDiagnostics.shared.record("chat.stream_reconnect", ["attempt": String(failures)])
                        connection = .reconnecting
                        try? await Task.sleep(for: .seconds(1 << (failures - 1)))
                        continue
                    }
                    var fields: [String:String] = ["phase": "send_or_recover"]
                    if let apiError = error as? InstantAPIError {
                        fields["status"] = String(apiError.statusCode)
                        fields["reason"] = apiError.code
                        fields["requestId"] = apiError.requestId
                    }
                    ListeningDiagnostics.shared.error("chat.request_failed", error, fields)
                    // An unconfirmed message offers its own Retry in the composer.
                    connection = pendingInputs[context.scope] == nil ? .unreachable : nil
                    return
                }
            }
        }
        responseTask = task
        return task
    }

    /// Shows the stored tail of the conversation at once, fetches only what this
    /// iPhone has not seen, then follows any reply still running.
    private func recover(api: InstantClient, context: LiveContext) async throws {
        let store = ConversationStore(scope: context.scope)
        var emptyHistoryReads = 0
        while true {
            try check(context)
            if !messages.contains(where: { $0.sequence != nil }) {
                let cached = store.latest()
                merge(cached.map(ChatMessage.init))
                if let first = cached.first { hasOlderMessages = !store.reachedStart || !store.before(first.sequence, limit: 1).isEmpty }
            }
            var fetched: [ConversationMessage] = []
            var active: [ActiveSubmission] = []
            var conversationId: String?
            if let newest = store.newestSequence {
                // Everything after the newest stored message: new turns and any reply still open.
                var after = newest
                var finishedPages = false
                for _ in 0..<1000 {
                    let page = try await api.conversation(afterSequence: after)
                    try check(context)
                    conversationId = page.conversationId
                    fetched.append(contentsOf: page.messages)
                    active = page.activeSubmissions
                    store.store(page)
                    if !page.hasMore { finishedPages = true; break }
                    guard page.nextAfterSequence > after else { throw InstantClientError.invalidResponse }
                    after = page.nextAfterSequence
                }
                guard finishedPages else { throw InstantClientError.invalidResponse }
            } else {
                let page = try await api.conversation(beforeSequence: nil)
                try check(context)
                conversationId = page.conversationId
                fetched = page.messages
                active = page.activeSubmissions
                store.store(page)
                if !page.hasMore { store.reachedStart = true }
                hasOlderMessages = page.hasMore
            }
            if let known = store.conversationId, let conversationId, known != conversationId {
                // The account's conversation was replaced; what this iPhone stored is another conversation's.
                store.reset()
                messages.removeAll { $0.sequence != nil }
                continue
            }
            if let conversationId { store.conversationId = conversationId }
            merge(fetched.map(ChatMessage.init))
            if active.isEmpty, !messages.contains(where: \.hasContent),
               fetched.contains(where: { $0.role == "assistant" && $0.status == "completed" }) {
                // Provider history may lag the completed projection. An empty new
                // conversation and a card-only reply do not need this retry.
                emptyHistoryReads += 1
                if emptyHistoryReads <= 3 {
                    try await Task.sleep(for: .seconds(1 << (emptyHistoryReads - 1)))
                    try check(context)
                    continue
                }
                isLoadingHistory = false
                connection = .unreachable
                return
            }
            isLoadingHistory = false
            connection = nil
            isThinking = !active.isEmpty
            guard !active.isEmpty else { activeSubmission = nil; return }
            // Each subscription has its own reducer. Re-read history after the
            // queue drains so later queued submissions are never left stranded.
            for submission in active {
                try check(context)
                activeSubmission = submission.submissionId
                try await consume(api: api, submissionID: submission.submissionId, context: context)
            }
            // All known replies finished. Fetching their final history must not
            // keep showing Thinking while the server is idle.
            isThinking = false
        }
    }

    /// Adds server messages to the visible list: known ids are updated in place,
    /// the rest inserted in sequence order ahead of input that has no sequence yet.
    private func merge(_ incoming: [ChatMessage]) {
        var updated = messages
        for message in incoming {
            if let index = updated.firstIndex(where: { $0.id == message.id }) {
                updated[index] = message
            } else if message.isListed {
                updated.append(message)
            }
        }
        var seen = Set<String>()
        let sequenced = updated.filter { $0.sequence != nil && seen.insert($0.id).inserted }.sorted { $0.sequence! < $1.sequence! }
        let pending = updated.filter { $0.sequence == nil && seen.insert($0.id).inserted }
        messages = sequenced + pending
    }

    /// Loads the page before the oldest visible message, from this iPhone when
    /// it has it and from the server otherwise.
    func loadOlderMessages(beforePrepending: @escaping @MainActor () -> Void = {}) {
        guard useLiveBackend, hasOlderMessages, !isLoadingOlder, let endpoint = try? endpoint(),
              let oldest = messages.compactMap(\.sequence).min() else { return }
        let scope = endpoint.absoluteString + "|" + activeIdentityTag
        let store = ConversationStore(scope: scope)
        let api = InstantClient(baseURL: endpoint, tokenProvider: activeTokenProvider, session: session)
        isLoadingOlder = true
        Task { [self] in
            defer { isLoadingOlder = false }
            var older = store.before(oldest)
            if older.count < ConversationStore.pageSize, !store.reachedStart {
                do {
                    let page = try await api.conversation(beforeSequence: older.first?.sequence ?? oldest)
                    store.store(page)
                    if !page.hasMore { store.reachedStart = true }
                    older = page.messages + older
                } catch {
                    if older.isEmpty { return }
                }
            }
            guard scope == endpoint.absoluteString + "|" + activeIdentityTag, useLiveBackend else { return }
            let currentOldest = messages.compactMap(\.sequence).min() ?? oldest
            if older.contains(where: { $0.sequence < currentOldest }) { beforePrepending() }
            merge(older.map(ChatMessage.init))
            let first = messages.compactMap(\.sequence).min() ?? oldest
            hasOlderMessages = !store.reachedStart || !store.before(first, limit: 1).isEmpty
        }
    }

    private func consume(api: InstantClient, submissionID: String, context: LiveContext) async throws {
        for try await state in api.stream(submissionId: submissionID) {
            try check(context)
            deviceToolStatus = state.status == "waiting_device" ? "Waiting for your iPhone to read the requested data…" : nil
            liveSteps = state.done ? [] : state.steps
            if let id = state.messageId, !state.text.isEmpty || !state.files.isEmpty || !state.actions.isEmpty || !state.products.isEmpty || !state.generatedUI.isEmpty || !state.browserViews.isEmpty {
                if let index = messages.firstIndex(where: { $0.id == id }) { messages[index].text = state.text; messages[index].files = state.files; messages[index].actions = state.actions; messages[index].products = state.products; messages[index].generatedUI = state.generatedUI; messages[index].browserViews = state.browserViews }
                else { messages.append(ChatMessage(id: id, role: "assistant", text: state.text, files: state.files, actions: state.actions, products: state.products, generatedUI: state.generatedUI, browserViews: state.browserViews)) }
            }
            // A failed or stopped reply shows its line once history is re-read after the stream.
            if state.done { activeSubmission = nil }
        }
        try check(context)
    }

    /// Resends an unconfirmed message under its durable clientMessageId, or
    /// re-reads history after a lost connection. It never creates new input.
    func retry() {
        guard useLiveBackend, responseTask == nil else { return }
        ListeningDiagnostics.shared.record("chat.retry", ["reason":"recover_existing_attempt"])
        do { startLive(endpoint: try endpoint()) }
        catch { composerNotice = "Use a loopback or private local-network server origin, such as http://192.168.1.10:3001, without a path or credentials." }
    }

    func restoreConversation() async {
        isForeground = true
        configureConnectors()
        connectors.resume()
        deviceData.refreshAuthorizationStatus()
        guard useLiveBackend, let scope = listeningScope else { return }
        if responseScope != nil && responseScope != scope { invalidateOperation() }
        startDeviceConnection()
        // Cold-launch and foreground callbacks can overlap. Join the current
        // operation without mistaking an idle history read for model activity.
        if let responseTask {
            await responseTask.value
            return
        }
        do {
            let task = startLive(endpoint: try endpoint())
            await task.value
        } catch { composerNotice = "Use a loopback or private local-network server origin, such as http://192.168.1.10:3001, without a path or credentials." }
    }

    /// Reuse the phone's opted-in capabilities without requesting new native permissions.
    func registerWatchQuestionDevice(owner: String, client: InstantClient) async throws -> String {
        guard listeningScope == owner else { throw CancellationError() }
        let device = try await client.registerDevice(installationId: installationID, tools: availableDeviceTools)
        guard listeningScope == owner else { throw CancellationError() }
        return device.deviceId
    }

    /// A Watch receipt refreshes history without taking over a pending phone send.
    func watchQuestionWasSent(owner: String) {
        guard listeningScope == owner, isForeground, !isSending, !hasPendingChatInput else { return }
        do { startLive(endpoint: try endpoint()) }
        catch { /* Foreground restoration will retry the history read. */ }
    }

    func suspendStream() {
        isForeground = false
        connectors.pause()
        stopDeviceConnection()
        guard useLiveBackend else { return }
        invalidateOperation()
        // The server owns the run; closing this subscription never cancels it.
    }

    func changeChatMode() {
        invalidateOperation()
        stopDeviceConnection()
        composerNotice = nil; connection = nil
        messages = []
        if useLiveBackend { Task { await restoreConversation() } }
        else { loadDemoMessages() }
        persistProfile()
    }

    private func configureConnectors() {
        connectors.configure(endpoint: listeningScope != nil ? (try? endpoint()) : nil, identityTag: activeIdentityTag, tokenProvider: activeTokenProvider)
        deviceRecoveries.configure(scope: listeningScope, client: listeningClient())
        if recoveryReconciliationScope != listeningScope {
            recoveryReconciliationScope = listeningScope
            reconciledRecoverySubmissions = []
        }
    }

    func refreshDeviceRecoveries() async {
        configureConnectors()
        guard isForeground, let owner = listeningScope else { return }
        let endedUnconfirmed = await deviceRecoveries.refresh()
        guard owner == listeningScope, isForeground else { return }
        // A lost response may already be waiting for another tap before this poll,
        // or have ended and left the list. Reconcile each accepted attempt once.
        let unseen = Set(deviceRecoveries.recoveries.compactMap(\.submissionId)).subtracting(reconciledRecoverySubmissions)
        if responseTask == nil, !unseen.isEmpty || endedUnconfirmed, let url = try? endpoint() {
            reconciledRecoverySubmissions.formUnion(unseen)
            startLive(endpoint: url)
        }
    }

    func deviceRecoveryCapabilityAvailable(_ recovery: DeviceRecovery) -> Bool {
        availableDeviceTools.contains(recovery.toolName)
    }

    func continueDeviceRecovery(_ recovery: DeviceRecovery) async {
        guard isForeground, preparingDeviceRecoveryID == nil, !isSending, !hasPendingChatInput,
              let owner = listeningScope, let api = listeningClient() else { return }
        preparingDeviceRecoveryID = recovery.id
        defer { if preparingDeviceRecoveryID == recovery.id { preparingDeviceRecoveryID = nil } }
        do {
            deviceData.refreshAuthorizationStatus()
            let registered = try await api.registerDevice(installationId: installationID, tools: availableDeviceTools)
            guard listeningScope == owner, isForeground, !Task.isCancelled else { return }
            deviceRecoveries.registered(deviceID: registered.deviceId, scope: owner)
            guard await deviceRecoveries.continueRecovery(recovery, deviceID: registered.deviceId, foreground: isForeground,
                capabilityAvailable: deviceRecoveryCapabilityAvailable(recovery)) != nil else { return }
            guard listeningScope == owner, isForeground, let url = try? endpoint() else { return }
            startLive(endpoint: url)
        } catch {
            guard listeningScope == owner, !Task.isCancelled else { return }
            deviceRecoveries.report(error, for: recovery.id)
        }
    }

    func refreshConnectors() {
        configureConnectors()
        if isForeground { connectors.reload() }
    }

    private var installationID: String {
        if let value = defaults.string(forKey: "instant.installationID") { return value }
        let value = UUID().uuidString
        defaults.set(value, forKey: "instant.installationID")
        return value
    }

    private var availableDeviceTools: [String] {
        // Advertising an opted-in capability does not promise that HealthKit has data.
        var tools: [String] = ClientAction.capabilities
        if calendarEnabled && deviceData.canReadCalendar { tools.append("impo_list_calendar_events") }
        if healthEnabled && deviceData.healthAccessRequested { tools.append("impo_get_health_summary") }
        if remindersEnabled && deviceData.canUseReminders { tools += ["impo_list_reminders", "impo_create_reminder"] }
        if contactsEnabled && deviceData.canReadContacts { tools.append("impo_search_contacts") }
        // Location access is granted for the Brief city or Rewind places; precise "near me" answers reuse it.
        if CurrentLocationReader.authorized { tools.append("impo_get_current_location") }
        return tools
    }

    func connectDeviceData(_ kind: String) async {
        if kind == "calendar" {
            await deviceData.requestCalendarAccess()
            calendarEnabled = deviceData.canReadCalendar
        } else if kind == "health" {
            await deviceData.requestHealthAccess()
            healthEnabled = deviceData.healthAccessRequested
        } else if kind == "reminders" {
            await deviceData.requestRemindersAccess()
            remindersEnabled = deviceData.canUseReminders
        } else if kind == "contacts" {
            await deviceData.requestContactsAccess()
            contactsEnabled = deviceData.canReadContacts
        }
        saveDevicePreferences()
        stopDeviceConnection()
        startDeviceConnection()
    }

    func disconnectDeviceData(_ kind: String) {
        if kind == "calendar" { calendarEnabled = false }
        if kind == "health" { healthEnabled = false }
        if kind == "reminders" { remindersEnabled = false }
        if kind == "contacts" { contactsEnabled = false }
        saveDevicePreferences()
        stopDeviceConnection()
        startDeviceConnection()
    }

    private func saveDevicePreferences() {
        defaults.set(calendarEnabled, forKey: "instant.device.calendarEnabled")
        defaults.set(healthEnabled, forKey: "instant.device.healthEnabled")
        defaults.set(remindersEnabled, forKey: "instant.device.remindersEnabled")
        defaults.set(contactsEnabled, forKey: "instant.device.contactsEnabled")
    }

    private func stopDeviceConnection() {
        deviceOperationID = UUID()
        deviceTask?.cancel()
        deviceTask = nil
        deviceToolStatus = nil
    }

    private func startDeviceConnection() {
        guard useLiveBackend, listeningScope != nil, isForeground, deviceTask == nil, let url = try? endpoint() else { return }
        let token = deviceOperationID
        let identity = activeIdentityTag
        let api = InstantClient(baseURL: url, tokenProvider: activeTokenProvider, session: session)
        // Health results are CSV attachments; the uploader follows the same live client as the device connection.
        deviceData.uploader = InstantAttachmentUploader { [weak self] in self?.liveClient() }
        deviceConnectionStatus = "Connecting your iPhone…"
        deviceTask = Task { [self] in
            while !Task.isCancelled && deviceOperationID == token && useLiveBackend {
                do {
                    let registered = try await api.registerDevice(installationId: installationID, tools: availableDeviceTools)
                    try Task.checkCancellation()
                    guard deviceOperationID == token else { return }
                    deviceRecoveries.registered(deviceID: registered.deviceId, scope: url.absoluteString + "|" + identity)
                    let scope = url.absoluteString + "|" + identity + "|" + registered.deviceId
                    let hash = SHA256.hash(data: Data(scope.utf8)).map { String(format: "%02x", $0) }.joined()
                    let directory = try FileManager.default.url(for: .applicationSupportDirectory, in: .userDomainMask, appropriateFor: nil, create: true)
                    let runner = try DeviceToolRunner(transport: api, deviceID: registered.deviceId,
                        receiptFile: directory.appendingPathComponent("DeviceReceipts/\(hash).json"),
                        nonRepeatableTools: ["impo_create_reminder"])
                    deviceConnectionStatus = "iPhone connected · data is read only when you ask."
                    while !Task.isCancelled && deviceOperationID == token && useLiveBackend {
                        RewindEnergyMonitor.shared.count("devicePolls")
                        try await runner.poll(isEnabled: { [self] invocation in
                            await deviceToolAllowed(invocation.toolName, operation: token)
                        }) { [self] invocation in
                            try await executeDeviceInvocation(invocation, operation: token)
                        }
                        try await Task.sleep(for: .seconds(1))
                    }
                } catch {
                    guard !Task.isCancelled, deviceOperationID == token else { return }
                    deviceConnectionStatus = "iPhone connection paused. Reconnecting…"
                    try? await Task.sleep(for: .seconds(3))
                }
            }
        }
    }

    private func deviceToolAllowed(_ name: String, operation: UUID) -> Bool {
        deviceOperationID == operation && isForeground && useLiveBackend && availableDeviceTools.contains(name)
    }

    private func executeDeviceInvocation(_ invocation: PendingInvocation, operation: UUID) async throws -> DeviceToolExecutionResult {
        guard deviceOperationID == operation, isForeground, useLiveBackend, !Task.isCancelled else {
            throw CancellationError()
        }
        guard availableDeviceTools.contains(invocation.toolName) else {
            return DeviceToolExecutionResult(success: false, error: "permission_required")
        }
        deviceToolStatus = switch invocation.toolName {
        case "impo_list_calendar_events": "Reading your calendar…"
        case "impo_list_reminders": "Reading your reminders…"
        case "impo_create_reminder": "Adding a reminder…"
        case "impo_search_contacts": "Looking up your contacts…"
        case "impo_get_current_location": "Finding where you are…"
        default: "Reading the Health data you selected…"
        }
        let result = await deviceData.execute(toolName: invocation.toolName, input: invocation.input)
        if deviceOperationID == operation { deviceToolStatus = nil }
        if !result.success && (Task.isCancelled || result.error == "cancelled") { throw CancellationError() }
        return result
    }

    private func loadDemoMessages() {
        if let data = defaults.data(forKey: "instant.demoChat"), let saved = try? JSONDecoder().decode([ChatMessage].self, from: data) { messages = saved }
    }

    private func saveDemoMessages() { defaults.set(try? JSONEncoder().encode(messages), forKey: "instant.demoChat") }

    private func demoReply(to text: String) -> String {
        let lower = text.lowercased()
        if text.range(of: "[\\p{Han}]", options: .regularExpression) != nil {
            if text.contains("通讯录") || text.contains("短信") { return "现在是 Demo 模式，还没有读取你的通讯录，也不会发送短信。你可以先体验聊天、日程和任务的流程。" }
            return "我可以帮你梳理想法、安排一天，或者一起做个计划。这里先用示例回复体验流程。你想先从哪件事开始？"
        }
        if lower.contains("schedule") || lower.contains("calendar") { return "Let's make a little room in your day. In the demo calendar, you have a design catch-up at 10:30 and a free afternoon. What would you like to make time for?" }
        if lower.contains("work") || lower.contains("project") { return "Let's start with what matters most. What's one thing you'd like to move forward today? We can break it into a few small steps." }
        if lower.contains("health") { return "A gentler routine is a good place to start. Would you like to plan time for a walk, a workout, or a little more rest? No health data is connected in this demo." }
        if lower.contains("travel") { return "Somewhere new, or somewhere familiar? Tell me where you're thinking of going and we'll sketch out a plan." }
        if lower.contains("something else") { return "Sure, what's on your mind?" }
        if lower.contains("hello") || lower == "hi" { return "Hey! How's your day going?" }
        return "I'm here. We can turn that into a plan, start a conversation, or just talk it through. What would feel most helpful?"
    }
}

/// Failures worth reconnecting automatically: network drops, a stream cut off before its
/// finish, and gateway/unavailable responses. Anything else is reported to the user.
enum VoiceTranscriptionError: LocalizedError {
    case needsServer
    var errorDescription: String? { "Voice input needs the Impo server. Type your message instead." }
}

func isTransientNetworkError(_ error: any Error) -> Bool {
    if let url = error as? URLError { return url.code != .cancelled }
    if let stream = error as? StreamProtocolError { return stream == .incompleteStream }
    if let api = error as? InstantAPIError { return [502, 503, 504].contains(api.statusCode) }
    return false
}
