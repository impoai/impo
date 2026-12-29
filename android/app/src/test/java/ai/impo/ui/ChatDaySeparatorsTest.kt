package ai.impo.ui

import ai.impo.client.ChatTimeline
import ai.impo.client.ConversationMessage
import ai.impo.client.OutgoingDelivery
import ai.impo.client.OutgoingMessage
import ai.impo.client.TimelineRow
import ai.impo.client.localConversationMessage
import ai.impo.client.conversationRows
import ai.impo.client.timelineSend
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.junit.Assert.*
import org.junit.Test

class ChatDaySeparatorsTest {
    @get:org.junit.Rule val translations: org.junit.rules.TestRule = ai.impo.TestAppCatalog()
    private fun message(id: String, createdAt: String) = ConversationMessage(id, "user", 1, "Message $id", "completed", createdAt)
    private fun context(day: String, zone: String = "America/Los_Angeles", hour24: Boolean = true) = ChatTimeContext(LocalDate.parse(day), ZoneId.of(zone), hour24)
    private fun labels(messages: List<ConversationMessage>, context: ChatTimeContext) = chatTimeLabels(messages.map { it.id to it.createdAt }, context)

    @Test fun usesDeviceLocalDatesAndExplicitOffsetsAcrossTheYearBoundary() {
        val rows = listOf(
            message("old", "2024-12-31T07:59:59Z"),
            message("yesterday", "2024-12-31T23:30:00-08:00"),
            message("today", "2025-01-01T08:00:00Z"),
            message("same-day", "2025-01-02T06:00:00Z"),
        )
        assertEquals(mapOf("old" to "Monday 23:59", "yesterday" to "Yesterday 23:30", "today" to "00:00", "same-day" to "22:00"),
            labels(rows, context("2025-01-01")))
        assertEquals("16:59", labels(rows.take(1), context("2024-12-31", "Asia/Tokyo"))["old"])
    }

    @Test fun aLabelFollowsFiveMinutesFromTheLastLabelOrAnotherLocalDay() {
        val rows = listOf(
            message("first", "2026-10-16T17:00:00Z"),
            message("soon", "2026-10-16T17:04:59.999Z"),
            message("older", "2026-10-16T16:00:00Z"),
            message("five", "2026-10-16T17:05:00Z"),
            message("near-midnight", "2026-10-17T06:59:00Z"),
            message("next-day", "2026-10-17T07:01:00Z"),
            message("tomorrow", "2026-10-18T07:01:00Z"),
        )
        assertEquals(listOf("first" to "10:00", "five" to "10:05", "near-midnight" to "23:59", "next-day" to "00:01", "tomorrow" to "00:01"),
            labels(rows, context("2026-10-16")).toList())
    }

    @Test fun twelveHourClockAppliesToEveryLabelForm() {
        val rows = listOf(
            message("earlier-year", "2025-10-22T23:10:00Z"),
            message("this-year", "2026-10-22T23:10:00Z"),
            message("seven-days", "2026-11-23T01:00:00Z"),
            message("six-days", "2026-11-24T01:00:00Z"),
            message("yesterday", "2026-11-29T15:58:00Z"),
            message("midnight", "2026-11-29T16:01:00Z"),
            message("noon", "2026-11-30T04:00:00Z"),
            message("evening", "2026-11-30T12:14:00Z"),
        )
        assertEquals(listOf("10/23/2025 7:10 AM", "10/23 7:10 AM", "11/23 9:00 AM", "Tuesday 9:00 AM", "Yesterday 11:58 PM", "12:01 AM", "12:00 PM", "8:14 PM"),
            labels(rows, context("2026-11-30", "Asia/Shanghai", hour24 = false)).values.toList())
    }

