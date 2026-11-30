package ai.impo.ui

import ai.impo.client.*
import org.junit.Assert.*
import org.junit.Test

class RewindReadingTest {
    private fun source(id: String, text: String, speaker: String = "S0", recording: String = "r") = EchoNoteSource(
        id = id, recordingId = recording, speaker = speaker, isSelf = false, excludedFromMemory = false, text = text, startedAt = "2026-11-10T00:00:00Z", endedAt = "2026-11-10T00:00:01Z", timePrecision = "utterance")
    private fun session(vararg sources: EchoNoteSource) = EchoSession(id = "s", startedAt = "2026-11-10T00:00:00Z", status = "summarized", speakers = EchoSessionSpeakers("done"), transcription = sources.toList())
    @Test fun listAndDetailNameWhoRecordedSomeoneElsesFamilyRewind() {
        val other = ProtocolJson.decodeFromString(EchoSession.serializer(), """{"id":"r","startedAt":"2026-11-10T07:35:00Z","endedAt":"2026-11-10T07:39:46Z","status":"summarized",
            "author":{"kind":"member","userId":"u","name":"jian cai","imageUrl":null,"self":false}}""")
        val time = rewindClock(other.startedAt)
        assertEquals("$time · 4m 46s · Recorded by jian cai", rewindCaption(other))
        val span = rewindSpan(other.startedAt, other.endedAt)!!
        assertEquals("$span · Recorded by jian cai", rewindHeaderLine(span, other.author))
        // The reader's own Family Rewind and a Personal one: no label in the list or the detail.
        for (author in listOf(MessageAuthor("Ada", true, "member", "a"), null)) {
            val session = other.copy(author = author)
            assertEquals("$time · 4m 46s", rewindCaption(session))
            assertEquals(span, rewindHeaderLine(span, session.author))
        }
    }

    @Test fun recordingDurationUsesElapsedTimeAndDoesNotInventMissingData() {
        assertEquals("3h 5m", recordingDuration("2026-11-10T00:00:00Z", "2026-11-10T03:05:00Z"))
        assertEquals("1m 2s", recordingDuration("2026-11-10T00:00:00Z", "2026-11-10T00:01:02Z"))
        assertNull(recordingDuration("invalid", "invalid")); assertNull(recordingDuration("2026-11-10T00:00:00Z", null))
        assertNull(recordingDuration("2026-11-10T01:00:00Z", "2026-11-10T00:00:00Z"))
    }
    @Test fun paragraphsKeepWordsExplicitBreaksAndSpeakerChanges() {
        val value = session(source("a", "Hello."), source("b", "More words.\n\nAnother paragraph."), source("c", "Reply.", "S1"))
        assertEquals(listOf("Hello. More words.", "Another paragraph.", "Reply."), transcriptParagraphs(value).map { it.text })
        assertEquals(listOf(true, false, true), transcriptParagraphs(value).map { it.showSpeaker })
        assertEquals("Speaker 1:\nHello. More words.\n\nAnother paragraph.\n\nSpeaker 2:\nReply.", transcriptPlainText(value))
    }
    @Test fun batchLabelsStayLocalAndLongUnicodeTextIsPreserved() {
        val local = session(source("a", "Hello.", "A", "r1"), source("b", "Next.", "A", "r2")).copy(speakers = EchoSessionSpeakers("pending"))
        assertEquals(2, transcriptParagraphs(local).size)
        val original = "这是原文🙂。".repeat(100)
        val paragraphs = transcriptParagraphs(session(source("a", original)))
        assertTrue(paragraphs.size > 1); assertEquals(original, paragraphs.joinToString("") { it.text })
    }
}
