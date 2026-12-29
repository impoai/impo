package ai.impo.ui

import ai.impo.R
import ai.impo.appString
import ai.impo.data.AppState
import ai.impo.data.AppViewModel
import ai.impo.nativebridge.ComposerVoice
import ai.impo.nativebridge.ComposerVoiceGate
import ai.impo.nativebridge.NativeBridge
import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nomoat.voiceinput.MicrophoneCapture
import com.nomoat.voiceinput.ui.VoiceInputConfig
import com.nomoat.voiceinput.ui.rememberVoiceInputController
import kotlinx.coroutines.flow.combine

internal class HomeAsk(val hold: VoiceHold, val notice: String?, val dismissNotice: () -> Unit, val begin: (Rect?) -> Boolean)

@Composable internal fun rememberHomeAsk(vm: AppViewModel, state: AppState): HomeAsk {
    val context = LocalContext.current
    val account = state.account
    val login = account?.requestScope
    val configuration = LocalConfiguration.current
    val languages = remember(configuration) { ComposerVoice.languages(configuration.locales.toLanguageTags().split(',')) }
    val focusManager = LocalFocusManager.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    var notice by remember(login) { mutableStateOf<String?>(null) }
    val hold = remember(login) { VoiceHold(scope) { notice = it } }
    val microphone = remember(context) { MicrophoneCapture.factory(context) }
    val capture = remember(hold, microphone) { hold.tape.tap(microphone) }
    val url = remember(login) { account?.let { ComposerVoice.streamUrl(it.baseUrl) } }
    val token = remember(login) { account?.let { owner -> vm.auth.homeAskTokens(owner).let { tokens -> suspend { tokens.voiceTicket() } } } }
    val config = VoiceInputConfig(
        url = url.orEmpty(),
        languages = languages,
        target = ComposerVoice.target(account?.id.orEmpty(), "chat", ComposerVoice.conversation(null)),
        onText = { text, info -> hold.delivered(text, info.stoppedBy) },
        token = token,
        surface = "chat",
        capture = capture,
        socket = ComposerVoice.socket,
        standbyAccount = account?.let { "${it.baseUrl}|${it.id}|personal" },
    )
    val controller = key(login) { rememberVoiceInputController(config, ComposerVoice.strings) }
    val dictation = remember(controller) { ControllerDictation(controller) }
    val gate = remember(controller) {
        ComposerVoiceGate(blocked = {
            when {
                !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) -> appString(R.string.voice_composer_open_impo_to_use_voice)
                NativeBridge.recording.value.isRecording -> appString(R.string.voice_composer_rewind_is_using_the_microphone, vm.state.value.profile.agentName)
                else -> null
            }
        }, beforeCapture = { ReplySpeech.stop() })
    }
    LaunchedEffect(controller, gate) {
        combine(controller.view, hold.tape.running) { _, _ -> }.collect { if (!controller.active && !hold.tape.running.value) gate.close() }
    }
    DisposableEffect(gate) { onDispose { gate.close() } }
    DisposableEffect(hold) { onDispose { hold.leave() } }
    val recording by NativeBridge.recording.collectAsStateWithLifecycle()
    LaunchedEffect(hold, recording.isRecording) {
        if (recording.isRecording && hold.view.value.stage == HoldStage.Holding) {
            hold.interrupted()
            notice = appString(R.string.voice_composer_rewind_is_using_the_microphone, vm.state.value.profile.agentName)
        }
    }
    var permissionPending by remember(login) { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        context.noteDevicePermission(Manifest.permission.RECORD_AUDIO)
        if (permissionPending) {
            permissionPending = false
            notice = appString(if (granted) R.string.voice_composer_youre_all_set_hold_the else R.string.voice_composer_allow_microphone_access_in_android)
        }
    }
    fun begin(frame: Rect?): Boolean {
        if (url == null || hold.view.value.stage.covers) return false
        focusManager.clearFocus()
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            if (!permissionPending) {
                permissionPending = true
                permission.launch(Manifest.permission.RECORD_AUDIO)
            }
            return false
        }
        gate.open()?.let { notice = it; return false }
        notice = null
        return hold.begin(HoldTarget(dictation,
            isCurrent = { vm.state.value.let { it.account?.requestScope == login && !it.familyOnly } },
            sendText = { words -> ReplySpeech.cancelRetries(); vm.askImpo(words) },
            place = { words -> vm.askImpo(words, sends = false) }, frame = frame)).also { if (!it) gate.close() }
    }
    return HomeAsk(hold, notice, { notice = null }, ::begin)
}

