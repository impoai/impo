package ai.impo.nativebridge

import java.time.Duration
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class EchoStopDeadlineTest {
    @Test fun theSessionLengthEndsRecordingAndAResumeNeverMovesIt() {
        val deadline = EchoStopDeadline()
        deadline.start(Instant.parse("2026-10-01T09:00:00Z"), Duration.ofHours(2))
        assertEquals(Instant.parse("2026-10-01T11:00:00Z"), deadline.plannedEndAt)
        assertFalse(deadline.expired(Instant.parse("2026-10-01T10:59:59Z")))
        assertTrue(deadline.expired(Instant.parse("2026-10-01T11:00:00Z")))
        // A resume never moves the anchor or the planned end.
        deadline.start(Instant.parse("2026-10-01T10:30:00Z"), Duration.ofHours(8))
        assertEquals(Instant.parse("2026-10-01T09:00:00Z"), deadline.startedAt)
        assertEquals(Instant.parse("2026-10-01T11:00:00Z"), deadline.plannedEndAt)
        deadline.clear()
        assertNull(deadline.plannedEndAt); assertNull(deadline.startedAt)
        deadline.start(Instant.parse("2026-10-01T09:00:00Z"))
        assertNull(deadline.plannedEndAt)
        assertFalse(deadline.expired(Instant.parse("2027-10-01T09:00:00Z")))
    }
}
