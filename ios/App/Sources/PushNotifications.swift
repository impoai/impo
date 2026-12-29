import Foundation
import SwiftUI
import UserNotifications
import FirebaseCore
@preconcurrency import FirebaseMessaging
import InstantClient
import CryptoKit

struct PushSignOutRegistration: Codable, Equatable {
    let installationID: String
    let registrationID: String
    let revision: Int

    static func accepts(_ registration: String?, current: String?, suspended: Bool) -> Bool {
        guard !suspended, let registration, let current else { return false }
        return registration.caseInsensitiveCompare(current) == .orderedSame
    }
}

@MainActor @Observable final class PushNotifications: NSObject {
    static let shared = PushNotifications()
    var preferences = NotificationPreferences()
    var error: String?
    var loaded = false
    var saving = false
    var permissionAllowed = false
    var pendingRoute: PushRoute?
    var watchMessage: WatchMessageHandoff?
    @ObservationIgnored var switchedRoute: String?
    /// Counts pushes that reached the app, so read state is read again (contracts/read-state.md).
    var received = 0
    var receivedFamily = 0
    @ObservationIgnored var syncMessages: (@MainActor () async -> Bool)?
    private(set) var registrationId: String?
    private(set) var configured = false
    @ObservationIgnored private var client: InstantClient?
    @ObservationIgnored private var scope: String?
    @ObservationIgnored private var token: String?
    @ObservationIgnored private var requestedAPNS = false
    @ObservationIgnored private var syncing = false
    @ObservationIgnored private var syncAgain = false
    @ObservationIgnored private var syncAgainPreferences = false
    @ObservationIgnored private var deletingToken: Task<Void, Never>?
    @ObservationIgnored private var registered: (registrationId: String, token: String?, enabled: Bool, language: String)?
    @ObservationIgnored private var syncWaiters: [CheckedContinuation<Void, Never>] = []
    @ObservationIgnored private var pending: [String: Bool] = [:]
    @ObservationIgnored private let defaults = UserDefaults.standard
    private static let signedOutKey = "impo.push.signedOut"
    private var installationId: String { persistentID("installation") }
    var presenceDevice: String? { scope != nil && registrationId != nil ? installationId : nil }

