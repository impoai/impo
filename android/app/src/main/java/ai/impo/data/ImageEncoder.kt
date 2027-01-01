package ai.impo.data

import ai.impo.client.EncodedImage
import ai.impo.client.ImageUploadRules
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.File

object ImageEncoder {
    fun takePhotoCopy(original: File): EncodedImage? {
        var keepOriginal = false
        try {
            val copy = if (animated(original)) null else sendCopy(ImageDecoder.createSource(original))
            keepOriginal = copy == null
            return copy
        } finally {
            if (!keepOriginal) original.delete()
        }
    }

    private fun animated(file: File): Boolean = DataInputStream(file.inputStream()).use { input ->
        val size = file.length()
        val head = ByteArray(minOf(size, ImageUploadRules.HEAD_BYTES.toLong()).toInt())
        input.readFully(head)
        if (!ImageUploadRules.mayBeAnimated(head)) return@use false
        val prefix = head.copyOf(minOf(size, ImageUploadRules.SEND_BYTES.toLong()).toInt())
        input.readFully(prefix, head.size, prefix.size - head.size)
        if (size > prefix.size) ImageUploadRules.mayBeAnimatedWhenLarge(prefix) else ImageUploadRules.isAnimated(prefix)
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
