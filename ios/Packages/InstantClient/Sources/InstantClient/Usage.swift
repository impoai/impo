import Foundation

/// The requested space's weekly usage (contracts/usage.md, version 8): Personal without `Impo-Owner`, a Group with it.
public struct SpaceUsage: Codable, Equatable, Sendable {
    /// 0 to 100; 0 only when nothing was used this week.
    public let percent: Int
    /// ISO 8601 timestamp of the next reset.
    public let resetsAt: String
    /// A Group's Boosts that count now, the number `percent` was computed with; nil in Personal.
    public let boosts: Int?
    /// What one more Boost would change; nil in Personal and from a server before version 8.
    public let boostOutlook: BoostOutlook?
    public var usesLighterModel: Bool { percent >= 100 }
    public var isBoosted: Bool { (boosts ?? 0) > 0 }

    public init(percent: Int, resetsAt: String, boosts: Int? = nil, boostOutlook: BoostOutlook? = nil) {
        self.percent = percent
        self.resetsAt = resetsAt
        self.boosts = boosts
        self.boostOutlook = boostOutlook
    }

    private enum CodingKeys: String, CodingKey { case percent, resetsAt, boosts, boostOutlook }
    public init(from decoder: any Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        percent = try c.decode(Int.self, forKey: .percent)
        resetsAt = try c.decode(String.self, forKey: .resetsAt)
        boosts = try c.decodeIfPresent(Int.self, forKey: .boosts)
        boostOutlook = (try? c.decodeIfPresent(BoostOutlook.self, forKey: .boostOutlook)) ?? nil
    }
}
