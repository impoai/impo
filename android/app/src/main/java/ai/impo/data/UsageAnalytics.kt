package ai.impo.data

import android.content.Context
import android.os.Bundle
import com.google.firebase.FirebaseApp
import com.google.firebase.analytics.FirebaseAnalytics
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Optional device-local usage measurement. Routes are templates, never user values. */
class UsageAnalytics(private val context: Context) {
    private val preferences = context.getSharedPreferences("impo_analytics", Context.MODE_PRIVATE)
    private val mutableEnabled = MutableStateFlow(preferences.getBoolean("enabled", false))
    val enabled = mutableEnabled.asStateFlow()
    private val sdk = if (FirebaseApp.getApps(context).isNotEmpty()) FirebaseAnalytics.getInstance(context) else null
    private var current: String? = null
    private var last: String? = null

    init { applyConsent() }

    fun setEnabled(value: Boolean) {
        preferences.edit().putBoolean("enabled", value).apply()
        mutableEnabled.value = value
        applyConsent()
        if (!value) { sdk?.resetAnalyticsData(); last = null } else recordCurrentScreen()
    }

    private fun applyConsent() {
        sdk?.setConsent(mapOf(
            FirebaseAnalytics.ConsentType.ANALYTICS_STORAGE to if (enabled.value) FirebaseAnalytics.ConsentStatus.GRANTED else FirebaseAnalytics.ConsentStatus.DENIED,
            FirebaseAnalytics.ConsentType.AD_STORAGE to FirebaseAnalytics.ConsentStatus.DENIED,
            FirebaseAnalytics.ConsentType.AD_USER_DATA to FirebaseAnalytics.ConsentStatus.DENIED,
            FirebaseAnalytics.ConsentType.AD_PERSONALIZATION to FirebaseAnalytics.ConsentStatus.DENIED,
        ))
        sdk?.setAnalyticsCollectionEnabled(enabled.value)
        (context.applicationContext as? ai.impo.ImpoApplication)?.telemetry?.setUsageEnabled(enabled.value)
    }

    fun screen(route: String?) {
        current = screenName(route)
        if (current == null) last = null
        recordCurrentScreen()
    }

    private fun recordCurrentScreen() {
        val name = current ?: return
        if (!enabled.value || name == last || sdk == null) return
        sdk.logEvent(FirebaseAnalytics.Event.SCREEN_VIEW, Bundle().apply {
            putString(FirebaseAnalytics.Param.SCREEN_NAME, name)
            putString(FirebaseAnalytics.Param.SCREEN_CLASS, "Impo")
        })
        last = name
    }

    companion object {
        fun screenName(route: String?): String? = when (route) {
            "chat", "call" -> "main_chat"
            "brief", "brief-settings" -> "today"
            "gadgets", "gadget-live/{id}" -> "gadgets"
            "memories", "recordings", "rewind-settings" -> "rewind"
            "echo/{id}", "echo-transcript/{id}?at={at}", "echo-note/{id}" -> "rewind_detail"
            "scheduled-tasks", "schedule/{id}" -> "triggers"
            "task/{id}" -> "conversation"
            "settings", "notifications", "profile", "language-region", "plan", "plan/{reason}", "usage" -> "settings"
            "assistant", "agent-picture" -> "agent"
            "connections", "connections/{toolkit}" -> "connections"
            "about-you", "memory-category" -> "about_you"
            "browser" -> "browser"
            else -> null
        }
    }
}
