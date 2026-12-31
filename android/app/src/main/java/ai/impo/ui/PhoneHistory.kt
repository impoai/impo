package ai.impo.ui

import ai.impo.R
import ai.impo.appString
import ai.impo.client.DeviceNote
import ai.impo.data.AppState
import ai.impo.data.AppViewModel
import ai.impo.nativebridge.*
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.io.File
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.*

internal class PhoneEntry(val id: String, val start: Long, val record: PhoneRewind?, val note: DeviceNote?)

internal class PhoneHistory(val items: List<PhoneEntry>, val index: NoteIndex, val error: Boolean, val deleting: Boolean,
    val retry: () -> Unit, val open: (String) -> Unit)

@Composable internal fun rememberPhoneHistory(vm: AppViewModel, state: AppState): PhoneHistory {
    val shelf by PhoneRewindStore.shelf.collectAsStateWithLifecycle()
    val owner = state.account?.id
    val allowed = owner != null && shelf.owner == owner && state.activeFamily == null && !state.familyOnly
    val context = LocalContext.current.applicationContext
    val account = if (allowed) NativeBridge.accountFor(checkNotNull(owner)) else null
    val store = remember(account?.captureSession) { account?.let { PhoneRewindStore(context, it) } }
    var selected by rememberSaveable(state.account?.contextScope) { mutableStateOf<String?>(null) }
    val index = rememberNoteIndex(store, shelf.notes, selected)
    val rows = remember(store, shelf.items, index.rows, shelf.notes.removed) {
        val notes = index.rows.filterNot { it.sessionId in shelf.notes.removed }.associateBy { it.sessionId }.toMutableMap()
        val entries = shelf.items.filter { store != null }.map { record ->
            PhoneEntry(record.id, record.start, record, notes.remove(record.id))
        }
        (entries + notes.values.map { PhoneEntry(it.sessionId, Instant.parse(it.startedAt).toEpochMilli(), null, it) })
            .sortedByDescending { it.start }
    }
    val entry = rows.firstOrNull { it.id == selected }
    if (entry != null && store != null && LocalTabVisible.current) key(store, entry.id) {
        if (entry.record != null) PhoneDetail(store, entry.record, entry.note, shelf.notes, vm) { selected = null }
        else CloudNoteDetail(store, checkNotNull(entry.note), shelf.notes) { selected = null }
    }
    LaunchedEffect(entry, selected) { if (selected != null && entry == null) selected = null }
    return PhoneHistory(rows.filter { it.record?.stage != PhoneStage.CAPTURING }, index, allowed && shelf.error,
        allowed && shelf.notes.deletes.isNotEmpty(), {
            if (store?.current() == true) {
                PhoneRewindWorker.enqueue(context, store.account.accountId)
                PhoneNotesWorker.enqueue(store, replace = true)
            }
        }) { selected = it }
}

