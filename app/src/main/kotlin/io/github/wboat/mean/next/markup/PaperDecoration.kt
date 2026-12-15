package io.github.wboat.mean.next.markup

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.text.Layout
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import io.github.wboat.mean.next.editor.PaperEdit
import io.github.wboat.mean.next.store.Preferences
import kotlin.math.abs
import kotlin.math.roundToInt

internal fun PaperEdit.decorate(p: Preferences, focus: Int, suspendFocus: Boolean) =
    decoration.configure(p, focus, suspendFocus)

internal fun scrollTarget(current: Int, height: Int, limit: Int, top: Int, bottom: Int, center: Boolean): Int {
    val target = when {
        center || bottom - top >= height -> top + (bottom - top - height) / 2
        top < current -> top
        bottom > current + height -> bottom - height
        else -> current
    }
    return target.coerceIn(0, limit.coerceAtLeast(0))
}

/** No edits, synthetic characters or paragraph-wide spans. Coordinates are in scrolled content. */
internal class PaperDecoration(private val host: PaperEdit) {
    private val dp = host.resources.displayMetrics.density
    private val slop = ViewConfiguration.get(host.context).scaledTouchSlop
    private val brush = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dash = DashPathEffect(floatArrayOf(4f * dp, 3f * dp), 0f)
    private var paper = Color.WHITE
    private var rules = 0
    private var alpha = 0
    private var shift = 0f
    private var spaces = false
    private var focus = 0
    private var suspended = false
    private var centered = false
    private var smooth = false
    private var elastic = false
    var markAi = false
        private set

    fun paper(color: Int) {
        if (paper != color) host.invalidate()
        paper = color
    }

    fun configure(p: Preferences, mode: Int, pause: Boolean) {
        val nextFocus = if (pause) 0 else mode
        if (rules != p.rules || alpha != p.ruleAlpha || shift != p.ruleShift * dp ||
            spaces != p.spaces || markAi != p.markAi || focus != nextFocus) host.invalidate()
        rules = p.rules
        alpha = p.ruleAlpha
        shift = p.ruleShift * dp
        spaces = p.spaces
        markAi = p.markAi
        focus = nextFocus
        suspended = pause
        val recenter = !centered && p.centered
        centered = p.centered
        smooth = p.motion && p.smooth
        elastic = p.motion && p.elastic
        if (pause || !smooth) scroll?.cancel()
        if (pause || !elastic) stopEdge()
        if (recenter && host.isLaidOut) requestFollow()
    }

    fun before(canvas: Canvas) {
        if (rules == 0 || alpha == 0) return
        val lines = host.layout ?: return
        val left = host.compoundPaddingLeft.toFloat()
        val right = (host.width - host.compoundPaddingRight).toFloat()
        val origin = host.extendedPaddingTop
        val top = host.scrollY - origin
        val bottom = top + host.height
        val offset = host.paint.descent() + shift
        brush.color = host.currentTextColor
        brush.alpha = (alpha.coerceIn(0, 100) * 255 + 50) / 100
        brush.strokeWidth = maxOf(1f, .65f * dp)
        brush.pathEffect = if (rules == 2) dash else null
        val first = lines.getLineForVertical(top - offset.roundToInt())
        val last = lines.getLineForVertical(bottom - offset.roundToInt())
        var y = 0f
        for (line in first..last) {
            y = lines.getLineBaseline(line) + offset
            if (y >= top && y <= bottom) canvas.drawLine(left, origin + y, right, origin + y, brush)
        }
        // Continue the ruling through the unwritten portion of the sheet.
        if (last == lines.lineCount - 1) {
            val step = maxOf(host.lineHeight, 1)
            y += step
            while (y < bottom) {
                if (y >= top) canvas.drawLine(left, origin + y, right, origin + y, brush)
                y += step
            }
        }
        brush.pathEffect = null
    }

    fun after(canvas: Canvas) {
        if (!spaces && focus == 0) return
        val lines = host.layout ?: return
        val origin = host.extendedPaddingTop
        val top = host.scrollY
        val bottom = top + host.height
        val first = lines.getLineForVertical(top - origin)
        val last = lines.getLineForVertical(bottom - origin)
        if (spaces) drawSpaces(canvas, lines, first, last)
        val at = host.selectionEnd
        if (focus == 0 || host.hasSelection() || at !in 0..lines.text.length) return
        var start = lines.getLineForOffset(at)
        var end = start
        if (focus == 2 && start in first..last) {
            while (start > first && !lines.hardBreak(start - 1)) start--
            while (end < last && !lines.hardBreak(end)) end++
        }
        // Tint the already composed pixels. Both foreground colors and link decoration survive.
        brush.color = paper
        brush.alpha = 114
        val right = host.width.toFloat()
        val above = (origin + lines.getLineTop(start)).coerceIn(top, bottom)
        val below = (origin + lines.getLineBottom(end)).coerceIn(top, bottom)
        if (above > top) canvas.drawRect(0f, top.toFloat(), right, above.toFloat(), brush)
        if (below < bottom) canvas.drawRect(0f, below.toFloat(), right, bottom.toFloat(), brush)
    }

