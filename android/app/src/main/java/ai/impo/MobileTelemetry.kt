package ai.impo

import android.content.Context
import com.google.firebase.FirebaseApp
import com.google.firebase.perf.FirebasePerformance
import com.google.firebase.perf.metrics.Trace
import com.google.firebase.remoteconfig.FirebaseRemoteConfig
import com.google.firebase.remoteconfig.FirebaseRemoteConfigSettings

class MobileTelemetry(context: Context) {
    private val configured = FirebaseApp.getApps(context).isNotEmpty()
    private val performance = if (configured) FirebasePerformance.getInstance() else null
    private val remote = if (configured) FirebaseRemoteConfig.getInstance() else null
    private var startup: Trace? = null

    init {
        val enabled = context.getSharedPreferences("impo_analytics", Context.MODE_PRIVATE).getBoolean("enabled", false)
        performance?.isPerformanceCollectionEnabled = enabled
        if (enabled) startup = performance?.newTrace("impo_app_start")?.also { it.start() }
        remote?.let { config ->
            config.setConfigSettingsAsync(FirebaseRemoteConfigSettings.Builder()
                .setMinimumFetchIntervalInSeconds(43_200).setFetchTimeoutInSeconds(5).build())
                .continueWithTask { config.setDefaultsAsync(mapOf(UPDATE_PROMPT_KEY to true)) }
                .continueWithTask { config.fetchAndActivate() }
        }
    }

    val optionalUpdatePromptEnabled: Boolean
        get() {
            val value = remote?.getValue(UPDATE_PROMPT_KEY) ?: return true
            return value.source != FirebaseRemoteConfig.VALUE_SOURCE_REMOTE || value.asString().lowercase() !in setOf("false", "0")
        }

    fun setUsageEnabled(enabled: Boolean) {
        performance?.isPerformanceCollectionEnabled = enabled
        if (!enabled) finishStartup()
    }

    fun finishStartup() {
        startup?.stop()
        startup = null
    }

    companion object {
        const val UPDATE_PROMPT_KEY = "impo_optional_update_prompt_enabled"
    }
}
