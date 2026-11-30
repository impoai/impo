package ai.impo.client

import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import kotlin.math.max

// A Family member's day on the Home tab (contracts/family-everyday.md, Locations, In the iOS app): how long they have
// been where they are, the places they stayed today and the route the map draws. The rules are the iOS client's
// (FamilyLocations.swift FamilyStays, FamilyMapView.swift FamilyDayPlaces and FamilyMapText) so every client agrees.
// Only for showing; the agent reads the raw points.

/** How far back the Home tab reads each sharing member's points (`GET /family/locations/trail`). */
const val FAMILY_DAY_HOURS = 24L
/** The server returns the oldest 1,000 points of a range: a busy day reads this many hours instead. */
const val FAMILY_DAY_BUSY_HOURS = 6L

/**
 * The trail link for one member's points from [from] to [to] (the Home tab's last 24 hours), sent as UTC like a
 * reply's link.
 */
fun familyTrailRange(member: String, from: Instant, to: Instant): FamilyTrailLink =
    FamilyTrailLink(member.lowercase(), FamilyDates.string(from), FamilyDates.string(to))

/**
 * How long a member has been where they are now. Phones report only while the Family's Home is open, and once on opening the
 * Family after 2 hours ([FamilyCheckIn]), so "since" is the first point
 * of the latest run of points at this place: the member may have left and come back between two points.
 */
object FamilyStays {
    /** A point this far from the latest one, or nearer, is the same place: 150 m, or more when either point is rough. */
    const val SAME_PLACE = 150.0
    /** A point rougher than this neither starts nor ends a stay (a first fix from a cell tower). */
    const val ROUGHEST = 500.0

    /**
     * When the member arrived where [latest] is: walking back from the newest point, the oldest point of the run that
     * stayed at this place. [points] are oldest first, as a trail has them. Null when [latest] has no time.
     */
    fun since(points: List<FamilyLocation>, latest: FamilyLocation): Instant? {
        val end = latest.instant ?: return null
        return since(points.mapNotNull { point -> point.instant?.let { Timed(point, it) } }, latest, end)
    }

    internal fun since(points: List<Timed>, latest: FamilyLocation, end: Instant): Instant {
        var since = end
        for (timed in points.asReversed()) {
            val point = timed.point
            if (timed.at > end || point.accuracy > ROUGHEST) continue
            val limit = max(SAME_PLACE, point.accuracy + latest.accuracy)
            if (FamilyGeo.distance(point.latitude, point.longitude, latest.latitude, latest.longitude) > limit) break
            since = timed.at
        }
        return since
    }

    /** "4 min", "2 h 5 min", "17 h", "3 days": how long a stay has lasted. */
    fun duration(seconds: Long): String {
        val minutes = max(0L, seconds) / 60
        return when {
            minutes < 1 -> "1 min"
            minutes < 60 -> "$minutes min"
            minutes < 48 * 60 -> {
                val hours = minutes / 60; val rest = minutes % 60
                if (rest == 0L || hours >= 10) "$hours h" else "$hours h $rest min"
            }
            else -> "${minutes / (24 * 60)} days"
        }
    }
}

/** A point with its time read once: a trail has up to 1,000 of them. */
internal data class Timed(val point: FamilyLocation, val at: Instant)

/** A place someone stayed today, with each of their visits (the Home tab's Places today). */
data class FamilyDayPlace(val place: String, val latitude: Double, val longitude: Double, val visits: List<Visit>) {
    data class Visit(val person: FamilyPerson, val start: Instant, val end: Instant)
    /** One stay in a member's day: where (its first point) and from when to when. */
    data class Stop(val place: String, val start: Instant, val end: Instant, val latitude: Double, val longitude: Double)
    val last: Instant get() = visits.maxOfOrNull { it.end } ?: Instant.MIN
}

/**
 * Today's places from the members' trails. Consecutive points near each other ([FamilyStays.SAME_PLACE], wider for
 * rough points; points rougher than [FamilyStays.ROUGHEST] are skipped) are one stay, named by its first named point;
 * a stay nobody named is left out, and so is a lone point between others a few minutes away (passing through). The
 * latest stay starts where [FamilyStays.since] says, so the member's "Since" and their day agree.
 */
