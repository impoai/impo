package ai.impo.ui

import ai.impo.R
import android.os.Build
import android.view.WindowManager
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.core.view.WindowCompat

internal data class HoldColors(
    val ink: Color, val quiet: Color, val veil: List<Color>, val card: Color, val cardEdge: Color, val cancelCard: Color,
    val quietFill: Color, val blue: Color, val indigo: Color, val cancel: Color,
    val fill: List<Color> = listOf(Color(0xFF3D74FF), Color(0xFF6A5AF0)),
    val cancelFill: List<Color> = listOf(Color(0xFFF0525F), Color(0xFFD93A52)),
    val onFill: Color = Color.White,
)

internal val LightHoldColors = HoldColors(ink = Color(0xFF1F2B5C), quiet = Color(0xFF46538A),
    veil = listOf(Color(0xC7EFF3FF), Color(0xF2DCE6FF), Color(0xFFC3CFFF)), card = Color(0xE6F8FAFF), cardEdge = Color(0xF2FFFFFF),
    cancelCard = Color(0xF0FFF0F1), quietFill = Color(0xB8FFFFFF), blue = Color(0xFF3D74FF), indigo = Color(0xFF6A5AF0), cancel = Color(0xFFD93A52))
internal val DarkHoldColors = HoldColors(ink = Color(0xFFEDF0FF), quiet = Color(0xFFB9C3EC),
    veil = listOf(Color(0xC710142A), Color(0xF2161D42), Color(0xFF2A3680)), card = Color(0xE61C2450), cardEdge = Color(0x4D8FA4FF),
    cancelCard = Color(0xF03A1B2E), quietFill = Color(0x338FA4FF), blue = Color(0xFF86B0FF), indigo = Color(0xFFA596FF), cancel = Color(0xFFFF9AA5))

private val holdColors: HoldColors @Composable get() = if (Paper.luminance() < .5f) DarkHoldColors else LightHoldColors

private fun Modifier.holdCard(colors: HoldColors, radius: Dp, cancelling: Boolean = false): Modifier = RoundedCornerShape(radius).let { shape ->
    background(if (cancelling) colors.cancelCard else colors.card, shape)
        .border(1.dp, if (cancelling) colors.cancel.copy(alpha = .35f) else colors.cardEdge, shape)
}

private object WindowCenter : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize) =
        IntOffset((windowSize.width - popupContentSize.width) / 2, (windowSize.height - popupContentSize.height) / 2)
}

internal fun LayoutCoordinates.onScreen(): Rect? = if (isAttached) Rect(localToScreen(Offset.Zero), size.toSize()) else null

internal data class HoldSendPlace(val left: Float, val right: Float, val bottom: Float) {
    companion object {
        const val INSET = 18f
        const val HEIGHT = 60f
        const val WIDE = 640f

        fun of(frame: Rect?, width: Float, height: Float, safeBottom: Float, spread: Boolean): HoldSendPlace {
            val rest = safeBottom + 4
            if (frame == null || frame.width <= 0 || width <= 0) return HoldSendPlace(INSET, INSET, rest)
            val gap = height - frame.bottom
            val bottom = if (gap < 0 || gap > safeBottom + 80) rest else gap
            return if (spread && width < WIDE) HoldSendPlace(INSET, INSET, bottom)
            else HoldSendPlace(frame.left.coerceAtLeast(0f), (width - frame.right).coerceAtLeast(0f), bottom)
        }
    }
}

@Composable internal fun VoiceHoldOverlay(hold: VoiceHold, prefix: String) {
    val shown by hold.view.collectAsState()
    if (shown.stage == HoldStage.TooShort || shown.stage == HoldStage.Empty) {
        Popup(WindowCenter) { HoldFeedback(prefix, shown.stage) }
    }
    if (shown.stage.covers) Dialog(onDismissRequest = hold::back,
        properties = DialogProperties(dismissOnClickOutside = false, usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val view = LocalView.current
        val colors = holdColors
        val light = colors === LightHoldColors
        DisposableEffect(view, light) {
            (view.parent as? DialogWindowProvider)?.window?.let { window ->
                window.setDimAmount(0f)
                window.setWindowAnimations(0)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                    window.attributes = window.attributes.apply { blurBehindRadius = (24 * view.resources.displayMetrics.density).toInt() }
                }
                WindowCompat.getInsetsController(window, view).apply { isAppearanceLightStatusBars = light; isAppearanceLightNavigationBars = light }
            }
            onDispose {}
        }
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(colors.veil)).testTag("$prefix.voice.hold")) {
            if (shown.stage == HoldStage.Editing) HoldEditor(hold, shown, prefix) else HoldRecorder(hold, shown, prefix)
        }
    }
}

