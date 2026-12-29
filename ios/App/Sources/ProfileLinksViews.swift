import SwiftUI
import InstantClient

/// Profile links and research (contracts/client-protocol.md, Profile links and research): the
/// public identifiers a user shares, saved to the account, and what Impo found from them.
extension AppModel {
    enum ProfileLinksSave: Equatable { case saved, rejected(String), unavailable }

    /// Saves the links to the account, which starts research when they changed. A non-empty `name` travels
    /// in the same `PATCH /profile`, because research reads the name when the links are saved. Offline or in
    /// Demo the links stay on this device and reach the account with the next profile sync.
    func saveProfileLinks(_ links: ProfileLinks, name: String? = nil, confirmed: Bool = false) async -> ProfileLinksSave {
        let clean = name.map(Self.cleanDisplayName) ?? ""
        if !confirmed {
            if !clean.isEmpty { displayName = clean }
            profileLinks = links
            persistProfile()
        }
        let group = isFamilyContext
        guard let scope = listeningScope, let live = liveClient(), let client = group ? accountClient() : live else { return .unavailable }
        let ticket: Int? = group ? nil : region.profileOrder.start()
        do {
            let profile = try await client.updateProfile(links: links, linksPrompted: true, displayName: clean.isEmpty ? nil : clean)
            guard listeningScope == scope else { return .unavailable }
            if let ticket { if region.profileOrder.confirm(ticket) { applyProfile(profile) } } else { applyPersonalLinks(profile) }
            persistProfile()
            if links.isEmpty { profileResearch = nil } else { await refreshProfileResearch() }
            return .saved
        } catch let error as InstantAPIError where error.statusCode == 400 {
            // A server without profile links keeps them on this device until it learns them.
            if error.message.contains("Unsupported profile field") { return .unavailable }
            return .rejected(error.message)
        } catch {
            if listeningScope != scope { return .unavailable }
            // Saved but research could not start: the next save or sync retries it (503 is retryable).
            if let api = error as? InstantAPIError, api.statusCode == 503 { return .rejected(String(localized: "The links were saved, but Impo could not start looking you up. Please try again.")) }
            return .unavailable
        }
    }

    /// The user's own name, written to the account profile (`PATCH /profile` `displayName`). Phone sign-ups
    /// have no other source for it. An empty name changes nothing; a failed write keeps the name on this
    /// device for the next launch sync.
    func saveDisplayName(_ name: String) async {
        let clean = Self.cleanDisplayName(name)
        guard !clean.isEmpty else { return }
        displayName = clean
        persistProfile()
        guard let scope = listeningScope, let client = liveClient() else { return }
        let ticket = region.profileOrder.start()
        if let profile = try? await client.updateProfile(displayName: clean), listeningScope == scope, region.profileOrder.confirm(ticket) { applyProfile(profile) }
    }

    nonisolated static func cleanDisplayName(_ name: String) -> String { String(name.trimmingCharacters(in: .whitespacesAndNewlines).prefix(100)) }

    /// Not now on the one-time prompt: remembered on the account so no device asks again.
    func skipLinksPrompt() {
        linksPrompted = true
        guard let client = liveClient() else { return }
        Task { _ = try? await client.updateProfile(linksPrompted: true) }
    }

    func refreshPersonalLinks() async {
        guard isFamilyContext, let scope = listeningScope, liveClient() != nil, let client = accountClient(),
              let profile = try? await client.profile(), listeningScope == scope else { return }
        applyPersonalLinks(profile)
        if !profileLinks.isEmpty { await refreshProfileResearch() }
    }

    private func applyPersonalLinks(_ profile: AccountProfile) {
        if let links = profile.links { profileLinks = links }
        if let prompted = profile.linksPrompted { linksPrompted = prompted }
    }

    /// The latest research state. A server without research leaves it unknown.
    func refreshProfileResearch() async {
        guard let scope = accountScope, let client = accountClient() else { return }
        guard let research = try? await client.profileResearch(), accountScope == scope else { return }
        profileResearch = research
    }

    // A run in progress is followed by `profileResearch` notices (contracts/sync.md), never by polling.

