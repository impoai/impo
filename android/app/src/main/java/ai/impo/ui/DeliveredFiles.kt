package ai.impo.ui

import ai.impo.client.DeliveredFile
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.text.format.Formatter
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.io.File

/**
 * Images share an in-app gallery. Other files open in a viewer or share sheet.
 */
@Composable internal fun DeliveredFiles(files: List<DeliveredFile>, download: suspend (DeliveredFile) -> File,
    modifier: Modifier = Modifier, alignEnd: Boolean = false, onLongClick: (() -> Unit)? = null) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var loading by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    Column(modifier.fillMaxWidth(), horizontalAlignment = if (alignEnd) Alignment.End else Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        DeliveredImages(files.filter(::isDeliveredImage), download, alignEnd, onLongClick)
        files.filterNot(::isDeliveredImage).forEach { file ->
            val size = Formatter.formatShortFileSize(context, file.sizeBytes)
            val shape = RoundedCornerShape(16.dp)
            val openFile: () -> Unit = {
                loading = file.fileId; error = null
                scope.launch {
                    try { openDelivered(context, file, download(file)) }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { error = "Couldn't open ${file.name}. Check your connection and try again." }
                    finally { loading = null }
                }
            }
            OutlinedCard(shape = shape, border = BorderStroke(1.dp, Border),
                colors = CardDefaults.outlinedCardColors(containerColor = RaisedPaper),
                elevation = CardDefaults.outlinedCardElevation(defaultElevation = 1.dp),
                modifier = Modifier.widthIn(max = 360.dp).fillMaxWidth().heightIn(min = 64.dp).testTag("message.file")
                    .clip(shape).combinedClickable(enabled = loading == null, role = Role.Button,
                        onLongClickLabel = "Message actions", onLongClick = onLongClick, onClick = openFile)
                    .semantics { contentDescription = "${file.name}, $size" }) {
                // Study file row: quiet type tile, name and size, then the download mark.
                val strong = LocalImpoColors.current.iconStrong
                Row(Modifier.padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Surface(shape = RoundedCornerShape(12.dp), color = Sage, modifier = Modifier.size(42.dp)) {
                        Box(contentAlignment = Alignment.Center) { Icon(fileIcon(file), null, Modifier.size(21.dp), tint = strong) }
                    }
                    Column(Modifier.weight(1f).padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(file.name, style = MaterialTheme.typography.titleMedium, color = Ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(size, style = MaterialTheme.typography.labelMedium, color = Muted)
                    }
                    Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) {
                        if (loading == file.fileId) ImpoLoadingIndicator(Modifier.size(20.dp))
                        else Icon(ImpoIcons.Download, null, Modifier.size(19.dp), tint = strong)
                    }
                }
            }
        }
        error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Muted) }
    }
}

private fun openDelivered(context: Context, file: DeliveredFile, stored: File) {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", stored)
    val type = file.mediaType.ifBlank { "application/octet-stream" }
    val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    try { context.startActivity(view) }
    catch (_: ActivityNotFoundException) {
        val share = Intent(Intent.ACTION_SEND).setType(type).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(Intent.createChooser(share, file.name))
    }
}

private fun fileIcon(file: DeliveredFile): ImageVector = when {
    file.mediaType == "application/pdf" -> ImpoIcons.FileText
    file.mediaType.startsWith("image/") -> ImpoIcons.Image
    file.mediaType.startsWith("audio/") -> ImpoIcons.FileAudio
    file.mediaType.startsWith("video/") -> ImpoIcons.FileVideo
    file.mediaType.contains("spreadsheet") || file.mediaType == "text/csv" -> ImpoIcons.Table
    file.mediaType.contains("presentation") || file.mediaType.contains("powerpoint") -> ImpoIcons.Presentation
    file.mediaType == "application/zip" || file.mediaType.contains("compressed") || file.mediaType.contains("x-tar") || file.mediaType.contains("x-7z") || file.mediaType.contains("gzip") -> ImpoIcons.FileArchive
    else -> ImpoIcons.FileText
}
