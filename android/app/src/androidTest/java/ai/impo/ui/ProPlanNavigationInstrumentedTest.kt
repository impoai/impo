package ai.impo.ui

import android.content.Intent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import ai.impo.MainActivity
import org.junit.ClassRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class) class ProPlanNavigationInstrumentedTest {
    @get:Rule val compose = createEmptyComposeRule()
    companion object { @JvmField @ClassRule val english = EnglishApp() }
    private fun visible(text: String) {
        compose.waitUntil(10_000) { runCatching { compose.onNodeWithText(text).assertIsDisplayed(); true }.getOrDefault(false) }
    }
    @Test fun purchasePageOpensOnlyForAnExplicitProActionAndClosesBackToTheApp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java).putExtra("impo.test.api", "http://127.0.0.1:3011")).use {
            compose.enterGroup()
            compose.onNodeWithTag("plan.paywall").assertDoesNotExist()
            compose.openGroupPage("model")
            compose.waitUntil(10_000) { runCatching { compose.onNodeWithTag("model.mode.power").assertIsEnabled(); true }.getOrDefault(false) }
            compose.onNodeWithTag("model.mode.power").performClick()
            visible("Power mode is part of Impo Pro")
            compose.onNodeWithTag("plan.close").performClick()
            compose.onNodeWithTag("plan.paywall").assertDoesNotExist()
            compose.onNodeWithTag("model.page").assertIsDisplayed()
            compose.onNodeWithContentDescription("Back").performClick()
            compose.onNodeWithTag("nav.more").assertIsSelected()
            compose.openTab("memories")
            compose.onNodeWithTag("echo.start").performScrollTo().performClick()
            compose.onNodeWithTag("echo.length.2h").performScrollTo().performClick()
            visible("Longer Rewinds are part of Impo Pro")
            compose.onNodeWithTag("plan.close").performClick()
            compose.onNodeWithTag("plan.paywall").assertDoesNotExist()
            compose.onNodeWithTag("nav.memories").assertIsDisplayed().assertIsSelected()

        }
    }
}
