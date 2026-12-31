package ai.impo.ui

import ai.impo.appString
import ai.impo.text
import ai.impo.span
import ai.impo.label
import androidx.compose.ui.res.stringResource
import ai.impo.R
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import ai.impo.client.ApiException
import ai.impo.client.FamilyDates
import ai.impo.client.RewindAudioPlaylist
import ai.impo.data.AppViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

internal enum class RewindAudioLoad { LOADING, READY, FAILED, GONE }
internal const val REWIND_AUDIO_NO_TIME = Long.MIN_VALUE
internal const val REWIND_AUDIO_STEP = 15_000L
internal val REWIND_AUDIO_SKIPPED get() = appString(R.string.rewind_audio_player_skipped_a_part_that_couldnt)
internal const val REWIND_AUDIO_NOTICE_MS = 5_000L
internal val RewindAudioSpeeds = listOf(1f, 1.5f, 2f)
internal fun rewindAudioSpeedLabel(speed: Float) = (if (speed % 1f == 0f) speed.toInt().toString() else speed.toString()) + "×"
internal fun nextRewindAudioSpeed(speed: Float) = RewindAudioSpeeds[(RewindAudioSpeeds.indexOf(speed) + 1) % RewindAudioSpeeds.size]

@Stable internal class RewindAudioPlayer(
    context: Context, private val scope: CoroutineScope, private var pending: Long?,
    private val fetch: suspend () -> RewindAudioPlaylist, private val gone: () -> Unit,
    private val now: () -> Long = System::currentTimeMillis,
) {
    var load by mutableStateOf(RewindAudioLoad.LOADING)
        private set
    var timeline by mutableStateOf(RewindAudioTimeline(emptyList()))
        private set
    var playing by mutableStateOf(false)
        private set
    var waiting by mutableStateOf(false)
        private set
    var engaged by mutableStateOf(false)
        private set
    var speed by mutableFloatStateOf(1f)
        private set
    var notice by mutableStateOf<String?>(null)
        private set
    val elapsed = mutableLongStateOf(0L)
    val time = mutableLongStateOf(REWIND_AUDIO_NO_TIME)

    private val exo: ExoPlayer = ExoPlayer.Builder(context.applicationContext)
        .setAudioAttributes(AudioAttributes.Builder().setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).setUsage(C.USAGE_MEDIA).build(), true)
        .setHandleAudioBecomingNoisy(true)
        .build()
    private var expires = Long.MAX_VALUE
    private var loading: Job? = null
    private var noticeEnd: Job? = null
    private var resume = false
    private var failedStart: Long? = null
    private var skipped = 0
    private var released = false

    private val listener = object : Player.Listener {
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) { playing = playWhenReady }
        override fun onPlaybackStateChanged(playbackState: Int) {
            waiting = playbackState == Player.STATE_BUFFERING
            if (playbackState == Player.STATE_ENDED) exo.pause()
            publish()
        }
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying) { failedStart = null; skipped = 0 }
            publish()
        }
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) { publish() }
        override fun onPlayerError(error: PlaybackException) { recover(error) }
    }

    init { exo.addListener(listener) }

    fun start() { if (timeline.parts.isEmpty() && loading == null) reload(pending, pending != null) }

    suspend fun track() {
        while (true) {
            if (!released && exo.isPlaying) {
                publish()
                if (expired() && loading?.isActive != true) reload(position(), true)
            }
            delay(200)
        }
    }

    fun toggle() { quiet(); if (exo.playWhenReady) pause() else play() }

    fun play() {
        if (released || load != RewindAudioLoad.READY) return
        engaged = true
        if (expired()) { reload(position(), true); return }
        if (exo.playbackState == Player.STATE_ENDED) exo.seekTo(0, 0L)
        if (exo.playbackState == Player.STATE_IDLE) exo.prepare()
        exo.play()
    }

    fun pause() { if (!released) exo.pause() }

    fun seek(point: RewindAudioPoint, play: Boolean = false) {
        if (released || load != RewindAudioLoad.READY) return
        quiet()
        engaged = true
        if (expired()) { reload(timeline.time(point), play || exo.playWhenReady); return }
        exo.seekTo(point.index, point.offset)
        if (exo.playbackState == Player.STATE_IDLE) exo.prepare()
        if (play) exo.play()
        publish()
    }

    fun seek(span: RewindParagraphSpan) { timeline.seekPoint(span)?.let { seek(it, play = true) } }

    fun seekElapsed(value: Long) { timeline.atElapsed(value)?.let { seek(it) } }

    fun skip(amount: Long) = seekElapsed(elapsed.longValue + amount)

    fun cycleSpeed() {
        quiet()
        speed = nextRewindAudioSpeed(speed)
        if (!released) exo.setPlaybackSpeed(speed)
    }

    fun retry() {
        quiet()
        failedStart = null; skipped = 0
        reload(position() ?: pending, resume)
    }

    fun release() {
        if (released) return
        released = true
        loading?.cancel()
        noticeEnd?.cancel()
        exo.removeListener(listener)
        exo.release()
    }

    private fun position(): Long? = time.longValue.takeIf { it != REWIND_AUDIO_NO_TIME }

    private fun expired() = now() >= expires - 60_000L

    private fun quiet() {
        noticeEnd?.cancel()
        notice = null
    }

    private fun tell(text: String) {
        noticeEnd?.cancel()
        notice = text
        noticeEnd = scope.launch { delay(REWIND_AUDIO_NOTICE_MS); notice = null }
    }

    private fun publish() {
        val parts = timeline.parts
        if (released || parts.isEmpty()) return
        val point = RewindAudioPoint(exo.currentMediaItemIndex.coerceIn(0, parts.lastIndex), exo.currentPosition.coerceAtLeast(0L))
        elapsed.longValue = timeline.elapsed(point)
        time.longValue = timeline.time(point) ?: REWIND_AUDIO_NO_TIME
    }

    private fun reload(at: Long?, play: Boolean) {
        if (released) return
        loading?.cancel()
        resume = play
        if (load != RewindAudioLoad.READY) load = RewindAudioLoad.LOADING
        loading = scope.launch {
            try {
                val playlist = fetch()
                if (released) return@launch
                val next = RewindAudioTimeline.of(playlist.segments)
                if (next.parts.isEmpty()) { unavailable(); return@launch }
                val point = at?.let(next::atTime)
                expires = FamilyDates.parse(playlist.expiresAt)?.toEpochMilli() ?: Long.MAX_VALUE
                timeline = next
                pending = null
                exo.setMediaItems(next.parts.map { MediaItem.fromUri(it.url) }, point?.index ?: 0, point?.offset ?: 0L)
                exo.prepare()
                exo.playWhenReady = play && point != null
                if (point != null) engaged = true
                load = RewindAudioLoad.READY
                publish()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (released) return@launch
                if (error is ApiException && error.statusCode == 404) unavailable() else stall(play)
            }
        }
    }

    private fun unavailable() {
        exo.stop()
        exo.clearMediaItems()
        load = RewindAudioLoad.GONE
        gone()
    }

    private fun stall(play: Boolean) {
        quiet()
        resume = play
        exo.pause()
        load = RewindAudioLoad.FAILED
    }

    private fun recover(error: PlaybackException) {
        if (released) return
        val parts = timeline.parts
        val index = exo.currentMediaItemIndex
        val part = parts.getOrNull(index)
        val offline = error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED || error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
        if (part == null || offline) { stall(exo.playWhenReady); return }
        if (failedStart != part.start) {
            failedStart = part.start
            if (error.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS || expired()) reload(position(), exo.playWhenReady) else exo.prepare()
            return
        }
        failedStart = null
        skipped++
        if (skipped > 2) { stall(exo.playWhenReady); return }
        tell(REWIND_AUDIO_SKIPPED)
        if (index + 1 < parts.size) { exo.seekTo(index + 1, 0L); exo.prepare() } else exo.pause()
    }
}

