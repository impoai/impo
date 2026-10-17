import AVFoundation
import Foundation
import InstantClient
import Observation
import UIKit
import Network

@MainActor @Observable
final class ListeningModel: NSObject {
    var isRecording = false
    var isStarting = false
    var isSpeaking = false
    let meter = EchoMeterPresentation()
    var isFinishing = false
    var isListening: Bool { listeningSessionID != nil }
    private(set) var pauseReason: String?
    private(set) var pausedAt: Date?
    var wifiOnly = false {
        didSet {
            if let scope { UserDefaults.standard.set(wifiOnly, forKey: "instant.listening.wifiOnly.\(scope)") }
            if oldValue != wifiOnly {
                lastAutomaticAttempt = .distantPast
                liveRetry.reset()
                RewindEnergyMonitor.shared.setContext(["wifiOnly": String(wifiOnly)])
                if uploading { retrySyncOnCompletion = true }
                else { Task { [weak self] in await self?.sync(force: false) } }
            }
        }
    }
    var locationEnabled = true {
        didSet {
            if let scope { UserDefaults.standard.set(locationEnabled, forKey: "impo.echo.location.\(scope)") }
            if !locationEnabled { locationReader.stop() }
            else if isRecording { locationReader.start(requestPermission: isAppActive()) }
            locationStatus = locationReader.status
            RewindEnergyMonitor.shared.setContext(["locationEnabled": String(locationEnabled)])
        }
    }
    var locationStatus = "Location is added while Rewind is on."
    var localSessions: [LocalEchoSession] = []
    let sessions = EchoSessionsModel()
    var sealedBatchCount = 0
    var uploadStatus: String {
        if wifiOnly && network != .wifi { return "Waiting for Wi-Fi · Rewinds saved on this iPhone" }
        if network == .offline { return "Offline · Rewinds saved on this iPhone" }
        if isRecording { return "Uploading while Rewind is on · notes are written live" }
        if uploading { return "Syncing Rewinds…" }
        return "Rewinds upload while they run. The summary is written when a Rewind ends."
    }
    var startedAt: Date?
    /// Every recording is a session with a length chosen at start; it ends on its own at `plannedEndAt`
    /// (contracts/echo-sessions.md).
    static let sessionLengths: [TimeInterval] = [3600, 7200, 10800, 28800]
    /// A Free account records up to an hour; longer lengths are part of Pro (contracts/subscriptions.md).
    static let freeMaxLength: TimeInterval = 3600
    var isPro = false
    /// Set when a Free user picked a Pro length, or the server refused one; the main view opens the paywall.
    var paywallRequested = false
    func allows(_ length: TimeInterval) -> Bool { isPro || length <= Self.freeMaxLength }
    var sessionLength: TimeInterval = 3600
    private(set) var plannedEndAt: Date?
    var showLengthPicker = false
    @ObservationIgnored private var plannedEndTask: Task<Void, Never>?
    var notice: String?
    var uploadError: String?
    var loadError: String?
    var selectedDate = Date()
    var segments: [ListeningSegment] = []
    let timeline = EchoTimelineModel()
    let notes = EchoNotesModel()
    var history: [ListeningSegment] = []
    var historyCursor: String?
    var historyLoaded = false
    var historyLoading = false
    var historyError: String?
    var historyNewerCursor: String?
    var historyDays: [ListeningDay] = []
    var historyCalendarError: String?
    var historyCalendarLoading = false
    var historyNavigationID = UUID()
    var historyBrowsingDate: String?
    @ObservationIgnored private var historyOperation: UUID?
    @ObservationIgnored private var calendarOperation: UUID?
    var activityNotice: String?
    var pending: [PendingRecording] = []
    var showIntroduction = false
    var hasConsent: Bool { scope.map { UserDefaults.standard.bool(forKey: "instant.listening.consent.\($0)") && UserDefaults.standard.bool(forKey: "impo.echo.locationExplained.\($0)") } ?? false }
    @ObservationIgnored private let locationReader: any EchoLocationReading
    @ObservationIgnored private let storageRoot: URL?
    @ObservationIgnored private var scope: String?
    @ObservationIgnored private var client: InstantClient?
    @ObservationIgnored private var store: ListeningStore?
    @ObservationIgnored private var capture: (any ListeningCaptureSession)?
    @ObservationIgnored private let captureFactory: (ListeningStore, @escaping @Sendable (ListeningCapture.Update) -> Void) -> any ListeningCaptureSession
    @ObservationIgnored private let requestPermission: () async -> Bool
    @ObservationIgnored private let isAppActive: () -> Bool
    @ObservationIgnored private var startAttempt = UUID()
    @ObservationIgnored private var automaticResumeAllowed = true
    @ObservationIgnored private var systemInterruptionActive = false
    @ObservationIgnored private var mediaServicesAvailable = true
    @ObservationIgnored private let resumeRetryDelays: [Duration]
    @ObservationIgnored private var preparation: Task<Void, Error>?
    @ObservationIgnored private var recovery: Task<Void, Never>?
    @ObservationIgnored private let networkMonitor = NWPathMonitor()
    @ObservationIgnored private var network = ListeningUploadPolicy.Network.offline
    @ObservationIgnored private var lastAutomaticAttempt = Date.distantPast
    @ObservationIgnored private var liveRetry = RewindUploadRetry()
    @ObservationIgnored private var audioSetupTimedOut = false
    @ObservationIgnored private var deactivation: Task<Void, Never>?
    @ObservationIgnored private var startTask: Task<Void, Never>?
    @ObservationIgnored private var resumeRetry: Task<Void, Never>?
    @ObservationIgnored private let vad = ListeningVAD()
    @ObservationIgnored private var timer: Timer?
    @ObservationIgnored private var observers: [NSObjectProtocol] = []
    @ObservationIgnored private var lastLogHeartbeat = Date.distantPast
    @ObservationIgnored private var uploading = false
    @ObservationIgnored private var retrySyncOnCompletion = false
    @ObservationIgnored private var retrySyncForced = false
    @ObservationIgnored private var generation = UUID()
    @ObservationIgnored private var captureGeneration = UUID()
    @ObservationIgnored private var retryRequested: Set<String> = []
    @ObservationIgnored private var deletedSegmentIDs: Set<String> = []
    @ObservationIgnored private let liveActivity = ListeningLiveActivity()
    private(set) var listeningSessionID: UUID?

