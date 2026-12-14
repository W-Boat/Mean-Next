package io.github.wboat.mean.next.markup

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.text.SpannableStringBuilder
import android.text.TextPaint
import android.text.style.CharacterStyle
import android.text.style.LineHeightSpan
import android.view.View
import android.view.ViewGroup
import androidx.test.core.app.ApplicationProvider
import io.github.wboat.mean.next.editor.CaretAxis
import io.github.wboat.mean.next.editor.PaperEdit
import io.github.wboat.mean.next.editor.ParagraphGaps
import io.github.wboat.mean.next.editor.caretRun
import io.github.wboat.mean.next.store.Preferences
import io.github.wboat.mean.next.text.InkRange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PaperDecorationTest {
    @Test fun gapLimitCountsEmptyLinesAndRecoversAfterDeletionOrReplacement() {
        val gaps = ParagraphGaps()
        val text = SpannableStringBuilder("甲\n乙")
        fun count() = text.getSpans(0, text.length, LineHeightSpan::class.java).size
        fun replace(at: Int, end: Int, added: String) {
            gaps.before(text, at, end - at)
            text.replace(at, end, added)
            gaps.update(text, at, added.length)
        }
        gaps.configure(text, 8)
        assertEquals(1, count())
        replace(0, 0, "\n".repeat(511))
        assertEquals(1, count())
        replace(0, 0, "\n")
        assertEquals(0, count())
        replace(0, 1, " ")
        assertEquals(2, count())
        replace(0, 512, "字".repeat(23_998))
        assertEquals(24_001, text.length)
        assertEquals(0, count())
        replace(0, 1, "")
        assertEquals(1, count())
        gaps.configure(text, 0)
        assertEquals(0, count())
    }

    @Test fun scrollOnlyWhenNecessaryCenterWithinContentAndReverseDeleteImmediately() {
        assertEquals(60, scrollTarget(60, 300, 900, 270, 310, false))
        assertEquals(32, scrollTarget(60, 300, 900, 32, 70, false))
        assertEquals(80, scrollTarget(60, 300, 900, 340, 380, false))
        assertEquals(210, scrollTarget(60, 300, 900, 340, 380, true))
        assertEquals(900, scrollTarget(60, 300, 900, 1160, 1200, true))
        assertEquals(0, scrollTarget(60, 300, 900, 0, 40, true))
        val axis = CaretAxis()
        axis.step(100f, 16)
        val prior = axis.position
        axis.step(prior - 1, 8, deleting = true)
        assertTrue(axis.position < prior)
    }

    @Test fun marksAndRulingLeaveTextAndSelectionIntactAndScaleCaretAtHeadingEnd() {
        val raw = "# 标题\n甲 乙　丙\t丁"
        val editor = PaperEdit(ApplicationProvider.getApplicationContext()).apply {
            layoutParams = ViewGroup.LayoutParams(640, 480)
            load(raw, 3, 3)
            appearance(Color.BLACK, Color.WHITE, Color.BLUE, 18f, 1.75f, false, false, false)
            decorate(Preferences(rules = 1, spaces = true, markAi = true), 2, false)
            renderStyle(true, listOf(InkRange(5, 6)), Color.BLUE, Color.GRAY)
            measure(View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY))
            layout(0, 0, 640, 480)
        }
        val text = editor.editableText
        val lines = checkNotNull(editor.layout)
        val run = TextPaint()
        run.caretRun(lines, 0, raw.indexOf('\n'))
        assertTrue(run.textSize > editor.textSize)
        run.caretRun(lines, 1, 5)
        assertEquals(editor.textSize, run.textSize, .01f)
        text.getSpans(5, 6, CharacterStyle::class.java).forEach { it.updateDrawState(run) }
        assertEquals(Color.BLUE, run.color)
        assertTrue(run.isUnderlineText)
        val bitmap = Bitmap.createBitmap(640, 480, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        editor.decoration.before(canvas)
        assertTrue((0 until 480).any { Color.alpha(bitmap.getPixel(450, it)) > 0 })
        editor.decoration.after(canvas)
        assertEquals(raw, text.toString())
        assertEquals(3, editor.selectionStart)
        assertEquals(3, editor.selectionEnd)
        editor.decorate(Preferences(), 1, true)
        assertFalse(editor.decoration.follow(3))
    }
}