@Composable private fun HoldFeedback(prefix: String, stage: HoldStage) {
    val colors = holdColors
    val empty = stage == HoldStage.Empty
    val message = if (empty) R.string.voice_input_controller_didnt_catch_that else R.string.voice_hold_too_short
    Column(Modifier.holdCard(colors, 24.dp).padding(24.dp)
        .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Assertive }
        .testTag(if (empty) "$prefix.voice.empty" else "$prefix.voice.tooShort"),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(ImpoIcons.Mic, null, Modifier.size(34.dp), tint = colors.indigo)
        Text(stringResource(message), style = MaterialTheme.typography.bodyMedium, color = colors.ink)
    }
}

@Composable private fun HoldRecorder(hold: VoiceHold, shown: HoldView, prefix: String) {
    val low = LocalConfiguration.current.screenHeightDp < 520
    val colors = holdColors
    val motion = motionEnabled()
    val density = LocalDensity.current
    var origin by remember { mutableStateOf(Offset.Zero) }
    var spread by remember { mutableStateOf(!motion) }
    LaunchedEffect(Unit) { spread = true }
    BoxWithConstraints(Modifier.fillMaxSize().onGloballyPositioned { origin = it.localToScreen(Offset.Zero) }) {
    val frame = shown.frame?.translate(-origin)?.let { with(density) { Rect(it.left.toDp().value, it.top.toDp().value, it.right.toDp().value, it.bottom.toDp().value) } }
    val safeBottom = with(density) { WindowInsets.navigationBars.getBottom(density).toDp().value }
    val place = HoldSendPlace.of(frame, maxWidth.value, maxHeight.value, safeBottom, spread)
    val moves = if (motion) tween<Dp>(240) else snap()
    val left by animateDpAsState(place.left.dp, moves, label = "voice hold send left")
    val right by animateDpAsState(place.right.dp, moves, label = "voice hold send right")
    Column(Modifier.fillMaxSize().statusBarsPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 28.dp), contentAlignment = Alignment.BottomCenter) { HoldBubble(shown, prefix) }
        Spacer(Modifier.height(if (low) 16.dp else 90.dp))
        if (shown.stage != HoldStage.Holding) Spacer(Modifier.height(if (low) 60.dp else 220.dp)) else {
            fun choose(zone: HoldZone) { hold.move(zone); hold.release() }
            Row(Modifier.fillMaxWidth().padding(horizontal = 28.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Bottom) {
                HoldChoice(shown.zone == HoldZone.Cancel, stringResource(if (shown.zone == HoldZone.Cancel) R.string.voice_hold_release_cancel else R.string.common_cancel),
                    stringResource(R.string.common_cancel), ImpoIcons.X, colors.cancelFill, Modifier.testTag("$prefix.voice.hold.cancel")) { choose(HoldZone.Cancel) }
                HoldChoice(shown.zone == HoldZone.Text, stringResource(R.string.voice_note_text),
                    stringResource(if (shown.zone == HoldZone.Text) R.string.voice_hold_release_edit else R.string.voice_hold_to_text),
                    ImpoIcons.CaseSensitive, colors.fill, Modifier.testTag("$prefix.voice.hold.text")) { choose(HoldZone.Text) }
            }
            SendPill(shown, Modifier.heightIn(min = if (low) 0.dp else 185.dp).testTag("$prefix.voice.hold.send"), PaddingValues.Absolute(left = left, right = right, bottom = place.bottom.dp)) { choose(HoldZone.Send) }
        }
    }
    }
}

