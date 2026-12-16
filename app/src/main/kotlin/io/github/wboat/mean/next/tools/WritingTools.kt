package io.github.wboat.mean.next.tools

import android.content.res.Configuration
import android.view.KeyEvent as AndroidKey
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import io.github.wboat.mean.next.R
import io.github.wboat.mean.next.editor.PaperEdit
import io.github.wboat.mean.next.text.Patch
import io.github.wboat.mean.next.ui.*

internal fun visibleRows(rows: Int, landscape: Boolean, room: Boolean) =
    rows.coerceIn(0, if (landscape || !room) 1 else 2)

internal fun shortcutIndex(code: Int): Int? = when (code) {
    in AndroidKey.KEYCODE_1..AndroidKey.KEYCODE_9 -> code - AndroidKey.KEYCODE_1
    AndroidKey.KEYCODE_0 -> 9
    else -> null
}

internal fun fullyVisible(offset: Int, size: Int, start: Int, end: Int) =
    size > 0 && offset >= start && offset + size <= end

private fun LazyListState.numbered(): List<Any> {
    val info = layoutInfo
    return info.visibleItemsInfo.asSequence().filter {
        fullyVisible(it.offset, it.size, info.viewportStartOffset, info.viewportEndOffset)
    }.take(10).map { it.key }.toList()
}

