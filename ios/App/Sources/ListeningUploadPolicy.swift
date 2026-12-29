import Foundation

struct ListeningUploadPolicy {
    enum Network { case offline, wifi, cellular }
}

/// In-memory transport pacing, never durable execution state. New audio and UI
/// refreshes must not hammer a failing connection. Explicit retries may bypass it.
struct RewindUploadRetry {
    private var failures = 0
    private var nextAttempt = Date.distantPast
    func allowsAttempt(at date: Date = Date()) -> Bool { date >= nextAttempt }
    var delay: TimeInterval { max(0, nextAttempt.timeIntervalSinceNow) }
    mutating func failed(at date: Date = Date()) {
        nextAttempt = date.addingTimeInterval(min(300, 30 * pow(2, Double(failures))))
        failures = min(4, failures + 1)
    }
    mutating func reset() { failures = 0; nextAttempt = .distantPast }
}

enum RewindCopy {
    static let freeLimit = String(localized: "Impo Free records up to 1 hour. Choose 1 hour, or upgrade to Impo Pro for longer Rewinds.")
    static let consentRequired = String(localized: "Allow AI processing in Impo to use Rewind.")
    static let watchConsentRequired = String(localized: "Allow AI processing in Impo on your iPhone to use Rewind.")
    static let startNeedsConnection = String(localized: "Rewind needs a connection to start.")
    static let startRefused = String(localized: "Couldn't start Rewind. Try again.")
    static let stoppedWhenClosed = String(localized: "Rewind stopped when the app closed.")
    static let audioChoiceNotSaved = String(localized: "Couldn't save your choice. Check your connection and try again.")
    static let partsFailing = String(localized: "No connection. Audio will sync later.")
    static let stopWhileWaiting = String(localized: "Some audio hasn't reached Impo yet. It stays on this device and syncs when you're back online.")
    static let queuedToSync = String(localized: "Audio queued to sync.")
    static let queuedUnavailable = String(localized: "This Rewind couldn’t sync. Audio is still on this device.")
    static let partsDropped = String(localized: "Some audio didn't reach Impo before you stopped and wasn't saved.")
}

enum RewindStopBudget {
    static let uploads: TimeInterval = 12
    static let end: TimeInterval = 8
    static let endRetryWindow: TimeInterval = 86_400
    static let registrationWindow: TimeInterval = 7 * 86_400 - 3_600
}

enum RewindDeadline {
    @MainActor static func run<Value: Sendable>(seconds: TimeInterval, _ work: @escaping @MainActor () async -> Value) async -> Value {
        let task = Task { @MainActor in await work() }
        let timer = Task {
            try? await Task.sleep(for: .seconds(seconds))
            task.cancel()
        }
        let value = await task.value
        timer.cancel()
        return value
    }
}
