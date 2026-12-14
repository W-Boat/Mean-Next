package io.github.wboat.mean.next.mind

import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TimingHoldoutTest {
    private val idea = "我在想，海边的钟声和山里的钟声应该不一样。"
    private val scene = "他把花放回瓶里。"

    private fun noon(day: Int): Long = LocalDate.of(2026, 2, 1).plusDays(day.toLong())
        .atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    @Test fun timingNeedsThreeWritingDaysTwentyLabelsAndBothSignsAndRollsBackOnUndo() {
        val mind = CompanionMind()
        val later = noon(5)
        repeat(19) { mind.observe(idea, "wake", noon(it / 8) + it) }
        repeat(5) { mind.observe(idea, "short", noon(3) + it) }
        mind.sample(idea, noon(3) + 6)
        assertTrue(mind.status.contains("19 次"))
        assertNull(mind.decide(idea, later, "", true))
        mind.observe(idea, "accept", noon(3) + 7)
        assertNull(mind.decide(idea, later, "", true))
        assertTrue(mind.undo())
        mind.observe(scene, "dismiss", noon(3) + 8)
        val linked = CompanionMind(mind.encode())
        assertTrue(linked.status.contains("可启用"))
        assertNull(linked.decide(idea, later, "", false))
        val cue = requireNotNull(linked.decide(idea, later, "", true))
        assertTrue(cue.reason.contains("同类"))
        assertFalse(cue.confident)
        assertTrue(linked.undo())
        assertNull(linked.decide(idea, later, "", true))

        val twoDays = CompanionMind()
        twoDays.observe(scene, "dismiss", noon(0))
        repeat(25) { twoDays.observe(idea, "wake", noon(1) + it) }
        assertNull(twoDays.decide(idea, later, "", true))
        twoDays.observe(idea, "wake", noon(2))
        assertTrue(twoDays.decide(idea, later, "", true) != null)
    }

    @Test fun syntheticLaterPausesCompareToQuestionMarksWithoutFeedingTestLabelsBack() {
        val training = CompanionMind()
        repeat(4) { day ->
            repeat(6) { index ->
                training.observe("我一直在想，另一条路会通向第${day * 6 + index}座山。", "wake", noon(day) + index)
            }
            training.observe(scene, "dismiss", noon(day) + 60_000)
            training.observe(scene, "accept", noon(day) + 200_000)
        }
        val policy = CompanionMind(training.encode())
        val before = policy.encode()
        var baselineHits = 0
        var baselineInterruptions = 0
        var coldHits = 0
        var hits = 0
        var interruptions = 0
        var wanted = 0
        // New text and new days, including ambiguous questions with a deliberately negative label.
        for (i in 0 until 100) {
            val now = noon(6 + i / 50) + (i % 50) * 180_000L
            val (line, welcome) = when (i) {
                in 0..19 -> "为什么第${i}颗星星还没出现？" to true
                in 20..39 -> "我不确定，第${i}封信该寄往何处。" to true
                in 40..49 -> "这是我离家的第${i}天，我有点孤独。" to true
                in 50..59 -> "女孩把第${i}页折了起来。" to false
                in 60..69 -> "记录：第${i}次会议什么时候开始？" to false
                in 70..79 -> "她问：“第${i}号座位有人吗？”" to false
                in 80..89 -> "难道还要试第${i}次吗？" to false
                in 90..97 -> "第${i}页印着一丛白花。" to false
                else -> "第${i}个位置还空着吗？" to false
            }
            val baseline = line.last() in "？?"
            val suggested = policy.decide(line, now, "", true) != null
            if (welcome) {
                wanted++
                if (baseline) baselineHits++
                if (policy.decide(line, now, "", false) != null) coldHits++
                if (suggested) hits++
            } else {
                if (baseline) baselineInterruptions++
                if (suggested) interruptions++
            }
        }
        val report = "synthetic chronological holdout n=100, wanted=$wanted, hits=$hits, " +
            "interruptions=$interruptions, coldHits=$coldHits, questionMarkHits=$baselineHits, " +
            "questionMarkInterruptions=$baselineInterruptions"
        println(report)
        assertTrue(report, interruptions <= 2)
        assertTrue(report, hits > baselineHits && hits > coldHits)
        assertTrue(report, interruptions < baselineInterruptions)
        assertEquals(before, policy.encode())
    }
}
