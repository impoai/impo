import SwiftUI
import Observation
import InstantClient

private let libraryInk = InstantStyle.ink
private let libraryMuted = InstantStyle.muted
private let libraryAction = InstantStyle.forest

struct SettingsView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.openURL) private var openURL
    var onBack: () -> Void
    @State private var sheet: SettingsSheet?
    @State private var showReset = false
    @State private var confirmSignOut = false
    @State private var confirmDelete = false
    @State private var signingOut = false
    @State private var accountError: String?
    @State private var avatarTaps = 0
    @State private var lastAvatarTap = Date.distantPast
    @State private var debugNotice: String?

    private static let privacyURL = URL(string: "https://impo.ai/privacy/")!
    private static let termsURL = URL(string: "https://impo.ai/terms/")!
    private static let supportEmail = "info@impo.ai"
    private static let discordURL = URL(string: "https://discord.gg/84ZYn3xcGV")!

    var body: some View {
        @Bindable var model = model
        ZStack {
            InstantBackground()
            VStack(spacing: 0) {
                if sheet == nil {
                    BackHeader(title: "Settings", onBack: onBack)
                        .accessibilityIdentifier("settings.back")
                } else {
                    // Keep the covered header's space without exposing a second Back action.
                    Color.clear.frame(height: AppLayout.headerHeight).accessibilityHidden(true)
                }
                ScrollView {
                    VStack(alignment: .leading, spacing: AppSpace.s5) {
                        PageHeading(title: "Settings")
                        accountCard
                        section("You") {
                            settingsRow("Your profile", detail: "Your name and what \(model.assistantName) knows about you", icon: "user") { sheet = .profile }
                                .accessibilityIdentifier("settings.profile")
                            settingsRow("Connections", detail: "Calendar, Health, Gmail and 100+ apps", icon: "link") { sheet = .connections }
                                .accessibilityIdentifier("settings.connections")
                            settingsRow("Gadgets", detail: "Set up hardware that talks to \(model.assistantName)", icon: "waypoints") { sheet = .gadgets }
                                .accessibilityIdentifier("settings.gadgets")
                            settingsRow("Notifications", detail: "Conversations, triggers and Today", icon: "bell") {
                                sheet = .notifications
                            }.accessibilityIdentifier("settings.notifications")
                            if model.useLiveBackend {
                                settingsRow("Plan", detail: model.planSummary, icon: "sun") { model.paywall = .plan }
                                    .accessibilityIdentifier("settings.plan")
                            }
                        }
                        section(model.modeLoaded ? "Mode" : "Mode preview") {
                            VStack(alignment: .leading, spacing: AppSpace.s3) {
                                HStack(spacing: AppSpace.s2) {
                                    modeChoice("Balanced", description: "Fast and economical for everyday tasks.")
                                    modeChoice("Power", description: "More capable for reasoning and detailed work.", pro: true)
                                }
                                modeDescriptions
                                Text(model.modeLoaded
                                     ? "Applies to your next conversation reply and Brief on all your devices. Work already running keeps its current model."
                                     : "Preview the upcoming model options. Switching is not available yet.")
                                    .font(AppFont.meta).foregroundStyle(libraryMuted)
                                if model.modeBusy { ProgressView(model.modeLoaded ? "Saving mode…" : "Checking availability…").font(AppFont.meta) }
                                if let error = model.modeError {
                                    Text(error).font(AppFont.meta).foregroundStyle(libraryMuted)
                                    Button(model.modeLoaded ? "Retry" : "Check availability") { Task { await model.refreshMode() } }.disabled(model.modeBusy)
                                        .buttonStyle(SecondaryButtonStyle()).fixedSize()
                                }
                            }.padding(.horizontal, AppSpace.s1)
                        }
                        section("Appearance") { AppearancePicker().padding(.horizontal, AppSpace.s1) }
                        section("About") {
                            settingsRow("Privacy Policy", icon: "shield-check", symbol: "arrow.up.right") { openURL(Self.privacyURL) }
                                .accessibilityIdentifier("settings.privacy")
                            settingsRow("Terms of Service", icon: "file-text", symbol: "arrow.up.right") { openURL(Self.termsURL) }
                                .accessibilityIdentifier("settings.terms")
                            settingsRow("Contact support", detail: Self.supportEmail, icon: "envelope", symbol: "arrow.up.right") { mail(subject: "Impo support") }
                                .accessibilityIdentifier("settings.support")
                            settingsRow("Discord support", detail: "Get help from the Impo community", icon: "message-circle", symbol: "arrow.up.right") { openURL(Self.discordURL) }
                                .accessibilityIdentifier("settings.discord")
                        }
                        if model.usesRealAuth {
                            section("Account") {
                                Button { confirmSignOut = true } label: { Text("Sign out") }
                                    .buttonStyle(TextButtonStyle())
                                    .disabled(signingOut)
                                    .accessibilityIdentifier("settings.signout")
                                Button(role: .destructive) { confirmDelete = true } label: {
                                    VStack(spacing: 2) {
                                        Text("Delete account")
                                        Text("Permanently delete your account and data").font(AppFont.meta).foregroundStyle(libraryMuted)
                                    }.padding(.vertical, AppSpace.s2)
                                }
                                .buttonStyle(TextButtonStyle())
                                .accessibilityIdentifier("settings.delete-account")
                            }
                            if let accountError {
                                Text(accountError).font(AppFont.meta).foregroundStyle(InstantStyle.accent).padding(.horizontal, AppSpace.s1)
                                    .accessibilityIdentifier("settings.account-error")
                            }
                        }
                        if model.debugMode { debugSections }
                        VStack(spacing: AppSpace.s1) {
                            Text("Impo \(Self.version)").font(AppFont.meta).foregroundStyle(libraryMuted)
                            if let debugNotice { Text(debugNotice).font(AppFont.label).foregroundStyle(libraryMuted).accessibilityIdentifier("settings.debug-notice") }
                        }.frame(maxWidth: .infinity).padding(.bottom, AppSpace.s5).accessibilityIdentifier("settings.version")
                    }.padding(.horizontal, AppLayout.pageInset).padding(.top, AppSpace.s1)
                }.scrollIndicators(.hidden)
            }
            .accessibilityHidden(sheet != nil)
        }
        .task { await model.refreshMode() }
        .foregroundStyle(libraryInk).tint(libraryAction)
        .sheet(item: $sheet) { route in
            Group {
                switch route {
                case .debug: ListeningDebugView()
                case .connections: LibraryConnectionsView()
                case .gadgets: GadgetsView()
                case .notifications: NotificationSettingsView()
                case .profile: ProfileDetailView()
                case .plan: LibraryInfoSheet(title: "Your Impo preview", symbol: "sparkles", text: "Explore your agent, conversations, and personal space. Plans and billing are not available in this preview.")
                case .usage: LibraryInfoSheet(title: "Monthly usage", symbol: "chart.bar.xaxis", text: "Usage information will appear here when plans are available. There is no subscription or allowance attached to this preview.")
                }
            }.swipeToDismiss()
        }
        .confirmationDialog("Sign out of Impo?", isPresented: $confirmSignOut, titleVisibility: .visible) {
            Button("Sign out", role: .destructive) { signOut() }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("Your conversations and memories stay in your account. Rewinds still waiting to upload on this iPhone resume when you sign back in.")
        }
        .sheet(isPresented: $confirmDelete) { DeleteAccountView() }
        .confirmationDialog("Restart the welcome experience?", isPresented: $showReset, titleVisibility: .visible) {
            Button("Restart") { ["instant.demo.notes", "instant.demo.tasks"].forEach(UserDefaults.standard.removeObject(forKey:)); model.resetDemo(); onBack() }
            Button("Cancel", role: .cancel) {}
        }
    }

    private static var version: String {
        let info = Bundle.main.infoDictionary
        let short = info?["CFBundleShortVersionString"] as? String ?? "–"
        let build = info?["CFBundleVersion"] as? String ?? "–"
        return "\(short) (\(build))"
    }

    private var divider: some View { Rectangle().fill(InstantStyle.border).frame(height: AppLayout.hairline) }

    /// The avatar doubles as the hidden Debug switch: seven taps, each within two seconds of the last.
    private var accountCard: some View {
        HStack(spacing: AppSpace.s3) {
            accountAvatar
                .onTapGesture { avatarTapped() }
                .accessibilityAddTraits(.isButton)
                .accessibilityLabel("Account picture")
                .accessibilityIdentifier("settings.avatar")
            VStack(alignment: .leading, spacing: 3) {
                Text(model.accountName.isEmpty ? "Welcome" : model.accountName).font(AppFont.rowTitle).lineLimit(1)
                if let email = model.accountEmail {
                    Text(email).font(AppFont.meta).foregroundStyle(libraryMuted).lineLimit(1).truncationMode(.middle)
                } else {
                    Text(model.useLiveBackend ? "Connected to your Impo server" : "Not signed in").font(AppFont.meta).foregroundStyle(libraryMuted)
                }
            }
            Spacer(minLength: 0)
        }.padding(.horizontal, AppSpace.s1).padding(.vertical, AppSpace.s1)
    }

    private var accountAvatar: some View {
        let initial = model.accountName.first.map { String($0).uppercased() }
        return AsyncImage(url: model.accountImageURL) { phase in
            if let image = phase.image { image.resizable().scaledToFill() }
            else if let initial { Text(initial).font(AppFont.h1).foregroundStyle(InstantStyle.forest) }
            else { Image("JournalRobin").resizable().scaledToFit().padding(AppSpace.s2) }
        }
        .frame(width: 44, height: 44)
        .background(InstantStyle.secondary, in: Circle())
        .clipShape(Circle())
        .overlay(Circle().stroke(InstantStyle.border, lineWidth: 0.8))
        .contentShape(Circle())
    }

    private func avatarTapped() {
        let now = Date()
        avatarTaps = now.timeIntervalSince(lastAvatarTap) < 2 ? avatarTaps + 1 : 1
        lastAvatarTap = now
        guard avatarTaps >= 7 else { return }
        avatarTaps = 0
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

    private func mail(subject: String, body: String = "") {
        var parts = URLComponents()
        parts.scheme = "mailto"
        parts.path = Self.supportEmail
        parts.queryItems = [URLQueryItem(name: "subject", value: subject)] + (body.isEmpty ? [] : [URLQueryItem(name: "body", value: body)])
        if let url = parts.url { openURL(url) }
    }

    /// Previews and developer tools. Visible only in Debug mode.
    @ViewBuilder private var debugSections: some View {
        @Bindable var model = model
        sectionLabel("Debug")
        LibraryCard {
            VStack(alignment: .leading, spacing: AppSpace.s6) {
                membershipCard
                HStack {
                    VStack(alignment: .leading, spacing: AppSpace.s1) {
                        Text("Impo Preview (Demo)").font(AppFont.h2).foregroundStyle(libraryInk)
                        Text("A little space to try things out.").font(AppFont.bodySmall).foregroundStyle(libraryMuted)
                    }
                    Spacer(minLength: 8)
                    Button("Manage") { sheet = .plan }
                        .font(AppFont.ui.weight(.medium)).foregroundStyle(InstantStyle.paperElevated)
                        .padding(.horizontal, AppSpace.s4).padding(.vertical, AppSpace.s3).background(InstantStyle.forest, in: Capsule())
                        .accessibilityIdentifier("settings.manage")
                }
                settingsRow("Monthly Usage (Demo)", detail: "Available when plans launch") { sheet = .usage }
                settingsRow("Billing (Demo)") { sheet = .plan }
            }.padding(AppSpace.s4)
        }
        LibraryCard {
            VStack(alignment: .leading, spacing: AppSpace.s4) {
                // Diagnostics live behind Debug mode (seven taps on the Settings avatar), never in the everyday list.
                settingsRow("Energy diagnostics", detail: "Battery, CPU and device logs") { sheet = .debug }
                    .accessibilityIdentifier("settings.energy")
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
                Button("Restart welcome experience") { showReset = true }
                    .font(AppFont.ui).foregroundStyle(libraryAction).frame(minHeight: 44)
                    .accessibilityIdentifier("settings.restart")
                Button("Turn off Debug mode") { withAnimation { model.debugMode = false; debugNotice = nil } }
                    .font(AppFont.ui).foregroundStyle(libraryMuted).frame(minHeight: 44)
                    .accessibilityIdentifier("settings.debug-off")
            }.padding(AppSpace.s4)
        }
    }

    private var membershipCard: some View {
        VStack(alignment: .leading, spacing: AppSpace.s5) {
            HStack(spacing: AppSpace.s2) {
                ImpoBrandMark(size: 28).frame(width: 20, height: 28).accessibilityHidden(true)
                Text("Impo").font(AppFont.h1)
                Spacer()
                Text("Preview").font(AppFont.meta).padding(.horizontal, AppSpace.s2).padding(.vertical, AppSpace.s1)
                    .overlay(Capsule().stroke(InstantStyle.forest.opacity(0.25), lineWidth: 0.7))
            }
            HStack(alignment: .bottom, spacing: AppSpace.s2) {
                VStack(alignment: .leading, spacing: AppSpace.s2) {
                    Text(model.displayName.isEmpty ? "Welcome" : model.displayName).font(AppFont.h1)
                    Text("Your personal space").font(AppFont.bodySmall).foregroundStyle(libraryMuted)
                }.frame(maxWidth: .infinity, alignment: .leading)
                Image("JournalRobin").resizable().scaledToFit().frame(width: 96, height: 94).accessibilityHidden(true)
            }
        }.padding(AppSpace.s5).frame(maxWidth: .infinity, minHeight: 196, alignment: .leading)
            .background(InstantStyle.secondary, in: RoundedRectangle(cornerRadius: 16))
            .overlay(RoundedRectangle(cornerRadius: 16).stroke(InstantStyle.border, lineWidth: 0.8))
            .accessibilityElement(children: .combine)
    }

    private func modeChoice(_ name: String, description: String, pro: Bool = false) -> some View {
        let selected = model.modeLoaded && model.mode == name
        let locked = pro && !model.isPro
        return Button {
            // A Pro mode on a Free account opens the plan, not a request the server would refuse.
            if locked { model.paywall = .power } else { Task { await model.selectMode(name) } }
        } label: {
            HStack(spacing: AppSpace.s2) {
                Text(name)
                if pro {
                    Text("Pro").font(AppFont.meta.weight(.semibold))
                        .foregroundStyle(selected ? InstantStyle.forest : (locked ? libraryMuted : InstantStyle.onForest))
                        .padding(.horizontal, 6).padding(.vertical, 2)
                        .background(selected ? InstantStyle.onForest : (locked ? InstantStyle.paperElevated : InstantStyle.forest), in: Capsule())
                        .accessibilityLabel(locked ? "Part of Impo Pro" : "Included in your plan")
                }
            }.padding(.horizontal, AppSpace.s1)
        }.buttonStyle(ChoiceChipStyle(selected: selected)).disabled(model.modeBusy || !model.modeLoaded)
            .accessibilityIdentifier("settings.mode.\(name.lowercased())")
            .accessibilityHint(description)
            .accessibilityAddTraits(selected ? .isSelected : [])
    }

    /// Both modes keep their description visible; the selected one sits in a card.
    private var modeDescriptions: some View {
        let modes = [("Balanced", "Fast and economical for everyday tasks."), ("Power", "More capable for reasoning and detailed work.")]
        return VStack(alignment: .leading, spacing: AppSpace.s3) {
            ForEach(modes, id: \.0) { name, description in
                let selected = model.modeLoaded && model.mode == name
                VStack(alignment: .leading, spacing: AppSpace.s1) {
                    Text(name).font(selected ? AppFont.h3 : AppFont.rowTitle)
                    Text(description).font(selected ? AppFont.body : AppFont.bodySmall).foregroundStyle(selected ? libraryInk : libraryMuted)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(selected ? AppSpace.s5 : 0)
                .padding(.horizontal, selected ? 0 : AppSpace.s1)
                .background { if selected { Color.clear.paperSurface() } }
            }
        }.accessibilityElement(children: .combine)
    }

    private func settingsRow(_ title: String, detail: String? = nil, icon: String? = nil, symbol: String? = "chevron.right", destructive: Bool = false, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            ListRowLabel(icon: icon, title: title, detail: detail, trailing: symbol, destructive: destructive)
        }.buttonStyle(RowPressStyle(cornerRadius: AppRadii.md))
    }

    private func sectionLabel(_ title: String) -> some View {
        SectionEyebrow(text: title).padding(.horizontal, AppSpace.s1)
    }

    /// An eyebrow and its rows, flat on the page.
    private func section<Content: View>(_ title: String, @ViewBuilder content: () -> Content) -> some View {
        VStack(alignment: .leading, spacing: AppSpace.s2) {
            sectionLabel(title)
            VStack(alignment: .leading, spacing: 0) { content() }
        }
    }

    private enum SettingsSheet: String, Identifiable {
        case connections, gadgets, profile, plan, usage, debug, notifications
        var id: String { rawValue }
    }
}

