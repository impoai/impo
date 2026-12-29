#if targetEnvironment(macCatalyst)
import Foundation
import Sentry

/// Crash and error reports through Sentry. Only Release builds carry a DSN (`Config.xcconfig`),
/// so Debug, Simulator and test builds never start the SDK. Reports identify the account by
/// its internal id only: no email, name or IP address, no tracing, profiling, replay or screenshots.
enum CrashReporting {
    struct Configuration: Equatable {
        let dsn: String
        let release: String
        let environment = "production"

        /// Nil when the build has no DSN, which keeps Sentry off.
        init?(info: [String: Any]) {
            guard let dsn = (info["ImpoSentryDSN"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines),
                  !dsn.isEmpty, !dsn.contains("$(") else { return nil }
            self.dsn = dsn
            let version = info["CFBundleShortVersionString"] as? String ?? "0"
            let build = info["CFBundleVersion"] as? String ?? "0"
            release = "impo-ios@\(version)+\(build)"
        }
    }

    /// Call first at launch, before other work can crash.
    static func start(info: [String: Any] = Bundle.main.infoDictionary ?? [:]) {
        guard !SentrySDK.isEnabled, let configuration = Configuration(info: info) else { return }
        SentrySDK.start { options in
            options.dsn = configuration.dsn
            options.releaseName = configuration.release
            options.environment = configuration.environment
            options.sendDefaultPii = false
            // Errors and crashes only.
            options.tracesSampleRate = nil
            options.enableAutoPerformanceTracing = false
            options.enableNetworkTracking = false
            options.sessionReplay.sessionSampleRate = 0
            options.sessionReplay.onErrorSampleRate = 0
            options.attachScreenshot = false
            options.attachViewHierarchy = false
            // Usage sessions are analytics, which Impo keeps opt-in.
            options.enableAutoSessionTracking = false
            // Request URLs can carry signed upload addresses; keep them out of reports.
            options.enableNetworkBreadcrumbs = false
            options.enableCaptureFailedRequests = false
            options.enableAppHangTracking = true
            options.enableWatchdogTerminationTracking = true
            options.beforeBreadcrumb = { redact($0) }
            options.beforeSend = { redact($0) }
        }
    }

    static let redacted = "[redacted]"

    /// Error text can carry user content, so none of it leaves the device. A report keeps the
    /// exception type, mechanism kind and stack frames, the breadcrumb trail without console
    /// or log entries, and only the account id as its user.
    static func redact(_ event: Event) -> Event {
        for exception in event.exceptions ?? [] {
            exception.value = redacted
            // NSError descriptions and userInfo, and Swift runtime crash messages.
            exception.mechanism?.desc = nil
            exception.mechanism?.data = nil
        }
        event.message = nil
        event.extra = nil
        event.context?["user info"] = nil
        event.breadcrumbs = event.breadcrumbs?.compactMap(redact)
        event.user = event.user?.userId.map { User(userId: $0) }
        return event
    }

    /// Nil drops a console or log breadcrumb; URL-valued data loses its query and fragment.
    static func redact(_ breadcrumb: Breadcrumb) -> Breadcrumb? {
        let category = breadcrumb.category.lowercased()
        if category.contains("console") || category.contains("log") { return nil }
        for (key, value) in breadcrumb.data ?? [:] {
            if let value = value as? String, value.contains("://") || value.hasPrefix("/") {
                breadcrumb.setData(value: withoutQuery(value), key: key)
            }
        }
        return breadcrumb
    }

    static func withoutQuery(_ url: String) -> String {
        String(url.prefix { $0 != "?" && $0 != "#" })
    }

    /// The signed-in account's internal Impo id; nil on sign-out.
    static func setAccount(_ accountId: String?) {
        guard SentrySDK.isEnabled else { return }
        SentrySDK.setUser(accountId.map { User(userId: $0) })
    }
}
#else
import Foundation
import FirebaseCore
import FirebaseCrashlytics
import MetricKit

@MainActor enum CrashReporting {
    enum Diagnostic: String {
        case integrationCheck = "integration_check"
    }

    private static var metricKit: MetricKitSubscriber?

    static var collectionEnabled: Bool {
        #if DEBUG
        ProcessInfo.processInfo.arguments.contains("--firebase-diagnostics")
        #elseif targetEnvironment(simulator)
        false
        #else
        true
        #endif
    }

    static func start() {
        let configured = FirebaseApp.app() != nil
        if collectionEnabled || ProcessInfo.processInfo.arguments.contains("--hang-probe") {
            let info = Bundle.main.infoDictionary ?? [:]
            HangProbe.shared.start(version: info["CFBundleShortVersionString"] as? String ?? "?", build: info["CFBundleVersion"] as? String ?? "?")
        }
        if collectionEnabled {
            ChatOpenMonitor.reporter = { stall in
                ListeningDiagnostics.shared.record("chat.open_stall", [
                    "stage": stall.checkpoint.rawValue, "ms": String(stall.unresponsiveMS),
                ])
                if configured { Crashlytics.crashlytics().record(error: stall.error) }
            }
        }
        guard configured else { return }
        let sdk = Crashlytics.crashlytics()
        sdk.setCrashlyticsCollectionEnabled(collectionEnabled)
        sdk.setCustomValue("ios", forKey: "client_surface")
        if collectionEnabled, metricKit == nil {
            let subscriber = MetricKitSubscriber()
            metricKit = subscriber
            MXMetricManager.shared.add(subscriber)
        }
        #if DEBUG
        if collectionEnabled {
            record(.integrationCheck)
            if ProcessInfo.processInfo.arguments.contains("--firebase-crash-probe") {
                fatalError("impo_integration_check")
            }
        }
        #endif
    }

    static func sanitizedError(_ diagnostic: Diagnostic) -> NSError {
        NSError(domain: "ai.impo.diagnostics", code: 1, userInfo: [NSLocalizedDescriptionKey: diagnostic.rawValue])
    }

    static func record(_ diagnostic: Diagnostic) {
        guard collectionEnabled, FirebaseApp.app() != nil else { return }
        Crashlytics.crashlytics().record(error: sanitizedError(diagnostic))
    }
}
#endif
