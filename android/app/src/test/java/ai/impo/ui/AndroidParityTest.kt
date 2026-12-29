package ai.impo.ui

import ai.impo.R
import ai.impo.client.NotificationPreferences
import ai.impo.data.sharedCaption
import ai.impo.notifications.notificationPreferencesWithPending
import ai.impo.notifications.registrationIsOld
import org.junit.Assert.*
import org.junit.Test

class AndroidParityTest {
    @Test fun aPushRegistrationIsSentAgainAfterAWeek() {
        val day = 24 * 60 * 60_000L
        assertFalse(registrationIsOld(day, day * 7))
        assertTrue(registrationIsOld(day, day * 8))
        assertTrue(registrationIsOld(0, day * 100))
        assertTrue(registrationIsOld(day * 9, day))
    }

    @Test fun theBrowserWarnsInItsLastTwoMinutes() {
        assertEquals(listOf(null, 2, 2, 1, 1, null), listOf(120_001L, 120_000L, 60_001L, 60_000L, 1L, 0L).map(::browserMinutesLeft))
    }

    @Test fun pendingNotificationEditsOverlayKeptAndFreshPreferences() {
        val pending = mapOf("chat" to false, "reminders" to true)
        val kept = notificationPreferencesWithPending(NotificationPreferences(reminders = false), pending)
        assertFalse(kept.chat)
        assertTrue(kept.reminders)

        val refreshed = notificationPreferencesWithPending(NotificationPreferences(brief = false, reminders = false), pending)
        assertFalse(refreshed.chat)
        assertTrue(refreshed.reminders)
        assertFalse(refreshed.brief)
    }

    @Test fun mixedSharesKeepCaptionsAndIgnoreExactFileDuplicates() {
        val uris = listOf("content://photos/123")
        val names = listOf("Sunset.jpg")
        assertEquals("Our first trip", sharedCaption(" Our first trip ", uris, names))
        assertEquals("", sharedCaption("Sunset.jpg", uris, names))
        assertEquals("", sharedCaption("content://photos/123", uris, names))
        assertEquals("https://example.com/trip", sharedCaption("https://example.com/trip", uris, names))
    }

    @Test fun fileSizesUseWholeBytesAndOneDecimalBelowTenOfTheScaledUnit() {
        assertEquals(FileSizeUnit(999.0, 0), fileSizeUnit(999))
        assertEquals(FileSizeUnit(1.024, 1), fileSizeUnit(1024))
        assertEquals(1, fileSizeUnit(9 * 1000).precision)
        assertEquals(0, fileSizeUnit(10 * 1000).precision)
        assertEquals(FileSizeUnit(1.0, 2), fileSizeUnit(1000 * 1000))
    }

    @Test fun onlyBackedUploadsOfferTheFilesShortcut() {
        assertTrue(isDriveUpload("upload_123e4567-e89b-12d3-a456-426614174000"))
        assertTrue(isDriveUpload("UPLOAD_123E4567-E89B-12D3-A456-426614174000"))
        assertFalse(isDriveUpload("image_123e4567-e89b-12d3-a456-426614174000"))
        assertFalse(isDriveUpload("upload_1-1-1-1-1"))
    }

    @Test fun triggerHistoryUsesResourcesForKnownAndUnknownStatuses() {
        assertEquals(R.string.parity_run_waiting_device, scheduledRunStatus("waiting_device"))
        assertEquals(R.string.scheduled_task_reminder_sent, scheduledRunStatus("notified"))
        assertEquals(R.string.schedule_run_missed, scheduledRunStatus("missed"))
        assertEquals(R.string.schedule_reminder_missed, scheduledRunStatus("missed", reminder = true))
        assertEquals(R.string.parity_run_unavailable, scheduledRunStatus("future_state"))
    }
}
