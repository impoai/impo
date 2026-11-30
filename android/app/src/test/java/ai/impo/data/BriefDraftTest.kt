package ai.impo.data

import org.junit.Assert.*
import org.junit.Test

class BriefDraftTest {
    @Test fun chatDraftFillsOnlyMainChat() {
        val draft = BriefDraft("Plan my week")
        assertEquals("Plan my week", briefDraftFor(draft, "chat", null))
        assertNull(briefDraftFor(draft, "task", "task-1"))
    }
    @Test fun taskDraftWaitsForThatTaskSession() {
        val draft = BriefDraft("Draft the reply to Ana", "task-1")
        assertEquals("Draft the reply to Ana", briefDraftFor(draft, "task", "task-1"))
        assertNull(briefDraftFor(draft, "task", null))
        assertNull(briefDraftFor(draft, "task", "task-0"))
        assertNull(briefDraftFor(draft, "chat", null))
    }
    @Test fun noDraftFillsNothing() { assertNull(briefDraftFor(null, "task", "task-1")) }
}
