package ai.impo.ui

import ai.impo.appString
import ai.impo.R
import android.content.Context
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.text.Layout
import android.text.Selection
import android.text.Spannable
import android.text.method.MovementMethod
import android.util.TypedValue
import android.view.ActionMode
import android.view.InputDevice
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.textclassifier.TextClassifier
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import androidx.core.view.doOnAttach
import androidx.core.view.doOnLayout
import java.lang.ref.WeakReference
import java.util.TreeMap
import kotlin.math.hypot
import kotlin.math.roundToInt

internal fun paragraphRange(text: CharSequence, offset: Int): IntRange? {
    if (text.isEmpty()) return null
    val at = offset.coerceIn(0, text.length)
    var start = at
    while (start > 0 && text[start - 1] != '\n') start--
    var end = at
    while (end < text.length && text[end] != '\n') end++
    return trimmedRange(text, start, end) ?: trimmedRange(text, 0, text.length)
}

internal fun trimmedRange(text: CharSequence, start: Int, end: Int): IntRange? {
    var from = start.coerceIn(0, text.length)
    var to = end.coerceIn(from, text.length)
    while (from < to && text[from].isWhitespace()) from++
    while (to > from && text[to - 1].isWhitespace()) to--
    return if (from < to) from until to else null
}

internal class MessageTextView(context: Context) : TextView(context) {
    var menuRequested: (() -> Unit)? = null
        set(value) {
            field = value
            if (value == null) return
            isLongClickable = true
            ViewCompat.replaceAccessibilityAction(this, AccessibilityActionCompat.ACTION_LONG_CLICK, appString(R.string.chat_message_actions)) { view, _ -> view.performLongClick() }
        }
    var selectionChanged: (Boolean) -> Unit = {}
    private var pressX = Float.NaN
    private var pressY = Float.NaN
    private var replaying = false
    private var tapOnSelection = false
    private var actionMode: ActionMode? = null
    private var placed: Placed? = null
    private var selectionTint: Pair<Int, Int>? = null

    private class Placed(val madeSelectable: Boolean, val movement: MovementMethod?, val longClickable: Boolean)

    init {
        setOnLongClickListener { if (replaying) false else menuRequested?.let { it(); true } ?: false }
        customSelectionActionModeCallback = object : ActionMode.Callback {
            override fun onCreateActionMode(mode: ActionMode?, menu: Menu?): Boolean {
                actionMode = mode
                current = WeakReference(this@MessageTextView)
                selectionChanged(true)
                return true
            }
            override fun onPrepareActionMode(mode: ActionMode?, menu: Menu?) = false
            override fun onActionItemClicked(mode: ActionMode?, item: MenuItem?) = false
            override fun onDestroyActionMode(mode: ActionMode?) {
                actionMode = null
                if (current?.get() === this@MessageTextView) current = null
                selectionChanged(false)
                post(::restore)
            }
        }
    }

    fun selectPressedParagraph(started: (Boolean) -> Unit = {}) = selectInPlace({
        pressedOffset()?.let { paragraphRange(text, it) } ?: trimmedRange(text, 0, text.length)
    }, started)

    fun selectAllInPlace(started: (Boolean) -> Unit = {}) = selectInPlace({ trimmedRange(text, 0, text.length) }, started)

    fun selectRange(range: IntRange, started: (Boolean) -> Unit = {}) = selectInPlace({ range.takeIf { it.last < text.length } }, started)

    fun pressedOffset(): Int? = if (pressX.isNaN()) null else getOffsetForPosition(pressX, pressY).takeIf { it >= 0 }

    fun endSelection() {
        val mode = actionMode
        if (mode != null) mode.finish() else restore()
    }

    fun containsWindowPoint(x: Float, y: Float): Boolean {
        val location = IntArray(2)
        getLocationInWindow(location)
        return x >= location[0] && x < location[0] + width && y >= location[1] && y < location[1] + height
    }

