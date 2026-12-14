package io.github.wboat.mean.next.editor

import android.text.Spanned
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.view.inputmethod.TextAttribute

internal enum class InputSource { EXTERNAL, TYPING, PREEDIT, DELETE }

/** Classify operations before the IME can collapse the selection or replace its composing span. */
internal class PaperConnection(native: InputConnection, private val view: PaperEdit) :
    InputConnectionWrapper(native, false) {
    private var depth = 0
    private var closed = false

    override fun beginBatchEdit(): Boolean {
        if (closed || !super.beginBatchEdit()) return false
        depth++
        view.beginInputBatch()
        return true
    }

    override fun endBatchEdit(): Boolean {
        if (depth == 0) return false
        depth--
        return try { super.endBatchEdit() } finally { view.endInputBatch() }
    }

    override fun closeConnection() {
        if (closed) return
        closed = true
        view.cancelHandoff()
        try {
            super.closeConnection()
        } finally {
            repeat(depth) { view.endInputBatch() }
            depth = 0
        }
    }

    private fun commit(text: CharSequence, position: Int, edit: () -> Boolean): Boolean {
        if (closed) return false
        val direct = position == 1 && (text !is Spanned || text.getSpans(0, text.length, Any::class.java).none {
            text.getSpanFlags(it) and Spanned.SPAN_COMPOSING != 0
        })
        if (view.interceptCommit(text, direct)) return true
        return view.nativeEdit(InputSource.TYPING, edit)
    }

    override fun commitText(text: CharSequence, newCursorPosition: Int) =
        commit(text, newCursorPosition) { super.commitText(text, newCursorPosition) }

    override fun commitText(text: CharSequence, newCursorPosition: Int, textAttribute: TextAttribute?) =
        commit(text, newCursorPosition) { super.commitText(text, newCursorPosition, textAttribute) }

    override fun setComposingText(text: CharSequence, newCursorPosition: Int) =
        !closed && view.nativeEdit(InputSource.PREEDIT) { super.setComposingText(text, newCursorPosition) }

    override fun setComposingText(text: CharSequence, newCursorPosition: Int, textAttribute: TextAttribute?) =
        !closed && view.nativeEdit(InputSource.PREEDIT) { super.setComposingText(text, newCursorPosition, textAttribute) }

    override fun setComposingRegion(start: Int, end: Int) =
        !closed && view.nativeEdit(InputSource.PREEDIT) { super.setComposingRegion(start, end) }

    override fun setComposingRegion(start: Int, end: Int, textAttribute: TextAttribute?) =
        !closed && view.nativeEdit(InputSource.PREEDIT) { super.setComposingRegion(start, end, textAttribute) }

    override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
        if (closed) return false
        val at = view.selectionEnd
        val one = beforeLength == 1 || beforeLength == 2 && at >= 2 &&
            Character.isSurrogatePair(view.editableText[at - 2], view.editableText[at - 1])
        return one && afterLength == 0 && view.backspace() ||
            view.nativeEdit(InputSource.DELETE) { super.deleteSurroundingText(beforeLength, afterLength) }
    }

    override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int): Boolean {
        if (closed) return false
        return beforeLength == 1 && afterLength == 0 && view.backspace() ||
            view.nativeEdit(InputSource.DELETE) { super.deleteSurroundingTextInCodePoints(beforeLength, afterLength) }
    }

    // Some keyboards confirm the preedit simply by removing the composing span.
    override fun finishComposingText() = when {
        closed -> false
        !view.composing -> super.finishComposingText()
        else -> view.nativeEdit(InputSource.TYPING) { super.finishComposingText() }
    }
}
