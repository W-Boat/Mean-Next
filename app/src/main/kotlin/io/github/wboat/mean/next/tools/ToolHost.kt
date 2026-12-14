package io.github.wboat.mean.next.tools

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.os.PersistableBundle
import io.github.wboat.mean.next.editor.PaperEdit
import io.github.wboat.mean.next.text.Manuscript
import io.github.wboat.mean.next.text.Patch
import io.github.wboat.mean.next.ui.Route
import io.github.wboat.mean.next.ui.Studio

/** Resolve the native selection at dispatch, never from a composition-time snapshot. */
internal class ToolHost(
    private val s: Studio, private val m: Manuscript, private val view: () -> PaperEdit?,
    private val applyPatch: (Patch) -> Unit,
) {
    fun ready(): PaperEdit? {
        if (s.blocked || s.book !== m || s.route != Route.PAPER || s.inlineVisible || s.expanded) return null
        val paper = view()?.takeIf { it.isAttachedToWindow } ?: return null
        if (paper.composing || s.typing || !m.hasCompleteUtf16 || paper.length() != m.length ||
            paper.selectionStart < 0 || paper.selectionEnd < 0) {
            s.message = "请先完成当前输入。"
            return null
        }
        // An intervening toolbar action resolves a pending typed # as literal text.
        // Do so before reading the selection or creating a patch, which cancels the timer.
        paper.flushHash()
        s.select(paper.selectionStart, paper.selectionEnd)
        return paper
    }

    private fun PaperEdit.select(a: Int, b: Int = a) {
        s.select(a, b)
        setSelection(m.start, m.end)
        bringPointIntoView(m.end)
    }

    fun selectedQuery(): String {
        val from = minOf(m.start, m.end)
        val to = maxOf(m.start, m.end)
        return if (to - from in 1..256) m.slice(from, to).takeUnless { '\n' in it || '\r' in it }.orEmpty() else ""
    }

    fun find(query: String, backwards: Boolean) {
        val paper = ready() ?: return
        val at = m.findMatch(query, backwards)
        if (at == null) s.message = "本篇没有找到这段文字。" else {
            s.message = ""
            paper.select(at, at + query.length)
        }
    }

    fun step(right: Boolean, extend: Boolean = false) {
        val paper = ready() ?: return
        val layout = paper.layout ?: return
        val next = when {
            !extend && m.start != m.end -> if (right) maxOf(m.start, m.end) else minOf(m.start, m.end)
            right -> layout.getOffsetToRightOf(m.end)
            else -> layout.getOffsetToLeftOf(m.end)
        }
        if (next in 0..m.length) paper.select(if (extend) m.start else next, next)
    }

    private fun PaperEdit.commit(edit: ToolEdit) {
        val patch = s.replace(edit.from, edit.to, edit.text, edit.anchor, edit.caret, edit.ink)
        if (patch != null) applyPatch(patch)
        else if (edit.text.length == edit.to - edit.from && m.slice(edit.from, edit.to) == edit.text) {
            // Moving between identical paragraphs may change only the cursor.
            select(edit.anchor, edit.caret)
        }
    }

    fun run(key: ToolKey) {
        val paper = ready() ?: return
        fun block() = Paragraphs(paper.editableText, m)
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
            Command.LEFT -> step(false)
            Command.RIGHT, Command.DRAG -> step(true)
            Command.EXTEND_LEFT -> step(false, true)
            Command.EXTEND_RIGHT -> step(true, true)
            Command.ALL -> paper.select(0, m.length)
            Command.COLLAPSE -> paper.select(m.end)
            Command.LINE_START -> paper.select(block().start)
            Command.LINE_END -> paper.select(block().end)
            Command.PARAGRAPH -> block().let { paper.select(it.start, it.end) }
            Command.INDENT, Command.OUTDENT, Command.FORMAT -> paper.commit(block().format(key))
            Command.DELETE -> paper.commit(block().delete())
            Command.RAISE, Command.LOWER -> block().move(key.command == Command.RAISE)?.let { paper.commit(it) }
            Command.COPY, Command.PASTE -> clipboard(paper, key.command == Command.COPY)
            Command.FIND, Command.KEYBOARD -> Unit // handled by the panel
        }
    }

    private fun clipboard(paper: PaperEdit, copy: Boolean) {
        try {
            val manager = paper.context.getSystemService(ClipboardManager::class.java) ?: return
            val from = minOf(m.start, m.end)
            val to = maxOf(m.start, m.end)
            if (copy) {
                if (from == to) { s.message = "请先选中要复制的文字。"; return }
                val clip = ClipData.newPlainText("Mean", m.slice(from, to))
                if (s.privatePaper) clip.description.extras = PersistableBundle().apply {
                    putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                }
                manager.setPrimaryClip(clip)
            } else {
                // Only accept a text payload. Never dereference a URI or launch an intent.
                val text = manager.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
                if (text.isNullOrEmpty()) { s.message = "剪贴板里没有可粘贴的文字。"; return }
                paper.commit(ToolEdit(from, to, text, from + text.length, from + text.length))
            }
        } catch (_: RuntimeException) {
            s.message = if (copy) "无法复制这段文字。" else "无法读取剪贴板。"
        }
    }
}
