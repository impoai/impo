package ai.impo.client

import ai.impo.*

import org.junit.Assert.*
import org.junit.Test

class SessionReadTest {
    @get:org.junit.Rule val translations: org.junit.rules.TestRule = ai.impo.TestAppCatalog()
    private val chat = "AAAAAAAA-AAAA-4AAA-8AAA-AAAAAAAAAAAA"
    private val task = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb"
    private val smiths = "22222222-2222-4222-8222-222222222222"
    private fun message(sequence: Int, role: String = "assistant", status: String = "completed", author: MessageAuthor? = null, text: String = "text") =
        ConversationMessage("m$sequence", role, sequence, text, status, author = author)
    private val other = MessageAuthor("Bo", self = false, kind = "member", userId = "bo")
    private val self = MessageAuthor("Al", self = true, kind = "member", userId = "al")
    private fun row(sessionId: String, lastReadSeq: Int, count: Int = 1, taskId: String? = null, ownerId: String? = null) =
        SessionUnread(sessionId, ownerId, taskId, lastReadSeq, true, count)
    private fun answer(vararg rows: SessionUnread, mainChat: MainChatReadState = MainChatReadState()) = ReadState(mainChat = mainChat, sessions = rows.toList())

    @Test fun theAnswerDecodesItsSessions() {
        val read = ProtocolJson.decodeFromString<ReadState>("""{"mainChat":{"conversationId":"$chat","lastReadSequence":4,"hasUnread":true},
            "today":{"lastReadAt":null,"lastReadBriefId":null,"hasUnread":false},"spaces":[{"ownerId":"$smiths","chatUnread":3,"todayNew":false}],
            "sessions":[{"sessionId":"$chat","ownerId":"$smiths","taskId":null,"lastReadSeq":4,"unread":true,"unreadCount":2},
              {"sessionId":"$task","ownerId":"$smiths","taskId":"t1","lastReadSeq":0,"unread":true,"unreadCount":1}],"appBadge":2}""")
        assertEquals(listOf(row(chat, 4, 2, ownerId = smiths), row(task, 0, taskId = "t1", ownerId = smiths)), read.sessions)
        assertEquals(2, read.appBadge)
        assertEquals(SessionReadAnswer(task, 7, 1), ProtocolJson.decodeFromString<SessionReadAnswer>("""{"sessionId":"$task","lastReadSeq":7,"appBadge":1}"""))
    }

    @Test fun aRowShowsItsCountNeverADot() {
        assertEquals("a row shows its unread count, and nothing at 0 (contracts/read-state.md, Marks)", UnreadMark.None, SessionUnread(task).mark)
        assertEquals(UnreadMark.Count(3), SessionUnread(task, unreadCount = 3).mark)
        assertEquals("at most 100", UnreadMark.Count(100), SessionUnread(task, unreadCount = 150).mark)
        assertEquals("99+", (SessionUnread(task, unreadCount = 100).mark as UnreadMark.Count).text)
        assertEquals(UnreadMark.None, SessionUnread(task, unread = false).mark)
        val reads = SessionReads().merged(answer(row(chat, 4, 2), row(task, 1, taskId = "t1")))
        assertEquals("ids match in any case", UnreadMark.Count(2), reads.mark(chat.lowercase()))
        assertEquals(UnreadMark.Count(1), reads.mark(task.uppercase()))
        assertEquals("a gadget's row finds its conversation by the task", UnreadMark.Count(1), reads.taskMark("t1"))
        assertEquals(UnreadMark.None, reads.taskMark("t2")); assertEquals(UnreadMark.None, reads.taskMark(null))
        assertEquals("a session the answer does not list has nothing unread", UnreadMark.None, reads.mark("cccccccc-cccc-4ccc-8ccc-cccccccccccc"))
        assertEquals("no session id yet", UnreadMark.None, reads.mark(null))
        assertEquals("the session on screen shows no mark on its row", UnreadMark.None, reads.mark(chat, viewing = chat.uppercase()))
        assertEquals(UnreadMark.None, reads.taskMark("t1", viewing = task))
        assertEquals("another session is on screen", UnreadMark.Count(2), reads.mark(chat, viewing = task))
        assertEquals(UnreadMark.Count(1), reads.taskMark("t1", viewing = chat))
        assertEquals("2 unread messages", sessionUnreadLabel(reads.mark(chat))); assertEquals("1 unread message", sessionUnreadLabel(reads.mark(task)))
        assertNull(sessionUnreadLabel(UnreadMark.None))
    }

