import Foundation

/// The account's plan (contracts/subscriptions.md). The server is the only judge of it.
public struct AccountPlan: Decodable, Equatable, Sendable {
    public let tier: String
    public let since: Date?
    public let expiresAt: Date?
    public let willRenew: Bool?
    public let store: String?
    public let environment: String?

    public var isPro: Bool { tier == "pro" }

    public init(tier: String, since: Date? = nil, expiresAt: Date? = nil, willRenew: Bool? = nil, store: String? = nil, environment: String? = nil) {
        self.tier = tier; self.since = since; self.expiresAt = expiresAt; self.willRenew = willRenew; self.store = store; self.environment = environment
    }

    private enum CodingKeys: String, CodingKey { case tier, since, expiresAt, willRenew, store, environment }
    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        tier = try c.decode(String.self, forKey: .tier)
        since = try c.decodeIfPresent(String.self, forKey: .since).flatMap(AccountPlan.date)
        expiresAt = try c.decodeIfPresent(String.self, forKey: .expiresAt).flatMap(AccountPlan.date)
        willRenew = try c.decodeIfPresent(Bool.self, forKey: .willRenew)
        store = try c.decodeIfPresent(String.self, forKey: .store)
        environment = try c.decodeIfPresent(String.self, forKey: .environment)
    }
}

extension AccountPlan {
    /// Server timestamps are ISO 8601 with or without fractional seconds.
    static func date(_ value: String) -> Date? {
        let fractional = ISO8601DateFormatter(); fractional.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        return fractional.date(from: value) ?? ISO8601DateFormatter().date(from: value)
    }
}

/// Account-level app profile. `onboarded` lets a returning account skip onboarding on any device.
/// `mode` is the effective mode and `plan` the plan behind it; both absent from older servers.
public struct AccountProfile: Decodable, Equatable, Sendable {
    public let accountId: String?
    public let mode: String?
    public let plan: AccountPlan?
    public let onboarded: Bool
    public let displayName: String?
    public let assistantName: String?
    public let avatarIndex: Int?

    public init(onboarded: Bool, displayName: String? = nil, assistantName: String? = nil, avatarIndex: Int? = nil, mode: String? = nil, plan: AccountPlan? = nil, accountId: String? = nil) {
        self.accountId = accountId
        self.mode = mode
        self.plan = plan
        self.onboarded = onboarded
        self.displayName = displayName
        self.assistantName = assistantName
        self.avatarIndex = avatarIndex
    }
}

/// `POST /subscription/apple` answers with the plan the signed transaction grants.
public struct PlanResponse: Decodable, Equatable, Sendable {
    public let plan: AccountPlan
}
