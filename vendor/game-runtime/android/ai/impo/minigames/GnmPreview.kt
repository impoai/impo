package ai.impo.minigames

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Outline
import android.graphics.Paint
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import androidx.camera.view.PreviewView

/** A native sibling of the game. No capture, bitmap, file or JavaScript representation. */
internal class GnmPreview(private val holder: FrameLayout, label: String) : FrameLayout(holder.context) {
    val camera = PreviewView(context).apply {
        implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        scaleType = PreviewView.ScaleType.FILL_CENTER
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }
    private val density = resources.displayMetrics.density
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dash = DashPathEffect(floatArrayOf(4*density, 3*density), 0f)
    private var rightSide = true
    private var area = MiniGameInsets()
    private var found = false
    private var flashUntil = 0L

    init {
        setBackgroundColor(0xff17191d.toInt())
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, view.width * .24f)
            }
        }
        clipToOutline = true
        elevation = 4*density
        contentDescription = label
        isFocusable = true
        isSaveEnabled = false
        addView(camera, LayoutParams(-1, -1))
        setOnClickListener {
            rightSide = !rightSide
            place(area)
        }
        holder.addView(this, LayoutParams(1, 1))
    }

    // Consume the preview tap here, including when PreviewView handles its own gestures.
    override fun onInterceptTouchEvent(ev: android.view.MotionEvent): Boolean = true

    fun place(insets: MiniGameInsets) {
        area = insets
        val w = holder.width - (area.left + area.right) * density
        val h = holder.height - (area.top + area.bottom) * density
        val size = minOf(88*density, w*.22f, h*.18f).toInt().coerceAtLeast(1)
        layoutParams = LayoutParams(size, size, Gravity.TOP or (if (rightSide) Gravity.RIGHT else Gravity.LEFT)).apply {
            topMargin = (area.top*density + minOf(56*density, h*.16f)).toInt()
            leftMargin = ((area.left + 8)*density).toInt()
            rightMargin = ((area.right + 8)*density).toInt()
        }
    }

    fun track(tracked: Boolean) {
        if (found == tracked) return
        found = tracked
        if (!tracked) flashUntil = 0
        invalidate()
    }

    fun hit() {
        if (!found) return
        flashUntil = SystemClock.elapsedRealtime() + 220
        invalidate()
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        val size = width.toFloat()
        val left = flashUntil - SystemClock.elapsedRealtime()
        val color = if (found) 0xff60ffca.toInt() else 0xffffc55c.toInt()
        rim.color = if (left > 0) Color.WHITE else color
        rim.style = Paint.Style.STROKE
        rim.strokeWidth = density * when {
            left <= 0 -> 2f
            !ValueAnimator.areAnimatorsEnabled() -> 4f
            else -> 2f + 4f*left/220
        }
        val pad = rim.strokeWidth/2
        val radius = (size*.24f-pad).coerceAtLeast(0f)
        canvas.drawRoundRect(pad, pad, size-pad, size-pad, radius, radius, rim)
        rim.color = color
        if (!found) {
            rim.pathEffect = dash
            canvas.drawOval(.24f*size, .15f*size, .76f*size, .85f*size, rim)
            rim.pathEffect = null
        }
        rim.style = Paint.Style.FILL
        canvas.drawCircle(.84f*size, .84f*size, 4.5f*density, rim)
        if (left > 0) postInvalidateOnAnimation()
    }
}
