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
