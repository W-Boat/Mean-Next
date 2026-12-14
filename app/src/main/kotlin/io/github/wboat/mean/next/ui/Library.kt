package io.github.wboat.mean.next.ui

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.wboat.mean.next.store.Draft
import io.github.wboat.mean.next.store.Head
import io.github.wboat.mean.next.store.Version
import io.github.wboat.mean.next.text.clippedInk
import java.text.Collator
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val clock = DateTimeFormatter.ofPattern("HH:mm")
private val stamp = DateTimeFormatter.ofPattern("yyyy年M月d日  HH:mm:ss")
private val date = DateTimeFormatter.ofPattern("yyyy/M/d")

private enum class DraftOrder(val label: String, val description: String) {
    RECENT("最近", "最近更新在前"), OLDEST("最早", "最早更新在前"), TITLE("标题", "按标题排列"),
}

internal enum class SelectionMode { OFF, PICK, TXT, MARKDOWN }

// Only IDs survive recreation. While SAF owns the screen their order and format are frozen.
internal data class DraftSelection(
    val mode: SelectionMode = SelectionMode.OFF,
    val ids: Set<String> = emptySet(),
) {
    val active get() = mode != SelectionMode.OFF
    val pending get() = mode == SelectionMode.TXT || mode == SelectionMode.MARKDOWN

    fun include(results: Collection<String>) = if (pending) this else DraftSelection(SelectionMode.PICK, ids + results)

    fun invert(results: Set<String>): DraftSelection {
        if (pending) return this
        return DraftSelection(SelectionMode.PICK, (ids - results) + (results - ids))
    }

    fun beginExport(format: SelectionMode, order: List<String>): DraftSelection? {
        if (mode != SelectionMode.PICK || ids.isEmpty()) return null
        if (format != SelectionMode.TXT && format != SelectionMode.MARKDOWN) return null
        val snapshot = order.filterTo(linkedSetOf()) { it in ids }
        return if (snapshot == ids) DraftSelection(format, snapshot) else null
    }

    fun exportIds(format: SelectionMode, available: Set<String>): List<String>? =
        if (pending && mode == format && ids.isNotEmpty() && available.containsAll(ids)) ids.toList() else null

    fun finishExport() = if (pending) copy(mode = SelectionMode.PICK) else this

    fun save(): List<String> = listOf(mode.name) + ids

    companion object {
        fun restore(saved: List<String>): DraftSelection {
            val mode = SelectionMode.entries.firstOrNull { it.name == saved.firstOrNull() } ?: return DraftSelection()
            val ids = saved.drop(1).toSet()
            if (mode == SelectionMode.OFF || ids.size != saved.size - 1 || ids.any { it.isBlank() } ||
                (mode != SelectionMode.PICK && ids.isEmpty())) return DraftSelection()
            return DraftSelection(mode, ids)
        }
    }
}

private fun selectionSaver(heads: List<Head>) = listSaver<DraftSelection, String>(
    // Avoid a TransactionTooLargeException for exceptionally large libraries (UUIDs, UTF-16).
    save = { if (it.ids.size <= 2048) it.save() else emptyList() },
    restore = { saved ->
        val restored = DraftSelection.restore(saved)
        restored.takeIf { heads.mapTo(hashSetOf()) { head -> head.id }.containsAll(it.ids) }
    },
)

@Composable internal fun Library(s: Studio, back: () -> Unit) {
    var query by remember { mutableStateOf("") }
    var order by rememberSaveable { mutableStateOf(DraftOrder.RECENT) }
    val recent = rememberLazyListState()
    val id = s.historyId
    val depth = when { id == null -> 0; s.preview == null -> 1; else -> 2 }
    Column(Modifier.fillMaxSize().pageMotion(depth, depth)) {
        if (id == null) {
            RecentDrafts(s, back, recent, order, { order = it }, query) {
                query = it.take(128).dropLastWhile { c -> c.isHighSurrogate() }
                recent.requestScrollToItem(0)
            }
        } else key(id) {
            val history = rememberLazyListState()
            var selected by rememberSaveable { mutableStateOf<String?>(null) }
            val preview = s.preview
            if (preview == null) {
                History(s, id, history, back) { key ->
                    if (!s.blocked) {
                        selected = key
                        s.viewVersion(key)
                    }
                }
            } else {
                VersionPreview(s, preview, s.versions.firstOrNull { it.key == selected }, back)
            }
        }
    }
}

