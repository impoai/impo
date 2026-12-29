package ai.impo.client

import kotlinx.serialization.json.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Test
import java.io.File

/** contracts/message-store.md: every client runs the same cases from contracts/fixtures/message-store.json. */
class MessageStoreTest {
    private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content
    private fun JsonObject.messages(key: String) = getValue(key).jsonArray.map { ProtocolJson.decodeFromJsonElement<ConversationMessage>(it) }
    private val EXPECTATIONS = setOf("messages", "active", "working", "connection", "syncAfter", "parts", "fields", "cards", "files", "products")
    private fun effect(value: StoreEffect) = when (value) {
        is StoreEffect.Subscribe -> buildJsonObject { put("type", "subscribe"); put("submissionId", value.submissionId) }
        is StoreEffect.Refresh -> buildJsonObject { put("type", "refresh"); put("reason", value.reason) }
    }

    @Test fun taskResultsKeepTheRunTaskThroughHistory() {
        val task = java.util.UUID.randomUUID().toString()
        val run = java.util.UUID.randomUUID().toString()
        val schedule = java.util.UUID.randomUUID().toString()
        fun result(id: String, index: Int, scheduled: Boolean = false, followUp: Boolean = false) = ConversationMessage("result-$index", "assistant", index, "", "completed",
            parts = listOf(buildJsonObject {
                put("type", "data-impo-task-result")
                putJsonObject("data") {
                    put("taskId", id)
                    put("messageId", java.util.UUID.randomUUID().toString())
                    put("title", "  Report  ")
                    if (scheduled) put("scheduleId", schedule)
                    if (followUp) put("followUp", true)
                }
            }))
        val store = MessageStore()
        store.readStarted("history")
        store.pageRead("history", listOf(result(task, 1), result(run, 2, scheduled = true)), emptyList())
        assertEquals(listOf(TaskResultLink(task, "Report", false), TaskResultLink(run, "Report", true)), store.messages.map { it.taskResult })
        assertFalse(store.messages.any { it.isEmptyReply || it.text.isNotEmpty() })
        val deliveries = store.messages + result(run, 3, scheduled = true, followUp = true)
        assertEquals(1, sessionUnreadCount(deliveries, 0))
        assertEquals("result-2", unreadSeparator(deliveries, 0, false))
        assertEquals(0, sessionUnreadCount(deliveries, 2))
        assertEquals(null, unreadSeparator(deliveries, 2, false))
        val posted = TimelineRow(store.messages.last())
        for (deliveredFirst in listOf(false, true)) {
            val timeline = ChatTimeline<String>()
            if (deliveredFirst) timeline.rows(listOf(posted))
            timeline.send(TimelineSend("ask", TimelinePhase.Sent, true, "Question", sequence = 1, submissionId = "pending"))
            timeline.rows(listOf(posted))
            assertEquals(listOf("ask", "reply:ask", posted.message.id), timeline.entries.map { it.key })
            assertEquals(null, timeline.entries.last().clientId)
        }
        assertEquals(null, result(task, 3).copy(body = "unavailable").taskResult)
        assertEquals(null, result(task, 4).copy(role = "user").taskResult)
        assertEquals(null, result("../tasks", 5).taskResult)
    }

    @Test fun aFailedReplyKeepsTheCodesThatHaveTheirOwnNotice() {
        for (code in listOf("max_steps", "content_policy_violation", "rebyte_turn_failed")) {
            val store = MessageStore()
            store.streamOpened("s1")
            store.streamUpdated("s1", "2026-12-02T00:00:00Z", StreamSnapshot("reply", "Partial answer", emptyList(), "running", finished = true, error = code))
            val message = store.messages.single()
            assertEquals("failed", message.status)
            assertEquals("Partial answer", message.text)
            assertEquals(code.takeIf { it != "rebyte_turn_failed" }, message.replyError)
        }
    }

    @Test fun anEmptyFinishKeepsReplyActivityUntilHistorySuppliesTheReply() {
        val store = MessageStore()
        val timestamp = "2026-12-07T10:00:00Z"
        store.followed("run")
        store.streamOpened("run")
        assertEquals(true, store.waitingForReplyContent)
        store.streamUpdated("run", timestamp, StreamSnapshot("reply", "", emptyList(), "completed", finished = true))
        assertEquals(false, store.working)
        assertEquals(true, store.waitingForReplyContent)
        assertEquals(true, store.awaitingReplyHistory)
        store.streamEnded("run", StreamOutcome.Finished)
        store.readStarted("history")
        store.pageRead("history", listOf(ConversationMessage("reply", "assistant", 2, "I'm here.", "completed", timestamp)), emptyList())
        assertEquals("I'm here.", store.messages.single().text)
        assertEquals(false, store.waitingForReplyContent)
        assertEquals(false, store.awaitingReplyHistory)
    }

