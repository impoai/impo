package ai.impo.ui

import android.content.ContentResolver
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.result.PickVisualMediaRequest
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.core.content.FileProvider
import java.io.File
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ai.impo.client.UploadedAttachment
import ai.impo.client.attachmentMediaType
import android.webkit.MimeTypeMap
import ai.impo.data.AppViewModel
import ai.impo.data.SharedInput
import ai.impo.data.ImageEncoder
import ai.impo.client.ImageUploadRules
import kotlinx.coroutines.*
import java.util.UUID
import ai.impo.client.DeliveredFile
import android.graphics.ImageDecoder
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.zIndex
import java.nio.ByteBuffer
import kotlin.math.ceil
import kotlin.math.roundToInt

private sealed interface ComposerEntry {
    val id: String
    val name: String
    val type: String
    data class Ready(val file: UploadedAttachment) : ComposerEntry {
        override val id get() = file.id
        override val name get() = file.name
        override val type get() = file.mediaType
    }
    data class Uploading(val draft: FileDraft) : ComposerEntry {
        override val id get() = draft.id
        override val name get() = draft.name
        override val type get() = draft.type
    }
}

internal const val ComposerThumbnailSide = 64

internal fun isComposerImage(name: String, type: String) = isDeliveredImage(DeliveredFile("", name, type, 0))

internal fun composerThumbnailSize(width: Int, height: Int, density: Float): Pair<Int, Int> {
    val target = ceil(ComposerThumbnailSide * density.coerceIn(1f, 3f).toDouble())
    val shorter = maxOf(1, minOf(width, height)).toDouble()
    val longer = maxOf(1, width, height).toDouble()
    val factor = minOf(if (shorter > target) target / shorter else 1.0, target * 8 / longer, 1.0)
    return maxOf(1, (width * factor).roundToInt()) to maxOf(1, (height * factor).roundToInt())
}

internal fun <T> composerOrder(items: List<T>, order: List<String>, id: (T) -> String): List<T> {
    val rank = order.withIndex().reversed().associate { it.value to it.index }
    return items.withIndex().sortedWith(compareBy({ rank[id(it.value)] ?: -1 }, { it.index })).map { it.value }
}

private fun decodeComposerThumbnail(bytes: ByteArray, density: Float) =
    ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
        val (width, height) = composerThumbnailSize(info.size.width, info.size.height, density)
        decoder.setTargetSize(width, height)
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
    }

