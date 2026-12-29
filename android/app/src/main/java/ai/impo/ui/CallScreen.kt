package ai.impo.ui

import ai.impo.endedLabel
import ai.impo.appString
import ai.impo.text
import ai.impo.label
import androidx.compose.ui.res.stringResource
import ai.impo.R
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import ai.impo.client.CallRecord
import ai.impo.client.GadgetLiveState
import ai.impo.client.LiveTicket
import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

/**
 * A Call with the agent in the source conversation: the Live screen without the gadget, voice only. The phone
 * is the microphone and the speaker; the session runs on the gateway (contracts/client-protocol.md, Call).
 */
@Composable fun CallScreen(assistant: String, ticket: suspend () -> LiveTicket, back: () -> Unit, doneLabel: String = stringResource(R.string.call_back_to_chat)) {
    val context = LocalContext.current
    val model = remember { GadgetLiveModel(context, ticket, assistant, viewerNotice = appString(R.string.call_microphone_unavailable_you_will_still, assistant), describe = ::describeCallFailure) }
    val state by model.state.collectAsStateWithLifecycle()
    val error by model.error.collectAsStateWithLifecycle()
    val micError by model.micError.collectAsStateWithLifecycle()
    val micStopped by model.micStopped.collectAsStateWithLifecycle()
    val muted by model.muted.collectAsStateWithLifecycle()
    val reconnecting by model.reconnecting.collectAsStateWithLifecycle()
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
    val working = state.runningTools("agent")
    val ended = state.phase == GadgetLiveState.Phase.ENDED
    val phase = when (state.phase) {
        GadgetLiveState.Phase.ENDED -> OrbPhase.ENDED
        GadgetLiveState.Phase.CONNECTING -> OrbPhase.CONNECTING
        else -> if (reconnecting) OrbPhase.CONNECTING else if (speaking) OrbPhase.SPEAKING else if (state.phase == GadgetLiveState.Phase.THINKING) OrbPhase.THINKING else OrbPhase.LISTENING
    }
    val phaseLabel = when (phase) {
        OrbPhase.ENDED -> CallRecord.endedLabel(state.endedReason)
        OrbPhase.CONNECTING -> stringResource(if (reconnecting) R.string.live_reconnecting else R.string.call_calling)
        OrbPhase.SPEAKING -> stringResource(R.string.call_speaking)
        OrbPhase.THINKING -> stringResource(R.string.call_thinking)
        else -> stringResource(if (muted) R.string.call_muted else if (micStopped || micError != null || state.mic == GadgetLiveState.Mic.TAKEN) R.string.live_not_listening else R.string.call_listening)
    }
    val name = state.name.ifEmpty { assistant }

    Column(Modifier.fillMaxSize().testTag("call")) {
        PageHeader(name, back = back)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 22.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                LiveOrb(phase, { if (model.isSpeaking) model.voiceLevel else model.micLevel }, Modifier.padding(top = 16.dp))
                Text(phaseLabel, style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium), color = Muted, modifier = Modifier.testTag("call.phase"))
                Text(state.said.ifEmpty { state.heard }, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp))
            }
            // iOS working card: a forest eyebrow, the task, then its partial result, on a 16dp paper card.
            if (working.isNotEmpty()) Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(RaisedPaper).border(1.dp, Border, RoundedCornerShape(16.dp))
                .padding(12.dp).testTag("call.working"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.call_working_on_it), style = MaterialTheme.typography.labelSmall, color = Forest)
                Text(working.last().task ?: "", style = MaterialTheme.typography.bodySmall)
                working.last().text?.takeIf { it.isNotEmpty() }?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Muted, maxLines = 3) }
            }
            if (!ended) LiveMicrophoneNotice(micStopped, state.mic == GadgetLiveState.Mic.TAKEN, micError, model::restartMicrophone)
            error?.let { Box(Modifier.testTag("call.error")) { StatusLine(it, attention = true) } }
            if (state.transcript.isNotEmpty()) Column(Modifier.testTag("call.transcript"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                state.transcript.asReversed().forEach { entry ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        // iOS: "Result" for handed-off work; only the person's lines are muted.
                        Text((if (entry.who == "you") stringResource(R.string.common_you) else if (entry.who == "agent") stringResource(R.string.call_result) else name).uppercase(), style = MaterialTheme.typography.labelSmall,
                            color = if (entry.who == "you") Muted else Forest, modifier = Modifier.weight(.3f).alignByBaseline())
                        Text(entry.text, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f).alignByBaseline())
                    }
                }
            }
        }
        // Voice only: Mute and End, centred above the bottom edge.
        // iOS controls: Mute (sage, or ink when muted) and a red End call with the phone turned down.
        if (ended) PrimaryCapsule(doneLabel, back, Modifier.padding(horizontal = 22.dp).padding(bottom = 16.dp).testTag("call.back"))
        else Row(Modifier.fillMaxWidth().padding(bottom = 16.dp), horizontalArrangement = Arrangement.spacedBy(32.dp, Alignment.CenterHorizontally)) {
            CallControl(if (muted) stringResource(R.string.call_unmute) else stringResource(R.string.call_mute), if (muted) ImpoIcons.MicOff else ImpoIcons.Mic, if (muted) Ink else Sage, if (muted) Paper else Ink, "call.mute") { model.setMuted(!muted) }
            CallControl(stringResource(R.string.call_end_call), ImpoIcons.Phone, Color(0xFFCC382E), Color.White, "call.end", rotated = true, onClick = model::end)
        }
    }
}

