#if !targetEnvironment(macCatalyst)
import Foundation
import InstantClient
import Observation
import UIKit
import UserNotifications
import WatchConnectivity

/// Hands the Watch its own credential for the API and receives its short voice recordings for Main Chat. The Watch
/// records and uploads Rewinds on its own (contracts/echo-sessions.md, Recording on Apple Watch); nothing is imported here.
@MainActor @Observable
final class WatchBridge: NSObject {
    @ObservationIgnored private var listening: ListeningModel?
    @ObservationIgnored private var model: AppModel?
    @ObservationIgnored private var questions: WatchQuestionDelivery?
    @ObservationIgnored private var authReady = false
    @ObservationIgnored private var retryTask: Task<Void, Never>?
    @ObservationIgnored nonisolated private let questionStore: WatchQuestionStore?

    init(store: WatchQuestionStore? = nil) {
        questionStore = store ?? (try? WatchQuestionStore())
        super.init()
        if let questionStore { questions = WatchQuestionDelivery(store: questionStore) }
    }
    func attach(_ listening: ListeningModel, model: AppModel) {
        self.listening = listening
        self.model = model
        guard WCSession.isSupported() else { return }
        WCSession.default.delegate = self; WCSession.default.activate()
        phoneBecameActive()
    }
    func authenticationRestored() {
        authReady = true
        if let model, let listening { model.configurePersonalRewind(listening) }
        phoneBecameActive()
        Task { await offerCredential() }
    }

    /// Mints the watch's credential once per account on this iPhone and hands it over durably; the watch may also ask for one.
    private func offerCredential(force: Bool = false) async {
        guard authReady, let model, let owner = model.accountScope, let client = model.accountClient(), let api = model.apiEndpointString(),
              WCSession.isSupported(), WCSession.default.activationState == .activated, WCSession.default.isWatchAppInstalled else { return }
        let key = "impo.watchCredential.issued." + owner
        guard force || !UserDefaults.standard.bool(forKey: key) else { return }
        do {
            let credential = try await client.createDeviceCredential(device: "watch")
            guard model.accountScope == owner else { return }
            let message: [String: Any] = ["watchCredential": credential.token, "echoOwner": owner, "watchAPI": api]
            WCSession.default.transferUserInfo(message)
            UserDefaults.standard.set(true, forKey: key)
        } catch { ListeningDiagnostics.shared.error("watch.credential_failed", error) }
    }

    /// The watch asked (it has none, or the one it had was rejected): a fresh credential in the reply.
    private func replyWithCredential(_ reply: WatchQuestionReply) async {
        guard authReady, let model, let owner = model.accountScope, let client = model.accountClient(), let api = model.apiEndpointString() else { reply.send(["watchAuthReady": false]); return }
        do {
            let credential = try await client.createDeviceCredential(device: "watch")
            guard model.accountScope == owner else { reply.send(["watchAuthReady": false]); return }
            UserDefaults.standard.set(true, forKey: "impo.watchCredential.issued." + owner)
            reply.send(["watchCredential": credential.token, "echoOwner": owner, "watchAPI": api, "watchAuthReady": true])
        } catch { ListeningDiagnostics.shared.error("watch.credential_failed", error); reply.send(["watchAuthReady": false]) }
    }

    private func phoneContext() -> [String: Any] {
        let debugMode = model?.debugMode ?? false
        guard authReady else { return ["watchAuthReady": false, "watchDebugMode": debugMode] }
        let owner = model?.accountScope ?? ""
        let previous = WCSession.default.applicationContext
        let revision = previous["echoOwner"] as? String == owner
            ? (previous["watchOwnerRevision"] as? Double ?? Date().timeIntervalSince1970)
            : max(Date().timeIntervalSince1970, (previous["watchOwnerRevision"] as? Double ?? 0) + 0.001)
        var context: [String: Any] = ["echoOwner": owner, "watchOwnerRevision": revision, "watchAuthReady": true, "planPro": model?.personalRewindIsPro ?? false, "watchDebugMode": debugMode,
                                      "aiConsent": model?.aiConsent != false]
        if let registration = PushNotifications.shared.watchRegistration(for: owner) {
            context["watchPushRegistration"] = registration
        }
        if let latest = try? questionStore?.records(owner: owner).first,
           let status = try? questionStore?.status(id: latest.id, owner: owner) {
            context.merge(status.metadata) { _, new in new }
        }
        return context
    }

