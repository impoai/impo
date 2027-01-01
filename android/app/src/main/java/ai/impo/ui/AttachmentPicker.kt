package ai.impo.ui

import androidx.compose.ui.res.stringResource
import ai.impo.appQuantity
import ai.impo.appString
import ai.impo.R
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
import ai.impo.data.FileDraft
import ai.impo.client.attachmentMediaType
import android.webkit.MimeTypeMap
import ai.impo.data.AppViewModel
import ai.impo.data.SharedInput
import ai.impo.data.ImageEncoder
import ai.impo.client.ImageUploadRules
import ai.impo.client.VideoSendRules
import ai.impo.data.PreparedSource
import ai.impo.data.VideoPreparer
import ai.impo.data.copyIncomingFile
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.update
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
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.text.font.FontWeight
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
    data class Preparing(val video: PreparingVideo) : ComposerEntry {
        override val id get() = video.id
        override val name get() = video.name
        override val type get() = VideoSendRules.MEDIA_TYPE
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

private fun decodeComposerThumbnail(bytes: ByteArray, density: Float, file: File? = null) =
    ImageDecoder.decodeBitmap(if (file != null) ImageDecoder.createSource(file) else ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
        val (width, height) = composerThumbnailSize(info.size.width, info.size.height, density)
        decoder.setTargetSize(width, height)
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
    }

@Composable internal fun AttachmentPicker(vm: AppViewModel, attachments: ComposerAttachments, sessionKey: Any?, enabled: Boolean, isCurrent: () -> Boolean,
    incoming: SharedInput? = null, consumeIncoming: (SharedInput) -> Unit = {},
    content: @Composable (AttachActions) -> Unit) {
    val context = LocalContext.current
    var pickerOwner by rememberSaveable { mutableStateOf<String?>(null) }
    val latestCurrent by rememberUpdatedState(isCurrent)
    val state by vm.state.collectAsStateWithLifecycle()
    val owner = state.account?.contextScope
    val density = LocalDensity.current.density
    fun uploader(owner: String): suspend (FileDraft) -> UploadedAttachment = { draft -> vm.uploadAttachment(draft, owner) }
    val decode: suspend (FileDraft) -> ImageBitmap? = { draft -> withContext(Dispatchers.Default) { runCatching { decodeComposerThumbnail(draft.bytes, density, draft.prepared?.file).asImageBitmap() }.getOrNull() } }
    fun add(draft: FileDraft, owner: String) {
        if (!attachments.add(draft, uploader(owner), decode.takeIf { isComposerImage(draft.name, draft.type) })) draft.prepared?.file?.delete()
    }
    fun retry(draft: FileDraft) { if (owner != null) attachments.retry(draft.id, uploader(owner)) }
    fun videoUploader(owner: String): suspend (FileDraft) -> UploadedAttachment = { draft ->
        var shown = -1
        vm.uploadVideo(draft, owner) { share -> val step = (share * 100).toInt(); if (step != shown) { shown = step; attachments.uploadProgress[draft.id] = share } }
    }
    fun addVideo(uri: Uri, owner: String, id: String = UUID.randomUUID().toString(), discard: () -> Unit = {}) {
        val appContext = context.applicationContext
        val name = VideoSendRules.fileName(id)
        val work = VideoWork(prepare = { progress ->
            val facts = withContext(Dispatchers.IO) { VideoPreparer.describe(appContext, uri) }
            val frame = withContext(Dispatchers.IO) { VideoPreparer.posterFrame(appContext, uri) }
            if (frame != null && attachments.thumbnails[id] == null && attachments.videos.any { it.id == id }) attachments.thumbnails[id] = frame.asImageBitmap()
            val prepared = VideoPreparer.prepare(appContext, uri, facts, VideoPreparer.output(appContext, id), progress)
            discard()
            prepared.poster?.let { poster -> withContext(Dispatchers.Default) { runCatching { decodeComposerThumbnail(poster.bytes, density).asImageBitmap() }.getOrNull() } }
                ?.let { attachments.thumbnails[id] = it }
            FileDraft(id, name, VideoSendRules.MEDIA_TYPE, ByteArray(0),
                prepared = PreparedSource(prepared.file, prepared.file.length().toInt(), prepared.video, prepared.poster))
        }, upload = videoUploader(owner), discard = discard)
        if (!attachments.addVideo(PreparingVideo(id, name), work)) discard()
    }
    VisibleLaunchedEffect(attachments, owner) {
        if (owner != null && latestCurrent()) attachments.resume(uploader(owner))
    }
    val sharedDelivery = remember(sessionKey) { PageDelivery() }
    VisibleLaunchedEffect(incoming, owner) {
        if (incoming == null || owner == null || !latestCurrent() || !sharedDelivery.accept(incoming)) return@VisibleLaunchedEffect
        val room = (ComposerAttachmentLimit - attachments.count).coerceAtLeast(0)
        var problem = incoming.problem
        incoming.files.take(room).forEachIndexed { index, file ->
            val id = incoming.inboxId?.let { UUID.nameUUIDFromBytes("impo-shared-file:$it/$index".toByteArray()) } ?: UUID.randomUUID()
            val source = file.source
            if (source == null) {
                add(FileDraft(id.toString(), file.name, file.type, file.bytes), owner)
                return@forEachIndexed
            }
            val copy = File(VideoPreparer.folder(context), "shared-${UUID.randomUUID()}")
            try {
                withContext(Dispatchers.IO) {
                    copy.parentFile?.mkdirs()
                    val size = source.length()
                    if (size < 1 || (!VideoSendRules.isVideo(file.type) && size > VideoSendRules.MAX_FILE_BYTES)) throw DraftTooLarge()
                    if (runCatching { java.nio.file.Files.createLink(copy.toPath(), source.toPath()) }.isFailure) source.copyTo(copy)
                    if (copy.length() != size) throw java.io.IOException("Incomplete shared file")
                }
                if (VideoSendRules.isVideo(file.type)) {
                    addVideo(Uri.fromFile(copy), owner, id.toString()) { copy.delete() }
                } else {
                    add(FileDraft(id.toString(), file.name, file.type, ByteArray(0), prepared = PreparedSource(copy, copy.length().toInt())), owner)
                }
            } catch (cancelled: CancellationException) { copy.delete(); throw cancelled }
            catch (error: Exception) {
                copy.delete()
                problem = (error as? DraftTooLarge)?.message ?: appString(R.string.shared_input_couldnt_open_a_shared_file)
            }
        }
        attachments.notice = if (incoming.files.size > room) AttachmentLimitNotice else problem
        consumeIncoming(incoming)
    }
    fun read(uris: List<Uri>, selectedOwner: String?, photos: Boolean = false, stills: (List<Uri>) -> Unit = {}, after: () -> Unit = {}) {
        if (selectedOwner == null || vm.state.value.account?.contextScope != selectedOwner || !latestCurrent() || uris.isEmpty()) { after(); return }
        val appContext = context.applicationContext
        val login = vm.state.value.account?.requestScope
        fun sameLogin() = vm.state.value.account?.requestScope == login
        val room = (ComposerAttachmentLimit - attachments.count).coerceAtLeast(0)
        if (uris.size > room) attachments.notice = AttachmentLimitNotice
        val slots = uris.take(room).map { it to UUID.randomUUID().toString() }
        attachments.reserve(slots.map { it.second })
        attachments.read {
            try {
                val (videos, others) = withContext(Dispatchers.IO) { slots.partition { VideoPreparer.isVideo(context, it.first) } }
                if (!sameLogin()) return@read
                videos.forEach { (uri, id) -> addVideo(uri, selectedOwner, id) }
                stills(others.map { it.first })
                var missing = 0
                for ((uri, id) in others) {
                    try {
                        val draft = readDraft(appContext, uri, photos)
                        if (!sameLogin()) { draft.prepared?.file?.delete(); break }
                        add(draft.copy(id = id), selectedOwner)
                    } catch (cancelled: CancellationException) { throw cancelled } catch (error: Exception) {
                        if (photos && error !is DraftTooLarge) missing++
                        else attachments.notice = (error as? IllegalArgumentException)?.message ?: appString(R.string.attachment_picker_couldnt_open_that_file_try)
                    }
                }
                if (missing > 0 && sameLogin()) attachments.notice = missingPhotosNotice(missing)
            } finally { attachments.release(slots.map { it.second }); after() }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris -> read(uris, pickerOwner) }
    fun pickedPhotos(uris: List<Uri>) {
        val selectedOwner = pickerOwner ?: return
        read(uris, selectedOwner, photos = true, stills = { stills ->
            if (stills.isNotEmpty()) vm.recentAttachmentPhotos.update { previous ->
                selectedOwner to (stills + previous?.takeIf { it.first == selectedOwner }?.second.orEmpty()).distinct().take(24)
            }
        })
    }
    val onePhoto = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) pickedPhotos(listOf(uri))
    }
    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(ComposerAttachmentLimit)) { pickedPhotos(it) }
    var shot by rememberSaveable { mutableStateOf<String?>(null) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { saved ->
        val path = shot ?: return@rememberLauncherForActivityResult
        shot = null
        val file = File(path)
        if (!saved || !file.exists() || file.length() == 0L) { file.delete(); return@rememberLauncherForActivityResult }
        read(listOf(FileProvider.getUriForFile(context, "${context.packageName}.files", file)), pickerOwner, photos = true, after = { file.delete() })
    }
    var clip by rememberSaveable { mutableStateOf<String?>(null) }
    val recorder = rememberLauncherForActivityResult(CaptureHighQualityVideo()) { saved ->
        val path = clip ?: return@rememberLauncherForActivityResult
        clip = null
        val file = File(path)
        val selectedOwner = pickerOwner
        if (!saved || !file.exists() || file.length() == 0L || selectedOwner == null || vm.state.value.account?.contextScope != selectedOwner || !latestCurrent()) {
            file.delete(); return@rememberLauncherForActivityResult
        }
        addVideo(FileProvider.getUriForFile(context, "${context.packageName}.files", file), selectedOwner) { file.delete() }
    }
    var choosingCamera by rememberSaveable { mutableStateOf(false) }
    val withCamera = rememberCameraPermission { attachments.notice = appString(R.string.attachment_picker_allow_camera) }
    fun takePhoto() {
        val file = File(File(context.cacheDir, "camera").apply { mkdirs() }, appString(R.string.attachment_picker_photo_1_s_jpg, cameraStamp()))
        pickerOwner = owner; shot = file.absolutePath
        try { camera.launch(FileProvider.getUriForFile(context, "${context.packageName}.files", file)) }
        catch (_: android.content.ActivityNotFoundException) { shot = null; attachments.notice = appString(R.string.attachment_picker_no_camera_app_is_available) }
    }
    fun recordVideo() {
        val file = File(File(context.cacheDir, "camera").apply { mkdirs() }, "Video ${cameraStamp()}.mp4")
        pickerOwner = owner; clip = file.absolutePath
        try { recorder.launch(FileProvider.getUriForFile(context, "${context.packageName}.files", file)) }
        catch (_: android.content.ActivityNotFoundException) { clip = null; attachments.notice = appString(R.string.attachment_picker_no_camera_app_is_available) }
    }
    if (choosingCamera) CameraChoice(dismiss = { choosingCamera = false }, photo = { withCamera(::takePhoto) }, video = { withCamera(::recordVideo) })
    val files = attachments.files
    val drafts = attachments.drafts
    val canAttach = enabled && !attachments.reading && attachments.count < ComposerAttachmentLimit
    val recentPhotos by vm.recentAttachmentPhotos.collectAsStateWithLifecycle()
    val actions = AttachActions(
        files = { pickerOwner = owner; picker.launch(arrayOf("*/*")) },
        photos = {
            pickerOwner = owner
            val room = ComposerAttachmentLimit - attachments.count
            if (room == 1) onePhoto.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
            else if (room > 1) photoPicker.launch(PickVisualMediaRequest.Builder()
                .setMediaType(ActivityResultContracts.PickVisualMedia.ImageAndVideo).setMaxItems(room).build())
        },
        camera = {
            if (!hasCamera(context)) attachments.notice = appString(R.string.attachment_picker_this_device_has_no_camera)
            else choosingCamera = true
        },
        enabled = canAttach,
        remaining = (ComposerAttachmentLimit - attachments.count).coerceAtLeast(0),
        recentPicks = recentPhotos?.takeIf { it.first == owner }?.second.orEmpty(),
        addPhotos = { uris -> read(uris, owner, photos = true) },
    )
    val rowScroll = rememberScrollState()
    val newest = attachments.order.lastOrNull()
    LaunchedEffect(newest) { if (newest != null) rowScroll.animateScrollTo(0) }
    Column(Modifier.fillMaxWidth().zIndex(1f).padding(horizontal = 22.dp), horizontalAlignment = Alignment.End) {
        Row(Modifier.horizontalScroll(rowScroll, reverseScrolling = true), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            composerOrder(files.map(ComposerEntry::Ready) + drafts.map(ComposerEntry::Uploading) + attachments.videos.map(ComposerEntry::Preparing),
                attachments.order.toList()) { it.id }.forEach { entry -> key(entry.id) {
                val shownVideo = when (entry) {
                    is ComposerEntry.Preparing -> true
                    is ComposerEntry.Uploading -> entry.draft.prepared?.video != null
                    is ComposerEntry.Ready -> entry.file.video != null
                }
                if (shownVideo) {
                    val preparing = (entry as? ComposerEntry.Preparing)?.video
                    val draft = (entry as? ComposerEntry.Uploading)?.draft
                    val duration = (entry as? ComposerEntry.Ready)?.file?.video?.durationMs ?: draft?.prepared?.video?.durationMs
                    val progress = preparing?.progress ?: draft?.let { attachments.uploadProgress[it.id] ?: 0f }
                    ComposerVideoTile(entry.name, attachments.thumbnails[entry.id], duration, progress, preparing = preparing != null,
                        reading = preparing?.reading == true, problem = preparing?.problem, canRetry = preparing?.refused != true,
                        failed = preparing?.failed == true || draft?.failed == true, removeEnabled = preparing != null || draft != null || enabled,
                        retry = { if (preparing != null) owner?.let { attachments.retry(entry.id, uploader(it)) } else draft?.let(::retry) },
                        remove = { attachments.remove(entry.id) })
                } else if (isComposerImage(entry.name, entry.type) && attachments.undecodable[entry.id] != true) {
                    val draft = (entry as? ComposerEntry.Uploading)?.draft
                    ComposerImageTile(entry.name, attachments.thumbnails[entry.id], uploading = draft?.failed == false, failed = draft?.failed == true,
                        removeEnabled = draft != null || enabled, retry = { draft?.let(::retry) }, remove = { attachments.remove(entry.id) })
                } else when (entry) {
                    is ComposerEntry.Ready -> { val file = entry.file; InputChip(selected = false, onClick = {}, label = { Text(file.name, maxLines = 1, modifier = Modifier.widthIn(max = 150.dp)) },
                        shape = RoundedCornerShape(12.dp), border = null,
                        colors = InputChipDefaults.inputChipColors(containerColor = Sage, labelColor = Ink, trailingIconColor = QuietIcon),
                        leadingIcon = { FileTypeTile(file.name, file.mediaType) },
                        trailingIcon = { IconButton(onClick = { attachments.remove(file.id) }, enabled = enabled) { Icon(ImpoIcons.X, stringResource(R.string.attachment_picker_remove_1_s, file.name)) } }) }
                    is ComposerEntry.Preparing -> Unit
                    is ComposerEntry.Uploading -> { val draft = entry.draft; Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FileTypeTile(draft.name, draft.type)
                        Text(draft.name, maxLines = 1, modifier = Modifier.widthIn(max = 120.dp))
                        if (!draft.failed) ImpoLoadingIndicator(Modifier.size(16.dp))
                        if (draft.failed) TextButton(onClick = { retry(draft) }) { Text(stringResource(R.string.common_retry)) }
                        IconButton(onClick = { attachments.remove(draft.id) }) { Icon(ImpoIcons.X, stringResource(R.string.attachment_picker_remove_1_s, draft.name)) }
                    } }
                }
            } }
        }
        ComposerVideoStatus(vm, attachments)
        attachments.notice?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = Muted) }
    }
    content(actions)
}

