package ai.impo.client

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

/** Debug usage and the public model catalog (contracts/model-modes.md). */
class DebugModeTest {
    private val page = """{"conversationId":"c","messages":[],"hasMore":false}"""

    @Test fun conversationReadsAskForUsageOnlyInDebugMode(): Unit = runBlocking {
        MockWebServer().use { server ->
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true)
            repeat(3) { server.enqueue(MockResponse().setBody(page)) }
            client.conversation()
            assertNull(server.takeRequest().requestUrl!!.queryParameter("usage"))
            client.askUsage = true
            client.conversationBefore()
            assertEquals("true", server.takeRequest().requestUrl!!.queryParameter("usage"))
            server.enqueue(MockResponse().setBody("""{"conversationId":"c","messages":[],"hasMore":false,"task":null}"""))
            runCatching { client.taskConversation("t") }
            assertEquals("true", server.takeRequest().requestUrl!!.queryParameter("usage"))
        }
    }

    @Test fun modelsReadPublicCatalogAndWriteThroughProfile(): Unit = runBlocking {
        MockWebServer().use { server ->
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true)
            server.enqueue(MockResponse().setBody("""{"power":[{"id":"a","name":"A","maker":"anthropic"}],"catalog":[{"id":"b","name":"B","maker":"new-maker"}],"future":1}"""))
            val catalog = client.models()
            assertEquals(listOf(AgentModelChoice("a", "A", "anthropic")), catalog.power)
            assertEquals("new-maker", catalog.catalog.single().maker)
            assertEquals("/api/v1/models", server.takeRequest().path)
            server.enqueue(MockResponse().setBody("""{"onboarded":true,"mode":"Power","model":"b"}"""))
            assertEquals("b", client.updateProfile(powerModelUpdate("b", true)).model)
            val patch = server.takeRequest()
            assertEquals("PATCH", patch.method); assertEquals("/api/v1/profile", patch.path)
            assertEquals("""{"mode":"Power","model":"b"}""", patch.body.readUtf8())
            server.enqueue(MockResponse().setBody("""{"onboarded":true,"model":null}"""))
            client.updateProfile(powerModelUpdate(null))
            assertEquals("""{"model":null}""", server.takeRequest().body.readUtf8())
        }
    }
}
