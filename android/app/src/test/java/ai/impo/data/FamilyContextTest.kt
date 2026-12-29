package ai.impo.data

import ai.impo.client.OwnerContext
import ai.impo.client.familyTakenAway
import ai.impo.client.restoredContext
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** The active context on this device (contracts/family.md, Active context). */
class FamilyContextTest {
    @get:org.junit.Rule val translations: org.junit.rules.TestRule = ai.impo.TestAppCatalog()
    private val family = ActiveContext("7b0f4d36-5b8a-4f53-9d1e-0c4c2b8b9a11", "The Smiths", "member")
    private val account = Account("user_1", "Alice", "a@example.com", "https://api.impo.ai", false, "sess_1")

    @Test fun aSwitchIsANewContextScopeButTheSameLogin() {
        val inFamily = account.copy(context = family)
        assertEquals(account.requestScope, inFamily.requestScope)
        assertNotEquals(account.contextScope, inFamily.contextScope)
        assertEquals("user_1", account.dataKey)
        assertEquals("user_1|owner:${family.ownerId}", inFamily.dataKey)
        // Another person's copy of the same Family never shares local data.
        assertNotEquals(inFamily.dataKey, account.copy(id = "user_2", context = family).dataKey)
    }

    @Test fun aRenameReachesTheShownContextWithoutANewScope() {
        val shown = account.copy(context = family)
        // refreshContexts() turns the listed Family into the active context with its new name.
        val listed = listOf(OwnerContext("p", "personal", "Personal"), OwnerContext(family.ownerId, "family", "The Smith-Joneses", "member"))
        val renamed = shown.copy(context = restoredContext(family.ownerId, listed)?.toActive())
        assertEquals("The Smith-Joneses", renamed.context?.name)
        assertEquals(shown.contextScope, renamed.contextScope)
        assertEquals(renamed, sameContextUpdate(shown, renamed))
        // Nothing new, another context or another login: no in-place update.
        assertNull(sameContextUpdate(shown, shown))
        assertNull(sameContextUpdate(shown, account))
        assertNull(sameContextUpdate(shown, renamed.copy(sessionId = "sess_2")))
        assertNull(sameContextUpdate(null, renamed))
        assertNull(sameContextUpdate(shown, null))
    }

    @Test fun anOlderContextsCredentialIsRefused() {
        val inFamily = account.copy(context = family)
        assertThrows(ai.impo.client.AccountChangedException::class.java) { account.requireCurrent(inFamily, "user_1", "sess_1") }
        inFamily.requireCurrent(inFamily, "user_1", "sess_1")
    }

    @Test fun personalRewindKeepsTheLoginAcrossSpaces() {
        val first = account.copy(context = family)
        val second = account.copy(context = family.copy(ownerId = "other-family"))
        for (space in listOf(first, second, account))
            account.requireCurrent(space, "user_1", "sess_1", followContext = false)
        assertThrows(ai.impo.client.AccountChangedException::class.java) {
            account.requireCurrent(second.copy(sessionId = "sess_2"), "user_1", "sess_2", followContext = false)
        }
        assertThrows(ai.impo.client.AccountChangedException::class.java) {
            account.requireCurrent(null, null, null, followContext = false)
        }
    }

    private class Preferences : ProfilePreferences {
        val values = mutableMapOf<String, ProfileCache>()
        override suspend fun read(account: String) = values[account] ?: ProfileCache()
        override suspend fun update(account: String, change: (ProfileCache) -> ProfileCache) = change(read(account)).also { values[account] = it }
    }

    @Test fun phonePoliciesStayThePersonsInEveryContext() = runBlocking {
        val base = Preferences()
        base.values["user_1"] = ProfileCache(UserSettings(customInstructions = "Personal", calendarEnabled = true, recordingLocation = true))
        base.values["user_1|owner:f"] = ProfileCache(UserSettings(customInstructions = "Group"))
        val preferences = ContextProfilePreferences(base, "user_1")
        val read = preferences.read("user_1|owner:f")
        assertEquals("Group", read.settings.customInstructions)
        assertTrue(read.settings.calendarEnabled); assertTrue(read.settings.recordingLocation)
        // Turning Health on in the Family turns it on for the person; the Family's own fields stay apart.
        preferences.update("user_1|owner:f") { it.copy(settings = it.settings.copy(healthEnabled = true, customInstructions = "Updated")) }
        assertTrue(base.values["user_1"]!!.settings.healthEnabled)
        assertEquals("Personal", base.values["user_1"]!!.settings.customInstructions)
        assertEquals("Updated", base.values["user_1|owner:f"]!!.settings.customInstructions)
        // Personal passes straight through.
        assertEquals("Personal", preferences.read("user_1").settings.customInstructions)
    }

