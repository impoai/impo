package ai.impo.ui

import ai.impo.appString
import ai.impo.R
import ai.impo.client.DeliveredFile
import ai.impo.data.FileStill
import ai.impo.data.FileStillRules
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable internal fun DeliveredFiles(files: List<DeliveredFile>, download: suspend (DeliveredFile) -> File,
    modifier: Modifier = Modifier, alignEnd: Boolean = false, onLongClick: (() -> Unit)? = null, onImageLongClick: ((DeliveredFile) -> Unit)? = null, loadingImage: String? = null,
    firstMark: FirstFileMark? = null) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val opener = remember { DriveOpener() }
    val messageMenu = LocalChatFileMenu.current
    var selected by remember { mutableStateOf<ChatFileSelection?>(null) }
    val fileAction = if (messageMenu == null) rememberChatFileActionState() else null
    fun showFileMenu(file: DeliveredFile) {
        val selection = ChatFileSelection(file, download)
        if (messageMenu == null) selected = selection else messageMenu(selection)
    }
    Column(modifier.fillMaxWidth(), horizontalAlignment = if (alignEnd) Alignment.End else Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val images = files.filter(::isDeliveredMedia)
        DeliveredImages(images, download, alignEnd, onImageLongClick = { file ->
            if (onImageLongClick != null) onImageLongClick(file) else onLongClick?.invoke()
            showFileMenu(file)
        }, loading = loadingImage, firstMark = firstMark)
        files.filterNot(::isDeliveredMedia).forEachIndexed { index, file ->
            val size = fileSizeLabel(file.sizeBytes)
            val shape = RoundedCornerShape(16.dp)
            MarkedIf(firstMark.takeIf { index == 0 && images.isEmpty() }) {
                OutlinedCard(shape = shape, border = BorderStroke(1.dp, Border),
                    colors = CardDefaults.outlinedCardColors(containerColor = RaisedPaper),
                    elevation = CardDefaults.outlinedCardElevation(defaultElevation = 1.dp),
                    modifier = Modifier.widthIn(max = 360.dp).fillMaxWidth().heightIn(min = 64.dp).testTag("message.file").messageMenuAnchor()
                        .clip(shape).combinedClickable(enabled = opener.opening == null, role = Role.Button,
                            onLongClickLabel = appString(R.string.delivered_files_message_actions), onLongClick = {
                                onLongClick?.invoke()
                                showFileMenu(file)
                            },
                            onClick = { opener.open(file, scope, download) })
                        .semantics { contentDescription = appString(R.string.delivered_files_1_s_2_s, file.name, size) }) {
                    val source = LocalVideoSource.current
                    var pageFailed by remember(file.fileId) { mutableStateOf(source == null || file.fileId in source.unreadable) }
                    if (!pageFailed && FileStillRules.canMake(file)) DeliveredStill(file, download, FileStill.PAGE_PIXELS, Modifier.fillMaxWidth().height(150.dp).background(Sage).testTag("message.file.page"),
                        scale = ContentScale.FillWidth, alignment = Alignment.TopCenter, failed = { pageFailed = true }) { ImpoLoadingIndicator(Modifier.size(20.dp)) }
                    Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        FileTypeTile(file.name, file.mediaType)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(file.name, style = MaterialTheme.typography.titleMedium, color = Ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(size, style = MaterialTheme.typography.labelMedium, color = Muted)
                        }
                        if (opener.opening == file.fileId) ImpoLoadingIndicator(Modifier.size(20.dp))
                    }
                }
            }
        }
        ChatFileActionNotice(fileAction, other = opener.error)
    }
    opener.document?.let { document -> DriveDocumentDialog(document) { opener.document = null } }
    selected?.let { selection ->
        val name = selection.file.name
        MessageActionsDialog(name, null, dismiss = { selected = null }, copy = { copyPlainText(context, name) },
            select = null, share = { sharePlainText(context, name) }, plain = true, fileActions = fileAction?.actions?.invoke(selection))
    }
}

internal typealias FirstFileMark = @Composable (@Composable () -> Unit) -> Unit

