package ai.impo.ui

import ai.impo.client.UploadedAttachment
import ai.impo.data.AppViewModel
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlin.coroutines.CoroutineContext

internal data class FileDraft(val id: String, val name: String, val type: String, val bytes: ByteArray, val failed: Boolean = false)

internal const val ComposerAttachmentLimit = 8
internal const val AttachmentLimitNotice = "Attach up to eight files per message."
internal const val UploadFailedNotice = "Upload didn't finish. Retry or remove the file before sending."

internal class ComposerAttachments(context: CoroutineContext, val owner: String?) {
    private val job = SupervisorJob(context[Job])
    private val scope = CoroutineScope(context + job)
    private val uploads = mutableMapOf<String, Job>()
    private var readers by mutableIntStateOf(0)
    var files by mutableStateOf(emptyList<UploadedAttachment>())
        private set
    var drafts by mutableStateOf(emptyList<FileDraft>())
        private set
    var notice by mutableStateOf<String?>(null)
    var consumedDraftRevision by mutableStateOf<Int?>(null)
        private set
    val order = mutableStateListOf<String>()
    val thumbnails = mutableStateMapOf<String, ImageBitmap>()
    val undecodable = mutableStateMapOf<String, Boolean>()
    val count get() = files.size + drafts.size
    val reading get() = readers > 0
    val blocked get() = reading || drafts.isNotEmpty()

    fun add(draft: FileDraft, upload: suspend (FileDraft) -> UploadedAttachment, thumbnail: (suspend (FileDraft) -> ImageBitmap?)? = null): Boolean {
        if (count >= ComposerAttachmentLimit) { notice = AttachmentLimitNotice; return false }
        drafts = drafts + draft
        order.add(draft.id)
        if (thumbnail != null) scope.launch {
            val image = thumbnail(draft)
            if (!holds(draft.id)) return@launch
            if (image != null) thumbnails[draft.id] = image else undecodable[draft.id] = true
        }
        start(draft.id, upload)
        return true
    }

    fun retry(id: String, upload: suspend (FileDraft) -> UploadedAttachment) = start(id, upload)

    private fun start(id: String, upload: suspend (FileDraft) -> UploadedAttachment) {
        val draft = drafts.find { it.id == id } ?: return
        drafts = drafts.map { if (it.id == id) it.copy(failed = false) else it }
        clearFailureNotice()
        uploads.remove(id)?.cancel()
        val running = scope.launch {
            val result = runCatching { upload(draft) }
            ensureActive()
            result.fold({ completed(id, it) }, { failed(id) })
        }
        uploads[id] = running
        running.invokeOnCompletion { if (uploads[id] === running) uploads.remove(id) }
    }

    fun completed(id: String, file: UploadedAttachment) {
        if (drafts.none { it.id == id }) return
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
        files = files.filterNot { it.id == id }
        drafts = drafts.filterNot { it.id == id }
        prune()
        clearFailureNotice()
    }

    fun read(block: suspend CoroutineScope.() -> Unit) {
        readers++
        scope.launch(block = block).invokeOnCompletion { readers-- }
    }

    fun sent(snapshot: List<UploadedAttachment> = files, noticeAtCapture: String? = notice, draftRevision: Int? = null) {
        val consumed = snapshot.map { it.id }.toSet()
        files = files.filterNot { it.id in consumed }
        if (notice == noticeAtCapture) notice = null
        if (draftRevision != null) consumedDraftRevision = draftRevision
        prune()
    }

    fun clear() {
        job.cancelChildren()
        uploads.clear()
        files = emptyList()
        drafts = emptyList()
        notice = null; consumedDraftRevision = null
        prune()
    }

    private fun holds(id: String) = files.any { it.id == id } || drafts.any { it.id == id }

    private fun clearFailureNotice() {
        if (notice == UploadFailedNotice && drafts.none { it.failed }) notice = null
    }

    private fun prune() {
        val present = (files.map { it.id } + drafts.map { it.id }).toSet()
        order.retainAll(present)
        thumbnails.keys.filterNot(present::contains).forEach(thumbnails::remove)
        undecodable.keys.filterNot(present::contains).forEach(undecodable::remove)
    }
}

internal class ComposerAttachmentStores(private val context: CoroutineContext) {
    private val stores = mutableMapOf<Any, ComposerAttachments>()
    private val holders = mutableMapOf<ComposerAttachments, Int>()

    fun get(key: Any, owner: String?): ComposerAttachments {
        stores.filterValues { it.owner != owner }.forEach { (other, store) -> stores.remove(other); holders.remove(store); store.clear() }
        return stores.getOrPut(key) { ComposerAttachments(context, owner) }
    }

    fun hold(store: ComposerAttachments) {
        holders[store] = (holders[store] ?: 0) + 1
    }

    fun release(key: Any, store: ComposerAttachments, keep: Boolean) {
        val left = (holders.remove(store) ?: 1) - 1
        if (left > 0) { holders[store] = left; return }
        if (keep) return
        if (stores[key] === store) stores.remove(key)
        store.clear()
    }

    fun clear() {
        stores.values.forEach(ComposerAttachments::clear)
        stores.clear()
        holders.clear()
    }
}

internal class ComposerAttachmentsModel : ViewModel() {
    val stores = ComposerAttachmentStores(viewModelScope.coroutineContext)
    override fun onCleared() = stores.clear()
}

@Composable internal fun rememberComposerAttachments(vm: AppViewModel, prefix: String, sessionKey: Any?): ComposerAttachments {
    val activity = LocalContext.current.findActivity()
    return rememberComposerAttachments(viewModel<ComposerAttachmentsModel>().stores, prefix to sessionKey, { vm.state.value.account?.contextScope }) {
        activity?.isChangingConfigurations == true
    }
}

@Composable internal fun rememberComposerAttachments(stores: ComposerAttachmentStores, key: Any, owner: () -> String?, changingConfigurations: () -> Boolean): ComposerAttachments {
    val store = remember(stores, key) { stores.get(key, owner()) }
    val latestChanging by rememberUpdatedState(changingConfigurations)
    DisposableEffect(stores, key, store) {
        stores.hold(store)
        onDispose { stores.release(key, store, keep = latestChanging()) }
    }
    return store
}
