package io.github.wboat.mean.next.editor

import android.graphics.Paint
import android.text.Editable
import android.text.Layout
import android.text.NoCopySpan
import android.text.Spanned
import android.text.style.LineHeightSpan
import android.text.style.UpdateLayout

/** One character tracks the insertion site even when wrapping changes or earlier text moves. */
internal class InlineSpace(val pixels: Int) : LineHeightSpan, UpdateLayout, NoCopySpan {
    private var lastMetrics: Paint.FontMetricsInt? = null
    private var raisedDescent = 0
    private var raisedBottom = 0
    // StaticLayout consults all LineHeightSpans in the paragraph on *each* wrapped line.
    override fun chooseHeight(text: CharSequence, start: Int, end: Int, spanstartv: Int, v: Int, fm: Paint.FontMetricsInt) {
        // Some platform versions carry the previous line's metrics into the same font run.
        // Remove only the exact delta we added, never a neighbouring paragraph's own gap.
        if (fm === lastMetrics && fm.descent == raisedDescent && fm.bottom == raisedBottom) {
            fm.descent -= pixels
            fm.bottom -= pixels
        }
        lastMetrics = null
        val index = (text as? Spanned)?.getSpanStart(this) ?: return
        if (index !in start until end) return
        fm.descent += pixels
        fm.bottom += pixels
        lastMetrics = fm
        raisedDescent = fm.descent
        raisedBottom = fm.bottom
    }

    fun extra(text: Spanned, lines: Layout, line: Int): Int =
        if (text.getSpanStart(this) in lines.getLineStart(line) until lines.getLineEnd(line)) pixels else 0
}

/** LineHeightSpan is a WrapTogetherSpan. A document-wide span forces a full reflow on every edit. */
internal class ParagraphGaps {
    private class Gap(val pixels: Int) : LineHeightSpan, UpdateLayout, NoCopySpan {
        override fun chooseHeight(text: CharSequence, start: Int, end: Int, spanstartv: Int, v: Int, fm: Paint.FontMetricsInt) {
            if (end <= start || text[end - 1] != '\n') return
            fm.descent += pixels
            fm.bottom += pixels
        }
    }

    private var pixels = 0
    private var active = false

    fun configure(text: Editable, value: Int) {
        if (pixels == value) return
        pixels = value
        reset(text)
    }

    fun reset(text: Editable) {
        if (active) clear(text)
        if (pixels == 0 || text.length > MAX_LENGTH || text.count { it == '\n' } > MAX_BREAKS) return
        active = true
        update(text, 0, text.length)
    }

    fun update(text: Editable, at: Int, count: Int) {
        if (!active) return
        if (text.length > MAX_LENGTH) return clear(text)
        // A previously trailing newline can become an interior one and vice versa.
        val from = maxOf(0, at - 1)
        val limit = minOf(text.length, at + count + 1)
        for (span in text.getSpans(from, limit, Gap::class.java)) {
            val i = text.getSpanStart(span)
            if (text.getSpanEnd(span) != i + 1 || !isBreak(text, i)) text.removeSpan(span)
        }
        var remaining = -1
        for (i in from until limit) {
            if (!isBreak(text, i) || text.getSpans(i, i + 1, Gap::class.java).isNotEmpty()) continue
            if (remaining < 0) remaining = MAX_BREAKS - text.getSpans(0, text.length, Gap::class.java).size
            if (remaining-- <= 0) return clear(text)
            text.setSpan(Gap(pixels), i, i + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    private fun isBreak(text: CharSequence, i: Int) = i > 0 && i < text.lastIndex && text[i] == '\n' && text[i - 1] != '\n'

    private fun clear(text: Editable) {
        active = false
        for (span in text.getSpans(0, text.length, Gap::class.java)) text.removeSpan(span)
    }

    private companion object {
        const val MAX_LENGTH = 24_000
        const val MAX_BREAKS = 512
    }
}
