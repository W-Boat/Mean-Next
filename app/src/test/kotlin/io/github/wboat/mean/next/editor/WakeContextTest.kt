package io.github.wboat.mean.next.editor

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeContextTest {
    @Test fun cachedLineAgreesWithFreshScanAfterInteriorChangesAndBackwardSeeks() {
        val draft = StringBuilder("开头。\n" + "正文，".repeat(800) + "结尾。")
        val context = WakeContext()
        fun verify() {
            for (at in listOf(draft.length, 8, 4, 5, draft.length - 1, draft.length)) {
                for (formatting in listOf(false, true)) {
                    val expected = WakeContext().isProse(draft.toString(), at, formatting)
                    org.junit.Assert.assertEquals(expected, context.isProse(draft, at, formatting))
                }
            }
        }
        verify()
        for (token in listOf("`", "“", "\n```\n", "[址](", "\\", "\n　　＞", "https://x", "\n　　", "\n\n")) {
            context.invalidate(7)
            draft.insert(7, token)
            verify()
            context.invalidate(7)
            draft.delete(7, 7 + token.length)
            verify()
        }
    }

    private fun wake(value: String) = WakeContext().canWake(value, value.length, value.length)

    @Test fun hashRequiresARealTargetAndRejectsAmbiguousTokens() {
        fun ask(value: String) = WakeContext().canAsk(value, value.length, value.length)
        for (value in listOf("你认为怎么样", "Spring", "春风。", "她问：“好？”", "上一行\n", "正文。\n")) {
            assertTrue(value, ask(value))
        }
        for (value in listOf("", "\n", "　\n", "\n\n", "上一行\n\n", "半句 ", "# 标题", "＃标签", "#tag",
            "#tag\n", "C", "学 F", "2025", "123。", "订单5", "a@b.com", "https://example.com/path?", "example.org",
            "`code", "```\n示例\n", "\t正文。", "    code", "// comment", "val title = text", "<p>正文",
            "> 引用", "> 引用\n", "“对话。", "[文字](url", "反斜线\\")) {
            assertFalse(value, ask(value))
        }
        assertTrue(WakeContext().canAsk("前。\n下一段", 2, 2))
        assertTrue(WakeContext().canAsk("前\n\n后", 2, 2))
        assertFalse(WakeContext().canAsk("前\n后", 1, 1))
        assertFalse(WakeContext().canAsk("前。后", 2, 2))
        assertTrue(WakeContext().canAsk("春天来了", 3, 1))
        assertFalse(WakeContext().canAsk("春  来了", 3, 1))
        assertFalse(WakeContext().canAsk("1234", 3, 0))
        assertFalse(WakeContext().canAsk("a@example.org", 1, 0))
        assertFalse(WakeContext().canAsk("正文\n> 引用\n后文", 0, 9))
        assertFalse(WakeContext().canAsk("`code`", 1, 5))
        assertFalse(WakeContext().canAsk("“对话”", 1, 3))
    }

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
