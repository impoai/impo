import SwiftUI
import UIKit
import Observation
import AVFAudio
import InstantClient
#if os(iOS) && !targetEnvironment(macCatalyst)
import MiniGameCatalog
#endif

private let libraryInk = InstantStyle.ink
private let libraryMuted = InstantStyle.muted
private let libraryAction = InstantStyle.forest

/// Settings groups follow the person, the open space and this device (contracts/settings.md).
struct SettingsView: View {
    enum Route: String, Identifiable {
        case account, plan, family, aboutYou, sharedLinks, model, usage, today, logins, notifications, privacy, voiceInput, stickers, appearance, phone, storage, appUpdates, help, about, debug, energy
        var id: String { rawValue }
    }
    @Environment(AppModel.self) private var model
    @Environment(ClientPermissions.self) private var permissions
    var start: Route?
    var onBack: () -> Void
    private var selection: Binding<Route?>?
    private var column = false
    private var panel: Route?
    @State private var sheet: Route?
    @State private var confirmSignOut = false
    @State private var push = PushNotifications.shared
    @State private var appUpdate = AppUpdate.shared
    @AppStorage("impo.appearance") private var appearance = ImpoAppearance.system
    @AppStorage(AutoRead.key) private var autoRead = false
    private var device: String { SettingsText.device(isPad: UIDevice.current.userInterfaceIdiom == .pad) }

    init(start: Route? = nil, selection: Binding<Route?>? = nil, column: Bool = false, onBack: @escaping () -> Void) {
        self.start = start; self.onBack = onBack
        self.selection = selection; self.column = column
        _sheet = State(initialValue: start ?? Self.launchRoute)
    }

    init(panel: Route, onBack: @escaping () -> Void) {
        self.panel = panel
        self.onBack = onBack
    }

    private var selected: Binding<Route?> { selection ?? $sheet }

    var body: some View {
        if let panel {
            settingsPanel(panel).sheet(item: $sheet) { route in settingsPanel(route).swipeToDismiss() }
        }
        else { menu }
    }

    private var menu: some View {
        let presented = column ? Binding<Route?>.constant(nil) : selected
        return ZStack {
            InstantBackground()
            VStack(spacing: 0) {
                if !column {
                    if presented.wrappedValue == nil { BackHeader(title: String(localized: "Settings"), onBack: onBack).accessibilityIdentifier("settings.back") }
                    else { Color.clear.frame(height: AppLayout.headerHeight).accessibilityHidden(true) }
                }
                ScrollView {
                    VStack(alignment: .leading, spacing: AppSpace.s5) {
                        PageHeading(title: String(localized: "Settings"))
                        accountCard
                        row(String(localized: "Impo Pro"), value: SettingsText.planTier(model.personalPlan), icon: "crown", route: .plan)
                            .paperSurface()
                        youGroup
                        deviceGroup
                        helpGroup
                        if model.usesRealAuth {
                            Button(role: .destructive) { confirmSignOut = true } label: {
                                Text("Sign out").font(AppFont.rowTitle).foregroundStyle(InstantStyle.destructive).frame(maxWidth: .infinity).padding(AppSpace.s4).contentShape(Rectangle())
                            }.buttonStyle(.plain).paperSurface().accessibilityIdentifier("settings.signout")
                        }
                        Text("\(ProductName.current) \(HelpAboutView.version)").font(AppFont.meta).foregroundStyle(libraryMuted)
                            .frame(minHeight: 44).frame(maxWidth: .infinity).padding(.bottom, AppSpace.s5).accessibilityIdentifier("settings.version")
                    }.padding(.horizontal, AppLayout.pageInset).padding(.top, AppSpace.s1)
                }.scrollIndicators(.hidden)
            }.accessibilityHidden(presented.wrappedValue != nil)
        }
        .foregroundStyle(libraryInk).tint(libraryAction)
        .task(id: model.listeningAuthorizationID) {
            async let permissionStatus: Void = permissions.refreshStatus()
            async let notificationPreferences: Void = push.refresh()
            await loadValues()
            _ = await (permissionStatus, notificationPreferences)
        }
        .onChange(of: column ? selected.wrappedValue : nil) { old, _ in
            if old != nil { Task { await loadValues() } }
        }
        .syncs([SyncResource.profile]) { await loadValues() }
        .sheet(item: presented, onDismiss: { if start != nil { onBack() } else { Task { await loadValues() } } }) { route in
            settingsPanel(route).swipeToDismiss(enabled: route != .family && route != .aboutYou)
        }
        .confirmationDialog("Sign out of Impo?", isPresented: $confirmSignOut, titleVisibility: .visible) {
            Button("Sign out", role: .destructive) { model.signOut() }; Button("Cancel", role: .cancel) {}
        } message: { Text("Your chats, tasks and memories stay in your account. Signing out stops a Rewind that is on.") }
    }
    @ViewBuilder private func settingsPanel(_ route: Route) -> some View {
        switch route {
        case .account: AccountSettingsView()
        case .plan: PlanSettingsView(onBack: panel == nil ? nil : onBack)
        case .family: FamilySettingsView(allowsModalBack: panel == nil)
        case .aboutYou: AboutYouView(openMainChat: { selected.wrappedValue = nil; model.openGroupPage() },
                                     onBack: panel == nil ? nil : onBack)
        case .sharedLinks: SharedLinksView()
        case .model: ModelSettingsView()
        case .usage: UsageSettingsView()
        case .today: TodaySettingsView()
        case .logins: SettingsPage(title: String(localized: "Saved logins"), space: true) { SavedLoginsView(embedded: true) }
        case .notifications: NotificationsTodayView()
        case .privacy: AIDataSharingView()
        case .voiceInput: VoiceInputSettingsView()
        case .stickers: StickerManager { if panel == nil { selected.wrappedValue = nil } else { onBack() } }
        case .appearance: SettingsPage(title: String(localized: "Appearance")) { PanelScroll { AppearancePicker() } }
        case .phone: ThisPhoneView()
        case .storage: StorageSettingsView()
        case .appUpdates: AppUpdatesView()
        case .help: HelpAboutView()
        case .about: AboutImpoView(onBack: panel == nil ? nil : onBack, onReset: onBack)
        case .debug: DebugSettingsView(onReset: onBack)
        case .energy: ListeningDebugView()
        }
    }