    @Test fun aRowKeepsTheTimeLabelOfItsTapWhenTheServerCopyAndTheReplyCome() {
        val older = message("older", "2026-11-28T18:00:00Z")
        val sent = OutgoingMessage(OutgoingDelivery("scope", "c1", "Hi", phase = "sending"), "2026-11-29T18:00:00.000Z")
        val today = context("2026-11-29")
        val labels = mapOf("older" to "Yesterday 10:00", "c1" to "10:00")
        val timeline = ChatTimeline<OutgoingMessage>()
        timeline.rows(listOf(TimelineRow(older)))
        timeline.send(sent.timelineSend(emptyList()))
        val sending = conversationRows(timeline.entries)
        assertEquals(sent, sending.last().outgoing)
        assertEquals(labels, chatTimeLabels(chatTimeRows(sending), today))
        val accepted = sent.copy(delivery = sent.delivery.copy(phase = "accepted", serverMessageId = "m2", receiptKey = "run"))
        timeline.runs(listOf("run"))
        timeline.send(accepted.timelineSend(listOf("run")))
        assertEquals(listOf("older", "c1", "reply:c1"), chatTimeRows(conversationRows(timeline.entries)).map { it.first })
        assertEquals("the reply row made at the receipt takes no second label", labels, chatTimeLabels(chatTimeRows(conversationRows(timeline.entries)), today))
        val server = ConversationMessage("m2", "user", 2, "Hi", "completed", "2026-11-30T08:00:01Z", clientMessageId = "c1")
        val reply = ConversationMessage("m3", "assistant", 3, "Sure", "streaming", "2026-11-30T08:00:05Z")
        timeline.rows(listOf(TimelineRow(server), TimelineRow(reply, submissionId = "run")))
        val history = conversationRows(timeline.entries)
        assertEquals(listOf("older", "c1", "reply:c1"), history.map { it.key })
        assertEquals("m2", history[1].message.id)
        assertEquals("m3", history[2].message.id)
        assertEquals("the server copies change no label: a row keeps the time it was first shown with", labels, chatTimeLabels(chatTimeRows(history), today))
    }

    @Test fun aSentMessageKeepsOneRowKeyFromSendingToTheServerRow() {
        val older = message("older", "2026-11-28T18:00:00Z")
        val sent = OutgoingMessage(OutgoingDelivery("scope", "c1", "Hi", phase = "sending"), "2026-11-29T18:00:00.000Z")
        val timeline = ChatTimeline<OutgoingMessage>()
        timeline.rows(listOf(TimelineRow(older)))
        timeline.send(sent.timelineSend(emptyList()))
        val sending = ChatRowKeys(conversationRows(timeline.entries))
        val server = ConversationMessage("m2", "user", 2, "Hi", "completed", "2026-11-29T18:00:01Z", clientMessageId = "c1")
        val reply = ConversationMessage("m3", "assistant", 3, "Sure", "completed", "2026-11-29T18:00:05Z")
        timeline.rows(listOf(TimelineRow(server), TimelineRow(reply)))
        timeline.delivered("c1")
        val confirmed = ChatRowKeys(conversationRows(timeline.entries))
        assertEquals(listOf("older", "c1"), sending.keys)
        assertEquals(listOf("older", "c1", "m3"), confirmed.keys)
        assertEquals("m2", confirmed.messageId("c1"))
        assertEquals("c1", confirmed.key("m2"))
        assertEquals(sending.key(localConversationMessage(sent).id), confirmed.key(server.id))
        assertEquals("a message this view never sent has its server id", "m3", confirmed.key("m3"))
        timeline.rows(listOf(TimelineRow(server.copy(id = "m4", sequence = 4))))
        assertEquals("a repeated client id never repeats a key", listOf("older", "c1", "m3", "m4"), ChatRowKeys(conversationRows(timeline.entries)).keys)
    }

