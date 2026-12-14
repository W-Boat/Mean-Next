package io.github.wboat.mean.next.tools

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items as rowItems
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.wboat.mean.next.editor.PaperEdit
import io.github.wboat.mean.next.text.Patch
import io.github.wboat.mean.next.ui.*

private enum class Shelf(val label: String) {
    EDIT("编辑"), SYMBOLS("符号"), MARKDOWN("排版"), TEMPLATES("模板"), PINS("固定"),
    FIND("查找"), DRAFT("编辑模板"),
}

@Composable internal fun WritingTools(
    s: Studio, view: () -> PaperEdit?, ime: Boolean, expanded: Boolean, toggle: () -> Unit,
    apply: (Patch) -> Unit, ask: (Boolean) -> Unit, visibility: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val m = s.book ?: return
    val host = ToolHost(s, m, view, apply)
    val tools = remember(s.prefs.toolbar) { Toolbox.decode(s.prefs.toolbar) }
    var shelf by remember(m) { mutableStateOf(Shelf.EDIT) }
    var original by remember(m) { mutableStateOf<ToolKey?>(null) }
    fun leaveForm() { shelf = if (shelf == Shelf.DRAFT) Shelf.TEMPLATES else Shelf.EDIT }
    BackHandler(expanded && (shelf == Shelf.FIND || shelf == Shelf.DRAFT)) { leaveForm() }
    LaunchedEffect(expanded) {
        if (!expanded && (shelf == Shelf.FIND || shelf == Shelf.DRAFT)) leaveForm()
    }
    fun save(next: Toolbox): Boolean {
        if (s.blocked || s.book !== m) return false
        val json = next.encode()
        if (json == null) { s.message = "快捷栏已满，请先移除一些固定项或缩短模板。"; return false }
        s.saveToolbar(json)
        return true
    }
    fun pin(key: ToolKey) { save(tools.toggle(key)) }
    fun use(key: ToolKey) {
        when (key.command) {
            Command.KEYBOARD -> visibility(!ime)
            Command.FIND -> if (host.ready() != null) {
                shelf = Shelf.FIND
                if (!expanded) toggle()
            }
            else -> host.run(key)
        }
    }
    fun enabled(key: ToolKey) = !s.blocked && when (key.command) {
        Command.UNDO -> s.canUndo
        Command.REDO -> s.canRedo
        Command.COLLAPSE, Command.COPY -> s.hasSelection
        else -> true
    }
    @Composable fun button(key: ToolKey, inRow: Boolean = false) {
        val symbol = key.id.startsWith("s:")
        val pinned = key in tools.pins
        val label = if (key.command == Command.KEYBOARD) { if (ime) "收键盘" else "开键盘" } else key.label
        val base = if (inRow) Modifier.widthIn(48.dp, 104.dp).testTag(if (symbol) "symbol-${key.label}" else "pin-${key.id}")
            else Modifier.fillMaxWidth()
        val modifierForKey = if (key.command == Command.DRAG) base.cursorDrag { host.step(it) } else base
        val colors = MaterialTheme.colorScheme
        val active = enabled(key)
        val shape = RoundedCornerShape(12.dp)
        Box(modifierForKey.heightIn(min = 48.dp).clip(shape)
            .then(if (inRow) Modifier else Modifier.background(colors.surfaceVariant))
            .semantics {
                if (symbol || key.command == Command.DRAG) contentDescription = key.title
                stateDescription = if (pinned) "已固定" else "未固定"
            }
            .combinedClickable(enabled = !s.blocked, role = Role.Button,
                onLongClickLabel = if (pinned) "取消固定" else "固定到首行", onLongClick = { pin(key) },
                onClick = { if (active) use(key) })
            .padding(horizontal = 4.dp, vertical = 4.dp), contentAlignment = Alignment.Center) {
            Text(label, maxLines = if (inRow) 1 else 2, overflow = TextOverflow.Ellipsis,
                fontSize = if (symbol && label != "空格" && label != "换行") 18.sp else 14.sp,
                color = when {
                    !active -> colors.onSurfaceVariant.copy(alpha = .55f)
                    symbol && label in s.suggestions -> colors.primary
                    key.command == Command.DELETE -> colors.error
                    else -> colors.onSurface
                })
        }
    }
    key(m) {
        Column(modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface)) {
            HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
            Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                val suggestions = s.suggestions
                val row = remember(tools, suggestions) { tools.strip(suggestions) }
                if (ime && s.prefs.strip && row.isNotEmpty()) {
                    val stripState = rememberLazyListState()
                    LaunchedEffect(suggestions) { if (suggestions.isNotEmpty()) stripState.scrollToItem(0) }
                    LazyRow(Modifier.weight(1f), state = stripState) {
                        rowItems(row, key = { it.id }) { button(it, inRow = true) }
                    }
                } else Status(s, Modifier.weight(1f))
                val q = s.question?.takeUnless { it.stale }
                if (s.hasSelection) Action("改写", enabled = !s.blocked) { if (host.ready() != null) ask(true) }
                else if (q != null) IconAction(Mark.CLOSE, "放弃这次提问", onClick = s::dismissQuestion)
                Action(when {
                    q?.running == true -> "正在回答"
                    q != null -> "继续查看"
                    else -> "@ 问伙伴"
                }, Modifier.widthIn(max = 112.dp).testTag("ask"), primary = true, enabled = !s.blocked) {
                    if (host.ready() != null) ask(false)
                }
                Action(if (expanded) "收起" else "更多", Modifier.testTag("more"), primary = expanded, onClick = toggle)
            }
            if (expanded) Box(Modifier.fillMaxWidth().heightIn(max = if (ime) 240.dp else 324.dp)
                .padding(horizontal = 10.dp).testTag("tool-panel")) {
                when (shelf) {
                    Shelf.FIND -> FindBar(host, ::leaveForm)
                    Shelf.DRAFT -> TemplateEditor(original, tools, ::leaveForm) { key ->
                        if (save(tools.update(original, key))) leaveForm()
                    }
                    else -> key(shelf) {
                        val unit = if (shelf == Shelf.SYMBOLS) 49.dp else 76.dp
                        val cell = unit * LocalDensity.current.fontScale.coerceAtLeast(1f)
                        LazyVerticalGrid(GridCells.Adaptive(cell), verticalArrangement = Arrangement.spacedBy(5.dp),
                            horizontalArrangement = Arrangement.spacedBy(5.dp), contentPadding = PaddingValues(bottom = 8.dp)) {
                            item(span = { GridItemSpan(maxLineSpan) }) {
                                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.SpaceBetween) {
                                    Shelf.entries.take(5).forEach { tab ->
                                        Action(tab.label, Modifier.semantics { selected = tab == shelf }, primary = tab == shelf) { shelf = tab }
                                    }
                                }
                            }
                            when (shelf) {
                                Shelf.TEMPLATES -> {
                                    item(span = { GridItemSpan(maxLineSpan) }) {
                                        Action("＋ 新建模板", Modifier.fillMaxWidth(), primary = true) {
                                            if (host.ready() != null) { original = null; shelf = Shelf.DRAFT }
                                        }
                                    }
                                    itemsIndexed(tools.templates, key = { _, item -> item.id }, span = { _, _ -> GridItemSpan(maxLineSpan) }) { index, item ->
                                        TemplateRow(item, tools, index, { use(item) }, { pin(item) }, {
                                            if (host.ready() != null) { original = item; shelf = Shelf.DRAFT }
                                        }, { save(tools.remove(item)) }, { save(tools.move(item, it, inTemplates = true)) })
                                    }
                                }
                                Shelf.PINS -> {
                                    item(span = { GridItemSpan(maxLineSpan) }) {
                                        Hint(if (s.prefs.strip) "长按工具可固定到首行，按下方顺序显示。" else "符号栏已关闭，可在设置中重新开启。")
                                    }
                                    itemsIndexed(tools.pins, key = { _, item -> item.id }, span = { _, _ -> GridItemSpan(maxLineSpan) }) { index, item ->
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(item.title, Modifier.weight(1f).padding(start = 8.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            Action("前移", enabled = index > 0) { save(tools.move(item, -1)) }
                                            Action("后移", enabled = index < tools.pins.lastIndex) { save(tools.move(item, 1)) }
                                            Action("移除") { pin(item) }
                                        }
                                    }
                                    item(span = { GridItemSpan(maxLineSpan) }) {
                                        Action("恢复默认固定项", Modifier.fillMaxWidth(), primary = true) { save(Toolbox(templates = tools.templates)) }
                                    }
                                }
                                else -> {
                                    val keys = when (shelf) {
                                        Shelf.SYMBOLS -> punctuation
                                        Shelf.MARKDOWN -> markdown
                                        else -> editing
                                    }
                                    items(keys, key = { it.id }, span = {
                                        GridItemSpan(if (it.command == Command.DRAG) (maxLineSpan - 1).coerceAtLeast(1) else 1)
                                    }) { button(it) }
                                    item(span = { GridItemSpan(maxLineSpan) }) { Hint("长按可固定到首行，或取消固定。") }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable private fun Modifier.cursorDrag(step: (Boolean) -> Unit): Modifier {
    val current by rememberUpdatedState(step)
    val interval = with(LocalDensity.current) { 12.dp.toPx() }
    val remainder = remember { mutableFloatStateOf(0f) }
    return draggable(rememberDraggableState { pixels ->
        remainder.floatValue += pixels
        val count = (remainder.floatValue / interval).toInt()
        remainder.floatValue -= count * interval
        repeat(kotlin.math.abs(count)) { current(count > 0) }
    }, Orientation.Horizontal, onDragStarted = { remainder.floatValue = 0f })
}

@Composable private fun Status(s: Studio, modifier: Modifier) {
    val status = when {
        s.privatePaper -> "本篇私密"
        else -> when (s.saving) {
            SaveState.BLANK -> "新文稿"
            SaveState.EDITED -> "编辑中"
            SaveState.WRITING -> "保存中"
            SaveState.SAVED -> "已存本机"
            SaveState.FAILED -> "未保存"
        }
    }
    Text(status, modifier.padding(start = 10.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
        fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable internal fun Action(label: String, modifier: Modifier = Modifier, primary: Boolean = false,
                                enabled: Boolean = true, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Box(modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).clip(RoundedCornerShape(12.dp))
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick).padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center) {
        Text(label, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            color = when { !enabled -> colors.onSurfaceVariant.copy(alpha = .55f); primary -> colors.primary; else -> colors.onSurface })
    }
}

@Composable internal fun Hint(text: String) {
    Text(text, Modifier.padding(horizontal = 8.dp, vertical = 5.dp), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable private fun FindBar(host: ToolHost, close: () -> Unit) {
    var query by remember { mutableStateOf(host.selectedQuery()) }
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
        Field(query, "在本篇中查找", Modifier.testTag("find-text")) { query = it }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
            Action("上一处", enabled = query.isNotEmpty()) { host.find(query, true) }
            Action("下一处", primary = true, enabled = query.isNotEmpty()) { host.find(query, false) }
            Action("结束查找", onClick = close)
        }
    }
}
