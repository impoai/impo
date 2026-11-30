package ai.impo.ui

import androidx.compose.ui.text.font.FontWeight
import ai.impo.client.DeliveredFile
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import com.caverock.androidsvg.SVG
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

internal fun isDeliveredImage(file: DeliveredFile): Boolean {
    val type = file.mediaType.substringBefore(';').trim().lowercase(Locale.ROOT)
    return type.startsWith("image/") || ((type.isBlank() || type == "application/octet-stream") &&
        file.name.substringAfterLast('.', "").lowercase(Locale.ROOT) in
        setOf("jpg", "jpeg", "png", "gif", "webp", "heic", "heif", "avif", "bmp", "tif", "tiff", "svg"))
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun DeliveredImages(files: List<DeliveredFile>, download: suspend (DeliveredFile) -> File,
    alignEnd: Boolean = false, onLongClick: (() -> Unit)? = null) {
    if (files.isEmpty()) return
    WithImageViewer { viewer ->
    FlowRow(modifier = if (alignEnd) Modifier.fillMaxWidth() else Modifier,
        horizontalArrangement = Arrangement.spacedBy(8.dp, if (alignEnd) Alignment.End else Alignment.Start),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        files.forEachIndexed { index, file ->
            key(file.fileId) {
                val shape = RoundedCornerShape(12.dp)
                Surface(shape = shape, color = Sage,
                    modifier = Modifier.size(104.dp).testTag("message.image")
                        .clip(shape).combinedClickable(role = Role.Button, onLongClickLabel = "Message actions",
                            onLongClick = onLongClick, onClick = { viewer(files, index, emptyList(), download) })
                        .semantics { contentDescription = "Open image ${index + 1} of ${files.size}: ${file.name}" }) {
                    DeliveredImage(thumbnailSource(file), download, maximumPixels = 320, thumbnail = true)
                }
            }
        }
    }
    }
}

@Composable internal fun FeedPicture(file: DeliveredFile, description: String, ratio: Float?, download: suspend (DeliveredFile) -> File,
    modifier: Modifier = Modifier, open: () -> Unit) {
    var measured by remember(file.fileId) { mutableStateOf<Float?>(null) }
    val shape = RoundedCornerShape(16.dp)
    Surface(shape = shape, color = Sage,
        modifier = modifier.fillMaxWidth().aspectRatio(feedPictureRatio(measured ?: ratio)).clip(shape)
            .clickable(role = Role.Button, onClickLabel = "Open image", onClick = open)
            .semantics { contentDescription = description }) {
        DeliveredImage(file, download, maximumPixels = 1440, thumbnail = true, scale = ContentScale.Fit,
            decoded = { measured = it.width.toFloat() / it.height })
    }
}

internal fun feedPictureRatio(ratio: Float?): Float = ratio?.takeIf { it.isFinite() && it > 0f }?.coerceIn(.5f, 2f) ?: .8f

internal data class ImageLabel(val caption: String, val description: String)

internal fun imageLabel(files: List<DeliveredFile>, labels: List<ImageLabel>, page: Int): ImageLabel =
    labels.getOrNull(page) ?: files[page].name.let { ImageLabel(it, it) }

private class OpenImages(val files: List<DeliveredFile>, val index: Int, val labels: List<ImageLabel>, val download: suspend (DeliveredFile) -> File)

internal typealias ImageViewer = (List<DeliveredFile>, Int, List<ImageLabel>, suspend (DeliveredFile) -> File) -> Unit

/** Opens the image viewer from a message row; [ImageViewerHost] provides it. */
internal val LocalImageViewer = staticCompositionLocalOf<ImageViewer?> { null }

@Composable internal fun WithImageViewer(content: @Composable (ImageViewer) -> Unit) {
    val screen = LocalImageViewer.current
    if (screen != null) content(screen) else ImageViewerHost(null) { WithImageViewer(content) }
}

/**
 * Holds the image viewer for a conversation screen. The viewer lives here, not in the row that opened it:
 * a list row is released when it scrolls away (for example while a new reply follows), and that would close it.
 */
@Composable internal fun ImageViewerHost(conversationKey: Any?, content: @Composable () -> Unit) {
    var open by remember(conversationKey) { mutableStateOf<OpenImages?>(null) }
    val show: ImageViewer = remember(conversationKey) { { files, index, labels, download -> open = OpenImages(files, index, labels, download) } }
    CompositionLocalProvider(LocalImageViewer provides show, content = content)
    open?.let { images -> key(images) { ImageGallery(images.files, images.index, images.labels, images.download) { open = null } } }
}

internal fun thumbnailSource(file: DeliveredFile): DeliveredFile = file.previewFile ?: file

@Composable private fun DeliveredImage(file: DeliveredFile, download: suspend (DeliveredFile) -> File,
    maximumPixels: Int, thumbnail: Boolean = false, modifier: Modifier = Modifier, description: String = file.name,
    scale: ContentScale = if (thumbnail) ContentScale.Crop else ContentScale.Fit, loaded: (File) -> Unit = {}, decoded: (Bitmap) -> Unit = {},
    placeholder: DeliveredFile? = null) {
    var bitmap by remember(file.fileId) { mutableStateOf<Bitmap?>(null) }
    var failed by remember(file.fileId) { mutableStateOf(false) }
    var attempt by remember(file.fileId) { mutableIntStateOf(0) }
    val currentDownload by rememberUpdatedState(download)
    val currentLoaded by rememberUpdatedState(loaded)
    val currentDecoded by rememberUpdatedState(decoded)
    LaunchedEffect(file.fileId, attempt) {
        failed = false
        if (placeholder != null && bitmap == null) try {
            val shown = currentDownload(placeholder)
            withContext(Dispatchers.IO) { decodeDeliveredImage(shown, maximumPixels) }.let { if (bitmap == null) bitmap = it }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { }
        try {
            val local = currentDownload(file)
            currentLoaded(local)
            bitmap = withContext(Dispatchers.IO) { decodeDeliveredImage(local, maximumPixels) }.also { currentDecoded(it) }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { failed = bitmap == null }
    }
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        bitmap?.let {
            Image(it.asImageBitmap(), if (thumbnail) null else description, Modifier.fillMaxSize(), contentScale = scale)
        } ?: if (failed) {
            // iOS: a photo mark (24 muted in a tile, 32 ink on the page), the reason and a tinted Try again.
            Column(Modifier.padding(if (thumbnail) 0.dp else 16.dp), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(ImpoIcons.Image, null, Modifier.size(if (thumbnail) 24.dp else 32.dp), tint = if (thumbnail) Muted else Ink)
                if (!thumbnail) {
                    Text("Couldn't preview this image.", color = Ink, style = MaterialTheme.typography.bodyLarge)
                    Text("Check your connection, or save the original with Share.", color = Muted,
                        style = MaterialTheme.typography.bodySmall, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    TextButton(onClick = { attempt++ }, colors = ButtonDefaults.textButtonColors(containerColor = Forest.copy(alpha = .15f), contentColor = Forest)) { Text("Try again") }
                }
            }
        } else if (thumbnail) ImpoLoadingIndicator(Modifier.size(24.dp))
        else Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            ImpoLoadingIndicator(Modifier.size(32.dp), "Loading image…")
            Text("Loading image…", color = Muted, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

internal fun decodeDeliveredImage(local: File, maximumPixels: Int): Bitmap = try {
    ImageDecoder.decodeBitmap(ImageDecoder.createSource(local)) { decoder, info, _ ->
        val ratio = minOf(1.0, maximumPixels.toDouble() / maxOf(info.size.width, info.size.height))
        decoder.setTargetSize(maxOf(1, (info.size.width * ratio).toInt()), maxOf(1, (info.size.height * ratio).toInt()))
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
    }
} catch (error: Exception) {
    // ImageDecoder cannot read SVG.
    decodeSvg(local, maximumPixels) ?: throw error
}

/**
 * Draws an SVG with AndroidSVG, which runs no scripts and loads no external files. The size is the
 * declared width and height, else the viewBox, else the browser default 300 × 150. A transparent
 * SVG is drawn on white, as a browser shows it on a plain page.
 */
internal fun decodeSvg(local: File, maximumPixels: Int): Bitmap? {
    if (local.length() > 10_000_000) return null
    val head = local.inputStream().use { input -> ByteArray(8192).let { String(it, 0, maxOf(0, input.read(it))) } }
    if (!head.contains("<svg", ignoreCase = true)) return null
    val svg = local.inputStream().use { SVG.getFromInputStream(it) }
    val box = svg.documentViewBox
    var width = svg.documentWidth; var height = svg.documentHeight
    if (box != null && box.width() > 0 && box.height() > 0) {
        if (width <= 0 && height <= 0) { width = box.width(); height = box.height() }
        else if (width <= 0) width = height * box.width() / box.height()
        else if (height <= 0) height = width * box.height() / box.width()
    }
    if (width <= 0 || height <= 0) { width = 300f; height = 150f }
    if (box == null) svg.setDocumentViewBox(0f, 0f, width, height)
    svg.setDocumentWidth("100%"); svg.setDocumentHeight("100%")
    val ratio = maximumPixels / maxOf(width, height)
    val bitmap = Bitmap.createBitmap(maxOf(1, Math.round(width * ratio)), maxOf(1, Math.round(height * ratio)), Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    canvas.drawColor(Color.WHITE)
    svg.renderToCanvas(canvas)
    return bitmap
}

@Composable private fun ImageGallery(files: List<DeliveredFile>, initial: Int, labels: List<ImageLabel>,
    download: suspend (DeliveredFile) -> File, close: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pager = rememberPagerState(initialPage = initial) { files.size }
    var scale by remember(pager.currentPage) { mutableFloatStateOf(1f) }
    var offset by remember(pager.currentPage) { mutableStateOf(Offset.Zero) }
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    var stored by remember { mutableStateOf<Map<String, File>>(emptyMap()) }
    var shareError by remember { mutableStateOf(false) }
    val transform = rememberTransformableState { zoom, pan, _ ->
        scale = (scale * zoom).coerceIn(1f, 5f)
        val moved = offset + pan
        val x = viewport.width * (scale - 1) / 2
        val y = viewport.height * (scale - 1) / 2
        offset = Offset(moved.x.coerceIn(-x, x), moved.y.coerceIn(-y, y))
    }
    val current = files[pager.currentPage]
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Surface(color = Paper, modifier = Modifier.fillMaxSize().testTag("image.viewer")) {
            Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                // iOS inline bar: Done, the centred count, then Share once the image has loaded.
                Box(Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(horizontal = 8.dp), contentAlignment = Alignment.Center) {
                    Text("Image ${pager.currentPage + 1} of ${files.size}", color = Ink,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold))
                    TextButton(onClick = close, modifier = Modifier.align(Alignment.CenterStart).semantics { contentDescription = "Close image viewer" },
                        colors = ButtonDefaults.textButtonColors(contentColor = Forest)) { Text("Done", fontWeight = FontWeight.SemiBold) }
                    if (stored[current.fileId] != null) TextButton(onClick = {
                        try { shareDelivered(context, current, stored.getValue(current.fileId)); shareError = false }
                        catch (_: Exception) { shareError = true }
                    }, modifier = Modifier.align(Alignment.CenterEnd).semantics { contentDescription = "Save or share image" },
                        colors = ButtonDefaults.textButtonColors(contentColor = Forest)) { Text("Share") }
                }
                HorizontalPager(state = pager, key = { files[it].fileId }, userScrollEnabled = scale <= 1f,
                    modifier = Modifier.weight(1f).onSizeChanged { viewport = it }) { page ->
                    val active = page == pager.currentPage
                    Box(Modifier.fillMaxSize().then(if (active) Modifier.transformable(transform, canPan = { scale > 1f }) else Modifier)) {
                        DeliveredImage(files[page], download, maximumPixels = 2400, description = imageLabel(files, labels, page).description,
                            placeholder = files[page].previewFile,
                            modifier = Modifier.graphicsLayer {
                                scaleX = if (active) scale else 1f; scaleY = if (active) scale else 1f
                                translationX = if (active) offset.x else 0f; translationY = if (active) offset.y else 0f
                            }, loaded = { stored = stored + (files[page].fileId to it) })
                    }
                }
                if (shareError) Text("Couldn't open the share sheet. Try again.", color = Muted, modifier = Modifier.padding(12.dp))
                // iOS bottom bar: previous, the file name centred, next.
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(enabled = pager.currentPage > 0, onClick = { scope.launch { pager.animateScrollToPage(pager.currentPage - 1) } }, modifier = Modifier.size(44.dp)) {
                        Icon(ImpoIcons.ChevronLeft, "Previous image", Modifier.size(20.dp), tint = Ink)
                    }
                    Text(imageLabel(files, labels, pager.currentPage).caption, Modifier.weight(1f), color = Ink, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    IconButton(enabled = pager.currentPage < files.lastIndex, onClick = { scope.launch { pager.animateScrollToPage(pager.currentPage + 1) } }, modifier = Modifier.size(44.dp)) {
                        Icon(ImpoIcons.ChevronRight, "Next image", Modifier.size(20.dp), tint = Ink)
                    }
                }
            }
        }
    }
}

private fun shareDelivered(context: Context, file: DeliveredFile, stored: File) {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", stored)
    val intent = Intent(Intent.ACTION_SEND).setType(file.mediaType.ifBlank { "image/*" })
        .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    context.startActivity(Intent.createChooser(intent, "Save or share image"))
}
