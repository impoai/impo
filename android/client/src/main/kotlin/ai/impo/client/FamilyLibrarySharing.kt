package ai.impo.client

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.put
import java.security.MessageDigest
import java.time.Instant
import java.util.Locale
import java.util.UUID

// Sharing the person's own photos with their Family (contracts/family-everyday.md, Shared photos): the routes and the
// rules a sharing phone follows. They are the iOS client's (FamilyLibrary.swift, FamilyLibrarySharer.swift,
// FamilySharedPhotos.swift) so every phone agrees; reading the photo library is the app's.

/**
 * Which of a member's photos their phone shares: none; only the photos they chose (fixed: it never follows the
 * library); or how far back, as Photo Recap chooses it (3 months, 1 year or all), counted from when it was chosen, then
 * every new photo.
 */
enum class FamilyPhotoSharing(val raw: String) {
    Off("off"), Chosen("chosen"), Recent("recent"), Year("year"), All("all");

    /** A range follows the library; chosen photos and off do not. */
    val followsLibrary: Boolean get() = this == Recent || this == Year || this == All

    companion object {
        fun parse(raw: String?): FamilyPhotoSharing? = entries.firstOrNull { it.raw == raw }
        /** `Family.photoSharing`: a server from before photo sharing sends none, which is off. */
        fun of(raw: String?): FamilyPhotoSharing = parse(raw) ?: Off
    }
}

/** What this member shared from one library (`GET /family/library/mine`): the choice, a range's first moment and the asset ids. */
data class FamilyLibraryMine(val range: FamilyPhotoSharing, val from: Instant?, val assetIds: Set<String>)

/** A photo the phone shares: its row, sent after its thumbnail upload finished. */
data class FamilyLibraryUpload(
    val id: String = UUID.randomUUID().toString(),
    val assetId: String,
    val thumbnailId: String,
    val thumbnailWidth: Int,
    val thumbnailHeight: Int,
    val takenAt: Instant?,
    val latitude: Double?,
    val longitude: Double?,
    val place: String?,
) {
    /** The row as the server takes it: both coordinates or neither; no field for what is not known. */
    val json: JsonObject get() = buildJsonObject {
        put("id", id); put("assetId", assetId); put("thumbnailId", thumbnailId)
        put("thumbnailWidth", thumbnailWidth); put("thumbnailHeight", thumbnailHeight)
        takenAt?.let { put("takenAt", FamilyDates.string(it)) }
        if (latitude != null && longitude != null) { put("latitude", latitude); put("longitude", longitude) }
        place?.takeIf { it.isNotEmpty() }?.let { put("place", it.take(200)) }
    }
}

/**
 * What the phone does to keep the Family's copy equal to the photos a range shares (those taken since the server's
 * `from`): which shared assets to remove (gone, or outside the range) and which photos to add, newest first. Only
 * identifiers and dates; reading photos is the app's.
 */
object FamilyLibraryPlan {
    data class Asset(val id: String, val date: Instant?)
    data class Plan(val remove: List<String>, val add: List<Asset>)

    fun plan(local: List<Asset>, shared: Set<String>): Plan {
        val here = local.map { it.id }.toSet()
        val add = local.filter { it.id !in shared }
            .sortedWith(compareByDescending<Asset> { it.date ?: Instant.MIN }.thenByDescending { it.id })
        return Plan((shared - here).sorted(), add)
    }
}

/**
 * What a picker's answer changes for chosen photos: photos newly picked go into the upload queue, and with "Choose
 * again" shared ones no longer picked are removed. Only identifiers, of this phone's library.
 */
object FamilyChosenPhotos {
    /** [queue]: picked photos not shared yet, in the order picked. [remove]: shared photos of this library no longer picked. */
    data class Change(val queue: List<String>, val remove: List<String>)
    data class Pending(val upload: List<String>, val done: List<String>)

    /**
     * The picker's Done when it showed what is shared (iOS) or the person chose again (Android, whose picker cannot
     * preselect): [picked] is the whole choice.
     */
    fun apply(picked: List<String>, shared: Set<String>, queued: List<String>): Change {
        val kept = picked.toSet()
        val seen = HashSet<String>(); val queue = ArrayList<String>()
        for (id in queued + picked) if (id !in shared && id in kept && seen.add(id)) queue += id
        return Change(queue, (shared - kept).sorted())
    }