    @Test fun aSpaceCountsOnlyMainChat() {
        val lins = "33333333-3333-4333-8333-333333333333"
        val personal = "11111111-1111-4111-8111-111111111111"
        val spaces = listOf(SpaceUnread(personal), SpaceUnread(smiths), SpaceUnread(lins))
        val reads = SessionReads().merged(answer(row(chat, 4, 2, ownerId = smiths), row(task, 1, 5, taskId = "t1", ownerId = smiths),
            row("dddddddd-dddd-4ddd-8ddd-dddddddddddd", 0, 7, ownerId = lins)))
        val marks = reads.marks(spaces, smiths)
        assertEquals(2, marks.space(smiths))
        assertEquals("owner ids compare without case", 2, marks.space(smiths.uppercase()))
        assertEquals(7, marks.space(lins))
        assertEquals(0, marks.space(personal))
        assertEquals("a space the person is not in", 0, marks.space("44444444-4444-4444-8444-444444444444"))
        val noticed = SessionReads(unread = mapOf(sessionKey(chat) to SessionUnread(chat, null, null, 2, true, 3)))
        assertEquals("a session noticed on this device counts in the open space: Personal", 3, noticed.marks(spaces, null).space(personal))
        assertEquals("or a Group", 3, noticed.marks(spaces, smiths).space(smiths))
    }

    @Test fun theOpenSpacesMainChatIsASessionToo() {
        val unread = SessionReads().merged(answer(mainChat = MainChatReadState(chat, 4, true)), smiths)
        assertEquals("a Main Chat the answer does not list still shows a count, never a dot", UnreadMark.Count(1), unread.mark(chat))
        assertEquals(SessionVisit(4), sessionVisit(unread, chat))
        val listed = SessionReads().merged(answer(row(chat, 4, 2, ownerId = smiths), mainChat = MainChatReadState(chat, 4, true)), smiths)
        assertEquals("its listed row gives the count", UnreadMark.Count(2), listed.mark(chat))
        val read = SessionReads().merged(answer(mainChat = MainChatReadState(chat, 9, false)))
        assertEquals("nothing unread, and the cursor is known", UnreadMark.None, read.mark(chat)); assertEquals(9, read.cursor(chat))
        assertNull("no Main Chat yet", SessionReads().merged(answer()).cursor(chat))
    }

    @Test fun onlyFinishedItemsTheReaderDidNotWriteAreUnread() {
        val messages = listOf(message(1, "user"), message(2), message(3, "user", author = self), message(4, "user", author = other),
            message(5, status = "streaming"), message(6, status = "failed"), message(7, status = "cancelled"))
        assertTrue(sessionHasUnread(messages, 1))
        assertEquals("the agent's finished reply", "m2", firstUnreadMessage(messages, 1)?.id)
        assertEquals("another person's message, never the reader's own", "m4", firstUnreadMessage(messages, 2)?.id)
        assertEquals("a failed reply counts, a streaming one does not", "m6", firstUnreadMessage(messages, 4)?.id)
        assertFalse("a reply the person stopped never counts", sessionHasUnread(messages, 6))
        assertFalse("a message still being saved", sessionHasUnread(listOf(message(1, "user", status = "pending", author = other)), 0))
    }

