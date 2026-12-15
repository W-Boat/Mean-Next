package io.github.wboat.mean.next.markup

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.TextPaint
import android.text.style.CharacterStyle
import android.text.style.LeadingMarginSpan
import android.text.style.ReplacementSpan
import android.text.style.URLSpan
import android.view.Gravity
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import androidx.test.core.app.ApplicationProvider
import io.github.wboat.mean.next.text.InkRange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PaperMarkupTest {
    private val ai = Color.rgb(12, 111, 168)
    private val muted = Color.rgb(128, 133, 136)

    private fun editor(source: String) = EditText(ApplicationProvider.getApplicationContext()).apply {
        layoutParams = android.view.ViewGroup.LayoutParams(720, 600)
        setTextColor(Color.BLACK)
        setBackgroundColor(Color.WHITE)
        setPadding(0, 0, 0, 0)
        gravity = Gravity.TOP or Gravity.START
        setSingleLine(false)
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 22f)
        setText(source)
        setSelection(source.length)
    }

    private fun EditText.sizePaper(height: Int = 600) {
        layoutParams.height = height
        measure(View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
        layout(0, 0, 720, height)
    }

    private fun EditText.paintAt(at: Int): TextPaint {
        val result = TextPaint().apply { set(this@paintAt.paint); color = currentTextColor }
        editableText.getSpans(at, at + 1, CharacterStyle::class.java).forEach { it.updateDrawState(result) }
        return result
    }

    @Test fun provenanceSurvivesActiveSyntaxMarkdownOffAndRecoloringWithNoSourceChanges() {
        val source = "# **春🌱**\n`码` [山](https://example.invalid)\n手写"
        val view = editor(source)
        val renderer = PaperMarkup(view)
        val text = view.editableText
        val ranges = listOf(InkRange(3, source.indexOf('\n')), InkRange(source.indexOf('码'), source.indexOf('手')))
        renderer.renderStyle(true, ranges, ai, muted)
        assertEquals(muted, view.paintAt(2).color)
        assertEquals(ai, view.paintAt(3).color)
        assertTrue(view.paintAt(4).isFakeBoldText)
        assertEquals(ai, view.paintAt(source.indexOf('码')).color)
        assertTrue(view.paintAt(source.indexOf('山')).isUnderlineText)
        assertEquals(ai, view.paintAt(source.indexOf("https")).color)
        assertEquals(Color.BLACK, view.paintAt(source.indexOf('手')).color)
        assertTrue(text.getSpans(0, text.length, URLSpan::class.java).isEmpty())
        assertTrue(text.getSpans(0, text.length, ReplacementSpan::class.java).isEmpty())
        val copy = SpannableStringBuilder(text)
        assertEquals(source, copy.toString())
        assertTrue(copy.getSpans(0, copy.length, PaperSpan::class.java).isEmpty())

        assertTrue(view.requestFocus())
        view.setSelection(7, 2)
        renderer.onPreDraw()
        assertEquals(Color.BLACK, view.paintAt(2).color)
        assertEquals(ai, view.paintAt(3).color)
        renderer.renderStyle(false, ranges, Color.MAGENTA, muted)
        assertFalse(view.paintAt(4).isFakeBoldText)
        assertEquals(Color.MAGENTA, view.paintAt(4).color)
        assertEquals(Color.BLACK, view.paintAt(2).color)
        assertEquals(7, view.selectionStart)
        assertEquals(2, view.selectionEnd)
        assertSame(text, view.editableText)
        assertEquals(source, text.toString())
        renderer.dispose()
        assertTrue(text.getSpans(0, text.length, PaperSpan::class.java).isEmpty())
    }

    @Test fun syntaxTakesNoSpaceUntilEnteredAndPlainModeRestoresEveryOffset() {
        val source = "# 南站\n**雨** [站台](https://example.invalid)\n尾声"
        val view = editor(source)
        val renderer = PaperMarkup(view)
        val buffer = view.editableText
        val url = source.indexOf("https")
        renderer.renderStyle(true, listOf(InkRange(url, url + 5)), ai, muted)
        view.sizePaper()
        assertEquals(0f, view.paintAt(0).textScaleX, .001f)
        assertEquals(0f, view.paintAt(url).textScaleX, .001f)
        assertEquals(1f, view.paintAt(source.indexOf('雨')).textScaleX, .001f)
        assertTrue(view.requestFocus()); view.setSelection(source.indexOf("站台")); renderer.onPreDraw()
        assertEquals(1f, view.paintAt(url).textScaleX, .001f)
        view.setSelection(source.length); renderer.onPreDraw()
        assertEquals(0f, view.paintAt(url).textScaleX, .001f)
        renderer.renderStyle(false, emptyList(), ai, muted)
        assertEquals(1f, view.paintAt(url).textScaleX, .001f)
        assertSame(buffer, view.editableText); assertEquals(source, buffer.toString())
    }

    @Test fun textPaintAndNativeMarginsCoverInlineAndBlockStyles() {
        val source = "# 甲\n### 乙\n**粗** *斜* ~~删~~ `码`\n> 引\n3. 序\n+ 项\n- [x] 完\n| 名 | 值 |\n| --- | --- |\n| A | B |\n"
        val view = editor(source)
        PaperMarkup(view).renderStyle(true, emptyList(), ai, muted)
        fun paint(c: Char) = view.paintAt(source.indexOf(c))
        assertTrue(paint('甲').textSize > paint('乙').textSize)
        assertTrue(paint('乙').textSize > view.textSize)
        assertTrue(paint('粗').isFakeBoldText)
        assertTrue(paint('斜').textSkewX < 0f)
        assertTrue(paint('删').isStrikeThruText)
        assertEquals(Typeface.MONOSPACE, paint('码').typeface)
        assertNotEquals(0, paint('码').bgColor)
        assertTrue(paint('3').isFakeBoldText)
        assertTrue(paint('完').isStrikeThruText)
        assertNotEquals(0, paint('x').bgColor)
        assertEquals(Typeface.MONOSPACE, paint('B').typeface)
        assertTrue(paint('名').isFakeBoldText)
        assertNotEquals(0, paint('A').bgColor)
        for (c in "引序项完") {
            val at = source.indexOf(c)
            val margin = view.editableText.getSpans(at, at + 1, LeadingMarginSpan::class.java).single()
            assertTrue(margin.getLeadingMargin(false) > 0)
        }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun nativeCanvasPaintsCodeBackgroundQuoteStripeAndRule() {
        val source = "```kt\nval x = 1\n```\n> 引文\n---\n正文"
        val view = editor(source)
        PaperMarkup(view).renderStyle(true, emptyList(), ai, muted)
        view.sizePaper()
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        val lines = checkNotNull(view.layout)
        fun painted(line: Int, x: Int) = (lines.getLineTop(line) until lines.getLineBottom(line)).any {
            bitmap.getPixel(x, it + view.extendedPaddingTop - view.scrollY) != Color.WHITE
        }
        assertEquals(Typeface.MONOSPACE, view.paintAt(source.indexOf("val")).typeface)
        assertTrue(painted(1, 500))
        assertTrue(painted(3, 0))
        assertTrue(painted(4, 500))
        assertFalse(painted(5, 500))
    }

    @Test fun compositionDefersStyleUpdatesAndSpanOnlyCommitResumesThem() {
        val view = editor("**字**")
        val renderer = PaperMarkup(view)
        val input = checkNotNull(view.onCreateInputConnection(EditorInfo()))
        input.setComposingRegion(2, 3)
        renderer.renderStyle(true, listOf(InkRange(2, 3)), ai, muted)
        renderer.onPreDraw()
        assertEquals(2, BaseInputConnection.getComposingSpanStart(view.editableText))
        assertEquals(3, BaseInputConnection.getComposingSpanEnd(view.editableText))
        assertFalse(view.paintAt(2).isFakeBoldText)
        input.finishComposingText()
        renderer.onPreDraw()
        assertTrue(view.paintAt(2).isFakeBoldText)
        assertEquals(ai, view.paintAt(2).color)
        assertEquals("**字**", view.text.toString())
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun scrollAndEditRetainOnlyNearbySpansAndReuseUnaffectedOnes() {
        val source = "# 标题\n".repeat(1500)
        val view = editor(source)
        // Edit where the caret is. TextView follows the selection during a layout-affecting edit.
        view.setSelection(7)
        view.sizePaper(240)
        view.scrollTo(0, 0)
        val renderer = PaperMarkup(view)
        renderer.renderStyle(true, emptyList(), ai, muted)
        val buffer = view.editableText
        val heading = buffer.getSpans(2, 3, PaperSpan::class.java).single()
        view.editableText.insert(7, "新")
        view.sizePaper(240)
        view.scrollTo(0, 0)
        renderer.onPreDraw()
        assertSame(heading, buffer.getSpans(2, 3, PaperSpan::class.java).single())
        assertTrue(buffer.getSpans(2500, 5000, PaperSpan::class.java).isEmpty())
        view.scrollTo(0, checkNotNull(view.layout).getLineTop(800))
        renderer.onPreDraw()
        assertEquals(-1, buffer.getSpanStart(heading))
        assertTrue(view.paintAt(800 * 5 + 3).isFakeBoldText)
        assertTrue(buffer.getSpans(0, buffer.length, PaperSpan::class.java).size < 100)
    }
}
