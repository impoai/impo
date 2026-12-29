package ai.impo.ui

import ai.impo.client.*
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

class RewindAudioTimelineTest {
    @get:org.junit.Rule val translations: org.junit.rules.TestRule = ai.impo.TestAppCatalog()
    private fun at(clock: String) = Instant.parse("2026-12-01T$clock.000Z").toEpochMilli()
    private fun segment(recording: String, from: String, to: String) = RewindAudioSegment(
        id = "seg-$recording-$from", recordingId = recording, startedAt = "2026-12-01T$from.000Z", endedAt = "2026-12-01T$to.000Z", mimeType = "audio/mp4", url = "https://impo.test/$recording/$from")
    private fun source(id: String, text: String, from: String, to: String, recording: String = "r1", precision: String = "utterance", speaker: String = "S0") = EchoNoteSource(
        id = id, recordingId = recording, speaker = speaker, isSelf = false, excludedFromMemory = false, text = text,
        startedAt = "2026-12-01T$from.000Z", endedAt = "2026-12-01T$to.000Z", timePrecision = precision)
    private fun session(vararg sources: EchoNoteSource) = EchoSession(id = "s", startedAt = "2026-12-01T09:00:00Z", status = "summarized", speakers = EchoSessionSpeakers("done"), transcription = sources.toList())
    private fun spans(session: EchoSession) = rewindParagraphSpans(transcriptParagraphs(session), session.transcription.orEmpty())

    private val timeline = RewindAudioTimeline.of(listOf(
        segment("r1", "09:00:00", "09:05:00"),
        segment("r2", "09:07:00", "09:09:00"),
        segment("r3", "09:09:00", "09:10:30"),
    ))

    @Test fun theTotalIsTheSumOfTheSegmentLengthsAndGapsAreNotCounted() {
        assertEquals(510_000L, timeline.total)
        assertEquals(listOf(0L, 300_000L, 420_000L), timeline.parts.map { it.before })
        assertEquals(listOf(300_000L, 120_000L, 90_000L), timeline.parts.map { it.length })
        assertEquals(0L, RewindAudioTimeline.of(emptyList()).total)
    }

    @Test fun aPositionInASegmentIsItsStartPlusTheOffsetAndNeverSpillsIntoTheNext() {
        assertEquals(at("09:00:00"), timeline.time(RewindAudioPoint(0, 0)))
        assertEquals(at("09:02:30"), timeline.time(RewindAudioPoint(0, 150_000)))
        assertEquals(at("09:07:10"), timeline.time(RewindAudioPoint(1, 10_000)))
        assertEquals("a decoded length over the stated one stops at the segment's end", at("09:05:00"), timeline.time(RewindAudioPoint(0, 301_500)))
        assertEquals(at("09:00:00"), timeline.time(RewindAudioPoint(0, -20)))
        assertNull(timeline.time(RewindAudioPoint(3, 0)))
        assertEquals(150_000L, timeline.elapsed(RewindAudioPoint(0, 150_000)))
        assertEquals(310_000L, timeline.elapsed(RewindAudioPoint(1, 10_000)))
        assertEquals(300_000L, timeline.elapsed(RewindAudioPoint(0, 301_500)))
        assertEquals(510_000L, timeline.elapsed(RewindAudioPoint(2, 90_000)))
    }

    @Test fun seekingToATimeFindsItsSegmentOrStartsTheNextOne() {
        assertEquals(RewindAudioPoint(0, 0), timeline.atTime(at("09:00:00")))
        assertEquals(RewindAudioPoint(0, 150_000), timeline.atTime(at("09:02:30")))
        assertEquals("the end of a segment is not inside it", RewindAudioPoint(1, 0), timeline.atTime(at("09:05:00")))
        assertEquals("removed silence starts the next segment", RewindAudioPoint(1, 0), timeline.atTime(at("09:06:10")))
        assertEquals("before the first segment", RewindAudioPoint(0, 0), timeline.atTime(at("08:30:00")))
        assertEquals("segments that touch", RewindAudioPoint(2, 0), timeline.atTime(at("09:09:00")))
        assertEquals(RewindAudioPoint(2, 89_000), timeline.atTime(at("09:10:29")))
        assertNull("after the last segment there is nothing to play", timeline.atTime(at("09:10:30")))
        assertNull(RewindAudioTimeline.of(emptyList()).atTime(at("09:00:00")))
    }

