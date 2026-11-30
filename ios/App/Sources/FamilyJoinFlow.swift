import SwiftUI
import InstantClient

/// Joining a Family with an invite code (contracts/family-everyday.md, Invite codes). The code is only an
/// invitation: it shows who invited the person and to which Family. The person then signs in the way the app
/// always signs people in (phone, Apple, Google or email; any of them), and whoever is signed in joins.
@MainActor @Observable
final class FamilyJoinFlow: Identifiable {
    enum Step: Equatable { case code, found, alreadyInFamily(String), joined }

    let id = UUID()
    private(set) var step: Step = .code
    var codeText = ""
    private(set) var code: String?
    private(set) var invite: CodeInvite?
    private(set) var checking = false
    private(set) var codeError: String?
    private(set) var joining = false
    private(set) var joinError: String?
    /// The person went to sign in; the code waits until they are signed in, then this screen comes back.
    private(set) var waitingForSignIn = false
    init(code: String? = nil) {
        if let code { codeText = FamilyEverydayRules.codeFieldText(code) }
    }

    var canCheck: Bool { FamilyEverydayRules.normalizedCode(codeText) != nil && !checking }


    func paste(_ text: String, using app: AppModel) {
        guard let found = FamilyEverydayRules.copiedInvite(text) ?? FamilyEverydayRules.codeIn(text) ?? FamilyEverydayRules.normalizedCode(text) else {
            codeError = "What you copied isn't an invite code. Copy the code from your invite, then tap Paste."
            return
        }
        codeText = found
        Task { await check(using: app) }
    }

    func check(using app: AppModel) async {
        guard let normalized = FamilyEverydayRules.normalizedCode(codeText), !checking else {
            codeError = "An invite code has 8 letters and numbers, like ABCD-EF23."; return
        }
        checking = true; codeError = nil
        defer { checking = false }
        do {
            let found = try await app.checkInviteCode(normalized)
            code = normalized; invite = found; joinError = nil; step = .found
        } catch let error as InstantAPIError {
            codeError = FamilyEverydayRules.message(for: error)
        } catch {
            codeError = "Couldn't check the code. Check your connection and try again."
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


    /// Signed in: record the AI choice when it was asked here, then redeem the code. A retry after a lost
    /// answer returns the same Family.
    func join(using app: AppModel, allowAI: Bool = false) async {
        guard let code, !joining else { return }
        guard app.joinSignedIn else { signInFirst(using: app); return }
        joining = true; joinError = nil
        defer { joining = false }
        do {
            if allowAI, app.aiConsent != true { try await app.setAIConsent(true) }
            guard let api = app.accountClient() else { throw InstantClientError.invalidResponse }
            let family = try await api.redeemInviteCode(code)
            // The code admitted them: the profile now says `family: true`, and the Family is theirs to open.
            _ = await app.refreshProfile()
            await app.family.refresh(using: app)
            app.switchContext(to: family.id)
            step = .joined
        } catch let error as InstantAPIError where error.code == "already_in_family" || error.code == "already_in_this_family" {
            step = .alreadyInFamily(error.code)
        } catch {
            joinError = FamilyEverydayRules.message(for: error)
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
            ScrollView {
                VStack(alignment: .leading, spacing: AppSpace.s5) {
                    switch flow.step {
                    case .code: codeStep
                    case .found: foundStep
                    case .alreadyInFamily(let reason): alreadyStep(reason)
                    case .joined: EmptyView()
                    }
                }
                .padding(.horizontal, AppLayout.pageInset).padding(.vertical, AppSpace.s4)
                .frame(maxWidth: 560, alignment: .leading).frame(maxWidth: .infinity)
            }
            .scrollDismissesKeyboard(.interactively)
            .background(InstantStyle.paper.ignoresSafeArea())
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Not now") { dismiss() }.disabled(flow.joining).accessibilityIdentifier("join.close")
                }
            }
        }
        .foregroundStyle(InstantStyle.ink)
        .onChange(of: flow.step) { _, step in if step == .joined { dismiss() } }
        .onChange(of: flow.waitingForSignIn) { _, waiting in if waiting { dismiss() } }
    }