    /// Looks the user up again with the links they have now.
    func requestProfileResearch() async -> String? {
        guard let scope = accountScope, liveClient() != nil, let client = accountClient() else { return String(localized: "Connect your account to look you up.") }
        do {
            let research = try await client.requestProfileResearch()
            guard accountScope == scope else { return nil }
            profileResearch = research
            return nil
        } catch let error as InstantAPIError {
            return error.message
        } catch { return String(localized: "Impo could not start looking you up. Please try again.") }
    }
}

/// One text field per link kind. The caller owns the draft and decides when to save.
struct ProfileLinksForm: View {
    @Binding var links: ProfileLinks
    var compact = false
    @FocusState private var focused: ProfileLinks.Kind?
    var body: some View {
        VStack(spacing: compact ? AppSpace.s2 : AppSpace.s3) {
            ForEach(ProfileLinks.Kind.allCases, id: \.self) { kind in
                HStack(spacing: AppSpace.s3) {
                    ImpoIcon(Self.icon(kind), size: 18).foregroundStyle(InstantStyle.icon).frame(width: 24).accessibilityHidden(true)
                    Text(kind.title).font(AppFont.rowTitle).foregroundStyle(InstantStyle.ink).frame(width: 84, alignment: .leading)
                    TextField(kind.placeholder, text: Binding(get: { links[kind] ?? "" }, set: { links[kind] = $0 }))
                        .font(AppFont.body)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .keyboardType(kind == .phone ? .phonePad : kind == .website || kind == .linkedin ? .URL : .asciiCapable)
                        .textContentType(kind == .phone ? .telephoneNumber : kind == .website ? .URL : .username)
                        .submitLabel(kind == .phone ? .done : .next)
                        .focused($focused, equals: kind)
                        .onSubmit { focused = Self.next(after: kind) }
                        .accessibilityLabel(kind.title)
                        .accessibilityIdentifier("profile.links.\(kind.rawValue)")
                }
                .padding(.horizontal, AppSpace.s4).padding(.vertical, compact ? 10 : 12)
                .fieldSurface(cornerRadius: AppRadii.lg, focused: focused == kind)
            }
        }
    }
    private static func next(after kind: ProfileLinks.Kind) -> ProfileLinks.Kind? {
        let all = ProfileLinks.Kind.allCases
        guard let index = all.firstIndex(of: kind), index + 1 < all.count else { return nil }
        return all[index + 1]
    }
    static func icon(_ kind: ProfileLinks.Kind) -> String {
        switch kind {
        case .github: "code"
        case .x: "message-circle"
        case .linkedin: "briefcase"
        case .instagram: "image"
        case .website: "globe"
        case .phone: "smartphone"
        }
    }
}

/// The user's own name above the links, styled like a link row.
struct YourNameField: View {
    @Binding var name: String
    var compact = false
    @FocusState private var focused: Bool
    var body: some View {
        HStack(spacing: AppSpace.s3) {
            ImpoIcon("user", size: 18).foregroundStyle(InstantStyle.icon).frame(width: 24).accessibilityHidden(true)
            Text("Your name").font(AppFont.rowTitle).foregroundStyle(InstantStyle.ink).frame(width: 84, alignment: .leading)
            TextField("Your name", text: $name)
                .font(AppFont.body)
                .textInputAutocapitalization(.words)
                .autocorrectionDisabled()
                .textContentType(.name)
                .submitLabel(.next)
                .focused($focused)
                .accessibilityLabel("Your name")
                .accessibilityIdentifier("profile.name")
        }
        .padding(.horizontal, AppSpace.s4).padding(.vertical, compact ? 10 : 12)
        .fieldSurface(cornerRadius: AppRadii.lg, focused: focused)
    }
}

