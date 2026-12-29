import StoreKit
import SwiftUI
import InstantClient

/// Why the paywall opened. It opens only when a Free user reaches for a Pro thing
/// (contracts/subscriptions.md, Restraint): never at launch, onboarding or on a schedule.
enum ProPaywallReason: String, Identifiable {
    case power, rewind, boost, plan
    var id: String { rawValue }
    static func offersApplePurchase(personal: AccountPlan?) -> Bool { personal?.tier == "free" }
    static func showsAppleStore(personal: AccountPlan?) -> Bool { personal?.isPro != true }
    var headline: String {
        switch self {
        case .power: String(localized: "Power mode is part of Impo Pro")
        case .rewind: String(localized: "Longer Rewinds are part of Impo Pro")
        case .boost: BoostText.proIncludes
        case .plan: String(localized: "Impo Pro")
        }
    }
}

enum PlanBillingProvider: Equatable {
    case apple, google, website, none, unknown

    init(_ plan: AccountPlan?) {
        guard let plan else { self = .unknown; return }
        if plan.tier == "free" { self = .none; return }
        switch plan.store {
        case "apple": self = .apple
        case "google": self = .google
        case "stripe": self = .website
        default: self = .unknown
        }
    }

    var planText: String? {
        switch self {
        case .apple: String(localized: "Billed through the App Store.")
        case .google: String(localized: "Billed through Google Play. Manage it in Google Play on your Android device.")
        case .website: String(localized: "Billed on the Impo website. Manage it on the web.")
        case .none: nil
        case .unknown: String(localized: "Your billing provider is unavailable.")
        }
    }

    func accessDate(_ plan: AccountPlan, locale: Locale) -> String? {
        guard let expiresAt = plan.expiresAt else { return nil }
        let date = expiresAt.formatted(Date.FormatStyle(date: .abbreviated, time: .omitted, locale: locale))
        if self == .website, plan.willRenew == true {
            return String(localized: "Renews on \(date)")
        }
        return String(localized: "Pro until \(date)")
    }
}

enum PlanDuplicate {
    static func others(_ plan: AccountPlan?) -> [PlanBillingProvider]? {
        guard let stores = plan?.otherStores else { return nil }
        let named: [PlanBillingProvider] = stores.compactMap {
            switch $0 {
            case "apple": .apple
            case "google": .google
            case "stripe": .website
            default: nil
            }
        }
        return [.apple, .google, .website].filter(named.contains)
    }

    static func place(_ provider: PlanBillingProvider) -> String? {
        switch provider {
        case .apple: String(localized: "the App Store")
        case .google: String(localized: "Google Play")
        case .website: String(localized: "the Impo website")
        case .none, .unknown: nil
        }
    }

    static func notice(_ plan: AccountPlan?, locale: Locale) -> String? {
        guard let others = others(plan) else { return nil }
        let places = others.compactMap(place)
        guard !places.isEmpty else {
            return String(localized: "You are paying for Impo Pro more than once. This account has more than one active subscription. Keep one and cancel the other where you bought it.")
        }
        let list = places.formatted(.list(type: .and).locale(locale))
        return String(localized: "You are paying for Impo Pro more than once. Another subscription is active on \(list). Keep one and cancel the other where you bought it.")
    }

    static func managesAppStore(_ plan: AccountPlan?) -> Bool {
        guard let plan, plan.isPro else { return false }
        return PlanBillingProvider(plan) == .apple || others(plan)?.contains(.apple) == true
    }
}

struct PlanDuplicateNotice: View {
    let text: String

    var body: some View {
        Text(text).font(AppFont.bodySmall).foregroundStyle(InstantStyle.ink).fixedSize(horizontal: false, vertical: true)
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(AppSpace.s3)
            .background(InstantStyle.attention.opacity(0.14), in: RoundedRectangle(cornerRadius: AppRadii.md, style: .continuous))
    }
}

/// The App Store side of Pro. The server decides the plan; this object only proves purchases to it.
@MainActor final class ProStore {
    static let shared = ProStore()
    static let productID = "ai.impo.pro.monthly"
    private var updates: Task<Void, Never>?

    struct Session {
        let login: String
        let client: InstantClient

        @MainActor init?(_ model: AppModel) {
            guard let login = model.listeningAuthorizationID, let client = model.accountClient() else { return nil }
            self.login = login
            self.client = client
        }

        @MainActor func check(_ model: AppModel) throws {
            try Task.checkCancellation()
            guard model.listeningAuthorizationID == login else { throw CancellationError() }
        }
    }

    struct Status {
        let plan: AccountPlan
        let accountToken: UUID?
    }

    enum BillingError: Error { case unavailable, unverified }

