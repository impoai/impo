package ai.impo.minigames

import ai.impo.BuildConfig
import ai.impo.client.MiniGameRuntime
import ai.impo.client.PlayableMiniGame
import ai.impo.client.ProtocolJson
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.ProfileStore
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import java.io.ByteArrayInputStream
import java.security.SecureRandom

internal data class MiniGameInsets(val top: Float = 0f, val left: Float = 0f, val right: Float = 0f, val bottom: Float = 0f)

internal interface MiniGameEngineHost {
    fun service(name: String, params: JsonObject, reply: (value: JsonElement?, error: String?) -> Unit)
    fun exit()
    fun failed(code: String, detail: String)
    fun started() {}
    /** The app can ask the player for the camera and this device has one. */
    val offersCamera: Boolean get() = false
    /** Asks the player, with the name of the game, each time a game wants the camera, and then for Android's permission. */
    fun camera(answer: (Boolean) -> Unit) = answer(false)
    /** The game left before the player answered. */
    fun cameraCancelled() {}
    /** This page now gets the camera, so no picture of it may be kept. */
    fun cameraGranted() {}
    /** Non-empty only for a player with a native preview, protected window and action-specific consent. */
    val facePreviewLabel: String? get() = null
    fun facePreviewClosed() {}
}

internal class MiniGameEngine(context: Context, private val game: PlayableMiniGame, private val options: JsonObject, private val storage: MiniGameStorage,
    private val host: MiniGameEngineHost, background: Int = Color.BLACK) {
    val origin: String = "https://g" + ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) } + ".invalid"
    @Volatile private var insets = MiniGameInsets()
    private var proxy: JavaScriptReplyProxy? = null
    private var loading = false
    private var running = false
    private var stopped = false
    private var ended = false
    private var paused = false
    private var backgroundPaused = false
    private var failure = false
    private var face: FaceRequest? = null
    private val faceProfile = if (game.faceMotion == null) null else FaceProfiles.name(origin)
    private var faceIsolated = false
    private var gestureAt = -4000L
    private enum class Camera { Off, Asking, Granted, On }
    private var camera = Camera.Off
    /** The request that the page has not ended yet. */
    private var cameraKey: Int? = null
    private var cameraUntil = 0L
    private val cameraEnded = Runnable { if (cameraKey != null) fail("MG-R9", "camera still open") }
    private val main = Handler(Looper.getMainLooper())
    private val speech = GameSpeech(context.applicationContext)
    private val runtime by lazy { context.applicationContext.assets.open("minigames/runtime.js").use { it.readBytes() } }
    private val storageSnapshot by lazy { storage.snapshot() }
    private val page = MiniGamePage(origin, game, { runtime }, { name ->
        runCatching { context.applicationContext.assets.open("minigames/${if (game.tracking == null) "godot" else "tracking"}/$name") }.getOrNull()
    }) { launch() }
    @SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility") @Suppress("DEPRECATION")
    val view: WebView = WebView(context).apply {
        // Setting a profile must precede even settings and the cookie manager.
        if (faceProfile != null) faceIsolated = FaceProfiles.isolate(this, faceProfile)
        setBackgroundColor(background)
        overScrollMode = View.OVER_SCROLL_NEVER
        isVerticalScrollBarEnabled = false
        isHorizontalScrollBarEnabled = false
        isLongClickable = false
        isFocusable = true
        isFocusableInTouchMode = true
        setOnLongClickListener { true }
        if (game.faceMotion != null) {
            setOnTouchListener { _, event ->
                if (event.actionMasked == MotionEvent.ACTION_DOWN && face == null) gestureAt = SystemClock.elapsedRealtime()
                false
            }
            setOnKeyListener { _, _, event ->
                if (event.action == android.view.KeyEvent.ACTION_DOWN && face == null) gestureAt = SystemClock.elapsedRealtime()
                false
            }
        }
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        contentDescription = game.game.id
        CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
        settings.apply {
            javaScriptEnabled = true
            blockNetworkLoads = false
            blockNetworkImage = false
            domStorageEnabled = false
            databaseEnabled = false
            allowFileAccess = false
            allowContentAccess = false
            allowFileAccessFromFileURLs = false
            allowUniversalAccessFromFileURLs = false
            setGeolocationEnabled(false)
            setSupportZoom(false)
            builtInZoomControls = false
            displayZoomControls = false
            mediaPlaybackRequiresUserGesture = false
            setSupportMultipleWindows(false)
            javaScriptCanOpenWindowsAutomatically = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            cacheMode = WebSettings.LOAD_NO_CACHE
            textZoom = 100
            useWideViewPort = true
            loadWithOverviewMode = false
            offscreenPreRaster = true
            safeBrowsingEnabled = false
        }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) WebSettingsCompat.setAlgorithmicDarkeningAllowed(settings, false)
        webViewClient = Client()
        webChromeClient = Chrome()
    }

    private val faceAction get() = game.faceMotion?.takeIf { action ->
        faceIsolated && MiniGameRuntime.current.supportsFace && host.offersCamera && !host.facePreviewLabel.isNullOrBlank() &&
            action == game.game.faceMotion && (action == "jaw" || action == "tilt") && !game.camera && game.tracking == null &&
            (game.game.minRuntime == 12 || game.game.minRuntime == 14) && game.game.runtime == MiniGameRuntime.SDK20 &&
            !game.game.user && !game.game.id.startsWith("u-") && !game.game.agent && !game.game.multiplayer && !game.game.phoneTilt
    }
    private val offersTilt get() = MiniGameRuntime.current.supportsTilt && (game.godotTilt ||
        game.game.phoneTilt && game.game.minRuntime == MiniGameRuntime.Tilt.value &&
        !game.game.user && !game.game.id.startsWith("u-") &&
        game.game.runtime == MiniGameRuntime.SDK20 && !game.camera && !game.game.agent && !game.game.multiplayer)
    private val tilt = TiltControl(view) { key, x, y, shake ->
        if (running && !stopped && !failure && !paused) send(buildJsonObject {
            put("t", "tilt"); put("key", key); put("x", x); put("y", y); put("shake", shake)
        })
    }

    /** The tilt of a Godot toy ends as soon as its page is not in front. The page then needs a new tap. */
    private fun keepsGodotTilt(key: Int): Boolean {
        if (view.isInFront() && !ended) return true
        send(buildJsonObject { put("t", "tiltStop"); put("key", key) })
        return false
    }

    private fun launch(): String = buildJsonObject {
        put("options", JsonObject(options + ("extConfig" to JsonObject(
            ((options["extConfig"] as? JsonObject)?.filterKeys { it != "sdkVersion" } ?: emptyMap()) +
                (game.game.runtime.sdkVersion?.let { mapOf("sdkVersion" to JsonPrimitive(it)) } ?: emptyMap())
        ))))
        put("packRuntime", game.game.runtime.value)
        if (game.game.runtime.value >= 4) {
            put("packOrigin", origin)
            put("packAssets", buildJsonObject {
                for ((path, asset) in game.assets) put(path, buildJsonObject { put("bytes", asset.bytes); put("type", asset.type) })
            })
        }
        put("language", (options["language"] as? JsonPrimitive)?.contentOrNull ?: "en")
        put("version", BuildConfig.VERSION_NAME)
        put("nativeSpeech", true)
        // No hardware or no question from the app: the game reads that from wx.canIUse and never asks.
        if (offersTilt) put("tilt", true)
        faceAction?.let { put("faceMotion", it); put("faceMotionHit", true) }
        if (game.camera && host.offersCamera) put("camera", "page")
        game.tracking?.let { put("tracking", it) }
        val area = insets
        put("insets", buildJsonObject { put("top", area.top); put("left", area.left); put("right", area.right); put("bottom", area.bottom) })
        put("storage", JsonObject(storageSnapshot.mapValues { JsonPrimitive(it.value) }))
    }.toString()

    fun start(area: MiniGameInsets) {
        if (loading || stopped) return
        if (faceProfile != null && !faceIsolated) return fail("MG-R7", "Private profile unavailable")
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) return fail("MG-R7", "WebView message listener unavailable")
        insets = area
        loading = true
        WebViewCompat.addWebMessageListener(view, PORT, setOf(origin)) { _, message, source, mainFrame, reply -> receive(message, source, mainFrame, reply) }
        view.loadUrl("$origin/")
    }

    fun setInsets(area: MiniGameInsets) {
        if (area == insets) return
        insets = area
        face?.session?.layout(area)
        send(buildJsonObject {
            put("t", "insets")
            put("insets", buildJsonObject { put("top", area.top); put("left", area.left); put("right", area.right); put("bottom", area.bottom) })
        })
    }

    fun pause(background: Boolean = false) {
        if (stopped) return
        if (background) {
            backgroundPaused = !paused
            view.onPause()
        }
        if (paused) return
        paused = true
        gestureAt = -4000L
        face?.close("cancelled")
        speech.stop()
        send(buildJsonObject { put("t", "pause") })
        endCamera()
        tilt.stop()
    }

    fun resume(background: Boolean = false) {
        if (stopped) return
        if (background) {
            view.onResume()
            if (!backgroundPaused) return
            backgroundPaused = false
        }
        if (!paused) return
        paused = false
        send(buildJsonObject { put("t", "resume") })
        view.requestFocus()
    }

    fun memoryWarning() = send(buildJsonObject { put("t", "memory") })

    fun stop() {
        if (stopped) return
        stopped = true
        face?.close(null)
        speech.close()
        endCamera()
        tilt.stop()
        main.removeCallbacks(cameraEnded)
        proxy = null
        if (loading && WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER))
            runCatching { WebViewCompat.removeWebMessageListener(view, PORT) }
        view.stopLoading()
        (view.parent as? ViewGroup)?.removeView(view)
        view.webChromeClient = null
        view.destroy()
        if (faceProfile != null) FaceProfiles.drop(faceProfile) else WebStorage.getInstance().deleteOrigin(origin)
    }

    private fun send(message: JsonObject) {
        if (!stopped) proxy?.postMessage(message.toString())
    }

    private fun fail(code: String, detail: String) {
        if (failure || stopped) return
        failure = true
        face?.close(null)
        speech.close()
        endCamera()
        tilt.stop()
        val safe = if (game.faceMotion == null) detail else ""
        if (BuildConfig.DEBUG) Log.w(TAG, "$code $safe")
        main.post { if (!stopped) host.failed(code, safe) }
    }

    private fun openFace(key: Int, respond: (JsonElement?, String?) -> Unit) {
        if (face != null) return respond(null, "busy")
        val action = faceAction ?: return respond(null, "unavailable")
        if (!running || paused || backgroundPaused || ended || failure || !view.isShown || !view.hasWindowFocus())
            return respond(null, "unavailable")
        if (SystemClock.elapsedRealtime() - gestureAt !in 0L..3000L) return respond(null, "gesture")
        gestureAt = -4000L
        val request = FaceRequest(key, action, respond)
        face = request
        host.camera { agreed -> main.post { request.answer(agreed) } }
    }

    /** Object identity also rejects late system permission results after a page or card change. */
    private inner class FaceRequest(val key: Int, val action: String, val reply: (JsonElement?, String?) -> Unit) {
        var session: GnmMotion? = null
        private var asking = true
        private var live = false
        private var until = 0L
        private val start = Runnable { startWhenFocused() }

        fun answer(agreed: Boolean) {
            if (face !== this || !asking) return
            asking = false
            if (!agreed) return close("denied")
            // Android may deliver the permission result one frame before the dialog loses focus.
            until = SystemClock.elapsedRealtime() + 1000
            startWhenFocused()
        }

        private fun startWhenFocused() {
            if (face !== this) return
            if (paused || stopped || ended || failure || !view.isShown || action != faceAction) return close("cancelled")
            if (!view.hasWindowFocus()) {
                if (SystemClock.elapsedRealtime() >= until) return close("cancelled")
                main.postDelayed(start, 32)
                return
            }
            val label = host.facePreviewLabel ?: return close("unavailable")
            val motion = GnmMotion(key, view, action, label, ::sample) { close("unavailable") }
            session = motion
            host.cameraGranted()
            motion.start(insets)
        }

        private fun sample(value: Double?) {
            if (face !== this) return
            if (!live) {
                live = true
                reply(JsonPrimitive(true), null)
            }
            // The service reply is posted. Keep the first sample behind it.
            main.post {
                if (face === this) send(buildJsonObject {
                    put("t", "motion"); put("key", key); put("value", value?.let { JsonPrimitive(it) } ?: JsonNull)
                })
            }
        }

        fun close(reason: String?) {
            if (face !== this) return
            face = null
            main.removeCallbacks(start)
            if (asking) host.cameraCancelled()
            session?.let { it.close(); host.facePreviewClosed() }
            session = null
            if (reason == null) return
            if (!live) reply(null, reason)
            else send(buildJsonObject { put("t", "motionStop"); put("key", key) })
        }
    }

    private fun openCamera(key: Int, reply: (JsonElement?, String?) -> Unit) {
        if (cameraKey != null) return reply(null, "busy")
        if (!game.camera || !host.offersCamera || !running || paused || failure || !view.isShown) return reply(null, "unavailable")
        camera = Camera.Asking
        cameraKey = key
        host.camera { agreed ->
            main.post {
                if (stopped || camera != Camera.Asking || cameraKey != key) return@post
                if (agreed) {
                    camera = Camera.Granted
                    cameraUntil = SystemClock.elapsedRealtime() + 10_000
                    host.cameraGranted()
                    reply(JsonPrimitive(true), null)
                } else {
                    camera = Camera.Off
                    cameraKey = null
                    reply(null, "denied")
                }
            }
        }
    }

    /** Takes the camera back. Only the page can end its capture, so a page that does not confirm loses its WebView. */
    private fun endCamera() {
        val last = camera
        camera = Camera.Off
        if (last == Camera.Asking) host.cameraCancelled()
        else if (last != Camera.Off) main.postDelayed(cameraEnded, 3_000)
    }

    private fun cameraChanged(key: Int, on: Boolean) {
        if (key != cameraKey) return
        if (on) {
            if (camera == Camera.Granted) camera = Camera.On
            return
        }
        if (camera == Camera.Asking) host.cameraCancelled()
        camera = Camera.Off
        cameraKey = null
        main.removeCallbacks(cameraEnded)
    }

    private fun receive(message: WebMessageCompat, source: Uri, mainFrame: Boolean, reply: JavaScriptReplyProxy) {
        if (stopped || !mainFrame || source.toString().trimEnd('/') != origin) return
        val text = message.data?.takeIf { it.length <= MESSAGE_LIMIT } ?: return
        val value = runCatching { ProtocolJson.parseToJsonElement(text) as JsonObject }.getOrNull() ?: return
        when ((value["t"] as? JsonPrimitive)?.contentOrNull) {
            "hello" -> {
                proxy = reply
                if (paused) send(buildJsonObject { put("t", "pause") })
            }
            "started" -> if (!running) {
                running = true
                if (paused) send(buildJsonObject { put("t", "pause") })
                if (BuildConfig.DEBUG) Log.i(TAG, "started ${view.contentDescription}")
                host.started()
                view.requestFocus()
            }
            "service" -> {
                val key = (value["key"] as? JsonPrimitive)?.intOrNull ?: return
                val name = (value["name"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return
                val params = value["params"] as? JsonObject ?: JsonObject(emptyMap())
                var answered = false
                val respond: (JsonElement?, String?) -> Unit = { result, error ->
                    main.post {
                        if (answered || stopped) return@post
                        answered = true
                        send(buildJsonObject {
                            put("t", "reply"); put("key", key); put("value", result ?: JsonNull)
                            if (error != null) put("error", error)
                        })
                    }
                }
                if (name == "plugin:finish") {
                    ended = true
                    face?.close("cancelled")
                    tilt.stop()
                }
                if (name == "createFaceMotion") {
                    if (key > 0 && value["key"] == JsonPrimitive(key) && value["params"] is JsonObject && params.isEmpty()) openFace(key, respond)
                    else respond(null, "unavailable")
                } else if (name == "createTiltControl") {
                    val ready = offersTilt && running && !paused && !failure && view.isShown
                    val opened = if (game.godotTilt) ready && !ended && view.isInFront() && tilt.start(key) { keepsGodotTilt(key) }
                        else ready && tilt.start(key)
                    if (opened) respond(JsonPrimitive(true), null) else respond(null, "unavailable")
                } else if (name == "speakText") {
                    val request = GameSpeechRequest.parse(params)
                    if (!running || paused || failure || !view.isShown || request == null) respond(null, "unavailable")
                    else speech.speak(request) { respond(null, it) }
                } else if (game.faceMotion != null && name != "plugin:finish") respond(null, "unavailable")
                else if (name == "createCamera") openCamera(key, respond)
                else host.service(name, params, respond)
            }
            "motionClose" -> face?.takeIf { JsonPrimitive(it.key) == value["key"] }?.close(null)
            "motionHit" -> face?.takeIf { JsonPrimitive(it.key) == value["key"] }?.session?.hit()
            "tiltClose" -> tilt.stop((value["key"] as? JsonPrimitive)?.intOrNull ?: return)
            "tiltCenter" -> tilt.center((value["key"] as? JsonPrimitive)?.intOrNull ?: return)
            "stopSpeaking" -> speech.stop()
            "camera" -> cameraChanged((value["key"] as? JsonPrimitive)?.intOrNull ?: return,
                (value["on"] as? JsonPrimitive)?.booleanOrNull == true)
            "vibrate" -> if (running && !ended && !paused && !failure && !backgroundPaused) {
                GameHaptics.play(view, (value["type"] as? JsonPrimitive)?.takeIf { it.isString }?.content)
            }
            "store" -> storage.apply((value["op"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
                (value["key"] as? JsonPrimitive)?.takeIf { it.isString }?.content, (value["value"] as? JsonPrimitive)?.takeIf { it.isString }?.content)
            "exit" -> {
                ended = true
                face?.close(null)
                speech.stop()
                endCamera()
                tilt.stop()
                main.post { if (!stopped) host.exit() }
            }
            "error" -> fail("MG-R6", (value["message"] as? JsonPrimitive)?.contentOrNull.orEmpty())
        }
    }

    private inner class Client : WebViewClient() {
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
            val served = page.intercept(request.url.toString(), request.method, request.isForMainFrame) ?: return null
            val reason = when (served.status) { 200 -> "OK"; 404 -> "Not Found"; else -> "Forbidden" }
            return WebResourceResponse(served.mime, if (served.mime.startsWith("text/")) "utf-8" else null, served.status, reason, served.headers,
                served.stream ?: ByteArrayInputStream(served.body))
        }

        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = true

        override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: android.net.http.SslError) = handler.cancel()

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            fail("MG-R8", if (detail.didCrash()) "renderer crashed" else "renderer stopped")
            return true
        }
    }

    private inner class Chrome : WebChromeClient() {
        override fun onPermissionRequest(request: PermissionRequest) {
            val video = arrayOf(PermissionRequest.RESOURCE_VIDEO_CAPTURE)
            // One agreement opens the camera once. Everything else stays refused, the microphone too.
            val agreed = camera == Camera.Granted && SystemClock.elapsedRealtime() < cameraUntil && !paused && !failure && !stopped &&
                request.resources.contentEquals(video) && request.origin.toString().trimEnd('/') == origin
            cameraUntil = 0
            if (agreed) request.grant(video) else request.deny()
        }
        override fun onGeolocationPermissionsShowPrompt(origin: String?, callback: GeolocationPermissions.Callback) = callback.invoke(origin, false, false)
        override fun onCreateWindow(view: WebView?, isDialog: Boolean, isUserGesture: Boolean, resultMsg: android.os.Message?) = false
        override fun onJsAlert(view: WebView?, url: String?, message: String?, result: android.webkit.JsResult) = true.also { result.cancel() }
        override fun onJsConfirm(view: WebView?, url: String?, message: String?, result: android.webkit.JsResult) = true.also { result.cancel() }
        override fun onJsPrompt(view: WebView?, url: String?, message: String?, defaultValue: String?, result: android.webkit.JsPromptResult) = true.also { result.cancel() }
        override fun onJsBeforeUnload(view: WebView?, url: String?, message: String?, result: android.webkit.JsResult) = true.also { result.confirm() }
        override fun onShowFileChooser(view: WebView?, callback: ValueCallback<Array<Uri>>?, params: FileChooserParams?) = false
        override fun onConsoleMessage(message: ConsoleMessage): Boolean {
            if (BuildConfig.DEBUG && game.faceMotion == null) Log.d(TAG, "${message.messageLevel()} ${message.message()} (${message.sourceId()}:${message.lineNumber()})")
            return true
        }
    }

    companion object {
        const val TAG = "ImpoMiniGame"
        private const val PORT = "impoGameHost"
        private const val MESSAGE_LIMIT = 2 * 1024 * 1024
    }
}