object FamilyDayPlaces {
    /** A lone point this close in time to the points around it was taken on the way. */
    const val PASSING_SECONDS = 3 * 60L

    /** One member's stays that reach into today, oldest first. */
    fun stops(trail: FamilyTrail?, now: Instant, zone: ZoneId = ZoneId.systemDefault()): List<FamilyDayPlace.Stop> {
        if (trail == null || !trail.sharing) return emptyList()
        val today = now.atZone(zone).toLocalDate().atStartOfDay(zone).toInstant()
        return stops(trail.points).filter { it.end >= today }
    }

    /**
     * When the stay at the member's [latest] point began: the start of their latest stay when it holds that point, so
     * the row's "Since", the pin's "Here for" and their day agree; [FamilyStays.since] alone while the place has no name.
     */
    fun since(trail: FamilyTrail?, latest: FamilyLocation): Instant? {
        val date = latest.instant ?: return null
        // The row speaks of `latest`: it ends the points, also when a trail read after a newer point runs past it.
        val points = timed(trail?.points.orEmpty()).filter { it.at < date } + Timed(latest, date)
        val current = timedStops(points).lastOrNull()
        if (current != null && current.end == date) return current.start
        return FamilyStays.since(points, latest, date)
    }

    fun stops(trail: List<FamilyLocation>): List<FamilyDayPlace.Stop> = timedStops(timed(trail))

    private fun timed(points: List<FamilyLocation>) = points.mapNotNull { point -> point.instant?.let { Timed(point, it) } }

    private fun timedStops(trail: List<Timed>): List<FamilyDayPlace.Stop> {
        val points = trail.filter { it.point.accuracy <= FamilyStays.ROUGHEST }
        val runs = mutableListOf<MutableList<Timed>>()
        for (timed in points) {
            val anchor = runs.lastOrNull()?.first()?.point
            val point = timed.point
            if (anchor != null && FamilyGeo.distance(anchor.latitude, anchor.longitude, point.latitude, point.longitude) <=
                max(FamilyStays.SAME_PLACE, anchor.accuracy + point.accuracy)) runs.last() += timed
            else runs += mutableListOf(timed)
        }
        val stops = mutableListOf<FamilyDayPlace.Stop>()
        for ((index, run) in runs.withIndex()) {
            val first = run.first(); val last = run.last()
            val place = run.firstNotNullOfOrNull { it.point.place?.takeIf { name -> name.isNotEmpty() } } ?: continue
            if (run.size == 1 && index > 0 && index < runs.lastIndex) {
                val before = runs[index - 1].last().at; val after = runs[index + 1].first().at
                if (Duration.between(before, first.at).seconds < PASSING_SECONDS && Duration.between(first.at, after).seconds < PASSING_SECONDS) continue
            }
            val previous = stops.lastOrNull()
            if (previous != null && previous.place == place) { stops[stops.lastIndex] = previous.copy(end = last.at); continue }
            stops += FamilyDayPlace.Stop(place, first.at, last.at, first.point.latitude, first.point.longitude)
        }
        // The latest stay reaches back over every point near the latest one (FamilyStays.since), taking them from the
        // stays before it.
        val latest = points.lastOrNull() ?: return stops
        val since = FamilyStays.since(points, latest.point, latest.at)
        val current = stops.lastOrNull()
        if (current == null || current.end != latest.at || since >= current.start) return stops
        stops.removeAt(stops.lastIndex)
        val earlier = stops.filter { it.start < since }.map { it.copy(end = minOf(it.end, since)) }.toMutableList()
        val previous = earlier.lastOrNull()
        if (previous != null && previous.place == current.place) earlier[earlier.lastIndex] = previous.copy(end = current.end)
        else earlier += current.copy(start = since)
        return earlier
    }

    /** Every place someone stayed today, the most recent first; each with its visits, the most recent first. */
    fun today(trails: List<FamilyTrail>, now: Instant, zone: ZoneId = ZoneId.systemDefault()): List<FamilyDayPlace> {
        val places = mutableListOf<FamilyDayPlace>()
        for (trail in trails) {
            for (stop in stops(trail, now, zone)) {
                val visit = FamilyDayPlace.Visit(trail.person, stop.start, stop.end)
                val index = places.indexOfFirst { it.place == stop.place }
                if (index >= 0) places[index] = places[index].copy(visits = places[index].visits + visit)
                else places += FamilyDayPlace(stop.place, stop.latitude, stop.longitude, listOf(visit))
            }
        }
        return places.map { it.copy(visits = it.visits.sortedByDescending { visit -> visit.end }) }.sortedByDescending { it.last }
    }

