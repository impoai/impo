import AVFoundation
import Foundation
import InstantClient
import XCTest
@testable import Instant

@MainActor
final class ListeningInterruptionTests: XCTestCase {
    private var root: URL!
    private var model: ListeningModel!
    private var http: URLSession!
    private var captures: [ControlledCapture] = []
    private var foreground = true
    private var blockNextStart = false
    private var failNextStart = false
    private var failuresRemaining = 0

    override func setUp() async throws {
        root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        captures = []; foreground = true; blockNextStart = false; failNextStart = false; failuresRemaining = 0
        for key in ["impo.echo.sessionLength.interruption-test", "impo.echo.pendingEnds.interruption-test"] { UserDefaults.standard.removeObject(forKey: key) }
        let config = URLSessionConfiguration.ephemeral; config.protocolClasses = [InterruptionProtocol.self]
        http = URLSession(configuration: config); InterruptionProtocol.reset()
        makeModel()
    }

    private func makeModel(observeAudio: Bool = false, retryDelays: [Duration] = [.seconds(1), .seconds(2), .seconds(4), .seconds(8), .seconds(15), .seconds(30)]) {
        model = ListeningModel(storageRoot: root, captureFactory: { [unowned self] _, update in
            let capture = ControlledCapture(blockStart: self.blockNextStart, failStart: self.failNextStart || self.failuresRemaining > 0, update: update)
            self.failuresRemaining = max(0, self.failuresRemaining - 1)
            self.blockNextStart = false; self.failNextStart = false
            self.captures.append(capture)
            return capture
        }, requestPermission: { true }, isAppActive: { [unowned self] in self.foreground }, observeAudio: observeAudio, observeNetwork: false, resumeRetryDelays: retryDelays)
        model.configure(scope: "interruption-test", client: client())
    }

    override func tearDown() async throws {
        model.stop()
        for capture in captures { capture.releaseStart(); capture.releaseStop() }
        try await eventually { !self.model.isFinishing }
        await model.drain()
        model = nil
        http.invalidateAndCancel(); http = nil
        try? FileManager.default.removeItem(at: root)
    }

    func testLegacySystemNotificationAdapterPausesAndResumes() async throws {
        if #available(iOS 27.0, *) { throw XCTSkip("Legacy notifications are only used before iOS 27") }
        makeModel(observeAudio: true)
        try await begin()
        NotificationCenter.default.post(name: AVAudioSession.interruptionNotification, object: AVAudioSession.sharedInstance(),
            userInfo: [AVAudioSessionInterruptionTypeKey: NSNumber(value: AVAudioSession.InterruptionType.began.rawValue)])
        try await eventually { self.model.isListening && !self.model.isRecording }
        foreground = false
        NotificationCenter.default.post(name: AVAudioSession.interruptionNotification, object: AVAudioSession.sharedInstance(),
            userInfo: [AVAudioSessionInterruptionTypeKey: NSNumber(value: AVAudioSession.InterruptionType.ended.rawValue),
                       AVAudioSessionInterruptionOptionKey: NSNumber(value: AVAudioSession.InterruptionOptions.shouldResume.rawValue)])
        try await eventually { self.model.isRecording }
        XCTAssertEqual(captures.count, 2)
    }

    func testInputDiscontinuityReconnectsWithoutWaitingForSystemEndNotification() async throws {
        try await begin()
        let id = model.listeningSessionID
        captures[0].blockStop()
        foreground = false
        captures[0].emit(.interrupted)
        try await eventually { self.captures[0].stopCalls == 1 }
        XCTAssertTrue(model.isListening)
        XCTAssertFalse(model.isRecording)
        XCTAssertEqual(captures.count, 1)
        captures[0].releaseStop()
        try await eventually { self.model.isRecording }
        XCTAssertEqual(captures.count, 2)
        XCTAssertEqual(model.listeningSessionID, id)
    }