    @Test fun aVisibleStreamedReplyReplacesActivityWhileTheRunIsStillActive() {
        val store = MessageStore()
        store.followed("run")
        store.streamOpened("run")
        store.streamUpdated("run", "2026-12-07T10:00:00Z", StreamSnapshot("reply", "First words", emptyList(), "running", finished = false))
        assertEquals(true, store.working)
        assertEquals(false, store.waitingForReplyContent)
        store.streamUpdated("run", "2026-12-07T10:00:01Z", StreamSnapshot("reply", "", emptyList(), "completed", finished = true))
        assertEquals("First words", store.messages.single().text)
        assertEquals(false, store.waitingForReplyContent)
    }

    @Test fun anActiveRunThatEndsInHistoryWaitsForTheKnownReplyAndCanTimeOut() {
        val store = MessageStore()
        val active = ActiveSubmission("run", "reply", "running")
        store.readStarted("active")
        store.pageRead("active", emptyList(), listOf(active))
        store.readStarted("done")
        store.pageRead("done", emptyList(), emptyList())
        assertEquals(false, store.working)
        assertEquals(true, store.waitingForReplyContent)
        store.stopWaitingForReplyHistory()
        assertEquals(false, store.waitingForReplyContent)
    }

    @Test fun replayingTheStartDoesNotReplaceAnAlreadyVisibleHistoryReply() {
        val store = MessageStore()
        val timestamp = "2026-12-07T10:00:00Z"
        val answered = ConversationMessage("reply", "assistant", 2, "Already in history", "completed", timestamp)
        store.restored(listOf(answered))
        store.streamOpened("run")
        store.streamUpdated("run", timestamp, StreamSnapshot("reply", "", emptyList(), "running", finished = false))
        assertEquals(answered, store.messages.single())
        assertEquals(false, store.waitingForReplyContent)
    }

    @Test fun blankHistoryDoesNotEraseAReplyThatFinishedOnTheStream() {
        val store = MessageStore()
        val timestamp = "2026-12-07T10:00:00Z"
        store.followed("run")
        store.streamOpened("run")
        store.streamUpdated("run", timestamp, StreamSnapshot("reply", "In the stream", emptyList(), "completed", finished = true))
        store.streamEnded("run", StreamOutcome.Finished)
        store.readStarted("lagging")
        store.pageRead("lagging", listOf(ConversationMessage("reply", "assistant", 2, "", "completed")), emptyList())
        assertEquals("In the stream", store.messages.single().text)
        assertEquals(false, store.waitingForReplyContent)
    }

    /**
     * A stream never sends what only a read gives. A message made again from the snapshot lost its Debug trace, so
     * the trace line left the row when the stream started (round 6: the rows above moved down 44.2 dp).
     */
    @Test fun aStreamSnapshotChangesOnlyWhatAStreamSends() {
        val shown = ProtocolJson.decodeFromString<ConversationMessage>("""{"id":"reply","role":"assistant","sequence":8,"text":"Partial","status":"running",
            "createdAt":"2026-12-08T10:00:00Z","parts":[{"type":"data-impo-gadget","data":{"origin":"spoken"}}],
            "usage":{"model":"m","inputTokens":12,"outputTokens":3,"credits":1},"trace":{"turnId":"turn","submissionId":"run"},
            "author":{"name":"Desk","self":false,"kind":"gadget","pairingId":"p1"},"replyError":"max_steps","clientMessageId":"c1","sticker":"wave","addressedTo":"agent"}""")
        val written = setOf("text", "status", "parts")
        fun fields(message: ConversationMessage) = ProtocolJson.encodeToJsonElement(message).jsonObject
        for (finished in listOf(false, true)) {
            val store = MessageStore()
            store.readStarted("page")
            store.pageRead("page", listOf(shown), listOf(ActiveSubmission("run", "reply", "running")))
            store.streamOpened("run")
            store.streamUpdated("run", "2026-12-08T10:00:01Z", StreamSnapshot("reply", "Partial answer", emptyList(), if (finished) "completed" else "running", finished))
            val after = store.messages.single()
            assertEquals("Partial answer", after.text)
            assertEquals(if (finished) "completed" else "streaming", after.status)
            assertEquals("a stream leaves every other field as the read gave it", fields(shown) - written, fields(after) - written)
            assertEquals(shown.trace, after.trace)
            assertEquals(shown.usage, after.usage)
            assertEquals(GadgetOrigin.Spoken, after.gadget)
        }
        val ended = shown.copy(status = "completed")
        val store = MessageStore()
        store.restored(listOf(ended))
        store.streamOpened("run")
        store.streamUpdated("run", "2026-12-08T10:00:01Z", StreamSnapshot("reply", "Partial", emptyList(), "completed", finished = true))
        assertEquals("the end of a replayed stream takes nothing from a finished reply", ended, store.messages.single())
    }

