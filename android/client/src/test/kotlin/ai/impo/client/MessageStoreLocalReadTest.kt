package ai.impo.client

import org.junit.Assert.assertEquals
import org.junit.Test

/** contracts/message-sync.md: the device's record of the sync feed enters the store without taking back what streams said. */
class MessageStoreLocalReadTest {
    private val timestamp = "2026-12-08T10:00:00Z"

    @Test fun anOlderRecordKeepsTheStreamsTextAndItsRun() {
        val store = MessageStore()
        store.readStarted("first")
        store.pageRead("first", listOf(ConversationMessage("ask", "user", 1, "Hello", "completed", timestamp)), listOf(ActiveSubmission("run", "reply", "running")))
        store.streamOpened("run")
        store.streamUpdated("run", timestamp, StreamSnapshot("reply", "Streamed words", emptyList(), "running", finished = false))
        store.localRead(listOf(ConversationMessage("ask", "user", 1, "Hello", "completed", timestamp),
            ConversationMessage("reply", "assistant", 2, "", "streaming", timestamp)), emptyList(), confirmsActive = true)
        assertEquals("the stream's words stay", "Streamed words", store.messages.single { it.id == "reply" }.text)
        assertEquals("the followed run is still going", listOf("run"), store.active)
    }

    @Test fun aRecordThatDoesNotConfirmRunsLeavesThemAlone() {
        val store = MessageStore()
        store.readStarted("first")
        store.pageRead("first", emptyList(), listOf(ActiveSubmission("run", "reply", "running")))
        val effects = store.localRead(listOf(ConversationMessage("reply", "assistant", 2, "Done", "completed", timestamp)),
            listOf(ActiveSubmission("later", "next-reply", "running")), confirmsActive = false)
        assertEquals(emptyList<StoreEffect>(), effects)
        assertEquals("no run starts or ends from an unconfirmed record", listOf("run"), store.active)
        assertEquals("Done", store.messages.single().text)
        assertEquals("but it names the run that writes a reply", "later", store.submissionOf("next-reply"))
    }

    @Test fun aWithdrawnRowCanComeBackButADeletedOneCannot() {
        val store = MessageStore()
        val rows = listOf(ConversationMessage("a", "user", 1, "One", "completed", timestamp), ConversationMessage("b", "assistant", 2, "Two", "completed", timestamp))
        store.localRead(rows, emptyList(), confirmsActive = false)
        store.withdrawn(setOf("a"))
        store.deleted(setOf("b"))
        assertEquals(emptyList<String>(), store.messages.map { it.id })
        store.localRead(rows, emptyList(), confirmsActive = false)
        assertEquals("only the withdrawn row returns", listOf("a"), store.messages.map { it.id })
    }

    @Test fun aConfirmedRecordEndsARunNobodyFollows() {
        val store = MessageStore()
        store.readStarted("first")
        store.pageRead("first", emptyList(), listOf(ActiveSubmission("run", "reply", "running")))
        store.localRead(listOf(ConversationMessage("reply", "assistant", 2, "Done", "completed", timestamp)), emptyList(), confirmsActive = true)
        assertEquals(emptyList<String>(), store.active)
        assertEquals("Done", store.messages.single().text)
    }
}
