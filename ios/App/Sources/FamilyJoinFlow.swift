import SwiftUI
import InstantClient

/// Joining a Family with an invite code (contracts/family-everyday.md, Invite codes). The code is only an
/// invitation: it shows who invited the person and to which Family. The person then signs in the way the app
/// always signs people in (phone, Apple, Google or email; any of them), and whoever is signed in joins.
@MainActor @Observable
final class FamilyJoinFlow: Identifiable {
    enum Step: Equatable { case code, found, name, alreadyInFamily, joined }

    let id = UUID()
    private(set) var step: Step = .code
    var codeText = ""
    private(set) var code: String?
    private(set) var invite: GroupInvitePreview?
    private(set) var checking = false
    private(set) var codeError: String?
    private(set) var joining = false
    private(set) var joinError: String?
    /// The person went to sign in; the code waits until they are signed in, then this screen comes back.
    private(set) var waitingForSignIn = false
    init(code: String? = nil) {
        if let code { codeText = FamilyEverydayRules.codeFieldText(code) }
    }

    init(checked code: String, invite: GroupInvitePreview) {
        codeText = FamilyEverydayRules.codeFieldText(code)
        self.code = code
        self.invite = invite
        step = .found
    }

    var canCheck: Bool { FamilyEverydayRules.normalizedCode(codeText) != nil && !checking }


    func paste(_ text: String, using app: AppModel) {
        guard let found = FamilyEverydayRules.copiedInvite(text) ?? FamilyEverydayRules.codeIn(text) ?? FamilyEverydayRules.normalizedCode(text) else {
            codeError = String(localized: "What you copied isn't an invite code. Copy the code from your invite, then tap Paste.")
            return
        }
        codeText = found
        Task { await check(using: app) }
    }

    func check(using app: AppModel) async {
        guard let normalized = FamilyEverydayRules.normalizedCode(codeText), !checking else {
            codeError = String(localized: "An invite code has 8 letters and numbers, like ABCD-EF23."); return
        }
        checking = true; codeError = nil
        defer { checking = false }
        do {
            let found = try await app.checkInviteCode(normalized)
            code = normalized; invite = found; joinError = nil; step = .found
        } catch let error as InstantAPIError {
            codeError = FamilyEverydayRules.message(for: error)
        } catch {
            codeError = String(localized: "Couldn't check the code. Check your connection and try again.")
        }
    }

    func backToCode() { step = .code; joinError = nil }


    /// The person signs in on the app's own sign-in screen; the code stays with the app until they are signed in.
    func signInFirst(using app: AppModel) {
        app.pendingJoin = self
        app.showSignInForJoin()
        waitingForSignIn = true
    }
    func resumeAfterSignIn() { waitingForSignIn = false; step = .found }


    func join(using app: AppModel, allowAI: Bool = false) async {
        guard let code, !joining else { return }
        guard app.joinSignedIn else { signInFirst(using: app); return }
        let scope = app.listeningAuthorizationID
        joining = true; joinError = nil
        defer { joining = false }
        if app.profileDisplayName == nil {
            guard await app.refreshProfile(), app.profileDisplayName != nil else {
                joinError = String(localized: "Couldn't load your profile. Please try again.")
                return
            }
        }
        do {
            guard app.listeningAuthorizationID == scope else { throw CancellationError() }
            if allowAI, app.aiConsent != true { try await app.setAIConsent(true) }
            guard app.listeningAuthorizationID == scope else { throw CancellationError() }
            if app.needsAccountName {
                step = .name
                return
            }
            step = .found
            guard app.profileDisplayName != nil, let api = app.accountClient() else { throw CancellationError() }
            let family = try await api.redeemInviteCode(code)
            guard app.listeningAuthorizationID == scope else { throw CancellationError() }
            app.openRedeemedGroup(family)
            step = .joined
        } catch is CancellationError {
        } catch let error as InstantAPIError where error.code == "already_in_this_family" {
            step = .alreadyInFamily
        } catch {
            joinError = FamilyEverydayRules.message(for: error, invite: invite)
        }
    }
}