@Composable private fun ComposerVideoStatus(vm: AppViewModel, attachments: ComposerAttachments) {
    val receiving by vm.receivingShare.collectAsStateWithLifecycle()
    val order = attachments.order.toList()
    val videos = composerOrder(attachments.videos, order) { it.id }
    val problem = videos.firstNotNullOfOrNull { it.problem }
    val working = videos.firstOrNull { !it.failed }
    val uploading = composerOrder(attachments.drafts.filter { it.prepared?.video != null && !it.failed }, order) { it.id }.firstOrNull()
    val view = LocalView.current
    DisposableEffect(view, working != null) {
        view.keepScreenOn = working != null
        onDispose { view.keepScreenOn = false }
    }
    fun percent(value: Float) = java.text.NumberFormat.getPercentInstance().format(value.coerceIn(0f, 1f).toDouble())
    if (problem != null) Row(Modifier.fillMaxWidth().padding(vertical = 4.dp).testTag("composer.video.problem").semantics { liveRegion = LiveRegionMode.Polite },
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(ImpoIcons.CircleAlert, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.error)
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(problem, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.error)
            Text(stringResource(R.string.video_remove_to_send), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
    } else {
        val progress = working?.progress
        val status = when {
            receiving -> stringResource(R.string.shared_input_reading_files)
            working != null && progress == null -> stringResource(R.string.video_reading)
            progress != null -> stringResource(R.string.video_preparing_progress, percent(progress))
            uploading != null -> stringResource(R.string.video_uploading_progress, percent(attachments.uploadProgress[uploading.id] ?: 0f))
            else -> null
        }
        if (status != null) Row(verticalAlignment = Alignment.CenterVertically) {
            Text(status, style = MaterialTheme.typography.labelMedium, color = Muted, modifier = Modifier.testTag("composer.video.status"))
            if (receiving) TextButton(onClick = vm::cancelReceivingShare) { Text(stringResource(R.string.common_cancel)) }
        }
    }
}

internal class DraftTooLarge : IllegalArgumentException(appString(R.string.attachment_picker_choose_a_file_up_to))

internal fun missingPhotosNotice(count: Int): String =
    if (count == 1) appString(R.string.attachment_photo_not_loaded) else appQuantity(R.plurals.attachment_photos_not_loaded, count, count)

internal suspend fun readDraft(context: Context, uri: Uri, photos: Boolean): FileDraft {
    var staged: File? = null
    try {
        return withContext(Dispatchers.IO) {
            stageDraft(context, uri, photos).also { staged = it.prepared?.file }
        }
    } catch (error: Exception) {
        staged?.delete()
        throw error
    }
}

private suspend fun stageDraft(context: Context, uri: Uri, photos: Boolean): FileDraft {
    val resolver = context.contentResolver
    var name = if (photos) appString(R.string.common_photo) else "file"
    var size: Long? = null
    resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) {
            name = cursor.getString(0) ?: name
            if (cursor.columnCount > 1 && !cursor.isNull(1)) size = cursor.getLong(1)
        }
    }
    val type = attachmentMediaType(resolver.getType(uri)
        ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase()))
    val reader = currentCoroutineContext()
    val source = copyIncomingFile(context, uri, size, video = false, reading = { reader.ensureActive() }) { throw DraftTooLarge() }
    if (photos) ImageEncoder.takePhotoCopy(source)?.let {
        return FileDraft(UUID.randomUUID().toString(), ImageUploadRules.jpegName(name), "image/jpeg", it.bytes)
    }
    return FileDraft(UUID.randomUUID().toString(), name, type, ByteArray(0), prepared = PreparedSource(source, source.length().toInt()))
}

