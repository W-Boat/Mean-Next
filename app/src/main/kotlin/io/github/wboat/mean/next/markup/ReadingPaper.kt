package io.github.wboat.mean.next.markup

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.wboat.mean.next.R
import io.github.wboat.mean.next.text.InkRange
import io.github.wboat.mean.next.ui.IconCommand
import io.github.wboat.mean.next.ui.Mark
import io.github.wboat.mean.next.ui.Studio
import io.github.wboat.mean.next.ui.copyPassage
import io.github.wboat.mean.next.ui.passageStyle
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

@Composable
internal fun ReadingPaper(
    s: Studio, source: String, first: Int, markdown: Boolean, onEdit: (Int) -> Unit,
    modifier: Modifier = Modifier, onViewport: (Int, Int) -> Unit = { _, _ -> },
) {
    val origin = remember(source, markdown) { first.coerceIn(0, source.length) }
    var index by remember(source, markdown) { mutableStateOf<List<ReadingBlock>?>(null) }
    LaunchedEffect(source, markdown) {
        index = withContext(Dispatchers.Default) {
            try {
                readingIndex(source, markdown) { ensureActive() }
            } catch (_: RuntimeException) {
                ensureActive()
                readingIndex(source, false) { ensureActive() }
            }
        }
    }
    val blocks = index
    if (blocks == null) {
        Box(modifier, contentAlignment = Alignment.Center) {
            Text(stringResource(R.string.desk_typeset), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    val page = remember(blocks, source) { ReadingPage(blocks, origin) }
    val latestViewport by rememberUpdatedState(onViewport)
    val latestEdit by rememberUpdatedState(onEdit)
    val edit = remember(page) {
        { at: Int ->
            page.report(latestViewport)
            page.editing = true
            latestEdit(at)
        }
    }
    LaunchedEffect(page) {
        page.restore()
        snapshotFlow { page.list.firstVisibleItemIndex to page.list.firstVisibleItemScrollOffset }
            .collect { page.report(latestViewport) }
    }
    DisposableEffect(page) { onDispose { page.report(latestViewport) } }
    val p = s.prefs
    val body = passageStyle(s)
    val ink = s.marks
    BoxWithConstraints(modifier) {
        val margin = when {
            p.margin > 0 -> p.margin.dp
            maxWidth < 360.dp -> 16.dp
            maxWidth > 580.dp -> 44.dp
            else -> 22.dp
        }
        SelectionContainer {
            LazyColumn(Modifier.fillMaxSize().padding(start = margin, end = margin, top = 16.dp), state = page.list,
                contentPadding = PaddingValues(bottom = 48.dp)) {
                items(blocks.size, key = { blocks[it].start }, contentType = { blocks[it].kind }) { index ->
                    val block = blocks[index]
                    val next = blocks.getOrNull(index + 1)
                    when (block.kind) {
                        ReadingKind.TABLE -> TableRow(page, source, block, body, ink, p.markAi, edit)
                        ReadingKind.CODE -> CodeRow(page, s, source, block, body, ink, p.markAi, edit)
                        else -> {
                            val row = remember(source, block, ink) {
                                readingText(source.substring(block.start, block.end), block.start, block.kind, ink)
                            }
                            val gap = if (next != null && block.end < next.start && block.start != block.end) p.gap else 0
                            ReadLine(page, block, row, body, p.markAi, edit, Modifier.fillMaxWidth().padding(bottom = gap.dp))
                        }
                    }
                }
            }
        }
    }
}

/** Text layouts live only as long as their lazy items. Convert visual line starts back to source. */
private class ReadingPage(private val blocks: List<ReadingBlock>, private val origin: Int) {
    private val initial = blocks.indexAt(origin)
    val list = LazyListState(initial)
    private val initialOffset = CompletableDeferred<Int>()
    private var last = origin to 0
    var editing = false
    val horizontal = mutableMapOf<Int, ScrollState>()
    val visible = mutableMapOf<Int, ReadingLayout>()

    fun laidOut(block: ReadingBlock, row: ReadingLayout) {
        visible[block.start] = row
        if (initialOffset.isCompleted || blocks[initial] != block) return
        val display = row.text.displayAt(origin)
        val line = row.layout.getLineForOffset(display)
        initialOffset.complete(if (line > 0) row.layout.getLineTop(line).roundToInt() + row.top else 0)
    }

    suspend fun restore() {
        val offset = initialOffset.await()
        if (offset > 0 && !list.isScrollInProgress) list.requestScrollToItem(initial, offset)
    }

    fun report(send: (Int, Int) -> Unit) {
        if (editing) return
        val block = blocks.getOrNull(list.firstVisibleItemIndex) ?: return
        val row = visible[block.start]
        val y = list.firstVisibleItemScrollOffset
        if (row != null) {
            val inside = (y - row.top).coerceAtLeast(0)
            val line = row.layout.getLineForVerticalPosition(inside.toFloat())
            last = row.text.sourceAt(row.layout.getLineStart(line)) to
                (inside - row.layout.getLineTop(line).roundToInt()).coerceAtLeast(0)
        }
        send(last.first, last.second)
    }
}

private class ReadingLayout(val text: ReadingText, val layout: TextLayoutResult, val top: Int)

@Composable
private fun TableRow(page: ReadingPage, source: String, block: ReadingBlock, body: TextStyle,
                     ink: List<InkRange>, markAi: Boolean, edit: (Int) -> Unit) {
    val cells = remember(source, block) { tableCells(source, block.start, block.end) }
    val scroll = remember(page, block.group) { page.horizontal.getOrPut(block.group) { ScrollState(0) } }
    val colors = MaterialTheme.colorScheme
    val header = block.group == block.start
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().horizontalScroll(scroll)
            .background(if (header) colors.surfaceVariant else colors.surface)) {
            repeat(block.columns) { i ->
                val cell = cells.getOrNull(i)
                val mod = Modifier.width(138.dp).padding(horizontal = 10.dp, vertical = 6.dp)
                if (cell == null) Spacer(mod) else {
                    val row = remember(source, cell, ink) {
                        readingText(source.substring(cell), cell.first, ReadingKind.TABLE, ink)
                    }
                    val style = if (header) body.copy(fontWeight = FontWeight.SemiBold) else body
                    ReadLine(page, block, row, style, markAi, edit, mod, track = i == 0, top = 6)
                }
            }
        }
        HorizontalDivider(color = colors.outlineVariant)
    }
}

@Composable
private fun CodeRow(page: ReadingPage, s: Studio, source: String, block: ReadingBlock, body: TextStyle,
                    ink: List<InkRange>, markAi: Boolean, edit: (Int) -> Unit) {
    val context = LocalContext.current
    val failed = stringResource(R.string.desk_code_failed)
    val row = remember(source, block, ink) {
        readingText(source.substring(block.start, block.end), block.start, block.kind, ink)
    }
    val first = block.group == block.start
    val end = block.limit == block.end
    val radius = 10.dp
    val shape = RoundedCornerShape(if (first) radius else 0.dp, if (first) radius else 0.dp,
        if (end) radius else 0.dp, if (end) radius else 0.dp)
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant, shape)
        .padding(horizontal = 12.dp)) {
        if (first) DisableSelection {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                IconCommand(Mark.COPY, stringResource(R.string.desk_copy_code)) {
                    if (!copyPassage(context, source.substring(block.group, block.limit), s.privatePaper)) s.message = failed
                }
            }
        }
        val style = body.copy(fontFamily = FontFamily.Monospace, fontSize = body.fontSize * .9f)
        ReadLine(page, block, row, style, markAi, edit,
            Modifier.fillMaxWidth().padding(bottom = if (end) 12.dp else 0.dp), top = if (first) 48 else 0)
    }
}

