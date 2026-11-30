package ai.impo.photos

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.LruCache
import android.util.Size
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant

/**
 * The photos of this phone's library as Photo Recap shows them: by the SDK's asset id, a MediaStore content URI
 * (`content://media/external_primary/images/media/42`). Only what MediaStore lets Impo read now is shown; nothing is
 * read over the network and nothing is written.
 */
object PhotoAssets {
    data class Asset(val id: String, val taken: Instant?, val width: Int, val height: Int)

    private val thumbnails = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }

    /** A thumbnail whose long side is about `side` pixels, or null when the photo is not readable now. */
    suspend fun thumbnail(context: Context, id: String, side: Int): Bitmap? {
        // Photo Recap has no library index on Android 9; do not request a thumbnail there.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val key = "$id#$side"
        thumbnails.get(key)?.let { return it }
        return withContext(Dispatchers.IO) {
            runCatching { context.contentResolver.loadThumbnail(Uri.parse(id), Size(side, side), null) }.getOrNull()
        }?.also { thumbnails.put(key, it) }
    }

    /** Forgets the thumbnails: another account, or the access changed. */
    fun clear() = thumbnails.evictAll()

    /** The photos of these ids that Impo may read now, in the same order. */
    suspend fun readable(context: Context, ids: List<String>): List<Asset> = withContext(Dispatchers.IO) {
        ids.distinct().mapNotNull { id ->
            runCatching {
                context.contentResolver.query(Uri.parse(id), arrayOf(MediaStore.MediaColumns.DATE_TAKEN, MediaStore.MediaColumns.DATE_ADDED,
                    MediaStore.MediaColumns.WIDTH, MediaStore.MediaColumns.HEIGHT), null, null, null)?.use { c ->
                    if (!c.moveToFirst()) return@use null
                    val taken = c.getLong(0).takeIf { it > 0 }?.let(Instant::ofEpochMilli) ?: c.getLong(1).takeIf { it > 0 }?.let(Instant::ofEpochSecond)
                    Asset(id, taken, c.getInt(2), c.getInt(3))
                }
            }.getOrNull()
        }
    }

    /**
     * The library item a picked URI is, as the SDK's asset id; null when it is not an item of this phone's library that
     * Impo may read (a cloud item, or one the access does not cover). The system Photo Picker answers its own URIs
     * (`content://media/picker/…/<id>`), whose last part is the MediaStore id of a local item: it is taken only when
     * MediaStore's item matches it ([pickedIsItem]). A document URI is mapped by `MediaStore.getMediaUri`.
     */
    suspend fun assetId(context: Context, picked: Uri): String? = withContext(Dispatchers.IO) {
        // The index cannot read picked library items on Android 9; retain its unavailable result.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return@withContext null
        runCatching {
            val resolver = context.contentResolver
            val media: Uri = when {
                DocumentsContract.isDocumentUri(context, picked) -> MediaStore.getMediaUri(context, picked) ?: return@runCatching null
                picked.authority == MediaStore.AUTHORITY -> picked
                else -> return@runCatching null
            }
            val id = media.lastPathSegment?.toLongOrNull() ?: return@runCatching null
            val files = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
            val row = resolver.query(files, arrayOf(MediaStore.MediaColumns.VOLUME_NAME, MediaStore.Files.FileColumns.MEDIA_TYPE,
                MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE), "${MediaStore.MediaColumns._ID} = ?", arrayOf(id.toString()), null)?.use { c ->
                if (!c.moveToFirst()) null else Triple(c.getString(0) ?: MediaStore.VOLUME_EXTERNAL_PRIMARY, c.getInt(1), c.getString(2) to c.getLong(3))
            } ?: return@runCatching null
            val (volume, type, nameSize) = row
            if ("picker" in media.pathSegments) {
                val pickedNameSize = resolver.query(picked, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                    if (!c.moveToFirst()) null else c.getString(0) to c.getLong(1)
                } ?: return@runCatching null
                if (!pickedIsItem(id, pickedNameSize.first, pickedNameSize.second, nameSize.first, nameSize.second)) return@runCatching null
            }
            itemId(volume, type, id)
        }.getOrNull()
    }

    /**
     * Every photo and video Impo may read now, newest first, as the SDK's asset ids. With limited access (Android 14
     * and later) these are exactly the ones the person selected in Android's own screen.
     */
    suspend fun selected(context: Context): List<String> = withContext(Dispatchers.IO) {
        val files = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
        val image = MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE
        val video = MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO
        runCatching {
            context.contentResolver.query(files, arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.VOLUME_NAME, MediaStore.Files.FileColumns.MEDIA_TYPE),
                "${MediaStore.Files.FileColumns.MEDIA_TYPE} IN (?, ?)", arrayOf(image.toString(), video.toString()),
                "${MediaStore.MediaColumns.DATE_ADDED} DESC")?.use { c ->
                buildList { while (c.moveToNext()) itemId(c.getString(1) ?: MediaStore.VOLUME_EXTERNAL_PRIMARY, c.getInt(2), c.getLong(0))?.let(::add) }
            }
        }.getOrNull() ?: emptyList()
    }

    /** The SDK's asset id of MediaStore's item `id`: its content URI in the images or videos collection of its volume. */
    private fun itemId(volume: String, type: Int, id: Long): String? {
        val collection = when (type) {
            MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE -> MediaStore.Images.Media.getContentUri(volume)
            MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO -> MediaStore.Video.Media.getContentUri(volume)
            else -> return null
        }
        return ContentUris.withAppendedId(collection, id).toString()
    }

    /**
     * A picked photo is MediaStore's item `id` when the sizes are the same and the picker names it as MediaStore does or
     * by the id itself: the Photo Picker of Android 13 and later names a local item `<id>.<extension>`, not by its file.
     */
    internal fun pickedIsItem(id: Long, pickedName: String?, pickedSize: Long, name: String?, size: Long): Boolean =
        pickedSize == size && pickedName != null && (pickedName == name || pickedName.substringBeforeLast('.') == id.toString())
}
