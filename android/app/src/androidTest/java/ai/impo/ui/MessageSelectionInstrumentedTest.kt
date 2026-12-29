package ai.impo.ui

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import ai.impo.client.ConversationMessage
import ai.impo.client.ConversationState
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.util.regex.Pattern
import org.junit.Assert.*
import org.junit.ClassRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

internal fun selectedMessageText(activity: Activity): String? {
    var found: String? = null
    InstrumentationRegistry.getInstrumentation().runOnMainSync {
        found = activity.window.decorView.messageTextViews().firstOrNull { it.hasSelection() }
            ?.let { it.text.substring(it.selectionStart, it.selectionEnd) }
    }
    return found
}

internal fun assertSelectionColor(activity: Activity, expected: Color, handle: Color = expected) {
    var highlight = 0
    var handles = emptyList<Int>()
    InstrumentationRegistry.getInstrumentation().runOnMainSync {
        val view = checkNotNull(activity.window.decorView.messageTextViews().firstOrNull { it.hasSelection() })
        highlight = view.highlightColor
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) handles = listOfNotNull(view.textSelectHandleLeft, view.textSelectHandleRight).map(::paintedColor)
    }
    assertEquals("highlight", expected.copy(alpha = 0.3f).toArgb(), highlight)
    handles.forEach { assertEquals("handle", handle.toArgb(), it) }
}

private fun paintedColor(drawable: Drawable): Int {
    val bounds = drawable.copyBounds()
    val width = drawable.intrinsicWidth.coerceAtLeast(1)
    val height = drawable.intrinsicHeight.coerceAtLeast(1)
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    drawable.setBounds(0, 0, width, height)
    drawable.draw(Canvas(bitmap))
    drawable.bounds = bounds
    val pixels = IntArray(width * height).also { bitmap.getPixels(it, 0, width, 0, 0, width, height) }
    bitmap.recycle()
    return pixels.filter { it ushr 24 == 0xFF }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key ?: 0
}

internal fun AndroidComposeTestRule<*, *>.assertNoSelectionPanel() {
    onNodeWithTag("message.menu.preview").assertDoesNotExist()
    onAllNodesWithText("Copy all").assertCountEquals(0)
    onAllNodesWithText("Done").assertCountEquals(0)
}

internal fun UiDevice.awaitNativeSelectionCopy(): UiObject2 =
    checkNotNull(wait(Until.findObject(By.text(Pattern.compile("copy", Pattern.CASE_INSENSITIVE))), 5_000)) {
        "Android's own selection toolbar should offer Copy over the message"
    }

@RunWith(AndroidJUnit4::class)
class MessageSelectionInstrumentedTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    companion object { @JvmField @ClassRule val english = EnglishApp() }
    private val device get() = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    private val time = "2026-12-02T08:00:00Z"
    private var palette = LightImpoColors

    private fun show(vararg messages: ConversationMessage) {
        compose.setContent { ImpoTheme {
            palette = LocalImpoColors.current
            ConversationBody(ConversationState(conversationId = "main", messages = messages.toList()),
                Modifier.fillMaxSize().background(Paper).safeDrawingPadding(), "Impo", { error("No download expected") }, send = {})
        } }
        compose.waitForIdle()
    }

    private fun selected() = selectedMessageText(compose.activity)

    @Test fun ownMessageSelectTextSelectsThePressedParagraphInPlace() {
        val first = "Pick up the bread on the way home."
        show(ConversationMessage("own", "user", 1, "$first\nThen call Sam about Sunday.", "completed", time))
        compose.onNodeWithText(first, substring = true).performTouchInput { longClick(Offset(12f, 12f)) }
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("message.menu.select").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("message.menu.select").performClick()
        compose.waitUntil(5_000) { selected() != null }
        assertEquals(first, selected())
        compose.assertNoSelectionPanel()
        device.awaitNativeSelectionCopy()
        assertSelectionColor(compose.activity, palette.onOwnBubble, palette.ownBubbleHandle)
        saveAppearanceScreenshot("message-select-in-place.png")
        compose.onNodeWithTag("conversation.messages").performTouchInput { click(Offset(4f, 4f)) }
        compose.waitUntil(5_000) { selected() == null }
        compose.waitUntil(5_000) { compose.onAllNodesWithText(first, substring = true).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun anotherMembersMessageOpensTheSameMenuAndSelectsInPlace() {
        val words = "Dinner is at seven tonight."
        show(ConversationMessage("member", "user", 1, words, "completed", time,
            author = ai.impo.client.MessageAuthor(kind = "member", name = "Robin", self = false)))
        compose.onNodeWithText(words).performTouchInput { longClick() }
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("message.menu.select").fetchSemanticsNodes().isNotEmpty() }
        listOf("message.menu.reply", "message.menu.copy", "message.menu.share").forEach { compose.onNodeWithTag(it).assertExists() }
        compose.onNodeWithTag("message.menu.select").performClick()
        compose.waitUntil(5_000) { selected() != null }
        assertEquals(words, selected())
        compose.assertNoSelectionPanel()
        assertSelectionColor(compose.activity, palette.forest)
    }

    @Test fun attachmentOnlyMessageMenuHasNoSelectText() {
        val file = buildJsonObject {
            put("type", "data-instant-file")
            putJsonObject("data") { put("schemaVersion", 1); put("fileId", "file-plan"); put("name", "plan.pdf"); put("mediaType", "application/pdf"); put("sizeBytes", 2048) }
        }
        show(ConversationMessage("files", "user", 1, "", "completed", time, parts = listOf(file)))
        compose.onNodeWithTag("message.file").performTouchInput { longClick() }
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("message.menu.copy").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("message.menu.select").assertDoesNotExist()
    }

    @Test fun replyMoreSelectTextSelectsTheWholeReplyInPlace() {
        val reply = "Here is a plan for the week. Keep one clear priority each day."
        show(ConversationMessage("reply", "assistant", 1, reply, "completed", time))
        compose.onNodeWithTag("reply.more").performClick()
        compose.onNodeWithTag("reply.menu.select.text").performClick()
        compose.waitUntil(5_000) { selected() != null }
        assertEquals(reply, selected())
        compose.assertNoSelectionPanel()
        device.awaitNativeSelectionCopy()
        assertSelectionColor(compose.activity, palette.forest)
    }
}
