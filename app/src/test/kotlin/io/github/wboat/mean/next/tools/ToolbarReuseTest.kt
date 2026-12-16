package io.github.wboat.mean.next.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolbarReuseTest {
    @Test fun repeatedSuggestionsReusePinnedRowsAndNeverMoveTheSecondRow() {
        val toolbar = Toolbox.decode("")
        val base = toolbar.displayRows(2, emptyList())
        assertTrue(base.second.isNotEmpty())
        assertSame(base, toolbar.withSuggestions(base, emptyList()))
        assertSame(base, toolbar.withSuggestions(base, listOf("《》", "《》", "unknown")))
        val extra = toolbar.withSuggestions(base, listOf("？", "！", "？", "《》"))
        assertSame(base.second, extra.second)
        assertEquals(base.first.map { it.id } + listOf("s:？", "s:！"), extra.first.map { it.id })
        assertSame(base, toolbar.withSuggestions(base, emptyList()))
        assertSame(toolbar.pins, toolbar.displayRows(1, emptyList()).first)
    }

    @Test fun aLegacyUndoSlotDoesNotShiftRowsOrDuplicateSuggestions() {
        val undo = editing.single { it.command == Command.UNDO }
        val extra = ToolKey.template("称呼", "先生", "")
        val toolbar = Toolbox(listOf(undo, extra, punctuation.first()), listOf(extra), split = 2)
        val base = toolbar.displayRows(2, emptyList())
        assertEquals(listOf(extra), base.first)
        assertEquals(listOf(punctuation.first()), base.second)
        val suggested = toolbar.withSuggestions(base, listOf("“”", "，", "，"))
        assertSame(base.second, suggested.second)
        assertEquals(listOf(extra.id, "s:，"), suggested.first.map { it.id })
        assertEquals(emptyList<ToolKey>() to emptyList<ToolKey>(), toolbar.displayRows(0, listOf("，")))
    }
}
