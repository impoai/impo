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
}
