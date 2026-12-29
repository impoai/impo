package ai.impo.ui

import ai.impo.client.EchoSession
import ai.impo.client.EchoSessionSpeakers
import org.junit.Assert.*
import org.junit.Test

class RewindCompletionTest {
    @get:org.junit.Rule val translations: org.junit.rules.TestRule = ai.impo.TestAppCatalog()
    @Test fun incompleteEmptyIsVisibleAndMissingAudioIsReportedAsNotSaved() {
        val session = EchoSession(id = "s", startedAt = "t", status = "empty", missingBatchCount = 2)
        assertTrue(rewindVisible(session)); assertTrue(rewindSourceIncomplete(session))
        assertEquals(listOf("Some audio didn't reach Impo and wasn't saved."), rewindCompletionMessages(session))
        assertEquals("No transcription is available yet.", rewindEmptyText(session))
        assertTrue(rewindVisible(session.copy(missingBatchCount = null, transcriptionIncomplete = true)))
        assertFalse(rewindVisible(session.copy(missingBatchCount = null)))
    }
    @Test fun sourceAndChapterFailuresHaveIndependentMessagesAndNothingAsksToSyncOrRetry() {
        val session = EchoSession(id = "s", startedAt = "t", status = "summarized", chaptersIncomplete = true,
            speakers = EchoSessionSpeakers("fallback", fallbackReason = "empty_second_pass"))
        assertFalse(rewindSourceIncomplete(session)); assertEquals(1, rewindCompletionMessages(session).size)
        assertEquals(2, rewindCompletionMessages(session.copy(transcriptionIncomplete = true)).size)
        assertTrue(rewindCompletionMessages(session.copy(transcriptionIncomplete = true)).first().contains("couldn't be transcribed"))
        for (variant in listOf(session, session.copy(transcriptionIncomplete = true), session.copy(missingBatchCount = 2)))
            assertFalse(Regex("sync|retry|speaker", RegexOption.IGNORE_CASE).containsMatchIn(rewindCompletionMessages(variant).joinToString(" ")))
    }
}
