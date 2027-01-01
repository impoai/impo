import SwiftUI
import AVFAudio
import InstantClient

// Existing Settings editors grouped by the person, the space and this device (contracts/settings.md).

/// A Settings panel: the shared back header over its content.
struct SettingsPage<Content: View>: View {
    let title: String
    var space = false
    var groupAgent = false
    var groupNote: String?
    var onBack: (() -> Void)?
    var spaceTitle: String?
    var embedded = false
    @Environment(AppModel.self) private var model
    @Environment(\.hidesSpaceInPageHeader) private var hidesSpace
    @ViewBuilder var content: Content
    @Environment(\.dismiss) private var dismiss
    var body: some View {
        ZStack {
            if !embedded { InstantBackground() }
            VStack(spacing: 0) {
                if !embedded {
                    BackHeader(title: title, onBack: { if let onBack { onBack() } else { dismiss() } }, wrapsTitle: true)
                }
                if groupAgent, model.isFamilyContext {
                    Text(groupNote ?? agentNote).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .padding(.horizontal, AppLayout.pageInset).padding(.vertical, AppSpace.s2)
                } else if spaceTitle != nil || space && !hidesSpace { Text(spaceTitle ?? SettingsText.spaceHeader(family: model.activeFamilyName)).font(AppFont.meta).foregroundStyle(InstantStyle.muted).frame(maxWidth: .infinity, alignment: .leading).padding(.horizontal, AppLayout.pageInset).padding(.vertical, AppSpace.s2) }
                content
            }.padding(.top, AppSpace.s2)
        }.foregroundStyle(InstantStyle.ink).tint(InstantStyle.forest).presentationDragIndicator(.visible)
    }

    private var agentNote: String {
        if model.groupPermissions.editsAgent { return FamilyText.agentNote(model.activeFamilyName ?? FamilyText.family) }
        if let owner = model.groupOwnerName { return String(localized: "Set by the group owner, \(owner).") }
        return String(localized: "Set by the group owner.")
    }
}

enum SettingsSaveFeedback: Equatable {
    case saved
    case error(String)
}

extension Binding where Value == SettingsSaveFeedback? {
    func clearingOnEdit(_ draft: Binding<String>) -> Binding<String> {
        Binding<String>(get: { draft.wrappedValue }, set: { value in
            guard draft.wrappedValue != value else { return }
            wrappedValue = nil
            draft.wrappedValue = value
        })
    }
}

struct SettingsSaveStatus: View {
    @Binding var feedback: SettingsSaveFeedback?
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    var savedIdentifier = "settings.saved"

    var body: some View {
        Group {
            if feedback == .saved {
                HStack(spacing: AppSpace.s1) {
                    ImpoIcon("check", size: 14).accessibilityHidden(true)
                    Text("Saved")
                }.font(AppFont.meta).foregroundStyle(InstantStyle.success)
                    .transition(.opacity).accessibilityIdentifier(savedIdentifier)
            } else if case .error(let message) = feedback {
                Text(message).font(AppFont.meta).foregroundStyle(InstantStyle.destructive)
            }
        }
        .task(id: feedback) {
            guard feedback == .saved else { return }
            try? await Task.sleep(for: .seconds(2))
            guard !Task.isCancelled, feedback == .saved else { return }
            withAnimation(reduceMotion ? nil : .easeOut(duration: 0.2)) { feedback = nil }
        }
    }
}

/// A scrolling panel body with the page inset.
struct PanelScroll<Content: View>: View {
    @ViewBuilder var content: Content
    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: AppSpace.s6) { content }
                .padding(.horizontal, AppLayout.pageInset).padding(.top, AppSpace.s2).padding(.bottom, AppSpace.s8)
        }.scrollIndicators(.hidden)
    }
}

private func panelGroup<Content: View>(_ title: String, @ViewBuilder content: () -> Content) -> some View {
    VStack(alignment: .leading, spacing: AppSpace.s3) {
        SectionEyebrow(text: title)
        content()
    }
}


struct AccountSettingsView: View {
    @Environment(AppModel.self) private var model
    @State private var addingPhone = false
    @State private var confirmDelete = false
    @State private var name = ""
    @State private var savingName = false
    @State private var nameFeedback: SettingsSaveFeedback?

    private var changedName: String? {
        guard let value = AccountNameRules.validName(name), value != model.displayName else { return nil }
        return value
    }

