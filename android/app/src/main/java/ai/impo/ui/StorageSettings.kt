package ai.impo.ui

import ai.impo.R
import ai.impo.appString
import ai.impo.data.AppViewModel
import ai.impo.data.StorageUse
import ai.impo.userText
import android.text.format.Formatter
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class StorageAction { ClearFiles, ResetChats }

internal fun storageActionTitle(action: StorageAction) = when (action) {
    StorageAction.ClearFiles -> appString(R.string.storage_clear_files)
    StorageAction.ResetChats -> appString(R.string.storage_reset_chats)
}

internal fun storageActionMessage(action: StorageAction) = when (action) {
    StorageAction.ClearFiles -> appString(R.string.storage_clear_files_confirm)
    StorageAction.ResetChats -> appString(R.string.storage_reset_chats_confirm)
}

internal fun storageActionDone(action: StorageAction) = when (action) {
    StorageAction.ClearFiles -> appString(R.string.storage_files_cleared)
    StorageAction.ResetChats -> appString(R.string.storage_chats_reset)
}

@Composable internal fun StorageSettings(vm: AppViewModel) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var use by remember { mutableStateOf<StorageUse?>(null) }
    var busy by remember { mutableStateOf(false) }
    var confirming by remember { mutableStateOf<StorageAction?>(null) }
    var note by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val size: (Long) -> String = { Formatter.formatShortFileSize(context, it) }
    LaunchedEffect(Unit) { use = runCatching { vm.storageUse() }.getOrNull() }
    fun perform(action: StorageAction) {
        if (busy) return
        busy = true; note = null; error = null
        scope.launch {
            try {
                withContext(NonCancellable) {
                    when (action) {
                        StorageAction.ClearFiles -> vm.clearDownloadedFiles()
                        StorageAction.ResetChats -> vm.resetChatStorage()
                    }
                }
                note = storageActionDone(action)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { error = failure.userText(appString(R.string.common_something_went_wrong)) }
            use = runCatching { vm.storageUse() }.getOrNull()
            busy = false
        }
    }
    Column(Modifier.fillMaxWidth().testTag("storage.page"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(use?.let { stringResource(R.string.parity_storage_approximately, size(it.total)) } ?: stringResource(R.string.storage_calculating),
                style = MaterialTheme.typography.headlineSmall, color = Ink, modifier = Modifier.testTag("storage.total"))
            Text(stringResource(R.string.storage_footer), style = MaterialTheme.typography.labelMedium, color = Muted)
        }
        FormSection {
            StorageRow(stringResource(R.string.storage_chat_history), stringResource(R.string.storage_chat_history_detail), use?.chat?.let(size), "storage.chat")
            FormDivider()
            StorageRow(stringResource(R.string.storage_images_files), stringResource(R.string.storage_images_files_detail), use?.files?.let(size), "storage.files")
            FormDivider()
            StorageRow(stringResource(R.string.storage_other), stringResource(R.string.storage_other_detail), use?.other?.let(size), "storage.other")
        }
        SecondaryCapsule(stringResource(R.string.storage_clear_files), { confirming = StorageAction.ClearFiles }, Modifier.testTag("storage.clearFiles"), enabled = !busy)
        SecondaryCapsule(stringResource(R.string.storage_reset_chats), { confirming = StorageAction.ResetChats }, Modifier.testTag("storage.resetChats"), enabled = !busy,
            color = LocalImpoColors.current.destructive)
        if (busy) ImpoLoadingIndicator(Modifier.size(24.dp).align(Alignment.CenterHorizontally))
        else note?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = Muted, modifier = Modifier.testTag("storage.note")) }
        ErrorNotice(error)
    }
    confirming?.let { action ->
        AlertDialog(onDismissRequest = { confirming = null }, title = { Text(storageActionTitle(action)) }, text = { Text(storageActionMessage(action)) },
            confirmButton = { TextButton(onClick = { confirming = null; perform(action) }, modifier = Modifier.testTag("storage.confirm")) {
                Text(storageActionTitle(action), color = LocalImpoColors.current.destructive)
            } },
            dismissButton = { TextButton(onClick = { confirming = null }) { Text(stringResource(R.string.common_cancel)) } })
    }
}

@Composable private fun StorageRow(title: String, detail: String, size: String?, tag: String) {
    val shown = size ?: "—"
    Row(Modifier.fillMaxWidth().heightIn(min = 54.dp).padding(vertical = 12.dp).testTag(tag).semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = Ink)
            Text(detail, style = MaterialTheme.typography.labelMedium, color = Muted)
        }
        Text(shown, style = MaterialTheme.typography.bodyMedium, color = Muted)
    }
}
