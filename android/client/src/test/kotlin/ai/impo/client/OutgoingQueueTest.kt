package ai.impo.client

import java.io.File
import kotlinx.serialization.json.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OutgoingQueueTest {
    private val known = listOf("QUEUE-01-failed-does-not-block-send", "QUEUE-02-failed-stays-in-place", "QUEUE-03-one-in-flight",
        "QUEUE-04-next-after-accept", "QUEUE-05-next-after-failure", "QUEUE-06-retry-moves-to-end", "QUEUE-07-retry-waits-for-in-flight",
        "QUEUE-08-definitive-failure-has-no-retry", "QUEUE-09-dismiss-only-failed", "QUEUE-10-several-failed", "QUEUE-11-cap-refuses",
        "QUEUE-12-accepted-do-not-count", "QUEUE-13-dismiss-frees-cap", "QUEUE-14-restore", "QUEUE-15-capture-order",
        "QUEUE-16-late-acceptance-of-failed", "QUEUE-17-start-only-next")

    private fun JsonObject.only(vararg fields: String, where: String) {
        val unknown = keys - fields.toSet()
        require(unknown.isEmpty()) { "Unknown fields $unknown in $where" }
    }

    @Test fun everyPortableCase() {
        val root = generateSequence(File(checkNotNull(System.getProperty("user.dir")))) { it.parentFile }
            .first { File(it, "contracts/outgoing-queue.v1.json").isFile }
        val fixture = Json.parseToJsonElement(File(root, "contracts/outgoing-queue.v1.json").readText()).jsonObject
        fixture.only("contract", "version", "description", "events", "cases", where = "the fixture")
        assertEquals("impo-outgoing-queue/v1", fixture.getValue("contract").jsonPrimitive.content)
        assertEquals(1, fixture.getValue("version").jsonPrimitive.int)
        assertEquals(OutgoingQueue.EVENTS, fixture.getValue("events").jsonObject.keys)
        val cases = fixture.getValue("cases").jsonArray
        assertEquals(known.size, cases.size)
        for ((index, value) in cases.withIndex()) {
            val item = value.jsonObject
            val id = item.getValue("id").jsonPrimitive.content
            require(id == known[index]) { "Unknown queue case $id" }
            item.only("id", "unconfirmedLimit", "entries", "actions", "expected", where = id)
            var queue = OutgoingQueue(item.getValue("entries").jsonArray.map { raw ->
                val entry = raw.jsonObject
                entry.only("clientId", "phase", "retryable", where = id)
                OutgoingQueue.Entry(entry.getValue("clientId").jsonPrimitive.content, entry.getValue("phase").jsonPrimitive.content,
                    entry["retryable"]?.jsonPrimitive?.boolean ?: false)
            }, item["unconfirmedLimit"]?.jsonPrimitive?.int ?: UNSENT_MESSAGE_LIMIT)
            var refused: Boolean? = null
            for (raw in item.getValue("actions").jsonArray) {
                val action = raw.jsonObject
                action.only("type", "clientId", "retryable", where = id)
                val type = action.getValue("type").jsonPrimitive.content
                val client = action["clientId"]?.jsonPrimitive?.content
                queue = when (type) {
                    "capture" -> queue.capture(checkNotNull(client)).also { refused = it == null } ?: queue
                    "start" -> queue.start(checkNotNull(client))
                    "fail" -> queue.fail(checkNotNull(client), action["retryable"]?.jsonPrimitive?.boolean ?: true)
                    "accept" -> queue.accept(checkNotNull(client))
                    "retry" -> queue.retry(checkNotNull(client))
                    "dismiss" -> queue.dismiss(checkNotNull(client))
                    "restore" -> queue.restore()
                    else -> throw IllegalArgumentException("Unknown queue event $type in $id")
                }
            }
            val expected = item.getValue("expected").jsonObject
            expected.only("order", "phases", "next", "canSend", "lastCaptureRefused", where = id)
            assertEquals(id, expected.getValue("order").jsonArray.map { it.jsonPrimitive.content }, queue.entries.map { it.clientId })
            assertEquals(id, expected.getValue("phases").jsonObject.mapValues { it.value.jsonPrimitive.content }, queue.entries.associate { it.clientId to it.phase })
            assertEquals(id, expected.getValue("next").jsonPrimitive.contentOrNull, queue.next)
            assertEquals(id, expected.getValue("canSend").jsonPrimitive.boolean, queue.canSend)
            expected["lastCaptureRefused"]?.let { assertEquals(id, it.jsonPrimitive.boolean, refused) }
        }
    }

    @Test fun theProductCapIsFifty() {
        var queue = OutgoingQueue()
        repeat(UNSENT_MESSAGE_LIMIT) { queue = checkNotNull(queue.capture("m$it")).start("m$it").fail("m$it") }
        assertFalse(queue.canSend)
        assertNull("the 51st unconfirmed message is refused", queue.capture("m50"))
        assertTrue("deleting one frees a place", queue.dismiss("m0").canSend)
        assertTrue("an accepted one does not count", queue.accept("m1").canSend)
    }

    @Test(expected = IllegalArgumentException::class) fun unknownPhasesFail() {
        OutgoingQueue(listOf(OutgoingQueue.Entry("a", "queued")))
    }
}
