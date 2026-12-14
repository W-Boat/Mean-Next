package io.github.wboat.mean.next.editor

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
        assertFalse(view.composing)
        assertEquals(listOf("begin", "end"), events)
        input.endBatchEdit()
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
}
