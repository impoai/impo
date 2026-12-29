package ai.impo.data

import android.content.Context
import android.content.res.Configuration

enum class TextSize(val value: String) {
    Standard("standard"), Large("large"), Larger("larger"), System("system");

    fun applied(system: Float): Float = when (this) {
        Standard -> minOf(system, STANDARD_LIMIT)
        Large -> LARGE
        Larger -> LARGER
        System -> system
    }

    companion object {
        const val STANDARD_LIMIT = 1.15f
        const val LARGE = 1.3f
        const val LARGER = 1.5f
        fun from(value: String?): TextSize = entries.firstOrNull { it.value == value } ?: Standard
    }
}

object TextSizeStore {
    private const val FILE = "impo_text_size"
    private const val KEY = "choice"

    fun choice(context: Context): TextSize =
        TextSize.from(context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(KEY, null))

    fun save(context: Context, choice: TextSize) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putString(KEY, choice.value).apply()
    }

    fun override(base: Context): Configuration =
        Configuration().apply { fontScale = choice(base).applied(base.resources.configuration.fontScale) }
}
