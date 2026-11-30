package ai.impo.client

import java.io.File
import kotlinx.serialization.json.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OutgoingDeliveryTest {
    @Test fun everyPortableCase() {
        val root = generateSequence(File(checkNotNull(System.getProperty("user.dir")))) { it.parentFile }
            .first { File(it, "contracts/outgoing-delivery.v1.json").isFile }
        val fixture = Json.parseToJsonElement(File(root, "contracts/outgoing-delivery.v1.json").readText()).jsonObject
        assertEquals("agent-outgoing-delivery/v1", fixture.getValue("contract").jsonPrimitive.content)
        assertEquals(1, fixture.getValue("version").jsonPrimitive.int)
        val lifecycle = fixture.getValue("lifecycleCases").jsonArray
        val projection = fixture.getValue("projectionCases").jsonArray
        assertEquals(20, lifecycle.size); assertEquals(10, projection.size)
        val knownC = listOf("SEND-C01-preparing-visible", "SEND-C02-start-before-network", "SEND-C03-failure-retained", "SEND-C04-retry-same-intent", "SEND-C05-duplicate-retry-ignored", "SEND-C06-receipt-before-history", "SEND-C07-history-before-receipt", "SEND-C08-persistence-does-not-prove-admission", "SEND-C09-late-failure-after-receipt", "SEND-C10-old-attempt-failure-ignored", "SEND-C11-foreign-identity-ignored", "SEND-C12-same-text-is-not-correlation", "SEND-C13-assistant-is-not-user-echo", "SEND-C14-restore-unconfirmed", "SEND-C15-restore-accepted", "SEND-C16-dismiss-and-ignore-late-failure", "SEND-C17-permanent-failure-not-retried", "SEND-C18-accepted-cannot-retry", "SEND-C19-older-attempt-success-is-definitive", "SEND-C20-legacy-receipt-mapping")
        for ((index, value) in lifecycle.withIndex()) {
            val item = value.jsonObject
            val id = item.getValue("id").jsonPrimitive.content
            require(id == knownC[index]) { "Unknown lifecycle case $id" }
            var state: OutgoingDelivery? = ProtocolJson.decodeFromJsonElement(item.getValue("initial"))
            for (raw in item.getValue("events").jsonArray) {
                val event = ProtocolJson.decodeFromJsonElement<OutgoingDelivery.Event>(raw)
                require(event.type in setOf("attemptStarted", "attemptFailed", "receiptAccepted", "messageObserved", "restored", "dismissed"))
                state = state?.reduced(event)
            }
            val actual = state?.let { current -> buildJsonObject {
                put("scope", current.scope); put("clientId", current.clientId); put("text", current.text); put("phase", current.phase)
                put("attempt", current.attempt); put("receiptKey", current.receiptKey?.let(::JsonPrimitive) ?: JsonNull)
                put("serverMessageId", current.serverMessageId?.let(::JsonPrimitive) ?: JsonNull)
                put("failureCode", current.failureCode?.let(::JsonPrimitive) ?: JsonNull); put("canRetry", current.canRetry)
            } } ?: JsonNull
            assertEquals(id, item.getValue("expected"), actual)
        }
        val knownP = listOf("SEND-P01-immediate-local", "SEND-P02-failed-local", "SEND-P03-accepted-history-gap", "SEND-P04-echo-replaces-local", "SEND-P05-failed-admission-on-canonical", "SEND-P06-two-identical-messages", "SEND-P07-receipt-replaces-legacy-row", "SEND-P08-run-receipt-mapping", "SEND-P09-another-scope-not-visible", "SEND-P10-assistant-not-correlation")
        for ((index, value) in projection.withIndex()) {
            val item = value.jsonObject
            val id = item.getValue("id").jsonPrimitive.content
            require(id == knownP[index]) { "Unknown projection case $id" }
            val result = OutgoingDelivery.project(item.getValue("activeScope").jsonPrimitive.content,
                ProtocolJson.decodeFromJsonElement(item.getValue("outgoing")), ProtocolJson.decodeFromJsonElement(item.getValue("canonical")))
            val actual = buildJsonObject {
                put("localVisible", result.localVisible); put("matchedServerId", result.matchedServerId?.let(::JsonPrimitive) ?: JsonNull)
                put("visibleUserRows", result.visibleUserRows); put("attachedPhase", result.attachedPhase?.let(::JsonPrimitive) ?: JsonNull)
            }
            assertEquals(id, item.getValue("expected"), actual)
        }
    }
    @Test fun onlyAFailedRecordAddsALineUnderTheBubble() {
        val record = OutgoingDelivery("scope", "c1", "Hi")
        for ((phase, sending, line) in listOf(Triple("preparing", true, false), Triple("sending", true, false), Triple("accepted", false, false), Triple("failed", false, true))) {
            val value = record.copy(phase = phase)
            assertEquals("sending in $phase", sending, value.sending)
            assertEquals("line in $phase", line, value.showsLine)
        }
    }

    @Test fun thinkingShowsFromTheMomentAMessageIsOnItsWay() {
        val row = OutgoingMessage(OutgoingDelivery("scope", "c1", "Hi"), null)
        fun phase(value: String) = row.copy(delivery = row.delivery.copy(phase = value))
        assertTrue("preparing, before any request or run", showsReplyActivity(false, listOf(row)))
        assertTrue("sending", showsReplyActivity(false, listOf(phase("sending"))))
        assertTrue("accepted while its run works", showsReplyActivity(true, listOf(phase("accepted"))))
        assertFalse("accepted, and no run works", showsReplyActivity(false, listOf(phase("accepted"))))
        assertFalse("failed", showsReplyActivity(false, listOf(phase("failed"))))
        assertFalse("a Group member's message starts no reply", showsReplyActivity(false, listOf(row.copy(startsReply = false))))
        assertTrue("a run works without a message from this device", showsReplyActivity(true, emptyList()))
        assertFalse(showsReplyActivity(false, emptyList()))
    }

    @Test(expected = IllegalArgumentException::class) fun unknownEventsFail() {
        OutgoingDelivery("a", "b", "text").reduced(OutgoingDelivery.Event("unknown", "a", "b"))
    }
}
