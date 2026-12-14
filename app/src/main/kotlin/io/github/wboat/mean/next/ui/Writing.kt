package io.github.wboat.mean.next.ui

import android.animation.ValueAnimator
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import io.github.wboat.mean.next.editor.PaperEdit
import io.github.wboat.mean.next.text.Manuscript
import io.github.wboat.mean.next.text.Patch
import java.time.LocalDate

private class PaperHost {
    var view: PaperEdit? = null
    var manual = false
    var x by mutableFloatStateOf(0f)
    var top by mutableFloatStateOf(0f)
    var bottom by mutableFloatStateOf(0f)
    var hideTools by mutableStateOf(false)
    var scroll = 0
}

@Composable internal fun Writing(s: Studio, m: Manuscript) {
    val host = remember(m) { PaperHost() }
    val colors = MaterialTheme.colorScheme
    val p = s.prefs
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    val density = LocalDensity.current
    val ime = WindowInsets.ime.getBottom(density) > 0
    val windowHeight = with(density) { LocalWindowInfo.current.containerSize.height.toDp() }
    val export = rememberLauncherForActivityResult(CreateDocument("text/plain"), s::exportTo)
    fun current() = host.view?.takeIf { s.book === m && s.route == Route.PAPER && it.isAttachedToWindow }
    fun ready(): PaperEdit? {
        val view = current() ?: return null
        if (view.composing || view.length() != m.length) { s.message = "请先完成当前输入。"; return null }
        return view
    }
    fun ask(rewrite: Boolean, typed: Boolean = false) {
        val view = ready() ?: return
        if (view.selectionStart >= 0 && view.selectionEnd >= 0) s.select(view.selectionStart, view.selectionEnd)
        s.ask(rewrite, typed)
    }
    fun applyPatch(patch: Patch) {
        val view = current() ?: return
        if (view.length() + patch.inserted.length - patch.removed != m.length) {
            view.load(m.snapshot(), m.start, m.end)
        } else view.patch(patch.at, patch.removed, patch.inserted, patch.start, patch.end)
        view.focusForWriting()
        view.post { if (view === current() && view.selectionEnd >= 0) view.bringPointIntoView(view.selectionEnd) }
    }
    fun commit(action: () -> Patch?) {
        if (ready() != null) action()?.let(::applyPatch)
    }
    fun adopt(q: Question) {
        if (ready() == null) return
        if (s.inlineVisible && q.chosen.codePointCount(0, q.chosen.length) > 80) { s.detail(q); return }
        s.protectAndAdopt(q, ::applyPatch)
    }
    fun partner() { keyboard?.hide(); s.partner() }
    fun watch() {
        s.pause { current()?.let { it.isFocused && it.hasWindowFocus() && !it.composing && it.allowsCompanion() } == true }
    }
    val q = s.question
    val expanded = s.expanded && q != null
    val inline = s.inlineVisible && q != null
    val compact = windowHeight < 520.dp
    val headerVisible = !host.hideTools || ime || q != null || s.saving == SaveState.FAILED
    BoxWithConstraints(Modifier.fillMaxSize().onPreviewKeyEvent { e ->
        if (!e.isAltPressed || e.type != KeyEventType.KeyDown || s.blocked || current()?.composing == true) false
        else when {
            e.key == Key.J && q == null -> { ask(false); true }
            e.key == Key.H && !expanded && !inline -> { s.library(); true }
            q != null && q.complete && e.key == Key.DirectionRight -> { adopt(q); true }
            q != null && q.complete && e.key == Key.DirectionLeft -> { s.again(q); true }
            q != null && q.complete && e.key == Key.Enter -> { s.follow(q); true }
            q != null && e.key == Key.DirectionDown -> { s.skip(q); true }
            else -> false
        }
    }) {
        val horizontal = when { maxWidth < 360.dp -> 16.dp; maxWidth > 580.dp -> 44.dp; else -> 22.dp }
        val room = maxHeight
        val tight = room < 310.dp
        // Resolve the baseline against the whole screen, independently of the height of the answer.
        val top = if (compact || tight) 4.dp else (windowHeight * .064f).coerceIn(20.dp, 60.dp)
        val maxPanel = when { tight -> (room - 44.dp).coerceAtLeast(110.dp); ime -> room * .74f; else -> room * .62f }
        Column(Modifier.fillMaxSize()) {
            if (!(tight && (inline || expanded))) {
                Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 7.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { keyboard?.hide(); s.library() }, enabled = !s.blocked) {
                        Glyph(Mark.BOOK, colors.onSurface, Modifier.size(19.dp))
                        Spacer(Modifier.width(7.dp))
                        Text("文稿", fontSize = 15.sp, color = colors.onSurface)
                    }
                    Spacer(Modifier.weight(1f))
                    if (headerVisible) {
                        if (s.canUndo) IconAction(Mark.UNDO, "撤销", !s.blocked) { commit(s::undo) }
                        if (s.canRedo) IconAction(Mark.REDO, "重做", !s.blocked) { commit(s::redo) }
                        if (s.saving != SaveState.BLANK) IconAction(Mark.EXPORT, "导出正文", !s.blocked) {
                            if (s.stageExport()) runCatching { export.launch("Mean-${LocalDate.now()}.txt") }
                                .onFailure { s.exportTo(null); s.message = "无法打开文件选择器。" }
                        }
                    }
                    IconAction(Mark.MOON, "我的伙伴", !s.blocked, ::partner)
                }
            }
            if (s.saving == SaveState.FAILED) Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text("未保存，请勿关闭文稿。", Modifier.weight(1f), color = colors.error, fontSize = 14.sp)
                TextButton(onClick = s::flush) { Text("重试") }
            }
            BoxWithConstraints(Modifier.fillMaxWidth().weight(1f).padding(horizontal = horizontal)) {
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
                                s.viewport = viewport()
                                if (scrollY < host.scroll || scrollY == 0) host.hideTools = false
                                host.scroll = scrollY
                            }
                        }
                        onScrollStart = { s.moved(); host.hideTools = true }
                        requestRewrite = { ask(true) }
                        wakeRequested = { ask(false, typed = true) }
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
                    }, update = { view ->
                        view.literalAt = p.literalAt || s.blocked || !m.hasCompleteUtf16 || kotlin.math.abs(m.start - m.end) > 16384
                        view.appearance(colors.onSurface.toArgb(), colors.surface.toArgb(), colors.primary.toArgb(),
                            p.size, p.spacing, p.breathe, p.motion, p.serif)
                        view.paragraphGap(p.gap)
                    })
                if (inline && q != null) {
                    val after = with(density) { host.bottom.toDp() } + head
                    val start = with(density) { host.top.toDp() } + head
                    val emptyLine = q.target.end == m.length && (m.length == 0 || m.slice(m.length - 1, m.length) == "\n")
                    val y = if (emptyLine && !q.running && !q.complete) start else after
                    val available = maxHeight - y
                    val safe = q.target.end == m.length && y >= 0.dp && available >= (if (q.auto && !q.complete) 52.dp else 110.dp)
                    if (safe) {
                        q.originX = host.x
                        q.originY = with(density) { (start - y).toPx() }
                        Inline(s, q, { adopt(q) }, { commit { s.keep(q, true) } }, { commit { s.keep(q, false) } },
                            Modifier.offset(y = y).heightIn(max = available).background(colors.surface))
                    } else if (q.auto || q.running || q.complete) {
                        TextButton(onClick = { s.detail(q) }, modifier = Modifier.align(Alignment.CenterEnd)
                            .background(colors.surface, CircleShape)) { PartnerPen(false); Text(" 查看") }
                    } else LaunchedEffect(q, safe) { s.detail(q) }
                } else if (!expanded && !s.typing && !s.privatePaper && q == null && (s.presence || s.quietAck || p.mode == 2 && !ime)) {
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
            if (expanded && q != null) {
                val animate = p.motion && !ime && ValueAnimator.areAnimatorsEnabled()
                val entry = remember { Animatable(if (animate) 0f else 1f) }
                LaunchedEffect(animate) {
                    if (animate) entry.animateTo(1f, tween(230, easing = LinearOutSlowInEasing)) else entry.snapTo(1f)
                }
                Box(Modifier.fillMaxWidth().heightIn(max = maxPanel).graphicsLayer {
                    translationY = 14.dp.toPx() * (1f - entry.value)
                    alpha = (entry.value * 1.5f).coerceAtMost(1f)
                }) {
                    Assistant(s, q, { adopt(q) }, close = {
                        focus.clearFocus(); keyboard?.hide(); s.dismissQuestion()
                    }, collapse = { focus.clearFocus(); keyboard?.hide(); s.back() },
                        onLiteral = { commit { s.keep(q, true) } }, onKeep = { commit { s.keep(q, false) } })
                }
            } else if (!inline) {
                PaperStrip(s, ime, onSymbol = { symbol -> commit { s.insertSymbol(symbol) } },
                    ask = { ask(false, typed = false) }, rewrite = { ask(true) })
            }
        }
    }
}

