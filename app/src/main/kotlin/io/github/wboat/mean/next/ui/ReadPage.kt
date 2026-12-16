package io.github.wboat.mean.next.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.Lifecycle
import io.github.wboat.mean.next.markup.ReadingBlock
import io.github.wboat.mean.next.markup.ReadingKind
import io.github.wboat.mean.next.markup.indexAt
import io.github.wboat.mean.next.markup.readingIndex
import io.github.wboat.mean.next.markup.readingText
import io.github.wboat.mean.next.store.Draft
import io.github.wboat.mean.next.store.Head
import io.github.wboat.mean.next.store.Shelf
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest
import kotlin.math.roundToInt

internal data class ReadAnchor(val chapter: Int, val offset: Int)

internal fun readingStart(shelf: Shelf, book: String, chapters: List<Head>, current: String?): ReadAnchor {
    val last = shelf.books.firstOrNull { it.id == book }?.lastRead
    val index = chapters.indexOfFirst { it.id == last }.takeIf { it >= 0 }
        ?: chapters.indexOfFirst { it.id == current }.coerceAtLeast(0)
    return ReadAnchor(index, chapters.getOrNull(index)?.let { shelf.place(it.id).progress } ?: 0)
}

private class Chapter(val source: String, val blocks: List<ReadingBlock>)

private suspend fun Studio.readChapter(id: String, markdown: Boolean): Chapter? = try {
    val draft: Draft = shelfRead { it.load(id) }
    withContext(Dispatchers.Default) {
        val format = if (draft.format < 0) markdown else draft.format == 1
        Chapter(draft.text, readingIndex(draft.text, format) { ensureActive() })
    }
} catch (e: CancellationException) { throw e }
catch (_: Exception) { null }

@Composable internal fun ReadPage(s: Studio) {
    val shelf = s.shelf
    val current = s.book?.id
    val book = s.shelfBook.ifBlank { current?.let { shelf.place(it).book }.orEmpty() }
    val heads = s.allHeads
    // The page owns a stable chapter order. Progress writes never rebuild this list.
    key(book, current) {
        var chapters by remember { mutableStateOf<List<Head>?>(null) }
        var start by remember { mutableStateOf(ReadAnchor(0, 0)) }
        LaunchedEffect(Unit) {
            val list = withContext(Dispatchers.Default) {
                if (book.isBlank()) heads.filter { it.id == current && shelf.place(it.id).trashed == 0L }
                else shelf.chapters(book, heads).filterNot { shelf.place(it.id).archived }
            }
            start = readingStart(shelf, book, list, current)
            chapters = list
        }
        val list = chapters
        when {
            list == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            list.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("还没有可以阅读的章节") }
            else -> NextTheme(dark = shelf.readTheme == 2, warm = shelf.readTheme == 1) {
                Surface(Modifier.fillMaxSize()) {
                    var navigation by remember { mutableIntStateOf(0) }
                    key(navigation) {
                        ReaderWindow(s, list, start) { target -> start = target; navigation++ }
                    }
                }
            }
        }
    }
}

/** Each row key holds its chapter number and the UTF-16 source start. Keeping keys stable
 * lets LazyColumn preserve the visible line as a preceding chapter loads or is evicted. */
private fun rowKey(index: Int, offset: Int) = (index.toLong() shl 32) or (offset.toLong() and 0xffffffffL)
private fun Long.chapter() = (this ushr 32).toInt()