    fun isOnScreen(): Boolean = isShown && getGlobalVisibleRect(Rect())

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (replaying) return super.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pressX = event.x; pressY = event.y
                tapOnSelection = actionMode != null && hasSelection() && getOffsetForPosition(event.x, event.y) in selectionStart until selectionEnd
            }
            MotionEvent.ACTION_MOVE -> if (tapOnSelection && hypot(event.x - pressX, event.y - pressY) > ViewConfiguration.get(context).scaledTouchSlop) tapOnSelection = false
            MotionEvent.ACTION_UP -> if (tapOnSelection && event.eventTime - event.downTime < ViewConfiguration.getLongPressTimeout()) {
                tapOnSelection = false
                val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
                super.onTouchEvent(cancel)
                cancel.recycle()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun selectInPlace(range: () -> IntRange?, started: (Boolean) -> Unit) = doOnAttach {
        afterWindowFocus {
            val chosen = range()
            if (!isAttachedToWindow || chosen == null) return@afterWindowFocus started(false)
            place()
            val start = once(SelectionStartTimeout) { started(replay(chosen)) }
            doOnLayout { start.run() }
        }
    }

    private fun place() {
        if (placed == null) placed = Placed(!isTextSelectable, movementMethod, isLongClickable)
        if (!isTextSelectable) setTextIsSelectable(true)
        setTextClassifier(TextClassifier.NO_OP)
    }

    private fun restore() {
        if (actionMode != null) return
        val before = placed ?: return
        placed = null
        setTextClassifier(null)
        if (!before.madeSelectable) return
        setTextIsSelectable(false)
        movementMethod = before.movement
        isLongClickable = before.longClickable
    }

    private fun replay(range: IntRange): Boolean {
        val layout = layout
        val spannable = text as? Spannable
        if (!isAttachedToWindow || layout == null || spannable == null || range.last >= spannable.length) { restore(); return false }
        val from = range.first
        val to = range.last + 1
        Selection.setSelection(spannable, from, to)
        val line = layout.getLineForOffset(from)
        val x = (totalPaddingLeft + layout.getPrimaryHorizontal(from) - scrollX + 1f).coerceIn(0f, (width - 1).coerceAtLeast(0).toFloat())
        val y = (totalPaddingTop + (layout.getLineTop(line) + layout.getLineBottom(line)) / 2f - scrollY).coerceIn(0f, (height - 1).coerceAtLeast(0).toFloat())
        val down = SystemClock.uptimeMillis()
        replaying = true
        try {
            touch(MotionEvent.ACTION_DOWN, down, x, y)
            performLongClick()
            touch(MotionEvent.ACTION_UP, down, x, y)
        } finally { replaying = false }
        if (actionMode == null) {
            Selection.removeSelection(spannable)
            restore()
            return false
        }
        if (selectionStart != from || selectionEnd != to) Selection.setSelection(spannable, from, to)
        return true
    }

    private fun touch(action: Int, downTime: Long, x: Float, y: Float) {
        val pointer = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER }
        val coords = MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = 1f; size = 1f }
        val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, 1, arrayOf(pointer), arrayOf(coords),
            0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
        try { dispatchTouchEvent(event) } finally { event.recycle() }
    }

    private fun afterWindowFocus(block: () -> Unit) {
        val observer = viewTreeObserver
        var listener: ViewTreeObserver.OnWindowFocusChangeListener? = null
        val run = once(MenuCloseTimeout) {
            listener?.let { if (observer.isAlive) observer.removeOnWindowFocusChangeListener(it) }
            block()
        }
        if (hasWindowFocus()) post(run)
        else listener = ViewTreeObserver.OnWindowFocusChangeListener { if (it) post(run) }.also(observer::addOnWindowFocusChangeListener)
    }

    private fun once(timeout: Long, block: () -> Unit): Runnable = object : Runnable {
        var done = false
        override fun run() {
            if (done) return
            done = true
            removeCallbacks(this)
            block()
        }
    }.also { postDelayed(it, timeout) }

    fun applyBubbleStyle() {
        val metrics = resources.displayMetrics
        textSize = ChatTextSp
        includeFontPadding = false
        breakStrategy = Layout.BREAK_STRATEGY_SIMPLE
        hyphenationFrequency = Layout.HYPHENATION_FREQUENCY_NONE
        lineHeight = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, ChatLineSp, metrics).roundToInt()
        val extra = (lineHeight - paint.getFontMetricsInt(null)).coerceAtLeast(0)
        val side = (BubbleSideDp * metrics.density).roundToInt()
        val edge = (BubbleEdgeDp * metrics.density).roundToInt()
        setPadding(side, edge + extra / 2, side, edge + extra - extra / 2)
    }

    fun selectionColor(highlight: Int, handles: Int = highlight) {
        if (selectionTint == highlight to handles) return
        selectionTint = highlight to handles
        highlightColor = ColorUtils.setAlphaComponent(highlight, (255 * SelectionHighlightAlpha).roundToInt())
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        listOfNotNull(textSelectHandleLeft, textSelectHandleRight, textSelectHandle).forEach { it.mutate().setTint(handles) }
    }

    companion object {
        private const val MenuCloseTimeout = 700L
        private const val SelectionStartTimeout = 500L
        private const val SelectionHighlightAlpha = 0.3f
        private var current: WeakReference<MessageTextView>? = null
        fun selected(): MessageTextView? = current?.get()?.takeIf { it.isAttachedToWindow }
    }
}