struct MemoriesView: View {
    var showsRewinds = true
    @Environment(\.dismiss) private var dismiss
    @Environment(ListeningModel.self) private var listening
    @Environment(AppModel.self) private var model
    @Environment(MemoriesModel.self) private var memories
    @State private var detail: MemoryDetail?

    var body: some View {
        VStack(spacing: 0) {
            if !showsRewinds {
                BackHeader(title: "About you", onBack: { dismiss() })
                    .accessibilityIdentifier("memories.back")
            }
            if showsRewinds {
                EchoSessionsLibrary {
                    Button { listening.toggle() } label: {
                        ImpoLabel(listening.isStarting ? "Cancel" : listening.isListening ? "Stop Rewind" : "Start Rewind",
                                  icon: listening.isStarting ? "x" : listening.isListening ? "square" : "rewind")
                    }.buttonStyle(PrimaryButtonStyle())
                        .accessibilityLabel(listening.isStarting ? "Cancel microphone setup" : listening.isListening ? "Stop Rewind" : "Start Rewind")
                        .accessibilityIdentifier("memories.listening.toggle")
                }
            } else {
                ScrollView {
                    VStack(alignment: .leading, spacing: AppSpace.s4) {
                        Button { detail = .profile } label: { profileCard }.buttonStyle(.plain).accessibilityIdentifier("memories.profile")
                        if let error = memories.error { Text(error).font(AppFont.bodySmall).foregroundStyle(InstantStyle.accent) }
                        Text("All Memories").font(AppFont.h2).padding(.horizontal, AppSpace.s2).padding(.top, AppSpace.s2)
                        Button { detail = .category(.health) } label: { healthCard }.buttonStyle(.plain).accessibilityIdentifier("memories.category.health")
                        LazyVGrid(columns: [GridItem(.flexible(), spacing: AppSpace.s2), GridItem(.flexible(), spacing: AppSpace.s2)], spacing: AppSpace.s2) {
                            ForEach(MemoryCategoryInfo.folders) { folder($0) }
                        }
                        Button { model.selectedTab = 0 } label: {
                            HStack(spacing: AppSpace.s3) {
                                ImpoIcon("plus", size: 20)
                                Text("Tell \(model.assistantName) more about you…").font(AppFont.ui).lineLimit(1).minimumScaleFactor(0.85)
                                Spacer(minLength: 0)
                                ImpoIcon("bubble.left", size: 18)
                            }.foregroundStyle(libraryInk).padding(AppSpace.s4)
                                .instantGlass(cornerRadius: 28)
                        }.buttonStyle(.plain).accessibilityIdentifier("memories.compose")
                        Text(memories.isLive ? "\(model.assistantName) updates these every hour from your conversations and Rewind." : "Memories appear here once \(model.assistantName) is connected.")
                            .font(AppFont.meta).foregroundStyle(libraryMuted).frame(maxWidth: .infinity).multilineTextAlignment(.center)
                    }.padding(.horizontal, AppSpace.s4).padding(.bottom, AppSpace.s6)
                }.scrollIndicators(.hidden)
                    .refreshable { await memories.refresh() }
                    .task { await memories.refresh() }
            }
        }.foregroundStyle(libraryInk)
            .fullScreenCover(item: $detail) { destination in
                Group {
                    switch destination {
                    case .profile: ProfileDetailView()
                    case .category(let info): MemoryCategoryView(info: info)
                    }
                }.swipeToDismiss()
            }
            .onAppear { showRequestedRecording() }
            .onChange(of: model.transcriptNavigationID) { _, _ in showRequestedRecording() }
    }

