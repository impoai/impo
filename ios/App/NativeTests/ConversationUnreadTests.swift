import XCTest
@testable import Instant

final class ConversationUnreadTests: XCTestCase {
    func testOnlyNewTailMessagesCountWhileReadingEarlierMessages() {
        var tracker = ConversationUnreadTracker()
        tracker.update(["m3", "m4"], following: true)
        tracker.update(["m1", "m2", "m3", "m4"], following: false)
        XCTAssertTrue(tracker.unread.isEmpty, "Loading an older page is not a new message")
        tracker.update(["m1", "m2", "m3", "m4", "m5"], following: false)
        XCTAssertEqual(tracker.unread.count, 1)
        tracker.update(["m1", "m2", "m3", "m4", "m5"], following: false)
        XCTAssertEqual(tracker.unread.count, 1, "Streaming updates to the same reply count once")
        tracker.update(["m1", "m2", "m3", "m4", "m5", "m6"], following: false)
        XCTAssertEqual(tracker.unread.count, 2)
        tracker.markRead()
        XCTAssertTrue(tracker.unread.isEmpty)
    }

    func testFollowingAndConversationChangesClearTheCount() {
        var tracker = ConversationUnreadTracker()
        tracker.update(["a"], following: true)
        tracker.update(["a", "b"], following: false)
        XCTAssertEqual(tracker.unread.count, 1)
        tracker.update(["a", "b", "c"], following: true)
        XCTAssertTrue(tracker.unread.isEmpty)
        tracker.update(["new-account"], following: false)
        XCTAssertTrue(tracker.unread.isEmpty)
    }
}
