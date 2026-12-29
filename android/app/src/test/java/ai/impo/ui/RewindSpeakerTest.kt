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

    @Test fun anonymousVoicesStayUnknownUntilTheSessionPassIsDone() {
        for (status in listOf("pending", "running", "failed")) {
            for (speaker in listOf("spk:0", "spk:1", null, "S?", "S0", "S1")) {
                assertEquals("$status / $speaker", "Unknown speaker", speakerName(source(speaker), session(status)))
            }
        }
        assertEquals("Unknown speaker", speakerName(source("spk:0"), null))
        val stale = session("failed").copy(speakerLabels = EchoSpeakerLabels(1, 1, listOf(EchoSpeakerLabel("S0", displayName = "Speaker 1"))))
        assertEquals("Unknown speaker", speakerName(source("S0"), stale))
    }

    @Test fun finalLabelsKeepTheirNumberAndUnknownDoesNotBecomeSpeakerOne() {
        val done = session("done")
        for ((speaker, expected) in listOf("spk:0" to "Speaker 1", "spk:1" to "Speaker 2", "S0" to "Speaker 1", "S1" to "Speaker 2", "S10" to "Speaker 11", null to "Unknown speaker", "S?" to "Unknown speaker")) {
            assertEquals(speaker, expected, speakerName(source(speaker), done))
        }
        val reordered = done.copy(speakerLabels = EchoSpeakerLabels(1, 1, listOf(EchoSpeakerLabel("S1"), EchoSpeakerLabel("S0"))))
        assertEquals("Speaker 2", speakerName(source("S1"), reordered))
        assertEquals("Unknown speaker", speakerName(source("invalid"), done))
    }

    @Test fun explicitNamesAndConfirmedSelfSurviveEveryPassState() {
        for (status in listOf("pending", "failed", "done")) {
            val session = session(status)
            assertEquals("Alice", speakerName(source("S0").copy(speakerName = "Alice", isSelf = true), session))
            assertEquals("You", speakerName(source("spk:0").copy(isSelf = true), session))
            val named = session.copy(speakerLabels = EchoSpeakerLabels(1, 1, listOf(EchoSpeakerLabel("S0", name = "Saved name", displayName = "Speaker 1"))))
            assertEquals("Saved name", speakerName(source("S0"), named))
        }
    }
}
