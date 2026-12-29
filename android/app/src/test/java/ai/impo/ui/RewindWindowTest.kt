package ai.impo.ui

import ai.impo.R
import ai.impo.nativebridge.EchoRecordingState
import androidx.compose.ui.geometry.Offset
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class RewindWindowTest {
    private val now = Instant.parse("2026-12-05T10:00:00Z")
    private val recording = EchoRecordingState("recording", stopAt = now.plusSeconds(3_599), startedAt = now.minusSeconds(1), sessionId = "s1")

    @Test fun theChosenModeIsReadBackAndDefaultsToFull() {
        assertEquals(RewindWindowMode.Compact, RewindWindowMode.of("compact"))
        assertEquals(RewindWindowMode.Full, RewindWindowMode.of("full"))
        assertEquals(RewindWindowMode.Full, RewindWindowMode.of(null))
        assertEquals(RewindWindowMode.Full, RewindWindowMode.of("other"))
        RewindWindowMode.entries.forEach { assertEquals(it, RewindWindowMode.of(it.saved)) }
    }

    @Test fun compactLeavesTheGroupListToTheToolbarCountdown() {
        assertFalse(RewindWindowMode.Compact.showsWindow(overGroupList = true))
        assertTrue(RewindWindowMode.Compact.showsWindow(overGroupList = false))
        assertTrue(RewindWindowMode.Full.showsWindow(overGroupList = true))
        assertTrue(RewindWindowMode.Full.showsWindow(overGroupList = false))
        assertTrue(RewindWindowMode.Compact.width < RewindWindowMode.Full.width)
    }

    @Test fun bothModesKeepTheSameTrailingCornerInsideTheArea() {
        val dock = Offset(1_000f, 150f)
        assertEquals(dock, rewindWindowCorner(dock, 900f, 160f, 1_000f, 2_000f, 150f))
        assertEquals("the pill keeps the bar's trailing edge", dock, rewindWindowCorner(dock, 300f, 120f, 1_000f, 2_000f, 150f))
        assertEquals("first shown at the top trailing corner", Offset(1_000f, 150f), rewindWindowCorner(null, 300f, 120f, 1_000f, 2_000f, 150f))
        assertEquals("dragged off the leading edge: the window's leading edge stops at the area", Offset(300f, 0f),
            rewindWindowCorner(Offset(-50f, -20f), 300f, 120f, 1_000f, 2_000f, 150f))
        assertEquals(Offset(1_000f, 1_880f), rewindWindowCorner(Offset(5_000f, 5_000f), 300f, 120f, 1_000f, 2_000f, 150f))
        assertEquals("wider than the area: pinned to its trailing edge", Offset(600f, 0f), rewindWindowCorner(Offset(10f, 0f), 900f, 160f, 600f, 2_000f, 150f))
    }

    @Test fun theCountdownShowsTheRemainingTimeLikeIos() {
        assertEquals("1:00:00", rewindCountdown(now.plusSeconds(3_600), now))
        assertEquals("59:59", rewindCountdown(now.plusSeconds(3_599), now))
        assertEquals("7:59:30", rewindCountdown(now.plusSeconds(28_770), now))
        assertEquals("0:05", rewindCountdown(now.plusSeconds(5), now))
        assertEquals("past the end", "0:00", rewindCountdown(now.minusSeconds(30), now))
        assertEquals("59:59", rewindTimer(recording, now))
        assertEquals("no planned end: the elapsed time", "2:05", rewindTimer(recording.copy(stopAt = null, startedAt = now.minusSeconds(125)), now))
        assertEquals("0:00", rewindTimer(EchoRecordingState(), now))
    }

    @Test fun theGroupListButtonFollowsTheActiveRecording() {
        val stopped = EchoRecordingState()
        val starting = EchoRecordingState("starting")
        val paused = recording.copy(status = "paused")
        assertTrue(GroupListRewind.shown(familyOnly = false, stopped))
        assertFalse("someone with only a Family has no Personal Rewind to start", GroupListRewind.shown(familyOnly = true, stopped))
        assertTrue("an active recording always shows its countdown", GroupListRewind.shown(familyOnly = true, recording))
        assertTrue(GroupListRewind.opensLive(recording))
        assertTrue(GroupListRewind.opensLive(paused))
        assertFalse("nothing recording: Start Rewind", GroupListRewind.opensLive(stopped))
        assertFalse(GroupListRewind.opensLive(starting))
        assertFalse("disabled while the microphone starts", GroupListRewind.enabled(starting))
        assertTrue(GroupListRewind.enabled(stopped))
        assertTrue(GroupListRewind.enabled(recording))
        assertEquals(R.string.common_rewind, GroupListRewind.title(stopped))
        assertEquals(R.string.rewind_starting, GroupListRewind.title(starting))
        assertEquals(R.string.rewind_rewind_in_progress, GroupListRewind.title(recording))
        assertEquals(R.string.rewind_rewind_paused, GroupListRewind.title(paused))
    }
}
