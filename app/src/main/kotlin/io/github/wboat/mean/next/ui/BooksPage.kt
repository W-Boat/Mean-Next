package io.github.wboat.mean.next.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.wboat.mean.next.store.Book
import io.github.wboat.mean.next.store.Head
import io.github.wboat.mean.next.store.Place
import io.github.wboat.mean.next.store.Shelf
import io.github.wboat.mean.next.store.Volume
import io.github.wboat.mean.next.text.writingCounts
import java.util.UUID
import kotlinx.coroutines.CancellationException

internal enum class ShelfView(val label: String) { BOOKS("书籍"), LOOSE("未分组"), STAR("常用"), ARCHIVE("归档") }

internal fun Shelf.shelfRows(heads: List<Head>, view: ShelfView, book: String, volume: String): List<Head> {
    val source = when (view) {
        ShelfView.BOOKS -> chapters(book, heads)
        ShelfView.LOOSE -> chapters("", heads)
        else -> heads.map(::titled)
    }
    return source.filter {
        val p = place(it.id)
        p.trashed == 0L && when (view) {
            ShelfView.BOOKS -> !p.archived && p.book == book && p.volume == volume
            ShelfView.LOOSE -> !p.archived && p.book.isEmpty()
            ShelfView.STAR -> !p.archived && p.favorite
            ShelfView.ARCHIVE -> p.archived
        }
    }
}

internal fun Shelf.changePlaces(ids: Collection<String>, change: (Place) -> Place): Shelf {
    val next = places.toMutableMap()
    for (id in ids) next[id] = change(place(id))
    return copy(places = next)
}

// Reassign just the visible slots so a temporarily archived chapter keeps its place.
internal fun Shelf.orderChapters(heads: List<Head>, visible: List<String>, from: Int, to: Int): Shelf {
    if (from == to || from !in visible.indices || to !in visible.indices) return this
    val target = place(visible[from])
    val members = chapters(target.book, heads).filter { place(it.id).volume == target.volume }
    val active = members.filterNot { place(it.id).archived }.map { it.id }
    if (active != visible) return this
    val reordered = active.toMutableList().apply { add(to, removeAt(from)) }.iterator()
    val next = places.toMutableMap()
    members.forEachIndexed { index, h ->
        val id = if (place(h.id).archived) h.id else reordered.next()
        next[id] = place(id).copy(order = index)
    }
    return copy(places = next)
}

internal fun Shelf.moveChapters(heads: List<Head>, ids: List<String>, book: String, volume: String): Shelf {
    if (book.isEmpty() && volume.isNotEmpty()) return this
    if (book.isNotEmpty() && books.none { it.id == book && (volume.isEmpty() || it.volumes.any { v -> v.id == volume }) }) return this
    val existing = heads.mapTo(HashSet()) { it.id }
    val moving = ids.distinct().filter { it in existing && place(it).trashed == 0L }
    if (moving.isEmpty()) return this
    val set = moving.toHashSet()
    val sequence = chapters(book, heads).filter { it.id !in set && place(it.id).volume == volume }.map { it.id } + moving
    val next = places.toMutableMap()
    sequence.forEachIndexed { index, id -> next[id] = place(id).copy(book = book, volume = volume, order = index) }
    return copy(places = next)
}

private enum class NameAction(val title: String) {
    NEW_BOOK("新建书籍"), BOOK("修改书名"), NEW_VOLUME("新建分卷"), VOLUME("修改卷名"), NEW_CHAPTER("新建章节"), TITLE("独立标题")
}
private data class NameEdit(val action: NameAction, val value: String = "", val id: String = "")
private enum class Filing { MOVE, COPY, TRASH }

