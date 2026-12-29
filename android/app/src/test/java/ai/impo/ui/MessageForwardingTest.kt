package ai.impo.ui

import ai.impo.client.ConversationMessage
import ai.impo.client.ConversationRow
import ai.impo.client.MessageAuthor
import org.junit.Assert.*
import org.junit.Test

class MessageForwardingTest {
    private val message = ConversationMessage("m", "user", 3, "Hello", "completed", author = MessageAuthor("Ada", self = false))
    private fun item(source: ConversationMessage) = forwardItem(ConversationRow("row", source), "Impo", "Me", null)

    @Test fun aForwardKeepsTheOtherAuthorsNameAndWaitsForVoiceText() {
        assertEquals("Ada", item(message).author)
        assertEquals("Me", item(message.copy(author = MessageAuthor("Ada", self = true))).author)
        assertTrue(item(message.copy(spoken = true)).isSelectable)
        assertFalse(item(message.copy(spoken = true, text = "")).placed)
        assertFalse(item(message.copy(sequence = 0)).isSelectable)
    }

    @Test fun changingLoginsDropsTheSelectionDraftDestinationAndSentNotice() {
        val forwarding = MessageForwarding()
        val item = item(message)
        forwarding.forward(listOf(item), "group", null)
        assertNull(forwarding.pick)
        forwarding.items = listOf(item)
        forwarding.messages = mapOf(message.id to message)
        forwarding.select(item, "scope")
        forwarding.forwardSelected("group", "login")
        assertNotNull(forwarding.pick)
        assertTrue(forwarding.selecting("scope"))
        forwarding.notice = MessageForwarding.Notice("sent", "other", "Friends", "login")
        forwarding.personalDraft.value = MessageForwarding.PersonalDraft("login", "Hello", emptyList(), 0)
        forwarding.reset()
        assertNull(forwarding.pick)
        assertNull(forwarding.notice)
        assertNull(forwarding.personalDraft.value)
        assertFalse(forwarding.selecting("scope"))
        assertTrue(forwarding.messages.isEmpty())
        assertTrue(forwarding.items.isEmpty())
    }
}
