package ai.impo.data

import ai.impo.client.AccountDeletionReceipt
import ai.impo.client.ProtocolJson
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AccountDeletionNoticesTest {
    private fun saved(account: String, id: String) = SavedAccountDeletion(
        account, "https://deletion.invalid", false,
        AccountDeletionReceipt(id, "deleted", "2026-12-21T00:00:00Z", "fixture")
    )

    @Test fun confirmationIsDismissedForTheRequestAndDoesNotSurviveANewSession() {
        val notices = AccountDeletionNotices()
        val first = saved("alice", "a")
        notices.confirmed(first, "alice")
        assertEquals(first, notices.visible.value)
        notices.dismiss("a")
        assertNull(notices.visible.value)
        val second = saved("bob", "b")
        notices.confirmed(second, null)
        notices.dismiss("a")
        assertEquals(second, notices.visible.value)
        assertNull(AccountDeletionNotices().visible.value)
    }

    @Test fun aDifferentIdentityCannotSeeAnOpenOrLateReceipt() {
        val notices = AccountDeletionNotices()
        val deleted = saved("old", "a")
        notices.confirmed(deleted, null)
        notices.signedIn("new")
        assertNull(notices.visible.value)
        notices.confirmed(deleted, "new")
        assertNull(notices.visible.value)
    }

    @Test fun finishingLocalCleanupForgetsOnlyTheMatchingReceipt() {
        val key = stringPreferencesKey("account_deletion_receipt")
        val blocked = stringSetPreferencesKey("deleted_account_ids")
        val pending = stringPreferencesKey("account_deletion_pending")
        val value = ProtocolJson.encodeToString(saved("old", "a").copy(localCleanupPending = false))
        val store = mutablePreferencesOf(key to value, blocked to setOf("old"), pending to "next")
        store.finishDeletionCleanup("other")
        assertEquals(value, store[key])
        store.finishDeletionCleanup("a")
        assertNull(store[key])
        assertEquals(setOf("old"), store[blocked])
        assertEquals("next", store[pending])
    }
}
