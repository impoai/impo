package ai.impo.ui

import androidx.compose.ui.res.stringResource
import ai.impo.appString
import ai.impo.R
import androidx.compose.ui.text.font.FontWeight
import ai.impo.client.DeliveredFile
import ai.impo.client.isVideo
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
import androidx.compose.foundation.background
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
import kotlinx.coroutines.delay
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
    alignEnd: Boolean = false, onLongClick: (() -> Unit)? = null, onImageLongClick: ((DeliveredFile) -> Unit)? = null, loading: String? = null,
    firstMark: FirstFileMark? = null) {
    if (files.isEmpty()) return
    WithImageViewer { viewer ->
    FlowRow(modifier = if (alignEnd) Modifier.fillMaxWidth() else Modifier,
        horizontalArrangement = Arrangement.spacedBy(8.dp, if (alignEnd) Alignment.End else Alignment.Start),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        files.forEachIndexed { index, file ->
            key(file.fileId) { MarkedIf(firstMark.takeIf { index == 0 }) {
                val shape = RoundedCornerShape(12.dp)
                Surface(shape = shape, color = Sage,
                    modifier = Modifier.size(104.dp).testTag("message.image").messageMenuAnchor()
                        .clip(shape).combinedClickable(role = Role.Button, onLongClickLabel = stringResource(R.string.delivered_images_message_actions),
                            onLongClick = onImageLongClick?.let { press -> { press(file) } } ?: onLongClick, onClick = { viewer(files, index, emptyList(), download) })
                        .semantics { contentDescription = if (file.isVideo) videoTileLabel(file, index, files.size) else appString(R.string.delivered_images_open_image_1_s_of, index + 1, files.size, file.name) }) {
                    if (file.isVideo) DeliveredVideoTile(file, download)
                    else DeliveredImage(thumbnailSource(file), download, maximumPixels = 320, thumbnail = true,
                        loaded = { local -> if (onImageLongClick != null) ImageCodeReader.read(file.fileId, local) })
                    if (loading == file.fileId) Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black.copy(alpha = .38f)).testTag("message.image.loading"),
                        contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(20.dp), color = androidx.compose.ui.graphics.Color.White, strokeWidth = 2.dp) }
                }
            } }
        }
    }
    }
}

