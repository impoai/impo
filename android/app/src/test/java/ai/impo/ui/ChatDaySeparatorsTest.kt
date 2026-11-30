package ai.impo.ui

import ai.impo.client.ConversationMessage
import ai.impo.client.OutgoingDelivery
import ai.impo.client.OutgoingMessage
import ai.impo.client.conversationRows
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.junit.Assert.*
import org.junit.Test

class ChatDaySeparatorsTest {
    private fun message(id: String, createdAt: String) = ConversationMessage(id, "user", 1, "Message $id", "completed", createdAt)
    private fun context(day: String, zone: String = "America/Los_Angeles") = ChatDayContext(LocalDate.parse(day), ZoneId.of(zone))

    @Test fun usesDeviceLocalDatesAndExplicitOffsetsAcrossTheYearBoundary() {
        val rows = listOf(
            message("old", "2024-12-31T07:59:59Z"),
            message("yesterday", "2024-12-31T23:30:00-08:00"),
            message("today", "2025-01-01T08:00:00Z"),
            message("same-day", "2025-01-02T06:00:00Z"),
        )
        assertEquals(mapOf("old" to "Dec 30, 2024", "yesterday" to "Yesterday", "today" to "Today"),
            chatDayLabels(rows, context("2025-01-01")))
        assertEquals("Today", chatDayLabels(rows.take(1), context("2024-12-31", "Asia/Tokyo"))["old"])
    }

    @Test fun aLocalRowSentTodayHasTheDayLabelItsServerRowWillHave() {
        val older = message("older", "2026-11-28T18:00:00Z")
        val sent = OutgoingMessage(OutgoingDelivery("scope", "c1", "Hi", phase = "sending"), "2026-11-29T18:00:00.000Z")
        val today = context("2026-11-29")
        val sending = conversationRows(listOf(older), listOf(sent), mapOf("c1" to 1))
        assertEquals(listOf(sent), sending.local)
        assertEquals(mapOf("older" to "Yesterday", "outgoing:c1" to "Today"), chatDayLabels(sending, today))
        val server = ConversationMessage("m2", "user", 2, "Hi", "completed", "2026-11-29T18:00:01Z", clientMessageId = "c1")
        val accepted = sent.copy(delivery = sent.delivery.copy(phase = "accepted", serverMessageId = "m2"))
        val history = conversationRows(listOf(older, server), listOf(accepted), mapOf("c1" to 1))
        assertEquals(emptyList<OutgoingMessage>(), history.local)
        assertEquals(mapOf("older" to "Yesterday", "m2" to "Today"), chatDayLabels(history, today))
        val reply = ConversationMessage("m3", "assistant", 3, "Sure", "streaming", "2026-11-29T18:00:05Z")
        assertEquals("a reply held below the local row on the same day takes no second label",
            mapOf("older" to "Yesterday", "outgoing:c1" to "Today"), chatDayLabels(conversationRows(listOf(older, reply), listOf(sent), mapOf("c1" to 1)), today))
    }

    @Test fun unknownDatesNeitherInventHeadingsNorBreakAKnownDay() {
        val missing = Json.decodeFromString<ConversationMessage>("""{"id":"missing","role":"user","sequence":2,"text":"Undated","status":"completed"}""")
        assertNull(missing.createdAt)
        val explicitNull = Json.decodeFromString<ConversationMessage>("""{"id":"null","role":"user","sequence":3,"text":"Undated","status":"completed","createdAt":null}""")
        assertNull(explicitNull.createdAt)
        val rows = listOf(message("unknown-first", "invalid"), message("first", "2026-10-16T09:00:00Z"), missing,
            explicitNull, message("bad", "2026-02-30T09:00:00Z"), message("same", "2026-10-16T10:00:00Z"),
            message("next", "2026-10-17T09:00:00Z"))
        assertEquals(mapOf("first" to "Yesterday", "next" to "Today"), chatDayLabels(rows, context("2026-10-17")))
        assertEquals(emptyMap<String, String>(), chatDayLabels(listOf(missing), context("2026-10-17")))
    }

    @Test fun keepsExistingOrderIdentityAndStreamingTimestamps() {
        val original = listOf(message("later", "2026-10-16T09:00:00Z"), message("earlier", "2026-10-15T09:00:00Z"),
            message("later-again", "2026-10-16T10:00:00Z"))
        val labels = chatDayLabels(original, context("2026-10-16"))
        assertEquals(listOf("later", "earlier", "later-again"), labels.keys.toList())
        assertEquals(listOf("Today", "Yesterday", "Today"), labels.values.toList())
        val streamed = original.map { it.copy(text = it.text + " more text", status = "running") }
        assertEquals(labels, chatDayLabels(streamed, context("2026-10-16")))
        assertEquals(original.map { it.id to it.createdAt }, streamed.map { it.id to it.createdAt })
    }

