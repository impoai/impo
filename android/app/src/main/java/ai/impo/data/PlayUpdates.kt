package ai.impo.data

import android.content.Context
import com.google.android.play.core.appupdate.AppUpdateManagerFactory
import com.google.android.play.core.install.model.UpdateAvailability
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull

internal class PlayUpdates(context: Context) {
    private val manager by lazy { AppUpdateManagerFactory.create(context) }

    suspend fun check(installedBuild: Int): UpdateAnswer? = withTimeoutOrNull(5_000) {
        val info = manager.appUpdateInfo.await()
        when (info.updateAvailability()) {
            UpdateAvailability.UPDATE_NOT_AVAILABLE -> UpdateAnswer(null)
            UpdateAvailability.UPDATE_AVAILABLE, UpdateAvailability.DEVELOPER_TRIGGERED_UPDATE_IN_PROGRESS ->
                UpdateAnswer(info.availableVersionCode().takeIf { it > installedBuild }?.let { UpdateVersion(it.toString(), it) })
            else -> null
        }
    }
}

fun playWebUrl(packageName: String) = "https://play.google.com/store/apps/details?id=$packageName"
