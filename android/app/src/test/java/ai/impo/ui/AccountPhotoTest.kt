package ai.impo.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountPhotoTest {
    @Test fun uploadRetriesThePreparedImageAndBlocksOverlappingChanges() {
        val bytes = byteArrayOf(1, 2, 3)
        val state = AccountPhotoState()
        assertTrue(state.prepare())
        assertTrue(state.isBusy)
        assertFalse(state.prepare())
        assertNull(state.remove())
        val step = state.prepared(bytes)
        assertTrue(step is AccountPhotoStep.Change)
        assertSame(bytes, (step!!.change as AccountPhotoChange.Upload).jpeg)
        state.failed()
        assertFalse(state.isBusy)
        assertTrue(state.canRetry)
        assertEquals(step, state.retry())
        assertFalse(state.canRetry)
        assertTrue(state.isBusy)
    }

    @Test fun refreshRetriesNeverRepeatAnAcceptedUploadOrRemoval() {
        for (upload in listOf(true, false)) {
            val state = AccountPhotoState()
            val change = if (upload) {
                assertTrue(state.prepare())
                state.prepared(byteArrayOf(1, 2, 3))!!.change
            } else {
                assertEquals(AccountPhotoStep.Change(AccountPhotoChange.Remove), state.remove())
                state.failed()
                assertEquals(AccountPhotoStep.Change(AccountPhotoChange.Remove), state.retry())
                AccountPhotoChange.Remove
            }
            state.refreshAfterChange()
            state.failed()
            assertEquals(AccountPhotoStep.Refresh(change), state.retry())
            state.finish()
            assertEquals(AccountPhotoPhase.Idle, state.phase)
            assertNull(state.retry())
        }
    }

    @Test fun aPhotoThatCannotBeReadMakesRoomForAnotherPick() {
        val state = AccountPhotoState()
        assertTrue(state.prepare())
        assertNull(state.prepared(null))
        assertFalse(state.canRetry)
        assertTrue(state.prepare())
    }
}
