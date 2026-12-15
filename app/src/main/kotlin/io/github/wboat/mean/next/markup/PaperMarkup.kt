package io.github.wboat.mean.next.markup

import android.text.Editable
import android.text.Spanned
import android.text.TextUtils
import android.text.TextWatcher
import android.view.View
import android.view.ViewTreeObserver
import android.view.inputmethod.BaseInputConnection
import android.widget.EditText
import io.github.wboat.mean.next.editor.PaperEdit
import io.github.wboat.mean.next.text.InkRange

/** View-local rendering only. The EditText owns its Editable, selection, composition and scrolling. */
internal class PaperMarkup(private val host: EditText) : TextWatcher, View.OnAttachStateChangeListener,
    ViewTreeObserver.OnPreDrawListener {
    private val parser = Markdown()
    private val fences = FenceIndex()
    private var enabled = false
    private var ink: List<InkRange> = emptyList()
    private var palette: Palette? = null
    private var appliedPalette: Palette? = null
    private var buffer: Editable? = null
    private val applied = mutableMapOf<PaperSpan, Mark>()
    private var dirty = true
    private var disposed = false
    private var editing = false
    private var drawing = false
    private var from = 0
    private var to = 0
    private var cursor = -1
    private var anchor = -1

    init {
        host.addTextChangedListener(this)
        host.addOnAttachStateChangeListener(this)
        if (host.isAttachedToWindow) onViewAttachedToWindow(host)
    }

    /** [ink] is the manuscript's immutable, sorted and coalesced list of half-open ranges. */
    fun renderStyle(markdown: Boolean, ink: List<InkRange>, aiColor: Int, muted: Int) {
        if (disposed) return
        val next = Palette(host.currentTextColor, aiColor, muted, host.textSize, host.resources.displayMetrics.density, markAi)
        if (enabled != markdown || this.ink !== ink || palette != next) dirty = true
        enabled = markdown
        this.ink = ink
        palette = next
        refresh()
    }

    override fun onViewAttachedToWindow(v: View) {
        v.viewTreeObserver.addOnPreDrawListener(this)
        dirty = true
    }

    override fun onViewDetachedFromWindow(v: View) {
        v.viewTreeObserver.removeOnPreDrawListener(this)
    }

    fun dispose() {
        if (disposed) return
        disposed = true
        host.removeTextChangedListener(this)
        host.removeOnAttachStateChangeListener(this)
        if (host.isAttachedToWindow) onViewDetachedFromWindow(host)
        for (span in applied.keys) buffer?.removeSpan(span)
        applied.clear()
        parser.clear()
        ink = emptyList()
        buffer = null
    }

    override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) { editing = true }

    override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {
        fences.invalidate(start)
        dirty = true
    }

    // In particular, don't apply spans while an IME removes and reinstalls its composing marker.
    override fun afterTextChanged(s: Editable) { editing = false }

    override fun onPreDraw(): Boolean {
        refresh()
        return true
    }

    private val markAi get() = (host as? PaperEdit)?.decoration?.markAi == true

    private fun refresh() {
        var colors = palette ?: return
        if (colors.markAi != markAi) {
            colors = colors.copy(markAi = markAi)
            palette = colors
            dirty = true
        }
        if (disposed || editing || drawing) return
        val text = host.editableText
        if (BaseInputConnection.getComposingSpanStart(text) >= 0) {
            dirty = true
            return
        }
        if (buffer !== text) {
            applied.clear()
            parser.clear()
            fences.invalidate(0)
            buffer = text
            dirty = true
        }
        val caret = if (enabled && host.isFocused) host.selectionEnd else -1
        val selection = if (caret >= 0) host.selectionStart else -1
        val layout = host.layout?.takeIf { it.lineCount > 0 && host.height > 0 }
        // Avoid styling hundreds of paragraphs at the top before a restored viewport is known.
        if (layout == null && text.length > INITIAL) return
        val first = layout?.getLineForVertical(host.scrollY) ?: 0
        val last = layout?.getLineForVertical(host.scrollY + host.height) ?: 0
        val visibleStart = layout?.getLineStart(first)?.coerceIn(0, text.length) ?: 0
        val visibleEnd = layout?.getLineEnd(last)?.coerceIn(visibleStart, text.length) ?: text.length
        if (!dirty && cursor == caret && anchor == selection && visibleStart >= from && visibleEnd <= to) return

        drawing = true
        try {
            dirty = false
            cursor = caret
            anchor = selection
            // A small overscan keeps the same spans through normal scroll and measurement changes.
            from = if (layout != null) layout.getLineStart(maxOf(0, first - 4)).coerceIn(maxOf(0, visibleStart - PAD), visibleStart)
                else 0
            to = if (layout != null) layout.getLineEnd(minOf(layout.lineCount - 1, last + 4))
                .coerceIn(visibleEnd, minOf(text.length, visibleEnd + PAD)) else visibleEnd
            val lower = maxOf(0, from - PAD)
            val upper = minOf(text.length, to + PAD)
            while (from > lower && text[from - 1] != '\n') from--
            while (to in 1 until upper && text[to - 1] != '\n') to++
            to = minOf(to, maxOf(visibleEnd, from + LIMIT))
            if (from > 0 && from < text.length && text[from].isLowSurrogate()) from--
            if (to < text.length && to > 0 && text[to - 1].isHighSurrogate()) to++

            val desired = LinkedHashSet<Mark>()
            addInk(desired, from, to)
            if (enabled && to > from) {
                val prefix = fences.before(text, from)
                if (prefix == null) {
                    dirty = true
                    host.postInvalidateOnAnimation()
                } else {
                    var lastOffset = minOf(to, from + LIMIT)
                    if (lastOffset < to && text[lastOffset - 1].isHighSurrogate()) lastOffset++
                    val window = TextUtils.substring(text, from, lastOffset)
                    for (local in parser.parse(window, prefix, caret - from, selection - from)) {
                        val mark = local.copy(start = local.start + from, end = local.end + from)
                        if (mark.kind != Kind.SYNTAX) desired += mark
                        else if (mark.value != KEEP_MARKER) {
                            // Independent of author colour. A zero-advance run retains the original
                            // UTF-16 positions for selection, the IME, Markdown export and undo.
                            desired += mark
                        } else addMuted(desired, mark)
                    }
                }
            }
            reconcile(text, colors, desired)
        } finally {
            drawing = false
        }
    }

    /** Binary search keeps even heavily interleaved authorship local to this screen. */
    private inline fun overlaps(start: Int, end: Int, visit: (InkRange) -> Unit) {
        var low = 0
        var high = ink.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (ink[mid].end <= start) low = mid + 1 else high = mid
        }
        while (low < ink.size && ink[low].start < end) visit(ink[low++])
    }

    private fun addInk(desired: MutableSet<Mark>, start: Int, end: Int) {
        overlaps(start, end) { range ->
            val a = maxOf(start, range.start)
            val b = minOf(end, range.end)
            if (a < b) desired += Mark(a, b, Kind.AI)
        }
    }

    /** Syntax and provenance never compete for the same foreground, regardless of span ordering. */
    private fun addMuted(desired: MutableSet<Mark>, mark: Mark) {
        var start = mark.start
        overlaps(start, mark.end) { range ->
            if (start < range.start) desired += mark.copy(start = start, end = range.start)
            start = range.end
        }
        if (start < mark.end) desired += mark.copy(start = start)
    }

    /** Android already moved most spans with the edit. Reuse them at their actual new offsets. */
    private fun reconcile(text: Editable, colors: Palette, desired: MutableSet<Mark>) {
        val iterator = applied.iterator()
        while (iterator.hasNext()) {
            val (span, mark) = iterator.next()
            val start = text.getSpanStart(span)
            val end = text.getSpanEnd(span)
            if (colors == appliedPalette && start >= 0 && desired.remove(mark.copy(start = start, end = end))) continue
            iterator.remove()
            if (start >= 0) text.removeSpan(span)
        }
        appliedPalette = colors
        for (mark in desired) {
            val span = colors.span(mark)
            text.setSpan(span, mark.start, mark.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            applied[span] = mark
        }
    }

    private companion object {
        const val INITIAL = 1536
        const val PAD = 512
        const val LIMIT = 8192
    }
}