    func refresh(_ session: Session, model: AppModel) async throws -> Status {
        let (profile, plan, applied) = try await readProfile(session, model: model)
        guard let plan else { throw BillingError.unavailable }
        let token = profile.accountId.flatMap(UUID.init(uuidString:))
        if applied { return Status(plan: plan, accountToken: token) }
        guard let current = model.personalPlan, current.isPro else { throw BillingError.unavailable }
        return Status(plan: current, accountToken: token)
    }

    func readProfile(_ session: Session, model: AppModel) async throws -> (profile: AccountProfile, plan: AccountPlan?, applied: Bool) {
        try session.check(model)
        let ticket = model.personalPlanOrder.start()
        let voiceTicket = model.personalSpeechInputOrder.start()
        let profile = try await session.client.profile()
        try session.check(model)
        if model.personalSpeechInputOrder.accept(voiceTicket) {
            model.applyPersonalSpeechInput(profile.speechInput, login: session.login)
        }
        guard let plan = profile.plan, plan.tier == "free" || plan.isPro else { return (profile, nil, false) }
        guard model.personalPlanOrder.accept(ticket) else { return (profile, plan, false) }
        model.applyPersonalPlan(plan, login: session.login)
        return (profile, plan, true)
    }

    /// Renewals, refunds and purchases made on another device arrive here while the app runs.
    func startObserving(model: AppModel) {
        guard updates == nil else { return }
        updates = Task { [weak model] in
            for await result in StoreKit.Transaction.updates {
                guard let model, case .verified(let transaction) = result, transaction.productID == Self.productID,
                      let session = Session(model) else { continue }
                if let token = transaction.appAccountToken, let account = model.accountId.flatMap(UUID.init(uuidString:)),
                   token != account { continue }
                _ = await record(result, transaction: transaction, session: session, model: model)
            }
        }
    }

    func syncEntitlements(model: AppModel) async {
        guard let session = Session(model), model.personalPlan?.isPro != true else { return }
        _ = try? await currentEntitlement(session, model: model, confirmingFree: true)
    }

    func restore(_ session: Session, model: AppModel) async throws -> Bool? {
        try session.check(model)
        try await AppStore.sync()
        return try await currentEntitlement(session, model: model)
    }

    private func currentEntitlement(_ session: Session, model: AppModel, confirmingFree: Bool = false) async throws -> Bool? {
        try session.check(model)
        for await result in StoreKit.Transaction.currentEntitlements {
            try session.check(model)
            switch result {
            case .verified(let transaction) where transaction.productID == Self.productID && transaction.revocationDate == nil:
                if confirmingFree, try await refresh(session, model: model).plan.tier != "free" { return nil }
                return await record(result, transaction: transaction, session: session, model: model)?.isPro
            case .unverified(let transaction, _) where transaction.productID == Self.productID:
                throw BillingError.unverified
            default:
                continue
            }
        }
        return false
    }

    /// Posts the signed transaction; only the server's answer changes the plan the app shows.
    func record(_ result: VerificationResult<StoreKit.Transaction>, transaction: StoreKit.Transaction,
                session: Session, model: AppModel) async -> AccountPlan? {
        do {
            try session.check(model)
            let ticket = model.personalPlanOrder.start()
            let plan = try await session.client.submitAppleTransaction(result.jwsRepresentation)
            try session.check(model)
            if model.personalPlanOrder.confirm(ticket) {
                model.applyPersonalPlan(plan, login: session.login)
                model.setPersonalPlanError(nil, login: session.login)
            }
            await transaction.finish()
            return model.listeningAuthorizationID == session.login ? model.personalPlan : nil
        } catch is CancellationError {
            return nil
        } catch {
            guard model.listeningAuthorizationID == session.login else { return nil }
            let apiError = error as? InstantAPIError
            ListeningDiagnostics.shared.error("subscription.sync_failed", error, ["code": apiError?.code ?? "other"])
            let message = apiError?.code == "subscription_owned_elsewhere" ? apiError?.message
                : String(localized: "Couldn't confirm your purchase with Impo. It will be retried.")
            model.setPersonalPlanError(message, login: session.login)
            return nil
        }
    }
}