@Composable private fun HoldBubble(shown: HoldView, prefix: String) {
    val cancelling = shown.zone == HoldZone.Cancel
    val colors = holdColors
    val glow = if (cancelling) colors.cancel else colors.indigo
    val loudness = if (shown.stage == HoldStage.Holding) VoiceWaveform.loudness(shown.levels.lastOrNull() ?: 0f) else 0f
    val swell by animateFloatAsState(if (motionEnabled()) loudness else 0f, tween(180), label = "voice hold glow")
    Column(Modifier.widthIn(max = if (cancelling) 132.dp else if (shown.showsWords) 340.dp else 232.dp).fillMaxWidth()
        .drawBehind {
            val radius = 190.dp.toPx() * (.82f + .4f * swell)
            drawCircle(Brush.radialGradient(listOf(glow.copy(alpha = .42f), glow.copy(alpha = .14f), Color.Transparent), center, radius), radius, center)
        }
        .holdCard(colors, 28.dp, cancelling).padding(22.dp).testTag("$prefix.voice.hold.bubble"),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (shown.showsWords && !cancelling && shown.heard.isNotEmpty()) HeardWords(shown.heard)
        val left = shown.secondsLeft
        if (shown.stage == HoldStage.Finishing) Working()
        else if (left != null) Text(stringResource(R.string.voice_hold_countdown, left), color = if (cancelling) colors.cancel else colors.ink, textAlign = TextAlign.Center,
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium, fontFeatureSettings = "tnum"))
        else SoundWave(shown.levels, cancelling)
    }
}

internal object VoiceWaveform {
    const val BARS = 25
    const val CANCEL_BARS = 11
    const val REST = 5f
    const val SWING = 28f

    fun loudness(level: Float): Float = (level * 1.3f).coerceIn(0f, 1f)

    fun heights(levels: List<Float>, bars: Int): List<Float> {
        val middle = (bars - 1) / 2
        return List(bars) { bar ->
            val distance = kotlin.math.abs(bar - middle)
            val across = distance / maxOf(1, middle).toFloat()
            REST + SWING * loudness(levels.getOrElse(levels.size - 1 - distance) { 0f }) * (1 - .55f * across * across)
        }
    }
}

@Composable private fun SoundWave(levels: List<Float>, cancelling: Boolean) {
    val colors = holdColors
    val heights = VoiceWaveform.heights(levels, if (cancelling) VoiceWaveform.CANCEL_BARS else VoiceWaveform.BARS)
    val brush = if (cancelling) SolidColor(colors.cancel) else Brush.horizontalGradient(listOf(colors.blue, colors.indigo))
    Canvas(Modifier.size((heights.size * 7 - 3).dp, (VoiceWaveform.REST + VoiceWaveform.SWING).dp)) {
        val bar = 4.dp.toPx()
        heights.forEachIndexed { i, tall ->
            val height = tall.dp.toPx()
            drawRoundRect(brush, Offset(i * 7.dp.toPx(), (size.height - height) / 2), Size(bar, height), CornerRadius(bar / 2))
        }
    }
}

@Composable private fun HeardWords(words: String) = Text(words,
    Modifier.fillMaxWidth().heightIn(max = 200.dp).verticalScroll(rememberScrollState(), reverseScrolling = true),
    color = holdColors.ink, style = MaterialTheme.typography.bodyLarge)

@Composable private fun Working() {
    val label = stringResource(R.string.voice_panel_finishing)
    CircularProgressIndicator(Modifier.size(24.dp).semantics { contentDescription = label }, color = holdColors.indigo, strokeWidth = 2.dp)
}

@Composable private fun HoldChoice(active: Boolean, caption: String, label: String, icon: ImageVector, fill: List<Color>, modifier: Modifier, choose: () -> Unit) {
    val colors = holdColors
    val scale by animateFloatAsState(if (active) 1.15f else 1f, if (motionEnabled()) tween(150) else snap(), label = "voice hold choice")
    Column(modifier.width(130.dp).clickable(role = Role.Button, onClick = choose).clearAndSetSemantics { contentDescription = label }, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(caption, style = MaterialTheme.typography.bodySmall, color = if (active) colors.ink else colors.quiet, textAlign = TextAlign.Center, maxLines = 2)
        Box(Modifier.graphicsLayer { scaleX = scale; scaleY = scale }.size(72.dp).background(if (active) Brush.linearGradient(fill) else SolidColor(colors.quietFill), CircleShape),
            contentAlignment = Alignment.Center) { Icon(icon, null, Modifier.size(28.dp), tint = if (active) colors.onFill else colors.ink) }
    }
}