@Composable private fun ColumnScope.RecentDrafts(
    s: Studio, back: () -> Unit, state: LazyListState, order: DraftOrder, sort: (DraftOrder) -> Unit,
    query: String, edit: (String) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    fun finishSearch() {
        focus.clearFocus()
        keyboard?.hide()
    }
    val heads = s.heads
    val saver = remember(heads) { selectionSaver(heads) }
    var selection by rememberSaveable(stateSaver = saver) { mutableStateOf(DraftSelection()) }
    val enabled = !s.blocked && !selection.pending
    val privateIds = s.privateIds
    val current = s.book?.id
    val damaged = s.damaged
    val zone = ZoneId.systemDefault()
    val today = LocalDate.now(zone)
    val term = query.trim()
    // Same-title numbers stay independent of filtering and modification order.
    val numbers = remember(heads) {
        buildMap<String, Int> {
            heads.groupBy { it.title }.values.filter { it.size > 1 }.forEach { peers ->
                peers.sortedBy { it.id }.forEachIndexed { index, head -> put(head.id, index + 1) }
            }
        }
    }
    val ordered = remember(heads, order) {
        when (order) {
            DraftOrder.RECENT -> heads // Notebook.index already orders by update time, then ID.
            DraftOrder.OLDEST -> heads.sortedBy { it.updated }
            DraftOrder.TITLE -> {
                val collator = Collator.getInstance(Locale.CHINA)
                heads.sortedWith(compareBy<Head, String>(collator) { it.title }.thenBy { it.id })
            }
        }
    }
    val matches = remember(ordered, term) {
        if (term.isEmpty()) ordered else ordered.filter { it.title.contains(term, true) || it.preview.contains(term, true) }
    }
    val matchIds = remember(matches) { matches.mapTo(linkedSetOf()) { it.id } }
    val groups = remember(matches, zone, order) {
        matches.groupBy { if (order == DraftOrder.TITLE) null else Instant.ofEpochMilli(it.updated).atZone(zone).toLocalDate() }
    }

    fun cancelSelection() {
        finishSearch()
        selection = DraftSelection()
    }
    BackHandler(enabled = selection.active && s.route == Route.LIBRARY && s.historyId == null) {
        if (!s.blocked) cancelSelection()
    }

    fun receive(format: SelectionMode, uri: Uri?) {
        val request = selection
        if (!request.pending || request.mode != format) {
            if (uri != null) s.message = "导出选择已失效，请重新选择。"
            return
        }
        selection = request.finishExport()
        if (uri == null) return
        val ids = request.exportIds(format, s.heads.mapTo(hashSetOf()) { it.id })
        if (ids == null || s.route != Route.LIBRARY || s.historyId != null || s.blocked) {
            s.message = "文稿列表已变化，请重新选择后导出。"
            return
        }
        s.exportBatch(ids, uri, format == SelectionMode.MARKDOWN)
    }
    val txt = rememberLauncherForActivityResult(remember { CreateDocument("text/plain") }) { receive(SelectionMode.TXT, it) }
    val markdown = rememberLauncherForActivityResult(remember { CreateDocument("text/markdown") }) { receive(SelectionMode.MARKDOWN, it) }

    Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        if (selection.active) {
            IconAction(Mark.CLOSE, "取消多选", !s.blocked, ::cancelSelection)
            Text("已选 ${selection.ids.size} 篇", Modifier.weight(1f).semantics { heading() }, fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold)
            val actionable = enabled && matchIds.isNotEmpty()
            TextButton(enabled = actionable, onClick = {
                finishSearch()
                selection = selection.include(matchIds)
            }) { Text(if (term.isEmpty()) "全选" else "全选结果") }
            TextButton(enabled = actionable, onClick = {
                finishSearch()
                selection = selection.invert(matchIds)
            }, modifier = Modifier.semantics { contentDescription = "反选当前结果" }) { Text("反选") }
        } else {
            IconAction(Mark.BACK, "返回正文", enabled, back)
            Text("文稿", Modifier.weight(1f).semantics { heading() }, fontSize = 21.sp, fontWeight = FontWeight.SemiBold)
            if (heads.isNotEmpty()) TextButton(enabled = enabled, onClick = {
                finishSearch()
                selection = DraftSelection(SelectionMode.PICK)
            }) { Text("多选", fontSize = 16.sp) }
            IconAction(Mark.GEAR, "设置", enabled) {
                finishSearch()
                s.settings(false)
            }
            IconAction(Mark.ADD, "新建文稿", enabled) {
                finishSearch()
                s.open(null)
            }
        }
    }
    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Field(query, "搜索标题或摘要", Modifier.weight(1f), onEdit = edit)
        if (query.isNotEmpty()) IconAction(Mark.CLOSE, "清空搜索") { edit("") }
        if (heads.size > 1) Box {
            var sorting by remember { mutableStateOf(false) }
            TextButton(enabled = enabled, modifier = Modifier.semantics { contentDescription = "排序，${order.description}" },
                onClick = { finishSearch(); sorting = true }) {
                Text(order.label)
                Glyph(Mark.ARROW, LocalContentColor.current, Modifier.size(16.dp).rotate(90f))
            }
            DropdownMenu(expanded = sorting, onDismissRequest = { sorting = false }) {
                DraftOrder.entries.forEach { choice ->
                    DropdownMenuItem(text = { Text(choice.description) }, modifier = Modifier.semantics { selected = order == choice },
                        leadingIcon = { RadioButton(selected = order == choice, onClick = null) }, onClick = {
                            sorting = false
                            sort(choice)
                            state.requestScrollToItem(0)
                        })
                }
            }
        }
    }
    LazyColumn(Modifier.fillMaxWidth().weight(1f), state = state, contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp)) {
        if (damaged > 0) item(key = "damage", contentType = "message") {
            Text("有 $damaged 篇文稿暂时不可读，原文件已保留。", color = colors.error,
                fontSize = 14.sp, modifier = Modifier.padding(vertical = 8.dp))
        }
        if (matches.isEmpty()) item(key = "empty", contentType = "message") {
            Text(when {
                term.isNotEmpty() -> "没有找到匹配的文稿，换个词试试。"
                damaged > 0 -> "暂时没有可读的文稿。"
                else -> "从第一句话开始。写过的文稿会自动出现在这里。"
            }, Modifier.padding(vertical = 20.dp), color = colors.onSurfaceVariant)
        }
        groups.forEach { (day, drafts) ->
            item(key = day?.toEpochDay() ?: "titles", contentType = "day") {
                val label = when (day) {
                    null -> "按标题排列"
                    today -> "今天"
                    today.minusDays(1) -> "昨天"
                    else -> (if (day.year == today.year) "" else "${day.year}年") + "${day.monthValue}月${day.dayOfMonth}日"
                }
                Row(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 3.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(label, Modifier.weight(1f).semantics { heading() }, fontSize = 14.sp,
                        fontWeight = FontWeight.Medium, color = colors.onSurfaceVariant)
                    if (day == groups.keys.first()) Text(if (term.isEmpty()) "共 ${matches.size} 篇" else "找到 ${matches.size} 篇",
                        fontSize = 13.sp, color = colors.onSurfaceVariant)
                }
            }
            items(drafts, key = { it.id }, contentType = { "draft" }) { head ->
                val instant = Instant.ofEpochMilli(head.updated).atZone(zone)
                DraftRow(head, clock.format(instant), if (day == null) date.format(instant) else null, numbers[head.id],
                    head.id == current, head.id in privateIds, enabled, term, selection.active, head.id in selection.ids,
                    onToggle = {
                        finishSearch()
                        selection = selection.invert(setOf(head.id))
                    }, onOpen = {
                        finishSearch()
                        s.open(head.id)
                    }, onHistory = {
                        finishSearch()
                        s.history(head.id)
                    })
            }
        }
    }
    if (selection.ids.isNotEmpty()) {
        val outside = remember(selection.ids, matchIds) { selection.ids.count { it !in matchIds } }
        val alreadyPrivate = remember(selection.ids, privateIds) { selection.ids.count { it in privateIds } }
        BatchActions(selection.ids.size, outside, alreadyPrivate, enabled, ::finishSearch, onPrivate = {
            if (!s.blocked && !selection.pending) s.batchPrivate(selection.ids.toList())
        }, onExport = { format ->
            val request = selection.beginExport(format, ordered.map { it.id })
            if (request == null) {
                s.message = "文稿列表已变化，请重新选择后导出。"
            } else if (!s.blocked) {
                val before = selection
                selection = request
                try {
                    if (format == SelectionMode.MARKDOWN) markdown.launch("文稿合集.md") else txt.launch("文稿合集.txt")
                } catch (_: RuntimeException) {
                    selection = before
                    s.message = "无法打开文件选择器，请稍后重试。"
                }
            }
        })
    }
}

