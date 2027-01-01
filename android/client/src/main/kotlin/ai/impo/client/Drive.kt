package ai.impo.client

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.put
import java.util.Locale

/** The sync resource of the open space's drive (contracts/group-drive.md, Sync). */
const val DRIVE_RESOURCE = "drive"

/** The `system` value of the Chat files folder; clients show its localized name, never its stored one. */
const val DRIVE_CHAT_FILES = "chatFiles"

/** One version of a drive file (contracts/group-drive.md, Item). [author] is null when Impo made it. */
@Serializable data class DriveVersion(
    val id: String,
    val number: Int,
    val baseVersionId: String? = null,
    /** An undo: these bytes are that version's. */
    val restoredFromVersionId: String? = null,
    val fileId: String,
    val name: String,
    val mediaType: String,
    val sizeBytes: Long,
    val sha256: String = "",
    val preview: ImagePreview? = null,
    val author: MessageAuthor? = null,
    val impo: Boolean = false,
    /** The member who asked Impo ("Impo for <name>"). */
    val requestedBy: MessageAuthor? = null,
    val createdAt: String,
    val merged: DriveMerge? = null,
) {
    /** The version as a chat file card shows it: same `fileId`, so one download cache entry serves both. */
    val deliveredFile: DeliveredFile get() = DeliveredFile(fileId, name, mediaType, sizeBytes, preview)
}

@Serializable data class DriveMerge(val fromVersionId: String, val keptBoth: Int)

const val DRIVE_FILE_UNAVAILABLE = "drive_file_unavailable"

@Serializable data class DriveFileReference(val itemId: String, val versionId: String? = null, val name: String? = null, val change: String? = null) {
    internal fun request() = buildJsonObject {
        put("itemId", itemId)
        versionId?.let { put("versionId", it) }
    }

    internal fun part() = buildJsonObject {
        put("type", "data-impo-drive-file")
        put("data", ProtocolJson.encodeToJsonElement(serializer(), this@DriveFileReference))
    }

    companion object {
        internal fun fromPart(value: JsonElement): DriveFileReference? {
            val part = value as? kotlinx.serialization.json.JsonObject ?: return null
            if ((part["type"] as? JsonPrimitive)?.content != "data-impo-drive-file") return null
            return runCatching { ProtocolJson.decodeFromJsonElement<DriveFileReference>(part.getValue("data")) }
                .getOrNull()?.takeIf { runCatching { java.util.UUID.fromString(it.itemId) }.isSuccess }
        }
    }
}

/** A folder or a file of a drive. Files carry their [currentVersion]; folders their [childCount]. */
@Serializable data class DriveItem(
    val id: String,
    val parentId: String? = null,
    val kind: String,
    val name: String,
    val system: String? = null,
    val source: String = "drive",
    val sourceMessageId: String? = null,
    /** Null: Impo with no asking member. */
    val createdBy: MessageAuthor? = null,
    val createdAt: String,
    val updatedAt: String,
    val canHide: Boolean = false,
    val fileId: String? = null,
    val currentVersion: DriveVersion? = null,
    val versionCount: Int? = null,
    val childCount: Int? = null,
) {
    val isFolder: Boolean get() = kind == "folder"
    val isChatFiles: Boolean get() = system == DRIVE_CHAT_FILES
}

@Serializable data class DriveUsage(val bytes: Long)

/** One page of `GET /drive/items`; the first page carries [usage]. */
@Serializable data class DriveListing(val items: List<DriveItem> = emptyList(), val nextCursor: String? = null, val usage: DriveUsage? = null)

@Serializable data class DriveSkill(val item: DriveItem, val command: String, val description: String)

@Serializable data class DriveSkills(val folder: DriveItem, val skills: List<DriveSkill>)

/** One folder on the way from the top level to an item, or a folder the drive page has opened. */
@Serializable data class DriveFolderStep(val id: String, val name: String, val system: String? = null) {
    val isChatFiles: Boolean get() = system == DRIVE_CHAT_FILES
}

/** `GET /drive/items/{id}`: the item, its folders from the top level down, and every version newest first. */
@Serializable data class DriveItemDetail(val item: DriveItem, val path: List<DriveFolderStep> = emptyList(), val versions: List<DriveVersion> = emptyList())

@Serializable data class DriveVersionReceipt(val item: DriveItem, val version: DriveVersion, val text: String? = null)

@Serializable internal data class DriveItemResponse(val item: DriveItem)

