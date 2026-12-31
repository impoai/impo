package ai.impo.ui

import ai.impo.TestAppCatalog
import ai.impo.nativebridge.ComposerVoice
import ai.impo.nativebridge.VoiceWav
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.nomoat.voiceinput.Capture
import com.nomoat.voiceinput.CaptureSink
import com.nomoat.voiceinput.VoicePhase
import com.nomoat.voiceinput.VoiceState
import com.nomoat.voiceinput.VoiceStop
import com.nomoat.voiceinput.ui.VoiceInputView
import com.nomoat.voiceinput.ui.VoiceNotice
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule

@OptIn(ExperimentalCoroutinesApi::class)
class VoiceHoldTest {
    @get:Rule val translations: TestRule = TestAppCatalog()

    private object Deaf : CaptureSink {
        override fun samples(pcm: ShortArray) = Unit
        override fun interrupted() = Unit
        override fun resumed() = Unit
    }

    private class Dictation : HoldDictation {
        override var view = VoiceInputView(open = true, state = VoiceState(phase = VoicePhase.Recording))
        var begins = true
        val calls = mutableListOf<String>()
        override fun begin() = begins
        override fun finish(stoppedBy: VoiceStop?) { calls += listOfNotNull("finish", stoppedBy?.name).joinToString(" ") }
        override fun drop() { calls += "drop" }
        override fun close() { calls += "close" }
        fun problem(notice: VoiceNotice, heard: String = "") {
            view = VoiceInputView(open = true, state = VoiceState(phase = VoicePhase.Failed, committed = heard), notice = notice)
        }
    }

    private class Composer(private val test: TestScope) {
        val dictation = Dictation()
        val notices = mutableListOf<String>()
        val texts = mutableListOf<String>()
        val placed = mutableListOf<String>()
        val clips = mutableListOf<RecordedVoice>()
        val kept = mutableListOf<RecordedVoice>()
        var current = true
        val hold = VoiceHold(test.backgroundScope) { notices += it }
        lateinit var microphone: CaptureSink
        val stage get() = hold.view.value.stage

        fun target(voice: Boolean, inserts: Boolean) = HoldTarget(dictation, { current }, { texts += it; true }, { placed += it },
            if (voice) HoldClip { recorded, sends -> (if (sends) clips else kept) += recorded } else null, inserts)

        suspend fun press(voice: Boolean = true, inserts: Boolean = false) {
            assertTrue(hold.begin(target(voice, inserts)))
            hold.tape.tap { sink -> microphone = sink; Capture {} }.start(Deaf)
        }

        fun speak(ms: Int) {
            microphone.samples(ShortArray(ms * 16) { 1_000 })
            watch()
        }

        fun watch() {
            test.advanceTimeBy(HoldRules.WATCH_MS)
            test.runCurrent()
        }

        fun release(zone: HoldZone = HoldZone.Send) {
            hold.move(zone)
            hold.release()
            test.runCurrent()
        }

        fun deliver(text: String, stoppedBy: VoiceStop? = null): Job = test.backgroundScope.launch { hold.delivered(text, stoppedBy) }.also { test.runCurrent() }

        fun assertNothingSent() {
            assertTrue(clips.isEmpty())
            assertEquals(emptyList<String>(), texts)
        }
    }

    private fun composing(act: suspend Composer.() -> Unit) = runTest { Composer(this).act() }

    @Test fun theFingerChoosesUpLeftUpRightOrTheArc() {
        fun zone(x: Float, y: Float) = HoldRules.zone(x, y, originY = 760f, width = 400f, height = 800f)
        assertEquals(HoldZone.Send, zone(200f, 760f))
        assertEquals(HoldZone.Send, zone(20f, 700f))
        assertEquals(HoldZone.Cancel, zone(60f, 400f))
        assertEquals(HoldZone.Text, zone(340f, 400f))
        assertEquals("a press high on the screen still has to move up", HoldZone.Send, HoldRules.zone(60f, 300f, 300f, 400f, 800f))
    }