    private func publishQuestionStatus(_ question: WatchQuestion? = nil) {
        guard WCSession.default.activationState == .activated, authReady else { return }
        let context = phoneContext()
        do { try WCSession.default.updateApplicationContext(context) }
        catch { ListeningDiagnostics.shared.error("watch.context_failed", error) }
        if WCSession.default.isReachable, let question, let owner = question.owner,
           let status = try? questionStore?.status(id: question.id, owner: owner) {
            WCSession.default.sendMessage(status.metadata, replyHandler: nil, errorHandler: { @Sendable _ in })
        }
    }
    /// Whether Main Chat offers the watch app: paired, activated, Impo not installed on the watch.
    private func refreshWatchState() {
        let session = WCSession.default
        model?.watchAppMissing = WCSession.isSupported() && session.activationState == .activated && session.isPaired && !session.isWatchAppInstalled
    }
    func phoneBecameActive() {
        refreshWatchState()
        guard WCSession.isSupported(), WCSession.default.activationState == .activated else { return }
        publishQuestionStatus()
        if let latest = WatchQuestion(metadata: WCSession.default.receivedApplicationContext) {
            _ = try? questionStore?.announce(latest)
        }
        retryQuestions()
    }
    func retryQuestions() { Task { await drainQuestions() } }

    private func drainQuestions() async {
        guard authReady, let model, let owner = model.accountScope, let client = model.accountClient() else { return }
        do {
            try await questions?.drain(owner: owner, client: client,
                isCurrent: { model.accountScope == owner },
                registerDevice: { try await model.registerWatchQuestionDevice(owner: owner, client: client) },
                acknowledge: acknowledgeQuestion,
                didSend: { model.watchQuestionWasSent(owner: owner) }, progress: { publishQuestionStatus($0) })
        } catch {
            ListeningDiagnostics.shared.error("watch.question_send_failed", error)
            scheduleQuestionRetry()
        }
    }
    private func scheduleQuestionRetry() {
        guard retryTask == nil else { return }
        retryTask = Task { [weak self] in
            try? await Task.sleep(for: .seconds(15))
            guard !Task.isCancelled, let self else { return }
            self.retryTask = nil
            await self.drainQuestions()
        }
    }
    private func acknowledgeQuestion(_ question: WatchQuestion) {
        let receipt: [String: Any] = ["watchQuestionReceived": question.id, "echoOwner": question.owner ?? ""]
        WCSession.default.transferUserInfo(receipt)
        if WCSession.default.isReachable { WCSession.default.sendMessage(receipt, replyHandler: nil, errorHandler: { @Sendable _ in }) }
        publishQuestionStatus(question)
    }
    private func receivedQuestion(_ record: StoredWatchQuestion) async {
        if record.acceptedAt != nil { acknowledgeQuestion(record.question) }
        else { await drainQuestions() }
    }
    #if DEBUG
    static func scheduleNotificationTest() async {
        let center = UNUserNotificationCenter.current()
        guard (try? await center.requestAuthorization(options: [.alert, .sound])) == true else { return }
        let content = UNMutableNotificationContent()
        content.title = String(localized: "Start Rewind from your watch")
        content.body = String(localized: "Notification launch regression test.")
        try? await center.add(UNNotificationRequest(identifier: "impo.notification-test", content: content,
            trigger: UNTimeIntervalNotificationTrigger(timeInterval: 15, repeats: false)))
    }
    #endif
}

extension WatchBridge {
    fileprivate func openFromWatch(_ handoff: WatchMessageHandoff) async -> String {
        if UIApplication.shared.applicationState == .active {
            PushNotifications.shared.watchMessage = handoff
            return "opened"
        }
        let content = UNMutableNotificationContent()
        content.title = ProductName.current
        content.body = String(localized: "Tap to read the message from your watch.")
        content.userInfo = ["localAlert": "watchMessage", WatchMessageHandoff.messageKey: handoff.payload]
        let request = UNNotificationRequest(identifier: "watch.message", content: content, trigger: nil)
        do { try await UNUserNotificationCenter.current().add(request); return "opened" }
        catch { return "failed" }
    }
}

