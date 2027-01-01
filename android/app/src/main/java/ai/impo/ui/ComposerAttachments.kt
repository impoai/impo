package ai.impo.ui

import ai.impo.R
import ai.impo.appString
import ai.impo.client.DeliveredFile
import ai.impo.client.UploadedAttachment
import ai.impo.data.AppViewModel
import ai.impo.data.FileDraft
import ai.impo.data.VideoTooLarge
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlin.coroutines.CoroutineContext

internal data class ComposerSendFiles(val ids: List<String> = emptyList(), val files: List<DeliveredFile> = emptyList(), val uploads: List<FileDraft> = emptyList()) {
    fun only(present: Collection<String>) = ComposerSendFiles(ids.filter(present::contains), files.filterIndexed { index, _ -> ids[index] in present },
        uploads.filter { it.id in present })
}

internal data class PreparingVideo(val id: String, val name: String, val progress: Float? = null, val problem: String? = null, val refused: Boolean = false) {
    val failed get() = problem != null
    val reading get() = progress == null && !failed
}

internal class VideoWork(val prepare: suspend ((Float) -> Unit) -> FileDraft, val upload: suspend (FileDraft) -> UploadedAttachment, val discard: () -> Unit = {})

internal const val ComposerAttachmentLimit = 8
internal val AttachmentLimitNotice get() = appString(R.string.composer_attachment_limit)
internal val UploadFailedNotice get() = appString(R.string.composer_attachment_upload_failed)

internal class ComposerAttachments(context: CoroutineContext, val owner: String?) {
    private val job = SupervisorJob(context[Job])
    private val scope = CoroutineScope(context + job)
    private val sources = mutableMapOf<String, java.io.File>()
    private val uploads = mutableMapOf<String, Job>()
    private val preparations = mutableMapOf<String, Job>()
    private val videoWork = mutableMapOf<String, VideoWork>()
    private var readers by mutableIntStateOf(0)
    private var paused = false
    var files by mutableStateOf(emptyList<UploadedAttachment>())
        private set
    var drafts by mutableStateOf(emptyList<FileDraft>())
        private set
    var videos by mutableStateOf(emptyList<PreparingVideo>())
        private set
    val uploadProgress = mutableStateMapOf<String, Float>()
    var notice by mutableStateOf<String?>(null)
    var consumedDraftRevision by mutableStateOf<Int?>(null)
        private set
    val order = mutableStateListOf<String>()
    private val reserved = mutableSetOf<String>()
    val thumbnails = mutableStateMapOf<String, ImageBitmap>()
    val undecodable = mutableStateMapOf<String, Boolean>()
    val count get() = files.size + drafts.size + videos.size
    val reading get() = readers > 0
    val blocked get() = reading || drafts.isNotEmpty() || videos.isNotEmpty()
    val sendBlocked get() = reading || drafts.any { it.failed } || videos.isNotEmpty()

    fun snapshot(): ComposerSendFiles {
        val ready = files.associateBy { it.id }
        val pending = drafts.associateBy { it.id }
        val shown = order.filter { it in ready || it in pending }
        return ComposerSendFiles(shown, shown.map { ready[it]?.deliveredFile ?: pending.getValue(it).attachment.file },
            shown.mapNotNull(pending::get))
    }

    fun add(draft: FileDraft, upload: suspend (FileDraft) -> UploadedAttachment, thumbnail: (suspend (FileDraft) -> ImageBitmap?)? = null): Boolean {
        if (holds(draft.id)) return false
        if (count >= ComposerAttachmentLimit) { notice = AttachmentLimitNotice; return false }
        draft.prepared?.let { sources[draft.id] = it.file }
        drafts = drafts + draft
        place(draft.id)
        if (thumbnail != null) scope.launch {
            val image = thumbnail(draft)
            if (!holds(draft.id)) return@launch
            if (image != null) thumbnails[draft.id] = image else undecodable[draft.id] = true
        }
        start(draft.id, upload)
        return true
    }

    fun reserve(ids: List<String>) {
        reserved.addAll(ids)
        order.addAll(ids.filterNot(order::contains))
    }

    fun release(ids: List<String>) {
        reserved.removeAll(ids.toSet())
        prune()
    }

    private fun place(id: String) {
        reserved.remove(id)
        if (id !in order) order.add(id)
    }

