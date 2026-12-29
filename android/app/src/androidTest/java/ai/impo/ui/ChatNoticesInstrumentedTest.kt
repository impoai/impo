package ai.impo.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import ai.impo.client.ConversationMessage
import ai.impo.client.ConversationState
import ai.impo.client.DeviceRecovery
import ai.impo.client.DeviceRecoveryState
import org.junit.Assert.assertEquals
import org.junit.ClassRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class) class ChatNoticesInstrumentedTest {
    @get:Rule val compose = createComposeRule()
    companion object { @JvmField @ClassRule val english = EnglishApp() }
    private fun message(id: String, role: String, sequence: Int, text: String, status: String = "completed") =
        ConversationMessage(id, role, sequence, text, status, "2026-10-17T08:00:00Z")
    private val request = DeviceRecovery("request", "main", "health-reply", "phone", "impo_get_health_summary",
        "Read your Health data", "Read the Health records you requested.", "pending", "2026-10-17T08:00:00Z", "2026-10-24T08:00:00Z")

    @Test fun notesSitUnderTheirReplyOrAboveTheInputWithoutCards() {
        val state = mutableStateOf(ConversationState(conversationId = "main", messages = listOf(
            message("ask-health", "user", 1, "How did I sleep last night?"),
            message("health-reply", "assistant", 2, "I asked your phone for last night's Health data, but it didn't answer in time."),
            message("ask-card", "user", 3, "Put my name on the card display."),
            message("card-reply", "assistant", 4, "I'll lay out your name and phone number", "cancelled"),
            message("ask-again", "user", 5, "Use my avatar instead."),
        )))
        val recoveries = DeviceRecoveryState(listOf(request), loaded = true)
        var reloads = 0; var continued = 0
        compose.setContent { ImpoTheme {
            Column(Modifier.fillMaxSize().background(Paper).safeDrawingPadding()) {
                ConversationBody(state.value, Modifier.weight(1f), "Impo", { error("No file expected") }, below = { id ->
                    recoveries.recoveries.filter { it.messageId == id }.forEach { DeviceRecoveryLine(it, recoveries, "phone", true, { continued++ }, {}, {}) }
                }, send = {})
                ComposerNotices(state.value, null, { error("Nothing to resend") }, { reloads++ })
            }
        } }
        compose.onNodeWithText("Reply stopped").assertIsDisplayed()
        compose.onNodeWithText("Retry").assertDoesNotExist()
        compose.onNodeWithText("Read your Health data · Ready to continue").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Device requests").assertDoesNotExist()
        saveAppearanceScreenshot("android-device-request-inline.png")
        compose.onNodeWithTag("device-recovery.continue.request").performClick()
        compose.runOnIdle { assertEquals(1, continued); state.value = state.value.copy(connectionLost = true) }
        compose.onNodeWithText("Can't reach Impo").assertIsDisplayed()
        saveAppearanceScreenshot("android-connection-line.png")
        compose.onNodeWithText("Reload").performClick()
        compose.runOnIdle { assertEquals(1, reloads) }
    }

    @Test fun anUnconfirmedMessageOffersOneRetryAboveTheInput() {
        val state = mutableStateOf(ConversationState(conversationId = "main", hasPendingMessage = true))
        var retries = 0
        compose.setContent { ImpoTheme { ComposerNotices(state.value, null, { retries++ }, { error("Retry must not reload") }) } }
        compose.onNodeWithText("Couldn't confirm your message. Retry sends it once.").assertIsDisplayed()
        compose.onNodeWithTag("chat.retry").performClick()
        compose.runOnIdle { assertEquals(1, retries); state.value = state.value.copy(sending = true) }
        compose.onNodeWithTag("chat.retry").assertDoesNotExist()
    }
}
