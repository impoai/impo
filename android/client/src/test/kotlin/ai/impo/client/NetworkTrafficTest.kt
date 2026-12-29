package ai.impo.client

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.*
import org.junit.Test

class NetworkTrafficTest {
    private var now = 1_000_000L
    private fun traffic() = NetworkTraffic { now }.also { it.enabled = true }
    private fun key(method: String, url: String) = NetworkTraffic.endpointKey(method, url.toHttpUrl())
    private fun get(server: MockWebServer, path: String) = Request.Builder().url(server.url(path)).build()

    @Test fun pathsBecomeTemplates() {
        assertEquals("GET /api/v1/conversations/{id}/messages", key("GET", "https://api.impo.ai/api/v1/conversations/7b0f4d36-5b8a-4f53-9d1e-0c4c2b8b9a11/messages?afterSequence=3"))
        assertEquals("PUT /api/v1/listening/{id}/chunks/{id}", key("PUT", "https://api.impo.ai/api/v1/listening/9E8D7C6B-5A49-4382-9170-6F5E4D3C2B1A/chunks/12"))
        assertEquals("GET /api/v1/files/{id}", key("GET", "https://api.impo.ai/api/v1/files/file_01HZX9K2QW"))
        assertEquals("GET /api/v1/family/invites/{id}", key("GET", "https://api.impo.ai/api/v1/family/invites/KMTQ-7H2C"))
        assertEquals("GET /api/v1/shares/{id}", key("GET", "https://api.impo.ai/api/v1/shares/AbCdEfGhIjKlMnOpQrStUv"))
        assertEquals("PUT /api/v1/read-state/conversation", key("PUT", "https://api.impo.ai/api/v1/read-state/conversation"))
        assertEquals("GET /api/v1/events", key("GET", "http://10.0.2.2:3000/api/v1/events"))
        assertEquals("GET impo.ai/app-releases/android-apk.json", key("GET", "https://impo.ai/app-releases/android-apk.json"))
        assertEquals("GET impo.ai/stickers/thumbs-up.png", key("GET", "https://impo.ai/stickers/thumbs-up.png"))
        assertEquals("GET impo.ai/stickers/{id}.webp", key("GET", "https://impo.ai/stickers/s_8f3a2c.webp"))
        assertEquals("GET img.clerk.com/{id}", key("GET", "https://img.clerk.com/eyJ0eXBlIjoicHJveHkiLCJzcmMiOiJodHRwczovL2ltYWdlcyJ9"))
    }

    @Test fun eachCallCountsWithItsBytesStatusAndEnd() {
        MockWebServer().use { server ->
            val traffic = traffic()
            val client = traffic.install(OkHttpClient.Builder()).build()
            val derived = traffic.install(client.newBuilder()).build()
            assertEquals(1, derived.interceptors.size); assertEquals(1, derived.networkInterceptors.size)
            server.enqueue(MockResponse().setBody("""{"ok":true}"""))
            server.enqueue(MockResponse().setResponseCode(404).setBody("missing"))
            client.newCall(get(server, "/api/v1/family")).execute().use { assertEquals("""{"ok":true}""", it.body!!.string()) }
            derived.newCall(get(server, "/api/v1/family")).execute().use { assertEquals("missing", it.body!!.string()) }

            val snapshot = traffic.snapshot()
            assertEquals(2, snapshot.requests)
            val family = snapshot.endpoints.single()
            assertEquals("GET /api/v1/family", family.key)
            assertEquals(2, family.count)
            assertEquals(listOf(200, 404), family.recent.map { it.status })
            assertTrue(family.recent.all { it.durationMs != null && !it.cancelled && !it.failed })
            assertTrue(family.received > 11 + 7)
            assertTrue(snapshot.sent > 0)
            assertEquals(snapshot.received, family.received)
        }
    }

    @Test fun aRetryCountsAsAnotherRequest() {
        val traffic = traffic()
        val exchange = requireNotNull(traffic.start("POST", "https://api.impo.ai/api/v1/family".toHttpUrl()))
        exchange.attempt(); exchange.attempt(); exchange.end()
        assertEquals(2, traffic.snapshot().requests)
        assertEquals(2, traffic.snapshot().endpoints.single().count)
        assertEquals(1, traffic.snapshot().endpoints.single().recent.size)

        MockWebServer().use { server ->
            val retried = traffic()
            val client = retried.install(OkHttpClient.Builder()).build()
            server.enqueue(MockResponse().setBody("{}"))
            client.newCall(get(server, "/api/v1/contexts")).execute().use { it.body!!.string() }
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
            server.enqueue(MockResponse().setBody("{}"))
            client.newCall(get(server, "/api/v1/family")).execute().use { assertEquals(200, it.code); it.body!!.string() }
            assertEquals(3, server.requestCount)
            assertEquals(2, retried.snapshot().endpoints.first { it.key == "GET /api/v1/family" }.count)
            assertEquals(3, retried.snapshot().requests)
        }
    }