@Composable internal fun BooksPage(s: Studio) {
    val shelf = s.shelf
    val heads = s.allHeads
    val enabled = !s.blocked
    val book = shelf.books.find { it.id == s.shelfBook }
    var filter by remember(s.shelfBook) { mutableStateOf(ShelfView.BOOKS) }
    val view = if (book != null) ShelfView.BOOKS else filter
    var section by remember(book?.id) { mutableStateOf("") }
    val volume = book?.volumes?.find { it.id == section }
    val bid = book?.id.orEmpty()
    val vid = volume?.id.orEmpty()
    val index = book == null && view == ShelfView.BOOKS
    val rows = remember(shelf, heads, bid, vid, view) {
        if (index) emptyList() else shelf.shelfRows(heads, view, bid, vid)
    }
    val ids = remember(rows) { rows.map { it.id } }
    var selectedIds by remember(ids, view, bid, vid) { mutableStateOf(emptySet<String>()) }
    val selecting = selectedIds.isNotEmpty()
    val chosen = remember(ids, selectedIds) { ids.filter { it in selectedIds } }
    var prompt by remember { mutableStateOf<NameEdit?>(null) }
    var filing by remember { mutableStateOf<Filing?>(null) }
    var stats by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val chapters = remember(shelf, heads, bid) {
        if (book == null) emptyList() else shelf.chapters(bid, heads).filterNot { shelf.place(it.id).archived }
    }
    val counts = remember(chapters, shelf) { chapters.groupingBy { shelf.place(it.id).volume }.eachCount() }
    fun updateBook(value: Book) = s.editShelf(shelf.copy(books = shelf.books.map { if (it.id == value.id) value else it }))
    fun leave() {
        if (selecting) selectedIds = emptySet()
        else if (book != null) s.shelfBook = ""
        else filter = ShelfView.BOOKS
    }
    fun applyChange(change: (Place) -> Place) {
        s.editShelf(shelf.changePlaces(chosen, change))
        selectedIds = emptySet()
    }
    BackHandler(enabled = enabled && (selecting || !index)) { leave() }
    Column(Modifier.fillMaxSize().testTag("books-page")) {
        if (selecting) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconAction(Mark.CLOSE, "退出多选", enabled) { leave() }
                Text("已选 ${chosen.size} 篇", Modifier.weight(1f))
                TextButton({ selectedIds = ids.toSet() }, enabled = enabled) { Text("全选") }
                IconAction(Mark.INVERT, "反选", enabled) { selectedIds = ids.toSet() - selectedIds }
            }
        } else if (book == null) {
            ShelfStrip {
                ShelfView.entries.forEach { tab ->
                    FilterChip(selected = tab == view, onClick = { filter = tab }, enabled = enabled, label = { Text(tab.label) })
                }
            }
        } else {
            Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconAction(Mark.BACK, "返回全部书籍", enabled) { leave() }
                Column(Modifier.weight(1f)) {
                    Text(book.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text("${book.volumes.size} 卷 · ${chapters.size} 篇", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                }
                IconAction(Mark.READ, "连续阅读", enabled && chapters.isNotEmpty()) { s.shelfPage = "read" }
                IconAction(Mark.OUTLINE, "作品资料", enabled) { s.shelfPage = "memory" }
                ShelfMenu("管理书籍", enabled) { close ->
                    fun edit(action: NameAction, text: String = "") { close(); prompt = NameEdit(action, text) }
                    DropdownMenuItem({ Text("修改书名") }, { edit(NameAction.BOOK, book.title) })
                    DropdownMenuItem({ Text("新建分卷") }, { edit(NameAction.NEW_VOLUME) })
                    if (volume != null) {
                        DropdownMenuItem({ Text("修改卷名") }, { edit(NameAction.VOLUME, volume.name) })
                        val at = book.volumes.indexOf(volume)
                        fun shift(delta: Int) {
                            close()
                            updateBook(book.copy(volumes = book.volumes.toMutableList().apply { add(at + delta, removeAt(at)) }))
                        }
                        DropdownMenuItem({ Text("分卷前移") }, { shift(-1) }, enabled = at > 0)
                        DropdownMenuItem({ Text("分卷后移") }, { shift(1) }, enabled = at < book.volumes.lastIndex)
                    }
                    DropdownMenuItem({ Text("全书字数") }, { close(); stats = true }, enabled = chapters.isNotEmpty())
                }
            }
            if (book.volumes.isNotEmpty()) ShelfStrip {
                FilterChip(vid.isEmpty(), { section = "" }, { Text("未分卷 ${counts[""] ?: 0}") }, enabled = enabled)
                book.volumes.forEach { v ->
                    FilterChip(vid == v.id, { section = v.id }, { Text("${v.name} ${counts[v.id] ?: 0}") }, enabled = enabled)
                }
            }
        }
        if (index) {
            val totals = remember(heads, shelf) {
                heads.map { shelf.place(it.id) }.filter { !it.archived && it.trashed == 0L }.groupingBy { it.book }.eachCount()
            }
            LazyColumn(Modifier.weight(1f)) {
                item { ShelfNew("新建书籍", enabled, "new-book") { prompt = NameEdit(NameAction.NEW_BOOK) } }
                if (shelf.books.isEmpty()) item { ShelfHint("可以直接写单篇。想把旧稿编进书里，在「未分组」中长按文稿，再点「移动」。") }
                items(shelf.books, key = { it.id }) { b ->
                    ListItem(headlineContent = { Text(b.title) }, supportingContent = { Text("${b.volumes.size} 卷 · ${totals[b.id] ?: 0} 篇") },
                        leadingContent = { Glyph(Mark.BOOK, colors.onSurfaceVariant) }, trailingContent = { Glyph(Mark.ARROW, colors.onSurfaceVariant) },
                        modifier = Modifier.clickable(enabled = enabled) { s.shelfBook = b.id }.testTag("book-${b.id}"))
                }
            }
        } else key(bid, vid, view) {
            val list = rememberLazyListState()
            val sortable = !selecting && (book != null || view == ShelfView.LOOSE) && ids.size > 1
            var destination by remember(ids) { mutableStateOf<String?>(null) }
            fun move(from: Int, to: Int) {
                if (!s.blocked && from != to && to in ids.indices) s.editShelf(shelf.orderChapters(heads, ids, from, to))
            }
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list) {
                if (!selecting && (book != null || view == ShelfView.LOOSE)) item {
                    ShelfNew(if (book != null) "新建章节" else "新建文稿", enabled, "new-chapter") { prompt = NameEdit(NameAction.NEW_CHAPTER) }
                }
                if (rows.isEmpty()) item { ShelfHint(when (view) {
                    ShelfView.BOOKS -> "还没有章节。可以从「未分组」移入旧稿。"
                    ShelfView.LOOSE -> "未加入书籍的文稿会出现在这里。"
                    ShelfView.STAR -> "长按文稿，点「设为常用」就能在这里找到。"
                    ShelfView.ARCHIVE -> "归档会把文稿从日常列表收起，仍可随时恢复。"
                }) }
                itemsIndexed(rows, key = { _, item -> item.id }) { i, h ->
                    val p = shelf.place(h.id)
                    val title = h.title.ifBlank { "无标题" }
                    val checked = h.id in selectedIds
                    fun toggle() { selectedIds = if (checked) selectedIds - h.id else selectedIds + h.id }
                    val detail = buildList {
                        if (s.book?.id == h.id) add("当前")
                        if (h.id in s.privateIds) add("私密")
                        if (p.favorite) add("常用")
                        if (view == ShelfView.STAR || view == ShelfView.ARCHIVE) add(shelf.location(p))
                    }
                    val highlight = checked || destination == h.id
                    Row(Modifier.fillMaxWidth().background(if (highlight) colors.secondaryContainer else colors.surface)
                        .padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (selecting) Checkbox(checked, { toggle() }, enabled = enabled)
                        else if (sortable && enabled) ChapterHandle(i, title, ids, list, { destination = it }, { move(i, it) })
                        Column(Modifier.weight(1f).heightIn(min = 58.dp).testTag("chapter-${h.id}").combinedClickable(enabled = enabled,
                            onLongClickLabel = "多选", onLongClick = { toggle() }, onClick = { if (selecting) toggle() else s.open(h.id) })
                            .padding(horizontal = 10.dp, vertical = 9.dp), verticalArrangement = Arrangement.Center) {
                            Text(title, maxLines = 2, overflow = TextOverflow.Ellipsis, color = if (highlight) colors.onSecondaryContainer else colors.onSurface)
                            if (detail.isNotEmpty()) Text(detail.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                        }
                        if (!selecting) ShelfMenu("管理$title", enabled, "chapter-menu-${h.id}") { close ->
                            DropdownMenuItem({ Text("独立标题") }, { close(); prompt = NameEdit(NameAction.TITLE, p.title, h.id) })
                            DropdownMenuItem({ Text("多选") }, { close(); toggle() })
                            DropdownMenuItem({ Text(if (p.favorite) "取消常用" else "设为常用") }, { close(); s.editShelf(shelf.changePlaces(listOf(h.id)) { it.copy(favorite = !p.favorite) }) })
                            DropdownMenuItem({ Text(if (p.archived) "取消归档" else "归档") }, { close(); s.editShelf(shelf.changePlaces(listOf(h.id)) { it.copy(archived = !p.archived) }) })
                            if (sortable) {
                                DropdownMenuItem({ Text("上移") }, { close(); move(i, i - 1) }, enabled = i > 0)
                                DropdownMenuItem({ Text("下移") }, { close(); move(i, i + 1) }, enabled = i < ids.lastIndex)
                            }
                            Filing.entries.forEach { op ->
                                DropdownMenuItem({ Text(op.label()) }, { close(); toggle(); filing = op })
                            }
                        }
                    }
                }
            }
        }
        if (selecting) {
            HorizontalDivider()
            val favorite = chosen.all { shelf.place(it).favorite }
            val archive = view == ShelfView.ARCHIVE
            ShelfStrip {
                TextButton({ filing = Filing.MOVE }, enabled = enabled) { Text("移动") }
                TextButton({ filing = Filing.COPY }, enabled = enabled) { Text("复制") }
                TextButton({ applyChange { it.copy(favorite = !favorite) } }, enabled = enabled) { Text(if (favorite) "取消常用" else "设为常用") }
                TextButton({ applyChange { it.copy(archived = !archive) } }, enabled = enabled) { Text(if (archive) "取消归档" else "归档") }
                TextButton({ filing = Filing.TRASH }, enabled = enabled) { Text("移入回收站", color = colors.error) }
            }
        }
    }
    prompt?.let { request ->
        NameDialog(request, enabled, { prompt = null }) { value ->
            prompt = null
            when (request.action) {
                NameAction.NEW_BOOK -> s.editShelf(shelf.copy(books = shelf.books + Book(UUID.randomUUID().toString(), value)))
                NameAction.BOOK -> if (book != null) updateBook(book.copy(title = value))
                NameAction.NEW_VOLUME -> if (book != null) {
                    val v = Volume(UUID.randomUUID().toString(), value)
                    updateBook(book.copy(volumes = book.volumes + v)); section = v.id
                }
                NameAction.VOLUME -> if (book != null) updateBook(book.copy(volumes = book.volumes.map { if (it.id == vid) it.copy(name = value) else it }))
                NameAction.NEW_CHAPTER -> s.newChapter(bid, vid, value)
                NameAction.TITLE -> s.editShelf(shelf.changePlaces(listOf(request.id)) { it.copy(title = value) })
            }
        }
    }
    if (stats && book != null) BookCounts(s, chapters) { stats = false }
    if (selecting) filing?.let { op ->
        if (op == Filing.TRASH) {
            val current = s.book?.id in chosen
            AlertDialog(onDismissRequest = { filing = null }, title = { Text("移入回收站") },
                text = { Text("将 ${chosen.size} 篇文稿移入回收站。${shelf.retention} 天后可清理，仍需确认。" + if (current) "当前文稿也在其中，将切换到空白稿。" else "") },
                dismissButton = { TextButton({ filing = null }) { Text("取消") } },
                confirmButton = { TextButton({ filing = null; val now = System.currentTimeMillis(); applyChange { it.copy(trashed = now) } }, enabled = enabled) { Text("移入回收站") } })
        } else DestinationDialog(shelf, op, chosen.size, enabled, { filing = null }) { b, v ->
            if (op == Filing.COPY) s.duplicate(chosen, b, v) else s.editShelf(shelf.moveChapters(heads, chosen, b, v))
            selectedIds = emptySet(); filing = null
        }
    }
}

