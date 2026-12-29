package ai.impo

import ai.impo.client.SpokenLanguages
import android.app.LocaleManager
import android.content.Context
import android.content.res.Resources
import android.os.Build
import androidx.annotation.StringRes
import java.util.Locale

internal object AppLocale {
    lateinit var application: Context
    lateinit var catalog: InterfaceCatalog

    fun attach(context: Context) {
        application = context.applicationContext
        catalog = AndroidInterfaceCatalog(application)
    }

    fun language(context: Context = application): String {
        val appLocales = if (Build.VERSION.SDK_INT >= 33) {
            context.getSystemService(LocaleManager::class.java).applicationLocales
        } else null
        val locale = appLocales?.get(0) ?: context.resources.configuration.locales[0] ?: systemLocale()
        return SpokenLanguages.match(locale)
    }

    fun systemLocale(): Locale = Resources.getSystem().configuration.locales[0] ?: Locale.US
}

internal interface InterfaceCatalog {
    val locale: Locale
    fun text(id: Int, args: Array<out Any>): String
    fun quantity(id: Int, quantity: Int, args: Array<out Any>): String
    fun array(id: Int): Array<String>
    fun list(values: Collection<String>): String
    fun datePattern(skeleton: String, locale: Locale): String
}

private class AndroidInterfaceCatalog(private val context: Context) : InterfaceCatalog {
    override val locale: Locale get() = context.resources.configuration.locales[0] ?: Locale.US

    override fun text(id: Int, args: Array<out Any>): String =
        if (args.isEmpty()) context.getString(id) else context.getString(id, *args)

    override fun quantity(id: Int, quantity: Int, args: Array<out Any>): String =
        context.resources.getQuantityString(id, quantity, *args)

    override fun array(id: Int): Array<String> = context.resources.getStringArray(id)

    override fun list(values: Collection<String>): String =
        android.icu.text.ListFormatter.getInstance(locale).format(values)

    override fun datePattern(skeleton: String, locale: Locale): String =
        android.text.format.DateFormat.getBestDateTimePattern(locale, skeleton)
}

internal fun appString(@StringRes id: Int, vararg args: Any): String = AppLocale.catalog.text(id, args)

internal fun appQuantity(id: Int, quantity: Int, vararg args: Any): String = AppLocale.catalog.quantity(id, quantity, args)

internal fun interfaceLocale(): Locale = AppLocale.catalog.locale

internal fun chineseInterface(): Boolean = appString(R.string.interface_language).startsWith("zh")

internal fun interfaceInteger(value: Number): String =
    java.text.NumberFormat.getIntegerInstance(interfaceLocale()).format(value)

internal fun interfaceList(values: Collection<String>): String = AppLocale.catalog.list(values)

internal fun shortMonthDay(locale: Locale = interfaceLocale()): java.time.format.DateTimeFormatter =
    localePattern("MMMd", locale)

internal fun locationDuration(seconds: Long): String {
    val totalMinutes = (seconds / 60).coerceIn(1, Int.MAX_VALUE.toLong()).toInt()
    val hours = totalMinutes / 60
    val minutes = totalMinutes % 60
    if (hours == 0) return appString(R.string.duration_minutes, totalMinutes)
    if (minutes == 0) return appString(R.string.duration_hours, hours)
    return appString(R.string.duration_hours_minutes, hours, minutes)
}

internal fun localePattern(skeleton: String, locale: Locale = interfaceLocale()): java.time.format.DateTimeFormatter =
    java.time.format.DateTimeFormatter.ofPattern(AppLocale.catalog.datePattern(skeleton, locale), locale)
