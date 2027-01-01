import AVFoundation
import Foundation
import InstantClient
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
    private(set) var busy = false
    private(set) var handoffStatus: String?
    private(set) var removedOnPhone: String?
    private var waitingForPhone = false
    private var attempts: [String: Date] = [:]
    private var stopping = false
    private var transferRetry: Task<Void, Never>?
    /// Mirrors the paired iPhone's runtime Debug mode, including in release builds.
    private(set) var debugMode = false
    private(set) var questions: [StoredWatchQuestion] = []
    var questionError: String?
    var showingQuestion = false
    var conversationAlert: WatchConversationAlert?
    private var conversationReadMarks: [String: [String: Int]] = [:]
    private var conversationReadWrites: Set<String> = []
    private(set) var questionRecording: WatchQuestion?
    private(set) var questionStarting = false
    private var questionStartRequested = false
    private var questionSendTask: Task<Void, Never>?
    private var questionRetryTask: Task<Void, Never>?
    private var questionEndpointTask: Task<Void, Never>?
    private var questionDirect: (id: String, task: Task<Void, Never>)?
    private var rewindRequestedAt: Date?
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
    /// False while the account has not agreed to AI processing on iPhone (contracts/client-protocol.md, AI data consent);
    /// unknown counts as allowed, and the server still refuses the uploads.
    var aiAllowed: Bool { observedPhoneContext["aiConsent"] as? Bool ?? true }
    private var phoneContextReads = 0
    private var observedPhoneContext: [String: Any] {
        _ = phoneContextReads
        return WCSession.default.receivedApplicationContext
    }
    var automaticGrant: String? {
        let context = observedPhoneContext
        guard let owner = rewindAccount.recordingOwner, context["echoOwner"] as? String == owner,
              context["watchAuthReady"] as? Bool == true, aiAllowed,
              let grant = context["deviceNoteGrant"] as? String,
              UUID(uuidString: grant)?.uuidString.lowercased() == grant else { return nil }
        return grant
    }
    static let aiOffMessage = String(localized: "Allow AI processing on iPhone to use Ask Impo.")
    /// The watch's own credential for the API; nil until the iPhone handed one over.
    private(set) var credential: WatchCredential? = WatchCredentialStore.load()
    private var uploader: WatchUploader?
    private var flushing: Task<Void, Never>?
    private var endsWaiting = false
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
                    _ = try? questionStore.finish(record.question, file: file)
                }
            }
        }
        do {
            let parent = try FileManager.default.url(for: .applicationSupportDirectory, in: .userDomainMask, appropriateFor: nil, create: true)
            store = try WatchRecordingStore(directory: parent.appendingPathComponent("LocalWatchRewinds", isDirectory: true))
            uploader = try WatchUploader(store: WatchRecordingStore())
        } catch { message = String(localized: "Couldn't open Rewind storage on this watch.") }
        WatchComplicationState.write(recording: nil); WidgetCenter.shared.reloadTimelines(ofKind: WatchComplicationState.kind)
        if WCSession.isSupported() { WCSession.default.delegate = self; WCSession.default.activate() }
        UNUserNotificationCenter.current().delegate = self
        #if DEBUG && targetEnvironment(simulator)
        if let capture = WatchCapture.allCases.first(where: { ProcessInfo.processInfo.arguments.contains("--capture-" + $0.rawValue) }) {
            Task { [weak self] in
                try? await Task.sleep(for: .seconds(1))
                self?.open(capture)
            }
        }
        if ProcessInfo.processInfo.arguments.contains("--recording-smoke") {
            Task { [weak self] in
                try? await Task.sleep(for: .seconds(1))
                self?.start(length: 3600)
                try? await Task.sleep(for: .seconds(5))
                self?.stop()
                if let self, let store = self.store {
                    let snapshot: [String: Any] = ["message": self.message ?? "", "failure": self.lastFailure ?? "", "busy": self.busy]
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
    private func observeInterruptionNotifications() {
        #if compiler(>=6.4)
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
            return
        }
        #endif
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

    private func observeAudioSession() {
        observeInterruptionNotifications()
        audioObservers.append(NotificationCenter.default.addObserver(forName: AVAudioSession.mediaServicesWereResetNotification, object: nil, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { self?.recovery?.handle(.mediaServicesReset) }
        })
    }

    private func audioInterrupted() {
        // Ask Impo keeps its own rule: an interrupted clip is finished and kept.
        if questionRecording != nil { finishQuestion() } else { recovery?.handle(.interruptionBegan) }
    }

    func start(length: TimeInterval) { Task { await begin(length: length) } }

    @discardableResult func begin(length: TimeInterval) async -> String? {
        restorePaused()
        guard active == nil, questionRecording == nil, !questionStarting, !busy, [0, 3600, 7200, 10800, 28800].contains(length),
              let store else { return active == nil ? RewindCopy.startRefused : String(localized: "A Rewind is already on.") }
        guard let owner = rewindAccount.recordingOwner else {
            message = String(localized: "Open Impo on your iPhone to connect.")
            return message
        }
        let grant = automaticGrant
        busy = true; message = nil
        defer { busy = false; startQuestionIfRequested() }
        guard await AVAudioApplication.requestRecordPermission() else { message = String(localized: "Allow microphone access in Settings to use Rewind."); return message }
        let values = try? store.directory.resourceValues(forKeys: [.volumeAvailableCapacityKey])
        guard (values?.volumeAvailableCapacity ?? 0) > 32 * 1024 * 1024 else { message = String(localized: "Watch storage is low. Free some space and try again."); return message }
        guard !Task.isCancelled, owner == rewindAccount.recordingOwner else { return RewindCopy.startRefused }
        let date = Date()
        var recording = WatchRecording(startedAt: date, plannedEndAt: length > 0 ? date.addingTimeInterval(length) : .distantFuture,
                                       timeZone: TimeZone.current.identifier, owner: owner)
        recording.noteGrant = grant == automaticGrant ? grant : nil
        do {
            try store.save(recording)
            handoffStatus = nil
            UserDefaults.standard.removeObject(forKey: "watch.localRewind.received." + RewindHandoff.hash(Data(owner.utf8)))
            let audio = AVAudioSession.sharedInstance()
            try audio.setCategory(.record, mode: .default)
            try audio.setActive(true)
            active = recording; partSequence = 0
            try beginPart()
        } catch {
            active = nil; lastFailure = "\((error as NSError).domain):\((error as NSError).code) \(error.localizedDescription)"
            message = String(localized: "Couldn't start Rewind. Check microphone access and watch storage.")
            try? AVAudioSession.sharedInstance().setActive(false)
            try? close(recording.id)
            return message
        }
        recovery?.handle(.started)
        RewindEnergyMonitor.shared.setPhase("recording", sessionID: recording.id)
        WKInterfaceDevice.current().play(.start)
        // The end of a Rewind is told by a local alert when the wrist is down (stopOnItsOwn).
        Task { _ = try? await UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound]) }
        WatchComplicationState.write(recording: recording); WidgetCenter.shared.reloadTimelines(ofKind: WatchComplicationState.kind)
        startCheckpoints()
        return nil
    }

    private func startCheckpoints() {
        ticker?.cancel()
        ticker = Task { [weak self = self] in
            while !Task.isCancelled {
                try? await Task.sleep(for: .seconds(15))
                guard !Task.isCancelled, let self else { return }
                self.checkpoint()
            }
        }
    }

    private func restorePaused() {
        guard active == nil, !stopping, !busy, questionRecording == nil, !questionStarting,
              let store, let owner = rewindAccount.recordingOwner else { return }
        do {
            guard let record = try store.recordings().last(where: { !$0.complete && $0.owner == owner }),
                  record.plannedEndAt > Date(), !UserDefaults.standard.bool(forKey: "watch.localRewind.removed." + record.id)
            else { return }
            let saved = try Self.seal(record.id, store: store)
            guard !saved.parts.isEmpty else { try store.remove(record.id); return }
            active = saved
            partSequence = saved.parts.last?.sequence ?? 0
            recovery?.handle(.started)
            recovery?.handle(.recorderStopped)
            startCheckpoints()
        } catch { message = String(localized: "Rewind stopped because watch storage is unavailable.") }
    }

    /// A new file for the next part of the active recording.
    private func beginPart() throws {
        guard var recording = active, let store else { return }
        guard (try store.directory.resourceValues(forKeys: [.volumeAvailableCapacityKey]).volumeAvailableCapacity ?? 0) > 32 * 1024 * 1024 else {
            throw CocoaError(.fileWriteOutOfSpace)
        }
        let sequence = partSequence + 1, url = store.audio(recording.id, part: sequence)
        do {
            let next = try AVAudioRecorder(url: url, settings: [AVFormatIDKey: kAudioFormatMPEG4AAC,
                AVSampleRateKey: 16000, AVNumberOfChannelsKey: 1, AVEncoderBitRateKey: 24000])
            next.delegate = self
            next.isMeteringEnabled = meterTask != nil
            guard next.prepareToRecord() else { throw CocoaError(.fileWriteUnknown) }
            let start = Date()
            recording.openPart = .init(sequence: sequence, startedAt: start, endedAt: start)
            try store.save(recording)
            try FileManager.default.setAttributes([.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication], ofItemAtPath: url.path)
            guard next.record(forDuration: 240) else {
                recording.openPart = nil
                try store.save(recording)
                throw CocoaError(.fileWriteUnknown)
            }
            active = recording
            partSequence = sequence; recorder = next; partStartedAt = start
        } catch {
            // A part that never started leaves neither a file nor a gap in the numbering; a later attempt reuses it.
            try? store.removeAudio(recording.id, part: sequence)
            throw error
        }
    }


    private func finishPart() {
        guard let recording = active, let recorder, let store else { return }
        recorder.stop()
        self.recorder = nil
        partStartedAt = nil
        do {
            let saved = try Self.seal(recording.id, store: store)
            partSequence = saved.parts.last?.sequence ?? 0
            active = saved
        } catch {
            message = String(localized: "Rewind stopped because watch storage is unavailable.")
            if !stopping { stop() }
        }
    }

    private static func seal(_ id: String, store: WatchRecordingStore) throws -> WatchRecording {
        var recording = try store.recording(id)
        guard var part = recording.openPart else { return recording }
        let url = store.audio(id, part: part.sequence)
        let data = try Data(contentsOf: url)
        if !data.isEmpty {
            let file = try AVAudioFile(forReading: url)
            guard file.processingFormat.sampleRate > 0, file.length >= 0 else { throw CocoaError(.fileReadCorruptFile) }
            if file.length > 0 {
                part.endedAt = part.startedAt.addingTimeInterval(Double(file.length) / file.processingFormat.sampleRate)
                part.byteCount = data.count
                part.checksum = RewindHandoff.hash(data)
                recording.parts.append(part)
            }
        }
        recording.openPart = nil
        try store.save(recording)
        if recording.parts.last?.sequence != part.sequence { try? store.removeAudio(id, part: part.sequence) }
        return recording
    }

    private func close(_ id: String) throws {
        guard let store else { return }
        var record = try Self.seal(id, store: store)
        guard !record.parts.isEmpty else { try store.remove(id); return }
        record.endedAt = max(record.startedAt, record.parts.last?.endedAt ?? Date())
        record.complete = true
        try store.save(record)
    }

    private func checkpoint() {
        guard let recording = active else { return }
        if Date() >= recording.plannedEndAt { endAtPlannedEnd(); return }
        guard pause == nil, let startedAt = partStartedAt else { sendRewinds(); return }
        guard let recorder, recorder.isRecording else { recovery?.handle(.recorderStopped); return }
        if recorder.currentTime >= Self.partSeconds || Date().timeIntervalSince(startedAt) >= Self.partSeconds {
            finishPart()
            guard active != nil else { return }
            do { try beginPart() }
            catch let error as CocoaError where error.code == .fileWriteOutOfSpace {
                stopOnItsOwn(String(localized: "Watch storage is low. Free some space and try again."))
                return
            } catch { recovery?.handle(.recorderStopped); return }
            sendRewinds()
        }
    }
    private func endAtPlannedEnd() {
        guard let recording = active else { return }
        let hours = Int((recording.plannedEndAt.timeIntervalSince(recording.startedAt) / 3600).rounded())
        let length = String(localized: "\(hours) hours")
        stopOnItsOwn(String(localized: "Rewind stopped after \(String(describing: length))."), reason: .duration, alert: (String(localized: "Rewind saved"), String(localized: "It stopped after the \(String(describing: length)) you chose.")))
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
        sendRewinds()
        guard WKApplication.shared().applicationState != .active else { return }
        let content = UNMutableNotificationContent()
        content.title = String(localized: "Rewind paused")
        content.body = String(localized: "Audio was interrupted. Saved audio is kept. Open Impo to resume or stop.")
        content.sound = .default
        UNUserNotificationCenter.current().add(UNNotificationRequest(identifier: Self.pausedAlert, content: content, trigger: nil))
    }

    private static let pausedAlert = "impo.rewind.paused"

    /// Starts audio again and records the next part of the same session. False leaves the Rewind paused.
    private func resumeCapture() -> Bool {
        guard let recording = active else { return false }
        guard recorder == nil else { return true }
        // Never record more of one account's Rewind after the iPhone moved to another account.
        guard rewindAccount.mayContinue(recordingOwnedBy: recording.owner) else { endRewindForAccountChange(); return false }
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

    private func endRewindIfAccountChanged() {
        guard let active, !rewindAccount.mayContinue(recordingOwnedBy: active.owner) else { return }
        endRewindForAccountChange()
    }

    private func endRewindForAccountChange() {
        ListeningDiagnostics.shared.record("watch.rewind.account_changed", ["sessionId": active?.id ?? "none"])
        stopOnItsOwn(String(localized: "Rewind stopped because the account on your iPhone changed."))
    }

    /// The person tapped Resume on a paused Rewind.
    func resume() { recovery?.handle(.userResume) }

    /// The app came to the front: the fallback for a resumption notice that never arrived.
    func sceneBecameActive() {
        sendRewinds()
        restorePaused()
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

    private func stopOnItsOwn(_ notice: String, reason: EchoSessionEndReason = .manual, alert: (title: String, body: String)? = nil) {
        guard stop(reason: reason, reportDropped: reason == .duration) else { return }
        message = notice
        guard WKApplication.shared().applicationState != .active else { return }
        let content = UNMutableNotificationContent()
        content.title = alert?.title ?? String(localized: "Rewind stopped")
        content.body = alert?.body ?? notice
        content.sound = .default
        UNUserNotificationCenter.current().add(UNNotificationRequest(identifier: "impo.rewind.stopped", content: content, trigger: nil))
    }

    @discardableResult func stop(reason: EchoSessionEndReason = .manual, reportDropped: Bool = true) -> Bool {
        guard active != nil, !stopping else { return false }
        stopping = true
        defer { stopping = false }
        // No pending resume may reopen this Rewind once it ends.
        recovery?.handle(.stopped)
        finishPart()
        guard let recording = active else { return false }
        active = nil; ticker?.cancel(); ticker = nil
        pause = nil; resuming = false
        UNUserNotificationCenter.current().removeDeliveredNotifications(withIdentifiers: [Self.pausedAlert])
        RewindEnergyMonitor.shared.setPhase("idle")
        try? AVAudioSession.sharedInstance().setActive(false)
        WatchComplicationState.write(recording: nil); WidgetCenter.shared.reloadTimelines(ofKind: WatchComplicationState.kind)
        do { try close(recording.id) }
        catch { message = String(localized: "Rewind stopped because watch storage is unavailable.") }
        WKInterfaceDevice.current().play(.stop)
        sendRewinds()
        return true
    }

    func refresh() {
        phoneContextReads += 1
        debugMode = WCSession.default.receivedApplicationContext["watchDebugMode"] as? Bool ?? false
        #if DEBUG && targetEnvironment(simulator)
        if ProcessInfo.processInfo.arguments.contains("--watch-debug-mode") { debugMode = true }
        #endif
        refreshQuestions()
        requestCredentialIfNeeded()
        syncConversationReads()
        restorePaused()
        sendRewinds()
        flushEnds()
    }


    private func sendRewinds() {
        guard let store else { return }
        let phone = WCSession.default
        transferRetry?.cancel()
        transferRetry = nil
        waitingForPhone = false
        removedOnPhone = nil
        handoffStatus = nil
        let currentOwner = rewindAccount.recordingOwner
        if phone.activationState == .activated {
            let allowed = currentOwner.map { RewindHandoff.hash(Data($0.utf8)) }
            for transfer in phone.outstandingFileTransfers {
                if let item = RewindHandoff.read(transfer.file.metadata, key: RewindHandoff.fileKey), item.owner != allowed { transfer.cancel() }
            }
            for transfer in phone.outstandingUserInfoTransfers {
                if let item = RewindHandoff.read(transfer.userInfo, key: RewindHandoff.finalKey), item.owner != allowed { transfer.cancel() }
            }
        }
        guard let owner = currentOwner else { return }
        let ownerHash = RewindHandoff.hash(Data(owner.utf8))
        let key = "watch.localRewind.received." + ownerHash
        do {
            let records = try store.recordings().filter { $0.owner == owner }
            for record in records where !record.complete && record.id != active?.id {
                if active == nil && !stopping && record.plannedEndAt > Date() { continue }
                do {
                    try close(record.id)
                    message = String(localized: "Recording interrupted. Saved audio will go to iPhone.")
                } catch { message = String(localized: "Rewind stopped because watch storage is unavailable.") }
            }
            let pending = try store.recordings().filter { $0.owner == owner && ($0.complete || $0.pendingParts > 0) }
            guard !pending.isEmpty else {
                if active == nil && UserDefaults.standard.bool(forKey: key) { handoffStatus = String(localized: "Delivered to iPhone") }
                return
            }
            waitingForPhone = true
            handoffStatus = String(localized: "Waiting for iPhone")
            defer {
                scheduleBackgroundRefreshIfNeeded()
                transferRetry = Task { [weak self] in
                    try? await Task.sleep(for: .seconds(90))
                    guard !Task.isCancelled else { return }
                    self?.sendRewinds()
                }
            }
            guard phone.activationState == .activated, phone.isCompanionAppInstalled,
                  phone.receivedApplicationContext["echoOwner"] as? String == owner,
                  phone.receivedApplicationContext["localRewindVersion"] as? Int == RewindHandoff.version else {
                handoffStatus = String(localized: "Waiting for iPhone. Open the latest Impo on both devices.")
                return
            }
            let outstanding = Set(phone.outstandingFileTransfers.compactMap {
                RewindHandoff.read($0.file.metadata, key: RewindHandoff.fileKey)?.key
            })
            let endings = Set(phone.outstandingUserInfoTransfers.compactMap {
                RewindHandoff.read($0.userInfo, key: RewindHandoff.finalKey)?.key
            })
            var slots = max(0, 8 - outstanding.count)
            for record in pending {
                if UserDefaults.standard.bool(forKey: "watch.localRewind.removed." + record.id) {
                    if record.complete { removedOnPhone = record.id }
                    continue
                }
                for part in record.parts where !part.uploaded {
                    guard slots > 0 else { break }
                    guard let item = RewindHandoff(record, part: part) else { throw CocoaError(.fileReadCorruptFile) }
                    guard !outstanding.contains(item.key), (attempts[item.key] ?? .distantPast).timeIntervalSinceNow < -60 else { continue }
                    let file = store.audio(record.id, part: part.sequence)
                    guard try file.resourceValues(forKeys: [.fileSizeKey]).fileSize == item.bytes else { throw CocoaError(.fileReadCorruptFile) }
                    phone.transferFile(file, metadata: try item.metadata(RewindHandoff.fileKey))
                    attempts[item.key] = Date()
                    slots -= 1
                }
                if let manifest = RewindHandoff(record, part: nil), !endings.contains(manifest.key),
                   (attempts[manifest.key] ?? .distantPast).timeIntervalSinceNow < -60 {
                    phone.transferUserInfo(try manifest.metadata(RewindHandoff.finalKey))
                    attempts[manifest.key] = Date()
                }
            }
        } catch {
            handoffStatus = String(localized: "Couldn’t send saved audio. Check watch storage.")
        }
    }

    private func accept(_ receipt: RewindHandoff, deleted: Bool) {
        guard let store, var recording = try? store.recording(receipt.id),
              let owner = recording.owner, rewindAccount.recordingOwner == owner,
              RewindHandoff.hash(Data(owner.utf8)) == receipt.owner else { return }
        let index = recording.parts.firstIndex { $0.sequence == receipt.sequence }
        guard receipt.sequence == 0 || index != nil, RewindHandoff(recording, part: index.map { recording.parts[$0] }) == receipt else { return }
        if deleted {
            UserDefaults.standard.set(true, forKey: "watch.localRewind.removed." + recording.id)
            if active?.id == recording.id { stop() }
            sendRewinds()
            return
        }
        do {
            attempts[receipt.key] = nil
            if let index {
                recording.parts[index].uploaded = true
                try store.save(recording)
                if active?.id == recording.id { active = recording }
                try store.removeAudio(recording.id, part: receipt.sequence)
                if recording.pendingParts == 0 { attempts[recording.id + "-0"] = nil }
            } else {
                guard recording.complete, recording.openPart == nil, receipt.count == recording.parts.count,
                      recording.pendingParts == 0 else { return }
                UserDefaults.standard.set(true, forKey: "watch.localRewind.received." + receipt.owner)
                for part in recording.parts { attempts[recording.id + "-" + String(part.sequence)] = nil }
                try store.removeAudio(recording.id)
                try store.remove(recording.id)
            }
            sendRewinds()
        } catch { message = String(localized: "Rewind stopped because watch storage is unavailable.") }
    }

    func discardRemoved(_ id: String) {
        guard removedOnPhone == id, let store, let record = try? store.recording(id), record.complete,
              record.owner == rewindAccount.recordingOwner else { return }
        do {
            try store.remove(id)
            UserDefaults.standard.removeObject(forKey: "watch.localRewind.removed." + id)
            sendRewinds()
        } catch { message = String(localized: "Couldn't open Rewind storage on this watch.") }
    }
    private func flushEnds() {
        guard flushing == nil, uploader != nil else { return }
        flushing = Task { [weak self] in
            await self?.flushEndsInBackground()
            self?.flushing = nil
        }
    }

    func flushEndsInBackground() async {
        restorePaused()
        sendRewinds()
        guard let uploader else { return }
        endsWaiting = await uploader.sendPendingEnds(credential: credential) > 0
        scheduleBackgroundRefreshIfNeeded()
    }

    private var directQuestionWaiting: Bool {
        questions.first.map { $0.direct == true && $0.needsDelivery } ?? false
    }

    func runBackgroundRefresh() async {
        refreshQuestions()
        if directQuestionWaiting, let latest = questions.first { sendQuestionDirectly(latest) }
        await questionDirect?.task.value
        await flushEndsInBackground()
    }

    func scheduleBackgroundRefreshIfNeeded() {
        guard active == nil, endsWaiting || directQuestionWaiting || waitingForPhone else { return }
        WKApplication.shared().scheduleBackgroundRefresh(withPreferredDate: Date().addingTimeInterval(120), userInfo: nil) { _ in }
    }

    private func discardCredential() {
        WatchCredentialStore.clear(); credential = nil; credentialRequest = nil
        requestCredentialIfNeeded()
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
        message = nil
        if let active, active.owner != received.owner { endRewindForAccountChange() }
        do {
            try WatchCredentialStore.save(received); credential = received
            syncConversationReads()
            sendRewinds()
            flushEnds()
        } catch { self.message = String(localized: "Couldn't keep the account connection. Open Impo on your iPhone to retry.") }
    }

    var accountStatus: String? {
        rewindAccount.recordingOwner == nil ? String(localized: "Open Impo on your iPhone to connect.") : nil
    }

    var conversationCredential: WatchCredential? {
        rewindAccount.credentialIsCurrent ? credential : nil
    }

    func conversationReadPosition(_ sessionID: String?, for credential: WatchCredential) -> Int? {
        guard let sessionID else { return nil }
        return conversationReadMarks[credential.owner]?[sessionID] ?? pendingConversationReads(for: credential)[sessionID]
    }

    func recordConversationRead(_ sequence: Int, sessionID: String, for credential: WatchCredential) {
        guard conversationCredential == credential,
              sequence > (conversationReadPosition(sessionID, for: credential) ?? 0) else { return }
        var pending = pendingConversationReads(for: credential)
        pending[sessionID] = sequence
        conversationReadMarks[credential.owner, default: [:]][sessionID] = sequence
        UserDefaults.standard.set(pending, forKey: conversationReadsKey(credential))
        syncConversationReads()
    }

    func syncConversationReads() {
        guard let credential = conversationCredential else { return }
        let client = InstantClient(baseURL: credential.api, bearerToken: credential.token)
        for (sessionID, sequence) in pendingConversationReads(for: credential) {
            let key = conversationReadsKey(credential) + "." + sessionID
            guard conversationReadWrites.insert(key).inserted else { continue }
            Task { [weak self] in
                guard let self else { return }
                do {
                    try Task.checkCancellation()
                    guard conversationCredential == credential else {
                        conversationReadWrites.remove(key)
                        return
                    }
                    _ = try await client.readSession(sessionId: sessionID, seq: sequence)
                } catch {
                    if (error as? InstantAPIError)?.statusCode != 404 {
                        conversationReadWrites.remove(key)
                        conversationError(error, for: credential)
                        return
                    }
                }
                conversationReadWrites.remove(key)
                var pending = pendingConversationReads(for: credential)
                if let saved = pending[sessionID], saved > sequence {
                    syncConversationReads()
                } else {
                    pending.removeValue(forKey: sessionID)
                    UserDefaults.standard.set(pending, forKey: conversationReadsKey(credential))
                }
            }
        }
    }

    private func pendingConversationReads(for credential: WatchCredential) -> [String: Int] {
        UserDefaults.standard.dictionary(forKey: conversationReadsKey(credential)) as? [String: Int] ?? [:]
    }

    private func conversationReadsKey(_ credential: WatchCredential) -> String {
        "impo.watch.pendingReads." + credential.owner
    }

    func conversationError(_ error: any Error, for failed: WatchCredential) {
        guard conversationCredential == failed else { return }
        switch error {
        case is InstantAuthorizationError, InstantClientError.unexpectedHTTPStatus(401):
            discardCredential()
        case let error as InstantAPIError where error.statusCode == 401:
            discardCredential()
        default:
            break
        }
    }

    func open(_ capture: WatchCapture) {
        switch capture {
        case .ask: openQuestion()
        case .rewind:
            guard questionRecording == nil, !questionStarting else { return }
            showingQuestion = false
            guard active == nil else { return }
            rewindRequestedAt = Date()
            startRewindIfRequested()
        }
    }

    func startRewindIfRequested() {
        guard let requested = rewindRequestedAt, WKApplication.shared().applicationState == .active else { return }
        rewindRequestedAt = nil
        guard Date().timeIntervalSince(requested) < 10 else { return }
        Task {
            if await begin(length: 0) != nil { WKInterfaceDevice.current().play(.failure) }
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
            guard allowed else { questionError = String(localized: "Allow microphone access in Settings to send voice messages."); return }
            guard showingQuestion else { return }
            guard active == nil else {
                return
            }
            do {
                guard let questionStore else { throw CocoaError(.fileWriteUnknown) }
                let values = try questionStore.directory.resourceValues(forKeys: [.volumeAvailableCapacityKey])
                guard (values.volumeAvailableCapacity ?? 0) > 4 * 1024 * 1024 else {
                    questionError = String(localized: "Watch storage is full. Free some space and try again."); return
                }
                let audio = AVAudioSession.sharedInstance()
                try audio.setCategory(.record, mode: .default)
                try audio.setActive(true)
                let last = try questionStore.allRecords().map { $0.question.createdAt }.max() ?? .distantPast
                let question = WatchQuestion(owner: owner, createdAt: max(Date(), last.addingTimeInterval(0.001)))
                let next = try AVAudioRecorder(url: questionStore.audio(question.id), settings: [AVFormatIDKey: kAudioFormatMPEG4AAC,
                    AVSampleRateKey: 16000, AVNumberOfChannelsKey: 1, AVEncoderBitRateKey: 24000])
                next.delegate = self
                next.isMeteringEnabled = true
                guard next.prepareToRecord() else { throw CocoaError(.fileWriteUnknown) }
                if try questionStore.begin(question) == nil { stopQuestionDelivery(keeping: question.id) }
                questionRecorder = next; questionRecording = question
                guard next.record(forDuration: WatchSpeechEndpoint.maximumSeconds) else { throw CocoaError(.fileWriteUnknown) }
                RewindEnergyMonitor.shared.setPhase("question", sessionID: question.id)
                refreshQuestions()
                WKInterfaceDevice.current().play(.start)
                finishQuestionAfterSpeech()
            } catch {
                questionRecorder?.stop(); questionRecorder = nil; questionRecording = nil
                questionError = String(localized: "Couldn't start the voice message. Check microphone access and watch storage.")
                try? AVAudioSession.sharedInstance().setActive(false)
            }
        }
    }

    func finishQuestion() {
        guard let question = questionRecording, let questionStore else { return }
        stopQuestionCapture()
        do {
            let file = questionStore.audio(question.id)
            guard let audio = try? AVAudioFile(forReading: file), audio.length > 0 else {
                questionError = String(localized: "No audio was captured. Try again."); return
            }
            if questions.first?.id != question.id { stopQuestionDelivery(keeping: question.id) }
            try questionStore.finish(question, file: file)
            WKInterfaceDevice.current().play(.stop)
            refreshQuestions()
        } catch { questionError = String(localized: "Couldn't finish saving. Your latest voice message remains on this watch.") }
    }

    private func stopQuestionDelivery(keeping id: String) {
        questionSendTask?.cancel(); questionSendTask = nil
        questionDirect?.task.cancel(); questionDirect = nil
        questionDeliveryStatus = nil; sendingQuestionToPhone = false
        cancelObsoleteQuestionTransfers(keeping: id)
    }

    private func stopQuestionCapture() {
        questionEndpointTask?.cancel(); questionEndpointTask = nil
        questionRecorder?.stop(); questionRecorder = nil; questionRecording = nil
        RewindEnergyMonitor.shared.setPhase("idle")
        try? AVAudioSession.sharedInstance().setActive(false)
    }

    private func finishQuestionAfterSpeech() {
        questionEndpointTask?.cancel()
        questionEndpointTask = Task { [weak self] in
            var endpoint = WatchSpeechEndpoint()
            while !Task.isCancelled {
                try? await Task.sleep(for: .seconds(WatchSpeechEndpoint.sampleSeconds))
                guard !Task.isCancelled, let self, let recorder = self.questionRecorder else { return }
                recorder.updateMeters()
                let seconds = recorder.currentTime
                let outcome = endpoint.add(level: Double(recorder.averagePower(forChannel: 0)), at: seconds)
                guard outcome != .listening else { continue }
                ListeningDiagnostics.shared.record("watch.question.endpoint", ["reason": String(describing: outcome),
                    "audioSeconds": String(format: "%.2f", seconds), "seconds": String(format: "%.2f", endpoint.speechSeconds),
                    "code": String(format: "%.0f", endpoint.threshold)])
                if outcome == .finished { self.finishQuestion() } else { self.discardQuestion(heardNothing: true) }
                return
            }
        }
    }

    func cancelQuestion() {
        discardQuestion()
        showingQuestion = false
    }

    private func discardQuestion(heardNothing: Bool = false) {
        guard let question = questionRecording, let questionStore else { return }
        stopQuestionCapture()
        do {
            try questionStore.discard(id: question.id)
            questions = try questionStore.allRecords()
            questionError = heardNothing ? String(localized: "Didn't hear anything. Nothing was sent.") : nil
        } catch { questionError = String(localized: "Couldn't delete the recording from this watch.") }
        WKInterfaceDevice.current().play(heardNothing ? .failure : .stop)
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
            let direct = try choosesDirectSend(latest)
            if !direct { startQuestionSync() }
            scheduleQuestionRefresh()
            guard latest.question.owner != nil, latest.question.owner == owner else { return }
            // A context update must never prevent the durable fallback file from queueing.
            try? WCSession.default.updateApplicationContext(latest.question.metadata)
            if direct { sendQuestionDirectly(latest); return }
            guard latest.isPending, questionDeliveryStatus == nil || questionDeliveryStatus?.phase == .receiving else { return }
            let queued = WCSession.default.outstandingFileTransfers.contains {
                $0.file.metadata.flatMap(WatchQuestion.init(metadata:))?.id == latest.id
            }
            if !queued { WCSession.default.transferFile(questionStore.audio(latest.id), metadata: latest.question.metadata) }
        } catch { questionError = String(localized: "Waiting to connect. Your latest voice message is saved on this watch.") }
    }

    private func choosesDirectSend(_ record: StoredWatchQuestion) throws -> Bool {
        if record.direct == true { return true }
        guard let questionStore, questionRecording == nil,
              WatchQuestionSender.canSend(record, credentialOwner: conversationCredential?.owner,
                  phoneReachable: WCSession.default.isReachable, phoneStatus: questionDeliveryStatus) else { return false }
        try questionStore.sendDirectly(id: record.id)
        questions = try questionStore.allRecords()
        questionSendTask?.cancel(); questionSendTask = nil
        questionDeliveryStatus = nil; sendingQuestionToPhone = false
        cancelObsoleteQuestionTransfers(keeping: nil)
        return true
    }

    private func sendQuestionDirectly(_ record: StoredWatchQuestion) {
        guard questionDirect == nil, record.needsDelivery, let questionStore, let owner = record.question.owner,
              let credential = conversationCredential, credential.owner == owner,
              let audio = try? questionStore.audioData(id: record.id, owner: owner) else { return }
        try? questionStore.setFailure(id: record.id, owner: owner, failure: nil)
        questionDeliveryStatus = try? questionStore.status(id: record.id, owner: owner)
        let client = InstantClient(baseURL: credential.api, bearerToken: credential.token)
        let task = Task { [weak self] in
            var failure: (any Error)?
            do { try await WatchQuestionSender.send(record.question, audio: audio, client: client) } catch { failure = error }
            self?.directSendEnded(record.id, owner: owner, credential: credential, error: failure)
        }
        questionDirect = (record.id, task)
        ProcessInfo.processInfo.performExpiringActivity(withReason: "Send a voice message") { expired in
            guard !expired else { return }
            let done = DispatchSemaphore(value: 0)
            Task { await task.value; done.signal() }
            _ = done.wait(timeout: .now() + 65)
        }
    }

    private func directSendEnded(_ id: String, owner: String, credential: WatchCredential, error: (any Error)?) {
        guard questionDirect?.id == id, let questionStore else { return }
        questionDirect = nil
        do {
            if let error {
                conversationError(error, for: credential)
                try questionStore.setFailure(id: id, owner: owner, failure: WatchQuestionSender.failure(error))
                if (error as? InstantAPIError)?.code == "ai_consent_required" { questionError = Self.aiOffMessage }
            } else if try questionStore.accept(id: id, owner: owner) {
                questionError = nil
                WKInterfaceDevice.current().play(.success)
            }
            questionDeliveryStatus = try questionStore.status(id: id, owner: owner)
            questions = try questionStore.allRecords()
        } catch { questionError = String(localized: "Couldn't finish saving. Your latest voice message remains on this watch.") }
        scheduleQuestionRefresh()
        if WKApplication.shared().applicationState != .active { scheduleBackgroundRefreshIfNeeded() }
    }

    private func applyPhoneContext(_ context: [String: Any]) {
        if let value = context["echoOwner"] as? String {
            let revision = context["watchOwnerRevision"] as? Double ?? 0
            if revision >= phoneOwnerRevision {
                let nextOwner = WatchQuestionAccount.owner(value)
                if nextOwner != phoneOwner || phoneOwnerRevision < 0 { credentialRequest = nil }
                phoneOwner = nextOwner; phoneOwnerRevision = revision
                requestCredentialIfNeeded()
                endRewindIfAccountChanged()
            }
        }
        if let status = WatchQuestionStatus(metadata: context) { applyQuestionStatus(status) }
    }

    private func applyQuestionStatus(_ status: WatchQuestionStatus) {
        guard let current = try? questionStore?.allRecords().first,
              current.id == status.id, current.question.owner == status.owner, current.direct != true else { return }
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

    func openOnPhone(_ handoff: WatchMessageHandoff) async -> Bool {
        guard WCSession.default.activationState == .activated, WCSession.default.isReachable else { return false }
        return await withCheckedContinuation { continuation in
            WCSession.default.sendMessage([WatchMessageHandoff.messageKey: handoff.payload], replyHandler: { @Sendable reply in
                continuation.resume(returning: reply["status"] as? String == "opened")
            }, errorHandler: { @Sendable _ in continuation.resume(returning: false) })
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
        if questions.first?.acceptedAt != nil { return String(localized: "Sent to Main Chat") }
        if sendingQuestionToPhone { return String(localized: "Sending to iPhone…") }
        switch questionDeliveryStatus?.phase {
        case .sending: return String(localized: "Sending to Main Chat…")
        case .signIn: return String(localized: "Sign in on your iPhone")
        case .noSpeech: return String(localized: "No speech recognized")
        case .rejected: return String(localized: "Couldn't send this voice message")
        case .waiting: return String(localized: "Waiting to send")
        default: return questions.first?.isPending == true ? String(localized: "Saved on this watch") : String(localized: "Ask Impo")
        }
    }

    var canRetryQuestion: Bool {
        questions.first?.isPending == true && questionDeliveryStatus?.phase != .noSpeech && questionDeliveryStatus?.phase != .rejected
    }

    var questionStatusDetail: String {
        if let record = questions.first, let bound = record.question.owner, bound != owner {
            return String(localized: "This voice message belongs to another account. Sign in to that account on your iPhone, or speak again.")
        }
        let direct = questions.first?.direct == true
        switch questionDeliveryStatus?.phase {
        case .sending: return direct ? String(localized: "Sending from this watch.") : String(localized: "Your iPhone has the voice message.")
        case .signIn: return String(localized: "Open Impo on your iPhone to sign in. Your voice message is saved.")
        case .noSpeech: return String(localized: "Try again and speak clearly.")
        case .rejected: return String(localized: "Your voice message is saved. Try again.")
        case .waiting where !direct: return String(localized: "Your iPhone will retry when online.")
        default: return owner == nil ? String(localized: "Open Impo on your iPhone to connect your account.") : String(localized: "Will send when connected.")
        }
    }

    private func questionReceived(_ id: String, owner: String) {
        do {
            guard try questionStore?.accept(id: id, owner: owner) == true else { return }
            questionError = nil
            for transfer in WCSession.default.outstandingFileTransfers where transfer.file.metadata.flatMap(WatchQuestion.init(metadata:))?.id == id { transfer.cancel() }
            if self.owner == owner { refreshQuestions(); WKInterfaceDevice.current().play(.success) }
        } catch { questionError = String(localized: "Sent to Main Chat. Couldn't update the saved status yet.") }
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
            if self.questionRecorder?.url == url { self.finishQuestion(); self.questionError = String(localized: "Voice message stopped. Check watch storage.") }
            else if self.recorder?.url == url { self.stopOnItsOwn(String(localized: "Rewind stopped. Check watch storage.")) }
        }
    }
    /// The end alert is posted only while the app is not active; with the wrist down the app can still be in front.
    nonisolated func userNotificationCenter(_ center: UNUserNotificationCenter, willPresent notification: UNNotification) async -> UNNotificationPresentationOptions {
        [.banner, .list, .sound]
    }
    nonisolated func userNotificationCenter(_ center: UNUserNotificationCenter, didReceive response: UNNotificationResponse) async {
        guard response.actionIdentifier == UNNotificationDefaultActionIdentifier,
              let alert = WatchConversationAlert(userInfo: response.notification.request.content.userInfo) else { return }
        await MainActor.run {
            let context = WCSession.default.receivedApplicationContext
            guard let registration = context["watchPushRegistration"] as? String,
                  alert.registrationID.lowercased() == registration.lowercased() else { return }
            conversationAlert = alert
        }
    }
    nonisolated func session(_ session: WCSession, activationDidCompleteWith activationState: WCSessionActivationState, error: Error?) { Task { @MainActor in self.refresh() } }
    nonisolated func session(_ session: WCSession, didReceiveApplicationContext applicationContext: [String: Any]) { Task { @MainActor in self.refresh() } }
    nonisolated func session(_ session: WCSession, didReceiveUserInfo userInfo: [String: Any]) {
        if let receipt = RewindHandoff.read(userInfo, key: RewindHandoff.ackKey) {
            Task { @MainActor in self.accept(receipt, deleted: false) }
            return
        }
        if let receipt = RewindHandoff.read(userInfo, key: RewindHandoff.deletedKey) {
            Task { @MainActor in self.accept(receipt, deleted: true) }
            return
        }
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
    nonisolated func sessionReachabilityDidChange(_ session: WCSession) { Task { @MainActor in self.refreshQuestions(); self.requestCredentialIfNeeded(); self.sendRewinds() } }
    nonisolated func session(_ session: WCSession, didFinish fileTransfer: WCSessionFileTransfer, error: Error?) {
        if RewindHandoff.read(fileTransfer.file.metadata, key: RewindHandoff.fileKey) != nil {
            Task { @MainActor in self.sendRewinds() }
            return
        }
        if fileTransfer.file.metadata?["rewindEnergyLog"] as? Bool == true {
            let succeeded = error == nil
            Task { @MainActor in
                self.sendingEnergyLogs = false
                self.energyLogStatus = succeeded ? String(localized: "Transferred to iPhone. Open Settings → Energy diagnostics and prepare a new export.") : String(localized: "Couldn't transfer logs. Try again when your iPhone is connected.")
            }
            return
        }
        if error != nil, let question = fileTransfer.file.metadata.flatMap(WatchQuestion.init(metadata:)) {
            Task { @MainActor in
                guard self.questions.first?.id == question.id, self.questions.first?.isPending == true,
                      self.questionDeliveryStatus == nil, !self.sendingQuestionToPhone else { return }
                self.questionError = String(localized: "Waiting to connect. Your latest voice message is saved on this watch.")
            }
        }
    }

    func sendEnergyLogs() {
        guard !sendingEnergyLogs else { return }
        guard WCSession.default.activationState == .activated else { energyLogStatus = String(localized: "Open Impo on your iPhone, then try again."); return }
        guard !WCSession.default.outstandingFileTransfers.contains(where: { $0.file.metadata?["rewindEnergyLog"] as? Bool == true }) else {
            energyLogStatus = String(localized: "Logs are queued for your iPhone."); return
        }
        sendingEnergyLogs = true
        Task {
            do {
                RewindEnergyMonitor.shared.sample(reason: "export")
                let url = try await ListeningDiagnostics.shared.export()
                WCSession.default.transferFile(url, metadata: ["rewindEnergyLog": true])
                energyLogStatus = String(localized: "Queued. Open Settings → Energy diagnostics on iPhone after delivery.")
            } catch { sendingEnergyLogs = false; energyLogStatus = String(localized: "Couldn't export logs. Try again.") }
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
