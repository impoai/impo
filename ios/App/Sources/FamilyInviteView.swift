import InstantClient
import SwiftUI

struct FamilyInviteFlow: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var finishedSetup = false
    let presentation: FamilyInviteSheet.Presentation

    var body: some View {
        Group {
            if !presentation.invited.isEmpty, !finishedSetup {
                VStack(spacing: 0) {
                    TopBar(title: String(localized: "All set"), onBack: nil, wrapsTitle: true) { EmptyView() }
                    PanelScroll {
                        if presentation.afterCreation && presentation.group.boosted { BoostCreatedNotice() }
                        GroupSetupDone(owner: presentation.group.id, template: nil, result: nil, group: presentation.group,
                                       invited: presentation.invited, primaryTitle: String(localized: "Invite more people"),
                                       secondaryTitle: String(localized: "Open Circle"), secondary: { dismiss() }) { finishedSetup = true }
                    }
                }
                .padding(.top, AppSpace.s2)
                .background { InstantBackground() }
                .foregroundStyle(InstantStyle.ink).tint(InstantStyle.forest)
                .interactiveDismissDisabled()
                .onChange(of: model.listeningAuthorizationID) { _, _ in dismiss() }
                .onChange(of: model.activeOwnerID) { _, _ in dismiss() }
            } else {
                FamilyInviteSheet(group: presentation.group, afterCreation: presentation.afterCreation,
                                  boostedNotice: presentation.afterCreation && presentation.group.boosted && presentation.invited.isEmpty)
            }
        }
    }
}

struct FamilyInviteSheet: View {
    struct Presentation: Identifiable {
        let group: Family
        var afterCreation = false
        var invited: [InviteOutcome] = []
        var id: String { group.id }
    }

    @Environment(AppModel.self) private var app
    @Environment(\.dismiss) private var dismiss
    let group: Family
    var afterCreation = false
    var boostedNotice = false
    @State private var card: InviteCodeCard?
    @State private var cardAccount: String?
    @State private var busy = false
    @State private var working = false
    @State private var codeTask: Task<GroupCode, Error>?
    @State private var resetting = false
    @State private var confirmingReset = false
    @State private var feedback: String?
    @State private var error: String?
    @State private var choosing = false
    @State private var messenger = InviteMessenger()

    var body: some View {
        invitePage
            .presentationDragIndicator(.visible)
            .interactiveDismissDisabled(working || resetting)
            .swipeToDismiss(enabled: !working && !resetting)
            .onChange(of: app.listeningAuthorizationID) { _, _ in dismiss() }
            .onChange(of: app.activeOwnerID) { _, _ in dismiss() }
            .onChange(of: app.family.canInvite(to: group, using: app)) { _, allowed in if !allowed { dismiss() } }
            .task { await openCode() }
            .confirmationDialog("Make a new code?", isPresented: $confirmingReset, titleVisibility: .visible) {
                Button("New code", role: .destructive) { Task { await loadCode(reset: true) } }
                Button("Cancel", role: .cancel) {}
            } message: {
                Text("The current code and invite link will stop working.")
            }
            .modifier(InviteMessagePresentation(messenger: messenger))
            .task(id: card?.code) {
                guard let expiry = card.flatMap({ ServerDate.parse($0.code.expiresAt) }) else { return }
                do { try await Task.sleep(for: .seconds(max(0, expiry.timeIntervalSinceNow) + 0.1)) }
                catch { return }
                guard let card, !KeptInviteCode.isCurrent(card.code) else { return }
                await loadCode()
            }
    }

