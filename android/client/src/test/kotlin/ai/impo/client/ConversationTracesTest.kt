package ai.impo.client

import org.junit.Assert.*
import org.junit.Test

class ConversationTracesTest {
    private fun message(id: String, role: String, status: String = "completed", trace: MessageTrace? = null, author: MessageAuthor? = null) =
        ConversationMessage(id, role, 1, id, status, "2026-12-08T09:00:00Z", trace = trace, author = author)
    private fun outgoing(clientId: String, startsReply: Boolean = true) =
        OutgoingMessage(OutgoingDelivery("alice/main", clientId, "Hi", phase = "sending", attempt = 1), "2026-12-08T09:00:00Z", startsReply = startsReply)

    @Test fun theOwnMessageCarriesItsRunsTurnAndTheReplyShowsNone() {
        val reply = message("r", "assistant", trace = MessageTrace("turn_1", "run"))
        val traces = ConversationTraces(listOf(ConversationRow("u", message("u", "user"), submissionId = "run"), ConversationRow("r", reply)))
        assertEquals(TraceLine("turn_1", TraceLine.Kind.Turn), traces.own["u"])
        assertNull(traces.reply(reply))
    }

    @Test fun aRunWithoutATurnReadsAsWaitingThenNotSentOnceItsReplyEnded() {
        val own = ConversationRow("u", message("u", "user"), submissionId = "run")
        val writing = message("r", "assistant", status = "streaming", trace = MessageTrace(null, "run"))
        assertEquals(TraceLine("run", TraceLine.Kind.Awaiting), ConversationTraces(listOf(own, ConversationRow("r", writing))).own["u"])
        val failed = writing.copy(status = "failed")
        assertEquals(TraceLine("run", TraceLine.Kind.NotSent), ConversationTraces(listOf(own, ConversationRow("r", failed))).own["u"])
    }

    @Test fun aSendWithoutARunShowsItsMessageIdAndOthersMessagesShowNothing() {
        val bob = MessageAuthor("Bob", self = false, kind = "member", userId = "bob")
        val traces = ConversationTraces(listOf(
            ConversationRow("c1", message("c1", "user"), outgoing("c1")),
            ConversationRow("c2", message("c2", "user"), outgoing("c2", startsReply = false)),
            ConversationRow("b", message("b", "user", trace = MessageTrace("turn_b", "run_b"), author = bob)),
        ))
        assertEquals(mapOf("c1" to TraceLine("c1", TraceLine.Kind.MessageId)), traces.own)
    }

    @Test fun aReplyNoListedMessageStartedKeepsItsOwnLine() {
        val reply = message("r", "assistant", trace = MessageTrace(null, "run"))
        assertEquals(TraceLine("run", TraceLine.Kind.NotSent), ConversationTraces(listOf(ConversationRow("r", reply))).reply(reply))
    }
}
