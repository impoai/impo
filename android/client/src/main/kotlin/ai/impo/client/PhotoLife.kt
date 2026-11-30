package ai.impo.client

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * A person's photo life (contracts/photo-life.md): the evidence sources their phones contributed and the profile
 * Impo wrote from them. The impo.ai build of Android indexes photos on the phone and sends evidence like an iPhone;
 * a build without the photo index shows the stored statements with their evidence as text, says when each phone
 * last synced, and can delete the profile. Always the person's own: the routes never carry a Family
 * (`ownerHeaderApplies`).
 */
@Serializable data class PhotoLife(
    val sources: List<PhotoLifeSource> = emptyList(),
    val profile: PhotoLifeProfile = PhotoLifeProfile(),
    /** `sourceId → itemId → item`: the items the shown statements cite. */
    val evidence: Map<String, Map<String, PhotoLifeItem>> = emptyMap(),
) {
    /** This device's source, by its registered device ID. */
    fun source(device: String?): PhotoLifeSource? = device?.let { id -> sources.firstOrNull { it.deviceId.equals(id, ignoreCase = true) } }
}
@Serializable data class PhotoLifeCoverage(
    val indexed: Int = 0, val total: Int? = null, val photos: Int = 0, val videos: Int = 0, val screenshots: Int = 0,
    val oldest: String? = null, val newest: String? = null,
    /** `recent`, `all` or `chosen`. */
    val scope: String = "recent",
    /** `limited` or `full`. */
    val access: String = "full",
    val people: Boolean = false, val places: Boolean = false, val complete: Boolean = false,
)
/** One iPhone's contribution. A withdrawn source is a tombstone: it keeps its epoch and holds no evidence. */
@Serializable data class PhotoLifeSource(
    val id: String, val deviceId: String,
    /** `open` or `withdrawn`. */
    val status: String, val epoch: Int, val sequence: Int = 0,
    val revision: String? = null, val coverage: PhotoLifeCoverage? = null, val syncedAt: String? = null,
) {
    val isOpen: Boolean get() = status == "open"
}
@Serializable data class PhotoLifeEvidenceRef(val source: String, val item: String, val hash: String)
@Serializable data class PhotoLifeStatement(val text: String, val evidence: List<PhotoLifeEvidenceRef> = emptyList())
@Serializable data class PhotoLifeItem(val kind: String = "", val title: String = "", val text: String, val photos: Int = 0, val hash: String = "")
@Serializable data class PhotoLifeProfile(
    /** `none`, `pending`, `running`, `ready` or `failed`. */
    val status: String = "none",
    /** The evidence changed since the shown statements were written. */
    val stale: Boolean = false,
    val generatedAt: String? = null,
    val summary: PhotoLifeStatement? = null,
    /** Every field is present on the wire; null is "the evidence does not say". */
    val fields: Map<String, List<PhotoLifeStatement>?> = emptyMap(),
    /** Statements not shown because their evidence changed or is gone. */
    val hidden: Int = 0,
)

/** One statement as the page shows it: its text and the text of the evidence it rests on. */
data class PhotoLifeLine(val text: String, val evidence: List<String>)
data class PhotoLifeSection(val key: String, val title: String, val statements: List<PhotoLifeLine>)
/** What the page shows, in words. */
data class PhotoLifeShown(
    /** Nothing was ever contributed, or everything was withdrawn. */
    val empty: Boolean,
    val summary: PhotoLifeLine?,
    val sections: List<PhotoLifeSection>,
    /** One line about where the profile is: being written, older than the photos, failed. */
    val state: String?,
    /** One line per iPhone that contributes: what it covers and when it last synced. */
    val sources: List<String>,
) {
    /** Statements in all, for "Show all N". */
    val count: Int get() = sections.sumOf { it.statements.size }
}

object PhotoLifeText {
    /** The fields in the order every client shows them, with their headings. */
    val fields: List<Pair<String, String>> = listOf(
        "home" to "Home", "places" to "Places", "travel" to "Travel", "interests" to "Interests", "food" to "Food",
        "routines" to "Routines", "pets" to "Pets", "social" to "Company", "recent" to "Lately",
    )
    private fun plural(n: Int, one: String, many: String) = "${String.format(Locale.US, "%,d", n)} ${if (n == 1) one else many}"
    private fun day(iso: String?, zone: ZoneId): String? = iso?.let {
        runCatching { DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.US).withZone(zone).format(Instant.parse(it)) }.getOrNull()
    }

    fun shown(view: PhotoLife, zone: ZoneId = ZoneId.systemDefault()): PhotoLifeShown {
        fun line(s: PhotoLifeStatement) = PhotoLifeLine(s.text, s.evidence.mapNotNull { view.evidence[it.source]?.get(it.item)?.text })
        val sections = fields.mapNotNull { (key, title) -> view.profile.fields[key]?.takeIf { it.isNotEmpty() }?.let { PhotoLifeSection(key, title, it.map(::line)) } }
        val open = view.sources.filter { it.isOpen }
        val has = view.profile.summary != null || sections.isNotEmpty()
        val state = when {
            view.profile.status == "pending" || view.profile.status == "running" -> if (has) "Impo is updating this with newer photos." else "Impo is writing your profile."
            view.profile.status == "failed" -> if (has) "The last update failed. What you see is from before." else "Impo couldn't write your profile. Try again in Impo on iPhone."
            view.profile.stale -> "Your photos changed since this was written. An update is on its way."
            view.profile.hidden > 0 -> "${plural(view.profile.hidden, "statement is", "statements are")} hidden because the photos behind ${if (view.profile.hidden == 1) "it" else "them"} changed."
            else -> null
        }
        val sources = open.mapIndexed { index, source ->
            buildList {
                add(if (open.size > 1) "iPhone ${index + 1}" else "Your iPhone")
                val coverage = source.coverage
                if (coverage != null) {
                    add("${plural(coverage.indexed, "photo", "photos")} indexed")
                    if (coverage.scope == "recent") add("recent photos only")
                    if (coverage.access == "limited") add("only the photos you selected")
                    if (!coverage.complete) add("indexing is not finished")
                } else add("no photos sent yet")
                // Changes on the iPhone reach Impo only when it is online: say when it last was, never that this is current.
                add(day(source.syncedAt, zone)?.let { "last synced $it" } ?: "not synced yet")
            }.joinToString(" · ")
        }
        return PhotoLifeShown(open.isEmpty(), view.profile.summary?.let(::line), sections, state, sources)
    }

    /** Delete profile: each source that is still open, with the epoch this client saw. Its repeat changes nothing. */
    fun eraseBody(view: PhotoLife): JsonObject = buildJsonObject { putJsonObject("epochs") { view.sources.filter { it.isOpen }.forEach { put(it.id, it.epoch) } } }
}

