package ai.impo.ui

import ai.impo.R
import ai.impo.appString
import ai.impo.client.DeliveredFile
import ai.impo.client.isVideo
import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

private val galleryImageTypes = setOf("image/jpeg", "image/png", "image/gif", "image/webp", "image/heic", "image/heif", "image/avif", "image/bmp")

internal data class GallerySave(val name: String, val mediaType: String, val decode: Boolean, val video: Boolean)

internal fun gallerySave(name: String, mediaType: String): GallerySave {
    val extension = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
    val declared = mediaType.substringBefore(';').trim().lowercase(Locale.ROOT)
    val type = declared.takeUnless { it.isBlank() || it == "application/octet-stream" }
        ?: when (extension) {
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "gif" -> "image/gif"
            "webp" -> "image/webp"
            "heic" -> "image/heic"
            "heif" -> "image/heif"
            "avif" -> "image/avif"
            "bmp" -> "image/bmp"
            "svg" -> "image/svg+xml"
            "mp4", "m4v" -> "video/mp4"
            "mov" -> "video/quicktime"
            "webm" -> "video/webm"
            "3gp" -> "video/3gpp"
            "3g2" -> "video/3gpp2"
            "mkv" -> "video/x-matroska"
            "avi" -> "video/x-msvideo"
            "wmv" -> "video/x-ms-wmv"
            "flv" -> "video/x-flv"
            "mpeg", "mpg" -> "video/mpeg"
            "ogv" -> "video/ogg"
            "qt" -> "video/quicktime"
            else -> "image/png"
        }
    val shown = name.trim().ifEmpty { "Impo" }
    if (type.startsWith("video/")) return GallerySave(shown, type, decode = false, video = true)
    if (type in galleryImageTypes) return GallerySave(shown, type, decode = false, video = false)
    return GallerySave(shown.substringBeforeLast('.', shown) + ".png", "image/png", decode = true, video = false)
}

@Suppress("DEPRECATION")
internal fun saveToGallery(context: Context, stored: File, name: String, mediaType: String) {
    val save = gallerySave(name, mediaType)
    val scoped = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, save.name)
        put(MediaStore.MediaColumns.MIME_TYPE, save.mediaType)
    }
    val folder = if (save.video) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_PICTURES
    val collection = if (scoped) {
        values.put(MediaStore.MediaColumns.RELATIVE_PATH, "$folder/Impo")
        values.put(MediaStore.MediaColumns.IS_PENDING, 1)
        if (save.video) MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        else MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    } else {
        val directory = File(Environment.getExternalStoragePublicDirectory(folder), "Impo")
        check(directory.isDirectory || directory.mkdirs())
        val base = save.name.substringBeforeLast('.', save.name)
        val extension = save.name.substringAfterLast('.', "").let { if (it.isEmpty()) "" else ".$it" }
        val target = generateSequence(0) { it + 1 }.map { index -> File(directory, if (index == 0) save.name else "$base ($index)$extension") }.first { !it.exists() }
        values.put(MediaStore.MediaColumns.DATA, target.absolutePath)
        if (save.video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
    }
    val resolver = context.contentResolver
    val uri = requireNotNull(resolver.insert(collection, values))
    try {
        requireNotNull(resolver.openOutputStream(uri)).use { output ->
            if (save.decode) check(decodeDeliveredImage(stored, 4096).compress(Bitmap.CompressFormat.PNG, 100, output))
            else stored.inputStream().use { it.copyTo(output) }
        }
        if (scoped) check(resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null) == 1)
    } catch (failure: Exception) {
        runCatching { resolver.delete(uri, null, null) }
        throw failure
    }
}

internal fun interface StorageAccess { fun request(answer: (Boolean) -> Unit) }

@Composable internal fun rememberStorageAccess(): StorageAccess {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) return remember { StorageAccess { it(true) } }
    val context = LocalContext.current
    val waiting = remember { arrayOfNulls<(Boolean) -> Unit>(1) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        waiting[0]?.invoke(granted)
        waiting[0] = null
    }
    return remember(context, launcher) {
        StorageAccess { answer ->
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED) answer(true)
            else { waiting[0] = answer; launcher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE) }
        }
    }
}

internal class PhotoSaver(private val context: Context, private val scope: CoroutineScope, private val access: () -> StorageAccess) {
    var saving by mutableStateOf<String?>(null); private set

    fun save(file: DeliveredFile, local: suspend (DeliveredFile) -> File) {
        if (saving != null) return
        access().request { granted ->
            if (!granted) { tell(if (gallerySave(file.name, file.mediaType).video) R.string.video_save_denied else R.string.image_save_denied); return@request }
            if (saving != null) return@request
            saving = file.fileId
            scope.launch {
                try {
                    val stored = local(file)
                    withContext(Dispatchers.IO) { saveToGallery(context, stored, file.name, file.mediaType) }
                    tell(R.string.image_saved)
                } catch (cancelled: CancellationException) { throw cancelled
                } catch (_: Exception) { tell(if (gallerySave(file.name, file.mediaType).video) R.string.video_save_failed else R.string.image_save_failed)
                } finally { saving = null }
            }
        }
    }

    private fun tell(text: Int) = Toast.makeText(context, appString(text), Toast.LENGTH_SHORT).show()
}

@Composable internal fun rememberPhotoSaver(): PhotoSaver {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val access by rememberUpdatedState(rememberStorageAccess())
    return remember(context, scope) { PhotoSaver(context, scope) { access } }
}

@Composable internal fun SaveToPhotosButton(saver: PhotoSaver, file: DeliveredFile, download: suspend (DeliveredFile) -> File,
    modifier: Modifier = Modifier, icon: ImageVector = ImpoIcons.Image) {
    IconButton(onClick = { saver.save(file, download) }, enabled = saver.saving == null,
        modifier = modifier.size(44.dp).testTag(if (file.isVideo) "video.saveToPhotos" else "image.saveToPhotos")) {
        if (saver.saving == file.fileId) CircularProgressIndicator(Modifier.size(18.dp), color = Ink, strokeWidth = 2.dp)
        else Icon(icon, stringResource(R.string.image_save_to_photos), Modifier.size(18.dp), tint = Ink)
    }
}