@Composable private fun ComposerImageTile(name: String, image: ImageBitmap?, uploading: Boolean, failed: Boolean,
    removeEnabled: Boolean, retry: () -> Unit, remove: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(ComposerThumbnailSide.dp).testTag("composer.image")) {
            Box(Modifier.matchParentSize().clip(RoundedCornerShape(12.dp)).background(Sage).clearAndSetSemantics {
                contentDescription = appString(R.string.attachment_picker_image_1_s, name)
                if (failed) stateDescription = appString(R.string.attachment_picker_upload_failed) else if (uploading) stateDescription = appString(R.string.attachment_picker_uploading)
            }, contentAlignment = Alignment.Center) {
                if (image != null) Image(image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                else Icon(ImpoIcons.Image, null, Modifier.size(20.dp), tint = Muted)
                if (uploading || failed) Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = .35f)))
                if (failed) Icon(ImpoIcons.CircleAlert, null, Modifier.size(20.dp), tint = Color.White)
                else if (uploading) ImpoLoadingIndicator(Modifier.size(20.dp), stringResource(R.string.attachment_picker_uploading))
            }
            Box(Modifier.align(Alignment.TopEnd).size(44.dp).clickable(enabled = removeEnabled, role = Role.Button, onClick = remove)
                .semantics { contentDescription = appString(R.string.attachment_picker_remove_1_s, name) }, contentAlignment = Alignment.TopEnd) {
                Box(Modifier.padding(4.dp).size(22.dp).background(Color.Black.copy(alpha = .55f), CircleShape), contentAlignment = Alignment.Center) {
                    Icon(ImpoIcons.X, null, Modifier.size(12.dp), tint = Color.White)
                }
            }
        }
        if (failed) TextButton(onClick = retry, modifier = Modifier.semantics { contentDescription = appString(R.string.attachment_picker_retry_1_s, name) }) { Text(appString(R.string.common_retry)) }
    }
}

class AttachActions(
    val files: () -> Unit, val photos: () -> Unit, val camera: () -> Unit, val enabled: Boolean,
    val remaining: Int, val recentPicks: List<Uri>, val addPhotos: (List<Uri>) -> Unit,
)

@Composable internal fun rememberCameraPermission(refused: () -> Unit): (() -> Unit) -> Unit {
    val context = LocalContext.current
    val next = remember { arrayOfNulls<() -> Unit>(1) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val open = next[0]
        next[0] = null
        if (!granted) refused() else open?.invoke()
    }
    return { open ->
        if (context.checkSelfPermission(android.Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) open()
        else { next[0] = open; request.launch(android.Manifest.permission.CAMERA) }
    }
}

internal fun hasCamera(context: Context) = context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)
private fun cameraStamp() = java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH.mm.ss"))