    func watchRegistration(for account: String) -> String? {
        scope == account ? registrationId : nil
    }
    @ObservationIgnored var alerts = SessionAlertClearer(center: SystemAlertCenter())
    private var installationSecret: String { persistentID("secret") }
    private func persistentID(_ key: String) -> String {
        let name = "impo.push." + key
        if let value = defaults.string(forKey: name) { return value }
        let value = UUID().uuidString.lowercased(); defaults.set(value, forKey: name); return value
    }
    private func nextRevision() -> Int {
        let value = defaults.integer(forKey: "impo.push.revision") + 1
        defaults.set(value, forKey: "impo.push.revision"); return value
    }
    private var preferencesKey: String { "impo.push.preferences." + SHA256.hash(data: Data((scope ?? "").utf8)).map { String(format: "%02x", $0) }.joined() }
    func start() {
        guard !configured, let path = Bundle.main.path(forResource: "GoogleService-Info", ofType: "plist"), let options = FirebaseOptions(contentsOfFile: path) else { return }
        MobileTelemetry.preparePerformance()
        if FirebaseApp.app() == nil { FirebaseApp.configure(options: options) }
        configured = true
        Messaging.messaging().delegate = self
        UNUserNotificationCenter.current().delegate = self
        if suspendedForSignOut || OfflineSignOut.shared.localCleanup != nil { stopReceipts() }
    }
    func configure(scope: String?, client: InstantClient?) {
        self.client = client
        guard self.scope != scope || (scope != nil && registrationId == nil) else { return }
        self.scope = scope; error = nil; loaded = false; registered = nil
        preferences = NotificationPreferences(); pending = [:]
        if let scope {
            if defaults.string(forKey: "impo.push.scope") == scope { registrationId = defaults.string(forKey: "impo.push.registration") }
            else { registrationId = nil; pendingRoute = nil; UNUserNotificationCenter.current().removeAllDeliveredNotifications(); AppBadge.set(0) }
            if registrationId == nil { registrationId = UUID().uuidString.lowercased() }
            defaults.set(scope, forKey: "impo.push.scope"); defaults.set(registrationId, forKey: "impo.push.registration")
            if let data = defaults.data(forKey: preferencesKey), let saved = try? JSONDecoder().decode(NotificationPreferences.self, from: data) { preferences = saved }
            pending = defaults.dictionary(forKey: preferencesKey + ".pending") as? [String: Bool] ?? [:]
        } else {
            registrationId = nil; pendingRoute = nil
            defaults.removeObject(forKey: "impo.push.scope"); defaults.removeObject(forKey: "impo.push.registration")
            UNUserNotificationCenter.current().removeAllDeliveredNotifications(); AppBadge.set(0)
        }
        Task { await refresh() }
    }
    func setForeground(_ value: Bool) {
        if value { Task { await refresh(preferences: false) } }
    }
    func set(_ category: NotificationCategory, enabled: Bool) {
        guard scope != nil else { return }
        guard !saving else { return }
        pending[category.rawValue] = enabled; saving = true
        persist(); Task { await refresh(); saving = false }
        if !enabled { removeDelivered(category) }
    }
    private func persist() {
        if let data = try? JSONEncoder().encode(preferences) { defaults.set(data, forKey: preferencesKey) }
        defaults.set(pending, forKey: preferencesKey + ".pending")
    }
    /// Sends the registration when it changed, flushes preference changes and, with `preferences`,
    /// reads the account's notification settings (also refreshed by `notificationSettings` notices).
    func refresh(preferences readPreferences: Bool = true) async {
        if syncing {
            syncAgain = true; syncAgainPreferences = syncAgainPreferences || readPreferences
            await withCheckedContinuation { syncWaiters.append($0) }
            return
        }
        syncing = true
        defer {
            syncing = false
            if syncAgain { let again = syncAgainPreferences; syncAgain = false; syncAgainPreferences = false; Task { await refresh(preferences: again) } }
            else { let waiting = syncWaiters; syncWaiters = []; waiting.forEach { $0.resume() } }
        }
        guard let scope, let client, let registrationId else { return }
        do {
            let settings = await UNUserNotificationCenter.current().notificationSettings()
            guard self.scope == scope, self.registrationId == registrationId else { return }
            permissionAllowed = [.authorized, .provisional, .ephemeral].contains(settings.authorizationStatus)
            let language = InterfaceLanguage.current
            if suspendedForSignOut {
                let revision = nextRevision()
                _ = try await client.registerPush(installationId: installationId, installationSecret: installationSecret,
                    revision: revision, registrationId: registrationId, token: nil, enabled: false, language: language)
                OfflineSignOut.shared.replacedPush(installationID: installationId, scope: scope, revision: revision)
                await deletingToken?.value
                guard self.scope == scope, self.registrationId == registrationId else { return }
                registered = (registrationId, nil, false, language)
                defaults.removeObject(forKey: Self.signedOutKey)
            }
            if configured && permissionAllowed {
                Messaging.messaging().isAutoInitEnabled = true
                if !requestedAPNS { requestedAPNS = true; UIApplication.shared.registerForRemoteNotifications() }
                // APNs/Messaging callbacks obtain the token; presence must not wait on FCM networking.
            }
            guard self.scope == scope, self.registrationId == registrationId else { return }
            // Register first, even if permission is off. Revisions fence a slow older transition.
            let sentToken = permissionAllowed ? token : nil, enabled = permissionAllowed && configured
            if registered?.registrationId != registrationId || registered?.token != sentToken || registered?.enabled != enabled || registered?.language != language {
                let revision = nextRevision()
                _ = try await client.registerPush(installationId: installationId, installationSecret: installationSecret, revision: revision, registrationId: registrationId,
                    token: sentToken, enabled: enabled, language: language)
                OfflineSignOut.shared.replacedPush(installationID: installationId, scope: scope, revision: revision)
                guard self.scope == scope, self.registrationId == registrationId else { return }
                registered = (registrationId, sentToken, enabled, language)
            }
            for (key, enabled) in pending {
                guard let category = NotificationCategory(rawValue: key) else { continue }
                let saved = try await client.updateNotificationPreference(category, enabled: enabled)
                guard self.scope == scope, self.registrationId == registrationId else { return }
                if pending[key] == enabled { pending.removeValue(forKey: key) }
                preferences = saved
                persist()
            }
            guard readPreferences || !loaded else { return }
            let saved = try await client.notificationPreferences()
            guard self.scope == scope, self.registrationId == registrationId else { return }
            preferences = saved
            loaded = true; error = nil; persist()
        } catch {
            guard self.scope == scope, self.registrationId == registrationId else { return }
            self.error = String(localized: "Notification settings couldn't sync. We'll retry when you're connected.")
        }
    }
    var suspendedForSignOut: Bool { defaults.bool(forKey: Self.signedOutKey) }