    private func showRequestedRecording() {
        guard showsRewinds, model.echoNavigationPending else { return }
        model.echoNavigationPending = false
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

struct AssistantView: View {
    @Environment(AppModel.self) private var model
    @State private var editing = false
    @State private var name = ""
    @State private var showMemories = false
    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: AppSpace.s5) {
                HStack { Text(model.assistantName).font(AppFont.h1).lineLimit(1).minimumScaleFactor(0.7); Spacer(); NotificationPermissionButton() }
                    .frame(minHeight: AppLayout.headerHeight)
                Button { showMemories = true } label: {
                    ListRowLabel(icon: "user", title: "About you", detail: "What your agent remembers about you")
                }.buttonStyle(RowPressStyle()).accessibilityIdentifier("assistant.memories")
                    .padding(.horizontal, -AppSpace.s3)
                AssistantAvatar(index: model.avatarIndex, size: 84)
                    .shadow(color: InstantStyle.edgeShadow, radius: 1, y: 1)
                    .shadow(color: InstantStyle.farShadow, radius: 7, y: 5)
                    .padding(.top, AppSpace.s3)
                VStack(alignment: .leading, spacing: AppSpace.s1) {
                    Text("Your everyday companion.").font(AppFont.h1).fixedSize(horizontal: false, vertical: true)
                    Text("A familiar face. A little more you.").font(AppFont.body).foregroundStyle(libraryMuted)
                }
                HStack(spacing: AppSpace.s1) {
                    ForEach(AssistantLook.choices, id: \.rawValue) { look in
                        let index = look.rawValue
                        Button { model.avatarIndex = index; model.persistProfile(); model.syncAccountProfile() } label: {
                            AssistantAvatar(index: index, size: 42)
                                .padding(AppSpace.s1)
                                .background(model.avatarIndex == index ? InstantStyle.accentMuted : .clear, in: RoundedRectangle(cornerRadius: 17, style: .continuous))
                                .overlay(RoundedRectangle(cornerRadius: 17, style: .continuous).stroke(model.avatarIndex == index ? InstantStyle.forest : .clear, lineWidth: 1.3))
                        }.buttonStyle(.plain).accessibilityLabel("\(look.name) avatar")
                            .accessibilityIdentifier("assistant.avatar.\(index)")
                            .accessibilityAddTraits(model.avatarIndex == index ? .isSelected : [])
                    }
                }.padding(.vertical, AppSpace.s1)
                VStack(alignment: .leading, spacing: AppSpace.s2) {
                    Text("Name").font(AppFont.body).foregroundStyle(libraryMuted)
                    HStack {
                        Text(model.assistantName).font(AppFont.body).lineLimit(1)
                        Spacer()
                        Button("Edit") { name = model.assistantName; editing = true }
                            .font(AppFont.ui.weight(.medium)).foregroundStyle(libraryAction).frame(minHeight: 44)
                            .accessibilityIdentifier("assistant.editName")
                    }.padding(.leading, AppSpace.s3).padding(.trailing, AppSpace.s2).frame(minHeight: 44).fieldSurface()
                }
                VStack(alignment: .leading, spacing: AppSpace.s3) {
                    Text("Thoughtful, curious, and here to help.").font(AppFont.h3)
                    Text("This is a place for your agent’s character to take shape. Your name and appearance choices are saved on this device.")
                        .font(AppFont.body).foregroundStyle(libraryMuted)
                }.frame(maxWidth: .infinity, alignment: .leading).padding(AppSpace.s5).paperSurface()
            }.padding(.horizontal, AppLayout.pageInset).padding(.bottom, AppSpace.s8)
        }.scrollIndicators(.hidden).foregroundStyle(libraryInk)
            .fullScreenCover(isPresented: $showMemories) { MemoriesView(showsRewinds: false).swipeToDismiss() }
            .alert("What should I call your agent?", isPresented: $editing) {
                TextField("Name", text: $name).accessibilityIdentifier("assistant.name")
                Button("Save") {
                    let clean = name.trimmingCharacters(in: .whitespacesAndNewlines)
                    if !clean.isEmpty { model.assistantName = String(clean.prefix(30)); model.persistProfile(); model.syncAccountProfile() }
                }
                Button("Cancel", role: .cancel) {}
            }
    }
}