    @Test fun theScrubberMapsElapsedSpeechToASegmentAndBack() {
        assertEquals(RewindAudioPoint(0, 0), timeline.atElapsed(0))
        assertEquals(RewindAudioPoint(0, 299_999), timeline.atElapsed(299_999))
        assertEquals(RewindAudioPoint(1, 0), timeline.atElapsed(300_000))
        assertEquals(RewindAudioPoint(2, 30_000), timeline.atElapsed(450_000))
        assertEquals(RewindAudioPoint(2, 90_000), timeline.atElapsed(510_000))
        assertEquals(RewindAudioPoint(2, 90_000), timeline.atElapsed(900_000))
        assertEquals(RewindAudioPoint(0, 0), timeline.atElapsed(-15_000))
        assertNull(RewindAudioTimeline.of(emptyList()).atElapsed(0))
        for (elapsed in listOf(0L, 15_000L, 299_000L, 300_000L, 419_999L, 420_000L, 509_000L))
            assertEquals(elapsed, timeline.elapsed(timeline.atElapsed(elapsed)!!))
        val back = timeline.atElapsed(timeline.elapsed(RewindAudioPoint(1, 5_000)) - 15_000)
        assertEquals("15 seconds back crosses the removed silence", RewindAudioPoint(0, 290_000), back)
        assertEquals(at("09:04:50"), timeline.time(back!!))
    }

    @Test fun segmentsWithUnreadableOrEmptyTimesAreLeftOut() {
        val value = RewindAudioTimeline.of(listOf(
            segment("r1", "09:00:00", "09:01:00"),
            RewindAudioSegment("x", "r2", "soon", "later", "audio/mp4", "https://impo.test/x"),
            segment("r3", "09:03:00", "09:03:00"),
            segment("r4", "09:04:00", "09:05:00"),
        ))
        assertEquals(listOf("r1", "r4"), value.parts.map { it.recordingId })
        assertEquals(120_000L, value.total)
        assertEquals(RewindAudioPoint(1, 0), value.atRecording("r4"))
        assertNull(value.atRecording("r2"))
    }

    @Test fun aParagraphStartsAtItsFirstSourceAndEndsWithItsLast() {
        val value = session(
            source("a", "Good morning.", "09:00:10", "09:00:14"),
            source("b", "Shall we start?", "09:00:20", "09:00:25"),
            source("c", "Yes.", "09:00:30", "09:00:32", speaker = "S1"),
        )
        val result = spans(value)
        assertEquals(listOf("a:0", "c:0"), result.map { it.id })
        assertEquals(at("09:00:10"), result[0].start); assertEquals(at("09:00:25"), result[0].end)
        assertEquals(at("09:00:30"), result[1].start); assertEquals(at("09:00:32"), result[1].end)
        assertTrue(result.none { it.wholeRecording })
        assertEquals(RewindAudioPoint(0, 10_000), timeline.seekPoint(result[0]))
        assertEquals(RewindAudioPoint(0, 30_000), timeline.seekPoint(result[1]))
    }

    @Test fun theHighlightIsTheParagraphBeingSpokenOrTheLastOneStarted() {
        val result = spans(session(
            source("a", "Good morning.", "09:00:10", "09:00:14"),
            source("b", "Yes.", "09:00:30", "09:00:32", speaker = "S1"),
            source("c", "After the break.", "09:07:05", "09:07:20"),
        ))
        assertNull("nothing was said yet", rewindHighlight(result, at("09:00:00")))
        assertEquals(0, rewindHighlight(result, at("09:00:10")))
        assertEquals(0, rewindHighlight(result, at("09:00:13")))
        assertEquals("between two paragraphs the earlier one stays", 0, rewindHighlight(result, at("09:00:20")))
        assertEquals(1, rewindHighlight(result, at("09:00:31")))
        assertEquals(1, rewindHighlight(result, at("09:04:59")))
        assertEquals(2, rewindHighlight(result, at("09:07:05")))
        assertEquals(2, rewindHighlight(result, at("09:10:00")))
        assertNull(rewindHighlight(emptyList(), at("09:00:10")))
    }

