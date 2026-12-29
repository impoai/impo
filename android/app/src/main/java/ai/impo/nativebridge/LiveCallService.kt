package ai.impo.nativebridge

import ai.impo.R
import ai.impo.appString
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat

class LiveCallService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val current = call
        if (current == null) { stopSelf(); return START_NOT_STICKY }
        if (intent?.action == ACTION_END) { current.end(); return START_NOT_STICKY }
        try {
            if (Build.VERSION.SDK_INT >= 30) startForeground(NOTIFICATION_ID, notification(current), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            else startForeground(NOTIFICATION_ID, notification(current))
            wakeLock = wakeLock ?: getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "impo:call")
                .apply { setReferenceCounted(false); acquire(LIMIT_MS) }
        } catch (failure: Exception) {
            NativeBridge.report("call_foreground_refused", failure)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        call?.end?.invoke()
        stopSelf()
    }

    override fun onDestroy() {
        runCatching { wakeLock?.takeIf { it.isHeld }?.release() }
        wakeLock = null
        super.onDestroy()
    }

    private fun notification(current: Call): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, appString(R.string.live_service_channel), NotificationManager.IMPORTANCE_LOW)
                .apply { description = appString(R.string.live_service_channel_description); setSound(null, null) })
        val open = packageManager.getLaunchIntentForPackage(packageName)
            ?.let { PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT) }
        val end = PendingIntent.getService(this, 1, Intent(this, LiveCallService::class.java).setAction(ACTION_END),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(appString(R.string.live_service_title, current.name)).setContentText(appString(R.string.live_service_text))
            .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true).setCategory(NotificationCompat.CATEGORY_CALL)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(0, appString(R.string.call_end_call), end).build()
    }

    private class Call(val owner: Any, val name: String, val end: () -> Unit)

    companion object {
        private const val ACTION_END = "ai.impo.call.END"
        private const val CHANNEL = "impo_call"
        private const val NOTIFICATION_ID = 2403
        private const val LIMIT_MS = 17 * 60_000L
        @Volatile private var call: Call? = null

        fun start(context: Context, owner: Any, name: String, end: () -> Unit) {
            call = Call(owner, name, end)
            runCatching { context.startService(Intent(context, LiveCallService::class.java)) }
                .onFailure { NativeBridge.report("call_foreground_refused", it) }
        }

        fun stop(context: Context, owner: Any) {
            if (call?.owner !== owner) return
            call = null
            context.stopService(Intent(context, LiveCallService::class.java))
        }
    }
}
