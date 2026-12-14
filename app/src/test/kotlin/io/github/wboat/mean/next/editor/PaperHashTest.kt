package io.github.wboat.mean.next.editor

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Looper
import android.text.SpannableString
import android.text.Spanned
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import androidx.test.core.app.ApplicationProvider
import io.github.wboat.mean.next.store.Preferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PaperHashTest {
    private fun editor(value: String) = PaperEdit(ApplicationProvider.getApplicationContext()).apply {
        load(value, value.length, value.length)
    }

    private fun settle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))

    @Test fun markdownLineStartIsLiteralWhileFullWidthAndDirectedSelectionsCanAsk() {
        val view = editor("春天。\n")
        view.configureInput(Preferences(), markdown = true)
        var requests = 0
        view.hashRequested = { requests++ }
        val input = checkNotNull(view.onCreateInputConnection(EditorInfo()))
        input.commitText("#", 1)
        assertEquals("春天。\n#", view.text.toString())
        settle()
        assertEquals(0, requests)
        view.load("春天。\n", 4, 4)
        input.commitText("＃", 1)
        settle()
        view.load("春天。", 3, 3)
        input.commitText("#", 1)
        settle()
        view.setSelection(2, 0)
        input.commitText("#", 1)
        settle()
        assertEquals(3, requests)
        assertEquals(2 to 0, view.selectionStart to view.selectionEnd)
    }

    @Test fun quickAskLeavesNoDeltaOnEitherCommitOverloadOrPhysicalKeyboard() {
        val view = editor("你认为怎么样")
        val input = checkNotNull(view.onCreateInputConnection(EditorInfo()))
        val asks = mutableListOf<Pair<Int, Int>>()
        view.hashRequested = { asks += view.selectionStart to view.selectionEnd }
        view.changed = { _, _, _ -> error("hash entered undo history") }
        assertTrue(input.commitText("#", 1))
        assertEquals("你认为怎么样", view.text.toString())
        settle()
        view.load("春天到了", 3, 1)
        assertTrue(input.commitText("＃", 1, null))
        settle()
        view.load("春天\n", 3, 3)
        assertTrue(view.onKeyDown(KeyEvent.KEYCODE_POUND, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_POUND)))
        settle()
        assertEquals(listOf(6 to 6, 3 to 1, 3 to 3), asks)
        assertEquals("春天\n", view.text.toString())
    }

    @Test fun fastSecondKeyDisambiguatesAndFreshPaperNeverWaits() {
        for (tail in listOf("#", " ", "标签", "12", "＃")) {
            val view = editor("前文\n")
            view.hashRequested = { error("literal requested AI") }
            val input = checkNotNull(view.onCreateInputConnection(EditorInfo()))
            input.commitText("#", 1)
            input.commitText(tail, 1)
            settle()
            assertEquals("前文\n#$tail", view.text.toString())
            view.load("", 0, 0)
            input.commitText("#", 1)
            assertEquals("#", view.text.toString())
        }
    }

    @Test fun immediateBackspaceCancelsWithoutReplacingTheSelection() {
        val view = editor("不删除选区")
        view.setSelection(5, 1)
        view.hashRequested = { error("cancelled command appeared") }
        view.changed = { _, _, _ -> error("cancelled command changed text") }
        val input = checkNotNull(view.onCreateInputConnection(EditorInfo()))
        input.commitText("#", 1)
        input.deleteSurroundingText(1, 0)
        input.commitText("＃", 1)
        input.deleteSurroundingTextInCodePoints(1, 0)
        settle()
        assertEquals(5 to 1, view.selectionStart to view.selectionEnd)
        assertEquals("不删除选区", view.text.toString())
    }

    @Test fun preeditClipboardBulkAndExternalChangesStayLiteral() {
        val view = editor("冬")
        val input = checkNotNull(view.onCreateInputConnection(EditorInfo()))
        view.hashRequested = { error("unexpected command") }
        input.setComposingText("a", 1)
        assertFalse(view.insertLiteralHash())
        input.commitText("#", 1)
        assertEquals("冬#", view.text.toString())
        view.load("春", 1, 1)
        val styled = SpannableString("#").apply {
            setSpan(Any(), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE or Spanned.SPAN_COMPOSING)
        }
        input.commitText(styled, 1)
        assertEquals("春#", view.text.toString())
        view.load("秋", 1, 1)
        input.commitText("#", 1)
        input.setComposingText("a", 1)
        input.commitText("好", 1)
        assertEquals("秋#好", view.text.toString())
        view.literalHash = true
        input.commitText("＃", 1)
        assertEquals("秋#好＃", view.text.toString())
        view.literalHash = false
        view.load("夏", 1, 1)
        checkNotNull(view.context.getSystemService(ClipboardManager::class.java))
            .setPrimaryClip(ClipData.newPlainText("test", "#"))
        view.onTextContextMenuItem(android.R.id.paste)
        assertEquals("夏#", view.text.toString())
        view.load("夏", 1, 1)
        input.commitText("# 标题", 1)
        assertEquals("夏# 标题", view.text.toString())
        view.load("秋", 1, 1)
        input.commitText("#", 1)
        view.load("冬", 1, 1)
        view.patch(1, 0, "#", 2, 2)
        settle()
        assertEquals("冬#", view.text.toString())
        view.setSelection(2, 0)
        assertTrue(view.insertLiteralHash(fullWidth = true))
        assertEquals("＃", view.text.toString())
    }

    @Test fun atHandoffRequiresAcknowledgementAndExpires() {
        val view = editor("")
        val input = checkNotNull(view.onCreateInputConnection(EditorInfo()))
        val received = mutableListOf<String>()
        view.wakeRequested = {}
        input.commitText("@", 1)
        input.commitText("正文", 1)
        assertEquals("正文", view.text.toString())
        view.load("", 0, 0)
        view.handoffText = { received += it; true }
        input.commitText("@", 1)
        input.commitText("你好", 1)
        input.commitText("吗", 1, null)
        settle()
        input.commitText("正文", 1)
        assertEquals(listOf("你好", "吗"), received)
        assertEquals("正文", view.text.toString())
    }
}
