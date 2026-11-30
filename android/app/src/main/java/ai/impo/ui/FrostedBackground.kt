package ai.impo.ui

import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import ai.impo.R
import kotlin.math.max

/** Every copy uses window coordinates, including full-screen dialogs and the backing under floating bars. */
@Composable internal fun Modifier.frostedBackground(topFade: Dp = 0.dp): Modifier {
    val art = painterResource(if (Paper.luminance() < .5f) R.drawable.frosted_background_dark else R.drawable.frosted_background)
    val view = LocalView.current
    var origin by remember { mutableStateOf(Offset.Zero) }
    return onGloballyPositioned { origin = it.positionInWindow() }.drawWithContent {
        val window = Size(view.rootView.width.toFloat(), view.rootView.height.toFloat())
        val scale = max(window.width / art.intrinsicSize.width, window.height / art.intrinsicSize.height)
        val drawing = Size(art.intrinsicSize.width * scale, art.intrinsicSize.height * scale)
        val x = (window.width - drawing.width) / 2 - origin.x
        val y = (window.height - drawing.height) / 2 - origin.y
        // The extension above a bottom bar fades in the same picture, without moving its crop.
        val fade = topFade.toPx()
        if (fade > 0f) {
            drawContext.canvas.saveLayer(androidx.compose.ui.geometry.Rect(0f, -fade, size.width, size.height), androidx.compose.ui.graphics.Paint())
            clipRect(top = -fade) {
                translate(x, y) { with(art) { draw(drawing) } }
                drawRect(Brush.verticalGradient(listOf(Color.Transparent, Color.Black), startY = -fade, endY = 0f),
                    topLeft = Offset(0f, -fade), size = Size(size.width, size.height + fade), blendMode = BlendMode.DstIn)
            }
            drawContext.canvas.restore()
        } else clipRect { translate(x, y) { with(art) { draw(drawing) } } }
        drawContent()
    }
}

/** Fade scrolling content into the window artwork at its bars. No repeated bitmap or live backdrop blur. */
internal fun Modifier.frostedScrollEdges(top: Dp = 24.dp, bottom: Dp = 24.dp): Modifier =
    graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen).drawWithContent {
        drawContent()
        if (top.value > 0) drawRect(Brush.verticalGradient(listOf(Color.Transparent, Color.Black), endY = top.toPx()), blendMode = BlendMode.DstIn)
        if (bottom.value > 0) drawRect(Brush.verticalGradient(listOf(Color.Black, Color.Transparent), startY = (size.height - bottom.toPx()).coerceAtLeast(0f), endY = size.height), blendMode = BlendMode.DstIn)
    }
