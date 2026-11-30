import AVFoundation
import Foundation
import Observation
import UserNotifications
import WatchConnectivity
import WatchKit
import WidgetKit

@MainActor @Observable
final class WatchSessionModel: NSObject, WCSessionDelegate, AVAudioRecorderDelegate, UNUserNotificationCenterDelegate {
    /// One recorder per process: the scene, the deep link handler and the Siri intent all drive the same session.
    static let shared = WatchSessionModel()
    private(set) var active: WatchRecording?
    private(set) var saved: [WatchRecording] = []
    private(set) var busy = false
    /// Mirrors the paired iPhone's runtime Debug mode, including in release builds.
    private(set) var debugMode = false
    private(set) var questions: [StoredWatchQuestion] = []
    var questionError: String?
    var showingQuestion = false
    private(set) var questionRecording: WatchQuestion?
    private(set) var questionStarting = false
    private var questionStartRequested = false
    private var questionSendTask: Task<Void, Never>?
    private var questionRetryTask: Task<Void, Never>?
    private var phoneOwner: String?
    private var phoneOwnerRevision: Double = -1
    private(set) var questionDeliveryStatus: WatchQuestionStatus?
    private(set) var sendingQuestionToPhone = false
    private var questionRecorder: AVAudioRecorder?
    var message: String?
    private var lastFailure: String?
    private(set) var sendingEnergyLogs = false
    private(set) var energyLogStatus: String?
    private var recorder: AVAudioRecorder?
    /// Microphone levels for the Rewind screen's waveform, oldest first, as `EchoWaveform` draws them.
    /// Sampled only while that screen is lit; read only by the waveform view.
    private(set) var levels = [UInt8](repeating: 0, count: 32)
    private var meterTask: Task<Void, Never>?
    private var store: WatchRecordingStore?
    private var questionStore: WatchQuestionStore?
    private var ticker: Task<Void, Never>?
    private var audioObservers: [NSObjectProtocol] = []
    /// Pauses and resumes the active Rewind when the system takes audio (WatchRewindInterruption.swift).
    @ObservationIgnored private var recovery: WatchRewindRecovery?
    /// Non-nil while the active Rewind is paused: the microphone is not recording.
    private(set) var pause: WatchRewindInterruptionPolicy.Pause?
    private(set) var resuming = false
    /// The part being recorded now: its number and when its file began.
    private var partSequence = 0
    private var partStartedAt: Date?
    static let partSeconds: TimeInterval = 30
    /// The account's plan as the iPhone last reported it (contracts/subscriptions.md); Rewinds over an hour need Pro.
    var isPro: Bool { WCSession.default.receivedApplicationContext["planPro"] as? Bool ?? false }
    /// False while the account has not agreed to AI processing on iPhone (contracts/client-protocol.md, AI data consent);
    /// unknown counts as allowed, and the server still refuses the uploads.
    var aiAllowed: Bool { WCSession.default.receivedApplicationContext["aiConsent"] as? Bool ?? true }
    static let aiOffMessage = "AI is off. Open Impo on your iPhone and allow AI processing to use Rewind and Ask Impo."
    static let freeMaxLength: TimeInterval = 3600
    /// The watch's own credential for the API; nil until the iPhone handed one over.
    private var uploadEpoch = UUID()
    private(set) var credential: WatchCredential? = WatchCredentialStore.load() {
        didSet { if oldValue != credential { uploadEpoch = UUID() } }
    }
    private var uploader: WatchUploader?
    private var draining: Task<Void, Never>?
    private(set) var uploadState: WatchUploader.Outcome = .idle
    private var credentialRequest: UUID?
    private var owner: String? {
        #if DEBUG && targetEnvironment(simulator)
        if ProcessInfo.processInfo.arguments.contains("--watch-question-fixture") { return "watch-question-test" }
        #endif
        if phoneOwnerRevision >= 0 { return phoneOwner }
        return WatchQuestionAccount.owner(WCSession.default.receivedApplicationContext["echoOwner"] as? String)
    }

    private var rewindAccount: WatchRewindAccount {
        let context = WCSession.default.receivedApplicationContext
        var currentOwner = owner
        // Read the latest delivered context even before its MainActor refresh callback runs.
        if let value = context["echoOwner"] as? String,
           (context["watchOwnerRevision"] as? Double ?? 0) >= phoneOwnerRevision {
            currentOwner = WatchQuestionAccount.owner(value)
        }
        return WatchRewindAccount(hasPhoneContext: phoneOwnerRevision >= 0 || context["echoOwner"] != nil,
            phoneOwner: currentOwner, credentialOwner: credential?.owner)
    }

