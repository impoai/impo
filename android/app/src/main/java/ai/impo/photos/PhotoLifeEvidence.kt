package ai.impo.photos

import ai.impo.client.PhotoLifeCoverage
import ai.impo.client.PhotoLifeEvidence
import ai.impo.client.PhotoLifeEvidenceItem
import ai.impo.client.PhotoLifeSensitive
import ai.impo.client.PhotoLifeStatement
import com.photolife.intelligence.LifeGroup
import com.photolife.intelligence.LifeSummary
import kotlinx.serialization.Serializable
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.UUID
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * The evidence this phone derives from its photo index for the person's profile (contracts/photo-life.md, Evidence):
 * bounded text with counts, dates, places, activities and labels. No photo, no photo identifier, no face, no coordinate
 * and no text read from an image is in it. A place is a city, a country or a kind of place (café, park), never a venue's
 * name or position. The photos behind each item stay here, in `photos`, with the hash of the item they stand behind.
 */
@Serializable data class PhotoLifeLocalEvidence(
    /** What is sent, without the epoch and the sequence (PhotoLifeModel adds them). */
    val analysisVersion: String,
    val coverage: PhotoLifeCoverage,
    val items: List<PhotoLifeEvidenceItem>,
    /** `itemId → photos`: the photos behind each item of exactly this revision, newest first. Never sent. */
    val photos: Map<String, List<String>>,
    /** SHA-256 of the canonical content: the same evidence is the same revision. */
    val revision: String,
) {
    /** The photos behind an item, only for the version of the item a statement cites. */
    fun photos(item: String, hash: String): List<String>? =
        if (items.any { it.id == item && it.hash == hash }) photos[item] ?: emptyList() else null

    fun hash(of: String): String? = items.firstOrNull { it.id == of }?.hash

    companion object {
        const val ITEM_LIMIT = 200
        const val BYTE_LIMIT = 60_000
    }
}

object PhotoLifeEvidenceBuilder {
    data class Scope(
        val allPhotos: Boolean,
        /** Only the photos the person chose: the coverage says `chosen`. */
        val chosen: Boolean = false,
        val people: Boolean,
        /** The index names the kinds of place of its visits from POIs (contracts/photo-intelligence.md, Places). */
        val places: Boolean = true,
        val limitedAccess: Boolean,
        /** The index holds every photo its choices take. */
        val complete: Boolean,
        /** Photos the choices take, when the run knows it. */
        val total: Int?,
    )

    /** How many items of each kind are sent at most, in the order they are kept when the whole is too large. */
    private val quotas: List<Pair<LifeGroup.Kind, Int>> = listOf(
        LifeGroup.Kind.interest to 30, LifeGroup.Kind.city to 25, LifeGroup.Kind.country to 20, LifeGroup.Kind.trip to 25,
        LifeGroup.Kind.food to 1, LifeGroup.Kind.cuisine to 12, LifeGroup.Kind.label to 30, LifeGroup.Kind.place to 10,
        LifeGroup.Kind.year to 10, LifeGroup.Kind.daypart to 4, LifeGroup.Kind.weekpart to 2, LifeGroup.Kind.people to 1,
        LifeGroup.Kind.media to 5, LifeGroup.Kind.saved to 8,
    )

    fun build(summary: LifeSummary, scope: Scope): PhotoLifeLocalEvidence {
        var items = mutableListOf<PhotoLifeEvidenceItem>()
        val photos = HashMap<String, List<String>>()
        fun add(id: String, kind: String, title: String, text: String, count: Int, fingerprint: String, samples: List<String>) {
            if (PhotoLifeSensitive.matches(title) || PhotoLifeSensitive.matches(text) || id.length > 96) return
            val shortTitle = title.take(80); val shortText = text.take(240)
            items.add(PhotoLifeEvidenceItem(id, kind, shortTitle, shortText, count, hash(listOf(id, kind, shortTitle, shortText, count.toString(), fingerprint))))
            photos[id] = samples
        }
        // Home first: where most everyday photos are taken, as the index placed it.
        summary.home?.let { home ->
            summary.groups.firstOrNull { it.kind == LifeGroup.Kind.city && it.facts["city"] == home.city && it.facts["countryCode"] == home.countryCode }?.let { city ->
                val name = if (home.countryCode.isEmpty()) home.city else "${home.city}, ${home.countryCode}"
                add("home", "place", "Home", "Home: most everyday photos are taken in $name", city.photoCount, city.membersFingerprint, city.sampleAssetIDs)
            }
        }
        val moments = max(1, summary.library.indexed - summary.library.screenshots)
        for ((kind, quota) in quotas) {
            for (group in summary.groups.filter { it.kind == kind }.take(quota)) {
                // Faces are counted only when the person turned grouping on.
                if (kind == LifeGroup.Kind.people && !scope.people) continue
                add(group.id, wireKind(kind), group.title, text(group, moments), group.photoCount, group.membersFingerprint, group.sampleAssetIDs)
            }
        }
        items = items.take(PhotoLifeLocalEvidence.ITEM_LIMIT).toMutableList()
        val library = summary.library
        val coverage = PhotoLifeCoverage(indexed = library.indexed, total = scope.total?.let { max(it, library.indexed) }, photos = library.photos, videos = library.videos,
            screenshots = library.screenshots, oldest = library.firstDay, newest = library.lastDay,
            scope = if (scope.chosen) "chosen" else if (scope.allPhotos) "all" else "recent",
            access = if (scope.limitedAccess) "limited" else "full", people = scope.people, places = scope.places, complete = scope.complete)
        // The whole stays under the server's size limit: the last items go first.
        while (items.size > 1 && PhotoLifeEvidence.canonical(summary.analysisVersion, coverage, items).size > PhotoLifeLocalEvidence.BYTE_LIMIT) items.removeAt(items.lastIndex)
        val kept = items.map { it.id }.toSet()
        return PhotoLifeLocalEvidence(summary.analysisVersion, coverage, items.toList(), photos.filterKeys { it in kept },
            PhotoLifeEvidence.revision(summary.analysisVersion, coverage, items))
    }