    func testWatchdogReconnectsStalledInputWithoutStoppingSession() async throws {
        try await begin()
        captures[0].setReceiving(false)
        model.checkCaptureHealth()
        try await eventually { self.model.isRecording }
        XCTAssertEqual(captures.count, 2)
    }

    func testMeterClearsOnPauseAndIgnoresLatePacketsFromOldMicrophone() async throws {
        try await begin()
        captures[0].emit(.meter([UInt8](repeating: 220, count: 32)))
        try await eventually { self.model.meter.levels.last == 220 }
        model.audioInterrupted()
        XCTAssertEqual(model.meter.levels, [UInt8](repeating: 0, count: 32))
        captures[0].emit(.meter([255]))
        await Task.yield()
        XCTAssertEqual(model.meter.levels, [UInt8](repeating: 0, count: 32))
        model.audioInterruptionEnded(shouldResume: true)
        try await eventually { self.model.isRecording }
        captures[0].emit(.meter([255]))
        captures[1].emit(.meter([UInt8](repeating: 80, count: 32)))
        try await eventually { self.model.meter.levels.last == 80 }
        model.stop()
        XCTAssertEqual(model.meter.levels, [UInt8](repeating: 0, count: 32))
    }

    func testRouteAndWatchdogDoNotFightAnActiveSystemInterruption() async throws {
        try await begin()
        model.audioInterrupted()
        model.audioInputChanged()
        model.checkCaptureHealth()
        model.audioRouteChanged(reason: AVAudioSession.RouteChangeReason.newDeviceAvailable.rawValue)
        try await eventually { !self.model.isFinishing }
        try await Task.sleep(for: .milliseconds(50))
        XCTAssertEqual(captures.count, 1)
        XCTAssertFalse(model.isStarting)
        model.audioInterruptionEnded(shouldResume: true)
        try await eventually { self.model.isRecording }
        XCTAssertEqual(captures.count, 2)
    }

    func testMediaResetRecoversButPreservesSystemVeto() async throws {
        try await begin()
        model.audioServicesLost()
        model.audioInputChanged()
        model.audioRouteChanged(reason: AVAudioSession.RouteChangeReason.newDeviceAvailable.rawValue)
        try await eventually { !self.model.isFinishing }
        XCTAssertEqual(captures.count, 1)
        model.audioServicesReset()
        try await eventually { self.model.isRecording }
        model.audioInterrupted()
        model.audioInterruptionEnded(shouldResume: false)
        model.audioServicesLost(); model.audioServicesReset()
        try await eventually { !self.model.isFinishing }
        XCTAssertEqual(captures.count, 2)
        XCTAssertFalse(model.isRecording)
    }

    func testConnectivityChangesNeverPauseLocalRecording() async throws {
        try await begin()
        let id = model.listeningSessionID
        model.networkChanged(.wifi)
        model.networkChanged(.offline)
        XCTAssertTrue(model.partsFailing, "The recording screen shows that the audio is waiting to sync")
        model.networkChanged(.cellular)
        try await eventually { !self.model.partsFailing }
        XCTAssertTrue(model.isRecording)
        XCTAssertEqual(model.listeningSessionID, id)
        XCTAssertEqual(captures.count, 1)
    }

    func testRecoveryCanOutlastThreeFailuresAndStillHasAFiniteBudget() async throws {
        makeModel(retryDelays: [.milliseconds(10), .milliseconds(20), .milliseconds(30), .milliseconds(40)])
        try await begin()
        failuresRemaining = 4
        model.audioInputChanged()
        try await eventually { self.model.isRecording }
        XCTAssertEqual(captures.count, 6)
        failuresRemaining = 100
        model.audioInputChanged()
        try await eventually { self.captures.count == 11 && !self.model.isStarting && !self.model.isFinishing }
        try await Task.sleep(for: .milliseconds(150))
        XCTAssertEqual(captures.count, 11, "Recovery must not loop forever")
        XCTAssertTrue(model.isListening)
        model.stop()
        model.audioInputChanged()
        model.audioRouteChanged(reason: AVAudioSession.RouteChangeReason.newDeviceAvailable.rawValue)
        XCTAssertFalse(model.isStarting)
    }

