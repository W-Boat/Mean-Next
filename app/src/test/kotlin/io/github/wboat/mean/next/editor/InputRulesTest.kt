package io.github.wboat.mean.next.editor

import android.content.ClipData
import android.content.ClipboardManager
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import androidx.test.core.app.ApplicationProvider
import io.github.wboat.mean.next.store.Preferences
import io.github.wboat.mean.next.text.Manuscript
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

class InputRulesTest {
    @Test fun millionCharacterParagraphReusesCheckedPrefixForPairingAndEnter() {
        val draft = StringBuilder("春风吹过。".repeat(200_000))
        val text = object : CharSequence by draft {
            var reads = 0
            override fun get(index: Int): Char { reads++; return draft[index] }
            override fun subSequence(startIndex: Int, endIndex: Int): CharSequence {
                reads += endIndex - startIndex
                return draft.substring(startIndex, endIndex)
            }
            override fun toString(): String = error("Do not copy the manuscript")
        }
        val context = WakeContext()
        val rules = InputRules(context).apply { configure(Preferences(pairs = true, indent = 2), true) }
        val end = text.length
        assertEquals(1_000_000, end)
        assertEquals(InputChange(end, end, "《》", end + 1), rules.type(text, end, end, '《'))
        val cold = text.reads
        assertTrue("cold reads=$cold", cold in end..(end + 64))
        var maxReads = 0
        repeat(16) {
            context.invalidate(draft.length)
            draft.append('雨')
            text.reads = 0
            val at = text.length
            assertEquals(InputChange(at, at, "《》", at + 1), rules.type(text, at, at, '《'))
            assertEquals(InputChange(at, at, "\n　　"), rules.type(text, at, at, '\n'))
            assertTrue("warm reads=${text.reads}", text.reads in 1..96)
            maxReads = maxOf(maxReads, text.reads)
        }
        println("InputRules utf16=$end coldPairReads=$cold warmPairAndEnterMaxReads=$maxReads samples=16")
        context.invalidate(end)
        draft.insert(end, "`code")
        assertNull(rules.type(text, text.length, text.length, '《'))
        context.invalidate(0)
        draft.insert(0, "```\n")
        assertTrue(context.inFence(text, text.length))
    }

    private fun enter(value: String, p: Preferences = Preferences(), md: Boolean = true, at: Int = value.length): String {
        val rules = InputRules(WakeContext()).apply { configure(p, md) }
        val edit = rules.type(value, at, at, '\n') ?: InputChange(at, at, "\n")
        return value.replaceRange(edit.at, edit.until, edit.value)
    }

    @Test fun markdownRetainsContainersAndEndsOnlyTheEmptyItem() {
        val p = Preferences(indent = 2, blankLine = true)
        assertEquals("> 009. [X] 读书\n> 010. [ ] ", enter("> 009. [X] 读书", p))
        assertEquals("  - 书\n  - ", enter("  - 书", p))
        assertEquals("> 话\n> ", enter("> 话", p))
        assertEquals("> ", enter("> - [ ] ", p))
        assertEquals("", enter("1. ", p))
        assertEquals("", enter("> ", p))
        assertEquals("```kt\n  - x\n  ", enter("```kt\n  - x", p))
        assertEquals("~~~\n    val a = 0\n    ", enter("~~~\n    val a = 0", p))
        assertEquals("- 一\n", enter("- 一", md = false))
        assertEquals("- 一\n- ", enter("- 一", Preferences(autoList = true), false))
    }

    @Test fun markdownPairsAreLocalAndDoNotChangeLiteralOrExistingCode() {
        val rules = InputRules(WakeContext()).apply { configure(Preferences(), true) }
        assertEquals(InputChange(0, 2, "**山水**", 4, 2), rules.type("山水", 2, 0, '*'))
        assertEquals(InputChange(0, 2, "[山水]()", 1, 3), rules.type("山水", 0, 2, '['))
        assertEquals(InputChange(0, 4, ""), rules.erase("****", 2))
        assertEquals(InputChange(0, 2, ""), rules.erase("``", 1))
        assertEquals("```kt\n\n```", enter("```kt"))
        assertEquals("~~~\n\n~~~", enter("~~~"))
        assertEquals("```\n\n```", enter("```\n```", at = 3))
        assertEquals("```\n", enter("```", md = false))
        assertEquals("```\n", enter("```", Preferences(pairs = false)))
        for (s in listOf("https://example.org", "`code", "\\", "3", "```\n里面")) {
            val local = InputRules(WakeContext()).apply { configure(Preferences(), true) }
            assertNull(local.type(s, s.length, s.length, '*'))
        }
        rules.configure(Preferences(), false)
        assertNull(rules.type("", 0, 0, '*'))
    }