@Composable internal fun AttachmentPicker(vm: AppViewModel, attachments: ComposerAttachments, sessionKey: Any?, enabled: Boolean, isCurrent: () -> Boolean,
    incoming: SharedInput? = null, consumeIncoming: () -> Unit = {},
    content: @Composable (AttachActions) -> Unit) {
    val context = LocalContext.current
    var pickerOwner by rememberSaveable { mutableStateOf<String?>(null) }
    val latestCurrent by rememberUpdatedState(isCurrent)
    val state by vm.state.collectAsStateWithLifecycle()
    val owner = state.account?.contextScope
    val density = LocalDensity.current.density
    fun uploader(owner: String): suspend (FileDraft) -> UploadedAttachment = { draft -> vm.uploadAttachment(draft.id, draft.name, draft.type, draft.bytes, owner) }
    val decode: suspend (FileDraft) -> ImageBitmap? = { draft -> withContext(Dispatchers.Default) { runCatching { decodeComposerThumbnail(draft.bytes, density).asImageBitmap() }.getOrNull() } }
    fun add(draft: FileDraft, owner: String) = attachments.add(draft, uploader(owner), decode.takeIf { isComposerImage(draft.name, draft.type) })
    fun retry(draft: FileDraft) { if (owner != null) attachments.retry(draft.id, uploader(owner)) }
    val sharedDelivery = remember(sessionKey) { PageDelivery() }
    VisibleLaunchedEffect(incoming, owner) {
        if (incoming == null || owner == null || !latestCurrent() || !sharedDelivery.accept(incoming)) return@VisibleLaunchedEffect
        consumeIncoming()
        val room = (ComposerAttachmentLimit - attachments.count).coerceAtLeast(0)
        incoming.files.take(room).forEach { file -> add(FileDraft(UUID.randomUUID().toString(), file.name, file.type, file.bytes), owner) }
        attachments.notice = if (incoming.files.size > room) AttachmentLimitNotice else incoming.problem
    }
    fun read(uris: List<Uri>, selectedOwner: String?, photos: Boolean = false, after: () -> Unit = {}) {
        if (selectedOwner == null || vm.state.value.account?.contextScope != selectedOwner || !latestCurrent() || uris.isEmpty()) { after(); return }
        val resolver = context.applicationContext.contentResolver
        attachments.read {
            try {
                for (uri in uris) {
                    if (vm.state.value.account?.contextScope != selectedOwner) break
                    if (attachments.count >= ComposerAttachmentLimit) { attachments.notice = AttachmentLimitNotice; break }
                    try {
                        val draft = withContext(Dispatchers.IO) { if (photos) readPhotoDraft(resolver, uri) else readDraft(resolver, uri) }
                        if (vm.state.value.account?.contextScope != selectedOwner) break
                        add(draft, selectedOwner)
                    } catch (cancelled: CancellationException) { throw cancelled } catch (error: Exception) { attachments.notice = (error as? IllegalArgumentException)?.message ?: "Couldn't open that file. Try choosing it again." }
                }
            } finally { after() }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris -> read(uris, pickerOwner) }
    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(8)) { uris -> read(uris, pickerOwner, photos = true) }
    var shot by rememberSaveable { mutableStateOf<String?>(null) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { saved ->
        val path = shot ?: return@rememberLauncherForActivityResult
        shot = null
        val file = File(path)
        if (!saved || !file.exists() || file.length() == 0L) { file.delete(); return@rememberLauncherForActivityResult }
        read(listOf(FileProvider.getUriForFile(context, "${context.packageName}.files", file)), pickerOwner, photos = true) { file.delete() }
    }
    val files = attachments.files
    val drafts = attachments.drafts
    val canAttach = enabled && !attachments.reading && attachments.count < ComposerAttachmentLimit
    val actions = AttachActions(
        files = { pickerOwner = owner; picker.launch(arrayOf("*/*")) },
        photos = { pickerOwner = owner; photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) },
        camera = {
            if (!hasCamera(context)) attachments.notice = "This device has no camera. Choose a photo instead."
            else {
                val file = File(File(context.cacheDir, "camera").apply { mkdirs() }, "Photo ${cameraStamp()}.jpg")
                pickerOwner = owner; shot = file.absolutePath
                try { camera.launch(FileProvider.getUriForFile(context, "${context.packageName}.files", file)) }
                catch (_: android.content.ActivityNotFoundException) { shot = null; attachments.notice = "No camera app is available. Choose a photo instead." }
            }
        },
        enabled = canAttach,
    )
    val rowScroll = rememberScrollState()
    val newest = attachments.order.lastOrNull()
    LaunchedEffect(newest) { if (newest != null) rowScroll.animateScrollTo(0) }
    Column(Modifier.fillMaxWidth().zIndex(1f).padding(horizontal = 22.dp), horizontalAlignment = Alignment.End) {
        Row(Modifier.horizontalScroll(rowScroll, reverseScrolling = true), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            composerOrder(files.map(ComposerEntry::Ready) + drafts.map(ComposerEntry::Uploading), attachments.order.toList()) { it.id }.forEach { entry -> key(entry.id) {
                if (isComposerImage(entry.name, entry.type) && attachments.undecodable[entry.id] != true) {
                    val draft = (entry as? ComposerEntry.Uploading)?.draft
                    ComposerImageTile(entry.name, attachments.thumbnails[entry.id], uploading = draft?.failed == false, failed = draft?.failed == true,
                        removeEnabled = draft != null || enabled, retry = { draft?.let(::retry) }, remove = { attachments.remove(entry.id) })
                } else when (entry) {
                    is ComposerEntry.Ready -> { val file = entry.file; InputChip(selected = false, onClick = {}, label = { Text(file.name, maxLines = 1, modifier = Modifier.widthIn(max = 150.dp)) },
                        shape = RoundedCornerShape(12.dp), border = null,
                        colors = InputChipDefaults.inputChipColors(containerColor = Sage, labelColor = Ink, trailingIconColor = QuietIcon),
                        trailingIcon = { IconButton(onClick = { attachments.remove(file.id) }, enabled = enabled) { Icon(ImpoIcons.X, "Remove ${file.name}") } }) }
                    is ComposerEntry.Uploading -> { val draft = entry.draft; Row(verticalAlignment = Alignment.CenterVertically) {
                        if (!draft.failed) ImpoLoadingIndicator(Modifier.size(16.dp))
                        Text(draft.name, maxLines = 1, modifier = Modifier.widthIn(max = 120.dp))
                        if (draft.failed) TextButton(onClick = { retry(draft) }) { Text("Retry") }
                        IconButton(onClick = { attachments.remove(draft.id) }) { Icon(ImpoIcons.X, "Remove ${draft.name}") }
                    } }
                }
            } }
        }
        attachments.notice?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = Muted) }
    }
    content(actions)
}