    /** The first 16 hex characters of SHA-256 over the item's own words and the fingerprint of the photos behind it. */
    fun hash(parts: List<String>): String =
        MessageDigest.getInstance("SHA-256").digest(parts.joinToString("\u001f").toByteArray()).take(8).joinToString("") { "%02x".format(it) }

    fun wireKind(kind: LifeGroup.Kind): String = when (kind) {
        LifeGroup.Kind.interest -> "interest"
        LifeGroup.Kind.country, LifeGroup.Kind.city, LifeGroup.Kind.place -> "place"
        LifeGroup.Kind.trip -> "trip"
        LifeGroup.Kind.label -> "label"
        LifeGroup.Kind.food, LifeGroup.Kind.cuisine -> "food"
        LifeGroup.Kind.year, LifeGroup.Kind.daypart, LifeGroup.Kind.weekpart -> "time"
        LifeGroup.Kind.people -> "people"
        LifeGroup.Kind.media, LifeGroup.Kind.saved -> "media"
    }

    private fun span(group: LifeGroup): String {
        val first = group.firstDay ?: return ""; val last = group.lastDay ?: return ""
        return if (first == last) ", on $first" else ", $first to $last"
    }
    private fun counted(n: Int, one: String, many: String) = "$n ${if (n == 1) one else many}"
    private fun volume(group: LifeGroup) = "${counted(group.photoCount, "photo", "photos")} on ${counted(group.dayCount, "day", "days")}"
    private val statuses = mapOf("active" to "active now", "emerging" to "new and growing", "lapsed" to "not seen in the last year",
        "moment" to "seen on one day", "typical" to "about as often as most people")

    /** One line a person can read and the agent can cite. Counts and dates are the group's own. */
    fun text(group: LifeGroup, moments: Int): String = when (group.kind) {
        LifeGroup.Kind.interest -> {
            val days = group.facts["days"]?.toIntOrNull() ?: group.dayCount
            val recent = group.facts["daysLastYear"]?.toIntOrNull() ?: 0
            val status = statuses[group.facts["status"] ?: ""] ?: ""
            val path = group.facts["path"]?.takeIf { ">" in it }?.let { " ($it)" } ?: ""
            "${group.title}$path: ${counted(days, "day", "days")} with photos, $recent in the last year${span(group)}${if (status.isEmpty()) "" else ", $status"}"
        }
        LifeGroup.Kind.country, LifeGroup.Kind.city -> "${group.title}: ${volume(group)}${span(group)}"
        LifeGroup.Kind.trip -> "Trip away from home to ${group.title}: ${volume(group)}${span(group)}"
        LifeGroup.Kind.label -> "${group.title}: ${volume(group)}${span(group)}"
        LifeGroup.Kind.food -> "Food: ${volume(group)}"
        LifeGroup.Kind.cuisine -> "${group.title} food: ${volume(group)}${span(group)}"
        LifeGroup.Kind.place -> "${group.title} (a kind of place): ${volume(group)}"
        LifeGroup.Kind.year -> "${group.title}: ${volume(group)}"
        LifeGroup.Kind.daypart, LifeGroup.Kind.weekpart ->
            "${group.title}: ${counted(group.photoCount, "photo", "photos")}, ${(group.photoCount.toDouble() / moments * 100).roundToInt()}% of all, on ${counted(group.dayCount, "day", "days")}"
        LifeGroup.Kind.people -> {
            val groups = group.facts["groups"]?.toIntOrNull() ?: 0
            val company = group.facts["photosWithTwoOrMore"]?.toIntOrNull() ?: 0
            "People: ${counted(group.photoCount, "photo shows", "photos show")} faces, $company with two or more; ${counted(groups, "person appears", "people appear")} in more than one photo"
        }
        LifeGroup.Kind.media -> "${group.title}: ${group.photoCount}"
        LifeGroup.Kind.saved -> "Saved screenshots about ${group.title.lowercase()}: ${group.photoCount}"
    }
}

