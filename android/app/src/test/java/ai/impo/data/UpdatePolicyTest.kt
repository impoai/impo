package ai.impo.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdatePolicyTest {
    private val now = 200_000_000L

    @Test fun onlyAnAnswerDelaysInUseChecksForSixHours() {
        assertEquals(0L, UpdatePolicy.untilDue(now, 0))
        assertEquals(1L, UpdatePolicy.untilDue(now, now - UpdatePolicy.CHECK_INTERVAL + 1))
        assertEquals(0L, UpdatePolicy.untilDue(now, now - UpdatePolicy.CHECK_INTERVAL))
        assertEquals(0L, UpdatePolicy.untilDue(now, now + 1))
    }

    @Test fun laterSuppressesTheSameVersionInUseForTwentyFourHours() {
        val justUnder = now - UpdatePolicy.LATER_INTERVAL + 1
        assertFalse(UpdatePolicy.shouldPrompt(true, false, true, now, justUnder))
        assertTrue(UpdatePolicy.shouldPrompt(true, false, true, now, justUnder - 1))
        assertTrue(UpdatePolicy.shouldPrompt(true, false, false, now, justUnder))
        assertTrue(UpdatePolicy.shouldPrompt(true, true, true, now, justUnder))
    }

    @Test fun remindersOffSuppressesEveryPrompt() {
        assertFalse(UpdatePolicy.shouldPrompt(false, true, false, now, 0))
        assertFalse(UpdatePolicy.shouldPrompt(false, false, false, now, 0))
    }

    @Test fun aNewerDownloadableBuildDownloadsUnlessItIsKeptReadyOrWasRejected() {
        assertEquals(ApkPlan.DOWNLOAD, UpdatePolicy.apkPlan(9, true, 0, null))
        assertEquals(ApkPlan.DOWNLOAD, UpdatePolicy.apkPlan(9, true, 8, ApkKeep.READY))
        assertEquals(ApkPlan.DOWNLOAD, UpdatePolicy.apkPlan(9, true, 9, ApkKeep.WAITING))
        assertEquals(ApkPlan.DOWNLOAD, UpdatePolicy.apkPlan(9, true, 9, ApkKeep.FAILED))
        assertEquals(ApkPlan.DOWNLOAD, UpdatePolicy.apkPlan(10, true, 9, ApkKeep.REJECTED))
        assertEquals(ApkPlan.OFFER, UpdatePolicy.apkPlan(9, true, 9, ApkKeep.READY))
        assertEquals(ApkPlan.OFFER, UpdatePolicy.apkPlan(9, false, 9, ApkKeep.READY))
        assertEquals(ApkPlan.HOLD, UpdatePolicy.apkPlan(9, true, 9, ApkKeep.REJECTED))
    }

    @Test fun noNewerReleaseOrNoVerifiableArtifactClearsWhatWasKept() {
        assertEquals(ApkPlan.CLEAR, UpdatePolicy.apkPlan(null, false, 9, ApkKeep.READY))
        assertEquals(ApkPlan.CLEAR, UpdatePolicy.apkPlan(null, false, 0, null))
        assertEquals(ApkPlan.CLEAR, UpdatePolicy.apkPlan(10, false, 9, ApkKeep.READY))
        assertEquals(ApkPlan.CLEAR, UpdatePolicy.apkPlan(9, false, 9, ApkKeep.WAITING))
    }

    @Test fun aFinishedDownloadNotifiesOnceInTheBackgroundWithRemindersOn() {
        assertTrue(UpdatePolicy.notifies(foreground = false, reminders = true, build = 9, notifiedBuild = 8))
        assertFalse(UpdatePolicy.notifies(foreground = false, reminders = true, build = 9, notifiedBuild = 9))
        assertFalse(UpdatePolicy.notifies(foreground = true, reminders = true, build = 9, notifiedBuild = 0))
        assertFalse(UpdatePolicy.notifies(foreground = false, reminders = false, build = 9, notifiedBuild = 0))
    }

    @Test fun installResumesOnlyAfterARecentPermissionRequestThatWasGranted() {
        assertTrue(UpdatePolicy.resumesInstall(now - 1_000, now, allowed = true))
        assertFalse(UpdatePolicy.resumesInstall(now - 1_000, now, allowed = false))
        assertFalse(UpdatePolicy.resumesInstall(0, now, allowed = true))
        assertFalse(UpdatePolicy.resumesInstall(now - UpdatePolicy.PERMISSION_WINDOW, now, allowed = true))
        assertFalse(UpdatePolicy.resumesInstall(now + 1, now, allowed = true))
    }

    @Test fun theSettingsRowShowsTheDownloadStageOfTheOfferedBuild() {
        fun row(available: Int?, stageBuild: Int = 9, stage: ApkKeep? = null, anyNetwork: Boolean = false, running: Boolean = false,
            checking: Boolean = false, failed: Boolean = false, answered: Boolean = true) =
            UpdatePolicy.row(available, answered, checking, failed, stageBuild, stage, anyNetwork, running)
        assertEquals(UpdateRow.READY, row(9, stage = ApkKeep.READY, checking = true))
        assertEquals(UpdateRow.READY, row(null, stage = ApkKeep.READY, answered = false))
        assertEquals(UpdateRow.DOWNLOADING, row(9, stage = ApkKeep.WAITING, running = true, checking = true))
        assertEquals(UpdateRow.DOWNLOADING, row(9, stage = ApkKeep.WAITING, anyNetwork = true))
        assertEquals(UpdateRow.WAITING_WIFI, row(9, stage = ApkKeep.WAITING))
        assertEquals(UpdateRow.DOWNLOAD_FAILED, row(9, stage = ApkKeep.REJECTED))
        assertEquals(UpdateRow.DOWNLOAD_FAILED, row(9, stage = ApkKeep.FAILED))
        assertEquals(UpdateRow.AVAILABLE, row(10, stage = ApkKeep.READY))
        assertEquals(UpdateRow.AVAILABLE, row(9))
        assertEquals(UpdateRow.CHECKING, row(9, stage = ApkKeep.WAITING, checking = true))
        assertEquals(UpdateRow.CHECK_FAILED, row(null, failed = true))
        assertEquals(UpdateRow.CURRENT, row(null))
        assertEquals(UpdateRow.CHECKING, row(null, answered = false))
    }
}
