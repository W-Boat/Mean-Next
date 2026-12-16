package io.github.wboat.mean.next.ui

import android.view.WindowInsets.Type
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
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
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.os.trace
import androidx.core.view.doOnPreDraw
import io.github.wboat.mean.next.editor.PaperEdit
import io.github.wboat.mean.next.R
import io.github.wboat.mean.next.markup.decorate
import io.github.wboat.mean.next.markup.ReadingPaper
import io.github.wboat.mean.next.settings.InlineConnection
import io.github.wboat.mean.next.store.Preferences
import io.github.wboat.mean.next.text.InkRange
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
    var restingHeight = 0
    var style: AppliedPaperStyle? = null
}

// Scoped to one native view. Input and patch callbacks still refresh ink immediately.
// Avoid rebuilding palettes and cancelling scroll effects for unrelated IME or save updates.
private class AppliedPaperStyle(
    val prefs: Preferences, val colors: ColorScheme, val density: Density, val reduced: Boolean,
    val markdown: Boolean, val paused: Boolean, val marks: List<InkRange>,
)

private fun PaperHost.syncStyle(
    editor: PaperEdit, p: Preferences, colors: ColorScheme, density: Density, reduced: Boolean,
    markdown: Boolean, paused: Boolean, marks: List<InkRange>,
) {
    val old = style
    val appearanceChanged = old == null || old.prefs !== p || old.colors !== colors || old.density != density || old.reduced != reduced
    val inputChanged = old == null || old.prefs !== p || old.markdown != markdown
    val decorationChanged = appearanceChanged || old?.paused != paused
    val styleChanged = appearanceChanged || inputChanged || old?.marks !== marks
    if (!decorationChanged && !styleChanged) return
    trace("Mean.syncPaperStyle") {
        if (appearanceChanged) editor.appearance(colors.onSurface.toArgb(), colors.surface.toArgb(), colors.primary.toArgb(),
            p.size, p.spacing, p.breathe, !reduced, p.serif, with(density) { p.size.sp.toPx() })
        if (inputChanged) editor.configureInput(p, markdown)
        if (decorationChanged) editor.decorate(p, p.focus, paused)
        if (appearanceChanged) editor.paragraphGap(if (p.rules == 0) p.gap else 0)
        if (styleChanged) editor.renderStyle(markdown, marks, colors.primary.toArgb(), colors.onSurfaceVariant.toArgb())
        style = AppliedPaperStyle(p, colors, density, reduced, markdown, paused, marks)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun Writing(s: Studio, m: Manuscript, keyboardProgress: State<Float>? = null,
                                imeInsets: WindowInsets = WindowInsets.ime) {
    val host = remember(m) { PaperHost() }
    val colors = MaterialTheme.colorScheme
    val p = s.prefs
    val keyboard = LocalSoftwareKeyboardController.current
    val density = LocalDensity.current
    val ime = WindowInsets.isImeVisible
    val reveal = keyboardProgress ?: keyboardReveal(ime)
    val target = WindowInsets.imeAnimationTarget
    val bars = WindowInsets.systemBars.union(WindowInsets.displayCutout)
    val keyboardHeight by remember(target, bars, density) { derivedStateOf {
        with(density) { (target.getBottom(this) - bars.getBottom(this)).coerceAtLeast(0).toDp() }
    } }
    val shown by rememberUpdatedState(ime)
    val windowHeight = with(density) { LocalWindowInfo.current.containerSize.height.toDp() }
    val export = rememberLauncherForActivityResult(CreateDocument("text/plain"), s::exportTo)
    val markdown = rememberLauncherForActivityResult(CreateDocument("text/markdown"), s::exportTo)
    val desk = s.desk
    val reducedMotion = !LocalMotion.current
    fun current() = host.view?.takeIf { s.book === m && s.route == Route.PAPER && it.isAttachedToWindow }
    fun setKeyboardVisible(show: Boolean) {
        val view = current() ?: return
        if (show) {
            if (s.inlineVisible && view.rootView.findFocus() != null && !view.isFocused) keyboard?.show()
            else view.focusForWriting()
        } else {
            view.cancelKeyboard()
            s.question?.let(s::pauseChat)
            // One dismissal for the whole window, including the inline instruction editor.
            view.windowInsetsController?.hide(Type.ime()) ?: keyboard?.hide()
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
        if (s.desk.isNotEmpty()) return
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
        if (!s.inlineVisible && !view.isFocused) {
            if (shown) view.focusForWriting() else view.requestFocus()
        }
    }
    DisposableEffect(m) {
        val binding = DeskHost(::current, ::applyPatch)
        s.deskHost = binding
        onDispose { if (s.deskHost === binding) s.deskHost = null }
    }
    fun commit(action: () -> Patch?) { if (ready() != null) action()?.let(::applyPatch) }
    fun adopt(q: Question, turn: Int = -1, portion: String? = null) {
        if (ready() != null) s.protectAndAdopt(q, turn, portion, ::applyPatch)
    }
    fun watch() {
        s.pause { current()?.let { it.isFocused && it.hasWindowFocus() && !it.composing && it.allowsCompanion() && !s.toolsOpen } == true }
    }
    fun partner() { setKeyboardVisible(false); s.partner() }
    fun writeFile(md: Boolean, selection: Boolean, rescue: Boolean = false) {
        s.closeDesk()
        current()?.flushHash()
        if (s.stageExport(selection, md || rescue)) runCatching {
            (if (md) markdown else export).launch("Mean-${LocalDate.now()}." + if (md) "md" else "txt")
        }.onFailure { s.exportTo(null); s.message = "无法打开文件选择器。" }
    }
    val q = s.question
    val inline = s.inlineVisible && q != null
    val docked = inline && q?.docked == true && !s.connecting
    val headerVisible = !host.hideTools || ime || inline || desk.isNotEmpty() || s.saving == SaveState.FAILED
    BackHandler(desk.isNotEmpty() || s.toolsOpen && !inline) { s.closeDesk(); s.toolsOpen = false }
    if (desk == "read") {
        val source = remember(m) { m.snapshot() }
        val first = remember(m) { s.viewport.first }
        Column(Modifier.fillMaxSize().imePadding().arrive(desk, first = true)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconAction(Mark.BACK, stringResource(R.string.desk_edit)) { s.closeDesk() }
                Text(stringResource(R.string.desk_read), Modifier.weight(1f), fontSize = 16.sp)
                IconCommand(Mark.EDIT, stringResource(R.string.desk_edit), primary = true) { s.closeDesk() }
            }
            ReadingPaper(s, source, first, s.markdown, { at ->
                s.select(at, at)
                s.viewport = at to 0
                s.closeDesk()
            }, Modifier.weight(1f).fillMaxWidth().testTag("reading")) { start, offset ->
                if (s.desk == "read" && s.book === m) s.viewport = start to offset
            }
        }
        return
    }
    LaunchedEffect(inline, q, q?.running, q?.complete, s.connecting, docked) {
        val view = current() ?: return@LaunchedEffect
        if (docked) view.spacingBelow(0, 0)
        if (!inline) {
            view.spacingBelow(0, 0)
            if (host.active && !view.isFocused) view.requestFocus()
        } else {
            s.toolsOpen = false
            if (!s.connecting && (q?.running == true || q?.complete == true) && !view.isFocused) view.requestFocus()
        }
        host.active = inline
    }
    val chapter = s.shelf.place(m.id).book.isNotEmpty()
    fun library() { setKeyboardVisible(false); s.library(page = if (chapter && !inline) "drawer" else "") }
    BoxWithConstraints(Modifier.fillMaxSize().shelfSwipe(chapter && s.shelf.edge && !inline && !s.hasSelection &&
        !s.blocked && !s.toolsOpen && desk.isEmpty() && s.route == Route.PAPER, ::library).onPreviewKeyEvent { e ->
        if (s.blocked || current()?.composing == true || s.connecting || desk.isNotEmpty()) false
        else if (!inline && s.toolShortcut?.invoke(e) == true) true
        else if (q != null && q.viewing >= 0) false
        else if (!e.isAltPressed || e.type != KeyEventType.KeyDown) false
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
        val horizontal = when { p.margin > 0 -> p.margin.dp; maxWidth < 360.dp -> 16.dp; maxWidth > 580.dp -> 44.dp; else -> 22.dp }
        val wide = maxWidth >= 360.dp && density.fontScale <= 1.5f
        // Only the layout modifier follows intermediate IME frames. Pick the toolbar, card
        // and header sizes from the final viewport once, even if the IME reverses direction.
        val available = maxHeight
        val room = (available - keyboardHeight).coerceAtLeast(0.dp)
        val tight = room < 310.dp
        val top = if (windowHeight < 520.dp || tight) 8.dp else (windowHeight * .038f).coerceIn(24.dp, 36.dp)
        LaunchedEffect(s.toolsOpen, desk, tight) {
            if (ime && tight && (s.toolsOpen || desk in listOf("more", "paste", "outline", "format"))) setKeyboardVisible(false)
        }
        Column(Modifier.fillMaxSize().windowInsetsPadding(imeInsets)) {
            val duration = if (reducedMotion || tight || ime) 0 else 165
            AnimatedVisibility(headerVisible && !(tight && (inline || ime || s.toolsOpen || desk.isNotEmpty())),
                enter = expandVertically(tween(duration, easing = Settle), expandFrom = Alignment.Top) + fadeIn(tween(duration)),
                exit = shrinkVertically(tween(duration, easing = Settle), shrinkTowards = Alignment.Top) + fadeOut(tween(duration / 2))) {
                Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 7.dp)
                    .keyboardGesture(::setKeyboardVisible), verticalAlignment = Alignment.CenterVertically) {
                    IconCommand(Mark.BOOK, if (chapter && !inline) "本书章节" else stringResource(R.string.desk_library),
                        Modifier.testTag("paper-library"), enabled = !s.blocked, onClick = ::library)
                    Spacer(Modifier.weight(1f))
                    if (inline) {
                        Box(Modifier.keyboardPart(reveal)) {
                            IconAction(Mark.HIDE_KEYBOARD, stringResource(R.string.desk_hide_keyboard)) { setKeyboardVisible(false) }
                        }
                        if (!docked && (s.connecting || q?.complete == true || q?.running == true))
                            IconAction(Mark.CLOSE, stringResource(R.string.desk_end_conversation), !s.blocked) { s.dismissQuestion() }
                    } else {
                        val enabled = !s.blocked && !s.deskBusy
                        Row(if (p.strip && p.toolRows > 0 && desk.isEmpty()) Modifier.keyboardPart(reveal, incoming = false) else Modifier) {
                            IconAction(Mark.UNDO, stringResource(R.string.desk_undo), enabled && s.canUndo) { commit(s::undo) }
                            if (wide) IconAction(Mark.REDO, stringResource(R.string.desk_redo), enabled && s.canRedo) { commit(s::redo) }
                        }
                        if (wide) IconAction(Mark.PARTNER, stringResource(R.string.desk_partner), enabled) { s.closeDesk(); partner() }
                        IconAction(Mark.MORE, stringResource(R.string.desk_more), enabled) {
                            if (desk.isNotEmpty()) s.closeDesk() else if (ready() != null) s.openDesk("more")
                        }
                    }
                }
            }
            if (s.saving == SaveState.FAILED) Row(Modifier.fillMaxWidth().testTag("rescue").padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.desk_failure), Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite }, color = colors.error, fontSize = 15.sp)
                IconAction(Mark.RETRY, stringResource(R.string.desk_retry), onClick = s::flush)
                IconAction(Mark.COPY, stringResource(R.string.desk_copy)) { s.copyText(full = true) }
                IconAction(Mark.EXPORT, stringResource(R.string.desk_save_as)) { writeFile(false, false, rescue = true) }
            } else if (s.saving != SaveState.BLANK && m.length == 0 && !s.typing && !inline && desk.isEmpty()) {
                IconCommand(Mark.HISTORY, stringResource(R.string.desk_blank_history)) { setKeyboardVisible(false); s.library(true) }
            }
            Box(Modifier.fillMaxWidth().weight(1f)) {
                Box(Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(horizontal).keyboardGesture(::setKeyboardVisible))
                var actualHeight by remember { mutableIntStateOf(Int.MAX_VALUE) }
                val head by remember(top, density) { derivedStateOf {
                    minOf(top, with(density) { (actualHeight.toDp() - 50.dp).coerceAtLeast(0.dp) })
                } }
                Box(Modifier.fillMaxSize().padding(horizontal = horizontal).clipToBounds()
                    .onSizeChanged { actualHeight = it.height }) {
                    AndroidView(factory = { ctx ->
                        trace("Mean.createEditor") { PaperEdit(ctx, s.pageFont.takeIf { p.serif }) }.apply {
                            host.view = this
                            host.style = null
                            applyInput = { at, until, value, a, b ->
                                if (current() !== this || s.deskBusy) false else {
                                    val patch = s.replace(at, until, value, a, b)
                                    if (patch != null) applyPatch(patch)
                                    patch != null
                                }
                            }
                            onCopy = { if (current() === this && hasSelection()) s.copyText(); true }
                            onCut = {
                                if (current() === this && hasSelection() && s.hasSelection && !s.typing && !s.deskBusy && !s.blocked &&
                                    !s.inlineVisible && s.copyText(verbatim = true)) {
                                    val a = minOf(m.start, m.end)
                                    s.replace(a, maxOf(m.start, m.end), "", a, a)?.let(::applyPatch)
                                }
                                true
                            }
                            onPaste = { s.pasteText(it) }
                            templateNext = { s.templateNext?.invoke() == true }
                            trace("Mean.loadEditor") {
                                load(m.snapshot(), m.start, m.end)
                                restoreViewport(s.viewport.first, s.viewport.second)
                            }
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
                                    s.deskHost?.refresh()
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
                                "copy" -> { onTextContextMenuItem(android.R.id.copy); Unit }
                                "rewrite" -> ask(true)
                                "ask" -> ask(false)
                                "continue" -> { ask(false); s.question?.let { it.kind = "续写"; it.input = "沿着这段话继续写。" } }
                            } }
                            askRequested = { ask(false) }
                            undoRequested = { commit(s::undo) }
                            redoRequested = { commit(s::redo) }
                        }
                    }, modifier = Modifier.fillMaxSize().padding(top = head, bottom = 4.dp)
                        .layout { child, bounds ->
                            // When the whole draft fits, clip the changing viewport over one measured
                            // EditText. Long or scrolled drafts keep native caret and selection tracking.
                            val view = host.view
                            val fraction = reveal.value
                            val plain = !inline && desk.isEmpty() && !s.toolsOpen
                            if (plain && fraction == 0f) host.restingHeight = bounds.maxHeight
                            val moving = plain && fraction > 0f && fraction < 1f
                            // TextView.totalPaddingBottom includes all unused vertical space for
                            // Gravity.TOP. Counting it makes even an empty page fail on the first inset.
                            val fits = moving && view != null && view.scrollY == 0 && !view.hasSelection() &&
                                (view.layout?.height ?: Int.MAX_VALUE) <= bounds.maxHeight - view.compoundPaddingTop - view.compoundPaddingBottom
                            // Reuse the actual measured paper, excluding the header, strip and margins.
                            val height = if (fits) maxOf(bounds.maxHeight, host.restingHeight.coerceAtMost(available.roundToPx()))
                                else bounds.maxHeight
                            val size = if (height == bounds.maxHeight && bounds.minHeight == height) bounds
                                else bounds.copy(minHeight = height, maxHeight = height)
                            val paper = if (moving) trace("Mean.imeMeasurePaper") { child.measure(size) } else child.measure(size)
                            layout(paper.width, bounds.maxHeight) { paper.placeRelative(0, 0) }
                        }.testTag("paper")
                        .onFocusChanged { if (!it.hasFocus) s.cancelPause() },
                        onReset = null, onRelease = { view ->
                            view.cancelKeyboard()
                            view.applyInput = { _, _, _, _, _ -> false }
                            view.onCopy = { true }; view.onCut = { true }; view.onPaste = { true }; view.templateNext = { false }
                            if (host.view === view) { host.view = null; host.style = null }
                            if (s.book === m) { s.composition(false); s.cancelPause() }
                            view.changed = { _, _, _ -> }; view.selected = { _, _ -> }; view.compositionChanged = {}
                            view.onAnchor = { _, _, _ -> }; view.requestRewrite = {}; view.undoRequested = {}
                            view.redoRequested = {}; view.wakeRequested = {}; view.askRequested = {}
                            view.hashRequested = {}; view.dragAction = {}; view.keyboardSwipe = {}; view.handoffText = { false }
                        }, update = { view ->
                            val unavailable = s.blocked || desk.isNotEmpty() || !m.hasCompleteUtf16 || kotlin.math.abs(m.start - m.end) > 16384
                            view.literalAt = p.literalAt || unavailable
                            view.literalHash = p.literalHash || unavailable
                            view.cardAtTop = docked && q?.cardStep == 4
                            host.syncStyle(view, p, colors, density, reducedMotion, s.markdown,
                                s.hasSelection || inline || desk.isNotEmpty() || s.toolsOpen, s.marks)
                        })
                    if (inline && !docked && q != null) key(q) {
                        // The native line reserves the measured height. No synthetic character enters Editable.
                        val headPx = with(density) { head.roundToPx() }
                        val container = minOf(actualHeight, with(density) { room.roundToPx() })
                        val maxInk = (with(density) { container.toDp() } - head - (if (tight) 30.dp else 52.dp)).coerceAtLeast(1.dp)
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
                            { commit { s.keep(q, false) } }, line, onSaveTurn = { adopt(q, it) }, onPortion = { adopt(q, portion = it) })
                    } else if (desk.isEmpty() && !s.typing && !s.privatePaper && q == null && (s.presence || s.quietAck || p.mode == 2 && !ime)) {
                        val inView by remember(density, top) { derivedStateOf {
                            val y = host.bottom + with(density) { head.toPx() }
                            y >= 0 && y + with(density) { 48.dp.toPx() } <= actualHeight
                        } }
                        if (inView && m.end == m.length && !s.hasSelection) {
                            Row(Modifier.offset { IntOffset(0, (head.toPx() + host.bottom).roundToInt()) }.sizeIn(minWidth = 48.dp, minHeight = 48.dp)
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
            // IME visibility, individual stream chunks and follow-ups never replay the panel entrance.
            val panel = when {
                docked -> "answer"
                inline -> "inline"
                desk.isNotEmpty() -> desk
                s.toolsOpen -> "tools"
                else -> "bar"
            }
            Box(Modifier.fillMaxWidth().clipToBounds().arrive(panel, vertical = true)) {
                if (docked && q != null) key(q) {
                    AnswerCard(s, q, cardSpace(room), {
                        cardSpace(available - (imeInsets.getBottom(this) - bars.getBottom(this)).coerceAtLeast(0).toDp())
                    }, { adopt(q) }, { adopt(q, it) }, { adopt(q, portion = it) }) { modifier ->
                        Inline(s, q, { adopt(q) }, { commit { s.keep(q, true) } },
                            { commit { s.keep(q, false) } }, modifier, onSaveTurn = { adopt(q, it) }, onPortion = { adopt(q, portion = it) })
                    }
                } else if (desk.isNotEmpty() && !inline) DeskPanel(s, m,
                    Modifier.heightIn(max = (room - if (tight) 52.dp else 142.dp).coerceIn(72.dp, 400.dp)),
                    { setKeyboardVisible(false) }, { md, selection -> writeFile(md, selection) })
                else if (!inline) WritingTools(s, ::current, ime, reveal, s.toolsOpen, { s.toolsOpen = !s.toolsOpen }, ::applyPatch,
                    { rewrite -> if (q != null && !q.stale && !rewrite) s.reopen() else ask(rewrite) }, ::setKeyboardVisible,
                    (room - if (tight) 44.dp else 138.dp).coerceIn(52.dp, 356.dp), Modifier
                        .keyboardGesture(::setKeyboardVisible, firstRowOnly = true)) { modifier ->
                            DeskStatus(s, m, modifier)
                        }
            }
        }
    }
}
