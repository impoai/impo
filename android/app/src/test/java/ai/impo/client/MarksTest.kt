package ai.impo.client

import ai.impo.*

import kotlinx.serialization.json.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class MarksTest {
    @get:org.junit.Rule val translations: org.junit.rules.TestRule = ai.impo.TestAppCatalog()
    private val fixture = "contracts/fixtures/read-state-marks.json"
    private fun JsonObject.int(key: String) = getValue(key).jsonPrimitive.int
    private fun JsonObject.counts(key: String) = getValue(key).jsonObject.mapValues { it.value.jsonPrimitive.int }
    private fun JsonObject.mark(key: String): UnreadMark = getValue(key).jsonPrimitive.let { value ->
        when {
            value.isString && value.content == "none" -> UnreadMark.None
            value.isString && value.content == "dot" -> UnreadMark.Dot
            else -> UnreadMark.Count(value.int)
        }
    }

    @Test fun sharedCases() {
        val root = generateSequence(File(checkNotNull(System.getProperty("user.dir")))) { it.parentFile }
            .first { File(it, fixture).isFile }
        val cases = Json.parseToJsonElement(File(root, fixture).readText()).jsonObject.getValue("cases").jsonArray
        assertTrue(cases.isNotEmpty())
        for (case in cases.map { it.jsonObject }) {
            val name = case.getValue("name").jsonPrimitive.content
            val sessions = case.getValue("sessions").jsonArray.map { ProtocolJson.decodeFromJsonElement<SessionUnread>(it) }
            val spaces = case.getValue("spaces").jsonArray.map { it.jsonPrimitive.content }
            val todayNew = case["todayNew"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty()
            val muted = case["muted"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty()
            val marks = sessionMarks(sessions, spaces, case.getValue("open").jsonPrimitive.content, todayNew, muted)
            val expect = case.getValue("expect").jsonObject
            assertEquals("$name: mainChat", expect.int("mainChat"), marks.mainChat)
            assertEquals("$name: gadgets", expect.int("gadgets"), marks.gadgets)
            assertEquals("$name: conversations", expect.int("conversations"), marks.conversations)
            assertEquals("$name: otherSpaces", expect.int("otherSpaces"), marks.otherSpaces)
            assertEquals("$name: otherSpacesNew", expect.getValue("otherSpacesNew").jsonPrimitive.boolean, marks.otherSpacesNew)
            assertEquals("$name: sidebar", expect.int("sidebar"), marks.sidebar)
            assertEquals("$name: total", expect.int("total"), marks.total)
            assertEquals("$name: spaces", expect.counts("spaces"), marks.spaces)
            assertEquals("$name: sessions", expect.counts("sessions"), marks.sessions)
            assertEquals("$name: the first screen's marks add up to the badge and the open muted Group", marks.total + marks.mutedOpen, marks.mainChat + marks.sidebar)
            assertEquals("$name: the unmuted spaces add up to the badge", marks.total,
                marks.spaces.filterKeys { space -> muted.none { it.equals(space, ignoreCase = true) } }.values.sum())
            if (muted.none { it.equals(case.getValue("open").jsonPrimitive.content, ignoreCase = true) }) assertEquals("$name: mutedOpen", 0, marks.mutedOpen)
            assertEquals("$name: otherSpacesMark", expect.mark("otherSpacesMark"), otherSpacesMark(marks))
            assertEquals("$name: sidebarButtonMark", expect.mark("sidebarButtonMark"), sidebarButtonMark(marks, UnreadMark.None))
            val open = case.getValue("open").jsonPrimitive.content
            val rowMarked = spaces.filterNot { it.equals(open, ignoreCase = true) || muted.any { m -> m.equals(it, ignoreCase = true) } }
                .any { space -> spaceMark(marks.space(space), todayNew.any { it.equals(space, ignoreCase = true) }) != UnreadMark.None }
            val other = otherSpacesMark(marks)
            if (rowMarked) assertTrue("$name: another space's marked row marks Other spaces", other != UnreadMark.None)
            assertEquals("$name: Other spaces shows a count exactly when it has one", marks.otherSpaces > 0, other is UnreadMark.Count)
            if (other is UnreadMark.Count) assertEquals("$name: Other spaces' count", marks.otherSpaces, other.count)
            for (more in listOf(UnreadMark.None, UnreadMark.Dot)) {
                val button = sidebarButtonMark(marks, more)
                if (other != UnreadMark.None || more != UnreadMark.None || marks.sidebar > 0)
                    assertTrue("$name (More's dot ${more == UnreadMark.Dot}): what the sidebar hides marks its button", button != UnreadMark.None)
                assertEquals("$name (More's dot ${more == UnreadMark.Dot}): a count wins over a dot", marks.sidebar > 0, button is UnreadMark.Count)
                if (button is UnreadMark.Count) assertEquals("$name: the sidebar button's count", marks.sidebar, button.count)
            }
        }
    }

    @Test fun theAnswerDecodesEachSessionsPlace() {
        val read = ProtocolJson.decodeFromString<ReadState>("""{"sessions":[
            {"sessionId":"a","ownerId":"p","taskId":null,"place":"mainChat","lastReadSeq":1,"unread":true,"unreadCount":1},
            {"sessionId":"b","ownerId":"p","taskId":"t1","place":"gadget","lastReadSeq":0,"unread":true,"unreadCount":2},
            {"sessionId":"c","ownerId":"p","taskId":"t2","place":"conversation","lastReadSeq":0,"unread":true,"unreadCount":3},
            {"sessionId":"d","ownerId":"p","taskId":"t3","place":"somewhereNew","lastReadSeq":0,"unread":true,"unreadCount":1},
            {"sessionId":"e","ownerId":"p","taskId":null,"lastReadSeq":0,"unread":true,"unreadCount":1}]}""")
        assertEquals(listOf(SessionPlace.MainChat, SessionPlace.Gadget, SessionPlace.Conversation, SessionPlace.Conversation, SessionPlace.MainChat),
            read.sessions.map { it.resolvedPlace })
        assertEquals("gadget", read.sessions[1].place)
        assertNull(read.sessions[4].place)
    }

    @Test fun theDeviceHoldsTheOnlySourceOfTheBadgeAndTheMenuCounts() {
        val personal = "11111111-1111-4111-8111-111111111111"; val smiths = "22222222-2222-4222-8222-222222222222"
        val read = ReadState(MainChatReadState("c", 1, true), spaces = listOf(SpaceUnread(personal, 9), SpaceUnread(smiths, 9, true)), appBadge = 18,
            sessions = listOf(SessionUnread("c", personal, null, 1, true, 2, "mainChat"), SessionUnread("t", personal, "task-1", 0, true, 1, "conversation"),
                SessionUnread("g", smiths, null, 0, true, 3, "mainChat")))
        val listed = listOf(SpaceUnread(personal, 2), SpaceUnread(smiths, 3))
        assertEquals(5, read.badge(SessionReads(), null))
        assertEquals(listed, read.menuSpaces(SessionReads(), null))
        val reads = SessionReads().merged(read)
        assertTrue(reads.read)
        assertEquals(5, read.badge(reads, null))
        assertEquals(listed, read.menuSpaces(reads, null))
        val readHere = reads.reading("c", 3, remaining = 0)
        assertEquals(3, read.badge(readHere, null))
        assertEquals(listOf(SpaceUnread(personal, 0), SpaceUnread(smiths, 3)), read.menuSpaces(readHere, null))
        assertEquals(3, readHere.marks(read.spaces, null).sidebar)
        assertEquals(read.badge(reads, null), read.badge(reads, smiths))
        assertEquals(2, reads.marks(read.spaces, smiths).otherSpaces)
        assertEquals(3, reads.marks(read.spaces, smiths.uppercase()).mainChat)
        assertFalse(reads.marks(read.spaces, null).otherSpacesNew)
        assertEquals(UnreadMark.Count(1), reads.mark("t"))
    }

    @Test fun aDotInsideIsADotOnWhateverOpensIt() {
        val onlyNew = Marks(otherSpacesNew = true)
        assertEquals(UnreadMark.Dot, otherSpacesMark(onlyNew))
        assertEquals(UnreadMark.Dot, sidebarButtonMark(onlyNew, UnreadMark.None))
        assertEquals("New posts in other spaces", otherSpacesDescription(UnreadMark.Dot))
        assertEquals("Open sidebar, new items", sidebarButtonDescription("Open sidebar", sidebarButtonMark(onlyNew, UnreadMark.None)))
        assertEquals("More's dot reaches the sidebar button", UnreadMark.Dot, sidebarButtonMark(Marks(), UnreadMark.Dot))
        val counted = Marks(conversations = 2, otherSpaces = 3, otherSpacesNew = true)
        assertEquals("a count wins over a dot", UnreadMark.Count(5), sidebarButtonMark(counted, UnreadMark.Dot))
        assertEquals(UnreadMark.Count(3), otherSpacesMark(counted))
        assertEquals("3 unread messages in other spaces", otherSpacesDescription(otherSpacesMark(counted)))
        assertEquals("Open sidebar, 5 unread messages", sidebarButtonDescription("Open sidebar", sidebarButtonMark(counted, UnreadMark.None)))
        assertEquals(UnreadMark.None, otherSpacesMark(Marks()))
        assertEquals(UnreadMark.None, sidebarButtonMark(Marks(), UnreadMark.None))
        assertEquals("Open sidebar", sidebarButtonDescription("Open sidebar", UnreadMark.None))
    }
}