/** One evidence item as a phone sends it (contracts/photo-life.md, Evidence). `hash` is the item's version. */
@Serializable data class PhotoLifeEvidenceItem(val id: String, val kind: String, val title: String, val text: String, val photos: Int, val hash: String)

/** What a phone sends for its open epoch. `revision` and each item's `hash` are computed on the phone. */
@Serializable data class PhotoLifeEvidence(
    val epoch: Int, val sequence: Int, val revision: String, val schemaVersion: Int = 1,
    val analysisVersion: String, val coverage: PhotoLifeCoverage, val items: List<PhotoLifeEvidenceItem>,
) {
    companion object {
        /**
         * The canonical bytes of the evidence's content: everything but the epoch and the sequence, which name where it
         * is sent, as JSON with sorted keys and no spaces. The same evidence is the same bytes, so the same revision.
         */
        fun canonical(analysisVersion: String, coverage: PhotoLifeCoverage, items: List<PhotoLifeEvidenceItem>): ByteArray {
            val content = buildJsonObject {
                put("schemaVersion", 1); put("analysisVersion", analysisVersion)
                put("coverage", ProtocolJson.encodeToJsonElement(PhotoLifeCoverage.serializer(), coverage))
                put("items", JsonArray(items.map { ProtocolJson.encodeToJsonElement(PhotoLifeEvidenceItem.serializer(), it) }))
            }
            return sorted(content).toString().toByteArray(Charsets.UTF_8)
        }
        /** SHA-256 of the canonical content, as 64 hex characters. */
        fun revision(analysisVersion: String, coverage: PhotoLifeCoverage, items: List<PhotoLifeEvidenceItem>): String =
            MessageDigest.getInstance("SHA-256").digest(canonical(analysisVersion, coverage, items)).joinToString("") { "%02x".format(it) }
        private fun sorted(value: JsonElement): JsonElement = when (value) {
            is JsonObject -> JsonObject(value.keys.sorted().associateWith { sorted(value.getValue(it)) })
            is JsonArray -> JsonArray(value.map(::sorted))
            else -> value
        }
    }
}

/** What a source command did. Anything but `opened`, `stored` and `unchanged` came with 409: the source is as `source` says. */
@Serializable data class PhotoLifeSourceResult(val outcome: String, val source: PhotoLifeSource? = null)

/**
 * Subjects Impo never writes about a person from their photos: health, religion, sexuality, ethnicity or race,
 * politics, children (contracts/photo-life.md, Data boundary). An evidence item that names one is not sent. The
 * server and the iPhone hold the same lists; contracts/fixtures/photo-life-sensitive.json holds all to the same cases.
 */
object PhotoLifeSensitive {
    /** Match at the start of a word: "pregnan" matches "pregnancy". */
    val prefixes = listOf("hospital", "clinic", "medical", "medicine", "medication", "doctor", "nurse", "patient", "surgery", "surgical", "therapy", "disease", "illness", "diagnos", "pregnan", "disabilit", "wheelchair", "pharmac", "health",
        "church", "mosque", "synagogue", "temple", "shrine", "cathedral", "chapel", "worship", "prayer", "religio", "christian", "muslim", "jewish", "hindu", "buddhis", "catholic",
        "sexual", "lesbian", "lgbt", "queer",
        "ethnic", "racial",
        "politic", "protest", "election", "democrat", "republican", "campaign",
        "infant", "toddler", "child", "school", "kindergarten", "playground", "daycare", "nursery", "stroller")
    /** Match a whole word only: "kid" does not match "kidney". */
    val words = setOf("gay", "pride", "race", "rally", "baby", "babies", "kid", "kids")
    /** A word is a run of the letters a to z, as on the server. */
    fun matches(text: String): Boolean = text.lowercase(Locale.ROOT).split(Regex("[^a-z]+")).any { word ->
        word.isNotEmpty() && (word in words || prefixes.any { word.startsWith(it) })
    }
}