/// The paywall and, for a Pro account, the plan status. Apple's subscription view carries price, period,
/// renewal terms, Restore Purchases and the policy links; the marketing content above it says what Pro adds.
struct ProPaywallView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let reason: ProPaywallReason
    @Environment(\.locale) private var locale
    @State private var manage = false
    @State private var status: String?
    @State private var readFailed = false
    @State private var checkingPurchase = false
    @State private var restoring = false
    @State private var purchase: Purchase?
    private struct Purchase {
        let session: ProStore.Session
        let token: UUID
    }

    private var plan: AccountPlan? { model.personalPlan }
    private var showsAppleStore: Bool { ProPaywallReason.showsAppleStore(personal: plan) }
    private var purchaseInFlight: Bool {
        purchase != nil && purchase?.session.login == model.listeningAuthorizationID
    }
    private var busy: Bool { checkingPurchase || restoring || purchaseInFlight }

    private static let privacyURL = URL(string: "https://impo.ai/privacy/")!
    private static let termsURL = URL(string: "https://impo.ai/terms/")!

    var body: some View {
        NavigationStack {
            Group {
                if showsAppleStore || purchaseInFlight {
                    store
                } else if let plan, plan.isPro {
                    proStatus(plan)
                }
            }
            .navigationTitle("Impo Pro").navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Close") { dismiss() }.disabled(busy).accessibilityIdentifier("plan.close")
                }
            }
        }
        .accessibilityIdentifier("plan.paywall")
        .presentationDragIndicator(.visible)
        .presentationBackground(InstantStyle.paper)
        .interactiveDismissDisabled(busy)
        .manageSubscriptionsSheet(isPresented: $manage)
        .onChange(of: manage) { wasOpen, isOpen in
            if wasOpen && !isOpen { Task { await refresh() } }
        }
        .task(id: model.listeningAuthorizationID ?? "") {
            status = nil
            await refresh()
        }
    }

    private func refresh() async {
        readFailed = false
        guard let session = ProStore.Session(model) else { readFailed = true; return }
        do {
            _ = try await ProStore.shared.refresh(session, model: model)
        } catch is CancellationError {
        } catch {
            guard model.listeningAuthorizationID == session.login, !Task.isCancelled else { return }
            readFailed = true
        }
    }

    private var benefits: some View {
        VStack(alignment: .leading, spacing: AppSpace.s4) {
            ImpoBrandMark(size: 26).frame(width: 44, height: 44)
                .background(InstantStyle.accentMuted, in: RoundedRectangle(cornerRadius: AppRadii.md, style: .continuous))
            Text(reason.headline).font(AppFont.h2).foregroundStyle(InstantStyle.ink).fixedSize(horizontal: false, vertical: true)
            benefit("sparkles", String(localized: "Power model"), String(localized: "More capable reasoning for every reply, task and Moments post."), highlighted: reason == .power)
            benefit("rewind", String(localized: "Rewinds up to 8 hours"), String(localized: "Keep a whole morning or a long meeting in one Rewind."), highlighted: reason == .rewind)
            benefit("image", String(localized: "Better images"), String(localized: "More detailed pictures when you ask Impo to draw or design something."), highlighted: false)
            benefit("zap", BoostText.boostYourGroups, BoostText.benefitDetail, highlighted: reason == .boost)
            Text(String(localized: "Free includes images, Balanced mode and Rewinds up to 1 hour."))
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
                feedback
                Button(String(localized: "Restore Purchases")) { Task { await restore() } }
                    .buttonStyle(SecondaryButtonStyle())
                    .disabled(busy || model.listeningAuthorizationID == nil)
                    .padding(.horizontal, AppSpace.s5)
                    .accessibilityIdentifier("plan.restore")
            }.frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        }
        .subscriptionStoreControlStyle(CheckedSubscriptionControl(busy: busy || model.listeningAuthorizationID == nil) { option in
            Task { await buy(option) }
        })
        .storeButton(.hidden, for: .cancellation, .restorePurchases)
        .storeButton(.visible, for: .policies)
        .subscriptionStorePolicyDestination(url: Self.termsURL, for: .termsOfService)
        .subscriptionStorePolicyDestination(url: Self.privacyURL, for: .privacyPolicy)
        .inAppPurchaseOptions { _ in purchaseOptions() }
        .onInAppPurchaseCompletion { _, result in await completed(result) }
        .tint(InstantStyle.forest)
    }

    @ViewBuilder private var feedback: some View {
        if let status {
            Text(status).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted).padding(.horizontal, AppSpace.s5)
        } else if readFailed && plan == nil {
            Text("Couldn't check your plan.").font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted).padding(.horizontal, AppSpace.s5)
        }
        if let error = model.planError {
            Text(error).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted).padding(.horizontal, AppSpace.s5)
        }
    }

    private func buy(_ option: SubscriptionStoreControlStyleConfiguration.Option) async {
        guard !busy, purchase == nil, showsAppleStore, let session = ProStore.Session(model) else { return }
        checkingPurchase = true
        status = String(localized: "Checking your plan…")
        defer { checkingPurchase = false }
        let owner = model.activeOwnerID
        do {
            let latest = try await ProStore.shared.refresh(session, model: model)
            try session.check(model)
            status = nil
            guard ProPaywallReason.offersApplePurchase(personal: latest.plan),
                  model.personalPlan?.tier == "free", reason == .plan || model.activeOwnerID == owner else { return }
            guard let token = latest.accountToken else { throw ProStore.BillingError.unavailable }
            purchase = Purchase(session: session, token: token)
            option.subscribe()
        } catch is CancellationError {
            status = nil
        } catch {
            guard model.listeningAuthorizationID == session.login else { return }
            status = String(localized: "Couldn't check your plan.")
        }
    }

    private func purchaseOptions() -> Set<Product.PurchaseOption> {
        purchase.map { [.appAccountToken($0.token)] } ?? []
    }

    private func completed(_ result: Result<Product.PurchaseResult, any Error>) async {
        guard let started = purchase else { return }
        defer { purchase = nil }
        guard model.listeningAuthorizationID == started.session.login else { return }
        switch result {
        case .success(.success(let verification)):
            guard case .verified(let transaction) = verification else {
                status = String(localized: "Apple couldn't verify this purchase. Try Restore Purchases.")
                return
            }
            status = String(localized: "Confirming with Impo…")
            let recorded = await ProStore.shared.record(verification, transaction: transaction, session: started.session, model: model)
            guard model.listeningAuthorizationID == started.session.login else { return }
            status = nil
            if recorded?.isPro == true { dismiss() }
        case .success(.pending): status = String(localized: "Waiting for approval. Pro starts as soon as the purchase completes.")
        case .success: status = nil
        case .failure: status = String(localized: "The App Store couldn't complete the purchase. Try again.")
        }
    }

    private func restore() async {
        guard !busy, let session = ProStore.Session(model) else { return }
        restoring = true
        status = String(localized: "Checking your plan…")
        defer { restoring = false }
        do {
            let restored = try await ProStore.shared.restore(session, model: model)
            try session.check(model)
            switch restored {
            case true?: status = String(localized: "Impo Pro restored.")
            case false?:
                model.setPersonalPlanError(nil, login: session.login)
                status = String(localized: "No purchase to restore.")
            case nil: status = nil
            }
        } catch is CancellationError {
            status = nil
        } catch {
            guard model.listeningAuthorizationID == session.login else { return }
            status = String(localized: "Couldn't restore your purchases. Try again.")
        }
    }

    private func proStatus(_ plan: AccountPlan) -> some View {
        let provider = PlanBillingProvider(plan)
        return ScrollView {
            VStack(alignment: .leading, spacing: AppSpace.s4) {
                benefits
                VStack(alignment: .leading, spacing: AppSpace.s3) {
                    Text(String(localized: "You're on Impo Pro")).font(AppFont.h3).foregroundStyle(InstantStyle.ink)
                    if let date = provider.accessDate(plan, locale: locale) { Text(date) }
                    if let text = provider.planText { Text(text) }
                    if let notice = PlanDuplicate.notice(plan, locale: locale) {
                        PlanDuplicateNotice(text: notice).accessibilityIdentifier("plan.duplicate")
                    }
                    if model.debugMode, plan.environment == "Sandbox" {
                        Text(provider == .website ? String(localized: "Test purchase (Stripe)")
                             : provider == .google ? String(localized: "Test purchase (Google Play)")
                             : String(localized: "Sandbox purchase"))
                            .font(AppFont.meta).foregroundStyle(InstantStyle.tertiary)
                    }
                    if PlanDuplicate.managesAppStore(plan) {
                        Button(provider == .apple ? String(localized: "Manage subscription") : String(localized: "Manage App Store subscription")) { manage = true }
                            .buttonStyle(SecondaryButtonStyle())
                            .accessibilityIdentifier("plan.manage")
                    }
                    Text(String(localized: "To change how you pay, turn off renewal where you subscribed. You keep Pro until the paid period ends. Then you can subscribe again here."))
                }
                .font(AppFont.bodySmall)
                .foregroundStyle(InstantStyle.muted)
                .padding(.horizontal, AppSpace.s5)
                feedback
            }.padding(.bottom, AppSpace.s6)
        }
    }
}

private struct CheckedSubscriptionControl: SubscriptionStoreControlStyle {
    let busy: Bool
    let buy: (Configuration.Option) -> Void

    func makeBody(configuration: Configuration) -> some View {
        ForEach(configuration.options) { option in
            VStack(spacing: AppSpace.s2) {
                Button {
                    buy(option)
                } label: {
                    Text(String(localized: "Subscribe for \(option.displayPrice) per month"))
                }
                .buttonStyle(PrimaryButtonStyle())
                .disabled(busy)
                .accessibilityIdentifier("plan.subscribe")
                Text(String(localized: "Renews monthly until canceled.")).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
            }
        }
    }
}
