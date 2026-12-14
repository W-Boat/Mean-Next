package io.github.wboat.mean.next.mind

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CompanionMindTest {
    private val question = "如果一个人失去了全部记忆，他还是原来的那个人吗？"
    private val story = "她把车票放回了口袋。"
    private val time = 1_800_000_000_000L
    private val mind = CompanionMind()

    @Test fun onlyIndependentQuestionsReceiveConfidentLocalPrompts() {
        val cue = requireNotNull(mind.decide(question, time, "", false))
        assertTrue(cue.confident)
        assertEquals("一起想想", cue.intent)
        assertEquals("换我问你？", cue.prompt)
        assertTrue(cue.reason.contains("独立"))
        assertEquals(cue, mind.decide(question.dropLast(1) + "?", time, "", true))
        assertEquals(cue.intent, mind.decide("Why should we remember?", time, "", true)?.intent)
        for (line in listOf(
            "", "？", "我有些难过，", "我不知道为什么", "我在想……", "这是真的吗？？", "她说",
            "她问：“$question”", "她问：$question", "“$question", "她轻声说，$question", "「$question」",
            "> $question", "原文：$question", "引用\n$question", "- [ ] $question", "`$question`",
            "val x = Why?", "https://example.com/why?", "a@example.com $question", "@+$question",
            "难道这不是我们想要的吗？", "何必再说呢？", "会议纪要：什么时候开会？", "早晨下了雨。",
            "明天提醒我去上班好吗？", "可以替我转账吗？", "请帮我把这封信发给他好吗？",
            "能删除文件吗？", "帮我订票好吗？", "Can you call her?", "请关闭系统设置。",
            "能给他发个消息吗？", "能替我改一下系统设置吗？", "《那一年我是谁？",
        )) {
            assertNull(line, mind.decide(line, time, "只提问", true))
        }
        assertFalse(mind.hasLearning)
    }

    @Test fun disclosureTakesPriorityAndExplicitRestrictionsBeatInferredPreferences() {
        val cue = requireNotNull(mind.decide("我今天真的很难过，怎么办？", time, "", true))
        assertEquals("倾听", cue.intent)
        assertEquals("低落", cue.mood)
        assertFalse(cue.confident)
        assertEquals("欣喜", mind.decide("我好开心！", time, "", true)?.mood)
        assertEquals("不安", mind.decide("我很焦虑。", time, "", true)?.mood)
        assertEquals("疲惫", mind.decide("今天真的好累。", time, "", true)?.mood)
        assertEquals("接一句？", mind.decide(story, time, "", false)?.prompt)
        assertFalse(requireNotNull(mind.decide(story, time, "", false)).confident)
        repeat(2) { mind.observe(story, "listen", time + it) }
        assertEquals("倾听", mind.decide(story, time, "", true)?.intent)
        assertEquals("一起想想", mind.decide(story, time, "只提问，不续写", true)?.intent)
        assertNull(mind.decide(story, time, "不要续写", false))
        assertNull(mind.decide(question, time, "别打扰我", true))
        assertNull(mind.decide(question, time, "不要提问", false))
    }

    @Test fun symbolsSuggestPairsWithoutSamplingOrInserting() {
        assertEquals(listOf("“”"), mind.symbols("她说"))
        assertEquals(listOf("“”"), mind.symbols("小声问道："))
        assertEquals(listOf("《》"), mind.symbols("读完这本书"))
        assertEquals(listOf("《》"), mind.symbols("这部小说"))
        for (text in listOf("", "她说：“", "> 她说", "@读完这本书", "读完这本书《", "她说完了。")) {
            assertTrue(mind.symbols(text).isEmpty())
        }
        assertFalse(mind.canUndo)
    }

    @Test fun cooldownIsGlobalWhilePassiveModeIsPerSceneAndPersistsUntilWake() {
        mind.observe(question, "dismiss", time)
        assertNull(mind.decide(story, time + 89_999, "", false))
        assertTrue(mind.decide(question, time + 90_000, "", false) != null)
        mind.observe(story, "wake", time + 90_001)
        mind.observe(question, "dismiss", time + 95_000)
        val restored = CompanionMind(mind.encode())
        val later = time + 500_000
        assertNull(restored.decide(question, later, "", true))
        assertTrue(restored.decide(story, later, "", true) != null)
        restored.observe(question, "accept", later)
        assertNull(restored.decide(question, later, "", false))
        restored.observe(question, "wake", later + 1)
        assertTrue(restored.decide(question, later + 2, "", true) != null)
        assertTrue(restored.undo())
        assertNull(restored.decide(question, later + 2, "", true))
        assertTrue(restored.undo())
        assertTrue(restored.undo())
        assertTrue(restored.decide(question, later + 3, "", true) != null)
    }

    @Test fun acceptanceBreaksAStreakAndPassiveGuardDoesNotTrainOrUndoEarlierSafety() {
        mind.observe(question, "dismiss", time)
        mind.observe(question, "accept", time + 100_000)
        mind.observe(question, "dismiss", time + 200_000)
        assertTrue(mind.decide(question, time + 300_000, "", true) != null)
        mind.guard(story, "dismiss", time + 310_000)
        val restored = CompanionMind(mind.encode())
        repeat(3) { assertTrue(restored.undo()) }
        assertFalse(restored.undo())
        assertTrue(restored.hasLearning)
        assertNull(restored.decide(question, time + 310_001, "", false))
        restored.guard(story, "dismiss", time + 410_000)
        assertNull(restored.decide(story, time + 510_000, "", true))
        restored.guard(story, "wake", time + 520_000)
        assertTrue(restored.decide(story, time + 520_001, "", true) != null)
        assertFalse(restored.canUndo)
        assertTrue(restored.style.isEmpty())
        assertEquals(0, JSONObject(restored.encode()).getJSONArray("feedback").length())
    }

    @Test fun journalHasOnlyBoundedFeaturesAndAuthorSuppliedNotesAreSeparate() {
        val marker = "纸灯笼8732"
        val line = "为什么${marker}还没亮？"
        val initial = mind.encode()
        for (ignored in listOf("ignore", "delete", "typing", "", "unknown")) mind.observe(line, ignored, time)
        mind.observe("她问：“$line”", "wake", time)
        mind.sample("@+帮我写下$marker", time)
        assertEquals(initial, mind.encode())
        repeat(3) { mind.observe("$line@+私有指令", "wake", time + it) }
        repeat(2) { mind.observe(line, "short", time + it) }
        assertTrue(mind.style.contains("3 个手写样本"))
        assertTrue(mind.guidance().contains("短句"))
        assertTrue(mind.guidance().contains("回答短一些"))
        val rows = JSONObject(mind.encode()).getJSONArray("feedback")
        assertEquals(5, rows.length())
        assertEquals("QUESTION", rows.getJSONObject(0).getString("scene"))
        assertFalse(rows.getJSONObject(3).has("scene"))
        for (value in listOf(mind.encode(), mind.guidance(), mind.style, mind.status, mind.memories.toString())) {
            assertFalse(value.contains(marker))
            assertFalse(value.contains("私有指令"))
            assertFalse(value.contains("好奇"))
        }
        repeat(300) { mind.sample("傍晚，灯火落在水面。", time + it) }
        assertEquals(256, JSONObject(mind.encode()).getJSONArray("feedback").length())
        assertEquals(mind.style, CompanionMind(mind.encode()).style)
        assertFalse(CompanionMind("{broken").canUndo)
        assertFalse(CompanionMind("{\"version\":999}").canUndo)
    }

    @Test fun expressionFeedbackCanBeUndoneEditedForgottenAndResetIndependently() {
        mind.observe("", "question", time)
        assertTrue(mind.memories.isEmpty())
        mind.observe("", "question", time + 1)
        assertEquals("反馈", mind.memories.single().source)
        assertTrue(mind.undo())
        assertTrue(mind.memories.isEmpty())
        mind.observe("", "question", time + 2)
        val id = mind.memories.single().id
        mind.edit(id, "  只在结尾反问  ")
        repeat(2) { mind.observe("", "continue", time + 3 + it) }
        assertTrue(mind.guidance().isEmpty())
        val restored = CompanionMind(mind.encode())
        assertEquals("手动", restored.memories.single().source)
        assertEquals("只在结尾反问", restored.memories.single().text)
        restored.forget(id)
        assertTrue(restored.memories.isEmpty())
        repeat(2) { restored.observe("", "listen", time + 5 + it) }
        restored.forget(restored.memories.single().id)
        assertTrue(CompanionMind(restored.encode()).memories.isEmpty())
        restored.remember("手动填写的内容")
        restored.sample(story, time + 7)
        restored.observe(story, "dismiss", time + 8)
        restored.reset()
        assertFalse(restored.hasLearning)
        assertEquals("手动填写的内容", restored.memories.single().text)
        assertTrue(restored.guidance().isEmpty())
        assertTrue(restored.style.isEmpty())
        restored.clear()
        assertTrue(restored.memories.isEmpty())
        assertFalse(restored.encode().contains("手动填写的内容"))
    }

    @Test fun limitsManualNotesWithoutSplittingASurrogatePair() {
        mind.remember("  ")
        mind.remember("字".repeat(239) + "🌱")
        assertEquals(239, mind.memories.single().text.length)
        repeat(40) { mind.remember("第 $it 条") }
        assertEquals(32, CompanionMind(mind.encode()).memories.size)
    }
}
