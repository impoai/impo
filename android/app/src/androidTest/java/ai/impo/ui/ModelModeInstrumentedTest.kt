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

@RunWith(AndroidJUnit4::class) class ModelModeInstrumentedTest {
    @get:Rule val compose = createEmptyComposeRule()
    companion object { @JvmField @ClassRule val english = EnglishApp() }
    @Test fun modePersistsAcrossActivityRecreation() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java).putExtra("impo.test.api", "http://127.0.0.1:3011")).use { scenario ->
            compose.openGroupPage("model")
            compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag("model.mode.power") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("model.mode.power").performClick()
            compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag("model.mode.power") and isSelected() and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
            scenario.recreate()
            if (compose.onAllNodesWithTag("model.page").fetchSemanticsNodes().isEmpty()) compose.openGroupPage("model")
            compose.onNodeWithTag("model.mode.power").performScrollTo().assertIsSelected()
            compose.onNodeWithTag("model.mode.balanced").performScrollTo().performClick()
            compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag("model.mode.balanced") and isSelected() and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        }
    }
}