@Composable internal fun rememberRewindAudioPlayer(vm: AppViewModel, id: String, owner: Any?, cue: Long?): RewindAudioPlayer {
    return rememberRewindPlayer(id, owner, cue, { vm.echoSessionAudio(id) }) { vm.openEchoSession(id) }
}

@Composable internal fun rememberRewindPlayer(id: String, owner: Any?, cue: Long?,
    fetch: suspend () -> RewindAudioPlaylist, gone: () -> Unit): RewindAudioPlayer {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val player = remember(id, owner) { RewindAudioPlayer(context, scope, cue, fetch, gone) }
    DisposableEffect(player) { onDispose { player.release() } }
    LaunchedEffect(player) { player.start(); player.track() }
    val owning = LocalLifecycleOwner.current
    DisposableEffect(player, owning) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) player.pause() }
        owning.lifecycle.addObserver(observer)
        onDispose { owning.lifecycle.removeObserver(observer) }
    }
    return player
}

@Composable internal fun RewindAudioBar(player: RewindAudioPlayer, zone: ZoneId, following: Boolean, follow: () -> Unit, modifier: Modifier = Modifier) {
    val load = player.load
    if (load == RewindAudioLoad.GONE) return
    Column(modifier.fillMaxWidth().frostedBackground(24.dp).padding(horizontal = 14.dp).padding(top = 2.dp, bottom = 6.dp).testTag("echo.audio")) {
        when (load) {
            RewindAudioLoad.LOADING -> Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                CircularProgressIndicator(Modifier.size(16.dp), color = Forest, strokeWidth = 2.dp)
                Text(stringResource(R.string.rewind_audio_player_loading_audio), style = MaterialTheme.typography.bodyMedium, color = Muted)
            }
            RewindAudioLoad.FAILED -> Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.rewind_audio_player_couldnt_load_the_audio), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = Ink)
                TextButton(onClick = player::retry, modifier = Modifier.heightIn(min = 48.dp).testTag("echo.audio.retry")) { Text(stringResource(R.string.common_retry), color = Forest, style = MaterialTheme.typography.labelLarge) }
            }
            else -> {
                player.notice?.let { notice ->
                    Text(notice, Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, top = 8.dp).testTag("echo.audio.notice").semantics { liveRegion = LiveRegionMode.Polite },
                        style = MaterialTheme.typography.labelMedium, color = Muted)
                }
                RewindAudioScrubber(player)
                Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
                    RewindAudioClock(player, zone, Modifier.weight(1f).padding(start = 8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        IconButton(onClick = { player.skip(-REWIND_AUDIO_STEP) }, modifier = Modifier.size(48.dp).testTag("echo.audio.back")) {
                            Icon(ImpoIcons.Rewind, stringResource(R.string.rewind_audio_player_back_15_seconds), Modifier.size(22.dp), tint = LocalImpoColors.current.iconStrong)
                        }
                        RewindAudioPlayButton(player)
                        IconButton(onClick = { player.skip(REWIND_AUDIO_STEP) }, modifier = Modifier.size(48.dp).testTag("echo.audio.forward")) {
                            Icon(ImpoIcons.FastForward, stringResource(R.string.rewind_audio_player_forward_15_seconds), Modifier.size(22.dp), tint = LocalImpoColors.current.iconStrong)
                        }
                    }
                    Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.End) {
                        if (!following && player.engaged) IconButton(onClick = follow, modifier = Modifier.size(48.dp).testTag("echo.audio.follow")) {
                            Icon(ImpoIcons.LocateFixed, stringResource(R.string.rewind_audio_player_follow_playback), Modifier.size(20.dp), tint = LocalImpoColors.current.iconStrong)
                        }
                        val speed = rewindAudioSpeedLabel(player.speed)
                        TextButton(onClick = player::cycleSpeed, modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = appString(R.string.rewind_audio_player_playback_speed_1_s, speed) }.testTag("echo.audio.speed")) {
                            Text(speed, color = Ink, style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            }
        }
    }
}

