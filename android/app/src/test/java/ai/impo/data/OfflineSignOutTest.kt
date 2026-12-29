package ai.impo.data

import ai.impo.client.ProtocolJson
import kotlinx.serialization.encodeToString
import org.junit.Assert.*
import org.junit.Test

class OfflineSignOutTest {
    @Test fun thePhotoWithdrawalWaitsOnlyWhenTheServerCanBeReached() {
        assertTrue("online: the photo profile is withdrawn first", signOutReachesServer(refused = false, networkAvailable = true))
        assertTrue("the network is not known yet: the server is tried within the short wait", signOutReachesServer(false, null))
        assertFalse("no network: sign-out does not wait for the server", signOutReachesServer(false, false))
        assertFalse("a refused sign-in cannot reach the account", signOutReachesServer(true, true))
    }

    @Test fun aPendingSignOutStaysUntilClerkLetsItsSessionGo() {
        val first = PendingSignOut("sess_1", "user_alice", "https://api.impo.ai", "registration-1")
        val earlier = PendingSignOut("sess_0", "user_alice", "https://api.impo.ai")
        val pending = listOf(earlier, first)
        assertEquals("Clerk has not started (offline): every request waits", pending, pendingSignOutsAfter(false, null, pending))
        assertEquals("Clerk holds the signed-out session: its request is still to send, and an older one can no longer be sent",
            listOf(first), pendingSignOutsAfter(true, "sess_1", pending))
        assertEquals("the server ended the session, or Clerk lost it: nothing is left to send", emptyList<PendingSignOut>(), pendingSignOutsAfter(true, null, pending))
        assertEquals("a new sign-in replaces the registration", emptyList<PendingSignOut>(), pendingSignOutsAfter(true, "sess_2", pending))
        assertEquals("the request survives a restart", first, ProtocolJson.decodeFromString<PendingSignOut>(ProtocolJson.encodeToString(first)))
        assertNull("a request without a push registration only ends the session",
            ProtocolJson.decodeFromString<PendingSignOut>("""{"sessionId":"sess_0","accountId":"user_alice","baseUrl":"https://api.impo.ai"}""").pushRegistration)
    }

    @Test fun onlyAPushRevokeTheServerRefusesForGoodIsDropped() {
        assertTrue("another owner or a bad request: retrying cannot help", pushRevokeRefused(403))
        assertTrue(pushRevokeRefused(400))
        assertFalse("the token was stale: the next try reads a new one", pushRevokeRefused(401))
        assertFalse(pushRevokeRefused(408))
        assertFalse(pushRevokeRefused(429))
        assertFalse("the server failed: try again", pushRevokeRefused(503))
    }

    @Test fun aSignOutWhileClerkCannotStartStaysOnSignIn() {
        assertEquals("signed out offline before Clerk started: sign-in stays, no spinner", AuthState(loading = false), beforeClerkIsReady(AuthState(loading = false)))
        val failed = AuthState(loading = false, error = "Couldn't connect to sign-in services.")
        assertEquals("a sign-in that failed keeps its message", failed, beforeClerkIsReady(failed))
        assertEquals("a launch still waits for Clerk", AuthState(), beforeClerkIsReady(AuthState()))
        val shown = AuthState(false, Account("user_alice", "Alice", null, "https://api.impo.ai", false, "sess_1"), restoring = true)
        assertEquals("a kept account waits for Clerk, and keepsShownAccount keeps it on screen", AuthState(), beforeClerkIsReady(shown))
        assertTrue(keepsShownAccount(false, beforeClerkIsReady(shown), shown.account, null, null))
    }

    @Test fun withNoSavedLoginSignInShowsBeforeClerkIsReady() {
        assertEquals("a fresh install has nothing to restore", AuthState(loading = false), beforeClerkIsReady(AuthState(), savedLogin = false))
        val shown = AuthState(false, Account("user_alice", "Alice", null, "https://api.impo.ai", false, "sess_1"), restoring = true)
        assertEquals("an account on screen still waits", AuthState(), beforeClerkIsReady(shown, savedLogin = false))
    }

    @Test fun clerkClearingTheSessionAfterASignOutShowsSignInNotRestore() {
        assertEquals("the account was already gone from the screen: sign-in, not Restore your account", AuthState(loading = false), lostSession(null))
        assertTrue("the kept login stays gone", signInRefused(true, lostSession(null)))
    }
}
