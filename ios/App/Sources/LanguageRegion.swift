import SwiftUI
import InstantClient

extension InterfaceLanguage {
    static func isChinese(_ language: String) -> Bool {
        let tag = match([language])
        return tag == "zh-CN" || tag == "zh-TW"
    }

    static func displayName(for localization: String? = current) -> String {
        AccountLanguages.name(match(localization.map { [$0] } ?? []))
    }
}

struct AgentLanguageRegionRow: View {
    @State private var showing = false

    var body: some View {
        Button { showing = true } label: {
            ListRowLabel(icon: "globe", title: String(localized: "Agent language & region"))
        }
        .buttonStyle(RowPressStyle())
        .paperSurface()
        .accessibilityIdentifier("agent.language-region")
        .sheet(isPresented: $showing) {
            AgentLanguageRegionSettingsView().environment(\.hidesSpaceInPageHeader, false).primaryPagePresentation()
        }
    }
}

/// The account's languages, region format and time zone (contracts/client-protocol.md, Language and region).
/// Values are unknown until this login's profile loads. Edits persist on this iPhone before they are sent,
/// and stay pending until the server accepts them.
@MainActor @Observable
final class LanguageRegionModel {
    private(set) var languages: [String] = []
    private(set) var locale: String?
    private(set) var localeAuto = true
    private(set) var timeZone: String?
    private(set) var timeZoneAuto = true
    private(set) var loaded = false
    private(set) var saving = false
    var error: String?
    var primary: String? { languages.first }
    var others: [String] { Array(languages.dropFirst()) }
    @ObservationIgnored var device: () -> DeviceRegion = { .current }
    @ObservationIgnored private var writes: [UUID: Task<Void, Never>] = [:]
    @ObservationIgnored private var scope: String?
    @ObservationIgnored private var client: InstantClient?
    @ObservationIgnored private var revision = UUID()
    private(set) var confirmed: AccountProfile?
    @ObservationIgnored private var pending = LanguageRegionUpdate()
    /// Orders every account profile request of this app: AppModel's reads and writes take tickets here too, so a
    /// profile read before any confirmed profile write landed is dropped instead of snapping the edit back.
    @ObservationIgnored var profileOrder = ResponseOrder()
    @ObservationIgnored private let defaults: UserDefaults

    init(defaults: UserDefaults = .standard) { self.defaults = defaults }

    func configure(scope: String?, client: InstantClient?) {
        guard scope != self.scope else { self.client = client; return }
        self.scope = scope; self.client = client; revision = UUID()
        confirmed = nil; loaded = false; saving = false; error = nil
        pending = scope.flatMap { defaults.data(forKey: Self.pendingKey($0)) }.flatMap { try? JSONDecoder().decode(LanguageRegionUpdate.self, from: $0) } ?? LanguageRegionUpdate()
        show()
    }

    /// After each successful profile load: show it, then bring it in line with this iPhone in one write.
    func received(_ profile: AccountProfile, scope: String?, client: InstantClient?) {
        configure(scope: scope, client: client)
        guard scope != nil else { return }
        confirmed = profile; loaded = true; error = nil
        show()
        let current = AccountProfile(onboarded: profile.onboarded, languages: languages, locale: locale, localeAuto: localeAuto, timeZone: timeZone, timeZoneAuto: timeZoneAuto)
        if let update = device().update(for: current) { record(update) } else if !pending.isEmpty { write() }
    }

    /// A failed lookup is unknown: nothing is written until a later load succeeds.
    func loadFailed(scope: String?, client: InstantClient?) {
        configure(scope: scope, client: client)
        guard scope != nil, !loaded else { return }
        error = String(localized: "Couldn't load your language and region.")
    }

    func choosePrimary(_ tag: String) {
        record(LanguageRegionUpdate(languages: [tag] + others.filter { $0 != tag }))
    }

    func toggleOther(_ tag: String) {
        guard let primary, tag != primary else { return }
        var chosen = others
        if let index = chosen.firstIndex(of: tag) { chosen.remove(at: index) }
        else if chosen.count < AccountLanguages.maximum - 1 { chosen.append(tag) }
        else { return }
        record(LanguageRegionUpdate(languages: [primary] + chosen))
    }

    /// nil is Automatic: the flag goes back on with this iPhone's locale.
    func chooseLocale(_ tag: String?) {
        record(tag.map { LanguageRegionUpdate(locale: $0, localeAuto: false) } ?? LanguageRegionUpdate(locale: device().locale, localeAuto: true))
    }

    /// Turning Automatic off keeps the zone in use until another one is chosen.
    func setTimeZoneAuto(_ automatic: Bool) {
        let zone = automatic ? device().timeZone : timeZone ?? device().timeZone
        record(LanguageRegionUpdate(timeZone: zone, timeZoneAuto: automatic))
    }

    func chooseTimeZone(_ zone: String) { record(LanguageRegionUpdate(timeZone: zone, timeZoneAuto: false)) }