    @Test fun theSendControlStartsAtTheComposerAndGrowsToTheFullWidth() {
        val bar = Rect(72f, 700f, 330f, 760f)
        assertEquals(HoldSendPlace(72f, 70f, 40f), HoldSendPlace.of(bar, 400f, 800f, safeBottom = 24f, spread = false))
        assertEquals(HoldSendPlace(18f, 18f, 40f), HoldSendPlace.of(bar, 400f, 800f, safeBottom = 24f, spread = true))
        assertEquals("a wide screen keeps the composer's width", HoldSendPlace(72f, 470f, 40f), HoldSendPlace.of(bar, 800f, 800f, safeBottom = 24f, spread = true))
        assertEquals("a composer above the keyboard", HoldSendPlace(18f, 18f, 28f), HoldSendPlace.of(bar.translate(0f, -300f), 400f, 800f, safeBottom = 24f, spread = true))
        assertEquals(HoldSendPlace(18f, 18f, 28f), HoldSendPlace.of(null, 400f, 800f, safeBottom = 24f, spread = false))
    }

    @Test fun theLastTenSecondsCountDown() {
        assertNull(HoldRules.secondsLeft(49_900))
        assertEquals(10, HoldRules.secondsLeft(50_000))
        assertEquals(2, HoldRules.secondsLeft(58_500))
        assertEquals(1, HoldRules.secondsLeft(60_000))
    }

    @Test fun releasingSendsTheRecordingOnce() = composing {
        press()
        speak(3_000)
        release()
        hold.release()
        watch()
        assertEquals(3_000, clips.single().durationMs)
        assertNull("the server transcribes it", clips.single().text)
        assertEquals(3_000 * 32, VoiceWav.pcm(clips.single().audio).size)
        assertEquals(emptyList<String>(), texts)
        assertTrue(kept.isEmpty())
        assertTrue("drop" in dictation.calls)
        assertEquals(HoldStage.Idle, stage)
    }

    @Test fun slidingUpLeftSendsAndKeepsNothing() = composing {
        press()
        speak(3_000)
        release(HoldZone.Cancel)
        assertNothingSent()
        assertTrue(kept.isEmpty())
        assertEquals(HoldStage.Idle, stage)
    }

    @Test fun underOneSecondShowsTheNoticeAndSendsNothing() = composing {
        for (voice in listOf(true, false)) {
            press(voice)
            speak(900)
            release()
            assertEquals(HoldStage.TooShort, stage)
            assertFalse(stage.covers)
            assertNothingSent()
            assertTrue(kept.isEmpty())
            repeat(20) { watch() }
            assertEquals(HoldStage.Idle, stage)
        }
    }

    @Test fun atSixtySecondsTheZoneUnderTheFingerDecides() = composing {
        press()
        hold.move(HoldZone.Cancel)
        speak(60_000)
        assertNothingSent()
        assertEquals(HoldStage.Idle, stage)

        press()
        hold.move(HoldZone.Text)
        speak(60_000)
        assertEquals(HoldStage.Editing, stage)
        assertNothingSent()
        hold.discard()

        press()
        hold.move(HoldZone.Text)
        speak(55_000)
        assertEquals(5, hold.view.value.secondsLeft)
        hold.move(HoldZone.Send)
        speak(6_000)
        assertEquals(HoldRules.LIMIT_MS, clips.single().durationMs)
        assertEquals(HoldStage.Idle, stage)
    }

    @Test fun toTextIsEditedThenSentAsWordsOnly() = composing {
        press()
        speak(2_000)
        release(HoldZone.Text)
        hold.sendWords()
        assertNothingSent()
        val delivery = deliver("See you at six")
        assertTrue(delivery.isActive)
        assertEquals("See you at six", hold.view.value.words)
        hold.type(" See you at seven ")
        hold.sendWords()
        watch()
        assertEquals(listOf("See you at seven"), texts)
        assertTrue(clips.isEmpty())
        assertTrue(kept.isEmpty())
        assertTrue(delivery.isCompleted)
    }

    @Test fun theEditorCanSendTheOriginalVoiceWithItsWords() = composing {
        press()
        speak(2_000)
        release(HoldZone.Text)
        deliver("See you at six")
        hold.type("See you at seven")
        hold.sendVoice()
        watch()
        assertEquals("See you at seven", clips.single().text)
        assertEquals(2_000, clips.single().durationMs)
        assertTrue(texts.isEmpty())
    }

