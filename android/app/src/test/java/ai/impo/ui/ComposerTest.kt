package ai.impo.ui

import ai.impo.client.CallRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class ComposerTest {
    @Test fun voiceModeShowsTheHoldBarUntilThereIsText() {
        // Attachments are not a reason to leave voice mode; they go with the clip.
        assertTrue(showsVoiceBar(true, true, ""))
        assertFalse(showsVoiceBar(true, true, "hi"))
        assertFalse(showsVoiceBar(true, false, ""))
        assertFalse(showsVoiceBar(false, true, ""))
        assertFalse(showsVoiceBar(null, true, ""))
    }

    @Test fun theControlAfterTheFieldFollowsTheDraftAndTheMode() {
        // With a toggle: empty shows the toggle, a draft shows Send, no voice shows nothing.
        assertEquals(ComposerControl.InputMode, composerControl(false, hasDraft = false, allowVoice = true, holdEnabled = true, showSend = true, busy = false))
        assertEquals(ComposerControl.InputMode, composerControl(true, hasDraft = false, allowVoice = true, holdEnabled = true, showSend = true, busy = true))
        assertEquals(ComposerControl.Send, composerControl(true, hasDraft = true, allowVoice = false, holdEnabled = false, showSend = true, busy = false))
        assertEquals(ComposerControl.None, composerControl(false, hasDraft = false, allowVoice = false, holdEnabled = false, showSend = true, busy = false))
        assertEquals(ComposerControl.None, composerControl(false, hasDraft = true, allowVoice = true, holdEnabled = false, showSend = false, busy = false))
        // Without one: the microphone, then a disabled Send while idle.
        assertEquals(ComposerControl.Mic, composerControl(null, hasDraft = false, allowVoice = true, holdEnabled = true, showSend = true, busy = false))
        // An attachment-only draft still holds to talk, but its control is Send.
        assertEquals(ComposerControl.Send, composerControl(null, hasDraft = true, allowVoice = true, holdEnabled = true, showSend = true, busy = false))
        assertEquals(ComposerControl.Send, composerControl(null, hasDraft = false, allowVoice = false, holdEnabled = false, showSend = true, busy = false))
        assertEquals(ComposerControl.None, composerControl(null, hasDraft = false, allowVoice = false, holdEnabled = false, showSend = true, busy = true))
    }

    @Test fun aFinishedCallReadsAsALineAndATranscript() {
        val call = CallRecord(Instant.parse("2026-10-25T10:00:00Z"), Instant.parse("2026-10-25T10:02:10Z"),
            listOf(CallRecord.Line(true, "Am I free at 3?"), CallRecord.Line(false, "Yes, you are.")))
        assertEquals("Call · 2 min", callRowLabel(call))
        assertEquals("Call with Impo", callSheetTitle("Impo"))
        assertEquals(listOf("You: Am I free at 3?", "Impo: Yes, you are."), call.transcript.map { callLineText(it, "Impo") })
    }
}
