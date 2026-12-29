import XCTest
@testable import Instant

final class WatchSpeechEndpointTests: XCTestCase {
    private typealias Outcome = WatchSpeechEndpoint.Outcome
    private enum Sound { case room(Double), speech(Double) }

    private func run(_ parts: [(Sound, TimeInterval)]) -> (outcome: Outcome, at: TimeInterval) {
        var endpoint = WatchSpeechEndpoint()
        var step = 0
        for (sound, seconds) in parts {
            for _ in 0..<Int((seconds / WatchSpeechEndpoint.sampleSeconds).rounded()) {
                step += 1
                let level = switch sound {
                case .room(let level): level + [0, 2, -2, 1][step % 4]
                case .speech(let level): level + [0, -4, -16, -2][step % 4]
                }
                let time = Double(step) * WatchSpeechEndpoint.sampleSeconds
                let outcome = endpoint.add(level: level, at: time)
                if outcome != .listening { return (outcome, time) }
            }
        }
        return (.listening, Double(step) * WatchSpeechEndpoint.sampleSeconds)
    }

    func testFinishesShortlyAfterSpeechEnds() {
        for room in [-60.0, -50, -38] {
            let result = run([(.room(room), 1), (.speech(-20), 3), (.room(room), 5)])
            XCTAssertEqual(result.outcome, .finished, "room \(room)")
            XCTAssertEqual(result.at, 5.2, accuracy: 0.3, "room \(room)")
        }
    }

    func testSpeechFromTheFirstMomentIsHeard() {
        let result = run([(.speech(-22), 4), (.room(-52), 5)])
        XCTAssertEqual(result.outcome, .finished)
        XCTAssertEqual(result.at, 5.2, accuracy: 0.3)
    }

    func testPausesInsideASentenceAndAfterAnOpeningWordDoNotEndIt() {
        XCTAssertEqual(run([(.room(-50), 0.6), (.speech(-22), 1.5), (.room(-50), 0.5), (.speech(-22), 1.5), (.room(-50), 1)]).outcome, .listening)
        XCTAssertEqual(run([(.room(-50), 0.6), (.speech(-22), 0.5), (.room(-50), 1.7), (.speech(-22), 2), (.room(-50), 1)]).outcome, .listening)
    }

    func testSilenceAndTheStartCueAreDiscardedAfterFiveSeconds() {
        for room in [-160.0, -55, -30] {
            let result = run([(.speech(-10), 0.4), (.room(room), 8)])
            XCTAssertEqual(result.outcome, .nothingHeard, "room \(room)")
            XCTAssertEqual(result.at, 5, accuracy: 0.1, "room \(room)")
        }
    }

    func testAFirstWordNearTheTimeoutIsKept() {
        let result = run([(.room(-50), 4.9), (.speech(-22), 2), (.room(-50), 3)])
        XCTAssertEqual(result.outcome, .finished)
        XCTAssertEqual(result.at, 8.1, accuracy: 0.3)
    }
}