@Composable private fun ReaderWindow(s: Studio, chapters: List<Head>, start: ReadAnchor, jump: (ReadAnchor) -> Unit) {
    val markdown = s.prefs.markdown
    val pages = remember { mutableStateMapOf<Int, Chapter?>() }
    val first = start.chapter
    LaunchedEffect(Unit) { pages[first] = s.readChapter(chapters[first].id, markdown) }
    var ready by remember { mutableStateOf(false) }
    if (!ready && pages.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        return
    }
    SideEffect { ready = true }
    val initialIndex = remember {
        val initial = pages[first]
        val offset = start.offset.coerceIn(0, initial?.source?.length ?: 0)
        val at = if (offset == 0 || initial == null || initial.blocks.isEmpty()) 0 else initial.blocks.indexAt(offset) + 1
        first * 2 + at
    }
    val state = remember { LazyListState(initialIndex) }
    val restore = remember { CompletableDeferred<Int>() }
    LaunchedEffect(state) {
        if (start.offset > 0) {
            val shift = restore.await()
            if (shift > 0 && !state.isScrollInProgress && state.firstVisibleItemIndex == initialIndex)
                state.requestScrollToItem(initialIndex, shift)
        }
    }
    val layouts = remember { mutableMapOf<Long, () -> Int>() }
    // Child layout effects can be disposed before the reader when leaving the page.
    // Keep the last visible source offset, never the layout or the chapter text.
    val detached = remember { longArrayOf(Long.MIN_VALUE, 0L) }
    fun anchor(): ReadAnchor {
        val key = state.layoutInfo.visibleItemsInfo.firstOrNull()?.key as? Long ?: return start
        val chapter = key.chapter()
        val offset = if (key.toInt() == -3) pages[chapter]?.source?.length else layouts[key]?.invoke()
            ?: detached[1].toInt().takeIf { detached[0] == key }
        return ReadAnchor(chapter, offset ?: key.toInt().coerceAtLeast(0))
    }
    val active by remember { derivedStateOf { (state.layoutInfo.visibleItemsInfo.firstOrNull()?.key as? Long)?.chapter() ?: first } }
    val head = chapters[active]
    fun save() {
        val at = anchor()
        if (pages[at.chapter] != null) s.rememberReading(chapters[at.chapter].id, at.offset)
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { save() }
    DisposableEffect(Unit) { onDispose { save() } }
    LaunchedEffect(state) {
        snapshotFlow { state.isScrollInProgress to state.firstVisibleItemIndex }.collectLatest { (moving, _) ->
            if (!moving) { delay(450); save() }
        }
    }
    LaunchedEffect(state) {
        snapshotFlow { state.layoutInfo.visibleItemsInfo.map { (it.key as Long).chapter() }.distinct() }.collect { visible ->
            if (visible.isNotEmpty()) {
                val keep = (visible.first() - 1)..(visible.last() + 1)
                pages.keys.toList().forEach { if (it !in keep) pages.remove(it) }
            }
        }
    }
    val size = s.shelf.readSize
    val colors = MaterialTheme.colorScheme
    var settings by remember { mutableStateOf(false) }
    var bookmarks by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("read-book"), state = state,
            contentPadding = PaddingValues(horizontal = 22.dp, vertical = 8.dp)) {
            chapters.forEachIndexed { index, chapter ->
                item(key = rowKey(index, -1), contentType = "chapter") {
                    Text(chapter.title.ifBlank { "无标题" }, Modifier.fillMaxWidth().clickable { save(); s.openAt(chapter.id, 0) }
                        .padding(top = 24.dp, bottom = 16.dp), fontSize = (size + 5).sp,
                        lineHeight = (size * 1.8f).sp, fontWeight = FontWeight.SemiBold)
                }
                val page = pages[index]
                when {
                    index !in pages -> item(key = rowKey(index, -2), contentType = "loading") {
                        LaunchedEffect(index) { pages[index] = s.readChapter(chapter.id, markdown) }
                        Box(Modifier.fillMaxWidth().height(240.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(Modifier.size(22.dp))
                        }
                    }
                    page == null -> item(key = rowKey(index, -2), contentType = "error") {
                        TextButton(onClick = { pages.remove(index) }) { Text("本章读取失败，点此重试") }
                    }
                    else -> items(page.blocks, key = { rowKey(index, it.start) }, contentType = { it.kind }) { block ->
                        val row = remember(page, block) {
                            readingText(page.source.substring(block.start, block.end), block.start, block.kind, emptyList())
                        }
                        val key = rowKey(index, block.start)
                        var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
                        DisposableEffect(key, row) {
                            layouts[key] = {
                                val result = layout
                                if (result == null) block.start else {
                                    val line = result.getLineForVerticalPosition(state.firstVisibleItemScrollOffset.toFloat())
                                    row.sourceAt(result.getLineStart(line))
                                }
                            }
                            onDispose {
                                if (state.layoutInfo.visibleItemsInfo.firstOrNull()?.key == key) {
                                    detached[0] = key
                                    detached[1] = (layouts[key]?.invoke() ?: block.start).toLong()
                                }
                                layouts.remove(key)
                            }
                        }
                        Text(row.text, Modifier.fillMaxWidth().testTag("read-${chapter.id}-${block.start}")
                            .semantics { onClick("从此段编辑") { save(); s.openAt(chapter.id, block.start); true } }
                            .pointerInput(row) {
                                detectTapGestures { point ->
                                    val at = row.sourceAt(layout?.getOffsetForPosition(point) ?: 0)
                                    save(); s.openAt(chapter.id, at)
                                }
                            }, fontFamily = if (block.kind == ReadingKind.CODE) FontFamily.Monospace else FontFamily.Serif,
                            fontSize = size.sp, lineHeight = (size * 1.72f).sp, onTextLayout = { result ->
                                layout = result
                                if (!restore.isCompleted && index == first && start.offset > 0 &&
                                    page.blocks[page.blocks.indexAt(start.offset)] == block) {
                                    val line = result.getLineForOffset(row.displayAt(start.offset))
                                    restore.complete(result.getLineTop(line).roundToInt())
                                }
                            })
                    }
                }
            }
            item(key = rowKey(chapters.lastIndex, -3), contentType = "end") {
                Text("已读至末尾", Modifier.fillParentMaxHeight(.9f).padding(vertical = 28.dp), color = colors.onSurfaceVariant, fontSize = 13.sp)
            }
        }
        HorizontalDivider(color = colors.outlineVariant)
        Row(Modifier.fillMaxWidth().testTag("read-controls"), verticalAlignment = Alignment.CenterVertically) {
            IconAction(Mark.LEFT, "上一章", active > 0) { jump(ReadAnchor(active - 1, 0)) }
            Text("${active + 1}/${chapters.size}  ${head.title}", Modifier.weight(1f), maxLines = 1,
                overflow = TextOverflow.Ellipsis, fontSize = 13.sp, color = colors.onSurfaceVariant)
            IconAction(Mark.RIGHT, "下一章", active < chapters.lastIndex) { jump(ReadAnchor(active + 1, 0)) }
            val marked = s.shelf.place(head.id).bookmark >= 0
            IconAction(Mark.PIN, if (marked) "管理书签" else "添加书签", !s.blocked && pages[active] != null, marked) {
                if (marked) bookmarks = true else setBookmark(s, head.id, anchor().offset)
            }
            IconAction(Mark.OUTLINE, "全部书签") { bookmarks = true }
            IconAction(Mark.FORMAT, "阅读设置") { settings = true }
        }
    }
    if (settings) ReadingOptions(s) { settings = false }
    if (bookmarks) {
        AlertDialog(onDismissRequest = { bookmarks = false }, title = { Text("书签") }, text = {
            LazyColumn {
                item {
                    TextButton(onClick = { setBookmark(s, head.id, anchor().offset); bookmarks = false },
                        enabled = !s.blocked && pages[active] != null) { Text("将本章书签移到这里") }
                }
                chapters.forEachIndexed { i, chapter ->
                    val offset = s.shelf.place(chapter.id).bookmark
                    if (offset >= 0) item(key = chapter.id) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(chapter.title.ifBlank { "无标题" }, Modifier.weight(1f).clickable { jump(ReadAnchor(i, offset)) }
                                .padding(vertical = 14.dp))
                            IconAction(Mark.UNPIN, "删除书签", !s.blocked) { setBookmark(s, chapter.id, -1) }
                        }
                    }
                }
            }
        }, confirmButton = { TextButton(onClick = { bookmarks = false }) { Text("关闭") } })
    }
}

