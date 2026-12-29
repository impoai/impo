package ai.impo.data

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SharedInputInboxTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun keepsCaptionFilesAndDestinationAcrossReopenUnderTheReceivingAccount() {
        val root = folder.newFolder()
        val bytes = byteArrayOf(1, 2, 3)
        SharedInputInbox(root).stage(SharedInput("Please review", listOf(SharedFile("Note.txt", "text/plain", bytes)), null), "first-login")
        val first = SharedInputInbox(root).next("first-login")!!
        SharedInputInbox(root).choose(first.inboxId!!, "group-a")

        val reopened = SharedInputInbox(root)
        assertNull(reopened.next("other-login"))
        val restored = reopened.next("first-login")!!
        assertEquals(first.inboxId, restored.inboxId)
        assertEquals("group-a", restored.space)
        assertEquals("Please review", restored.text)
        assertEquals("Note.txt", restored.files.single().name)
        assertArrayEquals(bytes, restored.files.single().bytes)
        reopened.remove(restored.inboxId!!)
        assertNull(SharedInputInbox(root).next("first-login"))
    }

    @Test fun aShareReceivedWhileSignedOutBindsToTheAccountThatOpensIt() {
        val root = folder.newFolder()
        val inbox = SharedInputInbox(root)
        inbox.stage(SharedInput("Shared link", emptyList(), null), null)
        assertEquals("Shared link", inbox.next("first-login")?.text)
        assertNull(SharedInputInbox(root).next("other-login"))
    }
}
