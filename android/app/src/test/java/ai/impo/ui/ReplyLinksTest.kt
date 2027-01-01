package ai.impo.ui

import ai.impo.client.ConversationMessage
import ai.impo.client.ConversationState
import ai.impo.client.PendingVoiceState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReplyLinksTest {
    private fun message(id: String, role: String, status: String = "completed") = ConversationMessage(id, role, id.drop(1).toInt(), "text", status)

    @Test fun mainChatKeepsReplyLinksWhileOneShotActionsRequireTheLatestReply() {
        val history = listOf(message("m1", "user"), message("m2", "assistant"), message("m3", "user"), message("m4", "assistant"))
        val idle = ConversationState(messages = history)
        assertEquals(listOf("m2", "m4"), history.filter(::offersMainChatLinks).map { it.id })
        assertEquals(listOf("m2"), (history.dropLast(1) + history.last().copy(status = "running")).filter(::offersMainChatLinks).map { it.id })
        assertEquals("m4", oneShotMessageId(idle, emptySet()))
        assertNull(oneShotMessageId(idle, setOf("m4")))
        assertNull(oneShotMessageId(idle.copy(busy = true), emptySet()))
        assertNull(oneShotMessageId(idle.copy(sending = true), emptySet()))
        fun outbox(phase: String) = listOf(ai.impo.client.OutgoingMessage(ai.impo.client.OutgoingDelivery("s", "c1", "hi", phase = phase), null))
        assertNull(oneShotMessageId(idle.copy(outgoing = outbox("preparing")), emptySet()))
        assertNull(oneShotMessageId(idle.copy(outgoing = outbox("sending")), emptySet()))
        assertEquals("a failed message set aside keeps the action available", "m4",
            oneShotMessageId(idle.copy(hasPendingMessage = true, outgoing = outbox("failed")), emptySet()))
        assertNull(oneShotMessageId(idle.copy(pendingVoice = PendingVoiceState("c1", true)), emptySet()))
        assertNull(oneShotMessageId(idle.copy(messages = history.dropLast(1)), emptySet()))
        assertNull(oneShotMessageId(idle.copy(messages = history.dropLast(1) + message("m4", "assistant", "running")), emptySet()))
        assertNull(oneShotMessageId(idle.copy(messages = history.dropLast(1) + message("m4", "assistant", "failed")), emptySet()))
        assertNull(oneShotMessageId(ConversationState(), emptySet()))
    }
}