    override init() {
        super.init()
        RewindEnergyMonitor.shared.start()
        questionStore = try? WatchQuestionStore()
        // A finalized clip can be recovered without waiting for a connection.
        if let questionStore, let records = try? questionStore.allRecords() {
            for record in records where record.audioDigest == nil && record.acceptedAt == nil {
                let file = questionStore.audio(record.id)
                if let audio = try? AVAudioFile(forReading: file), audio.length > 0 {
                    _ = try? questionStore.receive(record.question, file: file)
                }
            }
        }
        do {
            let store = try WatchRecordingStore(); self.store = store; uploader = WatchUploader(store: store)
            // A recording the process died in: the part being written is finished from what is on disk, and the session is complete.
            for var recording in try store.recordings() where !recording.complete {
                let next = (recording.parts.last?.sequence ?? 0) + 1
                let url = store.audio(recording.id, part: next)
                if let file = try? AVAudioFile(forReading: url), file.length > 0 {
                    let seconds = Double(file.length) / file.processingFormat.sampleRate
                    let startedAt = recording.parts.last?.endedAt ?? recording.startedAt
                    recording.parts.append(.init(sequence: next, startedAt: startedAt, endedAt: startedAt.addingTimeInterval(seconds)))
                } else { try? store.removeAudio(recording.id, part: next) }
                recording.endedAt = recording.parts.last?.endedAt ?? recording.startedAt; recording.complete = true
                if recording.parts.isEmpty { try store.remove(recording.id) } else { try store.save(recording) }
            }
            saved = try store.recordings()
        } catch { message = "Couldn't read a saved Rewind. It remains on this watch." }
        WatchComplicationState.write(recording: nil); WidgetCenter.shared.reloadTimelines(ofKind: WatchComplicationState.kind)
        if WCSession.isSupported() { WCSession.default.delegate = self; WCSession.default.activate() }
        UNUserNotificationCenter.current().delegate = self
        #if DEBUG && targetEnvironment(simulator)
        if ProcessInfo.processInfo.arguments.contains("--recording-smoke") {
            Task { [weak self] in
                try? await Task.sleep(for: .seconds(1))
                self?.start(length: 3600)
                try? await Task.sleep(for: .seconds(5))
                self?.stop()
                if let self, let store = self.store {
                    let snapshot: [String: Any] = ["message": self.message ?? "", "failure": self.lastFailure ?? "", "saved": self.saved.count, "busy": self.busy]
                    try? JSONSerialization.data(withJSONObject: snapshot).write(to: store.directory.appendingPathComponent("smoke-result.txt"), options: .atomic)
                }
            }
        }
        #endif
        recovery = WatchRewindRecovery(effects: .init(
            pauseCapture: { [weak self] reason in self?.pauseCapture(reason) },
            resume: { [weak self] in self?.resumeCapture() ?? false },
            endAtPlannedEnd: { [weak self] in self?.endAtPlannedEnd() },
            changed: { [weak self] in self?.recoveryChanged() },
            pastPlannedEnd: { [weak self] in self?.active.map { Date() >= $0.plannedEndAt } ?? false },
            log: { [weak self] event, fields in
                // Metadata only: the event, the policy phase, an attempt number and the session ID.
                var fields = fields
                if let id = self?.active?.id { fields["sessionId"] = id }
                ListeningDiagnostics.shared.record(event, fields)
            }))
        observeAudioSession()
    }

