package ai.impo.data

import ai.impo.BuildConfig
import android.content.Context
import java.time.LocalDate

internal object AppReviewRules {
    const val DAYS_NEEDED = 3
    const val MESSAGES_NEEDED = 5
    const val DELAY_MS = 2_000L
    const val ERROR_WINDOW_MS = 10 * 60_000L
    const val COOLDOWN_MS = 120 * 24 * 60 * 60_000L

    data class Screen(
        val active: Boolean = true,
        val keyboard: Boolean = false,
        val recording: Boolean = false,
        val playing: Boolean = false,
        val covered: Boolean = false,
    ) {
        val calm: Boolean get() = active && !keyboard && !recording && !playing && !covered
    }

    data class State(
        val days: Int,
        val messages: Int,
        val lastError: Long? = null,
        val lastRequest: Long? = null,
        val requestedVersions: Set<String> = emptySet(),
    )

    fun allows(state: State, now: Long, version: String, goodMoment: Boolean, calm: Boolean, sameScreen: Boolean): Boolean =
        version.isNotEmpty() && goodMoment && calm && sameScreen
            && state.days >= DAYS_NEEDED && state.messages >= MESSAGES_NEEDED
            && state.lastError?.let { now - it >= ERROR_WINDOW_MS } != false
            && state.lastRequest?.let { now - it >= COOLDOWN_MS } != false
            && version !in state.requestedVersions
}

internal class AppReviewProgress(context: Context) {
    private val preferences = context.getSharedPreferences("impo.review", Context.MODE_PRIVATE)
    private val version = BuildConfig.VERSION_NAME

    @Synchronized fun used(day: LocalDate = LocalDate.now()) {
        val days = preferences.getStringSet("days", emptySet()).orEmpty()
        if (days.size < AppReviewRules.DAYS_NEEDED && day.toString() !in days) {
            preferences.edit().putStringSet("days", days + day.toString()).apply()
        }
    }

    @Synchronized fun sent() {
        used()
        val count = preferences.getInt("messages", 0)
        if (count < AppReviewRules.MESSAGES_NEEDED) preferences.edit().putInt("messages", count + 1).apply()
    }

    fun showedError(now: Long = System.currentTimeMillis()) {
        preferences.edit().putLong("lastError", now).apply()
    }

    fun canRequest(now: Long = System.currentTimeMillis()): Boolean {
        val state = AppReviewRules.State(
            days = preferences.getStringSet("days", emptySet()).orEmpty().size,
            messages = preferences.getInt("messages", 0),
            lastError = preferences.getLong("lastError", 0).takeIf { it != 0L },
            lastRequest = preferences.getLong("lastRequest", 0).takeIf { it != 0L },
            requestedVersions = preferences.getStringSet("versions", emptySet()).orEmpty(),
        )
        return AppReviewRules.allows(state, now, version, goodMoment = true, calm = true, sameScreen = true)
    }

    @Synchronized fun claim(now: Long = System.currentTimeMillis()): Boolean {
        if (!canRequest(now)) return false
        val versions = preferences.getStringSet("versions", emptySet()).orEmpty()
        preferences.edit().putStringSet("versions", versions + version).putLong("lastRequest", now).apply()
        return true
    }
}
