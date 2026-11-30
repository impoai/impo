import SwiftUI
import Observation
import AVFAudio
import InstantClient

private let libraryInk = InstantStyle.ink
private let libraryMuted = InstantStyle.muted
private let libraryAction = InstantStyle.forest

/// Settings groups follow the person, the open space and this device (contracts/settings.md).
struct SettingsView: View {
    enum Route: String, Identifiable {
        case account, family, aboutYou, sharedLinks, agent, model, usage, region, today, logins, notifications, privacy, voiceInput, appearance, phone, help, about, debug, energy
        var id: String { rawValue }
    }
    @Environment(AppModel.self) private var model
    @Environment(TodayModel.self) private var today
    @Environment(ClientPermissions.self) private var permissions
    var start: Route?
    var onBack: () -> Void
    @State private var sheet: Route?
    @State private var showReset = false
    @State private var confirmSignOut = false
    @State private var signingOut = false
    @State private var accountError: String?
    @State private var versionTaps = 0
    @State private var lastVersionTap = Date.distantPast
    @State private var debugNotice: String?
    @State private var countsLoading = true
    @State private var memoryTotal: Int?
    @State private var loginCount: Int?
    @State private var shareCount: Int?
    @State private var usage: SpaceUsage?
    @State private var personalPlan: AccountPlan?
    @State private var speechInput: String?
    @State private var push = PushNotifications.shared
    @AppStorage("impo.appearance") private var appearance = ImpoAppearance.system
    private var device: String { SettingsText.device(isPad: UIDevice.current.userInterfaceIdiom == .pad) }

