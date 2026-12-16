package io.github.wboat.mean.next.ui

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import io.github.wboat.mean.next.transfer.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun readFiles(resolver: ContentResolver, files: List<Uri>, encoding: String?): List<SourceText> {
    require(files.size in 1..MAX_INPUT_FILES)
    var remaining = MAX_INPUT_BYTES
    return files.mapIndexed { index, uri ->
        require(uri.scheme == ContentResolver.SCHEME_CONTENT)
        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: if (resolver.getType(uri) == "text/markdown") "文稿${index + 1}.md" else "文稿${index + 1}.txt"
        val bytes = requireNotNull(resolver.openInputStream(uri)).use { it.readLimited(remaining) }
        remaining -= bytes.size
        decodeSource(name, bytes, encoding)
    }
}

@Composable private fun TransferOption(label: String, value: String, options: List<String>, enabled: Boolean,
                                       select: (Int) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { expanded = true }, enabled = enabled, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Text("$label · $value", maxLines = 2)
        }
        DropdownMenu(expanded && enabled, { expanded = false }) {
            options.forEachIndexed { i, option ->
                DropdownMenuItem(text = { Text(option) }, onClick = { expanded = false; select(i) })
            }
        }
    }
}

@Composable private fun TransferHint(text: String) {
    Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
}

private const val NEW = "new-book"
private val encodings = listOf("自动识别", "UTF-8", "GB18030", "UTF-16LE", "UTF-16BE", "Big5")
private val separators = listOf("保留原始换行", "换行", "空一行", "分隔线", "自定义")

