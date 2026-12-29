package ai.impo.client

import kotlinx.serialization.json.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * contracts/timeline.md: every client runs the cases in contracts/fixtures/timeline.json, in every order
 * their events allow.
 */
class ChatTimelineTest {
    private data class Shown(val key: String, val text: String, val open: Boolean, val phase: String?, val sequence: Int?, val server: String?, val ended: Boolean)

    private fun shown(timeline: ChatTimeline<String>) = timeline.entries.map { entry ->
        Shown(entry.key, entry.server?.text ?: entry.local ?: "", entry.open, entry.phase?.value, entry.sequence, entry.server?.id,
            entry.server?.let { it.status in TERMINAL_MESSAGE_STATUSES } ?: false)
    }

    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.int(key: String) = (get(key) as? JsonPrimitive)?.intOrNull
    private fun JsonObject.flag(key: String) = (get(key) as? JsonPrimitive)?.booleanOrNull ?: false
    private fun JsonObject.objects(key: String) = (get(key) as? JsonArray)?.map { it.jsonObject } ?: emptyList()
    private fun JsonObject.texts(key: String) = (get(key) as? JsonArray)?.map { it.jsonPrimitive.content } ?: emptyList()

    private fun apply(event: JsonObject, timeline: ChatTimeline<String>) {
        when (val name = event.text("event")) {
            "send" -> timeline.send(TimelineSend(event.text("clientId")!!, TimelinePhase.entries.first { it.value == event.text("phase") },
                event.flag("wantsReply"), event.text("local") ?: "", event.text("serverMessageId"), event.int("sequence"),
                event.text("submissionId"), event.text("replyMessageId")))
            "rows" -> timeline.rows(event.objects("rows").map { row ->
                val sequence = row.int("sequence")
                TimelineRow(ConversationMessage(row.text("id")!!, row.text("role")!!, sequence ?: 1_000_000, row.text("text") ?: "",
                    row.text("status") ?: "completed", clientMessageId = row.text("clientMessageId")), placed = sequence != null,
                    submissionId = row.text("submissionId"), quiet = row.flag("quiet"))
            })
            "runs" -> timeline.runs(event.texts("active"))
            "settle" -> timeline.settle()
            "delivered" -> timeline.delivered(event.text("clientId")!!)
            "discard" -> timeline.discard(event.text("clientId")!!)
            "remove" -> timeline.remove(event.texts("ids"))
            "reset" -> timeline.reset()
            else -> fail("unknown event $name")
        }
    }

    /** The invariants every event must keep (contracts/timeline.md, Fixture format). */
    private fun check(before: List<Shown>, after: List<Shown>, event: JsonObject, at: String) {
        val keys = after.map { it.key }
        assertEquals("$at: a key shows twice", keys.size, keys.toSet().size)
        val servers = after.mapNotNull { it.server }
        assertEquals("$at: one server message shows twice", servers.size, servers.toSet().size)
        val mayRemove = event.text("event") in setOf("discard", "remove", "reset", "settle")
        for (entry in before) if (entry.key !in keys) assertTrue("$at: ${entry.key} left the list", mayRemove)
        val retried = before.firstOrNull { it.key == event.text("clientId") && it.phase == "failed" && it.server == null && it.sequence == null }
            ?.key?.takeIf { event.text("event") == "send" && event.text("phase") == "sending" }
        if (retried != null) assertEquals("$at: a retried send is not last", retried, keys.last())
        val earlier = before.map { it.key }.filter { it != retried }
        assertEquals("$at: entries changed order", earlier.filter { it in keys }, keys.filter { it in earlier })
        val placed = after.mapNotNull { it.sequence }
        assertEquals("$at: sequences are out of order", placed.sorted(), placed)
        after.forEachIndexed { index, entry ->
            if (entry.key.startsWith("reply:")) assertTrue("$at: ${entry.key} is not under its question",
                index > 0 && after[index - 1].key == entry.key.removePrefix("reply:"))
        }
        for (entry in after) {
            val old = before.firstOrNull { it.key == entry.key } ?: continue
            if (!entry.ended) assertTrue("$at: ${entry.key} got shorter", entry.text.length >= old.text.length)
        }
    }

    /** Every order of [events] in which each one comes after the events it names. */
    private fun orders(events: List<JsonObject>): List<List<Int>> {
        val ids = events.map { it.text("id")!! }
        val needs = events.map { event -> event.texts("after").map { ids.indexOf(it).also { index -> assertTrue("unknown event $it", index >= 0) } }.toSet() }
        val result = ArrayList<List<Int>>()
        fun extend(order: List<Int>) {
            if (order.size == events.size) { result += order; return }
            for (index in events.indices) if (index !in order && order.containsAll(needs[index])) extend(order + index)
        }
        extend(emptyList())
        return result
    }

