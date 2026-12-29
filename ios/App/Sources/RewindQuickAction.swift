import Observation
import UIKit

enum RewindQuickAction: String {
    case start = "ai.impo.rewind.start"
    case stop = "ai.impo.rewind.stop"

    static let length: TimeInterval = 3600
    static let freshness: TimeInterval = 60

    static func items(recording: Bool, available: Bool) -> [UIApplicationShortcutItem] {
        guard available else { return [] }
        let action: RewindQuickAction = recording ? .stop : .start
        return [UIApplicationShortcutItem(type: action.rawValue, localizedTitle: action.title, localizedSubtitle: nil,
                                          icon: UIApplicationShortcutIcon(templateImageName: action.icon), userInfo: nil)]
    }

    var title: String { self == .start ? String(localized: "Rewind for 1 hour") : String(localized: "Stop Rewind") }
    var icon: String { self == .start ? "ImpoIcon-history" : "ImpoIcon-square" }
}

@MainActor @Observable
final class RewindQuickActionInbox {
    static let shared = RewindQuickActionInbox()
    private(set) var pending: (action: RewindQuickAction, at: Date)?
    var pendingType: String? { pending?.action.rawValue }

    @discardableResult func receive(_ item: UIApplicationShortcutItem, at now: Date = Date()) -> Bool {
        guard let action = RewindQuickAction(rawValue: item.type) else { return false }
        pending = (action, now)
        return true
    }

    func take(now: Date = Date()) -> RewindQuickAction? {
        defer { pending = nil }
        guard let pending, now.timeIntervalSince(pending.at) < RewindQuickAction.freshness else { return nil }
        return pending.action
    }
}

@MainActor
final class RewindQuickActionSceneDelegate: NSObject, UIWindowSceneDelegate {
    func scene(_ scene: UIScene, willConnectTo session: UISceneSession, options connectionOptions: UIScene.ConnectionOptions) {
        if let item = connectionOptions.shortcutItem { RewindQuickActionInbox.shared.receive(item) }
    }

    func windowScene(_ windowScene: UIWindowScene, performActionFor shortcutItem: UIApplicationShortcutItem,
                     completionHandler: @escaping (Bool) -> Void) {
        completionHandler(RewindQuickActionInbox.shared.receive(shortcutItem))
    }
}
