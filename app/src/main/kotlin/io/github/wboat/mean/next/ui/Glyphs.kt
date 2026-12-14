package io.github.wboat.mean.next.ui

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.PathParser
import io.github.wboat.mean.next.R
import java.util.EnumMap

// One optical grid for EditText's selection menu and every Compose surface. Paths are never transformed in place.
private class ShapeData(outline: String = "", fill: String = "", blue: String = "") {
    val stroke = outline.takeIf { it.isNotEmpty() }?.let { PathParser.createPathFromPathData(it) }
    val solid = if (fill.isEmpty()) Path() else checkNotNull(PathParser.createPathFromPathData(fill))
    val accent = blue.takeIf { it.isNotEmpty() }?.let { PathParser.createPathFromPathData(it) }

    fun dot(x: Float, y: Float, radius: Float = 1.25f) {
        solid.addCircle(x, y, radius, Path.Direction.CW)
    }
}

private const val BOX = "M6 3H18Q21 3 21 6V18Q21 21 18 21H6Q3 21 3 18V6Q3 3 6 3Z"
private const val KEYS = "M5 4H19Q22 4 22 7V14Q22 17 19 17H5Q2 17 2 14V7Q2 4 5 4ZM9 14H15"
private const val PAGE = "M6 2.5H14L20 8.5V19Q20 21.5 17.5 21.5H6Q4 21.5 4 19.5V4.5Q4 2.5 6 2.5ZM14 3V8.5H19.5"
private const val LENS = "M17.5 10A7.5 7.5 0 1 1 2.5 10A7.5 7.5 0 1 1 17.5 10ZM15.5 15.5L21.5 21.5"
private const val BRACKETS = "M8 3H5Q3 3 3 5V8M16 3H19Q21 3 21 5V8M21 16V19Q21 21 19 21H16M8 21H5Q3 21 3 19V16"
private const val PARAGRAPH_LINES = "M3 4H21M12 9.5H21M12 14.5H19M3 20H21"

