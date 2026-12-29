package ai.impo.client

import kotlinx.serialization.Serializable
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.URI
import java.security.MessageDigest
import java.util.zip.GZIPInputStream

/**
 * The sticker catalog (contracts/stickers.md): the built-in packs, each sticker a file under [base]. Published at
 * [ADDRESS]; the server accepts only its ids.
 */
@Serializable data class StickerCatalog(
    val version: Int,
    val base: String,
    /** The credit the art's license asks for, shown at the end of the sticker panel. */
    val credit: String,
    val source: String? = null,
    val packs: List<Pack>,
) {
    @Serializable data class Sticker(
        val id: String,
        /** What a client without the file, an older client, the alert and the agent show. */
        val emoji: String,
        val name: String,
        /** `tgs`: a gzipped Lottie JSON animation. A client shows the emoji for a format it does not know. */
        val format: String,
        val file: String,
        /** The file's SHA-256 in lower-case hex: a kept file never differs from it. */
        val sha256: String,
        val bytes: Int,
    )

    @Serializable data class Pack(val id: String, val title: String, val stickers: List<Sticker>)

    /** Every sticker by id; the first wins when two packs share one. */
    fun index(): Map<String, Sticker> {
        val index = LinkedHashMap<String, Sticker>()
        for (pack in packs) for (sticker in pack.stickers) index.putIfAbsent(sticker.id, sticker)
        return index
    }

    /** Where a sticker's file is; null for a file outside https. */
    fun url(sticker: Sticker): String? = runCatching {
        val address = URI(base).resolve(sticker.file)
        address.takeIf { it.scheme == "https" && !it.host.isNullOrEmpty() }?.toString()
    }.getOrNull()

    companion object {
        const val ADDRESS = "https://impo.ai/stickers/v1/catalog.json"
        fun parse(json: String): StickerCatalog = ProtocolJson.decodeFromString(serializer(), json)
    }
}

/**
 * A sticker the agent made for this person or Group (contracts/stickers.md, Made stickers). Its file is read through
 * the API with the reader's own access, never from the public catalog.
 */
@Serializable data class MadeSticker(
    val id: String,
    val emoji: String,
    val title: String,
    val sha256: String,
    val bytes: Int,
    val createdAt: String = "",
) {
    /** The same sticker as the panel and the player list catalog stickers. */
    val sticker: StickerCatalog.Sticker get() = StickerCatalog.Sticker(id, emoji, title, "tgs", id, sha256, bytes)
}

@Serializable data class SavedSticker(
    val id: String,
    val emoji: String,
    val title: String,
    val sha256: String? = null,
    val bytes: Int? = null,
    val addedAt: String = "",
)

@Serializable data class SavedStickerList(val stickers: List<SavedSticker> = emptyList(), val limit: Int = 300) {
    fun encode(): String = ProtocolJson.encodeToString(serializer(), this)

    companion object {
        fun parse(json: String): SavedStickerList = ProtocolJson.decodeFromString(serializer(), json)
    }
}

/** Rules the sticker panel and the player share (contracts/stickers.md; iOS StickerRules). */
object StickerRules {
    /** How many stickers Recent keeps. */
    const val RECENT_LIMIT = 20
    /** The largest made-sticker file the server sends. */
    const val MADE_FILE_LIMIT = 65_536
    /** The largest Lottie JSON a `tgs` file may unpack to. */
    const val LOTTIE_LIMIT = 8 * 1024 * 1024
    private const val LINK_PREFIX = "ai.impo://sticker/"
    private val madeId = Regex("made/[0-9a-f]{24}")

    /** Recent after sending [id]: it moves to the front, and the list keeps [RECENT_LIMIT]. */
    fun recent(list: List<String>, sending: String): List<String> = (listOf(sending) + list.filter { it != sending }).take(RECENT_LIMIT)

    /** Recent as the panel shows it: only ids it can find. */
    fun shownRecent(list: List<String>, index: Map<String, StickerCatalog.Sticker>): List<StickerCatalog.Sticker> = list.mapNotNull { index[it] }

    /** The file's SHA-256 in lower-case hex. */
    fun sha256(data: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }

    /** The file is this sticker's: its SHA-256 is the catalog's. */
    fun matches(data: ByteArray, sticker: StickerCatalog.Sticker): Boolean = sha256(data) == sticker.sha256.lowercase()

    class FileException(message: String) : Exception(message)

    /** The Lottie JSON inside a `tgs` file: gzip (RFC 1952) holding raw DEFLATE, checked against its CRC and size. */
    fun lottieJson(tgs: ByteArray): ByteArray {
        if (tgs.size < 18 || tgs[0] != 0x1f.toByte() || tgs[1] != 0x8b.toByte() || tgs[2] != 8.toByte()) throw FileException("not gzip")
        val output = ByteArrayOutputStream()
        try {
            GZIPInputStream(ByteArrayInputStream(tgs)).use { input ->
                val buffer = ByteArray(16_384)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    output.write(buffer, 0, read)
                    if (output.size() > LOTTIE_LIMIT) throw FileException("too large")
                }
            }
        } catch (error: FileException) { throw error } catch (_: Exception) { throw FileException("damaged") }
        if (output.size() == 0) throw FileException("damaged")
        return output.toByteArray()
    }

    /** A made sticker's id: `made/` and 24 lower-case hex digits. */
    fun isMade(id: String): Boolean = madeId.matches(id)

    /** The sticker id in a reply's sticker link (contracts/reply-parts.md, Sticker links): `ai.impo://sticker/<id>`. */
    fun linkedSticker(address: String): String? =
        address.takeIf { it.startsWith(LINK_PREFIX) }?.removePrefix(LINK_PREFIX)?.takeIf(::isMade)
}

