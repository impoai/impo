package ai.impo.ui

import android.content.Intent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import ai.impo.MainActivity
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.ClassRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.net.HttpURLConnection
import java.net.URL

@RunWith(AndroidJUnit4::class)
class GadgetManagementInstrumentedTest {
    @get:Rule val compose = createEmptyComposeRule()
    companion object { @JvmField @ClassRule val english = EnglishApp() }
    private lateinit var scenario: ActivityScenario<MainActivity>
    private val endpoint = "http://127.0.0.1:3011"

    @Before fun launch() {
        resetGadgets()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        scenario = ActivityScenario.launch(Intent(context, MainActivity::class.java).putExtra("impo.test.api", endpoint))
        compose.enterGroup()
    }
    @After fun close() { if (::scenario.isInitialized) scenario.close(); resetGadgets() }
    private fun resetGadgets(mode: String = "ready") {
        val connection = URL("$endpoint/fixture/gadgets?mode=$mode").openConnection() as HttpURLConnection
        connection.requestMethod = "POST"
        connection.connectTimeout = 3_000; connection.readTimeout = 3_000
        try { assertEquals(200, connection.responseCode) } finally { connection.disconnect() }
    }
    private fun waitTag(tag: String) {
        compose.waitUntil(20_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
    }
    private fun get(path: String): JSONObject {
        val connection = URL("$endpoint/api/v1$path").openConnection() as HttpURLConnection
        connection.setRequestProperty("Authorization", "Bearer instant-dev-alice")
        connection.connectTimeout = 3_000; connection.readTimeout = 3_000
        try { assertEquals(200, connection.responseCode); return JSONObject(connection.inputStream.bufferedReader().use { it.readText() }) }
        finally { connection.disconnect() }
    }
    private fun showDevice() {
        waitTag("gadget.device")
        compose.onNodeWithTag("gadget.device").performClick()
        waitTag("gadget.remove")
    }
    private fun gadgets(): List<JSONObject> {
        val rows = get("/gadgets").getJSONArray("gadgets")
        return (0 until rows.length()).map(rows::getJSONObject)
    }

    @Test fun offlineGadgetCanBeRenamedAndRemovedWithoutDeletingItsConversation() {
        val gadget = gadgets().first { !it.getBoolean("online") }
        val pairingId = gadget.getString("pairingId")
        val taskId = gadget.getJSONObject("conversation").getString("taskId")
        val historyCount = get("/tasks/$taskId/conversation").getJSONArray("messages").length()
        val renamed = "Reading lamp"
        compose.openGroupPage("gadgets")
        waitTag("gadget.$pairingId")
        compose.onNodeWithTag("gadget.$pairingId").performClick()
        showDevice()
        compose.onNodeWithTag("gadget.rename").performClick()
        compose.onNodeWithTag("gadget.name").performTextReplacement(" ")
        compose.onNodeWithTag("gadget.rename.save").assertIsNotEnabled()
        compose.onNodeWithTag("gadget.name").performTextReplacement(renamed)
        compose.onNodeWithTag("gadget.rename.save").performScrollTo().performClick()
        showDevice()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithTag("gadget.$pairingId").assert(hasText(renamed))
        assertEquals(renamed, gadgets().single { it.getString("pairingId") == pairingId }.getString("name"))

        scenario.recreate()
        compose.openGroupPage("gadgets"); waitTag("gadget.$pairingId")
        compose.onNodeWithTag("gadget.$pairingId").assert(hasText(renamed)).performClick()
        showDevice()
        compose.onNodeWithTag("gadget.remove").performClick()
        compose.onNodeWithText("Cancel").performScrollTo().performClick()
        assertTrue(gadgets().any { it.getString("pairingId") == pairingId })
        showDevice()
        compose.onNodeWithTag("gadget.remove").performClick()
        compose.onNodeWithTag("gadget.remove.confirm").performScrollTo().performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("gadget.$pairingId").fetchSemanticsNodes().isEmpty() }
        assertFalse(gadgets().any { it.getString("pairingId") == pairingId })
        assertEquals(historyCount, get("/tasks/$taskId/conversation").getJSONArray("messages").length())

        val remaining = gadgets().first { it.getBoolean("online") }.getString("pairingId")
        resetGadgets("error")
        compose.openTab("chat")
        compose.openGroupPage("gadgets")
        compose.waitUntil(20_000) { compose.onAllNodesWithText("Connection unknown").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("gadget.$remaining").performClick()
        compose.onNodeWithTag("gadget.status.details").assertTextEquals("Connection unknown")
        compose.onNodeWithTag("gadget.open").performClick()
        waitTag("task.input")
        compose.onNodeWithTag("gadget.offline").assertExists()
        compose.onNodeWithTag("gadget.status.details").assertTextEquals("Connection unknown")
    }
}