    /**
     * Rule 5, parts: what a read gave stays while the stream replays. A call is matched by its call id, a file by
     * its file id, a product set by its selection id, or by its first product when it has none. The snapshot's copy
     * is used for one both have, and a call never goes back to an earlier state.
     */
    @Test fun aReplayKeepsEachPartAReadGaveUntilTheStreamHasIt() {
        fun part(text: String) = Json.parseToJsonElement(text)
        val file = part("""{"type":"data-instant-file","id":"f1","data":{"schemaVersion":1,"fileId":"f1","name":"a.png","mediaType":"image/png","sizeBytes":3,"createdAt":"2026-12-08T10:00:00Z"}}""")
        val products = part("""{"type":"data-impo-products","id":"sel","data":{"schemaVersion":1,"selectionId":"sel","productIds":["p1"]}}""")
        val done = part("""{"type":"dynamic-tool","toolCallId":"c1","toolName":"impo_browser","state":"output-available","input":{},"output":{"kind":"browser","browserId":"0b9f3c1e-6f0a-4c56-9b1d-3f1f2a7c9e10","title":"Example"}}""")
        val gadget = part("""{"type":"data-impo-gadget","data":{"origin":"spoken"}}""")
        fun loose(query: String) = part("""{"type":"data-impo-products","data":{"schemaVersion":1,"productIds":["p9"],"query":"$query"}}""")
        val shown = ConversationMessage("reply", "assistant", 2, "Here", "running", "2026-12-08T10:00:00Z", listOf(file, gadget, products, loose("read"), done))
        val store = MessageStore()
        store.readStarted("page")
        store.pageRead("page", listOf(shown), listOf(ActiveSubmission("run", "reply", "running")))
        store.streamOpened("run")
        fun streamed(vararg parts: JsonElement): List<JsonElement> {
            store.streamUpdated("run", "2026-12-08T10:00:01Z", StreamSnapshot("reply", "Here", parts.toList(), "running", finished = false))
            return store.messages.single().parts
        }
        assertEquals("the replay has nothing yet", listOf(file, products, loose("read"), done, gadget), streamed())
        val sentFile = part("""{"type":"data-instant-file","id":"f1","data":{"schemaVersion":1,"fileId":"f1","name":"a.png","mediaType":"image/png","sizeBytes":3}}""")
        val started = part("""{"type":"dynamic-tool","toolCallId":"c1","toolName":"impo_browser","state":"input-available","input":{}}""")
        assertEquals("the snapshot's file, the later state of the call", listOf(sentFile, done, products, loose("read"), gadget), streamed(sentFile, started))
        val other = part("""{"type":"dynamic-tool","toolCallId":"c2","toolName":"impo_browser","state":"input-available","input":{}}""")
        assertEquals("a new call in the snapshot's order, one set without an id",
            listOf(sentFile, done, other, loose("stream"), products, gadget), streamed(sentFile, done, other, loose("stream")))
        assertEquals(1, store.messages.single().files.size)
        assertEquals(1, store.messages.single().browserCards.size)
        assertEquals(GadgetOrigin.Spoken, store.messages.single().gadget)
    }

