package ai.impo.ui

import ai.impo.R
import ai.impo.appString
import ai.impo.interfaceLocale
import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt
import android.graphics.Canvas as BitmapCanvas
import android.graphics.Rect as PixelRect

internal class PhotoCropPicture(val image: ImageBitmap, val size: PhotoCrop.Pixels)

internal object PhotoCropImage {
    fun load(resolver: ContentResolver, uri: Uri): PhotoCropPicture {
        var size = PhotoCrop.Pixels(0, 0)
        val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
            size = PhotoCrop.Pixels(info.size.width, info.size.height)
            val shown = PhotoCrop.displaySize(size)
            if (shown != size) decoder.setTargetSize(shown.width, shown.height)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
        check(size.width > 0 && size.height > 0)
        return PhotoCropPicture(bitmap.asImageBitmap(), size)
    }

    fun jpeg(resolver: ContentResolver, uri: Uri, size: PhotoCrop.Pixels, square: PhotoCrop.Square, groupPicture: Boolean = false): ByteArray {
        val plan = PhotoCrop.plan(size, square)
        val cropped = ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
            check(info.size.width == size.width && info.size.height == size.height)
            if (plan.width != size.width || plan.height != size.height) decoder.setTargetSize(plan.width, plan.height)
            decoder.crop = PixelRect(plan.left, plan.top, plan.left + plan.side, plan.top + plan.side)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
        val side = if (groupPicture) minOf(192, plan.output) else plan.output
        val output = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        BitmapCanvas(output).apply {
            drawColor(android.graphics.Color.WHITE)
            drawBitmap(cropped, PixelRect(0, 0, cropped.width, cropped.height), PixelRect(0, 0, side, side), Paint(Paint.FILTER_BITMAP_FLAG))
        }
        cropped.recycle()
        return try {
            ByteArrayOutputStream().use { out ->
                check(output.compress(Bitmap.CompressFormat.JPEG, if (groupPicture) 78 else PhotoCrop.JPEG_QUALITY, out))
                out.toByteArray()
            }
        } finally { output.recycle() }
    }
}

private val FrameLimit = 440.dp
private val FrameSideMargin = 20.dp
private val FrameEndMargin = 12.dp
private val CropBackground = Color(0xFF0D0D0D)
private const val OUTSIDE_DIM = .62f
private const val SQUARE_ALPHA = .5f
private const val GUIDE_SHADE = .35f

internal fun photoCropZoomState(zoom: Float): String =
    appString(R.string.photo_crop_zoom_state, java.text.NumberFormat.getPercentInstance(interfaceLocale()).format(zoom.toDouble()))

private val ViewSaver = listSaver<PhotoCrop.View?, Float>(
    save = { view -> view?.let { listOf(it.zoom, it.centerX, it.centerY) } ?: emptyList() },
    restore = { values -> if (values.size == 3) PhotoCrop.View(values[0], values[1], values[2]) else null },
)

@Composable internal fun PhotoCropDialog(uri: Uri, groupPicture: Boolean = false, cancel: () -> Unit, failed: () -> Unit, done: (PhotoCrop.Pixels, PhotoCrop.Square) -> Unit) {
    val resolver = LocalContext.current.contentResolver
    val colors = LocalImpoColors.current
    var picture by remember(uri) { mutableStateOf<PhotoCropPicture?>(null) }
    val view = rememberSaveable(uri, stateSaver = ViewSaver) { mutableStateOf<PhotoCrop.View?>(null) }
    val latestFailed by rememberUpdatedState(failed)
    LaunchedEffect(uri) {
        val loaded = try { withContext(Dispatchers.Default) { PhotoCropImage.load(resolver, uri) } }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { null }
            catch (_: OutOfMemoryError) { null }
        if (loaded == null) { latestFailed(); return@LaunchedEffect }
        view.value = PhotoCrop.clamp(loaded.size, view.value ?: PhotoCrop.fit(loaded.size))
        picture = loaded
    }
    Dialog(onDismissRequest = cancel, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false, dismissOnClickOutside = false)) {
        val title = appString(R.string.photo_crop_title)
        Surface(color = CropBackground, contentColor = Color.White, modifier = Modifier.fillMaxSize().semantics { paneTitle = title }.testTag("photoCrop")) {
            Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                Text(title, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold), color = Color.White, textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp).semantics { heading() }.testTag("photoCrop.title"))
                BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().clipToBounds(), contentAlignment = Alignment.Center) {
                    val shown = picture
                    if (shown == null) ImpoLoadingIndicator(Modifier.size(32.dp), appString(R.string.account_photo_preparing))
                    else {
                        val frame = with(LocalDensity.current) { minOf(FrameLimit, maxWidth - FrameSideMargin * 2, maxHeight - FrameEndMargin * 2).coerceAtLeast(48.dp).toPx() }
                        PhotoCropArea(shown, view, frame, groupPicture)
                    }
                }
                Row(Modifier.align(Alignment.CenterHorizontally).widthIn(max = FrameLimit).fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = cancel, modifier = Modifier.heightIn(min = 48.dp).testTag("photoCrop.cancel"),
                        colors = ButtonDefaults.textButtonColors(contentColor = Color.White)) { Text(appString(R.string.common_cancel), style = MaterialTheme.typography.labelLarge) }
                    Spacer(Modifier.weight(1f))
                    Button(onClick = {
                        val shown = picture
                        val current = view.value
                        if (shown != null && current != null) done(shown.size, PhotoCrop.square(shown.size, current))
                    }, enabled = picture != null, shape = CircleShape, modifier = Modifier.widthIn(min = 112.dp, max = 160.dp).heightIn(min = 48.dp).testTag("photoCrop.done"),
                        colors = ButtonDefaults.buttonColors(containerColor = colors.forest, contentColor = colors.onForest,
                            disabledContainerColor = colors.forest.copy(alpha = .45f), disabledContentColor = colors.onForest)) {
                        Text(appString(R.string.common_done), style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
    }
}