    func flush() async {
        guard !saving, let scope, let client, !pending.isEmpty else { return }
        let token = revision, sent = pending, ticket = profileOrder.start()
        saving = true; error = nil
        defer { if token == revision { saving = false } }
        do {
            let profile = try await client.updateProfile(region: sent)
            guard token == revision else { return }
            if pending == sent { pending = LanguageRegionUpdate() }
            if profileOrder.confirm(ticket) { confirmed = profile }
            persist(scope); show()
            if !pending.isEmpty { write() }
        } catch let failure as InstantAPIError where failure.statusCode == 400 || failure.code == "family_owner_only" {
            guard token == revision else { return }
            // The server refused these values; sending them again would fail the same way.
            if pending == sent || failure.code == "family_owner_only" { pending = LanguageRegionUpdate() }
            persist(scope); show()
            error = GroupPermissions.refusal(failure, fallback: String(localized: "That choice wasn't saved. Please choose again."))
        } catch {
            guard token == revision else { return }
            self.error = String(localized: "Couldn't save your language and region. We'll retry when you're connected.")
        }
    }

    private func record(_ update: LanguageRegionUpdate) {
        guard loaded, let scope else { return }
        pending = pending.merging(update)
        persist(scope); show()
        write()
    }

    private func write() {
        let id = UUID()
        writes[id] = Task {
            defer { writes[id] = nil }
            if !Task.isCancelled { await flush() }
        }
    }

    /// Waits for writes in flight, including ones they start.
    func settle() async {
        while let task = writes.values.first { await task.value }
    }

    func drain() async {
        configure(scope: nil, client: nil)
        for task in writes.values { task.cancel() }
        await settle()
    }

    private func persist(_ scope: String) {
        if pending.isEmpty { defaults.removeObject(forKey: Self.pendingKey(scope)) }
        else { defaults.set(try? JSONEncoder().encode(pending), forKey: Self.pendingKey(scope)) }
    }

    /// The server's values with edits it has not accepted yet written over them.
    private func show() {
        languages = pending.languages ?? confirmed?.languages ?? []
        locale = pending.locale ?? confirmed?.locale
        localeAuto = pending.localeAuto ?? confirmed?.localeAuto ?? true
        timeZone = pending.timeZone ?? confirmed?.timeZone
        timeZoneAuto = pending.timeZoneAuto ?? confirmed?.timeZoneAuto ?? true
    }

    private static func pendingKey(_ scope: String) -> String { "impo.languageRegion.pending|" + scope }
}

struct LanguageRegionSections: View {
    @Environment(AppModel.self) private var model
    var body: some View {
        let region = model.region
        Group {
            if region.loaded {
                if model.groupPermissions.editsAgent { choices(region) }
                else { summary(region) }
            } else {
                Section {
                    if let error = region.error {
                        Text(error)
                        Button("Retry") { Task { await model.refreshProfile() } }
                    } else if model.listeningScope == nil {
                        Text("Sign in to choose your language and region.")
                    } else { ProgressView("Loading…") }
                }.listRowBackground(InstantStyle.paperElevated)
            }
        }
    }

    private func summary(_ region: LanguageRegionModel) -> some View {
        let confirmed = region.confirmed
        let languages = confirmed?.languages ?? []
        let notSet = String(localized: "Not set")
        return Section {
            LabeledContent("Reply language", value: languages.first.map(AccountLanguages.name) ?? notSet)
            if languages.count > 1 {
                LabeledContent("Also understands", value: languages.dropFirst().map(AccountLanguages.name).formatted(.list(type: .and)))
            }
            LabeledContent("Region format", value: confirmed?.locale.map(Self.localeName) ?? notSet)
            LabeledContent("Time zone", value: confirmed?.timeZone.map(Self.zoneName) ?? notSet)
            if let error = region.error { Text(error).font(AppFont.meta).foregroundStyle(InstantStyle.muted) }
        } footer: {
            RegionFooter(FamilyText.language)
        }.listRowBackground(InstantStyle.paperElevated)
    }

