package ai.impo.ui

import ai.impo.endedLabel
import ai.impo.interfaceList
import ai.impo.title
import ai.impo.text
import ai.impo.label
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import ai.impo.appString
import ai.impo.interfaceInteger
import ai.impo.R
import ai.impo.client.Gadget
import ai.impo.client.GadgetLiveState
import ai.impo.client.GadgetLiveTicket
import ai.impo.client.GadgetLiveTool
import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Live with one gadget: the person talks, the gadget reports, the live voice answers through the
 * gadget's commands or hands bigger things to the agent. The phone is the microphone and the
 * speaker; the session runs on the gateway (contracts/client-protocol.md, Gadget Live).
 */
@Composable fun GadgetLiveScreen(gadget: Gadget, ticket: suspend () -> GadgetLiveTicket, back: () -> Unit, fromChat: Boolean = false) {
    val context = LocalContext.current
    val model = remember(gadget.pairingId) { GadgetLiveModel(context, ticket, gadget.name) }
    val state by model.state.collectAsStateWithLifecycle()
    val error by model.error.collectAsStateWithLifecycle()
    val micError by model.micError.collectAsStateWithLifecycle()
    val micStopped by model.micStopped.collectAsStateWithLifecycle()
    val muted by model.muted.collectAsStateWithLifecycle()
    val reconnecting by model.reconnecting.collectAsStateWithLifecycle()
    val debugMode by (context.applicationContext as ai.impo.ImpoApplication).debug.enabled.collectAsStateWithLifecycle()
    var draft by rememberSaveable { mutableStateOf("") }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted -> model.microphone(granted) }
    LaunchedEffect(model) {
        model.start()
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) model.microphone(true)
        else permission.launch(Manifest.permission.RECORD_AUDIO)
    }
    DisposableEffect(model) { onDispose { model.stop() } }
    KeepScreenOn(!(state.phase == GadgetLiveState.Phase.ENDED))

    // Only the speaking flag is state here; it changes when a voice starts or stops. The 30 Hz level is
    // sampled inside LiveOrb and read only in its graphics layer, so it never recomposes this screen.
    var speaking by remember { mutableStateOf(false) }
    LaunchedEffect(model) {
        while (isActive) { speaking = model.isSpeaking; delay(33) }
    }
    val acting = state.runningTools("gadget")
    val working = state.runningTools("agent")
    val phase = when (state.phase) {
        GadgetLiveState.Phase.ENDED -> OrbPhase.ENDED
        GadgetLiveState.Phase.CONNECTING -> OrbPhase.CONNECTING
        else -> if (reconnecting) OrbPhase.CONNECTING else if (speaking) OrbPhase.SPEAKING else if (acting.isNotEmpty()) OrbPhase.ACTING else if (state.phase == GadgetLiveState.Phase.THINKING) OrbPhase.THINKING else OrbPhase.LISTENING
    }
    val phaseLabel = when (phase) {
        OrbPhase.ENDED -> GadgetLiveState.endedLabel(state.endedReason)
        OrbPhase.CONNECTING -> stringResource(if (reconnecting) R.string.live_reconnecting else R.string.gadget_live_connecting)
        OrbPhase.SPEAKING -> stringResource(R.string.gadget_live_speaking)
        OrbPhase.THINKING -> stringResource(R.string.gadget_live_thinking)
        OrbPhase.ACTING -> stringResource(R.string.gadget_live_using_1_s, acting.firstOrNull()?.name ?: appString(R.string.gadget_live_the_gadget))
        OrbPhase.LISTENING -> stringResource(if (muted) R.string.gadget_live_muted else if (micStopped || micError != null || state.mic == GadgetLiveState.Mic.TAKEN) R.string.live_not_listening else R.string.gadget_live_listening)
    }
    val ended = state.phase == GadgetLiveState.Phase.ENDED
    fun sendDraft() { if (model.send(draft)) draft = "" }

    Column(Modifier.fillMaxSize().testTag("gadget.live")) {
        PageHeader(stringResource(R.string.gadget_live_1_s_live, gadget.name), back = back, actions = {
            if (!ended) TextButton(onClick = model::end, modifier = Modifier.testTag("gadget.live.end")) { Text(stringResource(R.string.gadget_live_end), color = Ink, style = MaterialTheme.typography.labelLarge) }
        })
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                LiveOrb(phase, { if (model.isSpeaking) model.voiceLevel else model.micLevel }, Modifier.padding(top = 16.dp))
                Text(phaseLabel, style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium), color = Muted, modifier = Modifier.testTag("gadget.live.phase"))
                Text(state.said.ifEmpty { state.heard }, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                val readings = state.readings.keys.sorted().map { "$it ${GadgetLiveState.describe(state.readings[it]!!)}" }
                LiveLane(stringResource(R.string.gadget_live_gadget), Apricot, Modifier.weight(1f)) {
                    Text(if (readings.isEmpty()) state.name.ifEmpty { gadget.name } else readings.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                    if (acting.isNotEmpty()) Text(stringResource(R.string.gadget_live_running_1_s, interfaceList(acting.map { it.name })), style = MaterialTheme.typography.bodySmall, color = Muted)
                }
                LiveLane(stringResource(R.string.common_agent), Forest, Modifier.weight(1f)) {
                    Text(working.lastOrNull()?.let { stringResource(R.string.gadget_live_working_1_s, it.task ?: "") } ?: stringResource(R.string.gadget_live_idle), style = MaterialTheme.typography.bodySmall)
                    working.lastOrNull()?.text?.takeIf { it.isNotEmpty() }?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Muted, maxLines = 3) }
                }
            }
            if (!ended) Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(draft, { draft = it }, Modifier.weight(1f).testTag("gadget.live.text"), enabled = state.phase != GadgetLiveState.Phase.CONNECTING,
                    singleLine = true, placeholder = { Text(stringResource(R.string.gadget_live_type_to_the_gadget), color = Muted) }, shape = RoundedCornerShape(14.dp),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send), keyboardActions = KeyboardActions(onSend = { sendDraft() }),
                    colors = OutlinedTextFieldDefaults.colors(focusedContainerColor = RaisedPaper, unfocusedContainerColor = RaisedPaper, disabledContainerColor = RaisedPaper,
                        unfocusedBorderColor = Border, focusedBorderColor = Forest))
                Surface(onClick = { model.setMuted(!muted) }, shape = CircleShape, color = if (muted) AccentMuted else RaisedPaper,
                    border = androidx.compose.foundation.BorderStroke(1.dp, Border),
                    modifier = Modifier.size(48.dp).testTag("gadget.live.mute").semantics { contentDescription = if (muted) appString(R.string.gadget_live_unmute) else appString(R.string.gadget_live_mute) }) {
                    Box(contentAlignment = Alignment.Center) { Icon(if (muted) ImpoIcons.MicOff else ImpoIcons.Mic, null, Modifier.size(20.dp), tint = Ink) }
                }
            }
            val over = draft.trim().length - GadgetLiveModel.TEXT_LIMIT
            if (!ended && over > 0) Text(pluralStringResource(R.plurals.composer_over_limit, over, interfaceInteger(over)), style = MaterialTheme.typography.bodySmall, color = Muted,
                modifier = Modifier.testTag("gadget.live.overLimit"))
            if (!ended) LiveMicrophoneNotice(micStopped, state.mic == GadgetLiveState.Mic.TAKEN, micError, model::restartMicrophone)
            error?.let { Box(Modifier.testTag("gadget.live.error")) { StatusLine(it, attention = true) } }
            if (ended) PrimaryCapsule(stringResource(if (fromChat) R.string.call_back_to_chat else R.string.gadget_live_back_to_gadget), back, Modifier.testTag("gadget.live.back"))
            if (state.transcript.isNotEmpty()) Column(Modifier.testTag("gadget.live.transcript"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                state.transcript.asReversed().forEach { entry ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
                        Text(speaker(entry.who).uppercase(), style = MaterialTheme.typography.labelSmall, color = speakerTint(entry.who), modifier = Modifier.width(64.dp).padding(top = 3.dp))
                        Text(entry.text, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    }
                }
            }
            if (state.tools.isNotEmpty()) Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Eyebrow(stringResource(R.string.gadget_live_actions))
                state.tools.asReversed().take(8).forEach { tool ->
                    Text(actionLabel(tool, debugMode), style = MaterialTheme.typography.labelMedium, color = if (tool.state == "failed") MaterialTheme.colorScheme.error else Muted)
                }
            }
            if (debugMode) state.latencyMs?.let { Text(stringResource(R.string.gadget_live_voice_latency_after_you_stop, it), style = MaterialTheme.typography.labelMedium, color = Muted) }
        }
    }
}

