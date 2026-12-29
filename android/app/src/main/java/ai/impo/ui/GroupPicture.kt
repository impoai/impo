package ai.impo.ui

import ai.impo.R
import ai.impo.client.GroupPicture
import ai.impo.client.SwitchPicture
import ai.impo.data.AppState
import ai.impo.data.AppViewModel
import ai.impo.data.StickerStore
import android.content.ActivityNotFoundException
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal object GroupPictureColors {
    private val stops = mapOf(
        "forest" to (0xFF3F7D5E to 0xFF2A5A43), "orange" to (0xFFF4A259 to 0xFFE07B39), "blue" to (0xFF6FA8F5 to 0xFF3F78D9),
        "purple" to (0xFFA58BF0 to 0xFF7A5AD6), "pink" to (0xFFF59AC0 to 0xFFE0619A), "yellow" to (0xFFF8D66D to 0xFFE9B530),
        "teal" to (0xFF5CC7C0 to 0xFF2A9C97), "gray" to (0xFFAEB5BE to 0xFF7E8691),
    )

    fun brush(key: String): Brush {
        val (top, bottom) = stops[key] ?: stops.getValue("forest")
        return Brush.verticalGradient(listOf(Color(top), Color(bottom)))
    }
}

@Composable internal fun GroupStickerPicture(picture: GroupPicture, size: Dp, animated: Boolean = false) {
    val photo = remember(picture.photo) {
        picture.photo?.takeIf { it.length <= 43_692 && it.startsWith("/9j/") }?.let {
            try {
                val bytes = Base64.decode(it, Base64.NO_WRAP)
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
            } catch (_: IllegalArgumentException) { null }
        }
    }
    Box(Modifier.size(size).clip(RoundedCornerShape(size * .25f)).background(GroupPictureColors.brush(picture.background)).clearAndSetSemantics { },
        contentAlignment = Alignment.Center) {
        val scene = CircleScene.of(picture)
        if (photo != null) Image(photo, contentDescription = null, modifier = Modifier.fillMaxSize())
        else if (scene != null) CircleSceneTile(scene, size)
        else {
            LaunchedEffect(Unit) { StickerStore.loadCatalog() }
            val catalog by StickerStore.catalog.collectAsState()
            val emoji = remember(picture.sticker, catalog) { StickerStore.emoji(picture.sticker).orEmpty() }
            StickerView(picture.sticker, emoji, size * .7f, still = !animated)
        }
    }
}

@Composable internal fun BoxScope.PictureEditBadge(size: Dp = 26.dp, outside: Dp = 6.dp, top: Boolean = false) {
    val colors = LocalImpoColors.current
    Box(Modifier.align(if (top) Alignment.TopEnd else Alignment.BottomEnd).offset(outside, if (top) -outside else outside).size(size).clip(CircleShape).background(colors.raisedPaper)
        .border(1.dp, colors.border, CircleShape).clearAndSetSemantics { }, contentAlignment = Alignment.Center) {
        Icon(ImpoIcons.Pencil, null, Modifier.size(size / 2), tint = colors.iconStrong)
    }
}

