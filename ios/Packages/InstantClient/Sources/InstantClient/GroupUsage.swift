import Foundation

/// What one more Boost would change for a Group (contracts/usage.md, version 8).
public struct BoostOutlook: Codable, Equatable, Sendable {
    public struct Works: Codable, Equatable, Sendable {
        public let power: Bool
        public let images: Bool
        public init(power: Bool, images: Bool) { self.power = power; self.images = images }
    }
    public struct Next: Codable, Equatable, Sendable {
        public let power: Bool
        public let images: Bool
        /// The used percent with one more Boost.
        public let percent: Int
        /// The weekly total with one more Boost, as a multiple of the total now.
        public let times: Double
        public init(power: Bool, images: Bool, percent: Int, times: Double) {
            self.power = power; self.images = images; self.percent = percent; self.times = times
        }
    }
    /// The Group's saved mode is Power.
    public let power: Bool
    public let now: Works
    public let next: Next
    /// How many more Boosts bring back what the Group misses.
    public let needed: Int

    public init(power: Bool, now: Works, next: Next, needed: Int) {
        self.power = power; self.now = now; self.next = next; self.needed = needed
    }
}

public struct SpentUsage: Codable, Equatable, Sendable {
    /// A lighter model replies; false when only images pause.
    public let lighterModel: Bool
    public let resetsAt: String
    public let action: String?
    public init(lighterModel: Bool, resetsAt: String, action: String? = nil) {
        self.lighterModel = lighterModel; self.resetsAt = resetsAt; self.action = action
    }

    public func applies(inGroup: Bool) -> Bool {
        inGroup ? action == nil || action == "boost" : action == "upgrade"
    }
}

/// The numbers a person confirmed a Boost on.
public struct ExpectedBoosts: Equatable, Sendable {
    public let boosts: Int
    public let resetsAt: String

    /// Nil from a server that does not take `expected`.
    public init?(_ usage: SpaceUsage) {
        guard usage.boostOutlook != nil, let boosts = usage.boosts else { return nil }
        self.boosts = boosts; resetsAt = usage.resetsAt
    }
}

/// What the first Boost gives a Group that is Not boosted.
public struct FirstBoost: Equatable, Sendable {
    public let times: Double
    /// The Group has already chosen Power; false when the owner or an admin can choose it.
    public let powerChosen: Bool
    public init(times: Double, powerChosen: Bool) { self.times = times; self.powerChosen = powerChosen }
}

/// The box on the Boost page (contracts/family.md, rule 10).
public enum BoostEffect: Equatable, Sendable {
    public enum Regained: String, Equatable, Sendable { case both, power, images }
    case first(FirstBoost)
    case available(Regained, left: Int)
    case soon(minutes: Int)
    case one(Regained, left: Int, first: FirstBoost?)
    case more(Regained, needed: Int, powerOnly: Bool)
}

/// The line under the usage bar of a Group.
public enum UsageWhy: String, Equatable, Sendable { case lighter, images, noRoom }

/// What the Boost page does after a POST that did not return 2xx.
public enum BoostAnswer: String, Equatable, Sendable { case placed, changed, error }

/// What a Group's usage draws (contracts/family.md, rules 8 to 10; cases in contracts/fixtures/group-usage.json).
public enum GroupUsageRules {
    public static let freshFor: TimeInterval = 5 * 60
    private static let hour: TimeInterval = 3600

    nonisolated(unsafe) private static let fractional: ISO8601DateFormatter = {
        let formatter = ISO8601DateFormatter(); formatter.formatOptions = [.withInternetDateTime, .withFractionalSeconds]; return formatter
    }()
    nonisolated(unsafe) private static let whole = ISO8601DateFormatter()
    /// The instant an ISO 8601 timestamp of the server names.
    public static func date(_ value: String) -> Date? { fractional.date(from: value) ?? whole.date(from: value) }

    private static func ahead(_ at: String, _ now: Date) -> Bool { date(at).map { $0 > now } ?? false }