    init(start: Route? = nil, onBack: @escaping () -> Void) {
        self.start = start; self.onBack = onBack
        _sheet = State(initialValue: start ?? Self.launchRoute)
    }
    var body: some View {
        ZStack {
            InstantBackground()
            VStack(spacing: 0) {
                if sheet == nil { BackHeader(title: "Settings", onBack: onBack).accessibilityIdentifier("settings.back") }
                else { Color.clear.frame(height: AppLayout.headerHeight).accessibilityHidden(true) }
                ScrollView {
                    VStack(alignment: .leading, spacing: AppSpace.s5) {
                        PageHeading(title: "Settings")
                        accountCard
                        spaceGroup
                        youGroup
                        deviceGroup
                        helpGroup
                        if model.usesRealAuth {
                            Button(role: .destructive) { confirmSignOut = true } label: {
                                Text("Sign out").font(AppFont.rowTitle).foregroundStyle(InstantStyle.destructive).frame(maxWidth: .infinity).padding(AppSpace.s4).contentShape(Rectangle())
                            }.buttonStyle(.plain).paperSurface().disabled(signingOut).accessibilityIdentifier("settings.signout")
                        }
                        if let accountError { Text(accountError).font(AppFont.meta).foregroundStyle(InstantStyle.destructive) }
                        VStack(spacing: AppSpace.s1) {
                            Text("\(ProductName.current) \(HelpAboutView.version)").font(AppFont.meta).foregroundStyle(libraryMuted)
                                .frame(minHeight: 44).contentShape(Rectangle()).onTapGesture { versionTapped() }
                            if let debugNotice { Text(debugNotice).font(AppFont.meta).foregroundStyle(libraryMuted) }
                        }.frame(maxWidth: .infinity).padding(.bottom, AppSpace.s5).accessibilityIdentifier("settings.version")
                    }.padding(.horizontal, AppLayout.pageInset).padding(.top, AppSpace.s1)
                }.scrollIndicators(.hidden)
            }.accessibilityHidden(sheet != nil)
        }
        .foregroundStyle(libraryInk).tint(libraryAction)
        .task(id: model.listeningScope) {
            countsLoading = true; memoryTotal = nil; loginCount = nil; shareCount = nil; usage = nil; personalPlan = nil; speechInput = nil
            await model.refreshMode(); await permissions.refreshStatus(); await push.refresh(); await today.loadSettings()
            await loadValues()
        }
        .syncs([SyncResource.memories, SyncResource.vault, SyncResource.profile, SyncResource.todaySettings]) { await loadValues() }
        .sheet(item: $sheet, onDismiss: { if start != nil { onBack() } else { Task { await loadValues() } } }) { route in
            Group {
                switch route {
                case .account: AccountSettingsView()
                case .family: FamilySettingsView()
                case .aboutYou: AboutYouView(openMainChat: { sheet = nil; model.selectedTab = 0; onBack() })
                case .sharedLinks: SharedLinksView()
                case .agent: YourAgentSettingsView()
                case .model: ModelSettingsView()
                case .usage: UsageSettingsView()
                case .region: LanguageRegionSettingsView()
                case .today: TodaySettingsView()
                case .logins: SettingsPage(title: "Saved logins", space: true) { SavedLoginsView(embedded: true) }
                case .notifications: NotificationsTodayView()
                case .privacy: AIDataSharingView()
                case .voiceInput: VoiceInputSettingsView()
                case .appearance: SettingsPage(title: "Appearance") { PanelScroll { AppearancePicker() } }
                case .phone: ThisPhoneView()
                case .help: HelpAboutView()
                case .about: AboutImpoView()
                case .debug: SettingsPage(title: "Debug") { ScrollView { debugSections.padding(AppLayout.pageInset) } }
                case .energy: ListeningDebugView()
                }
            }.swipeToDismiss()
        }
        .confirmationDialog("Sign out of Impo?", isPresented: $confirmSignOut, titleVisibility: .visible) {
            Button("Sign out", role: .destructive) { signOut() }; Button("Cancel", role: .cancel) {}
        } message: { Text("Your conversations and memories stay in your account. Rewinds still waiting to upload on this device resume when you sign back in.") }
        .confirmationDialog("Restart the welcome experience?", isPresented: $showReset, titleVisibility: .visible) {
            Button("Restart") { ["instant.demo.notes", "instant.demo.tasks"].forEach(UserDefaults.standard.removeObject(forKey:)); model.resetDemo(); onBack() }
            Button("Cancel", role: .cancel) {}
        }
    }
    private var accountCard: some View {
        let name = model.displayName.isEmpty ? "Account" : model.displayName
        return Button { sheet = .account } label: {
            HStack(spacing: AppSpace.s3) {
                Text(String(name.prefix(1)).uppercased()).font(AppFont.h3).foregroundStyle(InstantStyle.onForest)
                    .frame(width: 50, height: 50).background(InstantStyle.forest, in: Circle())
                VStack(alignment: .leading, spacing: 4) {
                    Text(name).font(AppFont.h3)
                    if let contact = model.accountPhone ?? model.accountContact { Text(contact).font(AppFont.bodySmall).foregroundStyle(libraryMuted) }
                }
                Spacer(minLength: 4)
                if personalPlan?.isPro == true { Text("PRO").font(AppFont.meta.weight(.semibold)).foregroundStyle(InstantStyle.onForest).padding(6).background(InstantStyle.forest, in: Capsule()) }
                ImpoIcon("chevron-right", size: 16).foregroundStyle(libraryMuted)
            }.padding(AppSpace.s4).contentShape(Rectangle())
        }.buttonStyle(.plain).paperSurface().accessibilityIdentifier("settings.account")
    }
    private var spaceGroup: some View {
        group(SettingsText.spaceHeader(family: model.activeFamilyName), footer: SettingsText.spaceFooter(family: model.activeFamilyName, members: model.activeOwnerID.flatMap(model.familyPeopleCount))) {
            row("Agent", value: model.agentTitle, icon: "sparkles", route: .agent)
            row("Model", value: model.modeLoaded ? model.modelSummary : "Loading…", icon: "gauge", route: .model)
            row("Usage", value: SettingsText.usage(usage, loading: countsLoading), icon: "chart-pie", route: .usage)
            row("Language & region", value: SettingsText.languages(model.region.confirmed?.languages ?? []), icon: "globe", route: .region)
            row(FeatureNames.moments, value: today.settings.map { $0.enabled ? "Suggestions on" : "Suggestions off" } ?? "Loading…", icon: "aperture", route: .today)
            row("Memory", value: memoryTotal == nil && countsLoading ? "Loading…" : SettingsText.memoryCount(memoryTotal), icon: "brain", route: .aboutYou)
            row("Saved logins", value: loginCount == nil && countsLoading ? "Loading…" : SettingsText.count(loginCount), icon: "key-round", route: .logins)
            row("Shared links", value: shareCount == nil && countsLoading ? "Loading…" : SettingsText.count(shareCount), icon: "link-2", route: .sharedLinks)
        }
    }
    private var youGroup: some View {
        group("You", footer: "Yours in every space and on all your devices.") {
            row("Notifications", value: SettingsText.notifications(push.loaded ? push.preferences : nil, family: model.familyShown, allowed: permissions.notification.map { [.authorized, .provisional, .ephemeral].contains($0) }, device: device), icon: "bell", route: .notifications)
            row("Privacy & AI data", value: model.aiConsent.map { $0 ? "Allowed" : "Not allowed" } ?? "Loading…", icon: "shield-check", route: .privacy)
            if let speechInput { row("Voice input", value: VoiceInputService.title(speechInput), icon: "mic", route: .voiceInput) }
            row("Group", value: familyDetail, icon: "users", route: .family)
        }
    }
    private var deviceGroup: some View {
        group(device, footer: SettingsText.deviceFooter(device)) {
            row("Appearance", value: appearance.title, icon: "contrast", route: .appearance)
            row("Permissions", value: permissionSummary, icon: "lock", route: .phone)
            Toggle(isOn: Binding(get: { UsageAnalytics.shared.enabled }, set: { UsageAnalytics.shared.setEnabled($0) })) {
                HStack(spacing: AppSpace.s3) { ImpoIcon("chart-column", size: 20).foregroundStyle(InstantStyle.icon); Text("Usage analytics").font(AppFont.rowTitle) }
            }.padding(.horizontal, AppSpace.s4).frame(minHeight: 54).accessibilityIdentifier("settings.analytics")
                .accessibilityHint("Optional. Shares screen visits and basic device information, without chat content, recordings or account details.")
            if SettingsText.showsDebug(enabled: model.debugMode) { row("Debug", icon: "wrench", route: .debug) }
        }
    }
    private var helpGroup: some View {
        group("Help") {
            row("Help & support", icon: "circle-help", route: .help)
            row("About Impo", value: "Apps and policies", icon: "info", route: .about)
        }
    }
    private var permissionSummary: String {
        var allowed: [String] = []
        if permissions.notification == .authorized || permissions.notification == .provisional || permissions.notification == .ephemeral { allowed.append("Notifications") }
        if AVAudioApplication.shared.recordPermission == .granted { allowed.append("Microphone") }
        if permissions.cityPermission == .authorized { allowed.append("Location") }
        if model.deviceData.canReadCalendar { allowed.append("Calendar") }
        if model.deviceData.canUseReminders { allowed.append("Reminders") }
        if model.deviceData.canReadContacts { allowed.append("Contacts") }
        return allowed.isEmpty ? "None allowed" : allowed.joined(separator: ", ")
    }
    private func group<Content: View>(_ title: String, footer: String? = nil, @ViewBuilder content: () -> Content) -> some View {
        VStack(alignment: .leading, spacing: AppSpace.s2) {
            Text(title).font(AppFont.bodySmall.weight(.semibold)).foregroundStyle(libraryMuted).padding(.horizontal, AppSpace.s2)
            VStack(spacing: 0) { content() }.paperSurface()
            if let footer { Text(footer).font(AppFont.meta).foregroundStyle(libraryMuted).padding(.horizontal, AppSpace.s2).fixedSize(horizontal: false, vertical: true) }
        }
    }
    private func row(_ title: String, value: String? = nil, icon: String, route: Route) -> some View {
        Button { sheet = route } label: {
            HStack(spacing: AppSpace.s3) {
                ImpoIcon(icon, size: 20).foregroundStyle(InstantStyle.icon).accessibilityHidden(true)
                Text(title).font(AppFont.rowTitle).fixedSize()
                Spacer(minLength: 4)
                if let value { Text(value).font(AppFont.bodySmall).foregroundStyle(libraryMuted).lineLimit(1).truncationMode(.tail) }
                ImpoIcon("chevron-right", size: 14).foregroundStyle(libraryMuted).accessibilityHidden(true)
            }.padding(.horizontal, AppSpace.s4).frame(minHeight: 54).contentShape(Rectangle())
        }.buttonStyle(RowPressStyle()).accessibilityIdentifier("settings.\(route.rawValue)")
    }
    private func loadValues() async {
        let scope = model.listeningScope
        guard let client = model.liveClient() else { countsLoading = false; return }
        async let memory = try? client.memorySummary()
        async let logins = try? client.vault()
        async let shares = try? client.shares()
        async let person = try? model.accountClient()?.profile()
        async let week = try? client.usage()
        let values = await (memory, logins, shares, person, week)
        guard !Task.isCancelled, model.listeningScope == scope else { return }
        countsLoading = false
        memoryTotal = values.0?.total; loginCount = values.1?.logins.count; shareCount = values.2?.count; personalPlan = values.3?.plan; usage = values.4
        if let person = values.3 { speechInput = person.speechInput }
    }
    private var familyDetail: String {
        if let owner = model.activeOwnerID {
            let name = model.activeFamilyName ?? FamilyText.family
            return model.familyPeopleCount(owner).map { "\(name) · \(FamilyText.people($0))" } ?? name
        }
        if let family = model.family.family { return "\(family.name) · \(FamilyText.people(family.members))" }
        if !model.family.invites.isEmpty { return "You have a group invite" }
        return model.family.canCreate ? "Create a group" : "Join a group with an invite code"
    }
    private static var launchRoute: Route? {
        #if DEBUG
        let args = ProcessInfo.processInfo.arguments
        if let index = args.firstIndex(of: "--settings-panel"), args.indices.contains(index + 1) {
            let value = args[index + 1]
            return ["about-you": .aboutYou, "memory": .aboutYou, "language-region": .region, "saved-logins": .logins, "privacy-ai-data": .privacy][value] ?? Route(rawValue: value)
        }
        #endif
        return nil
    }
    private func versionTapped() {
        let now = Date()
        versionTaps = now.timeIntervalSince(lastVersionTap) < 2 ? versionTaps + 1 : 1
        lastVersionTap = now
        guard versionTaps >= 7 else { return }
        versionTaps = 0
        withAnimation(.easeInOut(duration: 0.2)) {
            model.debugMode.toggle()
            debugNotice = model.debugMode ? "Debug mode on" : "Debug mode off"
        }
        UIImpactFeedbackGenerator(style: .medium).impactOccurred()
    }

