import Foundation

/// The open space's weekly usage (contracts/usage.md): the whole percent used and when the week resets.
public struct SpaceUsage: Codable, Equatable, Sendable {
    public struct Breakdown: Codable, Equatable, Sendable {
        public let personalPercent: Int
        public let groupsPercent: Int
    }
    /// 0 to 100; 0 only when nothing was used this week.
    public let percent: Int
    /// ISO 8601 timestamp of the next reset.
    public let resetsAt: String
    public let scope: String?
    public let breakdown: Breakdown?
    public var isGroupUsage: Bool { scope == "group" }
    public var usesLighterModel: Bool { percent >= 100 }

    public init(percent: Int, resetsAt: String, scope: String? = nil, breakdown: Breakdown? = nil) {
        self.percent = percent
        self.resetsAt = resetsAt
        self.scope = scope
        self.breakdown = breakdown
    }
}
