import SwiftUI
import InstantClient

extension AppModel {
    var agentReference: String { assistantName }
    var agentTitle: String { assistantName }
}

/// The words of About you → Overview (contracts/user-model.md), kept identical to web/src/AboutYou.tsx.
enum AboutYouText {
    /// The agent's reference at the start of a sentence.
    static func capital(_ text: String) -> String { text.prefix(1).uppercased() + text.dropFirst() }

    static func commitmentTitle(_ commitment: UserModel.Commitment) -> String {
        commitment.direction == "mine"
            ? String(localized: "You owe \(commitment.counterpart ?? String(localized: "someone"))")
            : String(localized: "\(commitment.counterpart ?? String(localized: "Someone")) owes you")
    }

    static func due(_ dueAt: String?, now: Date = Date()) -> String {
        guard let dueAt, let date = date(dueAt) else { return String(localized: "No due date") }
        return date < now ? String(localized: "Overdue since \(String(describing: day(date)))") : String(localized: "Due \(String(describing: day(date)))")
    }

    static func closed(_ commitment: UserModel.Commitment) -> String {
        let status = commitment.status == "done" ? String(localized: "Done") : String(localized: "Won't happen")
        return " · \(status)" + (commitment.closedAt.flatMap(date).map { " \(day($0))" } ?? "")
    }

    static func threadMeta(_ thread: UserModel.Thread) -> String {
        (thread.status == "paused" ? String(localized: "Paused · ") : "") + String(localized: "Last mentioned ") + (date(thread.lastActivityAt).map(day) ?? "")
    }

    static func empty(_ agent: String) -> String {
        String(localized: "As you talk with \(agent) and record Rewinds, what you are working on, what you promised people and who they are appear here.")
    }

    /// "Oct 30": the month and day, in the user's region format.
    static func day(_ date: Date) -> String { date.formatted(.dateTime.month(.abbreviated).day()) }

    static func date(_ value: String) -> Date? {
        ServerDate.parse(value)
    }
}

/// Settings → About you: everything about the user and everything that is theirs (docs/user-database.md).
/// Overview is the user model, Memories the facts, Profile what the user tells the agent directly,
/// Saved logins the credentials the agent may use (shown when the server enables them).
struct AboutYouView: View {
    enum Tab: String, CaseIterable, Identifiable {
        case overview, memories
        var id: String { rawValue }
        var title: String {
            switch self {
            case .overview: String(localized: "Overview")
            case .memories: String(localized: "Memories")
            }
        }
    }

    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @Environment(\.hidesSpaceInPageHeader) private var hidesSpace
    /// "Tell {agent} more about you…" closes Settings and opens Main Chat.
    var openMainChat: () -> Void
    var onBack: (() -> Void)?
    @State private var tab: Tab = Self.launchTab

    var body: some View {
        ZStack {
            InstantBackground()
            VStack(spacing: 0) {
                BackHeader(title: SettingsText.about(family: model.activeFamilyName), onBack: goBack).accessibilityIdentifier("about.back")
                VStack(alignment: .leading, spacing: AppSpace.s3) {
                    if !hidesSpace {
                        Text(SettingsText.spaceHeader(family: model.activeFamilyName)).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                    }
                    Text(SettingsText.aboutIntro(agent: model.agentReference, family: model.activeFamilyName))
                        .font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
                    Picker("Memory", selection: $tab) {
                        ForEach(Tab.allCases) { Text($0.title).tag($0) }
                    }
                    .pickerStyle(.segmented)
                    .accessibilityIdentifier("about.tabs")
                }
                .padding(.horizontal, AppLayout.pageInset).padding(.top, AppSpace.s1).padding(.bottom, AppSpace.s3)
                Group {
                    switch tab {
                    case .overview: UserModelOverview(openMainChat: openMainChat)
                    case .memories: AboutYouMemories(openMainChat: openMainChat)
                    }
                }.frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
            }.padding(.top, AppSpace.s2)
        }
        .foregroundStyle(InstantStyle.ink).tint(InstantStyle.forest)
        .preference(key: GroupInPlaceBack.self, value: tab == .memories)
        .swipeBack(enabled: tab == .memories || onBack == nil, coordinateSpace: .local, goBack)
    }

