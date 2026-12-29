package ai.impo.ui

import ai.impo.client.RewindAudio
import org.junit.Assert.*
import org.junit.Test

class RewindStartDefaultsTest {
    @get:org.junit.Rule val translations: org.junit.rules.TestRule = ai.impo.TestAppCatalog()
    @Test fun nothingSavedPreselectsOneHourAndKeepAudio() {
        assertEquals(RewindStartChoice(3600L, RewindAudio.KEEP), rewindStartDefaults(null, null, pro = false))
        assertEquals(RewindStartChoice(3600L, RewindAudio.KEEP), rewindStartDefaults(null, null, pro = true))
        assertEquals(RewindStartChoice(3600L, RewindAudio.KEEP), rewindStartDefaults(5400L, "other", pro = true))
    }

    @Test fun lastChoicesArePreselected() {
        assertEquals(RewindStartChoice(10800L, RewindAudio.DELETE), rewindStartDefaults(10800L, RewindAudio.DELETE, pro = true))
        assertEquals(RewindStartChoice(28800L, RewindAudio.KEEP), rewindStartDefaults(28800L, RewindAudio.KEEP, pro = true))
    }

    @Test fun freePlanNeverDefaultsAboveOneHour() {
        assertEquals(RewindStartChoice(3600L, RewindAudio.DELETE), rewindStartDefaults(28800L, RewindAudio.DELETE, pro = false))
        assertEquals(3600L, rewindStartDefaults(7200L, null, pro = false).lengthSeconds)
    }

    @Test fun audioIsSavedOnlyWhenItDiffersFromTheProfile() {
        assertTrue(rewindAudioNeedsSave(RewindAudio.KEEP, null))
        assertTrue(rewindAudioNeedsSave(RewindAudio.DELETE, RewindAudio.KEEP))
        assertFalse(rewindAudioNeedsSave(RewindAudio.KEEP, RewindAudio.KEEP))
    }

    @Test fun startPassesOnlyAChoiceTheProfileDoesNotHaveYet() {
        assertEquals(RewindAudio.KEEP, rewindAudioToSave(RewindAudio.KEEP, null))
        assertEquals(RewindAudio.DELETE, rewindAudioToSave(RewindAudio.DELETE, RewindAudio.KEEP))
        assertNull(rewindAudioToSave(RewindAudio.KEEP, RewindAudio.KEEP))
    }

    @Test fun startBeforeTheRefreshAnswersConfirmsTheShownChoice() {
        assertEquals("the kept value may be stale: it is saved before registration", RewindAudio.KEEP,
            rewindAudioToSave(RewindAudio.KEEP, RewindAudio.KEEP, confirmed = false))
        assertEquals(RewindAudio.DELETE, rewindAudioToSave(RewindAudio.DELETE, null, confirmed = false))
        assertNull("after the refresh an unchanged choice is not sent", rewindAudioToSave(RewindAudio.DELETE, RewindAudio.DELETE, confirmed = true))
    }
}
