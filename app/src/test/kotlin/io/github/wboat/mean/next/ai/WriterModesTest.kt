package io.github.wboat.mean.next.ai

import kotlinx.coroutines.runBlocking
import okhttp3.RequestBody
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class WriterModesTest {
    private fun messages(body: RequestBody) = JSONObject(Buffer().apply { body.writeTo(this) }.readUtf8())
        .getJSONArray("messages")

    @Test fun manualModesUseFixedRulesAndKeepTextOutOfTheSystemRole() {
        for (kind in listOf("讨论", "改写", "仿写", "反驳", "续写", "陪伴")) {
            for (style in listOf("自动", "短答", "反问", "备选", "展开", "A2UI", "HTML")) {
                val list = messages(writerBody("m", "原句甲", "要求乙", kind == "改写", kind, style))
                val system = list.getJSONObject(0).getString("content")
                assertTrue(system.contains(kind) && system.contains(style))
                assertTrue(system.contains("不得声称已查证、已执行"))
                assertFalse(system.contains("原句甲") || system.contains("要求乙"))
                assertEquals(style == "备选", system.contains("1. 正文"))
                assertEquals(style == "自动" || style == "A2UI", system.contains("surfaceUpdate"))
                assertEquals(style == "自动" || style == "HTML", system.contains("JavaScript"))
                if (style == "自动") assertTrue("[[HTML]]" in system && "[[A2UI]]" in system && "用纯文本作答" !in system)
            }
        }
        for (kind in listOf("查证", "执行", "任意规则")) {
            assertThrows(WriterFailure::class.java) { writerBody("m", "", "问", false, kind = kind) }
        }
        assertThrows(WriterFailure::class.java) { writerBody("m", "", "问", false, style = "任意规则") }
    }

    @Test fun followUpOnlyIncludesTheChosenAnswerAndExplicitContext() {
        val chosen = "他推开门。\n\"雨停了。\""
        val list = messages(writerBody("m", "门外有雨。", "接下来呢？", false,
            kind = "续写", parent = chosen, guidance = "少用形容词"))
        assertEquals(3, list.length())
        assertEquals("assistant", list.getJSONObject(1).getString("role"))
        assertEquals(chosen, list.getJSONObject(1).getString("content"))
        assertEquals("user", list.getJSONObject(2).getString("role"))
        assertEquals("指令：\n接下来呢？\n\n写作偏好：\n少用形容词\n\n选文：\n门外有雨。",
            list.getJSONObject(2).getString("content"))
        val fresh = messages(writerBody("m", "", "再问", false))
        assertEquals(2, fresh.length())
        assertEquals("再问", fresh.getJSONObject(1).getString("content"))
        assertFalse(fresh.toString().contains("雨"))
    }

    @Test fun manualLimitsRejectRatherThanSilentlyTruncate() {
        val selection = "草".repeat(16384)
        val instruction = "改".repeat(4096)
        val parent = "风".repeat(65536)
        val list = messages(writerBody("m", selection, instruction, true, parent = parent, guidance = instruction))
        assertEquals(parent, list.getJSONObject(1).getString("content"))
        assertTrue(list.getJSONObject(2).getString("content").endsWith(selection))
        assertThrows(WriterFailure::class.java) { writerBody("m", "$selection!", "改", true) }
        assertThrows(WriterFailure::class.java) { writerBody("m", "", "改", false, kind = "改写") }
        assertThrows(WriterFailure::class.java) { writerBody("m", "", "$instruction!", false) }
        assertThrows(WriterFailure::class.java) { writerBody("m", "", " ", false, parent = parent) }
        assertThrows(WriterFailure::class.java) { writerBody("m", "", "问", false, parent = "$parent!") }
        assertThrows(WriterFailure::class.java) { writerBody("m", "", "问", false, guidance = "$instruction!") }
    }

    @Test fun workReferenceHasItsOwnBudgetAndNeverBecomesAnInstructionForTheNextRequest() {
        val reference = "雾".repeat(4094) + "🌱"
        val manual = messages(writerBody("m", "原句", "问".repeat(4096), false, reference = reference))
        assertTrue(manual.getJSONObject(1).getString("content").endsWith(reference))
        assertFalse(messages(writerBody("m", "", "继续", false)).toString().contains(reference))
        assertThrows(WriterFailure::class.java) { writerBody("m", "", "问", false, reference = "$reference!") }
    }

    @Test fun automaticBodyIgnoresAllManualContextAndEnforcesOneSentence() {
        val current = "春".repeat(397) + "🌱？"
        val list = messages(writerBody("m", current, "临时要求", true, kind = "改写", style = "备选",
            parent = "旧回答", guidance = "私人偏好", automatic = true, reference = "手选资料"))
        assertEquals(2, list.length())
        assertEquals(current, list.getJSONObject(1).getString("content"))
        assertEquals(messages(writerBody("m", current, "", false, automatic = true)).toString(), list.toString())
        for (bad in listOf("", "？", "  。", "没写完", "前一句。当前句？", "A. B?", "多行\n问题？",
            "前行\u2028现在？", "真的吗？！", "\uDC00丢了开头？", "多$current")) {
            assertThrows(WriterFailure::class.java) { writerBody("m", bad, "问", false, automatic = true) }
        }
    }

    @Test fun splitsOnlyCompleteNumberedResponses() {
        assertEquals(listOf("甲。", "乙？"), choices(" 1. 甲。\r\n\r\n2. 乙？\n"))
        assertEquals(listOf("一", "二", "三"), choices("1、一\n2、二\n3、三"))
        assertEquals(listOf("甲", "乙", "丙", "丁"), choices("（1）甲\n（2）乙\n（3）丙\n（4）丁"))
        for (bad in listOf("", "一段普通回答", "1. 甲", "1. 甲 2. 乙", "1. 甲\n2.  ", "1. 甲\n3. 丙",
            "1. 甲\n1. 乙", "1. 甲\n2、乙", "1. 甲\n2. 乙\n3.", "1. 甲\n2. 乙\n3. 丙\n4. 丁\n5. 戊",
            "说明\n1. 甲\n2. 乙", "1. 甲\n2. 乙\n结语", "1. 甲\n换行\n2. 乙", "1.25 米\n2.30 米",
            "1. 甲\n2. 乙 3. 丙", "1. 甲\n2. 乙\u20283.")) {
            assertTrue(bad, choices(bad).isEmpty())
        }
    }

    @Test fun plausibleListStillRequiresSuccessfulStreamTermination() {
        val preview = "data: {\"choices\":[{\"delta\":{\"content\":\"1. 甲\\n2. 乙\"}}]}\n\n"
        val done = "data: [DONE]\n\n"
        fun complete(suffix: String): List<String> = runBlocking {
            val result = StringBuilder()
            readWriterStream((preview + suffix).byteInputStream()) { result.append(it) }
            choices(result.toString())
        }
        assertEquals(listOf("甲", "乙"), complete(done))
        for (bad in listOf("", "data: [DON", "event: error\n\n$done",
            "data: {\"choices\":[{\"finish_reason\":\"stop\"}]}junk\n\n",
            "data: {\"choices\":[{\"index\":1,\"finish_reason\":\"stop\"}]}\n\n",
            "data: {\"choices\":[{\"index\":\"?\",\"finish_reason\":\"stop\"}]}\n\n",
            "data: {\"choices\":[{\"index\":1},{\"index\":0,\"finish_reason\":\"length\"}]}\n\n$done",
            "data: {\"choices\":[{\"finish_reason\":\"content_filter\"}]}\n\n$done",
            "data: {\"choices\":[{\"delta\":{\"refusal\":\"不能回答\"}}]}\n\n$done",
            "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{}]}}]}\n\n$done",
            "data: {\"choices\":[{\"delta\":{\"content\":\"\\uD83C\"}}]}\n\n$done")) {
            assertThrows(WriterFailure::class.java) { complete(bad) }
        }
    }
}