    @Test fun sharedCasesInEveryOrder() {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "contracts/fixtures/timeline.json").isFile }
        val cases = Json.parseToJsonElement(File(root, "contracts/fixtures/timeline.json").readText()).jsonObject.objects("cases")
        assertTrue(cases.isNotEmpty())
        for (case in cases) {
            val name = case.text("name")!!
            val events = case.objects("events")
            val expected = case.objects("expect")
            val all = orders(events)
            assertTrue("$name: no order satisfies the constraints", all.isNotEmpty())
            for (order in all) {
                val path = order.joinToString(" → ") { events[it].text("id")!! }
                val timeline = ChatTimeline<String>()
                for (event in case.objects("setup")) apply(event, timeline)
                for (index in order) {
                    val before = shown(timeline)
                    apply(events[index], timeline)
                    check(before, shown(timeline), events[index], "$name [$path] at ${events[index].text("id")}")
                }
                val result = shown(timeline)
                assertEquals("$name [$path]: keys", expected.map { it.text("key") }, result.map { it.key })
                for ((entry, want) in result.zip(expected)) {
                    assertEquals("$name [$path]: text of ${entry.key}", want.text("text") ?: "", entry.text)
                    assertEquals("$name [$path]: open of ${entry.key}", want.flag("open"), entry.open)
                    want.text("phase")?.let { assertEquals("$name [$path]: phase of ${entry.key}", it, entry.phase) }
                }
            }
        }
    }

    private fun user(id: String, sequence: Int, text: String, client: String? = null) =
        TimelineRow(ConversationMessage(id, "user", sequence, text, "completed", "2026-12-08T00:20:00Z", clientMessageId = client))

    private fun keys(timeline: ChatTimeline<String>) = timeline.entries.map { it.key }

    /**
     * A plain Group message. The receipt comes first, then a page that does not have the message yet, then the
     * read that has it. The row is there after every step, under one key.
     */
    @Test fun aPlainGroupMessageStaysBetweenTheReceiptAndTheRead() {
        val timeline = ChatTimeline<String>()
        timeline.rows(listOf(user("m1", 1, "Earlier")))
        timeline.send(TimelineSend("c1", TimelinePhase.Sending, false, "Hello"))
        assertEquals(listOf("m1", "c1"), keys(timeline))
        timeline.send(TimelineSend("c1", TimelinePhase.Sent, false, "Hello", serverMessageId = "m2", sequence = 2))
        assertEquals("the receipt changes no row", listOf("m1", "c1"), keys(timeline))
        timeline.delivered("c1")
        assertEquals("the saved input stays the row's content until the server copy is here", "Hello", timeline.entries.last().local)
        timeline.rows(listOf(user("m1", 1, "Earlier")))
        assertEquals("a page without the message does not remove it", listOf("m1", "c1"), keys(timeline))
        timeline.rows(emptyList())
        assertEquals("nor does an empty page", listOf("m1", "c1"), keys(timeline))
        timeline.rows(listOf(user("m1", 1, "Earlier"), user("m2", 2, "Hello", client = "c1")))
        assertEquals("the read fills the same row", listOf("m1", "c1"), keys(timeline))
        assertEquals("m2", timeline.entries.last().server?.id)
        assertEquals(2, timeline.entries.last().sequence)
        timeline.delivered("c1")
        assertNull(timeline.entries.last().local)
        assertEquals(TimelinePhase.Sent, timeline.entries.last().phase)
    }

    /** An empty Group: the list is never empty again after the tap, so the empty state cannot come back. */
    @Test fun theFirstMessageOfAnEmptyChatNeverLeaves() {
        val timeline = ChatTimeline<String>()
        timeline.send(TimelineSend("c1", TimelinePhase.Sending, false, "First"))
        timeline.send(TimelineSend("c1", TimelinePhase.Sent, false, "First", serverMessageId = "m1", sequence = 1))
        timeline.rows(emptyList())
        assertEquals(listOf("c1"), keys(timeline))
        timeline.rows(listOf(user("m1", 1, "First", client = "c1")))
        assertEquals(listOf("c1"), keys(timeline))
    }

    /** A reply is one row: Thinking, text and the end are states of the entry under the question. */
    @Test fun thinkingIsAStateOfTheReplyRow() {
        fun reply(text: String, status: String, sequence: Int? = null) =
            TimelineRow(ConversationMessage("a1", "assistant", sequence ?: 9, text, status), placed = sequence != null, submissionId = "s1")
        val timeline = ChatTimeline<String>()
        timeline.send(TimelineSend("c1", TimelinePhase.Sending, true, "Ask"))
        assertEquals("Thinking does not show before the receipt", listOf("c1"), keys(timeline))
        timeline.send(TimelineSend("c1", TimelinePhase.Sent, true, "Ask", serverMessageId = "u1", submissionId = "s1"))
        assertEquals(listOf("c1", "reply:c1"), keys(timeline))
        assertTrue("Thinking shows from the receipt", timeline.entries.last().open)
        assertFalse(timeline.entries.last().shows)
        timeline.runs(setOf("s1"))
        timeline.rows(listOf(reply("Hel", "streaming")))
        timeline.rows(listOf(reply("Hello", "streaming")))
        assertEquals(listOf("c1", "reply:c1"), keys(timeline))
        assertEquals("Hello", timeline.entries.last().server?.text)
        timeline.rows(listOf(reply("", "streaming", sequence = 2)))
        assertEquals("a saved page's empty copy does not empty the row", "Hello", timeline.entries.last().server?.text)
        assertEquals(2, timeline.entries.last().sequence)
        timeline.runs(emptySet())
        timeline.settle()
        assertFalse("after the last read nothing more will come", timeline.entries.last().open)
        assertEquals("a reply with text stays", listOf("c1", "reply:c1"), keys(timeline))
        timeline.rows(listOf(reply("Hello.", "completed", sequence = 2)))
        assertEquals("Hello.", timeline.entries.last().server?.text)
        timeline.runs(setOf("s1"))
        assertFalse("a reply that ended never opens again", timeline.entries.last().open)
    }

    /**
     * A gadget event or a Live session may get no answer, so its reply has no row before its first content.
     * Words said to the gadget expect an answer: their reply shows Thinking from the first sign.
     */
    @Test fun theAnswerToAGadgetEventHasNoRowBeforeItsFirstContent() {
        fun question(origin: String) = TimelineRow(ProtocolJson.decodeFromString<ConversationMessage>(
            """{"id":"q1","role":"user","sequence":1,"text":"Door opened","status":"completed","parts":[{"type":"data-impo-gadget","data":$origin}]}"""))
        fun reply(text: String, status: String) = TimelineRow(ConversationMessage("a1", "assistant", 2, text, status), submissionId = "s1")
        val event = """{"origin":"event","name":"door_opened","label":"Door opened"}"""
        val live = """{"origin":"live_session","startedAt":"2026-12-08T00:00:00Z","endedAt":"2026-12-08T00:05:00Z","transcript":[]}"""
        for (origin in listOf(event, live)) {
            assertTrue("the mark follows from the message", question(origin).quiet)
            fun started() = ChatTimeline<String>().apply {
                runs(setOf("s1"))
                rows(listOf(question(origin), reply("", "accepted")))
                rows(listOf(reply("", "streaming")))
            }
            val quiet = started()
            assertEquals("a run that may stay quiet draws no Thinking row", listOf("q1"), keys(quiet))
            quiet.rows(listOf(reply("", "completed")))
            quiet.runs(emptySet())
            quiet.settle()
            assertEquals("a quiet run never had a row, so nothing leaves", listOf("q1"), keys(quiet))
            val answered = started()
            answered.rows(listOf(reply("Welcome", "streaming")))
            assertEquals("the row comes with the first words", listOf("q1", "a1"), keys(answered))
            assertTrue(answered.entries.last().open)
            answered.rows(listOf(reply("Welcome home.", "completed")))
            answered.runs(emptySet())
            answered.settle()
            assertEquals(listOf("q1", "a1"), keys(answered))
            assertFalse(answered.entries.last().open)
            val failed = started()
            failed.rows(listOf(reply("", "failed")))
            assertEquals("a reply that failed has a row for its notice", listOf("q1", "a1"), keys(failed))
        }
        val spoken = question("""{"origin":"voice"}""")
        assertFalse(spoken.quiet)
        val voice = ChatTimeline<String>()
        voice.runs(setOf("s1"))
        voice.rows(listOf(spoken, reply("", "accepted")))
        assertEquals("words said to the gadget expect an answer", listOf("q1", "a1"), keys(voice))
        assertTrue(voice.entries.last().open)
    }

    /**
     * A Personal send the server rejected once. The reply slot comes with the receipt, so the failure has no row to
     * take back, and Retry and Delete touch only what their names say.
     */
    @Test fun aSendThatFailsNeverHasAReplySlot() {
        fun send(phase: TimelinePhase, run: String? = null) =
            TimelineSend("c1", phase, true, "Ask", serverMessageId = run?.let { "u1" }, submissionId = run)
        fun earlier() = ChatTimeline<String>().apply {
            rows(listOf(TimelineRow(ConversationMessage("u0", "user", 1, "Earlier", "completed")),
                TimelineRow(ConversationMessage("a0", "assistant", 2, "Earlier answer", "completed"))))
        }
        val timeline = earlier()
        for (phase in listOf(TimelinePhase.Sending, TimelinePhase.Failed, TimelinePhase.Sending, TimelinePhase.Failed, TimelinePhase.Sending)) {
            timeline.send(send(phase))
            assertEquals("${phase.value}: no row comes or leaves before the receipt", listOf("u0", "a0", "c1"), keys(timeline))
            assertEquals(phase, timeline.entries.last().phase)
        }
        timeline.runs(setOf("s1"))
        timeline.send(send(TimelinePhase.Sent, run = "s1"))
        assertEquals("the receipt adds the reply's row", listOf("u0", "a0", "c1", "reply:c1"), keys(timeline))
        assertTrue(timeline.entries.last().open)
        timeline.send(send(TimelinePhase.Failed))
        assertEquals("no later send takes the slot back", listOf("u0", "a0", "c1", "reply:c1"), keys(timeline))
        assertEquals("sent never goes back", TimelinePhase.Sent, timeline.entries[2].phase)

        val deleted = earlier()
        deleted.send(send(TimelinePhase.Sending))
        deleted.send(send(TimelinePhase.Failed))
        deleted.discard("c1")
        assertEquals("Delete removes the failed message and nothing else", listOf("u0", "a0"), keys(deleted))
    }

    /**
     * contracts/timeline.md, invariant 3: Retry is the one move. A failed send with no server copy and no sequence goes
     * to the end when it is sent again, after the sends and the messages that came while it waited.
     */
    @Test fun aRetriedFailedSendMovesToTheEndAndNothingElseMoves() {
        fun send(id: String, phase: TimelinePhase, sequence: Int? = null) = TimelineSend(id, phase, true, "Text $id", sequence = sequence)
        val timeline = ChatTimeline<String>()
        timeline.rows(listOf(user("u0", 1, "Earlier")))
        timeline.send(send("c1", TimelinePhase.Sending))
        timeline.send(send("c1", TimelinePhase.Failed))
        timeline.send(send("c2", TimelinePhase.Sending))
        timeline.rows(listOf(user("u0", 1, "Earlier"), user("u2", 2, "From someone else")))
        assertEquals(listOf("u0", "u2", "c1", "c2"), keys(timeline))

        timeline.send(send("c1", TimelinePhase.Sending))
        assertEquals("Retry moves the failed send to the end", listOf("u0", "u2", "c2", "c1"), keys(timeline))
        assertEquals(TimelinePhase.Sending, timeline.entries.last().phase)
        val moved = timeline.entries
        timeline.send(send("c1", TimelinePhase.Sending))
        assertSame("sending again moves nothing", moved, timeline.entries)

        timeline.send(send("c2", TimelinePhase.Failed))
        timeline.send(send("c2", TimelinePhase.Failed))
        assertEquals("a failure stays in place", listOf("u0", "u2", "c2", "c1"), keys(timeline))
        timeline.send(send("c3", TimelinePhase.Failed, sequence = 3))
        assertEquals(listOf("u0", "u2", "c3", "c2", "c1"), keys(timeline))
        timeline.send(send("c3", TimelinePhase.Sending, sequence = 3))
        assertEquals("a send the server placed keeps its place", listOf("u0", "u2", "c3", "c2", "c1"), keys(timeline))

        timeline.send(send("c2", TimelinePhase.Sending))
        assertEquals("each Retry moves only its own send", listOf("u0", "u2", "c3", "c1", "c2"), keys(timeline))
        timeline.send(TimelineSend("c1", TimelinePhase.Sent, false, "Text c1", serverMessageId = "u4"))
        timeline.rows(listOf(user("u0", 1, "Earlier"), user("u2", 2, "From someone else"), user("u4", 4, "Text c1", client = "c1")))
        timeline.send(TimelineSend("c1", TimelinePhase.Failed, false, "Text c1", serverMessageId = "u4"))
        timeline.send(send("c1", TimelinePhase.Sending))
        assertEquals("a send with a server copy never moves", listOf("u0", "u2", "c3", "c1", "c2"), keys(timeline))
        assertEquals(TimelinePhase.Sent, timeline.entries[3].phase)
    }

    /** The list is the same instance until an event changes a row, so a state that holds it compares cheaply. */
    @Test fun anEventThatChangesNothingKeepsTheSameList() {
        val timeline = ChatTimeline<String>()
        timeline.rows(listOf(user("m1", 1, "Earlier")))
        val before = timeline.entries
        timeline.rows(listOf(user("m1", 1, "Earlier")))
        timeline.runs(emptySet())
        timeline.settle()
        assertSame(before, timeline.entries)
        timeline.rows(listOf(user("m2", 2, "Later")))
        assertEquals(listOf("m1", "m2"), keys(timeline))
        assertEquals(listOf("m1"), before.map { it.key })
    }
}
