package ai.impo.client

import org.junit.Assert.*
import org.junit.Test

class SidebarTest {
    private fun gadget(id: String, online: Boolean) = Gadget(pairingId = id, nodeId = "node-$id", name = "Gadget $id", online = online)
    private fun task(id: String, title: String, createdAt: String, updatedAt: String? = null) =
        TaskSummary(taskId = id, conversationId = "conversation-$id", title = title, status = "idle", createdAt = createdAt, updatedAt = updatedAt)

    @Test fun tasksAreOneOpenListOfPlainTitles() {
        val bound = gadget("a", true).copy(conversation = GadgetConversation("gadget-task"))
        val tasks = listOf(task("old", "Plan the trip", "2026-11-01T00:00:00Z"), task("gadget-task", "Desk lamp", "2026-11-30T00:00:00Z"),
            task("new", "FDE  notes\nfor Monday ", "2026-11-02T00:00:00Z", updatedAt = "2026-12-01T00:00:00Z"))
        val rows = SidebarTasks.rows(tasks, listOf(bound))
        assertEquals("the latest change first, without the gadget's own conversation", listOf("new", "old"), rows.map { it.taskId })
        assertEquals("FDE notes for Monday", SidebarTasks.title(rows.first()))
        assertSame("a blank search keeps every row", rows, SidebarTasks.matching(rows, "  "))
        assertEquals(listOf("old"), SidebarTasks.matching(rows, "TRIP").map { it.taskId })
        assertTrue(SidebarTasks.matching(rows, "no-such-task").isEmpty())
    }
}
