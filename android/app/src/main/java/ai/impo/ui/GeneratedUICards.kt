package ai.impo.ui

import ai.impo.appString
import ai.impo.R
import androidx.compose.ui.draw.clip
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
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.viewinterop.AndroidView
import ai.impo.client.GeneratedUI
import ai.impo.client.GeneratedUIAppearance
import ai.impo.client.GeneratedUIAppearanceData
import com.amap.agenui.function.IFunction
import com.amap.agenui.function.FunctionConfig
import com.amap.agenui.function.FunctionCallContext
import com.amap.agenui.function.FunctionResult
import org.json.JSONObject
import com.amap.agenui.AGenUI
import com.amap.agenui.render.component.A2UIComponent
import com.amap.agenui.render.component.IComponentFactory
import com.amap.agenui.render.surface.ISurfaceManagerListener
import com.amap.agenui.render.surface.Surface
import com.amap.agenui.render.surface.SurfaceSize
import com.amap.agenui.render.surface.SurfaceManager
import java.io.ByteArrayInputStream

/**
 * One widget inside an answer (contracts/reply-parts.md, Widgets): no title, frame or Full screen, at the text's
 * width, as tall as its content up to 640dp and scrolling inside beyond that. Its summary is its accessibility label.
 * A widget this app cannot render shows nothing.
 */
@Composable fun GeneratedWidget(widget: GeneratedUI, enabled: Boolean, send: (String) -> Unit, modifier: Modifier = Modifier) {
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val active = LocalTabVisible.current && lifecycle.isAtLeast(Lifecycle.State.STARTED)
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    if (widget.isSupported) AndroidView(
        factory = { GeneratedSurfaceView(it, widget) },
        modifier = modifier.fillMaxWidth().heightIn(max = 640.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(12.dp)),
        update = { it.updateTheme(dark); it.send = if (enabled && active) send else null; it.setActive(active) },
        onRelease = { it.dispose() },
    )
}

private fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}

/** Measured by its content: a ScrollView wraps its child up to the height it is offered. */
class GeneratedSurfaceView(context: Context, private val card: GeneratedUI) : ScrollView(context), ISurfaceManagerListener {
    private var manager: SurfaceManager? = null
    @Volatile private var availableWidth = 0f
    private var active = false
    private var started = false
    private var disposed = false
    var send: ((String) -> Unit)? = null
    init {
        contentDescription = card.summary
        scrollBarStyle = View.SCROLLBARS_INSIDE_OVERLAY
        try {
            val activity = context.activity() ?: error(appString(R.string.generated_uicards_activity_unavailable))
            val sdk = AGenUI.getInstance()
            sdk.initialize(context.applicationContext)
            sdk.setDebug(false)
            sdk.setMinLogLevel(3) // Upstream LEVEL_ERROR; do not log generated documents or form values.
            if (!themeRegistered) {
                // Android expects the theme envelope; the iOS API adds it internally.
                sdk.registerDefaultTheme(JSONObject().put("default", JSONObject(GeneratedUIAppearanceData.theme)).toString(), GeneratedUIAppearanceData.tokens)
                sdk.registerFunction(object : IFunction {
                    override fun getConfig() = FunctionConfig("impoRichText")
                    override fun execute(context: FunctionCallContext, params: String): FunctionResult =
                        FunctionResult.createSuccess(GeneratedUIAppearance.richText(JSONObject(params).optString("text")))
                })
                themeRegistered = true
            }
            sdk.registerComponent("ImpoHTML", object : IComponentFactory {
                override fun getComponentType() = "ImpoHTML"
                override fun getMeasurer() = null
                override fun createComponent(context: Context, id: String, properties: MutableMap<String, Any>): A2UIComponent =
                    ImpoHTMLComponent(id).apply { updateProperties(properties) }
            })
            sdk.registerComponent("Icon", object : IComponentFactory {
                override fun getComponentType() = "Icon"
                override fun getMeasurer() = null
                override fun createComponent(context: Context, id: String, properties: MutableMap<String, Any>): A2UIComponent =
                    GeneratedIconComponent(id).apply { updateProperties(properties) }
            })
            sdk.registerComponent("Chart", object : IComponentFactory {
                override fun getComponentType() = "Chart"
                override fun getMeasurer() = null
                override fun createComponent(context: Context, id: String, properties: MutableMap<String, Any>): A2UIComponent =
                    GeneratedChartComponent(id).apply { updateProperties(properties) }
            })
            manager = SurfaceManager(activity).also { it.addListener(this) }
        } catch (_: LinkageError) { fallback() } catch (_: Exception) { fallback() }
    }
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        availableWidth = (w - paddingLeft - paddingRight).toFloat()
        if (!started && w > 0 && !disposed) {
            started = true
            manager?.beginTextStream()
            manager?.receiveTextChunk(GeneratedUIAppearance.document(card.document) + "\n")
            manager?.endTextStream()
        }
    }
    override fun surfaceSize(surfaceId: String) = SurfaceSize(availableWidth, 0f)
    override fun onCreateSurface(surface: Surface) { post {
        if (!disposed && surface.surfaceId == card.surfaceId) {
            removeAllViews()
            (surface.container.parent as? ViewGroup)?.removeView(surface.container)
            addView(surface.container, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            setActive(active, force = true)
        }
    } }
    override fun onDeleteSurface(surface: Surface) { post { (surface.container.parent as? ViewGroup)?.removeView(surface.container) } }
    override fun onReceiveActionEvent(event: String) { post {
        if (!disposed && active && send != null) {
            val url = card.actionURL(event)
            if (url != null) runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))) }
            else card.actionMessage(event)?.let { send?.invoke(it) }
        }
    } }
    override fun onRootComponentUpdate(surface: Surface, props: MutableMap<String, String>?) = Unit
    override fun onError(surface: Surface?, code: Int, message: String?) { post { if (!disposed) fallback() } }
    override fun onBlankCheckResult(surface: Surface?, isBlank: Boolean) { if (isBlank) post { if (!disposed) fallback() } }
    override fun onComponentAppeared(surface: Surface?, parentComponentId: String?, parentType: String?, properties: MutableMap<String, Any>?) = Unit
    /** A widget that fails to render shows nothing (contracts/reply-parts.md, Widgets). */
    private fun fallback() { removeAllViews() }
    private var appliedDark: Boolean? = null
    /** AndroidView runs this on every recomposition of the row; the renderer is told only when the appearance changes. */
    fun updateTheme(dark: Boolean) {
        GeneratedIconComponent.dark = dark
        if (manager == null || appliedDark == dark) return
        appliedDark = dark
        AGenUI.getInstance().setDayNightMode(if (dark) "dark" else "light")
    }
    fun setActive(value: Boolean, force: Boolean = false) {
        if (active == value && !force) return
        active = value
        fun visit(view: View) {
            if (view is GeneratedHTMLView) view.setPageActive(value)
            if (view is ViewGroup) for (index in 0 until view.childCount) visit(view.getChildAt(index))
        }
        visit(this)
    }
    fun dispose() {
        disposed = true; send = null
        manager?.removeListener(this); manager?.destroy(); manager = null
        removeAllViews()
    }
    companion object { private var themeRegistered = false }
}