/// Editing the links from Settings: save sends them to the account and starts research again.
struct ProfileLinksEditor: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var draft = ProfileLinks()
    @State private var saving = false
    @State private var error: String?
    var body: some View {
        ZStack {
            InstantBackground()
            VStack(spacing: 0) {
                BackHeader(title: String(localized: "Your links"), onBack: { dismiss() })
                ScrollView {
                    VStack(alignment: .leading, spacing: AppSpace.s4) {
                        Text("Public profiles \(model.assistantName) can look up to get to know you. Leave a field empty to remove it.")
                            .font(AppFont.body).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
                        ProfileLinksForm(links: $draft)
                        if let error { Text(error).font(AppFont.meta).foregroundStyle(InstantStyle.accent).accessibilityIdentifier("profile.links.error") }
                        Button(saving ? String(localized: "Saving…") : String(localized: "Save")) {
                            saving = true; error = nil
                            Task {
                                let result = await model.saveProfileLinks(draft, confirmed: true)
                                saving = false
                                switch result {
                                case .saved: dismiss()
                                case .unavailable: error = String(localized: "Couldn't confirm your links. Please try again.")
                                case .rejected(let message): error = message
                                }
                            }
                        }
                        .buttonStyle(PrimaryButtonStyle()).disabled(saving).accessibilityIdentifier("profile.links.save")
                    }
                    .padding(.horizontal, AppLayout.pageInset).padding(.top, AppSpace.s2).padding(.bottom, AppSpace.s8)
                }.scrollIndicators(.hidden).scrollDismissesKeyboard(.interactively)
            }.padding(.top, AppSpace.s2)
        }
        .foregroundStyle(InstantStyle.ink).tint(InstantStyle.forest).presentationDragIndicator(.visible)
        .onAppear { draft = model.profileLinks }
    }
}

/// The one-time sheet for an account that finished onboarding before links existed (contracts/client-protocol.md).
struct ProfileLinksPrompt: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var draft = ProfileLinks()
    @State private var name = ""
    @State private var saving = false
    @State private var error: String?
    var body: some View {
        ZStack {
            InstantBackground()
            ScrollView {
                VStack(alignment: .leading, spacing: AppSpace.s4) {
                    DotMark(size: 15).padding(.top, AppSpace.s6)
                    Text("Help me get to know you.").font(AppFont.h1).foregroundStyle(InstantStyle.forest)
                    Text("Share a public profile or two. \(model.assistantName) will look you up and tailor its suggestions to what you do. Only public pages are read.")
                        .font(AppFont.body).foregroundStyle(InstantStyle.muted)
                    VStack(spacing: AppSpace.s2) {
                        YourNameField(name: $name, compact: true)
                        ProfileLinksForm(links: $draft, compact: true)
                    }.padding(.top, AppSpace.s2)
                    if let error { Text(error).font(AppFont.meta).foregroundStyle(InstantStyle.accent).accessibilityIdentifier("links.prompt.error") }
                    Button(saving ? String(localized: "Saving…") : String(localized: "Save")) {
                        saving = true; error = nil
                        Task {
                            // A name without links answers the prompt like Not now.
                            if draft.isEmpty { await model.saveDisplayName(name); saving = false; model.skipLinksPrompt(); dismiss(); return }
                            let result = await model.saveProfileLinks(draft, name: name)
                            saving = false
                            switch result {
                            case .saved, .unavailable: dismiss()
                            case .rejected(let message): error = message
                            }
                        }
                    }
                    .buttonStyle(PrimaryButtonStyle()).disabled((draft.isEmpty && name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty) || saving).padding(.top, AppSpace.s2)
                    .accessibilityIdentifier("links.prompt.save")
                    Button("Not now") {
                        saving = true
                        Task { await model.saveDisplayName(name); saving = false; model.skipLinksPrompt(); dismiss() }
                    }
                        .font(AppFont.button).foregroundStyle(InstantStyle.ink).frame(maxWidth: .infinity, minHeight: 44).disabled(saving)
                        .accessibilityIdentifier("links.prompt.skip")
                }
                .fixedSize(horizontal: false, vertical: true)
                .padding(.horizontal, AppLayout.pageInset).padding(.bottom, AppSpace.s8)
            }.scrollIndicators(.hidden).scrollDismissesKeyboard(.interactively)
        }
        .foregroundStyle(InstantStyle.ink).tint(InstantStyle.forest).presentationDragIndicator(.visible)
        .interactiveDismissDisabled(saving)
        .onAppear { name = model.displayName }
    }
}

