import SwiftUI
import InstantClient
import AuthenticationServices

struct DeleteAccountView: View {
    @Environment(AppModel.self) private var model
    @Environment(ListeningModel.self) private var listening
    @Environment(\.dismiss) private var dismiss
    @State private var challenge: AccountDeletionChallenge?
    @State private var confirmation = ""
    @State private var busy = false
    @State private var error: String?
    @State private var appleAuthorization = AppleDeletionAuthorization()
    @State private var appleUnavailable = false
    /// The Family owner must dissolve the Family first (contracts/family.md, Account deletion).
    @State private var familyOwner = false

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: AppSpace.s5) {
                    ImpoIcon("trash-2", size: 26).foregroundStyle(InstantStyle.iconStrong)
                    Text(challenge == nil ? "Delete your account?" : "One final confirmation")
                        .font(AppFont.scaled(27, weight: .medium)).tracking(-0.6).fixedSize(horizontal: false, vertical: true)
                        .accessibilityAddTraits(.isHeader).accessibilityIdentifier("account-deletion.heading")
                    Text("This permanently deletes your conversations, triggers, Moments posts, memories and Rewinds, including audio waiting to upload on this iPhone. Your connected apps will be disconnected.")
                        .font(AppFont.body).foregroundStyle(InstantStyle.muted)
                    Text("You will be signed out immediately. Cloud cleanup normally finishes within 24 hours. This cannot be undone. Data in your connected apps stays in those apps.")
                        .font(AppFont.body).foregroundStyle(InstantStyle.muted)
                    // App Store account-deletion guidance: billing continues through Apple until the user cancels.
                    Text("Deleting your account does not cancel an Impo Pro subscription. Apple keeps billing it until you cancel it in [Manage subscriptions](https://apps.apple.com/account/subscriptions).")
                        .font(AppFont.body).foregroundStyle(InstantStyle.muted).tint(InstantStyle.ink)
                        .fixedSize(horizontal: false, vertical: true)
                        .accessibilityIdentifier("account-deletion.subscription")
                    if challenge != nil {
                        Text("Type DELETE to confirm.").font(AppFont.h3)
                        TextField("DELETE", text: $confirmation).textInputAutocapitalization(.characters).autocorrectionDisabled()
                            .font(AppFont.body).padding(.horizontal, AppSpace.s3).frame(minHeight: 44).fieldSurface()
                            .accessibilityIdentifier("account-deletion.confirmation")
                    }
                    if let error { Text(error).font(AppFont.bodySmall).foregroundStyle(InstantStyle.destructive).accessibilityIdentifier("account-deletion.error") }
                    if familyOwner {
                        Button("Open Group settings") { dismiss(); model.openFamily = true }
                            .buttonStyle(SecondaryButtonStyle()).accessibilityIdentifier("account-deletion.family")
                    }
                    Button(action: { proceed() }) {
                        HStack(spacing: AppSpace.s2) { if busy { ProgressView().tint(challenge == nil ? InstantStyle.onForest : InstantStyle.onDestructive) }; Text(challenge == nil ? "Continue" : "Permanently delete account") }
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
                            self.error = "Apple authorization was not completed. Your Impo account has not been deleted. Try again, or continue without reauthorizing Apple."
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
            } catch { self.error = "Couldn't confirm account deletion. Check your connection and try again." }
        }
    }
}

struct AccountDeletionReceiptView: View {
    @Environment(AppModel.self) private var model
    @Environment(ListeningModel.self) private var listening
    @Environment(\.dismiss) private var dismiss
    @State private var status = "deleting"
    @State private var error: String?
    @State private var busy = false
    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: AppSpace.s5) {
                    Text(status == "deleted" ? "Your account is deleted." : "Your account is closed.").font(AppFont.h1).fixedSize(horizontal: false, vertical: true)
                    Text(status == "deleted" ? "Your account and its cloud cleanup are complete." : "You have been signed out. Your account data is unavailable, and cloud cleanup is running. It normally finishes within 24 hours; you can check here for confirmation.")
                    if let message = model.deletionCleanupError { Text(message).foregroundStyle(InstantStyle.destructive) }
                    if model.savedDeletion?.receipt.appleManualRevocationRequired == true {
                        Text("Apple authorization could not be removed automatically. Remove Impo in Settings → your name → Sign in with Apple. This does not delay deletion of your Impo account.").foregroundStyle(InstantStyle.muted)
                    }
                    if let error { Text(error).foregroundStyle(InstantStyle.destructive) }
                    Button(busy ? "Checking…" : "Check deletion status") { Task { await refresh() } }.disabled(busy)
                        .buttonStyle(PrimaryButtonStyle())
                    Link("Privacy and retention details", destination: URL(string: "https://impo.ai/privacy/#delete")!)
                        .font(AppFont.ui.weight(.medium)).foregroundStyle(InstantStyle.forest).frame(minHeight: 44)
                }.font(AppFont.body).padding(.horizontal, AppLayout.pageInset).padding(.vertical, AppSpace.s6)
            }.background(InstantStyle.paper).navigationTitle("Account deletion").navigationBarTitleDisplayMode(.inline)
                .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
        }.task { await refresh() }
    }
    private func refresh() async {
        guard let saved = model.savedDeletion, let token = saved.receipt.receiptToken else { return }
        busy = true; defer { busy = false }
        await model.finishLocalDeletion(listening: listening)
        do {
            status = try await InstantClient(baseURL: saved.endpoint, bearerToken: token).accountDeletionStatus(saved.receipt.requestId).status
            error = nil
        } catch { self.error = "Couldn't check the status. Your deletion request is still saved; try again when you are online." }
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