    func testInterruptionPreservesSessionAndAutomaticallyResumesInBackgroundAfterFinalizing() async throws {
        try await begin()
        let session = model.listeningSessionID
        let started = try XCTUnwrap(model.startedAt)
        captures[0].blockStop()
        foreground = false
        model.audioInterrupted()
        XCTAssertTrue(model.isListening)
        XCTAssertFalse(model.isRecording)
        XCTAssertNotNil(model.pauseReason)
        XCTAssertNotNil(model.pausedAt)
        model.audioInterruptionEnded(shouldResume: true)
        model.audioInterruptionEnded(shouldResume: true)
        try await eventually { self.captures[0].stopCalls == 1 }
        XCTAssertEqual(captures.count, 1, "Resumption must wait for accepted audio to be saved")
        XCTAssertEqual(captures[0].deactivation, false, "The OS already deactivated the interrupted session")
        try await Task.sleep(for: .milliseconds(50))
        captures[0].releaseStop()
        try await eventually { self.model.isRecording }
        XCTAssertEqual(captures.count, 2, "Duplicate notifications must not create multiple engines")
        XCTAssertEqual(model.listeningSessionID, session)
        XCTAssertNil(model.pauseReason)
        XCTAssertNil(model.pausedAt)
        XCTAssertGreaterThan(try XCTUnwrap(model.startedAt), started, "Recording timer must exclude interruption time")
        captures[0].emit(.failed("stale capture"))
        captures[0].emit(.speech(true))
        try await Task.sleep(for: .milliseconds(30))
        XCTAssertTrue(model.isRecording)
        XCTAssertFalse(model.isSpeaking)
    }

    func testStopWhileFinalizingPreventsQueuedAndFutureResumption() async throws {
        try await begin()
        let id = try XCTUnwrap(model.listeningSessionID)
        captures[0].blockStop()
        model.audioInterrupted()
        model.audioInterruptionEnded(shouldResume: true)
        model.stopFromLiveActivity(sessionID: id.uuidString)
        captures[0].releaseStop()
        try await eventually { !self.model.isFinishing }
        model.audioInterruptionEnded(shouldResume: true)
        model.resumeOnForeground()
        try await Task.sleep(for: .milliseconds(30))
        XCTAssertFalse(model.isListening)
        XCTAssertFalse(model.isRecording)
        XCTAssertFalse(model.isStarting)
        XCTAssertEqual(captures.count, 1)
    }

    func testSystemVetoRequiresManualResume() async throws {
        try await begin()
        model.audioInterrupted()
        model.audioInterruptionEnded(shouldResume: false)
        try await eventually { !self.model.isFinishing }
        model.resumeOnForeground()
        try await Task.sleep(for: .milliseconds(30))
        XCTAssertEqual(captures.count, 1)
        XCTAssertTrue(model.isListening)
        XCTAssertFalse(model.isRecording)
        model.resume()
        try await eventually { self.model.isRecording }
        XCTAssertEqual(captures.count, 2)
    }

    func testManualPauseKeepsTheSessionAndIgnoresAutomaticResumeEvents() async throws {
        try await begin()
        let id = model.listeningSessionID
        model.pauseRecording()
        try await eventually { !self.model.isFinishing }
        model.resumeOnForeground()
        model.audioInterrupted()
        model.audioInterruptionEnded(shouldResume: true)
        model.audioServicesLost()
        model.audioServicesReset()
        XCTAssertEqual(model.listeningSessionID, id)
        XCTAssertFalse(model.isRecording)
        XCTAssertFalse(model.isStarting)
        XCTAssertEqual(captures.count, 1)

        model.resume()
        try await eventually { self.model.isRecording }
        XCTAssertEqual(model.listeningSessionID, id)
        XCTAssertEqual(captures.count, 2)
    }