private fun readPhotoDraft(resolver: ContentResolver, uri: Uri): FileDraft {
    val copy = ImageEncoder.photoCopy(resolver, uri) ?: return readDraft(resolver, uri)
    val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getString(0) else null
    } ?: "Photo"
    return FileDraft(UUID.randomUUID().toString(), ImageUploadRules.jpegName(name), "image/jpeg", copy.bytes)
}

private fun readDraft(resolver: ContentResolver, uri: Uri): FileDraft {
    var name = "file"
    resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) {
            name = cursor.getString(0) ?: name
            if (!cursor.isNull(1) && cursor.getLong(1) > 10 * 1024 * 1024) throw IllegalArgumentException("Choose a file up to 10 MB.")
        }
    }
    val type = attachmentMediaType(resolver.getType(uri)
        ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase()))
    val bytes = resolver.openInputStream(uri)?.use { stream ->
        val output = java.io.ByteArrayOutputStream()
        val chunk = ByteArray(8192)
        while (output.size() <= 10 * 1024 * 1024) { val count = stream.read(chunk); if (count < 0) break; output.write(chunk, 0, count) }
        output.toByteArray() }
        ?: throw IllegalArgumentException("Couldn't open that file. Download it to your device and try again.")
    require(bytes.isNotEmpty() && bytes.size <= 10 * 1024 * 1024) { "Choose a file up to 10 MB." }
    return FileDraft(UUID.randomUUID().toString(), name, type, bytes)
}

@Composable private fun ComposerImageTile(name: String, image: ImageBitmap?, uploading: Boolean, failed: Boolean,
    removeEnabled: Boolean, retry: () -> Unit, remove: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(ComposerThumbnailSide.dp).testTag("composer.image")) {
            Box(Modifier.matchParentSize().clip(RoundedCornerShape(12.dp)).background(Sage).clearAndSetSemantics {
                contentDescription = "Image, $name"
                if (failed) stateDescription = "Upload failed" else if (uploading) stateDescription = "Uploading"
            }, contentAlignment = Alignment.Center) {
                if (image != null) Image(image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                else Icon(ImpoIcons.Image, null, Modifier.size(20.dp), tint = Muted)
                if (uploading || failed) Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = .35f)))
                if (failed) Icon(ImpoIcons.CircleAlert, null, Modifier.size(20.dp), tint = Color.White)
                else if (uploading) ImpoLoadingIndicator(Modifier.size(20.dp), "Uploading")
            }
            Box(Modifier.align(Alignment.TopEnd).size(44.dp).clickable(enabled = removeEnabled, role = Role.Button, onClick = remove)
                .semantics { contentDescription = "Remove $name" }, contentAlignment = Alignment.TopEnd) {
                Box(Modifier.padding(4.dp).size(22.dp).background(Color.Black.copy(alpha = .55f), CircleShape), contentAlignment = Alignment.Center) {
                    Icon(ImpoIcons.X, null, Modifier.size(12.dp), tint = Color.White)
                }
            }
        }
        if (failed) TextButton(onClick = retry, modifier = Modifier.semantics { contentDescription = "Retry $name" }) { Text("Retry") }
    }
}

class AttachActions(val files: () -> Unit, val photos: () -> Unit, val camera: () -> Unit, val enabled: Boolean)

internal fun hasCamera(context: Context) = context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)
private fun cameraStamp() = java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH.mm.ss"))