    @Test fun aFinishedItemThisDeviceHoldsMarksTheSessionAtOnce() {
        val known = SessionReads().merged(answer(mainChat = MainChatReadState(chat, 2, false)))
        val messages = listOf(message(1, "user"), message(2), message(3, "user"), message(4))
        val noticed = known.noticing(chat, smiths, null, messages)
        assertEquals("the count this device holds until the server counts", SessionUnread(chat, smiths, null, 2, true, 1), noticed.entry(chat))
        assertSame("already marked", noticed, noticed.noticing(chat, smiths, null, messages + message(5)))
        assertSame("nothing after the cursor", known, known.noticing(chat, smiths, null, messages.take(2)))
        assertSame("the person's own message", known, known.noticing(chat, smiths, null, messages.take(3)))
        val none = SessionReads()
        assertSame("no known cursor: the server decides", none, none.noticing(task, null, "t1", messages))
        val read = known.reading(chat, 4, remaining = 0)
        assertSame("read on this device already", read, read.noticing(chat, smiths, null, messages))
    }

    @Test fun theSyncedChatSeeksTheCursorBeforeChoosingAnUnreadRow() {
        val tail = (451..500).map { message(it) }
        val gap = SyncGap(0, 451)
        assertEquals(UnreadOpening.Seek(80, gap), unreadOpening(tail, 80, true, 3, gaps = listOf(gap)))
        assertEquals(UnreadOpening.Seek(80, null), unreadOpening(tail, 80, true, 3, gaps = emptyList()))
        val messages = listOf(message(81, "user"), message(82)) + tail
        assertEquals(UnreadOpening.Separator("m82"), unreadOpening(messages, 80, true, 3, gaps = listOf(SyncGap(0, 81), SyncGap(82, 451))))
        assertEquals(UnreadOpening.Seek(81, SyncGap(81, 451)),
            unreadOpening(listOf(message(81, "user")) + tail, 80, true, 3, gaps = listOf(SyncGap(81, 451))))
    }

    @Test fun aSessionOpensAtTheFirstUnreadItemOrAtTheBottom() {
        val page = (11..20).map { message(it, if (it % 2 == 0) "assistant" else "user") }
        assertEquals("the first unread item is in the loaded page", UnreadOpening.Separator("m16"), unreadOpening(page, 15, hasOlder = true, olderLoads = 0))
        assertEquals("the cursor is the newest item", UnreadOpening.Bottom, unreadOpening(page, 20, hasOlder = true, olderLoads = 0))
        assertEquals("the item after the cursor may be on an older page", UnreadOpening.LoadOlder, unreadOpening(page, 5, hasOlder = true, olderLoads = 0))
        assertEquals(UnreadOpening.LoadOlder, unreadOpening(page, 5, hasOlder = true, olderLoads = UNREAD_OLDER_PAGES - 1))
        assertEquals("at most three older pages", UnreadOpening.Bottom, unreadOpening(page, 5, hasOlder = true, olderLoads = UNREAD_OLDER_PAGES))
        assertEquals("a page that cannot page loads nothing", UnreadOpening.Bottom, unreadOpening(page, 5, hasOlder = true, olderLoads = 0, canLoadOlder = false))
        assertEquals("the start of history is loaded", UnreadOpening.Separator("m12"), unreadOpening(page, 10, hasOlder = false, olderLoads = 0))
        assertEquals("the whole history is on this device: nothing is older", UnreadOpening.Separator("m12"), unreadOpening(page, 5, hasOlder = false, olderLoads = 0))
        assertEquals(UnreadOpening.Bottom, unreadOpening(emptyList(), 0, hasOlder = false, olderLoads = 0))
        assertEquals("the stored copy may end before the unread item: wait for the server's history", UnreadOpening.Wait,
            unreadOpening(page, 20, hasOlder = true, olderLoads = 0, historyChecked = false))
        val quiet = listOf(message(1, "user"), message(2, text = ""), message(3))
        assertEquals("a reply with nothing to show takes no separator", UnreadOpening.Separator("m3"), unreadOpening(quiet, 1, hasOlder = false, olderLoads = 0))
        val group = listOf(message(1, "user", author = self), message(2, "user", author = other), message(3))
        assertEquals("a member's message is the first unread item", UnreadOpening.Separator("m2"), unreadOpening(group, 1, hasOlder = false, olderLoads = 0))
        assertEquals("the reader's own messages after the cursor take no separator", UnreadOpening.Bottom,
            unreadOpening(listOf(message(1), message(2, "user", author = self)), 1, hasOlder = false, olderLoads = 0))
    }