    func testForegroundRecoversMissingEndNotificationAndFailedResumeStaysPaused() async throws {
        try await begin()
        model.audioInterrupted()
        failNextStart = true
        model.resumeOnForeground()
        try await eventually { self.captures.count == 2 && !self.model.isStarting && !self.model.isFinishing }
        XCTAssertTrue(model.isListening)
        XCTAssertFalse(model.isRecording)
        XCTAssertNotNil(model.pauseReason)
        model.resumeOnForeground()
        try await eventually { self.model.isRecording }
        XCTAssertEqual(captures.count, 3)
    }

    func testTransientResumeFailureRetriesAutomaticallyAndStopCancelsBackoff() async throws {
        try await begin()
        model.audioInterrupted()
        failNextStart = true
        model.audioInterruptionEnded(shouldResume: true)
        try await eventually { self.captures.count == 2 && !self.model.isStarting }
        try await eventually { self.model.isRecording }
        XCTAssertEqual(captures.count, 3)
        model.audioInterrupted()
        failNextStart = true
        model.audioInterruptionEnded(shouldResume: true)
        try await eventually { self.captures.count == 4 && !self.model.isStarting }
        model.stop()
        try await Task.sleep(for: .milliseconds(1100))
        XCTAssertEqual(captures.count, 4)
        XCTAssertFalse(model.isListening)
    }

    func testSecondInterruptionDuringSlowResumeCannotBeRevivedByLateActivation() async throws {
        try await begin()
        model.audioInterrupted()
        blockNextStart = true
        model.audioInterruptionEnded(shouldResume: true)
        try await eventually { self.captures.count == 2 && self.captures[1].isStartWaiting }
        model.audioInterrupted()
        captures[1].releaseStart() // Model an OS activation that ignores task cancellation.
        try await eventually { !self.model.isFinishing }
        XCTAssertFalse(model.isRecording)
        XCTAssertFalse(model.isStarting)
        XCTAssertTrue(model.isListening)
        XCTAssertEqual(captures[1].stopCalls, 1)
        XCTAssertEqual(captures[1].deactivation, true, "Release an OS activation that completed after cancellation")
        model.audioInterruptionEnded(shouldResume: true)
        try await eventually { self.model.isRecording }
        XCTAssertEqual(captures.count, 3)
    }

    func testStopDuringSlowInitialActivationNeverShowsRecording() async throws {
        blockNextStart = true
        model.start(length: 3600)
        try await eventually { self.captures.count == 1 && self.captures[0].isStartWaiting }
        model.stop()
        captures[0].releaseStart()
        try await eventually { !self.model.isFinishing }
        XCTAssertFalse(model.isListening)
        XCTAssertFalse(model.isRecording)
        XCTAssertFalse(model.isStarting)
        XCTAssertEqual(captures[0].stopCalls, 1)
        XCTAssertEqual(captures[0].deactivation, true)
    }

    func testAccountSwitchAndRelaunchNeverResumeAnOldSession() async throws {
        try await begin()
        model.audioInterrupted()
        model.configure(scope: "other-user", client: client())
        model.audioInterruptionEnded(shouldResume: true)
        model.resumeOnForeground()
        try await eventually { !self.model.isFinishing }
        XCTAssertFalse(model.isListening)
        XCTAssertEqual(captures.count, 1)
        let reopened = ListeningModel(storageRoot: root, observeAudio: false, observeNetwork: false)
        reopened.configure(scope: "interruption-test", client: client())
        addTeardownBlock { await reopened.drain() }
        reopened.audioInterruptionEnded(shouldResume: true)
        reopened.resumeOnForeground()
        XCTAssertFalse(reopened.isListening)
        XCTAssertFalse(reopened.isStarting)
    }

    private func begin() async throws {
        model.start(length: 3600)
        try await eventually { self.model.isRecording && self.model.localSessions.first?.isRegistered == true }
    }