    private func signOut() {
        signingOut = true
        accountError = nil
        Task {
            do { try await model.signOut() }
            catch { accountError = "Couldn't sign out. Check your connection and try again." }
            signingOut = false
        }
    }

    /// Previews and developer tools. Visible only in Debug mode.
    @ViewBuilder private var debugSections: some View {
        @Bindable var model = model
        sectionLabel("Debug")
        LibraryCard {
            VStack(alignment: .leading, spacing: AppSpace.s4) {
                // Diagnostics live behind Debug mode (seven taps on the Settings version line), never in the everyday list.
                Toggle("Show frame rate and memory", isOn: $model.performanceOverlay)
                    .frame(minHeight: 44)
                    .accessibilityIdentifier("settings.performanceOverlay")
                Text("Under each reply, Debug mode also shows its model, tokens (with cached) and credits.")
                    .font(AppFont.meta).foregroundStyle(libraryMuted)
                divider
                settingsRow("Energy diagnostics", detail: "Battery, CPU and device logs") { sheet = .energy }
                    .accessibilityIdentifier("settings.energy")
                #if DEBUG
                // Development builds only, as on Android: a release build always uses the production service.
                divider
                Toggle("Use local API server", isOn: $model.useLiveBackend)
                    .accessibilityIdentifier("settings.backend")
                    .onChange(of: model.useLiveBackend) { _, _ in model.persistProfile() }
                TextField("http://127.0.0.1:3001", text: $model.backendURL)
                    .textContentType(.URL).keyboardType(.URL).textInputAutocapitalization(.never).autocorrectionDisabled()
                    .font(AppFont.bodySmall).padding(AppSpace.s3).paperSurface(cornerRadius: 12)
                    .accessibilityIdentifier("settings.backendURL")
                    .onSubmit { model.persistProfile() }
                    .onChange(of: model.backendURL) { _, _ in model.persistProfile() }
                Text("Chat connects to your Impo API server. API keys stay on that server.")
                    .font(AppFont.meta).foregroundStyle(libraryMuted)
                #endif
                divider
                #if DEBUG
                // It resets to the offline demo, which only a development build can leave.
                Button("Restart welcome experience") { showReset = true }
                    .font(AppFont.ui).foregroundStyle(libraryAction).frame(minHeight: 44)
                    .accessibilityIdentifier("settings.restart")
                #endif
                Button("Turn off Debug mode") { withAnimation { model.debugMode = false; debugNotice = nil } }
                    .font(AppFont.ui).foregroundStyle(libraryMuted).frame(minHeight: 44)
                    .accessibilityIdentifier("settings.debug-off")
            }.padding(AppSpace.s4)
        }
    }