    private func goBack() {
        if tab == .memories { tab = .overview }
        else if let onBack { onBack() } else { dismiss() }
    }

    /// `--about-you-tab memories` opens a tab directly for hand-check screenshots (Debug only).
    private static var launchTab: Tab {
        #if DEBUG
        let arguments = ProcessInfo.processInfo.arguments
        if let index = arguments.firstIndex(of: "--about-you-tab"), arguments.indices.contains(index + 1), let tab = Tab(rawValue: arguments[index + 1]) { return tab }
        #endif
        return .overview
    }
}

struct MemoryChatButtonStyle: PrimitiveButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .contentShape(Rectangle())
            .onTapGesture(perform: configuration.trigger)
            .accessibilityAddTraits(.isButton)
            .accessibilityAction { configuration.trigger() }
    }
}

/// The user model: what the user is working on, what is still open between them and others, and who matters.
struct UserModelOverview: View {
    @Environment(AppModel.self) private var model
    var openMainChat: () -> Void
    @State private var userModel: UserModel?
    @State private var loading = false
    @State private var loadError: String?
    @State private var actionError: String?
    @State private var busy: Set<String> = []
    /// Loads and changes on different items overlap; only the newest started answer is shown, and a load started
    /// before a confirmed change is stale.
    @State private var order = ResponseOrder()
    @State private var removal: Removal?

    struct Removal: Identifiable {
        let kind: UserModel.Kind
        let id: String
        let title: String
        let message: String
    }

