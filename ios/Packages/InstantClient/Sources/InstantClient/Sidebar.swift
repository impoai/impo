import Foundation

/// The one-line hints under the sidebar's Gadgets and Rewind rows, from what the app already knows
/// (contracts/family-everyday.md, The sidebar's pages).
public enum SidebarHints {
    /// "{n} online" when any gadget is online, else "{n} gadgets" ("1 gadget"), else "Set up a gadget"; nil until the
    /// list has loaded, so a slow list never reads as none.
    public static func gadgets(total: Int, online: Int, loaded: Bool) -> String? {
        guard loaded else { return nil }
        if online > 0 { return String(localized: "\(online) online", bundle: .module) }
        if total > 0 { return String(localized: "\(total) gadgets", bundle: .module) }
        return String(localized: "Set up a gadget", bundle: .module)
    }

    /// "Recording" or "Paused" while a Rewind runs, else "Record a conversation".
    public static func rewind(running: Bool, paused: Bool) -> String {
        if running { return paused ? String(localized: "Paused", bundle: .module) : String(localized: "Recording", bundle: .module) }
        return String(localized: "Record a conversation", bundle: .module)
    }
}

/// The control at the end of the sidebar's Rewind row (contracts/family-everyday.md, The sidebar's pages): it starts a
/// Rewind, stops the running one, or cancels the microphone setup of one that is starting.
public enum SidebarRewindControl: Equatable, Sendable {
    case start, stop, cancelSetup

    /// A Rewind that is starting (or resuming) can only be cancelled, whether or not one already runs.
    public init(starting: Bool, running: Bool) {
        self = starting ? .cancelSetup : running ? .stop : .start
    }

    public var title: String {
        switch self {
        case .start: String(localized: "Start", bundle: .module)
        case .stop: String(localized: "Stop", bundle: .module)
        case .cancelSetup: String(localized: "Cancel setup", bundle: .module)
        }
    }

    public var accessibilityLabel: String {
        switch self {
        case .start: String(localized: "Start Rewind", bundle: .module)
        case .stop: String(localized: "Stop Rewind", bundle: .module)
        case .cancelSetup: String(localized: "Cancel microphone setup", bundle: .module)
        }
    }
}

/// The sidebar's More row (contracts/family-everyday.md, The sidebar's pages): it carries what its page's rows mark.
public enum SidebarMore {
    /// A dot while Moments has new posts or a connection needs reconnecting; never a number.
    public static func dot(momentsNew: Bool, connectionsToReconnect: Int) -> Bool {
        momentsNew || connectionsToReconnect > 0
    }

    /// "More", then what the dot stands for: "More, New posts in Moments, 2 connections need reconnecting".
    public static func accessibilityLabel(momentsNew: Bool, connectionsToReconnect: Int) -> String {
        var parts = [String(localized: "More", bundle: .module)]
        if momentsNew { parts.append(String(localized: "New posts in \(String(describing: FeatureNames.moments))", bundle: .module)) }
        if connectionsToReconnect > 0 {
            parts.append(String(localized: "\(connectionsToReconnect) connections need reconnecting", bundle: .module))
        }
        return ListFormatter.localizedString(byJoining: parts)
    }
}

/// Which drags the sidebar takes (contracts/conversations.md, Sidebar, Swipes). A taken drag cancels the tap under the
/// finger, so one swipe never both moves the sidebar and opens a row. A touch that stays under the threshold is still
/// a tap, and a vertical drag is left to the list.
public enum SidebarSwipe: Equatable, Sendable {
    /// Rightward from the leading edge: opens the closed sidebar, and goes back from its More page.
    case fromEdge
    /// Leftward from anywhere on the open sidebar: closes it.
    case leftward

    public enum Decision: Equatable, Sendable { case wait, take, leave }

    /// How far from the leading edge an edge swipe may start, in points.
    public static let edge = 28.0
    /// The travel that decides a touch, in points: under it the touch is still a tap.
    public static let threshold = 10.0

    /// Decided once, when the touch has travelled `threshold` on either axis: taken when it is clearly horizontal and
    /// in this swipe's direction, else left to the page. A drag that starts outside the edge is left at once.
    public func decision(startX: Double, dx: Double, dy: Double) -> Decision {
        if self == .fromEdge, startX > Self.edge { return .leave }
        guard max(abs(dx), abs(dy)) >= Self.threshold else { return .wait }
        guard abs(dx) > abs(dy) * 1.3 else { return .leave }
        return (self == .fromEdge) == (dx > 0) ? .take : .leave
    }

    /// Where a released drag is expected to stop: a quarter second further at its speed.
    public static func predicted(translation: Double, velocity: Double) -> Double { translation + velocity * 0.25 }

    /// A released drag leaves the sidebar open when it is expected to stop past half of the sidebar's width.
    public static func settlesOpen(open: Bool, width: Double, translation: Double, velocity: Double) -> Bool {
        (open ? width : 0) + predicted(translation: translation, velocity: velocity) > width * 0.5
    }

    /// A released edge drag on the More page goes back past 110 points, or with a flick expected to pass 260.
    public static func goesBack(translation: Double, velocity: Double) -> Bool {
        translation > 110 || predicted(translation: translation, velocity: velocity) > 260
    }
}