internal enum class OrbPhase { CONNECTING, LISTENING, THINKING, SPEAKING, ACTING, ENDED }

/** The Live orb: forest while listening, turning while thinking, bright while speaking, an amber ring while the gadget works, grey when there is nothing. */
@Composable internal fun LiveOrb(phase: OrbPhase, level: () -> Float, modifier: Modifier = Modifier) {
    val colors = LocalImpoColors.current
    val turn by rememberInfiniteTransition(label = "live-orb").animateFloat(0f, 360f, infiniteRepeatable(tween(1400, easing = LinearEasing), RepeatMode.Restart), label = "turn")
    // [level] is sampled at 30 Hz and eased over 80 ms; the scale is read only in the graphics layer, so it redraws without recomposition.
    val scale = remember { Animatable(1f) }
    val latestLevel by rememberUpdatedState(level)
    LaunchedEffect(scale) {
        while (isActive) {
            val target = 1f + minOf(.25f, latestLevel() * .6f)
            launch { scale.animateTo(target, tween(80, easing = LinearEasing)) }
            delay(33)
        }
    }
    val quiet = phase == OrbPhase.ENDED || phase == OrbPhase.CONNECTING
    val forest = colors.forest
    val accent = colors.accentMuted
    val ring = colors.apricot
    Box(modifier.size(236.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(236.dp).graphicsLayer { scaleX = scale.value; scaleY = scale.value }.alpha(if (quiet) .45f else 1f)) {
            val center = Offset(size.width / 2, size.height / 2)
            val radius = 84.dp.toPx()
            if (phase == OrbPhase.ACTING) rotate(turn, center) {
                drawCircle(ring, radius + 10.dp.toPx(), center, style = Stroke(4.dp.toPx(), cap = StrokeCap.Round, pathEffect = PathEffect.dashPathEffect(floatArrayOf(40.dp.toPx(), 24.dp.toPx()))))
            }
            val body = if (quiet) Color(0xFF8A8F8C) else forest
            val light = if (quiet) Color(0xFFC9CCCA) else accent
            // A soft glow under the orb, fading to nothing inside the canvas so nothing is clipped.
            val glowCenter = center.copy(y = center.y + 10.dp.toPx())
            val glowRadius = radius + 30.dp.toPx()
            drawCircle(Brush.radialGradient(listOf(body.copy(alpha = if (phase == OrbPhase.SPEAKING) .5f else .3f), body.copy(alpha = 0f)), glowCenter, glowRadius), glowRadius, glowCenter)
            val brush = if (phase == OrbPhase.SPEAKING)
                Brush.radialGradient(listOf(Color.White, accent, forest), Offset(center.x - radius * .2f, center.y - radius * .3f), radius * 1.3f)
            else Brush.radialGradient(listOf(light, body, body.copy(alpha = .85f)), Offset(center.x - radius * .3f, center.y - radius * .4f), radius * 1.4f)
            drawCircle(brush, radius, center)
            if (phase == OrbPhase.THINKING) rotate(turn, center) {
                drawCircle(Brush.sweepGradient(listOf(forest, colors.iconStrong, accent, forest), center), radius, center)
            }
        }
    }
}

