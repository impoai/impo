package ai.impo.ui

import androidx.compose.ui.res.stringResource
import android.animation.ValueAnimator
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.animation.core.*
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import ai.impo.R

@Composable fun ImpoBrandMark(modifier: Modifier = Modifier, lift: Float = 0f) {
    Box(modifier, contentAlignment = Alignment.Center) {
        Image(painterResource(R.drawable.impo_mark_body), null,
            modifier = Modifier.fillMaxSize().graphicsLayer { translationY = size.height * .02f * lift })
        Image(painterResource(R.drawable.impo_mark_dot), null,
            modifier = Modifier.fillMaxSize().graphicsLayer { translationY = -size.height * .07f * lift })
    }
}

@Composable internal fun motionEnabled(): Boolean {
    val resolver = LocalContext.current.contentResolver
    var enabled by remember { mutableStateOf(ValueAnimator.areAnimatorsEnabled()) }
    DisposableEffect(resolver) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) { enabled = ValueAnimator.areAnimatorsEnabled() }
        }
        resolver.registerContentObserver(Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE), false, observer)
        onDispose { resolver.unregisterContentObserver(observer) }
    }
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    return enabled && lifecycle.isAtLeast(Lifecycle.State.STARTED)
}

@Composable fun ImpoLoadingIndicator(modifier: Modifier = Modifier.size(32.dp), label: String = stringResource(R.string.impo_loading_loading)) {
    val lift = if (motionEnabled()) {
        val transition = rememberInfiniteTransition(label = stringResource(R.string.impo_loading_impo_loading))
        val value by transition.animateFloat(0f, 1f,
            infiniteRepeatable(tween(900, easing = CubicBezierEasing(.45f, 0f, .55f, 1f)), RepeatMode.Reverse),
            label = stringResource(R.string.impo_loading_logo_lift))
        value
    } else 0f
    ImpoBrandMark(modifier.semantics {
        contentDescription = label
        progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate
    }, lift)
}

@Composable fun ImpoLoading(label: String = stringResource(R.string.common_loading), size: Dp = 40.dp) {
    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        ImpoLoadingIndicator(Modifier.size(size), label)
        Text(label, color = Muted, modifier = Modifier.clearAndSetSemantics {})
    }
}
