package ai.impo.client

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class UsageTest {
    @Test fun usageReadsTheOpenSpaceWithItsOwnerHeader(): Unit = runBlocking {
        MockWebServer().use { server ->
            val family = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true, owner = "family-1")
            server.enqueue(MockResponse().setBody("""{"percent":37,"resetsAt":"2026-11-30T00:00:00.000Z"}"""))
            assertEquals(Usage(37, "2026-11-30T00:00:00.000Z"), family.usage())
            val request = server.takeRequest()
            assertEquals("GET", request.method)
            assertEquals("/api/v1/usage", request.path)
            assertEquals("family-1", request.getHeader(OWNER_HEADER))
            val personal = family.personal()
            server.enqueue(MockResponse().setBody("""{"percent":0,"resetsAt":"2026-11-30T00:00:00.000Z"}"""))
            assertEquals(0, personal.usage().percent)
            assertNull(server.takeRequest().getHeader(OWNER_HEADER))
        }
    }

    @Test fun anOutlookThisVersionCannotReadCountsAsAbsent() {
        val read = ProtocolJson.decodeFromString<Usage>("""{"percent":3,"resetsAt":"2026-12-21T00:00:00.000Z","boosts":0,
            "boostOutlook":{"power":false,"now":{"power":false,"images":true},"next":{"power":true,"images":true,"percent":1,"times":4},"needed":0,"later":1}}""")
        assertEquals(4.0, read.boostOutlook?.next?.times)
        for (odd in listOf("null", "7", """{"power":false}""")) {
            val usage = ProtocolJson.decodeFromString<Usage>("""{"percent":3,"resetsAt":"2026-12-21T00:00:00.000Z","boosts":0,"boostOutlook":$odd}""")
            assertEquals(odd, Usage(3, "2026-12-21T00:00:00.000Z", 0), usage)
        }
        assertEquals(MessageReceipt("m", "r"), ProtocolJson.decodeFromString<MessageReceipt>("""{"messageId":"m","submissionId":"r","spentUsage":{"lighterModel":"?"}}"""))
    }

    @Test fun groupUsageCarriesItsBoostCount(): Unit = runBlocking {
        MockWebServer().use { server ->
            val group = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true, owner = "group-1")
            server.enqueue(MockResponse().setBody("""{"percent":12,"resetsAt":"2026-12-21T00:00:00.000Z","boosts":2}"""))
            val usage = group.usage()
            assertEquals(Usage(12, "2026-12-21T00:00:00.000Z", 2), usage)
            assertEquals("group-1", server.takeRequest().getHeader(OWNER_HEADER))
            server.enqueue(MockResponse().setBody("""{"percent":100,"resetsAt":"2026-12-21T00:00:00.000Z"}"""))
            val personal = group.personal().usage()
            assertNull(personal.boosts)
            assertTrue(personal.usesLighterModel)
        }
    }
}
