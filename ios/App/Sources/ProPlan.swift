import StoreKit
import SwiftUI
import InstantClient

/// Why the paywall opened. It opens only when a Free user reaches for a Pro thing
/// (contracts/subscriptions.md, Restraint): never at launch, onboarding or on a schedule.
enum ProPaywallReason: String, Identifiable {
    case power, rewind, plan
    var id: String { rawValue }
    func displayedPlan(personal: AccountPlan?, space: AccountPlan?) -> AccountPlan? { self == .plan ? personal ?? space : space }
    var headline: String {
        switch self {
        case .power: "Power mode is part of Impo Pro"
        case .rewind: "Longer Rewinds are part of Impo Pro"
        case .plan: "Impo Pro"
        }
    }
}

/// The App Store side of Pro. The server decides the plan; this object only proves purchases to it.
@MainActor final class ProStore {
    static let shared = ProStore()
    static let productID = "ai.impo.pro.monthly"
    private var updates: Task<Void, Never>?

    /// Renewals, refunds and purchases made on another device arrive here while the app runs.
    func startObserving(model: AppModel) {
        guard updates == nil else { return }
        updates = Task { [weak model] in
            for await result in StoreKit.Transaction.updates {
                guard let model, case .verified(let transaction) = result, transaction.productID == Self.productID else { continue }
                await record(result, model: model)
            }
        }
    }

    /// A current StoreKit entitlement the server does not show yet (a reinstall, a new iPhone, a purchase that
    /// did not reach the server): post it once. Nothing happens when the account is already Pro.
    func syncEntitlements(model: AppModel) async {
        guard !model.isPro, model.liveClient() != nil else { return }
        for await result in StoreKit.Transaction.currentEntitlements {
            guard case .verified(let transaction) = result, transaction.productID == Self.productID, transaction.revocationDate == nil else { continue }
            await record(result, model: model)
            return
        }
    }

    /// Posts the signed transaction; only the server's answer changes the plan the app shows.
    func record(_ result: VerificationResult<StoreKit.Transaction>, model: AppModel) async {
        // A purchase binds to the person, never to the active Family.
        guard let client = model.accountClient(), case .verified(let transaction) = result else { return }
        do {
            let plan = try await client.submitAppleTransaction(result.jwsRepresentation)
            model.applyPlan(plan)
            model.planError = nil
            await transaction.finish()
        } catch let error as InstantAPIError {
            ListeningDiagnostics.shared.error("subscription.sync_failed", error, ["code": error.code])
            // The server names the account that holds this Apple ID's subscription, masked, and what to do (contracts/subscriptions.md).
            model.planError = error.code == "subscription_owned_elsewhere" ? error.message : "Couldn't confirm your purchase with Impo. It will be retried."
        } catch {
            ListeningDiagnostics.shared.error("subscription.sync_failed", error)
            model.planError = "Couldn't confirm your purchase with Impo. It will be retried."
        }
    }
}