    @Test fun unknownTimesNeitherInventLabelsNorResetTheLastLabel() {
        val missing = Json.decodeFromString<ConversationMessage>("""{"id":"missing","role":"user","sequence":2,"text":"Undated","status":"completed"}""")
        assertNull(missing.createdAt)
        val explicitNull = Json.decodeFromString<ConversationMessage>("""{"id":"null","role":"user","sequence":3,"text":"Undated","status":"completed","createdAt":null}""")
        assertNull(explicitNull.createdAt)
        val rows = listOf(message("unknown-first", "invalid"), message("first", "2026-10-16T09:00:00Z"), missing,
            explicitNull, message("bad", "2026-02-30T09:00:00Z"), message("soon", "2026-10-16T09:04:00Z"),
            message("next", "2026-10-17T09:00:00Z"))
        assertEquals(mapOf("first" to "Yesterday 02:00", "next" to "02:00"), labels(rows, context("2026-10-17")))
        assertEquals(emptyMap<String, String>(), labels(listOf(missing), context("2026-10-17")))
    }

    @Test fun keepsExistingOrderIdentityAndStreamingTimestamps() {
        val original = listOf(message("later", "2026-10-16T09:00:00Z"), message("earlier", "2026-10-15T09:00:00Z"),
            message("later-again", "2026-10-16T10:00:00Z"))
        val shown = labels(original, context("2026-10-16"))
        assertEquals(listOf("later", "earlier", "later-again"), shown.keys.toList())
        assertEquals(listOf("02:00", "Yesterday 02:00", "03:00"), shown.values.toList())
        val streamed = original.map { it.copy(text = it.text + " more text", status = "running") }
        assertEquals(shown, labels(streamed, context("2026-10-16")))
        assertEquals(original.map { it.id to it.createdAt }, streamed.map { it.id to it.createdAt })
    }

    @Test fun anEarlierPageWithinFiveMinutesMovesOnlyTheLabelAndDoesNotCountAsNewMessages() {
        val rows = (11..12).map { message("m$it", "2026-10-16T10:00:00Z").copy(sequence = it) }
        val older = message("m10", "2026-10-16T09:58:00Z").copy(sequence = 10)
        val unread = UnreadMessages()
        unread.update(rows.map { it.id to it.sequence }, false, emptySet())
        assertEquals(mapOf("m11" to "03:00"), labels(rows, context("2026-10-16")))
        assertEquals(mapOf("m10" to "02:58"), labels(listOf(older) + rows, context("2026-10-16")))
        assertEquals(0, unread.update((listOf(older) + rows).map { it.id to it.sequence }, false, setOf("m11")))
    }

    @Test fun aPreservedViewportKeepsTheNewestVisibleRowWhenTheListChanges() {
        val viewport = ChatViewport().apply { keys = listOf(ChatBottomKey, "reply:c1", "c1", "older") }
        val visible = listOf<Pair<Any, Int>>(ChatBottomKey to 0, "reply:c1" to 8, "c1" to 48, "older" to 110)
        assertNull(viewport.preserveOnChange(viewport.keys, visible))
        assertEquals("a reply row is a row like any other", ChatDayScrollAnchor(2, -8),
            viewport.preserveOnChange(listOf(ChatBottomKey, "c2", "reply:c1", "c1", "older"), visible))
        assertEquals("a row that is not in the new list is skipped", ChatDayScrollAnchor(1, -48),
            viewport.preserveOnChange(listOf(ChatBottomKey, "c1", "older"), visible))
    }

    @Test fun earlierPagesLoadNearThePhysicalTopOfTheReversedList() {
        assertFalse(nearConversationStart(20, 4))
        assertFalse(nearConversationStart(20, 15))
        assertTrue(nearConversationStart(20, 16))
        assertTrue(nearConversationStart(20, 19))
        assertFalse(nearConversationStart(20, null))
    }

