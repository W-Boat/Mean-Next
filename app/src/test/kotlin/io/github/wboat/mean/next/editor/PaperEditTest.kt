package io.github.wboat.mean.next.editor

import android.content.ClipData
import android.content.ClipboardManager
import android.text.style.LineHeightSpan
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PaperEditTest {
    private fun editor() = PaperEdit(ApplicationProvider.getApplicationContext())

    @Test fun loadAndPatchAreSilentAndUserEditsReportOnlyUtf16Delta() {
        val view = editor()
        val edits = mutableListOf<Triple<Int, Int, String>>()
        val selections = mutableListOf<Pair<Int, Int>>()
        view.changed = { i, removed, text -> edits += Triple(i, removed, text) }
        view.selected = { a, b -> selections += a to b }
        view.load("春🌱风", 1, 3)
        val buffer = view.editableText
        view.patch(0, 1, "三月", 4, 2)
        assertSame(buffer, view.editableText)
        assertEquals(4, view.selectionStart)
        assertEquals(2, view.selectionEnd)
        assertFalse(view.isFocused)
        assertTrue(edits.isEmpty())
        assertTrue(selections.isEmpty())
        buffer.replace(2, 4, "春")
        assertEquals(listOf(Triple(2, 2, "春")), edits)
        assertEquals("三月春风", buffer.toString())
    }

    @Test fun compositionGroupsTheCommitAndReportsSpanOnlyFinish() {
        val view = editor()
        view.load("", 0, 0)
        val input = checkNotNull(view.onCreateInputConnection(EditorInfo()))
        val events = mutableListOf<String>()
        view.compositionChanged = { events += if (it) "begin" else "end" }
        view.changed = { _, _, added -> events += added }
        input.setComposingText("n", 1)
        input.setComposingText("ni", 1)
        assertTrue(view.composing)
        input.commitText("你", 1)
        assertEquals(listOf("begin", "n", "ni", "你", "end"), events)
        events.clear()
        input.beginBatchEdit()
        input.setComposingRegion(0, 1)
        input.finishComposingText()
        assertTrue(view.composing)
        assertEquals(listOf("begin"), events)
        input.endBatchEdit()
        assertFalse(view.composing)
        assertEquals(listOf("begin", "end"), events)
    }

    @Test fun patchBeforePreeditPreservesImeReplacementRange() {
        val view = editor()
        view.load("山上", 2, 2)
        val input = checkNotNull(view.onCreateInputConnection(EditorInfo()))
        input.setComposingText("you", 1)
        view.patch(0, 1, "小山", 6, 6)
        assertTrue(view.composing)
        input.commitText("有", 1)
        assertEquals("小山上有", view.editableText.toString())
    }

    @Test fun committedAtLeavesOriginalSelectionAndNeverPublishesADelta() {
        val view = editor()
        val original = "春🌱风"
        view.load(original, 3, 1)
        val input = checkNotNull(view.onCreateInputConnection(EditorInfo()))
        val wakes = mutableListOf<Pair<Int, Int>>()
        view.wakeRequested = { wakes += view.selectionStart to view.selectionEnd }
        view.changed = { _, _, _ -> error("Wake leaked into the manuscript") }
        view.selected = { _, _ -> error("Wake collapsed the selection") }
        assertTrue(input.commitText("@", 1))
        assertTrue(input.commitText("@", 1, null))
        assertTrue(view.onKeyDown(KeyEvent.KEYCODE_AT, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_AT)))
        assertEquals(List(3) { 3 to 1 }, wakes)
        assertEquals(original, view.editableText.toString())
    }

    @Test fun literalAtPreeditBulkAndExternalChangesDoNotWake() {
        val view = editor()
        view.load("", 0, 0)
        val input = checkNotNull(view.onCreateInputConnection(EditorInfo()))
        view.wakeRequested = { error("Unexpected wake") }
        view.literalAt = true
        input.commitText("@", 1)
        view.literalAt = false
        input.commitText("\n", 1)
        input.setComposingText("@", 1)
        input.finishComposingText()
        input.commitText("\n", 1)
        input.setComposingText("a", 1, null)
        input.commitText("@", 1)
        input.commitText("\n", 1)
        input.commitText("@多字", 1)
        view.editableText.append("\n").append("@")
        assertEquals("@\n@\n@\n@多字\n@", view.editableText.toString())
    }

    @Test fun manualAndCommitCallbacksPreserveTheUndoSelection() {
        val view = editor()
        view.load("初稿", 2, 0)
        val input = checkNotNull(view.onCreateInputConnection(EditorInfo()))
        val events = mutableListOf<String>()
        view.selected = { a, b -> events += "select $a $b" }
        view.manualInput = { events += "manual $it" }
        view.changed = { i, n, value -> events += "edit $i $n $value" }
        input.commitText("风", 1)
        assertEquals(listOf("manual true", "edit 0 2 风", "select 1 1"), events)
        events.clear()
        input.setComposingText("yu", 1)
        input.commitText("雨", 1)
        assertEquals(listOf("manual true", "edit 1 0 yu", "manual true", "edit 1 2 雨"),
            events.filterNot { it.startsWith("select") })
        events.clear()
        view.patch(0, 1, "春", 2, 2)
        assertEquals(listOf("manual false"), events)
    }

    @Test fun pasteIsLiteralAndIsolatedFromTypingAndUserMovement() {
        val view = editor()
        view.load("", 0, 0)
        val input = checkNotNull(view.onCreateInputConnection(EditorInfo()))
        view.wakeRequested = { error("Pasted at sign woke the companion") }
        val events = mutableListOf<String>()
        view.boundary = { events += "break" }
        view.manualInput = { events += if (it) "hand" else "external" }
        view.changed = { _, _, value -> events += value }
        val clipboard = checkNotNull(view.context.getSystemService(ClipboardManager::class.java))
        clipboard.setPrimaryClip(ClipData.newPlainText("test", "@"))
        view.onTextContextMenuItem(android.R.id.paste)
        assertEquals(listOf("break", "external", "@", "break"), events)
        events.clear()
        input.commitText("风", 1)
        input.commitText("雨", 1)
        input.commitText("\n", 1)
        assertEquals(listOf("hand", "风", "hand", "雨", "break", "hand", "\n", "break"), events)
        events.clear()
        view.setSelection(1)
        assertEquals(listOf("break"), events)
    }

    @Test fun keyboardAndSystemUndoRedoUseTheSameCallbacks() {
        val view = editor()
        val events = mutableListOf<String>()
        view.undoRequested = { events += "undo" }
        view.redoRequested = { events += "redo" }
        view.askRequested = { events += "ask" }
        fun key(code: Int, modifiers: Int) {
            assertTrue(view.onKeyShortcut(code, KeyEvent(0, 0, KeyEvent.ACTION_DOWN, code, 0, modifiers)))
        }
        key(KeyEvent.KEYCODE_Z, KeyEvent.META_CTRL_ON)
        key(KeyEvent.KEYCODE_Z, KeyEvent.META_CTRL_ON or KeyEvent.META_SHIFT_ON)
        key(KeyEvent.KEYCODE_Y, KeyEvent.META_CTRL_ON)
        view.onTextContextMenuItem(android.R.id.redo)
        key(KeyEvent.KEYCODE_J, KeyEvent.META_ALT_ON)
        assertEquals(listOf("undo", "redo", "redo", "redo", "ask"), events)
    }

    @Test fun deletionAcrossHardBreaksAndEarlierFenceEditsAreObserved() {
        val view = editor()
        val code = "```\n正文。\n"
        view.load(code, code.length, code.length)
        assertFalse(view.allowsCompanion())
        view.patch(0, 3, "", code.length - 3, code.length - 3)
        assertTrue(view.allowsCompanion())
        val input = checkNotNull(view.onCreateInputConnection(EditorInfo()))
        val events = mutableListOf<String>()
        view.boundary = { events += "break" }
        view.manualInput = { events += "manual $it" }
        view.changed = { _, n, _ -> events += "delete $n" }
        input.deleteSurroundingText(1, 0)
        input.deleteSurroundingTextInCodePoints(1, 0)
        assertEquals(listOf("break", "manual false", "delete 1", "break", "manual false", "delete 1"), events)
        assertEquals("\n正文", view.editableText.toString())
    }

    @Test fun paragraphGapAffectsInteriorNewlinesOnlyAndNeverChangesText() {
        val view = editor()
        val value = "春\n秋\n"
        view.load(value, 3, 0)
        view.changed = { _, _, _ -> error("Visual spacing produced a text delta") }
        fun gaps() = view.editableText.getSpans(0, view.length(), LineHeightSpan::class.java)
        view.paragraphGap(8)
        assertEquals(1, view.editableText.getSpanStart(gaps().single()))
        assertEquals(value, view.editableText.toString())
        assertEquals(3 to 0, view.selectionStart to view.selectionEnd)
        view.patch(4, 0, "冬", 5, 5)
        assertEquals(2, gaps().size)
        view.patch(4, 1, "", 4, 4)
        assertEquals(1, gaps().size)
        view.paragraphGap(0)
        assertTrue(gaps().isEmpty())
        view.paragraphGap(8)
        view.load("春\n".repeat(520), 0, 0)
        assertTrue(gaps().isEmpty())
        view.load("春".repeat(24_000) + "\n秋", 0, 0)
        assertTrue(gaps().isEmpty())
    }

    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun temporarySpaceAddsHeightOnlyBelowTheWrappedAnchorAndPreservesPreedit() {
        val view = editor()
        view.layoutParams = android.view.ViewGroup.LayoutParams(180, 420)
        val value = "正文与折行".repeat(30) + "\n第二段"
        view.load(value, 0, 0)
        fun measure() {
            fun exact(n: Int) = View.MeasureSpec.makeMeasureSpec(n, View.MeasureSpec.EXACTLY)
            view.measure(exact(180), exact(420))
            view.layout(0, 0, 180, 420)
        }
        measure()
        val at = checkNotNull(view.layout).getLineStart(1)
        view.setSelection(at)
        val input = checkNotNull(view.onCreateInputConnection(EditorInfo()))
        input.setComposingRegion(at, at + 1)
        val buffer = view.editableText
        view.changed = { _, _, _ -> error("spacing wrote text") }
        var bottom = -1f
        view.onAnchor = { _, _, y -> bottom = y }
        val layout = checkNotNull(view.layout)
        val original = List(layout.lineCount) { layout.getLineBottom(it) }
        view.spacingBelow(at, 85)
        measure()
        fun checkSpace(line: Int, pixels: Int) {
            val lines = checkNotNull(view.layout)
            for (i in original.indices) {
                assertEquals("line=$i anchor=$line starts=${lines.getLineStart(i)}..${lines.getLineEnd(i)} original=${original.take(6)} now=${List(minOf(6, lines.lineCount)) { lines.getLineBottom(it) }}",
                    original[i] + if (i < line) 0 else pixels, lines.getLineBottom(i))
            }
            val anchorLine = if (pixels > 0) line else 1
            assertEquals((view.extendedPaddingTop + original[anchorLine] - view.scrollY).toFloat(), bottom, .01f)
            assertTrue(view.composing)
            assertSame(buffer, view.editableText)
            assertEquals(value, buffer.toString())
            assertEquals(at to at, view.selectionStart to view.selectionEnd)
        }
        checkSpace(1, 85)
        view.spacingBelow(at, 85)
        view.spacingBelow(layout.getLineStart(2), 51)
        measure()
        checkSpace(2, 51)
        view.spacingBelow(0, 0)
        measure()
        checkSpace(0, 0)
    }

    @Test fun emptyTailSpacingResetsWithoutInsertingBlankLines() {
        val view = editor()
        val base = view.paddingBottom
        for (value in listOf("", "正文\n")) {
            view.load(value, value.length, value.length)
            view.spacingBelow(view.length(), 60)
            view.spacingBelow(view.length(), 72)
            assertEquals(base + 72, view.paddingBottom)
            assertEquals(value, view.text.toString())
            view.spacingBelow(0, 0)
            assertEquals(base, view.paddingBottom)
        }
    }

    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun anchorFollowsSelectionEndAndViewportRestoresIndependently() {
        val view = editor()
        val original = "春风\n".repeat(80)
        var anchor = Triple(0f, 0f, 0f)
        view.onAnchor = { x, top, bottom -> anchor = Triple(x, top, bottom) }
        view.load(original, 7, 3)
        fun exact(px: Int) = View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY)
        view.measure(exact(360), exact(120))
        view.layout(0, 0, 360, 120)
        val layout = checkNotNull(view.layout)
        val line = layout.getLineForOffset(3)
        val y = layout.getLineTop(10) + 2
        view.scrollTo(0, y)
        assertEquals(view.compoundPaddingLeft + layout.getPrimaryHorizontal(3), anchor.first, .01f)
        assertEquals((view.extendedPaddingTop + layout.getLineTop(line) - y).toFloat(), anchor.second, .01f)
        assertEquals((view.extendedPaddingTop + layout.getLineBottom(line) - y).toFloat(), anchor.third, .01f)
        val point = view.viewport()
        assertEquals(layout.getLineStart(10) to 2, point)
        view.scrollTo(0, 0)
        view.restoreViewport(point.first, point.second)
        view.viewTreeObserver.dispatchOnPreDraw()
        assertEquals(y, view.scrollY)
        assertEquals(7 to 3, view.selectionStart to view.selectionEnd)
    }
}