    private var agent: String { model.agentReference }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: AppSpace.s6) {
                Button(action: openMainChat) {
                    HStack(spacing: AppSpace.s3) {
                        ImpoIcon("brain", size: 18)
                        Text("Tell \(agent) more about you…").font(AppFont.ui).fixedSize(horizontal: false, vertical: true)
                        Spacer(minLength: 0)
                    }.foregroundStyle(InstantStyle.ink).padding(.horizontal, AppSpace.s4).frame(minHeight: 48)
                        .fieldSurface(cornerRadius: AppRadii.lg)
                }.buttonStyle(MemoryChatButtonStyle()).accessibilityIdentifier("about.compose")
                if let userModel {
                    if userModel.isEmpty {
                        VStack(alignment: .leading, spacing: AppSpace.s2) {
                            Text("Nothing here yet.").font(AppFont.h3)
                            Text(AboutYouText.empty(agent)).font(AppFont.body).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
                        }.accessibilityIdentifier("about.empty")
                    } else {
                        if let actionError { Text(actionError).font(AppFont.meta).foregroundStyle(InstantStyle.accent).accessibilityIdentifier("about.error") }
                        commitments(userModel.commitments)
                        threads(userModel.threads)
                        people(userModel.people)
                    }
                } else if let loadError {
                    Text(loadError).font(AppFont.bodySmall).foregroundStyle(InstantStyle.accent)
                    Button("Retry") { Task { await load() } }.buttonStyle(SecondaryButtonStyle()).fixedSize()
                } else {
                    ProgressView().frame(maxWidth: .infinity)
                }
            }
            .padding(.horizontal, AppLayout.pageInset).padding(.top, AppSpace.s2).padding(.bottom, AppSpace.s8)
        }
        .scrollIndicators(.hidden)
        .refreshable { await load() }
        .task(id: model.listeningScope) { await load() }
        .syncs([SyncResource.userModel]) { await load() }
        .confirmationDialog(removal?.title ?? "", isPresented: Binding(get: { removal != nil }, set: { if !$0 { removal = nil } }), titleVisibility: .visible, presenting: removal) { item in
            Button("Remove", role: .destructive) { Task { await forget(item) } }
        } message: { Text($0.message) }
    }

    @ViewBuilder private func commitments(_ all: [UserModel.Commitment]) -> some View {
        let open = all.filter(\.isOpen), closed = all.filter { !$0.isOpen }
        section(String(localized: "Open commitments")) {
            if open.isEmpty {
                Text("Nothing open. \(String(describing: AboutYouText.capital(agent))) reminds you when something is due.").font(AppFont.body).foregroundStyle(InstantStyle.muted)
            }
            ForEach(open) { commitment in
                row {
                    VStack(alignment: .leading, spacing: AppSpace.s1) {
                        Text(AboutYouText.commitmentTitle(commitment)).font(AppFont.rowTitle)
                        Text(commitment.what).font(AppFont.body).fixedSize(horizontal: false, vertical: true)
                    }
                    Text(AboutYouText.due(commitment.dueAt)).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                    // The actions get their own row, so "Won't happen" never wraps beside a long date.
                    HStack(spacing: AppSpace.s2) {
                        Button { Task { await close(commitment.id, as: .done) } } label: { ImpoLabel(String(localized: "Done"), icon: "check") }
                            .buttonStyle(SecondaryButtonStyle()).fixedSize()
                            .accessibilityIdentifier("about.commitment.done")
                        Button("Won't happen") { Task { await close(commitment.id, as: .dropped) } }
                            .font(AppFont.button).foregroundStyle(InstantStyle.ink).frame(minHeight: 44).padding(.horizontal, AppSpace.s2).fixedSize()
                            .accessibilityIdentifier("about.commitment.dropped")
                        Spacer(minLength: 0)
                    }.disabled(busy.contains(commitment.id))
                }.accessibilityIdentifier("about.commitment.\(commitment.id)")
            }
            ForEach(closed) { commitment in
                row {
                    HStack(spacing: AppSpace.s2) {
                        (Text(commitment.what).strikethrough() + Text(AboutYouText.closed(commitment)))
                            .font(AppFont.body).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
                        Spacer(minLength: AppSpace.s2)
                        removeButton(Removal(kind: .commitments, id: commitment.id, title: String(localized: "Remove this commitment?"),
                                             message: String(localized: "\(String(describing: AboutYouText.capital(agent))) will no longer see it.")))
                    }
                }.accessibilityIdentifier("about.closed.\(commitment.id)")
            }
        }
    }

    @ViewBuilder private func threads(_ threads: [UserModel.Thread]) -> some View {
        section(String(localized: "Working on")) {
            if threads.isEmpty { Text("Nothing yet.").font(AppFont.body).foregroundStyle(InstantStyle.muted) }
            ForEach(threads) { thread in
                row {
                    Text(thread.title).font(AppFont.rowTitle)
                    if let summary = thread.summary, !summary.isEmpty { Text(summary).font(AppFont.body).fixedSize(horizontal: false, vertical: true) }
                    HStack {
                        Text(AboutYouText.threadMeta(thread)).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                        Spacer(minLength: AppSpace.s2)
                        removeButton(Removal(kind: .threads, id: thread.id, title: String(localized: "Remove this?"),
                                             message: String(localized: "\(String(describing: AboutYouText.capital(agent))) will stop treating “\(thread.title)” as something you are working on.")))
                    }
                }
            }
        }
    }

    @ViewBuilder private func people(_ people: [UserModel.Person]) -> some View {
        section(String(localized: "People")) {
            if people.isEmpty { Text("Nobody yet.").font(AppFont.body).foregroundStyle(InstantStyle.muted) }
            ForEach(people) { person in
                row {
                    HStack {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(person.name).font(AppFont.rowTitle)
                            if let relation = person.relation, !relation.isEmpty { Text(relation).font(AppFont.meta).foregroundStyle(InstantStyle.muted) }
                        }
                        Spacer(minLength: AppSpace.s2)
                        removeButton(Removal(kind: .people, id: person.id, title: String(localized: "Remove \(person.name)?"),
                                             message: String(localized: "\(String(describing: AboutYouText.capital(agent))) will forget who \(person.name) is to you.")))
                    }
                }
            }
        }
    }

    private func section<Content: View>(_ title: String, @ViewBuilder content: () -> Content) -> some View {
        VStack(alignment: .leading, spacing: AppSpace.s2) {
            SectionEyebrow(text: title)
            VStack(alignment: .leading, spacing: 0) { content() }
        }
    }

    private func row<Content: View>(@ViewBuilder content: () -> Content) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            VStack(alignment: .leading, spacing: AppSpace.s2) { content() }
                .frame(maxWidth: .infinity, alignment: .leading).padding(.vertical, AppSpace.s3)
            Rectangle().fill(InstantStyle.border).frame(height: AppLayout.hairline)
        }.accessibilityElement(children: .contain)
    }

    private func removeButton(_ item: Removal) -> some View {
        Button { removal = item } label: {
            ImpoLabel(String(localized: "Remove"), icon: "trash-2").font(AppFont.meta).foregroundStyle(InstantStyle.ink).frame(minHeight: 44)
        }.buttonStyle(.plain).disabled(busy.contains(item.id)).accessibilityIdentifier("about.remove.\(item.id)")
    }

    @MainActor private func load() async {
        let scope = model.listeningScope
        guard let client = model.liveClient() else { userModel = nil; loadError = String(localized: "Sign in to see what \(agent) understands about you."); return }
        loading = true
        defer { if model.listeningScope == scope { loading = false } }
        let ticket = order.start()
        do {
            let value = try await client.userModel()
            guard !Task.isCancelled, model.listeningScope == scope, order.accept(ticket) else { return }
            userModel = value; loadError = nil
        } catch {
            guard !Task.isCancelled, model.listeningScope == scope, !(error is CancellationError) else { return }
            if userModel == nil { loadError = String(localized: "Couldn't load this. Check your connection and try again.") }
        }
    }

    @MainActor private func close(_ id: String, as status: UserModel.Closing) async {
        guard let client = model.liveClient() else { return }
        let scope = model.listeningScope
        busy.insert(id); actionError = nil
        defer { busy.remove(id) }
        let ticket = order.start()
        do {
            let value = try await client.closeCommitment(id, as: status)
            guard model.listeningScope == scope, order.confirm(ticket) else { return }
            userModel = value
        } catch {
            if model.listeningScope == scope { actionError = String(localized: "Couldn't save this. Check your connection and try again."); await load() }
        }
    }

    @MainActor private func forget(_ item: Removal) async {
        guard let client = model.liveClient() else { return }
        let scope = model.listeningScope
        busy.insert(item.id); actionError = nil
        defer { busy.remove(item.id) }
        do { try await client.forgetUserModel(item.kind, id: item.id); order.fence() }
        catch { if model.listeningScope == scope { actionError = String(localized: "Couldn't remove this. Check your connection and try again.") } }
        if model.listeningScope == scope { await load() }
    }
}

