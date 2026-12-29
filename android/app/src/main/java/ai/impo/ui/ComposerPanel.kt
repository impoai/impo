package ai.impo.ui

import ai.impo.text
import ai.impo.label
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import ai.impo.R
import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Size
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import ai.impo.client.Gadget
import com.photolife.intelligence.MediaStoreLibrarySource
import ai.impo.photos.PhotoAccess
import ai.impo.photos.PhotoFeature
import ai.impo.photos.PhotoPermissions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext

/** Text or voice: how the composer takes input on this device (docs/composer.md). Every composer follows the last choice. */
object ComposerInputMode {
    private const val Key = "composer.inputMode"
    private val voice = MutableStateFlow<Boolean?>(null)

    fun voice(context: Context): StateFlow<Boolean?> {
        if (voice.value == null) voice.value = prefs(context).getString(Key, "text") == "voice"
        return voice
    }
    fun set(context: Context, value: Boolean) {
        voice.value = value
        prefs(context).edit().putString(Key, if (value) "voice" else "text").apply()
    }
    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences("impo.composer", Context.MODE_PRIVATE)
}

@Composable internal fun AttachmentPanel(actions: AttachActions, call: (() -> Unit)?, live: (() -> Unit)?, close: () -> Unit, prefix: String, attachments: Boolean = true) {
    fun run(action: () -> Unit) { close(); action() }
    Column(Modifier.fillMaxWidth().padding(start = 22.dp, end = 22.dp, bottom = 14.dp).testTag("$prefix.panel"),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (attachments) {
                PanelTile(stringResource(R.string.common_camera), ImpoIcons.Camera, actions.enabled, "$prefix.panel.camera") { run(actions.camera) }
                PanelTile(stringResource(R.string.common_photos), ImpoIcons.Image, actions.enabled, "$prefix.panel.photos") { run(actions.photos) }
                PanelTile(stringResource(R.string.composer_panel_files), ImpoIcons.Paperclip, actions.enabled, "$prefix.panel.files") { run(actions.files) }
            }
            if (call != null) PanelTile(stringResource(R.string.composer_panel_call), ImpoIcons.Phone, true, "$prefix.panel.call") { run(call) }
            if (live != null) PanelTile(stringResource(R.string.composer_panel_live), ImpoIcons.AudioLines, true, "$prefix.panel.live") { run(live) }
        }
        if (attachments) RecentAttachmentPhotos(actions, close, prefix)
    }
}

