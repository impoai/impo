package ai.impo.data

import ai.impo.appString
import ai.impo.R
import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class Appearance(val value: String, private val titleId: Int) {
    System("system", R.string.common_system), Light("light", R.string.common_light), Dark("dark", R.string.common_dark);
    val title get() = appString(titleId)

    fun isDark(systemDark: Boolean) = this == Dark || (this == System && systemDark)
    companion object {
        fun from(value: String?) = entries.firstOrNull { it.value == value } ?: System
    }
}

/** Device appearance also applies before sign-in; it is never sent to the profile API. */
class AppearanceStore(context: Context) {
    private val preferences = context.getSharedPreferences("impo_appearance", Context.MODE_PRIVATE)
    private val current = MutableStateFlow(Appearance.from(preferences.getString("theme", null)))
    val appearance = current.asStateFlow()
    fun set(value: Appearance) {
        preferences.edit().putString("theme", value.value).apply()
        current.value = value
    }
}
