package io.github.wboat.mean.next.editor

import android.text.Spanned
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.view.inputmethod.TextAttribute

internal enum class InputSource { EXTERNAL, TYPING, PREEDIT, DELETE }

/** Classify operations before the IME can collapse the selection or replace its composing span. */
internal class PaperConnection(native: InputConnection, private val view: PaperEdit) :
    InputConnectionWrapper(native, false) {

    private fun commit(text: CharSequence, position: Int, edit: () -> Boolean): Boolean {
        if (position == 1 && text.length == 1 && text[0] == '@' &&
            (text !is Spanned || text.getSpans(0, 1, Any::class.java).none {
                text.getSpanFlags(it) and Spanned.SPAN_COMPOSING != 0
            }) && view.tryWake()
        ) return true
        return view.nativeEdit(InputSource.TYPING, edit)
    }

    override fun commitText(text: CharSequence, newCursorPosition: Int) =
        commit(text, newCursorPosition) { super.commitText(text, newCursorPosition) }

    override fun commitText(text: CharSequence, newCursorPosition: Int, textAttribute: TextAttribute?) =
        commit(text, newCursorPosition) { super.commitText(text, newCursorPosition, textAttribute) }

    override fun setComposingText(text: CharSequence, newCursorPosition: Int) =
        view.nativeEdit(InputSource.PREEDIT) { super.setComposingText(text, newCursorPosition) }

    override fun setComposingText(text: CharSequence, newCursorPosition: Int, textAttribute: TextAttribute?) =
        view.nativeEdit(InputSource.PREEDIT) { super.setComposingText(text, newCursorPosition, textAttribute) }

    override fun deleteSurroundingText(beforeLength: Int, afterLength: Int) =
        view.nativeEdit(InputSource.DELETE) { super.deleteSurroundingText(beforeLength, afterLength) }

    override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int) =
        view.nativeEdit(InputSource.DELETE) { super.deleteSurroundingTextInCodePoints(beforeLength, afterLength) }

    // Some keyboards confirm the preedit simply by removing the composing span.
    override fun finishComposingText() = view.nativeEdit(InputSource.TYPING) { super.finishComposingText() }
}
