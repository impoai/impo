package ai.impo.client

import java.time.ZoneId
import java.util.Locale

/** The languages an account can speak (contracts/client-protocol.md, Language and region), with native names. */
object SpokenLanguages {
    val all = listOf(
        "en-US" to "English", "zh-CN" to "简体中文", "zh-TW" to "繁體中文", "ja-JP" to "日本語", "ko-KR" to "한국어",
        "es-ES" to "Español", "fr-FR" to "Français", "de-DE" to "Deutsch", "pt-BR" to "Português",
    )
    val tags = all.map { it.first }
    fun name(tag: String) = all.firstOrNull { it.first == tag }?.second ?: tag

    /** Maps a device language to the list: Traditional Chinese regions to zh-TW, other Chinese to zh-CN, else the same language subtag, else en-US. */
    fun match(device: Locale): String {
        val language = device.language.lowercase()
        // An explicit script decides before the region, so zh-Hans-HK stays Simplified on every client.
        if (language == "zh") return when {
            device.script.equals("Hant", true) -> "zh-TW"
            device.script.equals("Hans", true) -> "zh-CN"
            device.country.uppercase() in setOf("TW", "HK", "MO") -> "zh-TW"
            else -> "zh-CN"
        }
        return tags.firstOrNull { it.substringBefore('-') == language } ?: "en-US"
    }
}

/** The device values every client compares with the account after a profile load. */
data class DeviceRegion(val language: Locale, val locale: String, val timeZone: String) {
    companion object {
        /** A BCP 47 tag the server accepts: extensions are dropped when the full tag is longer than 35 characters. */
        fun localeTag(locale: Locale): String = locale.toLanguageTag().takeIf { it.length <= 35 } ?: locale.stripExtensions().toLanguageTag().take(35)
        fun current(language: Locale = Locale.getDefault()) = DeviceRegion(language, localeTag(Locale.getDefault()), ZoneId.systemDefault().id)
    }
    /**
     * One PATCH with everything that differs, or null when the account already matches this device. A value that is
     * not set yet is filled once also where it is not Automatic: a Family's are never Automatic (contracts/family.md,
     * Profile), and the PATCH never sends an Automatic flag, so it is valid in a Family too.
     */
    fun sync(profile: AccountProfile): ProfileUpdate? = ProfileUpdate(
        languages = listOf(SpokenLanguages.match(language)).takeIf { profile.languages.isEmpty() },
        locale = locale.takeIf { (profile.localeAuto || profile.locale == null) && profile.locale != it && it != "und" },
        timeZone = timeZone.takeIf { (profile.timeZoneAuto || profile.timeZone == null) && profile.timeZone != it },
    ).takeUnless { it.isEmpty }
}
