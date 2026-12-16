@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package io.github.wboat.mean.next.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import io.github.wboat.mean.next.store.Book
import io.github.wboat.mean.next.store.Note
import io.github.wboat.mean.next.store.shelf
import io.github.wboat.mean.next.works.*
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

@Composable private fun WorkSheet(close: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Dialog(onDismissRequest = close) {
        Surface(shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth().imePadding()) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
        }
    }
}

@Composable internal fun MemoryShelfPage(s: Studio) {
    val shelf = s.shelf
    val book = shelf.books.singleOrNull { it.id == s.shelfBook }
    if (book == null) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(20.dp)) {
            if (shelf.books.isEmpty()) item { LineRow("先创建一本书", "每本书的资料单独保存。") { s.shelfPage = "books" } }
            else item { InlineNote("选择要整理的作品") }
            items(shelf.books, key = { it.id }) { b -> LineRow(b.title) { s.shelfBook = b.id } }
        }
        return
    }
    key(book.id) { BookNotes(s, book) }
}

@Composable private fun BookNotes(s: Studio, book: Book) {
    val shelf = s.shelf
    val sources = remember(shelf, s.allHeads, s.privateIds) { WorkSources(shelf, book, s.allHeads, s.privateIds) }
    val sorted = remember(sources) { sources.notes.sortedBy { it.kind != CANDIDATE } }
    val byId = remember(sources) { sources.chapters.associateBy { it.id } }
    var edit by remember { mutableStateOf<Note?>(null) }
    var remove by remember { mutableStateOf<Note?>(null) }
    var pickChapter by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun current() = !s.blocked && s.shelf == shelf && s.shelfBook == book.id
    fun save(note: Note, delete: Boolean = false) {
        if (!current()) return
        val others = book.notes.filterNot { it.id == note.id }
        val next = book.copy(notes = if (delete) others else listOf(note) + others)
        s.editShelf(shelf.copy(books = shelf.books.map { if (it.id == book.id) next else it }))
    }
    fun readChapter(id: String, locate: Note? = null) {
        if (loading || !current() || sources.chapters.none { it.id == id } || id in s.privateIds) return
        pickChapter = false
        loading = true
        status = "正在本机读取章节…"
        scope.launch {
            try {
                val (summary, range) = s.shelfRead { archive ->
                    require(archive.shelf().ownerOf(id, archive.privatePapers()) == book)
                    val text = archive.load(id).text
                    if (locate == null) chapterDigest(text) to null else "" to sourceRange(text, locate.text)
                }
                status = ""
                if (!current() || id in s.privateIds) return@launch
                when {
                    locate != null -> s.openAt(id, range?.first ?: 0, range?.let { it.last + 1 } ?: 0)
                    summary.isBlank() -> status = "这一章还没有正文。"
                    sources.notes.any { it.source == id && it.text == summary } -> status = "这份摘录已经在资料中。"
                    else -> save(Note(UUID.randomUUID().toString(), CANDIDATE, summary, id))
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { status = "无法读取这一章，请返回书架检查原稿。" }
            finally { loading = false }
        }
    }
    LazyColumn(Modifier.fillMaxSize().testTag("work-notes"), contentPadding = PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            LineRow(book.title, "切换作品") { s.shelfBook = "" }
            LineRow("新建资料", "记录人物、地点、伏笔或写作风格") {
                edit = Note(UUID.randomUUID().toString(), "人物", "")
            }
            LineRow("提取章节摘要", "在本机摘取开头、中段和结尾的原句，确认后才能引用。") { pickChapter = true }
            if (status.isNotEmpty()) InlineNote(status)
            if (sources.notes.size < book.notes.size) InlineNote("已隐藏来源私密、已移走或无法读取的资料。")
        }
        items(sorted, key = { it.id }) { note ->
            val source = byId[note.source]
            Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                InlineNote(note.kind + if (source == null) "" else " · ${source.title}")
                Text(note.text, maxLines = 5, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
                FlowRow {
                    TextButton(onClick = { edit = note }, enabled = !loading) { Text(if (note.kind == CANDIDATE) "核对并确认" else "编辑") }
                    if (source != null) TextButton(onClick = { readChapter(source.id, note) }, enabled = !loading) { Text("看原章") }
                    TextButton(onClick = { remove = note }, enabled = !loading) { Text(if (note.kind == CANDIDATE) "丢弃" else "删除") }
                }
                HorizontalDivider()
            }
        }
    }
    if (pickChapter) WorkSheet({ pickChapter = false }) {
        Text("选择章节", style = MaterialTheme.typography.titleMedium)
        if (sources.chapters.isEmpty()) InlineNote("本书暂无可摘录的非私密章节。")
        else LazyColumn(Modifier.heightIn(max = 320.dp)) {
            items(sources.chapters, key = { it.id }) { head -> LineRow(head.title) { readChapter(head.id) } }
        }
        TextButton(onClick = { pickChapter = false }) { Text("取消") }
    }
    edit?.let { note ->
        WorkSheet({ edit = null }) {
            var text by remember(note) { mutableStateOf(note.text) }
            var kind by remember(note) { mutableStateOf(if (note.kind == CANDIDATE) "章节摘要" else note.kind) }
            var showKinds by remember { mutableStateOf(false) }
            Text(if (note.kind == CANDIDATE) "核对本机摘录" else "编辑资料", style = MaterialTheme.typography.titleMedium)
            LineRow(kind, "更改类型") { showKinds = !showKinds }
            if (showKinds) FlowRow { noteKinds.forEach { name ->
                TextButton(onClick = { kind = name; showKinds = false }) { Text(name) }
            } }
            Field(text, "写下这本书的设定", singleLine = false) { text = it }
            InlineNote("${text.length} / 4096")
            FlowRow {
                TextButton(onClick = { edit = null }) { Text("取消") }
                Button(enabled = text.isNotBlank() && text.length <= 4096 && !s.blocked, onClick = {
                    save(note.copy(text = text.trim(), kind = kind)); edit = null
                }) { Text(if (note.kind == CANDIDATE) "确认收录" else "保存") }
            }
        }
    }
    remove?.let { note ->
        AlertDialog(onDismissRequest = { remove = null }, title = { Text("删除这条资料？") },
            text = { Text("原章节会保留，删除的资料无法恢复。") },
            confirmButton = { TextButton(onClick = { save(note, true); remove = null }) { Text("删除") } },
            dismissButton = { TextButton(onClick = { remove = null }) { Text("取消") } })
    }
}

private fun Studio.workBook(q: Question): Book? {
    if (!allowsWorkContext(prefs.connected, sensing, q.auto, q.quick, q.continuous) || question !== q ||
        q.stale || q.running || q.complete || q.quietOnly || q.unsupported || q.target.id != book?.id ||
        q.target.revision != book?.revision || route != Route.PAPER) return null
    return shelf.ownerOf(q.target.id, privateIds)
}

@Composable internal fun WorkContext(s: Studio, q: Question) {
    val book = s.workBook(q)
    if (book == null) {
        LaunchedEffect(q) { q.workContext = "" }
        return
    }
    key(q, book.id) {
        var open by remember { mutableStateOf(false) }
        val attached = q.workContext
        FlowRow(Modifier.fillMaxWidth()) {
            TextButton(onClick = { s.pauseChat(q); open = true }, enabled = !s.blocked && !q.preediting,
                modifier = Modifier.testTag("work-context")) {
                Text(if (attached.isEmpty()) "附带本书资料" else "查看本次附带 · ${attached.length} 字符")
            }
            if (attached.isNotEmpty()) TextButton(onClick = { q.workContext = "" }) { Text("撤回资料") }
        }
        if (open) key(book, s.privateIds, s.shelf) { WorkPicker(s, q, book) { open = false } }
    }
}

@Composable private fun WorkPicker(s: Studio, q: Question, book: Book, close: () -> Unit) {
    val shelf = s.shelf
    val paper = s.book ?: return
    val privateIds = s.privateIds
    val scope = rememberCoroutineScope()
    var preview by remember { mutableStateOf(q.workContext) }
    var keyword by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var choices by remember { mutableStateOf(emptyList<WorkExcerpt>()) }
    fun valid() = !s.blocked && !s.connecting && !q.preediting && s.workBook(q) == book &&
        s.shelf == shelf && s.privateIds == privateIds && paper === s.book
    fun choose(entry: WorkExcerpt) {
        if (entry.text.isBlank()) { status = "这里还没有文字。"; preview = ""; return }
        preview = entry.render()
        status = if (preview.length < entry.text.length + entry.title.length + 3) "内容较长，只会附带下方显示的节选。" else ""
        choices = emptyList()
    }
    fun fetch(option: String) {
        if (!valid() || busy) return
        val frozen = paper.freeze()
        val query = keyword.trim()
        busy = true
        status = "正在本机查找…"
        choices = emptyList()
        preview = ""
        scope.launch {
            val caller = coroutineContext
            try {
                val results = s.shelfRead { archive ->
                    val hidden = archive.privatePapers() + privateIds
                    val current = archive.shelf()
                    require(current.ownerOf(paper.id, hidden) == book)
                    caller.ensureActive()
                    when (option) {
                        "当前句", "当前段", "本章" -> {
                            val text = frozen.snapshot()
                            val body = if (option == "本章") text else passageAt(text, q.target.end, option == "当前句")
                            listOf(WorkExcerpt(option, body))
                        }
                        else -> {
                            // After a cold start the list screen may never have been opened.
                            val source = WorkSources(current, book, archive.index().first, hidden)
                            when (option) {
                                "前后章" -> source.neighbours(paper.id).map { head ->
                                    caller.ensureActive()
                                    WorkExcerpt(head.title, archive.load(head.id).text.workClip(CONTEXT_LIMIT))
                                }
                                "本书资料" -> {
                                    val titles = source.chapters.associate { it.id to it.title }
                                    source.confirmed.map { note ->
                                        val label = titles[note.source]?.let { "${note.kind} · $it" } ?: note.kind
                                        WorkExcerpt(label, note.text)
                                    }
                                }
                                else -> source.matches(query) { id ->
                                    caller.ensureActive()
                                    if (id == paper.id) frozen.snapshot() else archive.load(id).text
                                }
                            }
                        }
                    }
                }
                if (!valid()) { close(); return@launch }
                status = ""
                when {
                    results.isEmpty() -> status = "暂无可引用的内容。私密章节和待确认资料不会列出。"
                    option in listOf("当前句", "当前段", "本章") -> choose(results.first())
                    else -> choices = results
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { status = "无法核对本书资料，请重新打开文稿后再试。" }
            finally { busy = false }
        }
    }
    WorkSheet(close) {
        Text(book.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        InlineNote("选择一份资料，仅用于这次提问。更换资料会替换原先的附带内容。")
        FlowRow {
            listOf("当前句", "当前段", "本章", "前后章", "本书资料").forEach { label ->
                TextButton(onClick = { fetch(label) }, enabled = !busy) { Text(label) }
            }
        }
        Field(keyword, "输入关键词查找本书相关段落", enabled = !busy) { keyword = it.workClip(64) }
        TextButton(onClick = { fetch("相关段落") }, enabled = !busy && keyword.isNotBlank()) { Text("查找相关段落") }
        if (keyword.isNotBlank()) InlineNote("按章节顺序，每章摘录首处命中附近的文字，最多显示 12 条。")
        if (status.isNotBlank()) InlineNote(status)
        if (choices.isNotEmpty()) LazyColumn(Modifier.heightIn(max = 220.dp)) {
            items(choices) { entry -> LineRow(entry.title, entry.text.workClip(64)) { choose(entry) } }
        }
        if (preview.isNotEmpty()) {
            val count = remember(preview) { tokenEstimate(preview) }
            InlineNote("本次附带 ${preview.length} 字符，约 $count tokens。仅估算资料部分，实际用量由模型决定。")
            Text(preview, Modifier.fillMaxWidth().heightIn(max = 210.dp).verticalScroll(key(preview) { rememberScrollState() }),
                style = MaterialTheme.typography.bodyMedium)
        }
        FlowRow {
            TextButton(onClick = close) { Text("取消") }
            if (q.workContext.isNotBlank()) TextButton(onClick = { q.workContext = ""; close() }) { Text("撤回资料") }
            Button(enabled = !busy && preview.isNotBlank() && valid(), onClick = {
                if (valid()) { s.pauseChat(q); q.workContext = preview; close() }
            }, modifier = Modifier.testTag("attach-work-context")) { Text("确认附带") }
        }
    }
}
