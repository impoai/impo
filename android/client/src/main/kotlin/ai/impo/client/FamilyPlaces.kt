package ai.impo.client

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.put
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import java.util.UUID
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

// Family places (contracts/family-everyday.md, Map and Shared photos; contracts/reply-parts.md, Trail links and Family
// photo links): where the Family's people are, the routes a reply draws, and the photos members share from their
// iPhones. The rules are the iOS client's (FamilyLocations.swift, FamilyLibrary.swift) so every client agrees.

const val FAMILY_LOCATIONS_RESOURCE = "familyLocations"
const val FAMILY_LIBRARY_RESOURCE = "familyLibrary"

/** Family timestamps: ISO 8601 with an offset or `Z`, with or without fractions. */
object FamilyDates {
    private val utc = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC)
    fun parse(value: String?): Instant? = value?.trim()?.takeIf { it.isNotEmpty() }?.let {
        runCatching { OffsetDateTime.parse(it, DateTimeFormatter.ISO_OFFSET_DATE_TIME).toInstant() }.getOrNull()
            ?: runCatching { Instant.parse(it) }.getOrNull()
    }
    /** The form the server stores: UTC with milliseconds. */
    fun string(instant: Instant): String = utc.format(instant)
}

/** A point a phone measured, in WGS-84. */
@Serializable data class FamilyLocation(
    val latitude: Double,
    val longitude: Double,
    /** Horizontal accuracy in metres. */
    val accuracy: Double,
    val at: String,
    /** The place the reporting phone named, when it could. */
    val place: String? = null,
) {
    val instant: Instant? get() = FamilyDates.parse(at)
}

/** An active member and their latest point; [location] is null before their first report and while [sharing] is off. */
@Serializable data class FamilyMemberLocation(
    val person: FamilyPerson,
    val role: String = "member",
    val sharing: Boolean = true,
    val location: FamilyLocation? = null,
) {
    val id: String get() = person.userId
}

/** One member's points over a time, oldest first (`GET /family/locations/trail`); none while they do not share. */
@Serializable data class FamilyTrail(
    val person: FamilyPerson,
    val sharing: Boolean = true,
    val from: String,
    val to: String,
    val points: List<FamilyLocation> = emptyList(),
    /** More than the server returns at once: only the first 1000 points are here. */
    val truncated: Boolean = false,
)

/** A Family photo's thumbnail, read with the viewer's own access as a Family file. */
@Serializable data class FamilyLibraryImage(val fileId: String, val width: Int, val height: Int, val mediaType: String = "image/jpeg")

/** A photo a member shares from their iPhone: a thumbnail and the facts Photos keeps for it. */
@Serializable data class FamilyLibraryPhoto(
    val id: String,
    val person: FamilyPerson,
    val takenAt: String? = null,
    /** WGS-84, as Photos stores them; both or neither. */
    val latitude: Double? = null,
    val longitude: Double? = null,
    val place: String? = null,
    val thumbnail: FamilyLibraryImage,
) {
    val instant: Instant? get() = FamilyDates.parse(takenAt)
    val located: Boolean get() = latitude != null && longitude != null
}

/** Every active member's shared photos, newest first, at most 500; [truncated] says there are more. */
data class FamilyLibraryPage(val photos: List<FamilyLibraryPhoto>, val truncated: Boolean)

@Serializable private data class FamilyLocationsResponse(val members: List<FamilyMemberLocation> = emptyList())
@Serializable private data class FamilyTrailResponse(val trail: FamilyTrail)
@Serializable private data class FamilyLibraryResponse(val photos: List<FamilyLibraryPhoto> = emptyList(), val truncated: Boolean = false)

private val uuidPattern = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
private fun isUuid(value: String) = uuidPattern.matches(value)

