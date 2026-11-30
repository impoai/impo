import SwiftUI
import PhotosUI
import AVFAudio
import InstantClient

// Existing Settings editors grouped by the person, the space and this device (contracts/settings.md).

/// A Settings panel: the shared back header over its content.
struct SettingsPage<Content: View>: View {
    let title: String
    var space = false
    @Environment(AppModel.self) private var model
    @ViewBuilder var content: Content
    @Environment(\.dismiss) private var dismiss
    var body: some View {
        ZStack {
            InstantBackground()
            VStack(spacing: 0) {
                BackHeader(title: title, onBack: { dismiss() }, wrapsTitle: true)
                if space { Text(SettingsText.spaceHeader(family: model.activeFamilyName)).font(AppFont.meta).foregroundStyle(InstantStyle.muted).frame(maxWidth: .infinity, alignment: .leading).padding(.horizontal, AppLayout.pageInset).padding(.vertical, AppSpace.s2) }
                content
            }.padding(.top, AppSpace.s2)
        }.foregroundStyle(InstantStyle.ink).tint(InstantStyle.forest).presentationDragIndicator(.visible)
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
    @State private var showPlan = false
    @State private var name = ""
    @State private var savingName = false
    @State private var nameError: String?
    @State private var nameSaved = false
    @State private var personalPlan: AccountPlan?
    @State private var planLoaded = false

    var body: some View {
        SettingsPage(title: "Account") {
            PanelScroll {
                panelGroup("Your name") {
                    YourNameField(name: $name)
                    Button(savingName ? "Saving…" : "Save") { saveName() }.buttonStyle(SecondaryButtonStyle()).disabled(savingName || name == model.displayName)
                    if nameSaved { Text("Saved").font(AppFont.meta) }
                    if let nameError { Text(nameError).font(AppFont.meta).foregroundStyle(InstantStyle.destructive) }
                }
                panelGroup("Sign-in and security") {
                    if let contact = model.accountContact {
                        Text(contact).font(AppFont.body).accessibilityIdentifier("settings.account.contact")
                    } else {
                        Text(model.useLiveBackend ? "Connected to your Impo server" : "Not signed in").font(AppFont.body).foregroundStyle(InstantStyle.muted)
                    }
                    if model.usesRealAuth {
                        if let phone = model.accountPhone, phone != model.accountContact {
                            Text(phone).font(AppFont.body).accessibilityIdentifier("settings.phone")
                        } else if model.accountPhone == nil {
                            Button("Add phone number") { addingPhone = true }
                                .buttonStyle(SecondaryButtonStyle()).fixedSize().accessibilityIdentifier("settings.add-phone")
                        }
                    }
                }
                if model.useLiveBackend {
                    panelGroup("Plan") {
                        VStack(alignment: .leading, spacing: AppSpace.s4) {
                            ImpoBrandMark(size: 32).frame(width: 24, height: 32).accessibilityHidden(true)
                            Text(personalPlan.map { $0.isPro ? "Impo Pro" : "Free" } ?? "Plan").font(AppFont.h3)
                            Text(planText).font(AppFont.body).fixedSize(horizontal: false, vertical: true).accessibilityIdentifier("settings.plan")
                            Button(personalPlan?.isPro == true ? "Manage plan" : "See Impo Pro") { showPlan = true }
                                .buttonStyle(SecondaryButtonStyle()).fixedSize().disabled(personalPlan == nil)
                        }.frame(maxWidth: .infinity, alignment: .leading).padding(AppSpace.s5).paperSurface()
                    }
                }
                if SettingsText.showsPublicLinks(family: model.isFamilyContext) { ProfileLinksSection() }
                if model.usesRealAuth {
                    Button(role: .destructive) { confirmDelete = true } label: { Text("Delete account") }
                        .buttonStyle(TextButtonStyle())
                        .accessibilityIdentifier("settings.delete-account")
                }
            }
        }
        .task(id: model.accountScope) {
            name = model.displayName
            personalPlan = try? await model.accountClient()?.profile().plan
            planLoaded = true
        }
        .sheet(isPresented: $addingPhone) { AddPhoneView(origin: .settings) }
        .sheet(isPresented: $confirmDelete) { DeleteAccountView() }
        .sheet(isPresented: $showPlan, onDismiss: {
            let scope = model.accountScope
            Task {
                let plan = try? await model.accountClient()?.profile().plan
                if model.accountScope == scope { personalPlan = plan }
            }
        }) { ProPaywallView(reason: .plan, personalPlan: personalPlan) }
    }

    private func saveName() {
        let value = AppModel.cleanDisplayName(name)
        guard !value.contains("\0"), let client = model.accountClient() else { nameError = "Connect to your account to save your name."; return }
        let scope = model.accountScope
        savingName = true; nameSaved = false; nameError = nil
        Task {
            defer { savingName = false }
            do {
                let profile = try await client.updateProfile(displayName: value)
                guard model.accountScope == scope else { return }
                guard (profile.displayName ?? "") == value else { nameError = "Your name wasn't saved. Please try again."; return }
                model.displayName = value; model.persistProfile(); name = value; nameSaved = true
            } catch { if model.accountScope == scope { nameError = "Couldn't save your name. Please try again." } }
        }
    }

    private var planText: String {
        guard planLoaded else { return "Checking your plan…" }
        guard personalPlan != nil else { return "Your plan is unavailable. Reopen Account to try again." }
        guard let plan = personalPlan, plan.isPro else {
            return "Free · Pro adds Power mode, better images and Rewinds up to 8 hours. Your account's plan applies on every device."
        }
        let date = plan.expiresAt.map { " · \(plan.willRenew == false ? "ends" : "renews") \($0.formatted(date: .abbreviated, time: .omitted))" } ?? ""
        return "You're on Impo Pro\(date). Your plan applies on every device."
    }
}


struct YourAgentSettingsView: View {
    @Environment(AppModel.self) private var model
    @State private var photo: PhotosPickerItem?
    @State private var saving = false
    @State private var saved = false
    @State private var error: String?
    var body: some View {
        SettingsPage(title: "Agent", space: true) {
            Form {
                Section {
                    AssistantAvatar(index: model.avatarIndex, size: 84)
                    AvatarChoices(selecting: saving) { save(avatar: $0) }
                    if !model.isFamilyContext {
                        PhotosPicker(selection: $photo, matching: .images) {
                            ImpoLabel("Choose a photo", icon: "image")
                        }.disabled(saving).accessibilityIdentifier("assistant.avatar.photo")
                    }
                    Text(SettingsText.agentIntro(family: model.activeFamilyName)).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
                    if saving { ProgressView("Saving…") }
                    if saved { Text("Saved").font(AppFont.meta) }
                    if let error { Text(error).font(AppFont.meta).foregroundStyle(InstantStyle.destructive) }
                }.listRowBackground(InstantStyle.paperElevated)
                CustomInstructionsSection(title: "Custom instructions")
            }.scrollContentBackground(.hidden)
        }
        .task { await model.refreshProfile() }
        .onChange(of: photo) { _, selection in
            if let selection { save(avatar: 6, photo: selection) }
        }
    }

