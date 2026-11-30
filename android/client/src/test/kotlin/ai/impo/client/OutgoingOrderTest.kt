package ai.impo.client

import org.junit.Assert.assertEquals
import org.junit.Test

class OutgoingOrderTest {
    private fun message(id: String, role: String, sequence: Int, clientId: String? = null) =
        ConversationMessage(id, role, sequence, id, "completed", clientMessageId = clientId)
    private fun row(clientId: String, phase: String = "accepted") =
        OutgoingMessage(OutgoingDelivery("alice/main", clientId, "@impo hi", phase = phase, attempt = 1), null)
    private fun ids(rows: ConversationRows) = rows.listed.map { it.id } to rows.held.map { it.id }

    @Test fun aReplyStreamedBeforeHistoryReturnsTheMessageStaysBelowIt() {
        val rows = conversationRows(listOf(message("old", "assistant", 2), message("reply", "assistant", 3)), listOf(row("c1")), mapOf("c1" to 2))
        assertEquals(listOf("old") to listOf("reply"), ids(rows))
        assertEquals(listOf("c1"), rows.local.map { it.delivery.clientId })
    }

    @Test fun aReplyStillStreamingWhenTheMessageWasSentStaysAboveIt() {
        val rows = conversationRows(listOf(message("asked", "user", 1), message("running", "assistant", 2), message("reply", "assistant", 3)),
            listOf(row("c1", phase = "sending")), mapOf("c1" to 2))
        assertEquals(listOf("asked", "running") to listOf("reply"), ids(rows))
    }

    @Test fun historyReturningTheMessageListsEverythingWithThePersonFirstOnATie() {
        val rows = conversationRows(listOf(message("reply", "assistant", 3), message("sent", "user", 3, clientId = "c1")), listOf(row("c1")), mapOf("c1" to 2))
        assertEquals(listOf("sent", "reply") to emptyList<String>(), ids(rows))
        assertEquals(emptyList<OutgoingMessage>(), rows.local)
    }

    @Test fun aFailedOrUnanchoredRowHoldsNothing() {
        val messages = listOf(message("old", "assistant", 2), message("reply", "assistant", 3))
        assertEquals(listOf("old", "reply") to emptyList<String>(), ids(conversationRows(messages, listOf(row("c1", phase = "failed")), mapOf("c1" to 2))))
        assertEquals(listOf("old", "reply") to emptyList<String>(), ids(conversationRows(messages, listOf(row("c1")), emptyMap())))
    }
}
