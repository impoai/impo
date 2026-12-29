package ai.impo.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Icon
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import ai.impo.data.Appearance
import org.junit.ClassRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class) class IconRenderingInstrumentedTest {
    @get:Rule val compose = createComposeRule()
    companion object { @JvmField @ClassRule val english = EnglishApp() }
    @Test fun allLucidePathsRenderInLightAndDark() {
        val appearance = mutableStateOf(Appearance.Light)
        compose.setContent { ImpoTheme(appearance.value) {
            Column(Modifier.fillMaxSize().background(Paper).safeDrawingPadding().padding(12.dp)) {
                ImpoIcons.all.chunked(7).forEach { row ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceAround) {
                        row.forEach { (name, vector) -> Icon(vector, name, Modifier.padding(8.dp).size(24.dp), tint = Forest) }
                    }
                }
            }
        } }
        for (mode in listOf(Appearance.Light, Appearance.Dark)) {
            compose.runOnIdle { appearance.value = mode }
            compose.waitForIdle()
            saveAppearanceScreenshot("icons-${mode.value}-catalog.png")
        }
    }
}
