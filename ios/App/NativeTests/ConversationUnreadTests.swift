import XCTest
import ConversationUI
@testable import Instant

final class ConversationUnreadTests: XCTestCase {
    func testUserMessagesDoNotCountAndTheFirstAgentReplyStillCounts() {
        var tracker = ConversationUnreadTracker()
        let user = ChatMessage(id: "user", role: "user", text: "Question")
        let nextUser = ChatMessage(id: "next-user", role: "user", text: "More context")
        let reply = ChatMessage(id: "reply", role: "assistant", text: "Answer")
        var messages = ConversationUnreadMessages([user])
        tracker.update(messages.ids, following: true)
        messages = ConversationUnreadMessages([user, nextUser])
        tracker.update(messages.ids, following: false)
        XCTAssertEqual(messages.count(in: tracker), 0)
        messages = ConversationUnreadMessages([user, nextUser, reply])
        tracker.update(messages.ids, following: false)
        XCTAssertEqual(messages.count(in: tracker), 1)
        tracker.update(messages.ids, following: false)
        XCTAssertEqual(messages.count(in: tracker), 1)
        let older = ChatMessage(id: "older", role: "assistant", text: "Earlier")
        messages = ConversationUnreadMessages([older, user, nextUser, reply])
        tracker.update(messages.ids, following: false)
        XCTAssertEqual(messages.count(in: tracker), 1)
        tracker.update(messages.ids, following: true)
        XCTAssertEqual(messages.count(in: tracker), 0)
    }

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
