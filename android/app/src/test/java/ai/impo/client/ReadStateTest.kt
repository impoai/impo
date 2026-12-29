package ai.impo.client

import ai.impo.*

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class ReadStateTest {
    @get:org.junit.Rule val translations: org.junit.rules.TestRule = ai.impo.TestAppCatalog()
    private fun message(sequence: Int, role: String = "assistant", status: String = "completed") =
        ConversationMessage("m$sequence", role, sequence, "text", status)
    private val content = BriefContent(listOf(BriefCard(style = "note", eyebrow = "", title = "Card", body = "Body")))
    private fun brief(id: String, at: String, date: String = "2026-10-21", status: String = "completed") =
        Brief(id, date, "UTC", "post-x", "Post", at, at, status, content = content.takeIf { status == "completed" })

    @Test fun routesSendPositionsAndReadTheCount(): Unit = runBlocking {
        MockWebServer().use { server ->
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true)
            server.enqueue(MockResponse().setBody("""{"mainChat":{"conversationId":"c","lastReadSequence":4,"hasUnread":true},"today":{"lastReadAt":null,"lastReadBriefId":null,"hasUnread":true}}"""))
            val read = client.readState()
            assertEquals(MainChatReadState("c", 4, true), read.mainChat)
            assertTrue("Today says only whether a post is new", read.today.hasUnread)
            assertEquals("/api/v1/read-state", server.takeRequest().path)
            server.enqueue(MockResponse().setBody("""{"sessionId":"c","lastReadSeq":9,"appBadge":1}"""))
            assertEquals("the stored cursor after the write, which another device may have moved further", SessionReadAnswer("c", 9, 1), client.markSessionRead("c", 7))
            val chat = server.takeRequest()
            assertEquals("PUT", chat.method); assertEquals("/api/v1/read-state/sessions/c", chat.path)
            assertEquals("""{"seq":7}""", chat.body.readUtf8())
            server.enqueue(MockResponse().setBody("""{"today":{"lastReadAt":"2026-10-21T08:00:00.000Z","lastReadBriefId":"b","hasUnread":true},"appBadge":7}"""))
            assertEquals("the write answers the position after it and the badge", TodayReadAnswer(TodayReadState("2026-10-21T08:00:00.000Z", "b", true), 7), client.markTodayRead("b"))
            assertEquals("""{"briefId":"b"}""", server.takeRequest().body.readUtf8())
        }
    }

    @Test fun onlyFinishedAgentMessagesAfterThePositionAreUnread() {
        val messages = listOf(message(1, "user"), message(2), message(3, "user"), message(4, status = "streaming"))
        assertTrue(sessionHasUnread(messages, 1))
        assertFalse("the user's message and a running reply never count", sessionHasUnread(messages, 2))
        assertEquals("m2", firstUnreadMessage(messages, 1)?.id)
        assertNull(firstUnreadMessage(messages, 2))
        assertTrue(firstUnreadMayBeOlder(listOf(message(10), message(11)), 5))
        assertFalse(firstUnreadMayBeOlder(listOf(message(6), message(7)), 5))
    }

    @Test fun todayCountsEveryPostAfterThePositionOnAnyDay() {
        val now = java.time.Instant.parse("2026-10-21T12:00:00Z")
        val position = TodayReadState("2026-10-21T08:00:00Z", "b")
        assertTrue(briefIsNew(brief("c", "2026-10-21T09:00:00Z"), position, now))
        assertTrue("same time, later id", briefIsNew(brief("c", "2026-10-21T08:00:00.000Z"), position, now))
        assertFalse(briefIsNew(brief("a", "2026-10-21T08:00:00Z"), position, now))
        assertTrue("an earlier day still counts after the position", briefIsNew(brief("c", "2026-10-20T09:00:00Z", date = "2026-10-20"), TodayReadState("2026-10-19T09:00:00Z", "z"), now))
        assertTrue("no position: the last 7 days", briefIsNew(brief("c", "2026-10-15T09:00:00Z", date = "2026-10-15"), TodayReadState(), now))
        assertFalse("no position: older posts never count", briefIsNew(brief("c", "2026-10-13T09:00:00Z", date = "2026-10-13"), TodayReadState(), now))
        assertFalse(briefIsNew(brief("c", "2026-10-21T09:00:00Z", status = "generating"), position, now))
        val briefs = listOf(brief("p", "2026-10-21T10:00:00Z", status = "pending"), brief("n", "2026-10-21T09:00:00Z"), brief("o", "2026-10-21T07:00:00Z"))
        assertEquals("n", newestReadableBrief(briefs)?.id)
        val read = position.copy(hasUnread = true).reading(briefs[1], briefs)
        assertEquals(TodayReadState("2026-10-21T09:00:00Z", "n", false), read)
        assertEquals("an older post does not move it back", "n", read.reading(briefs[2], briefs).lastReadBriefId)
    }

    @Test fun aCountIsChatAndADotIsToday() {
        assertEquals(UnreadMark.None, chatMark(0))
        assertEquals("3", (chatMark(3) as UnreadMark.Count).text)
        assertEquals("99", (chatMark(99) as UnreadMark.Count).text)
        assertEquals("99+", (chatMark(100) as UnreadMark.Count).text)
        assertEquals(UnreadMark.Dot, todayMark(true))
        assertEquals("Today never shows a number", UnreadMark.None, todayMark(false))
        assertEquals("Main Chat, 3 unread messages", unreadDescription("Main Chat", chatMark(3)))
        assertEquals("Main Chat, 1 unread message", unreadDescription("Main Chat", chatMark(1)))
        assertEquals("Moments, new posts", unreadDescription(FeatureNames.moments, UnreadMark.Dot))
        assertEquals("Moments", unreadDescription(FeatureNames.moments, UnreadMark.None))
        assertEquals("2 unread messages", sessionUnreadLabel(chatMark(2)))
        assertNull(sessionUnreadLabel(UnreadMark.None))
        assertNull("no badge yet", ReadState().badgeCount)
        assertEquals("the answer's badge, whichever space is open", 9, ReadState(today = TodayReadState(hasUnread = true), appBadge = 9).badgeCount)
        assertEquals("0 clears it, also while Today has new posts", 0, ReadState(today = TodayReadState(hasUnread = true), appBadge = 0).badgeCount)
    }

    @Test fun pushesCarryTheAppBadgeAndTheCountedChannelsShowIt() {
        assertEquals(2, appBadgeIn(mapOf("appBadge" to "2")))
        assertNull(appBadgeIn(mapOf("appBadge" to "-1")))
        assertNull("the old field is gone", appBadgeIn(mapOf("todayUnread" to "2")))
        assertNull(appBadgeIn(emptyMap()))
        assertEquals("Today's channel shows no badge any more, so it has a new ID", "impo_brief_v2", NotificationChannels.id("brief"))
        assertEquals(listOf("impo_chat_v3", "impo_tasks_v4", "impo_scheduledTasks_v4"), listOf("chat", "tasks", "scheduledTasks").map(NotificationChannels::id))
        assertEquals("impo_family_v2", NotificationChannels.id("family"))
        assertEquals("only main chat", setOf("chat"), NotificationChannels.categories.filter(NotificationChannels::showsBadge).toSet())
        assertEquals(setOf("impo_chat_v3"), NotificationChannels.badged)
        assertTrue("Android keeps a channel's badge setting, so the channels whose rule changed are deleted",
            NotificationChannels.superseded.containsAll(listOf("impo_chat_v2", "impo_tasks_v2", "impo_scheduledTasks_v2", "impo_brief")))
        assertFalse(NotificationChannels.categories.map(NotificationChannels::id).any { it in NotificationChannels.superseded })
    }

    @Test fun aServerReadNeverMovesATodayPositionThisDeviceAlreadySentBack() {
        val local = ReadState(MainChatReadState("c", 2, false), TodayReadState("2026-10-21T09:00:00Z", "n", false))
        val stale = ReadState(MainChatReadState("c", 1, true), TodayReadState("2026-10-21T08:00:00Z", "b", true))
        val merged = local.merged(stale, null)
        assertEquals(local.today, merged.today)
        assertEquals("Main Chat is a session; its cursor has its own forward rule", stale.mainChat, merged.mainChat)
        assertEquals("this device's session state is ahead", local.mainChat, merged.withSessions(SessionReads(server = mapOf("c" to 2))).mainChat)
        val newer = ReadState(MainChatReadState("c", 2, true), TodayReadState("2026-10-21T09:00:00Z", "n", true))
        assertEquals("the server knows of newer content", newer, local.merged(newer, null))
        val none = ReadState()
        assertSame("no Main Chat yet", none, none.withSessions(SessionReads()))
    }

    @Test fun aTodayReadBehindTheKnownPositionKeepsTheKnownState() {
        val known = TodayReadState("2026-10-21T09:00:00Z", "n", false)
        assertEquals("a refresh answered before this device's write landed", known, known.forward(TodayReadState("2026-10-21T08:00:00Z", "b", true)))
        assertEquals("same time, earlier id", known, known.forward(TodayReadState("2026-10-21T09:00:00Z", "m", true)))
        assertEquals("no position on the server yet", known, known.forward(TodayReadState(hasUnread = true)))
        val same = TodayReadState("2026-10-21T09:00:00Z", "n", true)
        assertEquals("the same position: the server knows a newer post", same, known.forward(same))
        val ahead = TodayReadState("2026-10-21T10:00:00Z", "p", false)
        assertEquals("another device read further", ahead, known.forward(ahead))
        val first = TodayReadState("2026-10-21T08:00:00Z", "b", true)
        assertEquals("nothing known yet", first, TodayReadState().forward(first))
    }

    @Test fun aTodayReadThatDoesNotMoveChangesNothing() {
        val known = TodayReadState("2026-10-21T09:00:00Z", "n", true)
        val filtered = listOf(brief("o", "2026-10-20T07:00:00Z", date = "2026-10-20"))
        assertEquals("a list filtered to one day does not decide", known, known.reading(brief("n", "2026-10-21T09:00:00Z"), filtered))
        assertEquals(known, known.reading(filtered[0], filtered))
    }

    @Test fun aFailedTodayWriteGivesThePositionBackUnlessTheServerShowsIt() {
        val before = TodayReadState("2026-10-21T08:00:00Z", "b", true)
        val read = brief("n", "2026-10-21T09:00:00Z")
        val written = before.reading(read, listOf(read))
        assertEquals(before, written.afterFailedWrite(read, before, null))
        assertEquals("a server read behind the write", before, written.afterFailedWrite(read, before, before))
        val committed = TodayReadState("2026-10-21T09:00:00Z", "n", false)
        assertEquals("the write committed, only its answer was lost", written, written.afterFailedWrite(read, before, committed))
        assertEquals("the server is further", written, written.afterFailedWrite(read, before, TodayReadState("2026-10-21T10:00:00Z", "p")))
        val later = TodayReadState("2026-10-21T10:00:00Z", "p", false)
        assertEquals("a later read moved on", later, later.afterFailedWrite(read, before, null))
        assertTrue(committed.reaches(read)); assertFalse(before.reaches(read)); assertFalse(TodayReadState().reaches(read))
    }

    private val personal = "11111111-1111-4111-8111-111111111111"
    private val smiths = "22222222-2222-4222-8222-222222222222"

    @Test fun aReadDecodesEverySpaceAndTheBadge(): Unit = runBlocking {
        MockWebServer().use { server ->
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true)
            server.enqueue(MockResponse().setBody("""{"mainChat":{"conversationId":"c","lastReadSequence":4,"hasUnread":false},"today":{"lastReadAt":null,"lastReadBriefId":null,"hasUnread":true},
                "spaces":[{"ownerId":"$personal","chatUnread":0,"todayNew":true},{"ownerId":"$smiths","chatUnread":4,"todayNew":false}],"appBadge":4}"""))
            val read = client.readState()
            assertEquals("an older server sends no activity time", listOf(SpaceUnread(personal, 0, true), SpaceUnread(smiths, 4, false)), read.spaces)
            server.enqueue(MockResponse().setBody("""{"mainChat":{"conversationId":"c","lastReadSequence":4,"hasUnread":false},"today":{"lastReadAt":null,"lastReadBriefId":null,"hasUnread":true},
                "spaces":[{"ownerId":"$personal","chatUnread":0,"todayNew":true,"lastActivityAt":null},{"ownerId":"$smiths","chatUnread":4,"todayNew":false,"lastActivityAt":"2026-12-05T08:30:00.000Z"}]}"""))
            assertEquals(listOf(SpaceUnread(personal, 0, true), SpaceUnread(smiths, 4, false, "2026-12-05T08:30:00.000Z")), client.readState().spaces)
            assertEquals(4, read.badgeCount)
            server.enqueue(MockResponse().setBody("""{"mainChat":{"conversationId":"c","lastReadSequence":4,"hasUnread":false},"today":{"lastReadAt":null,"lastReadBriefId":null,"hasUnread":true}}"""))
            val bare = client.readState()
            assertEquals("no spaces", emptyList<SpaceUnread>(), bare.spaces)
            assertNull("no badge until the server says", bare.badgeCount)
        }
    }

    @Test fun aSpaceRowShowsItsChatCountElseADotForToday() {
        assertEquals(UnreadMark.None, SpaceUnread(smiths).mark)
        assertEquals("Today only", UnreadMark.Dot, SpaceUnread(smiths, 0, true).mark)
        assertEquals("1", (SpaceUnread(smiths, 1).mark as UnreadMark.Count).text)
        assertEquals("the count wins over the dot", "99", (SpaceUnread(smiths, 99, true).mark as UnreadMark.Count).text)
        assertEquals("99+", (SpaceUnread(smiths, 100).mark as UnreadMark.Count).text)
        assertEquals("3 unread messages", spaceUnreadLabel(SpaceUnread(smiths, 3).mark))
        assertEquals("New posts in Moments", spaceUnreadLabel(SpaceUnread(smiths, 0, true).mark))
        assertNull(spaceUnreadLabel(UnreadMark.None))
    }

    @Test fun aTodayReadsAnswerUpdatesTheOpenSpacesTodayAndTakesTheBadge() {
        val position = TodayReadState("2026-10-21T08:00:00Z", "b", true)
        val inSmiths = ReadState(today = position, spaces = listOf(SpaceUnread(personal, 2, true), SpaceUnread(smiths, 3, true)), appBadge = 5)
        val answer = TodayReadAnswer(TodayReadState("2026-10-21T09:00:00Z", "n", false), 5)
        val read = inSmiths.answering(answer, smiths)
        assertEquals(answer.today, read.today)
        assertEquals("a Today read never changes the badge", 5, read.badgeCount)
        assertEquals("only the open space's Today; its chat count stays", listOf(SpaceUnread(personal, 2, true), SpaceUnread(smiths, 3, false)), read.spaces)
        val inPersonal = ReadState(today = TodayReadState(hasUnread = true), spaces = inSmiths.spaces, appBadge = 5)
        val personalRead = inPersonal.answering(TodayReadAnswer(TodayReadState("2026-10-21T09:00:00Z", "n", false), 5), null)
        assertEquals("in Personal the first entry is the open one", listOf(SpaceUnread(personal, 2, false), SpaceUnread(smiths, 3, true)), personalRead.spaces)

        val ahead = read.answering(TodayReadAnswer(TodayReadState("2026-10-21T08:30:00Z", "m", true), 5), smiths)
        assertEquals(read.today, ahead.today)
        assertEquals(read.spaces, ahead.spaces)
        assertEquals("an answer without a badge keeps the known one", 5, inSmiths.answering(TodayReadAnswer(answer.today), smiths).badgeCount)
    }

    @Test fun thisDevicesOwnReadsMoveTheCountsAndTodayNeverMovesTheBadge() {
        val inSmiths = ReadState(MainChatReadState("c", 1, true), TodayReadState("2026-10-21T08:00:00Z", "b", true),
            listOf(SpaceUnread(personal, 2), SpaceUnread(smiths, 3, true)), 5)
        val today = inSmiths.withOpen(smiths, today = inSmiths.today.copy(lastReadAt = "2026-10-21T09:00:00Z", lastReadBriefId = "n", hasUnread = false))
        assertEquals(5, today.badgeCount)
        assertEquals(listOf(SpaceUnread(personal, 2), SpaceUnread(smiths, 3, false)), today.spaces)
        val reads = SessionReads().merged(inSmiths.copy(sessions = listOf(SessionUnread("c", smiths, null, 1, true, 3))), smiths)
        assertEquals("the menu counts are the held sessions'", listOf(SpaceUnread(personal, 0), SpaceUnread(smiths, 3, false)), today.menuSpaces(reads, smiths))
        assertEquals(3, today.badge(reads, smiths))
        val readHere = reads.reading("c", 4, remaining = 0)
        val read = today.withSessions(readHere)
        assertEquals(MainChatReadState("c", 4, false), read.mainChat)
        assertEquals("the stored spaces stay the answer's", today.spaces, read.spaces)
        assertEquals(listOf(SpaceUnread(personal, 0), SpaceUnread(smiths, 0, false)), read.menuSpaces(readHere, smiths))
        assertEquals("the badge drops with the local read", 0, read.badge(readHere, smiths))
        assertEquals("the server's last appBadge is kept only as the fallback", 5, read.badgeCount)
        assertEquals("an open space the list does not hold changes no entry", inSmiths.spaces,
            inSmiths.withOpen("33333333-3333-4333-8333-333333333333", mainChat = MainChatReadState("c", 4, false)).spaces)
    }

    @Test fun aServerReadReplacesTheSpacesAndKeepsTheTodayPositionThisDeviceIsAheadIn() {
        val local = ReadState(MainChatReadState("c", 2, false), TodayReadState("2026-10-21T09:00:00Z", "n", false),
            listOf(SpaceUnread(personal, 0), SpaceUnread(smiths, 3, true)), 3)
        val task = SessionUnread("t", smiths, "task-1", 0, true, 2)
        val newer = ReadState(MainChatReadState("c", 2, false), TodayReadState("2026-10-21T09:00:00Z", "n", false),
            listOf(SpaceUnread(personal, 0), SpaceUnread(smiths, 5, false)), 7, listOf(task))
        assertEquals("the answer's list, sessions and badge", newer, local.merged(newer, null))

        val stale = ReadState(MainChatReadState("c", 1, true), TodayReadState("2026-10-21T08:00:00Z", "b", true),
            listOf(SpaceUnread(personal, 0, true), SpaceUnread(smiths, 5, false)), 7)
        val merged = local.merged(stale, null).withSessions(SessionReads(server = mapOf("c" to 2)))
        assertEquals(local.today, merged.today)
        assertEquals(local.mainChat, merged.mainChat)
        assertEquals(listOf(SpaceUnread(personal, 0, false), SpaceUnread(smiths, 5, false)), merged.spaces)
        assertEquals(7, merged.badgeCount)
    }

    @Test fun aSwitchKeepsTheSpacesAndSessionsUntilTheNewSpacesReadAnswers() {
        val inPersonal = ReadState(MainChatReadState("c", 2, false), TodayReadState("2026-10-21T09:00:00Z", "n", true),
            listOf(SpaceUnread(personal, 0, true), SpaceUnread(smiths, 3, true)), 3)
        val listed = inPersonal.copy(sessions = listOf(SessionUnread("t", smiths, "task-1", 0, true, 2)))
        assertEquals("the sessions are the person's in every space", listed.sessions, listed.acrossSwitch().sessions)
        val switched = inPersonal.acrossSwitch()
        assertEquals("the positions were Personal's", MainChatReadState(), switched.mainChat)
        assertEquals(TodayReadState(), switched.today)
        assertEquals(inPersonal.spaces, switched.spaces)
        assertEquals("the badge never depends on which space is open", 3, switched.badgeCount)
    }

    @Test fun aSwitchShowsTheNewSpacesMarksFromTheLastAnswerUntilItsOwnReadAnswers() {
        val smithsChat = SessionUnread("sc", smiths, null, 4, true, 3)
        val smithsTask = SessionUnread("st", smiths, "task-1", 0, true, 2)
        val inPersonal = ReadState(MainChatReadState("c", 2, false), TodayReadState("2026-10-21T09:00:00Z", "n", false),
            listOf(SpaceUnread(personal, 0, false), SpaceUnread(smiths, 5, true)), 5, listOf(smithsChat, smithsTask))
        val reads = SessionReads().merged(inPersonal, null)
        val switched = inPersonal.acrossSwitch()
        assertEquals("Main Chat's count: the new space's listed Main Chat", UnreadMark.Count(3), switched.mainChatMark(reads, openOwnerId = smiths))
        assertEquals("Today's dot: the new space's todayNew", UnreadMark.Dot, switched.todayEntryMark(loaded = false, openOwnerId = smiths))
        assertEquals("owner ids compare without case", UnreadMark.Count(3), switched.mainChatMark(reads, openOwnerId = smiths.uppercase()))
        val answered = switched.copy(mainChat = MainChatReadState("sc", 7, false), today = TodayReadState("2026-10-21T09:00:00Z", "m", false))
        val now = SessionReads().merged(answered.copy(sessions = listOf(smithsTask)), smiths)
        assertEquals("the answer replaces them", UnreadMark.None, answered.mainChatMark(now, openOwnerId = smiths))
        assertEquals(UnreadMark.None, answered.todayEntryMark(loaded = true, openOwnerId = smiths))
        assertEquals("back to Personal: its entry is the first", UnreadMark.None, switched.todayEntryMark(loaded = false, openOwnerId = null))
        assertEquals("nothing listed for Personal's Main Chat", UnreadMark.None, switched.mainChatMark(reads, openOwnerId = null))
        assertEquals("no read yet at all", UnreadMark.None, ReadState().todayEntryMark(loaded = false, openOwnerId = null))
    }

    @Test fun oneReadRunsAtATimeAndAnotherJoinsIt() {
        val one = OneReadAtATime()
        val first = one.start()
        assertNotNull(first)
        assertNull("in flight: joins it", one.start())
        assertNull("however many ask", one.start())
        assertTrue("one more run after the answer", one.end(first!!))
        val second = one.start()
        assertNotNull(second)
        assertFalse("nothing asked meanwhile", one.end(second!!))
        assertFalse("an old ticket changes nothing", one.end(first))
        assertNotNull("free again", one.start())
    }
}
