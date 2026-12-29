package ai.impo.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

internal class NotificationAccess(val enabled: Boolean, val mayRequest: Boolean, val turnOn: () -> Unit, val settings: () -> Unit)

private const val Requested = "notificationPermissionRequested"
private fun Context.notificationPreferences() = applicationContext.getSharedPreferences("impo.permissions", Context.MODE_PRIVATE)

internal fun Context.canRequestNotificationPermission(): Boolean {
    if (Build.VERSION.SDK_INT < 33 || notificationPreferences().getBoolean(Requested, false)) return false
    if (findActivity() == null) return false
    return ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
        !notificationRationale()
}

private fun Context.notificationRationale(): Boolean = findActivity()?.let {
    ActivityCompat.shouldShowRequestPermissionRationale(it, Manifest.permission.POST_NOTIFICATIONS)
} == true

internal fun Context.noteNotificationRequest() {
    notificationPreferences().edit().putBoolean(Requested, true).apply()
}

@Composable internal fun rememberNotificationAccess(onFailure: () -> Unit = {}): NotificationAccess {
    val context = LocalContext.current
    var enabled by remember(context) { mutableStateOf(NotificationManagerCompat.from(context).areNotificationsEnabled()) }
    var mayRequest by remember(context) { mutableStateOf(false) }
    fun reread() {
        enabled = NotificationManagerCompat.from(context).areNotificationsEnabled()
        mayRequest = !enabled && context.canRequestNotificationPermission()
    }
    val openSettings = {
        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        runCatching { context.startActivity(intent) }.onFailure { onFailure() }
        Unit
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        val allowed = result[Manifest.permission.POST_NOTIFICATIONS]
        if (allowed == null) context.notificationPreferences().edit().remove(Requested).apply()
        reread()
        if (allowed == false && !enabled && !context.notificationRationale()) openSettings()
    }
    OnResume { reread() }
    return NotificationAccess(enabled, mayRequest, {
        if (context.canRequestNotificationPermission()) {
            context.noteNotificationRequest()
            mayRequest = false
            launcher.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
        } else openSettings()
    }, openSettings)
}

internal fun Context.noteDevicePermission(permission: String) {
    notificationPreferences().edit().putBoolean(permission, true).apply()
}

internal fun Context.devicePermissionAsked(permission: String): Boolean =
    notificationPreferences().getBoolean(permission, false) || findActivity()?.let {
        ActivityCompat.shouldShowRequestPermissionRationale(it, permission)
    } == true
