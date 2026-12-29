package ai.impo.ui

import ai.impo.BuildConfig
import ai.impo.data.Account
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

internal object AccountPhotoCheck {
    const val FOLDER = "account-photo-check"
    const val FILE = "crop.jpg"
    const val LOG_TAG = "ImpoPhotoCrop"

    data class Jpeg(val width: Int, val height: Int, val exif: Boolean)

    fun enabled(account: Account?): Boolean = BuildConfig.DEBUG && account?.development == true

    fun inspect(jpeg: ByteArray): Jpeg? {
        fun byte(at: Int) = jpeg[at].toInt() and 0xFF
        if (jpeg.size < 4 || byte(0) != 0xFF || byte(1) != 0xD8) return null
        var at = 2
        var exif = false
        while (at + 4 <= jpeg.size) {
            if (byte(at) != 0xFF) return null
            val marker = byte(at + 1)
            if (marker == 0xFF) { at++; continue }
            val length = (byte(at + 2) shl 8) or byte(at + 3)
            if (length < 2 || at + 2 + length > jpeg.size) return null
            if (marker == 0xE1 && length >= 8 && String(jpeg, at + 4, 6, Charsets.ISO_8859_1) == "Exif\u0000\u0000") exif = true
            if (marker in 0xC0..0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC && length >= 7) {
                return Jpeg(width = (byte(at + 7) shl 8) or byte(at + 8), height = (byte(at + 5) shl 8) or byte(at + 6), exif = exif)
            }
            if (marker == 0xDA) return null
            at += 2 + length
        }
        return null
    }

    fun line(path: String, size: Int, jpeg: Jpeg?): String =
        "saved $path ${jpeg?.let { "${it.width}x${it.height}" } ?: "unreadable"} $size bytes exif=${jpeg?.exif?.let { if (it) "yes" else "no" } ?: "unknown"}"

    suspend fun save(cache: File, load: suspend () -> ByteArray?): Bitmap? {
        val jpeg = load() ?: return null
        return withContext(Dispatchers.IO) {
            val file = File(File(cache, FOLDER).apply { mkdirs() }, FILE).apply { writeBytes(jpeg) }
            Log.i(LOG_TAG, line(file.path, jpeg.size, inspect(jpeg)))
            BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
        }
    }
}
