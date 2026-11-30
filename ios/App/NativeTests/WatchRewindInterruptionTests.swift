import Foundation
import XCTest
@testable import Instant

/// The Watch Rewind interruption policy (ios/Watch/Sources/WatchRewindInterruption.swift), compiled into this
/// bundle as the watch compiles it. These tests inject events; they do not qualify real calls on a watch.
final class WatchRewindInterruptionPolicyTests: XCTestCase {
    private func recording() -> WatchRewindInterruptionPolicy {
        var policy = WatchRewindInterruptionPolicy()
        _ = policy.handle(.started, pastPlannedEnd: false)
        return policy
    }

    func testInterruptionPausesInsteadOfStopping() {
        var policy = recording()
        XCTAssertEqual(policy.handle(.interruptionBegan, pastPlannedEnd: false), [.pauseCapture(.interruption)])
        XCTAssertEqual(policy.pause, .init(reason: .interruption, systemHolds: true, manualOnly: false))
        // Duplicate notices neither close another part nor start the microphone.
        XCTAssertEqual(policy.handle(.interruptionBegan, pastPlannedEnd: false), [.updatePause])
        XCTAssertEqual(policy.handle(.retryDue(attempt: 1), pastPlannedEnd: false), [])
    }

    func testShouldResumeStartsOneAttemptAndDuplicateEndIsIgnored() {
        var policy = recording()
        _ = policy.handle(.interruptionBegan, pastPlannedEnd: false)
        let actions = policy.handle(.interruptionEnded(shouldResume: true), pastPlannedEnd: false)
        guard case .resume(let attempt)? = actions.last else { return XCTFail("\(actions)") }
        XCTAssertEqual(policy.handle(.resumeSucceeded(attempt: attempt), pastPlannedEnd: false), [])
        XCTAssertEqual(policy.phase, .recording)
        XCTAssertEqual(policy.handle(.interruptionEnded(shouldResume: true), pastPlannedEnd: false), [])
        XCTAssertEqual(policy.handle(.resumeSucceeded(attempt: attempt), pastPlannedEnd: false), [])
    }

    func testShouldNotResumeWaitsForTheTapAndForegroundDoesNotOverrideIt() {
        var policy = recording()
        _ = policy.handle(.interruptionBegan, pastPlannedEnd: false)
        XCTAssertEqual(policy.handle(.interruptionEnded(shouldResume: false), pastPlannedEnd: false), [.updatePause])
        XCTAssertEqual(policy.pause?.manualOnly, true)
        XCTAssertEqual(policy.handle(.appBecameActive, pastPlannedEnd: false), [])
        XCTAssertEqual(policy.handle(.mediaServicesReset, pastPlannedEnd: false), [])
        guard case .resume? = policy.handle(.userResume, pastPlannedEnd: false).last else { return XCTFail() }
    }

    func testForegroundIsOneAttemptWhenTheEndNoticeNeverArrives() {
        var policy = recording()
        _ = policy.handle(.interruptionBegan, pastPlannedEnd: false)
        guard case .resume(let attempt)? = policy.handle(.appBecameActive, pastPlannedEnd: false).last else { return XCTFail() }
        // A failed fallback attempt does not retry on its own; the person decides.
        XCTAssertEqual(policy.handle(.resumeFailed(attempt: attempt), pastPlannedEnd: false), [.updatePause])
        XCTAssertEqual(policy.pause, .init(reason: .resumeFailed, systemHolds: true, manualOnly: true))
    }

    func testRecorderStoppingOnItsOwnNeverRetakesTheMicrophoneWithoutASignal() {
        var policy = recording()
        XCTAssertEqual(policy.handle(.recorderStopped, pastPlannedEnd: false), [.pauseCapture(.recorderStopped)])
        XCTAssertEqual(policy.handle(.appBecameActive, pastPlannedEnd: false), [])
        // The interruption notice that explains the stop arrives late: the system now decides.
        XCTAssertEqual(policy.handle(.interruptionBegan, pastPlannedEnd: false), [.updatePause])
        guard case .resume? = policy.handle(.interruptionEnded(shouldResume: true), pastPlannedEnd: false).last else { return XCTFail() }
    }

    func testMediaResetPausesAndResumes() {
        var policy = recording()
        let actions = policy.handle(.mediaServicesReset, pastPlannedEnd: false)
        XCTAssertEqual(actions.first, .pauseCapture(.mediaReset))
        guard case .resume? = actions.last else { return XCTFail("\(actions)") }
    }

