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
    mutating func failed(at date: Date = Date()) {
        nextAttempt = date.addingTimeInterval(min(300, 30 * pow(2, Double(failures))))
        failures = min(4, failures + 1)
    }
    mutating func reset() { failures = 0; nextAttempt = .distantPast }
}
