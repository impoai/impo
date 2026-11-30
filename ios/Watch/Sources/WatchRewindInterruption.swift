import Foundation

/// Why a Watch Rewind is paused. The raw value goes to diagnostics; it carries no audio or user text.
enum WatchRewindPauseReason: String, Sendable, Equatable {
    /// The system took the audio session, for example for a call on this watch.
    case interruption
    /// The current recorder stopped without the app asking.
    case recorderStopped
    /// The audio services restarted.
    case mediaReset
    /// The microphone could not be started again.
    case resumeFailed
}

/**
 * The decisions for a Watch Rewind that the system interrupts: pause, then resume the same session when
 * the system allows it, or wait for the person to tap Resume. Pure and Foundation-only: it does no audio,
 * file or UI work, so every rule is testable on its own. `WatchRewindRecovery` carries out its actions.
 *
 * Rules (mirroring the iPhone's ListeningModel, without its engine):
 * - An interruption pauses; it is never a stop. The session, its parts and its planned end are kept.
 * - Only a system recommendation to resume starts the microphone by itself, with bounded retries.
 *   Each interruption takes one recommendation to resume and one retry budget; repeats add nothing.
 *   A later recommendation not to resume always wins: it cancels retries and any attempt in flight.
 * - A media services reset is not the end of an interruption: while the system holds audio it waits.
 * - A recommendation not to resume, a failed foreground attempt or spent retries wait for Resume.
 * - Returning to the app tries once, unless the system said not to resume.
 * - A planned end that passed while paused ends the Rewind instead of resuming it.
 * - Every attempt has a token; a late result, retry or duplicate notification for another token is ignored.
 */
struct WatchRewindInterruptionPolicy: Equatable, Sendable {
    struct Pause: Equatable, Sendable {
        var reason: WatchRewindPauseReason
        /// The system still holds audio: no resumption recommendation has arrived since it began.
        var systemHolds: Bool
        /// Only the person's Resume may start the microphone (the system said not to resume, or attempts failed).
        var manualOnly: Bool
        /// This interruption already had its resumption recommendation; repeats of it are ignored.
        var endSeen = false
    }

    enum Phase: Equatable, Sendable {
        case idle
        case recording
        case paused(Pause)
        /// A resume attempt is running; `retrying` attempts may schedule another after failure.
        case resuming(attempt: Int, retrying: Bool, pause: Pause)
    }

    enum Event: Equatable, Sendable {
        case started
        case interruptionBegan
        case interruptionEnded(shouldResume: Bool)
        case recorderStopped
        case mediaServicesReset
        case appBecameActive
        case userResume
        case resumeSucceeded(attempt: Int)
        case resumeFailed(attempt: Int)
        case retryDue(attempt: Int)
        case stopped
    }

    enum Action: Equatable, Sendable {
        /// Close the part being written (kept only if readable and non-empty) and show the pause.
        case pauseCapture(WatchRewindPauseReason)
        /// Activate audio and record the next part of the same session.
        case resume(attempt: Int)
        /// Ask for `retryDue(attempt:)` after the delay.
        case scheduleRetry(attempt: Int, after: TimeInterval)
        /// Drop any scheduled retry.
        case cancelRetry
        /// The planned end passed while paused: end the Rewind as at its planned end.
        case endAtPlannedEnd
        /// The pause changed (reason or whether Resume is the only way back).
        case updatePause
    }

    /// Delays before each automatic retry after the system recommended resuming. Bounded on purpose.
    static let retryDelays: [TimeInterval] = [1, 2, 4, 8, 15]

    private(set) var phase: Phase = .idle
    private var nextAttempt = 0
    private var retryIndex = 0
    private var pendingRetry: Int?

    var pause: Pause? {
        switch phase {
        case .paused(let pause), .resuming(_, _, let pause): pause
        case .idle, .recording: nil
        }
    }

    var isPaused: Bool { pause != nil }

