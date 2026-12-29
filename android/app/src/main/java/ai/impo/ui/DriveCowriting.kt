package ai.impo.ui

import ai.impo.R
import ai.impo.appString
import ai.impo.client.DRIVE_RESOURCE
import ai.impo.client.DeliveredFile
import ai.impo.client.DriveDocumentKind
import ai.impo.client.DriveFileReference
import ai.impo.client.DriveItem
import ai.impo.client.DriveItemDetail
import ai.impo.client.DriveRules
import ai.impo.client.DriveTextBase
import ai.impo.client.DriveVersion
import ai.impo.client.DriveWriting
import ai.impo.client.driveItem
import ai.impo.data.AppViewModel
import ai.impo.data.DriveWritingSpace
import android.content.Context
import android.os.SystemClock
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.ActionMode
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer

internal const val DRIVE_DRAFT_INTERVAL_MS = 300L

internal fun driveDraftDue(lastWrite: Long?, now: Long): Boolean =
    lastWrite == null || now - lastWrite >= DRIVE_DRAFT_INTERVAL_MS

internal fun driveDocumentName(name: String): String? {
    val valid = DriveRules.validName(name) ?: return null
    val extension = valid.substringAfterLast('.', "").lowercase()
    return DriveRules.validName(if (extension in setOf("md", "markdown", "txt")) valid else "$valid.md")
}

internal fun editableDriveText(bytes: ByteArray, version: DriveVersion): String? {
    if (bytes.size > DriveWriting.MAX_BYTES || DriveWriting.hash(bytes) != version.sha256) return null
    val text = runCatching { Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString() }.getOrNull() ?: return null
    return text.takeIf { it.length <= DRIVE_SHOWN_CHARACTERS && DriveWriting.accepts(it) }
}

internal data class DriveEditing(val seed: DriveWriting, val text: String, val shown: DriveVersion?, val continued: Boolean = false)

internal fun DriveWriting.rowWritingStatus(saving: Boolean): String? = when {
    refusal != null -> appString(R.string.cowrite_not_saved)
    draft != null -> appString(R.string.cowrite_unfinished_short)
    unsaved != null -> appString(if (saving) R.string.common_saving else R.string.cowrite_kept_short)
    savedAsNew -> appString(R.string.cowrite_saved_new_short)
    else -> saved?.version?.merged?.let { if (it.keptBoth > 0) appString(R.string.cowrite_both_kept_short) else appString(R.string.cowrite_combined) }
}

private fun otherWriter(version: DriveVersion?, agent: String): String? = when {
    version?.impo == true -> agent
    else -> version?.author?.takeUnless { it.self }?.name?.takeIf { it.isNotBlank() }
}