    func signOutRegistration(scope: String?) -> PushSignOutRegistration? {
        guard let scope, defaults.string(forKey: "impo.push.scope") == scope,
              let id = registrationId ?? defaults.string(forKey: "impo.push.registration") else { return nil }
        return PushSignOutRegistration(installationID: installationId, registrationID: id, revision: nextRevision())
    }

    func endLocalRegistration() {
        defaults.set(true, forKey: Self.signedOutKey)
        configure(scope: nil, client: nil)
        defaults.removeObject(forKey: "impo.push.scope"); defaults.removeObject(forKey: "impo.push.registration")
        pendingRoute = nil; registrationId = nil; switchedRoute = nil
        stopReceipts()
    }

    func revoke(_ registration: PushSignOutRegistration, using client: InstantClient) async throws {
        do {
            try await client.revokePush(installationId: registration.installationID, installationSecret: installationSecret,
                                       revision: registration.revision, registrationId: registration.registrationID)
        } catch let error as InstantAPIError where error.statusCode == 404 || error.code == "registration_conflict" {}
    }

    func acceptsRemote(_ registration: String?) -> Bool {
        PushSignOutRegistration.accepts(registration, current: registrationId ?? defaults.string(forKey: "impo.push.registration"),
                                       suspended: suspendedForSignOut)
    }

    private func stopReceipts() {
        token = nil
        requestedAPNS = false
        UIApplication.shared.unregisterForRemoteNotifications()
        let center = UNUserNotificationCenter.current()
        center.removeAllPendingNotificationRequests()
        center.removeAllDeliveredNotifications()
        AppBadge.set(0)
        if configured {
            Messaging.messaging().isAutoInitEnabled = false
            if deletingToken == nil {
                deletingToken = Task {
                    try? await Messaging.messaging().deleteToken()
                    deletingToken = nil
                }
            }
        }
    }
    func receivedAPNSToken(_ data: Data) {
        guard configured, scope != nil, !suspendedForSignOut else { return }
        Messaging.messaging().apnsToken = data
        let registration = registrationId
        Task {
            let fetched = try? await Messaging.messaging().token()
            guard registrationId == registration, !suspendedForSignOut else { return }
            token = fetched
            await refresh(preferences: false)
        }
    }
    func failedAPNSRegistration() { requestedAPNS = false }
    private func removeDelivered(_ category: NotificationCategory) {
        Task {
            let delivered = await UNUserNotificationCenter.current().deliveredNotifications()
            let ids = delivered.filter { $0.request.content.userInfo["category"] as? String == category.rawValue }.map(\.request.identifier)
            UNUserNotificationCenter.current().removeDeliveredNotifications(withIdentifiers: ids)
        }
    }
}

