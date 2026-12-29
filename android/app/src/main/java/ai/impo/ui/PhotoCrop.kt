package ai.impo.ui

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal object PhotoCrop {
    const val OUTPUT_MAX = 1024
    const val ZOOM_LIMIT = 5f
    const val TAP_ZOOM = 2f
    const val ZOOM_STEP = .25f
    const val JPEG_QUALITY = 85
    const val DISPLAY_SHORT = 2048
    const val DISPLAY_LONG = 4096
    const val DECODE_BUDGET = 16_777_216L
    private const val FIT_TOLERANCE = 0.001f

    data class Pixels(val width: Int, val height: Int) {
        val shorter: Int get() = min(width, height)
    }

    data class View(val zoom: Float, val centerX: Float, val centerY: Float)

    data class Square(val left: Int, val top: Int, val side: Int)

    data class Plan(val width: Int, val height: Int, val left: Int, val top: Int, val side: Int, val output: Int)

    fun maxZoom(size: Pixels): Float = (size.shorter / OUTPUT_MAX.toFloat()).coerceIn(1f, ZOOM_LIMIT)

    fun fit(size: Pixels): View = View(1f, size.width / 2f, size.height / 2f)

    fun clamp(size: Pixels, view: View): View {
        val zoom = view.zoom.coerceIn(1f, maxZoom(size))
        val half = size.shorter / zoom / 2f
        return View(zoom, within(view.centerX, half, size.width - half), within(view.centerY, half, size.height - half))
    }

    fun scale(size: Pixels, view: View, frame: Float): Float = frame * view.zoom / size.shorter

    fun pan(size: Pixels, view: View, frame: Float, dx: Float, dy: Float): View {
        val shown = scale(size, view, frame)
        return clamp(size, view.copy(centerX = view.centerX - dx / shown, centerY = view.centerY - dy / shown))
    }

    fun zoomAt(size: Pixels, view: View, frame: Float, factor: Float, focusX: Float, focusY: Float): View {
        val before = scale(size, view, frame)
        val zoom = (view.zoom * factor).coerceIn(1f, maxZoom(size))
        val after = frame * zoom / size.shorter
        val pointX = view.centerX + focusX / before
        val pointY = view.centerY + focusY / before
        return clamp(size, View(zoom, pointX - focusX / after, pointY - focusY / after))
    }

    fun step(size: Pixels, view: View, delta: Float): View = clamp(size, view.copy(zoom = view.zoom + delta))

    fun doubleTap(size: Pixels, view: View, frame: Float, focusX: Float, focusY: Float): View =
        if (view.zoom > 1f + FIT_TOLERANCE) clamp(size, view.copy(zoom = 1f))
        else zoomAt(size, view, frame, TAP_ZOOM / view.zoom, focusX, focusY)

    fun square(size: Pixels, view: View): Square {
        val shown = clamp(size, view)
        val side = (size.shorter / shown.zoom).roundToInt().coerceIn(1, size.shorter)
        val left = (shown.centerX - side / 2f).roundToInt().coerceIn(0, size.width - side)
        val top = (shown.centerY - side / 2f).roundToInt().coerceIn(0, size.height - side)
        return Square(left, top, side)
    }

    fun outputSide(square: Square): Int = min(OUTPUT_MAX, square.side)

    fun decodeScale(size: Pixels, square: Square): Float {
        var limit = 1f
        while (size.width.toLong() * size.height * limit * limit > DECODE_BUDGET) limit /= 2f
        return min(outputSide(square) / square.side.toFloat(), limit)
    }

    fun plan(size: Pixels, square: Square): Plan {
        val factor = decodeScale(size, square)
        val width = max(1, (size.width * factor).roundToInt())
        val height = max(1, (size.height * factor).roundToInt())
        val side = (square.side * factor).roundToInt().coerceIn(1, min(width, height))
        val left = (square.left * factor).roundToInt().coerceIn(0, width - side)
        val top = (square.top * factor).roundToInt().coerceIn(0, height - side)
        return Plan(width, height, left, top, side, min(OUTPUT_MAX, side))
    }

    fun displaySize(size: Pixels): Pixels {
        val factor = minOf(1f, DISPLAY_SHORT / size.shorter.toFloat(), DISPLAY_LONG / max(size.width, size.height).toFloat())
        return Pixels(max(1, (size.width * factor).roundToInt()), max(1, (size.height * factor).roundToInt()))
    }

    private fun within(value: Float, low: Float, high: Float) = if (low >= high) (low + high) / 2f else value.coerceIn(low, high)
}
