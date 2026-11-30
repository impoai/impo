package ai.impo.data

import com.google.i18n.phonenumbers.NumberParseException
import com.google.i18n.phonenumbers.PhoneNumberUtil
import com.google.i18n.phonenumbers.PhoneNumberUtil.PhoneNumberFormat
import com.google.i18n.phonenumbers.PhoneNumberUtil.PhoneNumberType
import java.util.Locale

/** One entry of the country picker: ISO region, calling code and the region's name in the reader's language. */
internal data class PhoneCountry(val region: String, val dialCode: Int, val name: String) {
    val flag: String get() = region.uppercase().map { Character.toChars(0x1F1E6 + (it - 'A')).concatToString() }.joinToString("")
    val label: String get() = "$flag +$dialCode"
}

/** What the number field shows and sends, from the chosen country and the digits typed after its code. */
internal object PhoneNumbers {
    private val util: PhoneNumberUtil = PhoneNumberUtil.getInstance()
    /** Pinned above the A–Z list: the countries SMS codes reach today. */
    val pinned = listOf("US", "CA")

    fun country(region: String, locale: Locale = Locale.getDefault()) =
        PhoneCountry(region, util.getCountryCodeForRegion(region), Locale("", region).getDisplayCountry(locale).ifBlank { region })

    fun countries(locale: Locale = Locale.getDefault()): List<PhoneCountry> =
        util.supportedRegions.map { country(it, locale) }.sortedBy { it.name.lowercase(locale) }

    fun defaultRegion(deviceRegion: String?): String =
        deviceRegion?.uppercase()?.takeIf { it in util.supportedRegions } ?: "US"

    /** Name, ISO code or calling code, with or without the plus. */
    fun matches(country: PhoneCountry, query: String): Boolean {
        val q = query.trim().removePrefix("+").lowercase()
        if (q.isEmpty()) return true
        return country.name.lowercase().contains(q) || country.region.lowercase() == q || country.dialCode.toString().startsWith(q)
    }

    /** Matching countries A–Z, names that start with the query first. */
    fun search(countries: List<PhoneCountry>, query: String): List<PhoneCountry> {
        val q = query.trim().lowercase()
        return countries.filter { matches(it, query) }.sortedBy { if (q.isNotEmpty() && it.name.lowercase().startsWith(q)) 0 else 1 }
    }

    /** The national digits grouped as people write them in that country, e.g. "(415) 555-0100". */
    fun formatNational(region: String, digits: String): String {
        val clean = digits.filter { it.isDigit() }
        val grouped = asYouType(region, clean)
        // After "+44" people type "7400 123456" without the trunk 0; group it as if the 0 were there.
        val trunk = util.getNddPrefixForRegion(region, true)
        if (grouped.all { it.isDigit() } && clean.length > 3 && !trunk.isNullOrEmpty() && !clean.startsWith(trunk)) {
            val withTrunk = asYouType(region, trunk + clean)
            if (!withTrunk.all { it.isDigit() } && withTrunk.startsWith(trunk)) return withTrunk.removePrefix(trunk).trimStart()
        }
        return grouped
    }

    private fun asYouType(region: String, digits: String): String {
        val formatter = util.getAsYouTypeFormatter(region)
        var out = ""
        digits.forEach { out = formatter.inputDigit(it) }
        return out
    }

    /** A sample mobile number for the placeholder. */
    fun example(region: String): String =
        util.getExampleNumberForType(region, PhoneNumberType.MOBILE)?.let { util.format(it, PhoneNumberFormat.NATIONAL) } ?: ""

    /**
     * A typed or pasted "+…" number: the country it belongs to and the digits after the calling code.
     * Null while no calling code is recognised yet.
     */
    fun splitInternational(text: String, current: String): Pair<String, String>? {
        val digits = text.filter { it.isDigit() }
        for (length in 1..minOf(3, digits.length)) {
            val code = digits.take(length).toInt()
            val regions = util.getRegionCodesForCountryCode(code)
            if (regions.isEmpty()) continue
            val parsed = runCatching { util.parse("+$digits", "ZZ") }.getOrNull()
            val exact = parsed?.let { util.getRegionCodeForNumber(it) }
            val region = exact?.takeIf { it in regions } ?: current.takeIf { it in regions } ?: util.getRegionCodeForCountryCode(code)
            // A complete number keeps its national form, trunk prefix included ("+44 7400 123456" → "07400 123456").
            val national = parsed?.takeIf { util.isValidNumber(it) }?.let { util.format(it, PhoneNumberFormat.NATIONAL).filter(Char::isDigit) }
                ?: digits.drop(length)
            return region to national
        }
        return null
    }

    /** E.164 when the number is valid for the country, otherwise null. */
    fun e164(region: String, digits: String): String? = try {
        val number = util.parse(digits, region)
        if (util.isValidNumberForRegion(number, region) || util.isValidNumber(number)) util.format(number, PhoneNumberFormat.E164) else null
    } catch (_: NumberParseException) { null }

    /** "🇺🇸 +1 415 555 0100" for an E.164 number: flag, then the international form spaced like Web and iOS. */
    fun display(e164: String): String = try {
        val number = util.parse(e164, "ZZ")
        val region = util.getRegionCodeForNumber(number)
        val written = util.format(number, PhoneNumberFormat.INTERNATIONAL).replace('-', ' ')
        listOfNotNull(region?.takeIf { it != "ZZ" }?.let { country(it).flag }, written).joinToString(" ")
    } catch (_: NumberParseException) { e164 }
}