/** Percent-decoding that keeps `+` a plus sign (RFC 3986), so an offset like +08:00 survives. */
private fun percentDecode(value: String): String? {
    val bytes = java.io.ByteArrayOutputStream()
    var index = 0
    while (index < value.length) {
        val c = value[index]
        if (c == '%') {
            if (index + 2 >= value.length) return null
            val byte = value.substring(index + 1, index + 3).toIntOrNull(16) ?: return null
            bytes.write(byte); index += 3
        } else { bytes.write(c.toString().toByteArray(Charsets.UTF_8)); index++ }
    }
    return bytes.toString(Charsets.UTF_8.name())
}

/** Scheme `ai.impo`, host `family`: the path segments and the raw query of a Family reply link. */
private fun familyAddress(address: String): Pair<List<String>, String?>? {
    val uri = runCatching { java.net.URI(address.trim()) }.getOrNull() ?: return null
    if (!uri.scheme.equals("ai.impo", ignoreCase = true) || !uri.host.equals("family", ignoreCase = true)) return null
    val path = (uri.rawPath ?: "").split('/').filter { it.isNotEmpty() }
    return path to uri.rawQuery
}

/**
 * A trail link in a Family's reply (contracts/reply-parts.md, Trail links):
 * `ai.impo://family/trail/<member_id>?from=<time>&to=<time>`. The times are sent again as UTC: a `+` in a query
 * reaches the server as a space.
 */
data class FamilyTrailLink(val member: String, val from: String, val to: String) {
    companion object {
        fun parse(address: String): FamilyTrailLink? {
            val (path, query) = familyAddress(address) ?: return null
            if (path.size != 2 || path[0] != "trail" || !isUuid(path[1])) return null
            val items = mutableMapOf<String, String>()
            query?.split('&')?.forEach { pair ->
                val name = pair.substringBefore('=')
                val value = percentDecode(pair.substringAfter('=', "")) ?: return null
                items.putIfAbsent(name, value)
            }
            val start = FamilyDates.parse(items["from"]) ?: return null
            val end = FamilyDates.parse(items["to"]) ?: return null
            if (!start.isBefore(end)) return null
            return FamilyTrailLink(path[1].lowercase(), FamilyDates.string(start), FamilyDates.string(end))
        }
    }
}

/**
 * `[label](ai.impo://family/photos/<id>,<id>)` in a Family's reply (contracts/reply-parts.md, Family photo links): the
 * shared photos an answer rests on, at most 12, in the model's order, each once.
 */
data class FamilyPhotosLink(val ids: List<String>) {
    companion object {
        const val LIMIT = 12
        fun parse(address: String): FamilyPhotosLink? {
            val (path, query) = familyAddress(address) ?: return null
            if (query != null || path.size != 2 || path[0] != "photos") return null
            val ids = mutableListOf<String>()
            for (part in path[1].split(',').filter { it.isNotEmpty() }) {
                if (!isUuid(part)) return null
                val id = part.lowercase()
                if (id !in ids) ids += id
            }
            return if (ids.isEmpty() || ids.size > LIMIT) null else FamilyPhotosLink(ids)
        }
    }
}

/** One piece of a reply's Markdown text, in reading order: text, or a Family link alone on its line drawn as a card. */
sealed interface FamilyReplyPiece {
    data class Text(val markdown: String) : FamilyReplyPiece
    data class Trail(val label: String, val link: FamilyTrailLink) : FamilyReplyPiece
    data class Photos(val label: String, val link: FamilyPhotosLink) : FamilyReplyPiece
}

private const val TRAIL_MARKER = "](ai.impo://family/trail/"
private const val PHOTOS_MARKER = "](ai.impo://family/photos/"

/** A line that is only `[label](<marker>…)`, optionally as a `- ` or `* ` list item, whose address [parse] accepts. */
private fun <T> familyLinkLine(line: String, marker: String, parse: (String) -> T?): Pair<String, T>? {
    if (!line.contains(marker)) return null
    val body = if (line.startsWith("- ") || line.startsWith("* ")) line.drop(2) else line
    if (!body.startsWith("[") || !body.endsWith(")")) return null
    val close = body.indexOf(marker).takeIf { it >= 0 } ?: return null
    val label = body.substring(1, close)
    val address = marker.drop(2) + body.substring(close + marker.length, body.length - 1)
    if (label.isEmpty() || label.contains("](") || address.contains(' ')) return null
    return parse(address)?.let { label to it }
}