/// The links and research state on the profile page, with the way to edit them.
struct ProfileLinksSection: View {
    @Environment(AppModel.self) private var model
    @Environment(\.openURL) private var openURL
    @State private var editing = false
    @State private var lookingAgain = false
    @State private var notice: String?
    var body: some View {
        VStack(alignment: .leading, spacing: AppSpace.s3) {
            Text("Your links").font(AppFont.h2).accessibilityAddTraits(.isHeader)
            VStack(alignment: .leading, spacing: AppSpace.s2) {
                if model.profileLinks.isEmpty {
                    Text("Share a public profile and \(model.assistantName) will look you up to tailor its help.")
                        .font(AppFont.body).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
                        .accessibilityIdentifier("profile.links.empty")
                } else {
                    ForEach(model.profileLinks.filled, id: \.self) { kind in
                        let value = model.profileLinks[kind] ?? ""
                        HStack(spacing: AppSpace.s3) {
                            ImpoIcon(ProfileLinksForm.icon(kind), size: 17).foregroundStyle(InstantStyle.icon).frame(width: 22).accessibilityHidden(true)
                            Text(kind.title).font(AppFont.rowTitle).frame(width: 84, alignment: .leading)
                            if let url = model.profileLinks.url(for: kind) {
                                Button(value) { openURL(url) }.font(AppFont.body).foregroundStyle(InstantStyle.forest).lineLimit(1).truncationMode(.middle)
                            } else { Text(value).font(AppFont.body).foregroundStyle(InstantStyle.muted) }
                            Spacer(minLength: 0)
                        }.frame(minHeight: 32)
                    }
                }
                if let research = model.profileResearch, !model.profileLinks.isEmpty {
                    ProfileResearchStatusLine(research: research)
                }
                if let notice { Text(notice).font(AppFont.meta).foregroundStyle(InstantStyle.accent) }
            }.frame(maxWidth: .infinity, alignment: .leading).padding(AppSpace.s5).paperSurface()
            HStack(spacing: AppSpace.s3) {
                Button(model.profileLinks.isEmpty ? String(localized: "Add your links") : String(localized: "Edit your links")) { editing = true }
                    .buttonStyle(PrimaryButtonStyle()).accessibilityIdentifier("profile.links.edit")
                if !model.profileLinks.isEmpty, model.profileResearch?.inProgress != true, model.useLiveBackend {
                    Button(lookingAgain ? String(localized: "Looking…") : String(localized: "Look again")) {
                        lookingAgain = true; notice = nil
                        Task { notice = await model.requestProfileResearch(); lookingAgain = false }
                    }.font(AppFont.button).foregroundStyle(InstantStyle.forest).frame(minHeight: 44).disabled(lookingAgain)
                        .accessibilityIdentifier("profile.links.research")
                }
            }
        }
        .sheet(isPresented: $editing) { ProfileLinksEditor().swipeToDismiss() }
    }
}

struct ProfileResearchStatusLine: View {
    @Environment(AppModel.self) private var model
    let research: ProfileResearch
    var body: some View {
        HStack(spacing: 8) {
            if research.inProgress { ProgressView().controlSize(.mini) }
            Text(text).font(AppFont.meta).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
        }.padding(.top, 2).accessibilityIdentifier("profile.research.status")
    }
    private var text: String {
        switch research.status {
        case .pending, .running: return String(localized: "\(model.assistantName) is looking you up to personalize its help…")
        case .completed where research.found == false: return String(localized: "Nothing public matched these links yet. Add another profile or look again later.")
        case .completed:
            let when = research.completedAt.map { " on " + $0.formatted(date: .abbreviated, time: .omitted) } ?? ""
            return String(localized: "\(model.assistantName) looked you up\(String(describing: when)): \(String(describing: research.facts.count)) facts saved in Memory.")
        case .failed: return String(localized: "\(model.assistantName) could not look you up this time. Edit a link or look again.")
        case .none: return ""
        }
    }
}

