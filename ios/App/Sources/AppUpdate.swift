import SwiftUI
import StoreKit

@MainActor @Observable final class AppUpdate {
    struct Release: Decodable {
        let version: String
        let minimumOsVersion: String
    }

    enum Check {
        case launch, automatic, page, manual

        var userInitiated: Bool { self == .page || self == .manual }
    }

    static let shared = AppUpdate()
    nonisolated static let interval: TimeInterval = 6 * 60 * 60
    nonisolated static let reminderInterval: TimeInterval = 24 * 60 * 60
    nonisolated static let answeredKey = "appUpdate.lookupAnsweredAt"
    nonisolated static let availableKey = "appUpdate.availableVersion"
    static let storeURL = URL(string: "https://apps.apple.com/app/id6816377222")!

    let currentVersion: String
    let currentBuild: String
    private(set) var availableVersion: String?
    private(set) var promptVersion: String?
    private(set) var supportsUpdates: Bool?
    private(set) var activeCheck: Check?
    private(set) var manualFailed = false
    var isChecking: Bool { activeCheck != nil }
    var hasAnswer: Bool { store.object(forKey: Self.answeredKey) != nil }
    var reminders: Bool {
        didSet {
            store.set(reminders, forKey: Self.remindersKey)
            if !reminders { clearPrompt() }
        }
    }

    @ObservationIgnored private let store: UserDefaults
    @ObservationIgnored private let systemVersion: String
    @ObservationIgnored private let environment: @MainActor () async -> AppStore.Environment?
    @ObservationIgnored private let lookup: @MainActor () async -> Release?
    @ObservationIgnored private var firstForeground = true
    @ObservationIgnored private var installationKnown = false
    @ObservationIgnored private var automaticFailed = false
    private static let remindersKey = "appUpdate.reminders"
    private static let laterKey = "appUpdate.later"

    init(store: UserDefaults = .standard,
         currentVersion: String = Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "—",
         currentBuild: String = Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String ?? "—",
         systemVersion: String = AppUpdate.installedSystemVersion,
         environment: @escaping @MainActor () async -> AppStore.Environment? = { await AppUpdate.installEnvironment() },
         lookup: @escaping @MainActor () async -> Release? = { await AppUpdate.lookupRelease() }) {
        self.store = store
        self.currentVersion = currentVersion
        self.currentBuild = currentBuild
        self.systemVersion = systemVersion
        self.environment = environment
        self.lookup = lookup
        reminders = store.object(forKey: Self.remindersKey) as? Bool ?? true
        if let kept = store.string(forKey: Self.availableKey), Self.compare(kept, currentVersion) == .orderedDescending {
            availableVersion = kept
        }
    }

    func enterForeground(now: () -> Date = Date.init) async {
        let reason: Check = firstForeground ? .launch : .automatic
        firstForeground = false
        automaticFailed = false
        await check(reason, now: now)
    }

    func tick(now: () -> Date = Date.init) async {
        guard !automaticFailed else { return }
        await check(.automatic, now: now)
    }

    func check(_ reason: Check, now: () -> Date = Date.init) async {
        guard !isChecking, !installationKnown || supportsUpdates == true else { return }
        if reason == .automatic, let answered = store.object(forKey: Self.answeredKey) as? Date,
           now().timeIntervalSince(answered) < Self.interval { return }

        activeCheck = reason
        defer { activeCheck = nil }
        if !installationKnown {
            let detected = await environment()
            installationKnown = detected != nil
            supportsUpdates = detected == .production
            if detected == nil, !reason.userInitiated { automaticFailed = true }
        }
        guard supportsUpdates == true else { return }
        guard let release = await lookup(),
              let compared = Self.compare(release.version, currentVersion),
              let minimum = Self.compare(release.minimumOsVersion, systemVersion) else {
            if reason.userInitiated { manualFailed = true }
            else { automaticFailed = true }
            return
        }

        let answered = now()
        let version = compared == .orderedDescending && minimum != .orderedDescending ? release.version : nil
        store.set(answered, forKey: Self.answeredKey)
        store.set(version, forKey: Self.availableKey)
        availableVersion = version
        manualFailed = false
        automaticFailed = false
        if promptVersion != version { clearPrompt() }

        guard let version, reminders, !reason.userInitiated else { return }
        if reason == .automatic, let later = laterDates[version],
           answered.timeIntervalSince(later) < Self.reminderInterval { return }
        promptVersion = version
    }

    func later(_ version: String, at now: Date = Date()) {
        var dates = laterDates.filter { now.timeIntervalSince($0.value) < Self.reminderInterval }
        dates[version] = now
        store.set(dates, forKey: Self.laterKey)
        clearPrompt()
    }

    func clearPrompt() { promptVersion = nil }

    private var laterDates: [String: Date] { store.dictionary(forKey: Self.laterKey) as? [String: Date] ?? [:] }

    nonisolated static func compare(_ lhs: String, _ rhs: String) -> ComparisonResult? {
        func parts(_ version: String) -> [Int]? {
            let fields = version.split(separator: ".", omittingEmptySubsequences: false)
            let numbers = fields.compactMap { field in field.allSatisfy { $0.isASCII && $0.isNumber } ? Int(field) : nil }
            return !numbers.isEmpty && fields.count == numbers.count ? numbers : nil
        }
        guard let left = parts(lhs), let right = parts(rhs) else { return nil }
        for index in 0..<max(left.count, right.count) {
            let a = index < left.count ? left[index] : 0
            let b = index < right.count ? right[index] : 0
            if a != b { return a < b ? .orderedAscending : .orderedDescending }
        }
        return .orderedSame
    }

