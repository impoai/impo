package ai.impo.ui

import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import ai.impo.client.ConversationMessage
import ai.impo.client.ConversationState
import ai.impo.data.Appearance
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.ClassRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class) class ChatDaySeparatorsInstrumentedTest {
    @get:Rule val compose = createComposeRule()
    companion object { @JvmField @ClassRule val english = EnglishApp() }

    private fun message(id: Int, day: LocalDate, text: String = "Message $id") = ConversationMessage(
        "message-$id", "user", id, text, "completed", day.atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toString())

    @Test fun datesAreAccessibleAndReadableInBothAppearances() {
        val today = LocalDate.now()
        val noon = if (DateFormat.is24HourFormat(InstrumentationRegistry.getInstrumentation().targetContext)) "12:00" else "12:00 PM"
        val appearance = mutableStateOf(Appearance.Light)
        val state = ConversationState(conversationId = "main", messages = listOf(
            message(1, LocalDate.of(today.year - 1, 1, 15), "A plan from last year."),
            message(2, today.minusDays(1), "Yesterday's conversation."),
            message(3, today.minusDays(1), "This message has no timestamp.").copy(createdAt = ""),
            message(4, today.minusDays(1), "Still the same conversation day."),
            message(5, today, "A fresh thought for today."),
        ))
        compose.setContent { ImpoTheme(appearance.value) {
            ConversationBody(state, Modifier.fillMaxSize().background(Paper).safeDrawingPadding(), "Impo", { error("No download expected") }, send = {})
        } }
        for (mode in listOf(Appearance.Light, Appearance.Dark)) {
            compose.runOnIdle { appearance.value = mode }
            compose.waitForIdle()
            compose.onNodeWithText("1/15/${today.year - 1} $noon").assertIsDisplayed()
            compose.onNodeWithText("Yesterday $noon").assertIsDisplayed()
            compose.onNodeWithText(noon).assertIsDisplayed()
            compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)).assertCountEquals(3)
            compose.onNodeWithTag("chat.timeLabel.message-3").assertDoesNotExist()
            compose.onNodeWithTag("chat.timeLabel.message-4").assertDoesNotExist()
            saveAppearanceScreenshot("chat-days-${mode.value}.png")
        }
    }

    @Test fun prependingTheSameDayKeepsTheVisibleMessageBodyAndUnreadCount() {
        val today = LocalDate.now()
        val rows = (11..40).map { message(it, today, "Message $it. " + "Keep this reading position. ".repeat(6)) }
        val state = mutableStateOf(ConversationState(conversationId = "task-gadget", hasOlder = true, messages = rows))
        compose.setContent { ImpoTheme {
            ConversationBody(state.value, Modifier.fillMaxSize().background(Paper), "Impo", { error("No download expected") }, loadOlder = {}, send = {})
        } }
        compose.waitForIdle()
        compose.onNodeWithTag("conversation.messages").performTouchInput { swipeDown() }
        compose.onNodeWithTag("conversation.messages").performScrollToIndex(1)
        compose.waitForIdle()
        compose.onNodeWithTag("conversation.latest").assertIsDisplayed()
        val before = compose.onNodeWithText(rows.first().text).fetchSemanticsNode().boundsInRoot.top
        compose.runOnIdle {
            state.value = state.value.copy(hasOlder = false, messages = (8..10).map { message(it, today) } + rows)
        }
        compose.waitForIdle()
        val after = compose.onNodeWithText(rows.first().text).fetchSemanticsNode().boundsInRoot.top
        assertEquals("Removing a former first-day heading must preserve the message body offset", before, after, 1f)
        compose.onNodeWithTag("chat.timeLabel.message-11").assertDoesNotExist()
        compose.onNodeWithText("Latest reply").assertIsDisplayed()
        compose.onNodeWithText("3 new messages").assertDoesNotExist()
    }

    @Test fun loadingEarlierPagesKeepsTheMessageBelowTheLoadEarlierRow() {
        val today = LocalDate.now()
        val rows = (101..150).map { message(it, today, "Message $it. " + "Keep this reading position. ".repeat(6)) }
        val state = mutableStateOf(ConversationState(conversationId = "main", hasOlder = true, messages = rows))
        compose.setContent { ImpoTheme {
            ConversationBody(state.value, Modifier.fillMaxSize().background(Paper), "Impo", { error("No download expected") }, loadOlder = {}, send = {})
        } }
        compose.waitForIdle()
        compose.onNodeWithTag("conversation.messages").performTouchInput { swipeDown() }
        // An earlier page while more remain, then the last page that removes the button row.
        // Earlier pages are earlier days, so the read message keeps its day heading (the same-day case is covered above).
        for ((range, hasOlder) in listOf(51..100 to true, 1..50 to false)) {
            val day = today.minusDays(if (hasOlder) 1 else 2)
            compose.onNodeWithTag("conversation.messages").performScrollToIndex(0)
            compose.waitForIdle()
            compose.onNodeWithTag("conversation.older").assertIsDisplayed()
            val first = state.value.messages.first()
            val before = compose.onNodeWithText(first.text).fetchSemanticsNode().boundsInRoot.top
            compose.runOnIdle { state.value = state.value.copy(hasOlder = hasOlder, messages = range.map { message(it, day) } + state.value.messages) }
            compose.waitForIdle()
            val after = compose.onNodeWithText(first.text).fetchSemanticsNode().boundsInRoot.top
            assertEquals("The message read before ${range.first} was prepended must not move", before, after, 1f)
        }
        compose.onNodeWithTag("conversation.older").assertDoesNotExist()
    }
}