@MainActor protocol DeliveredAlertCenter {
    func deliveredAlerts() async -> [DeliveredAlert]
    func removeDelivered(_ identifiers: [String])
}

struct SystemAlertCenter: DeliveredAlertCenter {
    func deliveredAlerts() async -> [DeliveredAlert] {
        await UNUserNotificationCenter.current().deliveredNotifications().map {
            DeliveredAlert(identifier: $0.request.identifier, threadIdentifier: $0.request.content.threadIdentifier,
                           data: $0.request.content.userInfo)
        }
    }

    func removeDelivered(_ identifiers: [String]) {
        guard !identifiers.isEmpty else { return }
        UNUserNotificationCenter.current().removeDeliveredNotifications(withIdentifiers: identifiers)
    }
}

@MainActor struct SessionAlertClearer {
    let center: any DeliveredAlertCenter

    func clear(session sessionId: String) async {
        center.removeDelivered(NotificationClearRules.identifiers(clearing: sessionId, in: await center.deliveredAlerts()))
    }

    func clearRead(_ sessions: [SessionReadState]) async {
        center.removeDelivered(NotificationClearRules.identifiers(read: sessions, in: await center.deliveredAlerts()))
    }

    func received(remote data: [AnyHashable: Any]) async -> Bool {
        guard let clear = PushClear(data: data) else { return false }
        await self.clear(session: clear.sessionId)
        return true
    }
}

extension PushNotifications: MessagingDelegate {
    nonisolated func messaging(_ messaging: Messaging, didReceiveRegistrationToken fcmToken: String?) {
        Task { @MainActor in
            guard self.scope != nil, !self.suspendedForSignOut else { return }
            self.token = fcmToken
            await self.refresh(preferences: false)
        }
    }
}
extension PushNotifications: UNUserNotificationCenterDelegate {
    nonisolated func userNotificationCenter(_ center: UNUserNotificationCenter, willPresent notification: UNNotification,
                                           withCompletionHandler completionHandler: @escaping (UNNotificationPresentationOptions) -> Void) {
        // Reminders, sharing alerts and a Rewind's end alert show even while Impo is open; other alerts stay quiet here.
        let info = notification.request.content.userInfo
        // A Rewind's end alert is posted only while Impo is not active, so it shows when it arrives.
        let category = (info["category"] as? String).flatMap(NotificationCategory.init(rawValue:))
        let registration = info["registrationId"] as? String, local = info["localAlert"] != nil
        let shows = category?.showsInForeground ?? false || local
        let completion = UncheckedSendable(value: completionHandler)
        Task { @MainActor in
            guard local ? !self.suspendedForSignOut : self.acceptsRemote(registration) else { completion.value([]); return }
            self.received += 1
            if category == .family { self.receivedFamily += 1 }
            completion.value(shows ? [.banner, .list, .sound] : [])
        }
    }
    nonisolated func userNotificationCenter(_ center: UNUserNotificationCenter, didReceive response: UNNotificationResponse,
                                           withCompletionHandler completionHandler: @escaping () -> Void) {
        let data = response.notification.request.content.userInfo.reduce(into: [String: String]()) { if let key = $1.key as? String, let value = $1.value as? String { $0[key] = value } }
        let route = PushRoute(data: data)
        let watchMessage = (response.notification.request.content.userInfo[WatchMessageHandoff.messageKey] as? [String: Any])
            .flatMap(WatchMessageHandoff.init(payload:))
        // UIKit updates its scene snapshot in this completion. The async delegate
        // thunk can call it on a cooperative executor, which trips UIKit's main-thread assertion.
        let completion = UncheckedSendable(value: completionHandler)
        Task { @MainActor in
            if let watchMessage {
                if !self.suspendedForSignOut { self.watchMessage = watchMessage }
                completion.value(); return
            }
            guard self.acceptsRemote(data["registrationId"]) else { completion.value(); return }
            if let route { self.pendingRoute = route }
            self.received += 1
            if route?.category == .family { self.receivedFamily += 1 }
            completion.value()
        }
    }
}

