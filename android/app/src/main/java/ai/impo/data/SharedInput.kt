package ai.impo.data

import ai.impo.appString
import ai.impo.R
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.IntentCompat
import ai.impo.client.ImageUploadRules
import ai.impo.client.attachmentMediaType
import android.webkit.MimeTypeMap
import ai.impo.client.VideoSendRules
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException

/** What another app shared into Impo (contracts/share-to-impo.md): text plus up to eight files, copied while the read grant lasts. */
class SharedInput(val text: String, val files: List<SharedFile>, val problem: String?, val space: String? = null, val asking: Boolean = false,
    val toAgent: Boolean = false, internal val inboxId: String? = null) {
    val usable: Boolean get() = text.isNotEmpty() || files.isNotEmpty()
    fun withSpace(space: String) = SharedInput(text, files, problem, space, toAgent = toAgent, inboxId = inboxId)
    fun asked() = SharedInput(text, files, problem, space, asking = true, toAgent = toAgent, inboxId = inboxId)
}
class SharedFile(val name: String, val type: String, val bytes: ByteArray, val originalName: String = name, internal val source: File? = null)

private const val maxBytes = 10 * 1024 * 1024

/** Reads an ACTION_SEND / ACTION_SEND_MULTIPLE intent; null for any other intent. Call off the main thread. */
fun readSharedInput(context: Context, intent: Intent, readingVideo: () -> Unit = {}): SharedInput? {
    if (intent.action != Intent.ACTION_SEND && intent.action != Intent.ACTION_SEND_MULTIPLE) return null
    val uris = if (intent.action == Intent.ACTION_SEND_MULTIPLE) IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
        else listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
    val offeredText = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString().orEmpty()
    var problem: String? = if (uris.size > 8) appString(R.string.shared_input_impo_sends_up_to_eight) else null
    val copied = mutableListOf<File>()
    val files = uris.take(8).mapNotNull { uri ->
        try { readSharedFile(context, uri, intent.type?.takeIf { uris.size == 1 }, readingVideo).also { file -> file.source?.let(copied::add) } }
        catch (cancelled: CancellationException) { copied.forEach(File::delete); throw cancelled }
        catch (error: IllegalArgumentException) { problem = error.message; null }
        catch (error: Exception) { problem = appString(R.string.shared_input_couldnt_open_a_shared_file); null }
    }
    val text = sharedCaption(offeredText, uris.map(Uri::toString), files.flatMap { listOf(it.name, it.originalName) })
    if (text.isEmpty() && files.isEmpty()) return SharedInput("", emptyList(), problem ?: appString(R.string.shared_input_there_was_nothing_impo_could))
    if (text.length > ai.impo.ui.DRAFT_TEXT_LIMIT) return SharedInput("", files, appString(R.string.composer_text_too_large))
    return SharedInput(text, files, problem)
}

internal fun sharedCaption(text: String, streamUris: List<String>, fileNames: List<String>): String =
    text.trim().takeUnless { it in streamUris || it in fileNames }.orEmpty()

private fun readSharedFile(context: Context, uri: Uri, intentType: String?, readingVideo: () -> Unit): SharedFile {
    val resolver = context.contentResolver
    var name = appString(R.string.shared_input_shared_file)
    var size: Long? = null
    resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) {
            if (!cursor.isNull(0)) name = cursor.getString(0)
            if (!cursor.isNull(1)) size = cursor.getLong(1)
        }
    }
    val declared = (resolver.getType(uri) ?: intentType)?.lowercase()?.takeUnless { it.endsWith("/*") }
    if (declared != null && declared.startsWith("image/"))
        ImageEncoder.photoCopy(resolver, uri)?.let { return SharedFile(ImageUploadRules.jpegName(name), "image/jpeg", it.bytes, originalName = name) }
    val type = attachmentMediaType(declared ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase()))
    if (VideoSendRules.isVideo(type)) return SharedFile(name, type, ByteArray(0), source = copyVideo(context, uri, readingVideo))
    if ((size ?: 0L) > maxBytes) throw IllegalArgumentException(appString(R.string.shared_input_impo_accepts_files_up_to))
    val bytes = resolver.openInputStream(uri)?.use { stream ->
        val output = ByteArrayOutputStream()
        val chunk = ByteArray(8192)
        while (output.size() <= maxBytes) { val count = stream.read(chunk); if (count < 0) break; output.write(chunk, 0, count) }
        output.toByteArray()
    } ?: throw IllegalStateException("unreadable")
    require(bytes.isNotEmpty() && bytes.size <= maxBytes) { appString(R.string.shared_input_impo_accepts_files_up_to) }
    return SharedFile(name, type, bytes)
}

private fun copyVideo(context: Context, uri: Uri, reading: () -> Unit): File {
    val copy = File(VideoPreparer.folder(context).apply { mkdirs() }, "incoming-${UUID.randomUUID()}")
    var complete = false
    try {
        val input = context.contentResolver.openInputStream(uri) ?: throw IllegalStateException("unreadable")
        input.use { stream -> copy.outputStream().use { output ->
            val chunk = ByteArray(256 * 1024)
            while (true) { reading(); val count = stream.read(chunk); if (count < 0) break; output.write(chunk, 0, count) }
        } }
        if (copy.length() <= 0) throw IllegalStateException("unreadable")
        complete = true
        return copy
    } finally { if (!complete) copy.delete() }
}

internal fun moveFile(source: File, target: File) {
    target.parentFile?.mkdirs()
    if (source.renameTo(target)) return
    try { source.copyTo(target, overwrite = true) } catch (error: Exception) { target.delete(); throw error }
    source.delete()
}