private fun artwork(mark: Mark): ShapeData = when (mark) {
    Mark.BACK -> ShapeData("M15.5 3L6.5 12L15.5 21")
    Mark.BOOK -> ShapeData("M2 4Q7 2.5 12 5.5Q17 2.5 22 4V19Q17 17.5 12 20.5Q7 17.5 2 19ZM12 5.5V20")
    Mark.ADD -> ShapeData("M3 12H21M12 3V21")
    Mark.CLOSE -> ShapeData("M4.5 4.5L19.5 19.5M4.5 19.5L19.5 4.5")
    Mark.GEAR -> ShapeData("M10.4 2H13.6L14.2 4.5L15.8 5.2L18 3.9L20.1 6L18.8 8.2L19.5 9.8L22 10.4V13.6" +
        "L19.5 14.2L18.8 15.8L20.1 18L18 20.1L15.8 18.8L14.2 19.5L13.6 22H10.4L9.8 19.5L8.2 18.8" +
        "L6 20.1L3.9 18L5.2 15.8L4.5 14.2L2 13.6V10.4L4.5 9.8L5.2 8.2L3.9 6L6 3.9L8.2 5.2L9.8 4.5Z" +
        "M15.5 12A3.5 3.5 0 1 1 8.5 12A3.5 3.5 0 1 1 15.5 12Z")
    Mark.UNDO -> ShapeData("M9 3.5L2.5 10L9 16.5M3 10H16A5 5 0 0 1 16 20H13")
    Mark.REDO -> ShapeData("M15 3.5L21.5 10L15 16.5M21 10H8A5 5 0 0 0 8 20H11")
    Mark.EXPORT -> ShapeData("M3 14V18Q3 21 6 21H18Q21 21 21 18V14M12 2.5V15.5M6.5 10L12 15.5L17.5 10")
    Mark.ARROW -> ShapeData("M8.5 3L17.5 12L8.5 21")
    Mark.SEND -> ShapeData("M12 21V3M4.5 10.5L12 3L19.5 10.5")
    Mark.STOP -> ShapeData(fill = "M7 4H17Q20 4 20 7V17Q20 20 17 20H7Q4 20 4 17V7Q4 4 7 4Z")
    Mark.MOON -> ShapeData("M10 2.5C-1 4.8 0 21.5 12.5 21.5Q19 21.5 21.5 14.3C14 17 7 10 10 2.5Z")
    Mark.PARTNER -> ShapeData("M2.5 4.5H10.5V13L6.5 19L2.5 13ZM6.5 18V11M3 8H10",
        blue = "M13.5 6.5H21.5V15L17.5 21L13.5 15ZM17.5 20V13M14 10H21")
    Mark.MORE -> ShapeData().apply { dot(4f, 12f, 1.85f); dot(12f, 12f, 1.85f); dot(20f, 12f, 1.85f) }
    Mark.TOOLS -> ShapeData("M5 3H8Q10 3 10 5V8Q10 10 8 10H5Q3 10 3 8V5Q3 3 5 3ZM16 3H19Q21 3 21 5V8Q21 10 19 10H16Q14 10 14 8V5Q14 3 16 3ZM5 14H8Q10 14 10 16V19Q10 21 8 21H5Q3 21 3 19V16Q3 14 5 14ZM16 14H19Q21 14 21 16V19Q21 21 19 21H16Q14 21 14 19V16Q14 14 16 14Z")
    Mark.KEYBOARD, Mark.HIDE_KEYBOARD -> {
        val hide = mark == Mark.HIDE_KEYBOARD
        ShapeData(if (hide) KEYS + "M9 19.5L12 22L15 19.5" else KEYS).apply {
            for (row in 0..1) for (column in 0..3) dot(6f + column * 4f, 7.5f + row * 3.2f, .94f)
            if (!hide) { stroke?.offset(0f, 1.5f); solid.offset(0f, 1.5f) }
        }
    }
    Mark.OUTLINE -> ShapeData("M3 4H21M5 8V19H9M5 12H9M13 12H21M13 19H18")
    Mark.READ -> ShapeData("M2 12Q6 4.5 12 4.5T22 12Q18 19.5 12 19.5T2 12ZM15.5 12A3.5 3.5 0 1 1 8.5 12A3.5 3.5 0 1 1 15.5 12Z")
    Mark.EDIT -> ShapeData("M3 21L4.5 15.3L16 3.8Q17.7 2.1 19.5 3.9L20.1 4.5Q21.9 6.3 20.2 8L8.7 19.5ZM13.6 6.2L17.8 10.4M4.8 15L9 19.2")
    Mark.HISTORY -> ShapeData("M2.5 4V9H7.5M3 8.5A9.5 9.5 0 1 1 3.5 16.5M12 6.5V12L16 14.5")
    Mark.LOCK -> ShapeData("M7 9V7A5 5 0 0 1 17 7V9M6.5 9H17.5Q20 9 20 11.5V19Q20 21.5 17.5 21.5H6.5Q4 21.5 4 19V11.5Q4 9 6.5 9ZM12 14V17")
    Mark.COPY -> ShapeData("M4.5 16H4Q2.5 16 2.5 14V5Q2.5 2.5 5 2.5H14Q16 2.5 16 4V4.5M10 7H19Q21.5 7 21.5 9.5V19Q21.5 21.5 19 21.5H10Q7.5 21.5 7.5 19V9.5Q7.5 7 10 7Z")
    Mark.PASTE -> ShapeData("M8 4H6Q4 4 4 6V19Q4 21.5 6.5 21.5H17.5Q20 21.5 20 19V6Q20 4 18 4H16M8 6H16V4Q16 2 14 2H10Q8 2 8 4ZM8 11H16M8 16H13")
    Mark.SEARCH -> ShapeData(LENS)
    Mark.FIND -> ShapeData(LENS + "M6.5 8H13.5M6.5 12H11")
    Mark.REPLACE -> ShapeData("M3 9V7Q3 5 5 5H20M16 2L20 5L16 8M21 15V17Q21 19 19 19H4M8 16L4 19L8 22M8 12H16")
    Mark.FORMAT -> ShapeData("M2.5 4H21.5M7 9.5H21.5M7 15H18M2.5 20.5H15M2.5 9.5V15")
    Mark.PIN -> ShapeData("M6.5 3H17.5M8 3L7 11L4 14V15.5H20V14L17 11L16 3M12 15.5V22")
    Mark.CHECK -> ShapeData("M2.5 12.5L9 19L21.5 5.5")
    Mark.SORT -> ShapeData("M6 3V21M2.5 17.5L6 21L9.5 17.5M11 5H22M11 10H19M11 15H16")
    Mark.SELECT -> ShapeData("M3 6L5 8L9 3.5M13 6H21M3 17L5 19L9 14.5M13 17H21")
    Mark.INVERT -> ShapeData("M12 2.5A9.5 9.5 0 1 1 12 21.5A9.5 9.5 0 1 1 12 2.5Z", fill = "M12 3A9 9 0 0 0 12 21Z")
    Mark.MERGE -> ShapeData("M4 21V18C4 13 12 15 12 9V3M20 21V18C20 13 12 15 12 9M7 8L12 3L17 8")
    Mark.SAVE -> ShapeData("M5 3H16.5L21 7.5V19Q21 21 19 21H5Q3 21 3 19V5Q3 3 5 3ZM8 3V9H15V3M7 21V14H17V21")
    Mark.PAPER -> ShapeData(PAGE + "M8 12H16M8 16.5H14")
    Mark.SHARE -> ShapeData("M7.5 10.5L16 6M7.5 13.5L16 18M2 12A3 3 0 1 0 8 12A3 3 0 1 0 2 12ZM16 5A3 3 0 1 0 22 5A3 3 0 1 0 16 5ZM16 19A3 3 0 1 0 22 19A3 3 0 1 0 16 19Z")
    Mark.COMPARE -> ShapeData("M12 2V22M8 4H4Q2 4 2 6V18Q2 20 4 20H8M16 4H20Q22 4 22 6V18Q22 20 20 20H16M5.5 9H8M5.5 13H8M16 9H18.5M16 15H18.5")
    Mark.RETRY -> ShapeData("M3 9A9.3 9.3 0 1 1 4 17M3 3.5V9H8.5")
    Mark.FEEDBACK -> ShapeData("M6 3H18Q21.5 3 21.5 6.5V14Q21.5 17.5 18 17.5H11L5 21V17.5Q2.5 17.5 2.5 14V6.5Q2.5 3 6 3ZM7 8H17M7 12.5H13")
    Mark.DELETE -> ShapeData("M2.5 5.5H21.5M8.5 5V4Q8.5 2 10.5 2H13.5Q15.5 2 15.5 4V5M5 6L6 19Q6.2 21.5 8.5 21.5H15.5Q17.8 21.5 18 19L19 6M10 10V17M14 10V17")
    Mark.DRAG -> ShapeData("M7 12H2M5 9L2 12L5 15M17 12H22M19 9L22 12L19 15M9 4H15M12 4V20M9 20H15")
    Mark.ASK -> ShapeData("M12 3C6.3 3 2.5 6.5 2.5 11C2.5 13.5 3.6 15.4 5.6 17L4.6 21L10 18.9Q11 19 12 19C17.7 19 21.5 15.5 21.5 11S17.7 3 12 3Z").apply {
        dot(8f, 11f, 1.05f); dot(12f, 11f, 1.05f); dot(16f, 11f, 1.05f)
    }
    Mark.REWRITE -> ShapeData("M3 5H13M3 10H9M3 15H6M10 21L11 16.5L19 8.5L22 11.5L14 19.5ZM16.5 11L19.5 14")
    Mark.CONTINUE -> ShapeData("M3 5H21M3 11H15M3 17H10M13.5 17H21.5M18 13.5L21.5 17L18 20.5")
    Mark.AI -> ShapeData("M10 4C11 10 12 12 18 13C12 14 11 16 10 22C9 16 8 14 2 13C8 12 9 10 10 4ZM18.5 2V8M15.5 5H21.5")
    Mark.FILTER -> ShapeData("M3 3.5H21V6L14 13V19L10 21V13L3 6Z")
    Mark.TEMPLATE -> ShapeData(BOX + "M3 9H21M10 9V21M14 13H17M14 17H17")
    Mark.PREVIOUS -> ShapeData("M3 16L12 7L21 16")
    Mark.NEXT -> ShapeData("M3 8L12 17L21 8")
    Mark.RETURN -> ShapeData("M12 2V6M12 18V22M2 12H6M18 12H22M4 12A8 8 0 1 0 20 12A8 8 0 1 0 4 12Z").apply { dot(12f, 12f, 2f) }
    Mark.LEFT -> ShapeData("M21 12H3M10 5L3 12L10 19")
    Mark.RIGHT -> ShapeData("M3 12H21M14 5L21 12L14 19")
    Mark.EXTEND_LEFT -> ShapeData("M21 4V20M16.5 5H12M16.5 19H12M16 12H3M7.5 7.5L3 12L7.5 16.5")
    Mark.EXTEND_RIGHT -> ShapeData("M3 4V20M7.5 5H12M7.5 19H12M8 12H21M16.5 7.5L21 12L16.5 16.5")
    Mark.LINE_START -> ShapeData("M3 3V21M21 12H7M13 6L7 12L13 18")
    Mark.LINE_END -> ShapeData("M21 3V21M3 12H17M11 6L17 12L11 18")
    Mark.PARAGRAPH -> ShapeData("M20 3H10A5.5 5.5 0 0 0 10 14H12M12 3V21M17 3V21")
    Mark.ALL -> ShapeData(BRACKETS + "M7.5 8H16.5V16H7.5Z")
    Mark.FIRST -> ShapeData("M3 3H21M12 21V7M6 13L12 7L18 13")
    Mark.LAST -> ShapeData("M3 21H21M12 3V17M6 11L12 17L18 11")
    Mark.COLLAPSE -> ShapeData("M12 3V21M2 12H8M5 9L8 12L5 15M22 12H16M19 9L16 12L19 15")
    Mark.RAISE -> ShapeData("M3 6H11M3 12H8M3 18H11M16.5 21V3M12 7.5L16.5 3L21 7.5")
    Mark.LOWER -> ShapeData("M3 6H11M3 12H8M3 18H11M16.5 3V21M12 16.5L16.5 21L21 16.5")
    Mark.INDENT -> ShapeData(PARAGRAPH_LINES + "M4 8L8 12L4 16")
    Mark.OUTDENT -> ShapeData(PARAGRAPH_LINES + "M7 8L3 12L7 16")
    Mark.QUOTE -> ShapeData("M10 6H3V13H9Q9 17 5 19M21 6H14V13H20Q20 17 16 19")
    Mark.BOLD -> ShapeData("M6.5 3H13A4.25 4.25 0 0 1 13 11.5H6.5ZM13 11.5H14A4.75 4.75 0 0 1 14 21H6.5V11.5")
    Mark.ITALIC -> ShapeData("M10 3H20M4 21H14M15 3L9 21")
    Mark.STRIKE -> ShapeData("M18 6C16 2 6 2 6 7Q6 8.5 8 9M2.5 12H21.5M16 15C22 21 8 23 5 18")
    Mark.LINK -> ShapeData("M10 7L13 4A5 5 0 0 1 20 11L17 14M7 10L4 13A5 5 0 0 0 11 20L14 17M8.5 15.5L15.5 8.5")
    Mark.LIST -> ShapeData("M9 5H21M9 12H21M9 19H21").apply { dot(4f, 5f); dot(4f, 12f); dot(4f, 19f) }
    Mark.NUMBERED -> ShapeData("M10 6H21M10 17H21M3 5L5 3.5V9M2.5 15.5C3 12.5 8 13.5 6 16.5L2.5 20H7")
    Mark.TODO -> ShapeData(BOX)
    Mark.DONE -> ShapeData(BOX + "M7.5 12L10.5 15L16.5 9")
    Mark.CODE -> ShapeData("M7 6L2 12L7 18M17 6L22 12L17 18M14 3L10 21")
    Mark.CODE_BLOCK -> ShapeData(BOX + "M10 9L7 12L10 15M14 9L17 12L14 15")
    Mark.FORMULA -> ShapeData("M18.5 4C16 1 12 2 11 7L9 17C8 22 5 23 3 20M6 10H15M15 15L21 21M21 15L15 21")
    Mark.FOOTNOTE -> ShapeData("M3 6H12M3 12H12M3 20H21M17 5L19 3.5V10M16.5 10H21.5")
    Mark.MINUS -> ShapeData("M4 12H20")
    Mark.SYMBOL -> ShapeData("M5 6H10V11H5ZM10 11Q10 15 6 16M15 6H20V11H15ZM20 11Q20 15 16 16")
    Mark.DATE -> ShapeData("M6 5H18Q21 5 21 8V18Q21 21 18 21H6Q3 21 3 18V8Q3 5 6 5ZM7 2V7M17 2V7M3 10H21M8 15H11")
    Mark.SLOT -> ShapeData("M7 4H3V20H7M17 4H21V20H17M9 12H15M12 9V15")
    Mark.UNPIN -> ShapeData("M7 3H18M16 3L17 11L20 14V15H18M8 8L7 11L4 14V15H14M12 15V22M2 2L22 22")
    Mark.SCOPE -> ShapeData("M3 7H6M11 7H21M3 17H13M18 17H21M6 7A2.5 2.5 0 1 0 11 7A2.5 2.5 0 1 0 6 7M13 17A2.5 2.5 0 1 0 18 17A2.5 2.5 0 1 0 13 17")
    Mark.EXIT -> ShapeData("M11 3H5Q3 3 3 5V19Q3 21 5 21H11M9 12H21M16 7L21 12L16 17")
    Mark.HALF -> ShapeData("M3 9H9V3M21 15H15V21M3 3L9 9M21 21L15 15")
    Mark.CARD -> ShapeData("M6 4H18Q22 4 22 8V16Q22 20 18 20H6Q2 20 2 16V8Q2 4 6 4ZM2 13H22M10 16.5H14")
    Mark.NEWLINE -> ShapeData("M20 4V12Q20 15 17 15H4M9 10L4 15L9 20")
    Mark.PAUSE -> ShapeData(fill = "M6 5H10V19H6ZM14 5H18V19H14Z")
    Mark.LISTEN -> ShapeData("M5 11V9A7 7 0 0 1 19 9Q19 12 16 14Q14 15 13 18Q12 21 9 21Q6 21 6 18M9 9A3 3 0 0 1 15 9Q15 11 12 12Q10 13 10 15")
    Mark.SHORTEN -> ShapeData("M3 4H21M3 10H15M3 16H10M14 17H22")
    Mark.FOLLOW -> ShapeData("M6 3H18Q21 3 21 6V14Q21 17 18 17H11L5 21V17Q3 17 3 14V6Q3 3 6 3ZM9 10H15M12 7V13")
    Mark.INSERT -> ShapeData("M4 3H20M4 8H14M4 13H9M4 18H8M12 17L15 20L22 12")
}

