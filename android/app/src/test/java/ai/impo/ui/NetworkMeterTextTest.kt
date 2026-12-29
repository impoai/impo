package ai.impo.ui

import ai.impo.client.TrafficCall
import ai.impo.client.TrafficEndpoint
import java.time.ZoneOffset
import org.junit.Assert.*
import org.junit.Test

class NetworkMeterTextTest {
    @Test fun bytesTimesAndRatesReadTheSameInEveryLanguage() {
        assertEquals("0 B", trafficBytes(0)); assertEquals("999 B", trafficBytes(999))
        assertEquals("1.2 KB", trafficBytes(1_234)); assertEquals("5.6 MB", trafficBytes(5_600_000)); assertEquals("2.00 GB", trafficBytes(2_000_000_000))
        assertEquals("0:00", trafficElapsed(0)); assertEquals("1:05", trafficElapsed(65_000)); assertEquals("1:02:05", trafficElapsed(3_725_000))
        assertEquals("2.0", trafficRate(2.0))
        assertEquals("…", trafficDuration(null)); assertEquals("120 ms", trafficDuration(120)); assertEquals("3.4 s", trafficDuration(3_400))
    }

    @Test fun aCallLineShowsTimeStatusBytesAndDuration() {
        val done = TrafficCall(startedAt = 0, status = 200, received = 1_234, sent = 300, durationMs = 120, cancelled = false, failed = false)
        assertEquals("00:00:00 · 200 · ↓1.2 KB ↑300 B · 120 ms", trafficCallLine(done, "Cancelled", ZoneOffset.UTC))
        assertEquals("00:00:00 · Cancelled · ↓1.2 KB ↑300 B · 120 ms", trafficCallLine(done.copy(cancelled = true), "Cancelled", ZoneOffset.UTC))
        assertEquals("00:00:00 · ✕ · ↓0 B ↑300 B · 3.4 s", trafficCallLine(done.copy(status = null, received = 0, durationMs = 3_400, failed = true), "Cancelled", ZoneOffset.UTC))
        assertEquals("00:00:00 · 200 · ↓1.2 KB ↑300 B · …", trafficCallLine(done.copy(durationMs = null), "Cancelled", ZoneOffset.UTC))
    }

    @Test fun anEndpointShowsItsCancelledCallsBesideItsCount() {
        val endpoint = TrafficEndpoint("GET /api/v1/events", count = 5, cancelled = 0, received = 0, sent = 0, recent = emptyList())
        assertEquals("5", trafficCount(endpoint, "已取消"))
        assertEquals("5 · 已取消 2", trafficCount(endpoint.copy(cancelled = 2), "已取消"))
    }
}