    private var divider: some View { Rectangle().fill(InstantStyle.border).frame(height: AppLayout.hairline) }
    private func sectionLabel(_ title: String) -> some View { SectionEyebrow(text: title) }
    private func settingsRow(_ title: String, detail: String? = nil, action: @escaping () -> Void) -> some View {
        Button(action: action) { ListRowLabel(icon: nil, title: title, detail: detail, trailing: "chevron.right") }.buttonStyle(RowPressStyle())
    }
}

/// The Rewind tab: sessions, notes and recordings.
struct MemoriesView: View {
    @Environment(\.primaryPageActive) private var pageActive
    @Environment(ListeningModel.self) private var listening
    @Environment(AppModel.self) private var model

    var body: some View {
        EchoSessionsLibrary {
            Button { listening.toggle() } label: {
                ImpoLabel(listening.isStarting ? "Cancel" : listening.isListening ? "Stop Rewind" : "Start Rewind",
                          icon: listening.isStarting ? "x" : listening.isListening ? "square" : "rewind")
            }.buttonStyle(PrimaryButtonStyle())
                .accessibilityLabel(listening.isStarting ? "Cancel microphone setup" : listening.isListening ? "Stop Rewind" : "Start Rewind")
                .accessibilityIdentifier("memories.listening.toggle")
        }
        .foregroundStyle(libraryInk)
        .onAppear { showRequestedRecording() }
        .onChange(of: pageActive) { _, active in if active { showRequestedRecording() } }
        .onChange(of: model.transcriptNavigationID) { _, _ in showRequestedRecording() }
    }

    private func showRequestedRecording() {
        guard pageActive, model.echoNavigationPending else { return }
        model.echoNavigationPending = false
    }
}

