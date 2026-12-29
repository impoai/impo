package ai.impo.client

import kotlinx.serialization.Serializable

@Serializable data class UploadedAttachment(val id: String, val name: String, val mediaType: String, val sizeBytes: Long, val status: String, val preview: ImagePreview? = null,
    val video: AttachmentVideo? = null) {
    val deliveredFile: DeliveredFile get() = DeliveredFile("upload_$id", name, mediaType, sizeBytes, preview, video)
}
@Serializable data class AttachmentManifest(val id: String, val name: String, val mediaType: String, val sizeBytes: Long, val sha256: String, val purpose: String? = null)
@Serializable data class AttachmentUploadTicket(val status: String, val url: String? = null, val headers: Map<String, String> = emptyMap())
/** The preview an image's `complete` names: a finished `purpose: "preview"` upload and its pixel size. */
@Serializable data class PreviewReference(val id: String, val width: Int, val height: Int)

/** Any file type is accepted (contracts/attachments.md); a missing or malformed type is sent as application/octet-stream. */
fun attachmentMediaType(declared: String?): String =
    declared?.lowercase()?.takeIf { Regex("""[\w!#$&^.+-]+/[\w!#$&^.+-]+""").matches(it) } ?: "application/octet-stream"