@Composable private fun RecentAttachmentPhotos(actions: AttachActions, close: () -> Unit, prefix: String) {
    val context = LocalContext.current
    var resumed by remember { mutableIntStateOf(0) }
    OnResume { resumed++ }
    val library by produceState(emptyList<Uri>(), context, resumed) {
        value = withContext(Dispatchers.IO) { recentAttachmentPhotos(context) }
    }
    val photos = (library + actions.recentPicks).distinct().take(24)
    var selected by remember { mutableStateOf(emptyList<Uri>()) }
    val chosen = selected.filter { it in photos }.take(actions.remaining)
    if (PhotoFeature.available && PhotoAccess.of(context) != PhotoAccess.Full) {
        val scope = rememberCoroutineScope()
        val access = PhotoAccess.of(context)
        val permissions = MediaStoreLibrarySource.requiredPermissions()
            .filter { it != android.Manifest.permission.READ_MEDIA_VIDEO }.toTypedArray()
        val denied = access == PhotoAccess.None && permissions.any { context.devicePermissionAsked(it) }
        TextButton(onClick = {
            scope.launch {
                if (denied) {
                    runCatching { context.startActivity(android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", context.packageName, null))) }
                } else {
                    PhotoPermissions.requester.request(permissions)
                    permissions.forEach(context::noteDevicePermission)
                    resumed++
                }
            }
        }, modifier = Modifier.testTag("$prefix.panel.photos.access")) {
            Text(stringResource(when {
                denied -> R.string.parity_open_android_settings
                access == PhotoAccess.Limited -> R.string.my_photos_choose_more
                else -> R.string.parity_photo_access
            }))
        }
    }
    if (photos.isEmpty()) return
    LazyRow(Modifier.fillMaxWidth().testTag("$prefix.panel.photos.recent"), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(photos, key = { it.toString() }) { photo ->
            val index = chosen.indexOf(photo)
            RecentAttachmentThumbnail(photo, index, actions.enabled && (index >= 0 || chosen.size < actions.remaining)) {
                selected = if (index < 0) chosen + photo else chosen - photo
            }
        }
    }
    val addLabel = if (chosen.isEmpty()) stringResource(R.string.parity_tap_photos_to_choose)
        else pluralStringResource(R.plurals.parity_add_selected_photos, chosen.size, chosen.size)
    PrimaryCapsule(addLabel,
        { close(); actions.addPhotos(chosen) }, Modifier.testTag("$prefix.panel.photos.add"), enabled = actions.enabled && chosen.isNotEmpty())
}

@Composable private fun RecentAttachmentThumbnail(uri: Uri, order: Int, enabled: Boolean, choose: () -> Unit) {
    val context = LocalContext.current
    val thumbnail by produceState<Bitmap?>(null, context, uri) {
        value = withContext(Dispatchers.IO) {
            val small = if (Build.VERSION.SDK_INT >= 29) runCatching {
                context.contentResolver.loadThumbnail(uri, Size(180, 180), null)
            }.getOrNull() else null
            small ?: runCatching {
                android.graphics.ImageDecoder.decodeBitmap(android.graphics.ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
                    val scale = minOf(1f, 180f / maxOf(info.size.width, info.size.height))
                    decoder.setTargetSize((info.size.width * scale).toInt().coerceAtLeast(1), (info.size.height * scale).toInt().coerceAtLeast(1))
                }
            }.getOrNull()
        }
    }
    val label = stringResource(R.string.common_photos)
    val bitmap = thumbnail
    Box(Modifier.size(84.dp).clip(RoundedCornerShape(12.dp)).background(Sage)
        .clickable(enabled = enabled && bitmap != null, role = Role.Checkbox, onClick = choose)
        .semantics { contentDescription = label; selected = order >= 0 }) {
        if (bitmap != null) Image(bitmap.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Icon(ImpoIcons.Image, null, Modifier.align(Alignment.Center), tint = QuietIcon)
        if (order >= 0) Box(Modifier.align(Alignment.TopEnd).padding(4.dp).size(24.dp).background(Forest, CircleShape), contentAlignment = Alignment.Center) {
            Text((order + 1).toString(), color = LocalImpoColors.current.onForest, style = MaterialTheme.typography.labelMedium)
        }
    }
}

private fun recentAttachmentPhotos(context: Context): List<Uri> {
    if (!PhotoAccess.of(context).canRead) return emptyList()
    val media = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
    return runCatching {
        buildList {
            context.contentResolver.query(media, arrayOf(MediaStore.Images.Media._ID), null, null,
                "${MediaStore.Images.Media.DATE_ADDED} DESC, ${MediaStore.Images.Media._ID} DESC")?.use { rows ->
                while (size < 24 && rows.moveToNext()) add(ContentUris.withAppendedId(media, rows.getLong(0)))
            }
        }
    }.getOrDefault(emptyList())
}

@Composable private fun RowScope.PanelTile(label: String, icon: ImageVector, enabled: Boolean, tag: String, onClick: () -> Unit) {
    // iOS panel tile: 84dp paper tile, strong icon over a 12sp muted label.
    Column(Modifier.weight(1f).heightIn(min = 84.dp).graphicsLayer { alpha = if (enabled) 1f else .45f }.clip(RoundedCornerShape(16.dp)).background(LocalImpoColors.current.card)
        .border(1.dp, Border, RoundedCornerShape(16.dp)).clickable(enabled = enabled, onClick = onClick).semantics { role = Role.Button }.testTag(tag)
        .padding(vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically)) {
        Icon(icon, null, Modifier.size(22.dp), tint = LocalImpoColors.current.iconStrong)
        Text(label, style = MaterialTheme.typography.labelMedium, color = Muted)
    }
}

/** The Live tile's choice when several gadgets are online: tap one to start or join its Live. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun LivePickerSheet(gadgets: List<Gadget>, choose: (Gadget) -> Unit, dismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Paper, contentColor = Ink,
        modifier = Modifier.testTag("chat.livePicker")) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp).padding(bottom = 24.dp)) {
            Text(stringResource(R.string.composer_panel_go_live_with), style = MaterialTheme.typography.titleMedium, color = Ink, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp))
            gadgets.forEach { gadget ->
                Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).clip(RoundedCornerShape(12.dp)).clickable { choose(gadget) }.semantics(mergeDescendants = true) { role = Role.Button }
                    .testTag("chat.livePicker.${gadget.pairingId}").padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(ImpoIcons.Waypoints, null, Modifier.size(19.dp), tint = LocalImpoColors.current.icon)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(gadget.name, style = MaterialTheme.typography.titleMedium, color = Ink, maxLines = 1)
                        if (gadget.live != null) Text(stringResource(R.string.composer_panel_in_live), style = MaterialTheme.typography.labelMedium, color = LocalImpoColors.current.success)
                        else GadgetConnectionStatus(gadget)
                    }
                    Icon(ImpoIcons.AudioLines, null, Modifier.size(18.dp), tint = LocalImpoColors.current.icon)
                }
            }
        }
    }
}