    private var accountCard: some View {
        let name = model.displayName.isEmpty ? String(localized: "Account") : model.displayName
        return Button { selected.wrappedValue = .account } label: {
            HStack(spacing: AppSpace.s3) {
                PersonAvatar(name: name, imageURL: nil, size: 50, isSelf: true)
                VStack(alignment: .leading, spacing: 4) {
                    Text(name).font(AppFont.h3)
                    if let contact = model.accountPhone ?? model.accountContact { Text(contact).font(AppFont.bodySmall).foregroundStyle(libraryMuted) }
                }
                Spacer(minLength: 4)
                if model.personalPlan?.isPro == true { Text("PRO").font(AppFont.meta.weight(.semibold)).foregroundStyle(InstantStyle.onForest).padding(6).background(InstantStyle.forest, in: Capsule()) }
                ImpoIcon("chevron-right", size: 16).foregroundStyle(libraryMuted)
            }.padding(AppSpace.s4)
                .background(column && selected.wrappedValue == .account ? InstantStyle.accentMuted : .clear,
                            in: RoundedRectangle(cornerRadius: AppRadii.md))
                .contentShape(Rectangle())
        }.buttonStyle(.plain).paperSurface()
            .accessibilityAddTraits(column && selected.wrappedValue == .account ? .isSelected : [])
            .accessibilityIdentifier("settings.account")
    }
    private var youGroup: some View {
        group(String(localized: "You"), footer: String(localized: "Yours in every space and on all your devices.")) {
            row(String(localized: "Notifications"), value: SettingsText.notifications(push.loaded ? push.preferences : nil, family: model.familyShown, allowed: permissions.notification.map { [.authorized, .provisional, .ephemeral].contains($0) }, device: device), icon: "bell", route: .notifications)
            row(String(localized: "Privacy & AI data"), value: model.aiConsent.map { $0 ? String(localized: "Allowed") : String(localized: "Not allowed") } ?? String(localized: "Loading…"), icon: "shield-check", route: .privacy)
            row(String(localized: "Voice input"), value: model.personalSpeechInput.map(VoiceInputService.title), icon: "mic", route: .voiceInput)
            row(String(localized: "My stickers"), value: stickerCount, icon: "smile", route: .stickers)
                .task { await StickerStore.shared.loadSaved() }
        }
    }
    private var deviceGroup: some View {
        group(device, footer: SettingsText.deviceFooter(device)) {
            appLanguageRow
            row(String(localized: "Appearance"), value: appearance.title, icon: "contrast", route: .appearance)
            autoReadRow
            row(String(localized: "Permissions"), value: permissionSummary, icon: "lock", route: .phone)
            row(String(localized: "Storage"), icon: "folder", route: .storage)
            #if !targetEnvironment(macCatalyst)
            row(String(localized: "App updates"), value: updateValue, icon: "download", route: .appUpdates)
            #endif
        }
    }
    private var stickerCount: String? {
        let store = StickerStore.shared
        return store.saved.isEmpty ? nil : "\(store.saved.count) / \(store.savedLimit)"
    }
    private var updateValue: String {
        if appUpdate.supportsUpdates != false, let version = appUpdate.availableVersion {
            return String(localized: "\(version) available")
        }
        return appUpdate.currentVersion
    }
    private var autoReadRow: some View {
        Toggle(isOn: Binding(get: { autoRead }, set: { enabled in
            guard autoRead != enabled else { return }
            Haptics.tap()
            autoRead = enabled
            if !enabled { ReadAloudPlayer.shared.stop() }
            UIAccessibility.post(notification: .announcement, argument: AutoRead.notice(on: enabled))
        })) {
            HStack(spacing: AppSpace.s3) {
                ImpoIcon("volume-2", size: 20).foregroundStyle(InstantStyle.icon).accessibilityHidden(true)
                Text(AutoRead.label).font(AppFont.rowTitle)
            }
        }.padding(.horizontal, AppSpace.s4).frame(minHeight: 54).accessibilityIdentifier("chat.autoRead")
    }
    @ViewBuilder private var appLanguageRow: some View {
        if let url = appLanguageSettingsURL {
            VStack(alignment: .leading, spacing: 0) {
                Link(destination: url) {
                    rowLabel(String(localized: "App language"), value: InterfaceLanguage.displayName(), icon: "globe", trailing: "arrow-up-right")
                }.buttonStyle(RowPressStyle()).accessibilityIdentifier("settings.app-language")
                Text("Changes the language of Impo's screens.")
                    .font(AppFont.meta).foregroundStyle(libraryMuted)
                    .padding(.horizontal, AppSpace.s4).padding(.bottom, AppSpace.s2)
            }
        }
    }
    private var appLanguageSettingsURL: URL? {
        #if targetEnvironment(macCatalyst)
        guard let url = URL(string: "x-apple.systempreferences:com.apple.Localization-Settings.extension"),
              UIApplication.shared.canOpenURL(url) else { return nil }
        return url
        #else
        return URL(string: UIApplication.openSettingsURLString)
        #endif
    }
    private var helpGroup: some View {
        group(String(localized: "Help")) {
            row(String(localized: "Help & support"), icon: "circle-help", route: .help)
            Link(destination: URL(string: "https://apps.apple.com/app/id6816377222?action=write-review")!) {
                rowLabel(String(localized: "Rate Impo"), value: nil, icon: "star", trailing: "arrow-up-right")
            }.buttonStyle(RowPressStyle()).accessibilityIdentifier("settings.rateImpo")
            row(String(localized: "About Impo"), value: String(localized: "Apps and policies"), icon: "info", route: .about)
        }
    }
    private var permissionSummary: String {
        var allowed: [String] = []
        if permissions.notification == .authorized || permissions.notification == .provisional || permissions.notification == .ephemeral { allowed.append(String(localized: "Notifications")) }
        if AVAudioApplication.shared.recordPermission == .granted { allowed.append(String(localized: "Microphone")) }
        if permissions.cityPermission == .authorized { allowed.append(String(localized: "Location")) }
        if model.deviceData.canReadCalendar { allowed.append(String(localized: "Calendar")) }
        if model.deviceData.canUseReminders { allowed.append(String(localized: "Reminders")) }
        if model.deviceData.canReadContacts { allowed.append(String(localized: "Contacts")) }
        return allowed.isEmpty ? String(localized: "None allowed") : allowed.formatted(.list(type: .and))
    }
    private func group<Content: View>(_ title: String, footer: String? = nil, @ViewBuilder content: () -> Content) -> some View {
        VStack(alignment: .leading, spacing: AppSpace.s2) {
            Text(title).font(AppFont.bodySmall.weight(.semibold)).foregroundStyle(libraryMuted).padding(.horizontal, AppSpace.s2)
            VStack(spacing: 0) { content() }.paperSurface()
            if let footer { Text(footer).font(AppFont.meta).foregroundStyle(libraryMuted).padding(.horizontal, AppSpace.s2).fixedSize(horizontal: false, vertical: true) }
        }
    }
    private func row(_ title: String, value: String? = nil, icon: String, route: Route) -> some View {
        let highlighted = column && selected.wrappedValue == route
        return Button { selected.wrappedValue = route } label: {
            rowLabel(title, value: value, icon: icon)
        }.buttonStyle(RowPressStyle())
            .background(highlighted ? InstantStyle.accentMuted : .clear, in: RoundedRectangle(cornerRadius: AppRadii.md))
            .accessibilityAddTraits(highlighted ? .isSelected : [])
            .accessibilityIdentifier("settings.\(route.rawValue)")
    }
    private func rowLabel(_ title: String, value: String?, icon: String, trailing: String = "chevron-right") -> some View {
        HStack(spacing: AppSpace.s3) {
            ImpoIcon(icon, size: 20).foregroundStyle(InstantStyle.icon).accessibilityHidden(true)
            Text(title).font(AppFont.rowTitle).fixedSize(horizontal: !column, vertical: true)
            Spacer(minLength: 4)
            if let value { Text(value).font(AppFont.bodySmall).foregroundStyle(libraryMuted).multilineTextAlignment(.trailing) }
            ImpoIcon(trailing, size: 14).foregroundStyle(libraryMuted).accessibilityHidden(true)
        }.padding(.horizontal, AppSpace.s4).frame(minHeight: 54).contentShape(Rectangle())
    }
    private func loadValues() async {
        guard let session = ProStore.Session(model) else { return }
        _ = try? await ProStore.shared.readProfile(session, model: model)
    }
    static var launchRoute: Route? {
        #if DEBUG
        let args = ProcessInfo.processInfo.arguments
        if let index = args.firstIndex(of: "--settings-panel"), args.indices.contains(index + 1) {
            let value = args[index + 1]
            return ["about-you": .aboutYou, "memory": .aboutYou, "saved-logins": .logins, "privacy-ai-data": .privacy][value] ?? Route(rawValue: value)
        }
        #endif
        return nil
    }
}