@Serializable internal data class DriveHidden(val hidden: Boolean = false)

/** The filters of `GET /drive/items` this client sends. */
data class DriveListQuery(
    val parentId: String? = null,
    val kind: String? = null,
    val author: String? = null,
    val fileId: String? = null,
    val cursor: String? = null,
    val limit: Int? = null,
) {
    val parameters: Map<String, String> get() = listOf("parentId" to parentId, "kind" to kind, "author" to author, "fileId" to fileId,
        "cursor" to cursor, "limit" to limit?.toString()).mapNotNull { (key, value) -> value?.let { key to it } }.toMap()
}

/** The chips of the drive page: everything, photos, other files, or one person's items. */
sealed interface DriveFilter {
    val key: String

    data object All : DriveFilter { override val key = "all" }
    data object Photos : DriveFilter { override val key = "photo" }
    data object Files : DriveFilter { override val key = "file" }
    data class Person(val id: String, val name: String) : DriveFilter { override val key get() = "author:$id" }
}

/** A folder ([parentId], null at the top level) seen through a [filter]; its [key] names its kept first page. */
data class DriveLocation(val parentId: String? = null, val filter: DriveFilter = DriveFilter.All) {
    val query: DriveListQuery get() = when (filter) {
        DriveFilter.All -> DriveListQuery(parentId = parentId)
        DriveFilter.Photos -> DriveListQuery(parentId = parentId, kind = "photo")
        DriveFilter.Files -> DriveListQuery(parentId = parentId, kind = "file")
        is DriveFilter.Person -> DriveListQuery(parentId = parentId, author = filter.id)
    }

    val key: String get() = (parentId ?: "top") + "|" + filter.key
}

/** Someone the By person chip offers. */
data class DrivePerson(val id: String, val name: String)

/** How the drive page shows a file it opens (iOS DriveDocumentKind). */
enum class DriveDocumentKind { Image, Pdf, Markdown, Text, Html, Other }

/** The drive page's rules (iOS DriveRules, contracts/group-drive.md). */
object DriveRules {
    /** The per-file limit in batch 1. */
    const val MAXIMUM_BYTES = VideoSendRules.MAX_FILE_BYTES.toInt()

    /** How many first pages one space keeps on this device; the oldest goes first. */
    const val KEPT_PAGES = 24

    private val imageExtensions = setOf("jpg", "jpeg", "png", "gif", "webp", "heic", "heif", "avif", "bmp", "tif", "tiff", "svg")
    private val textExtensions = setOf("txt", "text", "log", "csv", "tsv", "json", "xml", "yaml", "yml", "toml", "ini", "kt", "kts", "java", "swift", "js",
        "mjs", "ts", "tsx", "jsx", "py", "rb", "go", "rs", "c", "h", "cpp", "hpp", "cs", "sh", "sql", "css", "srt", "vtt")
    private val textTypes = setOf("application/json", "application/xml", "application/x-yaml", "application/yaml", "application/javascript",
        "application/x-sh", "application/sql", "application/toml")

    /** The attachments rule for an image (contracts/attachments.md, Composer display), on the media type or the name. */
    fun isImage(mediaType: String, name: String): Boolean {
        val type = baseType(mediaType)
        return type.startsWith("image/") || ((type.isEmpty() || type == "application/octet-stream") && extension(name) in imageExtensions)
    }

    fun documentKind(file: DeliveredFile): DriveDocumentKind {
        if (isImage(file.mediaType, file.name)) return DriveDocumentKind.Image
        val type = baseType(file.mediaType)
        val extension = extension(file.name)
        val unknown = type.isEmpty() || type == "application/octet-stream"
        return when {
            type == "text/markdown" || extension == "md" || extension == "markdown" -> DriveDocumentKind.Markdown
            type == "application/pdf" || (unknown && extension == "pdf") -> DriveDocumentKind.Pdf
            type == "text/html" || type == "application/xhtml+xml" || (unknown && (extension == "html" || extension == "htm")) -> DriveDocumentKind.Html
            type.startsWith("text/") || type in textTypes || type.endsWith("+json") || type.endsWith("+xml") || (unknown && extension in textExtensions) -> DriveDocumentKind.Text
            else -> DriveDocumentKind.Other
        }
    }

    /** Hide shows only where the server allows it, never for Chat files, and for a folder only while it is empty. */
    fun showsHide(item: DriveItem): Boolean = item.canHide && !item.isChatFiles && (!item.isFolder || (item.childCount ?: 0) == 0)