@Composable internal fun WritingTools(
    s: Studio, view: () -> PaperEdit?, ime: Boolean, reveal: State<Float>, expanded: Boolean, toggle: () -> Unit,
    apply: (Patch) -> Unit, ask: (Boolean) -> Unit, visibility: (Boolean) -> Unit,
    maxHeight: Dp, modifier: Modifier = Modifier,
    status: @Composable (Modifier) -> Unit = { Status(s, it) },
) {
    val m = s.book ?: return
    val currentView by rememberUpdatedState(view)
    val currentPatch by rememberUpdatedState(apply)
    val host = remember(s, m) { ToolHost(s, m, { currentView() }) { currentPatch(it) } }
    val resources = LocalResources.current
    val context = LocalContext.current
    val prefs = s.prefs
    val tools = remember(s, prefs.toolbar) {
        val saved = s.restoredToolbar ?: Toolbox.decode(prefs.toolbar)
        // Undo is always present at the leading edge. It no longer occupies a movable slot.
        saved.pins.firstOrNull { it.command == Command.UNDO }?.let { saved.toggle(it) } ?: saved
    }
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val focused = LocalWindowInfo.current.isWindowFocused
    val count = if (prefs.strip) prefs.toolRows else 0
    var alt by remember(m, focused, count, prefs.shortcuts, s.blocked) { mutableStateOf(false) }
    var extend by remember(m) { mutableStateOf(false) }
    var draft by remember(m, expanded) { mutableStateOf(false) }
    var original by remember(m) { mutableStateOf<ToolKey?>(null) }
    BackHandler(draft) { draft = false }
    fun save(next: Toolbox, rows: Int = count): Boolean {
        if (s.blocked || s.book !== m) return false
        val json = next.encode()
        if (json == null) { s.message = resources.getString(R.string.tool_full); return false }
        s.saveToolbar(json, rows)
        return true
    }
    fun use(key: ToolKey) {
        if (s.blocked || draft || !s.enabled(key)) return
        when (key.command) {
            Command.KEYBOARD -> visibility(!ime)
            else -> host.run(key)
        }
    }
    fun pin(key: ToolKey) {
        if (key.command == Command.UNDO) return
        val next = if (count == 2 && tools.split == null) tools.copy(split = tools.boundary).toggle(key) else tools.toggle(key)
        if (!save(next)) return
        val pinned = key in next.pins
        if (count == 0 && pinned) s.message = resources.getString(R.string.tool_hidden)
        val title = if (key.command == Command.KEYBOARD && ime) R.string.tool_hide_keyboard else key.title
        val state = resources.getString(if (pinned) R.string.tool_pinned else R.string.tool_unpinned)
        val feedback = if (title == null) state else "${resources.getString(title)} · $state"
        Toast.makeText(context, feedback, Toast.LENGTH_SHORT).show()
    }
    fun edit(item: ToolKey?) {
        if (host.ready() != null) { alt = false; original = item; draft = true }
    }
    key(m) {
        val panel = remember { lazy(LazyThreadSafetyMode.NONE) { PanelState() } }
        // Defer subcomposing the hidden keys until the paper has had its first frame.
        // An already visible keyboard or hardware shortcut always takes priority.
        var prepared by remember { mutableStateOf(false) }
        if (count > 0 && !prepared) LaunchedEffect(Unit) { withFrameNanos { }; prepared = true }
        Box(modifier.fillMaxWidth().heightIn(max = maxHeight).background(MaterialTheme.colorScheme.surface)) {
            val rows = visibleRows(count, landscape, maxHeight >= if (expanded) 196.dp else 98.dp)
            val tight = maxHeight < 150.dp
            val show = rows > 0 && (ime || alt) && !draft
            val mountStrip = !draft && rows > 0 && (prepared || show)
            // A one-row paper never needs a second lazy list. Keep the first list alive
            // across IME changes, including when a template temporarily covers it.
            val first = if (prepared || show) rememberLazyListState() else null
            val progress = if (alt || expanded || draft || rows == 0) rememberUpdatedState(if (show) 1f else 0f) else reveal
            val needStatus by remember(progress) { derivedStateOf { progress.value < 1f } }
            val suggestions = if (mountStrip) s.suggestions else emptyList()
            // Never scroll to the beginning for a suggestion. Keep the user's pinned keys anchored.
            val fixedRows = remember(tools, rows) { tools.displayRows(rows, emptyList()) }
            val pins = remember(tools, fixedRows, suggestions) { tools.withSuggestions(fixedRows, suggestions) }
            val second = if (first != null && count == 2) rememberLazyListState() else null
            val last = if (pins.second.isEmpty()) first else second
            val lastKeys = pins.second.ifEmpty { pins.first }
            val shortcuts: (KeyEvent) -> Boolean = handle@{ event ->
                val e = event.nativeKeyEvent
                if (!prefs.shortcuts || rows == 0 || draft || s.blocked || s.book !== m || !focused) return@handle false
                val down = e.action == AndroidKey.ACTION_DOWN
                if (e.keyCode == AndroidKey.KEYCODE_ALT_LEFT || e.keyCode == AndroidKey.KEYCODE_ALT_RIGHT) {
                    alt = down
                    return@handle false
                }
                if (!e.isAltPressed || e.isCtrlPressed || e.isMetaPressed || e.isShiftPressed || !show) return@handle false
                val index = shortcutIndex(e.keyCode) ?: return@handle false
                val id = last?.numbered()?.getOrNull(index) ?: return@handle false
                val item = lastKeys.firstOrNull { it.id == id } ?: return@handle false
                if (down && e.repeatCount == 0) use(item)
                true
            }
            val handle by rememberUpdatedState(shortcuts)
            val next by rememberUpdatedState({ !draft && host.next() })
            DisposableEffect(s, host) {
                val keys: (KeyEvent) -> Boolean = { handle(it) }
                val advance: () -> Boolean = { next() }
                s.toolShortcut = keys
                s.templateNext = advance
                onDispose {
                    if (s.toolShortcut === keys) s.toolShortcut = null
                    if (s.templateNext === advance) s.templateNext = null
                    host.clearFields()
                }
            }
            val numbers by remember(last) { derivedStateOf { last?.numbered().orEmpty() } }
            val keyboard = rememberUpdatedState(ime)
            val useNow by rememberUpdatedState<(ToolKey) -> Unit>(::use)
            val pinNow by rememberUpdatedState<(ToolKey) -> Unit>(::pin)
            val buttons = remember(s, host, tools, extend) {
                ToolButtons(s, host, tools, keyboard, extend, { useNow(it) }, { pinNow(it) })
            }
            val colors = MaterialTheme.colorScheme
            val frame = if (expanded) Modifier.paperCard().padding(top = 6.dp, bottom = 5.dp) else Modifier
            Column(Modifier.fillMaxWidth().then(frame)) {
                if (!expanded) HorizontalDivider(Modifier.padding(horizontal = 18.dp), thickness = .5.dp, color = colors.outlineVariant)
                if (!expanded || show || draft) Row(Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (host.filling && !draft) IconCommand(Mark.ARROW, stringResource(R.string.tool_next), Modifier.testTag("template-next"), primary = true) { host.next() }
                    Box(Modifier.weight(1f).height(48.dp)) {
                        if (needStatus) status(Modifier.fillMaxSize().keyboardPart(progress, incoming = false))
                        if (mountStrip && first != null) Row(Modifier.fillMaxSize().keyboardPart(progress), verticalAlignment = Alignment.CenterVertically) {
                            buttons.Key(editing[Command.UNDO.ordinal], compact = true)
                            Spacer(Modifier.width(with(LocalDensity.current) { 1.toDp() }).height(13.dp).background(colors.outlineVariant))
                            if (pins.first.isNotEmpty()) Strip(first, pins.first, buttons, if (alt && first === last) numbers else emptyList(), Modifier.weight(1f))
                            else status(Modifier.weight(1f))
                        }
                    }
                    val q = s.question?.takeUnless { it.stale }
                    if (s.hasSelection && !draft) {
                        IconCommand(Mark.REWRITE, stringResource(R.string.tool_rewrite), Modifier.testTag("rewrite"), enabled = !s.blocked) {
                            if (host.ready() != null) ask(true)
                        }
                    } else if (q != null && !draft) IconCommand(Mark.CLOSE, stringResource(R.string.tool_cancel_ask), onClick = s::dismissQuestion)
                    if (!draft && !expanded && !s.hasSelection && q == null) {
                        IconCommand(Mark.CARD, stringResource(R.string.glyph_card), Modifier.testTag("open-card"), enabled = !s.blocked) {
                            if (host.ready() != null) s.openCard()
                        }
                    }
                    val askLabel = stringResource(when {
                        q?.running == true -> R.string.tool_answering
                        q != null -> R.string.tool_continue
                        else -> R.string.tool_ask
                    })
                    if (!draft) IconCommand(if (q == null) Mark.ASK else Mark.CONTINUE, askLabel, Modifier.testTag("ask"),
                        primary = q != null, enabled = !s.blocked) {
                        if (host.ready() != null) ask(false)
                    }
                    IconCommand(if (expanded) Mark.NEXT else Mark.TOOLS, stringResource(if (expanded) R.string.tool_close else R.string.tool_more),
                        Modifier.testTag("more"), selected = expanded) {
                        if (ime && !expanded && tight) visibility(false)
                        toggle()
                    }
                }
                if (mountStrip && second != null && pins.second.isNotEmpty()) Strip(second, pins.second, buttons, if (alt) numbers else emptyList(),
                    Modifier.fillMaxWidth().keyboardPart(progress, grow = true))
                if (expanded) Box(Modifier.fillMaxWidth().heightIn(max = if (ime) 244.dp else 312.dp)
                    .padding(horizontal = 8.dp).testTag("tool-panel").arrive(draft, if (draft) 1 else 0)) {
                    if (draft) TemplateEditor(original, tools, { draft = false }) { item ->
                        val base = if (count == 2 && tools.split == null) tools.copy(split = tools.boundary) else tools
                        if (save(base.update(original, item))) draft = false
                    } else ToolPanel(panel.value, buttons, rows, count, { extend = !extend }, ::edit, ::save, if (show) null else toggle) {
                        if (host.ready() != null) { s.toolsOpen = false; s.ask(false, quick = true) }
                    }
                }
            }
        }
    }
}

@Composable private fun Strip(state: LazyListState, keys: List<ToolKey>, buttons: ToolButtons, numbers: List<Any>, modifier: Modifier) {
    LazyRow(modifier.height(48.dp), state = state, contentPadding = PaddingValues(end = 10.dp)) {
        items(keys, key = { it.id }, contentType = { it.id.first() }) { item ->
            buttons.Key(item, compact = true, number = numbers.indexOf(item.id))
        }
    }
}

@Composable private fun Status(s: Studio, modifier: Modifier) {
    val status = if (s.privatePaper) R.string.tool_private else when (s.saving) {
        SaveState.BLANK -> R.string.tool_blank
        SaveState.EDITED -> R.string.tool_edited
        SaveState.WRITING -> R.string.tool_saving
        SaveState.SAVED -> R.string.tool_saved
        SaveState.FAILED -> R.string.tool_failed
    }
    Text(stringResource(status), modifier.padding(start = 10.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
        fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable internal fun Hint(text: String) {
    Text(text, Modifier.padding(horizontal = 8.dp, vertical = 5.dp), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