struct DebugSettingsView: View {
    @Environment(AppModel.self) private var model
    @State private var showEnergy = false
    @State private var showReset = false
    let onReset: () -> Void

    var body: some View {
        SettingsPage(title: String(localized: "Debug")) {
            ScrollView { debugSections.padding(AppLayout.pageInset) }
        }
        .sheet(isPresented: $showEnergy) { ListeningDebugView().swipeToDismiss() }
        .confirmationDialog("Restart the welcome experience?", isPresented: $showReset, titleVisibility: .visible) {
            Button("Restart") { ["instant.demo.notes", "instant.demo.tasks"].forEach(UserDefaults.standard.removeObject(forKey:)); model.resetDemo(); onReset() }
            Button("Cancel", role: .cancel) {}
        }
    }

    @ViewBuilder private var debugSections: some View {
        @Bindable var model = model
        VStack(alignment: .leading, spacing: AppSpace.s4) {
            LibraryCard {
                Toggle("Debug mode", isOn: $model.debugMode.animation())
                    .frame(minHeight: 44)
                    .accessibilityIdentifier("settings.debug-mode")
                    .padding(AppSpace.s4)
            }
            if model.debugMode {
                NetworkDiagnosticsView()
                debugTools
            }
        }
    }

    @ViewBuilder private var debugTools: some View {
        @Bindable var model = model
        sectionLabel(String(localized: "Debug"))
        LibraryCard {
            VStack(alignment: .leading, spacing: AppSpace.s4) {
                Toggle("Show frame rate and memory", isOn: $model.performanceOverlay)
                    .frame(minHeight: 44)
                    .accessibilityIdentifier("settings.performanceOverlay")
                Text("Under each reply, Debug mode also shows its model, tokens (with cached), credits and trace ID.")
                    .font(AppFont.meta).foregroundStyle(libraryMuted)
                divider
                settingsRow(String(localized: "Energy diagnostics"), detail: String(localized: "Battery, CPU and device logs")) { showEnergy = true }
                    .accessibilityIdentifier("settings.energy")
                #if os(iOS) && !targetEnvironment(macCatalyst)
                divider
                LabeledContent("Toymix runtime", value: MiniGameRuntime.displayVersion(MiniGameRuntime.impo.rawValue))
                    .accessibilityIdentifier("settings.toymixRuntime")
                #endif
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
                divider
                // It resets to the offline demo, which only a development build can leave.
                Button("Restart welcome experience") { showReset = true }
                    .font(AppFont.ui).foregroundStyle(libraryAction).frame(minHeight: 44)
                    .accessibilityIdentifier("settings.restart")
                #endif
            }.padding(AppSpace.s4)
        }
    }

