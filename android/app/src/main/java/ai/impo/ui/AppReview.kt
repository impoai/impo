package ai.impo.ui

import ai.impo.BuildConfig
import ai.impo.ImpoApplication
import ai.impo.data.AppReviewRules
import ai.impo.data.playWebUrl
import ai.impo.nativebridge.NativeBridge
import ai.impo.nativebridge.VoiceMicrophone
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.android.play.core.review.ReviewManagerFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull

internal data class ReviewScreen(val entry: String?, val tab: String?, val owner: String?)
internal val LocalReviewScreen = compositionLocalOf<ReviewScreen?> { null }
internal val LocalReviewBlocked = compositionLocalOf { false }

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun ReviewAfter(moment: Any?, goodMoment: Boolean = true, busy: Boolean = false, failed: Boolean = false) {
    val screen = LocalReviewScreen.current ?: return
    val context = LocalContext.current
    val activity = context.findActivity() ?: return
    val progress = (context.applicationContext as? ImpoApplication)?.appReview ?: return
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val phase by lifecycle.currentStateFlow.collectAsStateWithLifecycle()
    val microphone by VoiceMicrophone.inUse.collectAsStateWithLifecycle()
    val rewind by NativeBridge.recording.collectAsStateWithLifecycle()
    val speech by ReplySpeech.state.collectAsStateWithLifecycle()
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    val visible = LocalTabVisible.current && !LocalPageCovered.current
    val calm = AppReviewRules.Screen(
        active = phase == Lifecycle.State.RESUMED && windowFocused && visible,
        keyboard = WindowInsets.isImeVisible,
        recording = microphone || rewind.isRecording || rewind.isPaused || rewind.isStarting || rewind.isStopping,
        playing = speech != null,
        covered = busy || LocalReviewBlocked.current,
    ).calm
    var seen by remember(screen) { mutableStateOf(moment) }
    LaunchedEffect(screen, moment, calm, visible, windowFocused, phase) {
        val fresh = moment != null && moment != seen
        seen = moment
        if (!fresh) return@LaunchedEffect
        if (failed && visible && windowFocused && phase == Lifecycle.State.RESUMED) progress.showedError()
        if (!goodMoment || failed || !calm || (BuildConfig.DISTRIBUTION != "play" && !BuildConfig.DEBUG) || !progress.canRequest()) return@LaunchedEffect
        val stillCalm = {
            val keyboard = ViewCompat.getRootWindowInsets(activity.window.decorView)?.isVisible(WindowInsetsCompat.Type.ime()) == true
            val currentRewind = NativeBridge.recording.value
            activity.hasWindowFocus() && lifecycle.currentState == Lifecycle.State.RESUMED && !keyboard
                && !VoiceMicrophone.inUse.value && !currentRewind.isRecording && !currentRewind.isPaused
                && !currentRewind.isStarting && !currentRewind.isStopping && ReplySpeech.state.value == null
        }
        if (!stillCalm()) return@LaunchedEffect
        val earliest = SystemClock.elapsedRealtime() + AppReviewRules.DELAY_MS
        try {
            val manager = ReviewManagerFactory.create(activity)
            val info = withTimeoutOrNull(5_000) { manager.requestReviewFlow().await() } ?: return@LaunchedEffect
            delay((earliest - SystemClock.elapsedRealtime()).coerceAtLeast(0))
            if (stillCalm() && progress.claim()) manager.launchReviewFlow(activity, info)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return@LaunchedEffect
        }
    }
}

@Composable internal fun NoteReviewError(error: Any?) {
    val context = LocalContext.current
    val progress = (context.applicationContext as? ImpoApplication)?.appReview
    val visible = LocalTabVisible.current
    LaunchedEffect(error, visible) { if (error != null && visible) progress?.showedError() }
}

internal fun openPlayReviewListing(context: Context) {
    val packageName = BuildConfig.APPLICATION_ID
    val store = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$packageName")).setPackage("com.android.vending")
    try {
        context.startActivity(store)
    } catch (_: ActivityNotFoundException) {
        openWeb(context, playWebUrl(packageName))
    }
}
