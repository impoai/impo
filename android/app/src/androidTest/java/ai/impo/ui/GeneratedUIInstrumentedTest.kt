package ai.impo.ui

import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import ai.impo.client.GeneratedUI
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.ClassRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class) class GeneratedUIInstrumentedTest {
    @get:Rule val compose = createComposeRule()
    companion object { @JvmField @ClassRule val english = EnglishApp() }
    private fun descendants(view: View): List<View> = listOf(view) + if (view is ViewGroup) (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) } else emptyList()

    @Test fun nativeFormRendersAndButtonReturnsBoundData() {
        val assets = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().context.assets
        val card = checkNotNull(GeneratedUI.from(Json.parseToJsonElement(assets.open("generated-ui-v1.json").bufferedReader().use { it.readText() })))
        var root: View? = null
        val sent = AtomicReference<String?>()
        compose.setContent { ImpoTheme { root = LocalView.current.rootView; Column(Modifier.safeDrawingPadding().padding(20.dp)) { GeneratedWidget(card, true, { sent.set(it) }) } } }
        var label: android.widget.TextView? = null
        compose.waitUntil(10_000) {
            compose.runOnIdle { label = root?.let(::descendants)?.filterIsInstance<android.widget.TextView>()?.firstOrNull { it.text.toString() == "Plan this trip" } }
            label != null
        }
        compose.runOnIdle {
            checkNotNull(root).let(::descendants).filterIsInstance<android.widget.EditText>().first().setText("Paris")
            assertNotNull(checkNotNull(root).let(::descendants).filterIsInstance<WebView>().firstOrNull())
            var target: View? = label
            while (target != null && !target.isClickable) target = target.parent as? View
            assertNotNull(target); assertTrue(checkNotNull(target).height > 0); target.performClick()
        }
        compose.waitUntil(10_000) { sent.get() != null }
        assertTrue(sent.get()!!.contains("Paris"))
        assertTrue(sent.get()!!.contains("Plan this trip"))
        saveAppearanceScreenshot("generated-ui-native-form.png")
    }

    @Test fun htmlRunsWithoutNetworkStorageOrNativeBridge() {
        val result = AtomicReference<String?>()
        var web: WebView? = null
        val html = """<button onclick="this.textContent=Number(this.textContent)+1">0</button><script>
            let storageBlocked=false,networkBlocked=false;try{localStorage.setItem('probe','1')}catch(e){storageBlocked=true}
            fetch('https://impo.invalid/probe').catch(()=>networkBlocked=true);
            setInterval(()=>parent.postMessage({storageBlocked,networkBlocked,scriptRan:true},'*'),100);</script>"""
        compose.setContent { ImpoTheme { androidx.compose.ui.viewinterop.AndroidView(factory = { context ->
            ImpoHTMLComponent("probe").apply { updateProperties(mapOf("html" to html)) }.createView(context, null).also { web = it as WebView }
        }) } }
        compose.waitUntil(10_000) {
            compose.runOnIdle { web?.evaluateJavascript("window.addEventListener('message',e=>window.probe=e.data);JSON.stringify(window.probe||null)") { result.set(it) } }
            result.get()?.contains("networkBlocked") == true
        }
        val encoded = Json.parseToJsonElement(checkNotNull(result.get())).jsonPrimitive.content
        val probe = Json.parseToJsonElement(encoded).jsonObject
        assertEquals(JsonPrimitive(true), probe["scriptRan"])
        assertEquals(JsonPrimitive(true), probe["storageBlocked"])
        assertEquals(JsonPrimitive(true), probe["networkBlocked"])
        compose.runOnIdle { web?.stopLoading(); web?.destroy() }
    }
}
