import AVFoundation
import Foundation
import InstantClient
import Observation
import UIKit
import UserNotifications
import Network

@MainActor enum RewindStartDefaults {
    static func length(saved: TimeInterval?, isPro: Bool) -> TimeInterval {
        let length = saved.flatMap { ListeningModel.sessionLengths.contains($0) ? $0 : nil } ?? 3600
        return isPro ? length : min(length, ListeningModel.freeMaxLength)
    }

    static func audio(saved: RewindAudioChoice?) -> RewindAudioChoice { saved ?? .keep }
}

struct ActiveRewind: Equatable {
    let id: UUID
    let ownerID: String?
    let startedAt: Date?
    let plannedEndAt: Date?

    var countdown: ClosedRange<Date>? {
        guard let startedAt, let plannedEndAt, startedAt <= plannedEndAt else { return nil }
        return startedAt...plannedEndAt
    }
}

@MainActor @Observable
final class ListeningModel: NSObject {
    enum Microphone {
        case idle, preparing, resuming, recording, paused, interrupted, saving

        var label: String {
            switch self {
            case .idle: String(localized: "Rewind")
            case .preparing: String(localized: "Starting…")
            case .resuming: String(localized: "Resuming…")
            case .recording: String(localized: "Rewind recording")
            case .paused: String(localized: "Rewind paused")
            case .interrupted: String(localized: "Audio interrupted")
            case .saving: String(localized: "Finishing your last Rewind…")
            }
        }
    }

    @ObservationIgnored private var inputMonitor: Task<Void, Never>?
    var microphone: Microphone {
        if pausedAt != nil { return isStarting ? .resuming : (pausedByUser ? .paused : .interrupted) }
        if isRecording { return capture?.isReceivingAudio == true ? .recording : .interrupted }
        if isStarting { return .preparing }
        if isFinishing || local.saving != nil { return .saving }
        return .idle
    }

    var isRecording = false
    var isStarting = false { didSet { refreshQuickAction() } }
    var isSpeaking = false
    let meter = EchoMeterPresentation()
    var isFinishing = false
    var isListening: Bool { listeningSessionID != nil }
    private var recordingOwnerID: String?
    var activeRewind: ActiveRewind? {
        listeningSessionID.map { ActiveRewind(id: $0, ownerID: recordingOwnerID, startedAt: startedAt, plannedEndAt: plannedEndAt) }
    }
    private(set) var pauseReason: String?
    private(set) var pausedAt: Date?
    private(set) var partsFailing = false
    private(set) var endingSessionID: String?
    var localSessions: [LocalEchoSession] = []
    let local = RewindLibrary()
    let sessions = EchoSessionsModel()
    var sealedBatchCount = 0
    var startedAt: Date?
    static let sessionLengths: [TimeInterval] = [3600, 7200, 10800, 28800]
    static let freeMaxLength: TimeInterval = 3600
    var isPro = false
    /// Set when a Free user picked a Pro length, or the server refused one; the main view opens the paywall.
    var paywallRequested = false
    func allows(_ length: TimeInterval) -> Bool { length == 0 || Self.sessionLengths.contains(length) }
    var sessionLength: TimeInterval = 3600
    private(set) var plannedEndAt: Date?
    var showStartPage = false
    /// A running Rewind stops from the app only after "Stop Rewind?"; the widget, Live Activity and watch stop at once.
    var confirmingStop = false
    @ObservationIgnored private var plannedEndTask: Task<Void, Never>?
    var notice: String?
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
    private(set) var audioChoice: RewindAudioChoice?
    private(set) var savingAudioChoice: RewindAudioChoice?
    @ObservationIgnored private var audioChoiceWrite = 0
    var hasConsent: Bool { scope.map { UserDefaults.standard.bool(forKey: "instant.listening.consent.\($0)") } ?? false }
    @ObservationIgnored private let storageRoot: URL?
    @ObservationIgnored private let uploadsOnly: Bool
    @ObservationIgnored private var canStart: @MainActor () -> Bool = { true }
    private var scope: String?
    @ObservationIgnored private var client: InstantClient?
    @ObservationIgnored private var store: ListeningStore?
    @ObservationIgnored private var capture: (any ListeningCaptureSession)?
    @ObservationIgnored private let captureFactory: (ListeningStore, @escaping @Sendable (ListeningCapture.Update) -> Void) -> any ListeningCaptureSession
    @ObservationIgnored private let requestPermission: () async -> Bool
    @ObservationIgnored private let isAppActive: () -> Bool
    @ObservationIgnored private var startAttempt = UUID()
    @ObservationIgnored private var automaticResumeAllowed = true
    private var pausedByUser = false
    @ObservationIgnored private var systemInterruptionActive = false
    @ObservationIgnored private var mediaServicesAvailable = true
    @ObservationIgnored private let resumeRetryDelays: [Duration]
    @ObservationIgnored private let stopBudget: (uploads: TimeInterval, end: TimeInterval)
    @ObservationIgnored private var preparation: Task<Void, Error>?
    @ObservationIgnored private var recovery: Task<Void, Never>?
    @ObservationIgnored private var repairing: Task<Bool, Never>?
    @ObservationIgnored private var unsavedStops: [String: (at: Date, reason: EchoSessionEndReason, live: Task<Void, Never>?)] = [:]
    @ObservationIgnored private let networkMonitor = NWPathMonitor()
    @ObservationIgnored private var network = ListeningUploadPolicy.Network.offline
    private(set) var networkPathAvailable: Bool?
    var networkAvailable: Bool { networkPathAvailable == true }
    @ObservationIgnored private var liveRetry = RewindUploadRetry()
    @ObservationIgnored private var liveUpload: Task<Void, Never>?
    @ObservationIgnored private var ending: Task<Void, Never>?
    @ObservationIgnored private var sendingEnds = false
    @ObservationIgnored private var sendRequested = false
    @ObservationIgnored private var retryOnNextPass = false
    @ObservationIgnored private var deliveryRetries: [String: RewindUploadRetry] = [:]
    @ObservationIgnored private var deliveryRetryTask: Task<Void, Never>?
    @ObservationIgnored private var audioSetupTimedOut = false
    @ObservationIgnored private var deactivation: Task<Void, Never>?
    /// Syncs and registrations this model starts by itself; `drain()` ends them.
    @ObservationIgnored private var backgroundWork: [UUID: Task<Void, Never>] = [:]
    @ObservationIgnored private var startTask: Task<Void, Never>?
    @ObservationIgnored private var resumeRetry: Task<Void, Never>?
    @ObservationIgnored private var timer: Timer?
    @ObservationIgnored private var observers: [NSObjectProtocol] = []
    @ObservationIgnored private var lastLogHeartbeat = Date.distantPast
    @ObservationIgnored private var generation = UUID()
    @ObservationIgnored private var authorizationID: String?
    private var isAuthorizationCurrent: @MainActor () -> Bool = { true }
    @ObservationIgnored private var captureGeneration = UUID()
    @ObservationIgnored private var deletedSegmentIDs: Set<String> = []
    @ObservationIgnored private let liveActivity = ListeningLiveActivity()
    private(set) var listeningSessionID: UUID? { didSet { refreshQuickAction() } }
    var quickActionAvailable = false { didSet { refreshQuickAction() } }

