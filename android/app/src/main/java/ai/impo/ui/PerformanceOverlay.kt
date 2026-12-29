package ai.impo.ui

import ai.impo.appString
import ai.impo.R
import android.app.ActivityManager
import android.content.Context
import android.os.Debug
import android.view.Choreographer
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Debug mode's live readout (contracts/internal/debug.md): frames per second and slow frames,
 * the app's resident memory, its Java and native heaps, and the device's free and total memory.
 * It sits above the app at the left edge, halfway down, and never takes a touch.
 */
@Composable fun PerformanceOverlay() {
    val context = LocalContext.current
    var fps by remember { mutableStateOf(appString(R.string.performance_overlay_fps)) }
    var memory by remember { mutableStateOf(emptyList<String>()) }
    DisposableEffect(Unit) {
        val choreographer = Choreographer.getInstance()
        var frames = 0; var slow = 0; var since = 0L; var last = 0L
        val callback = object : Choreographer.FrameCallback {
            override fun doFrame(now: Long) {
                if (since == 0L) since = now
                // A frame that took longer than two display intervals at 60 Hz dropped at least one.
                if (last != 0L && now - last > 33_000_000L) slow++
                last = now; frames++
                val elapsed = now - since
                if (elapsed >= 500_000_000L) {
                    fps = appString(R.string.performance_fps_and_slow_frames, frames * 1e9 / elapsed, slow)
                    frames = 0; slow = 0; since = now
                }
                choreographer.postFrameCallback(this)
            }
        }
        choreographer.postFrameCallback(callback)
        onDispose { choreographer.removeFrameCallback(callback) }
    }
    LaunchedEffect(Unit) {
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val info = ActivityManager.MemoryInfo()
        val runtime = Runtime.getRuntime()
        while (isActive) {
            memory = withContext(Dispatchers.Default) {
                manager.getMemoryInfo(info)
                listOf(
                    appString(R.string.performance_overlay_rss_1_s, megabytes(residentBytes())),
                    appString(R.string.performance_overlay_java_1_s_2_s, megabytes(runtime.totalMemory() - runtime.freeMemory()), megabytes(runtime.maxMemory())),
                    appString(R.string.performance_overlay_native_1_s, megabytes(Debug.getNativeHeapAllocatedSize())),
                    appString(R.string.performance_overlay_device_1_s_free_2, megabytes(info.availMem), megabytes(info.totalMem)) + if (info.lowMemory) appString(R.string.performance_overlay_low) else "",
                )
            }
            delay(500)
        }
    }
    Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.CenterStart) {
        Text((listOf(fps) + memory).joinToString("\n"), color = Color.White, fontFamily = FontFamily.Monospace, fontSize = 10.sp, lineHeight = 13.sp,
            modifier = Modifier.padding(start = 4.dp).background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(8.dp)).padding(horizontal = 5.dp, vertical = 3.dp))
    }
}

/** Resident set size from /proc/self/statm (pages), cheap enough to read twice a second. */
private fun residentBytes(): Long = runCatching { File("/proc/self/statm").readText().trim().split(" ")[1].toLong() * 4096 }.getOrDefault(0)

private fun megabytes(bytes: Long): String {
    val mb = bytes / 1_048_576.0
    return if (mb >= 1024) "%.2f GB".format(mb / 1024) else "%.0f MB".format(mb)
}