internal fun LazyListScope.phoneRows(history: PhoneHistory) {
    if (history.error) item { ErrorNotice(appString(R.string.phone_files_error), history.retry) }
    if (history.deleting) item { ErrorNotice(appString(R.string.phone_cloud_removing), history.retry) }
    items(history.items, key = { "phone-" + it.id }) { entry ->
        val record = entry.record
        val note = entry.note
        if (record == null && note != null) {
            val source = appString(when (note.source) {
                "watch" -> R.string.phone_source_watch
                "desktop" -> R.string.phone_source_desktop
                else -> R.string.phone_source_phone
            })
            val caption = listOfNotNull(shortDate(note.startedAt), recordingDuration(note.startedAt, note.endedAt), source).joinToString(" · ")
            RewindRow(ImpoIcons.BookOpen, note.title ?: appString(R.string.common_rewind), caption,
                note.summary?.takeIf(String::isNotBlank) ?: note.statusText(), Modifier.padding(bottom = 8.dp),
                onClick = { history.open(note.sessionId) })
            return@items
        }
        if (record == null) return@items
        val start = phoneTime(record.start)
        val span = recordingDuration(start, record.end?.let(::phoneTime))
        val caption = listOfNotNull(shortDate(start), span).joinToString(" · ")
        val language = phoneLanguageTitle(record.language, LocalContext.current.resources.configuration.locales[0])
        val summary = when {
            record.deleting -> null
            note != null -> note.statusText()
            record.note?.stopped == true -> appString(R.string.phone_notes_stopped)
            record.note?.upload == true -> appString(R.string.phone_queued)
            record.copies.any { it.summary && it.stage == CopyStage.FAILED } -> appString(R.string.rewind_summary_couldnt_be_completed_open)
            record.copies.any { it.summary && it.pending && !it.removing } -> appString(R.string.rewind_preparing_the_summary)
            record.summaries.isNotEmpty() -> appString(R.string.rewind_summary_ready)
            else -> null
        }
        RewindRow(ImpoIcons.AudioLines, if (record.deleting) appString(R.string.phone_removing) else note?.title ?: language, caption,
            listOfNotNull(phoneStatus(record), summary).joinToString(" · "), Modifier.padding(bottom = 8.dp).testTag("phone.record." + record.id),
            onClick = { history.open(record.id) })
    }
    val index = history.index
    if (index.loading && history.items.isEmpty()) item { ImpoLoadingIndicator() }
    if (index.error) item { ErrorNotice(appString(R.string.phone_notes_error)) { index.load(index.more) } }
    if (index.cursor != null) item {
        TextButton({ index.load(true) }, enabled = !index.loading) { Text(appString(R.string.rewind_earlier_rewinds)) }
    }
}

private fun phoneStatus(item: PhoneRewind): String = when {
    item.deleting -> appString(R.string.phone_pending_delete)
    item.stage == PhoneStage.REPAIR -> appString(R.string.phone_repair)
    item.stage == PhoneStage.EMPTY -> appString(R.string.phone_empty)
    item.stage == PhoneStage.MODEL || item.stage == PhoneStage.CAPTURING && item.liveStage == PhoneStage.MODEL -> appString(R.string.phone_model)
    item.stage == PhoneStage.UNSUPPORTED || item.stage == PhoneStage.CAPTURING && item.liveStage == PhoneStage.UNSUPPORTED -> appString(R.string.phone_unsupported)
    item.stage == PhoneStage.FAILED -> appString(R.string.phone_failed, item.processed, item.count)
    item.stage == PhoneStage.SILENT -> appString(R.string.rewind_no_speech_was_detected)
    item.stage == PhoneStage.READY -> appString(R.string.phone_transcribed)
    else -> appString(R.string.phone_progress, item.processed, item.count)
}

@Composable internal fun PhoneDialog(close: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Surface(Modifier.fillMaxSize(), color = Paper, contentColor = Ink) {
            Column(Modifier.fillMaxSize().safeDrawingPadding(), content = content)
        }
    }
}

private data class PhoneLine(val id: String, val clip: PhoneClip?, val text: String)
private data class PhoneReading(val lines: List<PhoneLine>, val error: Boolean)

private class PhoneTextReader {
    private val cache = ConcurrentHashMap<File, String>()

    suspend fun read(store: PhoneRewindStore, record: PhoneRewind, clips: List<PhoneClip>, summary: Boolean): PhoneReading {
        val lines = mutableListOf<PhoneLine>()
        var error = false
        var loaded = 0
        fun append(id: String, clip: PhoneClip?, file: File, expected: Boolean) {
            val text = try {
                cache[file] ?: if (file.isFile) file.readText().also { cache[file] = it } else null
            } catch (_: Exception) {
                error = true
                null
            }
            if (text == null) {
                if (expected) error = true
                return
            }
            loaded++
            if (text.isNotBlank()) lines += PhoneLine(id, clip, text)
        }
        if (summary) {
            for (part in record.summaries) {
                currentCoroutineContext().ensureActive()
                append(part.id, clips.getOrNull(part.first), store.summary(record.id, part.id), true)
            }
        } else {
            val complete = record.stage == PhoneStage.READY || record.stage == PhoneStage.SILENT
            for (clip in clips) {
                currentCoroutineContext().ensureActive()
                if (record.work && loaded >= record.processed) break
                append(clip.id, clip, clip.textFile(record.transcript), complete)
            }
            if (loaded < record.processed || complete && clips.size != record.count) error = true
        }
        return PhoneReading(lines, error)
    }
}