    nonisolated private static var installedSystemVersion: String {
        let version = ProcessInfo.processInfo.operatingSystemVersion
        return "\(version.majorVersion).\(version.minorVersion).\(version.patchVersion)"
    }

    private static var usesFixture: Bool {
        #if DEBUG
        ProcessInfo.processInfo.arguments.contains("--app-update-fixture")
        #else
        false
        #endif
    }

    private static func installEnvironment() async -> AppStore.Environment? {
        if usesFixture { return .production }
        guard let result = try? await AppTransaction.shared, case .verified(let transaction) = result,
              transaction.bundleID == Bundle.main.bundleIdentifier else { return nil }
        return transaction.environment
    }

    private static let lookupSession: URLSession = {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.urlCache = nil
        configuration.requestCachePolicy = .reloadIgnoringLocalCacheData
        configuration.timeoutIntervalForRequest = 5
        configuration.timeoutIntervalForResource = 5
        return URLSession(configuration: configuration)
    }()

    private static func lookupRelease() async -> Release? {
        if usesFixture { return Release(version: "9.9", minimumOsVersion: "18.0") }
        struct Response: Decodable { let results: [Release] }
        let url = URL(string: "https://itunes.apple.com/lookup?id=6816377222&_=\(Int(Date().timeIntervalSince1970))")!
        guard let (data, response) = try? await lookupSession.data(from: url),
              (response as? HTTPURLResponse)?.statusCode == 200 else { return nil }
        return (try? JSONDecoder().decode(Response.self, from: data))?.results.first
    }
}

struct AppUpdatePrompt: ViewModifier {
    @State private var update = AppUpdate.shared
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.openURL) private var openURL

    func body(content: Content) -> some View {
        content
            .onChange(of: scenePhase, initial: true) { _, phase in
                if phase == .active { Task { await update.enterForeground() } }
            }
            .task(id: scenePhase) {
                guard scenePhase == .active else { return }
                while !Task.isCancelled {
                    do { try await Task.sleep(for: .seconds(60)) } catch { return }
                    guard !Task.isCancelled else { return }
                    await Task { await update.tick() }.value
                }
            }
            .alert("Update available", isPresented: Binding(get: { update.promptVersion != nil }, set: { if !$0 { update.clearPrompt() } }),
                   presenting: update.promptVersion) { version in
                Button("Later", role: .cancel) { update.later(version) }
                Button("Update") { update.clearPrompt(); openURL(AppUpdate.storeURL) }
            } message: { version in
                Text("Impo \(version) is available. You have \(update.currentVersion).")
            }
    }
}

struct AppUpdatesView: View {
    @Bindable private var update = AppUpdate.shared
    @Environment(\.openURL) private var openURL

    var body: some View {
        SettingsPage(title: String(localized: "App updates")) {
            PanelScroll {
                VStack(alignment: .leading, spacing: AppSpace.s3) {
                    HStack(alignment: .firstTextBaseline, spacing: AppSpace.s3) {
                        Text("Version").font(AppFont.rowTitle)
                        Spacer(minLength: AppSpace.s2)
                        Text(verbatim: "\(update.currentVersion) (\(update.currentBuild))")
                            .font(AppFont.body).foregroundStyle(InstantStyle.muted).monospacedDigit()
                    }
                    .accessibilityElement(children: .combine)
                    Text(status).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
                        .accessibilityIdentifier("settings.app-updates.status")
                    if update.supportsUpdates == true {
                        Button(update.availableVersion == nil ? String(localized: "Check for updates") : String(localized: "Update")) {
                            if update.availableVersion != nil { openURL(AppUpdate.storeURL) }
                            else { Task { await update.check(.manual) } }
                        }.buttonStyle(PrimaryButtonStyle())
                            .disabled(update.isChecking && update.availableVersion == nil)
                            .accessibilityIdentifier("settings.app-updates.action")
                    }
                }.padding(AppSpace.s4).paperSurface()
                if update.supportsUpdates == true {
                    VStack(alignment: .leading, spacing: AppSpace.s2) {
                        Toggle("Update reminders", isOn: $update.reminders)
                            .accessibilityIdentifier("settings.app-updates.reminders")
                        Text("Impo tells you when a new version is ready.")
                            .font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                    }.padding(AppSpace.s4).paperSurface()
                }
            }
        }
        .onAppear { Task { await update.check(.page) } }
    }

    private var status: String {
        if update.supportsUpdates == false { return String(localized: "This copy updates automatically.") }
        if update.supportsUpdates == nil || update.activeCheck == .manual || (update.isChecking && !update.hasAnswer) {
            return String(localized: "Checking…")
        }
        if update.manualFailed { return String(localized: "Couldn't check for updates. Check your connection and try again.") }
        if let version = update.availableVersion { return String(localized: "Impo \(version) is available.") }
        return String(localized: "Impo is up to date.")
    }
}
