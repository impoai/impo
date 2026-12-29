package ai.impo.ui

import android.content.Intent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import ai.impo.MainActivity
import ai.impo.ImpoApplication
import ai.impo.data.Appearance
import org.junit.Before
import org.junit.ClassRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.Assert.assertEquals
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

@RunWith(AndroidJUnit4::class) class EchoNotesInstrumentedTest {
    @get:Rule val compose = createEmptyComposeRule()
    companion object { @JvmField @ClassRule val english = EnglishApp() }
    private val title = "Making room for walks and creative time"
    private fun awaitTag(tag: String) { compose.waitUntil(20_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() } }
    private fun waitText(text: String) { compose.waitUntil(20_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() } }
    private fun showInReader(matcher: SemanticsMatcher) {
        compose.waitUntil(20_000) { runCatching { compose.onNodeWithTag("echo.note-reader").performScrollToNode(matcher) }.isSuccess }
    }
    /** The Rewind list is lazy: Rewinds saved on this phone by earlier tests can push a row below the composed viewport, so scroll to it. */
    private fun waitListed(text: String) {
        val deadline = System.currentTimeMillis() + 20_000
        while (true) {
            val found = runCatching { compose.onNodeWithTag("echo.notes").performScrollToNode(hasText(text)) }.isSuccess
            if (found) return
            if (System.currentTimeMillis() > deadline) throw AssertionError("\"$text\" never appeared in the Rewind list")
            Thread.sleep(250)
        }
    }
    private fun fixture(mode: String? = null, resource: String = "echo-notes"): JSONObject {
        val connection = URL("http://127.0.0.1:3011/fixture/$resource${mode?.let { "?mode=$it" } ?: ""}").openConnection() as HttpURLConnection
        connection.requestMethod = if (mode == null) "GET" else "POST"
        return try { val body = connection.inputStream.bufferedReader().use { it.readText() }; if (body.isBlank()) JSONObject() else JSONObject(body) } finally { connection.disconnect() }
    }
    @Before fun restoreSeededRecordings() { fixture("reset", "echo-recordings") }
    @Test fun sessionsNamesFullTranscriptCitationsAndQuestionsStayConnected() {
        fixture("reset"); fixture("reset", "echo-sessions")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = (context.applicationContext as ImpoApplication).appearance
        val original = store.appearance.value
        try {
            ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java).putExtra("impo.test.api", "http://127.0.0.1:3011")).use {
                compose.enterGroup()
                compose.onNodeWithTag("nav.gadgets").assertDoesNotExist()
                compose.openGroupPage("memories")
                waitListed(title)
                compose.onNodeWithText("Memories").assertDoesNotExist()
                for (appearance in listOf(Appearance.Light, Appearance.Dark)) {
                    compose.runOnIdle { store.set(appearance) }; compose.waitForIdle(); Thread.sleep(350)
                    saveAppearanceScreenshot("rewind-list-${appearance.value}.png")
                }
                compose.onNodeWithText(title).performClick()
                awaitTag("echo.speaker.S0")
                compose.onNodeWithText("Overview").assertDoesNotExist()
                for (appearance in listOf(Appearance.Light, Appearance.Dark)) {
                    compose.runOnIdle { store.set(appearance) }; compose.waitForIdle(); Thread.sleep(350)
                    saveAppearanceScreenshot("rewind-note-${appearance.value}.png")
                }
                compose.onNodeWithTag("echo.speaker.S0").performClick()
                awaitTag("echo.speaker-name")
                compose.onNodeWithTag("echo.speaker-name").performTextInput("Alex")
                compose.onNodeWithText("Save").performScrollTo().performClick()
                compose.waitUntil(20_000) { compose.onAllNodesWithTag("echo.speaker-name").fetchSemanticsNodes().isEmpty() }
                compose.onNodeWithTag("echo.speaker.S0").assertTextContains("Alex")
                // Bring the overview (people, heading, overview) to the top so its first citation is on screen on any display size.
                compose.onNodeWithTag("echo.note-reader").performScrollToIndex(2)
                compose.onAllNodesWithContentDescription("Source 1")[0].performClick()
                waitText("Open original Rewind")
                compose.onNodeWithText("Open original Rewind").performClick()
                waitText("Which voice is yours?")
                compose.onNodeWithContentDescription("Back").performClick()
                showInReader(hasTestTag("echo.speaker.S0"))
                compose.onNodeWithTag("echo.note-reader").performScrollToNode(hasTestTag("echo.open-transcript"))
                compose.onNodeWithTag("echo.open-transcript").performClick()
                awaitTag("echo.transcript")
                val uncited = "This final sentence is part of the complete transcription, even though the summary does not cite it."
                compose.onNodeWithTag("echo.transcript").performScrollToNode(hasText(uncited))
                compose.onNodeWithText(uncited).assertExists()
                saveAppearanceScreenshot("rewind-transcript.png")
                compose.onNodeWithContentDescription("Back").performClick()
                awaitTag("echo.question.input")
                compose.onNodeWithTag("echo.question.input").performTextInput("What did Alex suggest?")
                compose.onNodeWithTag("echo.question.send").performClick()
                awaitTag("task.input")
                compose.onNodeWithContentDescription("Back").performClick()
                awaitTag("echo.question.input")
                compose.onNodeWithTag("echo.note-reader").performScrollToNode(hasText("What did Alex suggest?"))
                compose.onNode(hasText("What did Alex suggest?") and hasAnyAncestor(hasTestTag("echo.note-reader"))).assertExists()
            }
        } finally { store.set(original); fixture("reset") }
    }
    @Test fun earlierSessionsRetryWithoutLosingAlreadyLoadedHistory() {
        fixture("paged-error")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        try {
            ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java).putExtra("impo.test.api", "http://127.0.0.1:3011")).use {
                compose.openGroupPage("memories"); waitListed(title)
                compose.onNodeWithTag("echo.notes").performScrollToNode(hasText("Earlier Rewinds"))
                compose.onNodeWithText("Earlier Rewinds").performClick()
                waitText("Couldn't load earlier Rewinds. Try again.")
                val attempts = fixture().getJSONArray("requests").length()
                Thread.sleep(500)
                assertEquals(attempts, fixture().getJSONArray("requests").length())
                compose.onNodeWithContentDescription("Retry").performClick()
                compose.waitUntil(20_000) { fixture().getJSONArray("requests").length() > attempts }
                compose.onNodeWithTag("echo.notes").performScrollToNode(hasText("Earlier reflection 10"))
                compose.onNodeWithText("Earlier reflection 10").assertExists()
                compose.onNodeWithTag("echo.notes").performScrollToIndex(0)
                compose.onNodeWithTag("echo.notes").performScrollToNode(hasText(title))
                compose.onNodeWithText(title).assertExists()
            }
        } finally { fixture("reset") }
    }
    @Test fun filteredEmptyPageStillOffersOlderRewinds() {
        fixture("reset"); fixture("empty-page", "echo-sessions")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        try {
            ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java).putExtra("impo.test.api", "http://127.0.0.1:3011")).use {
                compose.openGroupPage("memories")
                waitListed("Earlier Rewinds")
                compose.onNodeWithText("No speech was detected.").assertDoesNotExist()
                compose.onNodeWithText("Earlier Rewinds").performClick(); waitListed(title)
            }
        } finally { fixture("reset", "echo-sessions") }
    }
    @Test fun liveChaptersAndSpeakerConflictsKeepTheReaderUsable() {
        fixture("reset"); fixture("live", "echo-sessions")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        try {
            ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java).putExtra("impo.test.api", "http://127.0.0.1:3011")).use {
                compose.openGroupPage("memories"); waitListed(title)
                compose.onNodeWithText(title).performClick()
                showInReader(hasText("A live conversation"))
                compose.onNodeWithTag("echo.question.input").assertDoesNotExist()
                compose.onNodeWithTag("echo.note-reader").performScrollToNode(hasTestTag("echo.open-transcript"))
                compose.onNodeWithTag("echo.open-transcript").performClick(); awaitTag("echo.transcript")
                compose.onNodeWithTag("echo.transcript").performScrollToNode(hasText("I would like to make more time for walking this week."))
                compose.onNodeWithText("I would like to make more time for walking this week.").assertExists()
                fixture("speaker-conflict", "echo-sessions")
                compose.onNodeWithContentDescription("Back").performClick(); awaitTag("echo.note-reader")
                // The reader only polls a recording session every 30s; refresh so the summarized session (and its composer) loads now.
                compose.onNodeWithContentDescription("Refresh note").performClick(); awaitTag("echo.question.input")
                compose.onNodeWithTag("echo.note-reader").performScrollToIndex(0)
                compose.onNodeWithTag("echo.speaker.S0").performClick()
                compose.onNodeWithTag("echo.speaker-name").performTextInput("Morgan")
                compose.onNodeWithText("Save").performScrollTo().performClick(); waitText("Refresh this Rewind.")
                compose.onNodeWithTag("echo.speaker-name").assertTextContains("Morgan")
                compose.onNodeWithText("Save").performScrollTo().performClick()
                compose.waitUntil(20_000) { compose.onAllNodesWithTag("echo.speaker-name").fetchSemanticsNodes().isEmpty() }
                compose.onNodeWithTag("echo.speaker.S0").assertTextContains("Morgan")
            }
        } finally { fixture("reset", "echo-sessions") }
    }

}