@Composable private fun RewindAudioPlayButton(player: RewindAudioPlayer) {
    val colors = LocalImpoColors.current
    val playing = player.playing
    Box(Modifier.size(48.dp).clip(CircleShape).background(colors.forest)
        .clickable(role = Role.Button, onClickLabel = if (playing) stringResource(R.string.common_pause) else stringResource(R.string.common_play), onClick = player::toggle).testTag("echo.audio.play"), contentAlignment = Alignment.Center) {
        if (playing && player.waiting) CircularProgressIndicator(Modifier.size(20.dp), color = colors.onForest, strokeWidth = 2.dp)
        else Icon(if (playing) ImpoIcons.Pause else ImpoIcons.Play, if (playing) stringResource(R.string.common_pause) else stringResource(R.string.common_play), Modifier.size(22.dp), tint = colors.onForest)
    }
}

@Composable private fun RewindAudioScrubber(player: RewindAudioPlayer) {
    var drag by remember { mutableStateOf<Float?>(null) }
    val total = player.timeline.total.coerceAtLeast(1L).toFloat()
    Slider(value = drag ?: player.elapsed.longValue.toFloat().coerceIn(0f, total), onValueChange = { drag = it },
        onValueChangeFinished = { drag?.let { player.seekElapsed(it.toLong()) }; drag = null }, valueRange = 0f..total,
        modifier = Modifier.fillMaxWidth().semantics { contentDescription = appString(R.string.rewind_audio_player_position_in_the_audio) }.testTag("echo.audio.scrubber"),
        colors = SliderDefaults.colors(thumbColor = Forest, activeTrackColor = Forest, inactiveTrackColor = Sage))
}

@Composable private fun RewindAudioClock(player: RewindAudioPlayer, zone: ZoneId, modifier: Modifier = Modifier) {
    val format = remember(zone) { DateTimeFormatter.ofLocalizedTime(FormatStyle.MEDIUM).withZone(zone) }
    val label by remember(player, format) { derivedStateOf {
        val time = player.time.longValue
        if (time == REWIND_AUDIO_NO_TIME) "" else format.format(Instant.ofEpochMilli(time / 1000 * 1000))
    } }
    Text(label, modifier.testTag("echo.audio.time"), style = MaterialTheme.typography.labelMedium, color = Muted, maxLines = 1)
}
