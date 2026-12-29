package ai.impo.client

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

class PersonalBrowserTest {
    private val generation = "11111111-1111-4111-8111-111111111111"
    private val browserId = "22222222-2222-4222-8222-222222222222"

    @Test fun endpointsUseContractRoutesStatusCodesAndOnlyContractFields() = runBlocking {
        val server = MockWebServer(); server.start()
        try {
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true)
            val controller = "33333333-3333-4333-8333-333333333333"
            server.enqueue(MockResponse().setBody("""{"enabled":true,"status":"idle","futureField":1}"""))
            assertTrue(client.browserStatus().enabled)
            server.enqueue(MockResponse().setBody("""{"available":true,"image":"aGk=","title":"Example"}"""))
            assertEquals("aGk=", client.browserPreview().image)
            server.enqueue(MockResponse().setResponseCode(202).setBody("""{"enabled":true,"status":"starting","controllerId":"$controller"}"""))
            assertEquals("starting", client.browserControl("open", controller).status)
            server.enqueue(MockResponse().setBody("""{"enabled":true,"status":"ready","controlMode":"agent"}"""))
            client.browserControl("resume", controller, "44444444-4444-4444-8444-444444444444")
            server.enqueue(MockResponse().setBody("""{"url":"https://www.browserbase.com/devtools/view","generation":"$generation","pageId":"page","pages":[{"id":"page","title":"Example","url":"https://example.com/a"}],"refreshAfterSeconds":480}"""))
            val viewer = client.browserViewer(controller, generation, "page")
            assertEquals("page", viewer.pages!!.single().id)
            assertFalse("A viewer URL is a bearer capability", viewer.toString().contains("browserbase"))
            server.enqueue(MockResponse().setBody("""{"ok":true}"""))
            client.browserInput(controller, generation, "page", BrowserCommand.Text(" Committed input "))
            server.enqueue(MockResponse().setBody("""{"enabled":true,"status":"idle"}"""))
            client.browserControl("detach", controller)

            val status = server.takeRequest(); assertEquals("GET", status.method); assertEquals("/api/v1/browser", status.path)
            assertEquals("/api/v1/browser/preview", server.takeRequest().path)
            val open = server.takeRequest(); assertEquals("/api/v1/browser/open", open.path)
            assertEquals(buildJsonObject { put("controllerId", controller) }, body(open))
            val resume = server.takeRequest(); assertEquals("/api/v1/browser/resume", resume.path)
            assertEquals(setOf("controllerId", "clientMessageId"), body(resume).keys)
            val view = body(server.takeRequest()); assertEquals(setOf("controllerId", "generation", "pageId"), view.keys)
            val input = body(server.takeRequest())
            assertEquals(setOf("controllerId", "generation", "pageId", "command"), input.keys)
            assertEquals(buildJsonObject { put("type", "text"); put("text", " Committed input ") }, input["command"])
            assertEquals("/api/v1/browser/detach", server.takeRequest().path)
        } finally { server.shutdown() }
    }
    @Test fun rejectsUnsupportedCommandsBeforeSending() {
        val client = ImpoClient("https://api.example.com", StaticTokenProvider("token"))
        assertThrows(IllegalArgumentException::class.java) { runBlocking { client.browserControl("viewer", "controller") } }
        assertThrows(IllegalArgumentException::class.java) { runBlocking { client.browserControl("resume", "controller") } }
        assertThrows(IllegalArgumentException::class.java) { runBlocking { client.browserControl("take", "controller", "message") } }
        assertThrows(IllegalArgumentException::class.java) { BrowserCommand.Text("") }
        assertThrows(IllegalArgumentException::class.java) { BrowserCommand.Text("x".repeat(4097)) }
        assertThrows(IllegalArgumentException::class.java) { BrowserCommand.Key("Delete") }
        assertEquals(buildJsonObject { put("type", "back") }, BrowserCommand.Back.json())
    }
    @Test fun inputFailureIsReportedAndNeverRetried() = runBlocking {
        val server = MockWebServer(); server.start()
        try {
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true)
            server.enqueue(MockResponse().setResponseCode(503).setBody("""{"error":{"code":"browser_unavailable","message":"Browser is not available on this server.","retryable":true}}"""))
            val error = runCatching { client.browserInput("controller", generation, "page", BrowserCommand.Key("Enter")) }.exceptionOrNull()
            assertEquals("Browser is not available on this server.", (error as ApiException).message)
            assertEquals(1, server.requestCount)
        } finally { server.shutdown() }
    }
    @Test fun browserCardsComeOnlyFromCompletedBrowserToolsAndDeduplicateById() {
        fun part(id: String, title: String, state: String = "output-available", tool: String = "impo_browser") = buildJsonObject {
            put("type", "dynamic-tool"); put("toolCallId", "call-$title"); put("toolName", tool); put("state", state); put("input", buildJsonObject {})
            put("output", buildJsonObject { put("kind", "browser"); put("schemaVersion", 1); put("browserId", id); put("title", title); put("status", "starting") })
        }
        val other = "55555555-5555-4555-8555-555555555555"
        val message = ConversationMessage("m", "assistant", 1, "", "completed", parts = listOf(
            part(browserId, "First"), part(other, "Other"), part(browserId, "Renamed"),
            part("not-a-uuid", "Bad"), part(other, "Pending", state = "input-available"), part(other, "Wrong tool", tool = "impo_search_products")))
        assertEquals(listOf(BrowserCard(browserId, "Renamed"), BrowserCard(other, "Other")), message.browserCards)
        assertTrue(message.copy(role = "user").browserCards.isEmpty())
    }
    @Test fun sessionOpensFetchesViewerHeartbeatsAndDetaches() = runBlocking {
        val fake = FakeBrowserServer(); fake.start()
        try {
            val session = PersonalBrowserSession(fake.client, this)
            fake.controller = session.controllerId
            val job = launch { session.run() }
            val ready = session.state.first { it.viewer != null }
            assertEquals("example.com", ready.domain)
            assertEquals("page", ready.pageId)
            assertTrue(ready.canControl)
            assertTrue(session.input(BrowserCommand.Navigate("https://example.com/next")))
            job.cancelAndJoin()
            session.detach()
            withTimeout(5_000) { while ("detach" !in fake.paths()) delay(10) }
            assertEquals(listOf("open", "status"), fake.paths().take(2))
            assertTrue("heartbeat" in fake.paths())
            assertEquals(1, fake.paths().count { it == "viewer" })
            assertNull(session.state.value.viewer)
        } finally { fake.shutdown() }
    }
    @Test fun anotherControllerStillAllowsViewingWithoutHumanInput() = runBlocking {
        val fake = FakeBrowserServer(); fake.start()
        try {
            fake.controller = "66666666-6666-4666-8666-666666666666"
            val session = PersonalBrowserSession(fake.client, this)
            val job = launch { session.run() }
            val ready = withTimeout(5_000) { session.state.first { it.viewer != null } }
            assertNull(ready.error)
            assertFalse(ready.humanControl)
            assertFalse(ready.canControl)
            assertFalse(session.input(BrowserCommand.Key("Enter")))
            assertFalse("input" in fake.paths())
            job.cancelAndJoin()
        } finally { fake.shutdown() }
    }
    @Test fun reopensAfterProfileSavingAndRenewsTheViewer() = runBlocking {
        val fake = FakeBrowserServer(); fake.start()
        try {
            var clock = 0L
            val changes = kotlinx.coroutines.flow.MutableSharedFlow<Unit>()
            val session = PersonalBrowserSession(fake.client, this, changes, now = { clock })
            fake.controller = session.controllerId
            fake.statuses += listOf("closing", "idle")
            val job = launch { session.run() }
            session.state.first { it.viewer != null }
            assertEquals(2, fake.paths().count { it == "open" })
            clock += 481_000
            // Nothing is read on a timer: a browser notice wakes the session, which then renews the expired viewer.
            assertEquals(2, fake.paths().count { it == "status" })
            changes.emit(Unit)
            withTimeout(5_000) { while (fake.paths().count { it == "viewer" } < 2) delay(10) }
            assertEquals(3, fake.paths().count { it == "status" })
            job.cancelAndJoin()
        } finally { fake.shutdown() }
    }
    @Test fun resumeReusesItsMessageIdUntilAcknowledged() = runBlocking {
        val fake = FakeBrowserServer(); fake.start()
        try {
            val session = PersonalBrowserSession(fake.client, this)
            fake.controller = session.controllerId
            fake.failNext = "resume"
            assertFalse(session.control("resume"))
            assertEquals(ClientNotice.Server("Try again."), session.state.value.error)
            assertTrue(session.control("resume"))
            assertTrue(session.control("resume"))
            val ids = fake.bodies.filter { it.first == "resume" }.map { it.second["clientMessageId"]!!.jsonPrimitive.content }
            assertEquals(3, ids.size); assertEquals(ids[0], ids[1]); assertNotEquals(ids[1], ids[2])
            assertNull(session.state.value.error)
            assertFalse(session.state.value.busy)
        } finally { fake.shutdown() }
    }

    @Test fun recoveryHidesTheOldViewerAndExpiryNeverOpensAutomatically() = runBlocking {
        val fake = FakeBrowserServer(); fake.start()
        try {
            val changes = kotlinx.coroutines.flow.MutableSharedFlow<Unit>()
            val session = PersonalBrowserSession(fake.client, this, changes)
            fake.controller = session.controllerId
            val job = launch { session.run() }
            withTimeout(5_000) { session.state.first { it.canControl } }
            fake.failNext = "input"
            assertFalse(session.input(BrowserCommand.Key("Enter")))
            assertEquals(1, fake.paths().count { it == "input" })
            fake.statuses += "starting"; changes.emit(Unit)
            val starting = withTimeout(5_000) { session.state.first { it.status?.status == "starting" } }
            assertNull(starting.viewer); assertNull(starting.pageId); assertFalse(starting.canControl)
            fake.currentGeneration = "77777777-7777-4777-8777-777777777777"
            changes.emit(Unit)
            val replaced = withTimeout(5_000) { session.state.first { it.viewer?.generation == fake.currentGeneration } }
            assertTrue(replaced.canControl)
            assertTrue(session.input(BrowserCommand.Navigate("https://example.com")))
            val sent = fake.bodies.last { it.first == "input" }.second
            assertEquals(fake.currentGeneration, sent["generation"]!!.jsonPrimitive.content)
            fake.statuses += "idle"; changes.emit(Unit)
            val ended = withTimeout(5_000) { session.state.first { it.status?.status == "idle" } }
            assertNull(ended.viewer); assertFalse(ended.canControl)
            assertEquals(1, fake.paths().count { it == "open" })
            job.cancelAndJoin()
        } finally { fake.shutdown() }
    }

    private fun body(request: RecordedRequest) = ProtocolJson.parseToJsonElement(request.body.readUtf8()).jsonObject

    /** Serves the browser routes from one owned browser, recording each command. */
    private inner class FakeBrowserServer {
        val server = MockWebServer()
        lateinit var client: ImpoClient
        @Volatile var controller = ""
        @Volatile var failNext: String? = null
        @Volatile var currentGeneration: String = generation
        val statuses = CopyOnWriteArrayList<String>()
        val bodies = CopyOnWriteArrayList<Pair<String, JsonObject>>()
        fun paths() = bodies.map { it.first }
        fun start() {
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val action = request.path!!.removePrefix("/api/v1/browser").removePrefix("/").ifEmpty { "status" }
                    val data = if (request.method == "POST") ProtocolJson.parseToJsonElement(request.body.readUtf8()).jsonObject else JsonObject(emptyMap())
                    bodies += action to data
                    if (failNext == action) { failNext = null; return MockResponse().setResponseCode(409).setBody("""{"error":{"code":"conflict","message":"Try again."}}""") }
                    val status = if (action in setOf("open", "status") && statuses.isNotEmpty()) statuses.removeAt(0) else "ready"
                    return when (action) {
                        "viewer" -> MockResponse().setBody("""{"url":"https://www.browserbase.com/devtools/view","generation":"$currentGeneration","pageId":"page","pages":[{"id":"page","title":"Example","url":"https://example.com/a"}],"refreshAfterSeconds":480}""")
                        "input" -> MockResponse().setBody("""{"ok":true}""")
                        else -> MockResponse().setResponseCode(if (action == "open") 202 else 200)
                            .setBody("""{"enabled":true,"status":"$status","generation":"$currentGeneration","controllerId":"$controller","controlMode":"human"}""")
                    }
                }
            }
            server.start()
            client = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true)
        }
        fun shutdown() = server.shutdown()
    }

    @Test fun aSignInRequestStaysOnItsCardThroughLaterResults() {
        fun card(extra: String = "") = Json.parseToJsonElement("""{"kind":"browser","schemaVersion":1,"browserId":"$browserId","title":"X"$extra}""")
        val requested = BrowserCard.from(card(""","signIn":{"website":"x.com"}"""))
        assertEquals(BrowserSignIn("x.com"), requested?.signIn)
        assertEquals(listOf(BrowserCard(browserId, "X", BrowserSignIn("x.com"))), BrowserCard.unique(listOfNotNull(requested, BrowserCard.from(card()))))
        assertNull(BrowserCard.from(card(""","signIn":{"website":3}"""))?.signIn)
        assertNull(BrowserCard.from(card(""","signIn":{"website":""}"""))?.signIn)
    }
}
