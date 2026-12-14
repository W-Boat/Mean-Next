package io.github.wboat.mean.next.ui

import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.lifecycle.ViewModelProvider
import io.github.wboat.mean.next.editor.PaperEdit
import io.github.wboat.mean.next.settings.Settings
import io.github.wboat.mean.next.text.Manuscript
import io.github.wboat.mean.next.text.Patch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

class MainActivity : ComponentActivity() {
    private val studio by lazy { ViewModelProvider(this)[Studio::class.java] }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val dark = studio.prefs.dark
            SideEffect {
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !dark
                    isAppearanceLightNavigationBars = !dark
                }
            }
            NextTheme(dark) { App(studio) }
        }
    }

    override fun onPause() {
        studio.flush()
        super.onPause()
    }

    override fun onStop() {
        if (!isChangingConfigurations) studio.question?.stop()
        studio.background()
        super.onStop()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_ESCAPE && onBackPressedDispatcher.hasEnabledCallbacks()) {
            if (event.repeatCount == 0) onBackPressedDispatcher.onBackPressed()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }
}

@Composable internal fun App(s: Studio) {
    val colors = MaterialTheme.colorScheme
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    fun leave() {
        focus.clearFocus()
        keyboard?.hide()
        s.back()
    }
    var confirmLeave by remember { mutableStateOf(false) }
    val activity = androidx.activity.compose.LocalActivity.current
    BackHandler(s.blocked || s.route != Route.PAPER || s.expanded || s.saving == SaveState.FAILED) {
        if (!s.blocked && s.route == Route.PAPER && !s.expanded && s.saving == SaveState.FAILED) confirmLeave = true
        else if (!s.blocked) leave()
    }
    if (confirmLeave) AlertDialog(onDismissRequest = { confirmLeave = false },
        title = { Text("还有内容未保存") }, text = { Text("退出可能丢失最近的修改。请先重试，或用右上角的导出保留正文。") },
        confirmButton = { TextButton(onClick = { confirmLeave = false; s.flush() }) { Text("重试保存") } },
        dismissButton = { TextButton(onClick = { confirmLeave = false; activity?.finish() }) { Text("仍然退出") } })
    Surface(Modifier.fillMaxSize(), color = colors.surface) {
        Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 720.dp).fillMaxSize()) {
                if (s.message.isNotBlank()) Row(Modifier.fillMaxWidth().background(colors.surfaceVariant)
                    .padding(start = 20.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(s.message, Modifier.weight(1f), fontSize = 14.sp)
                    IconAction(Mark.CLOSE, "关闭提示") { s.message = "" }
                }
                val m = s.book
                if (m == null) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        if (s.blocked) CircularProgressIndicator(Modifier.size(26.dp), strokeWidth = 2.dp)
                        else Button(onClick = s::restore) { Text("重新读取文稿") }
                    }
                } else when (s.route) {
                    Route.PAPER -> key(m.id) { Writing(s, m) }
                    Route.LIBRARY -> Library(s, ::leave)
                    Route.SETTINGS, Route.CONNECTION -> Settings(s.prefs, s.route == Route.CONNECTION, s.blocked,
                        { value -> focus.clearFocus(); keyboard?.hide(); s.savePrefs(value) }, ::leave)
                }
            }
        }
    }
}

private class NativeHost { var view: PaperEdit? = null }

