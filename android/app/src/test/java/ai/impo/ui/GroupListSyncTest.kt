package ai.impo.ui

import ai.impo.client.MessageSyncCatchUp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupListSyncTest {
    @Test fun onlyCatchUpSyncsWaitThenStayVisibleForAtLeastOneSecond() {
        assertTrue(MessageSyncCatchUp.needed(now = 10, lastSuccessAt = null, afterFailureOrOffline = false))
        assertTrue(MessageSyncCatchUp.needed(now = 110, lastSuccessAt = 100, afterFailureOrOffline = true))
        assertFalse(MessageSyncCatchUp.needed(now = 300_099, lastSuccessAt = 100, afterFailureOrOffline = false))
        assertTrue(MessageSyncCatchUp.needed(now = 300_100, lastSuccessAt = 100, afterFailureOrOffline = false))
        assertFalse(MessageSyncCatchUp.needed(now = 300_900, lastSuccessAt = 300_900, afterFailureOrOffline = false))

        assertEquals(600L, GroupListSyncStatus.showDelay(startedAt = 10_000, now = 10_000))
        assertEquals(1L, GroupListSyncStatus.showDelay(startedAt = 10_000, now = 10_599))
        assertEquals(0L, GroupListSyncStatus.showDelay(startedAt = 10_000, now = 10_600))
        assertEquals(1_000L, GroupListSyncStatus.hideDelay(shownAt = 10_650, now = 10_650))
        assertEquals(1L, GroupListSyncStatus.hideDelay(shownAt = 10_650, now = 11_649))
        assertEquals(0L, GroupListSyncStatus.hideDelay(shownAt = 10_650, now = 11_650))

        assertEquals(GroupListSyncStatus.Idle, GroupListSyncStatus.of(accountConnection = true, showSync = false))
        assertEquals("connecting is not a failure", GroupListSyncStatus.Idle, GroupListSyncStatus.of(accountConnection = null, showSync = false))
        assertEquals(GroupListSyncStatus.Receiving, GroupListSyncStatus.of(accountConnection = true, showSync = true))
        assertEquals(GroupListSyncStatus.Receiving, GroupListSyncStatus.of(accountConnection = null, showSync = true))
        assertEquals(GroupListSyncStatus.NotConnected, GroupListSyncStatus.of(accountConnection = false, showSync = false))
        assertEquals(GroupListSyncStatus.NotConnected, GroupListSyncStatus.of(accountConnection = false, showSync = true))
    }
}