    private var codeStep: some View {
        VStack(alignment: .leading, spacing: AppSpace.s4) {
            Text("Join a group").font(AppFont.h1).accessibilityAddTraits(.isHeader)
            Text("Got an invite? Paste the code from it, or type it.").font(AppFont.body).foregroundStyle(InstantStyle.muted)
            HStack(spacing: AppSpace.s3) {
                TextField(text: $flow.codeText, prompt: Text(verbatim: "ABCD-EF23").foregroundStyle(InstantStyle.tertiary)) { Text("Invite code") }
                    .font(AppFont.h3.monospaced()).textInputAutocapitalization(.characters).autocorrectionDisabled()
                    .textContentType(.oneTimeCode).keyboardType(.asciiCapable).submitLabel(.join)
                    .focused($focused).onSubmit { Task { await flow.check(using: model) } }
                    .onChange(of: flow.codeText) { _, value in
                        let formatted = FamilyEverydayRules.codeFieldText(value)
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
            Button(flow.checking ? "Checking…" : "Join") { Task { await flow.check(using: model) } }
                .buttonStyle(PrimaryButtonStyle()).disabled(!flow.canCheck)
                .accessibilityIdentifier("join.check")
            Text("Each person can be in one group. The code shows who invited you; next you sign in, with your phone number or any other way.")
                .font(AppFont.meta).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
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
                        Text("\(invite.from.name) invited you to \(invite.family.name)").font(AppFont.h3).fixedSize(horizontal: false, vertical: true)
                        Text(expiry(invite)).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                    }
                }
                HStack(spacing: AppSpace.s2) {
                    FacePile(names: invite.family.people.map(\.name), images: invite.family.people.map(\.imageUrl), size: 34)
                    Text(FamilyNames.inLine(invite.family.people.map(\.name), family: invite.family.name))
                        .font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
                }
                if signedIn { signedInDetails(invite) } else { newPersonDetails(invite) }
                if let error = flow.joinError {
                    Text(error).font(AppFont.bodySmall).foregroundStyle(InstantStyle.destructive).fixedSize(horizontal: false, vertical: true)
                        .accessibilityIdentifier("join.error")
                }
                actions(invite)
            }
        }
    }

    private func expiry(_ invite: CodeInvite) -> String {
        ServerDate.parse(invite.expiresAt).map { FamilyText.expires($0.formatted(date: .abbreviated, time: .omitted)) } ?? ""
    }

    /// Not signed in yet: what joining means, and that any way of signing in works. The AI choice is asked after
    /// sign-in, when the app knows whether this person already made it.
    @ViewBuilder private func newPersonDetails(_ invite: CodeInvite) -> some View {
        VStack(alignment: .leading, spacing: AppSpace.s3) {
            changeRow("users", "**Shared with everyone in \(invite.family.name):** one chat, Moments and gadgets. Each message shows who sent it. Rewind stays only yours.")
            locationRow(invite.family.name)
            changeRow("user", "**Next, sign in.** Your phone number is enough; Apple, Google or email work too. If you already use Impo, sign in the way you always do.")
        }
    }

    @ViewBuilder private func signedInDetails(_ invite: CodeInvite) -> some View {
        VStack(alignment: .leading, spacing: AppSpace.s3) {
            changeRow("plus", "**Added:** \(invite.family.name), with its own chat, Moments and gadgets. Switch to it at the top of the app.")
            changeRow("user", "**Still just yours:** your recordings, the photos on this iPhone and your chats with your agent. Nothing is moved, shared or deleted.")
            changeRow("users", "**Seen by everyone in \(invite.family.name):** what is said, recorded and set up there.")
            locationRow(invite.family.name)
        }
        if model.aiConsent == true {
            HStack(alignment: .top, spacing: AppSpace.s2) {
                ImpoIcon("shield-check", size: 20).foregroundStyle(InstantStyle.iconStrong)
                Text("You allowed AI processing. In \(invite.family.name), the group's agent uses only what's shared in the group.")
                    .font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
            }
            Button(showDisclosure ? "Hide what is sent" : "What is sent and who receives it") { showDisclosure.toggle() }.buttonStyle(TextButtonStyle())
            if showDisclosure { AIDisclosureText().padding(AppSpace.s4).paperSurface(cornerRadius: AppRadii.lg) }
        } else {
            familyConsent(invite)
        }
    }

    /// The AI consent for someone joining a Family: what the Family uses it for, in a few lines, and the full
    /// disclosure one tap away. "Allow and join" is the consent; nothing is sent before it.
    private func familyConsent(_ invite: CodeInvite) -> some View {
        VStack(alignment: .leading, spacing: AppSpace.s2) {
            HStack(spacing: AppSpace.s2) {
                ImpoIcon("shield-check", size: 20).foregroundStyle(InstantStyle.iconStrong)
                Text(FamilyConsentText.title).font(AppFont.rowTitle).accessibilityAddTraits(.isHeader)
            }
            Text(FamilyConsentText.summary(invite.family.name)).font(AppFont.bodySmall).fixedSize(horizontal: false, vertical: true)
            Text(FamilyConsentText.recipients).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
            Text(FamilyConsentText.withdraw).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
            Button(showDisclosure ? "Hide the full details" : "Everything that is sent and who receives it") { withAnimation { showDisclosure.toggle() } }
                .buttonStyle(TextButtonStyle()).accessibilityIdentifier("join.consent.details")
            if showDisclosure { AIDisclosureText().padding(.top, AppSpace.s2) }
        }
        .padding(AppSpace.s4).frame(maxWidth: .infinity, alignment: .leading).paperSurface(cornerRadius: AppRadii.lg)
        .accessibilityIdentifier("join.consent")
    }

    /// Joining turns location sharing on, and the reporter asks for location permission right after it.
    private func locationRow(_ family: String) -> some View {
        changeRow("map-pin", "**\(FamilyText.locationTitle)** \(FamilyText.locationDetail(family))")
            .accessibilityIdentifier("join.location")
    }

    private func changeRow(_ icon: String, _ text: LocalizedStringKey) -> some View {
        HStack(alignment: .top, spacing: AppSpace.s3) {
            ImpoIcon(icon, size: 18).foregroundStyle(InstantStyle.iconStrong).frame(width: 32, height: 32)
                .background(InstantStyle.secondary, in: Circle())
            Text(text).font(AppFont.bodySmall).fixedSize(horizontal: false, vertical: true)
        }
    }

    @ViewBuilder private func actions(_ invite: CodeInvite) -> some View {
        VStack(spacing: AppSpace.s2) {
            if signedIn {
                let consent = model.aiConsent == true
                Button(flow.joining ? "Joining…" : flow.joinError != nil ? "Try again" : consent ? "Join \(invite.family.name)" : "Allow and join") {
                    Task { await flow.join(using: model, allowAI: !consent) }
                }.buttonStyle(PrimaryButtonStyle()).disabled(flow.joining).accessibilityIdentifier("join.accept")
            } else {
                Button("Sign in to join") { flow.signInFirst(using: model) }
                    .buttonStyle(PrimaryButtonStyle()).accessibilityIdentifier("join.sign-in")
            }
            Button("Use another code") { flow.backToCode() }.buttonStyle(TextButtonStyle()).disabled(flow.joining)
        }
    }


    private func alreadyStep(_ reason: String) -> some View {
        VStack(alignment: .leading, spacing: AppSpace.s3) {
            ImpoIcon("circle-alert", size: 26).foregroundStyle(InstantStyle.attention)
            // A super admin may be in several Families: "this Family" is the one the code is for.
            let mine = (reason == "already_in_this_family" ? flow.invite?.family.name : nil) ?? model.family.family?.name ?? "a group"
            Text("You're already in \(mine).").font(AppFont.h2)
            Text(reason == "already_in_this_family"
                 ? "This code is for \(mine), so there's nothing more to do."
                 : "\(flow.invite?.from.name ?? "Someone") invited you to \(flow.invite?.family.name ?? "another group"). Each person can be in one group, so to join it you would first leave \(mine) in Group settings. Leaving doesn't move or delete your own photos, recordings or chats.")
                .font(AppFont.body).fixedSize(horizontal: false, vertical: true)
            Button("Stay in \(mine)") { dismiss() }.buttonStyle(PrimaryButtonStyle())
        }
    }
}