    fun place(file: UploadedAttachment): Boolean {
        if (holds(file.id)) return false
        if (count >= ComposerAttachmentLimit) return false
        files = files + file
        order.add(file.id)
        return true
    }

    fun retry(id: String, upload: suspend (FileDraft) -> UploadedAttachment) {
        if (videos.any { it.id == id && it.refused }) return
        if (videos.any { it.id == id }) prepare(id) else start(id, videoWork[id]?.upload ?: upload)
    }

    fun addVideo(video: PreparingVideo, work: VideoWork): Boolean {
        if (holds(video.id)) return false
        if (count >= ComposerAttachmentLimit) { notice = AttachmentLimitNotice; return false }
        videos = videos + video
        videoWork[video.id] = work
        place(video.id)
        prepare(video.id)
        return true
    }

    private fun prepare(id: String) {
        val work = videoWork[id] ?: return
        if (paused) return
        videos = videos.map { if (it.id == id) it.copy(progress = null, problem = null) else it }
        clearFailureNotice()
        preparations.remove(id)?.cancel()
        val running = scope.launch {
            try {
                val draft = work.prepare { value -> videos = videos.map { if (it.id == id) it.copy(progress = value) else it } }
                ensureActive()
                if (videos.none { it.id == id }) { draft.prepared?.file?.delete(); return@launch }
                videos = videos.filterNot { it.id == id }
                draft.prepared?.let { sources[id] = it.file }
                drafts = drafts + draft
                start(id, work.upload)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                if (videos.none { it.id == id }) return@launch
                val refused = error is VideoTooLarge
                if (refused) work.discard()
                videos = videos.map { if (it.id == id) it.copy(problem = (error as? IllegalArgumentException)?.message ?: appString(R.string.video_couldnt_use), refused = refused) else it }
            }
        }
        preparations[id] = running
        running.invokeOnCompletion { if (preparations[id] === running) preparations.remove(id) }
    }

    fun resume(upload: suspend (FileDraft) -> UploadedAttachment) {
        paused = false
        drafts.filter { !it.failed && uploads[it.id]?.isActive != true }.forEach { start(it.id, videoWork[it.id]?.upload ?: upload) }
        videos.filter { !it.failed && preparations[it.id]?.isActive != true }.forEach { prepare(it.id) }
    }

    fun pauseUploads() {
        paused = true
        val running = uploads.values.toList() + preparations.values.toList()
        uploads.clear()
        preparations.clear()
        running.forEach { it.cancel() }
    }

