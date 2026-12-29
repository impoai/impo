package ai.impo.client

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class CustomConnectorTest {
    @Test fun olderApiFallsBackToLegacyShelfWithoutCustomCapability() = runBlocking {
        val server = MockWebServer(); server.start()
        try {
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("synthetic", "alice"), true)
            server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":{"code":"invalid_request","message":"Connector routes do not accept query parameters","retryable":false}}"""))
            server.enqueue(MockResponse().setBody("""{"connectors":[{"toolkit":"gmail","name":"Gmail","status":"disconnected"}],"expired":0}"""))
            val shelf = client.connectors(); assertFalse(shelf.customAvailable); assertEquals("gmail", shelf.connectors.single().toolkit)
            assertEquals("/api/v1/connectors?include=custom_mcp", server.takeRequest().path)
            assertEquals("/api/v1/connectors", server.takeRequest().path)
        } finally { server.shutdown() }
    }

    @Test fun customRequestsUseOwnedIdsExactRevisionsAndWriteOnlyCredentials() = runBlocking {
        val server = MockWebServer(); server.start()
        try {
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("synthetic", "alice"), true)
            val id = "01234567-89ab-cdef-0123-456789abcdef"
            val row = """{"id":"$id","toolkit":"mcp_0123456789abcdef0123456789abcdef","kind":"custom_mcp","name":"Files","status":"connected","revision":3,"authType":"headers","headerNames":["X-Key"],"toolCount":2}"""
            server.enqueue(MockResponse().setBody("""{"connectors":[$row],"expired":0,"customAvailable":true}"""))
            val shelf = client.connectors()
            assertTrue(shelf.customAvailable); assertTrue(shelf.connectors.single().isCustom)
            assertEquals("/api/v1/connectors?include=custom_mcp", server.takeRequest().path)
            server.enqueue(MockResponse().setBody(row))
            client.saveCustomConnector(id, CustomConnectorDraft(id, "Files", "headers", 3, headers = mapOf("X-Key" to "synthetic-only")))
            val put = server.takeRequest(); assertEquals("PUT", put.method); assertEquals("/api/v1/connectors/custom/$id", put.path)
            val body = ProtocolJson.parseToJsonElement(put.body.readUtf8()).jsonObject
            assertFalse(body.containsKey("url")); assertEquals(3, body["expectedRevision"]!!.jsonPrimitive.int)
            assertEquals("synthetic-only", body["headers"]!!.jsonObject["X-Key"]!!.jsonPrimitive.content)
            server.enqueue(MockResponse().setBody("""{"connector":$row}"""))
            client.controlCustomConnector(id, false, 3)
            val test = server.takeRequest(); assertEquals("/api/v1/connectors/custom/$id/test", test.path); assertEquals("""{"expectedRevision":3}""", test.body.readUtf8())
            server.enqueue(MockResponse().setBody("""{"deleted":true}""")); client.deleteCustomConnector(id, 3)
            assertEquals("DELETE", server.takeRequest().method)
        } finally { server.shutdown() }
    }

    @Test fun skippedToolsAreReadAndAbsentFieldMeansNone() {
        val row = """"toolkit":"mcp_1","kind":"custom_mcp","name":"Files","status":"connected","toolCount":2"""
        val current = ProtocolJson.decodeFromString<Connector>("""{$row,"skippedTools":[{"name":"bad tool","reason":"invalid_name"},{"name":"search","reason":"duplicate_name"}]}""")
        assertEquals(listOf(SkippedTool("bad tool", "invalid_name"), SkippedTool("search", "duplicate_name")), current.skippedTools)
        assertTrue(ProtocolJson.decodeFromString<Connector>("{$row}").skippedTools.isEmpty())
    }
}
