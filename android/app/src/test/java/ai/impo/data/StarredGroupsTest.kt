package ai.impo.data

import ai.impo.client.ShareSpace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StarredGroupsTest {
    private val spaces = listOf(ShareSpace(null, "Personal", null, false), ShareSpace("A", "Smiths", 3, false), ShareSpace("b", "Climbers", 2, false))

    @Test fun aNewStarGoesLastAndASecondTapRemovesIt() {
        assertEquals(listOf("a"), StarredGroupRules.toggled(emptyList(), "A"))
        assertEquals(listOf("a", "b"), StarredGroupRules.toggled(listOf("a"), "B"))
        assertEquals(listOf("b"), StarredGroupRules.toggled(listOf("a", "b"), "A"))
    }

    @Test fun undoPutsAStarBackInItsPlace() {
        assertEquals(listOf("a", "b", "c"), StarredGroupRules.restored(listOf("a", "c"), "B", 1))
        assertEquals(listOf("a", "b"), StarredGroupRules.restored(listOf("a"), "b", 9))
        assertEquals(listOf("a", "b"), StarredGroupRules.restored(listOf("a", "b"), "b", 0))
    }

    @Test fun onlyListedCirclesShowInTheStarOrder() {
        assertEquals(listOf("Climbers", "Smiths"), StarredGroupRules.shown(listOf("b", "gone", "a"), spaces).map { it.name })
        assertTrue(StarredGroupRules.shown(emptyList(), spaces).isEmpty())
    }

    @Test fun halfAPictureShowsWhenMoreFollow() {
        assertEquals(StarredGroupRules.CELL, StarredGroupRules.cellWidth(240f, 4), 0f)
        assertEquals(230f / 3.5f, StarredGroupRules.cellWidth(230f, 5), .001f)
        assertEquals(StarredGroupRules.CELL, StarredGroupRules.cellWidth(0f, 5), 0f)
    }

    @Test fun wordsFromHomeFollowTheSavedDraft() {
        assertEquals("Buy milk", ChatDrafts.withSpoken("", "Buy milk"))
        assertEquals("Hello Buy milk", ChatDrafts.withSpoken("Hello", "Buy milk"))
    }
}