struct AgentLanguageRegionSettingsView: View {
    @Environment(AppModel.self) private var model
    @Environment(ClientPermissions.self) private var permissions
    @Environment(\.openURL) private var openURL
    @Environment(\.dismiss) private var dismiss
    @State private var city = ""
    @State private var country = ""
    @State private var savingCity = false
    @State private var cityFeedback: SettingsSaveFeedback?

    private var agent: String { model.agentReference }
    private var cleanCity: String { city.trimmingCharacters(in: .whitespacesAndNewlines) }
    private var cleanCountry: String { country.trimmingCharacters(in: .whitespacesAndNewlines) }
    private var canSaveCity: Bool {
        model.groupPermissions.editsAgent && !savingCity && model.isLive && !cleanCity.isEmpty && cleanCity.utf16.count <= 100 && cleanCountry.utf16.count <= 100
            && !cleanCity.contains("\0") && !cleanCountry.contains("\0")
            && (cleanCity != model.profileLocation?.city || cleanCountry != model.profileLocation?.country)
    }

    var body: some View {
        NavigationStack {
            SettingsPage(title: String(localized: "Agent language & region"), space: true, onBack: { dismiss() }) {
                Form {
                    LanguageRegionSections()
                    citySection
                }.scrollContentBackground(.hidden).disabled(model.region.saving)
            }
            .toolbar(.hidden, for: .navigationBar)
            .swipeBack { dismiss() }
        }
        .scrollContentBackground(.hidden).scrollDismissesKeyboard(.interactively)
        .foregroundStyle(InstantStyle.ink)
        .task(id: model.listeningScope) {
            cityFeedback = nil
            fill()
            await model.refreshProfile()
            fill()
            await permissions.refreshStatus()
        }
        .onChange(of: model.profileLocation) { _, location in city = location?.city ?? ""; country = location?.country ?? "" }
    }

    private func fill() {
        city = model.profileLocation?.city ?? ""; country = model.profileLocation?.country ?? ""
    }