@Composable internal fun LiveLane(title: String, tint: Color, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Column(modifier.heightIn(min = 62.dp).clip(RoundedCornerShape(16.dp)).background(LocalImpoColors.current.card).border(1.dp, Border, RoundedCornerShape(16.dp)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title.uppercase(), style = MaterialTheme.typography.labelSmall, color = tint)
        content()
    }
}

internal fun actionLabel(tool: GadgetLiveTool, debugMode: Boolean): String {
    val mark = when (tool.state) { "running" -> "⏳"; "done" -> "✓"; else -> "✕" }
    val what = if (tool.lane == "agent") appString(R.string.common_agent) else tool.name
    val args = if (tool.lane == "gadget") tool.args?.let { " ${GadgetLiveState.describe(it)}" } ?: "" else ""
    val time = tool.ms?.takeIf { debugMode }?.let { if (it < 1000) appString(R.string.gadget_live_1_s_ms, it) else appString(R.string.gadget_live_1_s_s, "%.1f".format(it / 1000.0)) } ?: ""
    return "$mark $what$args$time"
}

private fun speaker(who: String) = when (who) { "you" -> appString(R.string.common_you); "live" -> appString(R.string.gadget_live_live); "gadget" -> appString(R.string.gadget_live_gadget); "agent" -> appString(R.string.common_agent); else -> who }

@Composable private fun speakerTint(who: String): Color = when (who) { "gadget" -> Apricot; "agent" -> Forest; else -> Muted }
