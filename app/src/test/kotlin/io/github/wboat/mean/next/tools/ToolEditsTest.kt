package io.github.wboat.mean.next.tools

import io.github.wboat.mean.next.R
import io.github.wboat.mean.next.text.InkRange
import io.github.wboat.mean.next.text.Manuscript
import org.junit.Assert.*
import org.junit.Test

class ToolEditsTest {
    private fun Manuscript.commit(edit: ToolEdit) {
        assertNotNull(replace(edit.from, edit.to, edit.text, edit.anchor, edit.caret, edit.ink))
    }

    private fun Manuscript.paragraphs() = Paragraphs(snapshot(), this)
    private fun command(c: Command) = editing.single { it.command == c }

    @Test fun allPairsKeepTheDirectedSelectionAndInkInside() {
        for (key in (punctuation + markdown).filter { it.right.isNotEmpty() } + ToolKey.template("场景", "🎬\n", "\n完")) {
            val m = Manuscript("id", "春🌱风", 3, 1, listOf(InkRange(1, 3)))
            m.commit(m.insert(key))
            assertEquals("春${key.left}🌱${key.right}风", m.snapshot())
            assertEquals(3 + key.left.length, m.start)
            assertEquals(1 + key.left.length, m.end)
            assertEquals(listOf(InkRange(m.end, m.start)), m.ink)
            m.undo()
            assertEquals("春🌱风", m.snapshot())
            assertEquals(3 to 1, m.start to m.end)
        }
    }

    @Test fun templateCaretIsBetweenFragmentsEvenWithEmptyLeftOrSupplementaryText() {
        for (left in listOf("", "🎶", "\n## ")) {
            val m = Manuscript("id", "某", 1, 1)
            m.commit(m.insert(ToolKey.template("音符", left, "。」")))
            assertEquals("某$left。」", m.snapshot())
            assertEquals(1 + left.length, m.start)
            assertEquals(m.start, m.end)
        }
    }

    @Test fun equalParagraphsSwapTheirOriginAndUndoAsOneAction() {
        val m = Manuscript("id", "同\n同", 3, 2, listOf(InkRange(2, 3)))
        m.commit(requireNotNull(m.paragraphs().move(up = true)))
        assertEquals("同\n同", m.snapshot())
        assertEquals(1 to 0, m.start to m.end)
        assertEquals(listOf(InkRange(0, 1)), m.ink)
        assertNull(m.paragraphs().move(up = true))
        m.undo()
        assertEquals(listOf(InkRange(2, 3)), m.ink)
        assertEquals(3 to 2, m.start to m.end)
        m.redo()
        assertEquals(listOf(InkRange(0, 1)), m.ink)
    }

    @Test fun movingASelectionDownPreservesMixedSeparatorsAndTrailingEmptyParagraph() {
        val m = Manuscript("id", "春\r\n风\n🌱\n", 4, 0, listOf(InkRange(3, 4), InkRange(5, 7)))
        m.commit(requireNotNull(m.paragraphs().move(up = false)))
        assertEquals("🌱\n春\r\n风\n", m.snapshot())
        assertEquals(7 to 3, m.start to m.end)
        assertEquals(listOf(InkRange(0, 2), InkRange(6, 7)), m.ink)
        m.commit(requireNotNull(m.paragraphs().move(up = true)))
        assertEquals("春\r\n风\n🌱\n", m.snapshot())
        m.select(m.length, m.length)
        assertNull(m.paragraphs().move(up = false))
        m.commit(m.paragraphs().delete())
        assertEquals("春\r\n风\n🌱", m.snapshot())
        m.commit(m.paragraphs().delete())
        assertEquals("春\r\n风", m.snapshot())
    }