@Composable internal fun DriveWritingEditor(
    vm: AppViewModel,
    space: DriveWritingSpace,
    editing: DriveEditing,
    latest: DriveVersion?,
    canComment: Boolean,
    agent: String,
    close: () -> Unit,
    discuss: ((String, Boolean) -> Unit)? = null,
) {
    var text by remember(editing) { mutableStateOf(editing.text) }
    val originalHash = remember(editing) { DriveWriting.hash(editing.text) }
    val basis = remember(editing) { editing.shown?.let { DriveTextBase(it.id, it.sha256) } }
    var lastWrite by remember(editing) { mutableStateOf<Long?>(null) }
    var failure by remember(editing) { mutableStateOf(false) }
    var discard by remember(editing) { mutableStateOf(false) }
    var closed by remember(editing) { mutableStateOf(false) }
    val changed = text != editing.text || editing.continued
    val blankNew = editing.seed.isNew && editing.seed.unsaved == null && text.isBlank()
    val canFinish = remember(text, blankNew) { blankNew || DriveWriting.accepts(text) }
    fun keep(): Boolean {
        if (closed || (text == editing.text && !editing.continued && lastWrite == null)) return true
        val entry = vm.driveWriting.item(space, editing.seed.key) ?: editing.seed
        val kept = runCatching { vm.driveWriting.put(space, entry.keep(text, basis, originalHash)) }.isSuccess
        if (kept) lastWrite = SystemClock.elapsedRealtime()
        failure = !kept
        return kept
    }
    fun closeEditor(save: Boolean): Boolean {
        if (save && !keep()) return false
        val entry = vm.driveWriting.item(space, editing.seed.key)
        val committed = runCatching {
            if (entry != null) vm.driveWriting.put(space, if (save && changed) entry.finish(if (blankNew) "" else text) else entry.closeEditor())
        }.isSuccess
        if (!committed) { failure = true; return false }
        closed = true
        close()
        if (save) vm.resumeDriveWriting()
        return true
    }
    val keepLatest by rememberUpdatedState { keep() }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(editing, lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) keepLatest() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); keepLatest() }
    }
    LaunchedEffect(text) {
        delay(DRIVE_DRAFT_INTERVAL_MS)
        keep()
    }
    fun cancel() { if (changed) discard = true else closeEditor(false) }
    val newer = latest?.takeUnless { it.id == editing.shown?.id || it.author?.self == true }
    val note = when {
        failure -> stringResource(R.string.drive_save_failed)
        !canFinish && text.isEmpty() -> stringResource(R.string.cowrite_empty)
        !canFinish -> stringResource(R.string.cowrite_too_long)
        newer != null && !editing.seed.isNew -> otherWriter(newer, agent)?.let { stringResource(R.string.cowrite_newer_named, it) }
            ?: stringResource(R.string.cowrite_newer)
        else -> null
    }
    DriveDocumentFrame(editing.seed.name, ::cancel, toolbar = {
        TextButton({ closeEditor(true) }, Modifier.testTag("drive.editor.done"), enabled = canFinish) { Text(stringResource(R.string.common_done)) }
    }, closeLabel = R.string.common_cancel, status = { note?.let { DriveWritingNotice(it) } }) {
        val selection = if (canFinish && discuss != null && !editing.seed.isNew) ({ quote: String, ask: Boolean ->
            if (closeEditor(true)) discuss(quote, ask)
        }) else null
        DriveNativeEditor(text = editing.text, focus = true, canComment = canComment, selection = selection,
            askTitle = stringResource(R.string.cowrite_ask, agent), commentTitle = stringResource(R.string.cowrite_comment)) {
            text = it
            if (driveDraftDue(lastWrite, SystemClock.elapsedRealtime())) keep()
        }
    }
    if (discard) AlertDialog(onDismissRequest = { discard = false }, title = { Text(stringResource(R.string.cowrite_discard_changes_question)) },
        confirmButton = { TextButton({ discard = false; closeEditor(false) }) { Text(stringResource(R.string.cowrite_discard_changes)) } },
        dismissButton = { TextButton({ discard = false }) { Text(stringResource(R.string.cowrite_keep_editing)) } })
}

@Composable private fun DriveNativeEditor(text: String, focus: Boolean, canComment: Boolean, selection: ((String, Boolean) -> Unit)?,
    askTitle: String, commentTitle: String, onEdit: (String) -> Unit) {
    val change by rememberUpdatedState(onEdit)
    val selected by rememberUpdatedState(selection)
    val showComment by rememberUpdatedState(canComment)
    val ask by rememberUpdatedState(askTitle)
    val comment by rememberUpdatedState(commentTitle)
    val ink = Ink.toArgb()
    AndroidView(factory = { context ->
        val editor = object : EditText(context) {
            private var requestsKeyboard = focus

            override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
                super.onWindowFocusChanged(hasWindowFocus)
                if (!hasWindowFocus || !requestsKeyboard) return
                requestsKeyboard = false
                requestFocus()
                post {
                    context.getSystemService(InputMethodManager::class.java)?.showSoftInput(this, InputMethodManager.SHOW_IMPLICIT)
                }
            }
        }
        editor.apply {
            gravity = Gravity.TOP or Gravity.START
            setBackgroundColor(android.graphics.Color.TRANSPARENT)
            setPadding(0, 0, 0, 0)
            setHorizontallyScrolling(false)
            isSingleLine = false
            minLines = 4
            setRawInputType(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT)
            setText(text)
            setSelection(length())
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(value: Editable?) { change(value?.toString().orEmpty()) }
            })
            customSelectionActionModeCallback = object : ActionMode.Callback {
                override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
                    onPrepareActionMode(mode, menu)
                    return true
                }
                override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean {
                    menu.removeGroup(101)
                    if (selected == null || !hasSelection()) return false
                    menu.add(101, 1, 0, ask)
                    if (showComment) menu.add(101, 2, 1, comment)
                    return true
                }
                override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
                    if (item.groupId != 101) return false
                    val from = minOf(selectionStart, selectionEnd)
                    val to = maxOf(selectionStart, selectionEnd)
                    val quote = this@apply.text?.takeIf { from >= 0 && to <= it.length && from < to }?.subSequence(from, to)?.toString()
                    if (!quote.isNullOrBlank()) {
                        mode.finish()
                        selected?.invoke(quote, item.itemId == 1)
                    }
                    return true
                }
                override fun onDestroyActionMode(mode: ActionMode) = Unit
            }
            if (focus) requestFocus()
        }
    }, modifier = Modifier.fillMaxSize().imePadding().padding(horizontal = 20.dp, vertical = 14.dp).testTag("drive.editor.text"),
        update = { it.setTextColor(ink) })
}

