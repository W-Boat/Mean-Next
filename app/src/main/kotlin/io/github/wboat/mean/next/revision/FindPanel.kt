package io.github.wboat.mean.next.revision

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.wboat.mean.next.R
import io.github.wboat.mean.next.ui.*
import kotlinx.coroutines.delay

internal class FindInput(selection: String) {
    var query by mutableStateOf(selection)
    var replacement by mutableStateOf("")
    var replacing by mutableStateOf(false)
    var caseSensitive by mutableStateOf(false)
    var selectionOnly by mutableStateOf(false)
}

@Composable private fun FindField(value: String, hint: String, modifier: Modifier, onEdit: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    BasicTextField(value, onEdit, modifier.fillMaxWidth().heightIn(min = 48.dp)
        .semantics { contentDescription = hint }.drawBehind {
            val width = if (focused) 1.dp.toPx() else 1f
            val y = size.height - width / 2
            drawLine(if (focused) colors.primary else colors.outlineVariant, Offset(0f, y), Offset(size.width, y), width)
        }.padding(horizontal = 8.dp, vertical = 10.dp), maxLines = 4,
        textStyle = TextStyle(color = colors.onSurface, fontSize = 16.sp, lineHeight = 24.sp),
        cursorBrush = SolidColor(colors.primary), interactionSource = interaction,
        decorationBox = { field ->
            Box(contentAlignment = Alignment.CenterStart) {
                if (value.isEmpty()) Text(hint, color = colors.onSurfaceVariant, fontSize = 15.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                field()
            }
        })
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun FindPanel(s: Studio, doc: RevisionDocument, origin: Bounds, input: FindInput) {
    val replacing = input.replacing
    val search = Search(input.query, input.caseSensitive, if (input.selectionOnly) origin else doc.all)
    var result by remember(doc, search) { mutableStateOf<Matches?>(null) }
    var current by remember(doc, search) { mutableIntStateOf(-1) }
    var all by remember(doc, search) { mutableStateOf(true) }
    val exceptions = remember(doc, search) { mutableStateSetOf<Int>() }
    var preview by remember(doc, search) { mutableStateOf<Prepare?>(null) }
    val list = rememberLazyListState()
    val away by remember(list) { derivedStateOf { list.firstVisibleItemIndex > 0 } }
    var first by remember(doc, search) { mutableIntStateOf(0) }
    fun jump(found: Matches, index: Int) {
        if (index !in 0 until found.size || !doc.current(s.book) || s.desk != "find") return
        current = index
        s.highlight(found.ranges, index)
        s.jumpTo(found.start(index), found.end(index))
    }
    DisposableEffect(s, doc, search) {
        onDispose { s.highlight(emptyList(), -1) }
    }
    LaunchedEffect(doc, search) {
        list.requestScrollToItem(0)
        if (search.query.isEmpty()) return@LaunchedEffect
        delay(120)
        val found = doc.find(search)
        if (!doc.current(s.book) || s.desk != "find" || input.query != search.query || input.caseSensitive != search.caseSensitive ||
            (if (input.selectionOnly) origin else doc.all) != search.bounds) return@LaunchedEffect
        result = found
        if (found.size > 0) {
            first = found.atOrAfter(origin.start)
            jump(found, first)
        }
    }
    preview?.let { PreviewPanel(s, doc, it, true) { preview = null }; return }
    val found = result ?: Matches.None
    val count = found.size
    val selected = Picks(all, exceptions.toSet())
    val chosen = selected.count(count)
    val colors = MaterialTheme.colorScheme
    fun step(delta: Int) {
        if (count == 0) return
        val index = (current + count + delta) % count
        jump(found, index)
        first = index
        list.requestScrollToItem(0)
    }
    fun prepare(picks: Picks) {
        val value = input.replacement
        preview = { check -> found.replace(doc.text, value, picks, check) }
    }
    val gutter = numberWidth(count)
    Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        FindField(input.query, stringResource(R.string.revision_find_field),
            Modifier.weight(1f).heightIn(max = 76.dp).testTag("find-text")) { input.query = it }
        if (away) IconAction(Mark.FIRST, stringResource(R.string.revision_controls)) { list.requestScrollToItem(0) }
        IconAction(Mark.PREVIOUS, stringResource(R.string.revision_previous), enabled = count > 0) { step(-1) }
        IconAction(Mark.NEXT, stringResource(R.string.revision_next), enabled = count > 0) { step(1) }
        IconAction(Mark.CLOSE, stringResource(R.string.revision_close_find)) { s.closeDesk() }
    }
    LazyColumn(Modifier.fillMaxWidth().testTag("find-results"), state = list) {
        item(key = "controls", contentType = "controls") {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                if (count > 0) {
                    val announce = stringResource(R.string.revision_announce, current + 1, count)
                    Text(stringResource(R.string.revision_count, current + 1, count),
                        Modifier.align(Alignment.CenterVertically).padding(start = 8.dp, end = 4.dp).clearAndSetSemantics {
                            this[SemanticsProperties.TestTag] = "find-count"
                            contentDescription = announce
                            liveRegion = LiveRegionMode.Polite
                        }, color = colors.onSurfaceVariant, fontSize = 13.sp)
                }
                TextButton(onClick = { input.replacing = !replacing }, modifier = Modifier.testTag("find-replace")
                    .heightIn(min = 48.dp).semantics { this.selected = replacing }, contentPadding = PaddingValues(horizontal = 6.dp)) {
                    val ink = if (replacing) colors.primary else colors.onSurface
                    Glyph(Mark.REPLACE, ink, Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.revision_replace), color = ink)
                }
                if (!origin.empty) Option(stringResource(R.string.revision_part), input.selectionOnly) { input.selectionOnly = it }
                Option(stringResource(R.string.revision_case), input.caseSensitive) { input.caseSensitive = it }
                IconAction(Mark.RETURN, stringResource(R.string.revision_origin)) { s.returnToOrigin() }
            }
            if (replacing) {
                FindField(input.replacement, stringResource(R.string.revision_replace_field),
                    Modifier.testTag("replace-text")) { input.replacement = it }
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Option(stringResource(R.string.revision_pick_all), count > 0 && chosen == count, count > 0) {
                        all = it
                        exceptions.clear()
                    }
                    TextButton(onClick = { prepare(Picks(false, setOf(current))) }, enabled = current >= 0,
                        modifier = Modifier.testTag("find-current").heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.revision_current), color = if (current >= 0) colors.onSurface else colors.onSurfaceVariant)
                    }
                    TextButton(onClick = { prepare(selected) }, enabled = chosen > 0,
                        modifier = Modifier.testTag("find-preview").heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.revision_chosen, chosen), fontWeight = FontWeight.Medium)
                    }
                }
            }
            if (count > 0) HorizontalDivider(thickness = Dp.Hairline, color = colors.outlineVariant)
            if (count == 0) Notice(stringResource(when {
                input.query.isEmpty() -> R.string.revision_query_hint
                result == null -> R.string.revision_working
                input.selectionOnly -> R.string.revision_none_selected
                else -> R.string.revision_none
            }))
        }
        // Start at the requested match and wrap in document order. Navigation keeps controls in view.
        val offset = first
        items(count, key = { found.start((offset + it) % count) }, contentType = { "match" }) { row ->
            val index = (offset + row) % count
            val active = index == current
            Row(Modifier.fillMaxWidth().drawBehind {
                if (active) {
                    val x = 1.dp.toPx()
                    val mid = size.height / 2
                    drawLine(colors.primary, Offset(x, mid - 9.dp.toPx()), Offset(x, mid + 9.dp.toPx()), 2.dp.toPx())
                }
            }, verticalAlignment = Alignment.CenterVertically) {
                if (replacing) {
                    val label = stringResource(R.string.revision_pick_one, index + 1)
                    Checkbox(index in selected, onCheckedChange = {
                        if (!exceptions.add(index)) exceptions.remove(index)
                    }, modifier = Modifier.size(48.dp).semantics { contentDescription = label })
                }
                val start = found.start(index)
                val end = found.end(index)
                Row(Modifier.weight(1f).heightIn(min = 48.dp).semantics { this.selected = active }
                    .clickable(role = Role.Button) { jump(found, index) }.padding(start = if (replacing) 0.dp else 8.dp,
                        end = 8.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text((index + 1).toString(), Modifier.width(gutter), textAlign = TextAlign.End, fontSize = 13.sp,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                        color = if (active) colors.primary else colors.onSurfaceVariant)
                    val value = doc.text.excerpt(start, end).replace("\r\n", "↵").replace('\n', '↵').replace('\r', '↵')
                        .replace('\u2028', '↵').replace('\u2029', '↵')
                    Text(contextLine(doc.text, start, end, value, colors), Modifier.padding(start = 12.dp),
                        fontSize = 15.sp, lineHeight = 23.sp, color = colors.onSurface)
                }
            }
        }
    }
}