    /** "Add photos" on Android: the picked photos join what is shared and waiting; nothing is removed. */
    fun add(picked: List<String>, shared: Set<String>, queued: List<String>): Change {
        val seen = HashSet<String>(); val queue = ArrayList<String>()
        for (id in queued + picked) if (id !in shared && seen.add(id)) queue += id
        return Change(queue, emptyList())
    }

    /** The queue's photos still to upload, in order, and those to drop because they are shared already. */
    fun pending(queued: List<String>, shared: Set<String>): Pending = Pending(queued.filter { it !in shared }, queued.filter { it in shared })
}

/**
 * Chosen photos picked on this phone and not shared yet, in the order picked, per account and Family (iOS ChosenQueue).
 * Kept on the phone, so a stopped app still uploads them; signing out removes the account's queues. The [Store] is
 * the app's preferences.
 */
class FamilyChosenQueue(private val store: Store) {
    interface Store {
        fun read(name: String): String?
        /** Null removes the entry. */
        fun write(name: String, value: String?)
        fun names(): Collection<String>
    }

    companion object {
        const val PREFIX = "familyChosen."
        private fun account(scope: String) = PREFIX + MessageDigest.getInstance("SHA-256").digest(scope.toByteArray()).take(16).joinToString("") { "%02x".format(it) } + "."
        /** The entry of one account (server and person) and Family. */
        fun name(account: String, family: String): String = account(account) + family.lowercase(Locale.ROOT)
    }

    // Asset ids are content URIs, which hold no line break.
    fun read(account: String, family: String): List<String> = store.read(name(account, family))?.split('\n')?.filter { it.isNotEmpty() }.orEmpty()

    fun write(ids: List<String>, account: String, family: String) =
        store.write(name(account, family), ids.takeIf { it.isNotEmpty() }?.joinToString("\n"))

    fun remove(ids: Collection<String>, account: String, family: String) {
        if (ids.isEmpty()) return
        val gone = ids.toSet()
        write(read(account, family).filter { it !in gone }, account, family)
    }

    /** Signing out or deleting the account: none of its queues stays. */
    fun forget(account: String) {
        val prefix = account(account)
        store.names().filter { it.startsWith(prefix) }.forEach { store.write(it, null) }
    }
}

/**
 * The id this phone gives its photo library when it shares photos with a Family (contracts/family-everyday.md, Shared
 * photos): each phone reads, compares and removes only the photos of its own library, so a person's two phones never
 * remove each other's. iOS keeps a random id in the Keychain, which a reinstall keeps. Android keeps nothing across a
 * reinstall, so the id is derived from `Settings.Secure.ANDROID_ID`, which is the same for this app's signing key, user
 * and device until a factory reset: a reinstall of the same build finds its own photos again instead of sharing them a
 * second time, and another phone has another id. The device id is hashed with a fixed label (SHA-256), so the server
 * never sees it and it cannot be matched with any other use of it; the id names a library, not a person.
 */
object FamilyPhotoLibraryId {
    private const val LABEL = "ai.impo.family-photo-library"

    /** A UUID (version 8, RFC 9562) from the device id; null when the phone gives none. */
    fun of(deviceId: String?): String? {
        val device = deviceId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val bytes = MessageDigest.getInstance("SHA-256").digest("$LABEL|$device".toByteArray()).copyOf(16)
        bytes[6] = ((bytes[6].toInt() and 0x0f) or 0x80).toByte()
        bytes[8] = ((bytes[8].toInt() and 0x3f) or 0x80).toByte()
        val hex = bytes.joinToString("") { "%02x".format(it) }
        return "${hex.substring(0, 8)}-${hex.substring(8, 12)}-${hex.substring(12, 16)}-${hex.substring(16, 20)}-${hex.substring(20)}"
    }
}

/** Which photos of the library are shared and how each is sent (contracts/family-everyday.md, Shared photos, In the iOS app). */
object FamilyLibraryRules {
    /** Rows per `POST /family/library`, as iOS sends them (the server takes up to 50). */
    const val BATCH = 20
    /** Asset ids per `POST /family/library/remove`. */
    const val REMOVALS = 200
    /** A thumbnail's longer side, and its largest size. */
    const val PIXELS = ImageUploadRules.PREVIEW_PIXELS
    const val BYTES = ImageUploadRules.PREVIEW_BYTES
    /** JPEG qualities tried in turn until the thumbnail fits [BYTES] (iOS 0.8 down by 0.15). */
    val QUALITIES = ImageUploadRules.PREVIEW_QUALITIES