@Composable private fun DriveWritingNotice(message: String, action: Pair<Int, () -> Unit>? = null, discard: (() -> Unit)? = null) {
    Column(Modifier.fillMaxWidth().background(Sage).padding(horizontal = 18.dp, vertical = 6.dp).testTag("drive.document.status")) {
        Text(message, color = Muted, style = MaterialTheme.typography.bodySmall)
        if (action != null || discard != null) Row {
            action?.let { (title, run) ->
                TextButton(run, Modifier.testTag("drive.document.status.action")) { Text(stringResource(title)) }
            }
            discard?.let { run -> TextButton(run, Modifier.testTag("drive.document.status.discard")) { Text(stringResource(R.string.cowrite_discard)) } }
        }
    }
}

@Composable internal fun DriveItemViewer(vm: AppViewModel, itemId: String, initial: DriveItem?, label: String, scope: String,
    openChat: () -> Unit, close: () -> Unit, openFolder: (String) -> Unit, unavailable: (() -> Unit)? = null) {
    val account = vm.state.value.account?.takeIf { it.contextScope == scope } ?: return
    val space = DriveWritingSpace.of(account)
    val app by vm.state.collectAsStateWithLifecycle()
    val records by vm.driveWriting.state.collectAsStateWithLifecycle()
    val saving by vm.driveWriting.saving.collectAsStateWithLifecycle()
    val entry = records[space]?.let { items -> items[itemId] ?: items.values.firstOrNull { it.itemId == itemId } }
    val target = entry?.itemId ?: itemId
    val context = LocalContext.current
    var detail by remember(target) { mutableStateOf<DriveItemDetail?>(null) }
    var document by remember(target) { mutableStateOf<DriveDocument?>(null) }
    var exact by remember(target) { mutableStateOf<Pair<DriveVersion, String>?>(null) }
    var gone by remember(target) { mutableStateOf(false) }
    var failed by remember(target) { mutableStateOf(false) }
    var attempt by remember(target) { mutableIntStateOf(0) }
    var editor by remember(itemId) { mutableStateOf<DriveEditing?>(null) }
    var versions by remember(itemId) { mutableStateOf(false) }
    var discard by remember(itemId) { mutableStateOf(false) }
    var menu by remember(itemId) { mutableStateOf(false) }
    var storageFailed by remember(itemId) { mutableStateOf(false) }
    val kept = initial?.takeIf { it.id == target } ?: DriveRules.kept(app.drivePages, target)
    val item = detail?.item ?: kept
    val remoteVersion = item?.currentVersion
    val agent = app.profile.agentName

    suspend fun present(item: DriveItem) {
        val version = item.currentVersion ?: return
        val file = version.deliveredFile.copy(name = item.name)
        if (document?.file == file) return
        val stored = vm.downloadFile(file)
        val kind = DriveRules.documentKind(file)
        exact = if (kind == DriveDocumentKind.Markdown || kind == DriveDocumentKind.Text) {
            withContext(Dispatchers.IO) {
                if (version.sizeBytes <= DriveWriting.MAX_BYTES) editableDriveText(stored.readBytes(), version)?.let { version to it } else null
            }
        } else null
        document = DriveDocument(file, stored, kind)
    }

    suspend fun refresh() {
        if (entry?.isNew == true) return
        val source = vm.driveSource()?.takeIf { it.scope == scope } ?: return
        failed = false
        try {
            val found = source.client.driveItem(target)
            if (!source.current()) return
            if (found.item.isFolder) { close(); openFolder(target); return }
            gone = false
            detail = found
            present(found.item)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) {
            if (!source.current()) return
            if (driveItemGone(error)) {
                if (unavailable != null && editor == null && vm.driveWriting.item(space, itemId)?.hasLocalText != true) unavailable()
                else gone = true
            } else if (document == null) failed = true
        }
    }

    ShowsResource(vm, scope, DRIVE_RESOURCE, load = false)
    val loadLatest by rememberUpdatedState<suspend () -> Unit>({
        if (kept?.isFolder == false && document == null && entry?.isNew != true) {
            try { present(kept) } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) {}
        }
        refresh()
    })
    LaunchedEffect(vm, target, entry?.isNew, attempt) {
        merge(flowOf(Unit), vm.driveChanges).collectLatest { loadLatest() }
    }

    val own = entry?.answered(remoteVersion)
    val answeredText = remember(own) {
        own?.text?.takeIf { it.length <= DRIVE_SHOWN_CHARACTERS && DriveWriting.hash(it) == own.version.sha256 }
    }
    val local = entry?.unsaved ?: answeredText
    val verified = exact?.takeIf { it.first.id == remoteVersion?.id }
    val name = item?.name ?: entry?.name ?: label
    val canDiscuss = item != null && !gone && entry?.isNew != true
    val canComment = app.groupChat && !app.groupWaiting
    val canEdit = (!gone || entry?.hasLocalText == true) && (entry?.draft != null || local != null || verified != null)
    fun edit() {
        val text = entry?.draft ?: local ?: verified?.second ?: return
        val seed = entry ?: item?.let { DriveWriting(it.id, it.name, it.parentId) } ?: return
        editor = DriveEditing(seed, text, own?.version ?: verified?.first ?: remoteVersion, entry?.draft != null)
    }
    fun discuss(quote: String?, ask: Boolean) {
        if (!canDiscuss) return
        val writing = vm.driveWriting.item(space, itemId)
        val version = (writing?.answered(remoteVersion)?.version ?: remoteVersion)?.id.takeUnless { writing?.hasLocalText == true }
        if (vm.discussDriveFile(scope, DriveFileReference(target, version, name), quote, ask)) { close(); openChat() }
    }
    fun updateWriting(change: (DriveWriting) -> DriveWriting) {
        val writing = vm.driveWriting.item(space, itemId) ?: return
        storageFailed = runCatching { vm.driveWriting.put(space, change(writing)) }.isFailure
        if (!storageFailed) vm.resumeDriveWriting()
    }
    val refusal = entry?.refusal
    val merge = own?.version?.merged
    val onto = own?.version?.baseVersionId?.let { base -> detail?.versions?.firstOrNull { it.id == base } }
    val writer = otherWriter(onto, agent)
    val status = when {
        storageFailed -> stringResource(R.string.drive_save_failed)
        refusal?.conflict != null -> stringResource(R.string.cowrite_conflict)
        refusal != null -> refusal.message ?: stringResource(R.string.cowrite_refused)
        entry?.draft != null && editor == null -> stringResource(R.string.cowrite_unfinished)
        entry?.unsaved != null -> stringResource(if ((space to entry.key) in saving) R.string.common_saving else R.string.cowrite_kept)
        entry?.savedAsNew == true -> stringResource(R.string.cowrite_saved_new)
        merge != null && merge.keptBoth > 0 -> if (writer != null) stringResource(R.string.cowrite_same_named, writer, merge.keptBoth)
            else stringResource(R.string.cowrite_same, merge.keptBoth)
        merge != null -> if (writer == null) stringResource(R.string.cowrite_combined) else stringResource(R.string.cowrite_combined_named, writer)
        gone -> stringResource(R.string.drive_file_gone)
        else -> null
    }
    val action: Pair<Int, () -> Unit>? = when {
        refusal?.conflict != null -> R.string.cowrite_use_mine to { updateWriting { it.replace() } }
        refusal != null -> R.string.common_try_again to { updateWriting { it.retry() } }
        entry?.draft != null -> R.string.common_continue to ::edit
        entry?.unsaved != null && (space to entry.key) !in saving -> R.string.common_try_again to vm::resumeDriveWriting
        else -> null
    }
    val canDiscard = entry?.let { it.refusal != null || it.draft != null || it.isNew && it.hasLocalText } == true
    DriveDocumentFrame(name, close, toolbar = {
        if (canEdit) TextButton(::edit, Modifier.testTag("drive.document.edit")) { Text(stringResource(R.string.cowrite_edit)) }
        Box {
            IconButton({ menu = true }, Modifier.testTag("drive.document.menu"), enabled = canDiscuss || (!gone && document != null)) {
                Icon(ImpoIcons.Ellipsis, stringResource(R.string.drive_more_actions, name))
            }
            DropdownMenu(menu, { menu = false }, containerColor = Paper) {
                if (canDiscuss) {
                    DriveMenuItem(stringResource(R.string.cowrite_ask, agent), ImpoIcons.Sparkles, "drive.document.ask") { menu = false; discuss(null, true) }
                    if (canComment) DriveMenuItem(stringResource(R.string.cowrite_comment), ImpoIcons.MessageCircle, "drive.document.comment") { menu = false; discuss(null, false) }
                    DriveMenuItem(stringResource(R.string.drive_versions), ImpoIcons.History, "drive.document.versions") { menu = false; versions = true }
                }
                document?.takeIf { !gone && (own == null || it.file.fileId == own.version.fileId) }?.let { file -> DriveMenuItem(stringResource(R.string.common_share), ImpoIcons.Share, "drive.document.share") {
                    menu = false
                    shareDriveFile(context, file)
                } }
            }
        }
    }, status = { status?.let { DriveWritingNotice(it, action, if (canDiscard) ({ discard = true }) else null) } }) {
        val shown = document
        when {
            local != null && (shown == null || shown.kind == DriveDocumentKind.Markdown || shown.kind == DriveDocumentKind.Text) -> {
                val markdown = (shown?.kind ?: DriveRules.documentKind(DeliveredFile("", name, "", 0))) == DriveDocumentKind.Markdown
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(22.dp)) {
                    if (markdown) RichResponse(local, showActions = false)
                    else SelectionContainer { Text(local, style = MaterialTheme.typography.bodyLarge) }
                }
            }
            entry?.draft != null && shown == null -> Text(stringResource(R.string.cowrite_unfinished), color = Muted)
            gone -> Text(stringResource(R.string.drive_file_gone), Modifier.testTag("drive.link.gone"), color = Muted)
            shown != null -> DriveDocumentBody(shown)
            failed -> SecondaryCapsule(stringResource(R.string.common_try_again), { attempt++ }, fill = false)
            else -> ImpoLoadingIndicator(Modifier.size(28.dp))
        }
    }
    if (versions && item != null) DriveVersionsSheet(vm, item, agent, close = { versions = false }) { attempt++ }
    editor?.let { editing ->
        DriveWritingEditor(vm, space, editing, remoteVersion, canComment, agent, close = { editor = null },
            discuss = if (canDiscuss) ({ quote, ask -> discuss(quote, ask) }) else null)
    }
    if (discard) AlertDialog(onDismissRequest = { discard = false }, title = { Text(stringResource(R.string.cowrite_discard_text)) },
        confirmButton = { TextButton({ discard = false; updateWriting { it.discard() }; if (entry?.isNew == true) close() }) {
            Text(stringResource(R.string.cowrite_discard))
        } }, dismissButton = { TextButton({ discard = false }) { Text(stringResource(R.string.common_cancel)) } })
}