    @Test fun sameDayPrependMovesOnlyTheHeadingAndDoesNotCountAsNewMessages() {
        val rows = (11..12).map { message("m$it", "2026-10-16T10:00:00Z").copy(sequence = it) }
        val older = message("m10", "2026-10-16T09:00:00Z").copy(sequence = 10)
        val unread = UnreadMessages()
        unread.update(rows.map { it.id to it.sequence }, false, emptySet())
        assertEquals(mapOf("m11" to "Today"), chatDayLabels(rows, context("2026-10-16")))
        assertEquals(mapOf("m10" to "Today"), chatDayLabels(listOf(older) + rows, context("2026-10-16")))
        assertEquals(0, unread.update((listOf(older) + rows).map { it.id to it.sequence }, false, setOf("m11")))
    }

    @Test fun localMidnightUsesCalendarDaysAcrossBothDstTransitions() {
        val zone = ZoneId.of("America/Los_Angeles")
        assertEquals(23 * 60 * 60 * 1000L, millisUntilNextChatDay(Instant.parse("2026-03-08T08:00:00Z"), zone))
        assertEquals(25 * 60 * 60 * 1000L, millisUntilNextChatDay(Instant.parse("2026-11-01T07:00:00Z"), zone))
        assertEquals(1000L, millisUntilNextChatDay(Instant.parse("2026-03-09T06:59:59Z"), zone))
        val rows = listOf(message("before", "2026-11-01T07:30:00Z"), message("after", "2026-11-01T10:30:00Z"))
        assertEquals(mapOf("before" to "Yesterday"), chatDayLabels(rows, context("2026-11-02")))
    }

    @Test fun labelsRefreshAtMidnightOrTimezoneChangesAndStayEnglishGregorian() {
        val rows = listOf(message("message", "2026-10-16T07:30:00Z"))
        assertEquals("Today", chatDayLabels(rows, context("2026-10-16"))["message"])
        assertEquals("Yesterday", chatDayLabels(rows, context("2026-10-17"))["message"])
        assertEquals("Yesterday", chatDayLabels(rows, context("2026-10-16", "Pacific/Honolulu"))["message"])
        val previous = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("th-TH-u-ca-buddhist"))
            assertEquals("Oct 16, 2026", chatDayLabels(rows, context("2026-11-01"))["message"])
        } finally { Locale.setDefault(previous) }
    }

    @Test fun matchesAllSharedPlatformScenarios() {
        val root = generateSequence(File(checkNotNull(System.getProperty("user.dir")))) { it.parentFile }
            .first { File(it, "contracts/fixtures/chat-day-separators.json").isFile }
        val scenarios = Json.parseToJsonElement(File(root, "contracts/fixtures/chat-day-separators.json").readText()).jsonObject.getValue("scenarios").jsonArray
        for (value in scenarios) {
            val scenario = value.jsonObject
            val now = Instant.parse(scenario.getValue("now").jsonPrimitive.content)
            val zone = ZoneId.of(scenario.getValue("timeZone").jsonPrimitive.content)
            val rows = scenario.getValue("messages").jsonArray.mapIndexed { index, row ->
                val item = row.jsonObject
                ConversationMessage(item.getValue("id").jsonPrimitive.content, "user", index, "Fixture", "completed", item["createdAt"]?.jsonPrimitive?.contentOrNull)
            }
            val expected = scenario.getValue("headers").jsonArray.associate { row ->
                val item = row.jsonObject
                item.getValue("beforeMessageId").jsonPrimitive.content to item.getValue("label").jsonPrimitive.content
            }
            assertEquals(scenario.getValue("name").jsonPrimitive.content, expected, chatDayLabels(rows, ChatDayContext.current(now, zone)))
        }
    }

    @Test fun earlierPageKeepsTheFirstVisibleMessageNotTheLoadEarlierRow() {
        val old = (51..100).map { "m$it" }
        val new = (1..50).map { "m$it" } + old
        // The "Load earlier messages" row is on screen above the message being read.
        val visible = listOf<Pair<Any, Int>>("older" to -12, "m51" to 96, "m52" to 400)
        assertEquals(ChatDayScrollAnchor(51, -96), prependScrollAnchor(old, new, visible, leadingRows = 1))
        // The last page drops the row: the message keeps its offset at its new index.
        assertEquals(ChatDayScrollAnchor(50, -96), prependScrollAnchor(old, new, visible, leadingRows = 0))
        // A message partly above the viewport keeps its exact offset, minus a heading the page removed.
        assertEquals(ChatDayScrollAnchor(53, 30 - 40), prependScrollAnchor(old, new, listOf<Pair<Any, Int>>("m53" to -30, "m54" to 200), 1) { if (it == "m53") 40 else 0 })
    }

    @Test fun noAnchorWithoutAPrependOrAVisibleMessage() {
        val ids = listOf("a", "b", "c")
        assertNull(prependScrollAnchor(ids, ids, listOf<Pair<Any, Int>>("a" to 0), 1))
        assertNull(prependScrollAnchor(ids, ids + "d", listOf<Pair<Any, Int>>("a" to 0), 1))
        assertNull(prependScrollAnchor(emptyList(), ids, listOf<Pair<Any, Int>>("a" to 0), 1))
        assertNull(prependScrollAnchor(ids, listOf("z") + ids, listOf<Pair<Any, Int>>("older" to 0, "progress" to 10), 1))
    }
}