    mutating func handle(_ event: Event, pastPlannedEnd: Bool) -> [Action] {
        switch (phase, event) {
        case (_, .started):
            phase = .recording; retryIndex = 0; pendingRetry = nil
            return []
        case (.idle, _):
            return []
        case (_, .stopped):
            let hadRetry = pendingRetry != nil
            phase = .idle; pendingRetry = nil; retryIndex = 0; nextAttempt += 1
            return hadRetry ? [.cancelRetry] : []

        case (.recording, .interruptionBegan):
            phase = .paused(Pause(reason: .interruption, systemHolds: true, manualOnly: false)); retryIndex = 0
            return [.pauseCapture(.interruption)]
        case (.recording, .recorderStopped):
            // Not a system signal: wait for one, or for Resume. Never take the microphone back blindly.
            phase = .paused(Pause(reason: .recorderStopped, systemHolds: false, manualOnly: true))
            return [.pauseCapture(.recorderStopped)]
        case (.recording, .mediaServicesReset):
            phase = .paused(Pause(reason: .mediaReset, systemHolds: false, manualOnly: false)); retryIndex = 0
            return [.pauseCapture(.mediaReset)] + beginAttempt(retrying: true, pastPlannedEnd: pastPlannedEnd)
        case (.recording, _):
            // Duplicate or late end notices, foregrounding and stale attempt results change nothing while recording.
            return []

        case (.paused, .interruptionBegan):
            // A new interruption: a scheduled retry is obsolete, the system holds audio again, and the next
            // recommendation gets a fresh retry budget.
            let cancel = cancelPending()
            phase = .paused(Pause(reason: .interruption, systemHolds: true, manualOnly: false)); retryIndex = 0
            return cancel + [.updatePause]
        case (.resuming, .interruptionBegan):
            // Raised while an attempt ran: its result is obsolete, and any part it started is closed again.
            let cancel = cancelPending()
            phase = .paused(Pause(reason: .interruption, systemHolds: true, manualOnly: false)); retryIndex = 0
            return cancel + [.pauseCapture(.interruption)]
        case (.paused(var pause), .interruptionEnded(let shouldResume)):
            if !shouldResume {
                // "Do not resume" always wins, even after an earlier "resume": no scheduled retry may start audio.
                guard !pause.manualOnly || pendingRetry != nil || pause.systemHolds else { return [] }
                let cancel = cancelPending()
                pause.endSeen = true; pause.systemHolds = false; pause.manualOnly = true; phase = .paused(pause)
                return cancel + [.updatePause]
            }
            // One recommendation to resume per interruption: a repeat neither restarts attempts nor refills retries.
            guard !pause.endSeen else { return [] }
            pause.endSeen = true; pause.systemHolds = false; pause.manualOnly = false; phase = .paused(pause)
            let cancel = cancelPending()
            return cancel + beginAttempt(retrying: true, pastPlannedEnd: pastPlannedEnd)
        case (.resuming(_, _, var pause), .interruptionEnded(false)):
            // Raised while an attempt ran: its success must not override the veto, and any part it started is closed.
            let cancel = cancelPending()
            pause.endSeen = true; pause.systemHolds = false; pause.manualOnly = true; phase = .paused(pause)
            return cancel + [.pauseCapture(pause.reason)]
        case (.paused(let pause), .mediaServicesReset):
            // Not an end of interruption: while the system holds audio, after "do not resume", or with a retry
            // already scheduled, it starts nothing.
            guard !pause.manualOnly, !pause.systemHolds, pendingRetry == nil else { return [] }
            return beginAttempt(retrying: true, pastPlannedEnd: pastPlannedEnd)
        case (.paused(let pause), .appBecameActive):
            // The fallback for a missing end notice: one attempt, never against the system's "do not resume".
            guard !pause.manualOnly, pendingRetry == nil else { return pastPlannedEnd ? endAtPlannedEnd() : [] }
            return beginAttempt(retrying: false, pastPlannedEnd: pastPlannedEnd)
        case (.paused, .userResume):
            let cancel = cancelPending()
            return cancel + beginAttempt(retrying: false, pastPlannedEnd: pastPlannedEnd)
        case (.paused, .retryDue(let attempt)):
            guard attempt == pendingRetry else { return [] }
            pendingRetry = nil
            return beginAttempt(retrying: true, pastPlannedEnd: pastPlannedEnd)

        case (.resuming(let current, _, _), .resumeSucceeded(let attempt)):
            guard attempt == current else { return [] }
            phase = .recording; retryIndex = 0
            return []
        case (.resuming(let current, let retrying, var pause), .resumeFailed(let attempt)):
            guard attempt == current else { return [] }
            pause.reason = .resumeFailed
            if retrying, retryIndex < Self.retryDelays.count {
                let delay = Self.retryDelays[retryIndex]; retryIndex += 1
                let retry = takeAttempt(); pendingRetry = retry
                pause.manualOnly = false; phase = .paused(pause)
                return [.updatePause, .scheduleRetry(attempt: retry, after: delay)]
            }
            pause.manualOnly = true; phase = .paused(pause)
            return [.updatePause]
        case (.resuming, _), (.paused, _):
            // A late result for another attempt, a duplicate end notice, or a stopped recorder that is already closed.
            return []
        }
    }

    private mutating func beginAttempt(retrying: Bool, pastPlannedEnd: Bool) -> [Action] {
        guard let pause else { return [] }
        if pastPlannedEnd { return endAtPlannedEnd() }
        let attempt = takeAttempt()
        phase = .resuming(attempt: attempt, retrying: retrying, pause: pause)
        return [.resume(attempt: attempt)]
    }

