package ai.impo.ui

import ai.impo.R
import ai.impo.nativebridge.EchoRecordingState
import android.content.Context
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.time.Duration
import java.time.Instant
import java.util.Locale

internal enum class RewindWindowMode(val saved: String) {
    Full("full"), Compact("compact");

    val width: Dp get() = if (this == Compact) 112.dp else 348.dp

    fun showsWindow(overGroupList: Boolean): Boolean = this == Full || !overGroupList

    companion object {
        fun of(saved: String?): RewindWindowMode = entries.firstOrNull { it.saved == saved } ?: Full
    }
}

internal object RewindWindowStore {
    private const val FILE = "rewind_window"
    private const val MODE = "mode"
    fun read(context: Context): RewindWindowMode =
        RewindWindowMode.of(context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(MODE, null))
    fun save(context: Context, mode: RewindWindowMode) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putString(MODE, mode.saved).apply()
    }
}

internal fun rewindWindowCorner(corner: Offset?, width: Float, height: Float, areaWidth: Float, areaHeight: Float, top: Float): Offset {
    val trailing = (corner?.x ?: areaWidth).coerceIn(width.coerceIn(0f, areaWidth), areaWidth.coerceAtLeast(0f))
    val y = (corner?.y ?: top).coerceIn(0f, (areaHeight - height).coerceAtLeast(0f))
    return Offset(trailing, y)
}

internal fun rewindCountdown(stopAt: Instant, now: Instant): String = rewindClock(Duration.between(now, stopAt).seconds)

internal fun rewindTimer(recording: EchoRecordingState, now: Instant): String = recording.stopAt?.let { rewindCountdown(it, now) }
    ?: recording.startedAt?.let { rewindClock(Duration.between(it, now).seconds) } ?: "0:00"

private fun rewindClock(value: Long): String {
    val seconds = value.coerceAtLeast(0)
    return if (seconds >= 3600) String.format(Locale.ROOT, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
    else String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)
}

internal object GroupListRewind {
    fun shown(familyOnly: Boolean, recording: EchoRecordingState): Boolean = !familyOnly || recording.isActive
    fun opensLive(recording: EchoRecordingState): Boolean = recording.isActive
    fun enabled(recording: EchoRecordingState): Boolean = recording.isActive || recording.canStart
    fun title(recording: EchoRecordingState): Int = when {
        recording.isPaused -> R.string.rewind_rewind_paused
        recording.isRecording && recording.inputSilenced -> R.string.echo_recording_service_rewind_waiting_for_microphone
        recording.isActive -> R.string.rewind_rewind_in_progress
        recording.isStarting -> R.string.rewind_starting
        recording.isStopping -> R.string.rewind_saving_your_rewind
        else -> R.string.common_rewind
    }
}
