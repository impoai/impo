package ai.impo.ui

import ai.impo.R
import ai.impo.appString
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

internal enum class HeaderSpeech(val speaking: Boolean) {
    None(false), Animated(true), Static(true);

    companion object {
        fun of(phase: ReplyReader.Phase?, motion: Boolean): HeaderSpeech = when {
            phase != ReplyReader.Phase.PLAYING -> None
            motion -> Animated
            else -> Static
        }
    }
}

@Composable internal fun headerSpeech(): HeaderSpeech {
    val reading by ReplySpeech.state.collectAsStateWithLifecycle()
    return HeaderSpeech.of(reading?.phase, motionEnabled())
}

@Composable internal fun HeaderSpeechButton(speech: HeaderSpeech, tag: String, idleLabel: String? = null, idleAction: (() -> Unit)? = null,
    content: @Composable () -> Unit) {
    if (!speech.speaking && idleAction == null) return
    val colors = LocalImpoColors.current
    val stop = appString(R.string.message_actions_stop_reading)
    val label = if (speech.speaking) stop else idleLabel.orEmpty()
    val spoken = if (speech.speaking) appString(R.string.nav_shell_agent_speaking) else ""
    val tap: () -> Unit = if (speech.speaking) ({ ReplySpeech.stop() }) else ({ idleAction?.invoke() })
    Box(Modifier.size(GlassCircleSize), contentAlignment = Alignment.Center) {
        Box(Modifier.matchParentSize().impoGlass(colors, CircleShape).clip(CircleShape)
            .then(if (idleAction == null) Modifier.background(colors.forest) else Modifier)
            .clickable(onClickLabel = if (speech.speaking) stop else null, role = Role.Button, onClick = tap).testTag(tag)
            .clearAndSetSemantics { contentDescription = label; stateDescription = spoken; role = Role.Button },
            contentAlignment = Alignment.Center) { content() }
        if (speech == HeaderSpeech.Animated) SpeakingRing(Modifier.matchParentSize())
        if (speech.speaking && idleAction != null) Box(Modifier.align(Alignment.BottomEnd).size(19.dp).background(colors.forest, CircleShape)
            .border(1.5.dp, colors.paper, CircleShape).testTag("$tag.speaking"), contentAlignment = Alignment.Center) {
            Icon(ImpoIcons.Volume2, null, Modifier.size(11.dp), tint = colors.onForest)
        }
    }
}

@Composable internal fun HeaderStopReading(tag: String, speech: HeaderSpeech = headerSpeech()) {
    HeaderSpeechButton(speech, tag) { Icon(ImpoIcons.Volume2, null, Modifier.size(19.dp), tint = LocalImpoColors.current.onForest) }
}

@Composable private fun SpeakingRing(modifier: Modifier) {
    val green = LocalImpoColors.current.forest
    val pulse = rememberInfiniteTransition().animateFloat(0f, 1f,
        infiniteRepeatable(tween(550, easing = CubicBezierEasing(.42f, 0f, .58f, 1f)), RepeatMode.Reverse))
    Canvas(modifier) {
        val t = pulse.value
        val line = 1.5.dp.toPx()
        drawCircle(green.copy(alpha = .95f - .63f * t), (size.minDimension - line) / 2 * (.98f + .14f * t), style = Stroke(line))
    }
}