/**
 * Splits reply text at trail and Family photo links that stand alone on a line (as iOS ReplyLayout does); a link
 * inside a sentence or a code fence stays text.
 */
fun familyReplyPieces(markdown: String): List<FamilyReplyPiece> {
    if (!markdown.contains(TRAIL_MARKER) && !markdown.contains(PHOTOS_MARKER)) return if (markdown.isBlank()) emptyList() else listOf(FamilyReplyPiece.Text(markdown))
    val pieces = mutableListOf<FamilyReplyPiece>()
    val lines = mutableListOf<String>()
    fun flush() {
        val joined = lines.joinToString("\n").trim('\n')
        if (joined.isNotBlank()) pieces += FamilyReplyPiece.Text(joined)
        lines.clear()
    }
    var fence: String? = null
    for (line in markdown.split('\n')) {
        val trimmed = line.trim()
        val open = fence
        if (open != null) {
            if (trimmed.startsWith(open) && trimmed.all { it == open.first() }) fence = null
        } else {
            val trail = familyLinkLine(trimmed, TRAIL_MARKER, FamilyTrailLink::parse)
            if (trail != null) { flush(); pieces += FamilyReplyPiece.Trail(trail.first, trail.second); continue }
            val photos = familyLinkLine(trimmed, PHOTOS_MARKER, FamilyPhotosLink::parse)
            if (photos != null) { flush(); pieces += FamilyReplyPiece.Photos(photos.first, photos.second); continue }
            if (trimmed.startsWith("```") || trimmed.startsWith("~~~")) fence = trimmed.take(3)
        }
        lines += line
    }
    flush()
    return pieces
}

/** A point to report. The id is chosen once, so a retry of the same point is stored once. */
data class FamilyLocationPoint(
    val id: String = UUID.randomUUID().toString(),
    val latitude: Double,
    val longitude: Double,
    val accuracy: Double,
    val at: Instant,
    /** The place the phone named for it; null when it could not. */
    val place: String? = null,
    /** Whether naming was tried; a point is sent only after. */
    val named: Boolean = false,
) {
    val json: JsonObject get() = buildJsonObject {
        put("id", id); put("latitude", latitude); put("longitude", longitude)
        put("accuracy", max(0.0, accuracy)); put("at", FamilyDates.string(at))
        place?.takeIf { it.isNotEmpty() }?.let { put("place", it.take(200)) }
    }
}

/** When a phone reports, and the points that wait to be sent (contracts/family-everyday.md, Map; iOS FamilyLocationQueue). */
class FamilyLocationQueue {
    companion object {
        /**
         * A point is reported when it starts, after a move of this many metres (at most once a minute), every 5
         * minutes, and when it is more than twice as accurate as the last one: a first fix is often coarse (cell or
         * Wi-Fi) and the precise one follows seconds later.
         */
        const val MINIMUM_MOVE = 50.0
        const val MINIMUM_INTERVAL_SECONDS = 60L
        const val REFRESH_INTERVAL_SECONDS = 300L
        /** Points per request, as the server takes them. */
        const val BATCH = 100
        /** Points kept while sending fails; the oldest are dropped first. */
        const val KEPT = 500
    }

    private val waiting = ArrayList<FamilyLocationPoint>()
    val pending: List<FamilyLocationPoint> get() = waiting.toList()
    /** The last point taken for reporting, sent or not. */
    var last: FamilyLocationPoint? = null
        private set

    /** Takes a measured point when the rules say it is worth reporting; answers whether it was taken. */
    fun offer(point: FamilyLocationPoint): Boolean {
        last?.let { last ->
            val elapsed = java.time.Duration.between(last.at, point.at).toMillis() / 1000.0
            val moved = FamilyGeo.distance(last.latitude, last.longitude, point.latitude, point.longitude)
            val sharper = point.accuracy < last.accuracy / 2
            if (!(sharper || elapsed >= REFRESH_INTERVAL_SECONDS || (moved >= MINIMUM_MOVE && elapsed >= MINIMUM_INTERVAL_SECONDS))) return false
        }
        last = point
        waiting += point
        if (waiting.size > KEPT) waiting.subList(0, waiting.size - KEPT).clear()
        return true
    }