@Composable private fun PhotoCropArea(picture: PhotoCropPicture, view: MutableState<PhotoCrop.View?>, frame: Float, groupPicture: Boolean) {
    val pixels = picture.size
    fun current() = view.value ?: PhotoCrop.fit(pixels)
    val zoomIn = appString(R.string.photo_crop_zoom_in)
    val zoomOut = appString(R.string.photo_crop_zoom_out)
    val described = appString(R.string.photo_crop_frame)
    val zoomState = photoCropZoomState(current().zoom)
    Canvas(Modifier.fillMaxSize()
        .pointerInput(pixels, frame) {
            detectTransformGestures { centroid, pan, zoom, _ ->
                val zoomed = PhotoCrop.zoomAt(pixels, current(), frame, zoom, centroid.x - size.width / 2f, centroid.y - size.height / 2f)
                view.value = PhotoCrop.pan(pixels, zoomed, frame, pan.x, pan.y)
            }
        }
        .pointerInput(pixels, frame) {
            detectTapGestures(onDoubleTap = { at ->
                view.value = PhotoCrop.doubleTap(pixels, current(), frame, at.x - size.width / 2f, at.y - size.height / 2f)
            })
        }
        .semantics {
            contentDescription = described
            stateDescription = zoomState
            customActions = listOf(
                CustomAccessibilityAction(zoomIn) { view.value = PhotoCrop.step(pixels, current(), PhotoCrop.ZOOM_STEP); true },
                CustomAccessibilityAction(zoomOut) { view.value = PhotoCrop.step(pixels, current(), -PhotoCrop.ZOOM_STEP); true },
            )
        }
        .testTag("photoCrop.frame")) {
        val shown = current()
        val scale = PhotoCrop.scale(pixels, shown, frame)
        drawImage(picture.image, srcOffset = IntOffset.Zero, srcSize = IntSize(picture.image.width, picture.image.height),
            dstOffset = IntOffset((center.x - shown.centerX * scale).roundToInt(), (center.y - shown.centerY * scale).roundToInt()),
            dstSize = IntSize((pixels.width * scale).roundToInt(), (pixels.height * scale).roundToInt()), filterQuality = FilterQuality.High)
        val half = frame / 2f
        val top = center.y - half
        val bottom = center.y + half
        val left = center.x - half
        val right = center.x + half
        val dim = Color.Black.copy(alpha = OUTSIDE_DIM)
        drawRect(dim, Offset.Zero, Size(size.width, top))
        drawRect(dim, Offset(0f, bottom), Size(size.width, size.height - bottom))
        drawRect(dim, Offset(0f, top), Size(left, frame))
        drawRect(dim, Offset(right, top), Size(size.width - right, frame))
        drawRect(Color.White.copy(alpha = SQUARE_ALPHA), Offset(left, top), Size(frame, frame), style = Stroke(1.dp.toPx()))
        if (groupPicture) {
            drawRoundRect(Color.White, Offset(left, top), Size(frame, frame), CornerRadius(frame / 4), style = Stroke(1.5.dp.toPx()))
        } else {
            drawCircle(Color.Black.copy(alpha = GUIDE_SHADE), half - .75.dp.toPx(), center, style = Stroke(3.dp.toPx()))
            drawCircle(Color.White, half - .75.dp.toPx(), center, style = Stroke(1.5.dp.toPx()))
        }
    }
}