    @Test fun aSourceSplitIntoParagraphsHighlightsItsFirstWhileSpokenAndItsLastAfter() {
        val result = spans(session(
            source("a", "First part.\n\nSecond part.", "09:00:10", "09:00:20"),
            source("b", "Later.", "09:02:00", "09:02:05", speaker = "S1"),
        ))
        assertEquals(listOf("a:0", "a:1", "b:0"), result.map { it.id })
        assertEquals(result[0].start, result[1].start)
        assertEquals(0, rewindHighlight(result, at("09:00:15")))
        assertEquals(1, rewindHighlight(result, at("09:01:00")))
        assertEquals(RewindAudioPoint(0, 10_000), timeline.seekPoint(result[1]))
    }

    @Test fun aSourceTimedByItsRecordingSeeksToThatRecordingsFirstSegment() {
        val value = RewindAudioTimeline.of(listOf(
            segment("r1", "09:00:00", "09:05:00"),
            segment("r2", "09:07:30", "09:08:00"),
            segment("r2", "09:08:10", "09:09:00"),
        ))
        val result = spans(session(
            source("a", "Hello.", "09:00:10", "09:00:14"),
            source("b", "Whole recording.", "09:07:00", "09:09:00", recording = "r2", precision = "recording", speaker = "S1"),
            source("c", "Recording without audio.", "09:20:00", "09:21:00", recording = "r9", precision = "recording", speaker = "S2"),
            source("d", "Before any audio of its recording.", "09:06:00", "09:06:30", recording = "r8", precision = "recording", speaker = "S3"),
        ))
        assertEquals(listOf(false, true, true, true), result.map { it.wholeRecording })
        assertEquals(RewindAudioPoint(1, 0), value.seekPoint(result[1]))
        assertNull("no segment of that recording and none after its time", value.seekPoint(result[2]))
        assertEquals("without a segment of its own it falls back to its time", RewindAudioPoint(1, 0), value.seekPoint(result[3]))
        assertEquals(1, rewindHighlight(result, at("09:08:30")))
    }

    @Test fun aRewindLinkOpensTheTranscriptAtItsMoment() {
        assertEquals("echo-transcript/s1?at=1796121727000", rewindTranscriptRoute(RewindLink("s1", Instant.parse("2026-12-01T10:42:07Z"))))
        assertEquals("echo-transcript/s1", rewindTranscriptRoute(RewindLink("s1", null)))
        assertEquals("chat", SpaceNavigation.route(rewindTranscriptRoute(RewindLink("s1", Instant.parse("2026-12-01T10:42:07Z"))), family = true))
    }

    @Test fun thePlayerClockUsesTheRewindsTimeZoneAndThePhonesOnlyWithoutOne() {
        val phone = ZoneId.of("America/Los_Angeles")
        assertEquals(ZoneId.of("Asia/Shanghai"), rewindAudioZone("Asia/Shanghai", phone))
        assertEquals(ZoneId.of("Asia/Shanghai"), rewindAudioZone(" Asia/Shanghai ", phone))
        assertEquals(ZoneId.of("UTC"), rewindAudioZone("UTC", phone))
        assertEquals(18, Instant.parse("2026-12-01T10:42:07Z").atZone(rewindAudioZone("Asia/Shanghai", phone)).hour)
        for (missing in listOf(null, "", "  ", "Mars/Olympus", "not a zone")) assertEquals(missing, phone, rewindAudioZone(missing, phone))
        assertEquals(ZoneId.systemDefault(), rewindAudioZone(null))
    }

    @Test fun aParagraphWithAnUnreadableTimeIsNotPartOfTheTimeline() {
        val broken = source("a", "No time.", "09:00:10", "09:00:14").copy(startedAt = "unknown")
        val result = spans(session(broken, source("b", "Timed.", "09:00:30", "09:00:32", speaker = "S1")))
        assertEquals(listOf("b:0"), result.map { it.id })
    }
}
