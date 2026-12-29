package ai.impo.ui

import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import ai.impo.client.ConversationMessage
import ai.impo.client.ConversationState
import ai.impo.client.Gadget
import ai.impo.client.GadgetProduct
import org.junit.Assert.assertEquals
import org.junit.ClassRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class) class ChatAndGadgetLayoutInstrumentedTest {
    @get:Rule val compose = createComposeRule()
    companion object { @JvmField @ClassRule val english = EnglishApp() }

    @Test fun gadgetActionsRemainReachableWithLargeTextAndAShortWindow() {
        var opened = 0; var renamed = 0; var removed = 0
        compose.setContent { ImpoTheme {
            val configuration = Configuration(LocalConfiguration.current).apply { screenHeightDp = 360; screenWidthDp = 320 }
            val density = LocalDensity.current
            CompositionLocalProvider(LocalConfiguration provides configuration, LocalDensity provides Density(density.density, 2f)) {
                GadgetDetailsDialog(Gadget("pairing", "stable-node", "A very long gadget name in a small landscape window", online = false,
                    instructions = "Read the full device details. ".repeat(30), origin = "official", product = GadgetProduct("impo-desk", "Impo Desk"), environment = "dev"), false, null, {}, { renamed++ }, { removed++ }, { opened++ })
            }
        } }
        compose.onNodeWithTag("gadget.origin.details").assertTextEquals("Impo Desk · Official · Dev")
        compose.onNodeWithTag("gadget.setup.hint").assertDoesNotExist()
        compose.onNodeWithTag("gadget.open").performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithTag("gadget.rename").performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithTag("gadget.remove").performScrollTo().assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, opened); assertEquals(1, renamed); assertEquals(1, removed) }
        saveAppearanceScreenshot("gadget-large-text-actions.png")
        compose.onNodeWithContentDescription("Back").assertIsDisplayed()
    }

    @Test fun aGadgetThatIsNotSetUpPointsToTheDeveloperPlatform() {
        compose.setContent { ImpoTheme {
            GadgetDetailsDialog(Gadget("pairing", "stable-node", "Workshop prototype", online = false, origin = "custom"), false, null, {}, {}, {}, {})
        } }
        compose.onNodeWithTag("gadget.origin.details").assertTextEquals("Custom · Not set up")
        compose.onNodeWithTag("gadget.setup.hint").performScrollTo().assertIsDisplayed()
            .assertTextEquals("Describe this gadget on the Impo developer platform to give the agent its instructions.")
    }

    @Test fun readingEarlierMessagesShowsTheNewMessageCountAndJumpsToLatest() {
        fun message(sequence: Int, text: String = "Earlier message $sequence. " + "A paragraph to read. ".repeat(12)) =
            ConversationMessage("message-$sequence", "user", sequence, text, "completed", "2026-10-16T00:00:00Z")
        val state = mutableStateOf(ConversationState(conversationId = "main", messages = (1..40).map { message(it) }))
        compose.setContent { ImpoTheme {
            ConversationBody(state.value, Modifier.fillMaxSize().background(Paper), "Impo", { error("No file expected") }, send = {})
        } }
        compose.waitForIdle()
        compose.onNodeWithTag("conversation.messages").performTouchInput { swipeDown() }
        compose.waitUntil(5000) { compose.onAllNodesWithTag("conversation.latest").fetchSemanticsNodes().isNotEmpty() }
        compose.runOnIdle { state.value = state.value.copy(messages = state.value.messages + message(41, "A new response.").copy(role = "assistant") + message(42, "The newest response.").copy(role = "assistant")) }
        compose.onNodeWithText("2 new messages").assertIsDisplayed()
        saveAppearanceScreenshot("chat-new-message-count.png")
        compose.onNodeWithTag("conversation.latest").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("The newest response.").assertIsDisplayed()
        compose.onNodeWithText("2 new messages").assertDoesNotExist()
    }

    @Test fun missingHistoryContentShowsLoadingThenAnExplicitReload() {
        val state = mutableStateOf(ConversationState(conversationId = "main", historyHydrating = true,
            messages = listOf(ConversationMessage("reply", "assistant", 1, "", "completed", "2026-10-16T00:00:00Z"))))
        var reloads = 0
        compose.setContent { ImpoTheme {
            Column(Modifier.fillMaxSize().background(Paper)) {
                ConversationBody(state.value, Modifier.weight(1f), "Impo", { error("No file expected") }, send = {})
                ComposerNotices(state.value, null, { error("Nothing to resend") }, { reloads++ })
            }
        } }
        compose.onNodeWithContentDescription("Loading conversation…").assertIsDisplayed()
        compose.onNodeWithContentDescription("Thinking…").assertDoesNotExist()
        compose.runOnIdle { state.value = state.value.copy(historyHydrating = false, connectionLost = true) }
        compose.onNodeWithContentDescription("Loading conversation…").assertDoesNotExist()
        compose.onNodeWithText("Can't reach Impo").assertIsDisplayed()
        compose.onNodeWithText("Reload").performClick()
        compose.runOnIdle { assertEquals(1, reloads); state.value = state.value.copy(loading = true) }
        compose.onNodeWithText("Reconnecting…").assertIsDisplayed()
        compose.onNodeWithText("Reload").assertDoesNotExist()
    }
}
