package ai.impo.ui

import ai.impo.title
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.unit.Velocity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

// The Home tab's sheet (contracts/family-everyday.md, Locations, In the iOS app; iOS FamilySheetMover and
// FamilySheetLayout): it rests at a peek, half or nearly full; only at full does its list scroll, and pulling the list
// down past its top lowers it. A drag changes only the sheet's placement (read in layout, never in composition), so
// the map's pins and the sheet's rows are not composed again while it moves (owner, 2026-11-20: the frame rate dropped
// while the sheet was dragged).

/** How far the sheet is pulled up: a peek with the Family's name and the first card, half the page, or nearly all of it. */
internal enum class FamilySheetDetent { Peek, Half, Full }

/**
 * The sheet's three heights over a page [height] tall (above the dock) whose header (handle, title and chips) is
 * [header] tall, in pixels; [unit] is pixels per dp. The peek shows the header and the top of the first card; full
 * stops just below the page's top.
 */
internal data class FamilySheetLayout(val height: Float, val header: Float, val unit: Float = 1f) {
    val peek: Float get() = min(max(header + 112 * unit, 230 * unit), height * .5f)
    val half: Float get() = max(peek + 80 * unit, height * .58f)
    val full: Float get() = max(half, height - 8 * unit)

    fun visible(detent: FamilySheetDetent): Float = when (detent) {
        FamilySheetDetent.Peek -> peek
        FamilySheetDetent.Half -> half
        FamilySheetDetent.Full -> full
    }

    /** How far a finger may take it: from below the peek (it springs back) to full. */
    fun clamp(visible: Float): Float = visible.coerceIn(min(peek * .7f, full), full)

    /**
     * Where a released sheet rests: the height nearest to where it would coast, from [visible] moving at [velocity]
     * (pixels a second, down positive), as iOS uses a drag's predicted end.
     */
    fun settle(visible: Float, velocity: Float): FamilySheetDetent {
        val target = visible - velocity * PROJECTION_SECONDS
        return FamilySheetDetent.entries.minBy { abs(visible(it) - target) }
    }

    /** The controls above the sheet fade once it is well above half. */
    fun controlsShown(visible: Float): Boolean = visible <= half + 40 * unit

    companion object { const val PROJECTION_SECONDS = .2f }
}

/**
 * The chip the list shows open: the first section at least a fifth on screen (iOS onScrollTargetVisibilityChange,
 * threshold 0.2). [tops] and [heights] are the sections' places in the list, in order; [scroll] and [viewport] what the
 * list shows.
 */
internal fun familyOpenSection(tops: List<Float>, heights: List<Float>, scroll: Float, viewport: Float): Int? {
    for (index in tops.indices) {
        val height = heights.getOrNull(index)?.takeIf { it > 0 } ?: continue
        val shown = min(tops[index] + height, scroll + viewport) - max(tops[index], scroll)
        if (shown >= height * .2f) return index
    }
    return null
}

/**
 * Where the sheet rests and the finger's pull on it. [detent] changes only when a drag ends or something lowers the
 * sheet; the pull changes on every frame of a drag and is read only by [placement], in layout.
 */
@Stable internal class FamilySheetMotion(private val scope: CoroutineScope, private val unit: Float) {
    var detent by mutableStateOf(FamilySheetDetent.Peek)
        private set
    /** How far the finger moved the sheet down from where it rests (negative: up). */
    private val pull = mutableFloatStateOf(0f)
    private val page = mutableFloatStateOf(0f)
    private val header = mutableFloatStateOf(0f)
    private var settling: Job? = null

    val layout: FamilySheetLayout get() = FamilySheetLayout(page.floatValue, header.floatValue, unit)
    /** The sheet's height on screen now. Read it in layout or drawing only. */
    val visible: Float get() = layout.let { it.clamp(it.visible(detent) - pull.floatValue) }

    fun measuredPage(height: Float) { page.floatValue = height }
    fun measuredHeader(height: Float) { header.floatValue = height }

    /** Moves the sheet with the finger ([delta] pixels down); answers how much of it the sheet took. */
    fun drag(delta: Float): Float {
        settling?.cancel(); settling = null
        val layout = layout
        val rest = layout.visible(detent)
        val before = pull.floatValue
        pull.floatValue = (before + delta).coerceIn(rest - layout.full, rest - layout.clamp(0f))
        return pull.floatValue - before
    }

    /** A finger let go at [velocity] (pixels a second, down positive): the sheet springs to the nearest height. */
    fun release(velocity: Float) = moveTo(layout.settle(visible, velocity), velocity)

    /** Springs to [target] from where the sheet is now, keeping the finger's speed. */
    fun moveTo(target: FamilySheetDetent, velocity: Float = 0f) {
        val layout = layout
        val from = visible
        detent = target
        pull.floatValue = layout.visible(target) - from
        settling?.cancel()
        // iOS: a spring with a response of 0.38 s and damping 0.86.
        settling = scope.launch {
            animate(pull.floatValue, 0f, velocity, spring(dampingRatio = .86f, stiffness = 273f)) { value, _ -> pull.floatValue = value }
        }
    }

    /**
     * The list's scrolling: below full a drag on it moves the sheet (and the list keeps still); at full the list
     * scrolls, and pulling it down past its top lowers the sheet with the finger.
     */
    val nestedScroll = object : NestedScrollConnection {
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
            if (source != NestedScrollSource.UserInput) return Offset.Zero
            if (detent != FamilySheetDetent.Full) { drag(available.y); return available.copy(x = 0f) }
            // A sheet already pulled down follows the finger both ways until it is back at full.
            if (pull.floatValue > 0f) return Offset(0f, drag(available.y))
            return Offset.Zero
        }

        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
            if (source != NestedScrollSource.UserInput || detent != FamilySheetDetent.Full || available.y <= 0f) return Offset.Zero
            return Offset(0f, drag(available.y))
        }

        override suspend fun onPreFling(available: Velocity): Velocity {
            if (detent == FamilySheetDetent.Full && pull.floatValue == 0f) return Velocity.Zero
            release(available.y)
            return available
        }
    }
}

/** The handle and header always move the sheet; a drag that starts on a chip moves it too and never presses the chip. */
@Composable internal fun Modifier.movesSheet(motion: FamilySheetMotion): Modifier =
    draggable(rememberDraggableState { motion.drag(it) }, Orientation.Vertical, onDragStopped = { velocity -> motion.release(velocity) })
