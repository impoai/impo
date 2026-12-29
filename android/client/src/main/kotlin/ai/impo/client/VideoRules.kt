package ai.impo.client

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.util.Locale
import java.util.UUID

/** A video's duration and upright pixel size (contracts/attachments.md, Videos), on `complete` and on every file part. */
@Serializable data class AttachmentVideo(val durationMs: Long, val width: Int, val height: Int) {
    companion object {
        const val MAX_DURATION_MS = 86_400_000L
        const val MAX_PIXELS = 16_384

        /** A description inside the contract's ranges, or null. */
        fun of(durationMs: Long, width: Int, height: Int): AttachmentVideo? =
            if (durationMs in 1..MAX_DURATION_MS && width in 1..MAX_PIXELS && height in 1..MAX_PIXELS) AttachmentVideo(durationMs, width, height) else null

        /** A part's `video` value, or null when it is missing or malformed, so the part stays a file card. */
        fun from(value: JsonElement?): AttachmentVideo? {
            val data = value as? JsonObject ?: return null
            fun whole(key: String) = (data[key] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull
            val duration = whole("durationMs") ?: return null
            val width = whole("width")?.takeIf { it in 1..MAX_PIXELS } ?: return null
            val height = whole("height")?.takeIf { it in 1..MAX_PIXELS } ?: return null
            return of(duration, width.toInt(), height.toInt())
        }
    }
}

/** A signed link that plays a video without the Impo authorization header (`GET /files/upload_{id}/stream`). */
@Serializable data class VideoStreamLink(val url: String, val expiresAt: String) {
    /** Whether the link still has more than [marginSeconds] to live at [nowMs]. */
    fun isFresh(nowMs: Long = System.currentTimeMillis(), marginSeconds: Long = 60): Boolean {
        val expiry = runCatching { java.time.Instant.parse(expiresAt).toEpochMilli() }.getOrNull() ?: return false
        return url.startsWith("https://") && expiry - marginSeconds * 1000 > nowMs
    }
}

/** How a phone prepares a video before upload and how a video message is labelled (contracts/attachments.md, Videos). */
object VideoSendRules {
    const val MAX_LONG_SIDE = 1280
    const val MAX_FRAME_RATE = 30
    const val MAX_VIDEO_BITRATE = 2_000_000
    const val MINIMUM_VIDEO_BITRATE = 250_000
    const val AUDIO_BITRATE = 128_000
    const val AUDIO_CHANNELS = 2
    const val AUDIO_SAMPLE_RATE = 44_100
    const val MEDIA_TYPE = "video/mp4"
    /** The upload limit of a video after compression, that size included. No length limits a video. */
    const val MAX_FILE_BYTES = 200L * 1024 * 1024
    const val MAX_OTHER_FILE_BYTES = 10L * 1024 * 1024

    /** The size a message about the limit shows, in MB (MiB) rounded up to a tenth, so a video over 200 MB never reads as 200 MB. */
    fun megabytes(bytes: Long): Double = kotlin.math.ceil(maxOf(0L, bytes) / 1_048_576.0 * 10) / 10

    /** The size a send copy would reach when [written] bytes hold [fraction] of the video; never less than [written]. */
    fun expectedBytes(written: Long, fraction: Float): Long =
        if (fraction > 0f && fraction < 1f) maxOf(written, (written / fraction.toDouble()).toLong()) else written

    /** Whether a media type, without parameters and ignoring case, is a video. */
    fun isVideo(mediaType: String): Boolean = mediaType.substringBefore(';').trim().lowercase(Locale.ROOT).startsWith("video/")

    /** The upload limit for a media type: 200 MiB for a video, 10 MiB for anything else. */
    fun maxUploadBytes(mediaType: String): Long = if (isVideo(mediaType)) MAX_FILE_BYTES else MAX_OTHER_FILE_BYTES

    /** The size a track shows at: a quarter turn swaps its sides. */
    fun upright(width: Int, height: Int, rotationDegrees: Int): Pair<Int, Int> =
        if (Math.floorMod(rotationDegrees, 180) == 90) height to width else width to height

    /** The send copy's frame size: the long side at most 1280 px, never enlarged, the shape kept, each side even and at least 2. */
    fun target(width: Int, height: Int): Pair<Int, Int> {
        val long = maxOf(1, width, height)
        fun side(value: Int): Int {
            val scaled = if (long > MAX_LONG_SIDE) (value.toLong() * MAX_LONG_SIDE / long).toInt() else value
            return maxOf(2, scaled - scaled % 2)
        }
        return side(width) to side(height)
    }

