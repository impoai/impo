import Foundation
import UIKit

final class ListeningBackgroundUpload: NSObject, URLSessionDelegate, @unchecked Sendable {
    static let shared = ListeningBackgroundUpload()
    static let identifier = "ai.impo.listening.upload"
    private struct Description: Decodable { let directory: String }
    private let lock = NSLock()
    private var completion: (@MainActor @Sendable () -> Void)?
    private lazy var session = URLSession(configuration: .background(withIdentifier: Self.identifier), delegate: self, delegateQueue: nil)

    @MainActor func reconnect(completion: @escaping @MainActor @Sendable () -> Void) {
        lock.withLock { self.completion = completion }
        _ = session
    }

    @MainActor func cancelUploads(directory: URL) async {
        for task in await session.allTasks {
            guard let text = task.taskDescription, let data = text.data(using: .utf8),
                  let descriptor = try? JSONDecoder().decode(Description.self, from: data),
                  descriptor.directory == directory.path else { continue }
            task.cancel()
        }
    }

    func urlSessionDidFinishEvents(forBackgroundURLSession session: URLSession) {
        let finished = lock.withLock { let value = completion; completion = nil; return value }
        Task { @MainActor in finished?() }
    }
}

final class ListeningAppDelegate: NSObject, UIApplicationDelegate {
    func application(_ application: UIApplication, configurationForConnecting connectingSceneSession: UISceneSession,
                     options: UIScene.ConnectionOptions) -> UISceneConfiguration {
        let configuration = UISceneConfiguration(name: nil, sessionRole: connectingSceneSession.role)
        if connectingSceneSession.role == .windowApplication { configuration.delegateClass = RewindQuickActionSceneDelegate.self }
        return configuration
    }
    func application(_ application: UIApplication, didRegisterForRemoteNotificationsWithDeviceToken deviceToken: Data) {
        PushNotifications.shared.receivedAPNSToken(deviceToken)
    }
    func application(_ application: UIApplication, didFailToRegisterForRemoteNotificationsWithError error: any Error) {
        PushNotifications.shared.failedAPNSRegistration()
    }
    func application(_ application: UIApplication, didReceiveRemoteNotification userInfo: [AnyHashable: Any],
                     fetchCompletionHandler completionHandler: @escaping (UIBackgroundFetchResult) -> Void) {
        let completion = UncheckedSendable(value: completionHandler), data = UncheckedSendable(value: userInfo)
        Task { @MainActor in
            let push = PushNotifications.shared
            let registration = data.value["registrationId"] as? String
            guard push.acceptsRemote(registration) else { completion.value(.noData); return }
            let cleared = await push.alerts.received(remote: data.value)
            guard push.acceptsRemote(registration) else { completion.value(.noData); return }
            let changed = await push.syncMessages?() ?? false
            completion.value(cleared || changed ? .newData : .noData)
        }
    }
    func application(_ application: UIApplication, handleEventsForBackgroundURLSession identifier: String, completionHandler: @escaping () -> Void) {
        guard identifier == ListeningBackgroundUpload.identifier else { completionHandler(); return }
        let completion = BackgroundCompletion(completionHandler)
        ListeningBackgroundUpload.shared.reconnect { completion.call() }
    }
}

private final class BackgroundCompletion: @unchecked Sendable {
    let completion: () -> Void
    init(_ completion: @escaping () -> Void) { self.completion = completion }
    @MainActor func call() { completion() }
}
