package ai.impo.ui

import ai.impo.R
import ai.impo.appString
import ai.impo.client.ApiException
import ai.impo.client.DeviceNote
import ai.impo.client.DeviceNotePart
import ai.impo.data.AppState
import ai.impo.data.AppViewModel
import ai.impo.nativebridge.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.*

@Composable internal fun NotesChoice(vm: AppViewModel, state: AppState) {
    val login = state.account ?: return
    if (state.familyOnly || state.activeFamily != null) return
    val shelf by PhoneRewindStore.shelf.collectAsStateWithLifecycle()
    val context = LocalContext.current.applicationContext
    val account = NativeBridge.accountFor(login.id) ?: return
    if (shelf.owner != login.id) return
    val store = remember(account.captureSession) { PhoneRewindStore(context, account) }
    val policy = shelf.notes
    val ai = state.profile.aiConsent == true
    val network by vm.networkAvailable.collectAsStateWithLifecycle()
    var review by remember(login.contextScope) { mutableStateOf(false) }
    var expanded by remember(login.contextScope) { mutableStateOf(false) }
    var saving by remember(login.contextScope) { mutableStateOf(false) }
    fun choose(on: Boolean) {
        if (!store.current() || saving) return
        saving = true
        NativeBridge.scope.launch {
            try {
                store.chooseNotes(on)
            } catch (_: Exception) {
                store.reportStorageFailure()
            } finally {
                withContext(Dispatchers.Main) { saving = false; expanded = false }
            }
        }
    }
    VisibleLaunchedEffect(store, ai) { PhoneNotesWorker.enqueue(store) }
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(appString(R.string.phone_notes), style = MaterialTheme.typography.titleMedium, color = Ink)
        if (policy.unavailable) Text(appString(R.string.phone_notes_unavailable), color = Muted)
        when {
            policy.revoke != null -> {
                Text(appString(R.string.phone_notes_revoking), color = Muted)
                TextButton({ PhoneNotesWorker.enqueue(store, replace = true) }) { Text(appString(R.string.common_retry)) }
            }
            policy.grant != null || policy.request != null -> {
                Text(appString(when {
                    policy.request != null -> R.string.phone_notes_pending
                    !ai -> R.string.phone_local_only
                    else -> R.string.phone_notes_active
                }), color = Muted)
                if (policy.grant != null && ai && (network == false || policy.unavailable))
                    Text(appString(R.string.phone_notes_offline), color = Muted)
                if (policy.request != null || policy.unavailable)
                    TextButton({ PhoneNotesWorker.enqueue(store, replace = true) }) { Text(appString(R.string.common_retry)) }
                TextButton({ choose(false) }, enabled = !saving) { Text(appString(R.string.phone_disable_notes)) }
            }
            policy.localOnly && !expanded -> {
                Text(appString(R.string.phone_local_only), color = Muted)
                TextButton({ expanded = true }) { Text(appString(R.string.phone_enable_notes)) }
            }
            else -> {
                Text(appString(R.string.phone_notes_disclosure), color = Muted, style = MaterialTheme.typography.bodyMedium)
                PrimaryCapsule(appString(if (ai) R.string.phone_enable_notes else R.string.ai_consent_review),
                    { if (ai) choose(true) else review = true }, enabled = !saving && !policy.unavailable)
                TextButton({ choose(false) }, enabled = !saving) { Text(appString(R.string.phone_local_only)) }
                if (policy.unavailable) TextButton({ PhoneNotesWorker.enqueue(store, replace = true) }) { Text(appString(R.string.common_retry)) }
            }
        }
        if (saving) ImpoLoadingIndicator()
        if (shelf.error) ErrorNotice(appString(R.string.phone_files_error))
    }
    if (review && !ai) PhoneDialog({ if (!saving) review = false }) {
        AiDisclosurePrompt(saving, state.errors["profile"], allow = {
            if (!saving && store.current()) {
                saving = true
                vm.setAiConsent(true) { saved -> saving = false; if (saved) review = false }
            }
        }, notNow = { review = false })
    }
}

internal fun DeviceNote.statusText() = appString(when {
    transcriptionIncomplete -> R.string.phone_notes_missing
    status == "recording" -> R.string.phone_notes_live
    status == "ended" -> R.string.phone_notes_wait
    status == "summarizing" -> R.string.rewind_preparing_the_summary
    status == "empty" -> R.string.rewind_no_speech_was_detected
    status == "summarized" -> R.string.rewind_summary_ready
    status == "stopped" -> R.string.phone_notes_stopped
    else -> R.string.rewind_summary_couldnt_be_completed_open
})