@Composable private fun Writing(s: Studio, m: Manuscript) {
    val host = remember(m) { NativeHost() }
    val colors = MaterialTheme.colorScheme
    val p = s.prefs
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    val export = rememberLauncherForActivityResult(CreateDocument("text/plain"), s::exportTo)
    fun ask(rewrite: Boolean) {
        val view = host.view ?: return
        if (view.composing) { s.message = "请先完成当前输入。"; return }
        s.select(view.selectionStart, view.selectionEnd)
        s.ask(rewrite)
    }
    fun commit(action: () -> Patch?) {
        val view = host.view ?: return
        if (view.composing || view.length() != m.length) { s.message = "请先完成当前输入。"; return }
        val patch = action() ?: return
        view.patch(patch.at, patch.removed, patch.inserted, patch.start, patch.end)
        view.focusForWriting()
        view.post { if (host.view === view && view.selectionEnd >= 0) view.bringPointIntoView(view.selectionEnd) }
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { keyboard?.hide(); s.library() }, enabled = !s.blocked) {
                Glyph(Mark.BOOK, colors.onSurface, Modifier.size(19.dp))
                Spacer(Modifier.width(7.dp))
                Text("文稿", fontSize = 15.sp, color = colors.onSurface)
            }
            Spacer(Modifier.weight(1f))
            IconAction(Mark.UNDO, "撤销", s.canUndo && !s.blocked) { commit(s::undo) }
            IconAction(Mark.EXPORT, "导出正文", !s.blocked) {
                if (s.stageExport()) runCatching { export.launch("Mean-${java.time.LocalDate.now()}.txt") }
                    .onFailure { s.exportTo(null); s.message = "无法打开文件选择器。" }
            }
        }
        if (s.saving == SaveState.FAILED) Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text("未保存，请勿关闭文稿。", Modifier.weight(1f), color = colors.error, fontSize = 14.sp)
            TextButton(onClick = s::flush) { Text("重试") }
        }
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
            val top = when { maxHeight < 230.dp -> 0.dp; maxHeight < 500.dp -> 12.dp; else -> minOf(94.dp, maxHeight * .105f) }
            val horizontal = when { maxWidth < 360.dp -> 16.dp; maxWidth > 580.dp -> 44.dp; else -> 22.dp }
            AndroidView(factory = { ctx ->
                PaperEdit(ctx).apply {
                    host.view = this
                    load(m.snapshot(), m.start, m.end)
                    changed = { at, removed, inserted -> if (s.book === m) s.edit(at, removed, inserted) }
                    selected = { a, b -> if (s.book === m) s.select(a, b) }
                    compositionChanged = { active -> if (s.book === m) s.composition(active) }
                    requestRewrite = { ask(true) }
                    undoRequested = { commit(s::undo) }
                    post { if (host.view === this && selectionEnd >= 0) bringPointIntoView(selectionEnd) }
                }
            }, modifier = Modifier.fillMaxSize().padding(start = horizontal, end = horizontal, top = top, bottom = 4.dp)
                .testTag("paper"), onReset = null, onRelease = { view ->
                if (host.view === view) host.view = null
                if (s.book === m) s.composition(false)
                view.changed = { _, _, _ -> }; view.selected = { _, _ -> }; view.compositionChanged = {}
                view.requestRewrite = {}; view.undoRequested = {}
            }, update = { view ->
                view.appearance(colors.onSurface.toArgb(), colors.surface.toArgb(), colors.primary.toArgb(),
                    p.size, p.spacing, p.breathe, p.motion, p.serif)
            })
        }
        val q = s.question
        if (s.expanded && q != null) key(q) {
            Assistant(s, q, onAdopt = { commit { s.adopt(q) } }, close = {
                focus.clearFocus(); keyboard?.hide(); s.dismissQuestion()
            }, collapse = { focus.clearFocus(); keyboard?.hide(); s.back() })
        } else {
            HorizontalDivider(Modifier.padding(horizontal = 22.dp), color = colors.outlineVariant)
            Row(Modifier.fillMaxWidth().heightIn(min = 58.dp).padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { if (q != null) s.reopen() else ask(false) }, enabled = !s.blocked) {
                    PartnerPen(q?.running == true && p.motion && p.breathe)
                    Spacer(Modifier.width(9.dp))
                    Text(when { q == null -> "问伙伴"; q.running -> "正在回答"; q.stale -> "上次提问"; else -> "继续查看" }, fontSize = 15.sp)
                }
                Spacer(Modifier.weight(1f))
                when {
                    s.hasSelection -> TextButton(onClick = { ask(true) }, enabled = !s.blocked) { Text("改写选文", fontSize = 15.sp) }
                    q != null -> IconAction(Mark.CLOSE, "放弃这次提问", onClick = s::dismissQuestion)
                    else -> Text(when (s.saving) {
                        SaveState.BLANK -> "新纸"
                        SaveState.EDITED -> "编辑中"
                        SaveState.WRITING -> "保存中"
                        SaveState.SAVED -> "已存本机"
                        SaveState.FAILED -> "未保存"
                    }, Modifier.padding(end = 10.dp), color = colors.onSurfaceVariant, fontSize = 13.sp)
                }
            }
        }
    }
}

@Composable private fun Library(s: Studio, back: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    var query by remember { mutableStateOf("") }
    val list = remember(s.heads, query) {
        val term = query.trim()
        s.heads.filter { it.title.contains(term, true) || it.preview.contains(term, true) }
    }
    val date = remember { DateTimeFormatter.ofPattern("MM/dd").withZone(ZoneId.systemDefault()) }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 7.dp).heightIn(min = 60.dp), verticalAlignment = Alignment.CenterVertically) {
            IconAction(Mark.BACK, "返回正文", onClick = back)
            Text("文稿", Modifier.weight(1f).semantics { heading() }, fontSize = 21.sp, fontWeight = FontWeight.SemiBold)
            IconAction(Mark.GEAR, "设置", !s.blocked) { s.settings(false) }
            TextButton(onClick = { s.open(null) }, enabled = !s.blocked) {
                Glyph(Mark.ADD, colors.primary, Modifier.size(18.dp)); Text("新建", fontSize = 16.sp)
            }
        }
        Column(Modifier.fillMaxWidth().weight(1f).padding(horizontal = 22.dp)) {
            Field(query, "搜索标题或摘要", Modifier.padding(top = 12.dp)) { query = it.take(128) }
            if (s.damaged > 0) Text("有 ${s.damaged} 篇文稿暂时不可读，原文件已保留。", color = colors.error,
                fontSize = 14.sp, modifier = Modifier.padding(top = 12.dp))
            SectionTitle(if (query.isBlank()) "最近写过" else "找到 ${list.size} 篇")
            LazyColumn(Modifier.weight(1f)) {
                if (list.isEmpty()) item {
                    Text(if (query.isBlank()) "从第一句话开始。写过的文稿会自动出现在这里。" else "换个词试试。",
                        color = colors.onSurfaceVariant, modifier = Modifier.padding(vertical = 16.dp))
                }
                items(list, key = { it.id }) { head ->
                    Column(Modifier.fillMaxWidth().clickable(!s.blocked, role = Role.Button) { s.open(head.id) }.padding(vertical = 17.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(head.title, Modifier.weight(1f).padding(end = 12.dp), fontSize = 17.sp, fontWeight = FontWeight.Medium,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(if (s.book?.id == head.id) "当前" else date.format(Instant.ofEpochMilli(head.updated)),
                                fontSize = 13.sp, color = if (s.book?.id == head.id) colors.primary else colors.onSurfaceVariant)
                        }
                        if (head.preview.isNotEmpty()) Text(head.preview, Modifier.padding(top = 5.dp), maxLines = 2,
                            overflow = TextOverflow.Ellipsis, fontSize = 14.sp, lineHeight = 21.sp, color = colors.onSurfaceVariant)
                    }
                    HorizontalDivider(color = colors.outlineVariant)
                }
            }
        }
    }
}