    private var invitePage: some View {
        VStack(spacing: 0) {
            TopBar(title: choosing ? String(localized: "Choose people") : String(localized: "Invite people"),
                   onBack: choosing ? { if !working { choosing = false } } : afterCreation ? nil : { close() },
                   wrapsTitle: true) {
                if afterCreation {
                    Button("Later", action: close).buttonStyle(TextButtonStyle()).disabled(working || resetting)
                        .accessibilityIdentifier("family.invite.later")
                }
            }
            if choosing {
                InvitePeoplePicker(group: group, working: $working, inviteCode: { try await reusableCode() })
            } else {
                PanelScroll {
                    if boostedNotice { BoostCreatedNotice() }
                    codeSection
                    Button { choosing = true } label: {
                        ListRowLabel(icon: "users", title: String(localized: "Choose people"),
                                     detail: String(localized: "Search name, phone or email"))
                    }
                    .buttonStyle(RowPressStyle()).paperSurface()
                    .disabled(resetting || messenger.busy)
                    .accessibilityIdentifier("invite.choosePeople")
                }
            }
        }
        .padding(.top, AppSpace.s2)
        .background { InstantBackground() }
        .foregroundStyle(InstantStyle.ink).tint(InstantStyle.forest)
    }

    private var codeSection: some View {
        VStack(alignment: .leading, spacing: AppSpace.s3) {
            if let card, cardAccount == app.accountScope, KeptInviteCode.isCurrent(card.code), app.family.canInvite(to: group, using: app) {
                card
                let full = (app.family.openFamily(group.id) ?? group).members > group.memberLimit
                if full { StatusLine(text: String(localized: "This group is full."), tone: .attention) }
                Button {
                    messenger.open(group: group, phone: nil, app: app, load: { try await reusableCode() })
                } label: {
                    ImpoLabel(messenger.busy ? String(localized: "Opening…") : InviteMessenger.label,
                              icon: InviteMessenger.canText ? "message-circle" : "share")
                }
                .buttonStyle(PrimaryButtonStyle()).disabled(full || messenger.busy)
                .accessibilityIdentifier("family.invite.text")
                Button {
                    guard KeptInviteCode.isCurrent(card.code), app.family.canInvite(to: group, using: app) else {
                        Task { await loadCode() }
                        return
                    }
                    UIPasteboard.general.string = InviteText.short(group: group.name, code: card.code)
                    feedback = String(localized: "Invite copied.")
                    error = nil
                } label: {
                    ImpoLabel(String(localized: "Copy invite"), icon: "copy")
                }
                .buttonStyle(SecondaryButtonStyle()).disabled(full)
                .accessibilityIdentifier("family.invite.copy")
                if let feedback { Text(feedback).font(AppFont.bodySmall).foregroundStyle(InstantStyle.forest) }
                HStack(spacing: AppSpace.s2) {
                    Text(FamilyText.inviteAccess(card.date))
                        .font(AppFont.meta).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
                        .frame(maxWidth: .infinity, alignment: .leading)
                    Button("New code") { confirmingReset = true }.buttonStyle(TextButtonStyle())
                        .disabled(busy || messenger.busy)
                }
            } else if busy || error == nil {
                ProgressView("Loading invite…").frame(maxWidth: .infinity)
            } else {
                Button("Try again") { Task { await loadCode() } }.buttonStyle(PrimaryButtonStyle())
            }
            if let error { StatusLine(text: error, tone: .attention) }
        }.disabled(resetting)
    }

    private func close() {
        if !working && !resetting { dismiss() }
    }

    private func openCode() async {
        if app.family.canInvite(to: group, using: app), let account = app.accountScope {
            let scope = account + AppModel.ownerSuffix(group.id)
            if let code = KeptInviteCode.read(scope) {
                card = InviteCodeCard(code: code, family: group.name)
                cardAccount = account
            }
        }
        await loadCode()
    }

    private func loadCode(reset: Bool = false) async {
        guard !busy else { return }
        let account = app.accountScope
        busy = true
        resetting = reset
        feedback = nil
        error = nil
        defer { busy = false; resetting = false }
        do {
            let current = try await reusableCode(refresh: true, reset: reset)
            guard !Task.isCancelled, app.accountScope == account else { return }
            if card?.code != current || cardAccount != account {
                guard let newCard = InviteCodeCard(code: current, family: group.name) else { throw InstantClientError.invalidResponse }
                cardAccount = account
                card = newCard
            }
        } catch is CancellationError {
        } catch {
            guard app.accountScope == account, !Task.isCancelled else { return }
            if reset || [401, 403, 404].contains((error as? InstantAPIError)?.statusCode ?? 0) {
                if let account { ConversationStore.dropKept("invite", scope: account + AppModel.ownerSuffix(group.id)) }
                card = nil
            }
            self.error = FamilyText.message(for: error, fallback: String(localized: "Couldn't load the invite. Please try again."))
        }
    }

