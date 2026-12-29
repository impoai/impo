package ai.impo.ui

import android.content.Context
import android.content.Intent
import android.view.inputmethod.InputMethodManager
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import ai.impo.MainActivity
import ai.impo.ImpoApplication
import ai.impo.data.ProfileCache
import kotlinx.coroutines.runBlocking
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
import java.util.UUID

/** Real Compose/native UI over the production HTTP/SSE adapter and local synthetic fixture. */
@RunWith(AndroidJUnit4::class)
class AppSmokeInstrumentedTest {
    @get:Rule val compose = createEmptyComposeRule()
    companion object { @JvmField @ClassRule val english = EnglishApp() }
    private lateinit var scenario: ActivityScenario<MainActivity>
    private val device get() = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    private val endpoint = "http://127.0.0.1:3011"

    @Before fun launch() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        scenario = ActivityScenario.launch(Intent(context, MainActivity::class.java).putExtra("impo.test.api", endpoint))
        compose.enterGroup()
    }
    @After fun close() { if (::scenario.isInitialized) scenario.close() }
    private fun waitTag(tag: String) {
        try { compose.waitUntil(20_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() } }
        catch (failure: ComposeTimeoutException) {
            compose.onAllNodes(isRoot(), useUnmergedTree = true).printToLog("ImpoSmokeMissing:$tag")
            throw failure
        }
    }
    private fun showInBriefs(tag: String) {
        waitTag("brief.list")
        compose.waitUntil(20_000) { runCatching { compose.onNodeWithTag("brief.list").performScrollToNode(hasTestTag(tag)) }.isSuccess }
    }
    private fun waitEnabled(tag: String) { compose.waitUntil(10_000) { runCatching { compose.onNodeWithTag(tag).assertIsEnabled(); true }.getOrDefault(false) } }
    private val pickerOptions = hasScrollToIndexAction() and hasAnyAncestor(isDialog())
    private fun pickerOption(row: String, option: String): SemanticsNodeInteraction {
        compose.onNodeWithTag(row).performScrollTo().performClick()
        compose.waitUntil(5_000) { compose.onAllNodes(pickerOptions).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(pickerOptions).performScrollToNode(hasTestTag(option))
        return compose.onNodeWithTag(option)
    }
    private fun closePicker() {
        compose.onNode(hasText("Cancel") and hasAnyAncestor(isDialog())).performClick()
        compose.waitUntil(5_000) { compose.onAllNodes(pickerOptions).fetchSemanticsNodes().isEmpty() }
    }
    private fun hideKeyboard() { scenario.onActivity { activity -> (activity.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(activity.window.decorView.windowToken, 0) } }
    private fun get(path: String): JSONObject {
        val connection = URL("$endpoint/api/v1$path").openConnection() as HttpURLConnection
        connection.setRequestProperty("Authorization", "Bearer instant-dev-alice")
        connection.connectTimeout = 3_000; connection.readTimeout = 3_000
        try { assertEquals(200, connection.responseCode); return JSONObject(connection.inputStream.bufferedReader().use { it.readText() }) }
        finally { connection.disconnect() }
    }
    private fun waitApi(predicate: () -> Boolean) { compose.waitUntil(20_000) { runCatching(predicate).getOrDefault(false) } }
    private fun finished(path: String = "/conversation"): Boolean {
        val conversation = get(path); val messages = conversation.getJSONArray("messages")
        return messages.length() > 0 && messages.getJSONObject(messages.length() - 1).getString("status") == "completed" && conversation.getJSONArray("activeSubmissions").length() == 0
    }

    @Test fun checklistPersistsAndReplyOpensANewTaskDraft() {
        scenario.close()
        val fixture = URL("$endpoint/fixture/feed-checklists").openConnection() as HttpURLConnection
        fixture.requestMethod = "POST"
        try { assertEquals(200, fixture.responseCode) } finally { fixture.disconnect() }
        launch()
        compose.openTab("brief")
        val checkbox = "brief.complete.eeeeeeeeeeeeeeeeeeeeeeee"
        showInBriefs(checkbox)
        compose.onNodeWithTag(checkbox).assertIsOff().performClick()
        compose.waitUntil(10_000) { runCatching { compose.onNodeWithTag(checkbox).assertIsOn(); true }.getOrDefault(false) }
        scenario.recreate(); compose.openTab("brief"); showInBriefs(checkbox)
        compose.onNodeWithTag(checkbox).assertIsOn().performClick()
        compose.waitUntil(10_000) { runCatching { compose.onNodeWithTag(checkbox).assertIsOff(); true }.getOrDefault(false) }
        val taskIds = { get("/tasks").getJSONArray("tasks").let { tasks -> (0 until tasks.length()).map { tasks.getJSONObject(it).getString("taskId") }.toSet() } }
        val before = taskIds()
        compose.onNodeWithTag("brief.action.eeeeeeeeeeeeeeeeeeeeeeee").performClick()
        waitTag("tasks.prompt")
        compose.onNodeWithTag("tasks.prompt").assertTextContains("Reply to the proposal", substring = true)
        compose.onNodeWithTag("newTask.send").assertExists()
        assertEquals(before, taskIds())
    }

    @Test fun readyRewindOpensItsReaderFromFeed() {
        scenario.close()
        val fixture = URL("$endpoint/fixture/feed-posts").openConnection() as HttpURLConnection
        fixture.requestMethod = "POST"
        try { assertEquals(200, fixture.responseCode) } finally { fixture.disconnect() }
        launch()
        compose.onNodeWithTag("nav.brief").performClick()
        waitTag("brief.list")
        waitTag("brief.action.dddddddddddddddddddddddd")
        compose.onNodeWithTag("brief.action.dddddddddddddddddddddddd").performClick()
        waitTag("echo.note-reader")
        compose.onNode(hasText("Making room for walks and creative time") and hasAnyAncestor(hasTestTag("echo.note-reader"))).assertExists()
    }

    @Test fun chatTasksBriefMemoriesAndEchoCompleteTheirMainFlows() {
        val message = "Hello Android — 你好 👋 ${UUID.randomUUID()}"
        compose.onNodeWithTag("chat.input").performTextInput(message)
        compose.onNodeWithTag("chat.send").performClick()
        hideKeyboard()
        waitApi { val rows = get("/conversation").getJSONArray("messages"); rows.length() >= 4 && rows.getJSONObject(rows.length() - 2).getString("text") == message && finished() }
        waitTag("chat.input")
        compose.onNodeWithTag("conversation.messages").performScrollToIndex(get("/conversation").getJSONArray("messages").length() - 1)
        assertTrue(device.wait(Until.hasObject(By.textContains("Hello Android")), 10_000))
        scenario.recreate()
        waitTag("chat.input")
        waitApi { finished() }
        assertTrue(device.wait(Until.hasObject(By.textContains("Hello Android")), 10_000))

        compose.onNodeWithTag("chat.input").performTextInput("slow reply for explicit Android cancellation")
        compose.onNodeWithTag("chat.send").performClick()
        waitTag("chat.cancel")
        compose.onNodeWithTag("chat.cancel").performClick()
        hideKeyboard()
        waitApi { val rows = get("/conversation").getJSONArray("messages"); rows.getJSONObject(rows.length() - 1).getString("status") == "cancelled" }

        compose.openTab("tasks")
        compose.onNodeWithTag("task.new").performClick()
        val taskTitle = "Plan a quiet Android weekend ${UUID.randomUUID().toString().take(8)}"
        compose.onNodeWithTag("tasks.prompt").performTextInput(taskTitle)
        compose.onNodeWithTag("newTask.send").performClick()
        waitTag("task.input"); hideKeyboard()
        var taskId = ""
        waitApi {
            val tasks = get("/tasks").getJSONArray("tasks")
            taskId = (0 until tasks.length()).map { tasks.getJSONObject(it) }.find { it.getString("title") == taskTitle }?.getString("taskId").orEmpty()
            taskId.isNotEmpty() && finished("/tasks/$taskId/conversation")
        }
        compose.onNodeWithTag("task.input").performTextInput("Add a riverside walking break.")
        compose.onNodeWithTag("task.send").performClick(); hideKeyboard()
        waitApi { val rows = get("/tasks/$taskId/conversation").getJSONArray("messages"); rows.length() >= 4 && rows.getJSONObject(rows.length() - 2).getString("text") == "Add a riverside walking break." && finished("/tasks/$taskId/conversation") }
        compose.onNodeWithContentDescription("Back").performClick()
        waitTag("nav.brief")
        compose.onNodeWithTag("nav.brief").performClick()
        waitTag("brief.list")
        val briefs = get("/today/briefs?cardVersion=6").getJSONArray("briefs")
        val brief = (0 until briefs.length()).map(briefs::getJSONObject).first { it.optJSONObject("content")?.optString("title") == "Make room for a good day" }
        val sourceId = brief.getJSONArray("sources").getJSONObject(0).getString("recordId")
        showInBriefs("brief.source.$sourceId")
        compose.onAllNodesWithText("Start with the smallest useful version").onFirst().assertExists()
        compose.onAllNodesWithTag("brief.source.$sourceId").onFirst().performScrollTo().performClick()
        compose.onNodeWithText("Original source").assertExists()
        val sourceText = get("/today/briefs/${brief.getString("id")}/sources/$sourceId").getString("text")
        compose.waitUntil(10_000) { compose.onAllNodesWithText(sourceText).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Back").performClick()

        compose.openGroupPage("about-you")
        compose.onNodeWithTag("aboutYou.tab.memories").performClick()
        compose.onNodeWithText("All Memories").performClick()
        waitTag("memories.list")
        val memoryCount = get("/memories/summary").getInt("total")
        val memory = get("/memories").getJSONArray("memories").getJSONObject(0)
        val memoryId = memory.getString("id")
        waitTag("memory.$memoryId")
        compose.onNodeWithText(memory.getString("content")).assertExists()
        compose.onNode(hasContentDescription("Forget memory") and hasAnyAncestor(hasTestTag("memory.$memoryId"))).performClick()
        compose.onNodeWithTag("confirm.delete").performClick()
        waitApi { get("/memories/summary").getInt("total") == memoryCount - 1 }
        repeat(2) { compose.onNodeWithContentDescription("Back").performClick() }
        compose.openGroupPage("memories")
        compose.onNodeWithContentDescription("Rewind settings").performClick()
        compose.onNodeWithText("Original recordings").performScrollTo().performClick()
        // Operate on this Brief's source even if a native capture test added a newer Rewind.
        val recordId = sourceId
        val timeline = get("/listening/timeline?timeZone=${java.net.URLEncoder.encode(java.time.ZoneId.systemDefault().id, "UTF-8")}").getJSONArray("days")
        val timelineKeys = (0 until timeline.length()).flatMap { dayIndex ->
            val day = timeline.getJSONObject(dayIndex)
            val ids = day.getJSONArray("ids")
            listOf("day:${day.getString("date")}") + (0 until ids.length()).map(ids::getString)
        }
        val recordIndex = timelineKeys.indexOf(recordId)
        assertTrue(recordIndex >= 0)
        compose.onNodeWithTag("echo.list").performScrollToIndex(recordIndex)
        waitTag("echo.$recordId")
        compose.onNodeWithTag("echo.$recordId").performClick()
        waitTag("echo.speakers.edit")
        compose.onNodeWithTag("echo.label").performScrollTo().performClick()
        compose.onNodeWithTag("echo.label.input").performTextReplacement("Android morning walk")
        compose.onNodeWithTag("echo.label.save").performClick(); hideKeyboard()
        waitApi { get("/listening/segments?ids=$recordId").getJSONArray("segments").getJSONObject(0).getJSONObject("location").getString("label") == "Android morning walk" }
        compose.onNodeWithText("Android morning walk").assertExists()
        compose.onNodeWithContentDescription("Delete Rewind").performClick()
        compose.onNodeWithTag("confirm.delete").performClick()
        waitTag("echo.list")
        waitApi { get("/listening/segments?ids=$recordId").getJSONArray("segments").length() == 0 }
        assertEquals("withdrawn", get("/today/briefs/${brief.getString("id")}").getString("status"))
    }
    @Test fun preferencesPersistAndEchoCanJumpBeyondTheInitialThirtyRecords() {
        compose.openMomentsPreferences()
        compose.onNodeWithContentDescription("Back").performClick()
        waitTag("brief.list")

        compose.openSettings()
        compose.onNodeWithTag("settings.account").performClick()
        waitEnabled("profile.name")
        compose.onNodeWithTag("profile.name").performTextReplacement("Android Explorer")
        hideKeyboard(); waitEnabled("profile.name.save")
        compose.onNodeWithTag("profile.name.save").performClick()
        waitTag("profile.name.saved")
        compose.enterGroup()
        compose.onNodeWithTag("group.header.details").performClick()
        waitApi { get("/profile").optString("displayName") == "Android Explorer" }
        waitTag("assistant.page")
        compose.onNodeWithTag("group.agent.picture").assertDoesNotExist()
        compose.onNodeWithContentDescription("Back").performClick()
        waitTag("group.tabs")
        // Language and region live on the account profile; the first load already matched it to this device.
        waitApi { get("/profile").getJSONArray("languages").length() >= 1 && get("/profile").optString("timeZone").isNotEmpty() }
        compose.openSettings()
        compose.onNodeWithTag("settings.list").performScrollToNode(hasTestTag("settings.appLanguage"))
        compose.onNodeWithTag("settings.appLanguage").assertTextContains("App language").assertTextContains("English")
        compose.onAllNodesWithTag("settings.languageRegion").assertCountEquals(0)
        compose.openGroupPage("assistant")
        compose.onNodeWithTag("agent.languageRegion").performClick()
        waitTag("languageRegion.list")
        pickerOption("languageRegion.language", "languageRegion.language.ja-JP").performClick()
        waitApi { get("/profile").getJSONArray("languages").getString(0) == "ja-JP" }
        waitEnabled("languageRegion.also.en-US")
        compose.onNodeWithTag("languageRegion.also.en-US").performScrollTo().performClick()
        waitApi { get("/profile").getJSONArray("languages").let { it.length() == 2 && it.getString(1) == "en-US" } }
        waitEnabled("languageRegion.region")
        pickerOption("languageRegion.region", "languageRegion.region.de-DE").performClick()
        waitApi { get("/profile").let { it.optString("locale") == "de-DE" && !it.getBoolean("localeAuto") } }
        waitEnabled("languageRegion.zone.auto")
        compose.onNodeWithTag("languageRegion.zone.auto").performScrollTo().performClick()
        waitApi { !get("/profile").getBoolean("timeZoneAuto") }
        waitEnabled("languageRegion.zone.choose")
        compose.onNodeWithTag("languageRegion.zone.choose").performScrollTo().performClick()
        waitEnabled("languageRegion.zone.search")
        compose.onNodeWithTag("languageRegion.zone.search").performTextInput("Tokyo")
        compose.onNodeWithTag("languageRegion.zone.Asia/Tokyo").performClick()
        waitApi { get("/profile").optString("timeZone") == "Asia/Tokyo" }
        waitEnabled("profile.city")
        compose.onNodeWithTag("profile.city").performScrollTo().performTextReplacement("Tokyo")
        waitEnabled("profile.country")
        compose.onNodeWithTag("profile.country").performScrollTo().performTextReplacement("Japan")
        hideKeyboard()
        waitEnabled("profile.city.save")
        compose.onNodeWithTag("profile.city.save").performScrollTo().performClick()
        waitTag("profile.city.saved")
        waitApi { get("/profile").getJSONObject("location").let { it.getString("city") == "Tokyo" && it.getString("country") == "Japan" && it.getString("source") == "manual" } }
        compose.onNodeWithContentDescription("Back").performClick()
        waitTag("assistant.page")
        compose.onNodeWithTag("group.agent.picture").assertDoesNotExist()
        compose.onNodeWithContentDescription("Back").performClick()
        waitTag("group.more")
        compose.backToGroups()
        scenario.recreate()
        compose.openSettings()
        compose.onAllNodesWithText("Android Explorer").onFirst().assertExists()
        compose.onNodeWithContentDescription("Back").performClick()
        // Simulate a fresh local profile cache, retaining the authenticated fixture account.
        // A new ViewModel must restore the same name/look from the real HTTP profile routes.
        scenario.close()
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as ImpoApplication
        runBlocking { app.settings.update(checkNotNull(app.auth.state.value.account).id) { ProfileCache() } }
        scenario = ActivityScenario.launch(Intent(app, MainActivity::class.java).putExtra("impo.test.api", endpoint))
        compose.openSettings()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Android Explorer").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Back").performClick()
        compose.enterGroup()
        compose.onNodeWithTag("group.header.details").performClick()
        waitTag("assistant.page")
        compose.onNodeWithTag("group.agent.picture").assertDoesNotExist()
        compose.onNodeWithContentDescription("Back").performClick()
        // Chosen values survive a fresh cache and the device sync that follows each load.
        get("/profile").let { profile ->
            assertEquals(listOf("ja-JP", "en-US"), (0 until profile.getJSONArray("languages").length()).map { profile.getJSONArray("languages").getString(it) })
            assertEquals("de-DE", profile.getString("locale")); assertEquals("Asia/Tokyo", profile.getString("timeZone"))
            assertEquals("Tokyo", profile.getJSONObject("location").getString("city"))
        }
        compose.openGroupPage("assistant")
        compose.onNodeWithTag("agent.languageRegion").performClick()
        waitTag("languageRegion.list")
        pickerOption("languageRegion.language", "languageRegion.language.ja-JP").assertIsSelected()
        closePicker()
        pickerOption("languageRegion.region", "languageRegion.region.de-DE").assertIsSelected()
        closePicker()
        compose.onNodeWithTag("profile.city").performScrollTo().assertTextContains("Tokyo")
        compose.onNodeWithContentDescription("Back").performClick()
        waitTag("assistant.page")
        compose.onNodeWithTag("group.agent.picture").assertDoesNotExist()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.openGroupPage("memories")
        compose.onNodeWithContentDescription("Rewind settings").performClick()
        compose.onNodeWithText("Original recordings").performScrollTo().performClick()
        val days = get("/listening/timeline?timeZone=UTC").getJSONArray("days")
        assertTrue(days.length() >= 3)
        val oldest = days.getJSONObject(days.length() - 1)
        val firstOldRecord = oldest.getJSONArray("ids").getString(0)
        compose.onNodeWithTag("echo.dates").performClick()
        compose.onNodeWithText("${oldest.getString("date")} · ${oldest.getJSONArray("ids").length()}").performClick()
        waitTag("echo.$firstOldRecord")
        compose.onNodeWithTag("echo.$firstOldRecord").assertIsDisplayed().performClick()
        waitTag("echo.transcript")
        val record = get("/listening/segments?ids=$firstOldRecord").getJSONArray("segments").getJSONObject(0)
        compose.onNodeWithTag("echo.transcript").assertTextEquals(record.getString("transcript"))
    }

    @Test fun connectorBrowserAuthorizationIsConfirmedOnReturnAndCanBeDisconnected() {
        compose.openGroupPage("connections")
        compose.onNodeWithTag("connections.list").performScrollToNode(hasTestTag("connections.search"))
        compose.onNodeWithTag("connections.search").performTextInput("Gmail")
        hideKeyboard()
        compose.onNodeWithTag("connections.list").performScrollToNode(hasTestTag("connector.gmail"))
        waitTag("connector.gmail")
        fun disconnect() {
            compose.onNode(hasText("Disconnect") and hasAnyAncestor(hasTestTag("connector.gmail"))).performScrollTo().performClick()
            compose.onAllNodesWithText("Disconnect").onLast().performClick()
            waitApi { get("/connectors/gmail").getString("status") == "disconnected" }
            compose.waitUntil(10_000) { compose.onAllNodes(hasText("Connect") and hasAnyAncestor(hasTestTag("connector.gmail"))).fetchSemanticsNodes().isNotEmpty() }
        }
        if (get("/connectors/gmail").getString("status") == "connected") disconnect()
        compose.onNode((hasText("Connect") or hasText("Reconnect") or hasText("Continue connection")) and hasAnyAncestor(hasTestTag("connector.gmail"))).performScrollTo().performClick()
        // This browser is the fixture's explicit synthetic authorization form, never a real provider.
        val deadline = System.currentTimeMillis() + 30_000
        var authorized = false
        while (System.currentTimeMillis() < deadline && !authorized) {
            val button = device.findObject(By.text("Connect development account"))
            if (button != null) { button.click(); authorized = device.wait(Until.hasObject(By.textContains("Development connection ready")), 5_000) }
            else {
                listOf("Use without an account", "Accept & continue", "No thanks", "Got it").firstNotNullOfOrNull { label -> device.findObject(By.pkg("com.android.chrome").text(label)) }?.click()
                Thread.sleep(150)
            }
        }
        assertTrue("Synthetic authorization page should open and accept its development account", authorized)
        assertEquals("connected", get("/connectors/gmail").getString("status"))
        val appPackage = InstrumentationRegistry.getInstrumentation().targetContext.packageName
        // Custom Tabs can leave the app's accessibility tree behind their window.
        // Return until Impo is actually foreground, so its resume refresh runs.
        repeat(3) { if (device.currentPackageName != appPackage) { device.pressBack(); device.waitForIdle(1_000) } }
        assertEquals(appPackage, device.currentPackageName)
        waitTag("connector.gmail")
        try {
            compose.waitUntil(10_000) { compose.onAllNodes(hasText("Disconnect") and hasAnyAncestor(hasTestTag("connector.gmail"))).fetchSemanticsNodes().isNotEmpty() }
        } catch (failure: ComposeTimeoutException) {
            compose.onRoot(useUnmergedTree = true).printToLog("ImpoConnectorReturn")
            throw failure
        }
        disconnect()
    }

}
