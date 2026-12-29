package ai.impo.ui

import ai.impo.client.ConversationMessage
import ai.impo.client.ConversationState
import ai.impo.client.SyncGap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatHistoryStatusTest {
    private val shown = ConversationState(messages = listOf(ConversationMessage("m1", "user", 1, "Hi", "completed")))

    private fun status(conversation: ConversationState, receiving: Boolean = false, networkAvailable: Boolean? = true) =
        ChatHistoryStatus.of(ChatHistoryStatus.hasMessages(conversation), receiving, networkAvailable == false || ChatHistoryStatus.unreachable(conversation))

    @Test fun theHeaderReportsOnlyVisibleCatchUps() {
        assertEquals(ChatHistoryStatus.None, status(shown))
        assertEquals("a routine history read", ChatHistoryStatus.None, status(shown.copy(loading = true)))
        assertEquals("a visible catch-up", ChatHistoryStatus.Updating, status(shown, receiving = true, networkAvailable = null))
        assertEquals("filling a gap", ChatHistoryStatus.None, status(shown.copy(loadingOlder = true, gaps = listOf(SyncGap(0, 1)))))
        assertEquals("an older stored page", ChatHistoryStatus.None, status(shown.copy(loadingOlder = true)))
    }

    @Test fun notConnectedWinsOverUpdating() {
        assertEquals("no network", ChatHistoryStatus.NotConnected, status(shown.copy(loading = true), receiving = true, networkAvailable = false))
        assertEquals("a failed read", ChatHistoryStatus.NotConnected, status(shown.copy(connectionLost = true)))
        assertEquals("a catch-up after a failure", ChatHistoryStatus.Updating, status(shown.copy(connectionLost = true, loading = true), receiving = true))
    }

    @Test fun anEmptyChatUsesTheConnectionPillInsteadOfTheHeader() {
        val empty = ConversationState(loading = true, connectionLost = true)
        assertEquals(ChatHistoryStatus.None, status(empty, receiving = true, networkAvailable = false))
        assertTrue(ChatHistoryStatus.showsPill(hasMessages = false, statusInHeader = true, offline = true))
    }

    @Test fun aMainChatWithHistoryUsesTheHeaderWhileATaskUsesThePill() {
        assertFalse(ChatHistoryStatus.showsPill(hasMessages = true, statusInHeader = true, offline = true))
        assertTrue(ChatHistoryStatus.showsPill(hasMessages = true, statusInHeader = false, offline = true))
        assertFalse(ChatHistoryStatus.showsPill(hasMessages = false, statusInHeader = false, offline = false))
    }
}
