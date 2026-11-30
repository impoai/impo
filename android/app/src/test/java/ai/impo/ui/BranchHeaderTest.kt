package ai.impo.ui

import ai.impo.client.ConversationBranch
import org.junit.Assert.assertEquals
import org.junit.Test

class BranchHeaderTest {
    @Test fun summarizingShowsTheSpinnerLine() {
        assertEquals(BranchHeaderBody.Summarizing, branchHeaderBody(ConversationBranch("m", "summarizing", null, "Here is")))
    }

    @Test fun readyShowsTheSummary() {
        assertEquals(BranchHeaderBody.Text("About Kyoto."), branchHeaderBody(ConversationBranch("m", "ready", "About Kyoto.", "Here is")))
    }

    @Test fun failedOrMissingSummaryShowsTheExcerpt() {
        assertEquals(BranchHeaderBody.Text("Here is"), branchHeaderBody(ConversationBranch("m", "failed", null, "Here is")))
        assertEquals(BranchHeaderBody.Text("Here is"), branchHeaderBody(ConversationBranch("m", "ready", " ", "Here is")))
    }
}
