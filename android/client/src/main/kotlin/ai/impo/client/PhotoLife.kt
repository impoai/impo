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