internal fun Shelf.location(p: Place): String {
    val b = books.firstOrNull { it.id == p.book } ?: return "未分组"
    val v = b.volumes.find { it.id == p.volume } ?: return b.title
    return "${b.title} / ${v.name}"
}

private fun Filing.label() = when (this) { Filing.MOVE -> "移动"; Filing.COPY -> "复制为私密副本"; Filing.TRASH -> "移入回收站" }

@Composable internal fun ShelfHint(value: String) {
    Text(value, Modifier.padding(horizontal = 20.dp, vertical = 12.dp), style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable internal fun ShelfStrip(content: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically, content = content)
}

@Composable private fun ShelfNew(title: String, enabled: Boolean, tag: String, action: () -> Unit) {
    TextButton(action, Modifier.padding(start = 10.dp).heightIn(min = 48.dp).testTag(tag), enabled = enabled) {
        Glyph(Mark.ADD, LocalContentColor.current, Modifier.size(20.dp)); Spacer(Modifier.width(8.dp)); Text(title)
    }
}

@Composable private fun ShelfMenu(label: String, enabled: Boolean, tag: String = "book-menu", content: @Composable (() -> Unit) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconCommand(Mark.MORE, label, Modifier.testTag(tag), enabled = enabled) { open = true }
        DropdownMenu(open && enabled, { open = false }) { content { open = false } }
    }
}

