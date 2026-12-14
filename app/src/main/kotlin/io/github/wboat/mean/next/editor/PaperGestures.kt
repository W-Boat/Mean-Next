package io.github.wboat.mean.next.editor

import android.graphics.Path
import android.graphics.Region
import android.os.Handler
import android.os.Looper
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ViewConfiguration
import kotlin.math.abs
import kotlin.math.max

/** Keep the initial DOWN away from Editor's drag-and-drop handler only for a second
 * press inside the selection. Replay it to EditText if this turns into a tap or scroll. */
internal class PaperGestures(private val host: PaperEdit) {
    private enum class Mode { NATIVE, SELECTED, BLANK, SWIPE, MENU, CANCELLED }
    private val dp = host.resources.displayMetrics.density
    private val main = Handler(Looper.getMainLooper())
    private val slop = ViewConfiguration.get(host.context).scaledTouchSlop
    private val path = Path()
    private var mode = Mode.NATIVE
    private var down: MotionEvent? = null
    private var start = -1
    private var end = -1
    private var initialScroll = 0
    private var belowText = false
    val menu = SelectionMenu(host)

    private val hold = Runnable {
        val first = down ?: return@Runnable
        when (mode) {
            Mode.SELECTED -> {
                if (!valid() || !menu.open(first.x, first.y, path)) return@Runnable cancel()
                mode = Mode.MENU
                host.parent?.requestDisallowInterceptTouchEvent(true)
                host.hideSelectionTools(true)
                host.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            }
            Mode.BLANK -> replay()
            else -> Unit
        }
    }

    private fun valid() = host.isEnabled && host.hasSelection() && !host.composing &&
        start == host.selectionStart && end == host.selectionEnd && initialScroll == host.scrollY

    private fun classify(event: MotionEvent): Mode {
        val layout = host.layout ?: return Mode.NATIVE
        if (!host.isEnabled || event.pointerCount != 1 || event.getToolType(0) == MotionEvent.TOOL_TYPE_MOUSE ||
            event.buttonState != 0 || layout.lineCount < 1
        ) return Mode.NATIVE
        val x = event.x + host.scrollX - host.compoundPaddingLeft
        val y = event.y + host.scrollY - host.extendedPaddingTop
        val line = layout.getLineForVertical(y.toInt())
        val blank = y >= layout.height || x < layout.getLineLeft(line) - 12 * dp ||
            x > layout.getLineRight(line) + 12 * dp || host.length() == 0
        belowText = y >= layout.height && !host.composing
        if (blank) return if (host.swipesEnabled || belowText) Mode.BLANK else Mode.NATIVE
        if (!host.dragEnabled || !host.hasSelection() || host.composing || y < 0) return Mode.NATIVE
        start = host.selectionStart
        end = host.selectionEnd
        initialScroll = host.scrollY
        val left = maxOf(minOf(start, end), layout.getLineStart(line))
        val right = minOf(maxOf(start, end), layout.getLineVisibleEnd(line))
        if (left >= right || y >= layout.getLineBaseline(line) + host.paint.descent()) return Mode.NATIVE
        // A bidi selection may contain disjoint runs on the same line. Whitespace on
        // either side must not start the menu just because the nearest offset is selected.
        layout.getSelectionPath(left, right, path)
        val clip = Region(0, layout.getLineTop(line), layout.width, layout.getLineBottom(line))
        if (!Region().apply { setPath(path, clip) }.contains(x.toInt(), y.toInt())) return Mode.NATIVE
        if (SelectionTargets(event.x, event.y, host.width.toFloat(), host.height.toFloat(), dp).items.isEmpty()) {
            return Mode.NATIVE
        }
        val top = layout.getLineForVertical(host.scrollY - host.extendedPaddingTop)
        val bottom = layout.getLineForVertical(host.scrollY + host.height - host.extendedPaddingTop)
        layout.getSelectionPath(maxOf(minOf(start, end), layout.getLineStart(top)),
            minOf(maxOf(start, end), layout.getLineEnd(bottom)), path)
        path.offset((host.compoundPaddingLeft - host.scrollX).toFloat(), (host.extendedPaddingTop - host.scrollY).toFloat())
        return Mode.SELECTED
    }

    /** Return true only while the native view has not received any part of this gesture. */
    fun consume(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            cancel()
            mode = classify(event)
            if (mode == Mode.NATIVE) return false
            down = MotionEvent.obtain(event)
            main.postDelayed(hold, ViewConfiguration.getLongPressTimeout().toLong())
            return true
        }
        if (mode == Mode.NATIVE) return false
        val first = down ?: return true
        if (event.actionMasked == MotionEvent.ACTION_CANCEL || event.pointerCount != 1 ||
            event.getPointerId(0) != first.getPointerId(0) ||
            (mode == Mode.SELECTED || mode == Mode.MENU) && !valid()
        ) {
            cancel()
            return true
        }
        val dx = event.x - first.x
        val dy = event.y - first.y
        val up = event.actionMasked == MotionEvent.ACTION_UP
        if (mode == Mode.MENU) {
            val action = menu.move(event.x, event.y)
            if (up) {
                cancel()
                if (action != null && valid()) host.dragAction(action)
            }
            return true
        }
        val moved = dx * dx + dy * dy > slop * slop
        if (mode == Mode.BLANK && host.swipesEnabled && moved && abs(dy) > abs(dx) * 1.4f &&
            !host.canScrollVertically(if (dy < 0) 1 else -1)
        ) {
            main.removeCallbacks(hold)
            mode = Mode.SWIPE
        }
        if (mode == Mode.SWIPE) {
            if (up) {
                cancel()
                if (abs(dy) >= max(32 * dp, slop * 3f) && abs(dy) > abs(dx) * 1.4f &&
                    !host.canScrollVertically(if (dy < 0) 1 else -1)
                ) host.keyboardSwipe(dy < 0)
            }
            return true
        }
        if (up || moved) {
            val tail = mode == Mode.BLANK && belowText && up && !moved
            replay()
            if (tail) {
                host.passToEditor(event)
                host.tapBelow()
                return true
            }
            return false
        }
        return true
    }

    private fun replay() {
        val first = down ?: return
        down = null
        main.removeCallbacks(hold)
        mode = Mode.NATIVE
        try {
            host.passToEditor(first)
        } finally {
            first.recycle()
        }
    }

    fun cancel() {
        if (mode == Mode.NATIVE || mode == Mode.CANCELLED) return
        main.removeCallbacks(hold)
        down?.recycle()
        down = null
        if (mode == Mode.MENU) {
            menu.close()
            host.hideSelectionTools(false)
            host.parent?.requestDisallowInterceptTouchEvent(false)
        }
        mode = Mode.CANCELLED
    }
}
