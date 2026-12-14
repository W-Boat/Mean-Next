package io.github.wboat.mean.next.tools

import android.app.Activity
import android.os.Looper
import android.view.inputmethod.EditorInfo
import io.github.wboat.mean.next.editor.PaperEdit
import io.github.wboat.mean.next.store.Notebook
import io.github.wboat.mean.next.ui.Studio
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.time.Duration
import javax.crypto.KeyGenerator

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@LooperMode(LooperMode.Mode.PAUSED)
class ToolHostTest {
    @get:Rule val files = TemporaryFolder()

    @Test fun toolbarSkipsLiveCompositionAndAppliesLiteralMarkersWithoutImeOrWakeCallbacks() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val activity = controller.get()
            val secret = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
            val s = Studio(activity.application, Notebook(files.root) { secret })
            val deadline = System.nanoTime() + 10_000_000_000L
            while (s.blocked && System.nanoTime() < deadline) {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
                Thread.yield()
            }
            assertFalse(s.blocked)
            val m = requireNotNull(s.book)
            val paper = PaperEdit(activity)
            activity.setContentView(paper)
            paper.load("", 0, 0)
            paper.changed = { at, removed, text -> s.edit(at, removed, text) }
            paper.selected = s::select
            paper.compositionChanged = s::composition
            paper.wakeRequested = { error("A tool must never invoke the wake path") }
            paper.hashRequested = { error("A literal # must never invoke the quick question path") }
            paper.askRequested = { error("No explicit question was requested") }
            val host = ToolHost(s, m, { paper }) { p -> paper.patch(p.at, p.removed, p.inserted, p.start, p.end) }
            val ime = requireNotNull(paper.onCreateInputConnection(EditorInfo()))
            ime.setComposingText("yu", 1)
            assertTrue(paper.composing)
            val heading = markdown.single { it.left == "# " }
            host.run(heading)
            host.run(editing.single { it.command == Command.UNDO })
            assertEquals("yu", m.snapshot())
            assertTrue(paper.composing)
            ime.commitText("雨", 1)
            assertFalse(paper.composing)
            paper.changed = { _, _, _ -> error("Toolbar patch was echoed as a manual edit") }
            host.run(heading)
            assertEquals("# 雨", paper.editableText.toString())
            host.run(punctuation.single { it.label == "#" })
            host.run(punctuation.single { it.label == "@" })
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))
            assertEquals("# 雨#@", m.snapshot())
            assertEquals(m.snapshot(), paper.editableText.toString())
            assertNull(s.question)
            host.run(editing.single { it.command == Command.UNDO })
            assertEquals("# 雨#", paper.editableText.toString())
            paper.changed = { at, removed, text -> s.edit(at, removed, text) }
            paper.setSelection(0, paper.length())
            ime.commitText("云开了。", 1)
            ime.commitText("#", 1)
            host.run(punctuation.single { it.label == "“”" })
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))
            assertEquals("云开了。#“”", m.snapshot())
            assertEquals(m.snapshot(), paper.editableText.toString())
            assertEquals(6, paper.selectionEnd)
            host.run(ToolKey.template("对白", "甲", "和$SLOT。$SLOT"))
            assertTrue(host.filling)
            assertEquals("云开了。#“甲和。”", m.snapshot())
            ime.setComposingText("yi", 1)
            assertFalse(host.next())
            ime.commitText("乙", 1)
            assertTrue(host.next())
            assertEquals(m.snapshot().indexOf('和') + 1, paper.selectionEnd)
            ime.commitText("丙", 1)
            assertTrue(host.next())
            assertEquals("云开了。#“甲乙和丙。”", m.snapshot())
            assertEquals(m.snapshot().lastIndexOf('”'), paper.selectionEnd)
            assertFalse(host.next())
            host.run(ToolKey.template("离开", "《", "》$SLOT"))
            paper.setSelection(0)
            assertFalse(host.next())
            assertFalse(host.filling)
            host.run(editing.single { it.command == Command.FIND })
            assertEquals("find", s.desk)
            s.closeDesk()
            host.run(editing.single { it.command == Command.FORMAT })
            assertEquals("format", s.desk)
            assertEquals(m.snapshot(), paper.editableText.toString())
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
