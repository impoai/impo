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
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class) class MessageActionsInstrumentedTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val device get() = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    @Test fun feedbackIsSavedAndRestoredAndReplyOnlyPreparesADraft() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java).putExtra("impo.test.api", "http://127.0.0.1:3011")).use {
            openMenu()
            awaitTag("message.feedback.positive")
            compose.waitUntil(8_000) { compose.onAllNodesWithText("Loading feedback…").fetchSemanticsNodes().isEmpty() }
            saveAppearanceScreenshot("message-menu.png")
            compose.onNodeWithTag("message.feedback.positive").performClick()
            compose.waitUntil(8_000) { compose.onAllNodesWithText("Feedback saved").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("message.feedback.positive").assertIsSelected()
            device.pressBack()
            openMenu()
            compose.waitUntil(8_000) { compose.onAllNodesWithText("Feedback saved").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("message.feedback.positive").assertIsSelected()
            compose.onNodeWithTag("message.menu.reply").performClick()
            compose.onNodeWithTag("chat.input").assertTextContains("> Hello Android", substring = true)
            compose.onNodeWithTag("message.menu.copy").assertDoesNotExist()
        }
    }
    @Test fun selectOpensNativeSelectionAndCopyCopiesTheCompleteMessage() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java).putExtra("impo.test.api", "http://127.0.0.1:3011")).use {
            openMenu(); compose.onNodeWithTag("message.menu.select").performClick()
            compose.onNodeWithText("Copy all").assertExists()
            compose.onNodeWithText("Copy all").performClick()
            compose.onNodeWithText("Done").performClick()
            openMenu(); compose.onNodeWithTag("message.menu.copy").performClick()
            val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            compose.runOnIdle { assertTrue(clipboard.primaryClip!!.getItemAt(0).text.toString().contains("Hello Android")) }
        }
    }
    @Test fun replyRowCopiesRatesAndReadsAloud() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java).putExtra("impo.test.api", "http://127.0.0.1:3011")).use {
            awaitTag("reply.actions")
            fun row(tag: String) = compose.onAllNodesWithTag(tag, useUnmergedTree = true).onLast()
            row("reply.copy").performScrollTo().assertContentDescriptionEquals("Copy").performClick()
            val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            compose.runOnIdle { assertTrue(clipboard.primaryClip!!.getItemAt(0).text.toString().contains("Hello Android")) }
            row("reply.feedback.negative").performClick()
            compose.waitUntil(8_000) { runCatching { row("reply.feedback.negative").assertIsSelected() }.isSuccess }
            row("reply.feedback.negative").performClick()
            row("reply.feedback.negative").assertIsSelected()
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
            compose.onNodeWithText("Copy all").assertExists()
            compose.onNodeWithText("Done").performClick()
        }
    }
    private fun openMenu() {
        awaitTag("chat.input")
        var native = device.wait(Until.findObject(By.pkg("ai.impo.android.debug").clazz(android.widget.TextView::class.java).textContains("Hello Android")), 5_000)
        for (attempt in 0..<6) {
            if (native != null) break
            device.swipe(device.displayWidth / 2, device.displayHeight / 3, device.displayWidth / 2, device.displayHeight * 3 / 4, 25)
            native = device.wait(Until.findObject(By.pkg("ai.impo.android.debug").clazz(android.widget.TextView::class.java).textContains("Hello Android")), 1_000)
        }
        checkNotNull(native).longClick(); awaitTag("message.menu.copy")
    }
    private fun awaitTag(tag: String) { compose.waitUntil(15_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() } }
}