@Composable private fun SendPill(shown: HoldView, modifier: Modifier, place: PaddingValues, choose: () -> Unit) {
    val active = shown.zone == HoldZone.Send
    val colors = holdColors
    val label = stringResource(if (shown.inserts) R.string.voice_panel_insert else R.string.common_send)
    Column(modifier.fillMaxWidth().clickable(role = Role.Button, onClick = choose).clearAndSetSemantics { contentDescription = label }.padding(top = 14.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.Bottom)) {
        Text(stringResource(if (shown.inserts) R.string.voice_hold_release_insert else R.string.voice_hold_release_send),
            style = MaterialTheme.typography.bodySmall, color = colors.ink.copy(alpha = if (active) 1f else 0f))
        Box(Modifier.padding(place).fillMaxWidth().height(HoldSendPlace.HEIGHT.dp)
            .background(if (active) Brush.linearGradient(colors.fill) else SolidColor(colors.quietFill), CircleShape), contentAlignment = Alignment.Center) {
            Icon(ImpoIcons.AudioLines, null, Modifier.size(26.dp), tint = if (active) colors.onFill else colors.quiet)
        }
    }
}

@Composable private fun HoldEditor(hold: VoiceHold, shown: HoldView, prefix: String) {
    var field by remember(shown.settled) { mutableStateOf(TextFieldValue(shown.words, TextRange(shown.words.length))) }
    val colors = holdColors
    val inkStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.ink)
    val empty = stringResource(R.string.voice_hold_no_words)
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 28.dp).padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(28.dp, Alignment.Bottom)) {
        Column(Modifier.weight(1f, fill = false).fillMaxWidth().holdCard(colors, 24.dp).padding(20.dp),
            horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (shown.settled) BasicTextField(field, { field = it; hold.type(it.text) },
                Modifier.fillMaxWidth().semantics { if (field.text.isEmpty()) contentDescription = empty }.testTag("$prefix.voice.hold.words"),
                textStyle = inkStyle, cursorBrush = SolidColor(colors.indigo), maxLines = 8,
                decorationBox = { inner ->
                    Box {
                        if (field.text.isEmpty()) Text(empty, style = inkStyle, color = colors.quiet)
                        inner()
                    }
                })
            else {
                if (shown.heard.isNotEmpty()) HeardWords(shown.heard)
                Working()
            }
        }
        val ready = shown.settled && shown.words.isNotBlank()
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Top) {
            EditorAction(ImpoIcons.X, stringResource(R.string.common_cancel), "$prefix.voice.hold.discard", onClick = hold::discard)
            if (shown.sendsVoice) EditorAction(ImpoIcons.AudioLines, stringResource(R.string.voice_hold_send_original), "$prefix.voice.hold.original", onClick = hold::sendVoice)
            EditorAction(ImpoIcons.Check, stringResource(if (shown.inserts) R.string.voice_panel_insert else R.string.common_send), "$prefix.voice.hold.sendText",
                enabled = ready, main = true, onClick = hold::sendWords)
        }
    }
}

@Composable private fun EditorAction(icon: ImageVector, label: String, tag: String, enabled: Boolean = true, main: Boolean = false, onClick: () -> Unit) {
    val side = if (main) 78.dp else 60.dp
    val colors = holdColors
    Column(Modifier.width(96.dp).testTag(tag).clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.height(78.dp), contentAlignment = Alignment.Center) {
            Box(Modifier.size(side).background(if (main && enabled) Brush.linearGradient(colors.fill) else SolidColor(colors.quietFill), CircleShape), contentAlignment = Alignment.Center) {
                Icon(icon, null, Modifier.size(if (main) 30.dp else 24.dp), tint = if (!enabled) colors.quiet.copy(alpha = .6f) else if (main) colors.onFill else colors.ink)
            }
        }
        Text(label, style = MaterialTheme.typography.bodySmall, color = colors.quiet, textAlign = TextAlign.Center)
    }
}