@Composable private fun PaperStrip(s: Studio, ime: Boolean, onSymbol: (String) -> Unit,
                                     ask: () -> Unit, rewrite: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val q = s.question
    val p = s.prefs
    HorizontalDivider(Modifier.padding(horizontal = 20.dp), color = colors.outlineVariant)
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (p.strip && ime) {
            val symbols = if (s.hasSelection) listOf("“”", "《》") else
                (s.suggestions + listOf("“”", "《》", "——", "……", "「」", "（）")).distinct()
            Row(Modifier.weight(1f).horizontalScroll(rememberScrollState())) {
                symbols.forEach { symbol ->
                    Box(Modifier.size(48.dp).clip(CircleShape).testTag("symbol-$symbol")
                        .clickable(enabled = !s.blocked, role = Role.Button) { onSymbol(symbol) }, contentAlignment = Alignment.Center) {
                        Text(symbol, fontSize = 18.sp, color = if (symbol in s.suggestions) colors.primary else colors.onSurface)
                    }
                }
            }
        }
        TextButton(onClick = { if (q == null || q.stale) ask() else s.reopen() }, enabled = !s.blocked,
            modifier = Modifier.testTag("ask")) {
            PartnerPen(q?.running == true && p.motion && p.breathe)
            Spacer(Modifier.width(8.dp))
            Text(when {
                q?.running == true -> "正在回答"
                q != null && !q.stale -> "继续查看"
                s.hasSelection -> "提问"
                p.literalAt -> "问伙伴"
                else -> "@ 问伙伴"
            }, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (!ime || !p.strip) Spacer(Modifier.weight(1f))
        when {
            s.hasSelection -> TextButton(onClick = rewrite, enabled = !s.blocked) { Text("改写", fontSize = 15.sp) }
            q != null && !q.stale -> IconAction(Mark.CLOSE, "放弃这次提问", onClick = s::dismissQuestion)
            !ime || !p.strip -> Text(when {
                s.privatePaper -> "本篇私密"
                p.mode == 0 -> "独处"
                s.quiet -> "静静陪伴"
                else -> when (s.saving) {
                    SaveState.BLANK -> ""
                    SaveState.EDITED -> "编辑中"
                    SaveState.WRITING -> "保存中"
                    SaveState.SAVED -> "已存本机"
                    SaveState.FAILED -> "未保存"
                }
            }, Modifier.padding(end = 12.dp), color = colors.onSurfaceVariant, fontSize = 13.sp)
        }
    }
}
