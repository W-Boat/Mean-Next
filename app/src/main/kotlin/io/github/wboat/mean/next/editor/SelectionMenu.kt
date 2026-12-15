package io.github.wboat.mean.next.editor

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.view.View
import androidx.core.graphics.ColorUtils
import io.github.wboat.mean.next.ui.Mark
import io.github.wboat.mean.next.ui.drawGlyph
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/** Translate the entire cross at an edge. Never swap the meanings of its arms. */
internal class SelectionTargets(val x: Float, val y: Float, width: Float, height: Float, private val dp: Float) {
    class Target(val id: String, val label: String, val x: Float, val y: Float, var emphasis: Float = 0f)
    val items = ArrayList<Target>(4)

    init {
        if (width >= 220 * dp && height >= 168 * dp) {
            val base = x.coerceIn(110 * dp, width - 110 * dp)
            for (offset in intArrayOf(0, 28, -28, 44, -44, 60, -60)) {
                val cx = (base + offset * dp).coerceIn(110 * dp, width - 110 * dp)
                val cy = y.coerceIn(84 * dp, height - 84 * dp)
                items += Target("rewrite", "改写", cx, cy - 60 * dp)
                items += Target("continue", "续写", cx + 76 * dp, cy)
                items += Target("ask", "提问", cx, cy + 60 * dp)
                items += Target("copy", "复制", cx - 76 * dp, cy)
                if (items.none { nearFinger(it.x, it.y) }) break
                items.clear()
            }
        }
        if (items.isEmpty() && width >= 272 * dp && height >= 96 * dp) {
            val cx = x.coerceIn(136 * dp, width - 136 * dp)
            val cy = (y + (if (y < height / 2) 52 else -52) * dp).coerceIn(24 * dp, height - 24 * dp)
            items += Target("rewrite", "改写", cx - 102 * dp, cy)
            items += Target("continue", "续写", cx - 34 * dp, cy)
            items += Target("ask", "提问", cx + 34 * dp, cy)
            items += Target("copy", "复制", cx + 102 * dp, cy)
        }
    }

    private fun nearFinger(atX: Float, atY: Float): Boolean {
        val dx = atX - x
        val dy = atY - y
        return dx * dx + dy * dy < 24 * 24 * dp * dp
    }

    fun hit(atX: Float, atY: Float): Target? {
        if (nearFinger(atX, atY)) return null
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
    private val icon = RectF()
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
        return next?.id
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
        val progress = if (animate) min(1f, (now - started) / 175f) else 1f
        val ease = 1f - (1f - progress) * (1f - progress) * (1f - progress)
        val step = if (animate) ((now - frame) / 80f).coerceIn(0f, 1f) else 1f
        frame = now
        var moving = progress < 1f
        val saved = canvas.save()
        canvas.translate(host.scrollX.toFloat(), host.scrollY.toFloat())
        brush.color = ColorUtils.setAlphaComponent(accent, (40 * ease).roundToInt())
        canvas.drawPath(highlight, brush)
        val resting = ColorUtils.blendARGB(paper, host.currentTextColor, .08f)
        val active = if (ColorUtils.calculateLuminance(accent) > .179) Color.BLACK else Color.WHITE
        for (item in points.items) {
            val target = if (hovered == item) 1f else 0f
            item.emphasis += (target - item.emphasis).coerceIn(-step, step)
            if (item.emphasis != target) moving = true
            val scale = .96f + .04f * ease + .04f * item.emphasis
            val w = 32 * dp * scale
            val h = 19 * dp * scale
            // Unfold near the finger without moving hit targets, even against the edge of the screen.
            val reach = 6f * dp * (1f - ease)
            val cx = item.x + (points.x - item.x).coerceIn(-60 * dp, 60 * dp) * reach / (60 * dp)
            val cy = item.y + (points.y - item.y).coerceIn(-60 * dp, 60 * dp) * reach / (60 * dp)
            brush.color = ColorUtils.blendARGB(resting, accent, item.emphasis)
            brush.alpha = (255 * ease).roundToInt()
            canvas.drawRoundRect(cx - w, cy - h, cx + w, cy + h, h, h, brush)
            brush.color = ColorUtils.blendARGB(host.currentTextColor, active, item.emphasis)
            brush.alpha = (255 * ease).roundToInt()
            val mark = when (item.id) {
                "rewrite" -> Mark.REWRITE
                "continue" -> Mark.CONTINUE
                "ask" -> Mark.ASK
                else -> Mark.COPY
            }
            icon.set(cx - 26 * dp, cy - 8 * dp, cx - 10 * dp, cy + 8 * dp)
            drawGlyph(canvas, mark, icon, brush.color, rtl = host.layoutDirection == View.LAYOUT_DIRECTION_RTL)
            canvas.drawText(item.label, cx + 9 * dp, cy - (brush.ascent() + brush.descent()) / 2, brush)
        }
        canvas.restoreToCount(saved)
        if (moving) host.postInvalidateOnAnimation()
    }
}
