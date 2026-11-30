package ai.impo.nativebridge

import ai.impo.client.ConversationSession
import ai.impo.client.ImpoClient
import ai.impo.client.MemoryConversationOutboxStore
import ai.impo.client.StaticTokenProvider
import com.nomoat.voiceinput.VoiceMode
import com.nomoat.voiceinput.VoiceStop
import com.nomoat.voiceinput.ui.VoiceTextInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ComposerVoiceTest {
    private val gates = mutableListOf<ComposerVoiceGate>()

    @After fun releaseTheMicrophone() { gates.forEach { it.close() } }

    private fun gate(blocked: () -> String? = { null }, beforeCapture: () -> Unit = {}) = ComposerVoiceGate(blocked, beforeCapture).also(gates::add)

    private fun info(mode: VoiceMode, stoppedBy: VoiceStop? = null) = VoiceTextInfo("raw", false, "s", mode, stoppedBy)

    @Test fun theStreamUrlFollowsTheApiBaseUrl() {
        assertEquals("wss://api.impo.ai/api/v1/voice/stream", ComposerVoice.streamUrl("https://api.impo.ai"))
        assertEquals("wss://api.impo.ai/api/v1/voice/stream", ComposerVoice.streamUrl("https://api.impo.ai/"))
        assertEquals("ws://10.0.2.2:8787/api/v1/voice/stream", ComposerVoice.streamUrl("http://10.0.2.2:8787"))
        assertEquals("wss://example.com/impo/api/v1/voice/stream", ComposerVoice.streamUrl(" HTTPS://example.com/impo// "))
        assertNull(ComposerVoice.streamUrl("ftp://example.com"))
        assertNull(ComposerVoice.streamUrl("https://"))
        assertNull(ComposerVoice.streamUrl(""))
    }

    @Test fun languagesAreTheDeviceLocalesWithoutExtensionsAndAtMostFour() {
        assertEquals(listOf("zh-Hans-CN", "en-US", "ja", "fr-FR"),
            ComposerVoice.languages(listOf("zh-Hans-CN", "en-US-u-fw-mon", "EN-us", "", "und-x-private", "ja", "fr_FR", "de-DE")))
        assertEquals(emptyList<String>(), ComposerVoice.languages(listOf("x-klingon", "1")))
    }

    @Test fun aReleasedVoiceModeHoldSendsAndEverythingElseGoesToTheField() {
        assertTrue(ComposerVoice.sends(info(VoiceMode.Hold), null))
        assertTrue(ComposerVoice.sends(info(VoiceMode.Hold), "an earlier field hold"))
        assertFalse(ComposerVoice.sends(info(VoiceMode.Hold, VoiceStop.Interrupted), null))
        assertFalse(ComposerVoice.sends(info(VoiceMode.Hold, VoiceStop.Limit), null))
        assertFalse(ComposerVoice.sends(info(VoiceMode.Hold, VoiceStop.Silence), null))
        assertFalse(ComposerVoice.sends(info(VoiceMode.HandsFree, VoiceStop.Silence), null))
        assertFalse(ComposerVoice.sends(info(VoiceMode.HandsFree), null))
        assertFalse(ComposerVoice.sends(info(VoiceMode.Restore), null))
        assertFalse(ComposerVoice.sends(info(VoiceMode.Undecided), null))
    }

    @Test fun aTextModeHoldOnTheFieldNeverSends() {
        VoiceMode.entries.forEach { mode ->
            assertFalse(mode.name, ComposerVoice.sends(info(mode), "s"))
            VoiceStop.entries.forEach { stop -> assertFalse("$mode $stop", ComposerVoice.sends(info(mode, stop), "s")) }
        }
    }

    @Test fun theHoldHintSaysSendInVoiceModeAndInsertInTextMode() {
        assertEquals("Release to send · Slide up to cancel", ComposerVoice.panelStrings(fromField = false).holdHint)
        assertEquals("Release to insert · Slide up to cancel", ComposerVoice.panelStrings(fromField = true).holdHint)
        assertEquals(ComposerVoice.strings.copy(holdHint = "Release to insert · Slide up to cancel"), ComposerVoice.fieldStrings)
        assertEquals(ComposerVoice.EMPTY, ComposerVoice.panelStrings(fromField = true).emptyResult)
        assertEquals("Tap Done when you finish", ComposerVoice.panelStrings(fromField = true).tapHint)
    }

    @Test fun theAgentIsAddressedOnceAndDraftsJoinByScript() {
        assertEquals("@Impo what is on today", ComposerVoice.addressed("what is on today", "Impo"))
        assertEquals("ask @impo later", ComposerVoice.addressed("ask @impo later", "Impo"))
        assertEquals("plain", ComposerVoice.addressed("plain", null))
        assertEquals("Buy milk and eggs", ComposerVoice.draft("Buy milk  ", "and eggs"))
        assertEquals("买牛奶和鸡蛋", ComposerVoice.draft("买牛奶", "和鸡蛋"))
        assertEquals("Hello.", ComposerVoice.draft("", " Hello. "))
    }

    @Test fun targetsSeparateAccountsAndComposers() {
        assertEquals("u1/chat/main", ComposerVoice.target("u1", "chat", ComposerVoice.conversation(null)))
        assertEquals("u1/task/t1", ComposerVoice.target("u1", "task", ComposerVoice.conversation("t1")))
        assertEquals("u1/newTask/new", ComposerVoice.target("u1", "newTask", ComposerVoice.NEW_TASK))
        assertNotEquals(ComposerVoice.target("u1", "chat", ComposerVoice.MAIN_CHAT), ComposerVoice.target("u1:family", "chat", ComposerVoice.MAIN_CHAT))
    }

    @Test fun aConversationKeepsItsTargetInANewProcessAndConversationsDiffer() {
        val scope = CoroutineScope(Job())
        try {
            val client = ImpoClient("https://api.invalid", StaticTokenProvider("synthetic", "alice"))
            fun session(taskId: String?) = ConversationSession(client, "alice", taskId, MemoryConversationOutboxStore(), scope)
            fun target(session: ConversationSession) = ComposerVoice.target("alice", if (session.taskId == null) "chat" else "task", ComposerVoice.conversation(session.taskId))
            val before = session("t1")
            val after = session("t1")
            assertNotSame(before, after)
            assertEquals(target(before), target(after))
            assertEquals(target(session(null)), target(session(null)))
            assertNotEquals(target(session("t1")), target(session("t2")))
            assertNotEquals(target(session(null)), target(session("t1")))
            listOf(before, after, session(null)).forEach { assertFalse(target(it), target(it).contains("@") || target(it).contains("ConversationSession")) }
        } finally {
            scope.cancel()
        }
    }

    @Test fun theGateStopsReadAloudThenHoldsTheMicrophoneUntilClosed() {
        val order = mutableListOf<String>()
        val first = gate(beforeCapture = { order += "stop read aloud" })
        assertNull(first.open())
        assertEquals(listOf("stop read aloud"), order)
        assertTrue(first.holding && VoiceMicrophone.inUse.value)
        assertEquals(ComposerVoiceGate.MICROPHONE_BUSY, gate().open())
        assertNull(first.open())
        first.close()
        assertFalse(first.holding || VoiceMicrophone.inUse.value)
        val second = gate()
        assertNull(second.open())
        second.close()
    }

    @Test fun aBlockedGateLeavesReadAloudAndTheMicrophoneAlone() {
        var stopped = false
        val blocked = gate(blocked = { "Rewind is using the microphone." }, beforeCapture = { stopped = true })
        assertEquals("Rewind is using the microphone.", blocked.open())
        assertFalse(stopped || blocked.holding || VoiceMicrophone.inUse.value)
    }
}