/// The join screens, over whatever the app shows below (so signing in never loses the invite).
struct FamilyJoinView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @Bindable var flow: FamilyJoinFlow
    @FocusState private var focused: Bool
    @State private var showDisclosure = false

    var body: some View {
        NavigationStack {
            if flow.step == .name {
                RequiredAccountNameView { await flow.join(using: model) }
            } else {
                ScrollView {
                    VStack(alignment: .leading, spacing: AppSpace.s5) {
                        switch flow.step {
                        case .code: codeStep
                        case .found: foundStep
                        case .alreadyInFamily: alreadyStep
                        case .name, .joined: EmptyView()
                        }
                    }
                    .padding(.horizontal, AppLayout.pageInset).padding(.vertical, AppSpace.s4)
                    .frame(maxWidth: 560, alignment: .leading).frame(maxWidth: .infinity)
                }
                .scrollDismissesKeyboard(.interactively)
                .background { InstantBackground() }
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        Button("Not now") { dismiss() }.disabled(flow.joining).accessibilityIdentifier("join.close")
                    }
                }
            }
        }
        .foregroundStyle(InstantStyle.ink)
        .interactiveDismissDisabled(flow.joining || flow.step == .name)
        .swipeToDismiss(enabled: !flow.joining && flow.step != .name)
        .onChange(of: flow.step) { _, step in if step == .joined { dismiss() } }
        .onChange(of: flow.waitingForSignIn) { _, waiting in if waiting { dismiss() } }
    }


    private var codeStep: some View {
        VStack(alignment: .leading, spacing: AppSpace.s4) {
            Text("Join a Circle").font(AppFont.h1).accessibilityAddTraits(.isHeader)
            Text(FamilyText.joinPrompt).font(AppFont.body).foregroundStyle(InstantStyle.muted)
            HStack(spacing: AppSpace.s3) {
                TextField(text: $flow.codeText, prompt: Text(verbatim: "ABCD-EF23").foregroundStyle(InstantStyle.tertiary)) { Text("Invite code") }
                    .font(AppFont.h3.monospaced()).textInputAutocapitalization(.characters).autocorrectionDisabled()
                    .textContentType(.oneTimeCode).keyboardType(.asciiCapable).submitLabel(.join)
                    .focused($focused).onSubmit { Task { await flow.check(using: model) } }
                    .onChange(of: flow.codeText) { old, value in
                        let formatted = FamilyEverydayRules.codeFieldEdit(previous: old, value)
                        if formatted != value { flow.codeText = formatted }
                    }
                    .padding(.horizontal, AppSpace.s3).frame(minHeight: 52).fieldSurface(focused: focused)
                    .accessibilityIdentifier("join.code")
                // Reads the clipboard only when tapped, so iOS never asks to allow pasting.
                PasteButton(payloadType: String.self) { strings in
                    Task { @MainActor in flow.paste(strings.first ?? "", using: model) }
                }
                .labelStyle(.titleAndIcon).buttonBorderShape(.capsule).tint(InstantStyle.forest)
                .accessibilityIdentifier("join.paste")
            }
            if let error = flow.codeError {
                Text(error).font(AppFont.bodySmall).foregroundStyle(InstantStyle.destructive).fixedSize(horizontal: false, vertical: true)
                    .accessibilityIdentifier("join.code.error")
            }
            Button(flow.checking ? String(localized: "Checking…") : String(localized: "Join")) { Task { await flow.check(using: model) } }
                .buttonStyle(PrimaryButtonStyle()).disabled(!flow.canCheck)
                .accessibilityIdentifier("join.check")
            if !signedIn {
                Text(FamilyText.joinSignIn)
                    .font(AppFont.meta).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
            }
        }
        .onAppear { if flow.codeText.isEmpty { focused = true } }
    }


    private var signedIn: Bool { model.joinSignedIn }

    @ViewBuilder private var foundStep: some View {
        if let invite = flow.invite {
            VStack(alignment: .leading, spacing: AppSpace.s4) {
                HStack(spacing: AppSpace.s3) {
                    PersonAvatar(name: invite.from.name, imageURL: invite.from.imageUrl, size: 52)
                    VStack(alignment: .leading, spacing: 2) {
                        Text("\(invite.from.name) invited you to the Circle “\(invite.family.name)”.")
                            .font(AppFont.h3).fixedSize(horizontal: false, vertical: true).accessibilityAddTraits(.isHeader)
                        Text(expiry(invite)).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                    }
                }
                HStack(spacing: AppSpace.s2) {
                    FacePile(names: invite.family.people.map(\.name), images: invite.family.people.map(\.imageUrl), size: 34)
                    Text(FamilyNames.inLine(invite.family.people.map(\.name), family: invite.family.name))
                        .font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
                }
                GroupRulesList(lines: FamilyText.joinRules)
                    .accessibilityIdentifier("join.rules")
                if signedIn { signedInDetails(invite) }
                if let error = flow.joinError {
                    Text(error).font(AppFont.bodySmall).foregroundStyle(InstantStyle.destructive).fixedSize(horizontal: false, vertical: true)
                        .accessibilityIdentifier("join.error")
                }
                actions(invite)
            }
        }
    }

    private func expiry(_ invite: GroupInvitePreview) -> String {
        ServerDate.parse(invite.expiresAt).map {
            FamilyText.expires($0.formatted(.dateTime.locale(Locale(identifier: InterfaceLanguage.current)).year().month(.abbreviated).day()))
        } ?? ""
    }

    @ViewBuilder private func signedInDetails(_ invite: GroupInvitePreview) -> some View {
        if model.aiConsent == true {
            HStack(alignment: .top, spacing: AppSpace.s2) {
                ImpoIcon("shield-check", size: 20).foregroundStyle(InstantStyle.iconStrong)
                Text("You allowed AI processing. In \(invite.family.name), the group's agent uses only what's shared in the group.")
                    .font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
            }
            Button(showDisclosure ? String(localized: "Hide what is sent") : String(localized: "What is sent and who receives it")) { showDisclosure.toggle() }.buttonStyle(TextButtonStyle())
            if showDisclosure { AIDisclosureText().padding(AppSpace.s4).paperSurface(cornerRadius: AppRadii.lg) }
        } else {
            familyConsent(invite)
        }
    }

    /// The AI consent for someone joining a Family: what the Family uses it for, in a few lines, and the full
    /// disclosure one tap away. "Allow and join" is the consent; nothing is sent before it.
    private func familyConsent(_ invite: GroupInvitePreview) -> some View {
        VStack(alignment: .leading, spacing: AppSpace.s2) {
            HStack(spacing: AppSpace.s2) {
                ImpoIcon("shield-check", size: 20).foregroundStyle(InstantStyle.iconStrong)
                Text(FamilyConsentText.title).font(AppFont.rowTitle).accessibilityAddTraits(.isHeader)
            }
            Text(FamilyConsentText.summary(invite.family.name)).font(AppFont.bodySmall).fixedSize(horizontal: false, vertical: true)
            Text(FamilyConsentText.recipients()).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
            Text(FamilyConsentText.withdraw).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
            Button(showDisclosure ? String(localized: "Hide the full details") : String(localized: "Everything that is sent and who receives it")) { withAnimation { showDisclosure.toggle() } }
                .buttonStyle(TextButtonStyle()).accessibilityIdentifier("join.consent.details")
            if showDisclosure { AIDisclosureText().padding(.top, AppSpace.s2) }
        }
        .padding(AppSpace.s4).frame(maxWidth: .infinity, alignment: .leading).paperSurface(cornerRadius: AppRadii.lg)
        .accessibilityIdentifier("join.consent")
    }

    @ViewBuilder private func actions(_ invite: GroupInvitePreview) -> some View {
        VStack(spacing: AppSpace.s2) {
            if signedIn {
                let consent = model.aiConsent == true
                Button(flow.joining ? String(localized: "Joining…") : flow.joinError != nil ? String(localized: "Try again") : consent ? String(localized: "Join") : String(localized: "Allow and join")) {
                    Task { await flow.join(using: model, allowAI: !consent) }
                }.buttonStyle(PrimaryButtonStyle()).disabled(flow.joining).accessibilityIdentifier("join.accept")
            } else {
                Button("Sign in to join") { flow.signInFirst(using: model) }
                    .buttonStyle(PrimaryButtonStyle()).accessibilityIdentifier("join.sign-in")
            }
            Button("Use another code") { flow.backToCode() }.buttonStyle(TextButtonStyle()).disabled(flow.joining)
        }
    }


    private var alreadyStep: some View {
        VStack(alignment: .leading, spacing: AppSpace.s3) {
            ImpoIcon("circle-alert", size: 26).foregroundStyle(InstantStyle.attention)
            let mine = flow.invite?.family.name ?? String(localized: "this group")
            Text("You're already in \(mine).").font(AppFont.h2)
            Button("Stay in \(mine)") { dismiss() }.buttonStyle(PrimaryButtonStyle())
        }
    }
}

