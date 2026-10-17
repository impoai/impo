package ai.impo.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import ai.impo.data.Appearance
import java.io.IOException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class) class MessageFeedbackMenuInstrumentedTest {
    @get:Rule val compose = createComposeRule()
    @Test fun darkLargeTextMenuRetriesTheSameFeedbackAndKeepsActionsReachable() {
        val received = mutableListOf<String>()
        compose.setContent { ImpoTheme(Appearance.Dark) {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 1.4f)) {
                MessageActionsDialog("## A thoughtful reply\n\n" + "Readable context. ".repeat(100),
                    ResponseMessageActions(reply = {}, loadFeedback = { null }, submitFeedback = { rating, id ->
                        received += id
                        if (received.size == 1) throw IOException("Synthetic outage")
                        rating
                    }), requestID = { "same-logical-request" }, completedRequest = {}, dismiss = {}, copy = {}, select = {}, share = {})
            }
        } }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Loading feedback…").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithTag("message.feedback.negative").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Could not save feedback. Tap again to retry.").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("message.feedback.negative").assertIsNotSelected().performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Feedback saved").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("message.feedback.negative").assertIsSelected()
        assertEquals(listOf("same-logical-request", "same-logical-request"), received)
        compose.onNodeWithTag("message.menu.share").performScrollTo().assertIsDisplayed()
        saveAppearanceScreenshot("message-menu-dark-large.png")
    }
}