    func testPlannedEndThatPassedWhilePausedEndsInsteadOfResuming() {
        var policy = recording()
        _ = policy.handle(.interruptionBegan, pastPlannedEnd: false)
        XCTAssertEqual(policy.handle(.interruptionEnded(shouldResume: true), pastPlannedEnd: true), [.endAtPlannedEnd])
        XCTAssertEqual(policy.phase, .idle)
        XCTAssertEqual(policy.handle(.userResume, pastPlannedEnd: true), [])
    }

    func testStaleResultsAndRetriesAfterStopAndRestartChangeNothing() {
        var policy = recording()
        _ = policy.handle(.interruptionBegan, pastPlannedEnd: false)
        guard case .resume(let attempt)? = policy.handle(.interruptionEnded(shouldResume: true), pastPlannedEnd: false).last else { return XCTFail() }
        let failed = policy.handle(.resumeFailed(attempt: attempt), pastPlannedEnd: false)
        guard case .scheduleRetry(let retry, _)? = failed.last else { return XCTFail("\(failed)") }
        XCTAssertEqual(policy.handle(.stopped, pastPlannedEnd: false), [.cancelRetry])
        _ = policy.handle(.started, pastPlannedEnd: false)
        XCTAssertEqual(policy.handle(.retryDue(attempt: retry), pastPlannedEnd: false), [])
        XCTAssertEqual(policy.handle(.resumeSucceeded(attempt: attempt), pastPlannedEnd: false), [])
        XCTAssertEqual(policy.handle(.resumeFailed(attempt: attempt), pastPlannedEnd: false), [])
        XCTAssertEqual(policy.phase, .recording)
    }

    func testANewInterruptionCancelsAScheduledRetry() {
        var policy = recording()
        _ = policy.handle(.interruptionBegan, pastPlannedEnd: false)
        guard case .resume(let attempt)? = policy.handle(.interruptionEnded(shouldResume: true), pastPlannedEnd: false).last else { return XCTFail() }
        guard case .scheduleRetry(let retry, _)? = policy.handle(.resumeFailed(attempt: attempt), pastPlannedEnd: false).last else { return XCTFail() }
        XCTAssertEqual(policy.handle(.interruptionBegan, pastPlannedEnd: false), [.cancelRetry, .updatePause])
        XCTAssertEqual(policy.handle(.retryDue(attempt: retry), pastPlannedEnd: false), [])
        XCTAssertEqual(policy.pause?.systemHolds, true)
    }

    func testMediaResetIsNotTheEndOfAnInterruption() {
        var policy = recording()
        _ = policy.handle(.interruptionBegan, pastPlannedEnd: false)
        // The call still holds audio: a reset must not take the microphone back.
        XCTAssertEqual(policy.handle(.mediaServicesReset, pastPlannedEnd: false), [])
        XCTAssertEqual(policy.pause?.systemHolds, true)
        // After "do not resume" a reset does not reopen it either.
        XCTAssertEqual(policy.handle(.interruptionEnded(shouldResume: false), pastPlannedEnd: false), [.updatePause])
        XCTAssertEqual(policy.handle(.mediaServicesReset, pastPlannedEnd: false), [])
    }

