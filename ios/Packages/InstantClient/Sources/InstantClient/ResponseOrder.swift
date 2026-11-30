import Foundation

/// Orders the answers of overlapping requests for one piece of state, so an answer that was read
/// before a newer answer or before this device's own write landed never replaces what is shown.
/// Each request takes a ticket when it starts; tickets only grow.
public struct ResponseOrder: Equatable, Sendable {
    /// The last ticket handed out.
    public private(set) var issued = 0
    /// Answers of requests started at or before this ticket are stale.
    public private(set) var applied = 0
    /// The newest write whose answer was applied.
    public private(set) var written = 0

    public init() {}

    /// A request starts now: its ticket.
    public mutating func start() -> Int { issued += 1; return issued }

    /// A read answered. True when it started after every applied answer and every confirmed write;
    /// it then becomes the newest applied answer.
    public mutating func accept(_ ticket: Int) -> Bool {
        guard ticket > applied else { return false }
        applied = ticket
        return true
    }

    /// A write answered. True unless a write that started later was already confirmed. Either way,
    /// every request started before now is stale: its answer was read before this write landed.
    public mutating func confirm(_ ticket: Int) -> Bool {
        defer { fence() }
        guard ticket > written else { return false }
        written = ticket
        return true
    }

    /// A write without an answer to apply was confirmed: every request started before now is stale.
    public mutating func fence() { applied = max(applied, issued) }
}
