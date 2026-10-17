package ai.impo.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.View
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.ScrollView
import android.widget.TextView
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.viewinterop.AndroidView
import ai.impo.client.GeneratedUI
import com.amap.agenui.AGenUI
import com.amap.agenui.render.component.A2UIComponent
import com.amap.agenui.render.component.IComponentFactory
import com.amap.agenui.render.surface.ISurfaceManagerListener
import com.amap.agenui.render.surface.Surface
import com.amap.agenui.render.surface.SurfaceSize
import com.amap.agenui.render.surface.SurfaceManager
import java.io.ByteArrayInputStream

@Composable fun GeneratedUICards(cards: List<GeneratedUI>, enabled: Boolean, send: (String) -> Unit) {
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    cards.forEach { card -> key(card.surfaceId) {
        Column(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(card.title, style = MaterialTheme.typography.titleMedium)
            if (!card.isSupported) Text(card.summary) else AndroidView(
                factory = { GeneratedSurfaceView(it, card) },
                modifier = Modifier.fillMaxWidth().height(card.height.dp),
                update = { it.updateTheme(dark); it.send = if (enabled) send else null },
                onRelease = { it.dispose() },
            )
        }
    } }
}

private fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}

class GeneratedSurfaceView(context: Context, private val card: GeneratedUI) : ScrollView(context), ISurfaceManagerListener {
    private var manager: SurfaceManager? = null
    @Volatile private var availableWidth = 0f
    private var started = false
    private var disposed = false
    var send: ((String) -> Unit)? = null
    init {
        contentDescription = card.title
        try {
            val activity = context.activity() ?: error("Activity unavailable")
            val sdk = AGenUI.getInstance()
            sdk.initialize(context.applicationContext)
            sdk.setDebug(false)
            sdk.setMinLogLevel(3) // Upstream LEVEL_ERROR; do not log generated documents or form values.
            sdk.registerComponent("ImpoHTML", object : IComponentFactory {
                override fun getComponentType() = "ImpoHTML"
                override fun getMeasurer() = null
                override fun createComponent(context: Context, id: String, properties: MutableMap<String, Any>): A2UIComponent =
                    ImpoHTMLComponent(id).apply { updateProperties(properties) }
            })
            manager = SurfaceManager(activity).also { it.addListener(this) }
        } catch (_: LinkageError) { fallback() } catch (_: Exception) { fallback() }
    }
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        availableWidth = w.toFloat()
        if (!started && w > 0 && !disposed) {
            started = true
            manager?.beginTextStream()
            manager?.receiveTextChunk(card.document + "\n")
            manager?.endTextStream()
        }
    }
    override fun surfaceSize(surfaceId: String) = SurfaceSize(availableWidth, 0f)
    override fun onCreateSurface(surface: Surface) { post {
        if (!disposed && surface.surfaceId == card.surfaceId) {
            removeAllViews()
            (surface.container.parent as? ViewGroup)?.removeView(surface.container)
            addView(surface.container, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
    } }
    override fun onDeleteSurface(surface: Surface) { post { (surface.container.parent as? ViewGroup)?.removeView(surface.container) } }
    override fun onReceiveActionEvent(event: String) { post {
        if (!disposed) card.actionMessage(event)?.let { send?.invoke(it) }
    } }
    override fun onRootComponentUpdate(surface: Surface, props: MutableMap<String, String>?) = Unit
    override fun onError(surface: Surface?, code: Int, message: String?) { post { if (!disposed) fallback() } }
    override fun onBlankCheckResult(surface: Surface?, isBlank: Boolean) { if (isBlank) post { if (!disposed) fallback() } }
    override fun onComponentAppeared(surface: Surface?, parentComponentId: String?, parentType: String?, properties: MutableMap<String, Any>?) = Unit
    private fun fallback() {
        removeAllViews()
        addView(TextView(context).apply { text = card.summary; textSize = 17f; setPadding(12, 12, 12, 12) })
    }
    fun updateTheme(dark: Boolean) { if (manager != null) AGenUI.getInstance().setDayNightMode(if (dark) "dark" else "light") }
    fun dispose() {
        disposed = true; send = null
        manager?.removeListener(this); manager?.destroy(); manager = null
        removeAllViews()
    }
}

/** Generated scripts receive no JavaScript interface, shared app URL or device capability. */
class ImpoHTMLComponent(id: String) : A2UIComponent(id, "ImpoHTML") {
    private var web: WebView? = null
    override fun onCreateView(context: Context): View = WebView(context).also { browser ->
        web = browser
        browser.settings.apply {
            javaScriptEnabled = true
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            allowFileAccess = false
            allowContentAccess = false
            blockNetworkLoads = true
            domStorageEnabled = false
            mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
            mediaPlaybackRequiresUserGesture = true
        }
        browser.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
            @Deprecated("Required for older WebView versions")
            override fun shouldOverrideUrlLoading(view: WebView, url: String) = true
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest) =
                WebResourceResponse("text/plain", "UTF-8", ByteArrayInputStream(ByteArray(0)))
        }
        browser.setDownloadListener { _, _, _, _, _ -> }
        browser.loadDataWithBaseURL(null, sandbox(properties["html"] as? String ?: ""), "text/html", "UTF-8", null)
    }
    override fun onUpdateProperties(changedProps: MutableMap<String, Any>?) = Unit
    override fun onDestroy() { web?.stopLoading(); web?.destroy(); web = null }
    companion object {
        fun sandbox(html: String): String {
            val policy = "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; img-src data:; font-src data:; frame-src about:; connect-src 'none'; base-uri 'none'; form-action 'none'"
            val document = "<!doctype html><meta name=viewport content='width=device-width,initial-scale=1'><meta http-equiv=Content-Security-Policy content=\"$policy\"><style>html{color-scheme:light dark}body{margin:12px;font:17px system-ui}button,input{font:inherit;min-height:48px}canvas,svg{max-width:100%}</style>$html"
            val escaped = document.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;").replace(">", "&gt;")
            return "<!doctype html><meta name=viewport content='width=device-width,initial-scale=1'><meta http-equiv=Content-Security-Policy content=\"$policy\"><style>html,body,iframe{margin:0;width:100%;height:100%;border:0}</style><iframe title='Interactive content' sandbox='allow-scripts' srcdoc=\"$escaped\"></iframe>"
        }
    }
}