    /** The next request's points, oldest first: those whose place naming was tried, up to the first that waits for it. */
    val next: List<FamilyLocationPoint> get() = waiting.takeWhile { it.named }.take(BATCH)

    /** The oldest point whose place has not been tried yet. */
    val unnamed: FamilyLocationPoint? get() = waiting.firstOrNull { !it.named }

    /** Records the place found for a point (null: none could be found); either way it can be sent now. */
    fun name(id: String, place: String?) {
        val index = waiting.indexOfFirst { it.id == id }.takeIf { it >= 0 } ?: return
        waiting[index] = waiting[index].copy(place = place, named = true)
    }

    /** Drops points the server answered for. */
    fun sent(points: List<FamilyLocationPoint>) {
        val ids = points.map { it.id }.toSet()
        waiting.removeAll { it.id in ids }
    }

    /** Leaving a Family or the account: nothing waits to be sent anywhere else. */
    fun reset() { waiting.clear(); last = null }
}

/**
 * One point between the Home tab's reports (contracts/family-everyday.md, In the iOS app; Android reports like iOS,
 * check-in included): when a Family opens on the phone and this phone sent no point for [INTERVAL_SECONDS] or more, it
 * takes one fix, names its place and sends that point, then stops. It never asks for permission and is not retried
 * before the next time a Family opens.
 */
object FamilyCheckIn {
    /** Two hours, counted from this phone's last sent point on the phone's clock. */
    const val INTERVAL_SECONDS = 7_200L
    /** A fix this accurate, in metres, ends the wait at once. */
    const val GOOD_ACCURACY = 100.0
    /** The longest wait for a fix; then the most accurate one so far is sent. */
    const val WAIT_SECONDS = 30L

    /**
     * Whether a check-in is due at [now]: no point was sent yet, or the last one is two hours old or more. A last send
     * later than [now] (the phone's clock was set back) does not hold the check-in back.
     */
    fun due(lastSent: Instant?, now: Instant): Boolean =
        lastSent == null || lastSent.isAfter(now) || java.time.Duration.between(lastSent, now).seconds >= INTERVAL_SECONDS
}

/** Chooses a check-in's fix: the first one accurate to [FamilyCheckIn.GOOD_ACCURACY] or better, else the most accurate one. */
class FamilyCheckInFix {
    /** The fix to send; null while none came. */
    var best: FamilyLocationPoint? = null
        private set

    /** Takes a fix; answers whether it is good enough to stop waiting. */
    fun offer(point: FamilyLocationPoint): Boolean {
        if (!point.accuracy.isFinite() || point.accuracy < 0) return false
        val current = best
        if (current == null || point.accuracy < current.accuracy) best = point
        return point.accuracy <= FamilyCheckIn.GOOD_ACCURACY
    }
}

/** The south-west and north-east corners of what a map shows. */
data class FamilyMapBounds(val south: Double, val west: Double, val north: Double, val east: Double) {
    val centerLatitude: Double get() = (south + north) / 2
    val centerLongitude: Double get() = (west + east) / 2
}

/** A short place name from a geocoder's address parts, as iOS names a point: the place or street, then the area. */
object FamilyPlaceName {
    // An Open Location Code ("X8H8+MC9"), which Android's geocoder gives as the feature where nothing has a name.
    private val plusCode = Regex("^[23456789CFGHJMPQRVWX]{2,8}\\+[23456789CFGHJMPQRVWX]{0,3}$", RegexOption.IGNORE_CASE)

    fun of(feature: String?, number: String?, street: String?, area: String?, line: String?): String? {
        val named = feature?.trim()?.takeIf { name -> name.any { it.isLetter() } && name != number && !plusCode.matches(name) }
        val parts = listOfNotNull(named ?: street?.trim(), area?.trim()).filter { it.isNotEmpty() }.distinct()
        return parts.takeIf { it.isNotEmpty() }?.joinToString(", ")
            ?: line?.trim()?.takeIf { it.isNotEmpty() && !plusCode.matches(it.substringBefore(' ').substringBefore(',')) }
    }
}

