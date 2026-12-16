package io.github.wboat.mean.next.ui

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import io.github.wboat.mean.next.backup.Backup
import io.github.wboat.mean.next.backup.backup
import kotlinx.coroutines.*
import java.security.DigestInputStream
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.text.DateFormat
import java.util.Date

@Composable internal fun BackupPage(s: Studio) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var pass by remember { mutableStateOf("") }
    var repeat by remember { mutableStateOf("") }
    var history by remember { mutableStateOf(true) }
    var settings by remember { mutableStateOf(false) }
    var uri by remember { mutableStateOf<Uri?>(null) }
    var review by remember { mutableStateOf<Backup?>(null) }
    var reading by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    val busy = s.blocked || reading
    val matches = pass.length in 8..256 && pass.isNotBlank() && pass == repeat
    fun reset() {
        review?.close(); review = null; pass = ""; repeat = ""; uri = null; status = ""
    }
    DisposableEffect(Unit) { onDispose { review?.close() } }
    BackHandler(uri != null && !busy) { reset() }
    val open = rememberLauncherForActivityResult(OpenDocument()) { selected ->
        if (selected?.scheme == "content") { reset(); uri = selected }
    }
    val create = rememberLauncherForActivityResult(CreateDocument("application/octet-stream")) { target ->
        if (target == null) return@rememberLauncherForActivityResult
        if (target.scheme != "content" || !matches || busy) {
            status = "未写入备份。请重新输入密码并选择保存位置。"
            return@rememberLauncherForActivityResult
        }
        val secret = pass.toCharArray()
        val versions = history; val appearance = settings
        reset()
        s.shelfWork("备份未完成，请勿使用此次文件。请检查可用空间、稿件大小和保存位置。", { db ->
            try {
                val digest = MessageDigest.getInstance("SHA-256")
                requireNotNull(context.contentResolver.openOutputStream(target, "wt")).use { out ->
                    db.backup(DigestOutputStream(out, digest), secret, versions, appearance)
                }
                val expected = digest.digest()
                requireNotNull(context.contentResolver.openInputStream(target)).use { input ->
                    Backup.inspect(context.cacheDir, DigestInputStream(input, digest), secret).use {
                        check(MessageDigest.isEqual(expected, digest.digest()))
                        it.items.size
                    }
                }
            } finally { secret.fill('\u0000') }
        }) { status = "已加密并读回复核 $it 篇文稿。请另存好密码。" }
    }
    val preview = review
    if (preview != null) {
        key(preview) {
            BackupPreview(preview, !busy, { reset() }) { selected, books, versions, appearance ->
                // The work queue takes ownership of the sealed snapshot.
                review = null; uri = null
                s.shelfWork("恢复未完成。请检查设备空间及已新增的私密副本，原稿未被替换。", { db ->
                    preview.restore(db, selected, versions, appearance, books)
                }) { result ->
                    result.settings?.let(s::applyReadingPrefs)
                    status = "已新增 ${result.copies.size} 篇私密副本。" +
                        if (result.skipped > 0) "历史空间不足，跳过 ${result.skipped} 个版本。" else ""
                }
            }
        }
        return
    }
    LazyColumn(Modifier.fillMaxSize().imePadding().testTag("backup-page"), contentPadding = PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (status.isNotBlank()) item { Text(status, color = MaterialTheme.colorScheme.primary) }
        if (busy) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        val source = uri
        if (source == null) {
            item { OutlinedButton({ open.launch(arrayOf("*/*")) }, Modifier.fillMaxWidth().heightIn(min = 48.dp), !busy) { Text("打开备份并预览") } }
            item { HorizontalDivider() }
            item { Text("新建加密备份", style = MaterialTheme.typography.titleLarge) }
            item { Text("包含全部 ${s.allHeads.size} 篇文稿、私密稿、归档、回收站和书籍资料。连接密钥、模型设置和对话不会写入。", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            item { ToggleRow("保留历史版本", history, enabled = !busy) { history = it } }
            item { ToggleRow("写作设置与快捷栏", settings, enabled = !busy) { settings = it } }
        } else item { Text("输入创建这份备份时的密码。完整校验后才显示内容。") }
        item { Field(pass, "备份密码（8 至 256 位）", Modifier.testTag("backup-password"), secret = true, enabled = !busy) {
            if (it.length <= 256) pass = it
        } }
        if (source == null) {
            item { Field(repeat, "再次输入密码", secret = true, enabled = !busy) { if (it.length <= 256) repeat = it } }
            item { Text(if (repeat.isNotEmpty() && repeat != pass) "两次密码不一致。" else "密码无法找回，请单独保管。每份备份上限 256 MiB，单篇正文上限 12 MiB。", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            item { Button({ create.launch("Mean-${System.currentTimeMillis()}.meanbackup") }, Modifier.fillMaxWidth().heightIn(min = 48.dp), !busy && matches) { Text("选择位置并加密") } }
        } else {
            item { Button({
                val secret = pass.toCharArray()
                pass = ""; reading = true; status = ""
                scope.launch {
                    var pending: Backup? = null
                    try {
                        withContext(Dispatchers.IO) {
                            requireNotNull(context.contentResolver.openInputStream(source)).use { input ->
                                pending = Backup.inspect(context.cacheDir, input, secret)
                            }
                        }
                        review = pending; pending = null
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { status = "无法打开备份。请检查密码、文件完整性和剩余空间。未写入文稿。" }
                    finally { secret.fill('\u0000'); pending?.close(); reading = false }
                }
            }, Modifier.fillMaxWidth().heightIn(min = 48.dp), !busy && pass.length >= 8 && pass.isNotBlank()) { Text("校验并预览") } }
            item { TextButton({ reset() }, Modifier.heightIn(min = 48.dp), !busy) { Text("取消") } }
        }
    }
}

@Composable private fun BackupPreview(value: Backup, enabled: Boolean, cancel: () -> Unit,
    restore: (Set<String>, Set<String>, Boolean, Boolean) -> Unit) {
    val ids = remember(value) { value.items.mapTo(linkedSetOf()) { it.id } }
    val names = remember(value) { value.books.associate { it.id to it.title } }
    var chosen by remember { mutableStateOf<Set<String>>(ids) }
    var sources by remember { mutableStateOf(names.keys.toSet()) }
    var history by remember { mutableStateOf(true) }
    var settings by remember { mutableStateOf(false) }
    val date = remember(value) { DateFormat.getDateTimeInstance().format(Date(value.created)) }
    LazyColumn(Modifier.fillMaxSize().testTag("backup-preview"), contentPadding = PaddingValues(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { Text("${names.size} 本书 · ${ids.size} 篇文稿", style = MaterialTheme.typography.titleLarge) }
        item { Text("$date\n新建私密副本，回收站稿件转为归档。已选章节自动保留所属书卷。可单独选择书籍资料，包含未选章节的相关笔记。") }
        item { ToggleRow("恢复历史版本", history, "容量不足时保留本机已有历史。", enabled) { history = it } }
        if (value.hasSettings) item { ToggleRow("应用写作设置与快捷栏", settings, "替换当前写作偏好，保留本机连接和隐私设置。", enabled) { settings = it } }
        item { Button({ restore(chosen, sources, history, settings) }, Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled && (chosen.isNotEmpty() || sources.isNotEmpty() || settings)) { Text("确认恢复 · ${chosen.size} 篇 · ${sources.size} 本资料") } }
        item { Row { TextButton(cancel, enabled = enabled) { Text("取消") }
            TextButton({ chosen = ids; sources = names.keys }, enabled = enabled) { Text("全选") }
            TextButton({ chosen = emptySet(); sources = emptySet(); settings = false }, enabled = enabled) { Text("清空选择") }
        } }
        items(value.books, key = { "book-${it.id}" }) { b ->
            ToggleRow(b.title, b.id in sources, "${b.volumes.size} 卷 · ${b.notes.size} 条资料", enabled) { sources = if (it) sources + b.id else sources - b.id }
        }
        item { HorizontalDivider() }
        items(value.items, key = { it.id }) { d ->
            ToggleRow(d.title, d.id in chosen, listOfNotNull(names[d.book], "${d.length} 字符", "${d.versions} 个历史版本").joinToString(" · "), enabled) {
                chosen = if (it) chosen + d.id else chosen - d.id
            }
        }
    }
}
