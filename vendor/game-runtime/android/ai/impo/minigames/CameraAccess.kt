package ai.impo.minigames

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** What a game still needs before it gets the camera. The game asks each time. */
internal enum class CameraQuestion { Ask, Blocked }

/** What Android lets the app do with the camera. Off means that Android no longer shows its question. */
internal enum class CameraPermission { Ask, On, Off }

/**
 * Android's camera permission of this activity, and what Android may keep of a game that used the camera. Create it with the
 * activity. Call [settle] when the app is in front again and when [result] changes. [store] names the app's own preferences.
 */
internal class CameraAccess(private val activity: ComponentActivity, store: String) {
    val available get() = activity.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)
    private val allowed get() = activity.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    /** True only after one refusal, while Android would still ask again. */
    private val explains get() = activity.shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)
    private val preferences by lazy { activity.getSharedPreferences(store, Context.MODE_PRIVATE) }
    private var explained = false
    private var unexplained = false
    private var askedAt = 0L

    var permission by mutableStateOf(CameraPermission.Ask)
        private set

    /** Android's own question pauses the activity. The player answers it for the game, so the game keeps its turn. */
    var asking by mutableStateOf(false)
        private set
    var result by mutableStateOf<Boolean?>(null)
        private set
    private var next: ((Boolean) -> Unit)? = null
    private val request = activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (!it) refused()
        result = it
    }

    fun request(answer: (Boolean) -> Unit) {
        if (allowed) return answer(true)
        if (asking) return answer(false)
        explained = explains
        askedAt = SystemClock.elapsedRealtime()
        asking = true
        next = answer
        request.launch(Manifest.permission.CAMERA)
    }

    /**
     * Android does not say that its question no longer appears. It then refuses at once, or the person just refused the question
     * that needed an explanation. A question that was only closed can come again.
     */
    private fun refused() {
        if (explains) unexplained = false
        else {
            if (explained || unexplained || SystemClock.elapsedRealtime() - askedAt < 1_000) preferences.edit().putBoolean("off", true).apply()
            unexplained = true
        }
    }

    /** The app is in front again, also after Android's question or its settings, so the camera can open. */
    fun settle() {
        if (allowed || explains) {
            if (preferences.contains("off")) preferences.edit().clear().apply()
        }
        permission = if (allowed) CameraPermission.On else if (preferences.contains("off")) CameraPermission.Off else CameraPermission.Ask
        val granted = result ?: return
        val answer = next
        result = null
        next = null
        asking = false
        answer?.invoke(granted)
    }

    /** Android shows its question no more. Only its settings can turn the camera on. */
    val blocked get() = permission == CameraPermission.Off

    fun openSettings() {
        runCatching {
            activity.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", activity.packageName, null)))
        }
    }

    // A neighbouring card may still own protection while this one is being disposed.
    private var protectedRounds = 0
    private var secureRounds = 0
    private var addedSecure = false
    fun protect(enable: Boolean, preview: Boolean) {
        protectedRounds += if (enable) 1 else -1
        if (Build.VERSION.SDK_INT >= 33) activity.setRecentsScreenshotEnabled(protectedRounds == 0)
        if (preview || Build.VERSION.SDK_INT < 33) {
            val flag = WindowManager.LayoutParams.FLAG_SECURE
            secureRounds += if (enable) 1 else -1
            if (enable && secureRounds == 1) {
                addedSecure = (activity.window.attributes.flags and flag) == 0
                if (addedSecure) activity.window.addFlags(flag)
            } else if (secureRounds == 0 && addedSecure) activity.window.clearFlags(flag)
        }
    }
}

/**
 * The camera questions of one round. The app shows [question] with its own words and gives the player's choice to [answer].
 * [active] tells whether the player still sees the round. Connect the four camera members of [MiniGameEngineHost] to this.
 */
internal class CameraRequest(private val access: CameraAccess?, private val active: () -> Boolean) {
    var question by mutableStateOf<CameraQuestion?>(null)
        private set
    /** This round had the camera, so nothing may keep a picture of it. */
    var used = false
        private set
    private var reply: ((Boolean) -> Unit)? = null
    private var protecting = false
    private var preview = false

    val offered get() = access?.available == true

    fun ask(answer: (Boolean) -> Unit) {
        reply = answer
        question = CameraQuestion.Ask
    }

    fun cancel() {
        question = null
        reply = null
    }

    fun granted(facePreview: Boolean = false) {
        used = true
        if (protecting) return
        protecting = true
        preview = facePreview
        access?.protect(true, preview)
    }

    fun previewClosed() {
        if (preview && protecting) {
            access?.protect(false, true)
            protecting = false
        }
    }

    fun answer(agreed: Boolean) {
        val asked = question ?: return
        val answer = reply
        cancel()
        if (asked == CameraQuestion.Blocked) {
            if (agreed) access?.openSettings()
            return
        }
        if (!agreed || !active() || access == null) {
            answer?.invoke(false)
            return
        }
        // The game can still leave while Android asks. The engine then ignores this answer.
        access.request { granted ->
            answer?.invoke(granted)
            if (!granted) offerSettings(access)
        }
    }

    /** The player asks for the permission outside the game's question. It does not replace that question. */
    fun allow() {
        if (access == null || question != null) return
        access.request { granted -> if (!granted) offerSettings(access) }
    }

    fun close() {
        cancel()
        if (protecting) access?.protect(false, preview)
        protecting = false
    }

    private fun offerSettings(access: CameraAccess) {
        if (active() && access.blocked) question = CameraQuestion.Blocked
    }
}