    @Test fun punctuationRespectsDialogueIndentAndContext() {
        val p = Preferences(indent = 2, comma = 1, blankLine = true, exitQuotes = true)
        assertEquals("她说：“好。”\n\n　　", enter("她说：“好，”", p, at = 6))
        assertEquals("a，\n\n　　", enter("a，", p))
        assertEquals("a。\n\n　　", enter("a，", p.copy(comma = 2)))
        assertEquals("　春\n　", enter("　春", Preferences(indent = 1)))
        assertEquals("“\n”", enter("“”", Preferences(indent = 0, exitQuotes = true), at = 1))
        assertEquals("`a，\n", enter("`a，", p))
        assertEquals("https://x.cn，\n", enter("https://x.cn，", p.copy(comma = 2)))
    }

    @Test fun formatOnlyAtParagraphEndOrOnSafeSelections() {
        val p = Preferences(pairs = true, erasePairs = true)
        for (line in listOf("`abc", "```\n例句", "https://a.com", "x@example.com", "[链接](https://x", "val x = 2")) {
            val r = InputRules(WakeContext()).apply { configure(p, true) }
            assertNull(line, r.type(line, line.length, line.length, '“'))
        }
        val rules = InputRules(WakeContext()).apply { configure(p, true) }
        assertNull(rules.type("山水", 1, 1, '《'))
        assertNull(rules.type("https://example.com", 0, 19, '《'))
        assertNull(rules.type("https://example.com", 0, 2, '《'))
        for (pair in listOf("“”", "‘’", "《》", "（）", "「」", "『』", "【】")) {
            assertEquals(InputChange(1, 1, pair, 2), rules.type("山\n水", 1, 1, pair.first()))
            assertEquals(InputChange(0, 2, "${pair.first()}山水${pair.last()}", 3, 1), rules.type("山水", 2, 0, pair.first()))
            assertEquals(InputChange(1, 1, "", 2), rules.type(pair, 1, 1, pair.last()))
            assertEquals(InputChange(0, 2, ""), rules.erase(pair, 1))
        }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PaperInputTest {
    private fun editor(value: String = "", p: Preferences = Preferences()) =
        PaperEdit(ApplicationProvider.getApplicationContext()).apply {
            configureInput(p, true)
            load(value, value.length, value.length)
        }

    @Test fun oneHostTransactionPreservesDirectedSelectionForUndo() {
        val view = editor("山水")
        val m = Manuscript("paper", "山水", 2, 0)
        view.setSelection(2, 0)
        var applied = 0
        view.changed = { _, _, _ -> error("host patch echoed") }
        view.applyInput = { at, until, value, a, b ->
            applied++
            val patch = checkNotNull(m.replace(at, until, value, a, b))
            view.patch(patch.at, patch.removed, patch.inserted, patch.start, patch.end)
            true
        }
        checkNotNull(view.onCreateInputConnection(EditorInfo())).commitText("《", 1, null)
        assertEquals("《山水》", view.text.toString())
        assertEquals(3 to 1, view.selectionStart to view.selectionEnd)
        assertEquals(1, applied)
        val undo = checkNotNull(m.undo())
        assertEquals(2 to 0, undo.start to undo.end)
        assertEquals("山水", m.snapshot())
        assertFalse(m.canUndo)
    }

    @Test fun inlineMarkdownTypingTraversesClosersAndPreservesComposingText() {
        val view = editor()
        val input = checkNotNull(view.onCreateInputConnection(EditorInfo()))
        fun type(chars: String) = chars.forEach { input.commitText(it.toString(), 1) }
        type("**")
        assertEquals("****", view.text.toString()); assertEquals(2, view.selectionStart)
        input.setComposingText("chun", 1); input.commitText("春", 1); type("**")
        assertEquals("**春**", view.text.toString()); assertEquals(5, view.selectionStart)
        type("\n* "); assertEquals("**春**\n* ", view.text.toString())
        view.load("", 0, 0); type("[纸](url)")
        assertEquals("[纸](url)", view.text.toString()); assertEquals(8, view.selectionStart)
        view.load("", 0, 0); type("```kt\n")
        assertEquals("```kt\n\n```", view.text.toString()); assertEquals(6, view.selectionStart)
    }

    @Test fun bothImeDeleteUnitsAndPhysicalBackspaceDeleteWholeGraphemes() {
        val view = editor()
        val input = checkNotNull(view.onCreateInputConnection(EditorInfo()))
        for (value in listOf("👨‍👩‍👦", "🇨🇳", "👩🏽‍💻", "e\u0301", "1️⃣", "　　")) {
            for (route in 0..2) {
                view.load("前${value}后", value.length + 1, value.length + 1)
                when (route) {
                    0 -> input.deleteSurroundingText(1, 0)
                    1 -> input.deleteSurroundingTextInCodePoints(1, 0)
                    else -> view.onKeyDown(KeyEvent.KEYCODE_DEL, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL))
                }
                assertEquals("$route $value", if (value == "　　") "前　后" else "前后", view.text.toString())
            }
        }
        view.load("前\n　　后", 4, 4)
        input.deleteSurroundingText(1, 0)
        assertEquals("前\n后", view.text.toString())
        val emoji = "前👩🏽‍💻"
        view.load(emoji, emoji.length, emoji.length)
        input.deleteSurroundingText(2, 0)
        assertEquals("前", view.text.toString())
    }

    @Test fun nestedBatchesDoNotExposeIntermediateFinishOrCommands() {
        val view = editor()
        val input = checkNotNull(view.onCreateInputConnection(EditorInfo()))
        val events = mutableListOf<Boolean>()
        view.compositionChanged = { events += it }
        view.wakeRequested = { error("preedit woke the companion") }
        view.hashRequested = { error("preedit sent a request") }
        input.beginBatchEdit()
        input.beginBatchEdit()
        input.setComposingText("pin", 1)
        input.finishComposingText()
        input.endBatchEdit()
        assertTrue(view.composing)
        input.setComposingRegion(0, 3)
        input.commitText("@", 1)
        input.commitText("#", 1)
        assertEquals(listOf(true), events)
        input.endBatchEdit()
        assertEquals(listOf(true, false), events)
        assertFalse(view.composing)
        assertEquals("@#", view.text.toString())
        assertFalse(input.endBatchEdit())
    }

    @Test fun handoffCannotSendFromAnUnfinishedBatchOrComposition() {
        val view = editor()
        var wakes = 0
        view.wakeRequested = { wakes++ }
        view.handoffText = { error("premature send") }
        val input = checkNotNull(view.onCreateInputConnection(EditorInfo()))
        input.beginBatchEdit()
        input.commitText("@", 1)
        assertEquals(0, wakes)
        input.endBatchEdit()
        assertEquals(1, wakes)
        input.beginBatchEdit()
        input.commitText("\n", 1)
        input.setComposingText("ni", 1)
        input.commitText("你", 1)
        input.endBatchEdit()
        assertEquals("\n你", view.text.toString())
    }

    @Test fun closingNestedInputCancelsWakeAndIgnoresLateEdits() {
        val view = editor()
        view.wakeRequested = { error("closed input woke the companion") }
        val input = checkNotNull(view.onCreateInputConnection(EditorInfo()))
        input.beginBatchEdit()
        input.beginBatchEdit()
        input.commitText("@", 1)
        input.closeConnection()
        assertFalse(input.commitText("@", 1))
        assertFalse(input.setComposingText("x", 1))
        assertFalse(input.deleteSurroundingText(1, 0))
        assertEquals("@", view.text.toString())
    }

    @Test fun physicalEnterTabAndContextActionsUseTheSameHost() {
        val view = editor("- 春")
        val events = mutableListOf<String>()
        view.onPaste = { events += it; true }
        view.onCopy = { events += "copy"; true }
        view.onCut = { events += "cut"; true }
        fun key(code: Int) = view.onKeyDown(code, KeyEvent(KeyEvent.ACTION_DOWN, code))
        assertTrue(key(KeyEvent.KEYCODE_ENTER))
        view.templateNext = { events += "next"; true }
        assertTrue(key(KeyEvent.KEYCODE_TAB))
        assertTrue(key(KeyEvent.KEYCODE_ENTER))
        val input = checkNotNull(view.onCreateInputConnection(EditorInfo()))
        input.commitText("\t", 1)
        input.commitText("\n", 1)
        view.setSelection(0, 2)
        val clipboard = checkNotNull(view.context.getSystemService(ClipboardManager::class.java))
        clipboard.setPrimaryClip(ClipData.newPlainText("test", "“"))
        view.onTextContextMenuItem(android.R.id.copy)
        view.onTextContextMenuItem(android.R.id.cut)
        view.onTextContextMenuItem(android.R.id.pasteAsPlainText)
        assertEquals(List(4) { "next" } + listOf("copy", "cut", "“"), events)
        assertEquals("- 春\n- ", view.text.toString())
    }
}