@Composable private fun PhoneDetail(store: PhoneRewindStore, record: PhoneRewind, initial: DeviceNote?, policy: NotePolicy, vm: AppViewModel, close: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var confirm by remember { mutableStateOf<PhoneAction?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    var unconfirmed by remember { mutableStateOf(false) }
    var language by remember(record.language) { mutableStateOf(record.language) }
    var section by rememberSaveable { mutableStateOf("summary") }
    val summary = section == "summary"
    val online by vm.networkAvailable.collectAsStateWithLifecycle()
    var reload by remember { mutableIntStateOf(0) }
    val audioAttention = record.copies.any { !it.summary && it.stage != CopyStage.SYNCED }
    var audio by rememberSaveable(audioAttention) { mutableStateOf(audioAttention) }
    var clips by remember(record.count, reload) { mutableStateOf<List<PhoneClip>?>(null) }
    val reader = remember(record.transcript, reload) { PhoneTextReader() }
    var reading by remember(reader, section, record.count) { mutableStateOf<PhoneReading?>(null) }
    val transcriptList = rememberLazyListState()
    val summaryList = rememberLazyListState()
    fun act(action: PhoneAction) {
        if (busy) return
        busy = true
        error = false
        unconfirmed = false
        scope.launch {
            try {
                withContext(Dispatchers.IO) { store.act(context, record.id, action, language) }
                if (action == PhoneAction.DELETE || action == PhoneAction.DELETE_LOCAL) close()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: UnconfirmedPhoneAudio) {
                unconfirmed = true
            } catch (_: Exception) {
                error = true
            } finally {
                busy = false
            }
        }
    }
    LaunchedEffect(record.count, record.deleting, reload) {
        if (record.deleting) return@LaunchedEffect
        try {
            clips = withContext(Dispatchers.IO) { store.clips(record.id) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            clips = emptyList()
            error = true
        }
    }
    LaunchedEffect(reader, clips, section, record.processed, record.stage, record.summaries, record.deleting) {
        val saved = clips ?: return@LaunchedEffect
        if (record.deleting) return@LaunchedEffect
        reading = withContext(Dispatchers.IO) { reader.read(store, record, saved, summary) }
    }
    PhoneDialog(close) {
        PageHeader(appString(R.string.common_rewind), back = close, actions = {
            if (!record.deleting && record.end != null) GlassCircleButton(ImpoIcons.Trash2, appString(R.string.common_delete),
                { confirm = PhoneAction.DELETE }, enabled = !busy)
        })
        val player = if (record.end != null && record.count > 0 && !record.deleting)
            rememberRewindPlayer(record.id, store.account.captureSession, null,
                { withContext(Dispatchers.IO) { store.playlist(record) } }, { error = true }) else null
        if (!record.deleting) NoteTabs(section) { section = it }
        val content = reading
        val lines = content?.lines.orEmpty()
        if (error || content?.error == true) ErrorNotice(appString(R.string.phone_files_error)) { error = false; reload++ }
        if (unconfirmed) ErrorNotice(appString(R.string.phone_keep_unconfirmed))
        LazyColumn(Modifier.weight(1f).fillMaxWidth().frostedScrollEdges(), state = if (summary) summaryList else transcriptList,
            contentPadding = PaddingValues(RewindInset), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(shortDate(phoneTime(record.start)), Modifier.weight(1f), color = Ink, style = MaterialTheme.typography.titleMedium)
                    if (record.canShare) TextButton(onClick = { audio = !audio }, modifier = Modifier.testTag("phone.audio.options")) {
                        Text(appString(R.string.phone_audio))
                        Icon(if (audio) ImpoIcons.ChevronDown else ImpoIcons.ChevronRight, null, Modifier.size(18.dp))
                    }
                }
                if (record.deleting || !summary) {
                    val blank = record.stage == PhoneStage.READY && content != null && !content.error && lines.isEmpty()
                    Text(if (blank) appString(R.string.rewind_no_speech_was_detected) else phoneStatus(record),
                        color = Muted, style = MaterialTheme.typography.bodyMedium)
                }
                if (!record.deleting && !summary) {
                    record.stoppedBy?.let { name -> RewindStop.entries.find { it.name == name }?.message }
                        ?.let { Text(it, color = Muted) }
                    if (record.hadGap) Text(appString(R.string.phone_gap), color = Muted)
                }
            }
            if (record.deleting) item {
                SecondaryCapsule(appString(R.string.common_retry), { act(PhoneAction.DELETE) }, enabled = !busy)
            } else {
                if (summary && (record.summaries.isEmpty() || record.copies.any { it.summary })) item {
                    PaperCard {
                        if (record.note != null) {
                            if (record.note.upload && online == false) Text(appString(R.string.phone_notes_offline), color = Muted)
                            NoteContent(store, record.id, initial, record, policy, false, close)
                        } else if (record.copies.any { it.summary }) {
                            PhonePermission(record, summary = true, enabled = !busy, confirm = { confirm = it },
                                retry = { act(PhoneAction.RETRY_CLOUD) })
                        } else if (record.summaries.isEmpty()) {
                            Text(appString(R.string.phone_notes_local), color = Muted)
                        }
                        if (record.stage != PhoneStage.READY) {
                            Text(phoneStatus(record), color = Muted)
                            TextButton(onClick = { section = "transcript" }) { Text(appString(R.string.rewind_transcript)) }
                        }
                        if (busy) ImpoLoadingIndicator()
                    }
                }
                if (record.canShare && audio) item {
                    PaperCard {
                        PhonePermission(record, summary = false, enabled = !busy,
                            confirm = { confirm = it }, retry = { act(PhoneAction.RETRY_CLOUD) })
                        if (record.canKeepSyncedAudio) {
                            TextButton(onClick = { confirm = PhoneAction.DELETE_LOCAL }, enabled = !busy) {
                                Text(appString(R.string.phone_delete_local), color = LocalImpoColors.current.destructive)
                            }
                            if (busy) ImpoLoadingIndicator()
                        }
                    }
                }
                if (!summary && record.end != null && !record.work && record.copies.none { it.summary } &&
                    record.stage !in setOf(PhoneStage.READY, PhoneStage.EMPTY)) item {
                    if (record.stage != PhoneStage.SILENT) {
                        PhoneLanguagePicker(language, locked = record.processed > 0) { language = it }
                        SecondaryCapsule(appString(R.string.phone_retry), { act(PhoneAction.RETRY_LOCAL) }, enabled = !busy)
                    }
                    if (record.previous != null)
                        TextButton(onClick = { act(PhoneAction.RESTORE) }, enabled = !busy) { Text(appString(R.string.phone_restore)) }
                }
                if (content == null) item { ImpoLoadingIndicator() }
                if (summary && record.summaries.isNotEmpty() && content != null && !content.error && lines.isEmpty())
                    item { Text(appString(R.string.phone_summary_empty), color = Muted) }
                items(lines, key = { "$section-${it.id}" }) { line ->
                    val clip = line.clip
                    val playing = !summary && clip != null && player != null && player.time.longValue in clip.start until clip.end
                    val time = clip?.let { elapsedTime(phoneTime(record.start), phoneTime(it.start)) }
                    if (summary) {
                        Eyebrow(listOfNotNull(appString(R.string.phone_summary), time).joinToString(" · "))
                    } else if (clip != null && time != null) {
                        Text(time, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(enabled = player != null) {
                            player?.seek(RewindParagraphSpan(clip.id, clip.start, clip.end, clip.id, true))
                        }.padding(vertical = 10.dp), style = MaterialTheme.typography.labelLarge, color = if (playing) Forest else Muted)
                    }
                    SelectionContainer {
                        Text(line.text, style = MaterialTheme.typography.bodyLarge, color = if (playing) Forest else Ink)
                    }
                }
            }
        }
        if (player != null) RewindAudioBar(player, rewindAudioZone(record.zone), following = true, follow = {})
    }
    confirm?.let { action ->
        val prompt = when (action) {
            PhoneAction.AUDIO -> R.string.phone_allow_audio
            PhoneAction.REMOVE_AUDIO -> R.string.phone_remove_audio_detail
            PhoneAction.REMOVE_SUMMARY -> R.string.phone_remove_summary_detail
            PhoneAction.DELETE_LOCAL -> R.string.phone_delete_local_detail
            else -> R.string.phone_delete_detail
        }
        AlertDialog(onDismissRequest = { confirm = null }, title = { Text(phoneLabel(action)) },
            text = { Text(appString(prompt)) },
            confirmButton = { TextButton({ confirm = null; act(action) }) { Text(phoneLabel(action)) } },
            dismissButton = { TextButton({ confirm = null }) { Text(appString(R.string.common_cancel)) } })
    }
}

