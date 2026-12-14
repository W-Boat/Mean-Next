package io.github.wboat.mean.next.tools

import android.content.ClipboardManager
import android.text.Editable
import android.text.TextWatcher
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.wboat.mean.next.R
import io.github.wboat.mean.next.editor.PaperEdit
import io.github.wboat.mean.next.text.Manuscript
import io.github.wboat.mean.next.text.Patch
import io.github.wboat.mean.next.ui.Route
import io.github.wboat.mean.next.ui.Studio

/** Only changes within the active field can shift later stops. No marker spans or draft text. */
internal class FillStops(edit: ToolEdit) {
    private var start = minOf(edit.anchor, edit.caret)
    private var end = maxOf(edit.anchor, edit.caret)
    private var delta = 0
    private val stops = edit.stops.iterator()
    fun inside(a: Int, b: Int) = a in start..end && b in start..end
    fun change(at: Int, removed: Int, inserted: Int): Boolean {
        if (!inside(at, at + removed)) return false
        delta += inserted - removed
        end += inserted - removed
        return true
    }
    fun hasNext() = stops.hasNext()
    fun advance(): Int {
        start = stops.next() + delta
        end = start
        return start
    }
}

internal enum class Direction { LEFT, RIGHT, UP, DOWN }

/** Resolve the native selection at dispatch, never from a composition-time snapshot. */
internal class ToolHost(
    private val s: Studio, private val m: Manuscript, private val view: () -> PaperEdit?,
    private val applyPatch: (Patch) -> Unit,
) {
    private var fields by mutableStateOf<FillStops?>(null)
    val filling get() = fields != null
    private var watched: PaperEdit? = null
    private val watcher = object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) = Unit
        override fun afterTextChanged(s: Editable) = Unit
        override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {
            // Do not mutate TextView's observer list during dispatch.
            if (fields?.change(start, before, count) == false) {
                fields = null
                watched?.post { if (fields == null) clearFields() }
            }
        }
    }

    fun clearFields() {
        watched?.removeTextChangedListener(watcher)
        watched = null
        fields = null
    }

    fun next(): Boolean {
        val path = fields ?: return false
        val paper = ready() ?: return false
        if (watched !== paper || !path.inside(m.start, m.end)) {
            clearFields()
            return false
        }
        val at = path.advance()
        if (!path.hasNext()) clearFields()
        if (at !in 0..m.length) return false
        paper.select(at)
        return true
    }

    fun ready(): PaperEdit? {
        if (s.blocked || s.book !== m || s.route != Route.PAPER || s.inlineVisible || s.expanded) return null
        val paper = view()?.takeIf { it.isAttachedToWindow } ?: return null
        if (paper.composing || s.typing || !m.hasCompleteUtf16 || paper.length() != m.length ||
            paper.selectionStart < 0 || paper.selectionEnd < 0) {
            s.message = paper.context.getString(R.string.tool_composing)
            return null
        }
        paper.flushHash()
        if (paper !== view() || paper.composing || s.typing || paper.length() != m.length ||
            paper.selectionStart !in 0..m.length || paper.selectionEnd !in 0..m.length || s.inlineVisible) return null
        s.select(paper.selectionStart, paper.selectionEnd)
        return paper
    }

    private fun PaperEdit.select(a: Int, b: Int = a) {
        s.select(a, b)
        setSelection(m.start, m.end)
        bringPointIntoView(m.end)
    }

    private var column: Float? = null
    fun beginDrag() { column = null }

    fun step(direction: Direction, extend: Boolean = false) {
        val paper = ready() ?: return
        val layout = paper.layout?.takeIf { it.lineCount > 0 && it.getLineEnd(it.lineCount - 1) == m.length } ?: return
        val vertical = direction == Direction.UP || direction == Direction.DOWN
        if (!vertical) column = null
        val next = when {
            !extend && m.start != m.end && !vertical ->
                if (direction == Direction.RIGHT) maxOf(m.start, m.end) else minOf(m.start, m.end)
            direction == Direction.RIGHT -> layout.getOffsetToRightOf(m.end)
            direction == Direction.LEFT -> layout.getOffsetToLeftOf(m.end)
            else -> {
                val line = layout.getLineForOffset(m.end) + if (direction == Direction.UP) -1 else 1
                if (line !in 0 until layout.lineCount) return
                val x = column ?: layout.getPrimaryHorizontal(m.end).also { column = it }
                layout.getOffsetForHorizontal(line, x)
            }
        }
        if (next in 0..m.length) paper.select(if (extend) m.start else next, next)
    }

    private fun PaperEdit.commit(edit: ToolEdit) {
        val patch = s.replace(edit.from, edit.to, edit.text, edit.anchor, edit.caret, edit.ink)
        if (patch != null) applyPatch(patch)
        else if (edit.text.length == edit.to - edit.from && m.slice(edit.from, edit.to) == edit.text) {
            select(edit.anchor, edit.caret)
        } else return
        if (edit.stops.isNotEmpty()) {
            fields = FillStops(edit)
            watched = this
            addTextChangedListener(watcher)
        }
    }

    fun run(key: ToolKey) {
        val paper = ready() ?: return
        fun block() = Paragraphs(paper.editableText, m)
        if (key.template || key.command == Command.UNDO || key.command == Command.REDO) clearFields()
        when (key.command) {
            null -> when {
                key.linePrefix -> paper.commit(block().format(key))
                key.right.isEmpty() && !key.template -> s.insertSymbol(key.left)?.let(applyPatch)
                else -> paper.commit(m.insert(key))
            }
            Command.UNDO -> s.undo()?.let(applyPatch)
            Command.REDO -> s.redo()?.let(applyPatch)
            Command.FIRST -> paper.select(0)
            Command.LAST -> paper.select(m.length)
            Command.LEFT -> step(Direction.LEFT)
            Command.RIGHT, Command.DRAG -> step(Direction.RIGHT)
            Command.EXTEND_LEFT -> step(Direction.LEFT, true)
            Command.EXTEND_RIGHT -> step(Direction.RIGHT, true)
            Command.ALL -> paper.select(0, m.length)
            Command.COLLAPSE -> paper.select(m.end)
            Command.LINE_START -> paper.select(block().start)
            Command.LINE_END -> paper.select(block().end)
            Command.PARAGRAPH -> block().let { paper.select(it.start, it.end) }
            Command.INDENT, Command.OUTDENT -> paper.commit(block().format(key))
            Command.DELETE -> paper.commit(block().delete())
            Command.RAISE, Command.LOWER -> block().move(key.command == Command.RAISE)?.let { paper.commit(it) }
            Command.COPY -> s.copyText()
            Command.PASTE -> paste(paper)
            Command.FIND -> s.openDesk("find")
            Command.FORMAT -> s.openDesk("format")
            Command.KEYBOARD -> Unit
        }
    }

    private fun paste(paper: PaperEdit) {
        // Called only by an explicit paste action. Never resolve clipboard URIs or intents.
        val text = try {
            val manager = paper.context.getSystemService(ClipboardManager::class.java)
            manager?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
        } catch (_: RuntimeException) {
            s.message = paper.context.getString(R.string.tool_clip_failed)
            return
        }
        if (text.isNullOrEmpty()) s.message = paper.context.getString(R.string.tool_clip_empty)
        else s.pasteText(text)
    }
}