object FamilyGeo {
    private const val EARTH_RADIUS = 6_371_000.0
    private const val METRES_PER_DEGREE = 111_195.0

    /** Great-circle distance in metres. */
    fun distance(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val p1 = Math.toRadians(lat1); val p2 = Math.toRadians(lat2)
        val dp = Math.toRadians(lat2 - lat1); val dl = Math.toRadians(lon2 - lon1)
        val a = sin(dp / 2) * sin(dp / 2) + cos(p1) * cos(p2) * sin(dl / 2) * sin(dl / 2)
        return 2 * EARTH_RADIUS * atan2(sqrt(a), sqrt(1 - a))
    }

    /** How long ago a point was measured: "Now", "4 min ago", "2 h ago", "Yesterday", "3 days ago". */
    fun ago(at: Instant, now: Instant = Instant.now()): String {
        val seconds = max(0L, java.time.Duration.between(at, now).seconds)
        return when {
            seconds < 60 -> "Now"
            seconds < 3600 -> "${seconds / 60} min ago"
            seconds < 86_400 -> "${seconds / 3600} h ago"
            seconds < 172_800 -> "Yesterday"
            else -> "${seconds / 86_400} days ago"
        }
    }

    /**
     * Every point with a margin around it, and at least [leastMetres] across so a single place is not a street
     * corner (iOS FamilyTrailMap.fit). Null without points. Points are `(latitude, longitude)`.
     */
    fun fit(points: List<Pair<Double, Double>>, leastMetres: Double = 600.0): FamilyMapBounds? {
        if (points.isEmpty()) return null
        val south = points.minOf { it.first }; val north = points.maxOf { it.first }
        val west = points.minOf { it.second }; val east = points.maxOf { it.second }
        val latitude = (south + north) / 2; val longitude = (west + east) / 2
        val leastLatitude = leastMetres / METRES_PER_DEGREE
        val leastLongitude = leastMetres / (METRES_PER_DEGREE * max(0.01, cos(Math.toRadians(latitude))))
        val height = max((north - south) * 1.4, leastLatitude)
        val width = max((east - west) * 1.4, leastLongitude)
        return FamilyMapBounds((latitude - height / 2).coerceAtLeast(-85.0), longitude - width / 2,
            (latitude + height / 2).coerceAtMost(85.0), longitude + width / 2)
    }

    /** Around one point, [metres] across: tapping a member's row centres the map on them. */
    fun around(latitude: Double, longitude: Double, metres: Double): FamilyMapBounds = fit(listOf(latitude to longitude), metres)!!
}

/** A map's camera: its centre and zoom (MapLibre: the world is 512 logical pixels wide at zoom 0). */
data class FamilyMapCamera(val latitude: Double, val longitude: Double, val zoom: Double)

/**
 * Web Mercator for maps drawn without a live view (a snapshot): the camera that shows [FamilyMapBounds] in a
 * [width] × [height] area (logical pixels) with [padding] on every side, and where a point lands in it.
 */
object FamilyMercator {
    private const val TILE = 512.0
    private fun x(longitude: Double) = (longitude + 180) / 360
    private fun y(latitude: Double): Double {
        val sine = sin(Math.toRadians(latitude.coerceIn(-85.0511, 85.0511)))
        return 0.5 - kotlin.math.ln((1 + sine) / (1 - sine)) / (4 * Math.PI)
    }
    private fun latitude(y: Double) = Math.toDegrees(kotlin.math.atan(kotlin.math.sinh(Math.PI * (1 - 2 * y))))