    func testRepeatedResumeNoticesNeitherRestartAttemptsNorRefillTheBudget() {
        var policy = recording()
        _ = policy.handle(.interruptionBegan, pastPlannedEnd: false)
        guard case .resume(var attempt)? = policy.handle(.interruptionEnded(shouldResume: true), pastPlannedEnd: false).last else { return XCTFail() }
        // The same notice twice in a row.
        XCTAssertEqual(policy.handle(.interruptionEnded(shouldResume: true), pastPlannedEnd: false), [])
        // A repeat while a retry is pending keeps that retry and starts nothing.
        guard case .scheduleRetry(let retry, _)? = policy.handle(.resumeFailed(attempt: attempt), pastPlannedEnd: false).last else { return XCTFail() }
        XCTAssertEqual(policy.handle(.interruptionEnded(shouldResume: true), pastPlannedEnd: false), [])
        XCTAssertEqual(policy.handle(.mediaServicesReset, pastPlannedEnd: false), [])
        guard case .resume(let next)? = policy.handle(.retryDue(attempt: retry), pastPlannedEnd: false).last else { return XCTFail() }
        attempt = next
        // Spend the budget, then repeat the notice: still waiting for Resume.
        var attempts = 2
        while true {
            let actions = policy.handle(.resumeFailed(attempt: attempt), pastPlannedEnd: false)
            guard case .scheduleRetry(let due, _)? = actions.last else { break }
            guard case .resume(let again)? = policy.handle(.retryDue(attempt: due), pastPlannedEnd: false).last else { return XCTFail() }
            attempt = again; attempts += 1
        }
        XCTAssertEqual(attempts, WatchRewindInterruptionPolicy.retryDelays.count + 1)
        XCTAssertEqual(policy.pause?.manualOnly, true)
        XCTAssertEqual(policy.handle(.interruptionEnded(shouldResume: true), pastPlannedEnd: false), [])
        XCTAssertEqual(policy.handle(.appBecameActive, pastPlannedEnd: false), [])
        // A new interruption brings a new recommendation and a fresh budget.
        XCTAssertEqual(policy.handle(.interruptionBegan, pastPlannedEnd: false), [.updatePause])
        guard case .resume(let fresh)? = policy.handle(.interruptionEnded(shouldResume: true), pastPlannedEnd: false).last else { return XCTFail() }
        guard case .scheduleRetry? = policy.handle(.resumeFailed(attempt: fresh), pastPlannedEnd: false).last else { return XCTFail() }
    }

    func testALaterDoNotResumeCancelsTheWaitingRetry() {
        var policy = recording()
        _ = policy.handle(.interruptionBegan, pastPlannedEnd: false)
        guard case .resume(let attempt)? = policy.handle(.interruptionEnded(shouldResume: true), pastPlannedEnd: false).last else { return XCTFail() }
        guard case .scheduleRetry(let retry, _)? = policy.handle(.resumeFailed(attempt: attempt), pastPlannedEnd: false).last else { return XCTFail() }
        XCTAssertEqual(policy.handle(.interruptionEnded(shouldResume: false), pastPlannedEnd: false), [.cancelRetry, .updatePause])
        XCTAssertEqual(policy.pause?.manualOnly, true)
        // The old retry and old results cannot start audio; repeats of either notice change nothing.
        XCTAssertEqual(policy.handle(.retryDue(attempt: retry), pastPlannedEnd: false), [])
        XCTAssertEqual(policy.handle(.resumeSucceeded(attempt: attempt), pastPlannedEnd: false), [])
        XCTAssertEqual(policy.handle(.interruptionEnded(shouldResume: false), pastPlannedEnd: false), [])
        XCTAssertEqual(policy.handle(.interruptionEnded(shouldResume: true), pastPlannedEnd: false), [])
        XCTAssertEqual(policy.handle(.appBecameActive, pastPlannedEnd: false), [])
        XCTAssertTrue(policy.isPaused)
    }

    func testDoNotResumeDuringAnAttemptOverridesItsSuccess() {
        var policy = recording()
        _ = policy.handle(.interruptionBegan, pastPlannedEnd: false)
        guard case .resume(let attempt)? = policy.handle(.interruptionEnded(shouldResume: true), pastPlannedEnd: false).last else { return XCTFail() }
        // While the attempt runs: a repeated "resume" is ignored, a "do not resume" closes what it started.
        XCTAssertEqual(policy.handle(.interruptionEnded(shouldResume: true), pastPlannedEnd: false), [])
        XCTAssertEqual(policy.handle(.interruptionEnded(shouldResume: false), pastPlannedEnd: false), [.pauseCapture(.interruption)])
        XCTAssertEqual(policy.handle(.resumeSucceeded(attempt: attempt), pastPlannedEnd: false), [])
        XCTAssertEqual(policy.pause?.manualOnly, true)
    }

    func testIdleIgnoresEverythingButStart() {
        var policy = WatchRewindInterruptionPolicy()
        for event: WatchRewindInterruptionPolicy.Event in [.interruptionBegan, .interruptionEnded(shouldResume: true), .recorderStopped,
                                                         .mediaServicesReset, .appBecameActive, .userResume, .stopped] {
            XCTAssertEqual(policy.handle(event, pastPlannedEnd: false), [])
        }
        XCTAssertEqual(policy.phase, .idle)
    }
}

