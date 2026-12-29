package ai.impo.ui

import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.navigationevent.NavigationEvent
import androidx.navigationevent.NavigationEventTransitionState
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine

internal object SwipeBackBlurRules {
    const val RECOGNIZED = .5f
    const val LEAD = .03f

    fun strength(progress: Float, furthest: Float): Float =
        if (progress < LEAD && furthest >= LEAD) RECOGNIZED * (progress / LEAD).coerceAtLeast(0f)
        else (RECOGNIZED + (progress - LEAD).coerceAtLeast(0f)).coerceAtMost(1f)
}

internal class SwipeBackBlur {
    val strength = Animatable(0f)
    var fromRight by mutableStateOf(false)
}

@Composable internal fun rememberSwipeBackBlur(list: Lifecycle?): SwipeBackBlur {
    val blur = remember { SwipeBackBlur() }
    val events = LocalNavigationEventDispatcherOwner.current?.navigationEventDispatcher
    val follows = motionEnabled()
    LaunchedEffect(events, list, follows) {
        blur.strength.snapTo(0f)
        if (events == null || list == null || !follows) return@LaunchedEffect
        var furthest = 0f
        combine(list.currentStateFlow, events.transitionState) { shown, state ->
            (state as? NavigationEventTransitionState.InProgress)?.takeIf {
                shown.isAtLeast(Lifecycle.State.STARTED) && it.direction == NavigationEventTransitionState.TRANSITIONING_BACK
            }?.latestEvent
        }.collectLatest { event ->
            if (event == null) {
                furthest = 0f
                blur.strength.animateTo(0f, tween(180))
            } else {
                blur.fromRight = event.swipeEdge == NavigationEvent.EDGE_RIGHT
                val begins = furthest == 0f && blur.strength.value < SwipeBackBlurRules.RECOGNIZED
                furthest = maxOf(furthest, event.progress)
                val strength = SwipeBackBlurRules.strength(event.progress, furthest)
                if (begins) blur.strength.snapTo(strength)
                else blur.strength.animateTo(strength, spring(stiffness = 1500f))
            }
        }
    }
    return blur
}

@Composable internal fun Modifier.swipeBackBlur(blur: SwipeBackBlur): Modifier {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return this
    val page = rememberGraphicsLayer()
    val near = rememberGraphicsLayer()
    val far = rememberGraphicsLayer()
    return drawWithContent {
        val strength = blur.strength.value
        if (strength <= 0f || size.isEmpty()) {
            drawContent()
            return@drawWithContent
        }
        page.record { this@drawWithContent.drawContent() }
        val leading = if (blur.fromRight) size.width else 0f
        val trailing = size.width - leading
        drawContext.canvas.saveLayer(Rect(Offset.Zero, size), Paint())
        drawBlurred(page, far, 6.dp.toPx() * strength, clearAt = leading, solidAt = trailing, Paint())
        drawBlurred(page, near, 20.dp.toPx() * strength, clearAt = trailing, solidAt = leading, Paint().apply { blendMode = BlendMode.Plus })
        drawContext.canvas.restore()
    }.graphicsLayer()
}

private fun DrawScope.drawBlurred(page: GraphicsLayer, layer: GraphicsLayer, sigma: Float, clearAt: Float, solidAt: Float, paint: Paint) {
    val radius = sigma * 1.73f
    layer.renderEffect = BlurEffect(radius, radius, TileMode.Clamp)
    layer.record { drawLayer(page) }
    drawContext.canvas.saveLayer(Rect(Offset.Zero, size), paint)
    drawLayer(layer)
    drawRect(Brush.horizontalGradient(listOf(Color.Transparent, Color.Black), startX = clearAt, endX = solidAt), blendMode = BlendMode.DstIn)
    drawContext.canvas.restore()
}
