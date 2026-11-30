package ai.impo.ui

import ai.impo.client.Usage
import org.junit.Assert.*
import org.junit.Test
import java.time.ZoneId
import java.util.Locale

class UsageTextTest {
    @Test fun rowShowsThePercentOrWhyItCannot() {
        assertEquals("37% used", usageRowValue(Usage(37, "2026-11-30T00:00:00.000Z"), false))
        assertEquals("100% used", usageRowValue(Usage(140, "2026-11-30T00:00:00.000Z"), false))
        assertEquals("…", usageRowValue(null, false))
        assertEquals("Unavailable", usageRowValue(null, true))
        assertEquals("0% used", usagePercentText(-3))
    }
    @Test fun resetIsTheWeekdayAndTimeOnThisDevice() {
        val utc = usageResetText("2026-11-30T00:00:00.000Z", ZoneId.of("UTC"), Locale.US)
        assertTrue(utc, utc.startsWith("Resets Monday 12:00"))
        val shanghai = usageResetText("2026-11-29T16:00:00.000Z", ZoneId.of("Asia/Shanghai"), Locale.US)
        assertTrue(shanghai, shanghai.startsWith("Resets Monday 12:00"))
        val newYork = usageResetText("2026-11-30T00:00:00.000Z", ZoneId.of("America/New_York"), Locale.US)
        assertTrue(newYork, newYork.startsWith("Resets Sunday 7:00"))
        assertEquals("", usageResetText("not a time"))
    }
    @Test fun footerNamesNoNumberAndOffersProOnlyOnFree() {
        assertEquals("Your Personal space and every group you own share the same subscription and weekly usage allowance. Impo Pro includes more every week.", usageFooter(false))
        assertEquals("Your Personal space and every group you own share the same subscription and weekly usage allowance.", usageFooter(true))
    }
}