    private fun start(id: String, upload: suspend (FileDraft) -> UploadedAttachment) {
        val draft = drafts.find { it.id == id } ?: return
        if (paused) return
        drafts = drafts.map { if (it.id == id) it.copy(failed = false) else it }
        clearFailureNotice()
        uploads.remove(id)?.cancel()
        val running = scope.launch {
            try {
                val file = upload(draft)
                ensureActive()
                completed(id, file)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { failed(id) }
        }
        uploads[id] = running
        running.invokeOnCompletion { if (uploads[id] === running) uploads.remove(id) }
    }

    fun completed(id: String, file: UploadedAttachment) {
        if (drafts.none { it.id == id }) return
        uploadProgress.remove(id)
        files = files + file
        drafts = drafts.filterNot { it.id == id }
        clearFailureNotice()
    }

    fun failed(id: String) {
        if (drafts.none { it.id == id }) return
        drafts = drafts.map { if (it.id == id) it.copy(failed = true) else it }
        notice = UploadFailedNotice
    }

    fun remove(id: String) {
        uploads.remove(id)?.cancel()
        preparations.remove(id)?.cancel()
        if (videos.any { it.id == id }) videoWork[id]?.discard?.invoke()
        files = files.filterNot { it.id == id }
        drafts = drafts.filterNot { it.id == id }
        videos = videos.filterNot { it.id == id }
        prune()
        clearFailureNotice()
    }

    fun read(block: suspend CoroutineScope.() -> Unit) {
        readers++
        scope.launch(block = block).invokeOnCompletion { readers-- }
    }

    fun sent(snapshot: List<UploadedAttachment> = files, noticeAtCapture: String? = notice, draftRevision: Int? = null) {
        sentIds(snapshot.map { it.id }, noticeAtCapture, draftRevision)
    }

    fun sentIds(ids: List<String>, noticeAtCapture: String?, draftRevision: Int?) {
        val consumed = ids.toSet()
        consumed.forEach { uploads.remove(it)?.cancel() }
        files = files.filterNot { it.id in consumed }
        drafts = drafts.filterNot { it.id in consumed }
        if (notice == noticeAtCapture) notice = null
        if (draftRevision != null) consumedDraftRevision = draftRevision
        prune()
    }

    fun clear() {
        job.cancelChildren()
        uploads.clear()
        preparations.clear()
        files = emptyList()
        drafts = emptyList()
        videos = emptyList()
        reserved.clear()
        paused = false
        notice = null; consumedDraftRevision = null
        prune()
    }

    private fun holds(id: String) = files.any { it.id == id } || drafts.any { it.id == id } || videos.any { it.id == id }

    private fun clearFailureNotice() {
        if (notice == UploadFailedNotice && drafts.none { it.failed }) notice = null
    }

    private fun prune() {
        val present = (files.map { it.id } + drafts.map { it.id } + videos.map { it.id }).toSet()
        sources.keys.filterNot(present::contains).forEach { sources.remove(it)?.delete() }
        order.retainAll(present + reserved)
        videoWork.keys.filterNot(present::contains).forEach(videoWork::remove)
        uploadProgress.keys.filterNot(present::contains).forEach(uploadProgress::remove)
        thumbnails.keys.filterNot(present::contains).forEach(thumbnails::remove)
        undecodable.keys.filterNot(present::contains).forEach(undecodable::remove)
    }
}

internal class ComposerAttachmentStores(private val context: CoroutineContext) {
    private val stores = mutableMapOf<Any, ComposerAttachments>()
    private val holders = mutableMapOf<ComposerAttachments, Int>()
    private val retained = mutableSetOf<ComposerAttachments>()
    private var login: String? = null

    fun get(key: Any, owner: String?, login: String? = owner, retain: Boolean = false): ComposerAttachments {
        if (this.login != login) { clear(); this.login = login }
        stores.filterValues { it.owner != owner && it !in retained }.forEach { (other, store) -> stores.remove(other); holders.remove(store); store.clear() }
        return stores.getOrPut(key) { ComposerAttachments(context, owner) }.also { if (retain) retained += it }
    }

    fun hold(store: ComposerAttachments) {
        holders[store] = (holders[store] ?: 0) + 1
    }

    fun release(key: Any, store: ComposerAttachments, keep: Boolean) {
        val left = (holders.remove(store) ?: 1) - 1
        if (left > 0) { holders[store] = left; return }
        if (keep) return
        if (store in retained && (store.count > 0 || store.reading)) { store.pauseUploads(); return }
        retained -= store
        if (stores[key] === store) stores.remove(key)
        store.clear()
    }

    fun clear() {
        stores.values.forEach(ComposerAttachments::clear)
        stores.clear()
        holders.clear()
        retained.clear()
    }
}

internal class ComposerAttachmentsModel : ViewModel() {
    val stores = ComposerAttachmentStores(viewModelScope.coroutineContext)
    override fun onCleared() = stores.clear()
}

@Composable internal fun rememberComposerAttachments(vm: AppViewModel, prefix: String, sessionKey: Any?): ComposerAttachments {
    val activity = LocalContext.current.findActivity()
    val account = vm.state.value.account
    return rememberComposerAttachments(viewModel<ComposerAttachmentsModel>().stores, prefix to sessionKey, { account?.contextScope },
        login = { account?.requestScope }, retain = prefix == "chat" || prefix == "task") {
        activity?.isChangingConfigurations == true
    }
}

@Composable internal fun rememberComposerAttachments(stores: ComposerAttachmentStores, key: Any, owner: () -> String?, login: () -> String? = owner,
    retain: Boolean = false, changingConfigurations: () -> Boolean): ComposerAttachments {
    val store = remember(stores, key, login()) { stores.get(key, owner(), login(), retain) }
    val latestChanging by rememberUpdatedState(changingConfigurations)
    DisposableEffect(stores, key, store) {
        stores.hold(store)
        onDispose { stores.release(key, store, keep = latestChanging()) }
    }
    return store
}