    public static func lightMode(_ usage: SpaceUsage?, now: Date) -> Bool {
        guard let usage else { return false }
        return usage.percent >= 100 && ahead(usage.resetsAt, now)
    }

    /// The answer to the person's own question and the header disagree: read the usage once.
    public static func receiptCallsForRead(_ usage: SpaceUsage?, spent: SpentUsage?, now: Date) -> Bool {
        if spent != nil { return !lightMode(usage, now: now) }
        return usage?.boostOutlook != nil && lightMode(usage, now: now)
    }

    /// `shownFor` is the reset this device kept for the account and the Group.
    public static func noteDue(_ spent: SpentUsage?, shownFor: String?, now: Date) -> Bool {
        guard let spent, ahead(spent.resetsAt, now), let resets = date(spent.resetsAt) else { return false }
        guard let shown = shownFor.flatMap(date) else { return true }
        return shown < resets
    }

    /// `readAfter`: `usage` was read after the question was accepted.
    public static func noteShows(resetsAt: String, usage: SpaceUsage?, readAfter: Bool, now: Date) -> Bool {
        guard ahead(resetsAt, now) else { return false }
        guard readAfter, let usage else { return true }
        return usage.percent >= 100
    }

    /// `mine` is nil when the Boosts could not be read.
    public static func noteLinks(_ mine: MyBoosts?, resetsAt: String, now: Date) -> Bool {
        guard let mine, let resets = date(resetsAt) else { return false }
        return resets.timeIntervalSince(now) > hour && BoostOffer(mine) != .allInUse
    }

    public static func effect(_ usage: SpaceUsage?, now: Date) -> BoostEffect? {
        guard let usage, let outlook = usage.boostOutlook, let resets = date(usage.resetsAt), resets > now else { return nil }
        let first = usage.boosts == 0 && outlook.next.times > 1 ? FirstBoost(times: outlook.next.times, powerChosen: outlook.power) : nil
        let left = 100 - outlook.next.percent
        let power = outlook.power && !outlook.now.power && usage.isBoosted
        let images = !outlook.now.images
        guard power || images else {
            return first.map(BoostEffect.first) ?? .available(outlook.now.power ? .both : .images, left: left)
        }
        let wait = resets.timeIntervalSince(now)
        if wait <= hour { return .soon(minutes: max(1, Int((wait / 60).rounded(.up)))) }
        let what: BoostEffect.Regained = power && images ? .both : power ? .power : .images
        return outlook.needed <= 1
            ? .one(what, left: left, first: first)
            : .more(what, needed: outlook.needed, powerOnly: outlook.next.power && !outlook.next.images)
    }

    /// Boost this group is the page's main action unless a Boost would bring nothing back now.
    public static func boostIsMain(_ effect: BoostEffect?) -> Bool {
        switch effect {
        case .available, .soon: false
        default: true
        }
    }

    public static func why(_ usage: SpaceUsage, now: Date) -> UsageWhy? {
        guard ahead(usage.resetsAt, now) else { return nil }
        let outlook = usage.boostOutlook
        if usage.percent < 100 { return outlook.map { !$0.now.images } == true ? .noRoom : nil }
        return outlook.map { !($0.power && usage.isBoosted) } == true ? .images : .lighter
    }

    /// `status` 0 is no answer; `ownAfter` is nil when the second read failed.
    public static func answer(status: Int, code: String?, ownBefore: Int, ownAfter: Int?) -> BoostAnswer {
        let changed = status == 409 && code == "boost_changed"
        if changed || status == 0 || status >= 500, let ownAfter, ownAfter > ownBefore { return .placed }
        return changed ? .changed : .error
    }

    /// The same rule for a thrown error; anything that is not an answer of the server counts as none.
    public static func answer(_ error: any Error, ownBefore: Int, ownAfter: Int?) -> BoostAnswer {
        let refusal = error as? InstantAPIError
        var status = refusal?.statusCode ?? 0
        if case .unexpectedHTTPStatus(let code)? = error as? InstantClientError { status = code }
        return answer(status: status, code: refusal?.code, ownBefore: ownBefore, ownAfter: ownAfter)
    }
}