private fun phoneLabel(action: PhoneAction): String = appString(when (action) {
    PhoneAction.AUDIO -> R.string.phone_sync
    PhoneAction.REMOVE_AUDIO -> R.string.phone_remove_audio
    PhoneAction.REMOVE_SUMMARY -> R.string.phone_remove_summary
    PhoneAction.DELETE_LOCAL -> R.string.phone_delete_local
    else -> R.string.common_delete
})

@Composable private fun PhonePermission(record: PhoneRewind, summary: Boolean, enabled: Boolean,
    confirm: (PhoneAction) -> Unit, retry: () -> Unit) {
    val copies = record.copies.filter { it.summary == summary }
    val revoke = if (summary) PhoneAction.REMOVE_SUMMARY else PhoneAction.REMOVE_AUDIO
    Text(appString(if (summary) R.string.phone_cloud_summary else R.string.phone_audio), color = Ink, style = MaterialTheme.typography.labelLarge)
    if (copies.isEmpty()) {
        if (!summary) TextButton(onClick = { confirm(PhoneAction.AUDIO) }, enabled = enabled) { Text(phoneLabel(PhoneAction.AUDIO)) }
        return
    }
    val status = when {
        copies.all { it.removing } -> R.string.phone_removing
        summary && copies.any { it.stage == CopyStage.FAILED } -> R.string.phone_summary_failed
        copies.any { it.consentRequired } -> R.string.phone_consent
        copies.any { it.stage == CopyStage.FAILED } -> R.string.phone_cloud_failed
        copies.any { it.stage == CopyStage.UNSUPPORTED } -> R.string.phone_old_server
        !summary && record.audioPartial -> R.string.phone_partial
        copies.all { it.stage == CopyStage.SYNCED } -> R.string.phone_synced
        summary && copies.all { it.sent == it.count } -> R.string.rewind_preparing_the_summary
        else -> R.string.phone_queued
    }
    Text(appString(status), color = Muted, style = MaterialTheme.typography.bodyMedium)
    if (copies.any { it.pending }) TextButton(onClick = retry, enabled = enabled) { Text(appString(R.string.common_retry)) }
    if (copies.any { !it.removing }) TextButton(onClick = { confirm(revoke) }, enabled = enabled) {
        Text(phoneLabel(revoke), color = LocalImpoColors.current.destructive)
    }
}