@Composable internal fun LiveMicrophoneNotice(stopped: Boolean, taken: Boolean, problem: String?, restart: () -> Unit) {
    if (stopped) Row(Modifier.testTag("live.mic.stopped"), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        StatusLine(stringResource(R.string.live_microphone_stopped), attention = true)
        TextButton(onClick = restart) { Text(stringResource(R.string.common_try_again)) }
    }
    else if (taken) Box(Modifier.testTag("live.mic.taken")) { StatusLine(stringResource(R.string.live_microphone_taken), attention = true) }
    else if (problem != null) Text(problem, style = MaterialTheme.typography.bodySmall, color = Muted)
}

@Composable internal fun KeepScreenOn(on: Boolean) {
    val view = androidx.compose.ui.platform.LocalView.current
    DisposableEffect(view, on) {
        view.keepScreenOn = on
        onDispose { view.keepScreenOn = false }
    }
}

@Composable private fun CallControl(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, container: Color, content: Color, tag: String, rotated: Boolean = false, onClick: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Surface(onClick = onClick, shape = CircleShape, color = container, contentColor = content,
            modifier = Modifier.size(64.dp).testTag(tag).semantics { contentDescription = label }) {
            Box(contentAlignment = Alignment.Center) { Icon(icon, null, Modifier.size(24.dp).graphicsLayer { rotationZ = if (rotated) 135f else 0f }) }
        }
        Text(label, style = MaterialTheme.typography.labelMedium, color = Muted)
    }
}

internal fun conversationCallRoute(target: ai.impo.client.ConversationCallTarget): String =
    if (target.taskId == null) "call" else "call/${android.net.Uri.encode(target.taskId)}/${android.net.Uri.encode(target.name.ifBlank { appString(R.string.call_task) })}"

@Composable internal fun ConversationCallButton(target: ai.impo.client.ConversationCallTarget, go: (String) -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    GlassCircleButton(ImpoIcons.Phone, stringResource(R.string.call_call_1_s, target.name), {
        if (ai.impo.nativebridge.NativeBridge.recording.value.isRecording) {
            android.widget.Toast.makeText(context, appString(R.string.call_rewind_is_using_the_microphone, target.name), android.widget.Toast.LENGTH_SHORT).show()
        } else { ReplySpeech.stop(); go(conversationCallRoute(target)) }
    }, modifier.testTag("conversation.call"))
}