    @Test fun headingChangesOnlySelectedParagraphsAndKeepsTheNextLineOutside() {
        val m = Manuscript("id", "# 山\r\n水\n外", 7, 2, listOf(InkRange(2, 3), InkRange(5, 6)))
        val h2 = markdown.single { it.left == "## " }
        m.commit(m.paragraphs().format(h2))
        assertEquals("## 山\r\n## 水\n外", m.snapshot())
        assertEquals(11 to 3, m.start to m.end)
        assertEquals(listOf(InkRange(3, 4), InkRange(9, 10)), m.ink)
        m.commit(m.paragraphs().format(h2))
        assertEquals("山\r\n水\n外", m.snapshot())
        assertEquals(5 to 0, m.start to m.end)
        assertEquals(listOf(InkRange(0, 1), InkRange(3, 4)), m.ink)
    }

    @Test fun formatAndIndentTreatWhitespaceOnlyLinesAndUnicodeSeparatorsAsParagraphs() {
        val text = "\t甲\u2028   \u2029乙"
        val m = Manuscript("id", text, 0, text.length)
        m.commit(m.paragraphs().format(command(Command.FORMAT)))
        assertEquals("　　甲\u2028\u2029　　乙", m.snapshot())
        m.commit(m.paragraphs().format(command(Command.OUTDENT)))
        assertEquals("甲\u2028\u2029乙", m.snapshot())
        m.commit(m.paragraphs().format(command(Command.INDENT)))
        assertEquals("　　甲\u2028　　\u2029　　乙", m.snapshot())
        repeat(3) { m.undo() }
        assertEquals(text, m.snapshot())
    }

    @Test fun searchWrapsForwardAndBackAcrossReversedNativeSelections() {
        val m = Manuscript("id", "🌱中🌱", 2, 0)
        assertEquals(3, m.findMatch("🌱", false))
        assertEquals(3, m.findMatch("🌱", true))
        m.select(3, 5)
        assertEquals(0, m.findMatch("🌱", false))
        assertEquals(0, m.findMatch("🌱", true))
        assertNull(m.findMatch("", false))
        assertNull(m.findMatch("无", true))
    }

    @Test fun pinsAndTemplatesRoundTripIndependentlyAndSuggestionsAreEphemeral() {
        val snippet = ToolKey.template("c:PASTE", "@\n", "#")
        val copy = command(Command.COPY)
        val t = Toolbox(pins = listOf(copy)).update(null, snippet).move(snippet, -1)
        assertEquals(listOf(snippet, copy), t.pins)
        val restored = Toolbox.decode(requireNotNull(t.encode()))
        assertEquals(t, restored)
        assertNull(restored.pins.first().command)
        val strip = restored.strip(listOf("《》", "《》"))
        assertEquals(listOf("《》", "c:PASTE", "COPY"), strip.map { it.label })
        assertEquals(R.string.tool_copy, strip.last().title)
        assertEquals(listOf(copy), restored.toggle(snippet).pins)
        val renamed = ToolKey.template("书签", "[", "]")
        val updated = restored.update(snippet, renamed)
        assertEquals(listOf(renamed, copy), updated.pins)
        assertEquals(listOf(renamed), updated.toggle(renamed).templates)
        assertEquals(Toolbox(pins = listOf(copy)), updated.remove(renamed))
        val reordered = updated.update(null, snippet).move(snippet, -1, inTemplates = true)
        assertEquals(listOf(snippet, renamed), reordered.templates)
        assertEquals(listOf(renamed, copy, snippet), reordered.pins)
        assertEquals(emptyList<ToolKey>(), Toolbox.decode(requireNotNull(Toolbox(emptyList()).encode())).pins)
    }

    @Test fun invalidStorageAndOversizedEscapedJsonAreRejectedWithoutPartialTemplates() {
        assertEquals(Toolbox(), Toolbox.decode("{"))
        assertEquals(Toolbox(), Toolbox.decode("""{"pins":[],"templates":[["a",1,"b"]]}"""))
        assertFalse(validTemplate("未完成", "\uD83C", "\uDF31"))
        assertFalse(validTemplate("换\n行", "x", ""))
        assertFalse(validTemplate("空", "", ""))
        val snippets = List(10) { ToolKey.template("模板$it", "\n".repeat(MAX_TEMPLATE), "") }
        assertNull(Toolbox(templates = snippets).encode())
        assertNull(Toolbox(templates = listOf(snippets[0], snippets[0])).encode())
    }
}
