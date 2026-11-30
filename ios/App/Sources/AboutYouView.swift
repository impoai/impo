import SwiftUI
import InstantClient

extension AppModel {
    var agentReference: String { agentShown ? assistantName : "your agent" }
    var agentTitle: String { agentShown ? assistantName : "Your agent" }
}

/// The words of About you → Overview (contracts/user-model.md), kept identical to web/src/AboutYou.tsx.
enum AboutYouText {
    /// The agent's reference at the start of a sentence.
    static func capital(_ text: String) -> String { text.prefix(1).uppercased() + text.dropFirst() }

    static func commitmentTitle(_ commitment: UserModel.Commitment) -> String {
        commitment.direction == "mine" ? "You owe \(commitment.counterpart ?? "someone")" : "\(commitment.counterpart ?? "Someone") owes you"
    }

    static func due(_ dueAt: String?, now: Date = Date()) -> String {
        guard let dueAt, let date = date(dueAt) else { return "No due date" }
        return date < now ? "Overdue since \(day(date))" : "Due \(day(date))"
    }

    static func closed(_ commitment: UserModel.Commitment) -> String {
        let status = commitment.status == "done" ? "Done" : "Won't happen"
        return " · \(status)" + (commitment.closedAt.flatMap(date).map { " \(day($0))" } ?? "")
    }

    static func threadMeta(_ thread: UserModel.Thread) -> String {
        (thread.status == "paused" ? "Paused · " : "") + "Last mentioned " + (date(thread.lastActivityAt).map(day) ?? "")
    }