    @Test fun streamBytesCountAsTheyArriveAndACancelIsShownSeparately() {
        MockWebServer().use { server ->
            val traffic = traffic()
            val client = traffic.install(OkHttpClient.Builder()).build()
            server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setChunkedBody("x".repeat(64_000), 1_000).throttleBody(4_096, 1, TimeUnit.SECONDS))
            val call = client.newCall(get(server, "/api/v1/events"))
            val response = call.execute()
            val source = response.body!!.source()
            source.require(2_000)
            val live = traffic.snapshot().endpoints.single()
            assertEquals("GET /api/v1/events", live.key)
            assertTrue(live.received >= 2_000)
            assertNull(live.recent.single().durationMs)

            call.cancel()
            assertTrue(runCatching { source.readUtf8() }.isFailure)
            response.close()
            val after = traffic.snapshot()
            assertEquals(1, after.requests)
            assertEquals(1, after.cancelled)
            assertEquals(1, after.endpoints.single().cancelled)
            assertTrue(after.endpoints.single().recent.single().cancelled)
            assertNotNull(after.endpoints.single().recent.single().durationMs)
        }
    }

    @Test fun resetClearsEverythingAndStartsANewPeriod() {
        val traffic = traffic()
        val stream = requireNotNull(traffic.start("GET", "https://api.impo.ai/api/v1/events".toHttpUrl()))
        stream.received(500)
        requireNotNull(traffic.start("GET", "https://api.impo.ai/api/v1/profile".toHttpUrl())).also { it.received(100); it.end() }
        now += 60_000
        assertEquals(2, traffic.snapshot().requests)
        assertEquals(60_000, traffic.snapshot().elapsedMs)
        assertEquals(2.0, traffic.snapshot().perMinute, 0.001)

        traffic.reset()
        val empty = traffic.snapshot()
        assertEquals(0, empty.requests); assertEquals(0L, empty.received); assertEquals(0L, empty.sent)
        assertTrue(empty.endpoints.isEmpty()); assertEquals(0, empty.elapsedMs)

        stream.received(300); stream.end(cancelled = true)
        val after = traffic.snapshot()
        assertEquals("bytes after the reset still count", 300L, after.received)
        assertEquals(0, after.requests)
        assertEquals("a call started before the reset is not counted again", 0, after.cancelled)
        assertEquals(0, after.endpoints.single().count)
        assertTrue(after.endpoints.single().recent.isEmpty())
    }

    @Test fun nothingIsRecordedWithDebugModeOff() {
        MockWebServer().use { server ->
            val traffic = NetworkTraffic { now }
            assertFalse(traffic.enabled)
            val client = traffic.install(OkHttpClient.Builder()).build()
            server.enqueue(MockResponse().setBody("{}"))
            client.newCall(get(server, "/api/v1/profile")).execute().use { assertEquals("{}", it.body!!.string()) }
            assertNull(traffic.start("GET", server.url("/api/v1/profile")))
            assertNull(traffic.startSocket("wss://api.impo.ai/api/v1/voice/stream"))
            assertEquals(0, traffic.snapshot().requests)
            assertTrue(traffic.snapshot().endpoints.isEmpty())

            traffic.enabled = true
            server.enqueue(MockResponse().setBody("{}"))
            client.newCall(get(server, "/api/v1/profile")).execute().use { it.body!!.string() }
            assertEquals(1, traffic.snapshot().requests)
            traffic.enabled = false
            assertTrue("turning Debug mode off drops what was kept", traffic.snapshot().endpoints.isEmpty())
            assertEquals(0, traffic.snapshot().requests)
        }
    }

    @Test fun aWebSocketIsOneRequestWithItsMessages() {
        MockWebServer().use { server ->
            val traffic = traffic()
            server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) { webSocket.send("hello") }
                override fun onMessage(webSocket: WebSocket, text: String) { webSocket.close(1000, null) }
            }))
            val closed = CountDownLatch(1)
            var seen: WebSocket? = null
            val socket = traffic.webSocket(OkHttpClient(), get(server, "/api/v1/live"), object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) { seen = webSocket; webSocket.send("hi there") }
                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null) }
                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { closed.countDown() }
            })
            assertTrue(closed.await(5, TimeUnit.SECONDS))
            assertSame(socket, seen)
            val live = traffic.snapshot().endpoints.single()
            assertEquals("WS /api/v1/live", live.key)
            assertEquals(1, live.count)
            assertEquals(101, live.recent.single().status)
            assertTrue(live.received >= 5)
            assertTrue(live.sent >= 8)
            assertNotNull(live.recent.single().durationMs)
        }
    }
}
