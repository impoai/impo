package ai.impo.client

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Test

/** Public links to replies, Rewind Notes and Today posts (`contracts/shares.md`). */
class ShareReplyTest {
    private val link = """{"id":"AbCdEfGhIjKlMnOpQrSt_-","url":"https://impo.ai/app/s/AbCdEfGhIjKlMnOpQrSt_-","kind":"%s","title":"DMD vs PDMD","createdAt":"2026-11-01T17:00:00.000Z","future":1}"""

    @Test fun sharePostsAnEmptyBodyAndReturnsTheLink() = runBlocking {
        val server = MockWebServer(); server.start()
        try {
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true)
            for ((kind, path) in listOf("reply" to "/api/v1/messages/reply/share", "rewind" to "/api/v1/echo/notes/note/share", "post" to "/api/v1/today/briefs/brief/share")) {
                server.enqueue(MockResponse().setBody("""{"share":${link.format(kind)}}"""))
                val share = when (kind) { "reply" -> client.shareReply("reply"); "rewind" -> client.shareRewind("note"); else -> client.sharePost("brief") }
                assertEquals(ShareLink("AbCdEfGhIjKlMnOpQrSt_-", "https://impo.ai/app/s/AbCdEfGhIjKlMnOpQrSt_-", "DMD vs PDMD", "2026-11-01T17:00:00.000Z", kind), share)
                val request = server.takeRequest()
                assertEquals("POST", request.method)
                assertEquals(path, request.path)
                assertEquals("{}", request.body.readUtf8())
            }
        } finally { server.shutdown() }
    }

    @Test fun listsLinksAndStopsOneWithNoContent() = runBlocking {
        val server = MockWebServer(); server.start()
        try {
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true)
            server.enqueue(MockResponse().setBody("""{"shares":[${link.format("rewind")}]}"""))
            assertEquals(listOf("rewind"), client.shares().map { it.kind })
            assertEquals("/api/v1/shares", server.takeRequest().path)
            server.enqueue(MockResponse().setResponseCode(204))
            client.stopSharing("AbCdEfGhIjKlMnOpQrSt_-")
            val request = server.takeRequest()
            assertEquals("DELETE", request.method)
            assertEquals("/api/v1/shares/AbCdEfGhIjKlMnOpQrSt_-", request.path)
        } finally { server.shutdown() }
    }
}