    private mutating func endAtPlannedEnd() -> [Action] {
        let cancel = cancelPending()
        phase = .idle; retryIndex = 0
        return cancel + [.endAtPlannedEnd]
    }

    private mutating func cancelPending() -> [Action] {
        guard pendingRetry != nil else { return [] }
        pendingRetry = nil
        return [.cancelRetry]
    }

    private mutating func takeAttempt() -> Int { nextAttempt += 1; return nextAttempt }
}

/**
 * Carries out the policy's actions for one Watch Rewind. The audio, file and alert work are closures the
 * session model supplies, so this class owns only ordering, the retry timer and cancellation.
 */
@MainActor
final class WatchRewindRecovery {
    struct Effects {
        /// Close the current part and show the pause; it may end the Rewind itself (storage failure).
        var pauseCapture: @MainActor (WatchRewindPauseReason) -> Void
        /// Activate audio and record the next part; true when recording again.
        var resume: @MainActor () -> Bool
        /// End the Rewind as at its planned end.
        var endAtPlannedEnd: @MainActor () -> Void
        /// The pause or recording state changed; redraw.
        var changed: @MainActor () -> Void
        /// Whether the active Rewind's planned end has passed.
        var pastPlannedEnd: @MainActor () -> Bool
        /// Records an event with metadata only.
        var log: @MainActor (String, [String: String]) -> Void
        /// Waits before a retry; cancellation must end the wait.
        var sleep: @Sendable (TimeInterval) async throws -> Void = { try await Task.sleep(nanoseconds: UInt64($0 * 1_000_000_000)) }
    }

    private(set) var policy = WatchRewindInterruptionPolicy()
    private let effects: Effects
    private var retryTask: Task<Void, Never>?
    private var handling = false
    private var queued: [WatchRewindInterruptionPolicy.Event] = []

    init(effects: Effects) { self.effects = effects }

    var pause: WatchRewindInterruptionPolicy.Pause? { policy.pause }

    /// Applies an event. Events raised while an earlier one is being carried out run after it, in order,
    /// so a resume result can never interleave with the action that produced it.
    func handle(_ event: WatchRewindInterruptionPolicy.Event) {
        queued.append(event)
        guard !handling else { return }
        handling = true
        defer { handling = false }
        while !queued.isEmpty {
            let next = queued.removeFirst()
            let before = policy.phase
            let actions = policy.handle(next, pastPlannedEnd: effects.pastPlannedEnd())
            if before != policy.phase || !actions.isEmpty { effects.log("watch.rewind.\(Self.name(next))", ["phase": Self.name(policy.phase)]) }
            for action in actions { perform(action) }
            if before != policy.phase { effects.changed() }
        }
    }

    private func perform(_ action: WatchRewindInterruptionPolicy.Action) {
        switch action {
        case .pauseCapture(let reason):
            effects.pauseCapture(reason)
        case .resume(let attempt):
            let ok = effects.resume()
            effects.log(ok ? "watch.rewind.resumed" : "watch.rewind.resume_failed", ["attempt": String(attempt)])
            queued.append(ok ? .resumeSucceeded(attempt: attempt) : .resumeFailed(attempt: attempt))
        case .scheduleRetry(let attempt, let delay):
            retryTask?.cancel()
            let sleep = effects.sleep
            retryTask = Task { [weak self] in
                do { try await sleep(delay) } catch { return }
                guard !Task.isCancelled else { return }
                self?.handle(.retryDue(attempt: attempt))
            }
        case .cancelRetry:
            retryTask?.cancel(); retryTask = nil
        case .endAtPlannedEnd:
            retryTask?.cancel(); retryTask = nil
            effects.endAtPlannedEnd()
        case .updatePause:
            effects.changed()
        }
    }

    private static func name(_ event: WatchRewindInterruptionPolicy.Event) -> String {
        switch event {
        case .started: "started"
        case .interruptionBegan: "interruption_began"
        case .interruptionEnded(let resume): resume ? "interruption_ended_resume" : "interruption_ended_no_resume"
        case .recorderStopped: "recorder_stopped"
        case .mediaServicesReset: "media_reset"
        case .appBecameActive: "app_active"
        case .userResume: "user_resume"
        case .resumeSucceeded: "resume_succeeded"
        case .resumeFailed: "resume_failed"
        case .retryDue: "retry_due"
        case .stopped: "stopped"
        }
    }

    static func name(_ phase: WatchRewindInterruptionPolicy.Phase) -> String {
        switch phase {
        case .idle: "idle"
        case .recording: "recording"
        case .paused(let pause): "paused_\(pause.reason.rawValue)\(pause.manualOnly ? "_manual" : "")"
        case .resuming: "resuming"
        }
    }
}
