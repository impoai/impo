package ai.impo.data

import ai.impo.client.AppRelease
import android.content.Context
import com.google.android.play.core.appupdate.AppUpdateManagerFactory
import com.google.android.play.core.install.model.UpdateAvailability
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout

/** Owned by Application: activity recreation, account changes and resume never recheck. */
class SoftUpgrade {
    private var checked = false
    private val mutable = MutableStateFlow<AppRelease?>(null)
    val available = mutable.asStateFlow()
    fun checkOnce(scope: CoroutineScope, load: suspend () -> AppRelease?) {
        if (checked) return
        checked = true
        scope.launch { mutable.value = runCatching { load() }.getOrNull() }
    }
    fun dismiss() { mutable.value = null }
}

/** Play builds: Google Play says whether it has a newer build; Update opens Impo in the Play Store. */
suspend fun playRelease(context: Context): AppRelease? {
    val info = withTimeout(5_000) { AppUpdateManagerFactory.create(context).appUpdateInfo.await() }
    if (info.updateAvailability() != UpdateAvailability.UPDATE_AVAILABLE) return null
    return AppRelease(version = "", build = info.availableVersionCode(), url = "market://details?id=${context.packageName}", minimumSystemVersion = "")
}

fun playWebUrl(packageName: String) = "https://play.google.com/store/apps/details?id=$packageName"
