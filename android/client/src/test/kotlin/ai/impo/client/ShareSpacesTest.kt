package ai.impo.client

import org.junit.Assert.*
import org.junit.Test

/** contracts/share-to-impo.md, Choosing the space; the same cases as iOS `ShareToImpoTests`. */
class ShareSpacesTest {
    private val smiths = "7B0F4D36-5B8A-4F53-9D1E-0C4C2B8B9A11"
    private val lins = "0c4c2b8b-9a11-4f53-9d1e-7b0f4d365b8a"
    private val personal = OwnerContext("p1", "personal", "Personal")
    private val contexts = listOf(personal, OwnerContext(smiths, "family", "The Smiths", "owner"), OwnerContext(lins, "family", "The Lins", "member"))
    private fun menu(activeOwnerId: String? = null, contexts: List<OwnerContext> = this.contexts, familyOnly: Boolean = false) =
        switchMenu(familyOnly, activeOwnerId, null, contexts, null, emptyList(), emptyList(), canCreate = false)

    @Test fun theListIsTheSwitchsSpacesInItsOrderWithTheOpenOneMarked() {
        val inPersonal = ShareSpaces.list(menu())
        assertEquals(listOf(FamilyText.personal, "The Smiths", "The Lins"), inPersonal.map { it.name })
        assertEquals(listOf(true, false, false), inPersonal.map { it.active })
        assertEquals(listOf(OwnerSwitchText.onlyYou, FamilyText.family, FamilyText.family), inPersonal.map { it.detail })
        assertNull(inPersonal[0].ownerId)
        assertEquals(listOf(ShareSpaces.PERSONAL, smiths.lowercase(), lins), inPersonal.map { it.key })

        val inLins = ShareSpaces.list(menu(activeOwnerId = lins.uppercase()))
        assertEquals("the open space is marked, not moved", listOf(FamilyText.personal, "The Smiths", "The Lins"), inLins.map { it.name })
        assertEquals(listOf(false, false, true), inLins.map { it.active })
    }

    @Test fun someoneWithOnlyAFamilyHasNoPersonalRow() {
        val spaces = ShareSpaces.list(menu(activeOwnerId = smiths, contexts = contexts.take(2), familyOnly = true))
        assertEquals(listOf(smiths), spaces.map { it.ownerId })
        assertTrue(spaces.single().active)
    }

    @Test fun aFamilyListedTwiceAppearsOnce() {
        val twice = contexts.take(2) + OwnerContext(smiths.lowercase(), "family", "Smiths again", "owner")
        assertEquals(listOf(FamilyText.personal, "The Smiths"), ShareSpaces.list(menu(contexts = twice)).map { it.name })
    }

    @Test fun familyNotShownListsPersonalAlone() {
        assertEquals(listOf<String?>(null), ShareSpaces.list(menu(), familyShown = false).map { it.ownerId })
    }

    @Test fun oneSpaceSkipsTheList() {
        val personalOnly = ShareSpaces.list(menu(contexts = listOf(personal)))
        assertEquals(ShareStep.Take, ShareSpaces.step(true, null, personalOnly, known = true, activeOwnerId = null))
        val familyOnly = ShareSpaces.list(menu(activeOwnerId = smiths, contexts = contexts.take(2), familyOnly = true))
        assertEquals(ShareStep.Take, ShareSpaces.step(true, null, familyOnly, known = true, activeOwnerId = smiths))
    }

    @Test fun severalSpacesAskOnceTheyAreKnown() {
        val spaces = ShareSpaces.list(menu())
        assertEquals(ShareStep.Wait, ShareSpaces.step(true, null, spaces, known = false, activeOwnerId = null))
        assertEquals(ShareStep.Ask, ShareSpaces.step(true, null, spaces, known = true, activeOwnerId = null))
    }

    @Test fun aShareNeverGoesAnywhereBeforeTheSpacesAreKnown() {
        val personalSoFar = ShareSpaces.list(menu(contexts = listOf(personal)))
        assertEquals("a Family the device does not know yet may still be listed", ShareStep.Wait,
            ShareSpaces.step(true, null, personalSoFar, known = false, activeOwnerId = null))
    }