    private var divider: some View { Rectangle().fill(InstantStyle.border).frame(height: AppLayout.hairline) }
    private func sectionLabel(_ title: String) -> some View { SectionEyebrow(text: title) }
    private func settingsRow(_ title: String, detail: String? = nil, action: @escaping () -> Void) -> some View {
        Button(action: action) { ListRowLabel(icon: nil, title: title, detail: detail, trailing: "chevron.right") }.buttonStyle(RowPressStyle())
    }
}

private struct NetworkDiagnosticsView: View {
    @State private var expandedEndpoint: String?
    @State private var resetTime = Date.now
    private var meter: InstantNetworkMeter { .shared }

    var body: some View {
        TimelineView(.periodic(from: resetTime, by: 1)) { _ in
            let snapshot = meter.snapshot()
            VStack(alignment: .leading, spacing: AppSpace.s3) {
                HStack {
                    SectionEyebrow(text: String(localized: "Network"))
                    Spacer()
                    Button("Reset") {
                        resetTime = .now
                        meter.reset(at: resetTime)
                        expandedEndpoint = nil
                    }
                    .frame(minHeight: 44)
                    .accessibilityIdentifier("settings.network.reset")
                }
                LibraryCard {
                    VStack(alignment: .leading, spacing: AppSpace.s2) {
                        LabeledContent("Since reset", value: Duration.seconds(snapshot.elapsed).formatted(.units(allowed: [.hours, .minutes, .seconds], width: .abbreviated)))
                        LabeledContent("Requests", value: snapshot.requests.formatted())
                        LabeledContent("Per minute", value: snapshot.perMinute.formatted(.number.precision(.fractionLength(1))))
                        LabeledContent("Received", value: bytes(snapshot.received))
                        LabeledContent("Sent", value: bytes(snapshot.sent))
                        LabeledContent("Cancelled", value: snapshot.cancelled.formatted())
                    }
                    .font(AppFont.bodySmall)
                    .monospacedDigit()
                    .padding(AppSpace.s4)
                }
                if !snapshot.endpoints.isEmpty {
                    LibraryCard {
                        VStack(alignment: .leading, spacing: 0) {
                            HStack {
                                Spacer()
                                Text("Requests").frame(minWidth: 50, alignment: .trailing)
                                Text("Received").frame(minWidth: 66, alignment: .trailing)
                            }
                            .font(AppFont.meta)
                            .foregroundStyle(libraryMuted)
                            ForEach(snapshot.endpoints) { endpoint in
                                Divider()
                                endpointRow(endpoint)
                            }
                        }
                        .padding(AppSpace.s4)
                    }
                }
            }
        }
    }