/// "Mei and David are in The Lins." from a list of names.
enum FamilyNames {
    static func list(_ names: [String]) -> String {
        switch names.count {
        case 0: return ""
        case 1: return names[0]
        case 2: return names[0] + " and " + names[1]
        default: return names.dropLast().joined(separator: ", ") + " and " + names.last!
        }
    }
    static func inLine(_ names: [String], family: String) -> String {
        names.isEmpty ? "" : "\(list(names)) \(names.count == 1 ? "is" : "are") in \(family)."
    }
}

/// Overlapping round faces of the people in a Family.
struct FacePile: View {
    let names: [String]
    var images: [String?] = []
    var size: CGFloat = 28
    /// How many faces it draws, and how much of the one before each covers.
    var limit = 4
    var overlap: CGFloat = 0.3
    var body: some View {
        HStack(spacing: -size * overlap) {
            ForEach(Array(names.prefix(limit).enumerated()), id: \.offset) { index, name in
                PersonAvatar(name: name, imageURL: images.indices.contains(index) ? images[index] : nil, size: size)
                    .overlay(Circle().strokeBorder(InstantStyle.paper, lineWidth: 2))
            }
        }.accessibilityHidden(true)
    }
}


extension AppModel {
    /// Opens the join screen for the code in an invite link and checks it at once, so a signed-in person sees who
    /// invited them and joins with one tap (contracts/family-everyday.md, Invite links). A join that is already on
    /// screen or waiting for sign-in keeps its own code.
    func openInvite(code: String) {
        guard familyJoin == nil, pendingJoin == nil else { return }
        let flow = FamilyJoinFlow(code: code)
        familyJoin = flow
        Task { await flow.check(using: self) }
    }
}

/// Link detection reads no clipboard contents and cannot trigger Allow Paste. Only the system Paste button
/// supplies text to the app (contracts/family-everyday.md, Copied invites; App Review 5.1.1).
@MainActor enum CopiedInvite {
    static func detectLink() async -> (change: Int, hasLink: Bool) {
        let board = UIPasteboard.general
        let change = board.changeCount
        let hasLink = (try? await board.detectedPatterns(for: [\UIPasteboard.DetectedValues.probableWebURL]))?.isEmpty == false
        return (change, hasLink && board.changeCount == change)
    }
}