@Composable
private fun ReadLine(page: ReadingPage, block: ReadingBlock, row: ReadingText, body: TextStyle,
                     markAi: Boolean, edit: (Int) -> Unit, modifier: Modifier, track: Boolean = true, top: Int = 0) {
    val colors = MaterialTheme.colorScheme
    val title = row.marks.firstOrNull { it.kind == Kind.HEADING }
    val quote = row.marks.firstOrNull { it.kind == Kind.QUOTE }
    val rule = row.marks.any { it.kind == Kind.RULE }
    val styled = remember(row, colors.primary, colors.surfaceVariant, markAi) {
        row.styled(colors.primary, colors.surfaceVariant, markAi)
    }
    val style = if (title == null) body else body.copy(fontSize = body.fontSize * headingScale(title.value),
        fontWeight = FontWeight.SemiBold, lineHeight = (body.fontSize.value * headingScale(title.value) * 1.45f).sp)
    val description = stringResource(R.string.desk_edit_here)
    val hit = remember(row) { arrayOfNulls<TextLayoutResult>(1) }
    val topPx = with(androidx.compose.ui.platform.LocalDensity.current) { top.dp.roundToPx() }
    if (track) DisposableEffect(page, block, row) {
        onDispose { if (page.visible[block.start]?.text === row) page.visible.remove(block.start) }
    }
    val gutter = if (quote == null) Modifier else Modifier.drawBehind {
        repeat(quote.value) { i ->
            val x = (1 + i * 8).dp.toPx()
            drawLine(colors.outlineVariant, Offset(x, 0f), Offset(x, size.height), 2.dp.toPx())
        }
    }.padding(start = (6 + quote.value * 8).dp)
    val line = if (rule) Modifier.drawBehind {
        drawLine(colors.outlineVariant, Offset(0f, size.height / 2), Offset(size.width, size.height / 2), 1.dp.toPx())
    } else Modifier
    Text(styled, modifier.then(gutter).then(line).semantics {
        if (title != null) heading()
        customActions = listOf(CustomAccessibilityAction(description) { edit(row.sourceAt(0)); true })
    }.readDoubleTap(row) { point ->
        hit[0]?.let { edit(row.sourceAt(it.getOffsetForPosition(point))) }
    }, color = colors.onSurface, style = style, onTextLayout = { result ->
        hit[0] = result
        if (track) page.laidOut(block, ReadingLayout(row, result, topPx))
    })
}