    /**
     * Screenshots are not shared. Android marks none, so the folder or the file name says so, as the photo index reads
     * them (the SDK's MediaStoreRules.isScreenshot): a `Screenshots` folder, or a name starting with "Screenshot".
     */
    fun isScreenshot(relativePath: String?, displayName: String?): Boolean {
        val folders = relativePath.orEmpty().lowercase(Locale.ROOT).split('/').map { it.trim() }
        return folders.any { it == "screenshots" || it == "screenshot" } || displayName.orEmpty().trim().lowercase(Locale.ROOT).startsWith("screenshot")
    }

    /** The upright thumbnail size: the photo scaled to at most [PIXELS] on its longer side, never larger than it is. */
    fun thumbnailSize(width: Int, height: Int): Pair<Int, Int> = ImageUploadRules.fitted(width, height, PIXELS)

    /** The largest power-of-two step that still decodes at least [PIXELS] on the longer side, so a large photo is never read whole. */
    fun sampleSize(width: Int, height: Int): Int = ImageUploadRules.sampleSize(width, height, PIXELS)

    /**
     * A photo's coordinates from its EXIF GPS tags (`"39/1,59/1,3123/100"` with `N`/`S`, `E`/`W`), in full precision
     * (Android's ExifInterface gives them only as floats). Both or neither; null when a tag is missing or out of range.
     */
    fun exifCoordinates(latitude: String?, latitudeRef: String?, longitude: String?, longitudeRef: String?): Pair<Double, Double>? {
        fun degrees(value: String?, ref: String?, negative: String, limit: Double): Double? {
            val parts = value?.split(',')?.map { part ->
                val (top, bottom) = part.trim().split('/').let { if (it.size == 2) it[0] to it[1] else return null }
                val divisor = bottom.trim().toDoubleOrNull()?.takeIf { it != 0.0 } ?: return null
                (top.trim().toDoubleOrNull() ?: return null) / divisor
            }?.takeIf { it.size == 3 } ?: return null
            val sign = when (ref?.trim()?.uppercase(Locale.ROOT)) { negative -> -1.0; null, "" -> return null; else -> 1.0 }
            val result = sign * (parts[0] + parts[1] / 60 + parts[2] / 3600)
            return result.takeIf { it.isFinite() && kotlin.math.abs(it) <= limit }
        }
        val north = degrees(latitude, latitudeRef, "S", 90.0) ?: return null
        val east = degrees(longitude, longitudeRef, "W", 180.0) ?: return null
        return north to east
    }

    /** Places are named once per cell of about 100 m. */
    fun placeCell(latitude: Double, longitude: Double): String = String.format(Locale.ROOT, "%.3f,%.3f", latitude, longitude)
}

/** How far the phone's sharing is (iOS FamilyLibrarySharer.Status). */
sealed interface FamilyLibraryStatus {
    data object Idle : FamilyLibraryStatus
    /** Photos access is off; the person allows it. */
    data object NeedsAccess : FamilyLibraryStatus
    data class Working(val done: Int, val total: Int) : FamilyLibraryStatus
    data object WaitingForWiFi : FamilyLibraryStatus
    data class Shared(val count: Int) : FamilyLibraryStatus
    data object Failed : FamilyLibraryStatus
}

/** The words around sharing one's own photos (iOS FamilyPhotoText, with "phone" for "iPhone"). */
object FamilyPhotoSharingText {
    const val INTRO_CHOSEN = "Only the photos you pick. Nothing else is shared, and new photos aren't added."

    fun intro(family: String) =
        "Everyone in $family can see the photos you share, and ask the group's agent about them: where a trip went, what the kids did this week."

