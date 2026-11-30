import UIKit

/// One-line haptics for key interactions, in the same tiers as Rebyte iOS.
@MainActor enum Haptics {
    /// Light tick: selection-weight interactions (drawer, tabs, toggles, copy).
    static func tap() { UIImpactFeedbackGenerator(style: .light).impactOccurred() }

    /// Medium thump: commit actions (send, stop, delete).
    static func action() { UIImpactFeedbackGenerator(style: .medium).impactOccurred() }

    /// Light arrival tick: the first text of a reply has rendered.
    static func responseStarted() { UIImpactFeedbackGenerator(style: .light).impactOccurred(intensity: 0.7) }

    /// System success: a completed flow (saved, uploaded, paired).
    static func success() { UINotificationFeedbackGenerator().notificationOccurred(.success) }

    /// System error: a reply or conversation run that failed.
    static func failure() { UINotificationFeedbackGenerator().notificationOccurred(.error) }

    /// A reply or conversation run ended while Impo is open: success, or error when it failed.
    static func finished(failed: Bool) { failed ? failure() : success() }
}