/** Passive observation leaves long press selection, drag and horizontal scrolling with Compose. */
private fun Modifier.readDoubleTap(row: ReadingText, edit: (Offset) -> Unit) = pointerInput(row) {
    var last = -1L
    var point = Offset.Zero
    val slop = viewConfiguration.touchSlop
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val change = event.changes.singleOrNull()
            if (change == null || change.id != down.id || (change.position - down.position).getDistance() > slop ||
                change.uptimeMillis - down.uptimeMillis >= viewConfiguration.longPressTimeoutMillis) {
                last = -1L
                break
            }
            if (!change.pressed) {
                if (last >= 0 && down.uptimeMillis - last in viewConfiguration.doubleTapMinTimeMillis..
                    viewConfiguration.doubleTapTimeoutMillis && (change.position - point).getDistance() <= slop * 3) {
                    edit(change.position)
                    last = -1L
                } else {
                    point = change.position
                    last = change.uptimeMillis
                }
                break
            }
        }
    }
}

private fun ReadingText.styled(ai: Color, shade: Color, markAi: Boolean): AnnotatedString = buildAnnotatedString {
    append(this@styled.text)
    for (m in marks) {
        if (m.end == m.start) continue
        val style = when (m.kind) {
            Kind.BOLD, Kind.TASK -> SpanStyle(fontWeight = FontWeight.Bold)
            Kind.ITALIC -> SpanStyle(fontStyle = FontStyle.Italic)
            Kind.STRIKE -> SpanStyle(textDecoration = TextDecoration.LineThrough)
            Kind.CODE -> SpanStyle(fontFamily = FontFamily.Monospace, background = shade)
            Kind.LINK -> SpanStyle(textDecoration = TextDecoration.Underline)
            Kind.AI -> SpanStyle(color = ai, textDecoration = if (markAi) TextDecoration.Underline else null)
            else -> continue
        }
        addStyle(style, m.start, m.end)
    }
}
