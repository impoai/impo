@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package ai.impo.ui

import ai.impo.R
import ai.impo.appString
import ai.impo.client.DeliveredFile
import ai.impo.client.DriveListQuery
import ai.impo.client.VideoSendRules
import ai.impo.client.VideoStreamLink
import ai.impo.client.isVideo
import ai.impo.data.AppViewModel
import ai.impo.data.FileStillRules
import ai.impo.data.UnreadableStill
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.provider.MediaStore
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

internal fun isDeliveredMedia(file: DeliveredFile): Boolean = file.isVideo || isDeliveredImage(file)

internal class VideoSource(private val kept: suspend (DeliveredFile) -> File?, private val stream: suspend (DeliveredFile) -> VideoStreamLink,
    val keptStill: suspend (DeliveredFile) -> File?, val still: suspend (DeliveredFile, suspend (DeliveredFile) -> File) -> File) {
    private val links = mutableMapOf<String, VideoStreamLink>()
    val unreadable = mutableSetOf<String>()

    suspend fun local(file: DeliveredFile): Uri? = kept(file)?.let(Uri::fromFile)

    suspend fun link(file: DeliveredFile, fresh: Boolean = false): Uri {
        val known = links[file.fileId]?.takeIf { !fresh && it.isFresh() }
        val link = known ?: stream(file).also { links[file.fileId] = it }
        return Uri.parse(link.url)
    }

    companion object {
        fun of(vm: AppViewModel) = VideoSource(vm::keptVideo, vm::videoStream, vm::keptStill, vm::fileStill)
    }
}

internal val LocalVideoSource = staticCompositionLocalOf<VideoSource?> { null }

@Composable internal fun BoxScope.VideoMark(durationMs: Long?, compact: Boolean = false) {
    if (compact && durationMs != null) {
        Row(Modifier.align(Alignment.BottomEnd).padding(3.dp).background(Color.Black.copy(alpha = .55f), CircleShape)
            .padding(horizontal = 5.dp, vertical = 1.dp).testTag("video.duration"),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            Icon(ImpoIcons.Play, null, Modifier.size(9.dp), tint = Color.White)
            Text(VideoSendRules.durationLabel(durationMs), color = Color.White, style = MaterialTheme.typography.labelSmall)
        }
        return
    }
    Box(Modifier.align(Alignment.Center).size(if (compact) 20.dp else 36.dp).background(Color.Black.copy(alpha = .45f), CircleShape),
        contentAlignment = Alignment.Center) {
        Icon(ImpoIcons.Play, null, Modifier.size(if (compact) 10.dp else 16.dp), tint = Color.White)
    }
    if (durationMs != null && !compact) Text(VideoSendRules.durationLabel(durationMs),
        Modifier.align(Alignment.BottomEnd).padding(6.dp).background(Color.Black.copy(alpha = .45f), RoundedCornerShape(6.dp))
            .padding(horizontal = 5.dp, vertical = 1.dp).testTag("video.duration"),
        color = Color.White, style = MaterialTheme.typography.labelSmall)
}

@Composable internal fun DeliveredStill(file: DeliveredFile, download: suspend (DeliveredFile) -> File, maximumPixels: Int, modifier: Modifier = Modifier,
    scale: ContentScale = ContentScale.Crop, alignment: Alignment = Alignment.Center, keptOnly: Boolean = false, failed: () -> Unit = {},
    empty: @Composable (Boolean) -> Unit = {}) {
    val source = LocalVideoSource.current
    val latest by rememberUpdatedState(download)
    val latestFailed by rememberUpdatedState(failed)
    var bitmap by remember(file.fileId) { mutableStateOf<Bitmap?>(null) }
    var loading by remember(file.fileId) { mutableStateOf(true) }
    LaunchedEffect(file.fileId, source) {
        if (bitmap != null) return@LaunchedEffect
        loading = true
        try {
            val local = if (keptOnly) file.previewFile?.let { latest(it) } ?: source?.keptStill?.invoke(file) else source?.still?.invoke(file, latest)
            if (local != null) bitmap = withContext(Dispatchers.IO) { decodeDeliveredImage(local, maximumPixels) }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) { if (error is UnreadableStill) source?.unreadable?.add(file.fileId) }
        loading = false
        if (bitmap == null) latestFailed()
    }
    Box(modifier, contentAlignment = Alignment.Center) {
        val shown = bitmap
        if (shown != null) Image(shown.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = scale, alignment = alignment) else empty(loading)
    }
}

@Composable internal fun DeliveredVideoTile(file: DeliveredFile, download: suspend (DeliveredFile) -> File) {
    Box(Modifier.fillMaxSize().testTag("message.video")) {
        DeliveredStill(file, download, 320, Modifier.fillMaxSize().background(Sage)) { loading ->
            if (loading) ImpoLoadingIndicator(Modifier.size(24.dp)) else Icon(ImpoIcons.FileVideo, null, Modifier.size(24.dp), tint = Muted)
        }
        VideoMark(file.video?.durationMs)
    }
}