    init(storageRoot: URL? = nil,
         captureFactory: @escaping (ListeningStore, @escaping @Sendable (ListeningCapture.Update) -> Void) -> any ListeningCaptureSession = { ListeningCapture(store: $0, update: $1) },
         requestPermission: @escaping () async -> Bool = { await AVAudioApplication.requestRecordPermission() },
         isAppActive: @escaping () -> Bool = { UIApplication.shared.applicationState == .active },
         locationReader: (any EchoLocationReading)? = nil,
         observeAudio: Bool = true, observeNetwork: Bool = true,
         resumeRetryDelays: [Duration] = [.seconds(1), .seconds(2), .seconds(4), .seconds(8), .seconds(15), .seconds(30)]) {
        self.storageRoot = storageRoot
        self.captureFactory = captureFactory
        self.requestPermission = requestPermission
        self.isAppActive = isAppActive
        self.locationReader = locationReader ?? (storageRoot == nil ? EchoLocationReader() : UnavailableEchoLocationReader())
        self.resumeRetryDelays = resumeRetryDelays
        super.init()
        if storageRoot == nil { ListeningBackgroundUpload.shared.reconnect() }
        UIDevice.current.isBatteryMonitoringEnabled = true
        if storageRoot == nil { RewindEnergyMonitor.shared.start() }
        networkMonitor.pathUpdateHandler = { [weak self] path in
            let network: ListeningUploadPolicy.Network = path.status != .satisfied ? .offline : path.usesInterfaceType(.wifi) ? .wifi : .cellular
            Task { @MainActor [weak self] in self?.networkChanged(network) }
        }
        if observeNetwork { networkMonitor.start(queue: DispatchQueue(label: "ai.impo.listening.network")) }
        ListeningIntentBridge.model = self
        liveActivity.clearOrphans()
        if observeAudio { observeAudioSession() }
    }

