import Foundation

/// User-visible feature names shared by Personal and Family surfaces (contracts/feature-names.md).
public enum FeatureNames {
    public static let photoRecap = String(localized: "Photo Recap", bundle: .module)
    /// The background feed: named Today until 2026-11-28 (contracts/moments.md). Feed, Brief and `today` stay code names.
    public static let moments = String(localized: "Moments", bundle: .module)
}