    @Test fun aHoldOnTheEmptyFieldOnlyInserts() = composing {
        press(voice = false, inserts = true)
        speak(2_000)
        release()
        assertEquals(HoldStage.Finishing, stage)
        deliver("Buy milk")
        press(voice = false, inserts = true)
        speak(2_000)
        release(HoldZone.Text)
        deliver("Buy eggs")
        hold.sendWords()
        assertEquals(listOf("Buy milk", "Buy eggs"), placed)
        assertNothingSent()
    }

    @Test fun impoAndPersonalReceiveWordsAndNeverARecording() = composing {
        press(voice = false)
        assertFalse(hold.view.value.sendsVoice)
        speak(2_000)
        release()
        hold.sendVoice()
        assertEquals(HoldStage.Finishing, stage)
        deliver("What is next?")
        press(voice = false)
        speak(2_000)
        release(HoldZone.Text)
        deliver("And then?")
        hold.sendVoice()
        hold.sendWords()
        assertEquals(listOf("What is next?", "And then?"), texts)
        assertTrue(clips.isEmpty())
        assertTrue(kept.isEmpty())
    }

    @Test fun anInterruptedVoiceMessageWaitsForAChoice() = composing {
        press()
        speak(2_000)
        microphone.interrupted()
        watch()
        assertEquals(HoldStage.Editing, stage)
        assertTrue("finish Interrupted" in dictation.calls)
        deliver("Half a sentence", VoiceStop.Interrupted)
        assertNothingSent()
        hold.sendVoice()
        watch()
        assertEquals("Half a sentence", clips.single().text)
    }

    @Test fun interruptedWordsGoToTheFieldUnsent() = composing {
        press(voice = false)
        speak(2_000)
        hold.interrupted()
        deliver("Half a sentence", VoiceStop.Interrupted)
        assertEquals(listOf("Half a sentence"), placed)
        assertNothingSent()
    }

    @Test fun anInterruptionInTheFirstSecondLeavesNothing() = composing {
        press()
        speak(500)
        hold.interrupted()
        assertEquals(HoldStage.Idle, stage)
        assertTrue(kept.isEmpty())
        assertNothingSent()
    }

    @Test fun failedRecognitionNeverEndsAVoiceMessage() = composing {
        press()
        speak(2_000)
        dictation.problem(VoiceNotice.Rejected)
        speak(2_000)
        assertEquals(HoldStage.Holding, stage)
        release()
        assertEquals(4_000, clips.single().durationMs)
    }

    @Test fun failedRecognitionStillOffersTheOriginalVoice() = composing {
        press()
        speak(2_000)
        release(HoldZone.Text)
        dictation.problem(VoiceNotice.Rejected, heard = "See you")
        watch()
        assertTrue(hold.view.value.settled)
        assertEquals("See you", hold.view.value.words)
        assertFalse("drop" in dictation.calls)
        hold.sendVoice()
        assertTrue("drop" in dictation.calls)
        watch()
        assertNull("half a sentence is not the transcript", clips.single().text)
    }

    @Test fun wordsTypedAfterFailedRecognitionLeaveAsTextOnly() = composing {
        press()
        speak(2_000)
        release(HoldZone.Text)
        dictation.problem(VoiceNotice.Rejected, heard = "See you")
        watch()
        hold.type("See you at seven")
        hold.sendWords()
        assertEquals(listOf("See you at seven"), texts)
        assertTrue(clips.isEmpty())
        assertTrue(kept.isEmpty())
    }

    @Test fun wordsStillBeingRecognizedAreNotTheTranscript() = composing {
        press()
        dictation.view = VoiceInputView(open = true, state = VoiceState(phase = VoicePhase.Recording, committed = "See", interim = " you"))
        speak(2_000)
        release(HoldZone.Text)
        hold.sendVoice()
        assertNull(clips.single().text)
    }