internal class NoteIndex {
    var rows by mutableStateOf(listOf<DeviceNote>())
    var cursor by mutableStateOf<String?>(null)
    var error by mutableStateOf(false)
    var loading by mutableStateOf(false)
    var request by mutableIntStateOf(0)
    var more = false
    var pages = 1
    fun load(next: Boolean = false) {
        more = next
        request++
    }
}

@Composable internal fun rememberNoteIndex(store: PhoneRewindStore?, policy: NotePolicy, selected: String?): NoteIndex {
    val index = remember(store) { NoteIndex() }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    VisibleLaunchedEffect(store, index.request, policy.unavailable, policy.removed, selected, lifecycle) {
        if (store == null || selected != null) return@VisibleLaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            var wait = 8_000L
            while (store.current()) {
                val cursor = if (index.more) index.cursor else null
                index.loading = true
                try {
                    val notes = mutableListOf<DeviceNote>()
                    var next = cursor
                    var loaded = if (cursor == null) 0 else index.pages
                    do {
                        val page = store.account.api.notesPage(next)
                        if (!store.current()) return@repeatOnLifecycle
                        notes += page.sessions.onEach {
                            require(UUID.fromString(it.sessionId).toString() == it.sessionId)
                            Instant.parse(it.startedAt)
                        }
                        loaded++
                        next = page.nextCursor?.takeUnless { it == next }
                    } while (next != null && loaded < index.pages)
                    if (cursor != null) {
                        notes.addAll(0, index.rows)
                    }
                    index.rows = notes.distinctBy { it.sessionId }.filterNot { it.sessionId in policy.removed }
                    index.cursor = next
                    index.pages = loaded
                    index.more = false
                    index.error = false
                    wait = if (notes.any { it.status in activeStates }) 10_000L else 45_000L
                } catch (failure: Exception) {
                    currentCoroutineContext().ensureActive()
                    index.error = failure !is ApiException || failure.statusCode != 404
                    if (!index.error || policy.unavailable) break
                    wait = minOf(wait * 2, 120_000L)
                } finally {
                    index.loading = false
                }
                delay(wait)
            }
        }
    }
    return index
}

private val activeStates = setOf("recording", "ended", "summarizing")

@Composable internal fun NoteTabs(section: String, choose: (String) -> Unit) {
    SegmentedControl(listOf("summary" to appString(R.string.phone_summary_tab), "transcript" to appString(R.string.rewind_transcript)),
        section, Modifier.padding(horizontal = RewindInset).heightIn(min = 52.dp).selectableGroup(),
        tag = { "phone.section.$it" }, choose = choose)
}

