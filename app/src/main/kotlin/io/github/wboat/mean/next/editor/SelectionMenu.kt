package io.github.wboat.mean.next.editor

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.os.SystemClock
import androidx.core.graphics.ColorUtils
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** Work in viewport pixels, including on a scrolled page. Fold clipped arms into an
 * inward fan near an edge. Hit-testing uses the same positions as the painted labels. */
internal class SelectionTargets(val x: Float, val y: Float, width: Float, height: Float, private val dp: Float) {
    class Target(val label: String, val x: Float, val y: Float, var emphasis: Float = 0f)
    val items = ArrayList<Target>(4)

    init {
        val labels = listOf("改写", "提问", "续写", "复制")
        val columns = listOf(0, 1, -1, 2, -2, 3, -3)
        val rows = listOf(0, -1, 1, -2, 2, -3, 3)
        // Prefer the four cardinal directions. Only use a second ring in corners.
        if (width >= 68 * dp && height >= 48 * dp) {
            for (distance in 1..4) for (col in columns) for (row in rows) {
                if (items.size == 4 || abs(col) + abs(row) != distance) continue
                val cx = (x + col * 78 * dp).coerceIn(34 * dp, width - 34 * dp)
                val cy = (y + row * 60 * dp).coerceIn(24 * dp, height - 24 * dp)
                if (abs(cx - x) < 47 * dp && abs(cy - y) < 38 * dp) continue
                if (items.any { abs(cx - it.x) < 68 * dp && abs(cy - it.y) < 48 * dp }) continue
                items += Target(labels[items.size], cx, cy)
            }
            // In a shallow landscape viewport an offset cross may leave only two arms.
            if (items.size < 4) {
                items.clear()
                val nx = (width / (68 * dp)).toInt()
                val ny = (height / (48 * dp)).toInt()
                for (row in 0 until ny) for (col in 0 until nx) {
                    val cx = (col + .5f) * width / nx
                    val cy = (row + .5f) * height / ny
                    if (items.size < 4 && (abs(cx - x) >= 38 * dp || abs(cy - y) >= 30 * dp)) {
                        items += Target(labels[items.size], cx, cy)
                    }
                }
            }
        }
    }

    fun hit(atX: Float, atY: Float): Target? {
        val dx = atX - x
        val dy = atY - y
        if (dx * dx + dy * dy < 24 * 24 * dp * dp) return null
        return items.firstOrNull { abs(atX - it.x) < 34 * dp && abs(atY - it.y) < 24 * dp }
    }
}

internal class SelectionMenu(private val host: PaperEdit) {
    private val dp = host.resources.displayMetrics.density
    private val brush = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        textSize = (host.textSize * .86f).coerceIn(14 * dp, 18 * dp)
    }
    private val highlight = Path()
    private var targets: SelectionTargets? = null
    private var hovered: SelectionTargets.Target? = null
    private var started = 0L
    private var frame = 0L
    private var paper = Color.WHITE
    private var accent = Color.BLUE
    private var motion = true

    fun style(paper: Int, accent: Int, motion: Boolean) {
        this.paper = paper
        this.accent = accent
        this.motion = motion
        brush.textSize = (host.textSize * .86f).coerceIn(14 * dp, 18 * dp)
    }

    fun open(x: Float, y: Float, selection: Path): Boolean {
        val points = SelectionTargets(x, y, host.width.toFloat(), host.height.toFloat(), dp)
        if (points.items.size != 4) return false
        targets = points
        highlight.set(selection)
        started = SystemClock.uptimeMillis()
        frame = started
        host.invalidate()
        return true
    }

    fun move(x: Float, y: Float): String? {
        val next = targets?.hit(x, y)
        if (hovered != next) {
            frame = SystemClock.uptimeMillis()
            hovered = next
            host.invalidate()
        }
        return next?.label
    }

    fun close() {
        targets = null
        hovered = null
        highlight.rewind()
        host.invalidate()
    }

    fun draw(canvas: Canvas) {
        val points = targets ?: return
        val now = SystemClock.uptimeMillis()
        val animate = motion && ValueAnimator.areAnimatorsEnabled()
        val progress = if (animate) min(1f, (now - started) / 210f) else 1f
        val ease = 1f - (1f - progress) * (1f - progress)
        val step = if (animate) ((now - frame) / 100f).coerceIn(0f, 1f) else 1f
        frame = now
        var moving = progress < 1f
        val saved = canvas.save()
        canvas.translate(host.scrollX.toFloat(), host.scrollY.toFloat())
        brush.color = ColorUtils.setAlphaComponent(accent, (40 * ease).roundToInt())
        canvas.drawPath(highlight, brush)
        if (progress < 1f) {
            // A single short gathering of ink. No persistent frame callbacks or ripple.
            brush.color = ColorUtils.setAlphaComponent(accent, (152 * (1 - progress)).roundToInt())
            for (i in 0 until 14) {
                val angle = i * 2.4f
                val distance = dp * (8 + (1 - ease) * (34 + (i * 17 % 40)))
                canvas.drawCircle(points.x + cos(angle) * distance, points.y + sin(angle) * distance * .6f,
                    dp * (1.1f + .3f * (i % 3)), brush)
            }
        }
        val resting = ColorUtils.blendARGB(paper, host.currentTextColor, .08f)
        val active = if (ColorUtils.calculateLuminance(accent) > .179) Color.BLACK else Color.WHITE
        for (item in points.items) {
            val target = if (hovered == item) 1f else 0f
            item.emphasis += (target - item.emphasis).coerceIn(-step, step)
            if (item.emphasis != target) moving = true
            val scale = .90f + .10f * ease + .07f * item.emphasis
            val w = 30 * dp * scale
            val h = 19 * dp * scale
            val cx = item.x
            val cy = item.y
            brush.color = ColorUtils.blendARGB(resting, accent, item.emphasis)
            brush.alpha = (255 * ease).roundToInt()
            canvas.drawRoundRect(cx - w, cy - h, cx + w, cy + h, h, h, brush)
            brush.color = ColorUtils.blendARGB(host.currentTextColor, active, item.emphasis)
            brush.alpha = (255 * ease).roundToInt()
            canvas.drawText(item.label, cx, cy - (brush.ascent() + brush.descent()) / 2, brush)
        }
        canvas.restoreToCount(saved)
        if (moving) host.postInvalidateOnAnimation()
    }
}
