package ai.impo.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import ai.impo.client.ConversationMessage
import ai.impo.client.ConversationState
import org.junit.Assert.assertEquals
import org.junit.ClassRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class) class ChatActivityInstrumentedTest {
    @get:Rule val compose = createComposeRule()
    companion object { @JvmField @ClassRule val english = EnglishApp() }
    private fun message(id: String, text: String, status: String = "completed") =
        ConversationMessage(id, "assistant", 1, text, status, "2026-10-09T00:00:00Z")

    @Test fun coldHistoryLoadAndForegroundRefreshNeverImplyThinking() {
        val state = mutableStateOf(ConversationState(loading = true))
        compose.setContent { ImpoTheme {
            ConversationBody(state.value, Modifier.fillMaxSize(), "Impo", { error("No file expected") }, send = {})
        } }
        compose.onNodeWithContentDescription("Loading conversation…").assertIsDisplayed()
        compose.onNodeWithContentDescription("Thinking…").assertDoesNotExist()
        compose.runOnIdle { state.value = ConversationState(conversationId = "main") }
        compose.onNodeWithText("What's on your mind today?").assertIsDisplayed()
        val position = compose.onNodeWithText("What's on your mind today?").fetchSemanticsNode().boundsInRoot
        repeat(3) {
            compose.runOnIdle { state.value = state.value.copy(loading = true) }
            compose.onNodeWithText("What's on your mind today?").assertIsDisplayed()
            compose.onNodeWithContentDescription("Loading conversation…").assertDoesNotExist()
            compose.onNodeWithContentDescription("Thinking…").assertDoesNotExist()
            assertEquals(position, compose.onNodeWithText("What's on your mind today?").fetchSemanticsNode().boundsInRoot)
            compose.runOnIdle { state.value = state.value.copy(loading = false) }
        }
    }

    @Test fun completedEmptyRepliesDoNotStartThinkingWhenAnotherReplyRuns() {
        val state = mutableStateOf(ConversationState(conversationId = "main", busy = true,
            activeSubmissionIds = setOf("run"), messages = listOf(message("old", ""), message("current", "", "running"))))
        compose.setContent { ImpoTheme {
            ConversationBody(state.value, Modifier.fillMaxSize(), "Impo", { error("No file expected") }, send = {})
        } }
        compose.onAllNodesWithContentDescription("Thinking…").assertCountEquals(1)
        compose.runOnIdle { state.value = state.value.copy(busy = false, loading = true,
            activeSubmissionIds = emptySet(), messages = listOf(message("old", ""), message("current", ""))) }
        compose.onNodeWithContentDescription("Thinking…").assertDoesNotExist()
        compose.onNodeWithContentDescription("Loading conversation…").assertDoesNotExist()
        saveAppearanceScreenshot("chat-idle-refresh.png")
    }
}