/// "Mei and David are in The Lins." from a list of names.
enum FamilyNames {
    static func list(_ names: [String]) -> String {
        names.formatted(.list(type: .and).locale(Locale(identifier: InterfaceLanguage.current)))
    }
    static func inLine(_ names: [String], family: String) -> String {
        guard !names.isEmpty else { return "" }
        let members = list(names)
        return names.count == 1
            ? String(localized: "\(members) is in \(family).")
            : String(localized: "\(members) are in \(family).")
    }
}

/// Overlapping round faces of the people in a Family.
struct FacePile: View {
    let names: [String]
    var images: [String?] = []
    var ownIndex: Int?
    var size: CGFloat = 28
    /// How many faces it draws, and how much of the one before each covers.
    var limit = 4
    var overlap: CGFloat = 0.3
    var body: some View {
        HStack(spacing: -size * overlap) {
            ForEach(Array(names.prefix(limit).enumerated()), id: \.offset) { index, name in
                PersonAvatar(name: name, imageURL: images.indices.contains(index) ? images[index] : nil, size: size, isSelf: index == ownIndex)
                    .overlay(Circle().strokeBorder(InstantStyle.paper, lineWidth: 2))
            }
        }.accessibilityHidden(true)
    }
}


extension AppModel {
    /// Opens the join screen for the code in an invite link and checks it at once, so a signed-in person sees who
    /// invited them and joins with one tap (contracts/family-everyday.md, Invite links). A join that is already on
    /// screen or waiting for sign-in keeps its own code.
    func startFamilyJoin() {
        guard familyJoin == nil, pendingJoin == nil else { return }
        familyJoin = FamilyJoinFlow()
    }

