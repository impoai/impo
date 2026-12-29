package ai.impo.ui

import ai.impo.R
import ai.impo.appString
import ai.impo.client.Brief
import ai.impo.data.AppViewModel
import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

internal data class BriefCaptureRoute(val date: String, val post: Brief? = null)

private fun captureDayLabel(date: String): String =
    runCatching { LocalDate.parse(date).format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(ai.impo.interfaceLocale())) }.getOrDefault(date)

@Composable internal fun BriefCaptureDialog(vm: AppViewModel, route: BriefCaptureRoute, dates: List<String>, close: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var date by remember(route) { mutableStateOf(route.date) }
    var document by remember(route) { mutableStateOf<BriefDocument?>(null) }
    var error by remember(route) { mutableStateOf<String?>(null) }
    var busy by remember(route) { mutableStateOf(true) }
    var sharing by remember(route) { mutableStateOf(false) }
    var choosing by remember(route) { mutableStateOf(false) }
    LaunchedEffect(route, date) {
        busy = true; document = null; error = null
        try {
            val rows = route.post?.let { listOf(it) } ?: vm.captureDay(date)
            if (rows.isEmpty()) error = appString(R.string.library_capture_empty_day)
            else document = withContext(Dispatchers.Default) { BriefDocument(context, date, rows) }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { error = appString(R.string.library_couldnt_create_the_full_page) }
        busy = false
    }
    fun share() {
        val shown = document ?: return
        sharing = true; error = null
        scope.launch {
            try {
                val pdf = shown.tall
                val uri = writeBriefDocument(context, shown, pdf)
                val intent = Intent(Intent.ACTION_SEND).setType(if (pdf) "application/pdf" else "image/png").putExtra(Intent.EXTRA_STREAM, uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                context.startActivity(Intent.createChooser(intent, appString(R.string.library_share_post)))
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { error = appString(R.string.library_couldnt_create_the_full_page) }
            finally { sharing = false }
        }
    }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize().testTag("brief.capture"), color = Paper, contentColor = Ink) {
            Column(Modifier.fillMaxSize().systemBarsPadding()) {
                Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(close, Modifier.testTag("brief.capture.close")) { Icon(ImpoIcons.X, stringResource(R.string.common_close)) }
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        if (route.post == null) {
                            val label = captureDayLabel(date)
                            val description = stringResource(R.string.library_capture_date) + ", " + label
                            TextButton({ choosing = true }, Modifier.heightIn(min = 44.dp).semantics { contentDescription = description }.testTag("brief.capture.date")) {
                                Text(label, style = MaterialTheme.typography.titleMedium, color = Ink)
                                Spacer(Modifier.width(6.dp)); Icon(ImpoIcons.ChevronDown, null, Modifier.size(16.dp), tint = Ink)
                            }
                            DropdownMenu(choosing, { choosing = false }, containerColor = Paper) {
                                dates.forEach { day -> DropdownMenuItem(text = { Text(captureDayLabel(day)) }, onClick = { choosing = false; date = day }) }
                            }
                        } else Text(captureDayLabel(route.date), style = MaterialTheme.typography.titleMedium)
                    }
                    IconButton(::share, Modifier.testTag("brief.capture.share"), enabled = document != null && !sharing) {
                        Icon(ImpoIcons.Share, stringResource(R.string.common_share))
                    }
                }
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    val shown = document
                    when {
                        shown != null -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            items(shown.pages.size) { index -> CapturePage(shown, index) }
                        }
                        busy -> Column(Modifier.fillMaxSize().padding(40.dp), horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            ImpoLoadingIndicator(Modifier.size(28.dp))
                            if (route.post == null) Text(stringResource(R.string.library_preparing_full_day), color = Muted)
                        }
                        else -> error?.let { Text(it, Modifier.padding(24.dp).testTag("brief.capture.error"), color = Muted) }
                    }
                }
                if (document != null) error?.let { Text(it, Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp), color = Muted, textAlign = TextAlign.Center) }
                if (route.post == null) {
                    val format = document?.let { if (it.tall) "PDF" else "PNG" } ?: stringResource(R.string.library_capture_word)
                    Text(stringResource(R.string.library_capture_all_posts, captureDayLabel(date), format), Modifier.fillMaxWidth().padding(12.dp),
                        style = MaterialTheme.typography.labelMedium, color = Muted, textAlign = TextAlign.Center)
                }
            }
        }
    }
}

@Composable private fun CapturePage(document: BriefDocument, index: Int) {
    val bitmap by produceState<Bitmap?>(null, document, index) { value = withContext(Dispatchers.Default) { document.page(index, 2) } }
    val modifier = Modifier.fillMaxWidth().aspectRatio(595f / 842f).clip(RoundedCornerShape(8.dp))
    bitmap?.let { Image(it.asImageBitmap(), null, modifier, contentScale = ContentScale.FillWidth) }
        ?: Box(modifier.background(LocalImpoColors.current.card))
}