    @Test fun aVisitKeepsTheCursorOnlyWhenSomethingWasUnread() {
        val reads = SessionReads().merged(answer(row(chat, 4)))
        assertEquals(SessionVisit(4), sessionVisit(reads, chat))
        assertEquals("nothing unread: open at the bottom", SessionVisit(null), sessionVisit(reads, task))
        assertEquals(SessionVisit(null), sessionVisit(reads.reading(chat, 9, remaining = 0), chat))
    }

    @Test fun aKeptPageShowsTheSeparatorAsSoonAsTheUnreadItemIsLoaded() {
        val held = (1..4).map { message(it, if (it % 2 == 0) "assistant" else "user") }
        assertNull("the page was off screen when the reply arrived: it still holds the messages it had", unreadSeparator(held, 5, hasOlder = false))
        val running = held + message(5, "user") + message(6, status = "streaming")
        assertNull("a reply still running is not unread yet", unreadSeparator(running, 5, hasOlder = false))
        val loaded = held + message(5, "user") + message(6)
        assertEquals("the separator follows the messages", "m6", unreadSeparator(loaded, 5, hasOlder = false))
        assertEquals("and stays above the first unread item when more arrive", "m6",
            unreadSeparator(loaded + message(7, "user") + message(8), 5, hasOlder = false))
        assertEquals("a newly created page moves to the same message", UnreadOpening.Separator("m6"), unreadOpening(loaded, 5, hasOlder = false, olderLoads = 0))

        val page = (11..20).map { message(it) }
        assertNull("the first unread item may be on an older page", unreadSeparator(page, 5, hasOlder = true))
        assertEquals("the start of history is on this device", "m11", unreadSeparator(page, 5, hasOlder = false))
        assertEquals("m16", unreadSeparator(page, 15, hasOlder = true))
        assertNull("nothing after the cursor", unreadSeparator(page, 20, hasOlder = true))
        assertEquals("a reply with nothing to show takes no separator", "m3",
            unreadSeparator(listOf(message(1, "user"), message(2, text = ""), message(3)), 1, hasOlder = false))
        assertNull("the reader's own messages take none", unreadSeparator(listOf(message(1), message(2, "user", author = self)), 1, hasOlder = false))
    }

    @Test fun aVisitKeepsItsCursorAndAReturnToTheForegroundGivesANewOneOnlyWhenTheSessionIsUnread() {
        val none: SessionVisit? = null
        val unread = SessionReads().merged(answer(row(chat, 4)))
        val visit = none.following(unread, chat, round = 0)
        assertEquals("a visit begins with the cursor the session has when it comes on screen", SessionVisit(4, 0), visit)
        val read = unread.reading(chat, 9, remaining = 0)
        assertSame("reading does not move the separator", visit, visit.following(read, chat, round = 0))
        val more = read.merged(answer(row(chat, 9)))
        assertEquals(SessionVisit(9, 0), sessionVisit(more, chat))
        assertSame("a reply that arrives while the session is on screen takes no new separator", visit, visit.following(more, chat, round = 0))
        assertEquals("a page that comes on screen again begins a new visit", SessionVisit(9, 0), none.following(more, chat, round = 0))

        assertEquals("back in the foreground: what arrived while the app was away stands under the separator", SessionVisit(9, 1),
            visit.following(more, chat, round = 1))
        val nothing = read.merged(answer())
        val kept = visit.following(nothing, chat, round = 1)
        assertEquals("nothing arrived: the visit keeps the separator it had", SessionVisit(4, 1), kept)
        assertSame("and a reply that then arrives on screen takes no new one", kept, kept.following(more, chat, round = 1))
        assertEquals("a write that landed before a slow server read does not take the separator away", SessionVisit(9, 2),
            SessionVisit(9, 1).following(more.reading(chat, 12, remaining = 0), chat, round = 2))
        assertEquals("a session that came on screen with nothing unread", SessionVisit(null, 1), none.following(nothing, chat, round = 1))
        assertEquals(SessionVisit(9, 2), SessionVisit(null, 1).following(more, chat, round = 2))
    }