    @Test fun oneTranscriptDoesNotReachTheNextRecording() = composing {
        press()
        speak(2_000)
        release(HoldZone.Text)
        deliver("See you")
        hold.discard()
        press()
        speak(2_000)
        release()
        assertNull(clips.single().text)
    }

    @Test fun offlineWordsStayRecoverable() = composing {
        press(voice = false)
        speak(2_000)
        release()
        dictation.problem(VoiceNotice.Pending)
        watch()
        assertEquals(HoldStage.Finishing, stage)
        repeat((HoldRules.OFFLINE_WAIT_MS / HoldRules.WATCH_MS).toInt() + 1) { watch() }
        assertEquals(HoldStage.Idle, stage)
        assertEquals(listOf(ComposerVoice.strings.savedOffline), notices)
        assertFalse("drop" in dictation.calls)
        assertNothingSent()
    }

    @Test fun aDeniedMicrophoneClosesTheScreen() = composing {
        press()
        dictation.problem(VoiceNotice.Microphone)
        watch()
        assertEquals(HoldStage.Idle, stage)
        assertEquals(listOf(ComposerVoice.strings.microphoneDenied), notices)
        dictation.begins = false
        assertFalse(hold.begin(target(voice = true, inserts = false)))
        assertFalse(hold.tape.running.value)
    }

    @Test fun leavingKeepsAVoiceRecordingForItsOwnGroup() = composing {
        press()
        speak(2_000)
        hold.leave()
        assertEquals(2_000, kept.single().durationMs)
        assertNull(kept.single().text)
        kept.clear()

        press()
        speak(2_000)
        release(HoldZone.Text)
        deliver("See you")
        hold.leave()
        assertEquals("See you", kept.single().text)
        kept.clear()

        press()
        speak(2_000)
        hold.move(HoldZone.Cancel)
        hold.leave()
        assertTrue(kept.isEmpty())
        assertNothingSent()
    }

    @Test fun nothingReachesAConversationThatIsNoLongerCurrent() = composing {
        press()
        speak(2_000)
        current = false
        release()
        assertNothingSent()
        assertEquals("the audio is not lost", 1, kept.size)

        press(voice = false)
        speak(2_000)
        release()
        val failure = try { hold.delivered("What is next?", null); null } catch (stopped: CancellationException) { stopped }
        assertNotNull(failure)
        assertEquals(listOf(ComposerVoice.CHANGED), notices)
        assertNothingSent()
        assertTrue(placed.isEmpty())
    }

    @Test fun aSecondPressWaitsForTheFirst() = composing {
        press()
        speak(2_000)
        assertFalse(hold.begin(target(voice = false, inserts = false)))
        release()
        assertEquals(1, clips.size)
    }

    @Test fun theWaveGrowsFromItsMiddleAndRestsInSilence() {
        assertEquals(List(5) { VoiceWaveform.REST }, VoiceWaveform.heights(emptyList(), 5))
        val wave = VoiceWaveform.heights(listOf(.2f, .5f, 1f), 5)
        assertEquals("the newest sound is in the middle", VoiceWaveform.REST + VoiceWaveform.SWING, wave[2], .01f)
        assertEquals(wave, wave.reversed())
        assertTrue(wave[2] > wave[1] && wave[1] > wave[0])
    }

    @Test fun theHoldScreenStaysReadableInBothAppearances() {
        fun contrast(a: Color, b: Color) = listOf(a.copy(alpha = 1f).luminance(), b.copy(alpha = 1f).luminance()).sorted().let { (it[1] + .05f) / (it[0] + .05f) }
        for (colors in listOf(LightImpoColors, DarkImpoColors)) {
            for (background in listOf(colors.paper, colors.raisedPaper)) {
                assertTrue(contrast(colors.ink, background) >= 7f)
                assertTrue(contrast(colors.muted, background) >= 4.5f)
            }
            assertTrue(contrast(colors.forest, colors.raisedPaper) >= 3f)
            assertTrue(contrast(colors.destructive, colors.raisedPaper) >= 3f)
            assertTrue(contrast(colors.onForest, colors.forest) >= 3f)
            assertTrue(contrast(colors.onDestructive, colors.destructive) >= 3f)
        }
    }
}
