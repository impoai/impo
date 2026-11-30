package ai.impo.ui

import ai.impo.client.ConversationMessage
import ai.impo.client.ConversationState
import ai.impo.client.PendingVoiceState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReplyLinksTest {
    private fun message(id: String, role: String, status: String = "completed") = ConversationMessage(id, role, id.drop(1).toInt(), "text", status)

    @Test fun onlyTheNewestCompletedReplyWithNothingRunningIsActive() {
        val history = listOf(message("m1", "user"), message("m2", "assistant"), message("m3", "user"), message("m4", "assistant"))
        val idle = ConversationState(messages = history)
        assertEquals("m4", activeReplyLinksMessageId(idle, emptySet()))
        assertNull(activeReplyLinksMessageId(idle, setOf("m4")))
        assertNull(activeReplyLinksMessageId(idle.copy(busy = true), emptySet()))
        assertNull(activeReplyLinksMessageId(idle.copy(sending = true), emptySet()))
        assertNull(activeReplyLinksMessageId(idle.copy(hasPendingMessage = true), emptySet()))
        assertNull(activeReplyLinksMessageId(idle.copy(pendingVoice = PendingVoiceState("c1", true)), emptySet()))
        assertNull(activeReplyLinksMessageId(idle.copy(messages = history.dropLast(1)), emptySet()))
        assertNull(activeReplyLinksMessageId(idle.copy(messages = history.dropLast(1) + message("m4", "assistant", "running")), emptySet()))
        assertNull(activeReplyLinksMessageId(idle.copy(messages = history.dropLast(1) + message("m4", "assistant", "failed")), emptySet()))
        assertNull(activeReplyLinksMessageId(ConversationState(), emptySet()))
    }
}
