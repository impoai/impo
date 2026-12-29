package ai.impo.data

import ai.impo.client.DeliveredFile
import ai.impo.client.DriveDocumentKind
import ai.impo.client.DriveRules
import ai.impo.client.EncodedImage
import ai.impo.client.VideoSendRules
import ai.impo.client.isVideo
import ai.impo.ui.FileTypes
import ai.impo.ui.isDriveUpload
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.File
import java.io.IOException
import java.util.Locale

internal object FileStillRules {
    private const val DOCUMENT_BYTES = 32L * 1024 * 1024
    private const val VIDEO_BYTES = 100L * 1024 * 1024
    private val undecodable = setOf("video/x-ms-wmv", "video/x-flv")

    fun isPdf(file: DeliveredFile): Boolean = DriveRules.documentKind(file) == DriveDocumentKind.Pdf

    fun pageKind(file: DeliveredFile): DocumentPageKind? = DocumentPages.kind(FileTypes.resolve(file.name, file.mediaType).id, file.name, file.mediaType)

    fun hasPage(file: DeliveredFile): Boolean = isPdf(file) || pageKind(file) != null

    fun streams(file: DeliveredFile): Boolean = isDriveUpload(file.fileId) && VideoSendRules.isVideo(file.mediaType)

    fun loadsWhole(file: DeliveredFile): Boolean = if (!file.isVideo) file.sizeBytes in 1..DOCUMENT_BYTES
        else file.sizeBytes in 1..VIDEO_BYTES && file.mediaType.substringBefore(';').trim().lowercase(Locale.ROOT) !in undecodable &&
            file.name.substringAfterLast('.', "").lowercase(Locale.ROOT) !in setOf("wmv", "flv")

    fun canMake(file: DeliveredFile): Boolean = (file.isVideo || hasPage(file)) && (file.preview != null || streams(file) || loadsWhole(file))
}

internal class UnreadableStill : IOException("This file has no readable still")

internal object FileStill {
    const val PAGE_PIXELS = 1000

    fun entry(fileId: String) = DeliveredFile(fileId, "impo-still.jpg", "image/jpeg", DeliveredFile.UNKNOWN_SIZE)

    fun of(file: DeliveredFile, local: File): EncodedImage? =
        if (file.isVideo) VideoPreparer.poster(local) else runCatching { page(file, local)?.let { VideoPreparer.posterImage(it, PAGE_PIXELS) } }.getOrNull()

    private fun page(file: DeliveredFile, local: File): Bitmap? {
        val kind = FileStillRules.pageKind(file)
        if (FileStillRules.isPdf(file) || kind == null) return pdfPage(local)
        return DocumentPages.read(kind, local, file.name)?.let { DocumentPageDrawing(it, PAGE_PIXELS).draw() }
    }

    private fun pdfPage(local: File): Bitmap {
        val descriptor = ParcelFileDescriptor.open(local, ParcelFileDescriptor.MODE_READ_ONLY)
        val renderer = try { PdfRenderer(descriptor) } catch (error: Exception) { descriptor.close(); throw error }
        return renderer.use { document ->
            document.openPage(0).use { page ->
                val scale = PAGE_PIXELS.toFloat() / maxOf(page.width, page.height, 1)
                Bitmap.createBitmap((page.width * scale).toInt().coerceAtLeast(1), (page.height * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888).also {
                    it.eraseColor(Color.WHITE)
                    page.render(it, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                }
            }
        }
    }
}

internal class SharedFileWork(private val scope: CoroutineScope) {
    private class Flight(val result: Deferred<File>) { var waiting = 0 }

    private val flights = HashMap<String, Flight>()
    private val stills = Semaphore(2)

    suspend fun value(key: String, work: suspend () -> File): File {
        val flight = synchronized(flights) {
            val current = flights[key]?.takeUnless { it.result.isCompleted }
                ?: Flight(scope.async(start = CoroutineStart.LAZY) { work() }).also { flights[key] = it }
            current.waiting++
            current
        }
        try { return flight.result.await() }
        finally {
            synchronized(flights) {
                flight.waiting--
                if (flight.waiting == 0) {
                    if (flights[key] === flight) flights.remove(key)
                    flight.result.cancel()
                }
            }
        }
    }

    suspend fun limited(work: suspend () -> File): File = stills.withPermit { work() }
}