@Composable internal fun MarkedIf(mark: FirstFileMark?, content: @Composable () -> Unit) {
    if (mark != null) mark(content) else content()
}

internal data class ChatFileSelection(val file: DeliveredFile, val load: suspend (DeliveredFile) -> File)
internal val LocalChatFileMenu = compositionLocalOf<((ChatFileSelection) -> Unit)?> { null }

internal class ChatFileActions(val download: () -> Unit, val showInFiles: (() -> Unit)?)
internal class ChatFileActionState(val error: String?, val retry: (() -> Unit)?, val actions: (ChatFileSelection) -> ChatFileActions)

@Composable internal fun ChatFileActionNotice(state: ChatFileActionState?, modifier: Modifier = Modifier, other: String? = null) {
    val text = other ?: state?.error ?: return
    val retry = state?.retry?.takeIf { other == null }
    if (retry != null) ComposerNoticeCard(text, modifier, appString(R.string.common_retry) to retry, "chat.file.show.retry")
    else Text(text, modifier, style = MaterialTheme.typography.bodySmall, color = Muted)
}

@Composable internal fun rememberChatFileActionState(onLocated: () -> Unit = {}): ChatFileActionState {
    val located by rememberUpdatedState(onLocated)
    val links = LocalDriveLinks.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pending by remember(links) { mutableStateOf<Pair<String, ChatFileSelection>?>(null) }
    var busy by remember(links) { mutableStateOf(false) }
    var error by remember(links) { mutableStateOf<String?>(null) }
    var retry by remember(links) { mutableStateOf<(() -> Unit)?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val (owner, selection) = pending ?: return@rememberLauncherForActivityResult
        pending = null
        val drive = links ?: return@rememberLauncherForActivityResult
        if (uri == null || drive.scope() != owner) return@rememberLauncherForActivityResult
        busy = true
        scope.launch {
            try {
                val source = selection.load(selection.file)
                if (drive.scope() != owner) return@launch
                withContext(Dispatchers.IO) {
                    if (drive.scope() != owner) return@withContext
                    val output = context.contentResolver.openOutputStream(uri) ?: throw java.io.IOException()
                    output.use { stream -> source.inputStream().use { it.copyTo(stream) } }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { if (drive.scope() == owner) error = appString(R.string.drive_download_failed, selection.file.name) }
            finally { busy = false }
        }
    }
    return ChatFileActionState(error, retry) { selection ->
        val file = selection.file
        val show = links?.showChatFile?.takeIf { isDriveUpload(file.fileId) }
        ChatFileActions(download = {
            val owner = links?.scope?.invoke()
            if (owner != null && !busy && pending == null) {
                error = null
                retry = null
                pending = owner to selection
                try { picker.launch(file.name) }
                catch (_: ActivityNotFoundException) { pending = null; error = appString(R.string.drive_download_failed, file.name) }
            }
        }, showInFiles = show?.let { locate ->
            fun reveal() {
                val owner = links?.scope?.invoke()
                if (owner != null && !busy && pending == null) {
                    busy = true
                    error = null
                    retry = null
                    scope.launch {
                        try {
                            val found = locate(file.fileId)
                            if (links?.scope?.invoke() == owner) {
                                if (found) located() else error = appString(R.string.drive_file_gone)
                            }
                        }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (failure: Exception) {
                            if (links?.scope?.invoke() == owner) {
                                val gone = driveItemGone(failure)
                                error = appString(if (gone) R.string.drive_file_gone else R.string.drive_couldnt_load)
                                if (!gone) retry = ::reveal
                            }
                        }
                        finally { busy = false }
                    }
                }
            }
            ::reveal
        })
    }
}

internal fun openDelivered(context: Context, file: DeliveredFile, stored: File): Boolean {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", stored)
    val type = file.mediaType.ifBlank { "application/octet-stream" }
    val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    return try {
        context.startActivity(view)
        true
    } catch (_: ActivityNotFoundException) { false }
      catch (_: SecurityException) { false }
}