private struct ProfileDetailView: View {
    @Environment(AppModel.self) private var model
    @Environment(MemoriesModel.self) private var memories
    @Environment(\.dismiss) private var dismiss
    @State private var editing = false
    @State private var name = ""
    var body: some View {
        LibrarySheet(title: "", onBack: { dismiss() }) {
            VStack(alignment: .leading, spacing: AppSpace.s5) {
                PageHeading(title: "What I know about \(model.nameOrYou)")
                VStack(alignment: .leading, spacing: AppSpace.s3) {
                    Text("•  Name: \(model.displayName.isEmpty ? "Not set" : model.displayName)")
                    Text("•  Time zone: \(TimeZone.current.identifier)")
                }.font(AppFont.body).frame(maxWidth: .infinity, alignment: .leading).padding(AppSpace.s5).paperSurface()
                Button(model.displayName.isEmpty ? "Add your name" : "Edit your name") { name = model.displayName; editing = true }
                    .buttonStyle(PrimaryButtonStyle()).accessibilityIdentifier("profile.edit")
                Rectangle().fill(InstantStyle.border).frame(height: 1).padding(.vertical, AppSpace.s1)
                MemoryList(info: .personal, title: "About \(model.nameOrYou)")
                MemoryList(info: .preferences, title: "Preferences")
            }
        }.task {
            await memories.load(MemoryCategoryInfo.personal.id)
            await memories.load(MemoryCategoryInfo.preferences.id)
        }.alert("Your name", isPresented: $editing) {
            TextField("Name", text: $name).accessibilityIdentifier("profile.name")
            Button("Save") {
                let clean = name.trimmingCharacters(in: .whitespacesAndNewlines)
                if !clean.isEmpty { model.displayName = String(clean.prefix(40)); model.persistProfile() }
            }
            Button("Cancel", role: .cancel) {}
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
            VStack(alignment: .leading, spacing: AppSpace.s4) {
                MemoryList(info: info, title: nil)
                if info == .health { DeviceAccessCard(kind: "health").padding(.top, AppSpace.s2) }
            }
        }.task { await memories.load(info.id) }
            .refreshable { await memories.load(info.id) }
    }
}