@Composable private fun ChapterHandle(at: Int, title: String, ids: List<String>, list: LazyListState,
                                      preview: (String?) -> Unit, commit: (Int) -> Unit) {
    val id = ids[at]
    val latest by rememberUpdatedState(commit)
    val highlight by rememberUpdatedState(preview)
    Box(Modifier.size(48.dp).semantics {
        contentDescription = "长按拖动$title"
        customActions = buildList {
            if (at > 0) add(CustomAccessibilityAction("上移") { latest(at - 1); true })
            if (at < ids.lastIndex) add(CustomAccessibilityAction("下移") { latest(at + 1); true })
        }
    }.pointerInput(id, ids, list) {
        var y = 0f
        var target = at
        try {
            detectDragGesturesAfterLongPress(
                onDragStart = {
                    val row = list.layoutInfo.visibleItemsInfo.find { it.key == id }
                    y = if (row == null) 0f else row.offset + row.size / 2f
                    target = at; highlight(id)
                },
                onDragCancel = { highlight(null) },
                onDragEnd = { highlight(null); if (target != at) latest(target) },
            ) { change, delta ->
                change.consume(); y += delta.y
                // The add action precedes the chapter rows. Ignore that non-draggable item.
                val nearest = list.layoutInfo.visibleItemsInfo.minByOrNull {
                    if (it.key is String) kotlin.math.abs(it.offset + it.size / 2f - y) else Float.MAX_VALUE
                }
                val position = (nearest?.index ?: 0) - 1
                if (position in ids.indices && position != target && nearest?.key == ids[position]) {
                    target = position; highlight(ids[position])
                }
            }
        } finally { highlight(null) }
    }, contentAlignment = Alignment.Center) {
        Glyph(Mark.SORT, MaterialTheme.colorScheme.onSurfaceVariant, Modifier.size(20.dp))
    }
}