/// The paywall and, for a Pro account, the plan status. Apple's subscription view carries price, period,
/// renewal terms, Restore Purchases and the policy links; the marketing content above it says what Pro adds.
struct ProPaywallView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let reason: ProPaywallReason
    var personalPlan: AccountPlan? = nil
    private var displayedPlan: AccountPlan? { reason.displayedPlan(personal: personalPlan, space: model.plan) }
    @Environment(\.openURL) private var openURL
    @State private var manage = false
    @State private var status: String?
    private static let privacyURL = URL(string: "https://impo.ai/privacy/")!
    private static let termsURL = URL(string: "https://impo.ai/terms/")!

    var body: some View {
        NavigationStack {
            Group {
                if displayedPlan?.isPro == true { proStatus } else { store }
            }
            .navigationTitle("Impo Pro").navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Close") { dismiss() }.accessibilityIdentifier("plan.close") } }
        }
        .accessibilityIdentifier("plan.paywall")
        .presentationDragIndicator(.visible)
        .presentationBackground(InstantStyle.paper)
        .manageSubscriptionsSheet(isPresented: $manage)
    }

    private var benefits: some View {
        VStack(alignment: .leading, spacing: AppSpace.s4) {
            ImpoBrandMark(size: 26).frame(width: 44, height: 44)
                .background(InstantStyle.accentMuted, in: RoundedRectangle(cornerRadius: AppRadii.md, style: .continuous))
            Text(reason.headline).font(AppFont.h2).foregroundStyle(InstantStyle.ink).fixedSize(horizontal: false, vertical: true)
            benefit("sparkles", "Power model", "More capable reasoning for every reply, task and Moments post.", highlighted: reason == .power)
            benefit("rewind", "Rewinds up to 8 hours", "Keep a whole morning or a long meeting in one Rewind.", highlighted: reason == .rewind)
            benefit("image", "Better images", "More detailed pictures when you ask Impo to draw or design something.", highlighted: false)
            Text("Free includes images, the Balanced model and 1-hour Rewinds. Your account's plan applies on every device.")
                .font(AppFont.meta).foregroundStyle(InstantStyle.muted)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(AppSpace.s5).paperSurface()
        .padding(.horizontal, AppSpace.s5).padding(.top, AppSpace.s4)
    }

    private func benefit(_ symbol: String, _ title: String, _ detail: String, highlighted: Bool) -> some View {
        HStack(alignment: .top, spacing: AppSpace.s3) {
            ImpoIcon(symbol, size: 19).foregroundStyle(highlighted ? InstantStyle.forest : InstantStyle.icon).frame(width: 36, height: 36)
                .background(highlighted ? InstantStyle.accentMuted : InstantStyle.secondary, in: RoundedRectangle(cornerRadius: AppRadii.md, style: .continuous))
            VStack(alignment: .leading, spacing: 3) {
                Text(title).font(AppFont.rowTitle.weight(highlighted ? .semibold : .medium))
                Text(detail).font(AppFont.meta).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
            }
        }
    }

    private var store: some View {
        SubscriptionStoreView(productIDs: [ProStore.productID]) {
            VStack(alignment: .leading, spacing: AppSpace.s3) {
                benefits
                if let status { Text(status).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted).padding(.horizontal, AppSpace.s5) }
                if let error = model.planError { Text(error).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted).padding(.horizontal, AppSpace.s5) }
            }.frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        }
        .storeButton(.hidden, for: .cancellation)
        .subscriptionStoreButtonLabel(.multiline)
        .storeButton(.visible, for: .restorePurchases)
        .storeButton(.visible, for: .policies)
        .subscriptionStorePolicyDestination(url: Self.termsURL, for: .termsOfService)
        .subscriptionStorePolicyDestination(url: Self.privacyURL, for: .privacyPolicy)
        .inAppPurchaseOptions { _ in
            // The account id travels with the purchase, so a store notification can find the account.
            if let token = model.accountId.flatMap(UUID.init(uuidString:)) { return [.appAccountToken(token)] }
            return []
        }
        .onInAppPurchaseCompletion { _, result in await completed(result) }
        .tint(InstantStyle.forest)
    }

    private func completed(_ result: Result<Product.PurchaseResult, any Error>) async {
        switch result {
        case .success(.success(let verification)):
            guard case .verified = verification else { status = "Apple couldn't verify this purchase. Try Restore Purchases."; return }
            status = "Confirming with Impo…"
            await ProStore.shared.record(verification, model: model)
            status = nil
            if model.isPro { dismiss() }
        case .success(.pending): status = "Waiting for approval. Pro starts as soon as the purchase completes."
        case .success(.userCancelled): status = nil
        case .success: status = nil
        case .failure(let error): status = error.localizedDescription
        }
    }

    private var planSummary: String {
        guard let plan = displayedPlan, plan.isPro else { return "Free · Pro adds Power mode, better images and Rewinds up to 8 hours" }
        guard let date = plan.expiresAt else { return "Impo Pro" }
        return "Impo Pro · \(plan.willRenew == false ? "Ends" : "Renews") \(date.formatted(date: .abbreviated, time: .omitted))"
    }

    private var proStatus: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: AppSpace.s5) {
                benefits
                VStack(alignment: .leading, spacing: AppSpace.s2) {
                    Text("You're on Impo Pro").font(AppFont.h3)
                    Text(planSummary).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
                    // The store environment is a tester detail: Debug mode only, never in front of App Review.
                    if model.debugMode, displayedPlan?.environment == "Sandbox" { Text(displayedPlan?.store == "stripe" ? "Test purchase (Stripe)" : displayedPlan?.store == "google" ? "Test purchase (Google Play)" : "Sandbox purchase (TestFlight)").font(AppFont.meta).foregroundStyle(InstantStyle.tertiary) }
                }.padding(.horizontal, AppSpace.s5)
                if displayedPlan?.store == "google" {
                    Text("Managed through Google Play. Your plan also works on iPhone.")
                        .font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted).padding(.horizontal, AppSpace.s5)
                }
                if displayedPlan?.store == "stripe" {
                    Text("Subscribed on the web. Manage your subscription in Settings at impo.ai.")
                        .font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted).padding(.horizontal, AppSpace.s5)
                } else {
                    Button("Manage subscription") {
                        if displayedPlan?.store == "google", let url = URL(string: "https://play.google.com/store/account/subscriptions?sku=ai.impo.pro.monthly&package=ai.impo.android") { openURL(url) }
                        else { manage = true }
                    }
                    .buttonStyle(SecondaryButtonStyle())
                    .padding(.horizontal, AppSpace.s5).accessibilityIdentifier("plan.manage")
                }
            }.padding(.bottom, AppSpace.s6)
        }
    }
}