@Composable internal fun FeedPicture(file: DeliveredFile, description: String, ratio: Float?, download: suspend (DeliveredFile) -> File,
    modifier: Modifier = Modifier, square: Boolean = false, open: () -> Unit) {
    var measured by remember(file.fileId) { mutableStateOf<Float?>(null) }
    val shape = RoundedCornerShape(16.dp)
    Surface(shape = shape, color = Sage,
        modifier = modifier.fillMaxWidth().aspectRatio(if (square) 1f else feedPictureRatio(measured ?: ratio)).clip(shape)
            .clickable(role = Role.Button, onClickLabel = stringResource(R.string.delivered_images_open_image), onClick = open)
            .semantics { contentDescription = description }) {
        DeliveredImage(file, download, maximumPixels = if (square) 480 else 1440, thumbnail = true,
            scale = if (square) ContentScale.Crop else ContentScale.Fit,
            decoded = { if (!square) measured = it.width.toFloat() / it.height })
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

@Composable internal fun DeliveredImage(file: DeliveredFile, download: suspend (DeliveredFile) -> File,
    maximumPixels: Int, thumbnail: Boolean = false, modifier: Modifier = Modifier, description: String = file.name,
    scale: ContentScale = if (thumbnail) ContentScale.Crop else ContentScale.Fit, loaded: (File) -> Unit = {}, decoded: (Bitmap) -> Unit = {},
    placeholder: DeliveredFile? = null, near: Boolean = false, shareable: Boolean = true) {
    var bitmap by remember(file.fileId) { mutableStateOf<Bitmap?>(null) }
    var sharp by remember(file.fileId) { mutableStateOf(false) }
    var failed by remember(file.fileId) { mutableStateOf(false) }
    var attempt by remember(file.fileId) { mutableIntStateOf(0) }
    val currentDownload by rememberUpdatedState(download)
    val currentLoaded by rememberUpdatedState(loaded)
    val currentDecoded by rememberUpdatedState(decoded)
    LaunchedEffect(file.fileId, attempt, near) {
        if (near) {
            if (bitmap != null) return@LaunchedEffect
            delay(200)
            try {
                val shown = currentDownload(placeholder ?: file)
                withContext(Dispatchers.IO) { decodeDeliveredImage(shown, PREVIEW_PIXELS) }.let { if (bitmap == null) bitmap = it }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { }
            return@LaunchedEffect
        }
        if (sharp) return@LaunchedEffect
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
            sharp = true
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { failed = true }
    }
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        bitmap?.let {
            Image(it.asImageBitmap(), if (thumbnail) null else description, Modifier.fillMaxSize(), contentScale = scale)
            if (failed && !thumbnail && !near) TextButton(onClick = { attempt++ },
                modifier = Modifier.align(Alignment.BottomCenter).padding(12.dp),
                colors = ButtonDefaults.textButtonColors(containerColor = RaisedPaper, contentColor = Forest)) {
                Text(stringResource(R.string.common_try_again))
            }
        } ?: if (failed) {
            // iOS: a photo mark (24 muted in a tile, 32 ink on the page), the reason and a tinted Try again.
            Column(Modifier.padding(if (thumbnail) 0.dp else 16.dp), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(ImpoIcons.Image, null, Modifier.size(if (thumbnail) 24.dp else 32.dp), tint = if (thumbnail) Muted else Ink)
                if (!thumbnail) {
                    Text(appString(R.string.delivered_images_couldnt_preview_this_image), color = Ink, style = MaterialTheme.typography.bodyLarge)
                    if (shareable) Text(appString(R.string.delivered_images_check_your_connection_or_save), color = Muted,
                        style = MaterialTheme.typography.bodySmall, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    TextButton(onClick = { attempt++ }, colors = ButtonDefaults.textButtonColors(containerColor = Forest.copy(alpha = .15f), contentColor = Forest)) { Text(appString(R.string.common_try_again)) }
                }
            }
        } else if (thumbnail) ImpoLoadingIndicator(Modifier.size(24.dp))
        else Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            ImpoLoadingIndicator(Modifier.size(32.dp), appString(R.string.delivered_images_loading_image))
            Text(appString(R.string.delivered_images_loading_image), color = Muted, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

private const val PREVIEW_PIXELS = 640

internal fun decodeDeliveredImage(local: File, maximumPixels: Int): Bitmap = try {
    decodeBitmap(ImageDecoder.createSource(local), maximumPixels)
} catch (error: Exception) {
    // ImageDecoder cannot read SVG.
    decodeSvg(local, maximumPixels) ?: throw error
}

internal fun decodeBitmap(source: ImageDecoder.Source, maximumPixels: Int): Bitmap =
    ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
        val ratio = minOf(1.0, maximumPixels.toDouble() / maxOf(info.size.width, info.size.height))
        decoder.setTargetSize(maxOf(1, (info.size.width * ratio).toInt()), maxOf(1, (info.size.height * ratio).toInt()))
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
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
    return renderSvg(local.inputStream().use { SVG.getFromInputStream(it) }, maximumPixels)
}

internal fun renderSvg(svg: SVG, maximumPixels: Int): Bitmap {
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
    val saver = rememberPhotoSaver()
    val videoActions = rememberVideoActions(download)
    val contentActions = LocalContentActions.current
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
                Box(Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(horizontal = 8.dp), contentAlignment = Alignment.Center) {
                    Text(appString(R.string.delivered_images_image_1_s_of_2, pager.currentPage + 1, files.size), color = Ink,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold))
                    TextButton(onClick = close, modifier = Modifier.align(Alignment.CenterStart).semantics { contentDescription = appString(R.string.delivered_images_close_image_viewer) },
                        colors = ButtonDefaults.textButtonColors(contentColor = Forest)) { Text(appString(R.string.common_done), fontWeight = FontWeight.SemiBold) }
                    Row(Modifier.align(Alignment.CenterEnd), verticalAlignment = Alignment.CenterVertically) {
                        val video = current.isVideo
                        if (video || stored[current.fileId] != null) TextButton(onClick = {
                            if (video) videoActions.share(current)
                            else try { shareDelivered(context, current, stored.getValue(current.fileId)); shareError = false }
                            catch (_: Exception) { shareError = true }
                        }, enabled = !video || videoActions.busy == null, modifier = Modifier.testTag("image.share")
                            .semantics { contentDescription = appString(R.string.delivered_images_save_or_share_image) },
                            colors = ButtonDefaults.textButtonColors(contentColor = Forest)) {
                            if (video && videoActions.busy == current.fileId) CircularProgressIndicator(Modifier.size(16.dp), color = Forest, strokeWidth = 2.dp)
                            else Text(appString(R.string.common_share))
                        }
                        SaveToPhotosButton(saver, current, download)
                    }
                }
                HorizontalPager(state = pager, key = { files[it].fileId }, userScrollEnabled = scale <= 1f, beyondViewportPageCount = 2,
                    modifier = Modifier.weight(1f).onSizeChanged { viewport = it }) { page ->
                    val active = page == pager.currentPage
                    if (files[page].isVideo) VideoPage(files[page], active, download)
                    else Box(Modifier.fillMaxSize().then(if (active) Modifier.transformable(transform, canPan = { scale > 1f }) else Modifier)) {
                        DeliveredImage(files[page], download, maximumPixels = 2400, description = imageLabel(files, labels, page).description,
                            placeholder = files[page].previewFile, near = !active,
                            modifier = Modifier.graphicsLayer {
                                scaleX = if (active) scale else 1f; scaleY = if (active) scale else 1f
                                translationX = if (active) offset.x else 0f; translationY = if (active) offset.y else 0f
                            }, loaded = { stored = stored + (files[page].fileId to it); ImageCodeReader.read(files[page].fileId, it, first = true) })
                    }
                }
                ImageCodeReader.action(current.fileId)?.let { code -> contentActions?.let { host ->
                    Box(Modifier.fillMaxWidth().padding(top = 8.dp), contentAlignment = Alignment.Center) {
                        SecondaryCapsule(appString(R.string.image_open_qr_code), { host.openCode(code, close) }, Modifier.testTag("image.openCode"),
                            icon = ImpoIcons.Maximize, fill = false)
                    }
                } }
                videoActions.notice?.let { Text(it, color = Muted, modifier = Modifier.padding(12.dp).testTag("video.notice")) }
                if (shareError) Text(appString(R.string.delivered_images_couldnt_open_the_share_sheet), color = Muted, modifier = Modifier.padding(12.dp))
                // iOS bottom bar: previous, the file name centred, next.
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(enabled = pager.currentPage > 0, onClick = { scope.launch { pager.animateScrollToPage(pager.currentPage - 1) } }, modifier = Modifier.size(44.dp)) {
                        Icon(ImpoIcons.ChevronLeft, appString(R.string.delivered_images_previous_image), Modifier.size(20.dp), tint = Ink)
                    }
                    Text(imageLabel(files, labels, pager.currentPage).caption, Modifier.weight(1f), color = Ink, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    IconButton(enabled = pager.currentPage < files.lastIndex, onClick = { scope.launch { pager.animateScrollToPage(pager.currentPage + 1) } }, modifier = Modifier.size(44.dp)) {
                        Icon(ImpoIcons.ChevronRight, appString(R.string.delivered_images_next_image), Modifier.size(20.dp), tint = Ink)
                    }
                }
            }
        }
    }
}

internal fun shareDelivered(context: Context, file: DeliveredFile, stored: File) {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", stored)
    val intent = Intent(Intent.ACTION_SEND).setType(file.mediaType.ifBlank { "image/*" })
        .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    context.startActivity(Intent.createChooser(intent, appString(R.string.delivered_images_save_or_share_image)))
}