    private var citySection: some View {
        Section {
            Text("\(String(describing: AboutYouText.capital(agent))) uses it for local context, such as weather and time. Kept until you change it.")
                .font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
            if !model.groupPermissions.editsAgent {
                LabeledContent("City", value: model.profileLocation?.city ?? String(localized: "Not set"))
                if let country = model.profileLocation?.country, !country.isEmpty { LabeledContent("Country", value: country) }
            } else {
                TextField("City", text: $cityFeedback.clearingOnEdit($city)).textContentType(.addressCity).disabled(savingCity)
                    .accessibilityIdentifier("profile.city")
                TextField("Country", text: $cityFeedback.clearingOnEdit($country)).textContentType(.countryName).disabled(savingCity)
                    .accessibilityIdentifier("profile.country")
                Button(savingCity ? String(localized: "Saving…") : String(localized: "Save")) { saveCity(clear: false) }
                    .disabled(!canSaveCity)
                    .accessibilityIdentifier("profile.city.save")
                if model.profileLocation != nil {
                    Button("Remove city", role: .destructive) { saveCity(clear: true) }
                        .disabled(savingCity || !model.isLive).accessibilityIdentifier("profile.city.remove")
                }
                SettingsSaveStatus(feedback: $cityFeedback)
                // A Family's city is set by hand; no member's iPhone reads it in (contracts/family.md, Profile).
                if !model.isFamilyContext { deviceCity }
            }
        } header: { SectionEyebrow(text: model.isFamilyContext ? String(localized: "The group's city") : String(localized: "Your city")) }
            .listRowBackground(InstantStyle.paperElevated)
    }

    /// This iPhone can fill the city from its location (source `device`), on the user's request.
    @ViewBuilder private var deviceCity: some View {
        if model.profileLocation?.source == .device {
            Text("From this device's location.").font(AppFont.meta).foregroundStyle(InstantStyle.muted).accessibilityIdentifier("profile.city.device")
        }
        switch permissions.cityPermission {
        case .authorized, .notDetermined:
            Button(permissions.cityPermission == .notDetermined ? String(localized: "Enable automatic location")
                   : model.profileLocation?.source == .device ? String(localized: "Refresh current city") : String(localized: "Use current city")) {
                Task { await permissions.activate(context: model, forceCity: true, offerCityFallback: false) }
            }.disabled(permissions.updatingCity || !model.isLive).accessibilityIdentifier("profile.city.device-refresh")
        case .denied:
            Button("Enable location in Settings") { if let url = URL(string: UIApplication.openSettingsURLString) { openURL(url) } }
        case .restricted:
            Text("Location is restricted on this device.").font(AppFont.meta)
        }
        if permissions.updatingCity { ProgressView("Updating your city…") }
        if let error = permissions.cityError { Text(error).font(AppFont.meta).foregroundStyle(InstantStyle.muted) }
    }

    private func field(icon: String, title: String, placeholder: String, text: Binding<String>, id: String) -> some View {
        HStack(spacing: AppSpace.s3) {
            ImpoIcon(icon, size: 18).foregroundStyle(InstantStyle.icon).frame(width: 24).accessibilityHidden(true)
            Text(title).font(AppFont.rowTitle).frame(width: 92, alignment: .leading)
            TextField(placeholder, text: text).font(AppFont.body).autocorrectionDisabled()
                .accessibilityLabel(title).accessibilityIdentifier(id)
        }
    }

    private func saveCity(clear: Bool) {
        guard model.groupPermissions.editsAgent, clear ? !savingCity && model.isLive && model.profileLocation != nil : canSaveCity else { return }
        savingCity = true
        let scope = model.listeningScope
        let location = TodayLocation(city: cleanCity, country: cleanCountry,
                                     capturedAt: ISO8601DateFormatter().string(from: Date()), source: .manual)
        Task {
            defer { savingCity = false }
            do {
                try await model.updateLocation(clear ? nil : location, clear: clear)
                guard model.listeningScope == scope else { return }
                guard clear ? model.profileLocation == nil : model.profileLocation?.city == location.city && model.profileLocation?.country == location.country
                else { throw InstantClientError.invalidResponse }
                fill()
                cityFeedback = .saved
            } catch is CancellationError {
            } catch {
                if model.listeningScope == scope {
                    cityFeedback = .error(GroupPermissions.refusal(error, fallback: String(localized: "Couldn't save your city. Check your connection and try again.")))
                }
            }
        }
    }
}
