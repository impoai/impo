package ai.impo.photos

import android.content.pm.PackageManager
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import com.photolife.intelligence.PhotoPermissionRequester
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The Photos prompt for the photo models' SDK. The SDK asks when the person turns Photo Recap on; the prompt needs the
 * visible activity, so MainActivity attaches its launcher here in onCreate. Without an activity (a background run)
 * nothing is shown and the current grants are the answer. One prompt at a time: a second request waits for the first.
 */
object PhotoPermissions {
    private var launcher: ActivityResultLauncher<Array<String>>? = null
    private var activity: ComponentActivity? = null
    private var pending: CompletableDeferred<Map<String, Boolean>>? = null
    private val oneAtATime = Mutex()

    /** Call from the activity's onCreate (a launcher must be registered before the activity starts). */
    fun attach(activity: ComponentActivity) {
        if (!PhotoFeature.available) return
        this.activity = activity
        launcher = activity.registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
            pending?.complete(grants); pending = null
        }
    }

    fun detach(activity: ComponentActivity) {
        if (this.activity !== activity) return
        this.activity = null; launcher = null
        // A prompt the activity can no longer answer ends as it stands now.
        pending?.complete(emptyMap()); pending = null
    }

    val requester = PhotoPermissionRequester { permissions ->
        withContext(Dispatchers.Main.immediate) { oneAtATime.withLock {
            val activity = activity
            val launcher = launcher
            if (activity == null || launcher == null) return@withContext permissions.associateWith { false }
            val answer = CompletableDeferred<Map<String, Boolean>>()
            pending = answer
            launcher.launch(permissions)
            val grants = answer.await()
            // A detached prompt answers empty: what the system holds now is the answer.
            permissions.associateWith { grants[it] ?: (ContextCompat.checkSelfPermission(activity, it) == PackageManager.PERMISSION_GRANTED) }
        } }
    }
}
