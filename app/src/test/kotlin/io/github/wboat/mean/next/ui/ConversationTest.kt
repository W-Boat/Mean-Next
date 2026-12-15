package io.github.wboat.mean.next.ui

import android.app.Application
import android.os.Looper
import io.github.wboat.mean.next.store.Notebook
import io.github.wboat.mean.next.store.Preferences
import io.github.wboat.mean.next.text.InkRange
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.time.Duration
import javax.crypto.KeyGenerator

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
@LooperMode(LooperMode.Mode.PAUSED)
class ConversationTest {
    @get:Rule val files = TemporaryFolder()
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val notebook by lazy { Notebook(files.root) { key } }
    private val requests = mutableListOf<List<String>>()
    private val author = "窗外下雨了。还走吗？"
    private val prefs = Preferences(endpoint = "https://example.invalid/", model = "fixture", apiKey = "fixture",
        useMemory = true, description = "句子要短")
    private fun advance(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun await(done: () -> Boolean) {
        val end = System.nanoTime() + 10_000_000_000L
        while (!done() && System.nanoTime() < end) { advance(10); Thread.yield() }
        assertTrue(done())
    }
    private fun open() = Studio(RuntimeEnvironment.getApplication(), notebook) { selected, input, parent, notes ->
        requests.add(listOf(selected, input, parent, notes))
        flowOf("第", "${requests.size}句。")
    }.also { s -> await { !s.blocked }; s.foreground(true) }
    private fun start(options: Preferences = prefs): Studio {
        notebook.setPreferences(options)
        return open().also { it.edit(0, 0, author, true) }
    }
    private fun Studio.current() = requireNotNull(question)
    private fun Studio.quick() { ask(false, quick = true); advance(1) }

    @Test fun foldingAStreamingListKeepsTheRequestAndNeverShowsOrSendsTheWireFormat() {
        val surface = """{"surfaceUpdate":{"surfaceId":"s","components":[{"id":"a","component":{"CheckBox":{"label":{"literalString":"收好车票"},"value":{"literalBoolean":false}}}}]}}""" +
            "\n" + """{"beginRendering":{"surfaceId":"s","root":"a"}}"""
        notebook.setPreferences(prefs)
        val s = Studio(RuntimeEnvironment.getApplication(), notebook) { selected, input, parent, notes ->
            requests += listOf(selected, input, parent, notes)
            kotlinx.coroutines.flow.flow {
                if (requests.size == 1) {
                    emit(surface.take(70)); kotlinx.coroutines.delay(120); emit(surface.drop(70))
                } else emit("格式错误")
            }
        }
        await { !s.blocked }; s.foreground(true); s.edit(0, 0, author, true)
        s.ask(false, inline = true)
        val q = s.current()
        q.style = "A2UI"; q.input = "整理清单"; s.send(q); advance(20)
        assertTrue(q.docked && q.running); assertEquals("", q.answer)
        q.cardStep = 1
        await { !q.running }
        assertTrue(q.complete); assertEquals("- [ ] 收好车票", q.chosen); assertEquals(1, q.cardStep)
        s.follow(q)
        val next = s.current()
        assertTrue(next.docked); assertEquals(q.chosen, next.parent)
        next.style = "A2UI"; next.input = "再列一项"; s.send(next); await { !next.running }
        assertEquals(2, requests.size); assertEquals(q.chosen, requests.last()[2])
        assertTrue(next.error.isNotEmpty()); assertFalse(next.complete); assertNull(next.surface)
        assertEquals("", next.answer); assertNull(s.adopt(next)); assertEquals(author, s.book!!.snapshot())
    }

    @Test fun htmlStaysPrivateUntilCompleteAndOnlyReadableTextIsCarried() {
        notebook.setPreferences(prefs)
        val s = Studio(RuntimeEnvironment.getApplication(), notebook) { selected, input, parent, notes ->
            requests += listOf(selected, input, parent, notes)
            kotlinx.coroutines.flow.flow {
                emit("<h1>猜谜</h1><script>"); kotlinx.coroutines.delay(120); emit("let secret=1;</script><button>看答案</button>")
            }
        }
        await { !s.blocked }; s.foreground(true); s.edit(0, 0, author, true); s.openCard()
        val q = s.current()
        q.input = "出个谜语"; q.style = "HTML"; s.send(q); advance(20)
        assertTrue(q.running); assertEquals("", q.answer); assertNull(q.html)
        q.cardStep = 1; await { !q.running }
        assertTrue(q.complete); assertNotNull(q.html); assertEquals("猜谜", q.chosen); assertEquals(1, q.cardStep)
        s.follow(q)
        val next = s.current()
        assertEquals("自动", next.style); assertEquals("猜谜", next.parent)
        assertSame(q.html, next.history.single().card?.html)
        next.input = "再来"; s.send(next); advance(20); s.stop(next); advance(160)
        assertEquals("猜谜", requests.last()[2]); assertNull(next.html); assertEquals("", next.answer)
        assertEquals(author, s.book!!.snapshot())
    }

    @Test fun modelSelectsEachTurnInOneStreamAndBrokenHtmlNeverMounts() {
        notebook.setPreferences(prefs)
        val s = Studio(RuntimeEnvironment.getApplication(), notebook) { selected, input, parent, notes ->
            requests += listOf(selected, input, parent, notes)
            kotlinx.coroutines.flow.flow {
                when (requests.size) {
                    1 -> {
                        emit("[[HT"); kotlinx.coroutines.delay(80); emit("ML]]我会做一张猜谜卡。\n")
                        kotlinx.coroutines.delay(80); emit("<!doctype html><html><body><h1>猜谜</h1>")
                        kotlinx.coroutines.delay(80); emit("<button>揭晓</button></body></html>")
                    }
                    2 -> emit("可以把答案留到最后。")
                    3 -> emit("[[HTML]]再做一张。\n<html><body><h1>未结束</h1>")
                }
            }
        }
        await { !s.blocked }; s.foreground(true); s.openCard()
        val q = s.current(); assertEquals("自动", q.style); q.input = "猜谜"; s.send(q); advance(25)
        assertEquals("", q.answer); assertNull(q.html); advance(80)
        assertEquals("我会做一张猜谜卡。", q.card.intro); assertFalse(q.receivingCard); advance(80)
        assertTrue(q.receivingCard); assertEquals("", q.answer); assertNull(q.html)
        await { !q.running }; assertEquals(1, q.cardStep); assertNotNull(q.html); assertEquals(1, requests.size)
        s.follow(q); val second = s.current(); second.input = "为什么"; s.send(second); await { !second.running }
        assertEquals("猜谜", requests.last()[2]); assertEquals("可以把答案留到最后。", second.answer); assertNull(second.html)
        s.follow(second); val third = s.current(); third.input = "下一题"; s.send(third); await { !third.running }
        assertEquals(3, requests.size); assertTrue(third.error.contains("完整")); assertNull(third.html)
        assertFalse(third.complete); assertEquals("", third.answer); assertSame(q.html, third.history.first().card?.html)
    }

    @Test fun hashIsOneExplicitRequestWithNoAmbientMemoryOrMutation() {
        val s = start()
        s.quick()
        assertEquals(listOf("还走吗？", "请直接回应这句话。", "", ""), requests.single())
        assertTrue(s.current().complete && s.inlineVisible && !s.expanded)
        s.skip(s.current())
        assertEquals(author, s.book!!.snapshot())
        assertNull(s.question)
        assertTrue(s.marks.isEmpty())
        s.select(6, 0); s.quick()
        assertEquals(author.take(6), requests.last().first())
        assertEquals(author, s.book!!.snapshot())
    }

    @Test fun tappingTemporarilyKeepsAnAnswerAndOnlySendsCommittedTextAfterIdle() {
        val s = start()
        s.quick(); s.follow(s.current())
        val q = s.current()
        assertEquals(listOf("第1句。"), q.thread)
        s.preedit(q, true); s.changeInput(q, "zou"); advance(8000)
        assertEquals(1, requests.size)
        s.changeInput(q, "走"); s.preedit(q, false); advance(2200)
        s.changeInput(q, "走吧"); advance(2900)
        assertEquals(1, requests.size)
        advance(150)
        assertEquals(2, requests.size)
        assertEquals(listOf("", "走吧", "第1句。", ""), requests.last())
        assertEquals(author, s.book!!.snapshot())
        s.skip(q)
        assertEquals(listOf("第1句。"), s.current().thread)
        s.discardTurn(s.current(), 0)
        assertNull(s.question)
        assertEquals(author, s.book!!.snapshot())
    }

    @Test fun laterQuestionsRemainPairedWithTheirAnswersAndOnlyTheChosenParentLeaves() {
        val s = start()
        s.openCard()
        for (prompt in listOf("第一问", "第二问", "第三问")) {
            val q = s.current()
            s.changeInput(q, prompt); s.send(q); advance(1); s.follow(q)
        }
        assertEquals(listOf("第一问", "第二问", "第三问"), s.current().history.map { it.prompt })
        assertEquals(listOf("", "第三问", "第2句。", ""), requests.last())
        s.discardTurn(s.current(), 1)
        assertEquals(ConversationTurn("第三问", "第3句。"), s.current().history.last())
        assertTrue(s.current().docked); assertEquals(author, s.book!!.snapshot())
    }

    @Test fun cancelFocusChangeBackgroundAndNewDocumentStopTimers() {
        val s = start()
        s.quick(); s.follow(s.current())
        val q = s.current()
        s.changeInput(q, "一"); advance(1000); s.pauseChat(q); advance(5000)
        s.changeInput(q, "二"); s.detail(q); advance(5000); s.collapse(q)
        s.changeInput(q, "三"); s.foreground(false); advance(5000); s.foreground(true)
        s.changeInput(q, "四"); s.library(); await { !s.blocked }; s.open(null); advance(5000)
        assertEquals(1, requests.size)
        assertNull(s.adopt(q, turn = 0))
        assertEquals("", s.book!!.snapshot())
    }

    @Test fun privateAndOfflineDoNotDispatchQuickRequestsOrRepeatAfterConnecting() {
        val s = start(prefs.copy(offline = true))
        s.quick(); s.settings(true)
        assertTrue(s.connecting && s.route == Route.PAPER)
        s.savePrefs(prefs); await { !s.blocked }; advance(8000)
        assertTrue(requests.isEmpty())
        s.setPrivate(true); s.quick(); advance(8000)
        assertTrue(requests.isEmpty())
        assertTrue(s.current().quote.isEmpty())
        s.select(0, 6); s.quick(); assertTrue(requests.isEmpty())
        s.send(s.current()); advance(1)
        assertEquals(author.take(6), requests.single().first())
        s.follow(s.current()); assertFalse(s.current().continuous)
    }

    @Test fun adoptingAnOlderReplyKeepsUnsentWordsAndTracksOnlyAiAcrossRestart() {
        val s = start()
        s.quick(); s.follow(s.current()); s.changeInput(s.current(), "未发送")
        assertNotNull(s.adopt(s.current(), turn = 0))
        assertEquals("未发送", s.current().input)
        assertEquals(author + "\n第1句。", s.book!!.snapshot())
        assertEquals(listOf(InkRange(author.length + 1, author.length + 5)), s.marks)
        s.dismissQuestion(); s.undo(); assertTrue(s.marks.isEmpty())
        s.redo(); s.edit(author.length + 2, 1, "二", true)
        s.background(); await { s.saving == SaveState.SAVED }
        val restored = open()
        assertEquals(author + "\n第二句。", restored.book!!.snapshot())
        assertEquals(s.marks, restored.marks); assertEquals(2, restored.marks.size)
        assertNull(restored.question); assertEquals(1, requests.size)
    }

    @Test fun discardedRewriteCannotTurnALaterChatAnswerIntoAReplacement() {
        val s = start(); s.select(0, 6); s.ask(true, inline = true)
        s.send(s.current()); advance(1); s.follow(s.current())
        s.changeInput(s.current(), "另一句"); advance(3100); s.follow(s.current())
        s.discardTurn(s.current(), 0)
        assertNotNull(s.adopt(s.current(), turn = 0))
        assertEquals(author.take(6) + "\n第2句。" + author.drop(6), s.book!!.snapshot())
        s.undo(); assertEquals(author, s.book!!.snapshot())
    }
}
