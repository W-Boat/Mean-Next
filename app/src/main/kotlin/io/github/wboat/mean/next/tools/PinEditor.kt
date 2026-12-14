package io.github.wboat.mean.next.tools

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import io.github.wboat.mean.next.ui.Glyph
import io.github.wboat.mean.next.ui.Mark
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.wboat.mean.next.R
import kotlin.math.abs

private data class Drop(val second: Boolean, val index: Int)

/** Keep both rows in one grid item, so their origins stay exactly one key-height apart. */
@Composable internal fun PinEditor(tools: Toolbox, rows: Int, count: Int, save: (Toolbox, Int) -> Boolean) {
    val first = rememberLazyListState()
    val second = rememberLazyListState()
    val colors = MaterialTheme.colorScheme
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    var picked by remember { mutableStateOf<String?>(null) }
    val key = tools.pins.firstOrNull { it.id == picked }
    var target by remember(tools) { mutableStateOf<Drop?>(null) }
    val currentSave by rememberUpdatedState(save)
    val currentCount by rememberUpdatedState(count)
    val shape = RoundedCornerShape(8.dp)
    fun store(next: Toolbox) { currentSave(next, currentCount) }
    @Composable fun line(below: Boolean, state: LazyListState) {
        val keys = remember(tools, below) { tools.row(below) }
        val hover = target?.takeIf { it.second == below }?.index
        Row(Modifier.fillMaxWidth().height(50.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(if (below) R.string.tool_row_two else R.string.tool_row_one), Modifier.widthIn(min = 40.dp),
                fontSize = 12.sp, color = colors.onSurfaceVariant, maxLines = 1)
            LazyRow(Modifier.weight(1f).testTag(if (below) "pins-second" else "pins-first"), state = state) {
                itemsIndexed(keys, key = { _, item -> item.id }, contentType = { _, item -> item.id.first() }) { i, item ->
                    val selected = key == item
                    val shade = when {
                        hover == i -> colors.primary.copy(.21f)
                        selected -> colors.secondaryContainer
                        else -> colors.surfaceVariant
                    }
                    val title = item.titleText()
                    Box(Modifier.widthIn(48.dp, 98.dp).height(48.dp).clip(shape)
                        .testTag("order-${item.id}").semantics { contentDescription = title; this.selected = selected }
                        .clickable(role = Role.Button) { picked = if (selected) null else item.id }
                        .pointerInput(tools, item.id, below, rtl) {
                            var origin = Offset.Zero
                            var moved = false
                            detectDragGesturesAfterLongPress(
                                onDragStart = { start ->
                                    picked = item.id
                                    val offset = state.layoutInfo.visibleItemsInfo.firstOrNull { it.key == item.id }?.offset ?: 0
                                    origin = Offset(offset + if (rtl) size.width - start.x else start.x,
                                        start.y + if (below) 50.dp.toPx() else 0f)
                                    moved = false
                                },
                                onDragCancel = { target = null },
                                onDragEnd = {
                                    val place = target
                                    target = null
                                    if (moved && place != null) store(tools.place(item, place.second, place.index))
                                },
                            ) { change, delta ->
                                change.consume()
                                moved = true
                                origin += Offset(if (rtl) -delta.x else delta.x, delta.y)
                                val lower = origin.y >= 50.dp.toPx()
                                val info = (if (lower) second else first).layoutInfo
                                val hit = info.visibleItemsInfo.minByOrNull { abs(origin.x - it.offset - it.size / 2f) }
                                val at = when {
                                    hit == null -> 0
                                    origin.x > hit.offset + hit.size && below != lower -> hit.index + 1
                                    else -> hit.index
                                }
                                target = Drop(lower, at)
                            }
                        }.padding(4.dp).background(shade, shape)
                        .then(if (selected) Modifier.border(1.dp, colors.primary.copy(.55f), shape) else Modifier), contentAlignment = Alignment.Center) {
                        item.Face(if (selected) colors.primary else colors.onSurface, compact = true)
                    }
                }
                if (keys.isEmpty() || hover == keys.size) item("empty", contentType = "drop") {
                    Box(Modifier.height(48.dp).widthIn(min = 64.dp).then(if (hover == keys.size)
                        Modifier.background(colors.primary.copy(.18f), shape) else Modifier), contentAlignment = Alignment.Center) {
                        Text(stringResource(R.string.tool_drop), color = colors.onSurfaceVariant, fontSize = 13.sp)
                    }
                }
            }
        }
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.tool_strip), fontSize = 14.sp, fontWeight = FontWeight.Medium,
                modifier = Modifier.padding(end = 12.dp))
            Box(Modifier.weight(1f)) {
                Row(Modifier.horizontalScroll(rememberScrollState()).background(colors.surfaceVariant, RoundedCornerShape(9.dp))
                    .height(IntrinsicSize.Min), verticalAlignment = Alignment.CenterVertically) {
                    listOf(R.string.tool_off, R.string.tool_one, R.string.tool_two).forEachIndexed { value, title ->
                        val chosen = value == count
                        Box(Modifier.testTag("tool-rows-$value").semantics { selected = chosen }
                            .sizeIn(minWidth = 52.dp, minHeight = 48.dp).clickable(role = Role.RadioButton) { save(tools, value) }
                            .padding(4.dp).then(if (chosen) Modifier.background(colors.surface, shape)
                                .border(.5.dp, colors.outlineVariant, shape) else Modifier), contentAlignment = Alignment.Center) {
                            Text(stringResource(title), Modifier.padding(horizontal = 8.dp, vertical = 5.dp), fontSize = 13.sp,
                                color = if (chosen) colors.onSurface else colors.onSurfaceVariant,
                                fontWeight = if (chosen) FontWeight.SemiBold else FontWeight.Normal)
                        }
                    }
                }
            }
            val reset = stringResource(R.string.tool_reset)
            Box(Modifier.size(48.dp).semantics { contentDescription = reset }.clickable(role = Role.Button) {
                picked = null; store(Toolbox(templates = tools.templates))
            }, contentAlignment = Alignment.Center) { Glyph(Mark.RETRY, colors.onSurfaceVariant, Modifier.size(18.dp)) }
        }
        Spacer(Modifier.height(12.dp))
        line(false, first)
        line(true, second)
        Spacer(Modifier.height(12.dp))
        Box(Modifier.fillMaxWidth().height(.5.dp).background(colors.outlineVariant))
        if (key != null) {
            val lower = tools.pins.indexOf(key) >= tools.boundary
            val group = tools.row(lower)
            val i = group.indexOf(key)
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                Text(key.titleText(), Modifier.widthIn(min = 82.dp, max = 110.dp), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    fontWeight = FontWeight.Medium, fontSize = 14.sp, color = colors.onSurface)
                @Composable fun move(mark: Mark, label: Int, enabled: Boolean = true, action: () -> Unit) {
                    val name = stringResource(label)
                    Box(Modifier.size(48.dp).semantics { contentDescription = name }
                        .clickable(enabled = enabled, role = Role.Button, onClick = action), contentAlignment = Alignment.Center) {
                        Glyph(mark, if (enabled) colors.onSurface else colors.onSurface.copy(.3f), Modifier.size(19.dp))
                    }
                }
                move(Mark.LEFT, R.string.tool_before, i > 0) { store(tools.place(key, lower, i - 1)) }
                move(Mark.RIGHT, R.string.tool_after, i < group.lastIndex) { store(tools.place(key, lower, i + 1)) }
                move(if (lower) Mark.RAISE else Mark.LOWER, if (lower) R.string.tool_to_one else R.string.tool_to_two) {
                    store(tools.place(key, !lower, tools.row(!lower).size))
                }
                Spacer(Modifier.width(12.dp))
                move(Mark.DELETE, R.string.tool_remove) { picked = null; store(tools.toggle(key)) }
            }
        } else Text(stringResource(when {
            count == 0 -> R.string.tool_hidden
            count > rows -> R.string.tool_tight
            count == 1 -> R.string.tool_joined
            else -> R.string.tool_order
        }), Modifier.padding(vertical = 13.dp), fontSize = 13.sp, color = colors.onSurfaceVariant)
    }
}
