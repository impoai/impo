package ai.impo.data

import ai.impo.client.BoostOutlook
import ai.impo.client.MyBoosts
import ai.impo.client.SpentUsage
import ai.impo.client.Usage
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class GroupUsageModelTest {
    private val reset = "2026-12-21T08:00:00.000Z"
    private val spent = SpentUsage(true, reset)
    private var at = Instant.parse("2026-12-16T09:00:00Z")
    private val model = GroupUsageModel { at }
    private val state get() = model.state.value
    private fun usage(percent: Int) = Usage(percent, reset, 1,
        BoostOutlook(true, BoostOutlook.Works(percent < 100, percent < 100), BoostOutlook.Next(true, true, percent / 2, 1.7), if (percent < 100) 0 else 1))

    @Test fun anAnswerOfAnEarlierReadNeverReplacesALaterOne() {
        model.take(usage(100), at, "a")
        model.take(usage(40), at.minusSeconds(5), "a")
        assertEquals(100, state.usageIn("a")?.percent)
        assertNull("another Group never shows it", state.usageIn("b"))
        model.take(usage(10), at, "b")
        assertNull(state.usageIn("a"))
    }

    @Test fun theLastAnswerIsFreshForFiveMinutesUnlessTheGroupChanged() {
        assertFalse(state.freshIn("a", at))
        model.take(usage(40), at, "a")
        assertTrue(state.freshIn("a", at.plusSeconds(299)))
        assertFalse(state.freshIn("a", at.plusSeconds(300)))
        assertFalse(state.freshIn("b", at))
        at = at.plusSeconds(10); model.changed()
        assertFalse(state.freshIn("a", at))
        assertEquals("the last answer stays until the next one", 40, state.usageIn("a")?.percent)
        at = at.plusSeconds(1); model.take(usage(50), at, "a")
        assertTrue(state.freshIn("a", at))
    }

    @Test fun aNoteIsDueOnceAWeekAndEndsWithTheNextQuestion() {
        model.take(usage(100), at, "a")
        assertFalse(model.asked("run-1", spent, null, "a"))
        val note = state.noteIn("a", at)!!
        assertEquals("run-1", note.submissionId)
        assertNull(state.noteIn("b", at))
        assertTrue(model.drawn(note))
        assertFalse("kept once", model.drawn(note))
        model.asked("run-2", spent, reset, "a")
        assertNull(state.noteIn("a", at))
        assertFalse(model.drawn(note))
    }

    @Test fun aNoteLeavesAtTheResetAndWhenALaterReadHasUsageLeft() {
        model.take(usage(40), at.minusSeconds(60), "a")
        assertTrue("the header is behind", model.asked("run-1", spent, null, "a"))
        val note = state.noteIn("a", at)!!
        assertNull(state.noteIn("a", Instant.parse(reset)))
        at = at.plusSeconds(1); model.take(usage(100), at, "a")
        assertEquals(note, state.noteIn("a", at))
        model.boosts(MyBoosts(2, 1), note)
        assertEquals(1, state.noteBoosts?.free)
        at = at.plusSeconds(1); model.take(usage(57), at, "a")
        assertNull(state.noteIn("a", at))
        assertNull(state.noteBoosts)
    }

    @Test fun closingOrDismissingLeavesNothing() {
        model.asked("run-1", spent, null, "a")
        model.dismiss(state.noteIn("a", at)!!)
        assertNull(state.noteIn("a", at))
        model.asked("run-2", spent, null, "a")
        model.close()
        assertEquals(GroupUsageState(), state)
    }

    @Test fun theKeptNoteBelongsToThePersonAndTheGroupNotToALogin() {
        val account = Account("user_A", "A", null, "https://api.example", false, sessionId = "sess_1", context = ActiveContext("OWNER-1", "Group"))
        val again = account.copy(sessionId = "sess_2")
        assertEquals(UsageNoteSeen.key(account.id, account.context!!.ownerId), UsageNoteSeen.key(again.id, "owner-1"))
        assertNotEquals(UsageNoteSeen.key("user_A", "owner-1"), UsageNoteSeen.key("user_a", "owner-1"))
        assertNotEquals(UsageNoteSeen.key("user_A", "owner-1"), UsageNoteSeen.key("user_A", "owner-2"))
    }
}