    @Test fun aReadMovesForwardOnlyAndClearsTheMarkWhenNothingIsLeft() {
        val listed = SessionReads().merged(answer(row(chat, 4, 2, ownerId = smiths)))
        assertEquals(4, listed.cursor(chat))
        assertSame("at the cursor", listed, listed.reading(chat, 4, remaining = 0))
        assertSame("before the cursor", listed, listed.reading(chat, 2, remaining = 0))
        assertEquals("this device holds fewer: its count", row(chat, 6, 1, ownerId = smiths), listed.reading(chat, 6, remaining = 1).entry(chat))
        val partly = listed.reading(chat, 6, remaining = 5)
        assertEquals("never more than the server counted", row(chat, 6, 2, ownerId = smiths), partly.entry(chat))
        assertEquals(6, partly.cursor(chat))
        val all = partly.reading(chat, 9, remaining = 0)
        assertNull(all.entry(chat)); assertEquals(9, all.cursor(chat))
        assertSame("an older position never makes it unread again", all, all.reading(chat, 7, remaining = 1))
        val opened = SessionReads().reading(task, 3, remaining = 0)
        assertEquals("a session with no known cursor is written once, when it is opened", 3, opened.cursor(task))
        assertSame(opened, opened.reading(task, 3, remaining = 0))
        val empty = SessionReads().reading(task, 0, remaining = 0)
        assertEquals("an empty session is followed with 0", 0, empty.cursor(task))
        assertSame(empty, empty.reading(task, 0, remaining = 0))
    }

    @Test fun aServerReadNeverMovesACursorThisDeviceAlreadySentBack() {
        val listed = SessionReads().merged(answer(row(chat, 4, 1), row(task, 1)))
        val read = listed.reading(chat, 9, remaining = 0)
        val stale = read.merged(answer(row(chat, 4, 1), row(task, 1)))
        assertNull("answered before the write landed", stale.entry(chat)); assertEquals(9, stale.cursor(chat))
        assertEquals(UnreadMark.Count(1), stale.mark(task))
        val newer = stale.merged(answer(row(chat, 9, 1)))
        assertEquals("the server knows of a newer item", row(chat, 9, 1), newer.entry(chat))
        assertNull("the answer's list replaces the known one", newer.entry(task))
        assertTrue(newer.sent.isEmpty())
        val further = newer.merged(answer(row(chat, 12)))
        assertEquals("another device read further", 12, further.cursor(chat))
        assertEquals("a cursor never goes back", 12, further.merged(answer(row(chat, 10))).cursor(chat))
    }

    @Test fun aWritesAnswerConfirmsTheCursor() {
        val before = row(chat, 4, 2)
        val listed = SessionReads().merged(answer(before))
        val read = listed.reading(chat, 9, remaining = 0)
        val answered = read.answered(chat, 9)
        assertEquals(9, answered.cursor(chat)); assertTrue(answered.sent.isEmpty())
        assertEquals("another device read further", 14, read.answered(chat, 14).cursor(chat))
        assertEquals("an answer behind a later write keeps that write", 12, read.reading(chat, 12, remaining = 0).answered(chat, 9).cursor(chat))
        val event = listed.answered(chat, 9)
        assertEquals("a readState event moves the known cursor at once; the next read recounts the mark", 9, event.cursor(chat))
        assertEquals(before.copy(lastReadSeq = 9), event.entry(chat))
        assertEquals("a row behind the known cursor opens from that cursor", 9, event.merged(answer(before)).entry(chat)?.lastReadSeq)
    }

