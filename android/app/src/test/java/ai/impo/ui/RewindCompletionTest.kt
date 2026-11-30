package ai.impo.ui

import ai.impo.client.EchoSession
import ai.impo.client.EchoSessionSpeakers
import org.junit.Assert.*
import org.junit.Test

class RewindCompletionTest {
    @Test fun incompleteEmptyIsVisibleAndMissingAudioHasDeviceGuidance() {
        val session = EchoSession(id = "s", startedAt = "t", status = "empty", missingBatchCount = 2)
        assertTrue(rewindVisible(session)); assertTrue(rewindSourceIncomplete(session))
        assertTrue(rewindCompletionMessages(session).single().contains("device that recorded it"))
        assertEquals("No transcription is available yet.", rewindEmptyText(session))
        assertTrue(rewindVisible(session.copy(missingBatchCount = null, transcriptionIncomplete = true)))
        assertFalse(rewindVisible(session.copy(missingBatchCount = null)))
    }
    @Test fun sourceChapterAndSpeakerFailuresHaveIndependentMessages() {
        val session = EchoSession(id = "s", startedAt = "t", status = "summarized", chaptersIncomplete = true,
            speakers = EchoSessionSpeakers("fallback", fallbackReason = "empty_second_pass"))
        assertFalse(rewindSourceIncomplete(session)); assertEquals(2, rewindCompletionMessages(session).size)
        assertFalse(rewindCompletionMessages(session).joinToString().contains("Sync"))
        assertEquals(3, rewindCompletionMessages(session.copy(transcriptionIncomplete = true)).size)
        assertTrue(rewindCompletionMessages(session.copy(transcriptionIncomplete = true)).first().contains("couldn't be transcribed"))
    }
}
