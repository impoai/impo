package ai.impo.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.IntentCompat
import ai.impo.client.ImageUploadRules
import ai.impo.client.attachmentMediaType
import android.webkit.MimeTypeMap
import java.io.ByteArrayOutputStream

/** What another app shared into Impo (contracts/share-to-impo.md): text plus up to eight files, copied while the read grant lasts. */
class SharedInput(val text: String, val files: List<SharedFile>, val problem: String?, val space: String? = null, val asking: Boolean = false) {
    val usable: Boolean get() = text.isNotEmpty() || files.isNotEmpty()
    fun withSpace(space: String) = SharedInput(text, files, problem, space)
    fun asked() = SharedInput(text, files, problem, space, asking = true)
}
class SharedFile(val name: String, val type: String, val bytes: ByteArray)

private const val maxBytes = 10 * 1024 * 1024

/** Reads an ACTION_SEND / ACTION_SEND_MULTIPLE intent; null for any other intent. Call off the main thread. */
fun readSharedInput(context: Context, intent: Intent): SharedInput? {
    if (intent.action != Intent.ACTION_SEND && intent.action != Intent.ACTION_SEND_MULTIPLE) return null
    val uris = if (intent.action == Intent.ACTION_SEND_MULTIPLE) IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
        else listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
    // A file share often repeats its name or a link in EXTRA_TEXT; only a text-only share becomes the message.
    val text = if (uris.isEmpty()) intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.trim().orEmpty() else ""
    var problem: String? = if (uris.size > 8) "Impo sends up to eight files at a time. The first eight were sent." else null
    val files = uris.take(8).mapNotNull { uri ->
        try { readSharedFile(context, uri, intent.type?.takeIf { uris.size == 1 }) }
        catch (error: IllegalArgumentException) { problem = error.message; null }
        catch (error: Exception) { problem = "Couldn't open a shared file. Download it to your device and share it again."; null }
    }
    if (text.isEmpty() && files.isEmpty()) return SharedInput("", emptyList(), problem ?: "There was nothing Impo could send in that share.")
    return SharedInput(text.take(32_768), files, problem)
}

private fun readSharedFile(context: Context, uri: Uri, intentType: String?): SharedFile {
    val resolver = context.contentResolver
    var name = "Shared file"
    var size: Long? = null
    resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) {
            if (!cursor.isNull(0)) name = cursor.getString(0)
            if (!cursor.isNull(1)) size = cursor.getLong(1)
        }
    }
    val declared = (resolver.getType(uri) ?: intentType)?.lowercase()?.takeUnless { it.endsWith("/*") }
    if (declared != null && declared.startsWith("image/"))
        ImageEncoder.photoCopy(resolver, uri)?.let { return SharedFile(ImageUploadRules.jpegName(name), "image/jpeg", it.bytes) }
    if ((size ?: 0L) > maxBytes) throw IllegalArgumentException("Impo accepts files up to 10 MB.")
    val type = attachmentMediaType(declared ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase()))
    val bytes = resolver.openInputStream(uri)?.use { stream ->
        val output = ByteArrayOutputStream()
        val chunk = ByteArray(8192)
        while (output.size() <= maxBytes) { val count = stream.read(chunk); if (count < 0) break; output.write(chunk, 0, count) }
        output.toByteArray()
    } ?: throw IllegalStateException("unreadable")
    require(bytes.isNotEmpty() && bytes.size <= maxBytes) { "Impo accepts files up to 10 MB." }
    return SharedFile(name, type, bytes)
}
