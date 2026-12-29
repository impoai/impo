package ai.impo.ui

import ai.impo.client.MainChatReadState
import ai.impo.client.ReadState
import ai.impo.client.SessionReads
import ai.impo.client.SessionUnread
import ai.impo.client.SpaceUnread
import ai.impo.client.TodayReadState
import ai.impo.client.UnreadMark
import ai.impo.client.acrossSwitch
import ai.impo.client.merged
import ai.impo.client.reading
import ai.impo.data.Account
import ai.impo.data.ActiveContext
import ai.impo.data.AppState
import org.junit.Assert.*
import org.junit.Test

class ReadStateEntriesTest {
    @get:org.junit.Rule val translations: org.junit.rules.TestRule = ai.impo.TestAppCatalog()
    private fun state(read: ReadState, loaded: Boolean = true) = AppState(readState = read, readStateLoaded = loaded, sessions = SessionReads().merged(read))
    @Test fun onlyMainChatContributesToUnread() {
        val read = ReadState(MainChatReadState("c", 1, true), TodayReadState(hasUnread = true), spaces = listOf(SpaceUnread("11111111-1111-4111-8111-111111111111")),
            sessions = listOf(SessionUnread("c", lastReadSeq = 1, unreadCount = 2), SessionUnread("t", taskId = "task-1", unreadCount = 4)))
        assertEquals("Main Chat's unread items", UnreadMark.Count(2), unreadEntry("chat", state(read)))
        assertEquals("Moments do not count", UnreadMark.None, unreadEntry("brief", state(read)))
        assertEquals("read on this device", UnreadMark.None, unreadEntry("chat", state(read).let { it.copy(sessions = it.sessions.reading("c", 3, remaining = 0)) }))
        assertEquals(UnreadMark.None, unreadEntry("brief", state(read.copy(today = TodayReadState()))))
        assertEquals(UnreadMark.None, unreadEntry("gadgets", state(read))); assertEquals(UnreadMark.None, unreadEntry("memories", state(read)))
        assertEquals(UnreadMark.None, unreadEntry("chat", AppState()))
        val gadget = read.copy(sessions = read.sessions + SessionUnread("g", taskId = "task-2", unreadCount = 1, place = "gadget"))
        assertEquals(UnreadMark.None, unreadEntry("gadgets", state(gadget)))
        assertEquals(0, state(gadget).marks.sidebar)
        assertEquals(2, state(gadget).badge)
    }

    @Test fun aSwitchShowsTheNewSpacesMarksFromTheLastAnswerUntilItsReadAnswers() {
        val personal = "11111111-1111-4111-8111-111111111111"; val smiths = "22222222-2222-4222-8222-222222222222"
        val inPersonal = ReadState(MainChatReadState("c", 2, false), TodayReadState("2026-10-21T09:00:00Z", "n", false),
            listOf(SpaceUnread(personal), SpaceUnread(smiths, 3, true)), 3, listOf(SessionUnread("sc", smiths, null, 4, true, 3)))
        val switched = AppState(account = Account("user_1", "Alice", "a@example.com", "https://api.impo.ai", false, "sess_1", ActiveContext(smiths, "The Smiths")),
            readState = inPersonal.acrossSwitch(), sessions = SessionReads().merged(inPersonal))
        assertEquals("not blank while the new space's read is in flight", UnreadMark.Count(3), unreadEntry("chat", switched))
        assertEquals(UnreadMark.None, unreadEntry("brief", switched))
    }
}
