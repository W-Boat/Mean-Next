package io.github.wboat.mean.next.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.wboat.mean.next.revision.Bounds
import io.github.wboat.mean.next.revision.Matches
import io.github.wboat.mean.next.revision.Search
import io.github.wboat.mean.next.revision.excerpt
import io.github.wboat.mean.next.store.Head
import io.github.wboat.mean.next.store.Shelf
import kotlinx.coroutines.*

internal enum class SearchArea(val label: String) { ALL("全库"), BOOK("本书"), CURRENT("当前稿") }

internal fun searchable(head: Head, shelf: Shelf, hidden: Set<String>, area: SearchArea, book: String, current: String?): Boolean {
    val place = shelf.place(head.id)
    if (head.id in hidden || place.trashed != 0L) return false
    return when (area) {
        SearchArea.ALL -> true
        SearchArea.BOOK -> book.isNotBlank() && place.book == book
        SearchArea.CURRENT -> head.id == current
    }
}

internal data class BodyHit(val head: Head, val count: Int, val start: Int, val end: Int,
                            val before: String, val match: String, val after: String)

/** One bounded preview per draft. Leave enough overlap for CRLF and carry a crossing hit
 * into the next window so repeated text keeps the same non-overlap rules as in-paper find. */
internal fun bodyHit(head: Head, text: String, query: String, ordinal: Int = 0, check: () -> Unit = {}): BodyHit? {
    if (query.isEmpty() || ordinal < 0) return null
    require(query.length <= 128)
    var pos = 0
    var count = 0
    var start = -1
    var end = -1
    while (pos < text.length) {
        check()
        val boundary = pos + minOf(32768, text.length - pos)
        val limit = boundary + minOf(query.length * 2, text.length - boundary)
        val hits = Matches.scan(text, Search(query, false, Bounds(pos, limit)), check)
        pos = boundary
        for (i in 0 until hits.size) {
            if (hits.start(i) >= boundary) break
            if (count == ordinal) { start = hits.start(i); end = hits.end(i) }
            count++
            if (hits.end(i) > boundary) pos = hits.end(i)
        }
    }
    if (start < 0) return null
    val a = (start - 24).coerceAtLeast(0)
    val b = end + minOf(52, text.length - end)
    fun piece(left: Int, right: Int) = text.excerpt(left, right, 128).replace('\n', ' ').replace('\r', ' ')
    return BodyHit(head, count, start, end, (if (a > 0) "…" else "") + piece(a, start),
        piece(start, end), piece(end, b) + if (b < text.length) "…" else "")
}

internal fun orderedHits(rows: List<BodyHit>, recent: Boolean): List<BodyHit> = rows.sortedWith(
    compareByDescending<BodyHit> { if (recent) 0 else it.count }.thenByDescending { it.head.updated }.thenBy { it.head.id })

private class SearchResults(runningAtStart: Boolean) {
    var rows by mutableStateOf<List<BodyHit>>(emptyList())
    var running by mutableStateOf(runningAtStart)
    var skipped by mutableIntStateOf(0)
    var error by mutableStateOf("")
}