    var body: some View {
        SettingsPage(title: String(localized: "Account")) {
            PanelScroll {
                AccountPhotoView()
                panelGroup(String(localized: "Your name")) {
                    YourNameField(name: $nameFeedback.clearingOnEdit($name)).disabled(savingName)
                    Button(savingName ? String(localized: "Saving…") : String(localized: "Save")) { saveName() }
                        .buttonStyle(SecondaryButtonStyle()).disabled(savingName || changedName == nil)
                    SettingsSaveStatus(feedback: $nameFeedback)
                }
                panelGroup(String(localized: "Sign-in and security")) {
                    if let contact = model.accountContact {
                        Text(contact).font(AppFont.body).accessibilityIdentifier("settings.account.contact")
                    } else {
                        Text(model.useLiveBackend ? String(localized: "Connected to your Impo server") : String(localized: "Not signed in")).font(AppFont.body).foregroundStyle(InstantStyle.muted)
                    }
                    if model.usesRealAuth {
                        if let phone = model.accountPhone, phone != model.accountContact {
                            Text(phone).font(AppFont.body).accessibilityIdentifier("settings.phone")
                        } else if model.accountPhone == nil {
                            Button("Add phone number") { addingPhone = true }
                                .buttonStyle(SecondaryButtonStyle()).fixedSize(horizontal: false, vertical: true).accessibilityIdentifier("settings.add-phone")
                        }
                    }
                }
                ProfileLinksSection()
                if model.usesRealAuth {
                    Button(role: .destructive) { confirmDelete = true } label: { Text("Delete account") }
                        .buttonStyle(TextButtonStyle())
                        .accessibilityIdentifier("settings.delete-account")
                }
            }
        }
        .task(id: model.accountScope) {
            name = model.displayName
            nameFeedback = nil
        }
        .task(id: model.listeningScope) { await model.refreshPersonalLinks() }
        .sheet(isPresented: $addingPhone) { AddPhoneView(origin: .settings) }
        .sheet(isPresented: $confirmDelete) { DeleteAccountView() }
    }

    private func saveName() {
        guard !savingName, let value = changedName else { return }
        let scope = model.accountScope
        savingName = true
        Task {
            defer { savingName = false }
            do {
                try await model.saveAccountName(value)
                guard model.accountScope == scope else { return }
                name = value; nameFeedback = .saved
            } catch is CancellationError {
            } catch { if model.accountScope == scope { nameFeedback = .error(String(localized: "Couldn't save your name. Please try again.")) } }
        }
    }
}

struct PlanSettingsView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.locale) private var locale
    var onBack: (() -> Void)?
    @State private var showPlan = false
    @State private var showUsage = false
    private var personalPlan: AccountPlan? { model.personalPlan }

    var body: some View {
        SettingsPage(title: String(localized: "Plan"), onBack: onBack) {
            PanelScroll {
                VStack(alignment: .leading, spacing: AppSpace.s4) {
                    ImpoBrandMark(size: 32).frame(width: 24, height: 32).accessibilityHidden(true)
                    Text(personalPlan.map { $0.isPro ? String(localized: "Impo Pro") : String(localized: "Free") } ?? String(localized: "Plan")).font(AppFont.h3)
                    Text(planText).font(AppFont.body).fixedSize(horizontal: false, vertical: true).accessibilityIdentifier("settings.plan.summary")
                    if let plan = personalPlan, plan.isPro, let provider = PlanBillingProvider(plan).planText {
                        Text(provider).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
                    }
                    if let notice = PlanDuplicate.notice(personalPlan, locale: locale) {
                        PlanDuplicateNotice(text: notice).accessibilityIdentifier("settings.plan.duplicate")
                    }
                    Button(personalPlan?.isPro == true ? String(localized: "Manage plan") : String(localized: "See Impo Pro")) { showPlan = true }
                        .buttonStyle(SecondaryButtonStyle()).fixedSize(horizontal: false, vertical: true)
                }.frame(maxWidth: .infinity, alignment: .leading).padding(AppSpace.s5).paperSurface()
                Button { showUsage = true } label: {
                    ListRowLabel(icon: "chart-pie", title: String(localized: "Usage"), detail: String(localized: "This week"))
                }.buttonStyle(RowPressStyle()).paperSurface().accessibilityIdentifier("settings.plan.usage")
            }
        }
        .task(id: model.listeningAuthorizationID) {
            if let session = ProStore.Session(model) {
                _ = try? await ProStore.shared.readProfile(session, model: model)
            }
        }
        .sheet(isPresented: $showPlan) { ProPaywallView(reason: .plan) }
        .sheet(isPresented: $showUsage) { UsageSettingsView(account: true).swipeToDismiss() }
    }

    private var planText: String {
        guard let plan = personalPlan else { return String(localized: "Your plan applies on every device.") }
        guard plan.isPro else {
            return String(localized: "Free · Pro adds Power mode and better images. Your account's plan applies on every device.")
        }
        return PlanBillingProvider(plan).accessDate(plan, locale: locale)
            ?? String(localized: "Your plan applies on every device.")
    }
}

