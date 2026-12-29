import StoreKit
import SwiftUI
import InstantClient
import AuthenticationServices

extension PlanBillingProvider {
    var deletionText: String? {
        switch self {
        case .apple: String(localized: "Deleting your Impo account leaves your App Store subscription active. To stop renewal, cancel it in your Apple Account settings.")
        case .google: String(localized: "Deleting your Impo account leaves your Google Play subscription active. To stop renewal, cancel it in Google Play on your Android device.")
        case .website: String(localized: "Deleting your Impo account also cancels your website subscription. You will not be charged again.")
        case .none: nil
        case .unknown: String(localized: "If you have an active subscription, cancel it with your billing provider before deleting your Impo account.")
        }
    }

    static func charging(_ plan: AccountPlan?) -> [PlanBillingProvider] {
        let own = PlanBillingProvider(plan)
        let named = ([own] + (PlanDuplicate.others(plan) ?? [])).reduce(into: [PlanBillingProvider]()) { list, next in
            if next != .unknown, !list.contains(next) { list.append(next) }
        }
        return named.isEmpty ? [own] : named
    }
}

struct DeleteAccountView: View {
    @Environment(AppModel.self) private var model
    @Environment(ListeningModel.self) private var listening
    @Environment(\.dismiss) private var dismiss
    @State private var challenge: AccountDeletionChallenge?
    @State private var confirmation = ""
    @State private var busy = false
    @State private var billingProviders: [PlanBillingProvider] = [.unknown]
    @State private var manageApple = false
    @State private var error: String?
    @State private var appleAuthorization = AppleDeletionAuthorization()
    @State private var appleUnavailable = false
    @State private var familyOwner = false

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: AppSpace.s5) {
                    ImpoIcon("trash-2", size: 26).foregroundStyle(InstantStyle.iconStrong)
                    Text(challenge == nil ? String(localized: "Delete your account?") : String(localized: "One final confirmation"))
                        .font(AppFont.scaled(27, weight: .medium)).tracking(-0.6).fixedSize(horizontal: false, vertical: true)
                        .accessibilityAddTraits(.isHeader).accessibilityIdentifier("account-deletion.heading")
                    Text("This permanently deletes your chats, tasks, triggers, Moments posts, memories and Rewinds, including audio waiting to upload on this iPhone. Your connected apps will be disconnected.")
                        .font(AppFont.body).foregroundStyle(InstantStyle.muted)
                    Text("You will be signed out immediately. Cloud cleanup normally finishes within 24 hours. This cannot be undone. Data in your connected apps stays in those apps.")
                        .font(AppFont.body).foregroundStyle(InstantStyle.muted)
                    let warnings = billingProviders.compactMap(\.deletionText)
                    if !warnings.isEmpty {
                        Text(warnings.joined(separator: "\n\n")).font(AppFont.body).foregroundStyle(InstantStyle.muted)
                            .fixedSize(horizontal: false, vertical: true)
                            .accessibilityIdentifier("account-deletion.subscription")
                        if billingProviders.contains(.apple) {
                            Button(billingProviders == [.apple] ? String(localized: "Manage subscription") : String(localized: "Manage App Store subscription")) { manageApple = true }
                                .buttonStyle(SecondaryButtonStyle()).disabled(busy)
                        }
                    }
                    if challenge != nil {
                        Text("Type DELETE to confirm.").font(AppFont.h3)
                        TextField("DELETE", text: $confirmation).textInputAutocapitalization(.characters).autocorrectionDisabled()
                            .font(AppFont.body).padding(.horizontal, AppSpace.s3).frame(minHeight: 44).fieldSurface()
                            .accessibilityIdentifier("account-deletion.confirmation")
                    }
                    if let error { Text(error).font(AppFont.bodySmall).foregroundStyle(InstantStyle.destructive).accessibilityIdentifier("account-deletion.error") }
                    if familyOwner {
                        Button("Open group info") { Task { await openOwnedGroup() } }
                            .buttonStyle(SecondaryButtonStyle()).disabled(busy).accessibilityIdentifier("account-deletion.family")
                    }
                    Button(action: { proceed() }) {
                        HStack(spacing: AppSpace.s2) { if busy { ProgressView().tint(challenge == nil ? InstantStyle.onForest : InstantStyle.onDestructive) }; Text(challenge == nil ? String(localized: "Continue") : String(localized: "Permanently delete account")) }
                    }.buttonStyle(PrimaryButtonStyle(role: challenge == nil ? nil : .destructive))
                        .disabled(busy || (challenge != nil && confirmation != "DELETE"))
                        .accessibilityIdentifier(challenge == nil ? "account-deletion.continue" : "account-deletion.delete")
                    if appleUnavailable {
                        Button("Delete without Apple reauthorization", role: .destructive) { proceed(skipApple: true) }
                            .buttonStyle(TextButtonStyle())
                            .disabled(busy || confirmation != "DELETE")
                        Text("You can remove Impo from Sign in with Apple in your Apple Account settings afterward.").font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
                    }
                    Button("Cancel") { dismiss() }.buttonStyle(TextButtonStyle()).disabled(busy)
                }
                .foregroundStyle(InstantStyle.ink)
                .padding(26)
                .background {
                    RoundedRectangle(cornerRadius: AppRadii.xxl, style: .continuous).fill(InstantStyle.paperElevated)
                        .shadow(color: InstantStyle.floatShadow, radius: 7, y: 4)
                }
                .overlay(RoundedRectangle(cornerRadius: AppRadii.xxl, style: .continuous).strokeBorder(InstantStyle.border, lineWidth: 1))
                .padding(.horizontal, AppLayout.pageInset).padding(.top, AppSpace.s8).padding(.bottom, AppSpace.s6)
            }.background(InstantStyle.paper).navigationTitle("Delete account").navigationBarTitleDisplayMode(.inline)
        }.interactiveDismissDisabled(busy)
            .manageSubscriptionsSheet(isPresented: $manageApple)
            .task(id: model.listeningAuthorizationID) { await refreshBillingProvider() }
            .onChange(of: manageApple) { wasOpen, isOpen in
                if wasOpen && !isOpen { Task { await refreshBillingProvider() } }
            }
    }

    private func openOwnedGroup() async {
        let scope = model.accountScope
        busy = true
        defer { busy = false }
        if model.ownedGroupID == nil { await model.family.refreshAccount(using: model) }
        guard model.accountScope == scope else { return }
        guard let owner = model.ownedGroupID else {
            if let failure = model.family.accountError { error = failure }
            return
        }
        model.switchContext(to: owner)
        model.openGroupPage(tab: .members)
        dismiss()
    }
    private func refreshBillingProvider() async {
        billingProviders = [.unknown]
        guard let session = ProStore.Session(model),
              let status = try? await ProStore.shared.refresh(session, model: model),
              model.listeningAuthorizationID == session.login, !Task.isCancelled else { return }
        billingProviders = PlanBillingProvider.charging(status.plan)
    }
    private func proceed(skipApple: Bool = false) {
        busy = true; error = nil
        Task { @MainActor in
            defer { busy = false }
            do {
                if let challenge {
                    var code: String?
                    if challenge.appleAuthorizationAvailable == true && !skipApple {
                        do { code = try await appleAuthorization.authorize() }
                        catch {
                            appleUnavailable = true
                            self.error = String(localized: "Apple authorization was not completed. Your Impo account has not been deleted. Try again, or continue without reauthorizing Apple.")
                            return
                        }
                    }
                    try await model.deleteAccount(challenge: challenge, confirmation: confirmation, appleAuthorizationCode: code, listening: listening)
                }
                else {
                    // Account deletion is an identity route: it always acts on the person.
                    guard let client = model.accountClient() else { throw CancellationError() }
                    challenge = try await client.prepareAccountDeletion()
                }
            } catch let failure as InstantAPIError {
                familyOwner = failure.code == "family_owner"
                error = familyOwner ? FamilyText.message(for: failure) : failure.message
                if failure.statusCode == 409 { challenge = nil; confirmation = "" }
            } catch { self.error = String(localized: "Couldn't confirm account deletion. Check your connection and try again.") }
        }
    }
}