    private func endpointRow(_ endpoint: InstantNetworkMeter.Endpoint) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            Button {
                expandedEndpoint = expandedEndpoint == endpoint.id ? nil : endpoint.id
            } label: {
                HStack {
                    Text(verbatim: endpoint.id).font(.caption.monospaced())
                        .fixedSize(horizontal: false, vertical: true)
                    Spacer(minLength: 0)
                    Text(endpoint.count.formatted()).frame(minWidth: 50, alignment: .trailing)
                    Text(bytes(endpoint.received)).frame(minWidth: 66, alignment: .trailing)
                }
                .monospacedDigit()
                .frame(minHeight: 44)
                .contentShape(Rectangle())
            }
            .buttonStyle(RowPressStyle())
            if expandedEndpoint == endpoint.id {
                ForEach(endpoint.calls) { call in
                    HStack(spacing: AppSpace.s2) {
                        Text(call.time, format: .dateTime.hour().minute().second())
                        Text(status(call))
                        Spacer(minLength: 0)
                        VStack(alignment: .trailing) {
                            callBytes(call.received, prefix: "↓", label: String(localized: "Received"))
                            callBytes(call.sent, prefix: "↑", label: String(localized: "Sent"))
                        }
                        Text(Duration.seconds(call.duration).formatted(.units(allowed: [.minutes, .seconds, .milliseconds], width: .abbreviated, maximumUnitCount: 2)))
                    }
                    .font(AppFont.meta)
                    .foregroundStyle(libraryMuted)
                    .monospacedDigit()
                    .padding(.vertical, AppSpace.s1)
                }
            }
        }
    }

    private func bytes(_ count: Int64) -> String { ByteCountFormatter.string(fromByteCount: count, countStyle: .decimal) }

    private func callBytes(_ count: Int64, prefix: String, label: String) -> some View {
        Text(verbatim: prefix + " " + bytes(count)).accessibilityLabel(Text(label + " " + bytes(count)))
    }

    private func status(_ call: InstantNetworkMeter.Call) -> String {
        if call.cancelled { return String(localized: "Cancelled") }
        if let status = call.status { return String(status) }
        if call.failed { return String(localized: "Failed") }
        if call.pending { return String(localized: "In progress") }
        return "—"
    }
}

