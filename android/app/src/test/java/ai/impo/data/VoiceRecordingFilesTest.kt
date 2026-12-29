package ai.impo.data

import ai.impo.client.ConversationSession
import ai.impo.client.ImpoClient
import ai.impo.client.MemoryConversationOutboxStore
import ai.impo.client.MissingOutgoingAttachment
import ai.impo.client.OutgoingAttachments
import ai.impo.client.StaticTokenProvider
import ai.impo.client.VoiceRecording
import ai.impo.nativebridge.VoiceWav
import ai.impo.ui.RecordedVoice
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VoiceRecordingFilesTest {
    @get:Rule val folder = TemporaryFolder()
    private val pcm = ByteArray(3_200) { it.toByte() }
    private val wav = VoiceWav.of(pcm)
    private val encoded = mutableListOf<ByteArray>()
    private val root by lazy { folder.newFolder("staging") }
    private val storage by lazy { ChatAttachmentStorage(root) }
    private val files by lazy { VoiceRecordingFiles(storage) { encoded += it; byteArrayOf(7) } }

    private fun recording(ownerId: String = "smiths", text: String? = null, origin: String = "alice"): VoiceRecording {
        val session = ConversationSession(ImpoClient("http://127.0.0.1:9", StaticTokenProvider("jwt", "alice"), true), "alice", store = MemoryConversationOutboxStore(),
            scope = CoroutineScope(Job()))
        return try { GroupVoice(session, origin, ownerId, "$origin|owner:$ownerId").recording(RecordedVoice(wav, 3_200, text)) } finally { session.close() }
    }
    private fun saved() = root.walk().filter(File::isFile).toList()
    private suspend fun assertGone(recording: VoiceRecording) {
        try { files.read(recording); fail("Expected no recording") } catch (_: MissingOutgoingAttachment) {}
    }

    @Test fun theOriginalStaysUntilItIsReleased() = runTest {
        val recording = recording(text = "See you")
        files.save(recording, wav)
        assertArrayEquals(wav, files.read(recording))
        val clip = files.encode(recording)
        assertArrayEquals("the codec receives the samples without the header", pcm, encoded.single())
        assertEquals(3_200, clip.durationMs)
        assertEquals("See you", clip.text)
        assertArrayEquals(byteArrayOf(7), clip.bytes())
        assertArrayEquals("encoding does not remove it", wav, files.read(recording))
        files.release(recording)
        assertTrue(saved().isEmpty())
        assertGone(recording)
    }

    @Test fun oneGroupNeverReadsTheRecordingOfAnother() = runTest {
        val smiths = recording()
        files.save(smiths, wav)
        assertGone(smiths.copy(source = OutgoingAttachments("alice", "joneses", smiths.source.files)))
        assertGone(smiths.copy(source = OutgoingAttachments("bob", "smiths", smiths.source.files)))
        val joneses = recording("joneses")
        files.save(joneses, wav)
        storage.clearSpace("alice", "smiths")
        assertGone(smiths)
        assertArrayEquals(wav, files.read(joneses))
        storage.clearAccount("alice")
        assertGone(joneses)
    }

    @Test fun aRecordingThatCannotBeSavedLeavesNothing() = runTest {
        val recording = recording()
        files.save(recording, wav)
        val target = saved().single()
        files.release(recording)
        assertTrue(File(target, "blocks").mkdirs())
        try { files.save(recording, wav); fail("Expected a storage failure") } catch (_: IOException) {}
        assertTrue(saved().isEmpty())
    }

    @Test fun wordsTheServerWouldRefuseAreLeftToTheServer() {
        assertNull(recording(text = "a".repeat(32_769)).text)
        assertNull(recording(text = "a\u0000b").text)
        assertEquals("See you", recording(text = "See you").text)
    }
}