    init(storageRoot: URL? = nil,
         captureFactory: @escaping (ListeningStore, @escaping @Sendable (ListeningCapture.Update) -> Void) -> any ListeningCaptureSession = { ListeningCapture(store: $0, update: $1) },
         requestPermission: @escaping () async -> Bool = { await AVAudioApplication.requestRecordPermission() },
         isAppActive: @escaping () -> Bool = { UIApplication.shared.applicationState == .active },
         observeAudio: Bool = true, observeNetwork: Bool = true, uploadsOnly: Bool = false,
         resumeRetryDelays: [Duration] = [.seconds(1), .seconds(2), .seconds(4), .seconds(8), .seconds(15), .seconds(30)],
         stopBudget: (uploads: TimeInterval, end: TimeInterval) = (RewindStopBudget.uploads, RewindStopBudget.end)) {
        self.storageRoot = storageRoot
        self.uploadsOnly = uploadsOnly
        self.captureFactory = captureFactory
        self.requestPermission = requestPermission
        self.isAppActive = isAppActive
        self.resumeRetryDelays = resumeRetryDelays
        self.stopBudget = stopBudget
        super.init()
        networkMonitor.pathUpdateHandler = { [weak self] path in
            let network: ListeningUploadPolicy.Network = path.status != .satisfied ? .offline : path.usesInterfaceType(.wifi) ? .wifi : .cellular
            Task { @MainActor [weak self] in self?.networkChanged(network) }
        }
        if observeNetwork { networkMonitor.start(queue: DispatchQueue(label: "ai.impo.listening.network")) }
        guard !uploadsOnly else { return }
        if storageRoot == nil { RewindEnergyMonitor.shared.start() }
        UIDevice.current.isBatteryMonitoringEnabled = true
        ListeningIntentBridge.model = self
        liveActivity.clearOrphans()
        if observeAudio { observeAudioSession() }
    }