    private fun Layout.hardBreak(line: Int) = text.getOrNull(getLineEnd(line) - 1) == '\n'

    private var bounds = FloatArray(0)
    private fun drawSpaces(canvas: Canvas, lines: Layout, first: Int, last: Int) {
        val from = lines.getLineStart(first)
        val to = minOf(lines.getLineEnd(last), from + 8192)
        if (from >= to) return
        // One layout pass for all visible characters, including bidi runs and soft wraps.
        if (bounds.size < (to - from) * 4) bounds = FloatArray((to - from + 128) * 4)
        lines.fillCharacterBounds(from, to, bounds, 0)
        brush.color = host.currentTextColor
        brush.alpha = 90
        brush.strokeWidth = maxOf(1f, dp)
        for (i in from until to) {
            val c = lines.text[i]
            if (c != ' ' && c != '\u3000' && c != '\t') continue
            val k = (i - from) * 4
            val x = host.compoundPaddingLeft + (bounds[k] + bounds[k + 2]) * .5f
            val y = host.extendedPaddingTop + lines.getLineBaseline(lines.getLineForOffset(i)) - host.textSize * .3f
            when (c) {
                ' ' -> canvas.drawCircle(x, y, dp, brush)
                '\u3000' -> {
                    brush.style = Paint.Style.STROKE
                    canvas.drawCircle(x, y, 2f * dp, brush)
                    brush.style = Paint.Style.FILL
                }
                else -> {
                    canvas.drawLine(x - 3 * dp, y, x + 3 * dp, y, brush)
                    canvas.drawLine(x + dp, y - 2 * dp, x + 3 * dp, y, brush)
                    canvas.drawLine(x + dp, y + 2 * dp, x + 3 * dp, y, brush)
                }
            }
        }
    }

    private var touching = false
    private var dragging = false
    private var down = 0f
    private var previous = 0f
    private var scroll: ValueAnimator? = null
    private var destination = -1
    private var viewport = -1
    private var edge: ValueAnimator? = null
    private val pending = Runnable { follow(host.selectionEnd) }

    fun requestFollow() {
        if (suspended || touching || !host.isFocused || !host.isAttachedToWindow) return
        host.removeCallbacks(pending)
        host.postOnAnimation(pending)
    }

    /** The IME and viewport restoration remain native for selections and inline conversations. */
    fun follow(offset: Int): Boolean {
        if (suspended || !host.isFocused || host.hasSelection() || offset != host.selectionEnd) return false
        if (touching) return true
        val lines = host.layout ?: return false
        if (offset !in 0..lines.text.length || host.height <= 0) return false
        val line = lines.getLineForOffset(offset)
        val top = lines.getLineTop(line)
        val bottom = lines.getLineBottom(line)
        val height = host.height - host.extendedPaddingTop - host.extendedPaddingBottom
        if (height <= 0) return false
        val target = scrollTarget(host.scrollY, height, lines.height - height, top, bottom, centered)
        if (scroll?.isRunning == true && target == destination) return true
        scroll?.cancel()
        val resized = viewport != -1 && viewport != height
        viewport = height
        if (target == host.scrollY) return true
        destination = target
        if (resized || !smooth || !ValueAnimator.areAnimatorsEnabled() || abs(target - host.scrollY) > height) {
            host.scrollTo(host.scrollX, target)
        } else {
            scroll = ValueAnimator.ofInt(host.scrollY, target).apply {
                duration = 145
                interpolator = DecelerateInterpolator()
                addUpdateListener { host.scrollTo(host.scrollX, it.animatedValue as Int) }
                start()
            }
        }
        return true
    }

    /** Observe only. Neither intercept the gesture nor scroll the Editable out of its valid range. */
    fun touch(event: MotionEvent, consumed: Boolean = false) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                reset()
                touching = true
                down = event.rawY
                previous = down
            }
            MotionEvent.ACTION_MOVE -> {
                if (!touching || consumed || event.pointerCount != 1 || suspended || !elastic ||
                    host.hasSelection() || !ValueAnimator.areAnimatorsEnabled()) return
                val delta = event.rawY - previous
                previous = event.rawY
                if (!dragging && abs(previous - down) <= slop) return
                dragging = true
                val direction = if (delta > 0f) -1 else 1
                if (!host.canScrollVertically(direction) && host.canScrollVertically(-direction)) {
                    val cap = 18f * dp
                    val amount = host.translationY
                    host.translationY = (amount + delta * .24f * (1f - abs(amount) / cap)).coerceIn(-cap, cap)
                } else if (host.translationY != 0f) stopEdge()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                touching = false
                dragging = false
                if (host.translationY != 0f) {
                    edge = ValueAnimator.ofFloat(host.translationY, 0f).apply {
                        duration = 175
                        interpolator = DecelerateInterpolator()
                        addUpdateListener { host.translationY = it.animatedValue as Float }
                        start()
                    }
                }
            }
        }
    }

    private fun stopEdge() {
        edge?.cancel()
        edge = null
        host.translationY = 0f
    }

    fun reset() {
        host.removeCallbacks(pending)
        scroll?.cancel()
        scroll = null
        stopEdge()
        touching = false
        dragging = false
    }
}