/// Notification delivery belongs to the person, independently of the open space.
struct NotificationsTodayView: View {
    @Environment(AppModel.self) private var model
    @Environment(ClientPermissions.self) private var permissions
    @Environment(\.openURL) private var openURL
    @State private var push = PushNotifications.shared
    private var device: String { SettingsText.device(isPad: UIDevice.current.userInterfaceIdiom == .pad).replacingOccurrences(of: String(localized: "This "), with: "") }
    var body: some View {
        SettingsPage(title: String(localized: "Notifications")) {
            Form {
                Section {
                    category(String(localized: "Main Chat replies"), .chat)
                    category(String(localized: "Task replies"), .tasks)
                    category(FeatureNames.moments, .brief)
                    category(String(localized: "Triggers"), .scheduledTasks)
                    category(String(localized: "notifications.reminders", defaultValue: "Reminders"), .reminders)
                    category(String(localized: "Shared gadgets"), .gadgets)
                    if model.familyShown { category(String(localized: "Group"), .family) }
                    if push.saving { ProgressView("Saving…") }
                    if permissions.notification == .notDetermined {
                        Button("Enable notifications") {
                            Task { await permissions.enableNotifications { openURL($0) } }
                        }.disabled(permissions.requestingNotifications).accessibilityIdentifier("permissions.enable-notifications")
                        if let error = permissions.notificationError { Text(error).font(AppFont.meta).foregroundStyle(InstantStyle.destructive) }
                    } else if permissions.notification == .denied || (push.loaded && !push.permissionAllowed) {
                        Button("Notifications are off on this \(device). Open notification settings") {
                            Task { await permissions.enableNotifications { openURL($0) } }
                        }.font(AppFont.meta)
                    }
                    if let error = push.error { Text(error).font(AppFont.meta); Button("Retry") { Task { await push.refresh() } } }
                } header: { SectionEyebrow(text: String(localized: "Notify me about")) } footer: {
                    Text("These preferences sync across your devices. Turning off Moments alerts keeps suggestions in Moments; only the push stops.").font(AppFont.meta)
                }.listRowBackground(InstantStyle.paperElevated)
            }.scrollContentBackground(.hidden)
        }.task { await permissions.refreshStatus(); await push.refresh() }
    }
    private func category(_ title: String, _ category: NotificationCategory) -> some View {
        Toggle(title, isOn: Binding(get: { push.preferences[category] }, set: { push.set(category, enabled: $0) }))
            .disabled(!push.loaded || push.saving).accessibilityIdentifier("notifications.\(category.rawValue)")
    }
}

/// Suggestions belong to the open space. The saved value stays visible until acknowledged.
struct TodaySettingsView: View {
    @Environment(AppModel.self) private var model
    @Environment(TodayModel.self) private var today
    @State private var saving = false
    @State private var error: String?
    @State private var confirmRestore = false
    var body: some View {
        SettingsPage(title: FeatureNames.moments, space: true, groupAgent: true) {
            Form {
                Section {
                    Toggle("Suggestions in Moments", isOn: Binding(get: { today.settings?.enabled ?? true }, set: { save($0) }))
                        .disabled(!model.groupPermissions.editsAgent || saving || today.settings == nil || !today.isLive).accessibilityIdentifier("today.enabled")
                    if saving { ProgressView("Saving…") }
                    if let error { Text(error).font(AppFont.meta).foregroundStyle(InstantStyle.destructive) }
                    if let error = today.error { Text(error).font(AppFont.meta); Button("Retry") { Task { await today.loadSettings() } } }
                } footer: {
                    Text("Impo checks your calendar, mail, task apps, Rewinds and chats about every four hours during the day, and adds something only when it is worth your attention. Nothing is sent between 23:00 and 07:00.").font(AppFont.meta)
                }.listRowBackground(InstantStyle.paperElevated)
                Section {
                    Button("Restore hidden suggestions") { confirmRestore = true }.disabled(!model.groupPermissions.editsAgent || saving || !today.isLive)
                } footer: { Text("Suggestions you dismissed or snoozed can appear in Moments again. Manage push alerts in Notifications.").font(AppFont.meta) }
                    .listRowBackground(InstantStyle.paperElevated)
            }.scrollContentBackground(.hidden)
        }
        .task(id: model.listeningScope) { await today.loadSettings() }
        .confirmationDialog("Restore hidden suggestions?", isPresented: $confirmRestore, titleVisibility: .visible) {
            Button("Restore hidden suggestions") {
                Task { saving = true; defer { saving = false }; do { try await today.resetSuggestions() } catch { self.error = error.localizedDescription } }
            }
        } message: { Text("Dismissed and snoozed topics may appear in Moments again.") }
    }
    private func save(_ enabled: Bool) {
        guard !saving else { return }
        saving = true; error = nil
        Task {
            defer { saving = false }
            do { try await today.save(enabled: enabled) }
            catch { self.error = GroupPermissions.refusal(error, fallback: String(localized: "Couldn't save your choice. Please try again.")) }
        }
    }
}


/// What only this iPhone decides: iOS permissions and the Apple apps the agent may read.
/// The Web/Desktop counterpart is This computer.
struct ThisPhoneView: View {
    @Environment(AppModel.self) private var model
    @Environment(ClientPermissions.self) private var permissions
    @Environment(\.openURL) private var openURL
    @Environment(\.scenePhase) private var phase
    @State private var microphone = AVAudioApplication.shared.recordPermission

    private var deviceName: String { SettingsText.device(isPad: UIDevice.current.userInterfaceIdiom == .pad).replacingOccurrences(of: String(localized: "This "), with: "") }