    @Test fun theChosenSpaceTakesTheShareOnceItIsOpen() {
        val before = ShareSpaces.list(menu())
        assertEquals("Personal's composer never takes a share chosen for a Family", ShareStep.Wait,
            ShareSpaces.step(true, ShareSpaces.key(smiths), before, known = true, activeOwnerId = null))
        val after = ShareSpaces.list(menu(activeOwnerId = smiths.lowercase()))
        assertEquals(ShareStep.Take, ShareSpaces.step(true, ShareSpaces.key(smiths), after, known = false, activeOwnerId = smiths.lowercase()))
        assertEquals(ShareStep.Take, ShareSpaces.step(true, ShareSpaces.PERSONAL, before, known = true, activeOwnerId = null))
    }

    @Test fun aChoiceNoLongerListedAsksAgainOrGoesToTheOnlySpaceLeft() {
        val withoutLins = ShareSpaces.list(menu(contexts = contexts.take(2)))
        assertEquals(ShareStep.Ask, ShareSpaces.step(true, lins, withoutLins, known = true, activeOwnerId = null))
        val personalOnly = ShareSpaces.list(menu(contexts = listOf(personal)))
        assertEquals(ShareStep.Take, ShareSpaces.step(true, lins, personalOnly, known = true, activeOwnerId = null))
    }

    @Test fun theOnlySpaceTakesTheShareOnlyOnceItIsOpen() {
        val groupOnly = ShareSpaces.list(menu(contexts = contexts.take(2), familyOnly = true))
        assertEquals(listOf(smiths), groupOnly.map { it.ownerId })
        assertEquals("someone with only a Group, still in Personal at a first launch: Personal's composer never takes it", ShareStep.Wait,
            ShareSpaces.step(true, null, groupOnly, known = true, activeOwnerId = null))
        assertEquals(ShareStep.Wait, ShareSpaces.step(true, null, groupOnly, known = true, activeOwnerId = null, asking = true))
        assertEquals(ShareStep.Take, ShareSpaces.step(true, null, groupOnly, known = true, activeOwnerId = smiths.lowercase()))
        assertEquals(ShareStep.Take, ShareSpaces.step(true, null, emptyList(), known = true, activeOwnerId = null))
    }

    @Test fun aListAlreadyShowingStaysWhileItListsSeveralSpaces() {
        val spaces = ShareSpaces.list(menu())
        assertEquals("a list showing does not close while the spaces are read again", ShareStep.Ask,
            ShareSpaces.step(true, null, spaces, known = false, activeOwnerId = null, asking = true))
        assertEquals(ShareStep.Take, ShareSpaces.step(true, ShareSpaces.PERSONAL, spaces, known = true, activeOwnerId = null, asking = true))
    }

    @Test fun aListThatDropsToOneSpaceClosesAndTheOpenSpaceTakesTheShare() {
        val groupOnly = ShareSpaces.list(menu(activeOwnerId = smiths, contexts = contexts.take(2), familyOnly = true))
        assertEquals("one space is never a list", ShareStep.Take,
            ShareSpaces.step(true, null, groupOnly, known = true, activeOwnerId = smiths, asking = true))
        assertEquals(ShareStep.Wait, ShareSpaces.step(true, null, groupOnly, known = false, activeOwnerId = smiths, asking = true))
    }

    @Test fun aShareWithNothingUsableAsksNothing() {
        assertEquals(ShareStep.Take, ShareSpaces.step(false, null, ShareSpaces.list(menu()), known = false, activeOwnerId = null))
    }

    @Test fun theSpacesAreKnownFromThisLaunchsListAKeptFamilyOrFamilyOff() {
        assertFalse(ShareSpaces.known(contextsRead = false, keptFamily = false, familyOff = false))
        assertTrue(ShareSpaces.known(contextsRead = true, keptFamily = false, familyOff = false))
        assertTrue(ShareSpaces.known(contextsRead = false, keptFamily = true, familyOff = false))
        assertTrue(ShareSpaces.known(contextsRead = false, keptFamily = false, familyOff = true))
    }
}