/// One category's memories, newest first, with paging and forgetting.
private struct MemoryList: View {
    @Environment(AppModel.self) private var model
    @Environment(MemoriesModel.self) private var memories
    let info: MemoryCategoryInfo
    let title: String?
    @State private var forgetting: Memory?
    @State private var echoSource: ListeningSegment?
    @State private var loadingEcho = false
    @State private var echoError: String?
    private var items: [Memory] { memories.pages[info.id] ?? [] }
    var body: some View {
        VStack(alignment: .leading, spacing: AppSpace.s3) {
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

private func memoryDate(_ value: String) -> Date? {
    let formatter = ISO8601DateFormatter()
    formatter.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
    return formatter.date(from: value) ?? ISO8601DateFormatter().date(from: value)
}

private struct LibraryConnectionsView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    var body: some View {
        LibrarySheet(title: "Connections", onBack: { dismiss() }) {
            VStack(alignment: .leading, spacing: AppSpace.s4) {
                PageHeading(title: "Make a little more possible.",
                            subtitle: "Choose what your agent can read on this iPhone and from connected accounts. When you ask, the relevant results are sent to Impo and its AI service to answer you.")
                DeviceAccessCard(kind: "calendar")
                DeviceAccessCard(kind: "health")
                DeviceAccessCard(kind: "reminders")
                DeviceAccessCard(kind: "contacts")
                ConnectorsSection()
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

private struct LibraryInfoSheet: View {
    @Environment(\.dismiss) private var dismiss
    let title: String
    let symbol: String
    let text: String
    var body: some View {
        LibrarySheet(title: "", onBack: { dismiss() }) {
            VStack(alignment: .leading, spacing: AppSpace.s5) {
                ImpoIcon(symbol, size: 36).foregroundStyle(libraryAction)
                    .frame(width: 80, height: 80).instantGlass(cornerRadius: 24, tint: InstantStyle.accent.opacity(0.2))
                Text(title).font(AppFont.h1)
                Text(text).font(AppFont.scaled(18)).foregroundStyle(libraryMuted)
            }.frame(maxWidth: .infinity, alignment: .leading).padding(.top, 45)
        }
    }
}

private struct LibrarySheet<Content: View>: View {
    let title: String
    let onBack: () -> Void
    @ViewBuilder var content: Content
    var body: some View {
        ZStack {
            InstantBackground()
            VStack(spacing: 0) {
                BackHeader(title: title, onBack: onBack)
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
