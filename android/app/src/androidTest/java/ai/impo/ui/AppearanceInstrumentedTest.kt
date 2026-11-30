package ai.impo.ui

import android.content.Intent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import ai.impo.MainActivity
import ai.impo.ImpoApplication
import ai.impo.data.Appearance
import ai.impo.data.AppearanceStore
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class) class AppearanceInstrumentedTest {
    @get:Rule val compose = createEmptyComposeRule()
    @Test fun appearanceChangesInSettingsAndSurvivesActivityRecreation() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = (context.applicationContext as ImpoApplication).appearance
        val original = store.appearance.value
        try {
            ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java).putExtra("impo.test.api", "http://127.0.0.1:3011")).use { scenario ->
                compose.waitUntil(20_000) { compose.onAllNodesWithTag("settings.open").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithTag("settings.open").performClick()
                compose.onNodeWithTag("settings.list").performScrollToNode(hasTestTag("settings.appearanceMode"))
                compose.onNodeWithTag("settings.appearanceMode").performClick()
                compose.onNodeWithTag("settings.list").performScrollToNode(hasTestTag("settings.appearance.dark"))
                compose.onNodeWithTag("settings.appearance.dark").performClick().assertIsSelected()
                compose.runOnIdle { assertEquals(Appearance.Dark, AppearanceStore(context).appearance.value) }
                scenario.recreate()
                compose.onNodeWithTag("settings.appearance.dark").performScrollTo().assertIsSelected()
                screenshot("appearance-dark-settings.png")
                compose.onNodeWithTag("settings.appearance.light").performClick().assertIsSelected()
                screenshot("appearance-light-settings.png")
                compose.onNodeWithTag("settings.appearance.system").performClick().assertIsSelected()
            }
        } finally { store.set(original) }
    }
    private fun screenshot(name: String) {
        compose.waitForIdle()
        saveAppearanceScreenshot(name)
    }
}
