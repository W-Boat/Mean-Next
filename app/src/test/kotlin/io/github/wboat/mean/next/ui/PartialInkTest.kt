package io.github.wboat.mean.next.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class PartialInkTest {
    @Test fun quotedStopsEmojiAndRepeatedSentencesKeepSourceOrder() {
        val text = "她说：“来吧！？”👩🏽‍💻点头。『好……』👩🏽‍💻点头。"
        val parts = InkSentences(text)
        assertEquals(4, parts.size)
        assertEquals("她说：“来吧！？”", parts[0])
        assertEquals("『好……』", parts[2])
        assertEquals("她说：“来吧！？”『好……』", parts.compose(linkedSetOf(2, 0)))
        assertEquals("👩🏽‍💻点头。👩🏽‍💻点头。", parts.compose(setOf(1, 3)))
    }

    @Test fun adjacentPicksRetainCrLfBlankLinesAndIndentation() {
        val text = "　　甲。乙。\r\n\r\n　　丙。丁。\n末句\r\n"
        val parts = InkSentences(text)
        assertEquals(5, parts.size)
        assertEquals(text, parts.compose((0 until parts.size).toSet()))
        assertEquals("乙。\r\n\r\n　　丙。", parts.compose(setOf(1, 2)))
        assertEquals("　　丙。", parts.compose(setOf(2)))
        assertEquals("　　甲。\r\n丁。", parts.compose(setOf(0, 3)))
        assertEquals("丁。\n末句\r\n", parts.compose(setOf(3, 4)))
    }

    @Test fun skippedPassagesDoNotLeakTextOrJoinWords() {
        val parts = InkSentences("One. Secret. Three!\r\nHidden\r\nFive? 🙋‍♀️")
        assertEquals("One. Three!\r\nFive?", parts.compose(setOf(0, 2, 4)))
        assertEquals("One.\r\n🙋‍♀️", parts.compose(setOf(0, 5)))
        assertEquals("", parts.compose(setOf(-1, 22)))
    }

    @Test fun decimalOrderedListAndMixedParagraphBreaks() {
        val text = "1. Write v1.2.3.\r2. Read 3.14!\u2028甲\u2029乙"
        val parts = InkSentences(text)
        assertEquals(4, parts.size)
        assertEquals("1. Write v1.2.3.", parts[0])
        assertEquals("2. Read 3.14!", parts[1])
        assertEquals(text, parts.compose(setOf(0, 1, 2, 3)))
    }

    @Test fun noSelectionAndLargeCandidatesNeverTruncateOrInventSentences() {
        assertEquals(0, InkSentences("\r\n  \t　").size)
        val text = "👨‍👩‍👧‍👦".repeat(5000) + "！\r\n终"
        val parts = InkSentences(text)
        assertEquals(2, parts.size)
        assertEquals("", parts.compose(emptySet()))
        assertEquals("终", parts.compose(setOf(1)))
        assertEquals(text, parts.compose(setOf(0, 1)))
    }
}