    /** The chosen member's route as drawn: today's points, or the last day's when today has fewer than two. */
    fun route(trail: FamilyTrail?, now: Instant, zone: ZoneId = ZoneId.systemDefault()): List<FamilyLocation> {
        val points = trail?.points.orEmpty()
        if (points.isEmpty()) return emptyList()
        val start = now.atZone(zone).toLocalDate().atStartOfDay(zone).toInstant()
        val today = points.filter { (it.instant ?: Instant.MIN) >= start }
        return if (today.size > 1) today else points
    }
}

/** The Home tab's words (iOS FamilyMapText): the questions it asks Impo and how it says when. */
object FamilyMapText {
    const val askEveryone = "Where is everyone now?"
    const val askToday = "Where did everyone go today?"
    fun askAbout(name: String) = "Where has $name been today?"

    private fun time(locale: Locale, zone: ZoneId) = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale).withZone(zone)
    private fun weekday(locale: Locale, zone: ZoneId) = DateTimeFormatter.ofPattern("EEE", locale).withZone(zone)

    /** "Since 14:53" today, "Since Thu 14:53" this week, "Since Nov 12, 14:53" before. */
    fun since(date: Instant, now: Instant, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String {
        val time = time(locale, zone).format(date)
        if (date.atZone(zone).toLocalDate() == now.atZone(zone).toLocalDate()) return "Since $time"
        if (Duration.between(date, now).seconds < 6 * 86_400) return "Since ${weekday(locale, zone).format(date)} $time"
        return "Since ${DateTimeFormatter.ofPattern("MMM d", locale).withZone(zone).format(date)}, $time"
    }

    /** "Leo" for Leo Chen; a person without a name keeps the app's word for them. */
    fun firstName(person: FamilyPerson): String = person.name.split(' ').firstOrNull { it.isNotEmpty() } ?: person.displayName

    /** "You 9:40 AM–11:20 AM · David since 2:05 PM": who was at a place today and when, most recent first. */
    fun visits(visits: List<FamilyDayPlace.Visit>, now: Instant, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String =
        visits.joinToString(" · ") { "${if (it.person.self) "You" else firstName(it.person)} ${span(it.start, it.end, now, zone, locale)}" }

    /**
     * A stay that had a point in the last 30 minutes is still going on: "since 2:05 PM". One that began before today
     * says so: "yesterday 9:10 PM–7:30 AM".
     */
    fun span(start: Instant, end: Instant, now: Instant, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String {
        val time = time(locale, zone)
        val day = start.atZone(zone).toLocalDate(); val today = now.atZone(zone).toLocalDate()
        val began = when (day) {
            today -> time.format(start)
            today.minusDays(1) -> "yesterday ${time.format(start)}"
            else -> "${weekday(locale, zone).format(start)} ${time.format(start)}"
        }
        if (Duration.between(end, now).seconds < 30 * 60) return "since $began"
        return if (start == end) began else "$began–${time.format(end)}"
    }

    /** What a member's row says under their name: "Near <place>", or why there is no place. */
    fun placeLine(member: FamilyMemberLocation, namedPlace: String?): String {
        val place = member.location?.place ?: namedPlace
        return if (member.sharing && member.location != null && place != null) "Near $place" else familyMemberLine(member, null)
    }

    /**
     * Beside the chosen member's pin (or the only one): "Here for 2 h 5 min" once they have stayed 10 minutes; how old
     * the point is when it is older than 30 minutes, or the stay is not known yet.
     */
    fun callout(at: Instant, since: Instant?, now: Instant): String {
        if (Duration.between(at, now).seconds >= 30 * 60 || since == null || Duration.between(since, now).seconds < 10 * 60) return FamilyGeo.ago(at, now)
        return "Here for ${FamilyStays.duration(Duration.between(since, now).seconds)}"
    }
}