/// Settings → About you → Memories: what the agent remembers, by category.
struct AboutYouMemories: View {
    @Environment(AppModel.self) private var model
    @Environment(MemoriesModel.self) private var memories
    var openMainChat: () -> Void
    @State private var detail: MemoryDetail?

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: AppSpace.s4) {
                Button { detail = .profile } label: { profileCard }.buttonStyle(.plain).accessibilityIdentifier("memories.profile")
                if let error = memories.error { Text(error).font(AppFont.bodySmall).foregroundStyle(InstantStyle.accent) }
                Text("All Memories").font(AppFont.h2).padding(.horizontal, AppSpace.s2).padding(.top, AppSpace.s2)
                Button { detail = .category(.health) } label: { healthCard }.buttonStyle(.plain).accessibilityIdentifier("memories.category.health")
                LazyVGrid(columns: [GridItem(.flexible(), spacing: AppSpace.s2), GridItem(.flexible(), spacing: AppSpace.s2)], spacing: AppSpace.s2) {
                    ForEach(MemoryCategoryInfo.folders) { folder($0) }
                }
                Button(action: openMainChat) {
                    HStack(spacing: AppSpace.s3) {
                        ImpoIcon("plus", size: 20)
                        Text("Tell \(model.agentReference) more about you…").font(AppFont.ui).lineLimit(1).minimumScaleFactor(0.85)
                        Spacer(minLength: 0)
                        ImpoIcon("bubble.left", size: 18)
                    }.foregroundStyle(libraryInk).padding(AppSpace.s4)
                        .instantGlass(cornerRadius: 28)
                }.buttonStyle(.plain).accessibilityIdentifier("memories.compose")
                Text(memories.isLive ? "\(model.assistantName) updates these each night from your conversations and Rewind." : "Memories appear here once \(model.assistantName) is connected.")
                    .font(AppFont.meta).foregroundStyle(libraryMuted).frame(maxWidth: .infinity).multilineTextAlignment(.center)
            }.padding(.horizontal, AppSpace.s4).padding(.bottom, AppSpace.s6)
        }.scrollIndicators(.hidden)
            .refreshable { await memories.refresh() }
            .task { await memories.refresh() }
            .syncs([SyncResource.memories]) { await memories.refresh() }
            .foregroundStyle(libraryInk)
            .fullScreenCover(item: $detail) { destination in
                Group {
                    switch destination {
                    case .profile: ProfileDetailView()
                    case .category(let info): MemoryCategoryView(info: info)
                    }
                }.swipeToDismiss()
            }
    }

    /// The newest facts about the user and their preferences.
    private var highlights: [Memory] {
        let personal = memories.pages[MemoryCategoryInfo.personal.id] ?? [], preferences = memories.pages[MemoryCategoryInfo.preferences.id] ?? []
        var seen = Set<String>()
        return (personal.prefix(2) + preferences.prefix(2)).filter { seen.insert($0.id).inserted }
    }

    private var profileCard: some View {
        LibraryCard {
            VStack(alignment: .leading, spacing: AppSpace.s3) {
                ImpoIcon("crown.fill").foregroundStyle(InstantStyle.accent)
                Text("What I know about \(model.nameOrYou)").font(AppFont.h2)
                VStack(alignment: .leading, spacing: AppSpace.s2) {
                    if highlights.isEmpty {
                        if !model.displayName.isEmpty { Text("•  Name: \(model.displayName)") }
                        Text("•  Nothing yet. Chat with \(model.assistantName) and it will start to learn.")
                    } else {
                        ForEach(highlights) { Text("•  \($0.content)").lineLimit(2) }
                    }
                }.font(AppFont.bodySmall).foregroundStyle(libraryMuted)
                Text("View more").font(AppFont.body).foregroundStyle(libraryAction).padding(.top, AppSpace.s1)
            }.frame(maxWidth: .infinity, alignment: .leading).padding(AppSpace.s5)
        }
    }

    private var healthCard: some View {
        let health = memories.pages[MemoryCategoryInfo.health.id] ?? []
        return LibraryCard {
            VStack(alignment: .leading, spacing: AppSpace.s2) {
                HStack {
                    ImpoIcon("heart.fill", size: 13).foregroundStyle(InstantStyle.forest)
                        .frame(width: 30, height: 30).background(InstantStyle.sage.opacity(0.4), in: RoundedRectangle(cornerRadius: 9))
                    Spacer()
                    Text(itemCount(memories.count("health"))).font(AppFont.meta).foregroundStyle(libraryMuted)
                }
                Text("Health").font(AppFont.h2)
                if health.isEmpty {
                    Text("Allergies, diet, exercise and sleep you mention will be kept here.").font(AppFont.bodySmall).foregroundStyle(libraryMuted)
                } else {
                    VStack(alignment: .leading, spacing: AppSpace.s1) {
                        ForEach(health.prefix(3)) { Text("•  \($0.content)").lineLimit(2) }
                    }.font(AppFont.bodySmall).foregroundStyle(libraryMuted)
                }
            }.padding(AppSpace.s4)
        }
    }

    private func folder(_ info: MemoryCategoryInfo) -> some View {
        let count = memories.count(info.id)
        return Button { detail = .category(info) } label: {
            LibraryCard {
                VStack(alignment: .leading, spacing: AppSpace.s2) {
                    ImpoIcon(info.symbol, size: 26)
                        .foregroundStyle(InstantStyle.forest, InstantStyle.accent.opacity(0.55))
                        .frame(height: 34)
                    Text(info.id == MemoryCategoryInfo.personal.id ? "About \(model.nameOrYou)" : info.title)
                        .font(AppFont.body.weight(.regular)).lineLimit(2).frame(minHeight: 44, alignment: .bottomLeading)
                    Text(itemCount(count)).font(AppFont.scaled(13)).foregroundStyle(libraryMuted)
                }.frame(maxWidth: .infinity, minHeight: 114, alignment: .leading).padding(AppSpace.s4)
            }.opacity(count == 0 ? 0.6 : 1)
        }.buttonStyle(.plain).accessibilityIdentifier("memories.category.\(info.id)")
    }
}