    /** Rename and Move: every item but Chat files. */
    fun changesPlace(item: DriveItem): Boolean = !item.isChatFiles

    fun isPhoto(item: DriveItem): Boolean = !item.isFolder && item.currentVersion?.let { isImage(it.mediaType, it.name) } == true

    /** The photos of a list, once each, in list order: the image viewer swipes through them. */
    fun photos(items: List<DriveItem>): List<DeliveredFile> =
        items.filter(::isPhoto).mapNotNull { it.currentVersion?.deliveredFile }.distinctBy { it.fileId }

    /** A later page adds only items the list does not hold yet. */
    fun merged(items: List<DriveItem>, page: List<DriveItem>): List<DriveItem> {
        val known = items.mapTo(HashSet()) { it.id }
        return items + page.filter { it.id !in known }
    }

    /** Undo [version]: a new version from its base, on the current version. Version 1 has no base and no undo. */
    fun undo(version: DriveVersion, current: DriveVersion?): DriveUndo? {
        val from = version.baseVersionId ?: return null
        return DriveUndo(current?.id ?: return null, from)
    }

    /** The trimmed name, or null when the server would refuse it: 1–200 characters, no control characters, `/` or `\`. */
    fun validName(name: String): String? {
        val trimmed = name.trim()
        if (trimmed.isEmpty() || trimmed.length > 200 || '/' in trimmed || '\\' in trimmed || trimmed.any { it.isISOControl() }) return null
        return trimmed
    }

    /** The By person choices: active members first, then the authors of the list, once each, never without a name. */
    fun people(members: List<FamilyPerson>, items: List<DriveItem>): List<DrivePerson> {
        val listed = members.map { DrivePerson(it.userId, it.name) } +
            items.mapNotNull { item -> item.createdBy?.userId?.let { DrivePerson(it, item.createdBy.name) } }
        val seen = HashSet<String>()
        return listed.filter { it.name.isNotBlank() && seen.add(it.id) }
    }

    fun isConflict(error: Throwable): Boolean = error is ApiException && error.statusCode == 409 && error.code == "drive_version_conflict"

    /** The server's words for a refusal the person can act on, else [fallback]. */
    fun failure(error: Throwable, fallback: String): String {
        val api = error as? ApiException ?: return fallback
        val message = api.serverMessage?.takeIf { it.isNotBlank() } ?: return fallback
        return if (api.code in explainedCodes) message else fallback
    }

    private val explainedCodes = setOf("author_only", "drive_system_folder", "drive_invalid_move", "drive_folder_not_empty", "not_found", "attachment_too_large")

    /** The item [id] as the newest kept page shows it, or null when no kept page holds it. */
    fun kept(pages: Map<String, DriveListing>, id: String): DriveItem? =
        pages.values.reversed().firstNotNullOfOrNull { page -> page.items.firstOrNull { it.id.equals(id, ignoreCase = true) } }

    /**
     * The file a link opens: the current version when [versionId] is null or current, else that version from [versions].
     * Null for a folder, or when the version is not among [versions] (a kept row knows only its current version).
     */
    fun linkFile(item: DriveItem, versions: List<DriveVersion>, versionId: String?): DeliveredFile? {
        if (item.isFolder) return null
        val current = item.currentVersion
        if (versionId == null || versionId.equals(current?.id, ignoreCase = true)) return current?.deliveredFile
        return versions.firstOrNull { it.id.equals(versionId, ignoreCase = true) }?.deliveredFile
    }

    /** [kept] with [listing] as the page of [key], newest last, at most [KEPT_PAGES]. */
    fun keep(kept: Map<String, DriveListing>, key: String, listing: DriveListing): Map<String, DriveListing> {
        val next = LinkedHashMap(kept)
        next.remove(key)
        next[key] = listing
        while (next.size > KEPT_PAGES) next.remove(next.keys.first())
        return next
    }

    private fun baseType(mediaType: String) = mediaType.substringBefore(';').trim().lowercase(Locale.ROOT)
    private fun extension(name: String) = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
}

/**
 * `[Story.md](ai.impo://files/<itemId>)` or `[Story.md, version 3](ai.impo://files/<itemId>?v=<versionId>)` in a reply
 * (contracts/reply-parts.md, File links): an item of the drive of the space the conversation is in. A tap opens the
 * file, or the drive page at a folder; an app without this renders the label.
 */
