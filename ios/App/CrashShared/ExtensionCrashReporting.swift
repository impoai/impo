import Foundation
import FirebaseCore
import FirebaseCrashlytics

enum ExtensionCrashReporting {
    static func collectionEnabled(_ bundle: Bundle = .main) -> Bool {
        #if DEBUG
        ProcessInfo.processInfo.arguments.contains("--firebase-diagnostics") || flag("ImpoFirebaseDiagnostics", bundle)
        #elseif targetEnvironment(simulator)
        false
        #else
        true
        #endif
    }

    static func options(_ bundle: Bundle = .main) -> FirebaseOptions? {
        guard let path = bundle.path(forResource: "GoogleService-Info", ofType: "plist"),
              let options = FirebaseOptions(contentsOfFile: path),
              let identifier = bundle.bundleIdentifier, options.bundleID == identifier else { return nil }
        return options
    }

    static func start(surface: String, bundle: Bundle = .main) {
        guard FirebaseApp.app() == nil, let options = options(bundle) else { return }
        FirebaseApp.configure(options: options)
        let enabled = collectionEnabled(bundle)
        let sdk = Crashlytics.crashlytics()
        sdk.setCrashlyticsCollectionEnabled(enabled)
        sdk.setCustomValue(surface, forKey: "client_surface")
        #if DEBUG
        if enabled, flag("ImpoFirebaseCrashProbe", bundle) { probeOnce() }
        #endif
    }

    static func flag(_ key: String, _ bundle: Bundle) -> Bool {
        (bundle.object(forInfoDictionaryKey: key) as? String)?.uppercased() == "YES"
    }

    #if DEBUG
    static func probeOnce() {
        let marker = FileManager.default.temporaryDirectory.appendingPathComponent("impo-crashlytics-probe")
        guard !FileManager.default.fileExists(atPath: marker.path) else { return }
        FileManager.default.createFile(atPath: marker.path, contents: nil)
        DispatchQueue.main.asyncAfter(deadline: .now() + 1) {
            NSException(name: .internalInconsistencyException, reason: "impo_integration_check").raise()
        }
    }
    #endif
}
