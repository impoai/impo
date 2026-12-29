import Foundation

public enum InterfaceLanguage {
    public static var current: String { match(Bundle.main.preferredLocalizations) }

    public static func match(_ preferredLanguages: [String]) -> String {
        preferredLanguages.lazy.compactMap(AccountLanguages.match).first ?? AccountLanguages.fallback
    }

    public static let header = "Accept-Language"
}
