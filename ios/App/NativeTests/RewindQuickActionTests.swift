import UIKit
import XCTest
@testable import Instant

@MainActor
final class RewindQuickActionTests: XCTestCase {
    func testOneItemForTheRewindState() {
        XCTAssertEqual(RewindQuickAction.items(recording: false, available: false), [])
        XCTAssertEqual(RewindQuickAction.items(recording: true, available: false), [])
        let start = RewindQuickAction.items(recording: false, available: true)
        XCTAssertEqual(start.map(\.type), ["ai.impo.rewind.start"])
        XCTAssertEqual(start.first?.localizedTitle, "Rewind for 1 hour")
        let stop = RewindQuickAction.items(recording: true, available: true)
        XCTAssertEqual(stop.map(\.type), ["ai.impo.rewind.stop"])
        XCTAssertEqual(stop.first?.localizedTitle, "Stop Rewind")
        XCTAssertEqual(RewindQuickAction.length, 3600)
        XCTAssertTrue(ListeningModel.sessionLengths.contains(RewindQuickAction.length))
    }

    func testCompactRewindUsesTheSameTrailingAnchorAndLeavesTheGroupListClear() {
        let full = RewindWindowMode.full
        let compact = RewindWindowMode.compact
        let phone = CGSize(width: 390, height: 844)
        let dock = CGPoint(x: 382, y: 64)

        XCTAssertEqual(full.bounded(dock, in: phone, split: false), dock)
        XCTAssertEqual(compact.bounded(dock, in: phone, split: false), dock)
        XCTAssertEqual(full.bounded(CGPoint(x: dock.x, y: phone.height), in: phone, split: false, measuredHeight: 96),
                       CGPoint(x: dock.x, y: 740))
        XCTAssertEqual(compact.height, 44)
        XCTAssertFalse(compact.showsWindow(overGroupList: true))
        XCTAssertTrue(compact.showsWindow(overGroupList: false))
        XCTAssertTrue(full.showsWindow(overGroupList: true))

        let pad = CGSize(width: 1024, height: 768)
        let moved = compact.bounded(.zero, in: pad, split: true)
        let left = moved.x - compact.width(in: pad, split: true)
        XCTAssertGreaterThan(left, IPadLayout.railWidth + IPadLayout.listWidth(for: pad.width))
    }

    func testATapIsTakenOnceAndOnlyWhileFresh() {
        let inbox = RewindQuickActionInbox()
        let now = Date()
        XCTAssertFalse(inbox.receive(UIApplicationShortcutItem(type: "other", localizedTitle: "Other"), at: now))
        XCTAssertNil(inbox.take(now: now))
        XCTAssertTrue(inbox.receive(UIApplicationShortcutItem(type: RewindQuickAction.stop.rawValue, localizedTitle: "Stop Rewind"), at: now))
        XCTAssertEqual(inbox.pendingType, "ai.impo.rewind.stop")
        XCTAssertEqual(inbox.take(now: now.addingTimeInterval(59)), .stop)
        XCTAssertNil(inbox.take(now: now))
        inbox.receive(UIApplicationShortcutItem(type: RewindQuickAction.start.rawValue, localizedTitle: "Rewind for 1 hour"), at: now)
        XCTAssertNil(inbox.take(now: now.addingTimeInterval(60)))
        XCTAssertNil(inbox.pendingType)
    }
}
