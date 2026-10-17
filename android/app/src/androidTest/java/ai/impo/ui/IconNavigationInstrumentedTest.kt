package ai.impo.ui

import android.content.Intent
import androidx.compose.ui.test.*
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.unit.dp
import androidx.test.uiautomator.UiDevice
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import ai.impo.MainActivity
import ai.impo.ImpoApplication
import ai.impo.data.Appearance
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class) class IconNavigationInstrumentedTest {
    @get:Rule val compose = createEmptyComposeRule()
    @Test fun navigationLabelsAndSelectionSurviveTheIconUpdate() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = (context.applicationContext as ImpoApplication).appearance
        val original = store.appearance.value
        try {
            ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java).putExtra("impo.test.api", "http://127.0.0.1:3011")).use {
                compose.waitUntil(20_000) { compose.onAllNodesWithTag("nav.chat").fetchSemanticsNodes().isNotEmpty() }
                for (mode in listOf(Appearance.Light, Appearance.Dark)) {
                    compose.runOnIdle { store.set(mode) }
                    for ((route, title) in listOf("chat" to "Main Chat", "brief" to "Today", "gadgets" to "Gadgets", "memories" to "Rewind")) {
                        compose.onNodeWithTag("nav.$route").performClick().assertIsSelected().assertContentDescriptionEquals(title)
                            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Text))
                            .assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
                        compose.waitForIdle()
                        saveAppearanceScreenshot("icons-${mode.value}-$route.png")
                    }
                    compose.onNodeWithTag("nav.echo").assertHasClickAction().assertIsDisplayed()
                }
                compose.onNodeWithTag("nav.gadgets").performClick()
                compose.waitUntil(20_000) { compose.onAllNodesWithText("Desk companion").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("Kitchen companion").assertExists()
                compose.onNodeWithText("Kitchen Timer · Custom").assertExists()
                compose.onNodeWithText("Desk companion").performClick()
                compose.onNodeWithTag("gadget.status.details").assertTextEquals("Connected")
                compose.onNodeWithTag("gadget.origin.details").assertTextEquals("Impo Desk · Official · Dev")
                // The native dialog window animates outside Compose's test clock.
                android.os.SystemClock.sleep(400)
                saveAppearanceScreenshot("gadget-details-connected.png")
                UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).pressBack()
                compose.onNodeWithTag("gadget.status.details").assertDoesNotExist()
                compose.onNodeWithText("Desk companion").performClick()
                compose.onNodeWithText("Open conversation").performClick()
                compose.waitUntil(20_000) { compose.onAllNodesWithTag("task.input").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithTag("gadget.status.chat").assertTextEquals("Connected")
                saveAppearanceScreenshot("gadget-chat-connected.png")
                UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).pressBack()
                compose.waitUntil(10_000) { compose.onAllNodesWithTag("nav.gadgets").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithTag("nav.gadgets").assertIsSelected()
            }
        } finally { store.set(original) }
    }
}
