package io.github.wboat.mean.next.markup

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.text.Layout
import android.text.NoCopySpan
import android.text.TextPaint
import android.text.style.CharacterStyle
import android.text.style.LeadingMarginSpan
import android.text.style.MetricAffectingSpan
import android.text.style.UpdateAppearance
import kotlin.math.roundToInt

/** Private to the paper. Never add a URLSpan, ReplacementSpan or a parcelable clipboard style. */
internal interface PaperSpan : NoCopySpan

internal data class Palette(val ink: Int, val ai: Int, val muted: Int, val em: Float, val density: Float,
                            val markAi: Boolean = false) {
    fun wash(alpha: Int) = (ink and 0xffffff) or (alpha shl 24)

    fun span(mark: Mark): PaperSpan = when (mark.kind) {
        Kind.QUOTE, Kind.LIST, Kind.RULE, Kind.BLOCK -> Paragraph(mark.kind, mark.value, this)
        Kind.CODE, Kind.TABLE, Kind.HEADING, Kind.BOLD, Kind.ITALIC, Kind.TASK ->
            Font(mark.kind, mark.value, this)
        else -> Detail(mark.kind, this)
    }
}

private class Detail(private val kind: Kind, private val palette: Palette) : CharacterStyle(), UpdateAppearance, PaperSpan {
    override fun updateDrawState(tp: TextPaint) {
        when (kind) {
            Kind.AI -> {
                tp.color = palette.ai
                if (palette.markAi || palette.ai == palette.ink || palette.ai == palette.muted) tp.isUnderlineText = true
            }
            Kind.SYNTAX -> tp.color = palette.muted
            Kind.LINK -> tp.isUnderlineText = true
            Kind.STRIKE -> tp.isStrikeThruText = true
            Kind.CELL -> tp.bgColor = palette.wash(16)
            else -> Unit
        }
    }
}

private open class Font(protected val kind: Kind, protected val value: Int, protected val palette: Palette) :
    MetricAffectingSpan(), PaperSpan {
    override fun updateMeasureState(tp: TextPaint) {
        when (kind) {
            Kind.HEADING -> {
                tp.textSize *= headingScale(value)
                tp.isFakeBoldText = true
            }
            Kind.BOLD, Kind.TASK -> tp.isFakeBoldText = true
            Kind.ITALIC -> tp.textSkewX = -.22f
            Kind.CODE, Kind.BLOCK, Kind.TABLE -> {
                tp.typeface = Typeface.MONOSPACE
                tp.textSize *= if (kind == Kind.TABLE) .94f else .9f
            }
            else -> Unit
        }
    }

    override fun updateDrawState(tp: TextPaint) {
        updateMeasureState(tp)
        if (kind == Kind.CODE || kind == Kind.TASK) tp.bgColor = palette.wash(if (value == 1) 38 else 22)
    }

}

private val scales = floatArrayOf(1.56f, 1.4f, 1.28f, 1.18f, 1.1f, 1.03f)
internal fun headingScale(level: Int) = scales[level - 1]

/** One span per logical paragraph. Wrapped lines keep the gutter without inserting any text. */
private class Paragraph(kind: Kind, value: Int, palette: Palette) : Font(kind, value, palette), LeadingMarginSpan {
    override fun getLeadingMargin(first: Boolean): Int = when (kind) {
        Kind.QUOTE -> (palette.em * .52f * value).roundToInt()
        Kind.LIST -> if (first) 0 else (palette.em * .57f * value).roundToInt()
        Kind.BLOCK -> (palette.em * .6f).roundToInt()
        else -> 0
    }

    override fun drawLeadingMargin(
        c: Canvas, p: Paint, x: Int, dir: Int, top: Int, baseline: Int, bottom: Int,
        text: CharSequence, start: Int, end: Int, first: Boolean, layout: Layout,
    ) {
        if (kind == Kind.LIST) return
        val previousColor = p.color
        val previousStyle = p.style
        p.style = Paint.Style.FILL
        val dp = palette.density
        // Inline answers can add a large amount of space below a line. Leave that space clear.
        val lower = minOf(bottom.toFloat(), baseline + palette.em * .62f)
        when (kind) {
            Kind.BLOCK -> {
                p.color = palette.wash(20)
                c.drawRect(0f, top.toFloat(), layout.width.toFloat(), lower, p)
            }
            Kind.QUOTE -> {
                p.color = palette.muted
                repeat(value) { level ->
                    val bar = x + dir * (dp + level * palette.em * .52f)
                    c.drawRect(bar - dp, top.toFloat(), bar + dp, lower, p)
                }
            }
            Kind.RULE -> if (first) {
                p.color = palette.wash(72)
                val y = baseline - palette.em * .32f
                val line = layout.getLineForOffset(start)
                val left = if (dir > 0) layout.getLineRight(line) + palette.em * .4f else 0f
                val right = if (dir > 0) layout.width.toFloat() else layout.getLineLeft(line) - palette.em * .4f
                if (right > left) c.drawRect(left, y, right, y + dp, p)
            }
            else -> Unit
        }
        p.style = previousStyle
        p.color = previousColor
    }
}