private enum class BatchAction { EXPORT, PRIVATE }

@Composable private fun BatchActions(
    count: Int, outside: Int, alreadyPrivate: Int, enabled: Boolean, finishSearch: () -> Unit,
    onPrivate: () -> Unit, onExport: (SelectionMode) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    var dialog by remember { mutableStateOf<BatchAction?>(null) }
    val hidden = if (outside > 0) "其中 $outside 篇不在当前搜索结果中。" else ""
    HorizontalDivider(color = colors.outlineVariant)
    if (hidden.isNotEmpty()) Text(hidden, Modifier.padding(start = 20.dp, top = 6.dp), fontSize = 13.sp,
        lineHeight = 18.sp, color = colors.onSurfaceVariant)
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        TextButton(modifier = Modifier.weight(1f), enabled = enabled && alreadyPrivate < count, onClick = {
            finishSearch()
            dialog = BatchAction.PRIVATE
        }) { Text(if (alreadyPrivate == count) "均为私密" else "设为私密") }
        Button(modifier = Modifier.weight(1f), enabled = enabled, onClick = {
            finishSearch()
            dialog = BatchAction.EXPORT
        }) { Text(if (count == 1) "导出" else "合并导出") }
    }
    when (dialog) {
        BatchAction.PRIVATE -> AlertDialog(onDismissRequest = { dialog = null },
            title = { Text("将所选 $count 篇设为私密？") },
            text = { Text("${hidden}私密文稿会关闭主动建议。已设为私密的文稿保持原状。") },
            confirmButton = { TextButton(enabled = enabled, onClick = { dialog = null; onPrivate() }) { Text("设为私密") } },
            dismissButton = { TextButton(onClick = { dialog = null }) { Text("取消") } })
        BatchAction.EXPORT -> AlertDialog(onDismissRequest = { dialog = null },
            title = { Text("导出所选 $count 篇") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    val privacy = if (alreadyPrivate > 0) "含 $alreadyPrivate 篇私密文稿。" else ""
                    Text("$hidden${privacy}按当前排序保存为一个未加密文件。")
                    LineRow("纯文本 (.txt)") { dialog = null; onExport(SelectionMode.TXT) }
                    LineRow("Markdown (.md)") { dialog = null; onExport(SelectionMode.MARKDOWN) }
                }
            }, confirmButton = { TextButton(onClick = { dialog = null }) { Text("取消") } })
        null -> Unit
    }
}

