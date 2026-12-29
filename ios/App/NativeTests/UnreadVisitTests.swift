import XCTest
import UIKit
import InstantClient
@testable import Instant

final class UnreadVisitTests: XCTestCase {
    @MainActor func testUnreadScrollLeavesHorizontalSwipesToNavigation() {
        final class Pan: UIPanGestureRecognizer {
            var motion = CGPoint.zero
            override func velocity(in view: UIView?) -> CGPoint { motion }
        }
        let delegate = UnreadScrollGesture.Coordinator()
        let pan = Pan()
        for velocity in [CGPoint.zero, CGPoint(x: 40, y: 2), CGPoint(x: -40, y: 2), CGPoint(x: 10, y: 10)] {
            pan.motion = velocity
            XCTAssertFalse(delegate.gestureRecognizerShouldBegin(pan))
        }
        for velocity in [CGPoint(x: 2, y: 40), CGPoint(x: 2, y: -40)] {
            pan.motion = velocity
            XCTAssertTrue(delegate.gestureRecognizerShouldBegin(pan))
        }
        XCTAssertTrue(delegate.gestureRecognizer(pan, shouldRecognizeSimultaneouslyWith: UIScrollView().panGestureRecognizer))
    }

    func testOnlyPendingUnreadPositionCanBeInterruptedByScrolling() {
        var visit = ChatUnreadVisit()
        let unread = MainChatReadState(conversationId: "c", lastReadSequence: 80, hasUnread: true)
        visit.begin(nil)
        XCTAssertTrue(visit.canInterruptOpening)
        visit.keepReadingPosition()
        visit.snapshot(unread)
        XCTAssertFalse(visit.canInterruptOpening)
        XCTAssertTrue(visit.preservesViewport)
        visit.begin(unread)
        XCTAssertTrue(visit.canInterruptOpening)
        visit.revealed = true
        XCTAssertFalse(visit.canInterruptOpening)
        visit.begin(unread, preservingViewport: true)
        XCTAssertFalse(visit.canInterruptOpening)
        visit.begin(MainChatReadState(conversationId: "c", lastReadSequence: 500, hasUnread: false))
        XCTAssertFalse(visit.canInterruptOpening)
    }

    private func messages(_ range: ClosedRange<Int>) -> [ChatMessage] {
        range.map { ChatMessage(id: "m\($0)", role: $0.isMultiple(of: 2) ? "assistant" : "user", text: "\($0)", sequence: $0, status: "completed") }
    }

    func testOnlyTheScheduledDeliveryMarksMainChatUnread() throws {
        let run = UUID().uuidString, schedule = UUID().uuidString
        func result(_ sequence: Int, scheduled: Bool, followUp: Bool = false) throws -> ChatMessage {
            var data: [String: Any] = ["taskId": scheduled ? run : UUID().uuidString, "messageId": UUID().uuidString, "title": "Report"]
            if scheduled { data["scheduleId"] = schedule }
            if followUp { data["followUp"] = true }
            let json: [String: Any] = ["id": "result-\(sequence)", "role": "assistant", "sequence": sequence,
                "status": "completed", "text": "Report", "parts": [["type": "data-impo-task-result", "data": data]]]
            return ChatMessage(try JSONDecoder().decode(ConversationMessage.self, from: JSONSerialization.data(withJSONObject: json)))
        }
        let rows = try [result(1, scheduled: false), result(2, scheduled: true), result(3, scheduled: true, followUp: true)]
        XCTAssertEqual(ConversationUnreadMessages(rows).agentReplies, ["result-2"])
        var visit = ChatUnreadVisit()
        visit.begin(MainChatReadState(conversationId: "c", lastReadSequence: 0, hasUnread: true))
        XCTAssertEqual(visit.firstUnread(in: rows, hasOlder: false), "result-2")
        visit.begin(MainChatReadState(conversationId: "c", lastReadSequence: 2, hasUnread: false))
        XCTAssertNil(visit.firstUnread(in: rows, hasOlder: false))
    }

