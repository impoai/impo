import Foundation

/// The one-line hints under the sidebar's Gadgets and Rewind rows, from what the app already knows
/// (contracts/family-everyday.md, The sidebar's pages).
public enum SidebarHints {
    /// "{n} online" when any gadget is online, else "{n} gadgets" ("1 gadget"), else "Set up a gadget"; nil until the
    /// list has loaded, so a slow list never reads as none.
    public static func gadgets(total: Int, online: Int, loaded: Bool) -> String? {
        guard loaded else { return nil }
        if online > 0 { return "\(online) online" }
        if total > 0 { return total == 1 ? "1 gadget" : "\(total) gadgets" }
        return "Set up a gadget"
    }

    /// "Recording" or "Paused" while a Rewind runs, else "{n} waiting to upload" while recordings wait on this
    /// iPhone, else "Record a conversation".
    public static func rewind(running: Bool, paused: Bool, waiting: Int) -> String {
        if running { return paused ? "Paused" : "Recording" }
        if waiting > 0 { return "\(waiting) waiting to upload" }
        return "Record a conversation"
    }
}

/// The note under Gadgets and Rewind after they left Personal's dock (contracts/family-everyday.md, The sidebar's
/// pages). It is kept per device, not per account, so signing out does not bring it back, and a Family never shows
/// it: a Family's dock never had them.
public enum SidebarMoveNote {
    public static let text = "Gadgets and Rewind moved here from the dock."
    public static let key = "impo.sidebar.dockMoveNote.dismissed"

    public static func shows(inFamily: Bool, dismissed: Bool) -> Bool { !inFamily && !dismissed }

    public static func isDismissed(_ defaults: UserDefaults = .standard) -> Bool { defaults.bool(forKey: key) }

    /// Closing the note, or opening Gadgets or Rewind from the sidebar in Personal.
    public static func dismiss(_ defaults: UserDefaults = .standard) { defaults.set(true, forKey: key) }
}