data class DriveLink(val itemId: String, val versionId: String? = null) {
    companion object {
        private val uuid = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
        private val markdownLink = Regex("""\[((?:[^\[\]\\]|\\.)*)]\(\s*<?(ai\.impo://files/[^\s)>]*)>?\s*\)""", RegexOption.IGNORE_CASE)
        private val escaped = Regex("""\\(.)""")

        /** The link at [address], or null when it is not a well-formed file link. A malformed `v` opens the current version. */
        fun parse(address: String): DriveLink? {
            val uri = runCatching { java.net.URI(address.trim().removePrefix("<").removeSuffix(">")) }.getOrNull() ?: return null
            if (!uri.scheme.equals("ai.impo", ignoreCase = true) || !uri.host.equals("files", ignoreCase = true)) return null
            val id = (uri.rawPath ?: "").split('/').filter { it.isNotEmpty() }.singleOrNull()?.takeIf(uuid::matches) ?: return null
            val version = uri.rawQuery?.split('&')?.firstOrNull { it.substringBefore('=') == "v" }?.substringAfter('=', "")?.takeIf(uuid::matches)
            return DriveLink(id.lowercase(Locale.ROOT), version?.lowercase(Locale.ROOT))
        }

        /** The file links of a reply's Markdown with their labels, in reply order, once each. */
        fun all(markdown: String): List<Pair<String, DriveLink>> {
            val seen = HashSet<DriveLink>()
            return markdownLink.findAll(markdown).mapNotNull { match ->
                val link = parse(match.groupValues[2])?.takeIf(seen::add) ?: return@mapNotNull null
                escaped.replace(match.groupValues[1], "$1").trim() to link
            }.toList()
        }
    }
}

/** The upload purpose of a file added on the drive page; such an upload never enters a chat message. */
const val DRIVE_UPLOAD_PURPOSE = "drive"

/** A file read from the device for the drive page, at most [DriveRules.MAXIMUM_BYTES]. */
class DriveUploadFile(val name: String, val mediaType: String, val bytes: ByteArray, val source: java.io.File? = null)

/**
 * The open space's drive as one page holds it (iOS AppModel.driveSource): its client, whether it is still the open
 * space and login, and where first pages are kept. A read answered after the space changed throws, so it never shows.
 */
class DriveSource(val scope: String, val client: ImpoClient, val current: () -> Boolean, private val kept: (String, DriveListing) -> Unit) {
    suspend fun fetch(query: DriveListQuery): DriveListing = client.driveItems(query).also { if (!current()) throw AccountChangedException() }

    fun keep(key: String, listing: DriveListing) = kept(key, listing)
}

/** The body of an undo (contracts/group-drive.md, Create, version, rename, move). */
data class DriveUndo(val baseVersionId: String, val fromVersionId: String)

/** What the drive page shows of one folder and filter: kept rows at once, then the server's answer. */
data class DrivePage(
    val location: DriveLocation = DriveLocation(),
    val items: List<DriveItem> = emptyList(),
    val nextCursor: String? = null,
    val answered: Boolean = false,
    val failed: Boolean = false,
    val loadingMore: Boolean = false,
)

/**
 * The drive page's list (iOS DriveModel): [show] draws the kept first page of a location at once; [refresh] reads it
 * and keeps the answer; [loadMore] pages on. An answer for a location the page has left is dropped. Main thread only.
 */
class DriveModel {
    private val mutable = MutableStateFlow(DrivePage())
    val page: StateFlow<DrivePage> = mutable
    private var generation = 0

    fun show(location: DriveLocation, kept: DriveListing?) {
        generation++
        mutable.value = DrivePage(location, kept?.items.orEmpty(), kept?.nextCursor)
    }