    private func observeAudioSession() {
        if #available(iOS 27.0, *) {
            observers.append(NotificationCenter.default.addObserver(forName: AVAudioSession.didBecomeInactiveNotification, object: nil, queue: .main) { [weak self] notification in
                guard let context = notification.userInfo?[AVAudioSession.deactivationContextKey] as? AVAudioSession.DeactivationContext,
                      context.source == .system else { return } // Ignore our own stop/deactivation.
                Task { @MainActor [weak self] in self?.audioInterrupted() }
            })
            observers.append(NotificationCenter.default.addObserver(forName: AVAudioSession.resumptionRecommendationNotification, object: nil, queue: .main) { [weak self] notification in
                guard let context = notification.userInfo?[AVAudioSession.resumptionContextKey] as? AVAudioSession.ResumptionContext else { return }
                let shouldResume = context.recommendation == .shouldResume
                Task { @MainActor [weak self] in self?.audioInterruptionEnded(shouldResume: shouldResume) }
            })
        } else {
            observers.append(NotificationCenter.default.addObserver(forName: AVAudioSession.interruptionNotification, object: nil, queue: .main) { [weak self] notification in
                let type = notification.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt
                let options = AVAudioSession.InterruptionOptions(rawValue: notification.userInfo?[AVAudioSessionInterruptionOptionKey] as? UInt ?? 0)
                Task { @MainActor [weak self] in
                    if type == AVAudioSession.InterruptionType.began.rawValue { self?.audioInterrupted() }
                    else if type == AVAudioSession.InterruptionType.ended.rawValue { self?.audioInterruptionEnded(shouldResume: options.contains(.shouldResume)) }
                }
            })
        }
        observers.append(NotificationCenter.default.addObserver(forName: AVAudioSession.routeChangeNotification, object: nil, queue: .main) { [weak self] notification in
            let reason = notification.userInfo?[AVAudioSessionRouteChangeReasonKey] as? UInt
            Task { @MainActor [weak self] in self?.audioRouteChanged(reason: reason) }
        })
        observers.append(NotificationCenter.default.addObserver(forName: AVAudioSession.mediaServicesWereLostNotification, object: nil, queue: .main) { [weak self] _ in
            Task { @MainActor [weak self] in self?.audioServicesLost() }
        })
        observers.append(NotificationCenter.default.addObserver(forName: AVAudioSession.mediaServicesWereResetNotification, object: nil, queue: .main) { [weak self] _ in
            Task { @MainActor [weak self] in
                self?.audioServicesReset()
            }
        })
        observers.append(NotificationCenter.default.addObserver(forName: UIApplication.didEnterBackgroundNotification, object:nil, queue:.main) { [weak self] _ in
            ListeningDiagnostics.shared.record("app.background")
            Task { @MainActor [weak self] in self?.capture?.setMeterForeground(false) }
        })
        observers.append(NotificationCenter.default.addObserver(forName: UIApplication.didBecomeActiveNotification, object: nil, queue: .main) { [weak self] _ in
            Task { @MainActor [weak self] in self?.resumeOnForeground() }
        })
    }

    func configure(scope newScope: String?, client: InstantClient?) {
        sessions.configure(scope: newScope, client: client)
        notes.configure(scope: newScope, client: client)
        timeline.configure(scope: newScope, client: client)
        guard newScope != scope else { self.client = client; return }
        stop()
        generation = UUID(); scope = newScope; self.client = client; store = nil
        liveRetry.reset()
        segments = []; pending = []; localSessions = []; notice = nil; uploadError = nil; loadError = nil
        history = []; historyCursor = nil; historyLoaded = false; historyLoading = false; historyError = nil
        historyNewerCursor = nil; historyDays = []; historyCalendarError = nil; historyCalendarLoading = false
        historyOperation = nil; calendarOperation = nil; historyBrowsingDate = nil; historyNavigationID = UUID()
        deletedSegmentIDs = []; retryRequested = []
        let savedLength = newScope.map { UserDefaults.standard.double(forKey: "impo.echo.sessionLength.\($0)") } ?? 0
        sessionLength = Self.sessionLengths.contains(savedLength) ? savedLength : 3600; showLengthPicker = false
        guard let newScope else { wifiOnly = false; return }
        wifiOnly = UserDefaults.standard.bool(forKey: "instant.listening.wifiOnly.\(newScope)")
        locationEnabled = UserDefaults.standard.object(forKey: "impo.echo.location.\(newScope)") as? Bool ?? true
        do {
            let storage = try ListeningStore(scope: newScope, root: storageRoot)
            store = storage
            let token = generation
            let previousStop = deactivation
            recovery = Task { [weak self] in
                await previousStop?.value
                let error = await Task.detached { () -> String? in
                    do {
                        for var item in try storage.recordings() where item.streaming == true && !item.ready {
                            try ListeningSegmentWriter.finalize(&item, store: storage)
                        }
                        try EchoSessionStore(store: storage).recover()
                        return nil
                    } catch { return "An interrupted Rewind is saved on this iPhone but couldn't be recovered yet." }
                }.value
                guard let self, token == self.generation else { return }
                if let error { self.uploadError = error }
                self.reloadPending()
            }
            // An OS termination cannot be resumed automatically. Recover finalized readable audio only.
            for var item in try storage.recordings() where !item.ready && item.streaming != true {
                if (item.requiresVAD == true || item.hasSpeech), let file = try? AVAudioFile(forReading: storage.audioURL(item.id)), file.length > 0 {
                    let duration = Double(file.length) / file.processingFormat.sampleRate
                    item.endedAt = item.startedAt.addingTimeInterval(min(duration, 600))
                    item.ready = true
                    try storage.save(item)
                } else { try storage.remove(item.id) }
                notice = "Rewind stopped when the app closed. Tap Rewind to start again."
            }
            reloadPending()
        } catch { notice = "Couldn't open saved Rewinds. Please restart Impo." }
    }

    func toggle() {
        if isListening || isStarting { stop(); return }
        if isFinishing { notice = "Finishing your last Rewind…"; return }
        guard client != nil, store != nil else { notice = "Sign in or connect your Impo server in Settings to use Rewind."; return }
        if !hasConsent { showIntroduction = true; return }
        showLengthPicker = true
    }

    /// Signed in with a server and consent given: a start from the watch can be honored.
    var canRecord: Bool { client != nil && store != nil && hasConsent && !isFinishing }

    /// The length menu's choice. The intro sheet starts with the current `sessionLength` instead.
    func start(length: TimeInterval) {
        guard Self.sessionLengths.contains(length) else { return }
        guard allows(length) else { showLengthPicker = false; paywallRequested = true; return }
        sessionLength = length; showLengthPicker = false
        if let scope { UserDefaults.standard.set(length, forKey: "impo.echo.sessionLength.\(scope)") }
        beginListening()
    }

    static func lengthLabel(_ length: TimeInterval) -> String {
        let hours = Int(length / 3600)
        return hours == 1 ? "1 hour" : "\(hours) hours"
    }
    /// The dialog label: Pro lengths carry a tag for a Free account.
    func lengthChoiceLabel(_ length: TimeInterval) -> String { Self.lengthLabel(length) + (allows(length) ? "" : " · Pro") }

    private func armPlannedEnd() {
        plannedEndTask?.cancel(); plannedEndTask = nil
        guard isListening, let deadline = plannedEndAt else { return }
        if checkPlannedEnd() { return }
        let sessionID = listeningSessionID
        plannedEndTask = Task { [weak self] in
            do { try await Task.sleep(for: .seconds(max(0, deadline.timeIntervalSinceNow))) } catch { return }
            guard let self, self.listeningSessionID == sessionID, self.plannedEndAt == deadline else { return }
            if !self.checkPlannedEnd() { self.armPlannedEnd() } // Wall clock may have changed.
        }
    }

    @discardableResult func checkPlannedEnd(now: Date = Date()) -> Bool {
        guard isListening, let deadline = plannedEndAt, now >= deadline else { return false }
        stop(reason: "Rewind stopped after \(Self.lengthLabel(sessionLength)).", endReason: .duration)
        return true
    }

    /// Account deletion discards this owner's queue; ordinary sign-out preserves it.
    func deleteLocalAccountData(scope deletedScope: String) async throws {
        if scope == deletedScope { configure(scope: nil, client: nil) }
        await deactivation?.value
        await recovery?.value
        let storage = try ListeningStore(scope: deletedScope, root: storageRoot)
        await ListeningBackgroundUpload.shared.cancelUploads(directory: storage.directory)
        if FileManager.default.fileExists(atPath: storage.directory.path) { try FileManager.default.removeItem(at: storage.directory) }
        for prefix in ["instant.listening.wifiOnly.", "instant.listening.consent.", "impo.echo.location.", "impo.echo.locationExplained.", "impo.echo.sessionLength.", "impo.echo.pendingEnds."] {
            UserDefaults.standard.removeObject(forKey: prefix + deletedScope)
        }
    }

    func agreeAndStart() {
        if let scope {
            UserDefaults.standard.set(true, forKey: "instant.listening.consent.\(scope)")
            UserDefaults.standard.set(true, forKey: "impo.echo.locationExplained.\(scope)")
        }
        showIntroduction = false
        beginListening()
    }

    private func beginListening() {
        guard !isStarting, !isListening, !isFinishing, client != nil, store != nil, isAppActive() else { return }
        guard !audioSetupTimedOut else { notice = "The microphone isn't responding. Restart Impo and try again."; return }
        let attempt = UUID(); startAttempt = attempt
        isStarting = true; notice = nil
        startTask = Task { [weak self] in await self?.start(attempt: attempt) }
    }

    private func start(attempt: UUID) async {
        defer { if startAttempt == attempt { isStarting = false } }
        let allowed = await requestPermission()
        // A permission sheet may still be dismissing. Initial recording requires
        // the foreground; resuming an existing interrupted session does not.
        for _ in 0..<40 where !isAppActive() {
            try? await Task.sleep(for: .milliseconds(50))
            if startAttempt != attempt || Task.isCancelled { return }
        }
        guard startAttempt == attempt, !Task.isCancelled, isAppActive() else { return }
        guard allowed else { notice = "Microphone access is off. Enable it in iPhone Settings → Impo to start listening."; return }
        let sessionID = UUID(); listeningSessionID = sessionID
        let started = Date(); startedAt = started; automaticResumeAllowed = true; systemInterruptionActive = false
        // A saved Pro length on an account that is Free now records the Free length instead of being refused.
        if !allows(sessionLength) { sessionLength = Self.freeMaxLength }
        let plannedEnd = started.addingTimeInterval(sessionLength); plannedEndAt = plannedEnd
        armPlannedEnd()
        do {
            guard let store else { return }
            try EchoSessionStore(store: store).save(LocalEchoSession(id: sessionID.uuidString.lowercased(), startedAt: started,
                plannedEndAt: plannedEnd, timeZone: TimeZone.current.identifier))
            reloadPending()
        } catch { stop(reason: "Couldn’t save this Rewind. Check iPhone storage."); return }
        announceSession(sessionID, startedAt: started, plannedEndAt: plannedEnd)
        await prepareCapture(sessionID: sessionID, attempt: attempt, resuming: false)
    }

    /// The server learns the session at start, before any of its audio (contracts/echo-sessions.md, Starting).
    /// A failed registration is retried by the live sync before its first upload; the manifest registration on stop repeats it.
    private func announceSession(_ id: UUID, startedAt: Date, plannedEndAt: Date) {
        guard let client, let store else { return }
        Task { [weak self] in _ = await self?.registerSession(id.uuidString.lowercased(), client: client, store: store) }
    }

    /// Registers the local session on the server once and remembers the receipt. False when the server could not be reached.
    private func registerSession(_ id: String, client: InstantClient, store: ListeningStore) async -> Bool {
        let sessionStore = EchoSessionStore(store: store)
        guard let session = try? sessionStore.sessions().first(where: { $0.id == id }) else { return false }
        if session.registered { return true }
        do {
            _ = try await client.startEchoSession(id: session.id, startedAt: session.startedAt, plannedEndAt: session.plannedEndAt, timeZone: session.timeZone, source: session.serverSource)
            // Stop or live sealing can update the file while registration awaits.
            guard var current = try sessionStore.sessions().first(where: { $0.id == id }) else { return false }
            current.registered = true
            try sessionStore.save(current)
            return true
        } catch let error as InstantAPIError where error.code == "subscription_required" {
            // The safety net behind the picker's gate: the server will never take this session's audio.
            ListeningDiagnostics.shared.error("session.start_failed", error, ["session": id])
            if listeningSessionID?.uuidString.lowercased() == id { stop(reason: "Rewinds longer than 1 hour are part of Impo Pro."); paywallRequested = true }
            return false
        } catch {
            ListeningDiagnostics.shared.error("session.start_failed", error, ["session": id])
            return false
        }
    }

    /// Only called for a session the user has already started. A paused session
    /// retains its identity even while the system owns the microphone.
    func resume() {
        automaticResumeAllowed = true; systemInterruptionActive = false
        beginResume()
    }

    private func resumeAutomatically() {
        guard automaticResumeAllowed, !systemInterruptionActive, mediaServicesAvailable else { return }
        beginResume()
    }

    private func beginResume(retryIndex: Int = 0) {
        if checkPlannedEnd() { return }
        guard isListening, !isRecording, !isStarting, let sessionID = listeningSessionID else { return }
        guard !audioSetupTimedOut else { pauseReason = "The microphone isn't responding. Restart Impo to continue."; return }
        automaticResumeAllowed = true
        resumeRetry?.cancel(); resumeRetry = nil
        let attempt = UUID(); startAttempt = attempt
        isStarting = true
        startTask = Task { [weak self] in
            guard let self else { return }
            await self.prepareCapture(sessionID: sessionID, attempt: attempt, resuming: true, retryIndex: retryIndex)
            if self.startAttempt == attempt { self.isStarting = false }
        }
    }

    private func prepareCapture(sessionID: UUID, attempt: UUID, resuming: Bool, retryIndex: Int = 0) async {
        do {
            await recovery?.value
            await deactivation?.value // Never overlap two engines or finish the old file after reactivation.
            try Task.checkCancellation()
            guard startAttempt == attempt, listeningSessionID == sessionID, let store else { return }
            if checkPlannedEnd() { return }
            let captureToken = UUID(); captureGeneration = captureToken
            var captureStore = store; captureStore.sessionId = sessionID.uuidString.lowercased()
            locationReader.prepare()
            captureStore.locationHistory = locationReader.history
            log("capture.starting", ["resuming":String(resuming),"attempt":String(retryIndex)])
            let next = captureFactory(captureStore) { [weak self] update in
                Task { @MainActor [weak self] in
                    guard let self, self.captureGeneration == captureToken else { return }
                    switch update {
                    case .speech(let speaking): self.isSpeaking = speaking
                    case .meter(let levels):
                        guard self.isRecording else { return }
                        if self.meter.levels != levels { self.meter.levels = levels }
                        self.liveActivity.setWaveform(levels, isSpeaking: self.isSpeaking)
                    case .saved:
                        self.reloadPending()
                        // A finished audio file uploads at once while recording, so the note grows as the conversation goes on.
                        if self.isRecording { Task { [weak self] in await self?.sync(force: false, live: true) } }
                    case .interrupted: self.audioInputChanged()
                    case .failed(let message): self.stop(reason: message)
                    }
                }
            }
            capture = next
            next.setMeterForeground(isAppActive())
            let preparing = Task.detached { try Task.checkCancellation(); try await next.start() }
            preparation = preparing
            try await listeningDeadline(preparing)
            // A delayed OS activation must not revive a stopped or interrupted attempt.
            guard startAttempt == attempt, listeningSessionID == sessionID, !Task.isCancelled else { return }
            if checkPlannedEnd() { return }
            preparation = nil
            if !resuming && !isAppActive() { stop(); return }
            let now = Date()
            if let pausedAt, let startedAt { self.startedAt = startedAt.addingTimeInterval(now.timeIntervalSince(pausedAt)) }
            else if !resuming { startedAt = now }
            pausedAt = nil; pauseReason = nil; isRecording = true; notice = nil
            if locationEnabled { locationReader.start(requestPermission: !resuming && isAppActive()) }
            locationStatus = locationReader.status
            log("capture.started", ["resuming":String(resuming)])
            RewindEnergyMonitor.shared.setPhase("recording", sessionID: sessionID.uuidString.lowercased())
            RewindEnergyMonitor.shared.setContext(["locationEnabled": String(locationEnabled)])
            if liveActivity.activity == nil {
                activityNotice = liveActivity.start(sessionID: sessionID, startedAt: startedAt ?? now)
            } else { liveActivity.setRecording(true, startedAt: startedAt) }
            ensureHeartbeat()
        } catch {
            guard startAttempt == attempt, listeningSessionID == sessionID else { return }
            ListeningDiagnostics.shared.error("capture.start_failed", error, ["attempt":String(retryIndex),"resuming":String(resuming)])
            if (error as? URLError)?.code == .timedOut { audioSetupTimedOut = true }
            let message = audioSetupTimedOut ? "The microphone isn't responding. Restart Impo to continue."
                : "Microphone still unavailable. We'll retry when audio becomes available or you return to Impo."
            if resuming {
                pause(reason: message)
                if retryIndex < resumeRetryDelays.count, !audioSetupTimedOut {
                    // Audio may still be releasing when the resumption notification
                    // arrives. Bounded retries only; a new interruption or Stop cancels them.
                    let retryAttempt = startAttempt
                    let delay = resumeRetryDelays[retryIndex]
                    resumeRetry = Task { [weak self] in
                        do { try await Task.sleep(for: delay) } catch { return }
                        guard let self, self.startAttempt == retryAttempt, self.listeningSessionID == sessionID,
                              self.automaticResumeAllowed, !self.systemInterruptionActive, self.mediaServicesAvailable else { return }
                        self.beginResume(retryIndex: retryIndex + 1)
                    }
                }
            }
            else { stop(reason: "Couldn't start the microphone. Close other apps that use the microphone and try again.") }
        }
    }

    func audioInterrupted() {
        log("audio.interrupted")
        guard isListening else { return }
        automaticResumeAllowed = true; systemInterruptionActive = true
        pause(reason: "Audio interrupted. Resumes automatically when available.", deactivateSession: false)
    }

    func audioInterruptionEnded(shouldResume: Bool) {
        log("audio.interruption_ended", ["shouldResume":String(shouldResume)])
        guard isListening, !isRecording else { return }
        systemInterruptionActive = false
        automaticResumeAllowed = shouldResume
        if shouldResume { resumeAutomatically() }
        else { pause(reason: "Audio is available. Tap Resume to continue.", deactivateSession: false) }
    }

    func resumeOnForeground() {
        log("app.foreground")
        if checkPlannedEnd() { return }
        capture?.setMeterForeground(true)
        guard automaticResumeAllowed else { return }
        // Foregrounding is the fallback for a missing end notification. A known
        // active system interruption still blocks route/watchdog-driven retries.
        systemInterruptionActive = false
        resumeAutomatically()
    }

    func audioInputChanged() {
        log("audio.input_changed")
        guard isListening, automaticResumeAllowed, !systemInterruptionActive, mediaServicesAvailable else { return }
        pause(reason: "Microphone changed. Reconnecting…")
        resumeAutomatically()
    }

    func audioRouteChanged(reason: UInt?) {
        log("audio.route_changed", ["reason":reason.map(String.init) ?? "unknown","route":AVAudioSession.sharedInstance().currentRoute.inputs.map { $0.portType.rawValue }.joined(separator:",")])
        guard let reason = reason.flatMap(AVAudioSession.RouteChangeReason.init(rawValue:)),
              [.oldDeviceUnavailable, .newDeviceAvailable, .routeConfigurationChange].contains(reason) else { return }
        if isRecording && reason == .oldDeviceUnavailable { audioInputChanged() }
        else if !isStarting { resumeAutomatically() }
    }

    func audioServicesLost() {
        log("audio.services_lost")
        mediaServicesAvailable = false
        pause(reason: "Audio is temporarily unavailable. Waiting to reconnect…", deactivateSession: false)
    }

    func audioServicesReset() {
        log("audio.services_reset")
        mediaServicesAvailable = true
        systemInterruptionActive = false
        guard isListening else { return }
        pause(reason: "Audio restarted. Reconnecting…", deactivateSession: false)
        resumeAutomatically()
    }

    func checkCaptureHealth() {
        if checkPlannedEnd() { return }
        locationStatus = locationReader.status
        diagnosticHeartbeat()
        if isRecording && capture?.isReceivingAudio == false { audioInputChanged() }
    }

    private func pause(reason: String, deactivateSession: Bool = true) {
        guard isListening else { return }
        if pausedAt == nil { pausedAt = Date() }
        pauseReason = reason
        haltCapture(deactivateSession: deactivateSession, syncAfter: false)
        RewindEnergyMonitor.shared.setPhase("paused", sessionID: listeningSessionID?.uuidString.lowercased())
        liveActivity.setRecording(false, startedAt: startedAt)
        ensureHeartbeat()
    }

    private func ensureHeartbeat() {
        guard timer == nil else { return }
        timer = Timer.scheduledTimer(withTimeInterval: 15, repeats: true) { [weak self] _ in
            Task { @MainActor [weak self] in
                guard let self, self.isListening else { return }
                self.checkCaptureHealth()
                self.liveActivity.heartbeat()
                if self.isRecording, !self.uploading, self.sealedBatchCount > 0 || !self.pending.isEmpty {
                    Task { [weak self] in await self?.sync(force: false, live: true) }
                }
            }
        }
        timer?.tolerance = 2
    }

    private func haltCapture(deactivateSession: Bool, syncAfter: Bool) {
        locationReader.stop()
        locationStatus = locationReader.status
        startAttempt = UUID(); captureGeneration = UUID()
        resumeRetry?.cancel(); resumeRetry = nil
        startTask?.cancel(); preparation?.cancel()
        isStarting = false; isRecording = false; isSpeaking = false; meter.reset()
        let previous = capture; capture = nil
        let preparing = preparation; preparation = nil
        let token = generation
        guard let previous else { return }
        isFinishing = true
        // Without live mic input iOS may suspend us. Finish accepted audio under
        // a finite background task; resumption waits only for local finalization.
        let background = UIApplication.shared.beginBackgroundTask(withName: "Save interrupted speech")
        deactivation = Task { [weak self] in
            defer { if background != .invalid { UIApplication.shared.endBackgroundTask(background) } }
            _ = await preparing?.result
            // An in-flight OS activation may finish after the interruption. In
            // that case explicitly release it so a cancelled attempt owns no audio.
            let finishingError = await previous.stop(deactivateSession: deactivateSession || preparing != nil)
            guard let self else { return }
            self.isFinishing = false
            guard token == self.generation else { return }
            if let finishingError { self.notice = finishingError }
            self.reloadPending()
            if syncAfter { Task { await self.sync() } }
        }
    }

    func stop(reason: String? = nil, endReason: EchoSessionEndReason = .manual) {
        log("capture.stop", ["reason":reason ?? "user", "end":endReason.rawValue])
        let hadSession = isListening || isStarting || capture != nil
        if hadSession { RewindEnergyMonitor.shared.setPhase("idle") }
        if let ending = listeningSessionID { endSession(ending, endedAt: Date(), reason: endReason) }
        listeningSessionID = nil; automaticResumeAllowed = false; systemInterruptionActive = false
        plannedEndTask?.cancel(); plannedEndTask = nil; plannedEndAt = nil
        haltCapture(deactivateSession: true, syncAfter: true)
        timer?.invalidate(); timer = nil
        startedAt = nil; pausedAt = nil; pauseReason = nil
        activityNotice = nil; liveActivity.end()
        if hadSession, let reason { notice = reason }
    }

    // The recording intent is local. Server registration happens only after capture finalization.
    private func endSession(_ id: UUID, endedAt: Date, reason: EchoSessionEndReason) {
        guard let store else { return }
        do {
            let sessions = EchoSessionStore(store: store)
            if var session = try sessions.sessions().first(where: { $0.id == id.uuidString.lowercased() }) {
                session.endedAt = endedAt; session.reason = reason
                try sessions.save(session)
            }
            reloadPending()
        } catch { uploadError = "Couldn’t finish saving this Rewind. Audio remains on this iPhone." }
    }

    func flushSessionEnds() { Task { await sync(force: false) } }

    func stopFromLiveActivity(sessionID: String) {
        // An old Lock Screen button must not stop a newer recording session.
        guard listeningSessionID?.uuidString == sessionID else { return }
        stop()
    }

    #if DEBUG
    /// UI/ActivityKit fixture only; never captures audio or pretends to test the microphone.
    func previewListeningActivity() {
        guard !isRecording else { return }
        startedAt = Date().addingTimeInterval(-65); isRecording = true
        let sessionID = UUID(); listeningSessionID = sessionID
        activityNotice = liveActivity.start(sessionID: sessionID, startedAt: startedAt!, isPreview: true)
        isSpeaking = !ProcessInfo.processInfo.arguments.contains("--preview-echo-quiet")
        meter.levels = isSpeaking ? [12, 24, 48, 80, 130, 185, 230, 196, 140, 92, 52, 28, 18, 38, 75, 126, 188, 248, 220, 178, 108, 60, 34, 68, 130, 205, 250, 210, 145, 82, 45, 24] : [UInt8](repeating: 0, count: 32)
        liveActivity.setWaveform(meter.levels, isSpeaking: isSpeaking)
        notice = "UI preview only · microphone is off."
    }
    #endif

    private func reloadPending() {
        do {
            localSessions = try store.map { try EchoSessionStore(store: $0).sessions().filter { !$0.synced }.reversed() } ?? []
            pending = try store?.recordings().filter(\.ready) ?? []
            sealedBatchCount = try store.map { try ListeningBatchStore(store:$0).batches().count } ?? 0
        }
        catch { uploadError = "Couldn't read saved Rewinds. They remain on this iPhone." }
    }

    func networkChanged(_ newNetwork: ListeningUploadPolicy.Network) {
        let changed = network != newNetwork
        network = newNetwork
        RewindEnergyMonitor.shared.setContext(["network": String(describing: newNetwork), "wifiOnly": String(wifiOnly)])
        if changed { log("network.changed", ["network":String(describing:newNetwork),"wifiOnly":String(wifiOnly)]) }
        guard changed, newNetwork != .offline else { return }
        // Reevaluate a saved queue as soon as connectivity returns. Batching and
        // Wi-Fi-only still apply, and this never changes microphone state.
        lastAutomaticAttempt = .distantPast
        liveRetry.reset()
        if uploading { retrySyncOnCompletion = true; return }
        Task { [weak self] in await self?.sync(force: false) }
    }

    func sync(force: Bool = true) async { await sync(force: force, live: false) }

    /// `live` uploads the recording session's finished audio while it records; otherwise completed sessions sync after capture ends.
    func sync(force: Bool, live: Bool) async {
        guard let client, let store else { return }
        if uploading { if !live { retrySyncOnCompletion = true; retrySyncForced = retrySyncForced || force }; return }
        let liveID = listeningSessionID?.uuidString.lowercased()
        if live { guard liveID != nil, isRecording else { return } }
        else { guard !isListening, !isStarting, !isFinishing else { return } }
        let entryToken = generation
        await recovery?.value
        guard entryToken == generation, !uploading, live ? (isRecording && listeningSessionID?.uuidString.lowercased() == liveID) : (!isListening && !isStarting && !isFinishing) else { return }
        uploading = true
        defer {
            uploading = false
            if retrySyncOnCompletion { let forced = retrySyncForced; retrySyncOnCompletion = false; retrySyncForced = false; Task { [weak self] in await self?.sync(force: forced) } }
        }
        if live, let liveID { await syncLive(liveID, client: client, store: store, force: force); return }
        let token = generation
        let batches = ListeningBatchStore(store:store)
        let background = UIApplication.shared.beginBackgroundTask(withName:"Save and sync speech batches")
        defer { if background != .invalid { UIApplication.shared.endBackgroundTask(background) } }
        do {
            // Finish legacy local VAD before sealing, including while offline.
            for var item in try store.recordings() where item.ready && item.requiresVAD == true {
                if item.speechAnalysis == nil {
                    item.speechAnalysis = try await vad.analyze(url:store.audioURL(item.id))
                    guard generation == token, !Task.isCancelled else { return }
                    item.hasSpeech = item.speechAnalysis?.hasSpeech == true
                    try store.save(item)
                }
                if !item.hasSpeech { try store.remove(item.id); log("segment.no_speech", ["segmentId":item.id]) }
            }
            let sessionStore = EchoSessionStore(store: store)
            let completed = try sessionStore.sessions().filter { !$0.synced && $0.endedAt != nil }
            _ = try batches.seal(completedSessionIDs: Set(completed.map(\.id)))
            let sealed = try batches.batches()
            // Freeze the complete part list before the first network request or receipt cleanup.
            for var session in completed where session.batchIds == nil {
                guard try !store.recordings().contains(where: { $0.listeningSessionId == session.id && !$0.ready }) else { continue }
                // Parts uploaded while recording are declared with the rest; the manifest is immutable from here.
                session.batchIds = Array(Set((session.liveBatchIds ?? []) + sealed.filter { $0.sessionId == session.id }.map(\.batchId))).sorted()
                try sessionStore.save(session)
            }
            reloadPending(); diagnosticHeartbeat()
            if wifiOnly && network != .wifi { return }
            if !force {
                guard network != .offline, Date().timeIntervalSince(lastAutomaticAttempt) >= 3 else { return }
            }
            lastAutomaticAttempt = Date()
            let readySessions = try sessionStore.sessions().filter { !$0.synced && $0.endedAt != nil && $0.batchIds != nil }
            guard !readySessions.isEmpty else { return }
            for session in readySessions {
                if session.source == "Recovered" {
                    do { _ = try await client.echoSession(id: session.id); continue }
                    catch let error as InstantAPIError where error.statusCode == 404 { }
                }
                _ = try await client.startEchoSession(id: session.id, startedAt: session.startedAt, plannedEndAt: session.plannedEndAt,
                    timeZone: session.timeZone, source: session.serverSource, batchIds: session.batchIds)
                var registered = session; registered.registered = true; try sessionStore.save(registered)
            }
            let readyIDs = Set(readySessions.map(\.id))
            for batch in try batches.batches() where readyIDs.contains(batch.sessionId) {
                guard try await upload(batch, client: client, store: store, batches: batches, token: token) else { return }
            }
            for var session in readySessions {
                guard generation == token else { return }
                _ = try await client.endEchoSession(id: session.id, endedAt: session.endedAt!, reason: session.reason)
                session.synced = true; try sessionStore.save(session)
            }
            if generation == token { uploadError = nil; reloadPending(); await sessions.refresh() }
        } catch {
            if generation == token, !Task.isCancelled {
                ListeningDiagnostics.shared.error("sync.deferred",error)
                uploadError = error is ListeningBatchError
                    ? "A Rewind exceeds the upload limit. It is saved on this iPhone; check Debug logs."
                    : "Your Rewind is saved on this iPhone. Sync will retry when a connection is available."
                reloadPending()
            }
        }
        if generation == token, historyLoaded { await refreshHistory(); await refreshHistoryCalendar() }
        if generation == token, timeline.loaded { await timeline.refresh() }
    }

    /// One batch to the server, then its audio leaves this iPhone. False when this sync was superseded.
    private func upload(_ batch: StoredListeningBatch, client: InstantClient, store: ListeningStore, batches: ListeningBatchStore, token: UUID) async throws -> Bool {
        guard generation == token, !Task.isCancelled else { return false }
        if wifiOnly && network != .wifi { return false }
        log("upload.started", ["batchId":batch.batchId,"sequence":String(batch.sequence),"segments":String(batch.segmentIDs.count),"bytes":String(batch.audioBytes)])
        RewindEnergyMonitor.shared.count("uploadAttempts")
        RewindEnergyMonitor.shared.count("uploadAudioBytes", by: batch.audioBytes)
        do {
            if storageRoot == nil {
                try await ListeningObjectUpload.sync(client: client, batch: batch, store: store, wifiOnly: wifiOnly) { request, file in
                    guard self.generation == token else { throw CancellationError() }
                    let pending = await ListeningBackgroundUpload.shared.hasPendingBatch(batch.batchId, objectUpload: true)
                    if pending || (!self.isAppActive() && !self.isRecording) {
                        try await ListeningBackgroundUpload.shared.uploadObject(request: request, batch: batch, store: store)
                    } else { try await ListeningObjectUpload.upload(request, file: file) }
                }
            } else {
                // Isolated local protocol fixtures retain their deterministic HTTP transport.
                let receipt = try await client.uploadListeningBatch(Data(contentsOf:batches.payloadURL(batch.batchId)), allowsCellularAccess: !wifiOnly)
                try batches.verify(receipt,for:batch)
                log("upload.receipt", ["batchId":batch.batchId,"sequence":String(batch.sequence),"status":"202"])
            }
        } catch let error as InstantAPIError where error.statusCode == 410 { }
        catch { RewindEnergyMonitor.shared.count("uploadFailures"); throw error }
        try batches.removeConfirmed(batch)
        guard generation == token else { return false }
        reloadPending()
        return true
    }

    /// While recording: seal the session's finished audio and upload it. The server refuses audio of a session it
    /// does not have, so the registration made at start is confirmed (or repeated) before the first part goes up.
    private func syncLive(_ sessionID: String, client: InstantClient, store: ListeningStore, force: Bool) async {
        // Check transport eligibility before scanning, sealing and reloading files.
        // Stop still seals offline sessions for durable recovery.
        if wifiOnly && network != .wifi { return }
        if !force { guard network != .offline, liveRetry.allowsAttempt(), Date().timeIntervalSince(lastAutomaticAttempt) >= 15 else { return } }
        let token = generation
        let batches = ListeningBatchStore(store: store)
        do {
            let sessionStore = EchoSessionStore(store: store)
            let sealed = try batches.seal(completedSessionIDs: [sessionID])
            if !sealed.isEmpty, var session = try sessionStore.sessions().first(where: { $0.id == sessionID }) {
                session.liveBatchIds = Array(Set((session.liveBatchIds ?? []) + sealed.map(\.batchId))).sorted()
                try sessionStore.save(session)
            }
            reloadPending()
            let pending = try batches.batches().filter { $0.sessionId == sessionID }
            guard !pending.isEmpty else { return }
            lastAutomaticAttempt = Date()
            let registered = await registerSession(sessionID, client: client, store: store)
            guard generation == token else { return }
            guard registered else { liveRetry.failed(); return }
            for batch in pending {
                guard try await upload(batch, client: client, store: store, batches: batches, token: token) else { return }
            }
            if generation == token { liveRetry.reset(); uploadError = nil; reloadPending() }
        } catch {
            if generation == token, !Task.isCancelled {
                ListeningDiagnostics.shared.error("sync.live_deferred", error)
                liveRetry.failed()
                reloadPending()
            }
        }
    }

    func retryBatch(_ id: String) async {
        do {
            try await client?.retryListeningBatch(id); retryRequested.insert(id); log("batch.retry_requested",["batchId":id])
            if historyLoaded { await refreshHistory() }
            timeline.poll(retrying: retryRequested)
        }
        catch { ListeningDiagnostics.shared.error("batch.retry_failed",error,["batchId":id]); loadError = "Couldn't request retry. Please try again." }
    }

    var diagnosticSummary: String {
        let receiving = capture?.isReceivingAudio == true
        return "Mic: \(isRecording ? (receiving ? "receiving audio" : "waiting for input") : isListening ? "paused" : "off")\nNetwork: \(network) · Wi-Fi only: \(wifiOnly)\nOn iPhone: \(pending.count) segments · \(sealedBatchCount) batches\n\(pauseReason ?? uploadError ?? "")"
    }
    func diagnosticHeartbeat() {
        guard Date().timeIntervalSince(lastLogHeartbeat) >= 60 else { return }
        lastLogHeartbeat = Date()
        RewindEnergyMonitor.shared.setContext(["recording": String(isRecording), "receivingAudio": String(capture?.isReceivingAudio == true),
            "pending": String(pending.count), "batches": String(sealedBatchCount), "locationEnabled": String(locationEnabled)])
        log("health.heartbeat", ["receivingAudio":String(capture?.isReceivingAudio == true),"speaking":String(isSpeaking),"network":String(describing:network),"pending":String(pending.count),"batches":String(sealedBatchCount),"oldestSeconds":String(Int(pending.first.map { Date().timeIntervalSince($0.startedAt) } ?? 0)),"battery":String(UIDevice.current.batteryLevel),"charging":String(UIDevice.current.batteryState.rawValue)])
    }
    private func log(_ event: String, _ fields: [String:String] = [:]) {
        var fields = fields; fields["sessionId"] = listeningSessionID?.uuidString.lowercased() ?? "none"; fields["recording"] = String(isRecording)
        ListeningDiagnostics.shared.record(event,fields)
    }

    func pollTranscripts() async {
        retryRequested.subtract(timeline.records.values.filter { $0.status != "failed" }.compactMap(\.batchId))
        timeline.poll(retrying: retryRequested)
        if segments.contains(where: { $0.status == "pending" || $0.status == "transcribing" }) { await refresh() }
        if historyLoaded && (!retryRequested.isEmpty || history.contains(where: { $0.status == "pending" || $0.status == "transcribing" })) { await refreshHistory() }
    }

    func refreshHistoryCalendar() async {
        guard let client, !historyCalendarLoading else { return }
        let token = generation, operation = UUID(); calendarOperation = operation; historyCalendarLoading = true
        defer { if calendarOperation == operation { historyCalendarLoading = false } }
        do {
            let calendar = try await client.listeningCalendar(timeZone: TimeZone.current.identifier)
            guard token == generation, calendarOperation == operation, !Task.isCancelled else { return }
            historyDays = calendar.days; historyCalendarError = nil
        } catch {
            if token == generation, !Task.isCancelled, !Self.historyCancelled(error) { historyCalendarError = "Couldn't load the date index. Tap to retry." }
        }
    }

    func jumpHistory(to day: String? = nil) async {
        guard let client else { return }
        let token = generation, operation = UUID(); historyOperation = operation; historyLoading = true; historyError = nil
        defer { if historyOperation == operation { historyLoading = false } }
        do {
            let before = day.flatMap { EchoDates.date($0) }.flatMap { EchoDates.calendar.date(byAdding: .day, value: 1, to: $0) }
            let page = try await client.listeningHistory(before: before)
            guard token == generation, historyOperation == operation, !Task.isCancelled else { return }
            history = page.segments.filter { !deletedSegmentIDs.contains($0.id) }
            historyCursor = page.nextCursor; historyNewerCursor = page.previousCursor
            historyLoaded = true; historyBrowsingDate = day; historyNavigationID = UUID()
            ListeningDiagnostics.shared.record("echo.jump", ["records": String(history.count), "dated": String(day != nil)])
        } catch {
            if token == generation, historyOperation == operation, !Task.isCancelled, !Self.historyCancelled(error) { historyError = "Couldn't open this part of Rewind. Try again." }
        }
    }

    func refreshHistory(reset: Bool = false) async {
        if reset { await jumpHistory(); await refreshHistoryCalendar(); return }
        guard !historyLoading, let client else { return }
        let token = generation, operation = UUID(); historyOperation = operation; historyLoading = true
        defer { if historyOperation == operation { historyLoading = false } }
        do {
            if historyNewerCursor != nil || historyBrowsingDate != nil {
                // Refresh the loaded window in place, including pending items away from the latest page.
                let ids = history.map(\.id)
                let updated = try await client.listeningRecords(ids: ids)
                guard token == generation, historyOperation == operation, !Task.isCancelled else { return }
                let returned = Set(updated.map(\.id))
                history.removeAll { !returned.contains($0.id) }; mergeHistory(updated)
            } else {
                let page = try await client.listeningHistory()
                guard token == generation, historyOperation == operation, !Task.isCancelled else { return }
                let incoming = page.segments.filter { !deletedSegmentIDs.contains($0.id) }
                let existingIDs = Set(history.map(\.id))
                let overlaps = incoming.contains { existingIDs.contains($0.id) }
                if !historyLoaded || page.nextCursor == nil || !overlaps {
                    history = incoming; historyCursor = page.nextCursor; historyNewerCursor = page.previousCursor
                } else { mergeHistory(incoming); trimHistory(keepingNewer: true) }
            }
            retryRequested.subtract(history.filter { $0.status != "failed" }.compactMap(\.batchId))
            historyLoaded = true; historyError = nil
        } catch {
            if token == generation, historyOperation == operation, !Task.isCancelled, !Self.historyCancelled(error) { historyError = "Couldn't refresh Rewind. Pull down to try again." }
        }
    }

    func loadMoreHistory(newer: Bool = false) async {
        guard !historyLoading, let client, let cursor = newer ? historyNewerCursor : historyCursor else { return }
        let token = generation, operation = UUID(); historyOperation = operation; historyLoading = true
        defer { if historyOperation == operation { historyLoading = false } }
        do {
            let page = try await client.listeningHistory(cursor: cursor, newer: newer)
            guard token == generation, historyOperation == operation, !Task.isCancelled else { return }
            mergeHistory(page.segments)
            if newer { historyNewerCursor = page.previousCursor }
            else { historyCursor = page.nextCursor }
            trimHistory(keepingNewer: newer); historyError = nil
            ListeningDiagnostics.shared.record("echo.page", ["records": String(page.segments.count), "window": String(history.count), "direction": newer ? "newer" : "older"])
        } catch {
            if token == generation, historyOperation == operation, !Task.isCancelled, !Self.historyCancelled(error) { historyError = "Couldn't load more of Rewind. Tap to retry." }
        }
    }

    private func trimHistory(keepingNewer: Bool) {
        // Keep only six pages of text; evicted rows stay reachable through server-issued cursors.
        guard history.count > 180 else { return }
        if keepingNewer, history[179].cursor != nil {
            history = Array(history.prefix(180)); historyCursor = history.last?.cursor
        } else if !keepingNewer, history[history.count - 180].cursor != nil {
            history = Array(history.suffix(180)); historyNewerCursor = history.first?.cursor
        }
    }

    private func mergeHistory(_ incoming: [ListeningSegment]) {
        let ids = Set(incoming.map(\.id))
        history = (incoming + history.filter { !ids.contains($0.id) }).filter { !deletedSegmentIDs.contains($0.id) }.sorted {
            $0.startedAt == $1.startedAt ? $0.id > $1.id : $0.startedAt > $1.startedAt
        }
    }

    private static func historyCancelled(_ error: Error) -> Bool {
        error is CancellationError || (error as? URLError)?.code == .cancelled
    }

    func refresh() async {
        guard let client else { return }
        let token = generation
        let day = Calendar.current.startOfDay(for: selectedDate)
        guard let next = Calendar.current.date(byAdding: .day, value: 1, to: day) else { return }
        do {
            let result = try await client.listeningSegments(from: day, to: next)
            guard token == generation, Calendar.current.isDate(day, inSameDayAs: selectedDate) else { return }
            segments = result.filter { !deletedSegmentIDs.contains($0.id) }; loadError = nil
        } catch {
            if token == generation, !Task.isCancelled { loadError = "Couldn't load Rewinds. Pull down to try again." }
        }
    }

    func labelLocation(_ segment: ListeningSegment, label: String?) async throws -> ListeningSegment {
        guard let client else { throw URLError(.notConnectedToInternet) }
        let token = generation
        let updated = try await client.setListeningLocationLabel(segment.id, label: label)
        guard token == generation, !deletedSegmentIDs.contains(segment.id) else { throw CancellationError() }
        timeline.update(updated)
        if let index = history.firstIndex(where: { $0.id == updated.id }) { history[index] = updated }
        if let index = segments.firstIndex(where: { $0.id == updated.id }) { segments[index] = updated }
        return updated
    }

    func reviewSpeakers(_ segment: ListeningSegment, review: EchoSpeakerReview) async throws -> ListeningSegment {
        guard let client else { throw URLError(.notConnectedToInternet) }
        let token = generation
        let updated = try await client.reviewListeningSpeakers(segment.id, review: review)
        guard token == generation, !deletedSegmentIDs.contains(segment.id) else { throw CancellationError() }
        timeline.update(updated)
        if let index = history.firstIndex(where: { $0.id == updated.id }) { history[index] = updated }
        if let index = segments.firstIndex(where: { $0.id == updated.id }) { segments[index] = updated }
        return updated
    }

    func refreshRecording(_ id: String) async {
        guard let client else { return }
        let token = generation
        guard let rows = try? await client.listeningRecords(ids: [id]), token == generation, !deletedSegmentIDs.contains(id), let updated = rows.first else { return }
        timeline.update(updated)
        if let index = history.firstIndex(where: { $0.id == id }) { history[index] = updated }
        if let index = segments.firstIndex(where: { $0.id == id }) { segments[index] = updated }
    }

    @discardableResult func delete(_ segment: ListeningSegment) async -> Bool {
        guard let client else { return false }
        let token = generation
        do {
            try await client.deleteListeningSegment(segment.id)
            if token == generation {
                deletedSegmentIDs.insert(segment.id)
                timeline.remove(segment.id)
                segments.removeAll { $0.id == segment.id }; history.removeAll { $0.id == segment.id }
                await refreshHistoryCalendar()
            }
            return token == generation
        } catch { if token == generation { loadError = "Couldn't delete this Rewind. Please try again." }; return false }
    }
}