    static func empty(_ agent: String) -> String {
        "As you talk with \(agent) and record Rewinds, what you are working on, what you promised people and who they are appear here."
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
            case .overview: "Overview"
            case .memories: "Memories"
            }
        }
    }

    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    /// "Tell {agent} more about you…" closes Settings and opens Main Chat.
    var openMainChat: () -> Void
    @State private var tab: Tab = Self.launchTab

    var body: some View {
        NavigationStack {
            ZStack {
                InstantBackground()
                VStack(spacing: 0) {
                    BackHeader(title: SettingsText.about(family: model.activeFamilyName), onBack: { dismiss() }).accessibilityIdentifier("about.back")
                    VStack(alignment: .leading, spacing: AppSpace.s3) {
                        Text(SettingsText.spaceHeader(family: model.activeFamilyName)).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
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
            .toolbar(.hidden, for: .navigationBar)
        }
        .foregroundStyle(InstantStyle.ink).tint(InstantStyle.forest)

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
                        Text("Tell \(agent) more about you…").font(AppFont.ui).lineLimit(1).minimumScaleFactor(0.85)
                        Spacer(minLength: 0)
                    }.foregroundStyle(InstantStyle.ink).padding(.horizontal, AppSpace.s4).frame(minHeight: 48)
                        .fieldSurface(cornerRadius: AppRadii.lg)
                }.buttonStyle(.plain).accessibilityIdentifier("about.compose")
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
        section("Open commitments") {
            if open.isEmpty {
                Text("Nothing open. \(AboutYouText.capital(agent)) reminds you when something is due.").font(AppFont.body).foregroundStyle(InstantStyle.muted)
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
                        Button { Task { await close(commitment.id, as: .done) } } label: { ImpoLabel("Done", icon: "check") }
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
                        removeButton(Removal(kind: .commitments, id: commitment.id, title: "Remove this commitment?",
                                             message: "\(AboutYouText.capital(agent)) will no longer see it."))
                    }
                }.accessibilityIdentifier("about.closed.\(commitment.id)")
            }
        }
    }

    @ViewBuilder private func threads(_ threads: [UserModel.Thread]) -> some View {
        section("Working on") {
            if threads.isEmpty { Text("Nothing yet.").font(AppFont.body).foregroundStyle(InstantStyle.muted) }
            ForEach(threads) { thread in
                row {
                    Text(thread.title).font(AppFont.rowTitle)
                    if let summary = thread.summary, !summary.isEmpty { Text(summary).font(AppFont.body).fixedSize(horizontal: false, vertical: true) }
                    HStack {
                        Text(AboutYouText.threadMeta(thread)).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                        Spacer(minLength: AppSpace.s2)
                        removeButton(Removal(kind: .threads, id: thread.id, title: "Remove this?",
                                             message: "\(AboutYouText.capital(agent)) will stop treating “\(thread.title)” as something you are working on."))
                    }
                }
            }
        }
    }

    @ViewBuilder private func people(_ people: [UserModel.Person]) -> some View {
        section("People") {
            if people.isEmpty { Text("Nobody yet.").font(AppFont.body).foregroundStyle(InstantStyle.muted) }
            ForEach(people) { person in
                row {
                    HStack {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(person.name).font(AppFont.rowTitle)
                            if let relation = person.relation, !relation.isEmpty { Text(relation).font(AppFont.meta).foregroundStyle(InstantStyle.muted) }
                        }
                        Spacer(minLength: AppSpace.s2)
                        removeButton(Removal(kind: .people, id: person.id, title: "Remove \(person.name)?",
                                             message: "\(AboutYouText.capital(agent)) will forget who \(person.name) is to you."))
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
            ImpoLabel("Remove", icon: "trash-2").font(AppFont.meta).foregroundStyle(InstantStyle.ink).frame(minHeight: 44)
        }.buttonStyle(.plain).disabled(busy.contains(item.id)).accessibilityIdentifier("about.remove.\(item.id)")
    }

    @MainActor private func load() async {
        let scope = model.listeningScope
        guard let client = model.liveClient() else { userModel = nil; loadError = "Sign in to see what \(agent) understands about you."; return }
        loading = true
        defer { if model.listeningScope == scope { loading = false } }
        let ticket = order.start()
        do {
            let value = try await client.userModel()
            guard !Task.isCancelled, model.listeningScope == scope, order.accept(ticket) else { return }
            userModel = value; loadError = nil
        } catch {
            guard !Task.isCancelled, model.listeningScope == scope, !(error is CancellationError) else { return }
            if userModel == nil { loadError = "Couldn't load this. Check your connection and try again." }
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
            if model.listeningScope == scope { actionError = "Couldn't save this. Check your connection and try again."; await load() }
        }
    }

    @MainActor private func forget(_ item: Removal) async {
        guard let client = model.liveClient() else { return }
        let scope = model.listeningScope
        busy.insert(item.id); actionError = nil
        defer { busy.remove(item.id) }
        do { try await client.forgetUserModel(item.kind, id: item.id); order.fence() }
        catch { if model.listeningScope == scope { actionError = "Couldn't remove this. Check your connection and try again." } }
        if model.listeningScope == scope { await load() }
    }
}

/// What the user tells the agent directly: name and public profiles, city, languages and time zone, and how replies should be.
struct LanguageRegionSettingsView: View {
    @Environment(AppModel.self) private var model
    @Environment(ClientPermissions.self) private var permissions
    @Environment(\.openURL) private var openURL
    @State private var city = ""
    @State private var country = ""
    @State private var savingCity = false
    @State private var cityMessage: String?
    @State private var citySaved = false

    private var agent: String { model.agentReference }

    var body: some View {
        SettingsPage(title: "Language & region", space: true) {
          NavigationStack {
           Form {
            citySection
            Section {
                Text(model.isFamilyContext
                     ? "The languages the group speaks and where it is. \(AboutYouText.capital(agent)) replies here in its first language, understands all of them by voice, and reads times in its time zone."
                     : "The languages you speak and where you are. \(AboutYouText.capital(agent)) replies in your first language, understands all of them by voice, and reads times in your time zone.")
                    .font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
            } header: { SectionEyebrow(text: model.isFamilyContext ? "The group's languages and time zone" : "Languages and time zone") }
                .listRowBackground(InstantStyle.paperElevated)
            LanguageRegionSections()
           }.scrollContentBackground(.hidden).disabled(model.region.saving)
           .toolbar(.hidden, for: .navigationBar)
          }
        }
        .scrollContentBackground(.hidden).scrollDismissesKeyboard(.interactively)
        .foregroundStyle(InstantStyle.ink)
        .task(id: model.listeningScope) {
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
            Text("\(AboutYouText.capital(agent)) uses it for local context, such as weather and time. Kept until you change it.")
                .font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
            TextField("City", text: $city).textContentType(.addressCity).accessibilityIdentifier("profile.city")
            TextField("Country", text: $country).textContentType(.countryName).accessibilityIdentifier("profile.country")
            Button(savingCity ? "Saving…" : "Save") { saveCity(clear: false) }
                .disabled(savingCity || !model.isLive || city.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || city.count > 100 || country.count > 100)
                .accessibilityIdentifier("profile.city.save")
            if model.profileLocation != nil {
                Button("Remove city", role: .destructive) { saveCity(clear: true) }
                    .disabled(savingCity).accessibilityIdentifier("profile.city.remove")
            }
            if citySaved { Text("Saved").font(AppFont.meta).foregroundStyle(InstantStyle.muted) }
            if let cityMessage { Text(cityMessage).font(AppFont.meta).foregroundStyle(InstantStyle.accent) }
            // A Family's city is set by hand; no member's iPhone reads it in (contracts/family.md, Profile).
            if !model.isFamilyContext { deviceCity }
        } header: { SectionEyebrow(text: model.isFamilyContext ? "The group's city" : "Your city") }
            .listRowBackground(InstantStyle.paperElevated)
    }

    /// This iPhone can fill the city from its location (source `device`), on the user's request.
    @ViewBuilder private var deviceCity: some View {
        if model.profileLocation?.source == .device {
            Text("From this device's location.").font(AppFont.meta).foregroundStyle(InstantStyle.muted).accessibilityIdentifier("profile.city.device")
        }
        switch permissions.cityPermission {
        case .authorized, .notDetermined:
            Button(permissions.cityPermission == .notDetermined ? "Enable automatic location"
                   : model.profileLocation?.source == .device ? "Refresh current city" : "Use current city") {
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
        savingCity = true; cityMessage = nil; citySaved = false
        let location = TodayLocation(city: city.trimmingCharacters(in: .whitespacesAndNewlines), country: country.trimmingCharacters(in: .whitespacesAndNewlines),
                                     capturedAt: ISO8601DateFormatter().string(from: Date()), source: .manual)
        Task {
            do {
                try await model.updateLocation(clear ? nil : location, clear: clear)
                if clear { city = ""; country = "" }
                citySaved = true
            } catch { cityMessage = "Couldn't save your city. Check your connection and try again." }
            savingCity = false
        }
    }
}
