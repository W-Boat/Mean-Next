package io.github.wboat.mean.next.ai

import java.io.ByteArrayInputStream
import kotlinx.coroutines.runBlocking
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WriterClientTest {
    @Test fun appendsToBaseWithOrWithoutTrailingSlash() {
        for (base in listOf("https://example.org/v1", "https://example.org/v1/")) {
            assertTrue(validEndpoint(base))
            assertEquals("https://example.org/v1/chat/completions", completionUrl(base).toString())
        }
        assertEquals("https://example.org/chat/completions", completionUrl("https://example.org").toString())
        for (bad in listOf(
            "", "http://example.org", "https:///example.org", "https://a@b.org/v1",
            "https://example.org?key=x", "https://example.org/#fragment", "https://example.org\n",
            "https://example.org/v1/chat/completions/", "https://example.org\\other",
        )) assertFalse(bad, validEndpoint(bad))
    }

    @Test fun oneShotBodyKeepsSelectionOptionalAndEscapesText() {
        val instruction = "解释\"雨\"\n字"
        val question = writerBody("test", "", instruction, false)
        assertTrue(question.isOneShot())
        val request = JSONObject(Buffer().apply { question.writeTo(this) }.readUtf8())
        assertTrue(request.getBoolean("stream"))
        assertEquals("test", request.getString("model"))
        val messages = request.getJSONArray("messages")
        assertEquals(2, messages.length())
        assertEquals(instruction, messages.getJSONObject(1).getString("content"))
        val edit = writerBody("test", "春雨\n细密", instruction, true)
        val editMessages = JSONObject(Buffer().apply { edit.writeTo(this) }.readUtf8()).getJSONArray("messages")
        assertEquals("指令：\n$instruction\n\n选文：\n春雨\n细密", editMessages.getJSONObject(1).getString("content"))
    }

    @Test fun readsOnlyPublicDeltasAcrossUtf8AndEventBoundaries() {
        val sse = "\uFEFF: hello\r\nevent: message\r\n" +
            "data: {\"choices\":[{\"delta\":{\"role\":\"assistant\",\"content\":null}}]}\r\n\r\n" +
            "data: {\"choices\":[{\"delta\":{\"reasoning_content\":\"私有\",\"tool_calls\":[]}}]}\n\n" +
            "data: {\"choices\":[{\"index\":1,\"delta\":{\"content\":\"其他\"}}]}\n\n" +
            "data: {\"choices\":[\r\ndata: {\"index\":0,\"delta\":{\"content\":\" 春🌱\"}}]}\r\n\r\n" +
            "data:{\"choices\":[{\"delta\":{\"content\":\"\\n\"}}]}\r\r" +
            "data: {\"choices\":[],\"usage\":{}}\n\ndata: [DONE]"
        assertEquals(listOf(" 春🌱", "\n"), parse(sse))
    }

    @Test fun stopFinishesWithoutWaitingForEndOfConnection() {
        val stopped = "data: {\"choices\":[{\"delta\":{\"content\":\"春\"},\"finish_reason\":\"stop\"}]}\n\n"
        assertEquals(listOf("春"), parse(stopped + "event: error\n\n"))
    }

    @Test fun rejectsEmptyTruncatedOrPrivateOnlyRepliesAndRedactsErrors() {
        val partial = "data: {\"choices\":[{\"delta\":{\"content\":\"secret\"}}]}\n\n"
        for (bad in listOf(
            "data: [DONE]\n\n", partial, "data: secret\n\n", "event: error\ndata: secret\n\n",
            "data: {\"error\":{\"message\":\"secret\"}}\n\n",
            "data: {\"choices\":[{\"delta\":{\"reasoning\":\"secret\"}}]}\n\ndata: [DONE]\n\n",
            partial + "data: {\"choices\":[{\"finish_reason\":\"length\"}]}\n\n",
        )) {
            val error = runCatching { parse(bad) }.exceptionOrNull()
            assertTrue(error is WriterFailure)
            assertFalse(error.toString().contains("secret"))
            assertNull(error?.cause)
        }
    }

    @Test fun enforcesCumulativeOutputLimitBeforeEmission() = runBlocking {
        val event = "data: {\"choices\":[{\"delta\":{\"content\":\"${"a".repeat(32768)}\"}}]}\n\n"
        var emitted = 0
        val error = runCatching {
            readWriterStream((event.repeat(3) + "data: [DONE]\n\n").byteInputStream()) { emitted += it.length }
        }.exceptionOrNull()
        assertTrue(error is WriterFailure)
        assertEquals(65536, emitted)
    }

    private fun parse(sse: String): List<String> = runBlocking {
        val source = object : ByteArrayInputStream(sse.toByteArray()) {
            override fun read(bytes: ByteArray, off: Int, len: Int): Int = super.read(bytes, off, minOf(len, 1))
        }
        val parts = mutableListOf<String>()
        readWriterStream(source) { parts.add(it) }
        parts
    }
}