private fun setBookmark(s: Studio, id: String, offset: Int) {
    val shelf = s.shelf
    s.editShelf(shelf.copy(places = shelf.places + (id to shelf.place(id).copy(bookmark = offset))))
}

@Composable private fun ReadingOptions(s: Studio, close: () -> Unit) {
    var size by remember { mutableIntStateOf(s.shelf.readSize) }
    var theme by remember { mutableIntStateOf(s.shelf.readTheme) }
    AlertDialog(onDismissRequest = close, title = { Text("阅读设置") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconAction(Mark.MINUS, "减小字号", size > 10) { size-- }
                Text("字号 $size", Modifier.weight(1f))
                IconAction(Mark.ADD, "增大字号", size < 64) { size++ }
            }
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                listOf("白纸", "暖纸", "夜间").forEachIndexed { i, name ->
                    TextButton(onClick = { theme = i }) { Text(if (theme == i) "✓ $name" else name) }
                }
            }
            NextTheme(theme == 2, theme == 1) {
                Surface { Text("她把票角捋平。", Modifier.fillMaxWidth().padding(12.dp), fontSize = size.sp,
                    lineHeight = (size * 1.72f).sp, fontFamily = FontFamily.Serif) }
            }
        }
    }, confirmButton = {
        TextButton(enabled = !s.blocked, onClick = { s.editShelf(s.shelf.copy(readTheme = theme, readSize = size)); close() }) { Text("应用") }
    }, dismissButton = { TextButton(onClick = close) { Text("取消") } })
}