    var body: some View {
        SettingsPage(title: String(localized: "Permissions")) {
            PanelScroll {
                panelGroup(String(localized: "Notifications")) {
                    Text(notificationStatus).font(AppFont.body).accessibilityIdentifier("phone.notifications")
                    if permissions.notification == .notDetermined {
                        Button("Enable notifications") { Task { await permissions.requestNotifications(); await PushNotifications.shared.refresh() } }
                            .buttonStyle(SecondaryButtonStyle()).fixedSize(horizontal: false, vertical: true)
                    } else {
                        settingsLink(String(localized: "Open notification settings"), UIApplication.openNotificationSettingsURLString)
                    }
                }
                panelGroup(String(localized: "Microphone")) {
                    Text(microphoneStatus).font(AppFont.body).accessibilityIdentifier("phone.microphone")
                    Text("Used for voice messages, Calls and Rewind.").font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                    if microphone == .denied { settingsLink(String(localized: "Open \(deviceName) Settings"), UIApplication.openSettingsURLString) }
                }
                panelGroup(String(localized: "Location")) {
                    Text(locationStatus).font(AppFont.body).accessibilityIdentifier("phone.location")
                    Text("Used when you ask about places near you (your position goes to Impo and its AI services for that answer) and to set your Personal agent's city.")
                        .font(AppFont.meta).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
                    if permissions.cityPermission == .notDetermined {
                        Button("Enable automatic location") { Task { await permissions.activate(context: model, forceCity: true, offerCityFallback: false) } }
                            .buttonStyle(SecondaryButtonStyle()).fixedSize(horizontal: false, vertical: true).disabled(permissions.updatingCity || !model.isLive)
                    } else if permissions.cityPermission != .restricted {
                        settingsLink(String(localized: "Open location settings"), UIApplication.openSettingsURLString)
                    }
                }
                panelGroup(String(localized: "Apple apps on this \(deviceName)")) {
                    DeviceAccessCard(kind: "calendar")
                    DeviceAccessCard(kind: "reminders")
                    DeviceAccessCard(kind: "contacts")
                }
            }
        }
        .task { await permissions.refreshStatus(); model.deviceData.refreshAuthorizationStatus() }
        .onChange(of: phase) { _, now in
            guard now == .active else { return }
            microphone = AVAudioApplication.shared.recordPermission
            Task { await permissions.refreshStatus(); model.deviceData.refreshAuthorizationStatus() }
        }
    }

    private var notificationStatus: String {
        switch permissions.notification {
        case .authorized, .provisional, .ephemeral: String(localized: "Allowed")
        case .denied: String(localized: "Off in \(deviceName) Settings")
        case .notDetermined: String(localized: "Not asked yet")
        case nil: String(localized: "Checking…")
        }
    }
    private var microphoneStatus: String {
        switch microphone {
        case .granted: String(localized: "Allowed")
        case .denied: String(localized: "Off in \(deviceName) Settings")
        default: String(localized: "Asked the first time you talk to your agent or start a Rewind")
        }
    }
    private var locationStatus: String {
        switch permissions.cityPermission {
        case .authorized: String(localized: "Allowed while using Impo")
        case .denied: String(localized: "Off in \(deviceName) Settings")
        case .restricted: String(localized: "Location is restricted on this \(deviceName).")
        case .notDetermined: String(localized: "Not asked yet")
        }
    }

    private func settingsLink(_ title: String, _ url: String) -> some View {
        Button { if let url = URL(string: url) { openURL(url) } } label: {
            ListRowLabel(icon: nil, title: title, detail: nil, trailing: "arrow.up.right")
        }.buttonStyle(RowPressStyle()).padding(.horizontal, -AppSpace.s3)
    }
}


struct HelpAboutView: View {
    @Environment(\.openURL) private var openURL
    static let privacyURL = URL(string: "https://impo.ai/privacy/")!
    static let termsURL = URL(string: "https://impo.ai/terms/")!
    static let supportEmail = "info@impo.ai"
    static let discordURL = URL(string: "https://discord.gg/84ZYn3xcGV")!

    var body: some View {
        SettingsPage(title: String(localized: "Help & support")) {
            PanelScroll {
                VStack(alignment: .leading, spacing: 0) {
                    row(String(localized: "Contact support"), detail: Self.supportEmail, icon: "mail") { mail(subject: String(localized: "Impo support")) }
                        .accessibilityIdentifier("settings.support")
                    row(String(localized: "Discord support"), detail: String(localized: "Get help from the Impo community"), icon: "message-circle") { openURL(Self.discordURL) }
                        .accessibilityIdentifier("settings.discord")
                }
            }
        }
    }

    static var version: String {
        let info = Bundle.main.infoDictionary
        let short = info?["CFBundleShortVersionString"] as? String ?? "–"
        let build = info?["CFBundleVersion"] as? String ?? "–"
        return "\(short) (\(build))"
    }

    private func row(_ title: String, detail: String? = nil, icon: String, action: @escaping () -> Void) -> some View {
        Button(action: action) { ListRowLabel(icon: icon, title: title, detail: detail, trailing: "arrow.up.right") }
            .buttonStyle(RowPressStyle(cornerRadius: AppRadii.md))
    }