    @Test fun localMidnightUsesCalendarDaysAndRealInstantsAcrossBothDstTransitions() {
        val zone = ZoneId.of("America/Los_Angeles")
        assertEquals(23 * 60 * 60 * 1000L, millisUntilNextChatDay(Instant.parse("2026-03-08T08:00:00Z"), zone))
        assertEquals(25 * 60 * 60 * 1000L, millisUntilNextChatDay(Instant.parse("2026-11-01T07:00:00Z"), zone))
        assertEquals(1000L, millisUntilNextChatDay(Instant.parse("2026-03-09T06:59:59Z"), zone))
        val rows = listOf(message("first-hour", "2026-11-01T08:58:00Z"), message("repeated-hour", "2026-11-01T09:01:00Z"),
            message("five-minutes", "2026-11-01T09:03:00Z"), message("an-hour-on", "2026-11-01T10:03:00Z"))
        assertEquals(mapOf("first-hour" to "Yesterday 01:58", "five-minutes" to "Yesterday 01:03", "an-hour-on" to "Yesterday 02:03"),
            labels(rows, context("2026-11-02")))
    }

    @Test fun labelsRefreshAtMidnightTimezoneOrClockChangesAndStayEnglishGregorian() {
        val rows = listOf(message("message", "2026-10-16T07:30:00Z"))
        assertEquals("00:30", labels(rows, context("2026-10-16"))["message"])
        assertEquals("Yesterday 00:30", labels(rows, context("2026-10-17"))["message"])
        assertEquals("Yesterday 21:30", labels(rows, context("2026-10-16", "Pacific/Honolulu"))["message"])
        assertEquals("12:30 AM", labels(rows, context("2026-10-16", hour24 = false))["message"])
        assertEquals(ChatTimeContext(LocalDate.parse("2026-10-15"), ZoneId.of("Pacific/Honolulu"), false),
            ChatTimeContext.current(Instant.parse("2026-10-16T07:30:00Z"), ZoneId.of("Pacific/Honolulu"), hour24 = false))
        val previous = Locale.getDefault()
        try {
            for (tag in listOf("th-TH-u-ca-buddhist", "ar-EG-u-nu-arab")) {
                Locale.setDefault(Locale.forLanguageTag(tag))
                assertEquals(tag, "Friday 00:30", labels(rows, context("2026-10-20"))["message"])
                assertEquals(tag, "10/16 00:30", labels(rows, context("2026-11-01"))["message"])
                assertEquals(tag, "10/16/2026 12:30 AM", labels(rows, context("2027-01-01", hour24 = false))["message"])
            }
        } finally { Locale.setDefault(previous) }
    }

    @Test fun matchesAllSharedPlatformScenarios() {
        val root = generateSequence(File(checkNotNull(System.getProperty("user.dir")))) { it.parentFile }
            .first { File(it, "contracts/fixtures/chat-day-separators.json").isFile }
        val fixture = Json.parseToJsonElement(File(root, "contracts/fixtures/chat-day-separators.json").readText()).jsonObject
        assertEquals(2, fixture.getValue("schemaVersion").jsonPrimitive.int)
        val scenarios = fixture.getValue("scenarios").jsonArray
        assertTrue(scenarios.isNotEmpty())
        for (value in scenarios) {
            val scenario = value.jsonObject
            val name = scenario.getValue("name").jsonPrimitive.content
            val hourCycle = scenario.getValue("hourCycle").jsonPrimitive.content
            assertTrue("$name: $hourCycle", hourCycle == "h23" || hourCycle == "h12")
            val context = ChatTimeContext.current(Instant.parse(scenario.getValue("now").jsonPrimitive.content),
                ZoneId.of(scenario.getValue("timeZone").jsonPrimitive.content), hour24 = hourCycle == "h23")
            val rows = scenario.getValue("messages").jsonArray.map { row ->
                val item = row.jsonObject
                item.getValue("id").jsonPrimitive.content to item["createdAt"]?.jsonPrimitive?.contentOrNull
            }
            val expected = scenario.getValue("labels").jsonArray.map { row ->
                val item = row.jsonObject
                item.getValue("beforeMessageId").jsonPrimitive.content to item.getValue("label").jsonPrimitive.content
            }
            assertEquals(name, expected, chatTimeLabels(rows, context).toList())
        }
    }

