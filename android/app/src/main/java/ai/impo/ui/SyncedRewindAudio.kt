package ai.impo.ui

import ai.impo.R
import ai.impo.appString
import ai.impo.client.ApiException
import ai.impo.client.SyncedRewindAudio
import ai.impo.data.AppState
import ai.impo.nativebridge.NativeBridge
import ai.impo.nativebridge.PhoneCloudWorker
import ai.impo.nativebridge.PhoneRewindStore
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.*

@Composable internal fun SyncedAudioEntry(state: AppState) {
    val login = state.account ?: return
    if (state.activeFamily != null || state.familyOnly) return
    val context = LocalContext.current.applicationContext
    val shelf by PhoneRewindStore.shelf.collectAsStateWithLifecycle()
    val id = login.id
    var show by remember(login.contextScope) { mutableStateOf(false) }
    TextButton({ show = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(vertical = 4.dp)) {
        Icon(ImpoIcons.History, null, Modifier.size(18.dp), tint = Muted)
        Text(appString(R.string.phone_library_open), Modifier.weight(1f).padding(horizontal = 10.dp),
            color = Muted, style = MaterialTheme.typography.labelLarge)
        Icon(ImpoIcons.ChevronRight, null, Modifier.size(16.dp), tint = Muted)
    }
    if (!show || !LocalTabVisible.current || shelf.owner != id) return
    val account = NativeBridge.accountFor(id) ?: return
    key(account.captureSession) {
        SyncedAudioList(remember { PhoneRewindStore(context, account) }, shelf.pendingAudioDeletes) { show = false }
    }
}

@Composable private fun SyncedAudioList(store: PhoneRewindStore, pending: Set<String>, close: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var recordings by remember { mutableStateOf<List<SyncedRewindAudio>>(emptyList()) }
    var cursor by remember { mutableStateOf<String?>(null) }
    var selected by remember { mutableStateOf<SyncedRewindAudio?>(null) }
    var deleting by remember { mutableStateOf<SyncedRewindAudio?>(null) }
    var previous by remember { mutableStateOf(pending) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    var request by remember { mutableIntStateOf(0) }
    var more by remember { mutableStateOf(false) }
    fun load(next: Boolean) {
        selected = null
        more = next
        request++
    }
    LaunchedEffect(request) {
        val from = if (more) cursor else null
        loading = true
        error = null
        try {
            val page = store.account.api.syncedRewindAudio(from)
            if (!store.current()) return@LaunchedEffect
            val rows = page.sessions.onEach {
                require(UUID.fromString(it.sessionId).toString() == it.sessionId)
                require(it.source in setOf("watch", "phone", "desktop"))
                Instant.parse(it.startedAt)
            }
            recordings = (if (more) recordings + rows else rows).distinctBy { it.sessionId }
            cursor = page.nextCursor?.takeIf { it.isNotBlank() && it != from }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            error = appString(if (failure is ApiException && failure.statusCode == 404)
                R.string.phone_library_unsupported else R.string.phone_library_error)
        } finally {
            loading = false
        }
    }
    LaunchedEffect(pending) {
        val removed = previous - pending
        if (removed.isNotEmpty()) {
            recordings = recordings.filterNot { it.sessionId in removed }
            if (selected?.sessionId?.let { it in removed } == true) selected = null
        }
        previous = pending
    }
    PhoneDialog(close) {
        PageHeader(appString(R.string.phone_library), back = close, actions = {
            GlassCircleButton(ImpoIcons.RefreshCw, appString(R.string.common_refresh), { load(false) }, enabled = !loading)
        })
        val playing = selected
        val player = if (playing != null && playing.sessionId !in pending) key(playing.sessionId) {
            rememberRewindPlayer(playing.sessionId, store.account.captureSession, Instant.parse(playing.startedAt).toEpochMilli(), {
                check(store.current())
                store.account.api.echoSessionAudio(playing.sessionId).also { check(it.sessionId == playing.sessionId) }
            }) {
                selected = null
                error = appString(R.string.phone_audio_gone)
            }
        } else null
        LazyColumn(Modifier.weight(1f).fillMaxWidth().frostedScrollEdges(), contentPadding = PaddingValues(RewindInset),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item { Text(appString(R.string.phone_library_detail), color = Muted) }
            if (pending.isNotEmpty()) item {
                ErrorNotice(appString(R.string.phone_cloud_removing)) { PhoneCloudWorker.enqueue(context, store.account.accountId) }
            }
            items(recordings, key = { row -> row.sessionId }) { row ->
                val source = appString(when (row.source) {
                    "watch" -> R.string.phone_source_watch
                    "desktop" -> R.string.phone_source_desktop
                    else -> R.string.phone_source_phone
                })
                val waiting = row.sessionId in pending
                PaperCard(tinted = row.sessionId == selected?.sessionId) {
                    Text(shortDate(row.startedAt), style = MaterialTheme.typography.titleMedium)
                    Text(listOfNotNull(source, recordingDuration(row.startedAt, row.endedAt)).joinToString(" · "), color = Muted)
                    if (!row.complete) Text(appString(R.string.phone_partial), color = Muted)
                    if (waiting) Text(appString(R.string.phone_removing), color = Muted)
                    else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        TextButton({ if (selected?.sessionId == row.sessionId) selected = null else selected = row }) {
                            Text(appString(if (selected?.sessionId == row.sessionId) R.string.common_stop else R.string.common_play))
                        }
                        TextButton({ deleting = row }) {
                            Text(appString(R.string.phone_remove_audio), color = LocalImpoColors.current.destructive)
                        }
                    }
                }
            }
            if (loading) item { ImpoLoadingIndicator() }
            else if (error != null) item { ErrorNotice(error) { load(more) } }
            else if (recordings.isEmpty()) item { Text(appString(R.string.phone_library_empty), color = Muted) }
            if (!loading && cursor != null) item {
                TextButton({ load(true) }) { Text(appString(R.string.rewind_earlier_rewinds)) }
            }
        }
        if (player != null) RewindAudioBar(player, ZoneId.systemDefault(), following = true, follow = {})
    }
    deleting?.let { row ->
        AlertDialog(onDismissRequest = { deleting = null }, title = { Text(appString(R.string.phone_remove_audio)) },
            text = { Text(appString(R.string.phone_remove_volume, shortDate(row.startedAt))) },
            confirmButton = { TextButton({
                deleting = null
                if (selected?.sessionId == row.sessionId) selected = null
                scope.launch {
                    try {
                        withContext(Dispatchers.IO) { store.requestAudioDeletion(context, row.sessionId) }
                        previous = previous + row.sessionId
                        if (!withContext(Dispatchers.IO) { store.removingAudio(row.sessionId) })
                            recordings = recordings.filterNot { it.sessionId == row.sessionId }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        error = appString(R.string.phone_files_error)
                    }
                }
            }) { Text(appString(R.string.common_delete), color = LocalImpoColors.current.destructive) } },
            dismissButton = { TextButton({ deleting = null }) { Text(appString(R.string.common_cancel)) } })
    }
}