    fun camera(bounds: FamilyMapBounds, width: Double, height: Double, padding: Double = 0.0, maxZoom: Double = 17.0): FamilyMapCamera {
        val left = x(bounds.west); val right = x(bounds.east); val top = y(bounds.north); val bottom = y(bounds.south)
        val spanX = max(right - left, 1e-9); val spanY = max(bottom - top, 1e-9)
        val usableWidth = max(1.0, width - 2 * padding); val usableHeight = max(1.0, height - 2 * padding)
        val zoom = kotlin.math.log2(kotlin.math.min(usableWidth / (spanX * TILE), usableHeight / (spanY * TILE))).coerceIn(0.0, maxZoom)
        return FamilyMapCamera(latitude((top + bottom) / 2), (bounds.west + bounds.east) / 2, zoom)
    }

    /** Where a point lands, in logical pixels from the top left of a [width] × [height] map with [camera]. */
    fun project(latitude: Double, longitude: Double, camera: FamilyMapCamera, width: Double, height: Double): Pair<Double, Double> {
        val world = TILE * Math.pow(2.0, camera.zoom)
        return (width / 2 + (x(longitude) - x(camera.longitude)) * world) to (height / 2 + (y(latitude) - y(camera.latitude)) * world)
    }
}

/** What a member's row says under their name (iOS FamilyMapView.memberRow). */
fun familyMemberLine(member: FamilyMemberLocation, namedPlace: String?): String = when {
    !member.sharing -> "Not sharing location"
    member.location == null -> "No location yet"
    else -> member.location.place ?: namedPlace ?: "Finding the place…"
}

/** The places of a trail in order: consecutive points with the same place name are one stop; unnamed points join the stop before. */
object FamilyTrailStops {
    data class Stop(val place: String, val start: Instant, val end: Instant)

    fun stops(trail: FamilyTrail): List<Stop> {
        val stops = mutableListOf<Stop>()
        for (point in trail.points) {
            val at = point.instant ?: continue
            val last = stops.lastOrNull()
            if (last != null && (point.place == null || point.place == last.place)) stops[stops.lastIndex] = last.copy(end = at)
            else stops += Stop(point.place ?: "Unknown place", at, at)
        }
        return stops
    }

    /** "3:05 PM–4:50 PM" on one day, "Nov 17, 9:00 PM – Nov 18, 7:10 AM" across days. */
    fun span(start: Instant, end: Instant, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String {
        val time = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale).withZone(zone)
        val first = start.atZone(zone); val last = end.atZone(zone)
        if (first.toLocalDate() == last.toLocalDate()) return if (start == end) time.format(start) else "${time.format(start)}–${time.format(end)}"
        val day = dayFormat(locale, zone)
        return "${day.format(start)}, ${time.format(start)} – ${day.format(end)}, ${time.format(end)}"
    }

    /** "School → Home · 3:05 PM–4:50 PM": the first and last named places and when the points were measured. */
    fun summary(trail: FamilyTrail, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String {
        val places = trail.points.mapNotNull { it.place }
        val parts = mutableListOf<String>()
        if (places.isNotEmpty()) parts += if (places.first() == places.last()) places.first() else "${places.first()} → ${places.last()}"
        val start = trail.points.firstOrNull()?.instant; val end = trail.points.lastOrNull()?.instant
        if (start != null && end != null) parts += span(start, end, zone, locale)
        if (trail.truncated) parts += "first 1,000 points"
        return parts.joinToString(" · ")
    }
}

/** "Nov 17", as the app's other dates. */
private fun dayFormat(locale: Locale, zone: ZoneId): DateTimeFormatter = DateTimeFormatter.ofPattern("MMM d", locale).withZone(zone)

/** The copy around shared photos (iOS FamilyPhotoText). */
object FamilyPhotoText {
    fun name(person: FamilyPerson, start: Boolean): String = if (person.self) (if (start) "You" else "you") else person.displayName

    /** "Mia · Nov 17, 3:05 PM · Olympic Park, Chaoyang" */
    fun caption(photo: FamilyLibraryPhoto, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String {
        val parts = mutableListOf(name(photo.person, start = true))
        photo.instant?.let { at ->
            val day = dayFormat(locale, zone)
            val time = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale).withZone(zone)
            val date = if (at.atZone(zone).year == LocalDate.now(zone).year) day.format(at) else DateTimeFormatter.ofPattern("MMM d, yyyy", locale).withZone(zone).format(at)
            parts += "$date, ${time.format(at)}"
        }
        photo.place?.takeIf { it.isNotBlank() }?.let { parts += it }
        return parts.joinToString(" · ")
    }

