package ai.impo

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal enum class RewindShortcut(val action: String) {
    Start("ai.impo.rewind.start"), Stop("ai.impo.rewind.stop");

    companion object {
        const val LENGTH_SECONDS = 3600L
        private const val FRESH_MILLIS = 60_000L
        private const val ID = "rewind"
        private val pending = MutableStateFlow<Pair<RewindShortcut, Long>?>(null)
        val inbox: StateFlow<Pair<RewindShortcut, Long>?> = pending.asStateFlow()

        fun receive(action: String?, now: Long = SystemClock.elapsedRealtime()): Boolean {
            val shortcut = entries.firstOrNull { it.action == action } ?: return false
            pending.value = shortcut to now
            return true
        }

        fun take(now: Long = SystemClock.elapsedRealtime()): RewindShortcut? {
            val (shortcut, at) = pending.value ?: return null
            pending.value = null
            return shortcut.takeIf { now - at < FRESH_MILLIS }
        }

        fun publish(context: Context, recording: Boolean, available: Boolean) {
            runCatching {
                if (!available) { ShortcutManagerCompat.removeDynamicShortcuts(context, listOf(ID)); return }
                val shortcut = if (recording) Stop else Start
                val intent = Intent(context, MainActivity::class.java).setAction(shortcut.action)
                    .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                val info = ShortcutInfoCompat.Builder(context, ID)
                    .setShortLabel(appString(if (recording) R.string.rewind_shortcut_stop else R.string.rewind_shortcut_start))
                    .setIcon(IconCompat.createWithResource(context, if (recording) R.drawable.shortcut_rewind_stop else R.drawable.shortcut_rewind_start))
                    .setIntent(intent).build()
                ShortcutManagerCompat.pushDynamicShortcut(context, info)
            }
        }
    }
}