/// First requests Impo suggests from what it found, on an empty Main Chat.
struct ProfileResearchSuggestions: View {
    @Environment(AppModel.self) private var model
    var body: some View {
        if let research = model.profileResearch {
            if research.inProgress {
                HStack(spacing: 8) {
                    ProgressView().controlSize(.mini)
                    Text("\(model.assistantName) is getting to know you from your links…").font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                }.frame(maxWidth: .infinity, alignment: .leading).padding(.vertical, 6).accessibilityIdentifier("chat.research.progress")
            } else if research.status == .completed, !research.suggestions.isEmpty {
                VStack(alignment: .leading, spacing: 8) {
                    Text("Based on what I found about you").font(AppFont.h3).foregroundStyle(InstantStyle.ink)
                    if let summary = research.summary, !summary.isEmpty {
                        Text(summary).font(AppFont.meta).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true).lineLimit(3)
                    }
                    VStack(alignment: .leading, spacing: 2) {
                        ForEach(Array(research.suggestions.enumerated()), id: \.offset) { index, suggestion in
                            Button { model.chooseSuggestion(suggestion) } label: {
                                HStack(spacing: AppSpace.s3) {
                                    ImpoIcon("sparkles", size: 22).foregroundStyle(InstantStyle.forest, InstantStyle.accent).frame(width: 40, height: 40).accessibilityHidden(true)
                                    VStack(alignment: .leading, spacing: 3) {
                                        Text(suggestion.title).font(AppFont.rowTitle).foregroundStyle(InstantStyle.ink)
                                        Text(suggestion.body.isEmpty ? suggestion.prompt : suggestion.body).font(AppFont.meta).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
                                    }.multilineTextAlignment(.leading)
                                    Spacer(minLength: 0)
                                    ImpoIcon("chevron.right", size: 14).foregroundStyle(InstantStyle.icon).accessibilityHidden(true)
                                }.padding(.horizontal, AppSpace.s3).padding(.vertical, AppSpace.s2).frame(minHeight: 60).contentShape(Rectangle())
                            }.buttonStyle(RowPressStyle())
                                .accessibilityIdentifier("chat.research.suggestion.\(index)")
                        }
                    }
                }.padding(.top, 2).padding(.bottom, AppSpace.s2)
            }
        }
    }
}

#if DEBUG
/// `--profile-links-fixture`: the research suggestions and the profile links section with sample research, for a hand check.
struct ProfileLinksFixture: View {
    @State private var model: AppModel = {
        let model = AppModel(defaults: UserDefaults(suiteName: "ProfileLinksFixture")!)
        model.displayName = "Alice"
        var links = ProfileLinks(); links[.github] = "alicelin"; links[.website] = "https://alicelin.dev"
        model.profileLinks = links
        model.profileResearch = ProfileResearch(status: .completed, found: true, headline: String(localized: "You build open-source developer tools"),
            summary: String(localized: "You maintain a CLI on GitHub and write about developer experience."), facts: [.init(text: String(localized: "Maintains the open-source CLI impo on GitHub")), .init(text: String(localized: "Writes about developer experience"))],
            suggestions: [.init(title: String(localized: "Plan the next release"), body: String(localized: "Your CLI ships every month."), prompt: String(localized: "Help me plan the next release of my CLI.")),
                          .init(title: String(localized: "Draft a blog post"), body: String(localized: "You publish on developer experience."), prompt: String(localized: "Draft an outline for a post about CLI ergonomics.")),
                          .init(title: String(localized: "Track issues worth answering"), body: String(localized: "Your repository has open questions."), prompt: String(localized: "Which open issues on my CLI should I answer first?"))],
            completedAt: Date())
        return model
    }()
    @State private var showPrompt = ProcessInfo.processInfo.arguments.contains("--profile-links-prompt")
    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: AppSpace.s5) {
                ProfileResearchSuggestions()
                Rectangle().fill(InstantStyle.border).frame(height: 1)
                ProfileLinksSection()
            }.padding(AppSpace.s5)
        }.background(InstantBackground()).environment(model).environment(MemoriesModel())
            .sheet(isPresented: $showPrompt) { ProfileLinksPrompt().environment(model) }
    }
}
#endif
