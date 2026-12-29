package ai.impo.data

import ai.impo.client.ProtocolJson
import ai.impo.client.ShareSpace
import ai.impo.client.syncReconnectDelayMillis
import ai.impo.ui.GroupListRules
import ai.impo.ui.needsPersonalSetupWithoutGroup
import ai.impo.client.Family
import ai.impo.client.FamilyPerson
import ai.impo.client.OwnerContext
import kotlinx.serialization.encodeToString
import org.junit.Assert.*
import org.junit.Test

class LaunchRestoreTest {
    private val base = "https://api.impo.ai"
    private val alice = Account("user_alice", "Alice", "alice@example.com", base, false, "sess_1")
    private val kept = KeptLogin("user_alice", "Alice", "alice@example.com", base, "sess_1")

    @Test fun anAccountSetUpOnThisDeviceOpensFromItsKeptLoginBeforeClerk() {
        assertEquals(kept, keptLogin(alice))
        val shown = keptLoginAccount(kept, base, emptySet())
        assertEquals(alice, shown)
        assertEquals("the same login: Clerk's answer later keeps every kept space", alice.requestScope, shown?.requestScope)
        assertEquals(kept, ProtocolJson.decodeFromString<KeptLogin>(ProtocolJson.encodeToString(kept)))
        assertTrue("Clerk not ready: the kept app stays", keepsShownAccount(false, AuthState(), shown, null, null))
        assertTrue("Clerk refreshing the same session", keepsShownAccount(true, AuthState(), shown, "user_alice", "sess_1"))
        assertFalse(keepsShownAccount(true, AuthState(), shown, "user_alice", "sess_2"))
        assertFalse("Clerk's answer replaces it", keepsShownAccount(true, AuthState(false, alice), shown, "user_alice", "sess_1"))
    }

    @Test fun aDeviceWithoutAKeptLoginWaitsForClerkAsBefore() {
        assertNull(keptLoginAccount(null, base, emptySet()))
        assertNull("another server", keptLoginAccount(kept, "https://api.staging.impo.ai", emptySet()))
        assertNull("a deleted account", keptLoginAccount(kept, base, setOf("user_alice")))
        assertNull(keptLoginAccount(kept.copy(sessionId = " "), base, emptySet()))
        assertNull("a development identity is never kept", keptLogin(alice.copy(development = true)))
        assertNull(keptLogin(alice.copy(sessionId = null)))
        assertNull(keptLogin(null))
        assertFalse("nothing shown: the launch spinner", keepsShownAccount(false, AuthState(), null, null, null))
    }

    @Test fun onlyARealRefusalLeavesTheKeptApp() {
        val lost = lostSession(alice)
        assertTrue("Clerk loaded without the kept session: Restore your account", lost.refused)
        assertEquals(alice, lost.account)
        assertFalse(lost.loading)
        assertTrue("the kept login goes with the refusal", signInRefused(true, lost))
        assertEquals("nothing was shown: sign-in", AuthState(loading = false), lostSession(null))
        assertEquals(AuthState(loading = false), lostSession(alice.copy(development = true)))
        assertTrue(signInRefused(true, AuthState(loading = false)))
        assertFalse("Clerk not ready is not a refusal", signInRefused(false, AuthState(loading = false)))
        assertFalse(signInRefused(true, AuthState(false, alice)))
        assertFalse("a refused build URL keeps the login", signInRefused(true, AuthState(false, error = "Use HTTPS")))
    }

    @Test fun reconnectingRetriesLikeIosAndShowsOnlyOverAPendingRestore() {
        assertEquals(listOf(1_000L, 2_000L, 4_000L, 8_000L, 16_000L, 30_000L, 30_000L), (0..6).map(::syncReconnectDelayMillis))
        assertTrue("sign-in is still restoring and Clerk failed or is slow", showsReconnecting(true, true, false))
        assertTrue("the profile read failed for the network", showsReconnecting(false, false, true))
        assertFalse("Clerk is just starting", showsReconnecting(true, false, false))
        assertFalse(showsReconnecting(false, true, false))
        assertFalse(showsReconnecting(false, false, false))
    }

    @Test fun signUpAfterTheNameStepChoosesFromTheReadContextList() {
        val me = OwnerContext("me", "personal", "Personal")
        val smiths = OwnerContext("smiths", "family", "The Smiths", "member")
        assertTrue("a new account with no Group sets up Personal without waiting for the Group read",
            needsPersonalSetupWithoutGroup(contextsRead = true, contexts = listOf(me), family = null, refused = emptySet()))
        assertFalse("an invited account enters its Group", needsPersonalSetupWithoutGroup(true, listOf(me, smiths), null, emptySet()))
        assertTrue("a Group that refused this launch is not entered again", needsPersonalSetupWithoutGroup(true, listOf(me, smiths), null, setOf("SMITHS")))
        assertFalse("the list is still read: the loading screen, with Try again on a failure", needsPersonalSetupWithoutGroup(false, emptyList(), null, emptySet()))
        val read = Family("smiths", "The Smiths", "member", FamilyPerson("u1", "Ada"))
        assertFalse("a Group read before the list still opens", needsPersonalSetupWithoutGroup(true, listOf(me), read, emptySet()))
    }

    @Test fun createAGroupIsOpenBeforeAnyFamilyAnswer() {
        assertFalse(AppState().familyLoaded)
        val personal = ShareSpace(null, "", null, active = false)
        assertTrue("someone with only Personal sees the invite first", GroupListRules.showsInvite(listOf(personal), known = true))
    }
}