private func itemCount(_ count: Int) -> String { "\(count) \(count == 1 ? "Item" : "Items")" }

/// The facts about the user and their preferences. The name, links and city are edited in About you → Profile.
private struct ProfileDetailView: View {
    @Environment(AppModel.self) private var model
    @Environment(MemoriesModel.self) private var memories
    @Environment(\.dismiss) private var dismiss
    var body: some View {
        LibrarySheet(title: "", onBack: { dismiss() }) {
            VStack(alignment: .leading, spacing: AppSpace.s5) {
                PageHeading(title: "What I know about \(model.nameOrYou)")
                MemoryList(info: .personal, title: "About \(model.nameOrYou)")
                MemoryList(info: .preferences, title: "Preferences")
            }
        }.task {
            await memories.load(MemoryCategoryInfo.personal.id)
            await memories.load(MemoryCategoryInfo.preferences.id)
        }
        .syncs([SyncResource.memories]) {
            await memories.load(MemoryCategoryInfo.personal.id)
            await memories.load(MemoryCategoryInfo.preferences.id)
        }
    }
}

private enum MemoryDetail: Identifiable, Hashable {
    case profile
    case category(MemoryCategoryInfo)
    var id: String { switch self { case .profile: "profile"; case .category(let info): info.id } }
}

private struct MemoryCategoryView: View {
    @Environment(AppModel.self) private var model
    @Environment(MemoriesModel.self) private var memories
    @Environment(\.dismiss) private var dismiss
    let info: MemoryCategoryInfo
    var body: some View {
        LibrarySheet(title: info.id == MemoryCategoryInfo.personal.id ? "About \(model.nameOrYou)" : info.title, onBack: { dismiss() }) {
            // The list is the sheet scroll view's direct child so its lazy stack keeps only nearby memories.
            MemoryList(info: info, title: nil)
        }.task { await memories.load(info.id) }
            .syncs([SyncResource.memories]) { await memories.load(info.id) }
            .refreshable { await memories.load(info.id) }
    }
}

extension MemoryList where Footer == EmptyView {
    init(info: MemoryCategoryInfo, title: String?) { self.init(info: info, title: title) { EmptyView() } }
}
/// One category's memories, newest first, with paging and forgetting, then an optional footer row.
private struct MemoryList<Footer: View>: View {
    @Environment(AppModel.self) private var model
    @Environment(MemoriesModel.self) private var memories
    let info: MemoryCategoryInfo
    let title: String?
    @ViewBuilder var footer: Footer
    @State private var forgetting: Memory?
    @State private var echoSource: ListeningSegment?
    @State private var loadingEcho = false
    @State private var echoError: String?
    private var items: [Memory] { memories.pages[info.id] ?? [] }
    var body: some View {
        // Lazy: a category can hold hundreds of memories. LibrarySheet's scroll view sizes it directly.
        LazyVStack(alignment: .leading, spacing: AppSpace.s3) {
            if let title { Text(title).font(AppFont.h2).padding(.top, AppSpace.s1).accessibilityAddTraits(.isHeader) }
            if let echoError { Text(echoError).font(AppFont.meta).foregroundStyle(InstantStyle.accent) }
            if items.isEmpty && !memories.loading.contains(info.id) {
                Text(memories.isLive ? "Nothing here yet. \(model.assistantName) adds memories after your conversations and Rewinds."
                     : "Memories appear here once \(model.assistantName) is connected.")
                    .foregroundStyle(libraryMuted).padding(.vertical, AppSpace.s3).accessibilityIdentifier("memories.empty")
            }
            ForEach(items) { memory in
                VStack(alignment: .leading, spacing: 0) {
                    VStack(alignment: .leading, spacing: AppSpace.s2) {
                        Text(memory.content).font(AppFont.body).fixedSize(horizontal: false, vertical: true)
                        let others = memory.categories.filter { $0 != info.id }.map { MemoryCategoryInfo.named($0).title }
                        if !others.isEmpty { Text(others.joined(separator: " · ")).font(AppFont.meta).foregroundStyle(InstantStyle.forest) }
                        let echoes = Array(Set(memory.sourceIds.filter { $0.hasPrefix("echo:") }.compactMap { $0.dropFirst(5).split(separator: ":").first.map(String.init) })).sorted()
                        if !echoes.isEmpty {
                            Button { openEcho(Array(echoes.prefix(20))) } label: {
                                ImpoLabel(echoes.count == 1 ? "From Rewind" : "From \(echoes.count) Rewinds", icon: "rewind")
                                    .font(AppFont.meta).frame(minHeight: 32)
                            }.foregroundStyle(libraryAction).disabled(loadingEcho).accessibilityIdentifier("memory.echo-source")
                        }
                        HStack {
                            Text(caption(memory)).font(AppFont.meta).foregroundStyle(libraryMuted)
                            Spacer()
                            Button(role: .destructive) { forgetting = memory } label: {
                                ImpoIcon("trash-2", size: 17).foregroundStyle(InstantStyle.iconStrong).frame(width: 44, height: 44).contentShape(Rectangle())
                            }
                                .accessibilityLabel("Forget this memory").accessibilityIdentifier("memory.forget")
                        }
                    }.frame(maxWidth: .infinity, alignment: .leading).padding(.top, AppSpace.s3).padding(.bottom, AppSpace.s2)
                    Rectangle().fill(InstantStyle.border).frame(height: 1)
                }.accessibilityElement(children: .contain).accessibilityIdentifier("memory.row")
            }
            if memories.hasMore(info.id) {
                Button("Show more") { Task { await memories.load(info.id, more: true) } }.foregroundStyle(libraryAction)
            }
            footer
        }
        .fullScreenCover(item: $echoSource) { ListeningTranscriptDetail(segment: $0).swipeToDismiss() }
        .confirmationDialog("Forget this memory?", isPresented: Binding(get: { forgetting != nil }, set: { if !$0 { forgetting = nil } }), titleVisibility: .visible) {
            Button("Forget", role: .destructive) { if let memory = forgetting { Task { await memories.forget(memory) } } }
        } message: { Text("\(model.assistantName) will no longer remember this.") }
    }
    private func caption(_ memory: Memory) -> String {
        var parts: [String] = []
        if let date = memoryDate(memory.updatedAt) { parts.append("Updated \(date.formatted(date: .abbreviated, time: .omitted))") }
        if let expires = memory.expiresAt.flatMap(memoryDate) { parts.append("Until \(expires.formatted(date: .abbreviated, time: .omitted))") }
        if memory.sourceIds.contains(where: { $0.hasPrefix("chat:") }) { parts.append("From chat") }
        return parts.joined(separator: " · ")
    }