    /** 2 Mbps, or the source's own rate when that is lower (at least 250 kbps); an unknown rate gets 2 Mbps. */
    fun videoBitrate(source: Long?): Int {
        if (source == null || source <= 0) return MAX_VIDEO_BITRATE
        return source.coerceIn(MINIMUM_VIDEO_BITRATE.toLong(), MAX_VIDEO_BITRATE.toLong()).toInt()
    }

    /** The source's frame rate, rounded, at most 30; an unknown rate gets 30. */
    fun frameRate(source: Float?): Int {
        if (source == null || !source.isFinite() || source <= 0f) return MAX_FRAME_RATE
        return Math.round(source).coerceIn(1, MAX_FRAME_RATE)
    }

    /** `m:ss`, or `h:mm:ss` from an hour, rounded to the nearest second and at least one second for any video. */
    fun durationLabel(milliseconds: Long): String {
        val seconds = if (milliseconds <= 0) 0 else maxOf(1, (milliseconds + 500) / 1000)
        val hours = seconds / 3600; val minutes = seconds / 60 % 60; val rest = seconds % 60
        fun two(value: Long) = if (value < 10) "0$value" else "$value"
        return if (hours > 0) "$hours:${two(minutes)}:${two(rest)}" else "${seconds / 60}:${two(rest)}"
    }

    /** The send copy's name, `Video-<8 hex>.mp4`. */
    fun fileName(random: String = UUID.randomUUID().toString()): String = "Video-${random.replace("-", "").take(8)}.mp4"
}

object VideoFiles {
    private val extensions = setOf("mp4", "m4v", "mov", "qt", "webm", "mkv", "avi", "wmv", "flv", "3gp", "3g2", "mpeg", "mpg", "ogv")
    private val sourceExtensions = setOf("ts", "tsx", "mts", "cts")

    fun isVideo(name: String, mediaType: String): Boolean {
        val type = mediaType.substringBefore(';').trim().lowercase(Locale.ROOT)
        val suffix = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        if (type.startsWith("video/")) return suffix !in sourceExtensions
        return (type.isEmpty() || type == "application/octet-stream") && suffix in extensions
    }
}

val DeliveredFile.isVideo: Boolean get() = (video != null && VideoSendRules.isVideo(mediaType)) || VideoFiles.isVideo(name, mediaType)

/** The SHA-256 of [file] as lowercase hex, read in chunks. */
internal fun fileSha256(file: java.io.File): String {
    val digest = java.security.MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            digest.update(buffer, 0, read)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

/** A PUT body that streams [file] and reports the share of its [length] bytes written. */
internal class FileUploadBody(private val file: java.io.File, private val length: Long, private val progress: (Float) -> Unit) : okhttp3.RequestBody() {
    override fun contentType(): okhttp3.MediaType? = null
    override fun contentLength(): Long = length
    override fun isOneShot(): Boolean = true
    override fun writeTo(sink: okio.BufferedSink) {
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            var sent = 0L
            while (sent < length) {
                val read = input.read(buffer, 0, minOf(buffer.size.toLong(), length - sent).toInt())
                if (read < 0) throw java.io.IOException("The file changed while it uploaded")
                sink.write(buffer, 0, read)
                sent += read
                progress(sent.toFloat() / length)
            }
        }
    }
}

/**
 * Puts a file this device already holds, such as a video it just uploaded, where a download of [file] would put it: a
 * hard link when the file system allows one, else a copy. The source keeps its own name and stays where it is.
 */
fun storeDeliveredCopy(directory: java.io.File, file: DeliveredFile, source: java.io.File): java.io.File {
    val length = source.length()
    require(length > 0 && (file.sizeBytes == DeliveredFile.UNKNOWN_SIZE || file.sizeBytes == length)) { "Cached bytes do not match the file" }
    val destination = deliveredCacheFile(directory, file)
    if (destination.isFile && destination.length() == length) return destination
    val folder = destination.parentFile ?: throw java.io.IOException("Cannot prepare the file directory")
    if (!folder.isDirectory && !folder.mkdirs()) throw java.io.IOException("Cannot prepare the file directory")
    val staged = java.io.File(folder, ".${UUID.randomUUID()}.part")
    try {
        val linked = runCatching { java.nio.file.Files.createLink(staged.toPath(), source.toPath()) }.isSuccess
        if (!linked) source.copyTo(staged, overwrite = true)
        if (staged.length() != length) throw java.io.IOException("The file changed while it was kept")
        if (destination.exists() && !destination.delete()) throw java.io.IOException("Cannot replace a cached file")
        if (!staged.renameTo(destination)) throw java.io.IOException("Cannot store the file")
        return destination
    } finally { staged.delete() }
}