/**
 * The one visibility rule on the phone (contracts/photo-life.md, Incremental rules): a statement stands only while
 * every item it cites of this phone's source is, in the evidence this phone holds now, the version the statement cites.
 * Without evidence here (the profile is off, or was withdrawn and the server does not know yet) nothing that rests on
 * this phone stands. Items of other devices are judged by the server alone.
 */
object PhotoLifeRules {
    fun stands(statement: PhotoLifeStatement, sourceId: String?, local: PhotoLifeLocalEvidence?): Boolean {
        sourceId ?: return true
        return statement.evidence.all { ref -> ref.source != sourceId || (local != null && local.hash(ref.item) == ref.hash) }
    }

    /** The photos a statement may open here: those behind the cited versions of this phone's items, in order, without repeats. */
    fun photos(statement: PhotoLifeStatement, sourceId: String?, local: PhotoLifeLocalEvidence?): List<String> {
        if (sourceId == null || local == null) return emptyList()
        return statement.evidence.filter { it.source == sourceId }.flatMap { local.photos(it.item, it.hash) ?: emptyList() }.distinct()
    }

    /** During a long run evidence goes out when the run ends and each time the indexed count has doubled. */
    fun uploadDue(indexed: Int, lastUploaded: Int?, running: Boolean): Boolean {
        lastUploaded ?: return indexed > 0
        return if (running) indexed >= max(1, lastUploaded) * 2 else indexed != lastUploaded
    }

    /**
     * One photo link of an answer as the server grounded it (contracts/reply-parts.md, Photo links):
     * `[label](ai.impo://photos/<deviceId>/<id>,<id>)`. `deviceId` is null for a link the server could not ground.
     */
    data class PhotoLink(val label: String, val deviceId: String?, val ids: List<String>)

    const val PHOTO_LINK_PREFIX = "ai.impo://photos/"

    /** The device and the photo identifiers of a photo link's address, or null when it is not one. */
    fun photoLinkTarget(address: String): Pair<String?, List<String>>? {
        if (!address.startsWith(PHOTO_LINK_PREFIX)) return null
        val rest = address.removePrefix(PHOTO_LINK_PREFIX)
        val slash = rest.indexOf('/')
        if (slash < 0 || runCatching { UUID.fromString(rest.substring(0, slash)) }.getOrNull()?.toString() != rest.substring(0, slash).lowercase()) return null to emptyList()
        val ids = rest.substring(slash + 1).split(',').mapNotNull { runCatching { URLDecoder.decode(it.replace("+", "%2B"), "UTF-8").trim() }.getOrNull() }.filter { it.isNotEmpty() }
        return rest.substring(0, slash).lowercase() to ids.take(12)
    }

    /** The photo links of an answer, in order. */
    fun photoLinks(answer: String): List<PhotoLink> {
        val links = mutableListOf<PhotoLink>()
        var rest = answer
        while (true) {
            val open = rest.indexOf("]($PHOTO_LINK_PREFIX").takeIf { it >= 0 } ?: break
            val before = rest.substring(0, open)
            val bracket = before.lastIndexOf('[')
            val start = open + 2 + PHOTO_LINK_PREFIX.length
            val close = rest.indexOf(')', start)
            if (bracket < 0 || close < 0) break
            val target = photoLinkTarget(PHOTO_LINK_PREFIX + rest.substring(start, close))
            links.add(PhotoLink(before.substring(bracket + 1), target?.first, target?.second ?: emptyList()))
            rest = rest.substring(close + 1)
        }
        return links
    }

    /** An answer as plain reading text: every photo link becomes its label. */
    fun withoutPhotoLinks(answer: String): String {
        val out = StringBuilder()
        var rest = answer
        while (true) {
            val open = rest.indexOf("]($PHOTO_LINK_PREFIX").takeIf { it >= 0 } ?: break
            val before = rest.substring(0, open)
            val bracket = before.lastIndexOf('[')
            val close = rest.indexOf(')', open + 2 + PHOTO_LINK_PREFIX.length)
            if (bracket < 0 || close < 0) break
            out.append(before, 0, bracket).append(before.substring(bracket + 1))
            rest = rest.substring(close + 1)
        }
        return out.append(rest).toString()
    }
}
