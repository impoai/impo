package ai.impo.client

import java.io.File
import java.io.IOException
import java.util.UUID

/** A JPEG the client encoded and its pixel size. */
class EncodedImage(val bytes: ByteArray, val width: Int, val height: Int)

/** How the client prepares an image before it uploads it (contracts/attachments.md, Images). */
object ImageUploadRules {
    /** A photo's send copy: its longer side at most this, never enlarged. */
    const val SEND_PIXELS = 2048
    /** The send copy's JPEG quality. */
    const val SEND_QUALITY = 80
    /** The send copy's largest size: the attachment limit. */
    const val SEND_BYTES = 10 * 1024 * 1024
    /** A preview's longer side at most, and its largest size. */
    const val PREVIEW_PIXELS = ImagePreview.MAX_PIXELS
    const val PREVIEW_BYTES = 1_048_576
    /** JPEG qualities tried in turn until a preview fits [PREVIEW_BYTES] (0.8 down by 0.15). */
    val PREVIEW_QUALITIES = listOf(80, 65, 50, 35)

    /** The upright size scaled so the longer side is at most [limit], never larger than it is. */
    fun fitted(width: Int, height: Int, limit: Int): Pair<Int, Int> {
        val scale = minOf(1.0, limit.toDouble() / maxOf(1, width, height))
        return maxOf(1, kotlin.math.floor(width * scale).toInt()) to maxOf(1, kotlin.math.floor(height * scale).toInt())
    }

    /** The largest power-of-two step that still decodes at least [limit] on the longer side, so a large photo is never read whole. */
    fun sampleSize(width: Int, height: Int, limit: Int): Int {
        var sample = 1
        while (maxOf(width, height) / (sample * 2) >= limit) sample *= 2
        return sample
    }

    /** The first encoding at most [maxBytes] long, trying [qualities] in turn; null when none fits or an encoding fails. */
    fun firstFitting(qualities: List<Int>, maxBytes: Int, encode: (Int) -> ByteArray?): ByteArray? {
        for (quality in qualities) {
            val bytes = encode(quality) ?: return null
            if (bytes.isNotEmpty() && bytes.size <= maxBytes) return bytes
        }
        return null
    }

    /** A send copy's name: the photo's name with a `.jpg` extension. */
    fun jpegName(name: String): String = "${name.substringBeforeLast('.', name).trim().ifEmpty { "Photo" }}.jpg"

    /** How many leading bytes [mayBeAnimated] needs. */
    const val HEAD_BYTES = 16

    /** Whether a file starting with [head] is in a format that can animate (GIF, WebP or PNG), so its bytes must be read to decide. */
    fun mayBeAnimated(head: ByteArray): Boolean = isGif(head) || isWebp(head) || isPng(head)

    /**
     * Whether [bytes] hold an animation, which uploads unchanged instead of as a send copy: a GIF with more than one frame,
     * a WebP whose `VP8X` header sets the animation flag, or a PNG with an `acTL` chunk before its image data (APNG).
     * Truncated or malformed data is not an animation.
     */
    fun isAnimated(bytes: ByteArray): Boolean = when {
        isGif(bytes) -> gifFrames(bytes) > 1
        isWebp(bytes) -> bytes.size > 20 && text(bytes, 12, 4) == "VP8X" && (bytes[20].toInt() and 0x02) != 0
        isPng(bytes) -> apng(bytes)
        else -> false
    }

    /** Whether a file too large to read whole, starting with [start], may be animated: every GIF, and a WebP or PNG that says so. */
    fun mayBeAnimatedWhenLarge(start: ByteArray): Boolean = isGif(start) || isAnimated(start)

    private fun text(bytes: ByteArray, at: Int, length: Int): String? =
        if (at < 0 || at + length > bytes.size) null else String(bytes, at, length, Charsets.ISO_8859_1)
    private fun isGif(bytes: ByteArray) = text(bytes, 0, 6).let { it == "GIF87a" || it == "GIF89a" }
    private fun isWebp(bytes: ByteArray) = text(bytes, 0, 4) == "RIFF" && text(bytes, 8, 4) == "WEBP"
    private val pngSignature = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
    private fun isPng(bytes: ByteArray) = bytes.size >= 8 && bytes.copyOfRange(0, 8).contentEquals(pngSignature)
    private fun byte(bytes: ByteArray, at: Int) = bytes[at].toInt() and 0xFF
    private fun colorTable(packed: Int) = if (packed and 0x80 != 0) 3 * (1 shl ((packed and 0x07) + 1)) else 0

    private fun gifFrames(bytes: ByteArray): Int {
        if (bytes.size < 13) return 0
        var at = 13 + colorTable(byte(bytes, 10))
        var frames = 0
        fun skipSubBlocks(): Boolean {
            while (at < bytes.size) {
                val length = byte(bytes, at)
                at += 1 + length
                if (length == 0) return true
            }
            return false
        }
        while (at < bytes.size) {
            when (byte(bytes, at)) {
                0x2C -> {
                    frames++
                    if (frames > 1 || at + 10 > bytes.size) return frames
                    at += 10 + colorTable(byte(bytes, at + 9)) + 1
                    if (!skipSubBlocks()) return frames
                }
                0x21 -> { at += 2; if (!skipSubBlocks()) return frames }
                else -> return frames
            }
        }
        return frames
    }

    private fun apng(bytes: ByteArray): Boolean {
        var at = 8
        while (at + 8 <= bytes.size) {
            val length = ((byte(bytes, at) shl 24) or (byte(bytes, at + 1) shl 16) or (byte(bytes, at + 2) shl 8) or byte(bytes, at + 3)).toLong() and 0xFFFFFFFFL
            when (text(bytes, at + 4, 4)) {
                "acTL" -> return true
                "IDAT", "IEND" -> return false
            }
            if (length > bytes.size - at - 12L) return false
            at += 12 + length.toInt()
        }
        return false
    }
}

private val cachedFileId = Regex("[A-Za-z0-9_-]{1,256}")

/** Where [ImpoClient.downloadFile] keeps [file] inside [directory]: a folder named by the file ID holding the file under its local name. */
fun deliveredCacheFile(directory: File, file: DeliveredFile): File {
    require(cachedFileId.matches(file.fileId)) { "Invalid file identifier" }
    return File(File(directory, file.fileId), file.localName)
}

/**
 * Puts bytes this device already holds, such as an upload it just finished, where a download of [file] would put them,
 * so showing the file needs no download. A file with a known size must have exactly that many bytes.
 */
fun storeDeliveredFile(directory: File, file: DeliveredFile, bytes: ByteArray): File {
    require(bytes.isNotEmpty() && (file.sizeBytes == DeliveredFile.UNKNOWN_SIZE || file.sizeBytes == bytes.size.toLong())) { "Cached bytes do not match the file" }
    val destination = deliveredCacheFile(directory, file)
    if (destination.isFile && destination.length() == bytes.size.toLong()) return destination
    val folder = destination.parentFile ?: throw IOException("Cannot prepare the file directory")
    if (!folder.isDirectory && !folder.mkdirs()) throw IOException("Cannot prepare the file directory")
    val staged = File(folder, ".${UUID.randomUUID()}.part")
    try {
        staged.writeBytes(bytes)
        if (destination.exists() && !destination.delete()) throw IOException("Cannot replace a cached file")
        if (!staged.renameTo(destination)) throw IOException("Cannot store the file")
        return destination
    } finally { staged.delete() }
}