@Composable internal fun DriveChatFile(file: DriveFileReference, modifier: Modifier = Modifier, remove: (() -> Unit)? = null) {
    val links = LocalDriveLinks.current
    val name = file.name ?: stringResource(R.string.drive_title)
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        AssistChip(onClick = { links?.open?.invoke(ai.impo.client.DriveLink(file.itemId), name) }, label = {
            Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }, leadingIcon = { Icon(ImpoIcons.FileText, null, Modifier.size(16.dp)) },
            modifier = Modifier.widthIn(max = 250.dp).testTag("chat.driveFile"))
        if (remove != null) IconButton(remove, Modifier.testTag("chat.input.file.remove")) {
            Icon(ImpoIcons.X, stringResource(R.string.cowrite_remove_file), Modifier.size(16.dp))
        }
    }
}

@Composable internal fun DriveChangeCard(file: DriveFileReference, author: String?) {
    val name = file.name ?: stringResource(R.string.drive_title)
    val links = LocalDriveLinks.current
    val created = file.change == "created"
    val label = if (author == null) stringResource(if (created) R.string.cowrite_you_started else R.string.cowrite_you_changed, name)
        else stringResource(if (created) R.string.cowrite_person_started else R.string.cowrite_person_changed, author, name)
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        AssistChip(onClick = { links?.open?.invoke(ai.impo.client.DriveLink(file.itemId), name) },
            label = { Text(label, maxLines = 2, overflow = TextOverflow.Ellipsis) },
            modifier = Modifier.testTag("chat.message.fileChange"))
    }
}