@Composable internal fun GroupPicturePicker(vm: AppViewModel, state: AppState, groupId: String, close: () -> Unit) {
    val current = (state.groupPicture(groupId) as? SwitchPicture.Sticker)?.picture
    GroupPictureSheet(state.account?.dataKey, current, allowsFaces = true, choose = { next ->
        if (next != current) vm.setGroupPicture(groupId, next)
    }, close = close)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun GroupPictureSheet(account: String?, current: GroupPicture?, allowsFaces: Boolean, choose: (GroupPicture?) -> Unit, close: () -> Unit) {
    if (!LocalTabVisible.current) return
    val fallback = GroupPicture(GroupPicture.DEFAULT_STICKER, GroupPicture.BACKGROUNDS.first())
    var choice by remember(account, current) { mutableStateOf(current ?: fallback) }
    var crop by remember(account) { mutableStateOf<Uri?>(null) }
    var preparing by remember(account) { mutableStateOf(false) }
    var failed by remember(account) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val resolver = LocalContext.current.contentResolver
    val select: (Uri?) -> Unit = { uri ->
        if (uri != null) {
            failed = false
            crop = uri
        }
    }
    val photos = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia(), select)
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument(), select)
    val colors = LocalImpoColors.current
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Paper, contentColor = Ink) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 24.dp).testTag("group.picture"),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Box(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 8.dp)) {
                Text(stringResource(R.string.group_picture_title), Modifier.align(Alignment.Center).semantics { heading() },
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold), color = Ink)
                TextButton({
                    choose(choice)
                    close()
                }, Modifier.align(Alignment.CenterEnd).heightIn(min = 44.dp).testTag("group.picture.done"), enabled = !preparing) {
                    Text(stringResource(R.string.common_done), color = colors.forest, fontWeight = FontWeight.SemiBold)
                }
            }
            key(choice) { GroupStickerPicture(choice, 120.dp, animated = true) }
            Row(horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                TextButton({
                    try { photos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
                    catch (_: ActivityNotFoundException) { failed = true }
                }, Modifier.testTag("group.picture.photos"), enabled = !preparing) {
                    Text(stringResource(R.string.account_photo_choose), color = colors.forest)
                }
                TextButton({
                    try { files.launch(arrayOf("image/*")) }
                    catch (_: ActivityNotFoundException) { failed = true }
                }, Modifier.testTag("group.picture.files"), enabled = !preparing) {
                    Text(stringResource(R.string.group_picture_files), color = colors.forest)
                }
            }
            if (preparing) ImpoLoadingIndicator(Modifier.size(24.dp), stringResource(R.string.account_photo_preparing))
            if (failed) Text(stringResource(R.string.group_picture_invalid), color = MaterialTheme.colorScheme.error)
            if (choice.photo == null) Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                GroupPicture.BACKGROUNDS.forEach { key ->
                    val selected = choice.background == key
                    Box(Modifier.size(38.dp).clip(CircleShape).then(if (selected) Modifier.border(1.5.dp, colors.forest, CircleShape) else Modifier)
                        .selectable(selected, enabled = !preparing, role = Role.RadioButton) { choice = choice.copy(background = key) }.semantics { contentDescription = key }
                        .testTag("group.picture.color.$key"), contentAlignment = Alignment.Center) {
                        Box(Modifier.size(32.dp).clip(CircleShape).background(GroupPictureColors.brush(key))
                            .then(if (selected) Modifier.border(3.dp, colors.raisedPaper, CircleShape) else Modifier))
                    }
                }
            }
            StickerPanel(account, "group.picture.stickers", onSend = { chosen ->
                if (!preparing) {
                    choice = GroupPicture(chosen.id, choice.background)
                    failed = false
                }
                !preparing
            }, choosing = true)
            if (allowsFaces) TextButton({
                choose(null)
                close()
            }, Modifier.heightIn(min = 44.dp).testTag("group.picture.faces"), enabled = !preparing) {
                Text(stringResource(R.string.group_picture_faces), color = Ink)
            }
        }
    }
    crop?.let { uri ->
        PhotoCropDialog(uri, groupPicture = true, cancel = { crop = null }, failed = {
            crop = null
            failed = true
        }) { size, square ->
            crop = null
            preparing = true
            scope.launch {
                val photo = try {
                    withContext(Dispatchers.IO) {
                        val bytes = PhotoCropImage.jpeg(resolver, uri, size, square, groupPicture = true)
                        check(bytes.size in 1..32_768)
                        Base64.encodeToString(bytes, Base64.NO_WRAP)
                    }
                } catch (cancelled: CancellationException) { throw cancelled }
                  catch (_: Exception) { null }
                  catch (_: OutOfMemoryError) { null }
                if (photo != null) choice = fallback.copy(photo = photo)
                failed = photo == null
                preparing = false
            }
        }
    }
}