    /** What leaves the phone and who sees it, stated before anything is uploaded (contracts/family-everyday.md, Shared photos). */
    fun upload(family: String, chosen: Boolean): String = if (chosen)
        "Impo uploads a small copy of each photo you pick (up to 640 pixels), with when and where it was taken. The copies are stored on Impo's servers, and everyone in $family and the group's agent can see them. The original photos stay on this phone. The photos you pick upload right away. Remove a photo or stop sharing at any time, and its copy is deleted."
    else
        "Impo uploads a small copy of each photo (up to 640 pixels), with when and where it was taken. The copies are stored on Impo's servers, and everyone in $family and the group's agent can see them. The original photos stay on this phone. Photos upload over Wi-Fi while Impo is open. Stop sharing at any time, and the copies are deleted."

    fun access(chosen: Boolean) = if (chosen) "Next, Android asks which photos Impo may read: allow all of them, or at least the ones you pick. Then you pick the photos."
        else "Next, Android asks which photos Impo may read: the ones you select, or all of them."

    /** "12 photos shared" beside chosen photos; null until the first pass knows. */
    fun chosenLine(status: FamilyLibraryStatus): String? = (status as? FamilyLibraryStatus.Shared)?.count?.let { if (it == 1) "1 photo shared" else "$it photos shared" }

    fun automaticAction(range: FamilyPhotoSharing): String = when (range) {
        FamilyPhotoSharing.Year -> "Share the last year"
        FamilyPhotoSharing.All -> "Share all photos"
        else -> "Share the last 3 months"
    }

    /** What a range does after chosen photos: many more photos, and every new one. */
    fun automaticWarning(range: FamilyPhotoSharing, family: String): String {
        val back = when (range) { FamilyPhotoSharing.Year -> "from the last year"; FamilyPhotoSharing.All -> "of every photo Impo may read"; else -> "from the last 3 months" }
        val older = if (range == FamilyPhotoSharing.All) "" else " Chosen photos taken before that are removed."
        return "Impo shares a small copy $back with $family, then every new photo you take.$older"
    }

    fun rangeDetail(range: FamilyPhotoSharing): String = when (range) {
        FamilyPhotoSharing.Year -> "Photos from the last year, then every new photo. A larger upload."
        FamilyPhotoSharing.All -> "Every photo Impo may read, then every new photo. A large library takes a long time to upload."
        FamilyPhotoSharing.Chosen, FamilyPhotoSharing.Off -> "Only the photos you pick."
        FamilyPhotoSharing.Recent -> "Photos from the last 3 months, then every new photo."
    }

    /** The line under the title while sharing; chosen photos say their count beside the choice instead. */
    fun statusLine(status: FamilyLibraryStatus, limited: Boolean, chosen: Boolean): String? {
        val only = if (limited && !chosen) " Only the photos you let Impo see are shared." else ""
        return when (status) {
            FamilyLibraryStatus.Idle, FamilyLibraryStatus.NeedsAccess -> null
            is FamilyLibraryStatus.Working -> "Sharing photos… ${status.done} of ${status.total}$only"
            FamilyLibraryStatus.WaitingForWiFi -> "Waiting for Wi-Fi to share your photos."
            is FamilyLibraryStatus.Shared -> if (chosen) null else (if (status.count == 1) "1 photo shared." else "${status.count} photos shared.") + only
            FamilyLibraryStatus.Failed -> "Couldn't share some photos. Impo tries again next time you open it."
        }
    }

    /** Chosen photos outside the photos Impo may read now: they wait until the person allows them. */
    fun unreadable(count: Int) = if (count == 1) "Impo can't read 1 photo you chose yet." else "Impo can't read $count photos you chose yet."

    /**
     * Android's picker shows videos, screenshots and cloud photos too, and cannot leave out what Impo may not read: the
     * picked items that are not shared are counted. Null when every one is.
     */
    fun skipped(picked: Int, kept: Int): String? {
        if (kept >= picked) return null
        val left = picked - kept
        return (if (left == 1) "1 of the items you picked isn't shared" else "$left of the items you picked aren't shared") +
            ": only photos on this phone that Impo may read are shared, not videos, screenshots or photos in the cloud only."
    }

    fun stopMessage(family: String) = "The copies of your photos are deleted from $family. The photos stay on this phone."