    func testPlannedEndFinalizesCaptureAndCannotBeResumed() async throws {
        try await begin()
        let deadline = try XCTUnwrap(model.plannedEndAt)
        XCTAssertFalse(model.checkPlannedEnd(now: deadline.addingTimeInterval(-1)))
        XCTAssertTrue(model.checkPlannedEnd(now: deadline))
        try await eventually { !self.model.isFinishing }
        XCTAssertEqual(captures[0].stopCalls, 1)
        XCTAssertFalse(model.isListening); XCTAssertNil(model.plannedEndAt)
        XCTAssertEqual(model.notice, "Rewind stopped after 1 hour.")
        model.resume(); model.audioInterruptionEnded(shouldResume: true); model.resumeOnForeground()
        XCTAssertFalse(model.isStarting); XCTAssertEqual(captures.count, 1)
    }

    func testFreePlanKeepsRewindsToAnHour_andAsksForProInstead() {
        model.isPro = false
        model.start(length: 7200)
        XCTAssertTrue(model.paywallRequested, "a Pro length on a Free plan opens the paywall instead of recording")
        XCTAssertFalse(model.isListening || model.isStarting); XCTAssertEqual(model.sessionLength, 3600)
        XCTAssertEqual(model.lengthChoiceLabel(7200), "2 hours · Pro"); XCTAssertEqual(model.lengthChoiceLabel(3600), "1 hour")
        model.paywallRequested = false; model.isPro = true
        XCTAssertEqual(model.lengthChoiceLabel(7200), "2 hours")
    }

    func testSessionLengthIsTheDeadline_andTheEndSaysDuration() async throws {
        model.isPro = true
        model.start(length: 7200)
        XCTAssertFalse(model.showStartPage); XCTAssertEqual(model.sessionLength, 7200)
        try await eventually { self.model.isRecording && self.model.localSessions.first?.isRegistered == true }
        let started = try XCTUnwrap(model.startedAt), planned = try XCTUnwrap(model.plannedEndAt), session = try XCTUnwrap(model.listeningSessionID)
        XCTAssertEqual(planned.timeIntervalSince(started), 7200, accuracy: 1)
        XCTAssertFalse(model.checkPlannedEnd(now: planned.addingTimeInterval(-1)))
        XCTAssertTrue(model.checkPlannedEnd(now: planned))
        try await eventually { !self.model.isFinishing && self.model.endingSessionID == nil && !InterruptionProtocol.ends.isEmpty }
        XCTAssertEqual(model.notice, "Rewind stopped after 2 hours.")
        XCTAssertEqual(InterruptionProtocol.ends.map(\.session), [session.uuidString.lowercased()])
        XCTAssertEqual(InterruptionProtocol.ends.map(\.reason), ["duration"])
        let store = try ListeningStore(scope: "interruption-test", root: root)
        XCTAssertTrue(try EchoSessionStore(store: store).sessions().isEmpty, "Nothing of an ended Rewind stays on the iPhone")
        XCTAssertEqual(UserDefaults.standard.double(forKey: "impo.echo.sessionLength.interruption-test"), 7200)
        model.toggle(); XCTAssertTrue(model.showStartPage); XCTAssertFalse(model.isStarting)
        XCTAssertEqual(model.startDefaults.length, 7200, "the page opens with the last length")
        model.start(length: 99); XCTAssertFalse(model.isStarting, "unknown lengths never start")
    }

    func testPauseAndRecorderReplacementKeepOriginalPlannedEnd() async throws {
        try await begin()
        let deadline = try XCTUnwrap(model.plannedEndAt)
        model.audioInterrupted(); try await eventually { !self.model.isFinishing }
        model.resume(); try await eventually { self.model.isRecording }
        XCTAssertEqual(model.plannedEndAt, deadline)
        model.audioInterrupted(); try await eventually { !self.model.isFinishing }
        foreground = false
        XCTAssertTrue(model.checkPlannedEnd(now: deadline))
        model.audioInterruptionEnded(shouldResume: true)
        XCTAssertFalse(model.isListening); XCTAssertFalse(model.isStarting)
        XCTAssertEqual(captures.count, 2)
    }

