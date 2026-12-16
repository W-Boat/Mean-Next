package io.github.wboat.mean.next.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.os.Looper
import android.os.SystemClock
import android.text.TextPaint
import android.text.style.CharacterStyle
import android.text.style.LeadingMarginSpan
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import io.github.wboat.mean.next.ai.choices
import io.github.wboat.mean.next.editor.PaperEdit
import io.github.wboat.mean.next.store.Draft
import io.github.wboat.mean.next.store.Notebook
import io.github.wboat.mean.next.store.Preferences
import io.github.wboat.mean.next.store.*
import io.github.wboat.mean.next.text.InkRange
import io.github.wboat.mean.next.text.Patch
import io.github.wboat.mean.next.text.TextChange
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
        assertTrue(s.connecting && s.inlineVisible && s.route == Route.PAPER)
        s.savePrefs(Preferences(offline = true, dark = true))
        await { !s.blocked }
        assertFalse(s.connecting)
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

    private inner class Scene(val app: Studio, val host: ComposeView, val settle: () -> Unit, val frames: (Int) -> Unit) {
        val native get() = requireNotNull(find(host, PaperEdit::class.java))

        fun visible(view: View) {
            val rect = Rect()
            assertTrue("${view.javaClass.simpleName} is not visible", view.isAttachedToWindow && view.isShown &&
                view.alpha > 0f && view.getGlobalVisibleRect(rect) && !rect.isEmpty)
        }

        fun instruction(): InstructionEdit {
            settle()
            assertEquals(Route.PAPER, app.route)
            assertTrue(app.inlineVisible)
            visible(native)
            node("inline")
            return requireNotNull(find(host, InstructionEdit::class.java)).also(::visible)
        }

        // Use the clipped bounds of the actual Compose nodes, including scroll containers.
        fun node(label: String, index: Int = 0): SemanticsNode {
            val root = (host.getChildAt(0) as ViewRootForTest).semanticsOwner.unmergedRootSemanticsNode
            val matches = mutableListOf<SemanticsNode>()
            fun visit(n: SemanticsNode) {
                if (n.config.getOrNull(SemanticsProperties.TestTag) == label ||
                    n.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true ||
                    n.config.getOrNull(SemanticsProperties.Text)?.any { it.text == label } == true) matches.add(n)
                n.children.forEach(::visit)
            }
            visit(root)
            val found = requireNotNull(matches.getOrNull(index)) { "Missing $label [$index]" }
            val b = found.boundsInRoot
            assertTrue("Clipped $label at $b", b.width > 0 && b.height > 0 && b.center.x in 0f..host.width.toFloat() &&
                b.center.y in 0f..host.height.toFloat())
            return found
        }

        fun touch(label: String, swipeDp: Int = 0, reverse: Boolean = false, settleAfter: Boolean = true) {
            val point = node(label).boundsInRoot.center
            val start = SystemClock.uptimeMillis()
            fun dispatch(action: Int, offset: Float) {
                val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action,
                    point.x + offset, point.y, 0)
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                try { assertTrue("Touch rejected for $label", host.dispatchTouchEvent(event)) }
                finally { event.recycle() }
            }
            dispatch(MotionEvent.ACTION_DOWN, 0f)
            val dx = swipeDp * host.resources.displayMetrics.density
            if (swipeDp != 0) for (step in 1..4) {
                elapse(16)
                dispatch(MotionEvent.ACTION_MOVE, dx * step / 4f)
            }
            elapse(16)
            if (reverse) {
                dispatch(MotionEvent.ACTION_MOVE, 0f)
                elapse(16)
            }
            dispatch(MotionEvent.ACTION_UP, if (reverse) 0f else dx)
            if (settleAfter) settle()
        }

        fun awaitNode(label: String) {
            await { settle(); runCatching { node(label) }.isSuccess }
        }

        fun complete(q: Question, text: String) {
            assertSame(q, app.question)
            assertFalse(app.prefs.connected || q.running)
            assertNull(q.worker)
            app.collapse(q)
            q.error = ""
            q.answer = text
            q.complete = true
            settle()
            visible(native)
            node("inline")
            node("complete-answer")
        }

        fun assertBlue(bitmap: Bitmap, label: String, index: Int = 0) {
            val b = node(label, index).boundsInRoot
            val left = b.left.toInt().coerceAtLeast(0)
            val row = IntArray(minOf(bitmap.width, b.right.toInt()) - left)
            val rows = (b.top.toInt().coerceAtLeast(0) until minOf(bitmap.height, b.bottom.toInt())).count { y ->
                bitmap.getPixels(row, 0, row.size, left, y, row.size, 1)
                row.count { Color.blue(it) - Color.red(it) > 45 } > 10
            }
            assertTrue("$label [$index] 应直接看见建议正文，检测到 $rows 行像素", rows >= 18)
        }

        fun paintAt(at: Int): TextPaint {
            val paint = TextPaint(native.paint).apply { color = native.currentTextColor }
            native.editableText.getSpans(at, at + 1, CharacterStyle::class.java).forEach { it.updateDrawState(paint) }
            return paint
        }

        fun applyPatch(patch: Patch) {
            native.patch(patch.at, patch.removed, patch.inserted, patch.start, patch.end)
            assertEquals(app.book?.snapshot(), native.editableText.toString())
        }

        fun draw(name: String, checkImage: (Bitmap) -> Unit = {}) {
            settle()
            capture(name, checkImage)
        }

        fun capture(name: String, checkImage: (Bitmap) -> Unit = {}) {
            assertTrue("No drawing surface for $name", host.width > 0 && host.height > 0)
            val image = Bitmap.createBitmap(host.width, host.height, Bitmap.Config.ARGB_8888)
            try {
                host.draw(Canvas(image))
                val file = File("build/reports/mean-next/$name.png")
                file.parentFile!!.mkdirs()
                file.outputStream().use { assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                checkImage(image)
            } finally {
                image.recycle()
            }
        }
    }

    private fun render(app: Studio = studio(), fontScale: Float = 1f,
                       content: @Composable (Studio) -> Unit = { App(it) }, scene: Scene.() -> Unit) {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val frames = BroadcastFrameClock()
        var failure: Throwable? = null
        val errors = kotlinx.coroutines.CoroutineExceptionHandler { _, thrown -> failure = thrown }
        val owner = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + frames + errors)
        val composer = Recomposer(owner.coroutineContext)
        val host = ComposeView(activity.get())
        fun advanceFrames(count: Int) {
            repeat(count) {
                Snapshot.sendApplyNotifications()
                elapse(16)
                frames.sendFrame(SystemClock.uptimeMillis() * 1_000_000L)
                failure?.let { throw it }
                // Subcomposed content (including the native instruction input) is mounted at measure time.
                (host.getChildAt(0) as ViewRootForTest).measureAndLayoutForTest()
            }
        }
        fun settle() = advanceFrames(18)
        try {
            await { !app.blocked }
            assertFalse(app.prefs.connected)
            app.foreground(true)
            owner.launch { composer.runRecomposeAndApplyChanges() }
            host.setParentCompositionContext(composer)
            host.setContent {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                    NextTheme(app.prefs.dark, app.prefs.warm) { content(app) }
                }
            }
            activity.get().setContentView(host)
            settle()
            Scene(app, host, ::settle, ::advanceFrames).scene()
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

    @Test fun deskMenusAndReadModeDoNotWritePresentationIntoTheDraft() {
        val original = "# 南站\n\n$passage\n\n## 到站\n\n> 七点出发\n\n- [x] 买票\n- [ ] 寄信\n\n`G102` **晚点**。"
        render(handwritten(original, Preferences(motion = false))) {
            native.setSelection(0)
            native.restoreViewport(0, 0)
            touch("本篇文稿")
            node("desk-read")
            draw("31-desk")
            touch("desk-outline")
            awaitNode("到站")
            node("outline-list")
            draw("32-outline")
            touch("到站")
            assertEquals(original.indexOf("## 到站"), app.book?.end)
            app.returnToOrigin()
            assertEquals(0, app.book?.end)
            app.openDesk("read")
            repeat(4) { settle() }
            node("reading")
            draw("33-reading")
            app.closeDesk(); settle()
            assertEquals(original, native.editableText.toString())
            app.openDesk("type"); settle()
            draw("34-format-choice")
            touch("format-1")
            assertFalse(app.markdown)
            native.setSelection(0, 4)
            app.openDesk("export")
            draw("35-export-selection")
            app.closeDesk(); app.openDesk("counts")
            draw("36-word-count")
            assertEquals(original, app.book?.snapshot())
            app.background(); await { app.saving == SaveState.SAVED }
            assertEquals(0, notebook().load(requireNotNull(app.book).id).format)
        }
    }

    @Test fun findPreviewApplyUndoAndCompareHistory() {
        val original = "南站的雨还没停。\n离南站还有七分钟。\n车票上印的是南站。"
        render(handwritten(original, Preferences(motion = false))) {
            native.setSelection(0, 2)
            app.openDesk("find")
            repeat(4) { settle() }
            node("find-text")
            awaitNode("find-count")
            draw("37-find")
            touch("find-replace")
            val edit = node("replace-text").config[SemanticsActions.SetText].action
            assertTrue(edit?.invoke(AnnotatedString("北站")) == true)
            settle()
            draw("38-replace")
            touch("find-preview")
            repeat(3) { settle() }
            awaitNode("find-confirm")
            node("revision-preview")
            draw("39-preview")
            assertEquals(original, app.book?.snapshot())
            touch("find-confirm")
            await { !app.deskBusy }; settle()
            val changed = original.replace("南站", "北站")
            assertEquals(changed, native.editableText.toString())
            applyPatch(requireNotNull(app.undo()))
            assertEquals(original, native.editableText.toString())
            applyPatch(requireNotNull(app.redo()))
            assertEquals(changed, native.editableText.toString())
            app.library(true); await { !app.blocked }
            app.viewVersion(app.versions.first { it.reason == "批量修改前" }.key)
            await { !app.blocked }; settle()
            assertEquals(original, app.preview?.text)
            assertEquals(changed, app.historyCurrent?.text)
            awaitNode("history-ready")
            node("history-diff")
            draw("40-history-diff")
        }
    }

    @Test fun pasteAndTypographyRespectSelectionAndUndo() {
        render(handwritten(passage, Preferences(motion = false, warm = true, focus = 2, rules = 2, spaces = true))) {
            native.setSelection(16)
            draw("41-ruled-focus")
            native.setSelection(3, 0)
            assertTrue(app.pasteText("北站\n\n雨后"))
            draw("42-paste")
            app.closeDesk()
            assertEquals(3, native.selectionStart)
            assertEquals(0, native.selectionEnd)
            assertEquals(passage, native.editableText.toString())
            assertTrue(app.pasteText("北站\n\n雨后")); settle()
            touch("paste-clean")
            assertEquals("北站\n雨后" + passage.drop(3), native.editableText.toString())
            applyPatch(requireNotNull(app.undo()))
            assertEquals(passage, native.editableText.toString())
            native.setSelection(0)
            app.openDesk("format")
            repeat(2) { settle() }
            node("revision-format")
            draw("43-typeset")
            app.closeDesk(); settle()
            touch("more"); touch("tool-tab-SYMBOLS")
            draw("44-punctuation")
            touch("tool-tab-PINS"); touch("tool-rows-2")
            assertEquals(2, app.prefs.toolRows)
            draw("45-pins")
            touch("order-s:“”")
            draw("61-pin-selected")
            touch("order-s:“”")
            touch("tool-tab-TEMPLATES"); touch("template-new")
            node("template-name")
            draw("46-template")
        }
    }

    @Test @Config(qualifiers = "zh-rCN-w720dp-h1024dp-port-xhdpi")
    fun fullGlyphGalleryLightAndDark() {
        render(content = { GlyphSheet() }) {
            node("glyph-sheet"); node("glyph-PARTNER"); node("glyph-FOOTNOTE")
            draw("47-glyphs")
            app.savePrefs(app.prefs.copy(dark = true)); await { !app.blocked }
            draw("48-glyphs-night")
        }
    }

    @Test fun writeFailureKeepsTheOnlyCopyAndAllowsRetry() {
        val unavailable = java.util.concurrent.atomic.AtomicBoolean(true)
        val archive = Notebook(files.root) { if (unavailable.get()) throw java.io.IOException("storage unavailable") else secret }
        val model = Studio(RuntimeEnvironment.getApplication(), archive)
        render(model) {
            native.editableText.append(passage)
            app.flush(); await { app.saving == SaveState.FAILED }
            settle(); node("另存全文"); node("重试保存"); node("复制全文")
            draw("49-storage-failure")
            assertEquals(passage, native.editableText.toString())
            unavailable.set(false)
            touch("重试保存"); await { app.saving == SaveState.SAVED }
            assertEquals(passage, archive.load(requireNotNull(app.book).id).text)
        }
    }

    @Test fun heldSelectionExposesFourActionsAndReleaseAtCenterCancels() {
        render(handwritten(passage, Preferences(motion = false))) {
            val layout = requireNotNull(native.layout)
            val line = 3
            val start = layout.getLineStart(line)
            val end = layout.getLineVisibleEnd(line)
            native.setSelection(start, end)
            settle()
            val x = (layout.getLineLeft(line) + layout.getLineRight(line)) / 2 + native.compoundPaddingLeft
            val y = layout.getLineBaseline(line) + native.extendedPaddingTop - native.scrollY - native.textSize * .4f
            val time = SystemClock.uptimeMillis()
            fun event(action: Int) {
                val e = MotionEvent.obtain(time, SystemClock.uptimeMillis(), action, x, y, 0)
                try { assertTrue(native.dispatchTouchEvent(e)) } finally { e.recycle() }
            }
            draw("50-selection")
            event(MotionEvent.ACTION_DOWN); elapse(android.view.ViewConfiguration.getLongPressTimeout() + 50L)
            draw("51-four-actions")
            event(MotionEvent.ACTION_UP)
            assertNull(app.question)
            assertEquals(passage, app.book?.snapshot())
        }
    }

    @Test @Config(qualifiers = "zh-rCN-w320dp-h600dp-port-xhdpi")
    fun narrowLargeControlsAndInlineForm() {
        render(handwritten(dialogue, Preferences(size = 22f, motion = false)), fontScale = 2f) {
            touch("本篇文稿")
            draw("52-double-size")
            app.closeDesk(); settle()
            native.setSelection(0, dialogue.length); native.requestRewrite()
            instruction(); draw("53-large-instruction")
        }
    }

    @Test fun cardStopsFollowTheFingerEvenWithAnInterruptedOrVeryShortViewport() {
        val stops = listOf(48f, 72f, 188f, 310f, 510f)
        assertEquals(3, cardStop(stops, 3, 310f, 19f, 20f))
        assertEquals(2, cardStop(stops, 3, 310f, 25f, 20f))
        assertEquals(3, cardStop(stops, 4, 340f, 28f, 20f))
        assertEquals(4, cardStop(stops, 3, 310f, -200f, 20f))
        assertEquals(1, cardStop(listOf(48f, 72f, 188f, 188f, 188f), 4, 188f, 26f, 20f))
        val spaces = (0..850).map { cardSpace(it.dp).value }
        assertEquals(48f, spaces.first(), .001f)
        assertTrue(spaces.zipWithNext().all { (a, b) -> b - a in 0f..1f })
    }

    @Test fun coldRestorePublishesThePreparedPrivateDraftWithCountsAndSelection() {
        val archive = notebook()
        val id = UUID.randomUUID().toString()
        val source = "初雪落下了。".repeat(50_000)
        archive.setPreferences(Preferences(serif = false, punctuation = false, dark = true))
        archive.save(Draft(id, source, 299999, 299994, 123456L, first = 299880, offset = 7,
            ink = listOf(InkRange(0, 2)), format = 0))
        archive.setPrivatePapers(setOf(id))
        archive.setLastId(id)
        val s = studio()
        await { !s.blocked }
        val paper = requireNotNull(s.book)
        assertEquals(id, paper.id); assertEquals(source, paper.snapshot())
        assertEquals(299999, paper.start); assertEquals(299994, paper.end)
        assertEquals(299880 to 7, s.viewport)
        assertTrue(s.privatePaper && !s.sensing && s.prefs.dark && !s.markdown)
        assertNull(s.pageFont)
        val counts = paper.counts(s.prefs.punctuation, s.prefs.englishWords)
        assertEquals(250000, counts.total); assertEquals(5, counts.selected); assertEquals(2, counts.ai)
        assertEquals(SaveState.SAVED, s.saving)
    }

    @Test fun firstTapKeepsOneEditorAndOnePreeditThroughoutTheInsetAnimation() {
        val archive = notebook()
        val id = UUID.randomUUID().toString()
        val source = "候车室的钟慢了七分钟。\n她把票角捋平。\n"
        archive.save(Draft(id, source, source.length, source.length, 123456L))
        archive.setPreferences(Preferences(toolRows = 2, strip = true))
        archive.setLastId(id)
        val progress = mutableStateOf(0f)
        render(studio(), content = { s ->
            MotionFeedback(true) {
                androidx.compose.material3.Surface {
                    Writing(s, requireNotNull(s.book), progress, WindowInsets(bottom = (progress.value * 540).toInt()))
                }
            }
        }) {
            val paper = native
            val buffer = paper.editableText
            val resting = paper.height
            assertNotNull(app.pageFont)
            assertEquals(source, buffer.toString())
            capture("87-restored")
            touch("paper", settleAfter = false)
            assertTrue(paper.isFocused)
            val input = requireNotNull(paper.onCreateInputConnection(EditorInfo()))
            var top = node("open-card").boundsInRoot.top
            for (step in 1..10) {
                progress.value = step / 10f
                if (step == 2) input.setComposingText("yu", 1)
                frames(3)
                val next = node("open-card").boundsInRoot.top
                assertTrue("$step / $top -> $next", next < top)
                top = next
                assertSame(paper, native); assertSame(buffer, paper.editableText)
                assertTrue(paper.isFocused)
                if (step < 10) assertEquals("height at $step, lines=${paper.layout?.height}, scroll=${paper.scrollY}, " +
                    "selection=${paper.selectionStart}..${paper.selectionEnd}", resting, paper.height)
                if (step >= 2) {
                    assertTrue(paper.composing)
                    assertEquals(source + "yu", buffer.toString())
                }
                if (step == 6) capture("88-first-preedit")
            }
            assertTrue(paper.height <= resting - 540)
            input.commitText("雨", 1); settle()
            assertFalse(paper.composing); assertEquals(source + "雨", app.book!!.snapshot())
            assertEquals(source + "雨", buffer.toString()); assertEquals(buffer.length, paper.selectionEnd)
            capture("89-first-commit")
            progress.value = 0f; settle()
            assertEquals(resting, paper.height); assertSame(buffer, native.editableText)
        }
    }

    @Test fun bottomBarTracksPhysicalReversalWithoutReplayingSaveOrFloatingMotion() {
        val archive = notebook()
        val id = UUID.randomUUID().toString()
        val source = "候车室的钟慢了七分钟。\n她把票角捋平。\n"
        val custom = requireNotNull(io.github.wboat.mean.next.tools.Toolbox(split = 6).encode())
        archive.save(Draft(id, source, source.length, source.length, 123456L))
        archive.setPreferences(Preferences(toolRows = 2, toolbar = custom))
        archive.setLastId(id)
        val heights = mutableStateOf(Triple(0, 0, 0))
        val visible = mutableStateOf(false)
        lateinit var progress: androidx.compose.runtime.State<Float>
        render(studio(), content = { s ->
            MotionFeedback(true) {
                val (from, to, now) = heights.value
                val ime = WindowInsets(bottom = now)
                progress = keyboardReveal(visible.value, ime, WindowInsets(bottom = from), WindowInsets(bottom = to), WindowInsets(bottom = 0))
                androidx.compose.material3.Surface { Writing(s, requireNotNull(s.book), progress, ime) }
            }
        }) {
            val paper = native
            val resting = node("open-card").boundsInRoot
            assertEquals(6, app.restoredToolbar?.split)
            node("18 字")
            touch("paper", settleAfter = false)
            fun sample(from: Int, to: Int, now: Int, expected: Float): Float {
                heights.value = Triple(from, to, now); visible.value = to > 0
                frames(3)
                assertEquals("$from / $to / $now", expected, progress.value, .001f)
                val rect = node("open-card").boundsInRoot
                assertEquals(resting.left, rect.left, .5f)
                assertEquals(resting.top - now - 48f * host.resources.displayMetrics.density * expected, rect.top, 1f)
                assertSame(paper, native); assertTrue(paper.isFocused)
                assertEquals(source, paper.editableText.toString())
                return rect.top
            }
            val mid = sample(0, 540, 324, .6f)
            assertEquals(mid, sample(324, 0, 324, .6f), .5f)
            sample(324, 0, 216, .4f)
            sample(216, 540, 216, .4f)
            sample(540, 540, 540, 1f)
            sample(540, 600, 570, 1f)
            sample(600, 600, 600, 1f)
            sample(600, 0, 480, .8f)
            capture("92-bottom-double")
            sample(600, 0, 300, .5f)
            capture("90-bottom-closing") { image ->
                val start = node("open-card").boundsInRoot.center.y.toInt() + (24 * host.resources.displayMetrics.density).toInt()
                val pixels = IntArray(image.width)
                for (y in start + 1 until image.height - 300) {
                    image.getPixels(pixels, 0, image.width, 0, y, image.width, 1)
                    assertTrue("clipped second row at $y", pixels.all { it == image.getPixel(0, start + 1) })
                }
            }
            sample(0, 0, 0, 0f); capture("91-bottom-rest")
            repeat(8) { frames(1); assertEquals(resting, node("open-card").boundsInRoot); node("18 字") }
            visible.value = true; settle(); assertEquals(1f, progress.value, .001f)
            visible.value = false; settle(); assertEquals(0f, progress.value, .001f)
            assertEquals(resting, node("open-card").boundsInRoot)
            assertEquals(source, app.book!!.snapshot())
        }
    }

    @Test fun toolbarFollowsInsetsAndReversesWithoutMovingCommandsOrReplacingTheEditor() {
        assertEquals(.5f, keyboardFraction(0, 600, 300, 1f))
        assertEquals(.5f, keyboardFraction(600, 0, 300, 0f))
        assertEquals(1f, keyboardFraction(600, 720, 630, 0f))
        assertEquals(1f, keyboardFraction(600, 600, 0, 0f))
        assertEquals(1f, keyboardFraction(0, 0, 600, .2f))
        assertEquals(.4f, keyboardFraction(0, 0, 0, .4f))
        val progress = mutableStateOf(0f)
        render(handwritten(passage, Preferences(toolRows = 2, strip = true)), content = { s ->
            MotionFeedback(true) { Writing(s, requireNotNull(s.book), progress) }
        }) {
            val paper = native
            fun position() = node("open-card").boundsInRoot
            draw("73-tools-hidden"); val start = position()
            progress.value = .6f; frames(4); capture("74-tools-moving"); val mid = position()
            progress.value = 1f; frames(4); capture("75-tools-open"); val end = position()
            assertEquals(start.left, mid.left, 1f); assertEquals(start.left, end.left, 1f)
            assertTrue("$start $mid $end", start.top > mid.top && mid.top > end.top)
            progress.value = .6f; frames(4); assertEquals(mid.top, position().top, 1f)
            progress.value = 0f; frames(4); assertEquals(start.top, position().top, 1f)
            assertSame(paper, native); assertEquals(passage, native.editableText.toString())
        }
    }

    @Test fun repeatedQuickInputDoesNotReplayAPressOrShiftNeighbourKeys() {
        val progress = mutableStateOf(1f)
        render(handwritten(passage, Preferences(toolRows = 2, strip = true)), content = { s ->
            MotionFeedback(true) { Writing(s, requireNotNull(s.book), progress) }
        }) {
            val paper = native
            paper.requestFocus(); paper.setSelection(paper.length()); settle()
            val key = "symbol-《》"
            val bounds = node(key).boundsInRoot
            val other = node("symbol-“”").boundsInRoot
            fun pixels(): IntArray {
                val image = Bitmap.createBitmap(host.width, host.height, Bitmap.Config.ARGB_8888)
                host.draw(Canvas(image))
                val w = bounds.width.toInt(); val h = bounds.height.toInt()
                return IntArray(w * h).also {
                    image.getPixels(it, 0, w, bounds.left.toInt(), bounds.top.toInt(), w, h)
                    image.recycle()
                }
            }
            val before = pixels()
            repeat(3) { tap ->
                touch(key, settleAfter = false)
                repeat(4) { frames(1); assertEquals(bounds, node(key).boundsInRoot); assertEquals(other, node("symbol-“”").boundsInRoot)
                    assertArrayEquals(before, pixels()) }
                assertEquals(passage + "《".repeat(tap + 1) + "》".repeat(tap + 1), paper.text.toString())
                assertSame(paper, native); assertTrue(paper.isFocused)
            }
        }
    }

    @Test fun cardReversesMidFlightAndDisablingMotionSettlesWithoutReplacingTheEditor() {
        val moving = mutableStateOf(true)
        render(handwritten(passage), content = { s ->
            MotionFeedback(moving.value) { Writing(s, requireNotNull(s.book)) }
        }) {
            val paper = native
            app.openCard()
            val q = requireNotNull(app.question)
            q.input = "如果把结尾停在一个动作上呢？"
            q.answer = "她把行李箱往身边拉了拉。\n\n让那张车票再出现一次，和开头的折痕呼应。"
            q.complete = true
            fun height() = node("answer-card").boundsInRoot.height
            draw("70-motion-start")
            val initial = height()
            q.cardStep = 4
            frames(5)
            val mid = height()
            capture("71-motion-rising")
            settle()
            val full = height()
            assertTrue("$initial < $mid < $full", initial < mid && mid < full)
            q.cardStep = 2
            frames(5)
            val descending = height()
            assertTrue(descending < full)
            q.cardStep = 4
            frames(5)
            assertTrue(height() > descending)
            moving.value = false
            frames(3)
            assertEquals(full, height(), 1f)
            capture("72-motion-rest")
            q.cardStep = 3
            frames(3)
            assertEquals(initial, height(), 1f)
            assertSame(paper, native); assertSame(q, app.question)
            assertEquals(passage, native.editableText.toString())
            assertNull(q.worker)
        }
    }

    @Test fun longAnswerCanFoldWithoutDiscardingTheReplyOrItsTarget() {
        render(handwritten(passage, Preferences(motion = false, warm = true))) {
            app.ask(false, inline = true)
            val q = requireNotNull(app.question)
            q.input = "怎么让结尾再含蓄一点？"
            q.answer = "先收掉最后一句，停在她把行李箱拉近的地方。读者已经看见她做了决定。\n\n" +
                "那张车票还可以再出现一次。她上车前把票角捋平，这回没有再折回去。让手上的动作替她说完。\n\n" +
                "开头的钟慢了七分钟。要是想把这个细节也收回来，可以在车开之后，让她看一眼腕表。"
            q.style = "展开"; q.complete = true
            settle(); node("card-text"); draw("62-answer-card")
            touch("card-fold"); assertEquals(1, q.cardStep); draw("63-answer-edge")
            touch("card-handle"); assertEquals(3, q.cardStep)
            touch("向上展开"); assertEquals(4, q.cardStep); draw("64-answer-full")
            touch("回看与反馈"); node("inline-compare"); touch("card-resume")
            q.cardStep = 0; draw("67-answer-line"); touch("card-edge"); assertEquals(3, q.cardStep)
            assertSame(q, app.question); assertEquals(passage, native.editableText.toString())
            touch("关闭回答"); assertNull(app.question)
            app.ask(false, inline = true)
            val short = requireNotNull(app.question)
            short.answer = "让车票再出现一次。"; short.complete = true
            settle(); node("inline"); assertFalse(short.docked)
        }
    }

    @Test @Config(qualifiers = "zh-rCN-w320dp-h600dp-port-xhdpi")
    fun longAnswerInLargeNightModeKeepsIconsAndOriginalTextReachable() {
        render(handwritten(dialogue, Preferences(motion = false, dark = true)), fontScale = 1.45f) {
            touch("ask"); touch("inline-scope"); touch("长回答")
            val q = requireNotNull(app.question)
            assertEquals("展开", q.style)
            app.collapse(q); q.input = "这句应该怎么接？"
            q.answer = "可以让他只做一个熟悉的动作。比如，他没有回答，伸手把她面前那杯茶的杯柄转向左边。"
            q.complete = true
            draw("68-card-night"); node("card-adopt"); node("card-fold"); node("card-text"); visible(native)
            assertEquals(dialogue, native.editableText.toString())
        }
    }

    @Test fun localChecklistKeepsOnlyVisibleTextAndPreservesTheAuthor() {
        render(handwritten(passage, Preferences(motion = false))) {
            app.ask(false, inline = true)
            val q = requireNotNull(app.question)
            val raw = """{"surfaceUpdate":{"surfaceId":"plan","components":[{"id":"root","component":{"Column":{"children":{"explicitList":["title","note","line","one","two","three"]}}}},{"id":"title","component":{"Text":{"text":{"literalString":"候车室这一场"},"usageHint":"h1"}}},{"id":"note","component":{"Text":{"text":{"literalString":"把决定藏在动作里。通读一遍，看看这三处够不够。"}}}},{"id":"line","component":{"Divider":{}}},{"id":"one","component":{"CheckBox":{"label":{"literalString":"开头留下慢了七分钟的钟"},"value":{"literalBoolean":true}}}},{"id":"two","component":{"CheckBox":{"label":{"literalString":"让票角的折痕再出现一次"},"value":{"literalBoolean":false}}}},{"id":"three","component":{"CheckBox":{"label":{"literalString":"试着删去最后一句"},"value":{"literalBoolean":false}}}}]}}
{"beginRendering":{"surfaceId":"plan","root":"root"}}"""
            val surface = requireNotNull(io.github.wboat.mean.next.ai.parseAnswerSurface(raw))
            q.style = "A2UI"; q.surface = surface; q.answer = surface.plainText; q.complete = true
            draw("65-checklist"); touch("card-check-4"); draw("66-checked")
            assertTrue(q.chosen.contains("- [x] 让票角")); assertFalse(q.chosen.contains("surfaceUpdate"))
            assertNull(q.worker); assertEquals(passage, native.editableText.toString())
            touch("card-fold"); touch("card-handle"); assertTrue(q.surface!!.items[4].checked)
            touch("card-adopt"); await { !app.blocked }; settle()
            assertEquals(passage + "\n" + q.answer, native.editableText.toString())
            applyPatch(requireNotNull(app.undo())); assertEquals(passage, native.editableText.toString())
        }
    }

    @Test fun stagedChangesRejectEditsWhileSavingTheirRecoveryPoint() {
        val s = handwritten(passage)
        s.openDesk("format")
        s.commitChanges(listOf(TextChange(0, 1, "一")))
        s.edit(0, 0, "新")
        await { !s.deskBusy }
        assertNotNull(s.deskError)
        assertEquals("新$passage", s.book?.snapshot())
        s.closeDesk()
        s.openDesk("find")
        s.commitChanges(listOf(TextChange(0, 1, "旧")))
        s.foreground(false)
        s.background(); await { s.saving == SaveState.SAVED }
        assertEquals("新$passage", notebook().load(requireNotNull(s.book).id).text)
    }

    @Test fun copyAndExportCanApplyIndependentNonDestructiveRules() {
        val value = "　　甲\n　乙\n\n丙\n"
        assertSame(value, outputText(value, false, false))
        assertEquals("甲\n乙\n\n丙\n", outputText(value, false, true))
        assertEquals("　　甲\n\n　乙\n\n丙\n", outputText(value, true, false))
        assertEquals("甲\n\n乙\n\n丙\n", outputText(value, true, true))
    }

    @Test fun inlineNestedImeCommitCannotSendAndReversingSwipeDoesNotAdopt() {
        render(handwritten(passage, Preferences(motion = false))) {
            native.setSelection(0, 3)
            native.requestRewrite()
            val question = requireNotNull(app.question)
            val input = requireNotNull(instruction().onCreateInputConnection(EditorInfo()))
            input.beginBatchEdit(); input.beginBatchEdit()
            input.setComposingText("gai", 1)
            input.performEditorAction(EditorInfo.IME_ACTION_SEND)
            assertTrue(question.preediting)
            input.commitText("改", 1)
            input.endBatchEdit()
            input.performEditorAction(EditorInfo.IME_ACTION_SEND)
            assertTrue(question.preediting)
            input.endBatchEdit()
            assertEquals("改", question.input)
            assertFalse(app.connecting || question.preediting || question.running)
            complete(question, "候车大厅")
            touch("complete-answer", 80, reverse = true)
            assertSame(question, app.question)
            assertEquals(passage, native.editableText.toString())
            assertTrue(app.marks.isEmpty())
        }
    }

    @Test fun paperSettingsReturnToTheExactDraft() {
        render(handwritten(passage, Preferences(motion = false))) {
            native.setSelection(8, 3)
            touch("本篇文稿"); touch("desk-paper")
            touch("纸面排版"); node("正文"); draw("54-paper-settings")
            touch("返回"); touch("键盘偏好"); node("成对补全"); draw("55-input-settings")
            touch("返回"); touch("专注与动效"); node("专注范围"); draw("56-focus-settings")
            touch("返回"); touch("字数与输出"); node("计入标点"); draw("57-output-settings")
            touch("返回"); touch("返回")
            assertEquals(passage, native.editableText.toString())
            assertEquals(8, native.selectionStart)
            assertEquals(3, native.selectionEnd)
        }
    }

    @Test fun inlineScopeAndReviewAreLocalUntilExplicitSend() {
        render(handwritten(passage, Preferences(motion = false))) {
            native.setSelection(0, 11); native.requestRewrite()
            instruction().editableText.append("保留七分钟这个细节")
            val q = requireNotNull(app.question)
            touch("inline-scope"); node("inline-convert"); draw("58-scope")
            touch("inline-scope")
            complete(q, "候车室里，钟慢了七分钟。")
            touch("inline-more"); touch("inline-compare"); draw("59-review")
            assertEquals(passage, native.editableText.toString())
            assertNull(q.worker)
        }
    }

    @Test fun longPasteCollapsesTheSelectionAndCutPreservesWhitespace() {
        val original = "　　候车室\n" + "雨".repeat(3200)
        render(handwritten(original, Preferences(copyTrim = true, motion = false))) {
            native.setSelection(0, 5)
            assertTrue(native.onTextContextMenuItem(android.R.id.cut))
            val clipboard = requireNotNull(host.context.getSystemService(android.content.ClipboardManager::class.java))
            assertEquals(original.take(5), clipboard.primaryClip?.getItemAt(0)?.text.toString())
            applyPatch(requireNotNull(app.undo()))
            native.setSelection(original.length, 0)
            assertTrue(app.pasteText("后来"))
            app.confirmPaste(false); await { !app.deskBusy }; settle()
            assertEquals("后来", native.editableText.toString())
            assertEquals(2, native.selectionStart); assertEquals(2, native.selectionEnd)
            applyPatch(requireNotNull(app.undo()))
            assertEquals(original, native.editableText.toString())
        }
    }

    @Test @Config(qualifiers = "zh-rCN-w390dp-h740dp-port-xhdpi")
    fun largeNightPaper() {
        render(handwritten(passage, Preferences(dark = true, motion = false, gap = 8)), fontScale = 1.5f) {
            assertTrue(native.textSize > 18 * host.resources.displayMetrics.density)
            draw("60-night-large")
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
            instruction().editableText.append("让她犹豫一下")
            assertEquals("让她犹豫一下", question.input)
            touch("send")
            assertTrue(app.connecting && app.inlineVisible)
            assertEquals(Route.PAPER, app.route)
            visible(native)
            node("inline-connection")
            node("连接模型")
            node("保存连接")
            draw("25-inline-connection")
            app.closeConnection()
            assertSame(question, app.question)
            assertEquals("让她犹豫一下", instruction().editableText.toString())
            assertEquals(sentence, native.editableText.toString())
            complete(question, "她把票角捋平，才将车票收进口袋。")
            draw("03-proposal") { assertBlue(it, "complete-answer") }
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
            touch("多选")
            touch("全选")
            node("已选 5 篇")
            draw("26-multi-select")
            touch("反选")
            node("已选 0 篇")
            touch("全选")
            node("已选 5 篇")
            touch("取消多选")
            node("多选")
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
            val field = instruction()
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
            draw("10-candidates") { bitmap ->
                repeat(3) { assertBlue(bitmap, "complete-answer", it) }
            }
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
            instruction().editableText.append("~")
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
            awaitNode("history-ready")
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
            instruction()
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
            complete(q, "她停了停，才问：“他要是什么都不记得了，还是从前那个人吗？”")
            draw("20-landscape") { assertBlue(it, "complete-answer") }
            assertEquals(dialogue, native.editableText.toString())
        }
    }

    @Test fun bookJourneyKeepsPositionsAndSeparatesTheRecycleBin() {
        val db = notebook()
        db.setPreferences(Preferences(motion = false))
        val ids = List(5) { UUID.randomUUID().toString() }
        val bookId = UUID.randomUUID().toString()
        val titles = listOf("01　末班车", "02　旧地址", "03　灯塔", "04　回声", "删去的开头")
        val paragraphs = listOf("她在末班车开走前赶到了南站。\n\n检票口没有人。她从大衣里摸出车票，把折起的一角抹平。",
            "车票背面留着一个地址。\n\n雨下了一整夜。等她走到旧邮局，信箱上的名字已经看不清了。",
            "渡船离岸，灯塔的光扫过她的眼睛。", "汽笛响了两次。她这才听见堤岸那头有人叫她。", "车票的背面。")
        val now = System.currentTimeMillis()
        ids.forEachIndexed { i, id -> db.save(Draft(id, paragraphs[i], 0, 0, now - i)) }
        val book = Book(bookId, "雾中来信", listOf(Volume("v", "下卷 · 渡口")), listOf(
            Note("n", "人物", "林秋，旧邮局最后一位投递员。"), Note("p", "地点", "南站的钟比渡口快七分钟。")))
        db.saveShelf(Shelf(listOf(book), ids.mapIndexed { i, id -> id to Place(bookId, if (i in 2..3) "v" else "",
            titles[i], i, favorite = i == 0, trashed = if (i == 4) now else 0L) }.toMap()))
        db.setLastId(ids.first())
        render {
            touch("paper-library")
            awaitNode("chapter-drawer")
            draw("98-chapters")
            touch("管理本书")
            awaitNode("chapter-${ids[0]}")
            draw("99-book")
            touch("连续阅读")
            awaitNode("read-controls")
            draw("100-reading")
            touch("shelf-back")
            touch("作品资料")
            awaitNode("work-notes")
            draw("101-notes")
            fun page(name: String, tag: String, shot: String) {
                app.shelfPage = name
                awaitNode(tag)
                draw(shot)
            }
            page("backup", "backup-page", "102-backup")
            page("transfer", "transfer-pick", "103-transfer")
            touch("transfer-export")
            draw("104-output")
            page("trash", "trash-page", "105-trash")
            assertEquals(4, app.heads.size)
            app.shelfPage = "search"
            awaitNode("search-body")
            assertTrue(node("search-body").config[SemanticsActions.SetText].action!!(AnnotatedString("车票")))
            awaitNode("search-hit-${ids[1]}")
            draw("106-search")
            app.openAt(ids[1], 0, 2)
            await { !app.blocked }
            settle()
            assertEquals(ids[1], app.book!!.id)
            assertEquals(2, app.book!!.end)
            draw("107-locate")
        }
    }

    @Test fun streamingBetweenParagraphsKeepsTheSameLineUntilExplicitAdoption() {
        val old = "她把车票放回口袋。"
        val source = "候车室安静下来。\n$old\n广播又响了一遍。"
        val answer = "她捏着票角，迟迟没松手。"
        render(handwritten(source, Preferences(motion = false))) {
            val editor = native
            val start = source.indexOf(old)
            editor.setSelection(start, start + old.length)
            editor.requestRewrite()
            val q = requireNotNull(app.question)
            instruction().editableText.append("写出一点犹豫")
            app.collapse(q)
            q.running = true
            settle()
            val waiting = node("inline").boundsInRoot
            for (i in 1..answer.length) {
                q.answer = answer.take(i)
                frames(3)
                assertSame(editor, native)
                assertEquals(waiting, node("inline").boundsInRoot)
                assertEquals(source, editor.editableText.toString())
                assertEquals(source, app.book!!.snapshot())
                node("inline-stop")
                if (i == 8) capture("93-ink-stream") { assertBlue(it, "stream-answer") }
            }
            val streaming = node("stream-answer").boundsInRoot
            q.running = false
            complete(q, answer)
            assertEquals(streaming, node("complete-answer").boundsInRoot)
            assertEquals(waiting, node("inline").boundsInRoot)
            node("inline-adopt"); node("inline-discard")
            touch("inline-more"); node("inline-retry"); node("inline-card"); node("inline-compare")
            capture("94-ink-actions")
            touch("inline-more")
            assertEquals(waiting, node("inline").boundsInRoot)
            touch("inline-adopt")
            await { !app.blocked }; settle()
            assertNull(app.question)
            assertEquals(source.replace(old, answer), native.editableText.toString())
            assertEquals(native.editableText.toString(), app.book!!.snapshot())
            capture("95-ink-applied")
            applyPatch(requireNotNull(app.undo())); settle()
            assertEquals(old, app.book!!.target().text)
            assertEquals(source, editor.editableText.toString())
            capture("96-ink-undone")
        }
    }

    @Test fun stoppingInkKeepsTheDraftAndDoesNotAdoptPartialText() {
        render(handwritten(dialogue, Preferences(dark = true, motion = false)), fontScale = 1.3f) {
            native.setSelection(0, dialogue.length)
            native.requestRewrite()
            val q = requireNotNull(app.question)
            instruction().editableText.append("让她迟疑一下")
            app.collapse(q); q.running = true; q.answer = "她想了想，还是问了出来。"
            draw("97-ink-night") { assertBlue(it, "stream-answer") }
            touch("inline-stop")
            assertFalse(q.running || q.complete)
            assertNull(q.worker)
            assertEquals("让她迟疑一下", q.input)
            assertEquals(dialogue, native.editableText.toString())
            assertEquals(dialogue, app.book!!.snapshot())
        }
    }

    @Test fun anInlineRewriteReservesSpaceBetweenParagraphsAndReleasesItOnDiscard() {
        val sentence = "她把车票放回口袋。"
        val text = "候车室安静下来。\n$sentence\n广播又响了一遍。"
        val from = text.indexOf(sentence)
        val until = from + sentence.length
        render(handwritten(text, Preferences(motion = false))) {
            fun followingTop(): Int {
                val layout = requireNotNull(native.layout)
                return layout.getLineTop(layout.getLineForOffset(until + 1))
            }
            val before = followingTop()
            native.setSelection(from, until)
            native.requestRewrite()
            val q = requireNotNull(app.question)
            assertEquals(sentence, q.target.text)
            instruction().editableText.append("写出一点犹豫")
            complete(q, "她捏着票角，迟迟没松手。")
            val panel = node("inline").boundsInRoot
            val paper = node("paper").boundsInRoot
            val origin = paper.top + native.extendedPaddingTop - native.scrollY
            assertTrue("Answer covers the following paragraph", panel.bottom <= origin + followingTop() + 1f)
            assertTrue("Answer must follow the selected line", panel.top >= origin + before - 1f)
            assertEquals(text, native.editableText.toString())
            draw("30-between-paragraphs") { assertBlue(it, "complete-answer") }
            touch("complete-answer", swipeDp = -88)
            assertNull(app.question)
            assertEquals(before, followingTop())
            assertEquals(text, native.editableText.toString())
            assertEquals(text, app.book?.snapshot())
        }
    }

    @Test fun everyMarkdownKeyCanBeTappedAndUndoneBeforeSwitchingShelves() {
        val source = "候车室。"
        render(handwritten(source, Preferences(motion = false))) {
            touch("more"); touch("tool-tab-MARKDOWN")
            val keys = io.github.wboat.mean.next.tools.markdown
            assertEquals(19, keys.size)
            for (item in keys) {
                native.setSelection(0, source.length)
                settle(); touch("tool-${item.id}")
                assertEquals(item.left + source + item.right, native.editableText.toString())
                applyPatch(requireNotNull(app.undo())); settle()
                assertEquals(source, native.editableText.toString())
            }
            touch("tool-tab-SYMBOLS"); touch("tool-s:《》")
            assertEquals("《$source》", native.editableText.toString())
            touch("tool-tab-TEMPLATES"); touch("template-new"); touch("template-slot")
        }
    }

    @Test fun switchCardFormatWithoutLosingDraftAndInteractWithNativePages() {
        render(handwritten(passage, Preferences(motion = false))) {
            touch("open-card"); instruction().editableText.append("把这一场做成分支练习")
            val q = requireNotNull(app.question); assertEquals("自动", q.style)
            touch("inline-scope"); touch("HTML")
            assertEquals("HTML", q.style); draw("76-html-entry")
            touch("inline-scope"); touch("A2UI"); assertEquals("A2UI", q.style); assertEquals("把这一场做成分支练习", instruction().editableText.toString())
            touch("inline-scope"); touch("自动"); touch("inline-scope"); assertEquals("自动", q.style)
            q.running = true; q.building = "A2UI"; q.card.intro = "我会把这一场做成两页练习，先选行动，再调停顿。"
            settle(); node("card-intro"); q.receivingCard = true; draw("83-card-building"); node("card-skeleton")
            val raw = """{"surfaceUpdate":{"surfaceId":"s","components":[
                {"id":"r","component":{"Card":{"child":"tabs"}}},
                {"id":"tabs","component":{"Tabs":{"tabItems":[{"title":{"literalString":"她的选择"},"child":"choice"},{"title":{"literalString":"叙事节奏"},"child":"controls"}]}}},
                {"id":"choice","component":{"MultipleChoice":{"label":{"literalString":"听见广播，她先做什么？"},"options":[{"label":{"literalString":"再捋一次票角"},"value":"1"},{"label":{"literalString":"让第一班车开走"},"value":"2"}]}}},
                {"id":"controls","component":{"Column":{"children":{"explicitList":["note","slider"]}}}},
                {"id":"note","component":{"Text":{"text":{"literalString":"把沉默留在广播和起身之间。试试把这段停顿拉长，再读一次。"}}}},
                {"id":"slider","component":{"Slider":{"label":{"literalString":"停顿秒数"},"maxValue":10,"value":{"literalNumber":4}}}}
            ]}}
            {"beginRendering":{"surfaceId":"s","root":"r"}}""".trimIndent()
            val surface = requireNotNull(io.github.wboat.mean.next.ai.parseAnswerSurface(raw))
            q.running = false; q.building = null; q.surface = surface; q.answer = surface.plainText; q.complete = true
            q.cardStep = 1; draw("84-card-preview"); touch("card-preview"); assertEquals(4, q.cardStep)
            settle(); touch("choice-0-1"); assertEquals("1", q.localFields[0]); draw("77-choice")
            touch("surface-tab-1"); node("slider-2"); draw("78-slider")
            touch("card-fold"); touch("card-handle"); node("slider-2"); touch("surface-tab-0")
            assertEquals("1", q.localFields[0]); assertNull(q.worker); assertEquals(passage, native.editableText.toString())
            touch("card-follow"); instruction().editableText.append("这段再短一点")
            draw("85-card-thread"); touch("thread-answer-0"); node("past-card"); node("choice-0-1")
            touch("surface-tab-1"); node("slider-2"); draw("86-card-reopened"); touch("past-close")
            assertEquals("这段再短一点", instruction().editableText.toString()); assertEquals("1", q.localFields[0])
            assertEquals(passage, native.editableText.toString()); assertNull(app.question?.worker)
        }
    }

    @Test fun cardOpensBeforeAnyConnectionOrReply() {
        render(handwritten(passage, Preferences(motion = false))) {
            touch("open-card"); node("answer-card")
            instruction().editableText.append("这一段该怎么接？")
            draw("69-card-entry")
            val q = requireNotNull(app.question)
            assertTrue(q.docked); assertNull(q.worker)
            touch("card-handle"); touch("card-handle")
            assertEquals("这一段该怎么接？", instruction().editableText.toString())
            assertEquals(passage, native.editableText.toString())
        }
    }

    @Test fun markdownRevealsOnlyTheEditedParagraphAndCompletesTheNextPair() {
        val text = "# 雨停之前\n\n**最后一班车** 到站时，她收起了伞。\n\n> 留到明天再说。\n\n- [x] 买票\n- [ ] 写信\n\n去 [站台](https://example.invalid) 等我。\n"
        render(handwritten(text, Preferences(motion = false))) {
            native.requestFocus(); native.setSelection(text.length); draw("80-markdown-folded")
            val marker = text.indexOf("**")
            assertEquals(0f, paintAt(marker).textScaleX, .001f)
            native.setSelection(marker + 3); draw("81-markdown-source")
            assertEquals(1f, paintAt(marker).textScaleX, .001f)
            assertEquals(text, app.book!!.snapshot())
            native.setSelection(text.length)
            val input = requireNotNull(native.onCreateInputConnection(EditorInfo()))
            input.commitText("*", 1); input.commitText("*", 1); input.commitText("等我", 1)
            draw("82-markdown-complete")
            assertEquals(text + "**等我**", native.editableText.toString())
            assertEquals(text.length + 4, native.selectionEnd)
            assertEquals(native.editableText.toString(), app.book!!.snapshot())
        }
    }

    @Test fun markdownIsPaintedOnTheEditableAndToolsLeaveItIntact() {
        val text = "# 南站\n\n她把车票放进了**旧信封**。\n\n> 到站以后，给我写信。\n\n" +
            "- [x] 买票\n- [ ] 寄信\n\n车次 `G102`，七点出发。"
        render(handwritten(text)) {
            visible(native)
            assertEquals(text, native.editableText.toString())
            val title = paintAt(text.indexOf("南站"))
            assertTrue(title.isFakeBoldText && title.textSize > native.textSize)
            assertTrue(paintAt(text.indexOf("旧信封")).isFakeBoldText)
            assertFalse(paintAt(text.indexOf("车票")).isFakeBoldText)
            val quote = text.indexOf("到站")
            assertTrue(native.editableText.getSpans(quote, quote + 1, LeadingMarginSpan::class.java)
                .any { it.getLeadingMargin(true) > 0 })
            assertNotEquals(0, paintAt(text.indexOf("G102")).bgColor)
            draw("21-markdown")
            touch("more")
            assertTrue(app.toolsOpen)
            visible(native)
            node("tool-panel")
            node("向左选")
            draw("27-tools")
            touch("排版")
            node("引用")
            draw("28-formatting")
            touch("more")
            assertFalse(app.toolsOpen)
            assertEquals(text, native.editableText.toString())
            assertEquals(text, app.book?.snapshot())
            assertTrue(app.marks.isEmpty())
        }
    }

    @Test fun hashStaysOutOfThePaperAndOnlySwipingRightPersistsColoredInk() {
        val original = "她为什么没有回头？"
        val answer = "她怕一回头，就舍不得走了。"
        val body = "$original\n$answer"
        val ink = listOf(InkRange(original.length + 1, body.length))
        render(handwritten(original, Preferences(motion = false))) {
            val revision = requireNotNull(app.book).revision
            val input = requireNotNull(native.onCreateInputConnection(EditorInfo()))
            assertTrue(input.commitText("#", 1))
            elapse(400)
            val q = requireNotNull(app.question)
            assertTrue(q.quick && q.includeQuote && app.inlineVisible)
            assertEquals("#", q.literal)
            assertEquals(original, q.quote)
            assertEquals(original, native.editableText.toString())
            assertEquals(revision, app.book?.revision)
            assertTrue(q.error.isNotBlank())
            assertNull(q.worker)
            assertEquals(q.input, instruction().editableText.toString())
            draw("24-hash")
            complete(q, answer)
            draw("29-hash-answer") { assertBlue(it, "complete-answer") }
            touch("complete-answer", swipeDp = 88)
            await { !app.blocked }
            settle()
            assertNull(app.question)
            assertEquals(body, native.editableText.toString())
            assertEquals(ink, app.marks)
            applyPatch(requireNotNull(app.undo()))
            assertEquals(original, native.editableText.toString())
            assertTrue(app.marks.isEmpty())
            applyPatch(requireNotNull(app.redo()))
            assertEquals(ink, app.marks)
            app.background()
            await { app.saving == SaveState.SAVED }
            val saved = notebook().load(q.target.id)
            assertEquals(body, saved.text)
            assertEquals(ink, saved.ink)
        }
        render {
            visible(native)
            assertNull(app.question)
            assertEquals(body, native.editableText.toString())
            assertEquals(ink, app.marks)
            assertEquals(native.currentTextColor, paintAt(0).color)
            val blue = paintAt(original.length + 1).color
            assertTrue(Color.blue(blue) - Color.red(blue) > 45)
            draw("22-reopened-ink") { assertBlue(it, "paper") }
        }
    }

    @Test fun tappingAnAnswerKeepsItInlineAndOfflinePausesNeverSendOrSaveTheConversation() {
        val line = "她把车票放回口袋。"
        val first = "车票上还写着谁的名字？"
        val prompt = "能从她的动作里看出来吗？"
        render(handwritten(line, Preferences(motion = false))) {
            val input = requireNotNull(native.onCreateInputConnection(EditorInfo()))
            assertTrue(input.commitText("@", 1))
            instruction().editableText.append("问我一句。")
            val q = requireNotNull(app.question)
            assertEquals("问我一句。", q.input)
            complete(q, first)
            touch("complete-answer")
            val next = requireNotNull(app.question)
            assertTrue(next.continuous && !app.expanded)
            assertEquals(listOf(first), next.thread)
            assertEquals(first, next.parent)
            val field = instruction()
            assertEquals("用户追问必须保持作者墨色", native.currentTextColor, field.currentTextColor)
            assertTrue(field.editableText.isEmpty())
            field.editableText.append(prompt)
            assertEquals(prompt, next.input)
            elapse((app.prefs.chatDelay + 1) * 1000L)
            assertNull(next.worker)
            assertNull(next.countdownJob)
            assertEquals(0, next.countdown)
            assertEquals(prompt, instruction().editableText.toString())
            draw("23-conversation") { assertBlue(it, first) }
            complete(next, "她用拇指遮住了第二个名字。")
            touch("complete-answer", swipeDp = -88)
            val retained = requireNotNull(app.question)
            assertNotSame(next, retained)
            assertEquals(listOf(first), retained.thread)
            assertTrue(retained.answer.isEmpty())
            instruction()
            touch(first, swipeDp = -88)
            assertNull(app.question)
            assertFalse(app.inlineVisible)
            assertEquals(line, native.editableText.toString())
            assertTrue(app.marks.isEmpty())
            app.background()
            await { app.saving == SaveState.SAVED }
            assertEquals(line, notebook().load(q.target.id).text)
        }
    }
}