private class GlyphPainter {
    val shapes = EnumMap<Mark, ShapeData>(Mark::class.java)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = 1.75f
    }
}

private val painters = ThreadLocal.withInitial { GlyphPainter() }

internal fun drawGlyph(canvas: Canvas, mark: Mark, bounds: RectF, color: Int, accent: Int = color, rtl: Boolean = false) {
    if (bounds.isEmpty) return
    val painter = checkNotNull(painters.get())
    val shape = painter.shapes.getOrPut(mark) { artwork(mark) }
    val paint = painter.paint
    val factor = minOf(bounds.width(), bounds.height()) / 24f
    val saved = canvas.save()
    try {
        canvas.translate(bounds.centerX(), bounds.centerY())
        canvas.scale(if (rtl && mark.mirror) -factor else factor, factor)
        canvas.translate(-12f, -12f)
        paint.color = color
        paint.style = Paint.Style.STROKE
        shape.stroke?.let { canvas.drawPath(it, paint) }
        shape.accent?.let { paint.color = accent; canvas.drawPath(it, paint) }
        if (!shape.solid.isEmpty) {
            paint.style = Paint.Style.FILL
            paint.color = color
            canvas.drawPath(shape.solid, paint)
        }
    } finally { canvas.restoreToCount(saved) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun GlyphSheet() {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize().background(colors.surface).testTag("glyph-sheet")
        .verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 16.dp)) {
        Text(stringResource(R.string.glyph_states), Modifier.semantics { heading() }, color = colors.onSurface,
            fontSize = 18.sp, lineHeight = 26.sp, fontWeight = FontWeight.Medium)
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            for (state in listOf(R.string.glyph_normal, R.string.glyph_disabled, R.string.glyph_focused,
                R.string.glyph_selected, R.string.glyph_pressed)) {
                Column(Modifier.width(56.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    IconFace(Mark.PARTNER, enabled = state != R.string.glyph_disabled, selected = state == R.string.glyph_selected,
                        focused = state == R.string.glyph_focused, pressed = state == R.string.glyph_pressed, sample = true)
                    Text(stringResource(state), fontSize = 13.sp, lineHeight = 19.sp, color = colors.onSurfaceVariant)
                }
            }
        }
        HorizontalDivider(Modifier.padding(vertical = 12.dp), color = colors.outlineVariant)
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly,
            verticalArrangement = Arrangement.spacedBy(9.dp)) {
            for (mark in Mark.entries) {
                Column(Modifier.width(66.dp).testTag("glyph-${mark.name}"), horizontalAlignment = Alignment.CenterHorizontally) {
                    Glyph(mark, colors.onSurface, Modifier.padding(vertical = 9.dp))
                    Text(stringResource(mark.title), color = colors.onSurfaceVariant, textAlign = TextAlign.Center,
                        fontSize = 13.sp, lineHeight = 19.sp)
                }
            }
        }
    }
}