@Composable private fun DraftRow(
    head: Head, time: String, day: String?, number: Int?, current: Boolean, privateDraft: Boolean,
    enabled: Boolean, term: String, selecting: Boolean, checked: Boolean,
    onToggle: () -> Unit, onOpen: () -> Unit, onHistory: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val suffix = number?.let { "同名 $it" }
    val detail = listOfNotNull(day, suffix, "当前".takeIf { current }, "私密".takeIf { privateDraft }).joinToString("　")
    val action = if (selecting) Modifier.toggleable(checked, enabled, Role.Checkbox) { onToggle() }
        else Modifier.combinedClickable(enabled = enabled, role = Role.Button, onClickLabel = "打开文稿",
            onLongClickLabel = "多选文稿", onLongClick = onToggle, onClick = onOpen)
    Row(Modifier.fillMaxWidth().then(action)) {
        Column(Modifier.weight(1f).padding(end = 8.dp, top = 10.dp, bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(excerpt(head.title, term, colors.primary), fontWeight = FontWeight.SemiBold, fontSize = 17.sp,
                lineHeight = 24.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (head.preview.isNotBlank()) Text(excerpt(head.preview, term, colors.primary), color = colors.onSurfaceVariant,
                fontSize = 14.sp, lineHeight = 21.sp, maxLines = if (number != null || term.isNotEmpty()) 2 else 1,
                overflow = TextOverflow.Ellipsis)
            if (detail.isNotEmpty()) Text(detail, color = if (current) colors.primary else colors.onSurfaceVariant,
                fontSize = 13.sp, lineHeight = 19.sp)
        }
        Column(Modifier.widthIn(min = 58.dp).padding(top = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(time, color = colors.onSurfaceVariant, fontSize = 13.sp, lineHeight = 19.sp)
            if (selecting) {
                Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                    Checkbox(checked, onCheckedChange = null, enabled = enabled)
                }
            } else {
                TextButton(onClick = onHistory, enabled = enabled, modifier = Modifier.semantics {
                    contentDescription = "查看《${head.title}》${suffix.orEmpty()}的历史版本"
                }, contentPadding = PaddingValues(0.dp), colors = ButtonDefaults.textButtonColors(contentColor = colors.onSurfaceVariant)) {
                    Text("历史", fontSize = 14.sp)
                }
            }
        }
    }
    HorizontalDivider(color = colors.outlineVariant)
}

// Bring a match near the end of a long summary into the visible lines.
private fun excerpt(value: String, term: String, highlight: Color) = buildAnnotatedString {
    val match = if (term.isEmpty()) -1 else value.indexOf(term, ignoreCase = true)
    if (match < 0) append(value) else {
        if (match > 5) append('…') else append(value, 0, match)
        val start = length
        append(value, match, value.length)
        addStyle(SpanStyle(color = highlight, fontWeight = FontWeight.SemiBold), start, start + term.length)
    }
}

@Composable private fun History(
    s: Studio, id: String, state: LazyListState, back: () -> Unit, view: (String) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val enabled = !s.blocked
    val zone = ZoneId.systemDefault()
    val name = remember(s.heads, id) { s.heads.firstOrNull { it.id == id }?.title }
    val versions = remember(s.versions) { s.versions.sortedByDescending { it.time } }
    PageBar("历史版本", back, "保存此刻", enabled, s::checkpoint)
    LazyColumn(Modifier.fillMaxSize(), state = state, contentPadding = PaddingValues(horizontal = 22.dp, vertical = 8.dp)) {
        if (name != null) item(key = "name", contentType = "title") {
            Text(name, Modifier.padding(bottom = 12.dp), fontSize = 18.sp, fontWeight = FontWeight.Medium,
                lineHeight = 26.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (versions.isEmpty()) item(key = "empty", contentType = "message") {
            Text(if (enabled) "这篇文稿还没有历史版本。" else "正在读取历史版本…", color = colors.onSurfaceVariant)
        }
        items(versions, key = { "version:${it.key}" }, contentType = { "version" }) { version ->
            Row(Modifier.fillMaxWidth().clickable(enabled, role = Role.Button, onClickLabel = "预览这个版本") {
                view(version.key)
            }.padding(vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(end = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stamp.format(Instant.ofEpochMilli(version.time).atZone(zone)), fontSize = 15.sp,
                        fontWeight = FontWeight.Medium, lineHeight = 22.sp)
                    if (version.reason.isNotBlank()) Text(version.reason, color = colors.onSurfaceVariant, fontSize = 14.sp)
                    Text(listOf(version.title, version.preview).filter { it.isNotBlank() }.joinToString("　"),
                        maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 15.sp, lineHeight = 23.sp)
                }
                Glyph(Mark.ARROW, colors.onSurfaceVariant, Modifier.size(17.dp))
            }
            HorizontalDivider(color = colors.outlineVariant)
        }
    }
}

@Composable private fun VersionPreview(s: Studio, draft: Draft, version: Version?, back: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val prefs = s.prefs
    var confirm by remember(draft) { mutableStateOf(false) }
    val time = stamp.format(Instant.ofEpochMilli(version?.time ?: draft.updated).atZone(ZoneId.systemDefault()))
    val sections = remember(draft.text) { previewSections(draft.text) }
    PageBar("只读预览", back, "恢复", !s.blocked) { confirm = true }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 22.dp, vertical = 12.dp)) {
        item(key = "info", contentType = "info") {
            Text(time, color = colors.onSurfaceVariant, fontSize = 14.sp)
            if (draft.ink.isNotEmpty()) Text("下划线标出 AI 写入的文字。", Modifier.padding(top = 4.dp),
                color = colors.primary, fontSize = 14.sp, lineHeight = 21.sp)
            Text("恢复会新建私密副本，原稿保持不变。", Modifier.padding(top = 4.dp),
                color = colors.onSurfaceVariant, fontSize = 14.sp, lineHeight = 21.sp)
            HorizontalDivider(Modifier.padding(vertical = 18.dp), color = colors.outlineVariant)
        }
        if (sections.isEmpty()) item(key = "empty", contentType = "message") {
            Text("这个版本没有正文。", color = colors.onSurfaceVariant)
        }
        items(sections, key = { it.first }, contentType = { "text" }) { range ->
            val content = remember(draft, range, colors.primary) { previewText(draft, range, colors.primary) }
            Text(content, fontSize = prefs.size.sp, lineHeight = (prefs.spacing * prefs.size).sp,
                fontFamily = if (prefs.serif) FontFamily.Serif else FontFamily.SansSerif)
        }
    }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false },
        title = { Text("恢复为新稿？") },
        text = { Text("将用 $time 的版本新建私密副本，原稿不会被覆盖。") },
        confirmButton = {
            TextButton(enabled = !s.blocked, onClick = {
                confirm = false
                if (s.preview === draft) s.recover()
            }) { Text("恢复为新稿") }
        },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("取消") } })
}

internal fun previewText(draft: Draft, range: IntRange, inkColor: Color) = buildAnnotatedString {
    append(draft.text, range.first, range.last + 1)
    val style = SpanStyle(color = inkColor, textDecoration = TextDecoration.Underline)
    draft.ink.clippedInk(range.first, range.last + 1).forEach { addStyle(style, it.start, it.end) }
}

// Bound text layout even for a book pasted as one paragraph. Prefer existing line breaks.
private fun previewSections(text: String): List<IntRange> = buildList {
    var start = 0
    while (start < text.length) {
        var end = start
        var lines = 0
        while (end < text.length && end - start < 1536) {
            if (text[end] == '\n' && (++lines == 64 || end - start >= 1024)) break
            end++
        }
        if (end < text.length && text[end].isLowSurrogate()) end--
        val lineBreak = end < text.length && text[end] == '\n'
        val stripCR = lineBreak && text[end - 1] == '\r'
        add(start until (if (stripCR) end - 1 else end))
        start = if (lineBreak) end + 1 else end
    }
}