    private func reusableCode(refresh: Bool = false, reset: Bool = false) async throws -> GroupCode {
        guard app.family.canInvite(to: group, using: app), let account = app.accountScope, let login = app.listeningAuthorizationID,
              let api = app.accountClient()?.owner(group.id) else { throw InstantClientError.invalidResponse }
        let scope = account + AppModel.ownerSuffix(group.id)
        if let codeTask { return try await codeTask.value }
        if !refresh, !resetting {
            if let card, cardAccount == account, KeptInviteCode.isCurrent(card.code) { return card.code }
            if let code = KeptInviteCode.read(scope) { return code }
        }
        let task = Task {
            do {
                let code = try await (reset ? api.resetFamilyCode() : api.createFamilyCode())
                guard app.listeningAuthorizationID == login, app.family.canInvite(to: group, using: app) else { throw CancellationError() }
                let current = KeptInviteCode.keep(code, scope: scope)
                guard KeptInviteCode.isCurrent(current) else { throw InstantClientError.invalidResponse }
                return current
            } catch {
                if app.listeningAuthorizationID == login,
                   let refused = error as? InstantAPIError, [401, 403, 404].contains(refused.statusCode) {
                    ConversationStore.dropKept("invite", scope: scope)
                    card = nil
                }
                throw error
            }
        }
        codeTask = task
        defer { codeTask = nil }
        return try await task.value
    }

}

enum KeptInviteCode {
    static func isCurrent(_ code: GroupCode, at now: Date = Date()) -> Bool {
        guard FamilyEverydayRules.normalizedCode(code.value) == code.value,
              FamilyEverydayRules.inviteLink(code.value) == code.link,
              let expiry = ServerDate.parse(code.expiresAt) else { return false }
        return expiry > now
    }

    static func read(_ scope: String, at now: Date = Date()) -> GroupCode? {
        guard let code = ConversationStore.kept(GroupCode.self, named: "invite", scope: scope), isCurrent(code, at: now) else { return nil }
        return code
    }

    static func keep(_ code: GroupCode, scope: String) -> GroupCode {
        let current = read(scope)
        guard isCurrent(code), let expiry = ServerDate.parse(code.expiresAt) else { return current ?? code }
        if let current, let currentExpiry = ServerDate.parse(current.expiresAt), currentExpiry > expiry { return current }
        ConversationStore.keep(code, named: "invite", scope: scope)
        return code
    }
}

struct InviteCodeCard: View {
    let code: GroupCode
    let family: String
    let date: String

    init?(code: GroupCode, family: String) {
        guard let expiry = ServerDate.parse(code.expiresAt) else { return nil }
        self.code = code
        self.family = family
        date = expiry.formatted(.dateTime.locale(Locale(identifier: InterfaceLanguage.current)).year().month(.abbreviated).day())
    }

    var body: some View {
        VStack(spacing: AppSpace.s2) {
            Text(family).font(AppFont.rowTitle).multilineTextAlignment(.center).accessibilityAddTraits(.isHeader)
            Text("Invite code").font(AppFont.meta).foregroundStyle(InstantStyle.muted).accessibilityHidden(true)
            Text(verbatim: code.value)
                .font(.system(.largeTitle, design: .monospaced, weight: .semibold))
                .foregroundStyle(InstantStyle.forest).lineLimit(1).minimumScaleFactor(0.65).textSelection(.enabled)
                .accessibilityLabel(String(localized: "Invite code") + " " + code.value)
        }
        .padding(.vertical, AppSpace.s4).padding(.horizontal, AppSpace.s3)
        .frame(maxWidth: .infinity).paperSurface()
        .accessibilityIdentifier("family.invite.card")
    }
}

struct InviteActivityView: UIViewControllerRepresentable {
    let items: [Any]

    func makeUIViewController(context: Context) -> UIActivityViewController {
        UIActivityViewController(activityItems: items, applicationActivities: nil)
    }

    func updateUIViewController(_ controller: UIActivityViewController, context: Context) {}
}