    func testVisitKeepsThePositionItOpenedWith() {
        var visit = ChatUnreadVisit()
        visit.begin(nil)
        XCTAssertNil(visit.firstUnread(in: messages(1...6), hasOlder: false), "no state, no separator")
        visit.snapshot(MainChatReadState(conversationId: "c", lastReadSequence: 3, hasUnread: true))
        XCTAssertEqual(visit.firstUnread(in: messages(1...6), hasOlder: false), "m4")
        visit.snapshot(MainChatReadState(conversationId: "c", lastReadSequence: 6, hasUnread: false))
        XCTAssertEqual(visit.firstUnread(in: messages(1...6), hasOlder: false), "m4", "reading during the visit keeps the separator")
        let first = visit.number
        visit.begin(MainChatReadState(conversationId: "c", lastReadSequence: 6, hasUnread: false))
        XCTAssertNotEqual(visit.number, first)
        XCTAssertNil(visit.firstUnread(in: messages(1...6), hasOlder: false), "a visit that opened read shows none")
    }

    func testOpeningSeeksTheReadPositionEvenWhenTheBadgeIsCapped() {
        var visit = ChatUnreadVisit()
        visit.begin(MainChatReadState(conversationId: "c", lastReadSequence: 80, hasUnread: true))
        visit.olderLoads = 3
        let tail = messages(451...500)
        let gap = MessageSyncGap(afterSequence: 0, beforeSequence: 451)
        XCTAssertEqual(visit.opening(in: tail, hasOlder: true, gaps: [gap], othersCount: true),
                       .history(after: 80, gap: gap))
        XCTAssertEqual(visit.opening(in: tail, hasOlder: true, gaps: [], othersCount: true),
                       .history(after: 80, gap: nil))
        let gaps = [MessageSyncGap(afterSequence: 0, beforeSequence: 81), .init(afterSequence: 130, beforeSequence: 451)]
        visit.snapshot(MainChatReadState(conversationId: "c", lastReadSequence: 500, hasUnread: false))
        XCTAssertEqual(visit.opening(in: messages(81...130) + tail, hasOlder: true, gaps: gaps, othersCount: true), .message("m82"))
        XCTAssertEqual(visit.opening(in: messages(81...81) + tail, hasOlder: true, gaps: [.init(afterSequence: 81, beforeSequence: 451)], othersCount: true),
                       .history(after: 81, gap: .init(afterSequence: 81, beforeSequence: 451)))
    }

    func testLegacyHistoryLoadsAtMostThreePages() {
        var visit = ChatUnreadVisit()
        visit.begin(MainChatReadState(conversationId: "c", lastReadSequence: 10, hasUnread: true))
        let page = messages(51...100)
        XCTAssertNil(visit.firstUnread(in: page, hasOlder: true), "the first unread is not loaded")
        XCTAssertTrue(visit.needsOlder(in: page, hasOlder: true, loading: false))
        XCTAssertFalse(visit.needsOlder(in: page, hasOlder: true, loading: true))
        visit.olderLoads = 3
        XCTAssertFalse(visit.needsOlder(in: page, hasOlder: true, loading: false), "then it opens at the bottom")
        XCTAssertEqual(visit.firstUnread(in: messages(11...100), hasOlder: true), "m12")
        XCTAssertEqual(visit.firstUnread(in: page, hasOlder: false), "m52", "the conversation start is loaded")
    }

    func testTodayVisitTakesTheFirstKnownPositionOnly() {
        var visit = TodayUnreadVisit()
        visit.begin(nil)
        XCTAssertNil(visit.snapshot)
        visit.take(TodayReadState(lastReadAt: "2026-10-21T08:00:00Z", lastReadBriefId: "a"))
        visit.take(TodayReadState(lastReadAt: "2026-10-21T12:00:00Z", lastReadBriefId: "b"))
        XCTAssertEqual(visit.snapshot?.lastReadBriefId, "a")
    }