/// The Rewind tab: sessions, notes and recordings.
struct MemoriesView: View {
    @Environment(\.primaryPageActive) private var pageActive
    @Environment(ListeningModel.self) private var listening
    @Environment(AppModel.self) private var model

    var body: some View {
        EchoSessionsLibrary {
            if model.rewindAvailable || listening.isListening {
                Button { listening.toggle() } label: {
                    ImpoLabel(listening.isStarting ? String(localized: "Cancel") : listening.isListening ? String(localized: "Stop Rewind") : String(localized: "Start Rewind"),
                              icon: listening.isStarting ? "x" : listening.isListening ? "square" : "rewind")
                }.buttonStyle(PrimaryButtonStyle())
                    .accessibilityLabel(listening.isStarting ? String(localized: "Cancel microphone setup") : listening.isListening ? String(localized: "Stop Rewind") : String(localized: "Start Rewind"))
                    .accessibilityIdentifier("memories.listening.toggle")
            }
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
                        Text("Tell \(model.agentReference) more about you…").font(AppFont.ui).fixedSize(horizontal: false, vertical: true)
                        Spacer(minLength: 0)
                        ImpoIcon("bubble.left", size: 18)
                    }.foregroundStyle(libraryInk).padding(AppSpace.s4)
                        .instantGlass(cornerRadius: 28)
                }.buttonStyle(MemoryChatButtonStyle()).accessibilityIdentifier("memories.compose")
                Text(memories.isLive ? String(localized: "\(model.assistantName) updates these each night from your conversations and Rewind.") : String(localized: "Memories appear here once \(model.assistantName) is connected."))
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
                ImpoIcon("crown.fill").foregroundStyle(InstantStyle.accent).accessibilityHidden(true)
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
                        .accessibilityHidden(true)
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
                        .accessibilityHidden(true)
                    Text(info.id == MemoryCategoryInfo.personal.id ? String(localized: "About \(model.nameOrYou)") : info.title)
                        .font(AppFont.body.weight(.regular)).lineLimit(2).frame(minHeight: 44, alignment: .bottomLeading)
                    Text(itemCount(count)).font(AppFont.scaled(13)).foregroundStyle(libraryMuted)
                }.frame(maxWidth: .infinity, minHeight: 114, alignment: .leading).padding(AppSpace.s4)
            }.opacity(count == 0 ? 0.6 : 1)
        }.buttonStyle(.plain).accessibilityIdentifier("memories.category.\(info.id)")
    }
}

private func itemCount(_ count: Int) -> String { String(localized: "\(count) Items") }