/** One section of the sticker panel's grid: Recent, Made, or a catalog pack. */
data class StickerShelf(val id: String, val title: String, val stickers: List<StickerCatalog.Sticker>)

/**
 * The sticker panel's sections and where each one starts in its grid (contracts/stickers.md, The sticker panel).
 * The grid lists, in order, each shelf's title then its stickers, then the credit; a tab scrolls the grid to its
 * shelf's title, and the shelf of the first visible item is the selected tab.
 */
class StickerShelves(val shelves: List<StickerShelf>) {
    private val starts: IntArray = IntArray(shelves.size).also { starts ->
        var next = 0
        shelves.forEachIndexed { index, shelf -> starts[index] = next; next += 1 + shelf.stickers.size }
    }

    /** How many grid items the shelves take, the credit not counted. */
    val itemCount: Int get() = if (shelves.isEmpty()) 0 else starts.last() + 1 + shelves.last().stickers.size

    /** The grid index of [shelf]'s title, the target of its tab; null for a shelf the panel does not have. */
    fun titleIndex(shelf: String): Int? = shelves.indexOfFirst { it.id == shelf }.takeIf { it >= 0 }?.let { starts[it] }

    /** The shelf the grid item at [index] belongs to; the credit belongs to the last shelf. */
    fun shelfAt(index: Int): String? {
        if (shelves.isEmpty()) return null
        var found = 0
        for (position in starts.indices) if (starts[position] <= index) found = position else break
        return shelves[found].id
    }

    companion object {
        const val RECENT = "recent"
        const val MADE = "made"

        fun of(catalog: StickerCatalog, recent: List<String>, saved: List<StickerCatalog.Sticker>, recentTitle: String = "Recent", savedTitle: String = "My stickers"): StickerShelves {
            val lookup = catalog.index() + saved.associateBy { it.id }.filterKeys { it !in catalog.index() }
            val recentStickers = StickerRules.shownRecent(recent, lookup)
            val shelves = buildList {
                if (recentStickers.isNotEmpty()) add(StickerShelf(RECENT, recentTitle, recentStickers))
                add(StickerShelf(MADE, savedTitle, saved))
                catalog.packs.forEach { add(StickerShelf(it.id, it.title, it.stickers)) }
            }
            return StickerShelves(shelves)
        }

        fun choosing(catalog: StickerCatalog, saved: List<StickerCatalog.Sticker>, savedTitle: String = "My stickers"): StickerShelves = StickerShelves(buildList {
            if (saved.isNotEmpty()) add(StickerShelf(MADE, savedTitle, saved))
            catalog.packs.forEach { add(StickerShelf(it.id, it.title, it.stickers)) }
        })
    }
}

/** A made-sticker link found in a reply line: the link's label and the sticker's id. */
data class StickerLink(val label: String, val id: String)

private val stickerLinkPattern = Regex("""!?\[([^\[\]\n]+)]\(ai\.impo://sticker/(made/[0-9a-f]{24})\)""")
internal const val STICKER_MARKER = "](ai.impo://sticker/"

/**
 * The made-sticker links in one reply line (contracts/reply-parts.md, Sticker links; iOS ReplyLayout.stickers), or
 * null when it has none. [text] is the line with each link replaced by its label when anything else meaningful is on
 * it (a sentence), and null when the line is only the stickers (alone, a bullet, emphasis, image syntax).
 */
fun stickerLinks(line: String): Pair<String?, List<StickerLink>>? {
    if (!line.contains(STICKER_MARKER)) return null
    val matches = stickerLinkPattern.findAll(line).toList()
    if (matches.isEmpty()) return null
    val links = matches.map { StickerLink(it.groupValues[1], it.groupValues[2]) }
    val text = stickerLinkPattern.replace(line) { it.groupValues[1] }
    var rest = text
    for (link in links) rest = rest.replace(link.label, "")
    val meaningful = rest.codePoints().anyMatch { !isQuietCodePoint(it) }
    return (if (meaningful) text else null) to links
}

internal fun isQuietCodePoint(codePoint: Int): Boolean = Character.isWhitespace(codePoint) || codePoint == 0xFE0F || codePoint == 0x200D ||
    when (Character.getType(codePoint).toByte()) {
        Character.CONNECTOR_PUNCTUATION, Character.DASH_PUNCTUATION, Character.START_PUNCTUATION, Character.END_PUNCTUATION,
        Character.INITIAL_QUOTE_PUNCTUATION, Character.FINAL_QUOTE_PUNCTUATION, Character.OTHER_PUNCTUATION,
        Character.MATH_SYMBOL, Character.CURRENCY_SYMBOL, Character.MODIFIER_SYMBOL, Character.OTHER_SYMBOL,
        Character.SPACE_SEPARATOR, Character.NON_SPACING_MARK, Character.ENCLOSING_MARK, Character.SURROGATE -> true
        else -> false
    }