    /// Memories cite the recordings they came from; open the newest one that still exists.
    private func openEcho(_ ids: [String]) {
        guard let client = model.listeningClient() else { echoError = "Sign in to open Rewinds."; return }
        loadingEcho = true
        echoError = nil
        Task {
            defer { loadingEcho = false }
            do {
                let records = try await client.listeningRecords(ids: ids)
                if let latest = records.max(by: { $0.recordedAt < $1.recordedAt }) { echoSource = latest }
                else { echoError = "That Rewind was deleted." }
            } catch { echoError = "Couldn't open this Rewind. Try again." }
        }
    }
}

private func memoryDate(_ value: String) -> Date? { ServerDate.parse(value) }

/// Settings names what belongs to the open space: the person's own in Personal, the Family's in a Family.
enum SettingsText {
    static func spaceHeader(family: String?) -> String { family.map { "Group space · \($0)" } ?? "Your space" }
    static func spaceFooter(family: String?, members: Int?) -> String {
        guard let family else { return "Only you see and change these. Switch spaces in the sidebar." }
        let count = members.map { " (\($0) people)" } ?? ""
        return "Everyone in \(family)\(count) sees and changes these."
    }
    static func device(isPad: Bool) -> String {
        #if targetEnvironment(macCatalyst)
        "This Mac"
        #else
        isPad ? "This iPad" : "This iPhone"
        #endif
    }
    static func deviceFooter(_ device: String) -> String { "Only " + device.prefix(1).lowercased() + device.dropFirst() + "." }
    static func count(_ count: Int?) -> String { count.map { $0 == 0 ? "None" : String($0) } ?? "Unavailable" }
    static func memoryCount(_ count: Int?) -> String {
        guard let count else { return "Unavailable" }
        return count == 0 ? "No memories" : "\(count) \(count == 1 ? "memory" : "memories")"
    }
    static func usage(_ usage: SpaceUsage?, loading: Bool) -> String {
        if let usage { return "\(usage.percent)% used" }
        return loading ? "Loading…" : "Unavailable"
    }
    static func usageResets(_ resetsAt: String, timeZone: TimeZone = .current, locale: Locale = .current) -> String? {
        guard let date = ServerDate.parse(resetsAt) else { return nil }
        let key = "\(locale.identifier)|\(timeZone.identifier)"
        let weekday = CachedFormatter.formatter("usage.weekday|" + key) { () -> DateFormatter in
            let formatter = DateFormatter(); formatter.locale = locale; formatter.timeZone = timeZone
            formatter.setLocalizedDateFormatFromTemplate("EEEE"); return formatter
        }
        let time = CachedFormatter.formatter("usage.time|" + key) { () -> DateFormatter in
            let formatter = DateFormatter(); formatter.locale = locale; formatter.timeZone = timeZone
            formatter.dateStyle = .none; formatter.timeStyle = .short; return formatter
        }
        return "Resets \(weekday.string(from: date)) \(time.string(from: date))"
    }
    static func usageFooter(pro: Bool, group: Bool = false) -> String {
        if group { return "The group owner's Personal space and all their groups share this subscription and weekly allowance." }
        return FamilyText.sharedBilling + (pro ? "" : " Impo Pro includes more every week.")
    }
    static func languages(_ tags: [String]) -> String { tags.isEmpty ? "Not set" : tags.map(AccountLanguages.name).joined(separator: ", ") }
    static func showsPublicLinks(family: Bool) -> Bool { !family }
    static func showsDebug(enabled: Bool) -> Bool { enabled }
    static func notifications(_ preferences: NotificationPreferences?, family: Bool, allowed: Bool?, device: String) -> String {
        guard let allowed else { return "Loading…" }
        if !allowed { return "Off on " + device.prefix(1).lowercased() + device.dropFirst() }
        guard let preferences else { return "Loading…" }
        let categories = NotificationCategory.allCases.filter { $0 != .family || family }
        let enabled = categories.filter { preferences[$0] }.count
        return enabled == 0 ? "All off" : enabled == categories.count ? "All on" : "Some off"
    }
    static func originLabel(origin: String?, label: String) -> String { origin == "profile" ? "Memory" : label }
    /// "Join a Family" shows for a signed-in person the server shows no Family to: they are in none and have no
    /// invite. Someone it shows Family to has the Family row, whose page has the code entry too.
    static func showsJoin(live: Bool, familyEnabled: Bool) -> Bool { live && !familyEnabled }
    static func about(family: String?) -> String { "Memory" }
    static func aboutDetail(agent: String, family: String?) -> String {
        family == nil ? "What \(agent) knows about you, your languages and your saved logins"
            : "What \(agent) knows about the group, and its languages and city, shared with everyone in it"
    }
    static func linksDetail(family: String?) -> String {
        family == nil ? "Public links to your replies, Rewinds and posts" : "Public links to the group's replies, Rewinds and posts"
    }
    static func agent(family: String?) -> String { "Agent" }
    static func agentIntro(family: String?) -> String {
        family.map { "Choose an avatar for impo in \($0)." } ?? "Choose an avatar for impo."
    }
    static func aboutIntro(agent: String, family: String?) -> String {
        family.map { FamilyText.aboutNote($0) } ?? "What \(agent) understands about you. Correct anything that is wrong."
    }
}

