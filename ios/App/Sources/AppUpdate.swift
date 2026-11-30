import SwiftUI
import StoreKit
import InstantClient

/// The optional App Store update (contracts/app-releases.md). Only an installation from the App Store asks: its app
/// transaction is signed in the production environment. TestFlight and App Review installations are signed in the
/// sandbox and Xcode builds in Xcode, so they never check and never see the prompt; TestFlight tells testers itself.
/// One check per process, at the first foreground, whatever is on screen and whoever is signed in.
@MainActor @Observable final class AppUpdate {
    static let shared = AppUpdate()
    /// The App Store's newer release; the prompt shows while it is set.
    var available: AppRelease?
    private var checked = false

    /// The feed this installation reads, or none.
    nonisolated static func channel(for environment: AppStore.Environment) -> String? {
        environment == .production ? "app-store" : nil
    }

    func checkOnce() async {
        #if DEBUG
        // Hand checks: the real prompt over the app, from a synthetic App Store release (ios/App/README.md).
        if ProcessInfo.processInfo.arguments.contains("--app-update-fixture") {
            await checkOnce(environment: { .production }, release: { channel in
                AppRelease.update(from: Data(#"{"schemaVersion":1,"platform":"ios","channel":"app-store","latest":{"version":"9.9","build":2147483647,"url":"https://apps.apple.com/app/id6816377222","minimumSystemVersion":"18.0"}}"#.utf8),
                                  channel: channel, installedBuild: 1, systemVersion: "18.0")
            })
            return
        }
        #endif
        guard MobileTelemetry.shared.optionalUpdatePromptEnabled else { checked = true; return }
        await checkOnce(environment: Self.installEnvironment, release: Self.release(channel:))
    }

    /// `environment` reads the verified app transaction and `release` the public feed. An answer that comes 15 s or more
    /// after the check began is dropped: by then the person is working, and the next cold launch asks again.
    func checkOnce(environment: @MainActor () async -> AppStore.Environment?, release: @MainActor (String) async -> AppRelease?,
                   now: () -> Date = Date.init) async {
        guard !checked else { return }
        checked = true
        let started = now()
        guard let environment = await environment(), let channel = Self.channel(for: environment),
              let release = await release(channel), now().timeIntervalSince(started) < 15 else { return }
        available = release
    }

    private static func installEnvironment() async -> AppStore.Environment? {
        guard let result = try? await AppTransaction.shared, case .verified(let transaction) = result,
              transaction.bundleID == Bundle.main.bundleIdentifier else { return nil }
        return transaction.environment
    }

    private static func release(channel: String) async -> AppRelease? {
        guard let build = (Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String).flatMap(Int.init) else { return nil }
        let system = ProcessInfo.processInfo.operatingSystemVersion
        return await AppReleaseClient.check(channel: channel, installedBuild: build,
                                            systemVersion: "\(system.majorVersion).\(system.minorVersion).\(system.patchVersion)")
    }
}

/// **Update available** over whatever shows: **Update** opens Impo's App Store page, **Later** keeps this version
/// until the next cold launch.
struct AppUpdatePrompt: ViewModifier {
    @State private var update = AppUpdate.shared
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.openURL) private var openURL

    func body(content: Content) -> some View {
        content
            // Not a `.task` on the phase: leaving the foreground during the check must not cancel it.
            .onChange(of: scenePhase, initial: true) { _, phase in
                if phase == .active { Task { await update.checkOnce() } }
            }
            .alert("Update available", isPresented: Binding(get: { update.available != nil }, set: { if !$0 { update.available = nil } }),
                   presenting: update.available) { release in
                Button("Later", role: .cancel) { update.available = nil }
                Button("Update") { update.available = nil; openURL(release.url) }
            } message: { release in
                Text("\(ProductName.current) \(release.version) is available on the App Store. You can update now or keep using this version.")
            }
    }
}