    @Test fun anEarlierPageLeavesReverseIndicesOfExistingMessagesInPlace() {
        val old = (51..100).map { "m$it" }
        val previous = chatListKeys(old, older = true, opening = false, header = false)
        val updated = chatListKeys((1..50).map { "m$it" } + old, older = false, opening = false, header = true)
        assertEquals(previous.dropLast(1), updated.take(previous.size - 1))
        assertEquals(updated.indexOf("m51"), previous.indexOf("m51"))
        assertEquals("header", updated.last())
    }

    @Test fun gapRowsSitInTheListKeysWhereTheListDrawsThem() {
        val gaps = ai.impo.client.gapRows(listOf(ai.impo.client.SyncGap(0, 10), ai.impo.client.SyncGap(11, 30)), listOf(10, 11, 30, 31))
        val keys = chatListKeys(listOf("m10", "m11", "m30", "m31"), older = false, opening = false, header = false, gaps = gaps)
        assertEquals(listOf(ChatBottomKey, "m31", "m30", "gap.30", "m11", "m10", "gap.10"), keys)
        assertEquals("with no rows every gap is drawn once", listOf(ChatBottomKey, "gap.10"),
            chatListKeys(emptyList(), older = false, opening = false, header = false, gaps = ai.impo.client.gapRows(listOf(ai.impo.client.SyncGap(0, 10)), emptyList())))
    }

    @Test fun aReplyIsOneListItemFromTheReceiptToItsLastWord() {
        val asked = OutgoingMessage(OutgoingDelivery("scope", "c1", "Hi", phase = "accepted", receiptKey = "run", serverMessageId = "m2"), "2026-11-29T18:00:00.000Z")
        val timeline = ChatTimeline<OutgoingMessage>()
        timeline.rows(listOf(TimelineRow(message("old", "2026-11-28T18:00:00Z"))))
        timeline.runs(listOf("run"))
        timeline.send(asked.timelineSend(listOf("run")))
        fun keys() = chatListKeys(ChatRowKeys(conversationRows(timeline.entries)).keys, older = false, opening = false, header = false)
        val waiting = keys()
        assertEquals("Thinking is the reply's own item, the newest above the bottom anchor", listOf(ChatBottomKey, "reply:c1", "c1", "old"), waiting)
        timeline.rows(listOf(TimelineRow(ConversationMessage("m3", "assistant", 3, "Sure", "streaming", "2026-11-29T18:00:05Z"), submissionId = "run")))
        assertEquals("the first words fill the item Thinking stood in", waiting, keys())
        timeline.rows(listOf(TimelineRow(ConversationMessage("m3", "assistant", 3, "Sure.", "completed", "2026-11-29T18:00:05Z"))))
        timeline.runs(emptyList())
        timeline.settle()
        assertEquals("the end of the reply changes no item", waiting, keys())
    }

    @Test fun aReplyRowHasOneFooterPlace() {
        assertEquals("the activity line while the reply is the newest open one", ReplyFooter.Activity, replyFooter(open = true, status = "streaming", hasText = false))
        assertEquals(ReplyFooter.Activity, replyFooter(open = true, status = "streaming", hasText = true))
        assertEquals("the action row when it completed with text", ReplyFooter.Actions, replyFooter(open = false, status = "completed", hasText = true))
        assertEquals("the ending notice when it failed or stopped", ReplyFooter.Ended, replyFooter(open = false, status = "failed", hasText = false))
        assertEquals(ReplyFooter.Ended, replyFooter(open = false, status = "cancelled", hasText = true))
        assertEquals("an older open reply keeps the place empty", ReplyFooter.Reserved, replyFooter(open = false, status = "streaming", hasText = true))
        assertEquals("a completed reply with only a card or a file has no actions", ReplyFooter.Reserved, replyFooter(open = false, status = "completed", hasText = false))
        assertEquals("a body the server could not read shows its notice", ReplyFooter.Ended, replyFooter(open = false, status = "completed", hasText = false, unavailable = true))
    }
}