@Composable private fun NameDialog(request: NameEdit, enabled: Boolean, dismiss: () -> Unit, save: (String) -> Unit) {
    var text by remember(request) { mutableStateOf(request.value) }
    val allowEmpty = request.action == NameAction.TITLE || request.action == NameAction.NEW_CHAPTER
    val ok = (allowEmpty || text.isNotBlank()) && text.trim().length <= 64 && text.none { it.isISOControl() }
    AlertDialog(onDismissRequest = dismiss, title = { Text(request.action.title) }, text = {
        OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth().testTag("book-name"), singleLine = true,
            label = { Text(if (allowEmpty) "标题（可选）" else "名称") },
            supportingText = { Text(if (allowEmpty) "留空时沿用正文标题，不改动正文。最多 64 字。" else "最多 64 字。") })
    }, dismissButton = { TextButton(dismiss) { Text("取消") } }, confirmButton = {
        TextButton({ save(text.trim()) }, Modifier.testTag("book-confirm"), enabled = enabled && ok) { Text("确定") }
    })
}

@Composable private fun DestinationDialog(shelf: Shelf, op: Filing, count: Int, enabled: Boolean, dismiss: () -> Unit,
                                          save: (String, String) -> Unit) {
    var book by remember { mutableStateOf<Book?>(null) }
    val current = book
    fun back() { if (current == null) dismiss() else book = null }
    AlertDialog(onDismissRequest = { back() }, title = { Text(current?.title ?: "${op.label()} · $count 篇", maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 400.dp)) {
                item { TextButton({ save(current?.id.orEmpty(), "") }, Modifier.fillMaxWidth(), enabled = enabled) { Text(if (current == null) "未分组" else "未分卷") } }
                if (current == null) items(shelf.books, key = { it.id }) { b ->
                    ListItem(headlineContent = { Text(b.title) }, trailingContent = { Glyph(Mark.ARROW, MaterialTheme.colorScheme.onSurfaceVariant) },
                        modifier = Modifier.clickable(enabled = enabled) { book = b })
                } else items(current.volumes, key = { it.id }) { v ->
                    ListItem(headlineContent = { Text(v.name) }, modifier = Modifier.clickable(enabled = enabled) { save(current.id, v.id) })
                }
            }
        }, confirmButton = { TextButton({ back() }) { Text(if (current == null) "取消" else "返回书籍") } })
}

@Composable private fun BookCounts(s: Studio, chapters: List<Head>, dismiss: () -> Unit) {
    val punctuation = s.prefs.punctuation
    val english = s.prefs.englishWords
    var message by remember { mutableStateOf("正在统计…") }
    LaunchedEffect(chapters, punctuation, english) {
        var total = 0L
        var ai = 0L
        try {
            for (chapter in chapters) {
                val count = s.shelfRead { n ->
                    val d = n.load(chapter.id)
                    writingCounts(d.text, d.ink, punctuation, english)
                }
                total += count.total; ai += count.ai
            }
            message = "${chapters.size} 篇，共 $total 字，其中 AI 来源 $ai 字。归档和回收站不计入总数。"
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { message = "部分章节读取失败，暂时无法统计全书。" }
    }
    AlertDialog(onDismissRequest = dismiss, title = { Text("全书字数") }, text = { Text(message) },
        confirmButton = { TextButton(dismiss) { Text("关闭") } })
}
