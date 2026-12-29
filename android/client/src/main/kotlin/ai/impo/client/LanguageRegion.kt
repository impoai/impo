package ai.impo.client

import okhttp3.Request
import java.time.ZoneId
import java.util.Locale

/** The languages an account can speak (contracts/client-protocol.md, Language and region). */
object SpokenLanguages {
    val tags = listOf("en-US", "zh-CN", "zh-TW", "ja-JP", "ko-KR", "es-ES", "fr-FR", "de-DE", "pt-BR")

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
        /**
         * A BCP 47 tag the server accepts (at most four subtags, none of one letter) and the one iOS `DeviceRegion.bcp47`
         * sends for the same locale: Unicode extensions such as `-u-fw-mon` or `-u-mu-celsius` (Android regional
         * preferences) are dropped, and so is the POSIX variant, which ICU writes as `-u-va-posix` (en_US_POSIX is `en-US`).
         */
        fun localeTag(locale: Locale): String =
            locale.toLanguageTag().split('-').takeWhile { it.length > 1 }.filterNot { it.equals("posix", ignoreCase = true) }.take(4)
                .joinToString("-").takeIf { it.length in 2..35 } ?: "en-US"
        fun current(language: Locale = Locale.getDefault()) = DeviceRegion(language, localeTag(language), ZoneId.systemDefault().id)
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

/**
 * The automatic language and region fills ([DeviceRegion.sync]) sent in this app run: each space gets one fill per
 * device value, so a server that keeps another spelling or refuses the fill is not asked again on every profile load.
 * A changed device value, such as a new time zone, is a new fill.
 */
class RegionFills {
    private val sent = HashMap<String, ProfileUpdate>()
    @Synchronized fun take(space: String, fill: ProfileUpdate?): ProfileUpdate? = fill?.takeIf { sent[space] != it }?.also { sent[space] = it }
}

internal fun interfaceLanguageTag(tag: String): String = tag.takeIf { it in SpokenLanguages.tags } ?: "en-US"

internal fun Request.Builder.interfaceLanguage(tag: String): Request.Builder =
    header("Accept-Language", interfaceLanguageTag(tag))
