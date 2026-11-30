package ai.impo.ui

import android.content.Intent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import ai.impo.MainActivity
import ai.impo.ImpoApplication
import ai.impo.data.Appearance
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class) class ChatSidebarInstrumentedTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun gesturesSearchAndTaskReturnPreserveTheChatDraft() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = (context.applicationContext as ImpoApplication).appearance
        val original = store.appearance.value
        try {
            ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java).putExtra("impo.test.api", "http://127.0.0.1:3011")).use {
                awaitTag("chat.sidebar")
                compose.onNodeWithTag("nav.tasks").assertDoesNotExist()
                compose.onNodeWithTag("chat.input").performTextInput("Keep my draft")
                for (mode in listOf(Appearance.Light, Appearance.Dark)) {
                    compose.runOnIdle { store.set(mode) }
                    compose.onNodeWithTag("chat.sidebar").performClick()
                    awaitTag("sidebar.conversations.new")
                    compose.waitForIdle()
                    saveAppearanceScreenshot("sidebar-${mode.value}.png")
                    compose.onNodeWithTag("sidebar.search").performTextInput("no-such-task-8fa2")
                    compose.onNodeWithText("No matching conversations").assertExists()
                    compose.onNodeWithTag("sidebar.search").performTextClearance()
                    compose.waitForIdle()
                    compose.onNodeWithTag("sidebar.close").performClick()
                    awaitTag("chat.sidebar")
                    compose.onNodeWithTag("sidebar.edge").performTouchInput { swipe(Offset(8f, height * .4f), Offset(900f, height * .4f), 500) }
                    awaitTag("sidebar.conversations.new")
                    compose.onNodeWithTag("sidebar.panel").performTouchInput { swipeLeft() }
                    awaitTag("chat.sidebar")
                }
                // Compose touch injection bypasses Android's system Back gesture.
                // Inject a real edge swipe as well on the gestural-navigation emulator.
                val metrics = context.resources.displayMetrics
                val middle = metrics.heightPixels / 2
                val end = metrics.widthPixels * 3 / 4
                val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
                android.os.ParcelFileDescriptor.AutoCloseInputStream(
                    automation.executeShellCommand("input swipe 4 $middle $end $middle 500")
                ).use { it.readBytes() }
                awaitTag("sidebar.conversations.new")
                automation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
                awaitTag("chat.sidebar")
                compose.onNodeWithTag("chat.sidebar").performClick()
                compose.onNodeWithTag("sidebar.conversations.new").performClick()
                awaitTag("tasks.prompt")
                compose.onNodeWithTag("tasks.prompt").performTextInput("Plan a quiet afternoon")
                compose.onNodeWithTag("tasks.create").performClick()
                awaitTag("task.input")
                compose.onNodeWithContentDescription("Back").performClick()
                awaitTag("chat.input")
                compose.onNodeWithTag("chat.input").assertTextContains("Keep my draft")
                compose.onNodeWithTag("chat.sidebar").performClick()
                compose.onNodeWithTag("sidebar.scheduled").performClick()
                awaitTag("schedule.new")
            }
        } finally { store.set(original) }
    }

    private fun awaitTag(tag: String) {
        compose.waitUntil(20_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
    }
}
