package ai.impo.ui

import android.content.Intent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import ai.impo.MainActivity
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class) class ProPlanNavigationInstrumentedTest {
    @get:Rule val compose = createEmptyComposeRule()
    private fun visible(text: String) {
        compose.waitUntil(10_000) { runCatching { compose.onNodeWithText(text).assertIsDisplayed(); true }.getOrDefault(false) }
    }
    @Test fun purchasePageOpensOnlyForAnExplicitProActionAndClosesBackToTheApp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java).putExtra("impo.test.api", "http://127.0.0.1:3011")).use {
            compose.waitUntil(20_000) { compose.onAllNodesWithTag("nav.chat").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("plan.paywall").assertDoesNotExist()
            compose.onNodeWithTag("settings.open").performClick()
            compose.onNodeWithTag("settings.list").performScrollToNode(hasTestTag("settings.appearanceMode"))
            compose.onNodeWithTag("settings.appearanceMode").performClick()
            compose.onNodeWithTag("settings.list").performScrollToNode(hasTestTag("settings.mode.power"))
            compose.waitUntil(10_000) { runCatching { compose.onNodeWithTag("settings.mode.power").assertIsEnabled(); true }.getOrDefault(false) }
            compose.onNodeWithTag("settings.mode.power").performClick()
            visible("Power mode is part of Impo Pro")
            compose.onNodeWithTag("plan.close").performClick()
            compose.onNodeWithTag("plan.paywall").assertDoesNotExist()
            // Back leaves "Appearance & mode" for the Settings index, then Settings.
            compose.onNodeWithContentDescription("Back").performClick()
            compose.onNodeWithContentDescription("Back").performClick()
            compose.onNodeWithTag("nav.echo").performClick()
            compose.onNodeWithTag("echo.length.2h").performScrollTo().performClick()
            visible("Longer Rewinds are part of Impo Pro")
            compose.onNodeWithTag("plan.close").performClick()
            compose.onNodeWithTag("nav.chat").assertIsDisplayed()

        }
    }
}
