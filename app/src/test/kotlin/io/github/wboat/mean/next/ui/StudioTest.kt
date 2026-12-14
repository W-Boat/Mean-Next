package io.github.wboat.mean.next.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.ComposeView
import io.github.wboat.mean.next.editor.PaperEdit
import io.github.wboat.mean.next.store.Notebook
import io.github.wboat.mean.next.store.Preferences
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
import javax.crypto.KeyGenerator

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36], qualifiers = "zh-rCN-w390dp-h850dp-xhdpi")
@LooperMode(LooperMode.Mode.PAUSED)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StudioTest {
    @get:Rule val files = TemporaryFolder()
    private val secret = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private fun studio() = Studio(RuntimeEnvironment.getApplication(), Notebook(files.root) { secret })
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

    private fun editor(v: View): PaperEdit? {
        if (v is PaperEdit) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) editor(v.getChildAt(i))?.let { return it }
        return null
    }

    @Test fun renderWritingJourney() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val frames = BroadcastFrameClock()
        val owner = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + frames)
        val composer = Recomposer(owner.coroutineContext)
        val app = studio()
        val host = ComposeView(activity.get())
        fun draw(name: String) {
            repeat(18) {
                Snapshot.sendApplyNotifications()
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                frames.sendFrame(SystemClock.uptimeMillis() * 1_000_000L)
            }
            val image = Bitmap.createBitmap(host.width, host.height, Bitmap.Config.ARGB_8888)
            host.draw(Canvas(image))
            val file = File("build/reports/mean-next/$name.png")
            file.parentFile!!.mkdirs()
            file.outputStream().use { assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            image.recycle()
        }
        try {
            await { !app.blocked }
            owner.launch { composer.runRecomposeAndApplyChanges() }
            host.setParentCompositionContext(composer)
            host.setContent { NextTheme(app.prefs.dark) { App(app) } }
            activity.get().setContentView(host)
            draw("01-start")
            val native = requireNotNull(editor(host))
            val sentence = "她把车票放回了口袋。"
            native.editableText.append(sentence)
            native.setSelection(0, sentence.length)
            native.requestRewrite()
            val question = requireNotNull(app.question)
            assertEquals(sentence, question.target.text)
            draw("02-connect")
            // A synthetic response belongs only to this test. No model, API key or network is used.
            question.input = "让她犹豫一下"
            question.answer = "她把票角捋平，才将车票收进口袋。"
            question.complete = true
            draw("03-proposal")
            val patch = requireNotNull(app.adopt(question))
            native.patch(patch.at, patch.removed, patch.inserted, patch.start, patch.end)
            assertNull(app.adopt(question))
            val undo = requireNotNull(app.undo())
            native.patch(undo.at, undo.removed, undo.inserted, undo.start, undo.end)
            assertEquals(sentence, native.text.toString())
            assertEquals(sentence, app.book?.snapshot())
            app.library()
            await { !app.blocked }
            assertEquals(Route.LIBRARY, app.route)
            draw("04-library")
            app.settings(false)
            draw("05-settings")
        } finally {
            host.disposeComposition()
            composer.cancel()
            owner.cancel()
            activity.pause().stop().destroy()
        }
    }
}
