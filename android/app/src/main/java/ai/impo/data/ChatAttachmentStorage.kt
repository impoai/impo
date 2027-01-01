package ai.impo.data

import ai.impo.client.AttachmentVideo
import ai.impo.client.EncodedImage
import ai.impo.client.MissingOutgoingAttachment
import ai.impo.client.OutgoingAttachment
import ai.impo.client.OutgoingAttachments
import ai.impo.nativebridge.atomicWrite
import ai.impo.nativebridge.sha256
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class FileDraft(val id: String, val name: String, val type: String, val bytes: ByteArray, val failed: Boolean = false,
    val prepared: PreparedSource? = null) {
    val attachment get() = OutgoingAttachment(id, name, type, prepared?.sizeBytes ?: bytes.size, prepared?.video)
}

internal data class PreparedSource(val file: File, val sizeBytes: Int, val video: AttachmentVideo? = null, val poster: EncodedImage? = null)

internal fun Account.attachmentOrigin() = SpaceListKey.accountTag(baseUrl, id)

internal fun composerPreviewId(id: String): String = UUID.nameUUIDFromBytes("impo-composer-preview:$id".toByteArray()).toString()

internal class ChatAttachmentStorage(private val root: File) {
    private fun account(origin: String) = File(root, sha256(origin.toByteArray()))
    private fun space(origin: String, ownerId: String?) = File(account(origin), ownerId?.let { sha256(it.toByteArray()) } ?: "personal")
    private fun file(batch: OutgoingAttachments, id: String) = File(space(batch.origin, batch.ownerId), sha256(id.toByteArray()))

    suspend fun stage(batch: OutgoingAttachments, drafts: List<FileDraft>) = withContext(Dispatchers.IO) {
        require(batch.files == drafts.map { it.attachment })
        try {
            for (draft in drafts) {
                val target = file(batch, draft.id)
                draft.prepared?.let { copy(it.file, target, it.sizeBytes) } ?: atomicWrite(target, draft.bytes)
            }
        } catch (error: Exception) {
            for (staged in batch.files.map { file(batch, it.id) }) {
                staged.delete()
                File(staged.path + ".tmp").delete()
            }
            throw error
        }
    }

    suspend fun read(batch: OutgoingAttachments, attachment: OutgoingAttachment): ByteArray = withContext(Dispatchers.IO) {
        val source = file(batch, attachment.id)
        if (source.length() != attachment.sizeBytes.toLong()) throw MissingOutgoingAttachment()
        try { source.readBytes() } catch (_: java.io.FileNotFoundException) { throw MissingOutgoingAttachment() }
    }

    suspend fun staged(batch: OutgoingAttachments, attachment: OutgoingAttachment): File = withContext(Dispatchers.IO) {
        val source = file(batch, attachment.id)
        if (!source.isFile || source.length() != attachment.sizeBytes.toLong()) throw MissingOutgoingAttachment()
        source
    }

    private fun copy(source: File, target: File, sizeBytes: Int) {
        val folder = target.parentFile ?: throw java.io.IOException("Cannot prepare the staging directory")
        if (!folder.isDirectory && !folder.mkdirs()) throw java.io.IOException("Cannot prepare the staging directory")
        val part = File(folder, "${target.name}.part")
        try {
            source.copyTo(part, overwrite = true)
            if (part.length() != sizeBytes.toLong()) throw MissingOutgoingAttachment()
            if (!part.renameTo(target)) throw java.io.IOException("Cannot stage the file")
        } finally { part.delete() }
    }

    suspend fun release(batch: OutgoingAttachments) = withContext(Dispatchers.IO) {
        batch.files.forEach { file(batch, it.id).delete() }
    }

    fun clearAccount(origin: String) = account(origin).deleteRecursively()
    fun clearSpace(origin: String, ownerId: String) = space(origin, ownerId).deleteRecursively()
}