extension WatchBridge: WCSessionDelegate {
    nonisolated func session(_ session: WCSession, activationDidCompleteWith activationState: WCSessionActivationState, error: Error?) { Task { @MainActor in self.phoneBecameActive() } }
    nonisolated func sessionDidBecomeInactive(_ session: WCSession) {}
    nonisolated func sessionDidDeactivate(_ session: WCSession) { session.activate() }
    nonisolated func sessionReachabilityDidChange(_ session: WCSession) { Task { @MainActor in self.phoneBecameActive() } }
    /// Pairing or installing Impo on the watch changes what Main Chat offers.
    nonisolated func sessionWatchStateDidChange(_ session: WCSession) { Task { @MainActor in self.refreshWatchState() } }
    nonisolated func session(_ session: WCSession, didReceive file: WCSessionFile) {
        guard let metadata = file.metadata else { return }
        if metadata["rewindEnergyLog"] as? Bool == true {
            // WCSession removes its temporary file when this callback returns.
            do {
                let bytes = try file.fileURL.resourceValues(forKeys: [.fileSizeKey]).fileSize ?? 0
                guard bytes > 0, bytes <= 20 * 1_024 * 1_024 else { return }
                let data = try Data(contentsOf: file.fileURL)
                Task {
                    do { try await ListeningDiagnostics.shared.importWatchLog(data) }
                    catch { ListeningDiagnostics.shared.error("watch.energy_import_failed", error) }
                }
            } catch { ListeningDiagnostics.shared.error("watch.energy_import_failed", error) }
            return
        }
        if let question = WatchQuestion(metadata: metadata) {
            do {
                if let record = try questionStore?.receive(question, file: file.fileURL) {
                    Task { @MainActor in await self.receivedQuestion(record) }
                }
            } catch { ListeningDiagnostics.shared.error("watch.question_receive_failed", error) }
            return
        }
    }
    nonisolated func session(_ session: WCSession, didReceiveApplicationContext applicationContext: [String: Any]) {
        guard let question = WatchQuestion(metadata: applicationContext) else { return }
        _ = try? questionStore?.announce(question)
    }
    // Legacy text shortcuts cannot enqueue old questions after the voice-only upgrade.
    nonisolated func session(_ session: WCSession, didReceiveMessage message: [String: Any], replyHandler: @escaping ([String: Any]) -> Void) {
        if message["watchCredentialRequest"] as? Bool == true {
            let reply = WatchQuestionReply(replyHandler)
            Task { @MainActor in await self.replyWithCredential(reply) }
            return
        }
        if message["watchVoiceSync"] as? Bool == true {
            let reply = WatchQuestionReply(replyHandler)
            Task { @MainActor in
                self.phoneBecameActive()
                reply.send(self.phoneContext())
            }
            return
        }
        if let payload = message[WatchMessageHandoff.messageKey] as? [String: Any], let handoff = WatchMessageHandoff(payload: payload) {
            let reply = WatchQuestionReply(replyHandler)
            Task { @MainActor in reply.send(["status": await self.openFromWatch(handoff)]) }
            return
        }
        if let chunk = WatchQuestionChunk(metadata: message) {
            do {
                if let record = try questionStore?.receive(chunk), let owner = record.question.owner,
                   let status = try questionStore?.status(id: record.id, owner: owner) {
                    replyHandler(status.metadata)
                    Task { @MainActor in await self.receivedQuestion(record) }
                } else { replyHandler(["status": "superseded"]) }
            } catch {
                ListeningDiagnostics.shared.error("watch.question_chunk_failed", error)
                replyHandler(["status": "retry"])
            }
            return
        }
        replyHandler(["status": "unavailable", "notice": String(localized: "Update Impo on your watch to send voice messages.")])
    }
}

/// WCSession owns this reply callback; it is invoked once after the actor hop.
private final class WatchQuestionReply: @unchecked Sendable {
    private let callback: ([String: Any]) -> Void
    init(_ callback: @escaping ([String: Any]) -> Void) { self.callback = callback }
    func send(_ value: [String: Any]) { callback(value) }
}
#else
import Observation

@MainActor @Observable final class WatchBridge {
    func attach(_ listening: ListeningModel, model: AppModel) {}
    func authenticationRestored() {}
    func phoneBecameActive() {}
    func retryQuestions() {}
    #if DEBUG
    static func scheduleNotificationTest() async {}
    #endif
}
#endif