    @Test fun aPendingReadCountsFromTheDevicesOwnPosition() {
        assertEquals(4, pendingCount(3, 4, 9, null))
        assertEquals("behind the server's cursor", 4, pendingCount(3, 4, 9, 2))
        assertEquals(0, pendingCount(3, 4, 9, 9))
        assertEquals(2, pendingCount(3, 4, 9, 7))
        assertEquals("never above the server's count", 4, pendingCount(3, 4, 30, 7))
        assertEquals("an older server keeps its count", 4, pendingCount(3, 4, null, 7))
    }

    @Test fun openingReadsToTheNewestItemItHoldsOrKnowsToBeUnread() {
        val held = listOf(message(3), message(5), message(6, status = "streaming"))
        assertEquals(5, openReadTarget(held, null, 2, loaded = true))
        assertEquals("history not yet on the device is read too", 9, openReadTarget(held, 9, 2, loaded = true))
        assertNull("a position never moves back or repeats", openReadTarget(held, 4, 5, loaded = true))
        assertEquals("an empty session is followed at 0", 0, openReadTarget(emptyList(), null, null, loaded = true))
        assertNull("nothing loaded and nothing known: nothing to read yet", openReadTarget(emptyList(), null, null, loaded = false))
    }

    @Test fun aReadWaitingOnTheDeviceKeepsTheSessionReadAcrossARefresh() {
        val listed = SessionReads().merged(answer(row(chat, 4, 3).copy(newestUnreadSeq = 9), row(task, 1, 2).copy(newestUnreadSeq = 6)))
        val read = listed.reading(chat, 9, remaining = 0).reading(task, 3, remaining = 1)
        val again = read.merged(answer(row(chat, 4, 3).copy(newestUnreadSeq = 9), row(task, 1, 2).copy(newestUnreadSeq = 6)))
        assertNull("read up to its newest unread item", again.entry(chat))
        assertEquals("only what came after the read", 2, again.entry(task)?.unreadCount)
        assertEquals(3, again.entry(task)?.lastReadSeq)
        assertEquals(mapOf(sessionKey(chat) to 9, sessionKey(task) to 3), again.sent)
        val restarted = SessionReads(sent = mapOf(sessionKey(chat) to 9)).merged(answer(row(chat, 4, 3).copy(newestUnreadSeq = 11)))
        assertEquals("after a restart, items after the read still count", 2, restarted.entry(chat)?.unreadCount)
    }

    @Test fun anAnswerSettlesTheReadItWasFor() {
        val read = SessionReads().merged(answer(row(chat, 4, 2))).reading(chat, 9, remaining = 0)
        assertTrue(read.settled(chat, 9, 9).sent.isEmpty())
        assertTrue("a capped answer settles it too", read.settled(chat, 9, 7).sent.isEmpty())
        val later = read.reading(chat, 12, remaining = 0)
        assertEquals("a later read still waits", 12, later.settled(chat, 9, 9).sent[sessionKey(chat)])
    }

    private val personal = SyncSpace("personal-owner", "personal", conversationId = "personal-chat")
    private val synced = SyncSpace(smiths, "family", membershipId = "membership", conversationId = chat, lastReadSequence = 4,
        unreadCount = 3, newestUnreadSequence = 19)

