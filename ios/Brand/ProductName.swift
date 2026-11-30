import Foundation

/// The product name in the device's language: 应诺 in Simplified Chinese, 應諾 in Traditional Chinese, Impo
/// otherwise. It is the name under the app icon (`CFBundleDisplayName`, localized by the bundle's
/// `zh-Hans.lproj`/`zh-Hant.lproj` `InfoPlist.strings`), so the app and the home screen never disagree.
/// Wherever the name stands alone (wordmark, sidebar, version line), it is this; English sentences keep "Impo".
enum ProductName {
    static let current: String = Bundle.main.object(forInfoDictionaryKey: "CFBundleDisplayName") as? String ?? "Impo"

    /// The Latin wordmark is set tight; Chinese characters keep their natural spacing.
    static func wordmarkTracking(size: CGFloat) -> CGFloat { isLatin(current) ? -0.065 * size : 0 }

    static func isLatin(_ name: String) -> Bool { name.unicodeScalars.allSatisfy(\.isASCII) }
}