internal fun View.messageTextViews(): List<MessageTextView> = when (this) {
    is MessageTextView -> listOf(this)
    is ViewGroup -> (0 until childCount).flatMap { getChildAt(it).messageTextViews() }
    else -> emptyList()
}

internal fun selectWholeMessage(blocks: List<MessageTextView>, started: (Boolean) -> Unit = {}) {
    val readable = blocks.filter { it.text.isNotBlank() }
    val target = readable.firstOrNull { it.isOnScreen() } ?: readable.lastOrNull() ?: return started(false)
    target.selectAllInPlace(started)
}

class MessageSelection {
    private class Part(val whole: ((Boolean) -> Unit) -> Unit, val blocks: () -> List<MessageTextView>)
    private val parts = TreeMap<Int, Part>()

    internal fun register(part: Int, whole: ((Boolean) -> Unit) -> Unit, blocks: () -> List<MessageTextView>) { parts[part] = Part(whole, blocks) }
    internal fun unregister(part: Int) { parts.remove(part) }

    fun selectWhole() {
        val readable = parts.values.filter { part -> part.blocks().any { it.text.isNotBlank() } }
        val target = readable.firstOrNull { part -> part.blocks().any { it.text.isNotBlank() && it.isOnScreen() } } ?: readable.lastOrNull() ?: return
        target.whole {}
    }
}

@Stable internal class BubbleSelection {
    var pressed: Int? = null
    var range by mutableStateOf<IntRange?>(null)

    fun selectFromMenu(text: String) {
        range = pressed?.let { paragraphRange(text, it) } ?: trimmedRange(text, 0, text.length)
        pressed = null
    }
}

@Composable internal fun Modifier.endsMessageSelectionOnTap(): Modifier {
    val area = remember { arrayOfNulls<LayoutCoordinates>(1) }
    return onGloballyPositioned { area[0] = it }.pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val view = MessageTextView.selected() ?: return@awaitEachGesture
            val at = area[0]?.takeIf { it.isAttached }?.localToWindow(down.position) ?: return@awaitEachGesture
            if (view.containsWindowPoint(at.x, at.y)) return@awaitEachGesture
            var tap = true
            while (true) {
                val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id } ?: break
                if ((change.position - down.position).getDistance() > viewConfiguration.touchSlop) tap = false
                if (!change.pressed) break
            }
            if (tap) view.endSelection()
        }
    }
}
