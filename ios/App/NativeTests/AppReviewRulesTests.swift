import Foundation
import XCTest
@testable import Instant

final class AppReviewRulesTests: XCTestCase {
    private let now = Date(timeIntervalSince1970: 2_000_000_000)
    private let version = "1.7.0"

    private func allowed(days: Int = 3, messages: Int = 5, errorAge: TimeInterval? = nil,
                         requestAge: TimeInterval? = nil, versions: Set<String> = [],
                         goodMoment: Bool = true, calm: Bool = true, sameScreen: Bool = true) -> Bool {
        let state = AppReviewRules.State(days: days, messages: messages,
            lastError: errorAge.map { now.addingTimeInterval(-$0) },
            lastRequest: requestAge.map { now.addingTimeInterval(-$0) }, requestedVersions: versions)
        return AppReviewRules.allows(state, now: now, version: version, goodMoment: goodMoment, calm: calm, sameScreen: sameScreen)
    }

    func testRequiresGoodMomentAndMinimumUse() {
        XCTAssertTrue(allowed())
        XCTAssertFalse(allowed(goodMoment: false))
        XCTAssertFalse(allowed(days: 2))
        XCTAssertFalse(allowed(messages: 4))
    }

    func testRequiresCalmScreenThatHasNotChanged() {
        XCTAssertTrue(AppReviewRules.Screen().calm)
        for blocked in [AppReviewRules.Screen(active: false), .init(keyboard: true), .init(recording: true),
                        .init(playing: true), .init(covered: true)] {
            XCTAssertFalse(allowed(calm: blocked.calm))
        }
        XCTAssertFalse(allowed(sameScreen: false))
    }

    func testErrorWindowAndCooldownBoundaries() {
        XCTAssertFalse(allowed(errorAge: 599))
        XCTAssertTrue(allowed(errorAge: 600))
        XCTAssertFalse(allowed(requestAge: 120 * 86_400 - 1, versions: ["1.6.0"]))
        XCTAssertTrue(allowed(requestAge: 120 * 86_400, versions: ["1.6.0"]))
    }

    func testPreviouslyRequestedVersionRemainsBlockedAfterCooldown() {
        XCTAssertFalse(allowed(requestAge: 121 * 86_400, versions: [version, "1.8.0"]))
    }
}