    @Test fun sharedCases() {
        val root = generateSequence(File(checkNotNull(System.getProperty("user.dir")))) { it.parentFile }
            .first { File(it, "contracts/fixtures/message-store.json").isFile }
        val cases = Json.parseToJsonElement(File(root, "contracts/fixtures/message-store.json").readText()).jsonObject.getValue("cases").jsonArray
        assertEquals(true, cases.isNotEmpty())
        for (case in cases.map { it.jsonObject }) {
            val name = case.text("name")
            val store = MessageStore()
            for ((index, value) in case.getValue("steps").jsonArray.withIndex()) {
                val step = value.jsonObject
                val at = "$name, step ${index + 1}"
                val expect = step["expect"]?.jsonObject
                if (expect != null) {
                    assertEquals("$at: an expectation this runner does not check", emptySet<String>(), expect.keys - EXPECTATIONS)
                    expect["messages"]?.let { want ->
                        val shown = store.messages.map { buildJsonObject { put("id", it.id); put("status", it.status); put("text", it.text) } }
                        assertEquals(at, want, JsonArray(shown))
                    }
                    expect["active"]?.let { assertEquals(at, it.jsonArray.map { id -> id.jsonPrimitive.content }, store.active.sorted()) }
                    expect["working"]?.let { assertEquals(at, it.jsonPrimitive.boolean, store.working) }
                    expect["connection"]?.let { assertEquals(at, (it as? JsonPrimitive)?.contentOrNull, store.connection) }
                    expect["syncAfter"]?.jsonObject?.let { assertEquals(at, it.getValue("value").jsonPrimitive.int, store.syncAfter(it.getValue("latest").jsonPrimitive.int)) }
                    expect["parts"]?.jsonObject?.forEach { (id, types) ->
                        val shown = store.messages.first { it.id == id }.parts.map { part -> part.jsonObject.getValue("type").jsonPrimitive.content }
                        assertEquals(at, types.jsonArray.map { it.jsonPrimitive.content }, shown)
                    }
                    expect["fields"]?.jsonObject?.forEach { (id, names) ->
                        val message = store.messages.first { it.id == id }
                        val shown = listOfNotNull("author".takeIf { message.author != null }, "trace".takeIf { message.trace != null }, "usage".takeIf { message.usage != null })
                        assertEquals(at, names.jsonArray.map { it.jsonPrimitive.content }, shown)
                    }
                    expect["cards"]?.jsonObject?.forEach { (id, cards) ->
                        assertEquals(at, cards.jsonArray.map { it.jsonPrimitive.content }, store.messages.first { it.id == id }.browserCards.map { it.browserId })
                    }
                    fun held(id: String, type: String, field: String) = store.messages.first { it.id == id }.parts.map { it.jsonObject }
                        .filter { it.text("type") == type }.map { (it["data"]?.jsonObject?.get(field) as? JsonPrimitive)?.contentOrNull }
                    expect["files"]?.jsonObject?.forEach { (id, names) -> assertEquals(at, names.jsonArray.map { it.jsonPrimitive.content }, held(id, "data-instant-file", "name")) }
                    expect["products"]?.jsonObject?.forEach { (id, sets) -> assertEquals(at, sets.jsonArray.map { it.jsonPrimitive.content }, held(id, "data-impo-products", "selectionId")) }
                    continue
                }
                val effects: List<StoreEffect>? = when (val event = step.text("event")) {
                    "restored" -> { store.restored(step.messages("messages")); null }
                    "readStarted" -> { store.readStarted(step.text("read")); null }
                    "pageRead" -> store.pageRead(step.text("read"), step.messages("messages"),
                        step.getValue("activeSubmissions").jsonArray.map { ProtocolJson.decodeFromJsonElement<ActiveSubmission>(it) })
                    "olderRead" -> { store.olderRead(step.text("read"), step.messages("messages")); null }
                    "readFailed" -> { store.readFailed(step.text("read")); null }
                    "accepted" -> store.accepted(step.text("submissionId"), step.text("messageId"), step.text("text"), step.text("createdAt"))
                    "followed" -> store.followed(step.text("submissionId"))
                    "streamOpened" -> { store.streamOpened(step.text("submissionId")); null }
                    "streamUpdated" -> {
                        val s = step.getValue("snapshot").jsonObject
                        store.streamUpdated(step.text("submissionId"), step.text("now"), StreamSnapshot(s.text("messageId"), s.text("text"),
                            s.getValue("parts").jsonArray, s.text("status"), s.getValue("finished").jsonPrimitive.boolean, s["error"]?.jsonPrimitive?.contentOrNull))
                        null
                    }
                    "streamEnded" -> store.streamEnded(step.text("submissionId"), StreamOutcome.valueOf(step.text("outcome").replaceFirstChar { it.uppercase() }))
                    "reconnect" -> store.reconnect()
                    else -> throw AssertionError("$at: unknown event $event")
                }
                step["effects"]?.let { assertEquals(at, it, JsonArray(effects.orEmpty().map(::effect))) }
            }
        }
    }

    /** The UI skips a row whose message instance is unchanged, so a read that returns equal messages must keep the instances. */
    @Test fun aReadKeepsTheInstanceOfAnUnchangedMessage() {
        val store = MessageStore()
        val first = ConversationMessage("m1", "user", 1, "Hi", "completed", "2026-10-28T10:00:00Z")
        val second = ConversationMessage("m2", "assistant", 2, "Hello", "completed", "2026-10-28T10:00:01Z")
        store.restored(listOf(first, second))
        store.readStarted("r")
        store.pageRead("r", listOf(first.copy(), second.copy(text = "Hello again")), emptyList())
        assertSame(first, store.messages[0])
        assertEquals("Hello again", store.messages[1].text)
    }

    /** Decoded parts are cached per message value and are not part of the wire form. */
    @Test fun decodedPartsAreNotSerialized() {
        val message = ConversationMessage("m1", "assistant", 1, "Hi", "completed")
        assertSame(message.files, message.files)
        val wire = ProtocolJson.encodeToJsonElement(ConversationMessage.serializer(), message).jsonObject
        for (key in listOf("generatedUI", "browserCards", "actions", "files", "gadget", "call")) assertFalse(key, key in wire)
    }
}