    @Test fun theInventoryAloneCanOpenAnUnreadChatWithAGapAndClearItsMarkImmediately() {
        val inventory = listOf(personal, synced)
        val current = SessionReads().withMainChats(inventory)
        assertEquals(chat, current.mainChat(smiths)?.conversationId)
        assertEquals(personal, current.mainChat(null))
        assertNull(current.entry("personal-chat"))
        assertEquals(4, sessionVisit(current, chat).unreadFrom)
        assertEquals(3, ReadState().badge(current, null))
        val target = openReadTarget(emptyList(), current.entry(chat.lowercase())?.newestUnreadSeq, current.cursor(chat), loaded = false)
        assertEquals(19, target)
        val opened = current.reading(chat, target!!, remaining = 0)
        assertNull(opened.entry(chat))
        assertEquals(0, ReadState().badge(opened, null))
        val restarted = SessionReads(sent = opened.sent).withMainChats(inventory)
        assertEquals(19, restarted.cursor(chat))
        assertTrue(restarted.sent.isNotEmpty())
        assertNull(restarted.entry(chat))
        val more = restarted.withMainChats(listOf(personal, synced.copy(newestUnreadSequence = 21, unreadCount = 5)))
        assertEquals(2, more.marks(emptyList(), smiths).mainChat)
        assertEquals(21, more.entry(chat)?.newestUnreadSeq)
        val moved = more.withMainChats(listOf(personal, synced.copy(lastReadSequence = 21, newestUnreadSequence = 0, unreadCount = 0)))
        assertTrue(moved.sent.isEmpty())
        assertNull(moved.entry(chat))
    }

    @Test fun mainChatUsesTheNewerPositionAndKeepsTaskMarksAndMuteStateSeparate() {
        val listed = answer(row(chat, 4, 2, ownerId = smiths).copy(newestUnreadSeq = 17),
            row(task, 1, 4, taskId = "t1", ownerId = personal.ownerId).copy(newestUnreadSeq = 6))
        val current = SessionReads().merged(listed).withMainChats(listOf(personal, synced))
        assertEquals(19, current.entry(chat)?.newestUnreadSeq)
        assertEquals(task, current.taskSession("t1", null))
        assertNull(current.taskSession("t1", smiths))
        assertEquals(3, current.marks(emptyList(), null).total)
        val spaces = ReadState(spaces = listOf(SpaceUnread(personal.ownerId), SpaceUnread(smiths, muted = true, mentioned = true)))
        assertEquals(0, spaces.badge(current, null))
        assertEquals(3, spaces.menuSpaces(current, null).last().chatUnread)
        val newer = current.merged(answer(row(chat, 4, 5, ownerId = smiths).copy(newestUnreadSeq = 22)))
        assertEquals(22, newer.entry(chat)?.newestUnreadSeq)
        val cleared = newer.answered(chat, 22).merged(listed)
        assertNull(cleared.entry(chat))
        assertFalse(spaces.menuSpaces(cleared, null).last().mentioned)
        assertEquals(4, cleared.entry(task)?.unreadCount)
        assertNull(cleared.answered(task, 6).entry(task))
    }

    @Test fun aDifferentMembershipDoesNotInheritAPendingCursorOrAnOldMark() {
        val current = SessionReads().withMainChats(listOf(personal, synced)).reading(chat, 19, remaining = 0)
        val left = current.withMainChats(listOf(personal))
        assertNull(left.cursor(chat))
        assertNull(left.entry(chat))
        assertTrue(left.sent.isEmpty())
        val rejoined = current.withMainChats(listOf(personal, synced.copy(membershipId = "new")))
        assertEquals(4, rejoined.cursor(chat))
        assertEquals(3, rejoined.entry(chat)?.unreadCount)
        assertTrue(rejoined.sent.isEmpty())
        val replaced = current.withMainChats(listOf(personal, synced.copy(conversationId = "new-chat")))
        assertNull(replaced.cursor(chat))
        assertEquals(19, replaced.entry("new-chat")?.newestUnreadSeq)
    }

    @Test fun anOlderInventoryDoesNotMaskTheSessionList() {
        val legacy = ProtocolJson.decodeFromString<SyncSpace>(
            """{"ownerId":"$smiths","kind":"family","conversationId":"$chat","lastReadSequence":4,"unreadCount":1}""")
        assertNull(legacy.newestUnreadSequence)
        val current = SessionReads().withMainChats(listOf(personal, legacy))
            .merged(answer(row(chat, 4, 3, ownerId = smiths).copy(newestUnreadSeq = 10)))
        assertEquals(10, current.entry(chat)?.newestUnreadSeq)
        assertEquals(3, current.withMainChats(null).entry(chat)?.unreadCount)
    }
}