@Composable internal fun NoteContent(store: PhoneRewindStore, id: String, initial: DeviceNote?, local: PhoneRewind?,
    policy: NotePolicy, transcript: Boolean, close: () -> Unit) {
    var current by remember(id) { mutableStateOf(initial) }
    var parts by remember(id) { mutableStateOf(emptyList<DeviceNotePart>()) }
    var pages by remember(id) { mutableIntStateOf(1) }
    var cursor by remember(id) { mutableStateOf<String?>(null) }
    var loadedVersion by remember(id) { mutableStateOf<String?>(null) }
    var loadedPages by remember(id) { mutableIntStateOf(0) }
    var refresh by remember(id) { mutableIntStateOf(0) }
    var error by remember(id) { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    val sent = local == null || local.note?.registered == true || initial != null
    val removed = id in policy.removed
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    VisibleLaunchedEffect(store, id, sent, removed, transcript, pages, refresh, lifecycle) {
        if (!sent || removed) return@VisibleLaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            var wait = 7_000L
            while (store.current()) {
                loading = true
                try {
                    val note = store.account.api.deviceNote(id)
                    if (!store.current()) break
                    current = note
                    if (transcript && (loadedVersion != note.updatedAt || pages > loadedPages)) {
                        val append = loadedVersion == note.updatedAt && cursor != null
                        val lines = if (append) parts.toMutableList() else mutableListOf()
                        var next = if (append) cursor else null
                        var count = if (append) loadedPages else 0
                        do {
                            val page = store.account.api.noteParts(id, next)
                            if (!store.current()) return@repeatOnLifecycle
                            lines += page.parts.filter { it.text.isNotBlank() && !it.failed }
                            next = page.nextCursor?.takeUnless { it == next }
                            count++
                        } while (next != null && count < pages)
                        parts = lines.distinctBy { it.partId }
                        cursor = next
                        loadedPages = count
                        pages = count
                        loadedVersion = note.updatedAt
                    }
                    error = false
                    wait = if (note.status in activeStates) 7_000L else 10_000L
                } catch (failure: Exception) {
                    currentCoroutineContext().ensureActive()
                    if (failure is ApiException && failure.statusCode == 404 && !policy.unavailable && failure.code == "not_found") {
                        withContext(Dispatchers.IO) {
                            runCatching { if (store.current()) store.noteGone(id) }.onFailure { store.reportStorageFailure() }
                        }
                        current = null
                        parts = emptyList()
                        break
                    }
                    error = true
                    wait = minOf(wait * 2, 120_000L)
                } finally {
                    loading = false
                }
                delay(wait)
            }
        }
    }
    val note = current
    val pending = local?.note
    if (removed) {
        Text(appString(if (id in policy.deletes) R.string.phone_cloud_removing else R.string.phone_note_gone), color = Muted)
        return
    }
    val heading: @Composable () -> Unit = {
        if (local == null && initial != null) Text(shortDate(initial.startedAt), color = Muted)
        if (note != null) {
            note.title?.takeIf(String::isNotBlank)?.let { Text(it, style = MaterialTheme.typography.titleLarge) }
            Text(note.statusText(), color = Muted, style = MaterialTheme.typography.bodyMedium)
        }
        if (pending != null && !pending.ended) {
            val message = when {
                pending.stopped || policy.grant != pending.grant -> R.string.phone_notes_stopped
                policy.unavailable || pending.waiting || error -> R.string.phone_notes_offline
                local.end != null && note?.status == "recording" -> R.string.phone_notes_wait
                note == null -> R.string.phone_queued
                else -> null
            }
            if (message != null) Text(appString(message), color = Muted)
        }
        if (error || pending?.waiting == true) ErrorNotice(appString(R.string.phone_notes_error)) {
            PhoneNotesWorker.enqueue(store, replace = true)
            refresh++
        }
        if (!transcript) note?.summary?.takeIf(String::isNotBlank)?.let {
            SelectionContainer { Text(it, style = MaterialTheme.typography.bodyLarge) }
        }
        if (loading && (note == null || transcript && parts.isEmpty())) ImpoLoadingIndicator()
    }
    val remove: @Composable () -> Unit = {
        TextButton({ confirm = true }) { Text(appString(R.string.phone_delete_note), color = LocalImpoColors.current.destructive) }
    }
    if (local != null) {
        heading()
        remove()
    } else key(transcript) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(RewindInset), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            item { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) { heading() } }
            if (transcript) {
                if (!loading && !error && parts.isEmpty() && cursor == null && note?.status != "empty")
                    item { Text(appString(R.string.rewind_no_transcription_is_available_yet), color = Muted) }
                items(parts, key = { it.partId }) { part ->
                    Text(elapsedTime(note?.startedAt ?: part.startedAt, part.startedAt), color = Muted, style = MaterialTheme.typography.labelMedium)
                    SelectionContainer { Text(part.text, style = MaterialTheme.typography.bodyLarge) }
                }
                if (cursor != null) item {
                    TextButton({ pages = loadedPages + 1; refresh++ }, enabled = !loading) { Text(appString(R.string.phone_more_text)) }
                }
            }
            item { remove() }
        }
    }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false }, title = { Text(appString(R.string.phone_delete_note)) },
        text = { Text(appString(R.string.phone_delete_note_detail)) },
        confirmButton = { TextButton({
            confirm = false
            NativeBridge.scope.launch {
                try {
                    store.removeNote(id)
                    if (local == null) withContext(Dispatchers.Main) { close() }
                } catch (_: Exception) {
                    store.reportStorageFailure()
                }
            }
        }) { Text(appString(R.string.common_delete)) } },
        dismissButton = { TextButton({ confirm = false }) { Text(appString(R.string.common_cancel)) } })
}

@Composable internal fun CloudNoteDetail(store: PhoneRewindStore, initial: DeviceNote, policy: NotePolicy, close: () -> Unit) {
    var section by rememberSaveable { mutableStateOf("summary") }
    PhoneDialog(close) {
        PageHeader(appString(R.string.common_rewind), back = close)
        NoteTabs(section) { section = it }
        NoteContent(store, initial.sessionId, initial, null, policy, section == "transcript", close)
    }
}