    func testRetainedVisitTakesANewSnapshotWithoutPagingOrRevealingAgain() {
        var visit = ChatUnreadVisit()
        visit.begin(MainChatReadState(conversationId: "c", lastReadSequence: 3, hasUnread: true))
        XCTAssertFalse(visit.preservesViewport)
        visit.revealed = true
        visit.begin(MainChatReadState(conversationId: "c", lastReadSequence: 5, hasUnread: true), preservingViewport: true)
        XCTAssertEqual(visit.firstUnread(in: messages(1...10), hasOlder: false), "m6")
        XCTAssertTrue(visit.preservesViewport)
        XCTAssertTrue(visit.revealed, "Reading resumes from the retained viewport without waiting for an automatic reveal")
        XCTAssertFalse(visit.needsOlder(in: messages(51...100), hasOlder: true, loading: false))
    }

    func testRetainedReturnReplacesReadSnapshotIncludingMaxAndWaitsForUnknownState() {
        var visit = ChatUnreadVisit()
        visit.begin(MainChatReadState(conversationId: "c", lastReadSequence: 6, hasUnread: false))
        XCTAssertEqual(visit.lastRead, .max)

        visit.begin(MainChatReadState(conversationId: "c", lastReadSequence: 6, hasUnread: true), preservingViewport: true)
        XCTAssertEqual(visit.lastRead, 6, "The first visit's .max must not suppress later unread messages")
        XCTAssertEqual(visit.firstUnread(in: messages(1...12), hasOlder: false), "m8")
        XCTAssertTrue(visit.preservesViewport, "A new visit number must not cause automatic reveal")
        visit.snapshot(MainChatReadState(conversationId: "c", lastReadSequence: 10, hasUnread: true))
        XCTAssertEqual(visit.firstUnread(in: messages(1...12), hasOlder: false), "m8", "Writes during this visit keep its marker")

        visit.begin(nil, preservingViewport: true)
        XCTAssertNil(visit.lastRead, "A foreground visit can wait for fresh read state")
        visit.snapshot(MainChatReadState(conversationId: "c", lastReadSequence: 10, hasUnread: true))
        XCTAssertEqual(visit.firstUnread(in: messages(1...12), hasOlder: false), "m12")
        XCTAssertTrue(visit.preservesViewport)
        visit.begin(MainChatReadState(conversationId: "c", lastReadSequence: 12, hasUnread: false), preservingViewport: true)
        XCTAssertNil(visit.firstUnread(in: messages(1...12), hasOlder: false))
    }

    func testAVisitThatNeverOpenedLeavesItsOpeningToTheNextVisit() {
        var visit = ChatUnreadVisit()
        visit.begin(nil)
        visit.begin(nil, preservingViewport: true)
        XCTAssertFalse(visit.preservesViewport, "the app was still starting: no list was positioned, so this visit still opens")
        XCTAssertFalse(visit.revealed, "and nothing is read before its separator is on screen")
        visit.snapshot(MainChatReadState(conversationId: "c", lastReadSequence: 3, hasUnread: true))
        XCTAssertEqual(visit.firstUnread(in: messages(1...6), hasOlder: false), "m4")
        XCTAssertTrue(visit.needsOlder(in: messages(51...100), hasOlder: true, loading: false), "it may load older pages to reach the first unread item")

        visit.begin(MainChatReadState(conversationId: "c", lastReadSequence: 3, hasUnread: true), preservingViewport: true)
        XCTAssertFalse(visit.preservesViewport, "the position was known but the separator never came on screen")
        visit.revealed = true
        let shown = visit.number
        visit.begin(MainChatReadState(conversationId: "c", lastReadSequence: 5, hasUnread: true), preservingViewport: true)
        XCTAssertNotEqual(visit.number, shown)
        XCTAssertTrue(visit.preservesViewport, "once the separator was on screen, a return keeps the list where it is")
        XCTAssertTrue(visit.revealed)

        visit.begin(nil, preservingViewport: true)
        XCTAssertTrue(visit.preservesViewport, "a return that waits for its position is still a return to a kept page")
    }