    private func mail(subject: String) {
        var parts = URLComponents()
        parts.scheme = "mailto"
        parts.path = Self.supportEmail
        parts.queryItems = [URLQueryItem(name: "subject", value: subject)]
        if let url = parts.url { openURL(url) }
    }
}

struct AboutImpoView: View {
    @Environment(AppModel.self) private var model
    var onBack: (() -> Void)?
    let onReset: () -> Void
    @State private var notices: String?
    @State private var showDebug = false
    var body: some View {
        SettingsPage(title: String(localized: "About Impo"), onBack: onBack) {
            PanelScroll {
                panelGroup(String(localized: "Impo on your other devices")) {
                    Link("Download Impo", destination: URL(string: "https://impo.ai/")!)
                }
                panelGroup(String(localized: "Policies")) {
                    Link("Privacy Policy", destination: HelpAboutView.privacyURL)
                    Link("Terms of Service", destination: HelpAboutView.termsURL)
                }
                panelGroup(String(localized: "Open-source notices")) {
                    ForEach(["ImpoLicense", "AGenUILicenses", "IconLicenses", "PlaceDataLicenses", "ResponseRenderingLicenses", "StickerLicenses", "TinyASRNotices", "ModelMakerNotices"], id: \.self) { name in
                        Button(noticeTitle(name)) {
                            notices = Bundle.main.url(forResource: name, withExtension: "txt").flatMap { try? String(contentsOf: $0, encoding: .utf8) } ?? String(localized: "No notices available.")
                        }
                    }
                }
                Text("Impo \(String(describing: HelpAboutView.version))").font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                Button { showDebug = true } label: {
                    ListRowLabel(icon: "wrench", title: String(localized: "Debug"), detail: SettingsText.debug(enabled: model.debugMode))
                }.buttonStyle(RowPressStyle()).paperSurface().accessibilityIdentifier("settings.debug")
            }
        }.sheet(isPresented: Binding(get: { notices != nil }, set: { if !$0 { notices = nil } })) {
            SettingsPage(title: String(localized: "Open-source notices")) { ScrollView { Text(notices ?? "").font(AppFont.meta).padding(AppLayout.pageInset).textSelection(.enabled) } }
        }
        .sheet(isPresented: $showDebug) { DebugSettingsView(onReset: onReset).swipeToDismiss() }
    }
    private func noticeTitle(_ name: String) -> String {
        switch name {
        case "ImpoLicense": String(localized: "Impo")
        case "TinyASRNotices": "TinyASR"
        case "AGenUILicenses": "AGenUI"
        case "IconLicenses": String(localized: "Icons")
        case "PlaceDataLicenses": String(localized: "Place data")
        case "ResponseRenderingLicenses": String(localized: "Response rendering")
        case "StickerLicenses": String(localized: "Stickers")
        default: String(localized: "Model maker marks")
        }
    }

}

enum ModelCatalogPresentation {
    static func visible(_ catalog: ModelCatalog, language: String) -> ModelCatalog? {
        InterfaceLanguage.isChinese(language) ? nil : catalog
    }

    static func summary(mode: String, model: String?, availableCatalog: ModelCatalog?, language: String) -> String {
        guard mode == "Power" else { return String(localized: "Balanced") }
        if InterfaceLanguage.isChinese(language) { return String(localized: "Pro") }
        return availableCatalog?.summary(mode: mode, model: model) ?? String(localized: "Power")
    }

    static func canSelect(_ id: String?, in catalog: ModelCatalog, language: String, adminChoice: Bool, inGroup: Bool) -> Bool {
        guard !InterfaceLanguage.isChinese(language) else { return false }
        if adminChoice {
            guard catalog.admin == true, !inGroup, let id else { return false }
            return catalog.catalog.contains { $0.id == id }
        }
        guard let id else { return !catalog.power.isEmpty }
        return catalog.power.contains { $0.id == id }
    }

    static func isCurrentDefault(_ saved: String?, mode: String, in catalog: ModelCatalog, language: String) -> Bool {
        guard mode == "Power", !InterfaceLanguage.isChinese(language), let defaultID = catalog.power.first?.id else { return false }
        return catalog.selectedID(saved) == defaultID
    }
}

struct ModelSettingsView: View {
    @Environment(AppModel.self) private var model
    var openBoost: (() -> Void)?
    @State private var paywall: ProPaywallReason?
    @State private var boosting = false

    private var inGroup: Bool { model.isFamilyContext }
    private var mode: String? { model.mode }
    private var agentModel: String? { model.agentModel }
    private var isPro: Bool { model.isPro }
    private var needsBoost: Bool { inGroup && model.plan != nil && !isPro }
    private var canEdit: Bool { model.groupPermissions.editsAgent }
    private var busy: Bool { model.modeBusy }
    private var canSelect: Bool { canEdit && model.canSelectMode }
    private var automaticModel: Bool { InterfaceLanguage.isChinese(InterfaceLanguage.current) }
    private var error: String? { model.modeError ?? (automaticModel ? nil : model.modelCatalogError) }