    /** "Shared by Mia and you · Nov 15 – Nov 17": who shared them and when they were taken. */
    fun summary(photos: List<FamilyLibraryPhoto>, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String {
        val names = photos.map { name(it.person, start = false) }.distinct()
        val parts = mutableListOf("Shared by " + andList(names))
        val dates = photos.mapNotNull { it.instant }.sorted()
        if (dates.isNotEmpty()) {
            val day = dayFormat(locale, zone)
            val first = dates.first(); val last = dates.last()
            parts += if (first.atZone(zone).toLocalDate() == last.atZone(zone).toLocalDate()) day.format(first) else "${day.format(first)} – ${day.format(last)}"
        }
        return parts.joinToString(" · ")
    }

    /** "Mia", "Mia and Leo", "Mia, Leo and you". */
    fun andList(names: List<String>): String = when (names.size) {
        0 -> ""
        1 -> names[0]
        else -> names.dropLast(1).joinToString(", ") + " and " + names.last()
    }
}

/** The people who share photos, in the order their newest photo appears; the chips show them when more than one shares. */
fun familyPhotoPeople(photos: List<FamilyLibraryPhoto>): List<FamilyPerson> = photos.map { it.person }.distinctBy { it.userId }

/** The photos one member shares, or everyone's. */
fun familyPhotosOf(photos: List<FamilyLibraryPhoto>, member: String?): List<FamilyLibraryPhoto> =
    if (member == null) photos else photos.filter { it.person.userId == member }

// Routes (contracts/family-everyday.md, Map and Shared photos).

private inline fun <reified T> decodeFamily(value: JsonElement): T = try { ProtocolJson.decodeFromJsonElement<T>(value) }
    catch (error: kotlinx.serialization.SerializationException) { throw ProtocolException("Malformed application response") }
    catch (error: IllegalArgumentException) { throw ProtocolException("Malformed application response") }

/** Every active member and their latest point (`GET /family/locations`). */
suspend fun ImpoClient.familyLocations(): List<FamilyMemberLocation> =
    decodeFamily<FamilyLocationsResponse>(familyPlacesRequest("GET", listOf("locations"))).members

/** Reports up to 100 points (`POST /family/locations`); answers how many were new. 409 `location_not_shared` while sharing is off. */
suspend fun ImpoClient.reportFamilyLocations(points: List<FamilyLocationPoint>): Int {
    val answer = familyPlacesRequest("POST", listOf("locations"), buildJsonObject { put("points", JsonArray(points.map { it.json })) })
    return ((answer as? JsonObject)?.get("stored") as? JsonPrimitive)?.content?.toIntOrNull() ?: throw ProtocolException("Malformed application response")
}


/** One member's points in a range (`GET /family/locations/trail`). */
suspend fun ImpoClient.familyTrail(link: FamilyTrailLink): FamilyTrail =
    decodeFamily<FamilyTrailResponse>(familyPlacesRequest("GET", listOf("locations", "trail"), query = linkedMapOf("member" to link.member, "from" to link.from, "to" to link.to))).trail

/** Every active member's shared photos, newest first (`GET /family/library`). */
suspend fun ImpoClient.familyLibrary(): FamilyLibraryPage =
    decodeFamily<FamilyLibraryResponse>(familyPlacesRequest("GET", listOf("library"))).let { FamilyLibraryPage(it.photos, it.truncated) }

/** Shared photos by id, those that still exist (`GET /family/library?ids=`). */
suspend fun ImpoClient.familyLibrary(ids: List<String>): List<FamilyLibraryPhoto> =
    decodeFamily<FamilyLibraryResponse>(familyPlacesRequest("GET", listOf("library"), query = mapOf("ids" to ids.joinToString(",")))).photos
