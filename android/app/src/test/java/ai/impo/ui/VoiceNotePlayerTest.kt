package ai.impo.ui

import ai.impo.client.ConversationMessage
import ai.impo.client.MessageAuthor
import ai.impo.client.OutgoingAttachment
import ai.impo.client.OutgoingAttachments
import ai.impo.client.OutgoingDelivery
import ai.impo.client.OutgoingMessage
import ai.impo.client.ProtocolJson
import ai.impo.client.VoiceClip
import ai.impo.client.VoiceDelivery
import ai.impo.client.VoiceNote
import ai.impo.client.VoiceRecording
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class VoiceNotePlayerTest {
    private class Sound : VoiceNoteSound {
        val played = mutableListOf<String>()
        var plays = true
        var stops = 0
        lateinit var started: () -> Unit
        lateinit var ended: () -> Unit
        lateinit var lost: () -> Unit
        lateinit var failed: () -> Unit
        override fun play(audio: ByteArray, started: () -> Unit, ended: () -> Unit, lost: () -> Unit, failed: () -> Unit): Boolean {
            played += audio.decodeToString()
            this.started = started; this.ended = ended; this.lost = lost; this.failed = failed
            return plays
        }
        override fun stop() { stops++ }
    }

    private class Heard(var ids: List<String> = emptyList()) : HeardVoices {
        override fun load() = ids
        override fun save(ids: List<String>) { this.ids = ids }
    }

    private class Chat(private val test: TestScope, val store: Heard = Heard()) {
        val sound = Sound()
        val microphone = MutableStateFlow(false)
        var quiets = 0
        var place = "smiths"
        val player = VoiceNotePlayer(test.backgroundScope, sound, store, microphone, place = { place }) { quiets++ }
        val state get() = player.state.value
        fun tap(item: VoiceNoteItem, load: suspend (VoiceNoteItem) -> ByteArray = { it.key.encodeToByteArray() }) {
            player.toggle(item, load)
            settle()
        }
        fun settle() = test.runCurrent()
        fun start() { sound.started(); settle() }
        fun end() { sound.ended(); settle() }
    }

    private fun note(name: String) = VoiceNote("upload_$name", 3_000, "audio/mp4", 4)
    private fun theirs(name: String) = VoiceNoteItem(name, 3_000, note(name), null, fromOthers = true)
    private val recording = VoiceRecording(OutgoingAttachments("origin", "smiths", listOf(OutgoingAttachment("file", "voice.wav", "audio/wav", 4))), 2_400)
    private fun mine(name: String) = theirs(name).copy(fromOthers = false)
    private fun chatting(act: suspend Chat.() -> Unit) = runTest { Chat(this).act() }

    @Test fun aTapPlaysAndASecondTapStops() = chatting {
        tap(theirs("a"))
        assertEquals("a", state.loading)
        assertFalse("it is unheard until it plays", state.heard(theirs("a")))
        start()
        assertEquals("a", state.playing)
        assertNull(state.loading)
        assertTrue(state.heard(theirs("a")))
        assertEquals(listOf("upload_a"), store.ids)
        assertEquals("read aloud stops", 1, quiets)
        tap(theirs("a"))
        assertNull(state.playing)
        assertEquals(listOf("a"), sound.played)
    }

    @Test fun anUnheardMessageGoesOnToTheNextUnheardOne() = chatting {
        player.items = listOf(theirs("a"), mine("b"), theirs("c"), theirs("d"))
        tap(theirs("c")); start(); player.stop()
        tap(theirs("a")); start(); end()
        assertEquals("c is heard and b is the reader's own", listOf("c", "a", "d"), sound.played)
        start(); end()
        assertNull(state.playing)
        assertEquals(3, sound.played.size)
    }

    @Test fun aHeardOrOwnMessagePlaysAlone() = chatting {
        player.items = listOf(theirs("a"), mine("b"), theirs("c"))
        tap(mine("b")); start(); end()
        assertEquals(listOf("b"), sound.played)
        assertEquals(emptyList<String>(), store.ids)
        tap(theirs("a")); start(); player.stop()
        tap(theirs("a")); start(); end()
        assertEquals(listOf("b", "a", "a"), sound.played)
    }

    @Test fun anotherSoundOrARecordingEndsTheRun() = chatting {
        player.items = listOf(theirs("a"), theirs("b"))
        tap(theirs("a")); start()
        sound.lost()
        assertNull(state.playing)
        tap(theirs("b")); start()
        microphone.value = true
        settle()
        assertNull(state.playing)
        tap(theirs("b"))
        assertEquals("nothing plays into a recording", listOf("a", "b"), sound.played)
    }

    @Test fun aLateDownloadChangesNothingAfterAStop() = chatting {
        val download = CompletableDeferred<ByteArray>()
        tap(theirs("a")) { download.await() }
        player.stop()
        download.complete(byteArrayOf(1))
        tap(theirs("b"))
        assertEquals(listOf("b"), sound.played)
        val stale = sound.ended
        tap(theirs("c")); start()
        stale()
        assertEquals("c", state.playing)
    }

    @Test fun aLateDownloadOfTheOldGroupNeverPlays() = chatting {
        val download = CompletableDeferred<ByteArray>()
        tap(theirs("a")) { download.await() }
        place = "joneses"
        download.complete(byteArrayOf(1))
        settle()
        assertTrue(sound.played.isEmpty())
        assertNull(state.loading)
        assertNull(state.failed)
    }

    @Test fun aFailedDownloadOfTheOldGroupShowsNothing() = chatting {
        val download = CompletableDeferred<ByteArray>()
        tap(theirs("a")) { download.await() }
        place = "joneses"
        download.completeExceptionally(IOException("offline"))
        settle()
        assertNull(state.failed)
        assertNull(state.loading)
    }

    @Test fun aSwitchEndsTheRunOfTheOldGroup() = chatting {
        player.items = listOf(theirs("a"), theirs("b"))
        tap(theirs("a"))
        place = "joneses"
        start()
        assertNull("sound that was only prepared does not begin", state.playing)
        assertTrue(store.ids.isEmpty())
        place = "smiths"
        tap(theirs("a")); start()
        place = "joneses"
        end()
        assertNull(state.playing)
        assertEquals(listOf("a", "a"), sound.played)
    }

    @Test fun aFailureShowsOnItsMessageAndCanBeRetried() = chatting {
        tap(theirs("a")) { throw IOException("offline") }
        assertEquals("a", state.failed)
        assertFalse(state.heard(theirs("a")))
        tap(theirs("a"))
        assertNull(state.failed)
        sound.failed()
        assertEquals("a", state.failed)
        sound.plays = false
        tap(theirs("b"))
        assertEquals("b", state.failed)
        assertNull(state.loading)
    }

    @Test fun heardMessagesStayHeardUpToALimit() = runTest {
        val store = Heard(List(VoiceNotePlayer.HEARD_LIMIT) { "upload_$it" })
        val chat = Chat(this, store)
        assertTrue(chat.state.heard(theirs("0")))
        chat.tap(theirs("new"))
        chat.start()
        assertEquals(VoiceNotePlayer.HEARD_LIMIT, store.ids.size)
        assertEquals("upload_new", store.ids.last())
        assertFalse("upload_0" in store.ids)
    }

    @Test fun convertToTextTogglesItsOwnMessage() = chatting {
        player.toggleText("a")
        player.toggleText("b")
        player.toggleText("a")
        assertEquals(setOf("b"), state.texts)
    }

    @Test fun aRowIsAVoiceMessageWhileItHasAPartOrItsOwnClip() {
        val part = """{"type":"data-impo-voice","data":{"fileId":"upload_a","durationMs":3200,"mediaType":"audio/mp4","sizeBytes":4}}"""
        fun message(parts: String) = ProtocolJson.decodeFromString<ConversationMessage>(
            """{"id":"m","role":"user","sequence":1,"text":"Hello","status":"completed","parts":[$parts]}""")
        val saved = checkNotNull(VoiceNoteItem.of("row", message(part), null, null))
        assertEquals(3_200, saved.durationMs)
        assertFalse(saved.fromOthers)
        val clip = VoiceClip.of(byteArrayOf(7), 1_500)
        val sending = OutgoingMessage(OutgoingDelivery("scope", "client", "Hello"), null, emptyList(), voice = clip)
        assertEquals(1_500, VoiceNoteItem.of("row", message(""), sending, null)?.durationMs)
        val waiting = OutgoingMessage(OutgoingDelivery("scope", "client", "Hello"), null, emptyList(), recording = recording)
        val local = checkNotNull(VoiceNoteItem.of("row", message(""), waiting, null))
        assertEquals("it is a voice message before it is encoded", 2_400, local.durationMs)
        assertFalse(local.unsaved)
        val unsaved = waiting.copy(delivery = waiting.delivery.copy(phase = "failed", failureCode = VoiceDelivery.UNSAVED, retryable = true))
        assertTrue(checkNotNull(VoiceNoteItem.of("row", message(""), unsaved, null)).unsaved)
        assertNull("old voice messages stay text", VoiceNoteItem.of("row", message("").copy(spoken = true), null, null))
        assertNull(VoiceNoteItem.of("row", message(part).copy(role = "assistant"), null, null))
    }

    @Test fun anOwnClipPlaysWithoutADownload() = runTest {
        val clip = VoiceClip.of("mine".encodeToByteArray(), 1_500)
        val item = mine("a").copy(clip = clip)
        assertEquals("mine", voiceNoteAudio(item, { error("No recording") }) { error("No download") }.decodeToString())
        val waiting = VoiceNoteItem("c", 2_400, null, null, fromOthers = false, recording)
        assertEquals("waiting", voiceNoteAudio(waiting, { assertEquals(recording, it); "waiting".encodeToByteArray() }) { error("No download") }.decodeToString())
        val file = File.createTempFile("impo-voice", ".m4a")
        try {
            file.writeText("theirs")
            assertEquals("theirs", voiceNoteAudio(theirs("b"), { error("No recording") }) { assertEquals("upload_b", it.fileId); file }.decodeToString())
        } finally { file.delete() }
    }

    @Test fun theBubbleGrowsWithTheMessage() {
        assertEquals(76f, voiceNoteWidth(500), .01f)
        assertEquals(210f, voiceNoteWidth(60_000), .01f)
        assertTrue(voiceNoteWidth(5_000) < voiceNoteWidth(20_000))
        assertEquals(listOf(1, 3, 60), listOf(300, 3_200, 59_900).map(::voiceNoteSeconds))
    }

    @Test fun forwardingSendsTheWordsAndNeverTheEmptyMark() {
        val message = ProtocolJson.decodeFromString<ConversationMessage>("""{"id":"m","role":"user","sequence":1,"text":"See you","status":"completed","parts":[
            {"type":"data-impo-voice","data":{"fileId":"upload_a","durationMs":3200,"mediaType":"audio/mp4","sizeBytes":4}}]}""")
            .copy(author = MessageAuthor("Ada", self = false))
        fun item(source: ConversationMessage) = forwardItem(ai.impo.client.ConversationRow("row", source), "Impo", "Me", null)
        assertEquals("See you", item(message).text)
        assertTrue(item(message).isSelectable)
        assertFalse(item(message.copy(text = VoiceNote.WORDLESS)).isSelectable)
        assertEquals("a typed microphone is a message", VoiceNote.WORDLESS, item(message.copy(text = VoiceNote.WORDLESS, parts = emptyList())).text)
    }
}
