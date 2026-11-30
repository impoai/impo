package ai.impo.ui

import android.Manifest
import android.app.Activity
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.Settings
import android.util.Size
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material3.Button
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
import androidx.compose.ui.graphics.Color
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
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

/**
 * The attachment panel the + button opens in place of the keyboard: Camera, Photos, Files and,
 * in Main Chat, Call and Live (docs/composer.md). Photos opens the system Photo Picker; Google Play
 * allows a chat app no photo-library permission, so there is no recent-photos strip. Without [attachments]
 * (a member of a shared gadget) only Call and Live remain.
 */
@Composable internal fun AttachmentPanel(actions: AttachActions, call: (() -> Unit)?, live: (() -> Unit)?, close: () -> Unit, prefix: String, attachments: Boolean = true) {
    fun run(action: () -> Unit) { close(); action() }
    Row(Modifier.fillMaxWidth().padding(start = 22.dp, end = 22.dp, bottom = 14.dp).testTag("$prefix.panel"), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (attachments) {
            PanelTile("Camera", ImpoIcons.Camera, actions.enabled, "$prefix.panel.camera") { run(actions.camera) }
            PanelTile("Photos", ImpoIcons.Image, actions.enabled, "$prefix.panel.photos") { run(actions.photos) }
            PanelTile("Files", ImpoIcons.Paperclip, actions.enabled, "$prefix.panel.files") { run(actions.files) }
        }
        if (call != null) PanelTile("Call", ImpoIcons.Phone, true, "$prefix.panel.call") { run(call) }
        if (live != null) PanelTile("Live", ImpoIcons.AudioLines, true, "$prefix.panel.live") { run(live) }
    }
}

@Composable private fun RowScope.PanelTile(label: String, icon: ImageVector, enabled: Boolean, tag: String, onClick: () -> Unit) {
    // iOS panel tile: 84dp paper tile, strong icon over a 12sp muted label.
    Column(Modifier.weight(1f).heightIn(min = 84.dp).graphicsLayer { alpha = if (enabled) 1f else .45f }.clip(RoundedCornerShape(16.dp)).background(LocalImpoColors.current.card)
        .border(1.dp, Border, RoundedCornerShape(16.dp)).clickable(enabled = enabled, onClick = onClick).semantics { role = Role.Button }.testTag(tag)
        .padding(vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically)) {
        Icon(icon, null, Modifier.size(22.dp), tint = LocalImpoColors.current.iconStrong)
        Text(label, style = MaterialTheme.typography.labelMedium, color = Muted, maxLines = 1)
    }
}

/** The Live tile's choice when several gadgets are online: tap one to start or join its Live. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun LivePickerSheet(gadgets: List<Gadget>, choose: (Gadget) -> Unit, dismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Paper, contentColor = Ink,
        modifier = Modifier.testTag("chat.livePicker")) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp).padding(bottom = 24.dp)) {
            Text("Go Live with", style = MaterialTheme.typography.titleMedium, color = Ink, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp))
            gadgets.forEach { gadget ->
                StudyRow(gadget.name, if (gadget.live != null) "In Live" else "Online", ImpoIcons.Waypoints,
                    Modifier.testTag("chat.livePicker.${gadget.pairingId}")) { choose(gadget) }
            }
        }
    }
}
