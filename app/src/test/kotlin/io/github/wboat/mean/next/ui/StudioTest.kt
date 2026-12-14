package io.github.wboat.mean.next.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewRootForTest
import io.github.wboat.mean.next.ai.choices
import io.github.wboat.mean.next.editor.PaperEdit
import io.github.wboat.mean.next.store.Draft
import io.github.wboat.mean.next.store.Notebook
import io.github.wboat.mean.next.store.Preferences
import io.github.wboat.mean.next.text.Patch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import java.io.File
import java.time.Duration
import java.util.UUID
import javax.crypto.KeyGenerator

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36], qualifiers = "zh-rCN-w390dp-h850dp-xhdpi")
@LooperMode(LooperMode.Mode.PAUSED)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StudioTest {
    @get:Rule val files = TemporaryFolder()
    private val secret = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val thought = "如果一个人失去了全部记忆，他还是原来的那个人吗？"
    private val dialogue = "她问：“$thought”"
    private val passage = "候车室的钟慢了七分钟。\n" +
        "她把票角捋平，又沿着旧折痕折了回去。玻璃那边，站台上的人一个接一个地走进雨里。\n" +
        "广播里念到她要去的地方。她站起来，将行李箱朝身边拉了拉。\n" +
        "这一次，她没有回头。"
    private fun notebook() = Notebook(files.root) { secret }
    private fun studio() = Studio(RuntimeEnvironment.getApplication(), notebook())
    private fun elapse(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    // Seed before the first AndroidView is mounted. After that all prose goes through the Editable.
    private fun handwritten(text: String, prefs: Preferences = Preferences()): Studio {
        require(!prefs.connected && !prefs.automatic)
        notebook().setPreferences(prefs)
        val app = studio()
        await { !app.blocked }
        app.foreground(true)
        app.edit(0, 0, text, hand = true)
        assertEquals(text, app.book?.snapshot())
        return app
    }
    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + 10_000_000_000L
        while (!condition() && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
            Thread.yield()
        }
        assertTrue("UI or IO operation did not finish", condition())
    }

    @Test fun staleSuggestionsCannotChangeAnotherDraftOrOverwriteNewWords() {
        val s = studio()
        await { !s.blocked }
        s.edit(0, 0, "雨停了。")
        s.select(0, 3)
        s.ask(true)
        val old = requireNotNull(s.question)
        old.answer = "雨声渐歇"
        old.complete = true
        s.edit(4, 0, "天晴了。")
        assertFalse(s.expanded)
        s.reopen()
        assertNull(s.adopt(old))
        s.library()
        await { !s.blocked }
        assertEquals(1, s.heads.size)
        val key = s.heads.single().id
        s.open(null)
        assertNull(s.adopt(old))
        assertEquals("", s.book?.snapshot())
        s.library()
        await { !s.blocked }
        s.open(key)
        await { !s.blocked }
        assertEquals("雨停了。天晴了。", s.book?.snapshot())
    }

    @Test fun privateSettingsAndSavedTextSurviveReopeningWithoutSending() {
        val s = studio()
        await { !s.blocked }
        s.edit(0, 0, "窗外是雨。")
        s.select(2, 4)
        s.ask(true)
        val pending = requireNotNull(s.question)
        pending.input = "轻一点"
        s.settings(true)
        s.savePrefs(Preferences(offline = true, dark = true))
        await { !s.blocked }
        assertSame(pending, s.question)
        s.send(pending)
        assertNull(pending.worker)
        s.background()
        await { s.saving == SaveState.SAVED }
        val next = studio()
        await { !next.blocked }
        assertTrue(next.prefs.dark && next.prefs.offline)
        assertEquals("窗外是雨。", next.book?.snapshot())
        assertEquals("是雨", next.book?.target()?.text)
        assertNull(next.question)
    }

    private fun <T : View> find(v: View, type: Class<T>): T? {
        if (type.isInstance(v)) return type.cast(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) find(v.getChildAt(i), type)?.let { return it }
        return null
    }

    private inner class Scene(val app: Studio, val host: ComposeView, val settle: () -> Unit) {
        val native get() = requireNotNull(find(host, PaperEdit::class.java))

        fun applyPatch(patch: Patch) {
            native.patch(patch.at, patch.removed, patch.inserted, patch.start, patch.end)
            assertEquals(app.book?.snapshot(), native.editableText.toString())
        }

        fun draw(name: String) {
            settle()
            assertTrue("No drawing surface for $name", host.width > 0 && host.height > 0)
            val image = Bitmap.createBitmap(host.width, host.height, Bitmap.Config.ARGB_8888)
            try {
                host.draw(Canvas(image))
                val file = File("build/reports/mean-next/$name.png")
                file.parentFile!!.mkdirs()
                file.outputStream().use { assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally {
                image.recycle()
            }
        }
    }

    private fun render(app: Studio = studio(), scene: Scene.() -> Unit) {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val frames = BroadcastFrameClock()
        var failure: Throwable? = null
        val errors = kotlinx.coroutines.CoroutineExceptionHandler { _, thrown -> failure = thrown }
        val owner = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + frames + errors)
        val composer = Recomposer(owner.coroutineContext)
        val host = ComposeView(activity.get())
        fun settle() {
            repeat(18) {
                Snapshot.sendApplyNotifications()
                elapse(16)
                frames.sendFrame(SystemClock.uptimeMillis() * 1_000_000L)
                failure?.let { throw it }
                // Subcomposed content (including the native instruction input) is mounted at measure time.
                (host.getChildAt(0) as ViewRootForTest).measureAndLayoutForTest()
            }
        }
        try {
            await { !app.blocked }
            assertFalse(app.prefs.connected)
            app.foreground(true)
            owner.launch { composer.runRecomposeAndApplyChanges() }
            host.setParentCompositionContext(composer)
            host.setContent { NextTheme(app.prefs.dark, app.prefs.warm) { App(app) } }
            activity.get().setContentView(host)
            settle()
            Scene(app, host, ::settle).scene()
            failure?.let { throw it }
            app.background()
            await { app.saving != SaveState.WRITING && !app.blocked }
            assertNotEquals(SaveState.FAILED, app.saving)
        } finally {
            app.foreground(false)
            host.disposeComposition()
            composer.cancel()
            owner.cancel()
            activity.pause().stop().destroy()
        }
    }

    @Test fun renderWritingJourney() {
        val archive = notebook()
        val yesterday = System.currentTimeMillis() - Duration.ofDays(1).toMillis()
        listOf("南站\n去程车票的背面还留着一排小字。", "南站\n有人站在出站口，一直等到灯都熄了。",
            "写给十年后那个刚下火车还没有想好去哪里的自己\n离开前，再走一次河边那条街。",
            "窗台上的薄荷\n雨水沿着陶盆的裂纹洇开。"
        ).forEachIndexed { i, text ->
            archive.save(Draft(UUID.randomUUID().toString(), text, 0, 0, yesterday - i * 3_600_000L))
        }
        render {
            draw("01-start")
            val sentence = "她把车票放回了口袋。"
            native.editableText.append(sentence)
            native.setSelection(0, sentence.length)
            native.requestRewrite()
            val question = requireNotNull(app.question)
            assertEquals(sentence, question.target.text)
            draw("02-connect")
            // A synthetic response belongs only to this test. No model, API key or network is used.
            requireNotNull(find(host, InstructionEdit::class.java)).editableText.append("让她犹豫一下")
            assertEquals("让她犹豫一下", question.input)
            question.answer = "她把票角捋平，才将车票收进口袋。"
            question.complete = true
            draw("03-proposal")
            app.protectAndAdopt(question) { applyPatch(it) }
            await { !app.blocked }
            assertEquals(question.answer, native.text.toString())
            assertNull(app.adopt(question))
            applyPatch(requireNotNull(app.undo()))
            assertEquals(sentence, native.text.toString())
            assertEquals(sentence, app.book?.target()?.text)
            applyPatch(requireNotNull(app.redo()))
            assertEquals(question.answer, native.text.toString())
            val id = requireNotNull(app.book).id
            app.library()
            await { !app.blocked }
            assertEquals(Route.LIBRARY, app.route)
            assertEquals(5, app.heads.size)
            draw("04-library")
            app.settings(false)
            draw("05-settings")
            app.back()
            app.open(app.heads.first { it.id != id }.id)
            await { !app.blocked }
            settle()
            assertNotEquals(id, app.book?.id)
            app.library()
            await { !app.blocked }
            app.open(id)
            await { !app.blocked }
            settle()
            assertEquals(question.answer, native.editableText.toString())
        }
    }

    @Test fun standaloneQuestionOffersOneLocalCueAndYieldsToTyping() {
        render(handwritten(thought)) {
            app.pause { true }
            elapse(2_800)
            assertNull(app.question)
            elapse(300)
            val cue = requireNotNull(app.question)
            assertTrue(cue.auto && app.inlineVisible && !app.expanded)
            assertEquals(thought, cue.quote)
            assertEquals("换我问你？", cue.hint)
            assertFalse(cue.running || cue.complete)
            assertNull(cue.worker)
            assertNull(app.adopt(cue))
            assertEquals(thought, native.editableText.toString())
            draw("06-local-cue")
            app.partner()
            assertEquals(Route.PARTNER, app.route)
            assertNull(app.question)
            draw("07-partner")
            app.back()
            settle()
            app.pause { true }
            elapse(3_100)
            assertNull("A second pause must not repeat the cue", app.question)
            val more = "\n如果连名字也忘了呢？"
            val input = requireNotNull(native.onCreateInputConnection(EditorInfo()))
            assertTrue(input.commitText(more, 1))
            app.pause { true }
            elapse(3_100)
            val next = requireNotNull(app.question)
            assertTrue(next.auto)
            assertTrue(input.commitText("我想，", 1))
            assertNull(app.question)
            assertFalse(app.inlineVisible)
            assertNull(app.adopt(next))
            assertEquals(thought + more + "我想，", app.book?.snapshot())
        }
    }

    @Test fun dialogueStaysSilentUntilAnExplicitAtAndOnlyThePickedLineIsInserted() {
        render(handwritten(dialogue, Preferences(motion = false))) {
            var checked = false
            app.pause { checked = true; true }
            elapse(20_000)
            assertTrue("Dialogue must actually reach the pause check", checked)
            assertNull(app.question)
            assertFalse(app.presence || app.inlineVisible || app.mind.hasLearning)
            assertEquals(dialogue, native.editableText.toString())
            draw("08-dialogue")

            val connection = requireNotNull(native.onCreateInputConnection(EditorInfo()))
            assertTrue(connection.commitText("\n", 1))
            val original = "$dialogue\n"
            val revision = requireNotNull(app.book).revision
            assertTrue(connection.commitText("@", 1))
            settle()
            val q = requireNotNull(app.question)
            assertTrue(q.typed && q.includeQuote && app.inlineVisible)
            assertEquals(dialogue, q.quote)
            val field = requireNotNull(find(host, InstructionEdit::class.java))
            val instruction = "给我三个这个人物可能说的回答"
            field.editableText.append(instruction)
            assertEquals(instruction, q.input)
            assertEquals(original, native.editableText.toString())
            assertEquals(revision, app.book?.revision)
            app.background()
            await { app.saving == SaveState.SAVED }
            assertEquals(original, notebook().load(q.target.id).text)
            draw("09-at-instruction")

            // Exercise the production option parser with a completed, entirely local fixture.
            q.style = "备选"
            q.answer = "1. 我不知道。你还会认出我吗？\n2. 那就从今天重新认识我吧。\n3. 他没说话，只把手伸了过来。"
            q.options = choices(q.answer)
            assertEquals(3, q.options.size)
            q.pick = 1
            q.complete = true
            assertNull(q.worker)
            assertEquals(original, app.book?.snapshot())
            draw("10-candidates")
            applyPatch(requireNotNull(app.adopt(q)))
            assertEquals(original + "那就从今天重新认识我吧。", native.editableText.toString())
            applyPatch(requireNotNull(app.undo()))
            assertEquals(original, native.editableText.toString())
            assertNull(app.adopt(q))
        }
    }

    @Test fun solitudeSkipsDetectionAndLearningAndSurvivesReopening() {
        val app = handwritten(thought, Preferences(mode = 0, learning = true))
        assertTrue(app.prefs.learning)
        assertFalse(app.mind.hasLearning)
        val initial = app.mind.encode()
        render(app) {
            var checks = 0
            app.pause { checks++; true }
            elapse(20_000)
            assertEquals(0, checks)
            assertFalse(app.sensing || app.presence || app.inlineVisible)
            assertTrue(app.privatePaper && app.suggestions.isEmpty())
            assertNull(app.question)
            assertEquals(initial, app.mind.encode())
            assertEquals(thought, native.editableText.toString())
            draw("11-solitude")
            app.ask(false, typed = true)
            val oneTime = requireNotNull(app.question)
            assertFalse(oneTime.includeQuote)
            assertTrue(oneTime.quote.isEmpty() && oneTime.situation.isEmpty())
            app.dismissQuestion()
        }
        val reopened = studio()
        await { !reopened.blocked }
        assertEquals(0, reopened.prefs.mode)
        assertTrue(reopened.privatePaper)
        assertEquals(thought, reopened.book?.snapshot())
        assertEquals(initial, reopened.mind.encode())
        assertNull(reopened.question)
    }

    @Test fun quietAliasAcknowledgesLocallyThenLeavesOnlyThePen() {
        render(handwritten(thought, Preferences(learning = true))) {
            val input = requireNotNull(native.onCreateInputConnection(EditorInfo()))
            assertTrue(input.commitText("@", 1))
            settle()
            val q = requireNotNull(app.question)
            requireNotNull(find(host, InstructionEdit::class.java)).editableText.append("~")
            assertEquals("@~", q.literal)
            assertTrue(q.quietOnly)
            assertFalse(app.prefs.connected)
            app.send(q)
            assertNull(q.worker)
            assertNull(app.question)
            assertTrue(app.quiet && app.quietAck)
            draw("12-quiet-ack")
            elapse(1_800)
            assertTrue(app.quiet && !app.quietAck && !app.sensing)
            assertFalse(app.mind.hasLearning)
            assertEquals(thought, app.book?.snapshot())
            draw("13-quiet")
            app.toggleQuiet()
            assertTrue(app.sensing)
        }
    }

    @Test fun clearingThenReopeningRecoversAPrivateCopyWithoutReplacingTheOriginal() {
        val prior = handwritten(passage)
        val id = requireNotNull(prior.book).id
        prior.background()
        await { prior.saving == SaveState.SAVED }
        prior.edit(0, passage.length, "")
        prior.foreground(false)
        prior.background()
        await { prior.saving == SaveState.SAVED }
        render {
            assertEquals(id, app.book?.id)
            assertEquals("", native.editableText.toString())
            app.library()
            await { !app.blocked }
            app.history(id)
            await { !app.blocked }
            assertEquals(id, app.historyId)
            assertTrue(app.versions.isNotEmpty())
            draw("14-history")
            app.viewVersion(app.versions.first().key)
            await { !app.blocked }
            assertEquals(passage, app.preview?.text)
            draw("15-history-preview")
            app.recover()
            await { !app.blocked }
            assertEquals(Route.PAPER, app.route)
            val copy = requireNotNull(app.book).id
            assertNotEquals(id, copy)
            assertTrue(app.privatePaper)
            assertEquals(passage, notebook().load(copy).text)
            assertEquals("", notebook().load(id).text)
            settle()
            assertEquals(passage, native.editableText.toString())
        }
    }

    @Test fun paperColorsShareTheSameManuscriptAndParagraphSpacing() {
        render(handwritten(passage, Preferences(gap = 8))) {
            await { app.saving == SaveState.SAVED }
            draw("16-white-paper")
            fun changePaper(warm: Boolean, dark: Boolean) {
                app.library()
                await { !app.blocked }
                app.settings(false)
                app.savePrefs(app.prefs.copy(warm = warm, dark = dark))
                await { !app.blocked }
                assertEquals(Route.LIBRARY, app.route)
                assertEquals(warm, app.prefs.warm)
                assertEquals(dark, app.prefs.dark)
                app.back()
                settle()
                assertEquals(passage, native.editableText.toString())
            }
            changePaper(warm = true, dark = false)
            draw("17-warm-paper")
            changePaper(warm = false, dark = true)
            draw("18-night-paper")
        }
    }

    @Test fun memoryIsLocalAndCanBeCorrectedForgottenAndReloaded() {
        val s = handwritten(thought, Preferences(learning = true))
        s.manageMind("remember", "", "先问我，不替我续写")
        val key = s.mind.memories.single().id
        assertEquals("", s.guidance)
        s.manageMind("edit", key, "温柔一点，短句")
        s.background()
        val resumed = studio()
        await { !resumed.blocked }
        assertEquals("温柔一点，短句", resumed.mind.memories.single().text)
        assertFalse(resumed.mind.encode().contains(thought))
        resumed.manageMind("forget", key, "")
        val fresh = studio()
        await { !fresh.blocked }
        assertTrue(fresh.mind.memories.isEmpty())
    }

    @Test fun manualCheckpointAndLiveEditDuringAdoptionKeepTheOriginalSafe() {
        val s = handwritten(passage)
        s.library()
        await { !s.blocked }
        val id = requireNotNull(s.book).id
        s.history(id)
        await { !s.blocked }
        s.checkpoint()
        await { !s.blocked }
        assertEquals("手动保存", s.versions.single().reason)
        s.back(); s.back()
        s.select(0, 3)
        s.ask(true)
        val q = requireNotNull(s.question)
        q.answer = "另一处"
        q.complete = true
        var applied = false
        s.protectAndAdopt(q) { applied = true }
        s.edit(passage.length, 0, "后记。", true)
        await { !s.blocked }
        assertFalse(applied)
        assertEquals(passage + "后记。", s.book?.snapshot())
        s.background()
        await { s.saving == SaveState.SAVED }
        assertEquals(passage + "后记。", notebook().load(id).text)
    }

    @Test @Config(qualifiers = "zh-rCN-w320dp-h600dp-port-xhdpi")
    fun narrowScreenWithLargeType() {
        render(handwritten(dialogue, Preferences(size = 22f, warm = true))) {
            assertTrue(host.width < host.height)
            native.setSelection(0, dialogue.length)
            native.requestRewrite()
            assertEquals(dialogue, app.question?.target?.text)
            draw("19-narrow")
        }
    }

    @Test @Config(qualifiers = "zh-rCN-w850dp-h390dp-land-xhdpi")
    fun landscapeNightComparison() {
        render(handwritten(dialogue, Preferences(dark = true))) {
            assertTrue(host.width > host.height)
            native.setSelection(0, dialogue.length)
            native.requestRewrite()
            val q = requireNotNull(app.question)
            q.input = "让她说得更慢些"
            q.answer = "她停了停，才问：“他要是什么都不记得了，还是从前那个人吗？”"
            q.complete = true
            draw("20-landscape")
            val bitmap = Bitmap.createBitmap(host.width, host.height, Bitmap.Config.ARGB_8888)
            try {
                host.draw(Canvas(bitmap))
                // The left side excludes action buttons. Check actual lines of blue suggestion ink.
                val rows = (host.height / 2 until host.height - 100).count { y ->
                    (host.width / 10 until host.width / 2).count { x ->
                        val pixel = bitmap.getPixel(x, y)
                        android.graphics.Color.blue(pixel) - android.graphics.Color.red(pixel) > 45
                    } > 10
                }
                assertTrue("横屏应直接看见建议正文，检测到 $rows 行像素", rows >= 18)
            } finally { bitmap.recycle() }
            assertEquals(dialogue, native.editableText.toString())
        }
    }
}