    var body: some View {
        SettingsPage(title: String(localized: "Model"), space: true) {
            PanelScroll {
                if mode != nil {
                    panelGroup(String(localized: "Mode")) {
                        VStack(spacing: 0) {
                            modeRow("Balanced", detail: String(localized: "Fast, uses little of your allowance"))
                            Divider().padding(.horizontal, AppSpace.s4)
                            modeRow("Power", detail: String(localized: "Smarter, uses more of your allowance"))
                        }.paperSurface()
                    }
                    if needsBoost {
                        Button(action: showBoost) {
                            ListRowLabel(icon: "zap", title: BoostText.toUsePower)
                        }.buttonStyle(RowPressStyle()).paperSurface().accessibilityIdentifier("settings.model.boost")
                    }
                    if mode == "Power", let models = model.availableModelCatalog {
                        panelGroup(String(localized: "Power model")) {
                            if !models.power.isEmpty {
                                VStack(spacing: 0) {
                                    ForEach(models.power) { choice in
                                        modelRow(choice, isDefault: choice.id == models.power.first?.id)
                                        if choice.id != models.power.last?.id { Divider().padding(.leading, 56) }
                                    }
                                }.paperSurface()
                            } else {
                                Text("No Power models are available.").font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
                            }
                        }
                    }
                    Text(footer).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                        .fixedSize(horizontal: false, vertical: true)
                    if model.debugMode, let models = model.availableModelCatalog, models.admin == true, !models.catalog.isEmpty {
                        panelGroup(String(localized: "All models")) {
                            VStack(spacing: 0) {
                                ForEach(models.catalog) { choice in
                                    modelRow(choice, adminChoice: true)
                                    if choice.id != models.catalog.last?.id { Divider().padding(.leading, 56) }
                                }
                            }.paperSurface()
                            if inGroup {
                                Text("Switch to Personal to select an administrator model.").font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                            }
                        }
                    }
                }
                if busy { ProgressView("Saving…").font(AppFont.meta) }
                if let error {
                    Text(error).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
                    Button("Retry") { Task { await refresh() } }
                        .buttonStyle(SecondaryButtonStyle()).disabled(busy)
                }
            }
        }
        .task(id: "\(model.listeningScope ?? "")|\(model.listeningAuthorizationID ?? "")|\(InterfaceLanguage.current)") {
            await refresh()
        }
        .onChange(of: model.powerNeedsBoost) { _, _ in showBoost() }
        .sheet(item: $paywall) { ProPaywallView(reason: $0) }
        .sheet(isPresented: $boosting) { GroupBoostView(owner: model.activeOwnerID).swipeToDismiss() }
    }

    private var footer: String {
        if !canEdit { return FamilyText.ownerOnly }
        return inGroup ? String(localized: "Only for this group") : String(localized: "Only for your own chats")
    }

    private func refusePower() {
        if inGroup { showBoost() } else { paywall = .power }
    }

    private func showBoost() {
        guard inGroup else { return }
        if let openBoost { openBoost() } else { boosting = true }
    }

    private func refresh() async { await model.refreshMode() }

    private func save(mode: String? = nil, choice: String? = nil, saveChoice: Bool = false) async {
        guard canSelect else { return }
        if saveChoice { await model.selectPowerModel(choice, adminChoice: mode == "Power") }
        else if let mode { await model.selectMode(mode) }
    }

    private func modeRow(_ name: String, detail: String) -> some View {
        let selected = mode == name
        let power = automaticModel ? String(localized: "Pro") : String(localized: "Power")
        return Button {
            guard !selected else { return }
            if name == "Power" && !isPro { refusePower() }
            else { Task { await save(mode: name) } }
        } label: {
            HStack(spacing: AppSpace.s3) {
                VStack(alignment: .leading, spacing: AppSpace.s1) {
                    HStack(spacing: AppSpace.s2) {
                        Text(name == "Power" ? power : String(localized: "Balanced")).font(AppFont.rowTitle)
                        if name == "Power" && !automaticModel {
                            Text("Pro").font(AppFont.meta.weight(.semibold)).foregroundStyle(InstantStyle.forest)
                                .padding(.horizontal, 6).padding(.vertical, 2).background(InstantStyle.secondary, in: Capsule())
                        }
                    }
                    Text(detail).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
                }
                Spacer(minLength: AppSpace.s2)
                Circle().strokeBorder(selected ? InstantStyle.forest : InstantStyle.muted, lineWidth: 1.5)
                    .overlay { if selected { Circle().fill(InstantStyle.forest).padding(5) } }.frame(width: 22, height: 22).accessibilityHidden(true)
            }.padding(AppSpace.s4).frame(minHeight: 60).contentShape(Rectangle())
        }.buttonStyle(.plain).disabled(!canSelect)
            .accessibilityIdentifier("settings.mode.\(name.lowercased())")
            .accessibilityAddTraits(selected ? .isSelected : [])
    }

