package ai.impo.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import ai.impo.client.BrowserCard
import ai.impo.client.BrowserPreview
import ai.impo.client.ImpoClient
import ai.impo.client.PersonalBrowserSession
import ai.impo.client.StaticTokenProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.ClassRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList

/** Drives the viewer screen against the browser API. The viewer URL is local, so the live view must refuse it. */
@RunWith(AndroidJUnit4::class) class PersonalBrowserInstrumentedTest {
    @get:Rule val compose = createComposeRule()
    companion object { @JvmField @ClassRule val english = EnglishApp() }
    private val server = MockWebServer()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val requests = CopyOnWriteArrayList<Pair<String, JsonObject>>()
    @Volatile private var controller = ""
    @Volatile private var mode = "agent"
    @Volatile private var submission: String? = "77777777-7777-4777-8777-777777777777"
    private val generation = "11111111-1111-4111-8111-111111111111"
    private lateinit var client: ImpoClient

    @Before fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val action = request.path!!.removePrefix("/api/v1/browser").removePrefix("/").ifEmpty { "status" }
                val body = if (request.method == "POST") Json.parseToJsonElement(request.body.readUtf8()).jsonObject else JsonObject(emptyMap())
                requests += action to body
                when (action) {
                    "take" -> { mode = "human"; submission = null }
                    "stop" -> { mode = "human"; submission = null }
                }
                return when (action) {
                    "viewer" -> MockResponse().setBody("""{"url":"http://127.0.0.1:${server.port}/viewer","generation":"$generation","pageId":"page","pages":[{"id":"page","title":"Example Domain","url":"https://example.com/"}],"refreshAfterSeconds":480}""")
                    "input" -> MockResponse().setBody("""{"ok":true}""")
                    else -> MockResponse().setResponseCode(if (action == "open") 202 else 200).setBody(
                        """{"enabled":true,"status":"ready","generation":"$generation","controllerId":"$controller","controlMode":"$mode","title":"Check my booking"""" +
                            (submission?.let { ""","submissionId":"$it"""" } ?: "") + "}")
                }
            }
        }
        server.start(InetAddress.getByName("127.0.0.1"), 0)
        client = ImpoClient("http://127.0.0.1:${server.port}", StaticTokenProvider("token", "alice"), allowInsecureLocalhost = true)
    }
    @After fun stop() { scope.cancel(); server.shutdown() }
    private fun actions() = requests.map { it.first }

    @Test fun agentControlWatchesThenTakeControlTypesAndDetachesOnLeave() {
        val session = PersonalBrowserSession(client, scope)
        controller = session.controllerId
        val shown = mutableStateOf(true)
        compose.setContent { ImpoTheme { Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            if (shown.value) PersonalBrowserScreen(session) { shown.value = false }
        } } }
        compose.waitUntil(10_000) { "viewer" in actions() }
        compose.onNodeWithTag("browser.title").assertTextEquals("Check my booking")
        compose.onNodeWithText("example.com").assertIsDisplayed()
        // A non-Browserbase viewer URL never loads in the live view.
        compose.onNodeWithTag("browser.viewer").assertDoesNotExist()
        compose.onNodeWithTag("browser.error").assertIsDisplayed()
        compose.onNodeWithTag("browser.stop").assertIsDisplayed()
        compose.onNodeWithContentDescription("Close browser").assertIsDisplayed()
        compose.onNodeWithTag("browser.take").assertIsEnabled().performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("You're in control").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("browser.stop").assertDoesNotExist()
        compose.onNodeWithContentDescription("Done using browser").assertIsDisplayed()
        compose.onNodeWithTag("browser.keyboard").performClick()
        compose.onNodeWithTag("browser.text").performTextInput("hello there")
        compose.onNodeWithTag("browser.sendText").performClick()
        compose.waitUntil(10_000) { "input" in actions() }
        compose.waitUntil(5_000) { compose.onNodeWithTag("browser.sendText").fetchSemanticsNode().config.contains(androidx.compose.ui.semantics.SemanticsProperties.Disabled) }
        val input = requests.first { it.first == "input" }.second
        assertEquals("hello there", input["command"]!!.jsonObject["text"]!!.jsonPrimitive.content)
        assertEquals(controller, input["controllerId"]!!.jsonPrimitive.content)
        compose.onNodeWithTag("browser.key.Enter").performClick()
        compose.waitUntil(10_000) { requests.count { it.first == "input" } == 2 }
        saveAppearanceScreenshot("personal-browser-human.png")
        compose.onNodeWithTag("browser.done").performClick()
        compose.waitUntil(10_000) { "detach" in actions() }
        assertFalse(shown.value)
        assertTrue(actions().none { it == "resume" })
    }

    @Test fun browserCardOpensTheViewer() {
        var opened = 0
        val card = BrowserCard("22222222-2222-4222-8222-222222222222", "Check my booking")
        compose.setContent { ImpoTheme { Column(Modifier.safeDrawingPadding()) {
            BrowserCards(listOf(card, card.copy(browserId = "55555555-5555-4555-8555-555555555555", title = "Compare flights")),
                BrowserCardHost({ opened++ }, { BrowserPreview(available = false) }))
        } } }
        compose.onNodeWithText("Check my booking").assertIsDisplayed()
        compose.onNodeWithText("Compare flights").assertIsDisplayed()
        compose.onAllNodesWithText("Browser").assertCountEquals(2)
        compose.onAllNodesWithTag("browser.card.open")[0].performClick()
        compose.runOnIdle { assertEquals(1, opened) }
        saveAppearanceScreenshot("personal-browser-cards.png")
    }
}
