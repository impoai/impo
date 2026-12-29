package ai.impo.data

import ai.impo.client.KeptSpaces
import ai.impo.client.OwnerContext
import ai.impo.client.ShareSpaces
import ai.impo.client.ShareStep
import org.junit.Assert.*
import org.junit.Test

class SharedInputSpaceTest {
    @get:org.junit.Rule val translations: org.junit.rules.TestRule = ai.impo.TestAppCatalog()
    private val smiths = "7b0f4d36-5b8a-4f53-9d1e-0c4c2b8b9a11"
    private val lins = "0c4c2b8b-9a11-4f53-9d1e-7b0f4d365b8a"
    private val contexts = listOf(OwnerContext("p1", "personal", "Personal"), OwnerContext(smiths, "family", "The Smiths", "owner"),
        OwnerContext(lins, "family", "The Lins", "member"))
    private val account = Account("user_1", "Alice", "a@example.com", "https://api.impo.ai", false, "sess_1")
    private val photo = SharedInput("", listOf(SharedFile("Photo.jpg", "image/jpeg", byteArrayOf(1))), null)
    private fun state(owner: String? = null, contexts: List<OwnerContext> = this.contexts, read: Boolean = true,
        profile: UserSettings = UserSettings(onboarded = true, family = true), profileRead: Boolean = true) = AppState(
        account = account.copy(context = owner?.let { ActiveContext(it, "Family") }),
        profile = profile, profileLocalLoaded = true, profileLoaded = profile.onboarded || profileRead, profileRead = profileRead,
        contexts = contexts, contextsRead = read)

    @Test fun aShareAsksWhichSpaceOnceThisLaunchsListAnswered() {
        assertEquals(ShareStep.Wait, state(read = false).shareStep(photo))
        assertEquals(ShareStep.Ask, state().shareStep(photo))
        assertEquals(listOf(null, smiths, lins), state().shareSpaces.map { it.ownerId })
        assertNull(state().shareStep(null))
    }

    @Test fun aFailedListReadStillLetsThePersonChoose() {
        val failed = state(read = false).copy(errors = mapOf("familyContexts" to "Couldn't load this."))
        assertEquals(ShareStep.Ask, failed.shareStep(photo))
    }

    @Test fun onlyTheChosenSpacesComposerTakesTheShare() {
        val chosen = photo.withSpace(ShareSpaces.key(smiths))
        assertEquals(ShareStep.Wait, state().shareStep(chosen))
        assertEquals(ShareStep.Take, state(owner = smiths).shareStep(chosen))
        assertEquals(ShareStep.Take, state().shareStep(photo.withSpace(ShareSpaces.PERSONAL)))
        assertSame(photo.files, chosen.files)
        assertNull(photo.space)
    }

    @Test fun aListShowingStaysWhileItListsSeveralSpacesAndClosesAtOne() {
        val asking = photo.asked()
        assertTrue(asking.asking)
        assertFalse(photo.asking)
        assertEquals(ShareStep.Ask, state(read = false, profileRead = false).shareStep(asking))
        assertEquals("one space is never a list", ShareStep.Take, state(contexts = contexts.take(1)).shareStep(asking))
    }

    @Test fun someoneWithOnlyAGroupIsNeverAskedAtAColdStartWithFreshData() {
        val fresh = UserSettings()
        assertEquals("a space new to this device has no kept profile: Personal would be listed", 2,
            state(owner = smiths, contexts = contexts.take(2), profile = fresh, profileRead = false).shareSpaces.size)
        assertEquals(ShareStep.Wait, state(owner = smiths, contexts = contexts.take(2), profile = fresh, profileRead = false).shareStep(photo))
        val answered = state(owner = smiths, contexts = contexts.take(2), profile = UserSettings(onboarded = false, family = true))
        assertEquals(listOf(smiths), answered.shareSpaces.map { it.ownerId })
        assertEquals(ShareStep.Take, answered.shareStep(photo))
    }

    @Test fun aGroupOnlyFirstLaunchNeverGivesTheShareToPersonal() {
        val fresh = UserSettings()
        assertEquals("the first profile read was aborted: not an answer", ShareStep.Wait,
            state(contexts = listOf(contexts[0]), profile = fresh, profileRead = false).shareStep(photo))
        val answeredInPersonal = state(contexts = contexts.take(2), profile = UserSettings(onboarded = false, family = true))
        assertEquals(listOf(smiths), answeredInPersonal.shareSpaces.map { it.ownerId })
        assertEquals("Personal is open but not listed: the share waits for The Smiths", ShareStep.Wait, answeredInPersonal.shareStep(photo))
        val inTheGroup = state(owner = smiths, contexts = contexts.take(2), profile = UserSettings(onboarded = false, family = true))
        assertEquals(ShareStep.Take, inTheGroup.shareStep(photo))
    }

    @Test fun aKeptListWaitsForThisLaunchsProfile() {
        val kept = state(read = false, profileRead = false).copy(kept = KeptSpaces(contexts = contexts))
        assertEquals(ShareStep.Wait, kept.shareStep(photo))
        assertEquals(ShareStep.Ask, kept.copy(profileRead = true).shareStep(photo))
    }

    @Test fun anEmptyShareShowsItsNoticeInTheOpenSpaceWithoutAsking() {
        val empty = SharedInput("", emptyList(), "There was nothing Impo could send in that share.")
        assertFalse(empty.usable)
        assertEquals(ShareStep.Take, state(read = false).shareStep(empty))
    }

    @Test fun familyOffForTheAccountMeansPersonalAlone() {
        val off = AppState(account = account, profile = UserSettings(onboarded = true, family = false), profileLocalLoaded = true,
            profileLoaded = true, profileRead = true, contexts = contexts)
        assertEquals(listOf<String?>(null), off.shareSpaces.map { it.ownerId })
        assertEquals(ShareStep.Take, off.shareStep(photo))
        assertEquals(ShareStep.Wait, off.copy(profileRead = false).shareStep(photo))
    }
}
