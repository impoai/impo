package ai.impo.ui

import ai.impo.R
import ai.impo.client.DeliveredFile
import ai.impo.client.VoiceNote
import ai.impo.client.VoiceRecording
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import java.io.File
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

internal val LocalVoiceNotes = staticCompositionLocalOf<VoiceNotePlayer?> { null }

internal fun voiceNoteWidth(durationMs: Int): Float = 76 + 134 * ln((durationMs / 1000f).coerceIn(1f, 60f)) / ln(60f)

internal fun voiceNoteSeconds(durationMs: Int): Int = maxOf(1, (durationMs / 1000f).roundToInt())

internal suspend fun voiceNoteAudio(item: VoiceNoteItem, recorded: suspend (VoiceRecording) -> ByteArray, download: suspend (DeliveredFile) -> File): ByteArray {
    item.clip?.let { clip -> return withContext(Dispatchers.IO) { clip.bytes() } }
    item.note?.let { note -> return download(note.file).let { file -> withContext(Dispatchers.IO) { file.readBytes() } } }
    return recorded(requireNotNull(item.recording))
}

@Composable internal fun VoiceNoteStops(player: VoiceNotePlayer) {
    val visible = LocalTabVisible.current
    LaunchedEffect(player, visible) { if (!visible) player.stop() }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { player.stop() }
    DisposableEffect(player) { onDispose { player.stop() } }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable internal fun VoiceNoteBubble(item: VoiceNoteItem, state: VoiceNoteState, tag: String, openMenu: (() -> Unit)?, play: () -> Unit) {
    val leading = item.fromOthers
    val color = if (leading) Ink else OnOwnBubble
    val seconds = voiceNoteSeconds(item.durationMs)
    val label = stringResource(R.string.voice_note_label, seconds)
    val unplayed = stringResource(R.string.voice_note_unplayed)
    val unsaved = stringResource(R.string.voice_note_unsaved)
    val heard = state.heard(item)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.weight(1f, fill = false).testTag(tag).messageMenuAnchor().clip(userBubbleShape(leading)).background(if (leading) RaisedPaper else OwnBubble)
            .combinedClickable(role = Role.Button, onLongClickLabel = stringResource(R.string.chat_message_actions), onLongClick = openMenu, onClick = play)
            .clearAndSetSemantics { contentDescription = label; if (item.unsaved) stateDescription = unsaved else if (!heard) stateDescription = unplayed }
            .widthIn(min = voiceNoteWidth(item.durationMs).dp).heightIn(min = 44.dp).padding(horizontal = BubbleSideDp.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp, if (leading) Alignment.Start else Alignment.End)) {
            val length: @Composable () -> Unit = {
                Text("$seconds″", style = MaterialTheme.typography.bodyLarge.copy(fontFeatureSettings = "tnum"), color = color, maxLines = 1)
            }
            if (item.unsaved) Text(unsaved, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.bodySmall, color = color)
            if (!leading) length()
            Box(Modifier.size(18.dp), contentAlignment = Alignment.Center) {
                if (state.loading == item.key) CircularProgressIndicator(Modifier.size(14.dp), color = color, strokeWidth = 1.5.dp)
                else VoiceNoteWave(state.playing == item.key, color, mirrored = !leading)
            }
            if (leading) length()
        }
        if (!heard) Box(Modifier.size(8.dp).background(LocalImpoColors.current.unreadRed, CircleShape))
    }
}

@Composable internal fun VoiceNoteWords(item: VoiceNoteItem, text: String, state: VoiceNoteState, tag: String) {
    if (state.failed == item.key) Text(stringResource(R.string.voice_note_failed), style = MaterialTheme.typography.bodySmall, color = Muted)
    if (item.key in state.texts) Text(VoiceNote.words(text).ifEmpty { stringResource(R.string.voice_hold_no_words) },
        Modifier.testTag("$tag.text").background(Sage, RoundedCornerShape(12.dp)).padding(horizontal = 12.dp, vertical = 8.dp),
        style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp, lineHeight = 21.sp), color = Ink)
}

@Composable private fun VoiceNoteWave(active: Boolean, color: Color, mirrored: Boolean) {
    var step by remember { mutableIntStateOf(WAVE_ARCS) }
    val moves = active && motionEnabled()
    LaunchedEffect(moves) {
        step = WAVE_ARCS
        while (moves) {
            delay(WAVE_STEP_MS)
            step = (step + 1) % (WAVE_ARCS + 1)
        }
    }
    Canvas(Modifier.size(18.dp).graphicsLayer { scaleX = if (mirrored) -1f else 1f }) {
        val center = Offset(2.dp.toPx(), size.height / 2)
        drawCircle(color, 1.5.dp.toPx(), center)
        for (arc in 1..step) {
            val radius = arc * 6.dp.toPx()
            drawArc(color, -42f, 84f, useCenter = false, topLeft = center - Offset(radius, radius), size = Size(radius * 2, radius * 2),
                style = Stroke(2.dp.toPx(), cap = StrokeCap.Round))
        }
    }
}

private const val WAVE_ARCS = 2
private const val WAVE_STEP_MS = 350L