@Composable internal fun SearchPage(s: Studio) {
    val heads = s.allHeads
    val current = s.book?.id
    val shelf = s.shelf
    val book = s.shelfBook.ifBlank { current?.let { shelf.place(it).book }.orEmpty() }
    val privacy = s.privateIds
    var area by remember { mutableStateOf(if (s.shelfBook.isNotBlank()) SearchArea.BOOK else SearchArea.ALL) }
    var query by remember { mutableStateOf("") }
    var includePrivate by remember { mutableStateOf(false) }
    var recent by remember { mutableStateOf(false) }
    var stopped by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    val term = query.trim()
    val focus = LocalFocusManager.current
    val results = remember(term, area, book, current, heads, shelf, privacy, includePrivate, stopped, retry) {
        SearchResults(term.isNotBlank() && !stopped)
    }
    val list = rememberLazyListState()
    val hasCurrent = remember(heads, current) { heads.any { it.id == current } }
    LaunchedEffect(results) {
        if (term.isEmpty() || stopped) return@LaunchedEffect
        list.requestScrollToItem(0)
        delay(240)
        try {
            val hidden = if (includePrivate) emptySet() else s.shelfRead { it.privatePapers() } + privacy
            val found = ArrayList<BodyHit>()
            var skipped = 0
            withContext(Dispatchers.Default) {
                for (head in heads) {
                    ensureActive()
                    if (!searchable(head, shelf, hidden, area, book, current)) continue
                    val text = try { s.shelfRead { it.load(head.id).text } }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { skipped++; continue }
                    val hit = bodyHit(head, text, term) { ensureActive() } ?: continue
                    found += hit
                    if (found.size == 1 || found.size % 64 == 0) {
                        val snapshot = found.toList()
                        withContext(Dispatchers.Main) { results.rows = snapshot }
                    }
                }
            }
            results.rows = found
            results.skipped = skipped
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { results.error = "无法核对文稿，请重新搜索。" }
        finally { results.running = false }
    }
    val rows = results.rows
    var ordered by remember(results) { mutableStateOf<List<BodyHit>>(emptyList()) }
    LaunchedEffect(rows, recent) { ordered = withContext(Dispatchers.Default) { orderedHits(rows, recent) } }
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Field(query, "搜索正文", Modifier.weight(1f).testTag("search-body")) {
                query = it.take(128).dropLastWhile { c -> c.isHighSurrogate() }; stopped = false
            }
            when {
                results.running -> IconAction(Mark.STOP, "取消搜索") { stopped = true; focus.clearFocus() }
                stopped || results.error.isNotEmpty() -> IconAction(Mark.RETRY, "重新搜索") {
                    stopped = false; retry++; focus.clearFocus()
                }
                query.isNotEmpty() -> IconAction(Mark.CLOSE, "清空搜索") { query = "" }
            }
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
            SearchArea.entries.forEach { option ->
                val available = when (option) {
                    SearchArea.ALL -> true
                    SearchArea.BOOK -> book.isNotBlank()
                    SearchArea.CURRENT -> hasCurrent
                }
                TextButton(onClick = { area = option; stopped = false }, enabled = available) {
                    Text(option.label, fontWeight = if (area == option) FontWeight.Bold else FontWeight.Normal,
                        color = when { !available -> colors.onSurface.copy(alpha = .38f); area == option -> colors.primary; else -> colors.onSurfaceVariant })
                }
            }
            IconAction(Mark.LOCK, "包括私密稿", true, includePrivate) { includePrivate = !includePrivate; stopped = false }
            TextButton(onClick = { recent = !recent }) { Text(if (recent) "最近修改" else "命中最多") }
        }
        LazyColumn(Modifier.weight(1f).testTag("search-results"), state = list) {
            item(key = "summary", contentType = "summary") {
                val state = when {
                    term.isBlank() -> "本机搜索"
                    stopped -> "已取消"
                    results.error.isNotEmpty() -> results.error
                    results.running -> "正在查找 · ${rows.size} 篇"
                    rows.isEmpty() -> "未找到匹配正文"
                    else -> "找到 ${rows.size} 篇"
                }
                Text(state + (if (includePrivate) " · 含私密稿" else " · 已排除私密稿") +
                    (if (results.skipped > 0) " · ${results.skipped} 篇未能读取" else ""),
                    Modifier.padding(vertical = 9.dp), fontSize = 13.sp, color = colors.onSurfaceVariant)
            }
            items(ordered, key = { it.head.id }, contentType = { "hit" }) { hit ->
                key(results) { SearchRow(s, hit, term) }
            }
        }
    }
}

@Composable private fun SearchRow(s: Studio, first: BodyHit, term: String) {
    val colors = MaterialTheme.colorScheme
    var requested by remember { mutableIntStateOf(0) }
    var hit by remember { mutableStateOf(first) }
    var loaded by remember { mutableIntStateOf(0) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(requested) {
        failed = false
        if (requested == 0) { hit = first; loaded = 0; return@LaunchedEffect }
        try {
            val text = s.shelfRead { it.load(first.head.id).text }
            hit = withContext(Dispatchers.Default) { requireNotNull(bodyHit(first.head, text, term, requested) { ensureActive() }) }
            loaded = requested
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { failed = true }
    }
    HorizontalDivider(color = colors.outlineVariant)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).testTag("search-hit-${first.head.id}").clickable(enabled = !failed && !s.blocked && loaded == requested, onClickLabel = "定位原文") {
            s.openAt(hit.head.id, hit.start, hit.end)
        }.padding(vertical = 14.dp)) {
            Text(hit.head.title.ifBlank { "无标题" }, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (failed) Text("此处未能读取", color = colors.error)
            else Text(buildAnnotatedString {
                append(hit.before)
                withStyle(SpanStyle(color = colors.primary, background = colors.primary.copy(alpha = .12f), fontWeight = FontWeight.Bold)) {
                    append(hit.match)
                }
                append(hit.after)
            }, color = colors.onSurfaceVariant, fontSize = 15.sp, lineHeight = 23.sp)
        }
        if (first.count > 1) TextButton(onClick = { requested = (requested + 1) % first.count }) {
            Text(if (loaded == requested || failed) "${requested + 1}/${first.count} ›" else "…")
        }
    }
}
