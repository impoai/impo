package ai.impo.ui

import ai.impo.client.EchoNoteSource
import ai.impo.client.EchoSession
import ai.impo.client.EchoSessionSpeakers
import ai.impo.client.EchoSpeakerLabel
import ai.impo.client.EchoSpeakerLabels
import org.junit.Assert.assertEquals
import org.junit.Test

class RewindSpeakerTest {
    @get:org.junit.Rule val translations: org.junit.rules.TestRule = ai.impo.TestAppCatalog()
    private fun source(speaker: String?) = EchoNoteSource(
        id = "record:u1", recordingId = "record", speaker = speaker, isSelf = false,
        excludedFromMemory = false, text = "Speech", startedAt = "2026-11-05T10:00:00Z",
        endedAt = "2026-11-05T10:00:01Z", timePrecision = "utterance",
    )
    private fun session(status: String) = EchoSession(
        id = "session", startedAt = "2026-11-05T10:00:00Z", status = "ended", speakers = EchoSessionSpeakers(status),
    )

    @Test fun legacyLabelsNeverAppearInCopiedText() {
        for (status in listOf("pending", "running", "failed", "done")) {
            val named = source("S0").copy(speakerName = "Alex", isSelf = true)
            val hidden = source("S1").copy(id = "record:u2", text = "Hidden", excludedFromMemory = true)
            val value = session(status).copy(
                speakerLabels = EchoSpeakerLabels(1, 1, listOf(EchoSpeakerLabel("S0", name = "Alex"))),
                transcription = listOf(named, hidden),
            )
            assertEquals("Speech", transcriptPlainText(value))
            assertEquals(listOf(named), value.readableSources())
        }
    }
}
