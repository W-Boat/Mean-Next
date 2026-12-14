package io.github.wboat.mean.next.ui

import android.view.inputmethod.InputMethodManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.doOnPreDraw
import io.github.wboat.mean.next.editor.PaperEdit
import io.github.wboat.mean.next.settings.InlineConnection
import io.github.wboat.mean.next.text.Manuscript
import io.github.wboat.mean.next.text.Patch
import io.github.wboat.mean.next.tools.WritingTools
import java.time.LocalDate
import kotlin.math.roundToInt

private class PaperHost {
    var view: PaperEdit? = null
    var manual = false
    var x = 0f
    var top by mutableFloatStateOf(0f)
    var bottom by mutableFloatStateOf(0f)
    var hideTools by mutableStateOf(false)
    var scroll = 0
    var active = false
}

@Composable internal fun Writing(s: Studio, m: Manuscript) {
    val host = remember(m) { PaperHost() }
    val colors = MaterialTheme.colorScheme
    val p = s.prefs
    val keyboard = LocalSoftwareKeyboardController.current
    val density = LocalDensity.current
    val ime = WindowInsets.ime.getBottom(density) > 0
    val shown by rememberUpdatedState(ime)
    val windowHeight = with(density) { LocalWindowInfo.current.containerSize.height.toDp() }
    val export = rememberLauncherForActivityResult(CreateDocument("text/plain"), s::exportTo)
    val markdown = rememberLauncherForActivityResult(CreateDocument("text/markdown"), s::exportTo)
    var choosing by remember(m) { mutableStateOf(false) }
    fun current() = host.view?.takeIf { s.book === m && s.route == Route.PAPER && it.isAttachedToWindow }
    fun setKeyboardVisible(show: Boolean) {
        val view = current() ?: return
        if (show) {
            if (s.inlineVisible && view.rootView.findFocus() != null && !view.isFocused) keyboard?.show()
            else view.focusForWriting()
        } else {
            s.question?.let(s::pauseChat)
            keyboard?.hide()
            view.context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(view.windowToken, 0)
        }
    }
    fun ready(): PaperEdit? {
        val view = current() ?: return null
        if (!view.composing) view.flushHash()
        if (view.composing || view.length() != m.length) { s.message = "请先完成当前输入。"; return null }
        return view
    }
    fun ask(rewrite: Boolean, typed: Boolean = false, quick: Boolean = false) {
        val view = ready() ?: return
        if (view.selectionStart >= 0 && view.selectionEnd >= 0) s.select(view.selectionStart, view.selectionEnd)
        choosing = false
        s.toolsOpen = false
        s.ask(rewrite, typed, inline = true, quick = quick)
    }
    fun applyPatch(patch: Patch) {
        val view = current() ?: return
        view.spacingBelow(0, 0)
        if (view.length() + patch.inserted.length - patch.removed != m.length) {
            view.load(m.snapshot(), m.start, m.end)
        } else view.patch(patch.at, patch.removed, patch.inserted, patch.start, patch.end)
        view.refreshStyle(m.ink)
        if (!s.inlineVisible) {
            if (shown) view.focusForWriting() else view.requestFocus()
            view.post { if (view === current() && view.selectionEnd >= 0) view.bringPointIntoView(view.selectionEnd) }
        }
    }
    fun commit(action: () -> Patch?) { if (ready() != null) action()?.let(::applyPatch) }
    fun adopt(q: Question, turn: Int = -1) {
        if (ready() != null) s.protectAndAdopt(q, turn, ::applyPatch)
    }
    fun watch() {
        s.pause { current()?.let { it.isFocused && it.hasWindowFocus() && !it.composing && it.allowsCompanion() && !s.toolsOpen } == true }
    }
    fun partner() { setKeyboardVisible(false); s.partner() }
    fun writeFile(md: Boolean) {
        choosing = false
        current()?.flushHash()
        if (s.stageExport()) runCatching {
            (if (md) markdown else export).launch("Mean-${LocalDate.now()}." + if (md) "md" else "txt")
        }.onFailure { s.exportTo(null); s.message = "无法打开文件选择器。" }
    }
    val q = s.question
    val inline = s.inlineVisible && q != null
    val headerVisible = !host.hideTools || ime || inline || s.saving == SaveState.FAILED
    BackHandler(choosing || s.toolsOpen && !inline) { choosing = false; s.toolsOpen = false }
    LaunchedEffect(inline, q, q?.running, q?.complete, s.connecting) {
        val view = current() ?: return@LaunchedEffect
        if (!inline) {
            view.spacingBelow(0, 0)
            if (host.active && !view.isFocused) view.requestFocus()
        } else {
            choosing = false
            s.toolsOpen = false
            if (!s.connecting && (q?.running == true || q?.complete == true) && !view.isFocused) view.requestFocus()
        }
        host.active = inline
    }
    BoxWithConstraints(Modifier.fillMaxSize().onPreviewKeyEvent { e ->
        if (!e.isAltPressed || e.type != KeyEventType.KeyDown || s.blocked || current()?.composing == true || s.connecting) false
        else when {
            e.key == Key.J && !inline -> { ask(false); true }
            e.key == Key.H && !inline -> { s.library(); true }
            q != null && q.complete && !q.running && e.key == Key.DirectionRight -> { adopt(q); true }
            q != null && q.complete && e.key == Key.DirectionLeft -> { s.skip(q); true }
            q != null && q.complete && e.key == Key.Enter -> { s.follow(q); true }
            q != null && e.key == Key.DirectionDown -> { s.skip(q); true }
            else -> false
        }
    }) {
        val horizontal = when { maxWidth < 360.dp -> 16.dp; maxWidth > 580.dp -> 44.dp; else -> 22.dp }
        val room = maxHeight
        val tight = room < 310.dp
        val top = if (windowHeight < 520.dp || tight) 4.dp else (windowHeight * .064f).coerceIn(20.dp, 60.dp)
        Column(Modifier.fillMaxSize()) {
            if (!(tight && (inline || ime || s.toolsOpen))) {
                Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 7.dp)
                    .keyboardGesture(::setKeyboardVisible), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { setKeyboardVisible(false); s.library() }, enabled = !s.blocked) {
                        Glyph(Mark.BOOK, colors.onSurface, Modifier.size(19.dp)); Spacer(Modifier.width(7.dp))
                        Text("文稿", fontSize = 15.sp, color = colors.onSurface)
                    }
                    Spacer(Modifier.weight(1f))
                    if (inline) {
                        if (ime) TextButton(onClick = { setKeyboardVisible(false) }) { Text("收键盘") }
                        if (s.connecting || q?.complete == true || q?.running == true)
                            IconAction(Mark.CLOSE, "结束对话", !s.blocked) { s.dismissQuestion() }
                    } else {
                        if (headerVisible) {
                            if (s.canUndo) IconAction(Mark.UNDO, "撤销", !s.blocked) { commit(s::undo) }
                            if (s.canRedo) IconAction(Mark.REDO, "重做", !s.blocked) { commit(s::redo) }
                            if (s.saving != SaveState.BLANK) IconAction(Mark.EXPORT, "导出正文", !s.blocked) { choosing = !choosing }
                        }
                        IconAction(Mark.MOON, "我的伙伴", !s.blocked, ::partner)
                    }
                }
            }
            if (choosing && !inline) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = horizontal),
                verticalAlignment = Alignment.CenterVertically) {
                Text("仅导出正文", color = colors.onSurfaceVariant, fontSize = 13.sp)
                TextButton(onClick = { writeFile(true) }) { Text("Markdown") }
                TextButton(onClick = { writeFile(false) }) { Text("TXT") }
                TextButton(onClick = { choosing = false }) { Text("取消") }
            }
            if (s.saving == SaveState.FAILED) Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text("未保存，请勿关闭文稿。", Modifier.weight(1f), color = colors.error, fontSize = 14.sp)
                TextButton(onClick = s::flush) { Text("重试") }
            }
            Box(Modifier.fillMaxWidth().weight(1f)) {
                Box(Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(horizontal).keyboardGesture(::setKeyboardVisible))
                BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = horizontal).clipToBounds()) {
                    val head = minOf(top, (maxHeight - 50.dp).coerceAtLeast(0.dp))
                    AndroidView(factory = { ctx ->
                        PaperEdit(ctx).apply {
                            host.view = this
                            load(m.snapshot(), m.start, m.end)
                            restoreViewport(s.viewport.first, s.viewport.second)
                            manualInput = { host.manual = it }
                            boundary = m::boundary
                            changed = { at, removed, inserted ->
                                if (s.book === m && host.view === this) {
                                    val hand = host.manual
                                    s.edit(at, removed, inserted, hand)
                                    refreshStyle(m.ink)
                                    host.hideTools = false
                                    if (hand && !composing) watch()
                                }
                            }
                            selected = { a, b -> if (s.book === m && host.view === this) s.select(a, b) }
                            compositionChanged = { active ->
                                if (s.book === m && host.view === this) {
                                    s.composition(active)
                                    if (!active && host.manual) watch()
                                }
                            }
                            onAnchor = { x, y, bottom ->
                                if (host.view === this && s.book === m) {
                                    host.x = x; host.top = y; host.bottom = bottom
                                    if (!s.inlineVisible) s.viewport = viewport()
                                    if (scrollY < host.scroll || scrollY == 0) host.hideTools = false
                                    host.scroll = scrollY
                                }
                            }
                            onScrollStart = { s.moved(); host.hideTools = true }
                            requestRewrite = { ask(true) }
                            wakeRequested = { ask(false, typed = true) }
                            hashRequested = { ask(false, quick = true) }
                            keyboardSwipe = ::setKeyboardVisible
                            handoffText = { value ->
                                val pending = s.question
                                if (pending == null || !pending.literal.startsWith("@") || pending.running || pending.complete ||
                                    s.connecting || !s.inlineVisible || pending.input.length + value.length > 4096) false
                                else {
                                    if (value == "\n") s.send(pending) else s.changeInput(pending, pending.input + value)
                                    true
                                }
                            }
                            dragAction = { item -> when (item) {
                                "复制" -> { onTextContextMenuItem(android.R.id.copy); Unit }
                                "改写" -> ask(true)
                                "提问" -> ask(false)
                                "续写" -> { ask(false); s.question?.let { it.kind = "续写"; it.input = "沿着这段话继续写。" } }
                            } }
                            askRequested = { ask(false) }
                            undoRequested = { commit(s::undo) }
                            redoRequested = { commit(s::redo) }
                        }
                    }, modifier = Modifier.fillMaxSize().padding(top = head, bottom = 4.dp).testTag("paper")
                        .onFocusChanged { if (!it.hasFocus) s.cancelPause() },
                        onReset = null, onRelease = { view ->
                            if (host.view === view) host.view = null
                            if (s.book === m) { s.composition(false); s.cancelPause() }
                            view.changed = { _, _, _ -> }; view.selected = { _, _ -> }; view.compositionChanged = {}
                            view.onAnchor = { _, _, _ -> }; view.requestRewrite = {}; view.undoRequested = {}
                            view.redoRequested = {}; view.wakeRequested = {}; view.askRequested = {}
                            view.hashRequested = {}; view.dragAction = {}; view.keyboardSwipe = {}; view.handoffText = { false }
                        }, update = { view ->
                            val unavailable = s.blocked || !m.hasCompleteUtf16 || kotlin.math.abs(m.start - m.end) > 16384
                            view.literalAt = p.literalAt || unavailable
                            view.literalHash = p.literalHash || unavailable
                            view.appearance(colors.onSurface.toArgb(), colors.surface.toArgb(), colors.primary.toArgb(),
                                p.size, p.spacing, p.breathe, p.motion, p.serif)
                            view.paragraphGap(p.gap)
                            view.renderStyle(p.markdown, s.marks, colors.primary.toArgb(), colors.onSurfaceVariant.toArgb())
                        })
                    if (inline && q != null) key(q) {
                        // The native line reserves the measured height. No synthetic character enters Editable.
                        val headPx = with(density) { head.roundToPx() }
                        val container = constraints.maxHeight
                        val maxInk = (maxHeight - head - (if (tight) 30.dp else 52.dp)).coerceAtLeast(1.dp)
                        var height by remember { mutableIntStateOf(0) }
                        SideEffect { q.originX = host.x; q.originY = host.top - host.bottom }
                        LaunchedEffect(height, container, headPx, s.connecting) {
                            val view = current() ?: return@LaunchedEffect
                            if (height <= 0) return@LaunchedEffect
                            view.spacingBelow(q.target.end, height)
                            view.doOnPreDraw {
                                if (current() === view && s.question === q && s.inlineVisible) {
                                    val bottom = host.bottom.roundToInt()
                                    val shift = bottom + headPx + height - container + 4
                                    if (shift > 0) view.scrollBy(0, shift.coerceAtMost(bottom.coerceAtLeast(0)))
                                    else if (host.top < 0) view.scrollBy(0, host.top.roundToInt().coerceAtLeast(-view.scrollY))
                                }
                            }
                        }
                        val line = Modifier.offset { IntOffset(0, headPx + host.bottom.roundToInt()) }
                            .fillMaxWidth().heightIn(max = maxInk).onSizeChanged { height = it.height }.background(colors.surface)
                        if (s.connecting) Column(line.verticalScroll(rememberScrollState()).testTag("inline-connection")) {
                            InlineConnection(p, s.blocked, s::savePrefs, s::closeConnection)
                        } else Inline(s, q, { adopt(q) }, { commit { s.keep(q, true) } },
                            { commit { s.keep(q, false) } }, line, onSaveTurn = { adopt(q, it) })
                    } else if (!s.typing && !s.privatePaper && q == null && (s.presence || s.quietAck || p.mode == 2 && !ime)) {
                        val after = with(density) { host.bottom.toDp() } + head
                        if (after >= 0.dp && after + 48.dp <= maxHeight && m.end == m.length && !s.hasSelection) {
                            Row(Modifier.offset(y = after).sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                .semantics { contentDescription = "${p.person}，查看陪伴方式" }
                                .combinedClickable(role = Role.Button, onClick = ::partner, onLongClickLabel = "切换安静陪伴",
                                    onLongClick = s::toggleQuiet), verticalAlignment = Alignment.CenterVertically) {
                                PartnerPen(p.motion && p.breathe)
                                if (s.quietAck) Text("好。", Modifier.padding(start = 9.dp), color = colors.primary, style = passageStyle(s))
                            }
                        }
                    }
                }
            }
            if (!inline) WritingTools(s, ::current, ime, s.toolsOpen, { s.toolsOpen = !s.toolsOpen }, ::applyPatch,
                { rewrite -> if (q != null && !q.stale && !rewrite) s.reopen() else ask(rewrite) }, ::setKeyboardVisible,
                Modifier.heightIn(max = (room - if (tight) 44.dp else 138.dp).coerceIn(52.dp, 338.dp))
                    .keyboardGesture(::setKeyboardVisible, firstRowOnly = true))
        }
    }
}