/// The recovery driver with a stand-in for the watch's capture: the same session, part numbering,
/// planned end and complication rules the session model follows.
@MainActor
final class WatchRewindRecoveryTests: XCTestCase {
    private final class FakeCapture {
        var recording: WatchRecording
        var sequence = 1
        var recordingNow = true
        var resumeResults: [Bool] = []
        var resumeCalls = 0
        var ended = false
        var now: Date
        let defaults: UserDefaults
        var log: [String] = []
        init() {
            now = Date()
            recording = WatchRecording(startedAt: now, plannedEndAt: now.addingTimeInterval(3600), timeZone: "UTC", owner: "alice")
            defaults = UserDefaults(suiteName: "watch-rewind-\(UUID().uuidString)")!
            WatchComplicationState.write(recording: recording, defaults: defaults)
        }
        /// Closes the part being written, as the model's finishPart does for a readable, non-empty file.
        func closePart() {
            guard recordingNow else { return }
            let start = recording.parts.last?.endedAt ?? recording.startedAt
            recording.parts.append(.init(sequence: sequence, startedAt: start, endedAt: start.addingTimeInterval(10)))
            recordingNow = false
        }
    }

    private func recovery(_ capture: FakeCapture, sleep: @escaping @Sendable (TimeInterval) async throws -> Void = { _ in }) -> WatchRewindRecovery {
        WatchRewindRecovery(effects: .init(
            pauseCapture: { _ in capture.closePart(); WatchComplicationState.write(recording: capture.recording, paused: true, defaults: capture.defaults) },
            resume: {
                capture.resumeCalls += 1
                guard capture.resumeResults.isEmpty ? true : capture.resumeResults.removeFirst() else { return false }
                capture.sequence += 1; capture.recordingNow = true
                WatchComplicationState.write(recording: capture.recording, defaults: capture.defaults)
                return true
            },
            endAtPlannedEnd: { capture.closePart(); capture.ended = true },
            changed: {},
            pastPlannedEnd: { capture.now >= capture.recording.plannedEndAt },
            log: { event, _ in capture.log.append(event) },
            sleep: sleep))
    }

    func testResumeContinuesTheSameSessionWithTheNextPartAndKeepsThePlannedEnd() {
        let capture = FakeCapture()
        let id = capture.recording.id, plannedEnd = capture.recording.plannedEndAt
        let recovery = recovery(capture)
        recovery.handle(.started)
        recovery.handle(.interruptionBegan)
        XCTAssertNotNil(recovery.pause)
        XCTAssertFalse(capture.recording.complete)
        XCTAssertNil(WatchComplicationState.countdown(at: capture.now.addingTimeInterval(1), defaults: capture.defaults), "a paused Rewind is not shown as counting down")
        guard case .paused? = Optional(WatchComplicationState.display(at: capture.now.addingTimeInterval(1), defaults: capture.defaults)) else { return XCTFail("not shown as paused") }
        recovery.handle(.interruptionEnded(shouldResume: true))
        XCTAssertNil(recovery.pause)
        XCTAssertEqual(capture.sequence, 2)
        capture.closePart()
        XCTAssertEqual(capture.recording.id, id)
        XCTAssertEqual(capture.recording.plannedEndAt, plannedEnd)
        XCTAssertEqual(capture.recording.parts.map(\.sequence), [1, 2])
        XCTAssertNotNil(WatchComplicationState.countdown(at: capture.now.addingTimeInterval(1), defaults: capture.defaults))
        XCTAssertTrue(capture.log.contains("watch.rewind.interruption_began"))
        XCTAssertTrue(capture.log.contains("watch.rewind.resumed"))
    }

    func testRetriesAreBoundedThenWaitForResume() async {
        let capture = FakeCapture()
        capture.resumeResults = Array(repeating: false, count: 20)
        let recovery = recovery(capture)
        recovery.handle(.started)
        recovery.handle(.interruptionBegan)
        recovery.handle(.interruptionEnded(shouldResume: true))
        for _ in 0..<200 where recovery.pause?.manualOnly != true { await Task.yield() }
        XCTAssertEqual(recovery.pause?.manualOnly, true)
        XCTAssertEqual(capture.resumeCalls, WatchRewindInterruptionPolicy.retryDelays.count + 1)
        recovery.handle(.userResume)
        XCTAssertEqual(capture.resumeCalls, WatchRewindInterruptionPolicy.retryDelays.count + 2)
    }

