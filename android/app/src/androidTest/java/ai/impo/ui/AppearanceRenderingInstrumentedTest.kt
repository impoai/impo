package ai.impo.ui

import android.view.ViewGroup
import android.widget.TextView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import ai.impo.data.Appearance
import org.junit.Assert.*
import org.junit.ClassRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class) class AppearanceRenderingInstrumentedTest {
    @get:Rule val compose = createComposeRule()
    companion object { @JvmField @ClassRule val english = EnglishApp() }
    @Test fun nativeMarkdownUpdatesColorsAndLoadingKeepsProgressSemantics() {
        val appearance = mutableStateOf(Appearance.Light)
        var root: android.view.View? = null
        compose.setContent { ImpoTheme(appearance.value) {
            root = LocalView.current.rootView
            Column(Modifier.fillMaxSize().background(Paper).safeDrawingPadding().padding(24.dp)) {
                Text("A little room for today", color = Ink)
                ImpoLoading("Finding a little room…")
                RichResponse("## A quieter evening\n\nReadable text and `code`.\n\n| Plan | Time |\n| --- | --- |\n| Focus | 25 minutes |\n\n```kotlin\nval nextStep = \"Make a little room\"\n```\n\n\\[x^2 + y^2 = r^2\\]")
            }
        } }
        fun texts(view: android.view.View): List<TextView> = when (view) {
            is TextView -> listOf(view)
            is ViewGroup -> (0 until view.childCount).flatMap { texts(view.getChildAt(it)) }
            else -> emptyList()
        }
        for ((mode, palette) in listOf(Appearance.Light to LightImpoColors, Appearance.Dark to DarkImpoColors)) {
            compose.runOnIdle { appearance.value = mode }
            compose.waitForIdle()
            compose.onNodeWithContentDescription("Finding a little room…").assertRangeInfoEquals(androidx.compose.ui.semantics.ProgressBarRangeInfo.Indeterminate)
            compose.runOnIdle {
                val body = texts(checkNotNull(root)).first { it.text.contains("Readable text") }
                assertEquals(palette.ink.toArgb(), body.currentTextColor)
            }
            saveAppearanceScreenshot("appearance-${mode.value}-rendering.png")
        }
    }
}

/** MediaStore artifacts survive Gradle's removal of the test app. */
internal fun saveAppearanceScreenshot(name: String) {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val resolver = instrumentation.targetContext.contentResolver
    val values = android.content.ContentValues().apply {
        put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, name)
        put(android.provider.MediaStore.Images.Media.MIME_TYPE, "image/png")
        put(android.provider.MediaStore.Images.Media.RELATIVE_PATH, "Pictures/ImpoAppearance")
    }
    val uri = checkNotNull(resolver.insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values))
    checkNotNull(resolver.openOutputStream(uri)).use { output ->
        val bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, output))
        bitmap.recycle()
    }
}