/** A unique profile per face page, including host apps without per-round profiles for ordinary games. */
private object FaceProfiles {
    private const val PREFIX = "gnm-run-"
    private var cleaned = false
    fun name(origin: String) = PREFIX + origin.substringAfter("://").substringBefore('.')

    fun isolate(view: WebView, name: String): Boolean = runCatching {
        if (!cleaned) {
            ProfileStore.getInstance().allProfileNames.filter { it.startsWith(PREFIX) }.forEach(::drop)
            cleaned = true
        }
        WebViewCompat.setProfile(view, name)
    }.isSuccess

    fun drop(name: String) {
        runCatching { ProfileStore.getInstance().deleteProfile(name) }
    }
}

/** The player sees this page now, in the focused window. */
private fun View.isInFront() = isAttachedToWindow && isShown && windowVisibility == View.VISIBLE && hasWindowFocus() &&
    alpha > 0f && getGlobalVisibleRect(android.graphics.Rect())

private object GameHaptics {
    private val pulses = ArrayDeque<Long>()
    private var nextPulse = 0L

    fun play(view: View, type: String?) {
        val effect = when (type) {
            "light" -> HapticFeedbackConstants.CLOCK_TICK
            "medium" -> HapticFeedbackConstants.VIRTUAL_KEY
            "heavy", "long" -> HapticFeedbackConstants.LONG_PRESS
            else -> return
        }
        if (!view.isInFront() || !view.isHapticFeedbackEnabled) return
        val now = SystemClock.elapsedRealtime()
        if (now < nextPulse) return
        while (pulses.isNotEmpty() && now - pulses.first() >= 2000L) pulses.removeFirst()
        if (pulses.size >= 6) return
        pulses.addLast(now)
        nextPulse = now + if (type == "long") 600L else 100L
        view.performHapticFeedback(effect)
    }
}