struct AccountDeletionReceiptView: View {
    @Environment(AppModel.self) private var model
    @Environment(ListeningModel.self) private var listening
    @Environment(\.dismiss) private var dismiss
    let saved: AppModel.SavedDeletion
    @State private var refreshedStatus: String?
    private var status: String { refreshedStatus ?? saved.receipt.status }
    @State private var error: String?
    @State private var busy = false
    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: AppSpace.s5) {
                    Text(status == "deleted" ? String(localized: "Your account is deleted.") : String(localized: "Your account is closed.")).font(AppFont.h1).fixedSize(horizontal: false, vertical: true)
                    Text(status == "deleted" ? String(localized: "Your account and its cloud cleanup are complete.") : String(localized: "You have been signed out. Your account data is unavailable, and cloud cleanup is running. It normally finishes within 24 hours; you can check here for confirmation."))
                    if let message = model.deletionCleanupError { Text(message).foregroundStyle(InstantStyle.destructive) }
                    if saved.receipt.appleManualRevocationRequired == true {
                        Text("Apple authorization could not be removed automatically. Remove Impo in Settings → your name → Sign in with Apple. This does not delay deletion of your Impo account.").foregroundStyle(InstantStyle.muted)
                    }
                    if let error { Text(error).foregroundStyle(InstantStyle.destructive) }
                    Button(busy ? String(localized: "Checking…") : String(localized: "Check deletion status")) { Task { await refresh() } }.disabled(busy)
                        .buttonStyle(PrimaryButtonStyle())
                    Link("Privacy and retention details", destination: URL(string: "https://impo.ai/privacy/#delete")!)
                        .font(AppFont.ui.weight(.medium)).foregroundStyle(InstantStyle.forest).frame(minHeight: 44)
                }.font(AppFont.body).padding(.horizontal, AppLayout.pageInset).padding(.vertical, AppSpace.s6)
            }.background(InstantStyle.paper).navigationTitle("Account deletion").navigationBarTitleDisplayMode(.inline)
                .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
        }.task { await refresh() }
    }
    private func refresh() async {
        guard let token = saved.receipt.receiptToken else { return }
        busy = true; defer { busy = false }
        await model.finishLocalDeletion(saved, listening: listening)
        do {
            refreshedStatus = try await InstantClient(baseURL: saved.endpoint, bearerToken: token).accountDeletionStatus(saved.receipt.requestId).status
            error = nil
        } catch { self.error = String(localized: "Couldn't check the status. Your deletion request is still saved; try again when you are online.") }
    }
}