/// The facts about the user and their preferences. The name, links and city are edited in About you → Profile.
private struct ProfileDetailView: View {
    @Environment(AppModel.self) private var model
    @Environment(MemoriesModel.self) private var memories
    @Environment(\.dismiss) private var dismiss
    var body: some View {
        LibrarySheet(title: "", onBack: { dismiss() }) {
            VStack(alignment: .leading, spacing: AppSpace.s5) {
                PageHeading(title: String(localized: "What I know about \(model.nameOrYou)"))
                MemoryList(info: .personal, title: String(localized: "About \(model.nameOrYou)"))
                MemoryList(info: .preferences, title: String(localized: "Preferences"))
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
        LibrarySheet(title: info.id == MemoryCategoryInfo.personal.id ? String(localized: "About \(model.nameOrYou)") : info.title, onBack: { dismiss() }) {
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
                Text(memories.isLive ? String(localized: "Nothing here yet. \(model.assistantName) adds memories after your conversations and Rewinds.")
                     : String(localized: "Memories appear here once \(model.assistantName) is connected."))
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
                                ImpoLabel(echoes.count == 1 ? String(localized: "From Rewind") : String(localized: "From \(String(describing: echoes.count)) Rewinds"), icon: "rewind")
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
        if let date = memoryDate(memory.updatedAt) { parts.append(String(localized: "Updated \(date.formatted(date: .abbreviated, time: .omitted))")) }
        if let expires = memory.expiresAt.flatMap(memoryDate) { parts.append(String(localized: "Until \(expires.formatted(date: .abbreviated, time: .omitted))")) }
        if memory.sourceIds.contains(where: { $0.hasPrefix("chat:") }) { parts.append(String(localized: "From chat")) }
        return parts.joined(separator: " · ")
    }

    /// Memories cite the recordings they came from; open the newest one that still exists.
    private func openEcho(_ ids: [String]) {
        guard let client = model.listeningClient() else { echoError = String(localized: "Sign in to open Rewinds."); return }
        loadingEcho = true
        echoError = nil
        Task {
            defer { loadingEcho = false }
            do {
                let records = try await client.listeningRecords(ids: ids)
                if let latest = records.max(by: { $0.recordedAt < $1.recordedAt }) { echoSource = latest }
                else { echoError = String(localized: "That Rewind was deleted.") }
            } catch { echoError = String(localized: "Couldn't open this Rewind. Try again.") }
        }
    }
}

private func memoryDate(_ value: String) -> Date? { ServerDate.parse(value) }

private extension String {
    var lowercasedFirstLetter: String { prefix(1).lowercased() + dropFirst() }
}

/// Settings names what belongs to the open space: the person's own in Personal, the Family's in a Family.
enum SettingsText {
    static func planTier(_ plan: AccountPlan?) -> String? {
        switch plan?.tier {
        case "pro": String(localized: "Pro")
        case "free": String(localized: "Free")
        default: nil
        }
    }
    static func spaceHeader(family: String?) -> String { family.map { String(localized: "Group space · \($0)") } ?? String(localized: "Your space") }
    static func device(isPad: Bool) -> String {
        #if targetEnvironment(macCatalyst)
        String(localized: "This Mac")
        #else
        isPad ? String(localized: "This iPad") : String(localized: "This iPhone")
        #endif
    }
    static func deviceFooter(_ device: String) -> String { String(localized: "Only \(device.lowercasedFirstLetter).") }
    static func count(_ count: Int?) -> String { count.map { $0 == 0 ? String(localized: "None") : $0.formatted() } ?? String(localized: "Unavailable") }
    static func memoryCount(_ count: Int?) -> String {
        guard let count else { return String(localized: "Unavailable") }
        return count == 0 ? String(localized: "No memories") : String(localized: "\(count) memories")
    }
    static func usage(_ usage: SpaceUsage?, loading: Bool) -> String {
        if let usage { return String(localized: "\(String(describing: usage.percent))% used") }
        return loading ? String(localized: "Loading…") : String(localized: "Unavailable")
    }
    static func usageResets(_ resetsAt: String, timeZone: TimeZone = .current, locale: Locale = .current) -> String? {
        guard let date = ServerDate.parse(resetsAt) else { return nil }
        let parts = weekdayAndTime(date, timeZone: timeZone, locale: locale)
        return String(localized: "Resets \(String(describing: parts.weekday)) \(String(describing: parts.time))")
    }
    static func weekdayTime(_ date: Date, timeZone: TimeZone = .current, locale: Locale = .current) -> String {
        let parts = weekdayAndTime(date, timeZone: timeZone, locale: locale)
        return parts.weekday + " " + parts.time
    }
    private static func weekdayAndTime(_ date: Date, timeZone: TimeZone, locale: Locale) -> (weekday: String, time: String) {
        let key = "\(locale.identifier)|\(timeZone.identifier)"
        let weekday = CachedFormatter.formatter("usage.weekday|" + key) { () -> DateFormatter in
            let formatter = DateFormatter(); formatter.locale = locale; formatter.timeZone = timeZone
            formatter.setLocalizedDateFormatFromTemplate("EEEE"); return formatter
        }
        let time = CachedFormatter.formatter("usage.time|" + key) { () -> DateFormatter in
            let formatter = DateFormatter(); formatter.locale = locale; formatter.timeZone = timeZone
            formatter.dateStyle = .none; formatter.timeStyle = .short; return formatter
        }
        return (weekday.string(from: date), time.string(from: date))
    }
    static func debug(enabled: Bool) -> String { enabled ? String(localized: "On") : String(localized: "Off") }
    static func notifications(_ preferences: NotificationPreferences?, family: Bool, allowed: Bool?, device: String) -> String {
        guard let allowed else { return String(localized: "Loading…") }
        if !allowed { return String(localized: "Off on \(device.lowercasedFirstLetter)") }
        guard let preferences else { return String(localized: "Loading…") }
        let categories = NotificationCategory.allCases.filter { $0 != .family || family }
        let enabled = categories.filter { preferences[$0] }.count
        return enabled == 0 ? String(localized: "All off") : enabled == categories.count ? String(localized: "All on") : String(localized: "Some off")
    }
    static func originLabel(origin: String?, label: String) -> String { origin == "profile" ? String(localized: "Memory") : label }
    /// "Join a Family" shows for a signed-in person the server shows no Family to: they are in none and have no
    /// invite. Someone it shows Family to has the Family row, whose page has the code entry too.
    static func showsJoin(live: Bool, familyEnabled: Bool) -> Bool { live && !familyEnabled }
    static func about(family: String?) -> String { String(localized: "Memory") }
    static func aboutDetail(agent: String, family: String?) -> String {
        family == nil ? String(localized: "What \(agent) knows about you, your languages and your saved logins")
            : FamilyText.knowledge
    }
    static func linksDetail(family: String?) -> String {
        family == nil ? String(localized: "Public links to your replies, Rewinds and posts") : String(localized: "Public links to the group's replies, Rewinds and posts")
    }
    static func agent(family: String?) -> String { String(localized: "Agent") }
    static func aboutIntro(agent: String, family: String?) -> String {
        family != nil ? FamilyText.knowledge : String(localized: "What \(agent) understands about you. Correct anything that is wrong.")
    }
}

struct LibraryConnectionsView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    var externalServices = false

    var body: some View {
        LibrarySheet(title: externalServices ? String(localized: "Apps") : String(localized: "Connections"),
                     space: externalServices ? nil : model.activeFamilyName, onBack: { dismiss() }) {
            VStack(alignment: .leading, spacing: AppSpace.s4) {
                // A connection made while a Family is open is the Family's: say so before anything is connected.
                FamilySpaceNote { _ in FamilyText.connections }
                if !externalServices {
                    PageHeading(title: String(localized: "Make a little more possible."),
                                subtitle: String(localized: "Choose what your agent can read on this iPhone and from connected accounts. When you ask, the relevant results are sent to Impo and its AI service to answer you."))
                }
                // Connections that stopped working are urgent: say how many, and show them first.
                if let notice = model.connectors.attentionNotice {
                    VStack(alignment: .leading, spacing: AppSpace.s1) {
                        Text(notice).font(AppFont.ui.weight(.semibold)).foregroundStyle(InstantStyle.record)
                        Text("Your agent can't use them until you reconnect. Reconnect each one below.")
                            .font(AppFont.bodySmall).foregroundStyle(InstantStyle.ink)
                    }
                    .fixedSize(horizontal: false, vertical: true)
                    .padding(AppSpace.s4).frame(maxWidth: .infinity, alignment: .leading)
                    .background(InstantStyle.record.opacity(0.1), in: RoundedRectangle(cornerRadius: AppRadii.lg))
                    .accessibilityElement(children: .combine)
                    .accessibilityIdentifier("connection.attention")
                    ConnectorsSection()
                }
                if !externalServices {
                    DeviceAccessCard(kind: "calendar")
                    DeviceAccessCard(kind: "reminders")
                    DeviceAccessCard(kind: "contacts")
                }
                if model.connectors.attentionNotice == nil { ConnectorsSection() }
                if !externalServices {
                    ImpoLabel(String(localized: "Messages"), icon: "message.fill").font(AppFont.h3).padding(.top, AppSpace.s3)
                    Text("iOS does not give Impo access to your existing SMS or iMessage history. You can paste a message into the conversation for help.")
                        .font(AppFont.bodySmall).foregroundStyle(libraryMuted).accessibilityIdentifier("connection.messages.unavailable")
                    if model.useLiveBackend {
                        Text(model.deviceConnectionStatus).font(AppFont.meta).foregroundStyle(libraryMuted)
                    } else {
                        Text(model.debugMode ? String(localized: "Live chat is needed to ask about your device data. Enable your local server in Settings → About Impo → Debug.") : String(localized: "Sign in to ask about your device data."))
                            .font(AppFont.meta).foregroundStyle(libraryMuted)
                    }
                }
            }
        }.onAppear {
            if !externalServices { model.deviceData.refreshAuthorizationStatus() }
        }
        .task(id: model.listeningScope) { await model.refreshConnectors(ifStale: true) }
        .syncs([SyncResource.connectors]) { await model.refreshConnectors() }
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
