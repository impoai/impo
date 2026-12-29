#if targetEnvironment(macCatalyst)
import Foundation

@MainActor final class MobileTelemetry {
    static let shared = MobileTelemetry()
    static func preparePerformance() {}
    func start() {}
    func setUsageEnabled(_ enabled: Bool) {}
    func finishStartup() {}
}
#else
import Foundation
import FirebaseCore
import FirebasePerformance

@MainActor final class MobileTelemetry {
    static let shared = MobileTelemetry()
    private var startup: Trace?
    private var started = false

    static func preparePerformance() {
        Performance.sharedInstance().isInstrumentationEnabled = false
        Performance.sharedInstance().isDataCollectionEnabled = UserDefaults.standard.bool(forKey: UsageAnalytics.preferenceKey)
    }

    func start() {
        guard !started, FirebaseApp.app() != nil else { return }
        started = true
        if UserDefaults.standard.bool(forKey: UsageAnalytics.preferenceKey) {
            startup = Performance.startTrace(name: "impo_app_start")
        }
    }

    func setUsageEnabled(_ enabled: Bool) {
        guard FirebaseApp.app() != nil else { return }
        Performance.sharedInstance().isInstrumentationEnabled = false
        Performance.sharedInstance().isDataCollectionEnabled = enabled
        if !enabled { finishStartup() }
    }

    func finishStartup() {
        startup?.stop()
        startup = nil
    }
}
#endif
