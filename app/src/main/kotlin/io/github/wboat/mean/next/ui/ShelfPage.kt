package io.github.wboat.mean.next.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs

private val pages = linkedMapOf("books" to "书架", "search" to "全文搜索", "transfer" to "导入导出",
    "backup" to "加密备份", "trash" to "回收站", "memory" to "作品资料", "read" to "连续阅读")

@Composable internal fun ShelfLinks(s: Studio, finish: () -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 10.dp)) {
        for ((page, title) in pages.entries.take(5)) Text(title,
            Modifier.testTag("shelf-$page").clickable(role = Role.Button, enabled = !s.blocked) {
                finish()
                if (page == "books") s.shelfBook = ""
                s.shelfPage = page
            }.heightIn(min = 48.dp).wrapContentHeight().padding(horizontal = 10.dp),
            color = MaterialTheme.colorScheme.primary, fontSize = 14.sp, maxLines = 1)
    }
}

@Composable internal fun ShelfPage(s: Studio, back: () -> Unit) {
    val page = s.shelfPage
    val title = pages[page] ?: "文稿"
    key(page) {
        Column(Modifier.fillMaxSize().arrive(page)) {
            Row(Modifier.fillMaxWidth().heightIn(min = 54.dp).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                IconCommand(Mark.BACK, "返回", Modifier.testTag("shelf-back"), !s.blocked, onClick = back)
                Text(title, Modifier.weight(1f), fontWeight = FontWeight.SemiBold, fontSize = 20.sp)
                if (s.blocked) CircularProgressIndicator(Modifier.padding(end = 12.dp).size(20.dp), strokeWidth = 2.dp)
                if (page == "books") IconCommand(Mark.SEARCH, "全文搜索", enabled = !s.blocked) { s.shelfPage = "search" }
            }
            Box(Modifier.fillMaxWidth().weight(1f)) {
                when (page) {
                    "books" -> BooksPage(s)
                    "trash" -> TrashPage(s)
                    "read" -> ReadPage(s)
                    "memory" -> MemoryShelfPage(s)
                    "transfer" -> TransferPage(s)
                    "backup" -> BackupPage(s)
                    "search" -> SearchPage(s)
                }
            }
        }
    }
}

@Composable internal fun Modifier.shelfSwipe(active: Boolean, open: () -> Unit): Modifier {
    val latest by rememberUpdatedState(open)
    if (!active) return this
    return pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            // Start inside the paper margin, leaving the system back gesture alone.
            if (down.position.x !in 12.dp.toPx()..28.dp.toPx() || down.position.y !in 60.dp.toPx()..(size.height - 110.dp.toPx())) return@awaitEachGesture
            var dragging = false
            while (true) {
                val c = awaitPointerEvent().changes.singleOrNull() ?: break
                if (c.id != down.id || c.isConsumed) break
                val d = c.position - down.position
                if (!dragging && d.getDistance() >= viewConfiguration.touchSlop) {
                    if (d.x < abs(d.y) * 2f) break
                    dragging = true
                }
                if (dragging) c.consume()
                if (!c.pressed) {
                    if (dragging && d.x > 56.dp.toPx() && d.x > abs(d.y) * 2f) latest()
                    break
                }
            }
        }
    }
}

@Composable internal fun ChapterDrawer(s: Studio) {
    val colors = MaterialTheme.colorScheme
    val book = s.shelf.books.find { it.id == s.shelfBook }
    val chapters = remember(s.allHeads, s.shelf, book) {
        s.shelf.chapters(s.shelfBook, s.allHeads).filterNot { s.shelf.place(it.id).archived }
    }
    val state = rememberLazyListState(chapters.indexOfFirst { it.id == s.book?.id }.coerceAtLeast(0))
    Box(Modifier.fillMaxSize().background(colors.scrim.copy(.26f)).clickable(interactionSource = null, indication = null,
        onClickLabel = "收起章节") { s.back() })
    Surface(Modifier.fillMaxHeight().fillMaxWidth(.86f).widthIn(max = 380.dp).testTag("chapter-drawer")
        .arrive(s.shelfBook, -1), shadowElevation = 4.dp) {
        Column(Modifier.padding(horizontal = 14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(book?.title ?: "章节", Modifier.weight(1f).padding(start = 6.dp), fontSize = 20.sp,
                    fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                IconCommand(Mark.ADD, "新建同卷章节", enabled = book != null && !s.blocked) {
                    s.newChapter(s.shelfBook, s.shelf.place(s.book?.id.orEmpty()).volume)
                }
                IconCommand(Mark.CLOSE, "收起章节", enabled = !s.blocked) { s.back() }
            }
            LazyColumn(Modifier.weight(1f), state) {
                itemsIndexed(chapters, key = { _, item -> item.id }) { i, item ->
                    val v = s.shelf.place(item.id).volume
                    if (v.isNotEmpty() && (i == 0 || v != s.shelf.place(chapters[i - 1].id).volume))
                        Text(book?.volumes?.find { it.id == v }?.name.orEmpty(), Modifier.padding(6.dp), fontSize = 13.sp, color = colors.onSurfaceVariant)
                    val current = item.id == s.book?.id
                    Text(item.title.ifBlank { "未命名章节" }, Modifier.fillMaxWidth().testTag("jump-${item.id}")
                        .clickable(enabled = !s.blocked, role = Role.Button) { s.open(item.id) }
                        .heightIn(min = 52.dp).wrapContentHeight().padding(6.dp), color = if (current) colors.primary else colors.onSurface,
                        fontWeight = if (current) FontWeight.SemiBold else FontWeight.Normal, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("侧滑打开章节", Modifier.weight(1f), fontSize = 14.sp)
                Switch(s.shelf.edge, { s.editShelf(s.shelf.copy(edge = it)) }, enabled = !s.blocked)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton({ s.shelfPage = "" }, enabled = !s.blocked) { Text("全部文稿") }
                TextButton({ s.shelfPage = "books" }, enabled = !s.blocked) { Text("管理本书") }
            }
        }
    }
}
