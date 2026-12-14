package io.github.wboat.mean.next.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.wboat.mean.next.store.Draft
import io.github.wboat.mean.next.store.Head
import io.github.wboat.mean.next.store.Version
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val clock = DateTimeFormatter.ofPattern("HH:mm")
private val stamp = DateTimeFormatter.ofPattern("yyyy年M月d日  HH:mm:ss")

@Composable internal fun Library(s: Studio, back: () -> Unit) {
    var query by remember { mutableStateOf("") }
    val recent = rememberLazyListState()
    val id = s.historyId
    Column(Modifier.fillMaxSize()) {
        if (id == null) {
            RecentDrafts(s, back, recent, query) {
                query = it.take(128)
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

@Composable private fun RecentDrafts(
    s: Studio, back: () -> Unit, state: LazyListState, query: String, edit: (String) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    fun finishSearch() {
        focus.clearFocus()
        keyboard?.hide()
    }
    val enabled = !s.blocked
    val heads = s.heads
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
    val matches = remember(heads, term) {
        if (term.isEmpty()) heads else heads.filter { it.title.contains(term, true) || it.preview.contains(term, true) }
    }
    val groups = remember(matches, zone) {
        matches.groupBy { Instant.ofEpochMilli(it.updated).atZone(zone).toLocalDate() }
    }

    Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        IconAction(Mark.BACK, "返回正文", enabled, back)
        Text("文稿", Modifier.weight(1f).semantics { heading() }, fontSize = 21.sp, fontWeight = FontWeight.SemiBold)
        IconAction(Mark.GEAR, "设置", enabled) {
            finishSearch()
            s.settings(false)
        }
        TextButton(enabled = enabled, onClick = {
            finishSearch()
            s.open(null)
        }) {
            Glyph(Mark.ADD, LocalContentColor.current, Modifier.size(18.dp))
            Spacer(Modifier.width(4.dp))
            Text("新建", fontSize = 16.sp)
        }
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Field(query, "搜索标题或摘要", Modifier.weight(1f), onEdit = edit)
        if (query.isNotEmpty()) IconAction(Mark.CLOSE, "清空搜索") { edit("") }
    }
    LazyColumn(Modifier.fillMaxSize(), state = state, contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp)) {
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
            item(key = day.toEpochDay(), contentType = "day") {
                val label = when (day) {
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
                DraftRow(head, clock.format(Instant.ofEpochMilli(head.updated).atZone(zone)), numbers[head.id],
                    head.id == current, enabled, term, onOpen = {
                        finishSearch()
                        s.open(head.id)
                    }, onHistory = {
                        finishSearch()
                        s.history(head.id)
                    })
            }
        }
    }
}

@Composable private fun DraftRow(
    head: Head, time: String, number: Int?, current: Boolean, enabled: Boolean, term: String,
    onOpen: () -> Unit, onHistory: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val suffix = if (number == null) "" else " · 同名 $number"
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).clickable(enabled, role = Role.Button, onClickLabel = "打开文稿", onClick = onOpen)
            .padding(end = 8.dp, top = 11.dp, bottom = 11.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(excerpt(head.title, term, colors.primary), fontWeight = FontWeight.Medium, fontSize = 17.sp,
                lineHeight = 24.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (head.preview.isNotBlank()) Text(excerpt(head.preview, term, colors.primary), color = colors.onSurfaceVariant,
                fontSize = 14.sp, lineHeight = 21.sp, maxLines = if (number != null || term.isNotEmpty()) 2 else 1,
                overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (current) Text("当前", Modifier.padding(end = 9.dp), fontWeight = FontWeight.Medium,
                    color = colors.primary, fontSize = 13.sp, lineHeight = 19.sp)
                Text(time + suffix, color = colors.onSurfaceVariant, fontSize = 13.sp, lineHeight = 19.sp)
            }
        }
        TextButton(onClick = onHistory, enabled = enabled, modifier = Modifier.semantics {
            contentDescription = "查看《${head.title}》$suffix 的历史版本"
        }, colors = ButtonDefaults.textButtonColors(contentColor = colors.onSurfaceVariant)) {
            Text("历史", fontSize = 14.sp)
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
            Text("恢复会新建一篇文稿，原稿保持不变。", Modifier.padding(top = 4.dp),
                color = colors.onSurfaceVariant, fontSize = 14.sp, lineHeight = 21.sp)
            HorizontalDivider(Modifier.padding(vertical = 18.dp), color = colors.outlineVariant)
        }
        if (sections.isEmpty()) item(key = "empty", contentType = "message") {
            Text("这个版本没有正文。", color = colors.onSurfaceVariant)
        }
        items(sections, key = { it.first }, contentType = { "text" }) { range ->
            val content = remember(draft.text, range) { draft.text.substring(range) }
            Text(content, fontSize = prefs.size.sp, lineHeight = (prefs.spacing * prefs.size).sp,
                fontFamily = if (prefs.serif) FontFamily.Serif else FontFamily.SansSerif)
        }
    }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false },
        title = { Text("恢复为新稿？") },
        text = { Text("将用 $time 的版本新建一篇文稿，原稿不会被覆盖。") },
        confirmButton = {
            TextButton(enabled = !s.blocked, onClick = {
                confirm = false
                if (s.preview === draft) s.recover()
            }) { Text("恢复为新稿") }
        },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("取消") } })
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