internal fun videoTileLabel(file: DeliveredFile, index: Int, count: Int): String =
    appString(R.string.video_play, index + 1, count, file.video?.let { VideoSendRules.durationLabel(it.durationMs) } ?: file.name)

@Composable internal fun VideoPage(file: DeliveredFile, active: Boolean, download: suspend (DeliveredFile) -> File, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val source = LocalVideoSource.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var player by remember(file.fileId) { mutableStateOf<ExoPlayer?>(null) }
    var streaming by remember(file.fileId) { mutableStateOf(false) }
    var failed by remember(file.fileId) { mutableStateOf(false) }
    var attempt by remember(file.fileId) { mutableIntStateOf(0) }
    var shown by remember(file.fileId) { mutableStateOf(false) }
    var firstFrame by remember(file.fileId) { mutableStateOf(false) }
    val latestActive by rememberUpdatedState(active)
    LaunchedEffect(active) { if (active) shown = true else player?.pause() }
    DisposableEffect(file.fileId) { onDispose { player?.release(); player = null } }
    DisposableEffect(lifecycle, player) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_PAUSE) player?.pause() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(file.fileId, shown, attempt) {
        if (!shown || source == null || player != null) return@LaunchedEffect
        failed = false
        val uri = try {
            val local = source.local(file)
            streaming = local == null && FileStillRules.streams(file)
            local ?: if (streaming) source.link(file, fresh = attempt > 0) else Uri.fromFile(download(file))
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { failed = true; return@LaunchedEffect }
        val made = ExoPlayer.Builder(context).build()
        made.setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
        made.setMediaItem(MediaItem.fromUri(uri))
        made.addListener(object : Player.Listener {
            override fun onRenderedFirstFrame() { if (player === made) firstFrame = true }
        })
        made.prepare()
        made.playWhenReady = latestActive
        firstFrame = false
        player = made
    }
    val scope = rememberCoroutineScope()
    val actions = rememberVideoActions(download)
    DisposableEffect(player) {
        val shownPlayer = player ?: return@DisposableEffect onDispose { }
        var refreshes = 0
        val listener = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                if (!streaming || refreshes >= 3 || source == null) { player = null; shownPlayer.release(); failed = true; return }
                refreshes++
                val position = shownPlayer.currentPosition
                scope.launch {
                    try {
                        val fresh = source.link(file, fresh = true)
                        if (player !== shownPlayer) return@launch
                        shownPlayer.setMediaItem(MediaItem.fromUri(fresh), position)
                        shownPlayer.prepare()
                        shownPlayer.play()
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { if (player === shownPlayer) { player = null; shownPlayer.release(); failed = true } }
                }
            }
        }
        shownPlayer.addListener(listener)
        onDispose { shownPlayer.removeListener(listener) }
    }
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val playing = player
        when {
            playing == null && failed -> Column(Modifier.padding(16.dp).testTag("video.failed"), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(ImpoIcons.FileVideo, null, Modifier.size(32.dp), tint = Ink)
                Text(stringResource(R.string.video_play_failed), color = Ink, style = MaterialTheme.typography.bodyLarge)
                Text(stringResource(R.string.video_check_connection), color = Muted, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
                TextButton(onClick = { failed = false; attempt++ }, modifier = Modifier.testTag("video.retry"),
                    colors = ButtonDefaults.textButtonColors(containerColor = Forest.copy(alpha = .15f), contentColor = Forest)) {
                    Text(stringResource(R.string.common_try_again))
                }
                TextButton(onClick = { actions.share(file) }, enabled = actions.busy == null, modifier = Modifier.testTag("video.failed.share"),
                    colors = ButtonDefaults.textButtonColors(contentColor = Forest)) { Text(stringResource(R.string.common_share)) }
                actions.notice?.let { Text(it, color = Muted, style = MaterialTheme.typography.bodySmall) }
            }
            else -> {
                if (playing != null) AndroidView(factory = { viewContext ->
                    PlayerView(viewContext).apply {
                        useController = true
                        setShutterBackgroundColor(android.graphics.Color.TRANSPARENT)
                        setShowNextButton(false); setShowPreviousButton(false); setShowShuffleButton(false)
                        setShowSubtitleButton(false); setShowVrButton(false)
                        setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
                        contentDescription = file.name
                    }
                }, update = { view -> view.player = playing }, onRelease = { view -> view.player = null },
                    modifier = Modifier.fillMaxSize().testTag("video.player"))
                if (!firstFrame) {
                    DeliveredStill(file, download, 1440, Modifier.fillMaxSize(), scale = ContentScale.Fit, keptOnly = true)
                    Column(Modifier.background(RaisedPaper.copy(alpha = .9f), RoundedCornerShape(12.dp)).padding(12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        ImpoLoadingIndicator(Modifier.size(28.dp), stringResource(R.string.video_loading))
                        Text(stringResource(R.string.video_loading), color = Muted, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
    }
}

internal class VideoActions(private val context: Context, private val scope: CoroutineScope, private val download: () -> (suspend (DeliveredFile) -> File)) {
    var busy by mutableStateOf<String?>(null); private set
    var notice by mutableStateOf<String?>(null); private set

    fun share(file: DeliveredFile) {
        if (busy != null) return
        busy = file.fileId; notice = null
        scope.launch {
            try { shareDelivered(context, file, download()(file)) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { notice = appString(R.string.video_download_failed) }
            finally { busy = null }
        }
    }

    fun clearNotice() { notice = null }
}

@Composable internal fun rememberVideoActions(download: suspend (DeliveredFile) -> File): VideoActions {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val latest by rememberUpdatedState(download)
    val actions = remember(context, scope) { VideoActions(context, scope) { latest } }
    LaunchedEffect(actions.notice) { if (actions.notice != null) { delay(3000); actions.clearNotice() } }
    return actions
}

internal class CaptureHighQualityVideo : ActivityResultContracts.CaptureVideo() {
    override fun createIntent(context: Context, input: Uri): Intent = super.createIntent(context, input)
        .putExtra(MediaStore.EXTRA_VIDEO_QUALITY, 1)
}

@Composable internal fun CameraChoice(dismiss: () -> Unit, photo: () -> Unit, video: () -> Unit) {
    AlertDialog(onDismissRequest = dismiss, title = { Text(stringResource(R.string.common_camera)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                CameraChoiceRow(stringResource(R.string.camera_take_photo), ImpoIcons.Camera, "composer.camera.photo") { dismiss(); photo() }
                CameraChoiceRow(stringResource(R.string.camera_record_video), ImpoIcons.FileVideo, "composer.camera.video") { dismiss(); video() }
            }
        },
        confirmButton = {}, dismissButton = { TextButton(dismiss) { Text(stringResource(R.string.common_cancel)) } })
}

@Composable private fun CameraChoiceRow(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, tag: String, choose: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button, onClick = choose)
        .testTag(tag).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(icon, null, Modifier.size(22.dp), tint = Ink)
        Text(label, color = Ink, style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable internal fun ComposerVideoTile(name: String, image: ImageBitmap?, durationMs: Long?, progress: Float?, preparing: Boolean, failed: Boolean,
    reading: Boolean = false, problem: String? = null, canRetry: Boolean = true, removeEnabled: Boolean, retry: () -> Unit, remove: () -> Unit) {
    val busy = (progress != null || reading) && !failed
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(ComposerThumbnailSide.dp).testTag("composer.video")) {
            Box(Modifier.matchParentSize().clip(RoundedCornerShape(12.dp)).background(Sage).clearAndSetSemantics {
                contentDescription = appString(R.string.video_tile, durationMs?.let(VideoSendRules::durationLabel) ?: name)
                when {
                    failed -> problem ?: appString(R.string.attachment_picker_upload_failed)
                    busy && reading -> appString(R.string.video_reading)
                    busy && preparing -> appString(R.string.video_preparing)
                    busy -> appString(R.string.attachment_picker_uploading)
                    else -> null
                }?.let { stateDescription = it }
            }, contentAlignment = Alignment.Center) {
                if (image != null) Image(image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                else Icon(ImpoIcons.FileVideo, null, Modifier.size(20.dp), tint = Muted)
                if (busy || failed) Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = .35f)))
                when {
                    failed -> Icon(ImpoIcons.CircleAlert, null, Modifier.size(20.dp), tint = Color.White)
                    busy && progress == null -> CircularProgressIndicator(modifier = Modifier.size(24.dp), color = Color.White, strokeWidth = 2.dp)
                    busy -> CircularProgressIndicator(progress = { (progress ?: 0f).coerceIn(.02f, 1f) }, modifier = Modifier.size(24.dp),
                        color = Color.White, strokeWidth = 2.dp, trackColor = Color.White.copy(alpha = .3f))
                    else -> VideoMark(durationMs, compact = true)
                }
            }
            Box(Modifier.align(Alignment.TopEnd).size(44.dp).clickable(enabled = removeEnabled, role = Role.Button, onClick = remove)
                .semantics { contentDescription = appString(R.string.attachment_picker_remove_1_s, name) }, contentAlignment = Alignment.TopEnd) {
                Box(Modifier.padding(4.dp).size(22.dp).background(Color.Black.copy(alpha = .55f), CircleShape), contentAlignment = Alignment.Center) {
                    Icon(ImpoIcons.X, null, Modifier.size(12.dp), tint = Color.White)
                }
            }
        }
        if (failed && canRetry) TextButton(onClick = retry, modifier = Modifier.semantics { contentDescription = appString(R.string.attachment_picker_retry_1_s, name) }) {
            Text(appString(R.string.common_retry))
        }
    }
}

internal suspend fun revealChatFiles(vm: AppViewModel) {
    val source = vm.driveSource() ?: return
    val kept = vm.state.value.drivePages.values.asSequence().flatMap { it.items.asSequence() }.firstOrNull { it.isChatFiles && it.parentId == null }
    val folder = kept ?: try { source.fetch(DriveListQuery()).items.firstOrNull { it.isChatFiles } } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { null }
    if (folder != null && source.current()) vm.revealInDrive(folder.id, folder = true)
}
