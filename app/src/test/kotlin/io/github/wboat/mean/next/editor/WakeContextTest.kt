package io.github.wboat.mean.next.editor

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeContextTest {
    private fun wake(value: String) = WakeContext().canWake(value, value.length, value.length)

    @Test fun sentenceSpaceStartAndDirectedSelections() {
        for (value in listOf("", "一行\n", "只是 ", "　", "走吗？", "来了！", "窗外……", "她说：“走吧。”", "don't wait.")) {
            assertTrue(value, wake(value))
        }
        val text = "她在车窗上画圆"
        assertTrue(WakeContext().canWake(text, 2, 4))
        assertTrue(WakeContext().canWake(text, 4, 2))
        assertFalse(WakeContext().canWake(text, -1, 2))
    }

    @Test fun syntaxAndAddressesStayLiteral() {
        for (value in listOf(
            "半句", "\\", "author", "a.b.", "author@example.org", "https://example.org/search?", "www.x.test?",
            "[地址](https://x.io/abc?", "> 你好。", "  > 引用 ", "`code ", "``a ` b ", "“对白？", "她问：\"你呢？",
            "她说：「好。\n继续。", "```kotlin\nprintln()\n", "~~~~\n~~~\n", "```\n``` suffix\n", "~~~\n```\n",
        )) assertFalse(value, wake(value))
    }

    @Test fun closedContextsAndCacheInvalidation() {
        val state = WakeContext()
        val text = StringBuilder("```kotlin\n例句。\n```\n")
        assertTrue(state.isProse(text, text.length))
        assertFalse(state.isProse(text, text.indexOf("例句") + 3))
        assertTrue(state.isProse(text, text.length))
        state.invalidate(0)
        text.replace(0, 3, "~~~")
        assertFalse(state.isProse(text, text.length))
        state.invalidate(text.length)
        text.append("~~~\n> “引文\n她说：“好。”\n")
        assertTrue(state.isProse(text, text.length))
    }

    @Test fun appendingAfterLongPrefixDoesNotRevisitEarlierParagraphs() {
        val value = StringBuilder("原句。\n".repeat(25_000))
        val state = WakeContext()
        assertTrue(state.isProse(value, value.length))
        val previous = value.length
        state.invalidate(previous)
        value.append("下一句。")
        val guarded = object : CharSequence by value {
            override fun get(index: Int): Char {
                check(index >= previous)
                return value[index]
            }
        }
        assertTrue(state.canWake(guarded, guarded.length, guarded.length))
    }
}
