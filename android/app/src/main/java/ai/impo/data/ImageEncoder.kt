package ai.impo.data

import ai.impo.client.EncodedImage
import ai.impo.client.ImageUploadRules
import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer

object ImageEncoder {
    fun photoCopy(resolver: ContentResolver, uri: Uri): EncodedImage? {
        val head = runCatching { resolver.openInputStream(uri)?.use { read(it, ImageUploadRules.HEAD_BYTES) } }.getOrNull() ?: return null
        if (!ImageUploadRules.mayBeAnimated(head)) return sendCopy(ImageDecoder.createSource(resolver, uri))
        val bytes = runCatching { resolver.openInputStream(uri)?.use { read(it, ImageUploadRules.SEND_BYTES + 1) } }.getOrNull() ?: return null
        if (bytes.size > ImageUploadRules.SEND_BYTES)
            return if (ImageUploadRules.mayBeAnimatedWhenLarge(bytes)) null else sendCopy(ImageDecoder.createSource(resolver, uri))
        if (ImageUploadRules.isAnimated(bytes)) return null
        return sendCopy(ImageDecoder.createSource(ByteBuffer.wrap(bytes)))
    }

    private fun read(stream: InputStream, limit: Int): ByteArray {
        val output = ByteArrayOutputStream()
        val chunk = ByteArray(8192)
        while (output.size() < limit) {
            val count = stream.read(chunk, 0, minOf(chunk.size, limit - output.size()))
            if (count < 0) break
            output.write(chunk, 0, count)
        }
        return output.toByteArray()
    }

    fun sendCopy(source: ImageDecoder.Source): EncodedImage? =
        encode(source, ImageUploadRules.SEND_PIXELS, listOf(ImageUploadRules.SEND_QUALITY), ImageUploadRules.SEND_BYTES)

    fun preview(source: ImageDecoder.Source): EncodedImage? =
        encode(source, ImageUploadRules.PREVIEW_PIXELS, ImageUploadRules.PREVIEW_QUALITIES, ImageUploadRules.PREVIEW_BYTES)

    private fun encode(source: ImageDecoder.Source, limit: Int, qualities: List<Int>, maxBytes: Int): EncodedImage? {
        val decoded = runCatching {
            ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setTargetSampleSize(ImageUploadRules.sampleSize(info.size.width, info.size.height, limit))
            }
        }.getOrNull() ?: return null
        val (width, height) = ImageUploadRules.fitted(decoded.width, decoded.height, limit)
        val scaled = if (width == decoded.width && height == decoded.height) decoded else Bitmap.createScaledBitmap(decoded, width, height, true)
        val opaque = if (!scaled.hasAlpha()) scaled else Bitmap.createBitmap(scaled.width, scaled.height, Bitmap.Config.ARGB_8888).also {
            Canvas(it).apply { drawColor(Color.WHITE); drawBitmap(scaled, 0f, 0f, null) }
        }
        try {
            val bytes = ImageUploadRules.firstFitting(qualities, maxBytes) { quality ->
                ByteArrayOutputStream().let { out -> if (opaque.compress(Bitmap.CompressFormat.JPEG, quality, out)) out.toByteArray() else null }
            } ?: return null
            return EncodedImage(bytes, opaque.width, opaque.height)
        } finally {
            if (opaque !== scaled) opaque.recycle()
            if (scaled !== decoded) scaled.recycle()
            decoded.recycle()
        }
    }
}