@Composable internal fun TransferPage(s: Studio) {
    val resolver = LocalContext.current.applicationContext.contentResolver
    val scope = rememberCoroutineScope()
    val books = s.shelf.books
    var exporting by remember { mutableStateOf(false) }
    var book by remember { mutableStateOf(s.shelfBook.takeIf { id -> books.any { it.id == id } }.orEmpty()) }
    var title by remember { mutableStateOf("") }
    var files by remember { mutableStateOf(emptyList<Uri>()) }
    var sources by remember { mutableStateOf(emptyList<SourceText>()) }
    var parts by remember { mutableStateOf(emptyList<ImportPart>()) }
    var encoding by remember { mutableIntStateOf(0) }
    var split by remember { mutableStateOf(false) }
    var repeats by remember { mutableStateOf(false) }
    var kind by remember { mutableStateOf(BookExport.TEXT) }
    var join by remember { mutableIntStateOf(2) }
    var custom by remember { mutableStateOf("") }
    var plan by remember { mutableStateOf<ExportPlan?>(null) }
    var includePrivate by remember(book, exporting) { mutableStateOf(false) }
    var includeArchived by remember(book, exporting) { mutableStateOf(false) }
    // A picker result without its original in-memory preview is never applied to another book.
    var pending by remember { mutableStateOf<ExportPlan?>(null) }
    var loading by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    val enabled = !loading && !s.blocked && pending == null
    val chosen = books.find { it.id == book }
    val count = parts.count { repeats || !it.duplicate }
    val validTarget = when (book) {
        NEW -> title.isNotBlank() && books.none { it.title == title.trim() }
        "" -> !exporting
        else -> chosen != null
    }

    fun reset() { message = ""; plan = null; sources = emptyList(); parts = emptyList(); repeats = false }
    fun inspect(uris: List<Uri>) {
        reset()
        files = uris
        val forceEncoding = if (encoding > 0) encodings[encoding] else null
        val divide = split
        loading = true
        scope.launch {
            try {
                val inputs = withContext(Dispatchers.IO) { readFiles(resolver, uris, forceEncoding) }
                val items = s.shelfRead { it.inspectImport(inputs, divide) }
                sources = inputs
                parts = items
                if (title.isBlank()) title = inputs.first().file.substringBeforeLast('.').take(60).dropLastWhile { it.isHighSurrogate() }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                message = "无法预览。请检查文件权限、后缀、编码和大小，排除空白或损坏文件。可更换编码后重试，未写入文稿。"
            } finally { loading = false }
        }
    }
    val picker = rememberLauncherForActivityResult(OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty() && !exporting && enabled) inspect(uris)
    }
    val writer = rememberLauncherForActivityResult(CreateDocument(kind.type)) { uri ->
        val snapshot = pending
        pending = null
        if (uri != null) {
            if (uri.scheme != ContentResolver.SCHEME_CONTENT || snapshot == null || snapshot != plan || s.blocked) {
                message = "保存请求已失效，请重新预览并选择位置。"
            } else {
                message = ""
                s.shelfWork("无法导出，请重新预览并检查存储空间。若已生成文件，请丢弃未完成的副本。", { notebook ->
                    notebook.writeExport(snapshot) { requireNotNull(resolver.openOutputStream(uri, "wt")) }
                }) { message = "已导出 ${snapshot.chapters.size} 篇。请在所选位置核对文件。" }
            }
        }
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("导入文稿", "导出整书").forEachIndexed { index, label ->
                    val out = index == 1
                    FilterChip(selected = exporting == out, enabled = enabled, label = { Text(label) },
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag(if (out) "transfer-export" else "transfer-import"),
                        onClick = {
                            if (out != exporting) {
                                reset(); exporting = out; files = emptyList()
                                if (out && chosen == null) book = books.firstOrNull()?.id.orEmpty()
                            }
                        })
                }
            }
        }
        if (loading) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        if (message.isNotEmpty()) item { Text(message, color = MaterialTheme.colorScheme.primary) }
        if (exporting && books.isEmpty()) {
            item { Text("还没有书籍。可以在导入文稿时新建一本，或先在书架整理章节。") }
            return@LazyColumn
        }
        if (!exporting) {
            item {
                TransferHint("可多选 TXT、MD 或 Markdown。每批最多 64 个文件、合计 8 MiB，拆分后最多 500 篇。仅在本机处理。")
                Button(onClick = {
                    try { picker.launch(arrayOf("text/*", "application/octet-stream", "application/markdown")) }
                    catch (_: Exception) { message = "无法打开文件选择器，请检查系统文件应用。" }
                }, enabled = enabled, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("transfer-pick")) {
                    Text(if (files.isEmpty()) "选择文件" else "重新选择 · ${files.size} 个文件")
                }
            }
            item {
                TransferOption("编码", encodings[encoding], encodings, enabled) {
                    encoding = it
                    if (files.isNotEmpty()) inspect(files)
                }
                ToggleRow("按标题拆分章节", split, "单文件最多 10 万行。保留前言、标题和原有换行。Markdown 代码块内不拆分。", enabled) {
                    split = it
                    if (files.isNotEmpty()) inspect(files)
                }
            }
        }
        item {
            val ids = if (exporting) books.map { it.id } else listOf("", NEW) + books.map { it.id }
            val names = if (exporting) books.map { it.title } else listOf("独立文稿", "新建书籍") + books.map { it.title }
            TransferOption(if (exporting) "书籍" else "导入到", names.getOrNull(ids.indexOf(book)) ?: "请选择", names, enabled) {
                book = ids[it]; plan = null; message = ""
            }
            if (book == NEW && !exporting) {
                Field(title, "新书名", Modifier.fillMaxWidth(), enabled = enabled) {
                    title = it.take(60).dropLastWhile { c -> c.isHighSurrogate() }
                }
                if (title.isNotBlank() && !validTarget) TransferHint("已有同名书籍，请换一个名字或直接选择已有书籍。")
            }
        }
        if (!exporting) {
            if (parts.isNotEmpty()) {
                item {
                    val duplicates = parts.count { it.duplicate }
                    if (duplicates > 0) ToggleRow("也导入重复内容", repeats, "有 $duplicates 篇正文与本机或本批前文完全相同。开启后另存副本。", enabled) { repeats = it }
                    TransferHint("预览共 ${parts.size} 篇。新文稿均为私密，请先核对下方文字与章节。")
                    Button(enabled = enabled && count > 0 && validTarget, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .testTag("transfer-confirm"), onClick = {
                        val selected = parts.filter { repeats || !it.duplicate }
                        val destination = book
                        val newTitle = title.trim().takeIf { destination == NEW }
                        reset(); files = emptyList()
                        s.shelfWork("导入未完成，已保存的部分仍为私密。请核对文稿列表，重新选择文件可跳过重复内容。", {
                            it.importParts(selected, destination, newTitle)
                        }) {
                            book = it.book; s.shelfBook = it.book; title = ""
                            message = "已导入 ${it.count} 篇私密文稿。"
                        }
                    }) { Text("确认导入 $count 篇") }
                }
                itemsIndexed(sources) { _, file -> TransferHint("${file.file} · ${file.encoding}") }
                itemsIndexed(parts) { i, part ->
                    Column {
                        Text("${i + 1}　${part.title}" + if (part.duplicate) (if (repeats) " · 副本" else " · 跳过") else "")
                        TransferHint(part.text.take(240).dropLastWhile { it.isHighSurrogate() })
                    }
                }
            }
        } else {
            item {
                TransferOption("格式", kind.label, BookExport.entries.map { it.label }, enabled) {
                    kind = BookExport.entries[it]; plan = null; message = ""
                }
            }
            if (kind != BookExport.ZIP) item {
                TransferOption("章间分隔", separators[join], separators, enabled) { join = it; plan = null; message = "" }
                if (join == 4) Field(custom, "分隔文字，前后自动换行", Modifier.fillMaxWidth(), enabled = enabled) {
                    custom = it.take(100).dropLastWhile { c -> c.isHighSurrogate() }; plan = null; message = ""
                }
            }
            item {
                ToggleRow("包括私密章节", includePrivate, enabled = enabled) { includePrivate = it; plan = null; message = "" }
                ToggleRow("包括归档章节", includeArchived, enabled = enabled) { includeArchived = it; plan = null; message = "" }
                TransferHint("按书架顺序导出原文，排除回收站。文件为 UTF-8 明文，不含历史、颜色和批注。")
                val snapshot = plan
                if (snapshot == null) {
                    Button(enabled = enabled && validTarget, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .testTag("transfer-preview"), onClick = {
                        val separator = listOf("", "\n", "\n\n", "\n\n---\n\n", "\n$custom\n")[join]
                        val id = book
                        val format = kind
                        loading = true; message = ""
                        scope.launch {
                            try { plan = s.shelfRead { it.exportPlan(id, format, separator, includePrivate, includeArchived) } }
                            catch (e: CancellationException) { throw e }
                            catch (_: Exception) { message = "没有可导出的章节，或有文稿读取失败。请检查书架后重试。" }
                            finally { loading = false }
                        }
                    }) { Text("预览导出") }
                } else {
                    Text("${snapshot.chapters.size} 篇，其中私密 ${snapshot.privateCount} 篇，已归档 ${snapshot.archivedCount} 篇。")
                    Button(enabled = enabled, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), onClick = {
                        pending = snapshot
                        try { writer.launch(snapshot.filename) }
                        catch (_: Exception) { pending = null; message = "无法打开保存位置，请检查系统文件应用。" }
                    }) { Text("选择位置并导出明文") }
                    if (kind != BookExport.ZIP) Text(snapshot.sample)
                }
            }
            plan?.let { snapshot ->
                itemsIndexed(snapshot.chapters, key = { _, chapter -> chapter.id }) { _, chapter ->
                    Column { Text(chapter.name); TransferHint(chapter.sample) }
                }
            }
        }
    }
}
