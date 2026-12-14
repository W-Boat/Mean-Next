package io.github.wboat.mean.next.tools

import android.view.KeyEvent
import io.github.wboat.mean.next.text.InkRange
import io.github.wboat.mean.next.text.Manuscript
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDateTime

class ToolFeaturesTest {
    private val now = LocalDateTime.of(2026, 2, 3, 9, 7)

    @Test fun migrationKeepsTheOrderAndAvoidsDuplicatingFixedUndo() {
        val legacy = Toolbox.decode("""{"templates":[["框","《","》"]],"pins":["t:框","c:UNDO","s:……","c:REDO"]}""")
        val item = legacy.templates.single()
        assertTrue(item.wrap)
        assertEquals(listOf("t:框", "c:UNDO", "s:……", "c:REDO"), legacy.pins.map { it.id })
        assertEquals(listOf(item), legacy.displayRows(2, emptyList()).first)
        assertEquals(listOf("s:……", "c:REDO"), legacy.displayRows(2, emptyList()).second.map { it.id })
        val single = legacy.displayRows(1, listOf("……", "，", "，"))
        assertEquals(listOf("t:框", "s:……", "c:REDO", "s:，"), single.first.map { it.id })
        assertTrue(single.second.isEmpty())
        assertTrue(legacy.displayRows(0, listOf("，")).first.isEmpty())
        assertEquals(legacy, Toolbox.decode(requireNotNull(legacy.encode())))
    }

    @Test fun movingAcrossRowsPreservesIndependentRanksAndEmptyRows() {
        val keys = punctuation.take(5)
        val t = Toolbox(keys, split = 3).place(keys[1], true, 1)
        assertEquals(listOf(keys[0], keys[2]), t.row(false))
        assertEquals(listOf(keys[3], keys[1], keys[4]), t.row(true))
        val reordered = t.place(keys[1], true, 0).place(keys[0], true, 10).toggle(keys[2])
        assertEquals(emptyList<ToolKey>(), reordered.row(false))
        assertEquals(listOf(keys[1], keys[3], keys[4], keys[0]), reordered.row(true))
        assertEquals(reordered, Toolbox.decode(requireNotNull(reordered.encode())))
        assertEquals(listOf(keys[2]), reordered.toggle(keys[2]).row(false))
        assertEquals(1, visibleRows(2, landscape = true, room = true))
        assertEquals(1, visibleRows(2, landscape = false, room = false))
        assertEquals(2, visibleRows(2, landscape = false, room = true))
        assertEquals(0, visibleRows(0, landscape = true, room = false))
    }

    @Test fun variableExpansionLeavesWrappedTextAndItsDirectedInkUntouched() {
        val source = "🌱$SLOT"
        val m = Manuscript("id", source, source.length, 0, listOf(InkRange(0, 2)))
        val edit = m.insert(ToolKey.template("日记", "$DATE_EXAMPLE《", "》\n$SLOT。"), now)
        val left = "2026-02-03 09:07《"
        assertEquals("$left$source》\n。", edit.text)
        assertEquals(left.length + source.length to left.length, edit.anchor to edit.caret)
        assertEquals(listOf(InkRange(left.length, left.length + 2)), edit.ink)
        assertEquals(listOf(left.length + source.length + 2), edit.stops)
        assertEquals("2月3日", expandFragment("\${M月d日}", now).text)
        assertEquals("\${invalid}", expandFragment("\${invalid}", now).text)
    }

    @Test fun replacingASelectionUsesExpandedLengthsAndNoPlaceholderIsCommitted() {
        val key = ToolKey.template("题记", "\${M-d} ", "／$SLOT，$SLOT。", wrap = false)
        val tools = Toolbox().update(null, key)
        assertEquals(tools, Toolbox.decode(requireNotNull(tools.encode())))
        val m = Manuscript("id", "甲🌱乙", 3, 1)
        val edit = m.insert(key, now)
        assertEquals("2-3 ／，。", edit.text)
        assertEquals(5 to 5, edit.anchor to edit.caret)
        assertEquals(listOf(6, 7), edit.stops)
        assertNotNull(m.replace(edit.from, edit.to, edit.text, edit.anchor, edit.caret, edit.ink))
        assertEquals("甲2-3 ／，。乙", m.snapshot())
        assertNotNull(m.undo())
        assertEquals("甲🌱乙", m.snapshot())
        assertEquals(3 to 1, m.start to m.end)
    }

    @Test fun stopsFollowChineseCompositionDeltaAndRejectEditsOutsideTheActiveField() {
        val edit = Manuscript("id", "", 0, 0).insert(ToolKey.template("对白", "甲$SLOT，乙", "。$SLOT！"))
        assertEquals("甲，乙。！", edit.text)
        val fields = FillStops(edit)
        assertTrue(fields.change(1, 0, 3))
        assertTrue(fields.change(1, 3, 1))
        assertEquals(4, fields.advance())
        assertFalse(fields.inside(0, 4))
        assertFalse(fields.change(3, 1, 2))
        assertTrue(fields.change(4, 0, 2))
        assertEquals(7, fields.advance())
        assertFalse(fields.hasNext())
    }

    @Test fun joystickSlowsOnReversalAndChangesAxesWithoutCarryingResidue() {
        val moves = mutableListOf<Direction>()
        val drag = Travel(10f)
        fun push(x: Int, y: Int) = drag.move(x.toFloat(), y.toFloat()) { moves.add(it) }
        push(29, 1)
        push(-10, 1)
        assertEquals(listOf(Direction.RIGHT, Direction.RIGHT), moves)
        push(-10, 0)
        push(1, -16)
        push(0, 30)
        assertEquals(listOf(Direction.RIGHT, Direction.RIGHT, Direction.LEFT, Direction.UP, Direction.DOWN), moves)
    }

    @Test fun externalDigitsHaveTenBindingsAndAllSixHeadingsToggle() {
        assertEquals((0..8).toList(), (KeyEvent.KEYCODE_1..KeyEvent.KEYCODE_9).map { shortcutIndex(it) })
        assertEquals(9, shortcutIndex(KeyEvent.KEYCODE_0))
        assertNull(shortcutIndex(KeyEvent.KEYCODE_Z))
        assertTrue(fullyVisible(0, 48, 0, 96))
        assertTrue(fullyVisible(48, 48, 0, 96))
        assertFalse(fullyVisible(-1, 48, 0, 96))
        assertFalse(fullyVisible(49, 48, 0, 96))
        assertFalse(fullyVisible(48, 0, 0, 96))
        assertEquals(24, editing.map { it.command }.distinct().size)
        for (level in 1..6) {
            val m = Manuscript("id", "甲", 1, 1)
            val prefix = "#".repeat(level) + " "
            val key = markdown.single { it.left == prefix }
            val edit = Paragraphs(m.snapshot(), m).format(key)
            assertNotNull(m.replace(edit.from, edit.to, edit.text, edit.anchor, edit.caret, edit.ink))
            assertEquals("${prefix}甲", m.snapshot())
            assertEquals("甲", Paragraphs(m.snapshot(), m).format(key).text)
        }
    }
}