    private func observeInterruptionNotifications() {
        #if compiler(>=6.4) && !targetEnvironment(macCatalyst)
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
            return
        }
        #endif
        observers.append(NotificationCenter.default.addObserver(forName: AVAudioSession.interruptionNotification, object: nil, queue: .main) { [weak self] notification in
            let type = notification.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt
            let options = AVAudioSession.InterruptionOptions(rawValue: notification.userInfo?[AVAudioSessionInterruptionOptionKey] as? UInt ?? 0)
            Task { @MainActor [weak self] in
                if type == AVAudioSession.InterruptionType.began.rawValue { self?.audioInterrupted() }
                else if type == AVAudioSession.InterruptionType.ended.rawValue { self?.audioInterruptionEnded(shouldResume: options.contains(.shouldResume)) }
            }
        })
    }

    private func observeAudioSession() {
        observeInterruptionNotifications()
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
            Task { @MainActor [weak self] in
                if let self, self.isStarting, self.pausedAt == nil, !self.isRecording {
                    self.stop(reason: String(localized: "Return to Impo and tap Start Rewind again."))
                }
                self?.inputMonitor?.cancel()
                self?.capture?.setMeterForeground(false)
                self?.liveActivity.flushWaveform()
                self?.local.protectPendingSpeech()
            }
        })
        observers.append(NotificationCenter.default.addObserver(forName: UIApplication.didBecomeActiveNotification, object: nil, queue: .main) { [weak self] _ in
            Task { @MainActor [weak self] in self?.resumeOnForeground() }
        })
    }

    func configure(scope newScope: String?, client: InstantClient?, authorizationID: String? = nil,
                   isCurrent: @escaping @MainActor () -> Bool = { true },
                   canStart: @escaping @MainActor () -> Bool = { true }) {
        self.canStart = canStart
        sessions.configure(scope: newScope, client: client)
        notes.configure(scope: newScope, client: client)
        timeline.configure(scope: newScope, client: client)
        // Storage belongs to the account, while in-flight responses belong to one login.
        // The live predicate fences cleanup even before SwiftUI observes a replacement login.
        if !uploadsOnly, newScope != scope || (scope != nil && self.authorizationID != authorizationID) {
            let initialBinding = newScope != nil && (scope == nil || (scope == newScope && self.authorizationID == nil))
            if !initialBinding { closeStartPage() }
            stop()
        }
        if self.authorizationID != authorizationID {
            generation = UUID()
            savingAudioChoice = nil
            liveRetry.reset(); resetDeliveryRetry()
        }
        self.authorizationID = authorizationID
        isAuthorizationCurrent = isCurrent
        if !uploadsOnly {
            local.configure(scope: newScope, base: storageRoot, client: client, authorization: authorizationID,
                            after: ending ?? deactivation, current: isCurrent)
        }
        guard newScope != scope else { self.client = client; flushSessionEnds(); return }
        generation = UUID(); scope = newScope; self.client = client; store = nil
        unsavedStops.removeAll()
        liveRetry.reset(); resetDeliveryRetry(); partsFailing = false
        segments = []; pending = []; localSessions = []; sealedBatchCount = 0; notice = nil; loadError = nil
        history = []; historyCursor = nil; historyLoaded = false; historyLoading = false; historyError = nil
        historyNewerCursor = nil; historyDays = []; historyCalendarError = nil; historyCalendarLoading = false
        historyOperation = nil; calendarOperation = nil; historyBrowsingDate = nil; historyNavigationID = UUID()
        deletedSegmentIDs = []
        let savedLength = newScope.map { UserDefaults.standard.double(forKey: "impo.echo.sessionLength.\($0)") } ?? 0
        sessionLength = RewindStartDefaults.length(saved: savedLength, isPro: true)
        audioChoice = newScope.flatMap { UserDefaults.standard.string(forKey: Self.audioChoiceKey + $0) }.flatMap(RewindAudioChoice.init(rawValue:))
        savingAudioChoice = nil
        guard let newScope else { return }
        do {
            let storage = try ListeningStore(scope: newScope, root: storageRoot)
            store = storage
            let token = generation, systemTransfers = storageRoot == nil
            let previousStop = deactivation, previousEnd = ending, previousRepair = repairing, previousRecovery = recovery
            recovery = Task { [weak self] in
                await previousRecovery?.value
                await previousStop?.value
                await previousEnd?.value
                _ = await previousRepair?.value
                if systemTransfers { await ListeningBackgroundUpload.shared.cancelUploads(directory: storage.directory) }
                let interrupted = await Task.detached { () -> Bool in
                    do { return try EchoSessionStore(store: storage).recoverInterrupted() }
                    catch { ListeningDiagnostics.shared.error("session.recovery_failed", error); return false }
                }.value
                guard let self, token == self.generation else { return }
                if interrupted, !self.uploadsOnly { self.notice = RewindCopy.stoppedWhenClosed }
                self.reloadPending()
            }
            flushSessionEnds()
        } catch { notice = String(localized: "Couldn't open Rewind storage. Please restart Impo.") }
    }

    private func uploadIsCurrent(_ token: UUID) -> Bool {
        generation == token && isAuthorizationCurrent() && !Task.isCancelled
    }

    func toggle() {
        if isListening { confirmingStop = true; return }
        guard !isStarting else { return }
        openStartPage()
    }

    func openStartPage() {
        guard !uploadsOnly, !showStartPage, !isListening, !isStarting else { return }
        showStartPage = true
    }

    var startBlocker: String? {
        if isFinishing || endingSessionID != nil || local.saving != nil { return Microphone.saving.label }
        guard scope != nil, isAuthorizationCurrent() else { return String(localized: "Sign in or connect your Impo server in Settings to use Rewind.") }
        guard canStart() else { return String(localized: "Open your personal space to start Rewind.") }
        if local.restoreFailed { return String(localized: "Couldn't open Rewind storage. Please restart Impo.") }
        guard local.loaded else { return String(localized: "Opening recordings on this device…") }
        return nil
    }

    private func canChooseStart() -> Bool {
        if isFinishing || endingSessionID != nil { notice = String(localized: "Finishing your last Rewind…"); return false }
        guard !uploadsOnly, canStart() else { return false }
        guard scope != nil else { notice = String(localized: "Sign in or connect your Impo server in Settings to use Rewind."); return false }
        return isAuthorizationCurrent() && !isListening && !isStarting
    }

    func closeStartPage() {
        showStartPage = false
    }

    var canRecord: Bool { !uploadsOnly && hasConsent && startBlocker == nil && isAppActive() }

    var startDefaults: (length: TimeInterval, audio: RewindAudioChoice) {
        (RewindStartDefaults.length(saved: sessionLength, isPro: isPro), RewindStartDefaults.audio(saved: audioChoice))
    }

    func start(length: TimeInterval = 0) {
        guard allows(length), canChooseStart() else { return }
        beginListening()
    }

    func continueRecording(_ id: String) {
        guard canChooseStart(), let uuid = UUID(uuidString: id) else { return }
        beginListening(continuing: uuid)
    }

    func startFromPage(length: TimeInterval = 0, audio: RewindAudioChoice? = nil, confirmAudio: Bool = false) {
        guard showStartPage, startBlocker == nil, canChooseStart(), isAppActive() else { return }
        if let scope { UserDefaults.standard.set(true, forKey: "instant.listening.consent.\(scope)") }
        closeStartPage()
        start()
    }

    static func lengthLabel(_ length: TimeInterval) -> String {
        let hours = Int(length / 3600)
        return String(localized: "\(hours) hours")
    }
    func lengthChoiceLabel(_ length: TimeInterval) -> String { allows(length) ? Self.lengthLabel(length) : String(localized: "\(Self.lengthLabel(length)) · Pro") }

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
        let length = Self.lengthLabel(sessionLength)
        stop(reason: String(localized: "Rewind stopped after \(length)."), endReason: .duration, alert: (String(localized: "Rewind saved"), String(localized: "It stopped after the \(length) you chose.")))
        return true
    }

    /// Account deletion discards this owner's queue; ordinary sign-out preserves it.
    func deleteLocalAccountData(scope deletedScope: String) async throws {
        if scope == deletedScope { configure(scope: nil, client: nil) }
        await deactivation?.value
        await ending?.value
        await recovery?.value
        _ = await repairing?.value
        await local.waitForRestore()
        if !uploadsOnly {
            let archive = try RewindArchive(scope: deletedScope, base: storageRoot)
            UserDefaults.standard.removeObject(forKey: archive.languageKey)
            try FileManager.default.removeItem(at: archive.root)
            UserDefaults.standard.removeObject(forKey: archive.noteRevocationKey)
        }
        let storage = try ListeningStore(scope: deletedScope, root: storageRoot)
        await ListeningBackgroundUpload.shared.cancelUploads(directory: storage.directory)
        if FileManager.default.fileExists(atPath: storage.directory.path) { try FileManager.default.removeItem(at: storage.directory) }
        try Self.deleteTrialRecordings(besides: storage.directory)
        for prefix in ["instant.listening.wifiOnly.", "instant.listening.consent.", "impo.echo.location.", "impo.echo.locationExplained.", "impo.echo.sessionLength.", "impo.echo.pendingEnds.", Self.audioChoiceKey] {
            UserDefaults.standard.removeObject(forKey: prefix + deletedScope)
        }
    }

    private static func deleteTrialRecordings(besides directory: URL) throws {
        let trial = directory.deletingLastPathComponent().deletingLastPathComponent()
            .appendingPathComponent("DeviceRewinds", isDirectory: true).appendingPathComponent(directory.lastPathComponent, isDirectory: true)
        if FileManager.default.fileExists(atPath: trial.path) { try FileManager.default.removeItem(at: trial) }
    }

    static let audioChoiceKey = "impo.echo.audio."

    @discardableResult func refreshAudioChoice() async -> Bool {
        guard let client, let scope else { return false }
        let token = generation
        let write = audioChoiceWrite
        guard let profile = try? await client.profile(), uploadIsCurrent(token),
              profile.rewindAudioSupported, write == audioChoiceWrite, savingAudioChoice == nil else { return false }
        remember(profile.rewindAudio, scope: scope)
        return true
    }

    func saveAudioChoice(_ choice: RewindAudioChoice) async -> Bool {
        guard isAuthorizationCurrent(), let client, let scope, savingAudioChoice == nil else { return false }
        let token = generation
        savingAudioChoice = choice
        defer { if generation == token { savingAudioChoice = nil } }
        guard let profile = try? await client.updateProfile(rewindAudio: choice), uploadIsCurrent(token) else { return false }
        audioChoiceWrite += 1
        remember(profile.rewindAudio ?? choice, scope: scope)
        return true
    }

    private func remember(_ choice: RewindAudioChoice?, scope: String) {
        if audioChoice != choice { audioChoice = choice }
        UserDefaults.standard.set(choice?.rawValue, forKey: Self.audioChoiceKey + scope)
    }

    private func beginListening(continuing: UUID? = nil) {
        guard !uploadsOnly, canStart(), isAuthorizationCurrent(), !isStarting, !isListening, !isFinishing, endingSessionID == nil,
              scope != nil, isAppActive() else { return }
        guard !audioSetupTimedOut else { notice = String(localized: "The microphone isn't responding. Restart Impo and try again."); return }
        let attempt = UUID(); startAttempt = attempt
        closeStartPage()
        isStarting = true; notice = nil
        let grant = local.automatic.captureGrant
        startTask = Task { [weak self] in await self?.start(attempt: attempt, continuing: continuing, grant: grant) }
    }

    private func acceptsStart(_ attempt: UUID) -> Bool {
        guard startAttempt == attempt, !Task.isCancelled, isAuthorizationCurrent() else { return false }
        guard isAppActive(), canStart() else {
            notice = String(localized: "Return to Impo and tap Start Rewind again.")
            return false
        }
        return true
    }

    private func start(attempt: UUID, continuing: UUID?, grant: String?) async {
        defer { if startAttempt == attempt { isStarting = false } }
        guard acceptsStart(attempt) else { return }
        let allowed = await requestPermission()
        // A permission sheet may still be dismissing. Initial recording requires
        // the foreground; resuming an existing interrupted session does not.
        for _ in 0..<40 where !isAppActive() {
            try? await Task.sleep(for: .milliseconds(50))
            if startAttempt != attempt || Task.isCancelled { return }
        }
        guard acceptsStart(attempt) else { return }
        guard allowed else { notice = String(localized: "Microphone access is off. Enable it in iPhone Settings → Impo to start listening."); return }
        await local.waitForRestore()
        await ending?.value
        guard acceptsStart(attempt) else { return }
        let sessionID = continuing ?? UUID(), started = Date()
        let record: LocalRewind
        do {
            record = try local.start(sessionID.uuidString.lowercased(), at: started, continuing: continuing != nil, grant: grant)
        } catch {
            notice = String(localized: "Couldn’t save this Rewind. Check iPhone storage.")
            return
        }
        recordingOwnerID = client?.ownerID
        listeningSessionID = sessionID
        startedAt = started; automaticResumeAllowed = true; pausedByUser = false; systemInterruptionActive = false
        plannedEndAt = nil; partsFailing = false; liveRetry.reset()
        reloadPending()
        armPlannedEnd()
        guard listeningSessionID == sessionID else { return }
        await prepareCapture(sessionID: sessionID, attempt: attempt, resuming: false)
        if listeningSessionID == sessionID, let startedAt, continuing != nil {
            self.startedAt = startedAt.addingTimeInterval(-record.duration)
            liveActivity.setRecording(isRecording, startedAt: self.startedAt)
        }
    }

    func pauseRecording() {
        guard isRecording else { return }
        pausedByUser = true
        automaticResumeAllowed = false
        pause(reason: String(localized: "Microphone paused"))
    }

    /// Only called for a session the user has already started. A paused session
    /// retains its identity even while the system owns the microphone.
    func resume() {
        pausedByUser = false; automaticResumeAllowed = true; systemInterruptionActive = false
        beginResume()
    }

    private func resumeAutomatically() {
        guard automaticResumeAllowed, !systemInterruptionActive, mediaServicesAvailable else { return }
        beginResume()
    }

    private func beginResume(retryIndex: Int = 0) {
        if checkPlannedEnd() { return }
        guard isAuthorizationCurrent(), isListening, !isRecording, !isStarting, let sessionID = listeningSessionID else { return }
        guard !audioSetupTimedOut else { pauseReason = String(localized: "The microphone isn't responding. Restart Impo to continue."); return }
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
            await deactivation?.value // Never overlap two engines or finish the old file after reactivation.
            try Task.checkCancellation()
            guard startAttempt == attempt, listeningSessionID == sessionID, isAuthorizationCurrent() else { return }
            guard resuming || (isAppActive() && canStart()) else {
                stop(reason: String(localized: "Return to Impo and tap Start Rewind again."))
                return
            }
            if checkPlannedEnd() { return }
            let captureToken = UUID(); captureGeneration = captureToken
            let captureStore = try local.capture(sessionID.uuidString.lowercased())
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
                    case .saved: self.local.transcribe()
                    case .interrupted: self.audioInputChanged()
                    case .failed(let message): self.stop(reason: message, alert: (String(localized: "Rewind stopped"), message))
                    }
                }
            }
            capture = next
            next.setMeterForeground(isAppActive())
            let preparing = Task.detached { try Task.checkCancellation(); try await next.start() }
            preparation = preparing
            try await listeningDeadline(preparing)
            let deadline = ContinuousClock.now.advanced(by: .seconds(8))
            while !next.isReceivingAudio {
                try Task.checkCancellation()
                guard startAttempt == attempt, listeningSessionID == sessionID else { return }
                guard isAuthorizationCurrent() else { stop(); return }
                if !resuming && (!isAppActive() || !canStart()) {
                    stop(reason: String(localized: "Return to Impo and tap Start Rewind again."))
                    return
                }
                guard ContinuousClock.now < deadline else { throw ListeningCaptureError.invalidRoute }
                try await Task.sleep(for: .milliseconds(100))
            }
            // A delayed OS activation must not revive a stopped or interrupted attempt.
            guard startAttempt == attempt, listeningSessionID == sessionID, !Task.isCancelled else { return }
            guard isAuthorizationCurrent() else { stop(); return }
            if checkPlannedEnd() { return }
            preparation = nil
            if !resuming && (!isAppActive() || !canStart()) {
                stop(reason: String(localized: "Return to Impo and tap Start Rewind again."))
                return
            }
            let now = Date()
            if let pausedAt, let startedAt { self.startedAt = startedAt.addingTimeInterval(now.timeIntervalSince(pausedAt)) }
            else if !resuming { startedAt = now }
            pausedAt = nil; pauseReason = nil; isRecording = true; notice = nil
            monitorInput()
            log("capture.started", ["resuming":String(resuming)])
            RewindEnergyMonitor.shared.setPhase("recording", sessionID: sessionID.uuidString.lowercased())
            if !liveActivity.isActive {
                activityNotice = liveActivity.start(sessionID: sessionID, startedAt: startedAt ?? now)
            } else { liveActivity.setRecording(true, startedAt: startedAt) }
            ensureHeartbeat()
        } catch {
            guard startAttempt == attempt, listeningSessionID == sessionID else { return }
            ListeningDiagnostics.shared.error("capture.start_failed", error, ["attempt":String(retryIndex),"resuming":String(resuming)])
            if (error as? URLError)?.code == .timedOut { audioSetupTimedOut = true }
            let message = audioSetupTimedOut ? String(localized: "The microphone isn't responding. Restart Impo to continue.")
                : String(localized: "Microphone still unavailable. We'll retry when audio becomes available or you return to Impo.")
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
            else { stop(reason: String(localized: "Couldn't start the microphone. Close other apps that use the microphone and try again.")) }
        }
    }

    func audioInterrupted() {
        log("audio.interrupted")
        guard isListening, !pausedByUser else { return }
        automaticResumeAllowed = true; systemInterruptionActive = true
        pause(reason: String(localized: "Audio interrupted. Resumes automatically when available."), deactivateSession: false)
    }

    func audioInterruptionEnded(shouldResume: Bool) {
        log("audio.interruption_ended", ["shouldResume":String(shouldResume)])
        guard isListening, !isRecording, !pausedByUser else { return }
        systemInterruptionActive = false
        automaticResumeAllowed = shouldResume
        if shouldResume { resumeAutomatically() }
        else { pause(reason: String(localized: "Audio is available. Tap Resume to continue."), deactivateSession: false) }
    }

    func resumeOnForeground() {
        log("app.foreground")
        local.resume()
        if checkPlannedEnd() { return }
        capture?.setMeterForeground(true)
        monitorInput()
        guard automaticResumeAllowed else { return }
        // Foregrounding is the fallback for a missing end notification. A known
        // active system interruption still blocks route/watchdog-driven retries.
        systemInterruptionActive = false
        resumeAutomatically()
    }

    func audioInputChanged() {
        log("audio.input_changed")
        guard isListening, automaticResumeAllowed, !systemInterruptionActive, mediaServicesAvailable else { return }
        pause(reason: String(localized: "Microphone changed. Reconnecting…"))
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
        guard !pausedByUser else { return }
        pause(reason: String(localized: "Audio is temporarily unavailable. Waiting to reconnect…"), deactivateSession: false)
    }

    func audioServicesReset() {
        log("audio.services_reset")
        mediaServicesAvailable = true
        systemInterruptionActive = false
        guard isListening, !pausedByUser else { return }
        pause(reason: String(localized: "Audio restarted. Reconnecting…"), deactivateSession: false)
        resumeAutomatically()
    }

    func checkCaptureHealth() {
        if checkPlannedEnd() { return }
        diagnosticHeartbeat()
        if isRecording && capture?.isReceivingAudio == false { audioInputChanged() }
    }

    private func pause(reason: String, deactivateSession: Bool = true) {
        guard isListening else { return }
        if isStarting && !isRecording && pausedAt == nil {
            stop(reason: String(localized: "Return to Impo and tap Start Rewind again."))
            return
        }
        if pausedAt == nil { pausedAt = Date() }
        pauseReason = reason
        haltCapture(deactivateSession: deactivateSession)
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
                if self.partsFailing || self.sealedBatchCount > 0 || !self.pending.isEmpty { self.uploadLive() }
            }
        }
        timer?.tolerance = 2
    }

    private func monitorInput() {
        inputMonitor?.cancel()
        guard isRecording, isAppActive() else { return }
        let token = captureGeneration
        inputMonitor = Task { [weak self] in
            while !Task.isCancelled {
                do { try await Task.sleep(for: .seconds(1)) }
                catch { return }
                guard let self, self.captureGeneration == token, self.isRecording else { return }
                if self.capture?.isReceivingAudio == false {
                    self.checkCaptureHealth()
                    return
                }
            }
        }
    }

    private func haltCapture(deactivateSession: Bool) {
        inputMonitor?.cancel()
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
        let background = UIApplication.shared.beginBackgroundTask(withName: String(localized: "Save interrupted speech"))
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
            self.local.transcribe()
        }
    }

    /// `alert` marks a stop the person did not ask for (contracts/echo-sessions.md, End alert).
    func stop(reason: String? = nil, endReason: EchoSessionEndReason = .manual, alert: (title: String, body: String)? = nil) {
        confirmingStop = false
        log("capture.stop", ["reason":reason ?? "user", "end":endReason.rawValue])
        let hadSession = isListening || isStarting || capture != nil
        if hadSession { RewindEnergyMonitor.shared.setPhase("idle") }
        let ended = listeningSessionID?.uuidString.lowercased()
        let endedAt = (endReason == .duration ? plannedEndAt : nil) ?? Date()
        listeningSessionID = nil; recordingOwnerID = nil; automaticResumeAllowed = false; pausedByUser = false; systemInterruptionActive = false
        plannedEndTask?.cancel(); plannedEndTask = nil; plannedEndAt = nil
        haltCapture(deactivateSession: true)
        timer?.invalidate(); timer = nil
        startedAt = nil; pausedAt = nil; pauseReason = nil; partsFailing = false
        activityNotice = nil; liveActivity.end()
        if hadSession, let reason { notice = reason }
        if hadSession, let alert, authorizationID == nil || isAuthorizationCurrent() {
            Self.announceEnd(alert, duration: endReason == .duration)
        }
        if let ended {
            ending = local.finish(ended, at: endedAt, interrupted: reason != nil, after: deactivation)
        }
        reloadPending()
    }

    /// In front, the notice shows and the phone taps; otherwise a local alert says the Rewind stopped.
    private static func announceEnd(_ alert: (title: String, body: String), duration: Bool) {
        guard UIApplication.shared.applicationState != .active else { if duration { Haptics.success() } else { Haptics.failure() }; return }
        let content = UNMutableNotificationContent()
        content.title = alert.title; content.body = alert.body; content.sound = .default
        content.userInfo = ["localAlert": "rewindStopped"]
        UNUserNotificationCenter.current().add(UNNotificationRequest(identifier: "impo.rewind.stopped", content: content, trigger: nil))
    }

    private func markEnded(_ id: String, endedAt: Date, reason: EchoSessionEndReason) -> Bool {
        guard let store else { return false }
        let sessions = EchoSessionStore(store: store)
        do {
            var session = try sessions.session(id)
            session.endedAt = endedAt
            session.reason = reason
            try sessions.save(session)
            return session.isRegistered
        } catch {
            unsavedStops[id] = (endedAt, reason, liveUpload)
            liveUpload?.cancel()
            ListeningDiagnostics.shared.error("session.stop_save_failed", error, ["sessionId": id])
            return false
        }
    }

    private func finish(_ id: String, endedAt: Date, reason: EchoSessionEndReason, reportDropped: Bool) {
        guard let store else { return }
        let client = client, authorized = isAuthorizationCurrent, token = generation, budget = stopBudget
        let finalizing = deactivation, live = liveUpload, previous = ending
        live?.cancel()
        endingSessionID = id
        let task = UIApplication.shared.beginBackgroundTask(withName: String(localized: "Finish Rewind"))
        ending = Task { [weak self] in
            defer { if task != .invalid { UIApplication.shared.endBackgroundTask(task) } }
            await previous?.value
            await finalizing?.value
            await live?.value
            guard let self else { return }
            var ended = false
            let current: @MainActor () -> Bool = { self.generation == token && authorized() && !Task.isCancelled }
            let sessions = EchoSessionStore(store: store)
            var outcome = PartsOutcome.failed
            if let client, current() {
                outcome = await RewindDeadline.run(seconds: budget.uploads) {
                    await self.uploadParts(of: id, client: client, store: store, stopped: true, isCurrent: current)
                }
            }
            if current(), outcome == .failed || outcome == .closed {
                ListeningDiagnostics.shared.record("session.kept", ["sessionId": id])
                self.endingSessionID = nil
                self.reloadPending()
                if outcome == .failed { self.scheduleDeliveryRetry(for: id) }
                if self.notice == nil { self.notice = RewindCopy.queuedToSync }
                self.flushSessionEnds()
                return
            }
            if let client, current() {
                ended = await RewindDeadline.run(seconds: budget.end) {
                    guard current() else { return false }
                    return await self.sendEnd(id, endedAt: endedAt, reason: reason, client: client)
                }
            }
            var dropped = 0
            if outcome != .sent {
                ListeningBatchStore(store: store).discard(sessionID: id)
                dropped = store.discard(sessionID: id)
            }
            if ended { try? sessions.remove(id) }
            else if var session = try? sessions.session(id) {
                session.delivery = nil
                try? sessions.save(session)
            }
            ListeningDiagnostics.shared.record("session.ended", ["sessionId": id, "pending": String(dropped), "status": ended ? "ended" : "end_pending"])
            if self.endingSessionID == id { self.endingSessionID = nil }
            guard token == self.generation else { return }
            if dropped > 0, reportDropped { self.notice = RewindCopy.partsDropped }
            self.reloadPending()
            self.background { await $0.refreshAfterEnd(token) }
        }
    }

    private func refreshAfterEnd(_ token: UUID) async {
        guard uploadIsCurrent(token) else { return }
        await sessions.refresh()
        if uploadIsCurrent(token), historyLoaded { await refreshHistory(); await refreshHistoryCalendar() }
        if uploadIsCurrent(token), timeline.loaded { await timeline.refresh() }
    }

    private func sendEnd(_ id: String, endedAt: Date, reason: EchoSessionEndReason, client: InstantClient) async -> Bool {
        do {
            _ = try await client.endEchoSession(id: id, endedAt: endedAt, reason: reason)
            return true
        } catch let error as InstantAPIError where (400..<500).contains(error.statusCode) && ![401, 408, 429].contains(error.statusCode) {
            ListeningDiagnostics.shared.error("session.end_refused", error, ["sessionId": id])
            return true
        } catch {
            ListeningDiagnostics.shared.error("session.end_failed", error, ["sessionId": id])
            return false
        }
    }

    func flushSessionEnds() {
        guard !sendingEnds else { sendRequested = true; return }
        sendingEnds = true
        background { await $0.sendPendingEnds() }
    }

    private func sendPendingEnds() async {
        defer {
            sendingEnds = false
            if !Task.isCancelled { armDeliveryRetry() }
            if sendRequested && !Task.isCancelled { sendRequested = false; flushSessionEnds() }
        }
        let token = generation
        await recovery?.value
        guard uploadIsCurrent(token), let client, let store else { return }
        if retryOnNextPass {
            retryOnNextPass = false
            resetDeliveryRetry()
        }
        let sessions = EchoSessionStore(store: store)
        guard let queued = try? sessions.sessions() else {
            resetDeliveryRetry()
            return
        }
        let live = listeningSessionID?.uuidString.lowercased()
        if let live, let session = queued.first(where: { $0.id == live && $0.delivery?.state == .waiting }),
           canRetryDelivery(live) {
            if await register(session, client: client, sessions: sessions, token: token) {
                uploadLive(force: true)
            }
        }
        for candidate in queued where candidate.id != live {
            guard uploadIsCurrent(token) else { return }
            let id = candidate.id
            if candidate.delivery != nil { await deactivation?.value }
            guard uploadIsCurrent(token) else { return }
            if let stop = unsavedStops[id] {
                guard canRetryDelivery(id) else { continue }
                await stop.live?.value
                guard uploadIsCurrent(token) else { return }
                do {
                    var record = try sessions.session(id)
                    record.endedAt = stop.at
                    record.reason = stop.reason
                    try sessions.save(record)
                    unsavedStops[id] = nil
                    deliveryRetries[id] = nil
                } catch {
                    retryLocalSave(candidate)
                    continue
                }
            }
            guard id != endingSessionID, let record = try? sessions.session(id),
                  let endedAt = record.endedAt, record.delivery?.state != .unavailable else { continue }
            if record.delivery != nil {
                if canRetryDelivery(id) { await syncStopped(record, endedAt: endedAt, client: client, store: store, token: token) }
                continue
            }
            guard Date() < record.plannedEndAt.addingTimeInterval(RewindStopBudget.endRetryWindow) else { try? sessions.remove(id); continue }
            guard await sendEnd(id, endedAt: endedAt, reason: record.reason, client: client) else { return }
            guard uploadIsCurrent(token) else { return }
            try? sessions.remove(id)
        }
    }

    private func register(_ session: LocalEchoSession, client: InstantClient, sessions: EchoSessionStore, token: UUID) async -> Bool {
        guard uploadIsCurrent(token) else { return false }
        if let choice = session.delivery?.audioChoice,
           session.delivery?.confirmAudioChoice == true || choice != audioChoice || savingAudioChoice != nil {
            guard await saveAudioChoice(choice), audioChoice == choice, uploadIsCurrent(token) else {
                if uploadIsCurrent(token) { scheduleDeliveryRetry(for: session.id) }
                return false
            }
        }
        do {
            let registered = try await client.startEchoSession(id: session.id, startedAt: session.startedAt,
                plannedEndAt: session.plannedEndAt, timeZone: session.timeZone)
            guard uploadIsCurrent(token) else { return false }
            guard registered.status == "recording", registered.endedAt == nil else {
                if session.endedAt == nil || !splitUnsent(session, closed: registered, sessions: sessions) {
                    try markDeliveryUnavailable(session.id, sessions: sessions, message: RewindCopy.queuedUnavailable)
                }
                return false
            }
            var current = try sessions.session(session.id)
            current.delivery?.state = .registered
            try sessions.save(current)
            deliveryRetries[session.id] = nil
            reloadPending()
            return true
        } catch {
            guard uploadIsCurrent(token) else { return false }
            ListeningDiagnostics.shared.error("session.start_failed", error, ["sessionId": session.id])
            if let failure = error as? InstantAPIError,
               (400..<500).contains(failure.statusCode), ![401, 408, 429].contains(failure.statusCode) {
                let message: String
                switch failure.statusCode {
                case 402: message = RewindCopy.freeLimit; paywallRequested = true
                case 403 where failure.code == "ai_consent_required": message = RewindCopy.consentRequired
                default: message = RewindCopy.queuedUnavailable
                }
                do { try markDeliveryUnavailable(session.id, sessions: sessions, message: message) }
                catch { scheduleDeliveryRetry(for: session.id) }
            } else {
                scheduleDeliveryRetry(for: session.id)
            }
            return false
        }
    }

    private func splitUnsent(_ session: LocalEchoSession, closed: EchoSession, sessions: EchoSessionStore) -> Bool {
        guard closed.endReason == "abandoned" else { return false }
        do {
            guard let rest = try sessions.splitUnsent(session, audioChoice: closed.audioRetention == RewindAudioChoice.delete.rawValue ? .delete : nil) else { return false }
            ListeningDiagnostics.shared.record("session.split", ["sessionId": session.id, "restId": rest.id])
            deliveryRetries[session.id] = nil
            reloadPending()
            sendRequested = true
            return true
        } catch {
            ListeningDiagnostics.shared.error("session.split_failed", error, ["sessionId": session.id])
            return false
        }
    }

    private func markDeliveryUnavailable(_ id: String, sessions: EchoSessionStore, message: String) throws {
        var session = try sessions.session(id)
        session.delivery?.state = .unavailable
        try sessions.save(session)
        deliveryRetries[id] = nil
        if listeningSessionID?.uuidString.lowercased() == id {
            stop(reason: message, alert: (String(localized: "Rewind stopped"), message))
        } else {
            notice = message
            reloadPending()
        }
    }

    private func syncStopped(_ record: LocalEchoSession, endedAt: Date, client: InstantClient, store: ListeningStore, token: UUID) async {
        let sessions = EchoSessionStore(store: store)
        do {
            let pending = try store.recordings().filter { $0.listeningSessionId == record.id && !$0.ready }
            if !pending.isEmpty {
                let repair = Task.detached { sessions.finalizePending(pending) }
                repairing = repair
                let complete = await repair.value
                repairing = nil
                guard uploadIsCurrent(token) else { return }
                guard complete else {
                    try markDeliveryUnavailable(record.id, sessions: sessions, message: RewindCopy.queuedUnavailable)
                    return
                }
            }
        } catch {
            retryLocalSave(record)
            return
        }
        if !record.isRegistered {
            guard await register(record, client: client, sessions: sessions, token: token) else { return }
        }
        guard uploadIsCurrent(token) else { return }
        let outcome = await uploadParts(of: record.id, client: client, store: store, stopped: true) { self.uploadIsCurrent(token) }
        guard uploadIsCurrent(token) else { return }
        if outcome == .closed, await closedByServer(record, client: client, sessions: sessions, token: token) { return }
        switch outcome {
        case .sent:
            guard await sendEnd(record.id, endedAt: endedAt, reason: record.reason, client: client) else {
                if uploadIsCurrent(token) { scheduleDeliveryRetry(for: record.id) }
                return
            }
            guard uploadIsCurrent(token) else { return }
            try? sessions.remove(record.id)
            deliveryRetries[record.id] = nil
            reloadPending()
            background { await $0.refreshAfterEnd(token) }
        case .failed: scheduleDeliveryRetry(for: record.id)
        case .closed, .consentRequired, .subscriptionRequired:
            let message = outcome == .consentRequired ? RewindCopy.consentRequired
                : outcome == .subscriptionRequired ? RewindCopy.freeLimit : RewindCopy.queuedUnavailable
            do { try markDeliveryUnavailable(record.id, sessions: sessions, message: message) }
            catch { scheduleDeliveryRetry(for: record.id) }
        }
    }

    private func closedByServer(_ record: LocalEchoSession, client: InstantClient, sessions: EchoSessionStore, token: UUID) async -> Bool {
        do {
            let closed = try await client.echoSession(id: record.id, transcription: false)
            guard uploadIsCurrent(token) else { return true }
            return splitUnsent(record, closed: closed, sessions: sessions)
        } catch let error as InstantAPIError where [404, 410].contains(error.statusCode) {
            return !uploadIsCurrent(token)
        } catch {
            if uploadIsCurrent(token) { scheduleDeliveryRetry(for: record.id) }
            return true
        }
    }

    private func canRetryDelivery(_ id: String) -> Bool {
        deliveryRetries[id]?.allowsAttempt() ?? true
    }

    private func retryLocalSave(_ record: LocalEchoSession) {
        if Date() < record.plannedEndAt.addingTimeInterval(RewindStopBudget.registrationWindow) {
            scheduleDeliveryRetry(for: record.id)
        } else {
            deliveryRetries[record.id] = nil
        }
    }

    private func resetDeliveryRetry() {
        deliveryRetries.removeAll()
        deliveryRetryTask?.cancel(); deliveryRetryTask = nil
    }

    private func scheduleDeliveryRetry(for id: String) {
        deliveryRetries[id, default: RewindUploadRetry()].failed()
    }

    private func armDeliveryRetry() {
        deliveryRetryTask?.cancel(); deliveryRetryTask = nil
        guard network != .offline, client != nil, isAuthorizationCurrent(),
              let delay = deliveryRetries.values.map(\.delay).min() else { return }
        deliveryRetryTask = Task { [weak self] in
            do { try await Task.sleep(for: .seconds(max(1, delay))) } catch { return }
            self?.flushSessionEnds()
        }
    }

    /// Starts work that uses the client without anyone awaiting it, and keeps it until it ends.
    private func background(_ work: @escaping @MainActor (ListeningModel) async -> Void) {
        let id = UUID()
        backgroundWork[id] = Task { [weak self] in
            if let self { await work(self) }
            self?.backgroundWork[id] = nil
        }
    }

    /// Finishes local capture work, then cancels and awaits every sync this model started by
    /// itself, so whoever owns the client's session can close it.
    func drain() async {
        await deactivation?.value
        deliveryRetryTask?.cancel(); deliveryRetryTask = nil
        sendRequested = false; retryOnNextPass = false
        liveUpload?.cancel()
        await liveUpload?.value
        await ending?.value
        while let work = backgroundWork.first {
            work.value.cancel()
            await work.value.value
            backgroundWork[work.key] = nil
        }
    }

    private func refreshQuickAction() {
        guard !uploadsOnly else { return }
        let recording = isListening || isStarting
        UIApplication.shared.shortcutItems = RewindQuickAction.items(recording: recording,
            available: quickActionAvailable || (recording && isAuthorizationCurrent()))
    }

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
        if let startedAt { plannedEndAt = startedAt.addingTimeInterval(sessionLength) }
        recordingOwnerID = client?.ownerID
        let sessionID = UUID(); listeningSessionID = sessionID
        activityNotice = liveActivity.start(sessionID: sessionID, startedAt: startedAt!, isPreview: true)
        isSpeaking = !ProcessInfo.processInfo.arguments.contains("--preview-echo-quiet")
        meter.levels = isSpeaking ? [12, 24, 48, 80, 130, 185, 230, 196, 140, 92, 52, 28, 18, 38, 75, 126, 188, 248, 220, 178, 108, 60, 34, 68, 130, 205, 250, 210, 145, 82, 45, 24] : [UInt8](repeating: 0, count: 32)
        liveActivity.setWaveform(meter.levels, isSpeaking: isSpeaking)
        notice = String(localized: "UI preview only · microphone is off.")
    }
    #endif

    private func reloadPending() {
        guard let store else { localSessions = []; pending = []; sealedBatchCount = 0; return }
        let live = listeningSessionID?.uuidString.lowercased()
        localSessions = ((try? EchoSessionStore(store: store).sessions()) ?? [])
            .filter { $0.id == live || ($0.delivery != nil && $0.id != endingSessionID) }.reversed()
        pending = ((try? store.recordings()) ?? []).filter(\.ready)
        sealedBatchCount = (try? ListeningBatchStore(store: store).batches().count) ?? 0
    }

    func networkChanged(_ newNetwork: ListeningUploadPolicy.Network) {
        let changed = network != newNetwork
        network = newNetwork
        let available = newNetwork != .offline
        if networkPathAvailable != available { networkPathAvailable = available }
        if !uploadsOnly { RewindEnergyMonitor.shared.setContext(["network": String(describing: newNetwork)]) }
        guard changed else { return }
        log("network.changed", ["network":String(describing:newNetwork)])
        guard newNetwork != .offline else { return }
        local.automatic.connected()
        local.sync()
        liveRetry.reset(); retryOnNextPass = true
        uploadLive(force: true)
        flushSessionEnds()
    }

    private enum PartsOutcome { case sent, failed, closed, consentRequired, subscriptionRequired }

    private func uploadLive(force: Bool = false) {
        guard liveUpload == nil, isListening, local.archive == nil, let client, let store, let id = listeningSessionID?.uuidString.lowercased() else { return }
        guard localSessions.contains(where: { $0.id == id && $0.isRegistered }) else { return }
        guard network != .offline else { partsFailing = true; return }
        guard force || liveRetry.allowsAttempt() else { return }
        let token = generation
        liveUpload = Task { [weak self] in
            guard let self else { return }
            let outcome = await self.uploadParts(of: id, client: client, store: store) {
                self.uploadIsCurrent(token) && self.network != .offline
            }
            self.liveUpload = nil
            guard !Task.isCancelled, self.generation == token, self.listeningSessionID?.uuidString.lowercased() == id else { return }
            self.reloadPending()
            switch outcome {
            case .sent: self.liveRetry.reset(); self.partsFailing = false
            case .failed, .closed: self.liveRetry.failed(); self.partsFailing = true
            case .consentRequired:
                self.stop(reason: RewindCopy.consentRequired, alert: (String(localized: "Rewind stopped"), RewindCopy.consentRequired))
            case .subscriptionRequired:
                self.stop(reason: RewindCopy.freeLimit, alert: (String(localized: "Rewind stopped"), RewindCopy.freeLimit))
                self.paywallRequested = true
            }
        }
    }

    private func uploadParts(of sessionID: String, client: InstantClient, store: ListeningStore, stopped: Bool = false, isCurrent: @escaping @MainActor () -> Bool) async -> PartsOutcome {
        guard isCurrent() else { return .failed }
        let batches = ListeningBatchStore(store: store)
        do {
            guard try EchoSessionStore(store: store).session(sessionID).isRegistered else { return .failed }
            try batches.seal(completedSessionIDs: [sessionID])
            for batch in try batches.batches() where batch.sessionId == sessionID {
                guard isCurrent(), !Task.isCancelled else { return .failed }
                try await upload(batch, client: client, store: store, batches: batches, keepIfClosed: stopped, isCurrent: isCurrent)
            }
            guard isCurrent(), !Task.isCancelled else { return .failed }
            if stopped {
                guard try !store.recordings().contains(where: { $0.listeningSessionId == sessionID }),
                      try !batches.batches().contains(where: { $0.sessionId == sessionID }) else { return .failed }
            }
            return .sent
        } catch let error as InstantAPIError where error.statusCode == 410 && error.code == "batch_deleted" {
            return .closed
        } catch let error as InstantAPIError where error.statusCode == 402 {
            return .subscriptionRequired
        } catch let error as InstantAPIError where error.statusCode == 403 && error.code == "ai_consent_required" {
            return .consentRequired
        } catch {
            if !(error is CancellationError) { ListeningDiagnostics.shared.error("upload.failed", error, ["sessionId": sessionID]) }
            return .failed
        }
    }

    private func upload(_ batch: StoredListeningBatch, client: InstantClient, store: ListeningStore, batches: ListeningBatchStore,
                        keepIfClosed: Bool, isCurrent: @escaping @MainActor () -> Bool) async throws {
        log("upload.started", ["batchId":batch.batchId,"sequence":String(batch.sequence),"segments":String(batch.segmentIDs.count),"bytes":String(batch.audioBytes)])
        RewindEnergyMonitor.shared.count("uploadAttempts")
        RewindEnergyMonitor.shared.count("uploadAudioBytes", by: batch.audioBytes)
        do {
            if storageRoot == nil {
                try await ListeningObjectUpload.sync(client: client, batch: batch, store: store, isCurrent: isCurrent) { request, file in
                    try await ListeningObjectUpload.upload(request, file: file)
                }
            } else {
                // Isolated local protocol fixtures retain their deterministic HTTP transport.
                let receipt = try await client.uploadListeningBatch(Data(contentsOf:batches.payloadURL(batch.batchId)))
                try batches.verify(receipt,for:batch)
                log("upload.receipt", ["batchId":batch.batchId,"sequence":String(batch.sequence),"status":"202"])
            }
        } catch let error as InstantAPIError where !keepIfClosed && error.statusCode == 410 && error.code == "batch_deleted" {
            guard isCurrent(), !Task.isCancelled else { throw CancellationError() }
        } catch { RewindEnergyMonitor.shared.count("uploadFailures"); throw error }
        try batches.removeConfirmed(batch)
    }

    var activeSyncStatus: String? {
        let live = listeningSessionID?.uuidString.lowercased()
        return partsFailing || localSessions.contains(where: { $0.id == live && !$0.isRegistered }) ? RewindCopy.queuedToSync : nil
    }

    func retryUnavailableRewind(_ id: String) {
        guard let store else { return }
        let sessions = EchoSessionStore(store: store)
        guard var session = try? sessions.session(id), session.delivery?.state == .unavailable else { return }
        session.delivery?.state = .waiting
        session.delivery?.recovered = nil
        guard (try? sessions.save(session)) != nil else { return }
        deliveryRetries[id] = nil
        reloadPending()
        flushSessionEnds()
    }

    func deleteUnavailableRewind(_ id: String) {
        guard let store else { return }
        let sessions = EchoSessionStore(store: store)
        guard (try? sessions.session(id))?.delivery?.state == .unavailable else { return }
        ListeningBatchStore(store: store).discard(sessionID: id)
        store.discard(sessionID: id)
        try? sessions.remove(id)
        reloadPending()
    }

    var diagnosticSummary: String {
        let receiving = capture?.isReceivingAudio == true
        let microphone = isRecording ? (receiving ? String(localized: "receiving audio") : String(localized: "waiting for input")) : isListening ? String(localized: "Paused") : String(localized: "Off")
        let status = pauseReason ?? activeSyncStatus ?? ""
        return String(localized: "Mic: \(microphone)\nNetwork: \(String(describing: network))\nOn iPhone: \(pending.count) segments · \(sealedBatchCount) batches\n\(status)")
    }
    func diagnosticHeartbeat() {
        guard Date().timeIntervalSince(lastLogHeartbeat) >= 60 else { return }
        lastLogHeartbeat = Date()
        RewindEnergyMonitor.shared.setContext(["recording": String(isRecording), "receivingAudio": String(capture?.isReceivingAudio == true),
            "pending": String(pending.count), "batches": String(sealedBatchCount)])
        log("health.heartbeat", ["receivingAudio":String(capture?.isReceivingAudio == true),"speaking":String(isSpeaking),"network":String(describing:network),"pending":String(pending.count),"batches":String(sealedBatchCount),"oldestSeconds":String(Int(pending.first.map { Date().timeIntervalSince($0.startedAt) } ?? 0)),"battery":String(UIDevice.current.batteryLevel),"charging":String(UIDevice.current.batteryState.rawValue)])
    }
    private func log(_ event: String, _ fields: [String:String] = [:]) {
        var fields = fields; fields["sessionId"] = listeningSessionID?.uuidString.lowercased() ?? "none"; fields["recording"] = String(isRecording)
        ListeningDiagnostics.shared.record(event,fields)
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
            if token == generation, !Task.isCancelled, !Self.historyCancelled(error) { historyCalendarError = String(localized: "Couldn't load the date index. Tap to retry.") }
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
            if token == generation, historyOperation == operation, !Task.isCancelled, !Self.historyCancelled(error) { historyError = String(localized: "Couldn't open this part of Rewind. Try again.") }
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
            historyLoaded = true; historyError = nil
        } catch {
            if token == generation, historyOperation == operation, !Task.isCancelled, !Self.historyCancelled(error) { historyError = String(localized: "Couldn't refresh Rewind. Pull down to try again.") }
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
            if token == generation, historyOperation == operation, !Task.isCancelled, !Self.historyCancelled(error) { historyError = String(localized: "Couldn't load more of Rewind. Tap to retry.") }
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
            if token == generation, !Task.isCancelled { loadError = String(localized: "Couldn't load Rewinds. Pull down to try again.") }
        }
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
        } catch { if token == generation { loadError = String(localized: "Couldn't delete this Rewind. Please try again.") }; return false }
    }
}
