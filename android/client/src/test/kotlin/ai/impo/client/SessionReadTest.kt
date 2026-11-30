package ai.impo.client

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SessionReadTest {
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

    @Test fun aSpacesChatCountIsTheSumOfItsListedSessions() {
        val lins = "33333333-3333-4333-8333-333333333333"
        val personal = "11111111-1111-4111-8111-111111111111"
        val spaces = listOf(SpaceUnread(personal), SpaceUnread(smiths), SpaceUnread(lins))
        val reads = SessionReads().merged(answer(row(chat, 4, 2, ownerId = smiths), row(task, 1, 5, taskId = "t1", ownerId = smiths),
            row("dddddddd-dddd-4ddd-8ddd-dddddddddddd", 0, 7, ownerId = lins)))
        val marks = reads.marks(spaces, smiths)
        assertEquals(7, marks.space(smiths))
        assertEquals("owner ids compare without case", 7, marks.space(smiths.uppercase()))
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

    @Test fun aWritesAnswerConfirmsTheCursorAndAFailureGivesItBack() {
        val before = row(chat, 4, 2)
        val listed = SessionReads().merged(answer(before))
        val read = listed.reading(chat, 9, remaining = 0)
        val answered = read.answered(chat, 9)
        assertEquals(9, answered.cursor(chat)); assertTrue(answered.sent.isEmpty())
        assertEquals("another device read further", 14, read.answered(chat, 14).cursor(chat))
        assertEquals("an answer behind a later write keeps that write", 12, read.reading(chat, 12, remaining = 0).answered(chat, 9).cursor(chat))
        val failed = read.afterFailedWrite(chat, 9, before)
        assertEquals("the next read on screen sends it again", 4, failed.cursor(chat))
        assertEquals(before, failed.entry(chat))
        val later = read.reading(chat, 12, remaining = 0)
        assertSame("a later write moved on", later, later.afterFailedWrite(chat, 9, before))
        val committed = read.copy(server = read.server + (sessionKey(chat) to 9)).afterFailedWrite(chat, 9, before)
        assertNull("the write committed and only its answer was lost", committed.entry(chat)); assertEquals(9, committed.cursor(chat))
        val unlisted = SessionReads().reading(task, 3, remaining = 0).afterFailedWrite(task, 3, null)
        assertNull(unlisted.cursor(task)); assertNull(unlisted.entry(task))
        val event = listed.answered(chat, 9)
        assertEquals("a readState event moves the known cursor at once; the next read recounts the mark", 9, event.cursor(chat))
        assertEquals(before.copy(lastReadSeq = 9), event.entry(chat))
        assertEquals("a row behind the known cursor opens from that cursor", 9, event.merged(answer(before)).entry(chat)?.lastReadSeq)
    }

    @Test fun theCursorIsSentOnceASecondAfterTheLastHigherPosition() = runTest {
        val known = mutableMapOf<String, Int>()
        val writes = mutableListOf<Pair<String, Int>>()
        val debounce = ReadCursorDebounce(backgroundScope, 1_000, { known[sessionKey(it)] }) { id, seq -> writes += id to seq; known[sessionKey(id)] = seq }
        debounce.seen(chat, 5)
        advanceTimeBy(900); runCurrent()
        assertTrue("not before about a second", writes.isEmpty())
        debounce.seen(chat, 7)
        advanceTimeBy(900); runCurrent()
        assertTrue("a higher position starts the second again", writes.isEmpty())
        debounce.seen(chat, 6)
        advanceTimeBy(100); runCurrent()
        assertEquals("one write, with the highest position; a lower one neither restarts nor replaces it", listOf(chat to 7), writes)
        debounce.seen(chat, 7); debounce.seen(chat, 3); debounce.seen(chat, 0)
        advanceTimeBy(2_000); runCurrent()
        assertEquals("at or before the known cursor: nothing is written", 1, writes.size)
        debounce.seen(chat.lowercase(), 8); debounce.seen(task, 0)
        advanceTimeBy(1_000); runCurrent()
        assertEquals("each session has its own second; a session with no known cursor is followed with 0",
            listOf(chat to 7, chat.lowercase() to 8, task to 0), writes)
    }

    @Test fun aPositionStillWaitingIsNotSentAfterTheSessionLeftTheScreen() = runTest {
        val known = mutableMapOf<String, Int>()
        val writes = mutableListOf<Pair<String, Int>>()
        val debounce = ReadCursorDebounce(backgroundScope, 1_000, { known[sessionKey(it)] }) { id, seq -> writes += id to seq }
        debounce.seen(chat, 5); debounce.seen(task, 2)
        advanceTimeBy(500); runCurrent()
        debounce.stop(chat)
        advanceTimeBy(1_000); runCurrent()
        assertEquals("only the session still on screen", listOf(task to 2), writes)
        debounce.seen(chat, 5)
        advanceTimeBy(1_000); runCurrent()
        assertEquals("seen again on the next visit, it is sent", listOf(task to 2, chat to 5), writes)
        debounce.seen(chat, 9)
        known[sessionKey(chat)] = 9
        advanceTimeBy(1_000); runCurrent()
        assertEquals("another device's read reached it while it waited", 2, writes.size)
        debounce.seen(chat, 11); debounce.seen(task, 4); debounce.stopAll()
        advanceTimeBy(2_000); runCurrent()
        assertEquals(2, writes.size)
    }

    @Test fun aReplyOnScreenIsWrittenAgainAfterItsWriteFailedWithNoOtherRowOnScreen() = runTest {
        val known = mutableMapOf(sessionKey(chat) to 5)
        val writes = mutableListOf<Pair<String, Int>>()
        val debounce = ReadCursorDebounce(backgroundScope, 1_000, { known[sessionKey(it)] }) { id, seq -> writes += id to seq; known[sessionKey(id)] = seq }
        fun fail() { known[sessionKey(chat)] = 5; debounce.failed(chat) }
        debounce.seen(chat, 6)
        advanceTimeBy(1_000); runCurrent()
        assertEquals(listOf(chat to 6), writes)
        debounce.failed(chat); debounce.streamOpened()
        advanceTimeBy(3_000); runCurrent()
        assertEquals("the device shows the position as written: nothing is due", 1, writes.size)
        fail()
        advanceTimeBy(900); runCurrent()
        assertEquals("the position went back; not before about a second", 1, writes.size)
        advanceTimeBy(100); runCurrent()
        assertEquals("sent again with the same rows on screen", listOf(chat to 6, chat to 6), writes)
        fail()
        advanceTimeBy(10_000); runCurrent()
        assertEquals("one repeat for a failed write, never a loop", 2, writes.size)
        debounce.seen(chat, 6)
        advanceTimeBy(1_000); runCurrent()
        assertEquals("the rows on screen changed: one more write", 3, writes.size)
        fail()
        advanceTimeBy(10_000); runCurrent()
        assertEquals(3, writes.size)
        debounce.streamOpened()
        advanceTimeBy(900); runCurrent()
        assertEquals(3, writes.size)
        advanceTimeBy(100); runCurrent()
        assertEquals("the sync stream opened again: the position still on screen is sent", 4, writes.size)
        fail()
        advanceTimeBy(1_000); runCurrent()
        assertEquals("and has its one repeat again", 5, writes.size)
        debounce.failed(chat); debounce.streamOpened()
        advanceTimeBy(3_000); runCurrent()
        assertEquals("written: nothing more is sent", listOf(chat to 6, chat to 6, chat to 6, chat to 6, chat to 6), writes)
    }

    @Test fun aFailedWriteIsRepeatedOnlyForThePositionAndTheSessionStillOnScreen() = runTest {
        val known = mutableMapOf(sessionKey(chat) to 5)
        val writes = mutableListOf<Pair<String, Int>>()
        val debounce = ReadCursorDebounce(backgroundScope, 1_000, { known[sessionKey(it)] }) { id, seq -> writes += id to seq; known[sessionKey(id)] = seq }
        debounce.seen(chat, 6)
        advanceTimeBy(1_000); runCurrent()
        debounce.seen(chat, 8)
        advanceTimeBy(400); runCurrent()
        known[sessionKey(chat)] = 5; debounce.failed(chat)
        advanceTimeBy(500); runCurrent()
        assertEquals("a higher position already waits: the failure does not start its second again", listOf(chat to 6), writes)
        advanceTimeBy(100); runCurrent()
        assertEquals(listOf(chat to 6, chat to 8), writes)
        known[sessionKey(chat)] = 5; debounce.failed(chat)
        advanceTimeBy(1_000); runCurrent()
        assertEquals("the higher position has its own repeat", listOf(chat to 6, chat to 8, chat to 8), writes)
        known[sessionKey(chat)] = 5; debounce.failed(chat)
        debounce.stop(chat)
        debounce.failed(chat); debounce.streamOpened()
        advanceTimeBy(5_000); runCurrent()
        assertEquals("the session left the screen: its failed write is not sent again", 3, writes.size)
        debounce.seen(chat, 8)
        advanceTimeBy(500); runCurrent()
        debounce.stopAll(); debounce.streamOpened()
        advanceTimeBy(5_000); runCurrent()
        assertEquals("the app left the foreground while the position waited", 3, writes.size)
        debounce.seen(chat, 8)
        advanceTimeBy(1_000); runCurrent()
        assertEquals("seen again on the next visit, it is sent", 4, writes.size)
    }
}