    func testPlannedEndWhileMicrophoneStartsDoesNotReviveLateCapture() async throws {
        blockNextStart = true; model.start(length: 3600)
        try await eventually { self.captures.first?.isStartWaiting == true }
        XCTAssertTrue(model.checkPlannedEnd(now: try XCTUnwrap(model.plannedEndAt)))
        captures[0].releaseStart()
        try await eventually { !self.model.isFinishing }
        XCTAssertFalse(model.isRecording); XCTAssertFalse(model.isListening)
        XCTAssertEqual(captures[0].stopCalls, 1)
    }

    private func client() -> InstantClient {
        InstantClient(baseURL: URL(string: "https://interruption.invalid")!, bearerToken: "test", session: http)
    }
    private func eventually(_ predicate: () -> Bool, file: StaticString = #filePath, line: UInt = #line) async throws {
        for _ in 0..<200 {
            if predicate() { return }
            try await Task.sleep(for: .milliseconds(10))
        }
        XCTFail("Timed out waiting for audio lifecycle", file: file, line: line)
    }
}

private final class ControlledCapture: ListeningCaptureSession, @unchecked Sendable {
    private let lock = NSLock()
    private var holdStart: Bool
    private let failStart: Bool
    private var holdStop = false
    private var starting: CheckedContinuation<Void, Never>?
    private var stopping: CheckedContinuation<Void, Never>?
    private var stops = 0
    private var deactivate: Bool?
    private var receiving = true
    private let update: @Sendable (ListeningCapture.Update) -> Void
    init(blockStart: Bool, failStart: Bool, update: @escaping @Sendable (ListeningCapture.Update) -> Void) {
        self.holdStart = blockStart; self.failStart = failStart; self.update = update
    }
    var isReceivingAudio: Bool { lock.withLock { receiving } }
    func setReceiving(_ value: Bool) { lock.withLock { receiving = value } }
    var isStartWaiting: Bool { lock.withLock { starting != nil } }
    var stopCalls: Int { lock.withLock { stops } }
    var deactivation: Bool? { lock.withLock { deactivate } }
    func start() async throws {
        await withCheckedContinuation { continuation in
            let wait = lock.withLock { if holdStart { starting = continuation; return true }; return false }
            if !wait { continuation.resume() }
        }
        if failStart { throw ListeningCaptureError.invalidRoute }
    }
    func stop(deactivateSession: Bool) async -> String? {
        await withCheckedContinuation { continuation in
            let wait = lock.withLock {
                stops += 1; deactivate = deactivateSession
                if holdStop { stopping = continuation; return true }; return false
            }
            if !wait { continuation.resume() }
        }
        return nil
    }
    func blockStop() { lock.withLock { holdStop = true } }
    func releaseStart() {
        let pending = lock.withLock { holdStart = false; let c = starting; starting = nil; return c }
        pending?.resume()
    }
    func releaseStop() {
        let pending = lock.withLock { holdStop = false; let c = stopping; stopping = nil; return c }
        pending?.resume()
    }
    func emit(_ event: ListeningCapture.Update) { update(event) }
}

private final class InterruptionProtocol: URLProtocol, @unchecked Sendable {
    private static let lock = NSLock()
    nonisolated(unsafe) private static var ended: [(session: String, reason: String)] = []
    static var ends: [(session: String, reason: String)] { lock.withLock { ended } }
    static func reset() { lock.withLock { ended = [] } }
    override class func canInit(with request: URLRequest) -> Bool { request.url?.host == "interruption.invalid" }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func startLoading() {
        if let url = request.url, request.httpMethod == "POST", url.lastPathComponent == "end" {
            let reason = listeningTestRequestBody(request)["reason"] as? String ?? ""
            Self.lock.withLock { Self.ended.append((url.deletingLastPathComponent().lastPathComponent, reason)) }
        }
        if replyEchoLifecycleIfNeeded() { return }
        client?.urlProtocol(self, didFailWithError: URLError(.notConnectedToInternet))
    }
    override func stopLoading() {}
}
