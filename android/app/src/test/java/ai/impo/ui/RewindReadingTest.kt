package ai.impo.ui

import ai.impo.AppLocale
import ai.impo.TestAppCatalog
import ai.impo.client.*
import org.junit.Assert.*
import org.junit.Test
import java.util.Locale

class RewindReadingTest {
    @get:org.junit.Rule val translations: org.junit.rules.TestRule = ai.impo.TestAppCatalog()
    private fun source(id: String, text: String, speaker: String = "S0", recording: String = "r") = EchoNoteSource(
        id = id, recordingId = recording, speaker = speaker, isSelf = false, excludedFromMemory = false, text = text, startedAt = "2026-11-10T00:00:00Z", endedAt = "2026-11-10T00:00:01Z", timePrecision = "utterance")
    private fun session(vararg sources: EchoNoteSource) = EchoSession(id = "s", startedAt = "2026-11-10T00:00:00Z", status = "summarized", speakers = EchoSessionSpeakers("done"), transcription = sources.toList())
    @Test fun listAndDetailNameWhoRecordedSomeoneElsesFamilyRewind() {
        val other = ProtocolJson.decodeFromString(EchoSession.serializer(), """{"id":"r","startedAt":"2026-11-10T07:35:00Z","endedAt":"2026-11-10T07:39:46Z","status":"summarized",
            "author":{"kind":"member","userId":"u","name":"jian cai","imageUrl":null,"self":false}}""")
        val time = rewindClock(other.startedAt)
        assertEquals("$time · 4 min, 46 sec · Recorded by jian cai", rewindCaption(other))
        val span = rewindSpan(other.startedAt, other.endedAt)!!
        assertEquals("$span · Recorded by jian cai", rewindHeaderLine(span, other.author))
        // The reader's own Family Rewind and a Personal one: no label in the list or the detail.
        for (author in listOf(MessageAuthor("Ada", true, "member", "a"), null)) {
            val session = other.copy(author = author)
            assertEquals("$time · 4 min, 46 sec", rewindCaption(session))
            assertEquals(span, rewindHeaderLine(span, session.author))
        }
    }

    @Test fun recordingDurationUsesElapsedTimeAndDoesNotInventMissingData() {
        assertEquals("3 hr, 5 min", recordingDuration("2026-11-10T00:00:00Z", "2026-11-10T03:05:00Z"))
        assertEquals("2 hr", recordingDuration("2026-11-10T00:00:00Z", "2026-11-10T02:00:59Z"))
        assertEquals("1 min, 2 sec", recordingDuration("2026-11-10T00:00:00Z", "2026-11-10T00:01:02Z"))
        assertEquals("5 min", recordingDuration("2026-11-10T00:00:00Z", "2026-11-10T00:05:00Z"))
        assertEquals("45 sec", recordingDuration("2026-11-10T00:00:00Z", "2026-11-10T00:00:45Z"))
        AppLocale.catalog = TestAppCatalog(Locale.forLanguageTag("zh-CN"))
        assertEquals(listOf("4分钟46秒", "3小时5分钟"), listOf(recordingDuration("2026-11-10T07:35:00Z", "2026-11-10T07:39:46Z"), recordingDuration("2026-11-10T00:00:00Z", "2026-11-10T03:05:00Z")))
        AppLocale.catalog = TestAppCatalog(Locale.forLanguageTag("zh-TW"))
        assertEquals(listOf("4分鐘46秒", "3小時5分鐘"), listOf(recordingDuration("2026-11-10T07:35:00Z", "2026-11-10T07:39:46Z"), recordingDuration("2026-11-10T00:00:00Z", "2026-11-10T03:05:00Z")))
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
