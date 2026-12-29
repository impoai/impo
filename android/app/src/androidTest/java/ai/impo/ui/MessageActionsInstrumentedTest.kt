package ai.impo.ui

import android.content.Intent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import ai.impo.MainActivity
import org.junit.Assert.*
import org.junit.ClassRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class) class MessageActionsInstrumentedTest {
    @get:Rule val compose = createEmptyComposeRule()
    companion object { @JvmField @ClassRule val english = EnglishApp() }
    private val device get() = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    @Test fun feedbackIsSavedAndRestoredAndReplyOnlyPreparesADraft() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java).putExtra("impo.test.api", "http://127.0.0.1:3011")).use { scenario ->
            openReplyMore()
            saveAppearanceScreenshot("reply-more-menu.png")
            compose.onNodeWithTag("reply.feedback.positive").performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("reply.feedback.positive").fetchSemanticsNodes().isEmpty() }
            openReplyMore()
            compose.onNodeWithTag("reply.feedback.positive").assertIsSelected()
            device.pressBack()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("reply.feedback.positive").fetchSemanticsNodes().isEmpty() }
            scenario.recreate()
            openReplyMore()
            compose.waitUntil(8_000) { runCatching { compose.onNodeWithTag("reply.feedback.positive").assertIsSelected() }.isSuccess }
            device.pressBack()
            openMenu()
            saveAppearanceScreenshot("message-menu.png")
            compose.onAllNodesWithTag("reply.feedback.positive").assertCountEquals(0)
            compose.onNodeWithTag("message.menu.reply").performClick()
            compose.waitUntil(5_000) { compose.onAllNodes(hasText("Hello Android", substring = true) and hasAnyAncestor(hasTestTag("chat.quote"))).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("chat.input").assert(!hasText("Hello Android", substring = true))
            compose.onNodeWithTag("message.menu.copy").assertDoesNotExist()
        }
    }
    @Test fun selectTextSelectsInPlaceWithoutAPanelAndCopyCopiesTheCompleteMessage() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java).putExtra("impo.test.api", "http://127.0.0.1:3011")).use { scenario ->
            openMenu(); compose.onNodeWithTag("message.menu.select").performClick()
            compose.waitUntil(5_000) { selectedMessageText(scenario.activity()) != null }
            val selected = checkNotNull(selectedMessageText(scenario.activity()))
            assertTrue(selected.isNotBlank() && '\n' !in selected)
            compose.onNodeWithTag("message.menu.preview").assertDoesNotExist()
            compose.onAllNodesWithText("Copy all").assertCountEquals(0)
            device.awaitNativeSelectionCopy()
            openMenu()
            compose.waitUntil(5_000) { selectedMessageText(scenario.activity()) == null }
            compose.onNodeWithTag("message.menu.copy").performClick()
            val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            compose.runOnIdle { assertTrue(clipboard.primaryClip!!.getItemAt(0).text.toString().contains("Hello Android")) }
        }
    }
    @Test fun replyRowCopiesRatesAndReadsAloud() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java).putExtra("impo.test.api", "http://127.0.0.1:3011")).use { scenario ->
            compose.enterGroup()
            awaitTag("reply.actions")
            fun row(tag: String) = compose.onAllNodesWithTag(tag, useUnmergedTree = true).onLast()
            row("reply.copy").performScrollTo().assertContentDescriptionEquals("Copy").performClick()
            val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            compose.runOnIdle { assertTrue(clipboard.primaryClip!!.getItemAt(0).text.toString().contains("Hello Android")) }
            fun feedback(choose: Boolean) {
                row("reply.more").performScrollTo().performClick()
                awaitTag("reply.feedback.negative")
                if (choose) {
                    compose.onNodeWithTag("reply.feedback.negative").performClick()
                    compose.waitUntil(5_000) { compose.onAllNodesWithTag("reply.feedback.negative").fetchSemanticsNodes().isEmpty() }
                }
            }
            feedback(choose = true)
            feedback(choose = false)
            compose.waitUntil(8_000) { runCatching { compose.onNodeWithTag("reply.feedback.negative").assertIsSelected() }.isSuccess }
            compose.onNodeWithTag("reply.feedback.positive").assertIsNotSelected()
            device.pressBack()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("reply.feedback.negative").fetchSemanticsNodes().isEmpty() }
            feedback(choose = true)
            feedback(choose = false)
            compose.onNodeWithTag("reply.feedback.negative").assertIsSelected()
            device.pressBack()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("reply.feedback.negative").fetchSemanticsNodes().isEmpty() }
            // The fixture's usage line is present because it reads as an admin (--usage).
            if (compose.onAllNodesWithTag("reply.usage").fetchSemanticsNodes().isNotEmpty()) row("reply.usage").assertTextContains(" in ", substring = true)
            row("reply.read").assertContentDescriptionEquals("Read aloud").performClick()
            row("reply.read").assertContentDescriptionEquals("Stop reading")
            compose.waitUntil(10_000) { compose.onAllNodesWithTag("reply.read.playing", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
            saveAppearanceScreenshot("reply-actions-reading.png")
            // The development voice is at most ten seconds long; the row returns to idle on its own.
            compose.waitUntil(20_000) { runCatching { row("reply.read").assertContentDescriptionEquals("Read aloud") }.isSuccess }
            row("reply.read").performClick()
            compose.waitUntil(10_000) { compose.onAllNodesWithTag("reply.read.playing", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
            row("reply.read").performClick()
            row("reply.read").assertContentDescriptionEquals("Read aloud")
            row("reply.more").performClick()
            compose.onNodeWithTag("reply.menu.select.text").performClick()
            compose.waitUntil(5_000) { selectedMessageText(scenario.activity()) != null }
            compose.onAllNodesWithText("Copy all").assertCountEquals(0)
            device.awaitNativeSelectionCopy()
        }
    }
    private fun openMenu() {
        compose.enterGroup()
        awaitTag("chat.input")
        var native = device.wait(Until.findObject(By.pkg("ai.impo.android.debug").clazz(android.widget.TextView::class.java).textContains("Hello Android")), 5_000)
        for (attempt in 0..<6) {
            if (native != null) break
            device.swipe(device.displayWidth / 2, device.displayHeight / 3, device.displayWidth / 2, device.displayHeight * 3 / 4, 25)
            native = device.wait(Until.findObject(By.pkg("ai.impo.android.debug").clazz(android.widget.TextView::class.java).textContains("Hello Android")), 1_000)
        }
        checkNotNull(native).longClick(); awaitTag("message.menu.copy")
    }
    private fun openReplyMore() {
        compose.enterGroup()
        awaitTag("reply.actions")
        compose.onAllNodesWithTag("reply.more", useUnmergedTree = true).onLast().performScrollTo().performClick()
        awaitTag("reply.feedback.positive")
    }
    private fun ActivityScenario<MainActivity>.activity(): MainActivity { var found: MainActivity? = null; onActivity { found = it }; return checkNotNull(found) }
    private fun awaitTag(tag: String) { compose.waitUntil(15_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() } }
}