    /// watchOS 27 models an interruption as a system deactivation and a later resumption recommendation;
    /// earlier releases post began/ended. A deactivation the app asked for (Stop, a finished question) is ignored.
    /// The observers run on the main queue and act at once, without another hop, so a notice always applies
    /// to the Rewind that is active when it arrives, never to one started after a Stop.
    private func observeAudioSession() {
        if #available(watchOS 27.0, *) {
            audioObservers.append(NotificationCenter.default.addObserver(forName: AVAudioSession.didBecomeInactiveNotification, object: nil, queue: .main) { [weak self] notification in
                guard let context = notification.userInfo?[AVAudioSession.deactivationContextKey] as? AVAudioSession.DeactivationContext,
                      context.source == .system else { return }
                MainActor.assumeIsolated { self?.audioInterrupted() }
            })
            audioObservers.append(NotificationCenter.default.addObserver(forName: AVAudioSession.resumptionRecommendationNotification, object: nil, queue: .main) { [weak self] notification in
                guard let context = notification.userInfo?[AVAudioSession.resumptionContextKey] as? AVAudioSession.ResumptionContext else { return }
                let shouldResume = context.recommendation == .shouldResume
                MainActor.assumeIsolated { self?.recovery?.handle(.interruptionEnded(shouldResume: shouldResume)) }
            })
        } else {
            audioObservers.append(NotificationCenter.default.addObserver(forName: AVAudioSession.interruptionNotification, object: nil, queue: .main) { [weak self] notification in
                let type = notification.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt
                let options = AVAudioSession.InterruptionOptions(rawValue: notification.userInfo?[AVAudioSessionInterruptionOptionKey] as? UInt ?? 0)
                MainActor.assumeIsolated {
                    if type == AVAudioSession.InterruptionType.began.rawValue { self?.audioInterrupted() }
                    else if type == AVAudioSession.InterruptionType.ended.rawValue {
                        self?.recovery?.handle(.interruptionEnded(shouldResume: options.contains(.shouldResume)))
                    }
                }
            })
        }
        audioObservers.append(NotificationCenter.default.addObserver(forName: AVAudioSession.mediaServicesWereResetNotification, object: nil, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { self?.recovery?.handle(.mediaServicesReset) }
        })
    }

    private func audioInterrupted() {
        // Ask Impo keeps its own rule: an interrupted clip is finished and kept.
        if questionRecording != nil { finishQuestion() } else { recovery?.handle(.interruptionBegan) }
    }

    func start(length: TimeInterval) {
        guard active == nil, questionRecording == nil, !questionStarting, !busy, [3600, 7200, 10800, 28800].contains(length), let store else { return }
        guard aiAllowed else { message = Self.aiOffMessage; return }
        guard isPro || length <= Self.freeMaxLength else { message = "Rewinds longer than 1 hour are part of Impo Pro. Subscribe in Impo on your iPhone."; return }
        busy = true; message = nil
        Task {
            defer { busy = false; startQuestionIfRequested() }
            let allowed = await AVAudioApplication.requestRecordPermission()
            guard allowed else { message = "Allow microphone access in Settings to use Rewind."; return }
            do {
                let values = try store.directory.resourceValues(forKeys: [.volumeAvailableCapacityKey])
                guard (values.volumeAvailableCapacity ?? 0) > 32 * 1024 * 1024 else { message = "Watch storage is low. Sync saved Rewinds before starting a new one."; return }
                let audio = AVAudioSession.sharedInstance()
                try audio.setCategory(.record, mode: .default)
                try audio.setActive(true)
                let start = Date()
                let recording = WatchRecording(startedAt: start, plannedEndAt: start.addingTimeInterval(length), timeZone: TimeZone.current.identifier, owner: rewindAccount.recordingOwner)
                try store.save(recording)
                active = recording; partSequence = 0
                try beginPart()
                recovery?.handle(.started)
                RewindEnergyMonitor.shared.setPhase("recording", sessionID: recording.id)
                WKInterfaceDevice.current().play(.start)
                // The end of a Rewind is told by a local alert when the wrist is down (stopOnItsOwn).
                Task { _ = try? await UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound]) }
                WatchComplicationState.write(recording: recording); WidgetCenter.shared.reloadTimelines(ofKind: WatchComplicationState.kind)
                ticker?.cancel()
                self.ticker = Task { [weak self = self] in
                    while !Task.isCancelled {
                        try? await Task.sleep(for: .seconds(15))
                        guard !Task.isCancelled, let self else { return }
                        self.checkpoint()
                    }
                }
                drain()
            } catch { active = nil; lastFailure = "\((error as NSError).domain):\((error as NSError).code) \(error.localizedDescription)"; message = "Couldn't start Rewind. Check microphone access and watch storage."; try? AVAudioSession.sharedInstance().setActive(false) }
        }
    }

    /// A new file for the next part of the active recording.
    private func beginPart() throws {
        guard let recording = active, let store else { return }
        let sequence = partSequence + 1, url = store.audio(recording.id, part: sequence)
        do {
            let next = try AVAudioRecorder(url: url, settings: [AVFormatIDKey: kAudioFormatMPEG4AAC,
                AVSampleRateKey: 16000, AVNumberOfChannelsKey: 1, AVEncoderBitRateKey: 24000])
            next.delegate = self
            next.isMeteringEnabled = meterTask != nil
            guard next.prepareToRecord(), next.record() else { throw CocoaError(.fileWriteUnknown) }
            partSequence = sequence; recorder = next; partStartedAt = Date()
        } catch {
            // A part that never started leaves neither a file nor a gap in the numbering; a later attempt reuses it.
            try? store.removeAudio(recording.id, part: sequence)
            throw error
        }
    }

    /// Closes the part being written and records it; the audio stays on the watch until the server has it.
    private func finishPart() {
        guard var recording = active, let recorder, let store, let startedAt = partStartedAt else { return }
        recorder.stop(); self.recorder = nil; partStartedAt = nil
        let url = store.audio(recording.id, part: partSequence)
        if let file = try? AVAudioFile(forReading: url), file.length > 0 {
            let seconds = Double(file.length) / file.processingFormat.sampleRate
            recording.parts.append(.init(sequence: partSequence, startedAt: startedAt, endedAt: startedAt.addingTimeInterval(seconds)))
            RewindEnergyMonitor.shared.count("partsSaved")
        } else { try? store.removeAudio(recording.id, part: partSequence); partSequence -= 1 }
        do { try store.save(recording); active = try store.recording(recording.id) }
        catch { stopOnItsOwn("Rewind stopped because watch storage is unavailable.") }
    }

    private func checkpoint() {
        guard let recording = active else { return }
        // A paused Rewind keeps its planned end.
        if Date() >= recording.plannedEndAt { endAtPlannedEnd(); return }
        // While paused nothing records, so there is no part to rotate.
        guard pause == nil, let startedAt = partStartedAt else { return }
        // Without an interruption notice the system may still have stopped the recorder: say so and keep what
        // is saved, rather than show a Rewind that records nothing or quietly start another part.
        guard let recorder, recorder.isRecording else { recovery?.handle(.recorderStopped); return }
        if Date().timeIntervalSince(startedAt) >= Self.partSeconds {
            finishPart()
            guard active != nil else { return }
            // The next part may fail because the system took audio without a notice: pause, keep what is saved.
            do { try beginPart() } catch { recovery?.handle(.recorderStopped); return }
            drain()
        }
    }

    private func endAtPlannedEnd() {
        guard let recording = active else { return }
        let hours = Int((recording.plannedEndAt.timeIntervalSince(recording.startedAt) / 3600).rounded())
        let length = hours == 1 ? "1 hour" : "\(hours) hours"
        stopOnItsOwn("Rewind stopped after \(length). It is saved.", alert: ("Rewind saved", "It stopped after the \(length) you chose."))
    }

    /// The system took audio, or the recorder stopped: close the part being written (kept only when it is
    /// readable and not empty) and say that nothing is recording. The session stays open and keeps its ID.
    private func pauseCapture(_ reason: WatchRewindPauseReason) {
        finishPart()
        guard let recording = active else { return }
        levels = [UInt8](repeating: 0, count: 32)
        RewindEnergyMonitor.shared.setPhase("paused", sessionID: recording.id)
        // The complication shows Paused and only opens the app: no countdown, and no offer to start another Rewind.
        WatchComplicationState.write(recording: recording, paused: true); WidgetCenter.shared.reloadTimelines(ofKind: WatchComplicationState.kind)
        drain()
        guard WKApplication.shared().applicationState != .active else { return }
        let content = UNMutableNotificationContent()
        content.title = "Rewind paused"
        content.body = "Audio was interrupted. Saved audio is kept. Open Impo to resume or stop."
        content.sound = .default
        UNUserNotificationCenter.current().add(UNNotificationRequest(identifier: Self.pausedAlert, content: content, trigger: nil))
    }

    private static let pausedAlert = "impo.rewind.paused"

    /// Starts audio again and records the next part of the same session. False leaves the Rewind paused.
    private func resumeCapture() -> Bool {
        guard let recording = active else { return false }
        guard recorder == nil else { return true }
        // Never record more of one account's Rewind after the iPhone moved to another account.
        guard rewindAccount.mayContinue(recordingOwnedBy: recording.owner) else { endPausedRewindForAccountChange(); return false }
        let audio = AVAudioSession.sharedInstance()
        var activated = false
        do {
            try audio.setCategory(.record, mode: .default)
            try audio.setActive(true); activated = true
            try beginPart()
            guard recorder != nil else { throw CocoaError(.fileWriteUnknown) }
        } catch {
            lastFailure = "\((error as NSError).domain):\((error as NSError).code) \(error.localizedDescription)"
            ListeningDiagnostics.shared.error("watch.rewind.resume_error", error, ["sessionId": recording.id])
            if activated { try? audio.setActive(false) }
            return false
        }
        RewindEnergyMonitor.shared.setPhase("recording", sessionID: recording.id)
        WatchComplicationState.write(recording: active); WidgetCenter.shared.reloadTimelines(ofKind: WatchComplicationState.kind)
        UNUserNotificationCenter.current().removeDeliveredNotifications(withIdentifiers: [Self.pausedAlert])
        WKInterfaceDevice.current().play(.start)
        return true
    }

    private func recoveryChanged() {
        pause = recovery?.pause
        if case .resuming = recovery?.policy.phase { resuming = true } else { resuming = false }
        if pause != nil, message != nil { message = nil }
    }

    /// A paused Rewind whose account is no longer the iPhone's ends; its audio stays with its own account.
    private func endPausedRewindIfAccountChanged() {
        guard let active, pause != nil, !rewindAccount.mayContinue(recordingOwnedBy: active.owner) else { return }
        endPausedRewindForAccountChange()
    }

    private func endPausedRewindForAccountChange() {
        ListeningDiagnostics.shared.record("watch.rewind.account_changed", ["sessionId": active?.id ?? "none"])
        stopOnItsOwn("Rewind stopped because the account on your iPhone changed. Saved audio is kept.")
    }

    /// The person tapped Resume on a paused Rewind.
    func resume() { recovery?.handle(.userResume) }

    /// The app came to the front: the fallback for a resumption notice that never arrived.
    func sceneBecameActive() {
        guard let active else { return }
        if Date() >= active.plannedEndAt { endAtPlannedEnd(); return }
        recovery?.handle(.appBecameActive)
    }

    /// Turns the waveform's level sampling on while the Rewind screen is lit, and off otherwise.
    /// Four columns a second: enough to show that sound arrives, and a quarter of the iPhone meter's redraws.
    func meter(_ visible: Bool) {
        meterTask?.cancel(); meterTask = nil
        levels = [UInt8](repeating: 0, count: 32)
        recorder?.isMeteringEnabled = visible
        guard visible else { return }
        meterTask = Task { [weak self] in
            var smoothed = 0.0
            while !Task.isCancelled {
                try? await Task.sleep(for: .milliseconds(250))
                guard let self, !Task.isCancelled else { return }
                guard let recorder = self.recorder, recorder.isMeteringEnabled else { continue }
                recorder.updateMeters()
                let level = min(1, max(0, (Double(recorder.averagePower(forChannel: 0)) + 60) / 54))
                smoothed += (level - smoothed) * (level > smoothed ? 0.85 : 0.5)
                self.levels.removeFirst(); self.levels.append(UInt8((smoothed * 255).rounded()))
            }
        }
    }

    /**
     * A Rewind that stopped without the person's tap: its planned end, an interruption, a storage or recorder failure
     * (contracts/echo-sessions.md, End alert). The app shows the message; when the app is not in front, the wrist is
     * usually down, so a local alert says so with the system's tap. A failed save keeps its own message.
     */
    private func stopOnItsOwn(_ notice: String, alert: (title: String, body: String)? = nil) {
        guard active != nil else { return }
        let saved = stop()
        if saved { message = notice }
        guard WKApplication.shared().applicationState != .active else { return }
        let content = UNMutableNotificationContent()
        content.title = saved ? alert?.title ?? "Rewind stopped" : "Rewind stopped"
        content.body = saved ? alert?.body ?? notice : message ?? notice
        content.sound = .default
        UNUserNotificationCenter.current().add(UNNotificationRequest(identifier: "impo.rewind.stopped", content: content, trigger: nil))
    }

    /// Returns whether the Rewind was saved.
    @discardableResult func stop() -> Bool {
        guard active != nil, let store else { return false }
        // No pending resume may reopen this Rewind once it ends.
        recovery?.handle(.stopped)
        finishPart()
        guard var recording = active else { return false }
        active = nil; ticker?.cancel(); ticker = nil
        pause = nil; resuming = false
        UNUserNotificationCenter.current().removeDeliveredNotifications(withIdentifiers: [Self.pausedAlert])
        RewindEnergyMonitor.shared.setPhase("idle")
        try? AVAudioSession.sharedInstance().setActive(false)
        WatchComplicationState.write(recording: nil); WidgetCenter.shared.reloadTimelines(ofKind: WatchComplicationState.kind)
        do {
            if recording.parts.isEmpty { try store.remove(recording.id) }
            else { recording.endedAt = recording.parts.last!.endedAt; recording.complete = true; try store.save(recording) }
            WKInterfaceDevice.current().play(.stop)
            refresh()
            finishUploadBeforeSuspension()
            return true
        } catch { message = "Couldn't finish saving. Your audio remains on this watch."; return false }
    }

    func refresh() {
        debugMode = WCSession.default.receivedApplicationContext["watchDebugMode"] as? Bool ?? false
        #if DEBUG && targetEnvironment(simulator)
        if ProcessInfo.processInfo.arguments.contains("--watch-debug-mode") { debugMode = true }
        #endif
        refreshQuestions()
        guard let store else { return }
        saved = (try? store.recordings().filter(\.complete)) ?? []
        requestCredentialIfNeeded()
        drain()
    }

    /// One pass of the uploader; what stopped it is shown to the user. Runs again on the next change, scene activation or background refresh.
    /// At the planned end the wrist is usually down: without audio the app is suspended at once, so the
    /// last part and the end call would wait for the server's grace period. They finish under an expiring activity.
    private func finishUploadBeforeSuspension() {
        guard let draining else { return }
        ProcessInfo.processInfo.performExpiringActivity(withReason: "Send the end of this Rewind") { expired in
            guard !expired else { return }
            let done = DispatchSemaphore(value: 0)
            Task { await draining.value; done.signal() }
            _ = done.wait(timeout: .now() + 30)
        }
    }

    func drain(force: Bool = false) {
        guard let uploader, let store else { return }
        draining = Task { [weak self] in
            guard let self else { return }
            let credential = self.credential, epoch = self.uploadEpoch
            let outcome = await uploader.drain(credential: credential, force: force) { self.uploadIsCurrent(credential, epoch: epoch) }
            guard !Task.isCancelled else { return }
            guard self.uploadIsCurrent(credential, epoch: epoch) else {
                if self.uploadEpoch != epoch || self.credential != credential { self.drain(force: true) }
                return
            }
            self.saved = (try? store.recordings().filter(\.complete)) ?? []
            if outcome != .idle { self.uploadState = outcome }
            if outcome == .credentialRejected { WatchCredentialStore.clear(); self.credential = nil; self.credentialRequest = nil; self.requestCredentialIfNeeded() }
            if outcome == .progressed, self.saved.contains(where: { $0.pendingParts > 0 || !$0.closed }) { self.drain() }
            self.scheduleBackgroundRefreshIfNeeded()
        }
    }

    /// A background refresh: one uploader pass within the time the system allows, then the next refresh if parts remain.
    func drainInBackground() async {
        guard let uploader else { return }
        let credential = self.credential, epoch = uploadEpoch
        let outcome = await uploader.drain(credential: credential) { self.uploadIsCurrent(credential, epoch: epoch) }
        guard !Task.isCancelled else { return }
        guard uploadIsCurrent(credential, epoch: epoch) else {
            if uploadEpoch != epoch || self.credential != credential { drain(force: true) }
            return
        }
        if outcome != .idle { uploadState = outcome }
        saved = (try? store?.recordings().filter(\.complete)) ?? []
        scheduleBackgroundRefreshIfNeeded()
    }

    private func uploadIsCurrent(_ credential: WatchCredential?, epoch: UUID) -> Bool {
        guard epoch == uploadEpoch, self.credential == credential else { return false }
        return credential == nil ? !rewindAccount.hasPhoneContext : rewindAccount.credentialIsCurrent
    }

    /// Parts left after the app goes to the background are sent at the next refresh the system grants.
    func scheduleBackgroundRefreshIfNeeded() {
        guard active == nil, saved.contains(where: { $0.pendingParts > 0 || !$0.closed }) else { return }
        WKApplication.shared().scheduleBackgroundRefresh(withPreferredDate: Date().addingTimeInterval(120), userInfo: nil) { _ in }
    }

    /// The iPhone mints the watch's credential; it is asked for once per need and the reply is kept in the keychain.
    func requestCredentialIfNeeded() {
        guard rewindAccount.needsCredential, credentialRequest == nil, WCSession.default.activationState == .activated, WCSession.default.isReachable else { return }
        let requestID = UUID(); credentialRequest = requestID
        WCSession.default.sendMessage(["watchCredentialRequest": true], replyHandler: { @Sendable reply in
            let received = WatchCredential(message: reply)
            Task { @MainActor in
                guard self.credentialRequest == requestID else { return }
                self.credentialRequest = nil; self.receiveCredential(received)
            }
        }, errorHandler: { @Sendable _ in Task { @MainActor in
            if self.credentialRequest == requestID { self.credentialRequest = nil }
        } })
    }

    private func receiveCredential(_ received: WatchCredential?) {
        guard let received, rewindAccount.acceptsCredential(owner: received.owner) else { return }
        credentialRequest = nil
        guard received != credential else { return }
        do { try WatchCredentialStore.save(received); credential = received; self.message = nil; endPausedRewindIfAccountChanged(); drain(force: true) }
        catch { self.message = "Couldn't keep the account connection. Open Impo on your iPhone to retry." }
    }

    var uploadStatus: String? {
        if !rewindAccount.credentialIsCurrent { return "Open Impo on your iPhone to connect your account. Your Rewinds remain saved on this watch." }
        switch uploadState {
        case .waitingForConnection: return "Waiting for a connection. Rewinds are saved on this watch."
        case .credentialRejected: return "Reconnecting your account…"
        case .ownerUnknown: return "Some saved Rewinds have no verified account. Their audio remains on this watch."
        case .recoveryRequired: return "Some saved Rewinds need recovery. Their audio remains on this watch."
        default: return nil
        }
    }

    /// Every entry point requests capture; Siri may open us before the scene becomes active.
    func openQuestion() {
        guard aiAllowed else { message = Self.aiOffMessage; return }
        showingQuestion = true
        guard active == nil else {
            questionStartRequested = false
            return
        }
        questionStartRequested = true
        startQuestionIfRequested()
    }

    func startQuestionIfRequested() {
        guard questionStartRequested, WKApplication.shared().applicationState == .active else { return }
        guard !questionStarting, questionRecording == nil else { questionStartRequested = false; return }
        guard !busy else { return }
        questionStartRequested = false
        guard active == nil else {
            return
        }
        questionStarting = true; questionError = nil
        Task {
            defer { questionStarting = false }
            let allowed = await AVAudioApplication.requestRecordPermission()
            guard allowed else { questionError = "Allow microphone access in Settings to send voice messages."; return }
            guard showingQuestion else { return }
            guard active == nil else {
                return
            }
            do {
                guard let questionStore else { throw CocoaError(.fileWriteUnknown) }
                let values = try questionStore.directory.resourceValues(forKeys: [.volumeAvailableCapacityKey])
                guard (values.volumeAvailableCapacity ?? 0) > 4 * 1024 * 1024 else {
                    questionError = "Watch storage is full. Free some space and try again."; return
                }
                let audio = AVAudioSession.sharedInstance()
                try audio.setCategory(.record, mode: .default)
                try audio.setActive(true)
                let last = try questionStore.allRecords().map { $0.question.createdAt }.max() ?? .distantPast
                let question = WatchQuestion(owner: owner, createdAt: max(Date(), last.addingTimeInterval(0.001)))
                let next = try AVAudioRecorder(url: questionStore.audio(question.id), settings: [AVFormatIDKey: kAudioFormatMPEG4AAC,
                    AVSampleRateKey: 16000, AVNumberOfChannelsKey: 1, AVEncoderBitRateKey: 24000])
                next.delegate = self
                guard next.prepareToRecord() else { throw CocoaError(.fileWriteUnknown) }
                // Replace the previous pending clip only when local capture is ready.
                try questionStore.begin(question)
                questionSendTask?.cancel(); questionSendTask = nil
                questionDeliveryStatus = nil; sendingQuestionToPhone = false
                cancelObsoleteQuestionTransfers(keeping: question.id)
                questionRecorder = next; questionRecording = question
                guard next.record(forDuration: 120) else { throw CocoaError(.fileWriteUnknown) }
                RewindEnergyMonitor.shared.setPhase("question", sessionID: question.id)
                refreshQuestions()
                WKInterfaceDevice.current().play(.start)
            } catch {
                questionRecorder?.stop(); questionRecorder = nil; questionRecording = nil
                questionError = "Couldn't start the voice message. Check microphone access and watch storage."
                try? AVAudioSession.sharedInstance().setActive(false)
            }
        }
    }

    func finishQuestion() {
        guard let question = questionRecording, let questionStore else { return }
        questionRecorder?.stop(); questionRecorder = nil; questionRecording = nil
        RewindEnergyMonitor.shared.setPhase("idle")
        try? AVAudioSession.sharedInstance().setActive(false)
        do {
            let file = questionStore.audio(question.id)
            guard let audio = try? AVAudioFile(forReading: file), audio.length > 0 else {
                questionError = "No audio was captured. Try again."; return
            }
            try questionStore.receive(question, file: file)
            WKInterfaceDevice.current().play(.stop)
            refreshQuestions()
        } catch { questionError = "Couldn't finish saving. Your latest voice message remains on this watch." }
    }

    private func cancelObsoleteQuestionTransfers(keeping id: String?) {
        for transfer in WCSession.default.outstandingFileTransfers {
            if let question = transfer.file.metadata.flatMap(WatchQuestion.init(metadata:)), question.id != id { transfer.cancel() }
        }
        // Retire the old text outbox when upgrading from the dictation shortcut.
        for transfer in WCSession.default.outstandingUserInfoTransfers where transfer.userInfo["watchQuestion"] != nil { transfer.cancel() }
    }

    func refreshQuestions() {
        guard let questionStore else { return }
        do {
            applyPhoneContext(WCSession.default.receivedApplicationContext)
            if questionRecording == nil, let owner,
               let unbound = try questionStore.allRecords().first(where: { $0.question.owner == nil }) {
                try questionStore.bindOwner(id: unbound.id, owner: owner)
            }
            questions = try questionStore.allRecords()
            #if DEBUG && targetEnvironment(simulator)
            if ProcessInfo.processInfo.arguments.contains("--watch-question-fixture") { return }
            #endif
            guard WCSession.default.activationState == .activated else { return }
            let latest = questions.first
            cancelObsoleteQuestionTransfers(keeping: latest?.id)
            guard let latest else { return }
            startQuestionSync()
            scheduleQuestionRefresh()
            guard latest.question.owner != nil, latest.question.owner == owner else { return }
            // A context update must never prevent the durable fallback file from queueing.
            try? WCSession.default.updateApplicationContext(latest.question.metadata)
            guard latest.isPending, questionDeliveryStatus == nil || questionDeliveryStatus?.phase == .receiving else { return }
            let queued = WCSession.default.outstandingFileTransfers.contains {
                $0.file.metadata.flatMap(WatchQuestion.init(metadata:))?.id == latest.id
            }
            if !queued { WCSession.default.transferFile(questionStore.audio(latest.id), metadata: latest.question.metadata) }
        } catch { questionError = "Waiting to connect. Your latest voice message is saved on this watch." }
    }

    private func applyPhoneContext(_ context: [String: Any]) {
        if let value = context["echoOwner"] as? String {
            let revision = context["watchOwnerRevision"] as? Double ?? 0
            if revision >= phoneOwnerRevision {
                let nextOwner = WatchQuestionAccount.owner(value)
                if nextOwner != phoneOwner || phoneOwnerRevision < 0 { uploadEpoch = UUID(); credentialRequest = nil }
                phoneOwner = nextOwner; phoneOwnerRevision = revision
                requestCredentialIfNeeded()
                endPausedRewindIfAccountChanged()
            }
        }
        if let status = WatchQuestionStatus(metadata: context) { applyQuestionStatus(status) }
    }

    private func applyQuestionStatus(_ status: WatchQuestionStatus) {
        guard let current = try? questionStore?.allRecords().first,
              current.id == status.id, current.question.owner == status.owner else { return }
        if current.acceptedAt != nil, status.phase != .sent { return }
        if status.phase != .sent, let previous = questionDeliveryStatus, previous.id == status.id, previous.updatedAt > status.updatedAt { return }
        if status.phase == .sent {
            if (try? questionStore?.accept(id: status.id, owner: status.owner)) == true {
                cancelObsoleteQuestionTransfers(keeping: nil)
                questionError = nil; WKInterfaceDevice.current().play(.success)
            }
        }
        questionDeliveryStatus = status
    }

    private func startQuestionSync() {
        guard questionSendTask == nil, WCSession.default.activationState == .activated,
              WKApplication.shared().applicationState == .active,
              questions.first?.acceptedAt == nil, !questions.isEmpty else { return }
        let attempt = questions.first?.id
        questionSendTask = Task { [weak self] in
            guard let self else { return }
            defer { if self.questions.first?.id == attempt { self.questionSendTask = nil; self.sendingQuestionToPhone = false } }
            do {
                // This wakes the phone and refreshes account/status even before a file
                // transfer becomes eligible for background delivery.
                let reply = try await self.exchangeQuestionMessage(["watchVoiceSync": true])
                guard !Task.isCancelled else { return }
                if let revision = reply.ownerRevision {
                    self.applyPhoneContext(["echoOwner": reply.owner ?? "", "watchOwnerRevision": revision])
                }
                if let status = reply.status { self.applyQuestionStatus(status) }
                self.refreshQuestions()
                guard let record = self.questions.first, record.id == attempt, record.isPending,
                      self.questionRecording == nil, let owner = record.question.owner, owner == self.owner,
                      self.questionDeliveryStatus?.phase != .sent,
                      self.questionDeliveryStatus?.phase != .noSpeech,
                      self.questionDeliveryStatus?.phase != .rejected,
                      let audio = try self.questionStore?.audioData(id: record.id, owner: owner) else { return }
                self.sendingQuestionToPhone = true
                try await WatchQuestionLiveTransfer.send(record, audio: audio,
                    isCurrent: { self.questions.first?.id == record.id && self.owner == owner },
                    exchange: { chunk in
                        let reply = try await self.exchangeQuestionMessage(chunk.metadata)
                        guard let status = reply.status else { throw CocoaError(.fileWriteUnknown) }
                        return status
                    }, progress: { self.applyQuestionStatus($0) })
                self.questions = try self.questionStore?.allRecords() ?? []
                self.questionError = nil
            } catch {
                // The durable file queue remains active. A live failure never clears audio.
                if !Task.isCancelled, self.questions.first?.id == attempt { self.sendingQuestionToPhone = false }
            }
        }
    }

    private func scheduleQuestionRefresh() {
        guard questionRetryTask == nil, questions.first?.isPending == true else { return }
        questionRetryTask = Task { [weak self] in
            try? await Task.sleep(for: .seconds(15))
            guard !Task.isCancelled, let self else { return }
            self.questionRetryTask = nil
            if WKApplication.shared().applicationState == .active, self.questions.first?.isPending == true { self.refreshQuestions() }
        }
    }

    private func exchangeQuestionMessage(_ message: [String: Any]) async throws -> WatchQuestionPhoneReply {
        try await withCheckedThrowingContinuation { continuation in
            WCSession.default.sendMessage(message, replyHandler: { @Sendable reply in
                continuation.resume(returning: WatchQuestionPhoneReply(reply))
            }, errorHandler: { @Sendable error in continuation.resume(throwing: error) })
        }
    }

    var questionStatusTitle: String {
        if questions.first?.acceptedAt != nil { return "Sent to Main Chat" }
        if sendingQuestionToPhone { return "Sending to iPhone…" }
        switch questionDeliveryStatus?.phase {
        case .sending: return "Sending to Main Chat…"
        case .signIn: return "Sign in on your iPhone"
        case .noSpeech: return "No speech recognized"
        case .rejected: return "Couldn't send this voice message"
        case .waiting: return "Waiting to send"
        default: return questions.first?.isPending == true ? "Saved on this watch" : "Ask Impo"
        }
    }

    var canRetryQuestion: Bool {
        questions.first?.isPending == true && questionDeliveryStatus?.phase != .noSpeech && questionDeliveryStatus?.phase != .rejected
    }

    var questionStatusDetail: String {
        if let record = questions.first, let bound = record.question.owner, bound != owner {
            return "This voice message belongs to another account. Sign in to that account on your iPhone, or speak again."
        }
        switch questionDeliveryStatus?.phase {
        case .sending: return "Your iPhone has the voice message."
        case .signIn: return "Open Impo on your iPhone to sign in. Your voice message is saved."
        case .noSpeech: return "Try again and speak clearly."
        case .rejected: return "Your voice message is saved. Try again."
        case .waiting: return "Your iPhone will retry when online."
        default: return owner == nil ? "Open Impo on your iPhone to connect your account." : "Will send when connected."
        }
    }

    private func questionReceived(_ id: String, owner: String) {
        do {
            guard try questionStore?.accept(id: id, owner: owner) == true else { return }
            questionError = nil
            for transfer in WCSession.default.outstandingFileTransfers where transfer.file.metadata.flatMap(WatchQuestion.init(metadata:))?.id == id { transfer.cancel() }
            if self.owner == owner { refreshQuestions(); WKInterfaceDevice.current().play(.success) }
        } catch { questionError = "Sent to Main Chat. Couldn't update the saved status yet." }
    }
    nonisolated func audioRecorderDidFinishRecording(_ recorder: AVAudioRecorder, successfully flag: Bool) {
        let url = recorder.url
        Task { @MainActor in
            // A delayed callback from a stopped Rewind must not stop its replacement voice clip.
            if self.questionRecorder?.url == url { self.finishQuestion() }
            // The app stops its own parts after clearing `recorder`, so the current recorder finishing is unexpected.
            else if self.recorder?.url == url { self.recovery?.handle(.recorderStopped) }
            // A part the app rotated out: nothing to do, the next part is already recording.
        }
    }
    nonisolated func audioRecorderEncodeErrorDidOccur(_ recorder: AVAudioRecorder, error: Error?) {
        let url = recorder.url
        Task { @MainActor in
            if self.questionRecorder?.url == url { self.finishQuestion(); self.questionError = "Voice message stopped. Check watch storage." }
            else if self.recorder?.url == url { self.stopOnItsOwn("Rewind stopped. Check watch storage.") }
        }
    }
    /// The end alert is posted only while the app is not active; with the wrist down the app can still be in front.
    nonisolated func userNotificationCenter(_ center: UNUserNotificationCenter, willPresent notification: UNNotification) async -> UNNotificationPresentationOptions {
        [.banner, .list, .sound]
    }
    nonisolated func session(_ session: WCSession, activationDidCompleteWith activationState: WCSessionActivationState, error: Error?) { Task { @MainActor in self.refresh() } }
    nonisolated func session(_ session: WCSession, didReceiveApplicationContext applicationContext: [String: Any]) { Task { @MainActor in self.refresh() } }
    nonisolated func session(_ session: WCSession, didReceiveUserInfo userInfo: [String: Any]) {
        if let id = userInfo["watchQuestionReceived"] as? String, let owner = userInfo["echoOwner"] as? String {
            Task { @MainActor in self.questionReceived(id, owner: owner) }
            return
        }
        // The iPhone hands the credential over durably, with or without a request.
        if let received = WatchCredential(message: userInfo) { Task { @MainActor in self.receiveCredential(received) } }
    }
    nonisolated func session(_ session: WCSession, didReceiveMessage message: [String: Any]) {
        if let received = WatchCredential(message: message) { Task { @MainActor in self.receiveCredential(received) }; return }
        if let status = WatchQuestionStatus(metadata: message) {
            Task { @MainActor in self.applyQuestionStatus(status); self.refreshQuestions() }
            return
        }
        guard let id = message["watchQuestionReceived"] as? String, let owner = message["echoOwner"] as? String else { return }
        Task { @MainActor in self.questionReceived(id, owner: owner) }
    }
    nonisolated func sessionReachabilityDidChange(_ session: WCSession) { Task { @MainActor in self.refreshQuestions(); self.requestCredentialIfNeeded() } }
    nonisolated func session(_ session: WCSession, didFinish fileTransfer: WCSessionFileTransfer, error: Error?) {
        if fileTransfer.file.metadata?["rewindEnergyLog"] as? Bool == true {
            let succeeded = error == nil
            Task { @MainActor in
                self.sendingEnergyLogs = false
                self.energyLogStatus = succeeded ? "Transferred to iPhone. Open Settings → Energy diagnostics and prepare a new export." : "Couldn't transfer logs. Try again when your iPhone is connected."
            }
            return
        }
        if error != nil, let question = fileTransfer.file.metadata.flatMap(WatchQuestion.init(metadata:)) {
            Task { @MainActor in
                guard self.questions.first?.id == question.id, self.questions.first?.isPending == true,
                      self.questionDeliveryStatus == nil, !self.sendingQuestionToPhone else { return }
                self.questionError = "Waiting to connect. Your latest voice message is saved on this watch."
            }
        }
    }

    func sendEnergyLogs() {
        guard !sendingEnergyLogs else { return }
        guard WCSession.default.activationState == .activated else { energyLogStatus = "Open Impo on your iPhone, then try again."; return }
        guard !WCSession.default.outstandingFileTransfers.contains(where: { $0.file.metadata?["rewindEnergyLog"] as? Bool == true }) else {
            energyLogStatus = "Logs are queued for your iPhone."; return
        }
        sendingEnergyLogs = true
        Task {
            do {
                RewindEnergyMonitor.shared.sample(reason: "export")
                let url = try await ListeningDiagnostics.shared.export()
                WCSession.default.transferFile(url, metadata: ["rewindEnergyLog": true])
                energyLogStatus = "Queued. Open Settings → Energy diagnostics on iPhone after delivery."
            } catch { sendingEnergyLogs = false; energyLogStatus = "Couldn't export logs. Try again." }
        }
    }
}

private struct WatchQuestionPhoneReply: Sendable {
    let owner: String?
    let ownerRevision: Double?
    let status: WatchQuestionStatus?
    init(_ value: [String: Any]) {
        owner = value["echoOwner"] as? String
        ownerRevision = value["watchAuthReady"] as? Bool == true ? value["watchOwnerRevision"] as? Double : nil
        status = WatchQuestionStatus(metadata: value)
    }
}