/** Generated scripts receive no JavaScript interface, shared app URL or device capability. */
internal class GeneratedHTMLView(context: Context) : WebView(context) {
    private var pageActive = false
    private var appliedActive: Boolean? = null
    fun setPageActive(value: Boolean, force: Boolean = false) {
        pageActive = value
        if (appliedActive == value && !force) return
        appliedActive = value
        if (value) onResume() else onPause()
        // onPause alone does not pause JavaScript. Only this widget receives the timer/animation message.
        evaluateJavascript("window.impoSetWidgetVisible?.(${value})", null)
    }
    fun loaded() { setPageActive(pageActive, force = true) }
    fun loadSandboxed(html: String) {
        loadIsolatedHtml(ImpoHTMLComponent.sandbox(html), scripts = true, afterLoad = ::loaded)
    }
}

internal fun WebView.loadIsolatedHtml(document: String, scripts: Boolean, afterLoad: (() -> Unit)? = null) {
    settings.apply {
        javaScriptEnabled = scripts
        javaScriptCanOpenWindowsAutomatically = false
        setSupportMultipleWindows(false)
        allowFileAccess = false
        allowContentAccess = false
        blockNetworkLoads = true
        domStorageEnabled = false
        mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
        mediaPlaybackRequiresUserGesture = true
    }
    webViewClient = object : WebViewClient() {
        override fun onPageFinished(view: WebView, url: String?) { afterLoad?.invoke() }
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
        @Deprecated("Required for older WebView versions")
        override fun shouldOverrideUrlLoading(view: WebView, url: String) = true
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest) =
            WebResourceResponse("text/plain", "UTF-8", ByteArrayInputStream(ByteArray(0)))
    }
    setDownloadListener { _, _, _, _, _ -> }
    loadDataWithBaseURL(null, document, "text/html", "UTF-8", null)
}

internal fun htmlAttribute(value: String): String =
    value.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;").replace(">", "&gt;")

class ImpoHTMLComponent(id: String) : A2UIComponent(id, "ImpoHTML") {
    private var web: WebView? = null
    override fun onCreateView(context: Context): View = GeneratedHTMLView(context).also { browser ->
        web = browser
        browser.loadSandboxed(properties["html"] as? String ?: "")
    }
    override fun onUpdateProperties(changedProps: MutableMap<String, Any>?) = Unit
    override fun onDestroy() { web?.stopLoading(); web?.destroy(); web = null }
    companion object {
        fun sandbox(html: String): String {
            val policy = "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; img-src data:; font-src data:; frame-src about:; connect-src 'none'; base-uri 'none'; form-action 'none'"
            val document = "<!doctype html><meta name=viewport content='width=device-width,initial-scale=1'><meta http-equiv=Content-Security-Policy content=\"$policy\"><style>html{color-scheme:light dark}body{margin:12px;font:17px system-ui}button,input{font:inherit;min-height:48px}canvas,svg{max-width:100%}${GeneratedWidgetActivity.pausedStyle}</style><script>${GeneratedWidgetActivity.script}</script>$html"
            val escaped = htmlAttribute(document)
            return "<!doctype html><meta name=viewport content='width=device-width,initial-scale=1'><meta http-equiv=Content-Security-Policy content=\"$policy\"><style>html,body,iframe{margin:0;width:100%;height:100%;border:0}</style><script>${GeneratedWidgetActivity.relay}</script><iframe title='${android.text.TextUtils.htmlEncode(appString(R.string.generated_widget_interactive_content))}' sandbox='allow-scripts' srcdoc=\"$escaped\"></iframe>"
        }
    }
}
