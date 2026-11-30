package ai.impo.client

import org.junit.Assert.*
import org.junit.Test

class LateAnswersTest {
    private fun item(id: String, completed: Boolean, revision: Int) = BriefCard(style = "note", eyebrow = "", title = id, body = "", id = id, intent = "reply", completed = completed, revision = revision)
    private val note = BriefCard(style = "note", eyebrow = "", title = "Note", body = "", id = "note")
    private fun brief(id: String, vararg items: BriefCard) = Brief(id, "2026-10-21", "UTC", "post-x", "Post", "2026-10-21T09:00:00Z", "2026-10-21T09:00:00Z", "completed",
        content = BriefContent(listOf(note) + items.toList()))
    private fun items(briefs: List<Brief>) = briefs.flatMap { it.content!!.cards.filter { card -> card.intent != null } }.map { Triple(it.id, it.completed, it.revision) }

    @Test fun aLaterAnswerOfAnEarlierRequestIsDropped() {
        val order = AnswerOrder()
        val first = order.start(); val second = order.start()
        assertTrue(order.accept(second))
        assertFalse("started before the answer already applied", order.accept(first))
        assertTrue(order.accept(order.start()))
    }

    @Test fun aListReadBeforeATickNeverTakesItBack() {
        val known = listOf(brief("b", item("i", true, 2), item("j", false, 1)))
        val stale = listOf(brief("b", item("i", false, 1), item("j", true, 2)), brief("c", item("i", false, 0)))
        assertEquals("the higher revision wins per item; another post's item of the same id is its own",
            listOf(Triple("i", true, 2), Triple("j", true, 2), Triple("i", false, 0)), items(stale.keepingNewerItems(known)))
        assertEquals(stale, stale.keepingNewerItems(emptyList()))
    }

    @Test fun aSavedItemNeverLowersTheRevision() {
        val known = listOf(brief("b", item("i", true, 3)), brief("c", item("i", false, 0)))
        assertEquals(listOf(Triple("i", true, 3), Triple("i", false, 0)), items(known.applyingItem("b", BriefItemState("i", false, 2))))
        assertEquals(listOf(Triple("i", false, 4), Triple("i", false, 0)), items(known.applyingItem("b", BriefItemState("i", false, 4))))
    }

    @Test fun aStarChangesOnlyItsOwnCardOfItsOwnPost() {
        val known = listOf(brief("b", item("i", false, 0)), brief("c", item("i", false, 0)))
        val starred = known.starring("b", "i", true)
        assertEquals(listOf(listOf(false, true), listOf(false, false)), starred.map { it.content!!.cards.map { card -> card.starred } })
        assertEquals(known, starred.starring("b", "i", false))
    }

    @Test fun aPostOpenedFromANotificationStaysInAnOlderList() {
        val opened = brief("n")
        assertEquals(listOf("n", "b"), listOf(brief("b")).keeping(opened).map { it.id })
        assertEquals(listOf("b", "n"), listOf(brief("b"), brief("n")).keeping(opened).map { it.id })
        assertEquals(listOf("b"), listOf(brief("b")).keeping(null).map { it.id })
    }
}
