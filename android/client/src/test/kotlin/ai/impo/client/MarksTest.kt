package ai.impo.client

import kotlinx.serialization.json.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** contracts/read-state.md, Marks: every client runs the same cases from contracts/fixtures/read-state-marks.json. */
class MarksTest {
    private val fixture = "contracts/fixtures/read-state-marks.json"
    private fun JsonObject.int(key: String) = getValue(key).jsonPrimitive.int
    private fun JsonObject.counts(key: String) = getValue(key).jsonObject.mapValues { it.value.jsonPrimitive.int }

    @Test fun sharedCases() {
        val root = generateSequence(File(checkNotNull(System.getProperty("user.dir")))) { it.parentFile }
            .first { File(it, fixture).isFile }
        val cases = Json.parseToJsonElement(File(root, fixture).readText()).jsonObject.getValue("cases").jsonArray
        assertTrue(cases.isNotEmpty())
        for (case in cases.map { it.jsonObject }) {
            val name = case.getValue("name").jsonPrimitive.content
            val sessions = case.getValue("sessions").jsonArray.map { ProtocolJson.decodeFromJsonElement<SessionUnread>(it) }
            val spaces = case.getValue("spaces").jsonArray.map { it.jsonPrimitive.content }
            val marks = sessionMarks(sessions, spaces, case.getValue("open").jsonPrimitive.content)
            val expect = case.getValue("expect").jsonObject
            assertEquals("$name: mainChat", expect.int("mainChat"), marks.mainChat)
            assertEquals("$name: gadgets", expect.int("gadgets"), marks.gadgets)
            assertEquals("$name: conversations", expect.int("conversations"), marks.conversations)
            assertEquals("$name: otherSpaces", expect.int("otherSpaces"), marks.otherSpaces)
            assertEquals("$name: sidebar", expect.int("sidebar"), marks.sidebar)
            assertEquals("$name: total", expect.int("total"), marks.total)
            assertEquals("$name: spaces", expect.counts("spaces"), marks.spaces)
            assertEquals("$name: sessions", expect.counts("sessions"), marks.sessions)
            assertEquals("$name: the first screen's marks add up to the badge", marks.total, marks.mainChat + marks.sidebar)
            assertEquals("$name: the spaces add up to the badge", marks.total, marks.spaces.values.sum())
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
        assertEquals("before any read, the server's badge", 18, read.badge(SessionReads(), null))
        assertEquals("before any read, the server's menu counts", read.spaces, read.menuSpaces(SessionReads(), null))
        val reads = SessionReads().merged(read)
        assertTrue(reads.read)
        assertEquals("the sum of the sessions held, whatever the answer's appBadge said", 6, read.badge(reads, null))
        assertEquals(listOf(SpaceUnread(personal, 3), SpaceUnread(smiths, 3, true)), read.menuSpaces(reads, null))
        val readHere = reads.reading("c", 3, remaining = 0)
        assertEquals("a local read lowers the badge at once", 4, read.badge(readHere, null))
        assertEquals(listOf(SpaceUnread(personal, 1), SpaceUnread(smiths, 3, true)), read.menuSpaces(readHere, null))
        assertEquals("the sidebar button leads to the Conversation and the other space", 4, readHere.marks(read.spaces, null).sidebar)
        val failed = readHere.afterFailedWrite("c", 3, reads.entry("c"))
        assertEquals("a failed write gives the session back, and the counts follow", 6, read.badge(failed, null))
        assertEquals("the badge never depends on which space is open", read.badge(reads, null), read.badge(reads, smiths))
        assertEquals("in the Group, Personal's items are other spaces", 3, reads.marks(read.spaces, smiths).otherSpaces)
        assertEquals("owner ids compare without case", 3, reads.marks(read.spaces, smiths.uppercase()).mainChat)
    }
}