    func testStopDuringAScheduledRetryPreventsALateResume() async {
        let capture = FakeCapture()
        capture.resumeResults = [false]
        let gate = AsyncGate()
        let recovery = recovery(capture) { _ in await gate.wait() }
        recovery.handle(.started)
        recovery.handle(.interruptionBegan)
        recovery.handle(.interruptionEnded(shouldResume: true))
        XCTAssertEqual(capture.resumeCalls, 1)
        recovery.handle(.stopped)
        await gate.open()
        for _ in 0..<50 { await Task.yield() }
        XCTAssertEqual(capture.resumeCalls, 1)
        XCTAssertEqual(recovery.policy.phase, .idle)
    }

    func testAnInterruptionRaisedDuringResumeRunsAfterIt() {
        let capture = FakeCapture()
        var recovery: WatchRewindRecovery!
        recovery = WatchRewindRecovery(effects: .init(
            pauseCapture: { _ in capture.closePart() },
            resume: {
                capture.resumeCalls += 1
                // The system takes audio again while the next part starts.
                recovery.handle(.interruptionBegan)
                capture.sequence += 1; capture.recordingNow = true
                return true
            },
            endAtPlannedEnd: {}, changed: {}, pastPlannedEnd: { false }, log: { _, _ in }))
        recovery.handle(.started)
        recovery.handle(.interruptionBegan)
        recovery.handle(.interruptionEnded(shouldResume: true))
        XCTAssertEqual(capture.resumeCalls, 1)
        XCTAssertEqual(recovery.pause?.reason, .interruption, "the later interruption wins")
        XCTAssertEqual(capture.recording.parts.map(\.sequence), [1, 2])
    }

    func testNoticesForAStoppedRewindDoNotTouchTheNextOne() {
        let capture = FakeCapture()
        let recovery = recovery(capture)
        recovery.handle(.started)
        recovery.handle(.interruptionBegan)
        recovery.handle(.stopped)
        recovery.handle(.started)
        // The first Rewind's end notice and a reset arrive after the next one started recording.
        recovery.handle(.interruptionEnded(shouldResume: true))
        recovery.handle(.interruptionEnded(shouldResume: false))
        XCTAssertEqual(capture.resumeCalls, 0)
        XCTAssertNil(recovery.pause)
        XCTAssertEqual(recovery.policy.phase, .recording)
    }

    func testDoNotResumeWhileARetryWaitsKeepsTheRetryFromRecording() async {
        let capture = FakeCapture()
        capture.resumeResults = [false]
        let gate = AsyncGate()
        let recovery = recovery(capture) { _ in await gate.wait() }
        recovery.handle(.started)
        recovery.handle(.interruptionBegan)
        recovery.handle(.interruptionEnded(shouldResume: true))
        XCTAssertEqual(capture.resumeCalls, 1)
        recovery.handle(.interruptionEnded(shouldResume: false))
        await gate.open()
        for _ in 0..<50 { await Task.yield() }
        XCTAssertEqual(capture.resumeCalls, 1, "the waiting retry must not start audio after the veto")
        XCTAssertEqual(recovery.pause?.manualOnly, true)
        XCTAssertFalse(capture.recordingNow)
    }

    func testDoNotResumeRaisedDuringResumeWinsOverItsSuccess() {
        let capture = FakeCapture()
        var recovery: WatchRewindRecovery!
        recovery = WatchRewindRecovery(effects: .init(
            pauseCapture: { _ in capture.closePart() },
            resume: {
                capture.resumeCalls += 1
                capture.sequence += 1; capture.recordingNow = true
                // The system changes its recommendation while the next part starts.
                recovery.handle(.interruptionEnded(shouldResume: false))
                return true
            },
            endAtPlannedEnd: {}, changed: {}, pastPlannedEnd: { false }, log: { _, _ in }))
        recovery.handle(.started)
        recovery.handle(.interruptionBegan)
        recovery.handle(.interruptionEnded(shouldResume: true))
        XCTAssertEqual(capture.resumeCalls, 1)
        XCTAssertEqual(recovery.pause?.manualOnly, true, "the attempt's success must not override the veto")
        XCTAssertFalse(capture.recordingNow, "the part the attempt started is closed again")
        XCTAssertEqual(capture.recording.parts.map(\.sequence), [1, 2])
    }

