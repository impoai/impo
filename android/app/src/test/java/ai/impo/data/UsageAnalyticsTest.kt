package ai.impo.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UsageAnalyticsTest {
    @Test fun onlyKnownRouteTemplatesCanBeReported() {
        assertEquals("main_chat", UsageAnalytics.screenName("chat"))
        assertEquals("conversation", UsageAnalytics.screenName("task/{id}"))
        assertEquals("connections", UsageAnalytics.screenName("connections/{toolkit}"))
        assertEquals("rewind_detail", UsageAnalytics.screenName("echo-transcript/{id}?at={at}"))
        assertNull(UsageAnalytics.screenName("echo-transcript/private-id?at=1764585727000"))
        assertNull(UsageAnalytics.screenName("task/private-id"))
        assertNull(UsageAnalytics.screenName("connections/user@example.com"))
        assertNull(UsageAnalytics.screenName("admin"))
        assertNull(UsageAnalytics.screenName(null))
    }
}