    private func modelRow(_ choice: AgentModelChoice, isDefault: Bool = false, adminChoice: Bool = false) -> some View {
        let catalog = model.availableModelCatalog
        let language = InterfaceLanguage.current
        let selected = mode == "Power" && catalog?.selectedID(agentModel) == choice.id
        let allowed = catalog.map {
            ModelCatalogPresentation.canSelect(choice.id, in: $0, language: language, adminChoice: adminChoice, inGroup: inGroup)
        } ?? false
        let maker = choice.maker == "moonshot" ? String(localized: "Moonshot") : choice.makerName
        return Button {
            guard allowed, !(isDefault && selected) else { return }
            if !isPro { refusePower() }
            else { Task { await save(mode: adminChoice ? "Power" : nil, choice: isDefault ? nil : choice.id, saveChoice: true) } }
        } label: {
            HStack(spacing: AppSpace.s3) {
                ModelMakerMark(maker: choice.maker).frame(width: 24, height: 24).opacity(allowed ? 1 : 0.55)
                VStack(alignment: .leading, spacing: 3) {
                    Text(choice.name).font(AppFont.rowTitle).fixedSize(horizontal: false, vertical: true)
                        .foregroundStyle(allowed ? InstantStyle.ink : InstantStyle.muted)
                    Text(maker + (adminChoice ? String(localized: " · Visible to admins") : isDefault ? String(localized: " · Default") : "")).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                }
                Spacer(minLength: AppSpace.s2)
                Circle().strokeBorder(selected ? InstantStyle.forest : InstantStyle.muted, lineWidth: 1.5)
                    .overlay { if selected { Circle().fill(InstantStyle.forest).padding(5) } }.frame(width: 22, height: 22).accessibilityHidden(true)
            }.padding(AppSpace.s4).frame(minHeight: 64).contentShape(Rectangle())
        }.buttonStyle(.plain).disabled(!canSelect || !allowed)
            .accessibilityIdentifier(adminChoice ? "settings.model.admin.\(choice.id)" : "settings.model.\(choice.id)")
            .accessibilityAddTraits(selected ? .isSelected : [])
    }
}

private struct ModelMakerMark: View {
    let maker: String
    var body: some View {
        if let image = UIImage(named: "ModelMaker-" + maker) {
            Image(uiImage: image).renderingMode(.template).resizable().scaledToFit().foregroundStyle(InstantStyle.ink)
        } else {
            Circle().fill(InstantStyle.muted).frame(width: 8, height: 8)
        }
    }
}

struct UsageSettingsView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.scenePhase) private var phase
    var account = false
    var openBoost: (() -> Void)?
    @State private var usage: SpaceUsage?
    @State private var failed = false
    @State private var loading = false
    @State private var mine: MyBoosts?
    @State private var groupBoosts: [GroupBoost]?
    @State private var busy = false
    @State private var error: String?
    @State private var stopping: BoostStopChoice?
    @State private var paywall: ProPaywallReason?
    @State private var boosting = false

    private var group: Bool { !account && model.isFamilyContext }
    private var scope: String? { group ? model.listeningScope : model.listeningAuthorizationID }

    var body: some View {
        SettingsPage(title: String(localized: "Usage"), space: group) {
            PanelScroll {
                VStack(alignment: .leading, spacing: AppSpace.s3) {
                    if let usage { UsageCard(usage: usage, group: group) }
                    else if failed { UsageUnavailable(busy: loading) { Task { await load() } } }
                    else { Text("Loading…").font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted) }
                    if group { groupBoostPart }
                    else if let mine {
                        PersonalBoostsSection(mine: mine, busy: busy, openPlan: { paywall = .boost }, stop: askStop)
                    }
                    if let error { StatusLine(text: error, tone: .attention) }
                    Text(group ? BoostText.groupFooter : BoostText.personalFooter).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
        }
        .task(id: "\(scope ?? "")|\(group)") {
            usage = nil; failed = false; mine = nil; groupBoosts = nil; error = nil
            await load()
        }
        .onChange(of: phase) { _, phase in if phase == .active { Task { await load() } } }
        .syncs([SyncResource.family]) { await load() }
        .boostStopConfirmation($stopping, stop: stop)
        .sheet(item: $paywall) { ProPaywallView(reason: $0) }
        .sheet(isPresented: $boosting, onDismiss: { Task { await load() } }) {
            GroupBoostView(owner: model.activeOwnerID).swipeToDismiss()
        }
    }

    @ViewBuilder private var groupBoostPart: some View {
        if let usage {
            HStack(spacing: AppSpace.s2) {
                BoostBadge(boosted: usage.isBoosted)
                Text(BoostText.state(usage.boosts ?? 0)).font(AppFont.rowTitle).foregroundStyle(InstantStyle.ink)
            }.accessibilityElement(children: .combine).accessibilityIdentifier("settings.usage.boostState")
        }
        if let groupBoosts { BoostersList(boosts: groupBoosts) }
        Button { if let openBoost { openBoost() } else { boosting = true } } label: {
            ListRowLabel(icon: "zap", title: BoostText.boost)
        }.buttonStyle(RowPressStyle()).paperSurface().accessibilityIdentifier("settings.usage.boost")
    }

    private func load() async {
        let requestedScope = scope, inGroup = group
        guard let client = inGroup ? model.familyClient() : model.accountClient() else { usage = nil; failed = true; return }
        loading = true
        defer { loading = false }
        let readUsage = try? await client.usage()
        guard !Task.isCancelled, scope == requestedScope, group == inGroup else { return }
        usage = readUsage; failed = readUsage == nil
        if inGroup {
            let read = try? await client.familyBoosts()
            guard !Task.isCancelled, scope == requestedScope, group == inGroup else { return }
            if let read { groupBoosts = read.boosts }
        } else {
            let read = try? await client.myBoosts()
            guard !Task.isCancelled, scope == requestedScope, group == inGroup else { return }
            if let read { mine = read }
        }
    }

    private func askStop(_ boost: PlacedBoost) {
        Task { stopping = await BoostStopChoice.make(boost, knownReset: nil, model: model) }
    }

    private func stop(_ boost: PlacedBoost) {
        guard !busy else { return }
        let requestedScope = scope
        busy = true; error = nil
        Task {
            defer { busy = false }
            do {
                guard let next = try await BoostStop.run(boost, model: model), scope == requestedScope else { return }
                mine = next
            } catch {
                guard scope == requestedScope else { return }
                self.error = FamilyText.message(for: error)
            }
        }
    }
}

