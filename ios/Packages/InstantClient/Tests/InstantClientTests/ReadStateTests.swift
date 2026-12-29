import Foundation
import XCTest
@testable import InstantClient

final class ReadStateTests: XCTestCase {
    private func brief(_ id: String, day: String, at: String, status: String = "completed", cards: Int = 1) throws -> TodayBrief {
        let card = #"{"id":"c","type":"note","style":"plan","eyebrow":"","title":"Card","body":"","bullets":[],"sourceIds":[],"links":[]}"#
        let json = #"{"id":"\#(id)","localDate":"\#(day)","timeZone":"UTC","kind":"post-x","label":"Post","scheduledAt":"\#(at)","createdAt":"\#(at)","status":"\#(status)","inputTruncated":false,"sources":[],"content":{"cards":[\#(Array(repeating: card, count: cards).joined(separator: ","))]}}"#
        return try JSONDecoder().decode(TodayBrief.self, from: Data(json.utf8))
    }

    func testStateDecodesGetAndPutShapes() throws {
        let state = try JSONDecoder().decode(ReadState.self, from: Data(#"""
        {"mainChat":{"conversationId":"c1","lastReadSequence":4,"hasUnread":true},"today":{"lastReadAt":null,"lastReadBriefId":null,"hasUnread":false}}
        """#.utf8))
        XCTAssertEqual(state.mainChat, MainChatReadState(conversationId: "c1", lastReadSequence: 4, hasUnread: true))
        XCTAssertEqual(state.today, TodayReadState(lastReadAt: nil, lastReadBriefId: nil))
        let put = try JSONDecoder().decode(MainChatReadState.self, from: Data(#"{"conversationId":"c1","lastReadSequence":6}"#.utf8))
        XCTAssertFalse(put.hasUnread)
    }

    func testTodayIsADotAndNeverACount() throws {
        let today = try JSONDecoder().decode(TodayReadState.self, from: Data(#"{"lastReadAt":null,"lastReadBriefId":null,"hasUnread":true,"unreadCount":3}"#.utf8))
        XCTAssertEqual(today, TodayReadState(lastReadAt: nil, lastReadBriefId: nil, hasUnread: true), "a count an older server sends is not kept")
        XCTAssertEqual(ReadStateRules.todayLabel(FeatureNames.moments, new: true), "Moments, New posts")
        XCTAssertEqual(ReadStateRules.todayLabel(FeatureNames.moments, new: false), "Moments")
    }

    func testBadgeTextAndLabels() {
        XCTAssertNil(ReadStateRules.badgeText(count: 0), "no count: no mark")
        XCTAssertEqual(ReadStateRules.badgeText(count: 7), "7")
        XCTAssertEqual(ReadStateRules.badgeText(count: 99), "99")
        XCTAssertEqual(ReadStateRules.badgeText(count: 100), "99+")
        XCTAssertEqual(ReadStateRules.countLabel("Main Chat", count: 3), "Main Chat, 3 unread messages")
        XCTAssertEqual(ReadStateRules.countLabel("Main Chat", count: 1), "Main Chat, 1 unread message")
        XCTAssertEqual(ReadStateRules.countLabel("Main Chat", count: 100), "Main Chat, 99+ unread messages")
        XCTAssertEqual(ReadStateRules.countLabel("Main Chat", count: 0), "Main Chat")
    }

    func testAHeldSessionCountsItsFinishedAgentMessagesAfterTheCursor() {
        let messages: [(role: String, sequence: Int?, status: String?)] = [
            ("assistant", 3, "completed"), ("user", 4, "completed"), ("assistant", 5, "failed"), ("assistant", 6, "in_progress"), ("assistant", 7, "completed"),
        ]
        XCTAssertEqual(ReadStateRules.chatUnreadCount(messages, lastRead: 3), 2, "the person's own message and a streaming reply never count")
        XCTAssertEqual(ReadStateRules.chatUnreadCount(messages, lastRead: 7), 0)
        XCTAssertTrue(ReadStateRules.chatHasUnread(messages, lastRead: 5))
        let many: [(role: String, sequence: Int?, status: String?)] = Array(repeating: (role: "assistant", sequence: 9, status: "completed"), count: 150)
        XCTAssertEqual(ReadStateRules.chatUnreadCount(many, lastRead: 0), 100, "at most 100")
    }

    func testFirstUnreadSkipsUserMessagesAndStreamingReplies() {
        let messages: [(id: String, role: String, sequence: Int?, status: String?)] = [
            ("u1", "user", 1, "completed"), ("a1", "assistant", 2, "completed"), ("u2", "user", 3, "completed"),
            ("a2", "assistant", 4, "failed"), ("a3", "assistant", 5, "streaming")]
        XCTAssertEqual(ReadStateRules.firstUnread(messages, after: 2), "a2")
        XCTAssertEqual(ReadStateRules.firstUnread(messages, after: 0), "a1")
        XCTAssertNil(ReadStateRules.firstUnread(messages, after: 4))
        XCTAssertTrue(ReadStateRules.chatHasUnread(messages.map { ($0.role, $0.sequence, $0.status) }, lastRead: 3))
        XCTAssertFalse(ReadStateRules.chatHasUnread(messages.map { ($0.role, $0.sequence, $0.status) }, lastRead: 4))
    }

    func testLoadedHistoryReachesTheFirstUnreadOnlyFromTheReadPosition() {
        XCTAssertTrue(ReadStateRules.reachesFirstUnread(oldestLoaded: 11, lastRead: 10, reachedStart: false))
        XCTAssertFalse(ReadStateRules.reachesFirstUnread(oldestLoaded: 12, lastRead: 10, reachedStart: false))
        XCTAssertTrue(ReadStateRules.reachesFirstUnread(oldestLoaded: 12, lastRead: 10, reachedStart: true))
        XCTAssertFalse(ReadStateRules.reachesFirstUnread(oldestLoaded: nil, lastRead: 0, reachedStart: false))
    }

    func testChatReadTargetIsTheHighestFinishedVisibleSequence() {
        XCTAssertEqual(ReadStateRules.chatReadTarget(visible: [(3, "completed"), (5, "completed"), (6, "streaming"), (nil, nil)], known: 2), 5)
        XCTAssertNil(ReadStateRules.chatReadTarget(visible: [(3, "completed")], known: 3), "a position never moves back or repeats")
        XCTAssertNil(ReadStateRules.chatReadTarget(visible: [], known: 0))
    }

    func testOpeningReadsToTheNewestItemItHoldsOrKnowsToBeUnread() {
        let held: [(sequence: Int?, status: String?)] = [(3, "completed"), (5, "completed"), (6, "streaming")]
        XCTAssertEqual(ReadStateRules.openTarget(messages: held, newestUnread: nil, known: 2), 5, "the newest finished item held")
        XCTAssertEqual(ReadStateRules.openTarget(messages: held, newestUnread: 9, known: 2), 9, "history not yet on the device is read too")
        XCTAssertEqual(ReadStateRules.openTarget(messages: [], newestUnread: 9, known: nil), 9)
        XCTAssertNil(ReadStateRules.openTarget(messages: held, newestUnread: 4, known: 5), "a position never moves back or repeats")
        XCTAssertNil(ReadStateRules.openTarget(messages: [], newestUnread: nil, known: nil), "nothing known: nothing to read yet")
    }

    func testAPendingReadCountsFromTheDevicesOwnPosition() {
        XCTAssertEqual(ReadStateRules.pendingCount(lastRead: 3, unreadCount: 4, newestUnread: 9, pending: nil), 4)
        XCTAssertEqual(ReadStateRules.pendingCount(lastRead: 3, unreadCount: 4, newestUnread: 9, pending: 2), 4, "behind the server's cursor")
        XCTAssertEqual(ReadStateRules.pendingCount(lastRead: 3, unreadCount: 4, newestUnread: 9, pending: 9), 0)
        XCTAssertEqual(ReadStateRules.pendingCount(lastRead: 3, unreadCount: 4, newestUnread: 9, pending: 7), 2)
        XCTAssertEqual(ReadStateRules.pendingCount(lastRead: 3, unreadCount: 4, newestUnread: 30, pending: 7), 4, "never above the server's count")
        XCTAssertEqual(ReadStateRules.pendingCount(lastRead: 3, unreadCount: 4, newestUnread: nil, pending: 7), 4, "an older server keeps its count")
        let listed = SessionReadState(sessionId: "s", lastReadSeq: 3, unreadCount: 4, newestUnreadSeq: 9)
        XCTAssertNil(ReadStateRules.sessionAfterPending(listed, pending: 9))
        XCTAssertEqual(ReadStateRules.sessionAfterPending(listed, pending: 7)?.unreadCount, 2)
        XCTAssertEqual(ReadStateRules.sessionAfterPending(listed, pending: 7)?.lastReadSeq, 7)
        XCTAssertEqual(ReadStateRules.sessionAfterPending(listed, pending: nil), listed)
    }

    func testTodayMarksPostsOfAnyDayAfterTheSnapshot() throws {
        let morning = try brief("00000000-0000-4000-8000-000000000001", day: "2026-10-21", at: "2026-10-21T08:00:00.000Z")
        let noon = try brief("00000000-0000-4000-8000-000000000002", day: "2026-10-21", at: "2026-10-21T12:00:00Z")
        let yesterday = try brief("00000000-0000-4000-8000-000000000003", day: "2026-10-20", at: "2026-10-20T12:00:00Z")
        let pending = try brief("00000000-0000-4000-8000-000000000004", day: "2026-10-21", at: "2026-10-21T13:00:00Z", status: "generating")
        let none = TodayReadState(lastReadAt: nil, lastReadBriefId: nil)
        XCTAssertTrue(ReadStateRules.isNew(morning, snapshot: none))
        XCTAssertTrue(ReadStateRules.isNew(yesterday, snapshot: none), "earlier days count too")
        XCTAssertFalse(ReadStateRules.isNew(pending, snapshot: none))
        XCTAssertFalse(ReadStateRules.isNew(morning, snapshot: nil), "no known state invents no mark")
        let read = TodayReadState(lastReadAt: "2026-10-21T08:00:00Z", lastReadBriefId: morning.id)
        XCTAssertFalse(ReadStateRules.isNew(morning, snapshot: read))
        XCTAssertTrue(ReadStateRules.isNew(noon, snapshot: read))
        let tie = try brief("00000000-0000-4000-8000-000000000009", day: "2026-10-21", at: "2026-10-21T08:00:00Z")
        XCTAssertTrue(ReadStateRules.isNew(tie, snapshot: read), "equal times order by id")
    }

    func testTodayReadTargetIsTheNewestCompletedPostWhenItMovesThePosition() throws {
        let pending = try brief("00000000-0000-4000-8000-000000000004", day: "2026-10-21", at: "2026-10-21T13:00:00Z", status: "generating")
        let noon = try brief("00000000-0000-4000-8000-000000000002", day: "2026-10-21", at: "2026-10-21T12:00:00Z")
        XCTAssertEqual(ReadStateRules.todayReadTarget([pending, noon], known: nil)?.id, noon.id)
        XCTAssertNil(ReadStateRules.todayReadTarget([pending, noon], known: TodayReadState(lastReadAt: noon.scheduledAt, lastReadBriefId: noon.id)))
        XCTAssertNil(ReadStateRules.todayReadTarget([pending], known: nil))
    }

    func testAnOlderTodayAnswerKeepsTheKnownPosition() {
        let read = TodayReadState(lastReadAt: "2026-10-21T12:00:00Z", lastReadBriefId: "00000000-0000-4000-8000-000000000002")
        let stale = TodayReadState(lastReadAt: "2026-10-21T08:00:00Z", lastReadBriefId: "00000000-0000-4000-8000-000000000001", hasUnread: true)
        XCTAssertEqual(ReadStateRules.mergeToday(known: read, fresh: stale), read, "a GET read before this device's write does not bring the dot back")
        let newer = TodayReadState(lastReadAt: "2026-10-21T12:00:00Z", lastReadBriefId: read.lastReadBriefId, hasUnread: true)
        XCTAssertEqual(ReadStateRules.mergeToday(known: read, fresh: newer), newer, "the same position takes the server's dot")
        XCTAssertEqual(ReadStateRules.mergeToday(known: nil, fresh: stale), stale)
        XCTAssertEqual(ReadStateRules.mergeToday(known: TodayReadState(lastReadAt: nil, lastReadBriefId: nil), fresh: stale), stale)
    }

    func testMainChatMergeKeepsAPositionAheadOfAStaleAnswer() {
        let known = MainChatReadState(conversationId: "c1", lastReadSequence: 9, hasUnread: false)
        let stale = MainChatReadState(conversationId: "c1", lastReadSequence: 4, hasUnread: true)
        XCTAssertEqual(ReadStateRules.mergeMainChat(known: known, fresh: stale), known, "an answer read before the write landed keeps the dot off")
        let newer = MainChatReadState(conversationId: "c1", lastReadSequence: 12, hasUnread: true)
        XCTAssertEqual(ReadStateRules.mergeMainChat(known: known, fresh: newer), newer, "another device read further, or a new reply came")
        let same = MainChatReadState(conversationId: "c1", lastReadSequence: 9, hasUnread: true)
        XCTAssertEqual(ReadStateRules.mergeMainChat(known: known, fresh: same), same, "the same position takes the server's dot")
        let other = MainChatReadState(conversationId: "c2", lastReadSequence: 0, hasUnread: true)
        XCTAssertEqual(ReadStateRules.mergeMainChat(known: known, fresh: other), other, "a new Main Chat starts from its own position")
        XCTAssertEqual(ReadStateRules.mergeMainChat(known: nil, fresh: stale), stale)
    }

    func testRoutesSendNoDateAndThePositions() async throws {
        let config = URLSessionConfiguration.ephemeral; config.protocolClasses = [ReadStateURLProtocol.self]
        let session = URLSession(configuration: config); defer { session.invalidateAndCancel() }
        let client = InstantClient(baseURL: URL(string: "https://reads.test/instant")!, bearerToken: "alice", session: session)
        let state = try await client.readState()
        XCTAssertTrue(state.today.hasUnread)
        let chat = try await client.readSession(sessionId: "c1", seq: 7)
        XCTAssertEqual(chat, SessionReadAnswer(sessionId: "c1", lastReadSeq: 7, appBadge: 2))
        let today = try await client.readToday(briefId: "b1")
        XCTAssertEqual(today.today.lastReadBriefId, "b1")
        XCTAssertNil(today.appBadge, "an answer without appBadge leaves the badge as it is")
    }

    func testSessionsDecodeWithTheirTaskAndCounts() throws {
        let state = try JSONDecoder().decode(ReadState.self, from: Data(#"""
        {"mainChat":{"conversationId":"c1","lastReadSequence":4,"hasUnread":true},
         "today":{"lastReadAt":null,"lastReadBriefId":null,"hasUnread":false},
         "spaces":[],"appBadge":3,
         "sessions":[{"sessionId":"c1","ownerId":"u1","taskId":null,"lastReadSeq":4,"unread":true,"unreadCount":1},
                     {"sessionId":"c2","ownerId":"f1","taskId":"t2","lastReadSeq":10,"unread":true,"unreadCount":250},
                     {"sessionId":"c3","ownerId":"u1","taskId":"t3","lastReadSeq":0,"unread":true}]}
        """#.utf8))
        XCTAssertEqual(state.appBadge, 3)
        XCTAssertEqual(state.sessions, [SessionReadState(sessionId: "c1", ownerId: "u1", lastReadSeq: 4, unreadCount: 1),
                                        SessionReadState(sessionId: "c2", ownerId: "f1", taskId: "t2", lastReadSeq: 10, unreadCount: 100),
                                        SessionReadState(sessionId: "c3", ownerId: "u1", taskId: "t3", lastReadSeq: 0, unreadCount: 1)])
        XCTAssertEqual(state.sessions.map(\.unreadCount), [1, 100, 1], "at most 100; a listed session without a count holds at least one")
        XCTAssertEqual(ReadStateRules.session(taskId: "T2", in: state.sessions)?.sessionId, "c2")
        XCTAssertNil(ReadStateRules.session(taskId: "t9", in: state.sessions))
    }

    func testASessionRowShowsItsUnreadCount() {
        let counted = SessionReadState(sessionId: "c", lastReadSeq: 1, unreadCount: 2)
        XCTAssertEqual(ReadStateRules.sessionMark(nil), .none, "a session that is not listed has nothing unread")
        XCTAssertEqual(ReadStateRules.sessionMark(SessionReadState(sessionId: "c", lastReadSeq: 1)), .count("1"), "a listed session holds at least one")
        XCTAssertEqual(ReadStateRules.sessionMark(counted), .count("2"))
        XCTAssertEqual(ReadStateRules.sessionMark(SessionReadState(sessionId: "c", lastReadSeq: 1, unreadCount: 100)), .count("99+"))
        XCTAssertEqual(ReadStateRules.sessionMark(SessionReadState(sessionId: "c", lastReadSeq: 1, unread: false)), .none)
        XCTAssertEqual(ReadStateRules.sessionLabel("Plan the trip", nil), "Plan the trip")
        XCTAssertEqual(ReadStateRules.sessionLabel("Plan the trip", counted), "Plan the trip, 2 unread messages")
    }

    func testAReturnKeepsTheViewportOnlyAfterThePageOpened() {
        XCTAssertFalse(ReadStateRules.returnKeepsViewport(lastRead: nil, separatorShown: false), "the read state never arrived")
        XCTAssertFalse(ReadStateRules.returnKeepsViewport(lastRead: 3, separatorShown: false), "unread items that were never shown")
        XCTAssertTrue(ReadStateRules.returnKeepsViewport(lastRead: 3, separatorShown: true))
        XCTAssertTrue(ReadStateRules.returnKeepsViewport(lastRead: .max, separatorShown: false), "nothing was unread: the bottom was the opening")
        XCTAssertTrue(ReadStateRules.returnKeepsViewport(lastRead: nil, separatorShown: true), "a kept page whose return still waits for its position")
    }

    func testACursorOnlyMovesForward() {
        XCTAssertEqual(ReadStateRules.cursorWrite(requested: 6, known: 5), 6)
        XCTAssertNil(ReadStateRules.cursorWrite(requested: 5, known: 5), "the same position is not sent again")
        XCTAssertNil(ReadStateRules.cursorWrite(requested: 4, known: 5), "an older position never moves the cursor back")
        XCTAssertEqual(ReadStateRules.cursorWrite(requested: 3, known: nil), 3, "an unknown cursor takes the first write")
        XCTAssertEqual(ReadStateRules.cursorWrite(requested: 0, known: nil), 0, "seq 0 follows an empty session")
        XCTAssertNil(ReadStateRules.cursorWrite(requested: 0, known: 0))
        XCTAssertNil(ReadStateRules.cursorWrite(requested: -1, known: nil))
    }

    func testTheFirstWriteOfAnUnfollowedSessionIsItsNewestFinishedItem() {
        XCTAssertEqual(ReadStateRules.newestFinished([]), 0)
        XCTAssertEqual(ReadStateRules.newestFinished([(1, "completed"), (2, "failed"), (3, "in_progress"), (nil, "completed")]), 2)
        XCTAssertEqual(ReadStateRules.newestFinished([(4, "in_progress")]), 0, "a reply still streaming is not finished")
    }

    func testAnAnswerBehindThisDevicesCursorKeepsItsOwnView() {
        let stale = SessionReadState(sessionId: "c", lastReadSeq: 4, unreadCount: 2)
        XCTAssertNil(ReadStateRules.mergeSession(held: nil, known: 7, fresh: stale), "read here already: the mark does not come back")
        let held = SessionReadState(sessionId: "c", lastReadSeq: 7)
        XCTAssertEqual(ReadStateRules.mergeSession(held: held, known: 7, fresh: stale), held)
        let newer = SessionReadState(sessionId: "c", lastReadSeq: 7, unreadCount: 1)
        XCTAssertEqual(ReadStateRules.mergeSession(held: nil, known: 7, fresh: newer), newer, "an answer at this cursor is the server's")
        XCTAssertEqual(ReadStateRules.mergeSession(held: nil, known: nil, fresh: stale), stale)
        XCTAssertNil(ReadStateRules.mergeSession(held: held, known: 7, fresh: nil), "a session the answer does not list has nothing unread")
    }

    func testAReadClearsTheSessionUnlessALaterItemIsHeld() {
        let listed = SessionReadState(sessionId: "c", ownerId: "u1", taskId: "t", lastReadSeq: 4, unreadCount: 5)
        XCTAssertNil(ReadStateRules.sessionAfterRead(listed, sessionId: "c", sequence: 9, remaining: 0))
        XCTAssertEqual(ReadStateRules.sessionAfterRead(listed, sessionId: "c", sequence: 6, remaining: 2),
                       SessionReadState(sessionId: "c", ownerId: "u1", taskId: "t", lastReadSeq: 6, unreadCount: 2), "the count is what remains")
        XCTAssertEqual(ReadStateRules.sessionAfterRead(nil, sessionId: "c", sequence: 6, remaining: 1), SessionReadState(sessionId: "c", place: .conversation, lastReadSeq: 6, unreadCount: 1))
    }

    // MARK: Spaces and the app badge (contracts/read-state.md, Spaces and App badge)

    func testSpacesAndAppBadgeDecode() throws {
        let state = try JSONDecoder().decode(ReadState.self, from: Data(#"""
        {"mainChat":{"conversationId":"c1","lastReadSequence":4,"hasUnread":false},
         "today":{"lastReadAt":null,"lastReadBriefId":null,"hasUnread":true},
         "spaces":[{"ownerId":"u1","chatUnread":0,"todayNew":true,"lastActivityAt":null},
                   {"ownerId":"F1","chatUnread":3,"todayNew":false,"lastActivityAt":"2026-12-05T09:00:00Z"}],
         "appBadge":3}
        """#.utf8))
        XCTAssertEqual(state.spaces, [SpaceReadState(ownerId: "u1", todayNew: true),
                                      SpaceReadState(ownerId: "F1", chatUnread: 3, lastActivityAt: "2026-12-05T09:00:00Z")])
        XCTAssertEqual(state.appBadge, 3)
        let put = try JSONDecoder().decode(TodayReadAnswer.self, from: Data(#"""
        {"today":{"lastReadAt":"2026-11-19T08:00:00.000Z","lastReadBriefId":"b1","hasUnread":false},"appBadge":3}
        """#.utf8))
        XCTAssertEqual(put.appBadge, 3)
        XCTAssertEqual(put.today.lastReadBriefId, "b1")
    }

    func testASpaceCarriesItsMuteAndMention() throws {
        let state = try JSONDecoder().decode(ReadState.self, from: Data(#"""
        {"mainChat":{"conversationId":"c1","lastReadSequence":4,"hasUnread":false},
         "today":{"lastReadAt":null,"lastReadBriefId":null,"hasUnread":false},
         "spaces":[{"ownerId":"u1","chatUnread":0,"todayNew":false,"lastActivityAt":null,"muted":false,"mentioned":false},
                   {"ownerId":"F1","chatUnread":2,"todayNew":false,"lastActivityAt":null,"muted":true,"mentioned":true}],
         "appBadge":0}
        """#.utf8))
        XCTAssertEqual(state.spaces, [SpaceReadState(ownerId: "u1"), SpaceReadState(ownerId: "F1", chatUnread: 2, muted: true, mentioned: true)])
        let kept = try JSONDecoder().decode(SpaceReadState.self, from: JSONEncoder().encode(state.spaces[1]))
        XCTAssertEqual(kept, state.spaces[1], "a kept space keeps its mute and mention")
        let marks = ReadStateRules.marks(sessions: [], spaces: state.spaces, open: nil)
        XCTAssertEqual(marks.total, 0)
    }

    func testAnAnswerWithoutTheNewFieldsNeverFails() throws {
        let state = try JSONDecoder().decode(ReadState.self, from: Data(#"""
        {"mainChat":{"conversationId":null,"lastReadSequence":0,"hasUnread":false},"today":{"lastReadAt":null,"lastReadBriefId":null,"hasUnread":true},
         "spaces":[{"ownerId":"u1","todayUnread":5,"mainChatUnread":true}]}
        """#.utf8))
        XCTAssertEqual(state.spaces, [SpaceReadState(ownerId: "u1")], "fields this contract dropped are not read")
        XCTAssertEqual(state.appBadge, 0)
        let put = try JSONDecoder().decode(TodayReadAnswer.self, from: Data(#"""
        {"today":{"lastReadAt":null,"lastReadBriefId":"b1","hasUnread":true}}
        """#.utf8))
        XCTAssertNil(put.appBadge)
    }

    func testMenuCountsAndLabels() {
        XCTAssertEqual(ReadStateRules.spaceMark(nil), .none)
        XCTAssertEqual(ReadStateRules.spaceMark(SpaceReadState(ownerId: "u1")), .none, "nothing unread: neither")
        XCTAssertEqual(ReadStateRules.spaceMark(SpaceReadState(ownerId: "u1", todayNew: true)), .dot, "only new Today posts: the dot")
        XCTAssertEqual(ReadStateRules.spaceMark(SpaceReadState(ownerId: "u1", chatUnread: 1, todayNew: true)), .count("1"), "a count wins")
        XCTAssertEqual(ReadStateRules.spaceMark(SpaceReadState(ownerId: "u1", chatUnread: 99)), .count("99"))
        XCTAssertEqual(ReadStateRules.spaceMark(SpaceReadState(ownerId: "u1", chatUnread: 100)), .count("99+"))
        XCTAssertEqual(ReadStateRules.spaceLabel("Personal", SpaceReadState(ownerId: "u1", chatUnread: 42)), "Personal, 42 unread messages")
        XCTAssertEqual(ReadStateRules.spaceLabel("The Smiths", SpaceReadState(ownerId: "f", todayNew: true)), "The Smiths, New posts in Moments")
        XCTAssertEqual(ReadStateRules.spaceLabel("The Smiths", SpaceReadState(ownerId: "f")), "The Smiths")
        XCTAssertEqual(ReadStateRules.spaceLabel("The Smiths", nil), "The Smiths")
    }

    func testAnEntryFollowsThisDevicesReads() {
        let spaces = [SpaceReadState(ownerId: "u1", chatUnread: 4, todayNew: true), SpaceReadState(ownerId: "f1", chatUnread: 3)]
        XCTAssertEqual(ReadStateRules.updating(spaces, owner: nil, todayNew: false),
                       [SpaceReadState(ownerId: "u1", chatUnread: 4), spaces[1]])
        XCTAssertEqual(ReadStateRules.updating(spaces, owner: "F1", todayNew: true)[1].todayNew, true)
        XCTAssertEqual(ReadStateRules.updating(spaces, owner: "f-other", todayNew: false), spaces, "a space not listed changes nothing")
    }

    func testASessionCountsInTheSpaceThatListsIt() {
        let spaces = [SpaceReadState(ownerId: "u1"), SpaceReadState(ownerId: "f1")]
        let personal = SessionReadState(sessionId: "c", ownerId: "U1", lastReadSeq: 1)
        XCTAssertEqual(ReadStateRules.marks(sessions: [personal], spaces: spaces, open: "f1").space("u1"), 1, "Personal")
        XCTAssertEqual(ReadStateRules.marks(sessions: [personal], spaces: spaces, open: "f1").otherSpaces, 1)
        let local = SessionReadState(sessionId: "c", place: .conversation, lastReadSeq: 1)
        let marks = ReadStateRules.marks(sessions: [local], spaces: spaces, open: "F1")
        XCTAssertEqual(marks.space("f1"), 1, "an entry this device made itself counts in the open space")
        XCTAssertEqual(marks.conversations, 1)
    }

    func testASwitchShowsTheNewSpacesMainChatFromTheLastLists() {
        let spaces = [SpaceReadState(ownerId: "u1"), SpaceReadState(ownerId: "f1", chatUnread: 5)]
        let main = SessionReadState(sessionId: "m1", ownerId: "f1", lastReadSeq: 3, unreadCount: 4)
        let task = SessionReadState(sessionId: "t1", ownerId: "f1", taskId: "task", lastReadSeq: 3, unreadCount: 1)
        let personal = SessionReadState(sessionId: "m0", ownerId: "u1", lastReadSeq: 3, unreadCount: 2)
        XCTAssertEqual(ReadStateRules.marks(sessions: [task, main, personal], spaces: spaces, open: "F1").mainChat, 4, "the session without a task")
        XCTAssertEqual(ReadStateRules.marks(sessions: [task, main, personal], spaces: spaces, open: nil).mainChat, 2)
        XCTAssertEqual(ReadStateRules.marks(sessions: [task], spaces: spaces, open: "f1").mainChat, 0, "Main Chat not listed: nothing unread")
        XCTAssertEqual(ReadStateRules.marks(sessions: [main], spaces: [], open: "f1").total, 0, "no list of spaces yet: no count")
    }

    func testPlaceDecodesAndFallsBackToTheTask() throws {
        let decode = { (json: String) in try JSONDecoder().decode(SessionReadState.self, from: Data(json.utf8)) }
        XCTAssertEqual(try decode(#"{"sessionId":"g","taskId":"t","place":"gadget","lastReadSeq":1,"unreadCount":2}"#).place, .gadget)
        XCTAssertNil(try decode(#"{"sessionId":"g","lastReadSeq":1,"unreadCount":2}"#).newestUnreadSeq)
        XCTAssertEqual(try decode(#"{"sessionId":"g","lastReadSeq":1,"unreadCount":2,"newestUnreadSeq":7}"#).newestUnreadSeq, 7)
        XCTAssertEqual(try decode(#"{"sessionId":"m","taskId":null,"lastReadSeq":1}"#).place, .mainChat, "a server before place")
        XCTAssertEqual(try decode(#"{"sessionId":"c","taskId":"t","lastReadSeq":1}"#).place, .conversation)
        XCTAssertEqual(try decode(#"{"sessionId":"c","taskId":"t","place":"later","lastReadSeq":1}"#).place, .conversation, "an unknown place")
    }

    func testOtherSpacesLabel() {
        XCTAssertEqual(ReadStateRules.otherSpacesLabel(count: 1), "1 unread message in other spaces")
        XCTAssertEqual(ReadStateRules.otherSpacesLabel(count: 3), "3 unread messages in other spaces")
        XCTAssertEqual(ReadStateRules.otherSpacesLabel(count: 120), "99+ unread messages in other spaces")
    }
}

private final class ReadStateURLProtocol: URLProtocol, @unchecked Sendable {
    override class func canInit(with request: URLRequest) -> Bool { request.url?.host == "reads.test" }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func stopLoading() {}
    override func startLoading() {
        var bytes = request.httpBody ?? Data()
        if let stream = request.httpBodyStream {
            stream.open(); defer { stream.close() }
            var buffer = [UInt8](repeating: 0, count: 4096)
            while stream.hasBytesAvailable { let n = stream.read(&buffer, maxLength: buffer.count); if n <= 0 { break }; bytes.append(buffer, count: n) }
        }
        let body = (try? JSONSerialization.jsonObject(with: bytes)) as? [String: Any] ?? [:]
        let response: String?
        switch (request.httpMethod, request.url?.path, request.url?.query) {
        case ("GET", "/instant/api/v1/read-state", nil):
            response = #"{"mainChat":{"conversationId":null,"lastReadSequence":0,"hasUnread":false},"today":{"lastReadAt":null,"lastReadBriefId":null,"hasUnread":true}}"#
        case ("PUT", "/instant/api/v1/read-state/sessions/c1", nil) where Set(body.keys) == ["seq"] && body["seq"] as? Int == 7:
            response = #"{"sessionId":"c1","lastReadSeq":7,"appBadge":2}"#
        case ("PUT", "/instant/api/v1/read-state/today", nil) where Set(body.keys) == ["briefId"]:
            response = #"{"today":{"lastReadAt":"2026-10-21T08:00:00.000Z","lastReadBriefId":"b1","hasUnread":false}}"#
        default: response = nil
        }
        guard let response else { client?.urlProtocol(self, didFailWithError: InstantClientError.invalidResponse); return }
        client?.urlProtocol(self, didReceive: HTTPURLResponse(url: request.url!, statusCode: 200, httpVersion: "HTTP/1.1", headerFields: ["Content-Type": "application/json"])!, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: Data(response.utf8)); client?.urlProtocolDidFinishLoading(self)
    }
}
