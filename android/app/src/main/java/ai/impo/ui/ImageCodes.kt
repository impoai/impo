package ai.impo.ui

import ai.impo.R
import ai.impo.client.FoundImageCode
import ai.impo.client.ImageCodeAction
import ai.impo.client.ImageCodeRules
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.ReaderException
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.multi.qrcode.QRCodeMultiReader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.Executors

internal const val IMAGE_CODE_PIXELS = 2048

internal fun readImageCodes(pixels: IntArray, width: Int, height: Int): List<FoundImageCode> {
    if (width <= 0 || height <= 0 || pixels.size < width * height) return emptyList()
    val opaque = IntArray(width * height) { index ->
        val pixel = pixels[index]
        val alpha = pixel ushr 24
        if (alpha == 255) pixel else {
            fun channel(shift: Int) = (((pixel shr shift) and 0xFF) * alpha + 255 * (255 - alpha)) / 255
            (0xFF shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
        }
    }
    val hints = mapOf(DecodeHintType.TRY_HARDER to true, DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE))
    val results = try {
        QRCodeMultiReader().decodeMultiple(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(width, height, opaque))), hints)
    } catch (_: ReaderException) { emptyArray() }
    return results.mapNotNull { result ->
        val text = result.text ?: return@mapNotNull null
        val points = result.resultPoints.orEmpty().filterNotNull()
        val top = points.minOfOrNull { it.y.toDouble() } ?: 0.0
        val left = points.minOfOrNull { it.x.toDouble() } ?: 0.0
        FoundImageCode(text, top / height, left / width)
    }.distinctBy { it.payload to (it.top * 100).toInt() }
}

internal fun readImageCodes(file: File): List<String> {
    val bitmap = decodeDeliveredImage(file, IMAGE_CODE_PIXELS)
    val pixels = IntArray(bitmap.width * bitmap.height)
    bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
    return ImageCodeRules.inReadingOrder(readImageCodes(pixels, bitmap.width, bitmap.height))
}

internal object ImageCodeReader {
    private class Read(val key: String, val fileId: String, val file: File)

    private val found = mutableStateMapOf<String, ImageCodeAction>()
    private val lock = Any()
    private val seen = HashSet<String>()
    private val soon = ArrayDeque<Read>()
    private val later = ArrayDeque<Read>()
    private var running = false
    private val scope = CoroutineScope(SupervisorJob() + Executors.newSingleThreadExecutor { work ->
        Thread(work, "image-codes").apply { priority = Thread.MIN_PRIORITY; isDaemon = true }
    }.asCoroutineDispatcher())

    fun action(fileId: String): ImageCodeAction? = found[fileId]

    fun read(fileId: String, file: File, first: Boolean = false) {
        if (found.containsKey(fileId)) return
        val key = fileId + "\u0000" + file.path
        synchronized(lock) {
            if (!seen.add(key)) {
                if (first) later.firstOrNull { it.key == key }?.let { waiting -> later.remove(waiting); soon.addFirst(waiting) }
                return
            }
            val read = Read(key, fileId, file)
            if (first) soon.addFirst(read) else later.addLast(read)
            if (running) return
            running = true
        }
        scope.launch { drain() }
    }

    private suspend fun drain() {
        while (true) {
            val next = synchronized(lock) { soon.removeFirstOrNull() ?: later.removeFirstOrNull() ?: run { running = false; null } } ?: return
            val known = withContext(Dispatchers.Main) { found.containsKey(next.fileId) }
            if (known) continue
            val action = runCatching { ImageCodeRules.action(readImageCodes(next.file)) }.getOrNull() ?: continue
            withContext(Dispatchers.Main) { if (!found.containsKey(next.fileId)) found[next.fileId] = action }
        }
    }
}

@Composable internal fun imageCodeOpener(file: ai.impo.client.DeliveredFile?, closeViewer: () -> Unit = {}): (() -> Unit)? {
    val host = LocalContentActions.current ?: return null
    val action = file?.let { ImageCodeReader.action(it.fileId) } ?: return null
    return { host.openCode(action, closeViewer) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun ImageCodeSheet(action: ImageCodeAction, close: () -> Unit) {
    val context = LocalContext.current
    val (title, body, copied) = when (action) {
        is ImageCodeAction.Link -> Triple(stringResource(R.string.image_code_open_link), action.url, action.url)
        is ImageCodeAction.Text -> Triple(stringResource(R.string.image_code_text), action.text, action.text)
        is ImageCodeAction.Invite -> return
    }
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Paper, contentColor = Ink,
        modifier = Modifier.testTag("imageCode.sheet")) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 22.dp).padding(bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (action is ImageCodeAction.Link) {
                val parts = ImageCodeRules.addressParts(action.url)
                Text(buildAnnotatedString {
                    append(parts.before)
                    withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(parts.host) }
                    append(parts.after)
                }, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.testTag("imageCode.address"))
                PrimaryCapsule(stringResource(R.string.common_open), {
                    close()
                    runCatching { openWeb(context, action.url) }
                }, Modifier.testTag("imageCode.open"))
                SecondaryCapsule(stringResource(R.string.common_copy_link), { copyPlainText(context, copied); close() }, Modifier.testTag("imageCode.copy"))
            } else {
                SelectionContainer { Text(body, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.testTag("imageCode.text")) }
                PrimaryCapsule(stringResource(R.string.common_copy), { copyPlainText(context, copied); close() }, Modifier.testTag("imageCode.copy"))
            }
            QuietCapsule(stringResource(R.string.common_cancel), close, Modifier.testTag("imageCode.cancel"))
        }
    }
}
