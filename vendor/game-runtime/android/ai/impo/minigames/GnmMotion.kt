package ai.impo.minigames

import android.Manifest
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Size
import android.view.View
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.findViewTreeLifecycleOwner
import java.util.concurrent.Executors

/** One consent, one verified action, one front camera. Only the analyzer owns the model. */
internal class GnmMotion(
    val key: Int,
    private val view: View,
    private val action: String,
    private val label: String,
    private val deliver: (Double?) -> Unit,
    private val failed: () -> Unit,
) : View.OnAttachStateChangeListener {
    private val main = Handler(Looper.getMainLooper())
    private val context = view.context.applicationContext
    private val owner = view.findViewTreeLifecycleOwner()
    private var insets = MiniGameInsets()
    private var provider: ProcessCameraProvider? = null
    private var preview: Preview? = null
    private var analysis: ImageAnalysis? = null
    private var tile: GnmPreview? = null
    private var sampleAt = -1000L
    private var hitAt = -1000L
    @Volatile private var closed = false
    private val timeout = Runnable { if (!closed) failed() }
    private val lost = Runnable {
        if (!closed) {
            sampleAt = -1000L
            tile?.track(false)
            deliver(null)
        }
    }
    private val focus = ViewTreeObserver.OnWindowFocusChangeListener { if (!it && !closed) failed() }
    private val lifecycle = LifecycleEventObserver { _, event ->
        if (!closed && (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_DESTROY)) failed()
    }
    private val resized = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> layout(insets) }
    // Accessed on the serial worker only.
    private var lastFrame = -1000L
    private var model: GnmModel? = null

    private fun visible() = !closed && view.isShown && view.isAttachedToWindow && view.hasWindowFocus() && view.isHardwareAccelerated &&
        view.windowVisibility == View.VISIBLE && owner?.lifecycle?.currentState == Lifecycle.State.RESUMED &&
        context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    fun start(area: MiniGameInsets) {
        if (!visible() || active != null || view.parent !is FrameLayout) return failed()
        active = this
        insets = area
        view.addOnAttachStateChangeListener(this)
        view.addOnLayoutChangeListener(resized)
        view.viewTreeObserver.addOnWindowFocusChangeListener(focus)
        owner?.lifecycle?.addObserver(lifecycle)
        main.postDelayed(timeout, 20_000)
        worker.execute {
            if (closed) return@execute
            model = runCatching { GnmModel.open(context.assets, action) }.getOrNull()
            val ready = model != null
            main.post {
                if (!closed) {
                    if (!ready || !visible()) failed()
                    else runCatching {
                        val future = ProcessCameraProvider.getInstance(context)
                        future.addListener({
                            if (!closed) runCatching { bind(future.get()) }.onFailure { failed() }
                        }, context.mainExecutor)
                    }.onFailure { failed() }
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun bind(cameras: ProcessCameraProvider) {
        check(visible())
        val selector = CameraSelector.DEFAULT_FRONT_CAMERA
        check(cameras.hasCamera(selector))
        val holder = view.parent as FrameLayout
        val window = GnmPreview(holder, label)
        tile = window
        window.place(insets)
        val rotation = requireNotNull(view.display).rotation
        val feed = Preview.Builder().setTargetRotation(rotation).setTargetResolution(Size(640, 480)).build()
        val frames = ImageAnalysis.Builder().setTargetRotation(rotation).setTargetResolution(Size(640, 480))
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888).build()
        provider = cameras
        preview = feed
        analysis = frames
        feed.setSurfaceProvider(window.camera.surfaceProvider)
        frames.setAnalyzer(worker) { image -> analyze(image) }
        cameras.bindToLifecycle(requireNotNull(owner), selector, feed, frames)
    }

    private fun analyze(image: ImageProxy) {
        try {
            val now = SystemClock.elapsedRealtime()
            if (closed || now - lastFrame < 60) return
            lastFrame = now
            val value = requireNotNull(model).sample(image)
            main.post {
                if (closed) return@post
                if (!visible()) return@post failed()
                // Wait for the mirror as well as a real inference. A missing preview times out.
                if (tile?.camera?.previewStreamState?.value != PreviewView.StreamState.STREAMING) return@post
                main.removeCallbacks(timeout)
                main.postDelayed(timeout, 6000)
                main.removeCallbacks(lost)
                if (value != null) main.postDelayed(lost, 500)
                sampleAt = if (value == null) -1000L else SystemClock.elapsedRealtime()
                tile?.track(value != null)
                deliver(value)
            }
        } catch (_: Throwable) {
            main.post { if (!closed) failed() }
        } finally {
            image.close()
        }
    }

    fun layout(area: MiniGameInsets) {
        insets = area
        tile?.place(area)
        val rotation = view.display?.rotation ?: return
        analysis?.targetRotation = rotation
        preview?.targetRotation = rotation
    }

    fun hit() {
        val now = SystemClock.elapsedRealtime()
        if (!visible() || now - sampleAt !in 0L..500L || now - hitAt < 240) return
        hitAt = now
        tile?.hit()
    }

    override fun onViewAttachedToWindow(v: View) = Unit
    override fun onViewDetachedFromWindow(v: View) { if (!closed) failed() }

    fun close() {
        if (closed) return
        closed = true
        if (active === this) active = null
        main.removeCallbacks(timeout)
        main.removeCallbacks(lost)
        view.removeOnAttachStateChangeListener(this)
        view.removeOnLayoutChangeListener(resized)
        if (view.viewTreeObserver.isAlive) view.viewTreeObserver.removeOnWindowFocusChangeListener(focus)
        owner?.lifecycle?.removeObserver(lifecycle)
        tile?.let { window ->
            window.visibility = View.INVISIBLE
            // Detach may be walking the same parent's child array.
            main.post { (window.parent as? FrameLayout)?.removeView(window) }
        }
        tile = null
        runCatching { analysis?.clearAnalyzer() }
        runCatching { provider?.unbind(*listOfNotNull(preview, analysis).toTypedArray()) }
        provider = null
        preview = null
        analysis = null
        worker.execute {
            val last = model
            model = null
            last?.close()
        }
    }

    companion object {
        private var active: GnmMotion? = null
        private val worker by lazy { Executors.newSingleThreadExecutor() }
    }
}
