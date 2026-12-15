package io.github.wboat.mean.next.ai

import org.junit.Assert.*
import org.junit.Test

class ReplyStreamTest {
    @Test fun everySplitHidesBothCodeAndHeaders() {
        val json = """{"surfaceUpdate":{"surfaceId":"s"}}"""
        val html = "<html><body><h1>谜底</h1></body></html>"
        for ((format, payload) in listOf("HTML" to html, "A2UI" to json, "HTML" to "```html\n$html\n```", "A2UI" to "```jsonl\n$json\n```")) {
            for (prefix in listOf("[[$format]]我来做一张卡。\n", "我来做一张卡。\n", "")) {
                val reader = ReplyStream("自动")
                for (ch in prefix + payload) {
                    reader.append(ch.toString())
                    assertTrue("${reader.preview}", "我来做一张卡。\n".startsWith(reader.preview))
                }
                reader.finish(); assertEquals(format, reader.format); assertEquals(payload, reader.payload)
                assertEquals(if (prefix.isEmpty()) "" else "我来做一张卡。", reader.intro)
            }
        }
        val plain = ReplyStream("自动")
        plain.append("说得短一点。"); assertEquals("说得短一点。", plain.preview); plain.finish(); assertNull(plain.format)
        val missing = ReplyStream("自动"); missing.append("[[HTML]]正在准备")
        assertThrows(WriterFailure::class.java) { missing.finish() }
    }
}