    func openInvite(code: String) {
        guard familyJoin == nil, pendingJoin == nil else { return }
        let flow = FamilyJoinFlow(code: code)
        familyJoin = flow
        Task { await flow.check(using: self) }
    }

    func openCopiedInvite() async {
        guard await copiedInvite.newLink(), familyJoin == nil, pendingJoin == nil,
              let text = UIPasteboard.general.string, let code = FamilyEverydayRules.copiedInvite(text),
              let found = try? await checkInviteCode(code) else { return }
        if joinSignedIn, let group = found.family.ownerId, shareSpaces.contains(where: { $0.ownerId == group }) { return }
        guard familyJoin == nil, pendingJoin == nil else { return }
        familyJoin = FamilyJoinFlow(checked: code, invite: found)
    }
}

@MainActor enum CopiedInvite {
    static func detectLink() async -> (change: Int, hasLink: Bool) {
        let board = UIPasteboard.general
        let change = board.changeCount
        let patterns: Set<PartialKeyPath<UIPasteboard.DetectedValues>> = [\.probableWebURL, \.links]
        let hasLink = (try? await board.detectedPatterns(for: patterns))?.isEmpty == false
        return (change, hasLink && board.changeCount == change)
    }
}

@MainActor @Observable
final class CopiedInviteWatch {
    static let handledKey = "impo.copiedInvite.handledChange"
    private(set) var hint: CopiedInviteLinkHint
    @ObservationIgnored private let defaults: UserDefaults

    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
        hint = CopiedInviteLinkHint(handled: defaults.object(forKey: Self.handledKey) as? Int)
    }

    func newLink() async -> Bool {
        guard hint.begin(change: UIPasteboard.general.changeCount) else { return false }
        let result = await CopiedInvite.detectLink()
        hint.detected(change: result.change, hasLink: result.hasLink)
        guard hint.offers else { return false }
        close()
        return true
    }

    func leaving() {
        hint.leaving(change: UIPasteboard.general.changeCount)
        save()
    }

    func close() {
        hint.close()
        save()
    }

    private func save() {
        if let handled = hint.handled { defaults.set(handled, forKey: Self.handledKey) }
    }
}

struct CopiedInviteLookout: ViewModifier {
    let model: AppModel
    @Environment(\.scenePhase) private var phase

    func body(content: Content) -> some View {
        content
            .onChange(of: model.familyJoin != nil) { _, _ in model.copiedInvite.close() }
            .onChange(of: phase, initial: true) { _, phase in
                if phase == .active { Task { await model.openCopiedInvite() } } else if phase == .background { model.copiedInvite.leaving() }
            }
    }
}
