package ai.impo.ui

import ai.impo.R
import ai.impo.nativebridge.EchoRecordingState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Preserve the feature artwork's original colors in either appearance. */
@Composable fun RewindMark(size: Dp = 24.dp) {
    val surface = if (LocalImpoColors.current.paper.luminance() < .5f) Color(0xFFD4DED3) else Color(0xFFE8ECE5)
    Box(Modifier.size(size).background(surface, CircleShape), contentAlignment = Alignment.Center) {
        Image(painterResource(R.drawable.rewind_mark), contentDescription = null, modifier = Modifier.size(size * .78f))
    }
}

@Composable internal fun RewindSignal(recording: EchoRecordingState, modifier: Modifier = Modifier, diameter: Dp = 22.dp) {
    if (!recording.isActive) return
    val label = stringResource(GroupListRewind.title(recording))
    val frame = modifier.size(diameter).semantics { stateDescription = label }
    if (!recording.isCapturing) {
        Box(frame.background(Paper, CircleShape), contentAlignment = Alignment.Center) {
            Icon(if (recording.isPaused) ImpoIcons.Pause else ImpoIcons.MicOff, null,
                Modifier.size(diameter * .78f), tint = Ink)
        }
        return
    }
    val breath = if (motionEnabled()) {
        rememberInfiniteTransition(label = "Rewind").animateFloat(0f, 1f,
            infiniteRepeatable(tween(1050, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "Recording")
    } else null
    val red = if (Paper.luminance() < .5f) Color(0xFFFF4D52) else Color(0xFFD5222B)
    Canvas(frame) {
        val fraction = breath?.value ?: .65f
        val radius = size.minDimension / 2
        drawCircle(red.copy(alpha = .22f + fraction * .38f), radius * (.76f + fraction * .24f))
        drawCircle(Color.White, radius * (.64f + fraction * .1f))
        drawCircle(red, radius * (.51f + fraction * .1f))
    }
}

@Composable internal fun RewindControlMark(recording: EchoRecordingState, size: Dp) {
    Box(Modifier.size(size), contentAlignment = Alignment.Center) {
        if (recording.isStarting || recording.isStopping) ImpoLoadingIndicator(Modifier.size(26.dp), "")
        else {
            RewindMark(size - 6.dp)
            RewindSignal(recording, Modifier.align(Alignment.TopEnd))
        }
    }
}