struct LibraryConnectionsView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    var body: some View {
        LibrarySheet(title: "Connections", space: model.activeFamilyName, onBack: { dismiss() }) {
            VStack(alignment: .leading, spacing: AppSpace.s4) {
                // A connection made while a Family is open is the Family's: say so before anything is connected.
                FamilySpaceNote(text: FamilyText.connectionsNote)
                PageHeading(title: "Make a little more possible.",
                            subtitle: "Choose what your agent can read on this iPhone and from connected accounts. When you ask, the relevant results are sent to Impo and its AI service to answer you.")
                // Connections that stopped working are urgent: say how many, and show them first.
                if let notice = model.connectors.attentionNotice {
                    Text(notice).font(AppFont.ui.weight(.semibold)).foregroundStyle(InstantStyle.record)
                        .accessibilityIdentifier("connection.attention")
                    ConnectorsSection()
                }
                DeviceAccessCard(kind: "calendar")
                DeviceAccessCard(kind: "reminders")
                DeviceAccessCard(kind: "contacts")
                if model.connectors.attentionNotice == nil { ConnectorsSection() }
                ImpoLabel("Messages", icon: "message.fill").font(AppFont.h3).padding(.top, AppSpace.s3)
                Text("iOS does not give Impo access to your existing SMS or iMessage history. You can paste a message into the conversation for help.")
                    .font(AppFont.bodySmall).foregroundStyle(libraryMuted).accessibilityIdentifier("connection.messages.unavailable")
                if model.useLiveBackend {
                    Text(model.deviceConnectionStatus).font(AppFont.meta).foregroundStyle(libraryMuted)
                } else {
                    Text(model.debugMode ? "Live chat is needed to ask about your device data. Enable your local server in Settings → Debug." : "Sign in to ask about your device data.")
                        .font(AppFont.meta).foregroundStyle(libraryMuted)
                }
            }
        }.onAppear {
            model.deviceData.refreshAuthorizationStatus()
            model.refreshConnectors()
        }
    }
}

private struct LibrarySheet<Content: View>: View {
    let title: String
    var space: String? = nil
    let onBack: () -> Void
    @ViewBuilder var content: Content
    var body: some View {
        ZStack {
            InstantBackground()
            VStack(spacing: 0) {
                BackHeader(title: title, onBack: onBack, space: space, wrapsTitle: true)
                ScrollView { content.padding(.horizontal, AppLayout.pageInset).padding(.top, AppSpace.s2).padding(.bottom, AppSpace.s8) }.scrollIndicators(.hidden)
            }.padding(.top, AppSpace.s2)
        }.foregroundStyle(libraryInk).tint(libraryAction).presentationDragIndicator(.visible)
    }
}

// Page content keeps its own inset; paper surfaces remain distinct from glass tools.
private struct LibraryCard<Content: View>: View {
    @ViewBuilder var content: Content
    var body: some View {
        content.frame(maxWidth: .infinity, alignment: .leading)
            .paperSurface()
    }
}