    /**
     * A build that cannot read the photo library (Google Play allows a chat app only the Photo Picker; the photo
     * library needs Android 10): where sharing happens instead, or what the person shares from another phone.
     */
    fun elsewhere(range: FamilyPhotoSharing, apk: Boolean): String {
        val where = "Impo on iPhone or Impo for Android from impo.ai"
        return when (range) {
            FamilyPhotoSharing.Off -> if (apk) "Sharing your photos needs Android 10 or later, or Impo on iPhone: it uploads a small copy of each photo with when and where it was taken. The photos everyone shares show here."
                else "Sharing your photos is in $where: it uploads a small copy of each photo with when and where it was taken. The photos everyone shares show here."
            FamilyPhotoSharing.Chosen -> "You share a small copy of the photos you chose, and no others, from $where. Choose photos or stop sharing there."
            else -> "You share " + when (range) { FamilyPhotoSharing.Recent -> "your photos from the last 3 months"; FamilyPhotoSharing.Year -> "your photos from the last year"; else -> "all your photos" } +
                ", then every new photo, from $where. Change how far back or stop sharing there."
        }
    }
}

// Routes (contracts/family-everyday.md, Shared photos). Every one names the Family: the client is pinned to it (`Impo-Owner`).

@Serializable private data class MineAsset(val assetId: String)
@Serializable private data class MineResponse(val range: String, val from: String? = null, val assets: List<MineAsset> = emptyList())

private fun answered(value: JsonElement, field: String): JsonPrimitive =
    ((value as? JsonObject)?.get(field) as? JsonPrimitive) ?: throw ProtocolException("Malformed application response")
private fun count(value: JsonElement, field: String): Int = answered(value, field).content.toIntOrNull() ?: throw ProtocolException("Malformed application response")

/** Sets the person's photo sharing (`PUT /family/library/sharing`); off deletes what they shared. Answers the choice now in force. */
suspend fun ImpoClient.setFamilyPhotoSharing(range: FamilyPhotoSharing): FamilyPhotoSharing {
    val answer = familyPlacesRequest("PUT", listOf("library", "sharing"), buildJsonObject { put("range", range.raw) })
    return FamilyPhotoSharing.parse(answered(answer, "range").contentOrNull) ?: throw ProtocolException("Malformed application response")
}

/** What this person shared from this phone's [library] (`GET /family/library/mine`). */
suspend fun ImpoClient.myFamilyLibrary(library: String): FamilyLibraryMine {
    val answer = try { ProtocolJson.decodeFromJsonElement<MineResponse>(familyPlacesRequest("GET", listOf("library", "mine"), query = mapOf("library" to library))) }
        catch (error: kotlinx.serialization.SerializationException) { throw ProtocolException("Malformed application response") }
        catch (error: IllegalArgumentException) { throw ProtocolException("Malformed application response") }
    val range = FamilyPhotoSharing.parse(answer.range) ?: throw ProtocolException("Malformed application response")
    return FamilyLibraryMine(range, FamilyDates.parse(answer.from), answer.assets.map { it.assetId }.toSet())
}

/**
 * Adds up to 50 photos from this phone's [library] (`POST /family/library`), each after its thumbnail upload
 * (`uploadAttachment(..., purpose = "familyPhoto")`); answers how many were new. 409 `photos_not_shared` while off.
 */
suspend fun ImpoClient.addFamilyLibraryPhotos(photos: List<FamilyLibraryUpload>, library: String): Int {
    require(photos.size in 1..50)
    return count(familyPlacesRequest("POST", listOf("library"), buildJsonObject { put("library", library); put("photos", JsonArray(photos.map { it.json })) }), "stored")
}

/** Removes up to 200 of this library's shared photos by asset id (`POST /family/library/remove`); answers how many went. */
suspend fun ImpoClient.removeFamilyLibraryPhotos(assetIds: List<String>, library: String): Int {
    require(assetIds.size in 1..FamilyLibraryRules.REMOVALS)
    return count(familyPlacesRequest("POST", listOf("library", "remove"), buildJsonObject {
        put("library", library); put("assetIds", JsonArray(assetIds.map(::JsonPrimitive)))
    }), "removed")
}

/**
 * Removes one of the person's own shared photos by its id, from any of their phones (`DELETE /family/library/{id}`):
 * Remove on the photo. 409 `photos_not_chosen` unless they share chosen photos (a range would share it again).
 */
suspend fun ImpoClient.removeFamilyLibraryPhoto(id: String) {
    count(familyPlacesRequest("DELETE", listOf("library", id)), "removed")
}
