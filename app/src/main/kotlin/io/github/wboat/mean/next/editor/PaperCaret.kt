package io.github.wboat.mean.next.editor

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.SystemClock
import android.text.Layout
import android.text.Spanned
import android.text.TextPaint
import android.text.style.MetricAffectingSpan
import android.view.View
import io.github.wboat.mean.next.markup.PaperSpan
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt

/** Exact critically damped solution in milliseconds. Retarget without zeroing velocity. */
internal class CaretAxis {
    var position = 0f
        private set
    private var velocity = 0f

    fun snap(target: Float) {
        position = target
        velocity = 0f
    }

    fun step(target: Float, elapsed: Long, deleting: Boolean = false): Boolean {
        val distance = position - target
        if (deleting && distance * velocity > 0f) velocity = 0f
        val rate = if (deleting) .083f else .057f
        val slope = velocity + rate * distance
        val decay = exp(-rate * elapsed)
        position = target + (distance + slope * elapsed) * decay
        velocity = (velocity - rate * slope * elapsed) * decay
        if (abs(position - target) > .1f || abs(velocity) > .005f) return true
        snap(target)
        return false
    }
}

/** Use the run at the insertion point, staying on this line at a hard break or EOF. */
internal fun TextPaint.caretRun(layout: Layout, line: Int, offset: Int) {
    set(layout.paint)
    val text = layout.text as? Spanned ?: return
    val i = if (offset == text.length || text[offset] == '\n') offset - 1 else offset
    if (i < layout.getLineStart(line)) return
    for (span in text.getSpans(i, i + 1, MetricAffectingSpan::class.java)) {
        if (span is PaperSpan) span.updateMeasureState(this)
    }
}

/** Coordinates are in the EditText's scrolled content, like Layout and onDraw. */
internal class PaperCaret(private val host: PaperEdit) {
    private val dp = host.resources.displayMetrics.density
    private val brush = Paint(Paint.ANTI_ALIAS_FLAG)
    private val run = TextPaint()
    private val x = CaretAxis()
    private val y = CaretAxis()
    private var ink = host.currentTextColor
    private var paper = Color.WHITE
    private var breathe = true
    private var motion = true
    private var lastFrame = -1L
    private var settled = -1L
    private var lastOffset = -1
    private var lastLine = -1
    private var lastLength = 0
    private var deleting = false
    private var dirtyLeft = 0
    private var dirtyTop = 0
    private var dirtyRight = 0
    private var dirtyBottom = 0
    private val tick = Runnable {
        host.postInvalidateOnAnimation(dirtyLeft, dirtyTop, dirtyRight, dirtyBottom)
    }

    fun style(ink: Int, paper: Int, breathe: Boolean, motion: Boolean) {
        if (this.ink == ink && this.paper == paper && this.breathe == breathe && this.motion == motion) return
        val restart = this.motion != motion
        this.ink = ink
        this.paper = paper
        this.breathe = breathe
        this.motion = motion
        if (restart) stop() else if (settled >= 0L) settled = SystemClock.uptimeMillis()
        host.invalidate()
    }

    fun reset() {
        stop()
        host.invalidate()
    }

    private fun stop() {
        host.removeCallbacks(tick)
        lastFrame = -1L
        settled = -1L
        lastOffset = -1
        lastLine = -1
        deleting = false
    }

    fun draw(canvas: Canvas) {
        val layout = host.layout ?: return stop()
        val offset = host.selectionEnd
        val focused = host.isFocused && host.hasWindowFocus()
        if ((!focused && host.length() != 0) || !host.isEnabled || !host.isShown ||
            host.windowVisibility != View.VISIBLE || offset !in 0..layout.text.length ||
            offset != host.selectionStart
        ) return stop()

        val line = layout.getLineForOffset(offset)
        run.caretRun(layout, line, offset)
        val em = run.textSize
        val halfWidth = max(3f * dp, .117f * em) / 2f
        val halfHeight = .54f * em
        val targetX = (host.compoundPaddingLeft + layout.getPrimaryHorizontal(offset))
            .coerceIn(halfWidth, max(halfWidth, host.width - halfWidth))
        // Exclude the extra line spacing below the baseline, including on the final line.
        val targetY = host.extendedPaddingTop + layout.getLineBaseline(line) +
            (run.ascent() + run.descent()) * .5f
        if (targetY + halfHeight < host.scrollY || targetY - halfHeight > host.scrollY + host.height ||
            targetX + halfWidth < host.scrollX || targetX - halfWidth > host.scrollX + host.width
        ) return stop()

        val now = SystemClock.uptimeMillis()
        val animate = focused && motion && ValueAnimator.areAnimatorsEnabled()
        if (offset != lastOffset || host.length() != lastLength) deleting = host.length() < lastLength
        // A return or a backspace over a wrap must never sweep diagonally across the text.
        val moving = if (!animate || lastFrame < 0 || line != lastLine ||
            abs(x.position - targetX) > 5 * em || abs(y.position - targetY) > em) {
            x.snap(targetX)
            y.snap(targetY)
            false
        } else {
            // Idle views have no frame callbacks. Start a new movement on the first draw.
            val elapsed = if (settled >= 0L) 0L else now - lastFrame
            val movingX = x.step(targetX, elapsed, deleting)
            val movingY = y.step(targetY, elapsed, deleting)
            movingX || movingY
        }
        lastFrame = now
        if (moving) settled = -1L else if (settled < 0L || lastOffset != offset) settled = now
        lastOffset = offset
        lastLine = line
        lastLength = host.length()

        val resting = animate && breathe && !moving
        val phase = if (resting) now - settled - 180L else -1L
        val strength = if (phase > 0) .68 + .32 * cos(2 * PI * (phase % 1600) / 1600) else 1.0
        val left = x.position - halfWidth
        val right = x.position + halfWidth
        val top = y.position - halfHeight
        val bottom = y.position + halfHeight
        brush.color = ink
        brush.alpha = (Color.alpha(ink) * strength).roundToInt()
        canvas.drawRoundRect(left, top, right, bottom, dp, dp, brush)
        brush.color = paper
        brush.alpha = (Color.alpha(paper) * strength).roundToInt()
        canvas.drawRect(left + dp, top + dp, right - dp, bottom - dp, brush)

        host.removeCallbacks(tick)
        if (!moving && !resting) return
        dirtyLeft = floor(left - host.scrollX).toInt() - 1
        dirtyTop = floor(top - host.scrollY).toInt() - 1
        dirtyRight = ceil(right - host.scrollX).toInt() + 1
        dirtyBottom = ceil(bottom - host.scrollY).toInt() + 1
        if (moving) tick.run() else host.postDelayed(tick, if (phase < 0) -phase else 24L)
    }
}
