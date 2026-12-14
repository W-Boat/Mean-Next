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