    @Test fun powerChoiceAndPendingResetStayInTheirOwnerCache() = runBlocking {
        val base = Preferences()
        base.values["user_1"] = ProfileCache(UserSettings(model = "gpt-6.2-sol"))
        base.values["user_1|owner:f"] = ProfileCache(UserSettings(model = "gemini-4-neon"))
        val preferences = ContextProfilePreferences(base, "user_1")
        preferences.update("user_1|owner:f") { it.copy(pending = ai.impo.client.powerModelUpdate(null)) }
        assertEquals("gemini-4-neon", preferences.read("user_1|owner:f").settings.model)
        assertNotNull(preferences.read("user_1|owner:f").pending?.model)
        assertEquals("gpt-6.2-sol", preferences.read("user_1").settings.model)
        assertNull(preferences.read("user_1").pending)
    }

    @Test fun aLaunchOpensTheSavedFamilyAndItsReadsCanOnlyTakeItAway() {
        val listed = listOf(OwnerContext("p", "personal", "Personal"), OwnerContext(family.ownerId, "family", "Smiths", "member"))
        // Opened at once; a listed Family keeps it (with its new name), one no longer listed opens Personal.
        assertFalse(familyTakenAway(family.ownerId, profileLoaded = false, profileFamily = false, listed = null))
        assertFalse(familyTakenAway(family.ownerId, true, true, listed))
        assertEquals("Smiths", restoredContext(family.ownerId, listed)?.toActive()?.name)
        assertTrue(familyTakenAway(family.ownerId, true, true, listed.take(1)))
        assertNull(OwnerContext("p", "personal", "Personal").toActive())
    }

    @Test fun unsyncedItemsOfALostFamilyWaitForAnExplicitChoice() {
        val lost = StrandedFamily(family.ownerId, "The Smiths", rewinds = 2, messages = 1)
        // Something waiting: recorded, replacing an older record of the same Family; nothing waiting: no record.
        assertEquals(listOf(lost), strandedAfterLoss(listOf(lost.copy(rewinds = 9)), lost))
        assertEquals(emptyList<StrandedFamily>(), strandedAfterLoss(listOf(lost), lost.copy(rewinds = 0, messages = 0)))
        val other = StrandedFamily("other", "The Joneses", messages = 1)
        assertEquals(listOf(other, lost), strandedAfterLoss(listOf(other), lost))
        assertEquals("2 Rewind recordings and 1 message from The Smiths haven't synced.", lost.summary)
        assertEquals("1 message from The Joneses hasn't synced.", other.summary)
        assertEquals("It stays on this phone until you retry or delete it.", other.keptNote)
        assertEquals("They stay on this phone until you retry or delete them.", lost.keptNote)
        assertTrue(other.deleteDetail.endsWith("Deleting removes it from this phone. It never reached the group and can't be recovered."))
        assertEquals("1 Rewind recording from your group hasn't synced.", StrandedFamily("x", " ", rewinds = 1).summary)
    }

    @Test fun retryUsesTheSameFamilyOnlyWhileItIsListed() {
        val stranded = StrandedFamily(family.ownerId, "The Smiths", rewinds = 1)
        val personal = OwnerContext("p", "personal", "Personal")
        assertEquals(StrandedRetry.Switch(ActiveContext(family.ownerId, "Smiths", "member")),
            strandedRetry(stranded, listOf(personal, OwnerContext(family.ownerId, "family", "Smiths", "member"))))
        // Never Personal, never another Family.
        assertEquals(StrandedRetry.StillUnavailable, strandedRetry(stranded, listOf(personal)))
        assertEquals(StrandedRetry.StillUnavailable, strandedRetry(stranded, listOf(personal, OwnerContext("other", "family", "Joneses", "owner"))))
        assertEquals(StrandedRetry.Offline, strandedRetry(stranded, null))
    }
}