    func testPausedPastThePlannedEndEndsTheRewind() {
        let capture = FakeCapture()
        let recovery = recovery(capture)
        recovery.handle(.started)
        recovery.handle(.interruptionBegan)
        capture.now = capture.recording.plannedEndAt.addingTimeInterval(1)
        recovery.handle(.appBecameActive)
        XCTAssertTrue(capture.ended)
        XCTAssertEqual(capture.resumeCalls, 0)
        XCTAssertEqual(recovery.policy.phase, .idle)
    }
}

final class WatchRewindAccountResumeTests: XCTestCase {
    func testAPausedRewindContinuesOnlyForItsOwnAccount() {
        let alice = WatchRewindAccount(hasPhoneContext: true, phoneOwner: "alice", credentialOwner: "alice")
        XCTAssertTrue(alice.mayContinue(recordingOwnedBy: "alice"))
        // The iPhone switched accounts while the Rewind was paused.
        let bob = WatchRewindAccount(hasPhoneContext: true, phoneOwner: "bob", credentialOwner: "alice")
        XCTAssertFalse(bob.mayContinue(recordingOwnedBy: "alice"))
        // A credential that arrives late names the account a Rewind of unknown owner never had.
        let late = WatchRewindAccount(hasPhoneContext: false, phoneOwner: nil, credentialOwner: "bob")
        XCTAssertFalse(late.mayContinue(recordingOwnedBy: nil))
        // Its own credential arriving late for the same account changes nothing.
        let matching = WatchRewindAccount(hasPhoneContext: true, phoneOwner: "alice", credentialOwner: nil)
        XCTAssertTrue(matching.mayContinue(recordingOwnedBy: "alice"))
        XCTAssertTrue(WatchRewindAccount(hasPhoneContext: false, phoneOwner: nil, credentialOwner: nil).mayContinue(recordingOwnedBy: nil))
    }
}

final class WatchRewindPausedComplicationTests: XCTestCase {
    func testPausedStateIsSharedCompatiblyAndNeverOffersANewRewind() throws {
        let name = "watch-paused-test-\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: name))
        defer { defaults.removePersistentDomain(forName: name) }
        let start = Date(timeIntervalSince1970: 1_800_000_000)
        let recording = WatchRecording(startedAt: start, plannedEndAt: start.addingTimeInterval(3600), timeZone: "UTC", owner: nil)
        let during = start.addingTimeInterval(60)
        WatchComplicationState.write(recording: recording, paused: true, defaults: defaults)
        XCTAssertEqual(WatchComplicationState.display(at: during, defaults: defaults), .paused(WatchRewindCountdown(startedAt: start, plannedEndAt: recording.plannedEndAt)!))
        XCTAssertNil(WatchComplicationState.countdown(at: during, defaults: defaults))
        XCTAssertEqual(WatchComplicationState.display(at: recording.plannedEndAt, defaults: defaults), .idle)
        WatchComplicationState.write(recording: recording, defaults: defaults)
        XCTAssertEqual(WatchComplicationState.display(at: during, defaults: defaults), .recording(WatchRewindCountdown(startedAt: start, plannedEndAt: recording.plannedEndAt)!))
        // State written by a build before pausing existed has no flag and still reads as recording.
        defaults.set(["startedAt": start.timeIntervalSince1970, "plannedEndAt": recording.plannedEndAt.timeIntervalSince1970], forKey: "rewind.countdown")
        XCTAssertNotNil(WatchComplicationState.countdown(at: during, defaults: defaults))
        WatchComplicationState.write(recording: nil, defaults: defaults)
        XCTAssertEqual(WatchComplicationState.display(at: during, defaults: defaults), .idle)
        // The paused complication's link opens the app and never starts a Rewind.
        XCTAssertNil(EchoDeepLink.hours(from: EchoDeepLink.open))
        XCTAssertFalse(EchoDeepLink.isQuestion(EchoDeepLink.open))
    }
}

private actor AsyncGate {
    private var opened = false
    private var waiters: [CheckedContinuation<Void, Never>] = []
    func wait() async {
        if opened { return }
        await withCheckedContinuation { waiters.append($0) }
    }
    func open() {
        opened = true
        waiters.forEach { $0.resume() }; waiters.removeAll()
    }
}
