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
    private fun effect(value: StoreEffect) = when (value) {
        is StoreEffect.Subscribe -> buildJsonObject { put("type", "subscribe"); put("submissionId", value.submissionId) }
        is StoreEffect.Refresh -> buildJsonObject { put("type", "refresh"); put("reason", value.reason) }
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
