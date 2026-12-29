package ai.impo

import android.content.Context
import com.google.firebase.FirebaseApp
import com.google.firebase.perf.FirebasePerformance
import com.google.firebase.perf.metrics.Trace

class MobileTelemetry(context: Context) {
    private val configured = FirebaseApp.getApps(context).isNotEmpty()
    private val performance = if (configured) FirebasePerformance.getInstance() else null
    private var startup: Trace? = null

    init {
        val enabled = context.getSharedPreferences("impo_analytics", Context.MODE_PRIVATE).getBoolean("enabled", false)
        performance?.isPerformanceCollectionEnabled = enabled
        if (enabled) startup = performance?.newTrace("impo_app_start")?.also { it.start() }
    }

    fun setUsageEnabled(enabled: Boolean) {
        performance?.isPerformanceCollectionEnabled = enabled
        if (!enabled) finishStartup()
    }

    fun finishStartup() {
        startup?.stop()
        startup = null
    }
}