    suspend fun refresh(fetch: suspend (DriveListQuery) -> DriveListing, keep: (String, DriveListing) -> Unit) {
        val location = mutable.value.location
        val asked = generation
        try {
            val listing = fetch(location.query)
            if (asked != generation) return
            mutable.update { it.copy(items = listing.items, nextCursor = listing.nextCursor, answered = true, failed = false) }
            keep(location.key, listing)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { if (asked == generation) mutable.update { it.copy(failed = true) } }
    }

    suspend fun loadMore(fetch: suspend (DriveListQuery) -> DriveListing) {
        val shown = mutable.value
        val cursor = shown.nextCursor
        if (!shown.answered || cursor == null || shown.loadingMore) return
        val asked = generation
        mutable.update { it.copy(loadingMore = true) }
        try {
            val listing = fetch(shown.location.query.copy(cursor = cursor))
            if (asked == generation) mutable.update { it.copy(items = DriveRules.merged(it.items, listing.items), nextCursor = listing.nextCursor) }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { }
        finally { if (asked == generation) mutable.update { it.copy(loadingMore = false) } }
    }
}

private inline fun <reified T> decodeDrive(value: JsonElement): T = try { ProtocolJson.decodeFromJsonElement<T>(value) }
    catch (error: kotlinx.serialization.SerializationException) { throw ProtocolException("Malformed application response") }
    catch (error: IllegalArgumentException) { throw ProtocolException("Malformed application response") }

/** One page of a folder or a filtered search (contracts/group-drive.md, Routes); the client's owner names the space. */
suspend fun ImpoClient.driveItems(query: DriveListQuery): DriveListing =
    decodeDrive(driveRequest("GET", emptyList(), query = query.parameters))

suspend fun ImpoClient.driveItem(id: String): DriveItemDetail = decodeDrive(driveRequest("GET", listOf(id)))

suspend fun ImpoClient.createDriveFolder(id: String, name: String, parentId: String?): DriveItem =
    decodeDrive<DriveItemResponse>(driveRequest("POST", emptyList(), buildJsonObject {
        put("id", id); put("kind", "folder"); put("name", name); parentId?.let { put("parentId", it) }
    }, created = true)).item

suspend fun ImpoClient.createDriveFile(id: String, attachmentId: String, parentId: String?): DriveItem =
    decodeDrive<DriveItemResponse>(driveRequest("POST", emptyList(), buildJsonObject {
        put("id", id); put("kind", "file"); put("attachmentId", attachmentId); parentId?.let { put("parentId", it) }
    }, created = true)).item

suspend fun ImpoClient.createDriveDocument(id: String, name: String, text: String, parentId: String?): DriveItem =
    decodeDrive<DriveItemResponse>(driveRequest("POST", emptyList(), buildJsonObject {
        put("id", id)
        put("kind", "file")
        put("name", name)
        put("text", text)
        parentId?.let { put("parentId", it) }
    }, created = true)).item

suspend fun ImpoClient.saveDriveText(itemId: String, id: String, baseVersionId: String, baseSha256: String, text: String): DriveVersionReceipt =
    decodeDrive(driveRequest("POST", listOf(itemId, "versions"), buildJsonObject {
        put("id", id)
        put("baseVersionId", baseVersionId)
        put("baseSha256", baseSha256)
        put("text", text)
    }, created = true))

suspend fun ImpoClient.replaceDriveText(itemId: String, id: String, baseVersionId: String, text: String): DriveVersionReceipt =
    decodeDrive(driveRequest("POST", listOf(itemId, "versions"), buildJsonObject {
        put("id", id)
        put("baseVersionId", baseVersionId)
        put("replace", true)
        put("text", text)
    }, created = true))

suspend fun ImpoClient.addDriveVersion(itemId: String, id: String, baseVersionId: String, attachmentId: String): DriveVersionReceipt =
    decodeDrive(driveRequest("POST", listOf(itemId, "versions"), buildJsonObject {
        put("id", id); put("baseVersionId", baseVersionId); put("attachmentId", attachmentId)
    }, created = true))

suspend fun ImpoClient.restoreDriveVersion(itemId: String, id: String, undo: DriveUndo): DriveVersionReceipt =
    decodeDrive(driveRequest("POST", listOf(itemId, "versions"), buildJsonObject {
        put("id", id); put("baseVersionId", undo.baseVersionId); put("fromVersionId", undo.fromVersionId)
    }, created = true))

suspend fun ImpoClient.renameDriveItem(id: String, name: String): DriveItem =
    decodeDrive<DriveItemResponse>(driveRequest("PATCH", listOf(id), buildJsonObject { put("name", name) })).item

/** Moves an item into [parentId], or to the top level when it is null. */
suspend fun ImpoClient.moveDriveItem(id: String, parentId: String?): DriveItem =
    decodeDrive<DriveItemResponse>(driveRequest("PATCH", listOf(id), buildJsonObject { put("parentId", parentId?.let(::JsonPrimitive) ?: JsonNull) })).item

suspend fun ImpoClient.hideDriveItem(id: String) {
    if (!decodeDrive<DriveHidden>(driveRequest("DELETE", listOf(id))).hidden) throw ProtocolException("Unknown hide acknowledgment")
}