@MainActor private final class AppleDeletionAuthorization: NSObject, ASAuthorizationControllerDelegate, ASAuthorizationControllerPresentationContextProviding {
    private var continuation: CheckedContinuation<String, Error>?
    private var controller: ASAuthorizationController?
    func authorize() async throws -> String {
        try await withCheckedThrowingContinuation { continuation in
            self.continuation = continuation
            let request = ASAuthorizationAppleIDProvider().createRequest()
            let controller = ASAuthorizationController(authorizationRequests: [request])
            self.controller = controller; controller.delegate = self; controller.presentationContextProvider = self
            controller.performRequests()
        }
    }
    func presentationAnchor(for controller: ASAuthorizationController) -> ASPresentationAnchor {
        UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.flatMap(\.windows).first(where: \.isKeyWindow) ?? ASPresentationAnchor()
    }
    func authorizationController(controller: ASAuthorizationController, didCompleteWithAuthorization authorization: ASAuthorization) {
        defer { continuation = nil; self.controller = nil }
        guard let credential = authorization.credential as? ASAuthorizationAppleIDCredential,
              let data = credential.authorizationCode, let code = String(data: data, encoding: .utf8) else {
            continuation?.resume(throwing: CancellationError()); return
        }
        continuation?.resume(returning: code)
    }
    func authorizationController(controller: ASAuthorizationController, didCompleteWithError error: Error) {
        continuation?.resume(throwing: error); continuation = nil; self.controller = nil
    }
}
