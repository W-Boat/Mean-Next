package io.github.wboat.mean.next.markup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownTest {
    private val markdown = Markdown()

    @Test fun inlineRangesUseOriginalUtf16IncludingEmojiAndNestedLinks() {
        val source = "🌱 **风 *微* 暖** _斜_ ~~旧~~ `**原样**` [山](a(b)c) \\*字\\* foo_bar_baz"
        val marks = markdown.parse(source)
        fun pieces(kind: Kind) = marks.filter { it.kind == kind }.map { source.substring(it.start, it.end) }
        assertEquals(listOf("风 *微* 暖"), pieces(Kind.BOLD))
        assertEquals(listOf("微", "斜"), pieces(Kind.ITALIC))
        assertEquals(listOf("旧"), pieces(Kind.STRIKE))
        assertEquals(listOf("**原样**"), pieces(Kind.CODE))
        assertEquals(listOf("山"), pieces(Kind.LINK))
        assertTrue("](a(b)c)" in pieces(Kind.SYNTAX))
    }

    @Test fun movingOntoLineRestoresSyntaxWithoutChangingTheStyleRanges() {
        val source = "# 大\r\n## 中\n### 小\n#### 四\n##### 五\n###### 六\n####### 非标题"
        val all = markdown.parse(source)
        val active = markdown.parse(source, cursor = source.indexOf('中'))
        assertEquals((1..6).toList(), all.filter { it.kind == Kind.HEADING }.map { it.value })
        assertEquals(all.filterNot { it.kind == Kind.SYNTAX && it.start == source.indexOf("##") }, active)
        assertTrue(markdown.parse("#无空格\n1.0\n---abc\n*未完成").isEmpty())
    }

    @Test fun paragraphsAndTableRemainIndependentOfInlineMarks() {
        val source = "> > **云**\n1. 一\n+ 二\n- [ ] 三\n- [x] 四\n---\n列 | 值\n:---|---:\n一 | `二`"
        val marks = markdown.parse(source)
        assertEquals(2, marks.single { it.kind == Kind.QUOTE }.value)
        assertEquals(4, marks.count { it.kind == Kind.LIST })
        assertEquals(listOf(0, 1), marks.filter { it.kind == Kind.TASK }.map { it.value })
        assertEquals(1, marks.count { it.kind == Kind.RULE })
        assertEquals(3, marks.count { it.kind == Kind.TABLE })
        assertEquals(2, marks.count { it.kind == Kind.CELL })
        assertEquals(1, marks.count { it.kind == Kind.CODE })
        assertEquals(source.indexOf('四'), marks.single { it.kind == Kind.STRIKE }.start)
    }

    @Test fun fencesNestNeitherShorterRunsNorDifferentMarkers() {
        val text = "````kt\n# literal\n```\n~~~\n\n````suffix\n**literal**\n````\n# parsed"
        val marks = markdown.parse(text)
        assertEquals(8, marks.count { it.kind == Kind.BLOCK })
        assertFalse(marks.any { it.kind == Kind.BOLD })
        assertEquals(text.lastIndexOf('#'), marks.single { it.kind == Kind.HEADING }.start)
    }

    @Test fun distantJumpIsBudgetedAndKeystrokesReusePrefixEvenOnASingleLongLine() {
        val text = StringBuilder("~~~\n" + "中".repeat(300_000) + "\n# literal")
        val at = text.lastIndexOf('#')
        val index = FenceIndex()
        assertNull(index.before(text, at))
        repeat(12) { index.before(text, at) }
        val prefix = checkNotNull(index.before(text, at))
        assertEquals(Kind.BLOCK, markdown.parse(text.substring(at), prefix).single().kind)
        text.append('a')
        index.invalidate(text.lastIndex)
        var reads = 0
        val counted = object : CharSequence by text {
            override fun get(index: Int): Char { reads++; return text[index] }
        }
        assertTrue(checkNotNull(index.before(counted, at)).inside)
        assertTrue(reads < 2048)
        text[0] = ' '
        index.invalidate(0)
        repeat(12) { index.before(text, at) }
        assertFalse(checkNotNull(index.before(text, at)).inside)
    }
}
