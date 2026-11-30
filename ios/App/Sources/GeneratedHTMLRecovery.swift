import Foundation

/// A missing WebKit process must not leave an immutable card permanently blank.
/// Recovery is bounded; a user can start another attempt with the Retry button.
struct GeneratedHTMLRecovery {
    enum Phase { case pending, loading, ready, failed, disposed }
    private(set) var phase = Phase.pending
    private(set) var automaticAttempts = 0

    mutating func beginIfNeeded(visible: Bool) -> Bool {
        guard visible, phase == .pending else { return false }
        phase = .loading
        return true
    }

    mutating func finished() {
        guard phase == .loading else { return }
        phase = .ready
    }

    mutating func failed() {
        guard phase == .loading || phase == .ready else { return }
        if automaticAttempts < 2 {
            automaticAttempts += 1
            phase = .pending
        } else {
            phase = .failed
        }
    }

    mutating func retry() {
        guard phase == .failed else { return }
        automaticAttempts = 0
        phase = .pending
    }

    mutating func dispose() { phase = .disposed }
}
