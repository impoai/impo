package ai.impo

import ai.impo.client.*
import java.time.*
import java.time.format.*
import java.util.Locale
import kotlin.math.max

object FamilyMapText {
    val askEveryone get() = appString(R.string.family_location_text_where_is_everyone_now_question)
    val askToday get() = appString(R.string.family_location_text_where_did_everyone_go_today_question)
    fun askAbout(name: String) = appString(R.string.family_location_text_where_has_1_s_been_question, name)

    private fun time(locale: Locale, zone: ZoneId) = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale).withZone(zone)
    private fun weekday(locale: Locale, zone: ZoneId) = DateTimeFormatter.ofPattern("EEE", locale).withZone(zone)

    fun since(date: Instant, now: Instant, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = interfaceLocale()): String {
        val time = time(locale, zone).format(date)
        if (date.atZone(zone).toLocalDate() == now.atZone(zone).toLocalDate()) return appString(R.string.family_location_text_since_1_s, time)
        if (Duration.between(date, now).seconds < 6 * 86_400) return appString(R.string.family_location_text_since_1_s_2_s, weekday(locale, zone).format(date), time)
        return appString(R.string.family_location_text_since_earlier_date, shortMonthDay(locale).withZone(zone).format(date), time)
    }

    fun firstName(person: FamilyPerson): String = person.name.split(' ').firstOrNull { it.isNotEmpty() } ?: person.displayName

    fun visits(visits: List<FamilyDayPlace.Visit>, now: Instant, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = interfaceLocale()): String =
        visits.joinToString(" · ") { appString(R.string.family_location_text_1_s_2_s, if (it.person.self) appString(R.string.common_you) else firstName(it.person), span(it.start, it.end, now, zone, locale)) }

    fun span(start: Instant, end: Instant, now: Instant, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = interfaceLocale()): String {
        val time = time(locale, zone)
        val day = start.atZone(zone).toLocalDate(); val today = now.atZone(zone).toLocalDate()
        val began = when (day) {
            today -> time.format(start)
            today.minusDays(1) -> appString(R.string.family_location_text_yesterday_1_s, time.format(start))
            else -> appString(R.string.family_location_text_weekday_time, weekday(locale, zone).format(start), time.format(start))
        }
        if (Duration.between(end, now).seconds < 30 * 60) return appString(R.string.family_location_text_since_began, began)
        return if (start == end) began else "$began–${time.format(end)}"
    }

    fun placeLine(member: FamilyMemberLocation, namedPlace: String?): String {
        val place = member.location?.place ?: namedPlace
        return if (member.sharing && member.location != null && place != null) appString(R.string.family_location_text_near_1_s, place) else familyMemberLine(member, null)
    }

    fun callout(at: Instant, since: Instant?, now: Instant): String {
        if (Duration.between(at, now).seconds >= 30 * 60 || since == null || Duration.between(since, now).seconds < 10 * 60) return FamilyGeo.ago(at, now)
        return appString(R.string.family_location_text_here_for_1_s, FamilyStays.duration(Duration.between(since, now).seconds))
    }
}


fun familyMemberLine(member: FamilyMemberLocation, namedPlace: String?): String {
    val location = member.location
    return when {
        !member.sharing -> FamilyText.notSharingLocation
        location == null -> appString(R.string.family_location_text_no_location_yet)
        else -> location.place ?: namedPlace ?: appString(R.string.family_location_text_finding_the_place)
    }
}

private fun dayFormat(locale: Locale, zone: ZoneId): DateTimeFormatter = shortMonthDay(locale).withZone(zone)

object FamilyPhotoText {
    fun name(person: FamilyPerson, start: Boolean): String = if (person.self) (if (start) appString(R.string.common_you) else appString(R.string.family_location_text_you_mid_sentence)) else person.displayName

    fun caption(photo: FamilyLibraryPhoto, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = interfaceLocale()): String {
        val parts = mutableListOf(name(photo.person, start = true))
        photo.instant?.let { at ->
            val day = dayFormat(locale, zone)
            val time = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale).withZone(zone)
            val date = if (at.atZone(zone).year == LocalDate.now(zone).year) day.format(at) else DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale).withZone(zone).format(at)
            parts += appString(R.string.family_location_text_photo_date_time, date, time.format(at))
        }
        photo.place?.takeIf { it.isNotBlank() }?.let { parts += it }
        return parts.joinToString(" · ")
    }

    fun summary(photos: List<FamilyLibraryPhoto>, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = interfaceLocale()): String {
        val names = photos.map { name(it.person, start = false) }.distinct()
        val parts = mutableListOf(appString(R.string.family_location_text_shared_by_names, andList(names)))
        val dates = photos.mapNotNull { it.instant }.sorted()
        if (dates.isNotEmpty()) {
            val day = dayFormat(locale, zone)
            val first = dates.first(); val last = dates.last()
            parts += if (first.atZone(zone).toLocalDate() == last.atZone(zone).toLocalDate()) day.format(first) else "${day.format(first)} – ${day.format(last)}"
        }
        return parts.joinToString(" · ")
    }

    fun andList(names: List<String>): String = interfaceList(names)
}

fun FamilyTrailStops.span(start: Instant, end: Instant, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = interfaceLocale()): String {
        val time = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale).withZone(zone)
        val first = start.atZone(zone); val last = end.atZone(zone)
        if (first.toLocalDate() == last.toLocalDate()) return if (start == end) time.format(start) else "${time.format(start)}–${time.format(end)}"
        val day = dayFormat(locale, zone)
        return "${day.format(start)}, ${time.format(start)} – ${day.format(end)}, ${time.format(end)}"
    }

fun FamilyTrailStops.summary(trail: FamilyTrail, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = interfaceLocale()): String {
        val places = trail.points.mapNotNull { it.place }
        val parts = mutableListOf<String>()
        if (places.isNotEmpty()) parts += if (places.first() == places.last()) places.first() else "${places.first()} → ${places.last()}"
        val start = trail.points.firstOrNull()?.instant; val end = trail.points.lastOrNull()?.instant
        if (start != null && end != null) parts += span(start, end, zone, locale)
        if (trail.truncated) parts += appString(R.string.family_location_text_first_1_000_points)
        return parts.joinToString(" · ")
    }

fun FamilyGeo.ago(at: Instant, now: Instant = Instant.now()): String {
        val seconds = max(0L, java.time.Duration.between(at, now).seconds)
        return when {
            seconds < 60 -> appString(R.string.family_location_text_now)
            seconds < 3600 -> appQuantity(R.plurals.location_minutes_ago, (seconds / 60).toInt(), (seconds / 60).toInt())
            seconds < 86_400 -> appQuantity(R.plurals.location_hours_ago, (seconds / 3600).toInt(), (seconds / 3600).toInt())
            seconds < 172_800 -> appString(R.string.common_yesterday)
            else -> appQuantity(R.plurals.location_days_ago, (seconds / 86_400).toInt(), (seconds / 86_400).toInt())
        }
    }


internal fun FamilyStays.duration(seconds: Long): String {
    val minutes = (seconds.coerceAtLeast(60) / 60).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    val hours = minutes / 60
    return when {
        hours >= 48 -> appQuantity(R.plurals.location_duration_days, hours / 24, hours / 24)
        hours >= 10 -> appString(R.string.duration_hours, hours)
        else -> locationDuration(seconds)
    }
}
