import FirebaseCore
import FirebaseAnalytics
import Observation

/// Device-local, optional measurement. Never pass user content or account identifiers.
@MainActor @Observable final class UsageAnalytics {
    static let shared = UsageAnalytics()
    static let preferenceKey = "impo.analytics.enabled"
    private(set) var enabled = UserDefaults.standard.bool(forKey: preferenceKey)
    private var current: Screen?
    private var last: Screen?

    enum Screen: String {
        case mainChat = "main_chat", today, gadgets, rewind, map, agent, settings, conversation, triggers, browser
    }

    func start() {
        guard FirebaseApp.app() != nil else { return }
        applyConsent()
    }

    func setEnabled(_ value: Bool) {
        enabled = value
        UserDefaults.standard.set(value, forKey: Self.preferenceKey)
        guard FirebaseApp.app() != nil else { return }
        applyConsent()
        if !value { Analytics.resetAnalyticsData(); last = nil }
        else { recordCurrentScreen() }
    }

    private func applyConsent() {
        Analytics.setConsent([.analyticsStorage: enabled ? .granted : .denied,
                              .adStorage: .denied, .adUserData: .denied, .adPersonalization: .denied])
        Analytics.setAnalyticsCollectionEnabled(enabled)
        MobileTelemetry.shared.setUsageEnabled(enabled)
    }

    func screen(_ screen: Screen?) {
        current = screen
        if screen == nil { last = nil }
        recordCurrentScreen()
    }

    private func recordCurrentScreen() {
        guard enabled, FirebaseApp.app() != nil, let current, current != last else { return }
        Analytics.logEvent(AnalyticsEventScreenView, parameters: [
            AnalyticsParameterScreenName: current.rawValue,
            AnalyticsParameterScreenClass: "Impo",
        ])
        last = current
    }
}