enum VoiceInputService: String, CaseIterable {
    case doubao, gemini

    var title: String {
        switch self {
        case .doubao: String(localized: "Doubao (ByteDance)")
        case .gemini: String(localized: "Gemini (Google)")
        }
    }

    static func title(_ value: String) -> String { VoiceInputService(rawValue: value)?.title ?? String(localized: "Unavailable") }
}

struct VoiceInputSettingsView: View {
    @Environment(AppModel.self) private var model
    @State private var pending: (login: String, value: String)?
    @State private var saving = false
    @State private var error: String?
    @ScaledMetric(relativeTo: .body) private var checkSize: CGFloat = 18
    private var choice: String? {
        if let pending, pending.login == model.listeningAuthorizationID { return pending.value }
        return model.personalSpeechInput
    }

    var body: some View {
        SettingsPage(title: String(localized: "Voice input")) {
            Form {
                Section {
                    ForEach(VoiceInputService.allCases, id: \.self) { service in
                        Button { save(service.rawValue) } label: {
                            HStack {
                                Text(service.title).font(AppFont.rowTitle).foregroundStyle(InstantStyle.ink)
                                Spacer(minLength: 4)
                                if choice == service.rawValue { ImpoIcon("checkmark", size: checkSize).foregroundStyle(InstantStyle.forest).accessibilityHidden(true) }
                            }.frame(minHeight: 44).contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .disabled(saving || model.listeningAuthorizationID == nil)
                        .accessibilityAddTraits(choice == service.rawValue ? .isSelected : [])
                        .accessibilityIdentifier("settings.voiceInput.\(service.rawValue)")
                    }
                    if saving { ProgressView("Saving…") }
                    if let error { Text(error).font(AppFont.meta).foregroundStyle(InstantStyle.destructive) }
                } footer: {
                    Text(InterfaceLanguage.isChinese(InterfaceLanguage.current)
                         ? String(localized: "Doubao works well for Chinese speech. You can also choose Gemini. If your chosen service is unavailable, Impo can use the other one.")
                         : String(localized: "Choose which service turns your speech into text. If it is unavailable, Impo can use the other one.")).font(AppFont.meta)
                        .accessibilityIdentifier("settings.voiceInput.note")
                }.listRowBackground(InstantStyle.paperElevated)
            }.scrollContentBackground(.hidden)
        }
        .task(id: model.listeningAuthorizationID) { await load() }
    }

    private func load() async {
        guard let session = ProStore.Session(model) else { error = String(localized: "Connect to your account to choose a voice input service."); return }
        do {
            _ = try await ProStore.shared.readProfile(session, model: model)
        } catch is CancellationError {}
        catch {
            if model.listeningAuthorizationID == session.login, model.personalSpeechInput == nil {
                self.error = String(localized: "Couldn't load your voice input setting. Please try again.")
            }
        }
    }

    private func save(_ value: String) {
        guard !saving, value != choice, let session = ProStore.Session(model) else { return }
        let ticket = model.personalSpeechInputOrder.start()
        saving = true; error = nil; pending = (session.login, value)
        Task {
            defer { saving = false; pending = nil }
            do {
                let profile = try await session.client.updateProfile(speechInput: value)
                try session.check(model)
                if let input = profile.speechInput, model.personalSpeechInputOrder.confirm(ticket) {
                    model.applyPersonalSpeechInput(input, login: session.login)
                }
                if profile.speechInput != value { error = String(localized: "Your choice wasn't saved. Please try again.") }
            } catch is CancellationError {
            } catch { if model.listeningAuthorizationID == session.login { self.error = String(localized: "Couldn't save your choice. Please try again.") } }
        }
    }
}