    @ViewBuilder private func choices(_ region: LanguageRegionModel) -> some View {
        Section {
            NavigationLink {
                OptionList(title: String(localized: "Reply language"), options: AccountLanguages.supported.map { ($0.tag, $0.name, nil) }, selected: region.confirmed?.languages.first) { region.choosePrimary($0 ?? AccountLanguages.fallback) }
            } label: { LabeledContent(String(localized: "Reply language"), value: (region.confirmed?.languages.first).map(AccountLanguages.name) ?? String(localized: "Not set")) }
                .accessibilityIdentifier("region.language")
        } footer: {
            RegionFooter(String(localized: "The language the agent replies in."))
        }.listRowBackground(InstantStyle.paperElevated)
        Section {
            ForEach(AccountLanguages.supported.filter { $0.tag != region.confirmed?.languages.first }, id: \.tag) { language in
                let chosen = Array((region.confirmed?.languages ?? []).dropFirst()).contains(language.tag)
                Button { region.toggleOther(language.tag) } label: {
                    HStack { Text(language.name).foregroundStyle(InstantStyle.ink); Spacer(); if chosen { ImpoIcon("checkmark") } }
                }
                .disabled(region.confirmed?.languages.first == nil || (!chosen && Array((region.confirmed?.languages ?? []).dropFirst()).count >= AccountLanguages.maximum - 1))
                .accessibilityAddTraits(chosen ? .isSelected : [])
                .accessibilityIdentifier("region.also.\(language.tag)")
            }
        } header: { SectionEyebrow(text: String(localized: "Also understands")) } footer: { RegionFooter(String(localized: "Voice input also recognizes these languages.")) }
            .listRowBackground(InstantStyle.paperElevated)
        Section {
            NavigationLink {
                // A Family's region and time zone are set by hand: several people's devices share it
                // (contracts/family.md, Profile).
                OptionList(title: String(localized: "Region format"), options: (model.isFamilyContext ? [] : [(nil, String(localized: "Automatic"), Self.localeName(region.device().locale))])
                           + AccountLanguages.supported.map { ($0.tag, Self.localeName($0.tag), nil) },
                           selected: (region.confirmed?.localeAuto ?? true) && !model.isFamilyContext ? nil : region.confirmed?.locale) { region.chooseLocale($0) }
            } label: {
                LabeledContent(String(localized: "Region format"), value: (region.confirmed?.localeAuto ?? true) && !model.isFamilyContext ? String(localized: "Automatic") : (region.confirmed?.locale).map(Self.localeName) ?? String(localized: "Not set"))
            }.accessibilityIdentifier("region.format")
        } header: { SectionEyebrow(text: String(localized: "Region format")) }.listRowBackground(InstantStyle.paperElevated)
        Section {
            if !model.isFamilyContext {
                Toggle("Automatic", isOn: Binding(get: { (region.confirmed?.timeZoneAuto ?? true) }, set: { region.setTimeZoneAuto($0) }))
                    .accessibilityIdentifier("region.timezone-auto")
            }
            if (region.confirmed?.timeZoneAuto ?? true) && !model.isFamilyContext {
                LabeledContent(String(localized: "Time zone"), value: Self.zoneName(region.confirmed?.timeZone ?? region.device().timeZone))
            } else {
                NavigationLink { RegionTimeZones(selected: region.confirmed?.timeZone) { region.chooseTimeZone($0) } } label: {
                    LabeledContent(String(localized: "Time zone"), value: (region.confirmed?.timeZone).map(Self.zoneName) ?? String(localized: "Not set"))
                }.accessibilityIdentifier("region.timezone")
            }
            if region.saving { ProgressView("Saving…").font(AppFont.meta) }
            if let error = region.error {
                Text(error).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                Button("Retry") { Task { await region.flush() } }.disabled(region.saving)
            }
        } header: { SectionEyebrow(text: String(localized: "Time zone")) } footer: {
            RegionFooter(model.isFamilyContext
                ? FamilyText.language
                : String(localized: "These settings apply to your Personal agent. Region and time zone are used for dates, numbers and Moments."))
        }.listRowBackground(InstantStyle.paperElevated)
    }

    static func localeName(_ tag: String) -> String { Locale.current.localizedString(forIdentifier: tag) ?? tag }
    static func zoneName(_ zone: String) -> String { zone.replacingOccurrences(of: "_", with: " ") }
}

/// A single choice that returns to the previous screen once made.
private struct OptionList: View {
    let title: String
    let options: [(tag: String?, name: String, detail: String?)]
    let selected: String?
    let choose: (String?) -> Void
    @Environment(\.dismiss) private var dismiss
    var body: some View {
        List {
            ForEach(options, id: \.name) { option in
                Button { if option.tag != selected { choose(option.tag) }; dismiss() } label: {
                    HStack {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(option.name).foregroundStyle(InstantStyle.ink)
                            if let detail = option.detail { Text(detail).font(AppFont.meta).foregroundStyle(InstantStyle.muted) }
                        }
                        Spacer()
                        if option.tag == selected { ImpoIcon("checkmark") }
                    }
                }.accessibilityAddTraits(option.tag == selected ? .isSelected : [])
            }.listRowBackground(InstantStyle.paperElevated)
        }.navigationTitle(title).toolbar(.visible, for: .navigationBar).scrollContentBackground(.hidden).background(InstantStyle.paper)
    }
}

private struct RegionTimeZones: View {
    let selected: String?
    let choose: (String) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var search = ""
    var body: some View {
        List {
            ForEach(TimeZone.knownTimeZoneIdentifiers.filter { search.isEmpty || LanguageRegionSections.zoneName($0).localizedCaseInsensitiveContains(search) }, id: \.self) { zone in
                Button { if zone != selected { choose(zone) }; dismiss() } label: {
                    HStack { Text(LanguageRegionSections.zoneName(zone)).foregroundStyle(InstantStyle.ink); Spacer(); if selected == zone { ImpoIcon("checkmark") } }
                }
            }.listRowBackground(InstantStyle.paperElevated)
        }.searchable(text: $search).navigationTitle("Time zone").toolbar(.visible, for: .navigationBar).scrollContentBackground(.hidden).background(InstantStyle.paper)
    }
}

private struct RegionFooter: View {
    let text: String
    init(_ text: String) { self.text = text }
    var body: some View { Text(text).font(AppFont.meta).foregroundStyle(InstantStyle.muted) }
}
