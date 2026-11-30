#if targetEnvironment(macCatalyst)
import Foundation

@MainActor final class MobileTelemetry {
    static let shared = MobileTelemetry()
    static func preparePerformance() {}
    func start() {}
    func setUsageEnabled(_ enabled: Bool) {}
    func finishStartup() {}
    var optionalUpdatePromptEnabled: Bool { true }
}
#else
import Foundation
import FirebaseCore
import FirebasePerformance
import FirebaseRemoteConfig

@MainActor final class MobileTelemetry {
    static let shared = MobileTelemetry()
    static let updatePromptKey = "impo_optional_update_prompt_enabled"
    private var startup: Trace?
    private var started = false
    private var config: RemoteConfig?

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
        let config = RemoteConfig.remoteConfig()
        let settings = RemoteConfigSettings()
        settings.minimumFetchInterval = 43_200
        settings.fetchTimeout = 5
        config.configSettings = settings
        config.setDefaults([Self.updatePromptKey: true as NSNumber])
        self.config = config
        config.fetchAndActivate(completionHandler: nil)
    }

    var optionalUpdatePromptEnabled: Bool {
        guard let value = config?.configValue(forKey: Self.updatePromptKey), value.source == .remote else { return true }
        switch value.stringValue.lowercased() {
        case "false", "0": return false
        default: return true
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