    private func save(avatar: Int, photo selection: PhotosPickerItem? = nil) {
        guard !saving, model.liveClient() != nil else { error = "Connect to your account to save your avatar."; return }
        let scope = model.listeningScope
        saving = true; saved = false; error = nil
        Task {
            defer { saving = false; photo = nil }
            do {
                let data: Data?
                if let selection {
                    guard let original = try await selection.loadTransferable(type: Data.self),
                          let image = UIImage(data: original), let encoded = image.jpegData(compressionQuality: 0.85) else {
                        error = "Couldn't open that photo."
                        return
                    }
                    data = encoded
                } else {
                    data = nil
                }
                guard model.listeningScope == scope else { return }
                try await model.saveAgentAvatar(avatar, photo: data)
                saved = true
            } catch is CancellationError {}
            catch { if model.listeningScope == scope { self.error = "Couldn't save your avatar. Please try again." } }
        }
    }
}

/// The avatars in display order: Impo's own mark first, then the animals. Each keeps its stored index.
struct AvatarChoices: View {
    @Environment(AppModel.self) private var model
    var selecting = false
    var select: (Int) -> Void
    var body: some View {
        HStack(spacing: AppSpace.s1) {
            ForEach(AssistantLook.choices, id: \.rawValue) { look in
                let index = look.rawValue
                Button { select(index) } label: {
                    AssistantAvatar(index: index, size: 42)
                        .padding(AppSpace.s1)
                        .background(model.avatarIndex == index ? InstantStyle.accentMuted : .clear, in: RoundedRectangle(cornerRadius: 17, style: .continuous))
                        .overlay(RoundedRectangle(cornerRadius: 17, style: .continuous).stroke(model.avatarIndex == index ? InstantStyle.forest : .clear, lineWidth: 1.3))
                }.buttonStyle(.plain).disabled(selecting).accessibilityLabel("\(look.name) avatar")
                    .accessibilityIdentifier("assistant.avatar.\(index)")
                    .accessibilityAddTraits(model.avatarIndex == index ? .isSelected : [])
            }
        }.padding(.vertical, AppSpace.s1)
    }
}

/// Notification delivery belongs to the person, independently of the open space.
struct NotificationsTodayView: View {
    @Environment(AppModel.self) private var model
    @Environment(ClientPermissions.self) private var permissions
    @Environment(\.openURL) private var openURL
    @State private var push = PushNotifications.shared
    private var device: String { SettingsText.device(isPad: UIDevice.current.userInterfaceIdiom == .pad).replacingOccurrences(of: "This ", with: "") }
    var body: some View {
        SettingsPage(title: "Notifications") {
            Form {
                Section {
                    category("Main Chat replies", .chat)
                    category("Conversation replies", .tasks)
                    category(FeatureNames.moments, .brief)
                    category("Triggers", .scheduledTasks)
                    category("Reminders", .reminders)
                    category("Shared gadgets", .gadgets)
                    if model.familyShown { category("Group", .family) }
                    if push.saving { ProgressView("Saving…") }
                    if push.loaded && !push.permissionAllowed {
                        Button("Notifications are off on this \(device). Open notification settings") {
                            if let url = URL(string: UIApplication.openNotificationSettingsURLString) { openURL(url) }
                        }.font(AppFont.meta)
                    }
                    if let error = push.error { Text(error).font(AppFont.meta); Button("Retry") { Task { await push.refresh() } } }
                } header: { SectionEyebrow(text: "Notify me about") } footer: {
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
        SettingsPage(title: FeatureNames.moments, space: true) {
            Form {
                Section {
                    Toggle("Suggestions in Moments", isOn: Binding(get: { today.settings?.enabled ?? true }, set: { save($0) }))
                        .disabled(saving || today.settings == nil || !today.isLive).accessibilityIdentifier("today.enabled")
                    if saving { ProgressView("Saving…") }
                    if let error { Text(error).font(AppFont.meta).foregroundStyle(InstantStyle.destructive) }
                    if let error = today.error { Text(error).font(AppFont.meta); Button("Retry") { Task { await today.loadSettings() } } }
                } footer: {
                    Text("Impo checks your calendar, mail, task apps, Rewinds and chats about every four hours during the day, and adds something only when it is worth your attention. Nothing is sent between 23:00 and 07:00.").font(AppFont.meta)
                }.listRowBackground(InstantStyle.paperElevated)
                Section {
                    Button("Restore hidden suggestions") { confirmRestore = true }.disabled(saving || !today.isLive)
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
            catch { self.error = "Couldn't save your choice. Please try again." }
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

    private var deviceName: String { SettingsText.device(isPad: UIDevice.current.userInterfaceIdiom == .pad).replacingOccurrences(of: "This ", with: "") }

    var body: some View {
        SettingsPage(title: "Permissions") {
            PanelScroll {
                panelGroup("Notifications") {
                    Text(notificationStatus).font(AppFont.body).accessibilityIdentifier("phone.notifications")
                    if permissions.notification == .notDetermined {
                        Button("Enable notifications") { Task { await permissions.requestNotifications(); await PushNotifications.shared.refresh() } }
                            .buttonStyle(SecondaryButtonStyle()).fixedSize()
                    } else {
                        settingsLink("Open notification settings", UIApplication.openNotificationSettingsURLString)
                    }
                }
                panelGroup("Microphone") {
                    Text(microphoneStatus).font(AppFont.body).accessibilityIdentifier("phone.microphone")
                    Text("Used for voice messages, Calls and Rewind.").font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                    if microphone == .denied { settingsLink("Open \(deviceName) Settings", UIApplication.openSettingsURLString) }
                }
                panelGroup("Location") {
                    Text(locationStatus).font(AppFont.body).accessibilityIdentifier("phone.location")
                    Text("Used when you ask about places near you (your position goes to Impo and its AI services for that answer) and to set your city in Language & region.")
                        .font(AppFont.meta).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
                    if permissions.cityPermission == .notDetermined {
                        Button("Enable automatic location") { Task { await permissions.activate(context: model, forceCity: true, offerCityFallback: false) } }
                            .buttonStyle(SecondaryButtonStyle()).fixedSize().disabled(permissions.updatingCity || !model.isLive)
                    } else if permissions.cityPermission != .restricted {
                        settingsLink("Open location settings", UIApplication.openSettingsURLString)
                    }
                }
                panelGroup("Apple apps on this \(deviceName)") {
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
        case .authorized, .provisional, .ephemeral: "Allowed"
        case .denied: "Off in \(deviceName) Settings"
        case .notDetermined: "Not asked yet"
        case nil: "Checking…"
        }
    }
    private var microphoneStatus: String {
        switch microphone {
        case .granted: "Allowed"
        case .denied: "Off in \(deviceName) Settings"
        default: "Asked the first time you talk to your agent or start a Rewind"
        }
    }
    private var locationStatus: String {
        switch permissions.cityPermission {
        case .authorized: "Allowed while using Impo"
        case .denied: "Off in \(deviceName) Settings"
        case .restricted: "Location is restricted on this \(deviceName)."
        case .notDetermined: "Not asked yet"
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
        SettingsPage(title: "Help & support") {
            PanelScroll {
                VStack(alignment: .leading, spacing: 0) {
                    row("Contact support", detail: Self.supportEmail, icon: "mail") { mail(subject: "Impo support") }
                        .accessibilityIdentifier("settings.support")
                    row("Discord support", detail: "Get help from the Impo community", icon: "message-circle") { openURL(Self.discordURL) }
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
    @Environment(\.openURL) private var openURL
    @State private var notices: String?
    var body: some View {
        SettingsPage(title: "About Impo") {
            PanelScroll {
                panelGroup("Impo on your other devices") {
                    Link("Download Impo", destination: URL(string: "https://impo.ai/")!)
                }
                panelGroup("Policies") {
                    Link("Privacy Policy", destination: HelpAboutView.privacyURL)
                    Link("Terms of Service", destination: HelpAboutView.termsURL)
                }
                panelGroup("Open-source notices") {
                    ForEach(["ImpoLicense", "AGenUILicenses", "IconLicenses", "PlaceDataLicenses", "ResponseRenderingLicenses", "ModelMakerNotices"], id: \.self) { name in
                        Button(noticeTitle(name)) {
                            notices = Bundle.main.url(forResource: name, withExtension: "txt").flatMap { try? String(contentsOf: $0, encoding: .utf8) } ?? "No notices available."
                        }
                    }
                }
                Text("Impo \(HelpAboutView.version)").font(AppFont.meta).foregroundStyle(InstantStyle.muted)
            }
        }.sheet(isPresented: Binding(get: { notices != nil }, set: { if !$0 { notices = nil } })) {
            SettingsPage(title: "Open-source notices") { ScrollView { Text(notices ?? "").font(AppFont.meta).padding(AppLayout.pageInset).textSelection(.enabled) } }
        }
    }
    private func noticeTitle(_ name: String) -> String {
        switch name {
        case "ImpoLicense": "Impo"
        case "AGenUILicenses": "AGenUI"
        case "IconLicenses": "Icons"
        case "PlaceDataLicenses": "Place data"
        case "ResponseRenderingLicenses": "Response rendering"
        default: "Model maker marks"
        }
    }

}

/// Owner-scoped mode and Power models, shared by the everyday and Debug entry points.
struct ModelSettingsView: View {
    @Environment(AppModel.self) private var model
    @State private var paywall: ProPaywallReason?

    var body: some View {
        SettingsPage(title: "Model", space: true) {
            PanelScroll {
                panelGroup("Mode") {
                    VStack(spacing: 0) {
                        modeRow("Balanced", detail: "Fast and economical for everyday tasks.")
                        Divider().padding(.horizontal, AppSpace.s4)
                        modeRow("Power", detail: "More capable for reasoning and detailed work.")
                    }.paperSurface()
                }
                if model.modeLoaded && model.mode == "Power" {
                    panelGroup("Power model") {
                        if let models = model.debugModels, !models.power.isEmpty {
                            VStack(spacing: 0) {
                                ForEach(models.power) { choice in
                                    modelRow(choice, isDefault: choice.id == models.power.first?.id)
                                    if choice.id != models.power.last?.id { Divider().padding(.leading, 56) }
                                }
                            }.paperSurface()
                        } else if !model.debugModelBusy && model.debugModelError == nil {
                            Text("No Power models are available.").font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
                        }
                    }
                }
                Text(footer).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                    .fixedSize(horizontal: false, vertical: true)
                if model.debugMode, let models = model.debugModels {
                    panelGroup("All models (Debug)") {
                        VStack(spacing: 0) {
                            ForEach(models.catalog) { choice in
                                modelRow(choice, debug: true)
                                if choice.id != models.catalog.last?.id { Divider().padding(.leading, 56) }
                            }
                        }.paperSurface()
                    }
                }
                if model.modeBusy || model.debugModelBusy {
                    ProgressView(model.modeBusy ? "Saving…" : "Loading models…").font(AppFont.meta)
                }
                if let error = model.modeError ?? model.debugModelError {
                    Text(error).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
                    Button("Retry") { Task { await model.refreshMode() } }
                        .buttonStyle(SecondaryButtonStyle()).disabled(busy)
                }
            }
        }
        .task { await model.refreshMode() }
        .sheet(item: $paywall) { ProPaywallView(reason: $0) }
    }

    private var busy: Bool { model.modeBusy || model.debugModelBusy }
    private var footer: String {
        if let family = model.activeFamilyName {
            return "Applies to the next reply and Moments post on all your devices for everyone in \(family). Work already running keeps its model."
        }
        return "Applies to the next reply and Moments post on all your devices. Work already running keeps its model."
    }

    private func modeRow(_ name: String, detail: String) -> some View {
        let selected = model.modeLoaded && model.mode == name
        return Button {
            if name == "Power" && !model.isPro { paywall = .power }
            else { Task { await model.selectMode(name) } }
        } label: {
            HStack(spacing: AppSpace.s3) {
                VStack(alignment: .leading, spacing: AppSpace.s1) {
                    HStack(spacing: AppSpace.s2) {
                        Text(name).font(AppFont.rowTitle)
                        if name == "Power" {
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
        }.buttonStyle(.plain).disabled(busy || !model.modeLoaded)
            .accessibilityIdentifier("settings.mode.\(name.lowercased())")
            .accessibilityAddTraits(selected ? .isSelected : [])
    }

    private func modelRow(_ choice: AgentModelChoice, isDefault: Bool = false, debug: Bool = false) -> some View {
        let selected = model.mode == "Power" && model.debugModels?.selectedID(model.agentModel) == choice.id
        return Button {
            if !model.isPro { paywall = .power }
            else { Task { await model.selectDebugModel(isDefault ? nil : choice.id, debug: debug) } }
        } label: {
            HStack(spacing: AppSpace.s3) {
                ModelMakerMark(maker: choice.maker).frame(width: 24, height: 24)
                VStack(alignment: .leading, spacing: 3) {
                    Text(choice.name).font(AppFont.rowTitle).fixedSize(horizontal: false, vertical: true)
                    Text(choice.makerName + (isDefault ? " · Default" : "")).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                }
                Spacer(minLength: AppSpace.s2)
                Circle().strokeBorder(selected ? InstantStyle.forest : InstantStyle.muted, lineWidth: 1.5)
                    .overlay { if selected { Circle().fill(InstantStyle.forest).padding(5) } }.frame(width: 22, height: 22).accessibilityHidden(true)
            }.padding(AppSpace.s4).frame(minHeight: 64).contentShape(Rectangle())
        }.buttonStyle(.plain).disabled(busy || !model.modeLoaded)
            .accessibilityIdentifier("settings.model.\(choice.id)")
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
    @State private var usage: SpaceUsage?
    @State private var failed = false
    @State private var loading = false

    var body: some View {
        SettingsPage(title: "Usage", space: true) {
            PanelScroll {
                VStack(alignment: .leading, spacing: AppSpace.s3) {
                    if let usage {
                        VStack(alignment: .leading, spacing: AppSpace.s3) {
                            HStack(spacing: AppSpace.s3) {
                                Text(usage.isGroupUsage ? "Group owner's usage" : "This week").font(AppFont.rowTitle)
                                Spacer(minLength: 4)
                                Text(SettingsText.usage(usage, loading: false)).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
                            }
                            ProgressView(value: Double(min(max(usage.percent, 0), 100)), total: 100).progressViewStyle(.linear)
                                .tint(usage.usesLighterModel ? InstantStyle.attention : InstantStyle.accent)
                                .accessibilityLabel("Usage this week").accessibilityValue("\(usage.percent)% used")
                            if let resets = SettingsText.usageResets(usage.resetsAt) {
                                Text(resets).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                            }
                            if usage.usesLighterModel {
                                Text(usage.isGroupUsage ? "The group owner's weekly allowance is used up. Impo uses a lighter model until it resets." : "This week's usage is used up. Impo uses a lighter model until it resets.").font(AppFont.meta)
                            }
                            if let breakdown = usage.breakdown {
                                Text("Personal · \(breakdown.personalPercent)% of allowance").font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                                Text("Groups you own · \(breakdown.groupsPercent)% of allowance").font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                            }
                        }.padding(AppSpace.s4).frame(maxWidth: .infinity, alignment: .leading).paperSurface()
                            .accessibilityIdentifier("settings.usage.card")
                    } else if failed {
                        VStack(alignment: .leading, spacing: AppSpace.s3) {
                            Text("Usage is unavailable right now.").font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
                            Button("Try again") { Task { await load() } }
                                .buttonStyle(SecondaryButtonStyle()).fixedSize().disabled(loading)
                                .accessibilityIdentifier("settings.usage.retry")
                        }
                    } else {
                        Text("Loading…").font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
                    }
                    if let usage {
                        Text(SettingsText.usageFooter(pro: model.isPro, group: usage.isGroupUsage)).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }
            }
        }
        .task(id: model.listeningScope) { usage = nil; failed = false; await load() }
        .onChange(of: phase) { _, phase in if phase == .active { Task { await load() } } }
    }

    private func load() async {
        let scope = model.listeningScope
        guard let client = model.liveClient() else { usage = nil; failed = true; return }
        loading = true
        defer { loading = false }
        do {
            let value = try await client.usage()
            guard !Task.isCancelled, model.listeningScope == scope else { return }
            usage = value; failed = false
        } catch {
            guard !Task.isCancelled, model.listeningScope == scope else { return }
            usage = nil; failed = true
        }
    }
}

enum VoiceInputService: String, CaseIterable {
    case doubao, gemini

    var title: String {
        switch self {
        case .doubao: "Doubao (ByteDance)"
        case .gemini: "Gemini (Google)"
        }
    }

    static func title(_ value: String) -> String { VoiceInputService(rawValue: value)?.title ?? value }
}

struct VoiceInputSettingsView: View {
    @Environment(AppModel.self) private var model
    @State private var choice: String?
    @State private var saving = false
    @State private var error: String?
    @ScaledMetric(relativeTo: .body) private var checkSize: CGFloat = 18

    var body: some View {
        SettingsPage(title: "Voice input") {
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
                        .disabled(saving || choice == nil)
                        .accessibilityAddTraits(choice == service.rawValue ? .isSelected : [])
                        .accessibilityIdentifier("settings.voiceInput.\(service.rawValue)")
                    }
                    if saving { ProgressView("Saving…") }
                    if let error { Text(error).font(AppFont.meta).foregroundStyle(InstantStyle.destructive) }
                } footer: {
                    Text("Doubao is best for Chinese. Gemini is best for other languages.").font(AppFont.meta)
                        .accessibilityIdentifier("settings.voiceInput.note")
                }.listRowBackground(InstantStyle.paperElevated)
            }.scrollContentBackground(.hidden)
        }
        .task(id: model.accountScope) { await load() }
    }

    private func load() async {
        let scope = model.accountScope
        guard let client = model.accountClient() else { error = "Connect to your account to choose a voice input service."; return }
        do {
            let profile = try await client.profile()
            guard model.accountScope == scope else { return }
            choice = profile.speechInput
        } catch is CancellationError {}
        catch { if model.accountScope == scope { self.error = "Couldn't load your voice input setting. Please try again." } }
    }

    private func save(_ value: String) {
        guard !saving, value != choice, let client = model.accountClient() else { return }
        let scope = model.accountScope, previous = choice
        saving = true; error = nil; choice = value
        Task {
            defer { saving = false }
            do {
                let profile = try await client.updateProfile(speechInput: value)
                guard model.accountScope == scope else { return }
                if profile.speechInput != value { choice = profile.speechInput ?? previous; error = "Your choice wasn't saved. Please try again." }
            } catch { if model.accountScope == scope { choice = previous; self.error = "Couldn't save your choice. Please try again." } }
        }
    }
}
