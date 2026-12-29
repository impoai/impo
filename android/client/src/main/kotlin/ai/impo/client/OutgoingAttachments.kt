package ai.impo.client

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable

@Serializable data class OutgoingAttachment(
    val id: String,
    val name: String,
    val mediaType: String,
    val sizeBytes: Int,
    val video: AttachmentVideo? = null,
) {
    init { require(id.isNotBlank() && sizeBytes in 1..VideoSendRules.maxUploadBytes(mediaType) && (video == null || VideoSendRules.isVideo(mediaType))) }
    val file: DeliveredFile get() = DeliveredFile("upload_$id", name, mediaType, sizeBytes.toLong(), video = video)
}

@Serializable data class OutgoingAttachments(
    val origin: String,
    val ownerId: String?,
    val files: List<OutgoingAttachment>,
) {
    init { require(files.size in 1..8 && files.map { it.id }.toSet().size == files.size) }
}

class MissingOutgoingAttachment : java.io.IOException()

fun interface OutgoingAttachmentUploader {
    suspend fun upload(batch: OutgoingAttachments): List<DeliveredFile>
}

internal suspend fun OutboxEntry.prepareUploads(uploader: OutgoingAttachmentUploader): OutboxEntry {
    val batch = uploads ?: return this
    if (uploadsReady) return this
    val uploaded = uploader.upload(batch)
    if (uploaded.map { it.fileId } != batch.files.map { it.file.fileId }) {
        throw ProtocolException("Attachment acknowledgments do not match the saved send")
    }
    val ready = uploaded.associateBy { it.fileId }
    return copy(uploadsReady = true, groupFiles = groupFiles.map { ready[it.fileId] ?: it })
}

internal fun OutboxEntry.uploadFailed(scope: String, error: Exception): OutboxEntry {
    if (error is CancellationException) throw error
    val missing = error is MissingOutgoingAttachment
    val delivery = outgoing(scope).delivery
    return copy(queued = false, delivery = delivery.event("attemptFailed", attempt = delivery.attempt,
        code = if (missing) "local_upload_missing" else (error as? ApiException)?.code ?: "attachment_upload_failed",
        retryable = !missing && !definitiveSendRefusal(error)))
}

internal val OutboxEntry.waitingForUploads: Boolean
    get() = uploads != null && !hasAdmission && taskReceipt == null &&
        (waiting || delivery?.phase == "sending")

internal fun OutgoingDelivery.beginPersistedAttempt(): OutgoingDelivery {
    val ready = if (phase == "sending") event("restored") else this
    return ready.event("attemptStarted", attempt = ready.attempt + 1)
}