@Composable internal fun PhoneOnly(vm: AppViewModel, state: AppState, back: () -> Unit) {
    BackHandler(onBack = back)
    val recording by NativeBridge.recording.collectAsStateWithLifecycle()
    val local = rememberPhoneHistory(vm, state)
    var show by rememberSaveable { mutableStateOf(false) }
    var denied by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        PageHeader(stringResource(R.string.common_rewind), back = back)
        LazyColumn(contentPadding = PaddingValues(RewindInset), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                ErrorNotice(if (denied) appString(R.string.navigation_microphone_access_is_off_enable) else recording.notice.takeUnless { recording.isActive })
                if (recording.isActive) PrimaryCapsule(appString(R.string.navigation_stop_rewind), { NativeBridge.stopEcho(vm.app) })
                else PrimaryCapsule(appString(if (recording.canStart) R.string.rewind_start_rewind else GroupListRewind.title(recording)),
                    { denied = false; show = true }, enabled = recording.canStart)
            }
            if (recording.isActive) item { CurrentPhoneRewind(recording, local.open) }
            if (local.items.isEmpty() && recording.canStart) item { Text(appString(R.string.rewind_start_a_rewind_when_it), color = Muted) }
            phoneRows(local)
            item { SyncedAudioEntry(state) }
        }
    }
    if (show) RewindStartPage(vm, state, dismiss = { show = false }, denied = { denied = true })
}