    func testASendAsksTheListToFollowAndEndsTheAutomaticOpening() {
        var visit = ChatUnreadVisit()
        visit.begin(nil)
        XCTAssertEqual(visit.follows, 0)
        visit.sent()
        XCTAssertEqual(visit.follows, 1, "the list is asked to show the newest row")
        XCTAssertTrue(visit.preservesViewport, "a position that arrives later must not move the list away from the sent message")
        XCTAssertTrue(visit.revealed, "and reading goes on from where the person is")
        visit.snapshot(MainChatReadState(conversationId: "c", lastReadSequence: 3, hasUnread: true))
        XCTAssertEqual(visit.firstUnread(in: messages(1...6), hasOlder: false), "m4", "the separator still stands above the first unread item")
        XCTAssertFalse(visit.needsOlder(in: messages(51...100), hasOlder: true, loading: false))

        visit.sent()
        XCTAssertEqual(visit.follows, 2, "every send asks again")
        visit.begin(MainChatReadState(conversationId: "c", lastReadSequence: 6, hasUnread: false), preservingViewport: true)
        XCTAssertEqual(visit.follows, 2, "a new visit asks for nothing and never takes a request back")
        XCTAssertTrue(visit.preservesViewport)
    }

    func testTheMessageBeingSentIsTheNewestDeliveryOnItsWay() {
        func row(_ id: String, client: String, sequence: Int? = nil, _ change: (inout OutgoingDelivery) -> Void = { _ in }) -> ChatMessage {
            var message = ChatMessage(id: id, role: "user", text: client, sequence: sequence, status: sequence == nil ? nil : "completed")
            var delivery = OutgoingDelivery(scope: "main", clientId: client, text: client)
            change(&delivery)
            message.delivery = delivery
            return message
        }
        let history = messages(1...4)
        XCTAssertNil(ChatUnreadVisit.sending(in: history), "history alone sends nothing")
        XCTAssertEqual(ChatUnreadVisit.sending(in: history + [row("c1", client: "c1")]), "c1", "captured, not yet posted")
        let posting = row("c1", client: "c1") { $0.apply(.attemptStarted, attempt: 1) }
        XCTAssertEqual(posting.delivery?.phase, .sending)
        XCTAssertEqual(ChatUnreadVisit.sending(in: history + [posting]), "c1")
        let echoed = row("server-5", client: "c1", sequence: 5) { $0.apply(.attemptStarted, attempt: 1) }
        XCTAssertEqual(ChatUnreadVisit.sending(in: history + [echoed]), "c1", "the same send when its history row replaces the local row")
        let failed = row("c1", client: "c1") { $0.apply(.attemptStarted, attempt: 1); $0.apply(.attemptFailed, attempt: 1, code: "unconfirmed", retryable: true) }
        XCTAssertEqual(failed.delivery?.phase, .failed)
        XCTAssertNil(ChatUnreadVisit.sending(in: history + [failed]), "a failed message waits for Retry")
        let retried = row("c1", client: "c1") {
            $0.apply(.attemptStarted, attempt: 1); $0.apply(.attemptFailed, attempt: 1, code: "unconfirmed", retryable: true)
            $0.apply(.attemptStarted, attempt: 2)
        }
        XCTAssertEqual(ChatUnreadVisit.sending(in: history + [retried]), "c1", "Retry sends it again")
        let accepted = row("c1", client: "c1") { $0.apply(.attemptStarted, attempt: 1); $0.apply(.receiptAccepted, receiptKey: "s1", serverMessageId: "server-5") }
        XCTAssertEqual(accepted.delivery?.phase, .accepted)
        XCTAssertNil(ChatUnreadVisit.sending(in: history + [accepted]), "an accepted message is sent")
        XCTAssertEqual(ChatUnreadVisit.sending(in: history + [failed, row("c2", client: "c2") { $0.apply(.attemptStarted, attempt: 1) }]), "c2")
    }

    func testTodayReturnReplacesThePreviousVisitSnapshot() {
        var visit = TodayUnreadVisit()
        visit.begin(TodayReadState(lastReadAt: "2026-10-21T08:00:00Z", lastReadBriefId: "a"))
        visit.take(TodayReadState(lastReadAt: "2026-10-21T12:00:00Z", lastReadBriefId: "b"))
        XCTAssertEqual(visit.snapshot?.lastReadBriefId, "a")
        visit.begin(TodayReadState(lastReadAt: "2026-10-21T12:00:00Z", lastReadBriefId: "b"))
        XCTAssertEqual(visit.snapshot?.lastReadBriefId, "b", "Returning starts a new New-mark snapshot")
    }
}