@Composable internal fun HomeAskBar(ask: HomeAsk, draft: String?, type: () -> Unit, modifier: Modifier = Modifier) {
    val colors = LocalImpoColors.current
    val haptics = rememberHaptics()
    val motion = motionEnabled()
    val rootView = LocalView.current.rootView
    val shown by ask.hold.view.collectAsStateWithLifecycle()
    val holding = shown.stage == HoldStage.Holding
    val scale by animateFloatAsState(if (holding && motion) .98f else 1f, tween(120), label = "home.ask.hold")
    var place by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val begin by rememberUpdatedState { ask.begin(place?.onScreen()) }
    var coordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val prompt = stringResource(R.string.voice_composer_hold_to_ask_1_s)
    val startVoice = stringResource(R.string.voice_composer_start_voice_input)
    VoiceHoldOverlay(ask.hold, "home.ask")
    Row(modifier.onGloballyPositioned { place = it }.graphicsLayer { scaleX = scale; scaleY = scale }.impoForest(colors)
        .padding(end = 8.dp).testTag("home.ask"), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        Box(Modifier.weight(1f).heightIn(min = 60.dp).onGloballyPositioned { coordinates = it }
            .pointerInput(ask.hold) {
                fun window(position: Offset) = coordinates?.takeIf { it.isAttached }?.localToWindow(position) ?: position
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    down.consume()
                    val start = window(down.position)
                    if (ask.hold.view.value.stage.covers || !begin()) return@awaitEachGesture
                    haptics.press()
                    followHold(ask.hold, down.id, haptics) {
                        val at = window(it.position)
                        HoldRules.zone(at.x / density, at.y / density, start.y / density, rootView.width / density, rootView.height / density)
                    }
                }
            }
            .clearAndSetSemantics {
                testTag = "home.ask.voice"
                role = Role.Button
                contentDescription = prompt
                onClick(startVoice) { begin() }
            }.padding(start = 16.dp, top = 8.dp, end = 4.dp, bottom = 8.dp), contentAlignment = Alignment.Center) {
            HoldBarText(prompt, colors.onForest)
        }
        Box(Modifier.size(44.dp)) {
            Box(Modifier.fillMaxSize().clip(CircleShape).background(colors.onForest.copy(alpha = .12f), CircleShape)
                .clickable(role = Role.Button) { haptics.tap(); type() }
                .semantics { draft?.let { stateDescription = GroupMuteWords.draft + " " + it } }.testTag("home.ask.mode"), contentAlignment = Alignment.Center) {
                Icon(ImpoIcons.Keyboard, stringResource(R.string.voice_composer_use_keyboard), Modifier.size(20.dp), tint = colors.onForest)
            }
            if (draft != null) Box(Modifier.align(Alignment.TopEnd).padding(3.dp).size(9.dp).background(colors.apricot, CircleShape).testTag("home.ask.draft"))
        }
    }
}

@Composable internal fun HoldBarText(text: String, color: Color, modifier: Modifier = Modifier) {
    val density = LocalDensity.current
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        val style = MaterialTheme.typography.bodyMedium.copy(fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold)
        val measurer = rememberTextMeasurer()
        val room = with(density) { maxWidth.toPx() }
        val width = remember(text, style, density, measurer) { measurer.measure(text, style, maxLines = 1, softWrap = false).size.width.toFloat() }
        val fit = if (width <= room || width <= 0) 1f else (room / width).coerceAtLeast(.65f)
        Text(text, style = style.copy(fontSize = style.fontSize * fit), color = color, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
    }
}

@Composable internal fun HomeImpoBubble(words: String?, name: String, open: () -> Unit, modifier: Modifier = Modifier) {
    var last by remember { mutableStateOf(words) }
    if (words != null) last = words
    val origin = TransformOrigin(0f, 1f)
    AnimatedVisibility(words != null, modifier, enter = fadeIn() + scaleIn(initialScale = .96f, transformOrigin = origin),
        exit = fadeOut() + scaleOut(targetScale = .96f, transformOrigin = origin)) {
        val shown = words ?: last ?: return@AnimatedVisibility
        val colors = LocalImpoColors.current
        val haptics = rememberHaptics()
        val shape = rememberBubbleShape(18.dp, 7.dp)
        Box(Modifier.shadow(8.dp, shape, clip = false, ambientColor = colors.floatShadow, spotColor = colors.floatShadow)
            .clip(shape).background(colors.raisedPaper).border(1.dp, colors.border, shape)
            .clickable(role = Role.Button) { haptics.tap(); open() }
            .semantics { contentDescription = "$name, $shown" }.testTag("home.ask.message")
            .padding(start = 14.dp, end = 14.dp, top = 9.dp, bottom = 16.dp)) {
            Text(shown, Modifier.clearAndSetSemantics { }, style = MaterialTheme.typography.bodySmall, color = Ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable private fun rememberBubbleShape(corner: Dp, tail: Dp): GenericShape {
    val density = LocalDensity.current
    return remember(density, corner, tail) {
        val radius = with(density) { corner.toPx() }
        val drop = with(density) { tail.toPx() }
        val at = with(density) { 26.dp.toPx() }
        val half = with(density) { 8.dp.toPx() }
        GenericShape { size, _ ->
            val bottom = size.height - drop
            val card = Path().apply { addRoundRect(RoundRect(0f, 0f, size.width, bottom, CornerRadius(minOf(radius, bottom / 2)))) }
            val point = Path().apply {
                moveTo(at - half, bottom - 1)
                lineTo(at + half, bottom - 1)
                lineTo(at, size.height)
                close()
            }
            op(card, point, PathOperation.Union)
        }
    }
}
