package io.github.wboat.mean.next.tools

import android.content.res.Configuration
import android.view.KeyEvent as AndroidKey
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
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
    s: Studio, view: () -> PaperEdit?, ime: Boolean, expanded: Boolean, toggle: () -> Unit,
    apply: (Patch) -> Unit, ask: (Boolean) -> Unit, visibility: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    status: @Composable (Modifier) -> Unit = { Status(s, it) },
) {
    val m = s.book ?: return
    val currentView by rememberUpdatedState(view)
    val currentPatch by rememberUpdatedState(apply)
    val host = remember(s, m) { ToolHost(s, m, { currentView() }) { currentPatch(it) } }
    val resources = LocalResources.current
    val prefs = s.prefs
    val tools = remember(prefs.toolbar) {
        val saved = Toolbox.decode(prefs.toolbar)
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
        if (save(next) && count == 0 && key !in tools.pins) s.message = resources.getString(R.string.tool_hidden)
    }
    fun edit(item: ToolKey?) {
        if (host.ready() != null) { alt = false; original = item; draft = true }
    }
    key(m) {
        val first = rememberLazyListState()
        val second = rememberLazyListState()
        val panel = rememberPanelState()
        BoxWithConstraints(modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface)) {
            val rows = visibleRows(count, landscape, maxHeight >= if (expanded) 196.dp else 98.dp)
            val tight = maxHeight < 150.dp
            val wide = maxWidth >= 360.dp
            val show = rows > 0 && (ime || alt) && !draft
            val suggestions = s.suggestions
            // Never scroll to the beginning for a suggestion. Keep the user's pinned keys anchored.
            val pins = remember(tools, rows, suggestions) { tools.displayRows(rows, suggestions) }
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
                val id = last.numbered().getOrNull(index) ?: return@handle false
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
            val numbers by remember(last) { derivedStateOf { last.numbered() } }
            val buttons = ToolButtons(s, host, tools, ime, extend, ::use, ::pin)
            val colors = MaterialTheme.colorScheme
            Column(Modifier.fillMaxWidth()) {
                HorizontalDivider(Modifier.padding(horizontal = 18.dp), thickness = .5.dp, color = colors.outlineVariant)
                if (!expanded || show || draft) Row(Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (show) {
                        buttons.Key(editing[Command.UNDO.ordinal], compact = true)
                        Spacer(Modifier.width(1.dp).height(15.dp).background(colors.outlineVariant))
                    }
                    if (host.filling && !draft) Action(stringResource(R.string.tool_next), Modifier.testTag("template-next"), primary = true) { host.next() }
                    if (show && pins.first.isNotEmpty()) {
                        Strip(first, pins.first, buttons, if (alt && first === last) numbers else emptyList(), Modifier.weight(1f))
                    } else status(Modifier.weight(1f))
                    val q = s.question?.takeUnless { it.stale }
                    if (s.hasSelection && !draft) {
                        Fixed(Mark.REWRITE, stringResource(R.string.tool_rewrite), "rewrite", enabled = !s.blocked) {
                            if (host.ready() != null) ask(true)
                        }
                    } else if (q != null && !draft) IconAction(Mark.CLOSE, stringResource(R.string.tool_cancel_ask), onClick = s::dismissQuestion)
                    val askLabel = stringResource(when {
                        q?.running == true -> R.string.tool_answering
                        q != null -> R.string.tool_continue
                        else -> R.string.tool_ask
                    })
                    if (!draft) Fixed(if (q == null) Mark.ASK else Mark.CONTINUE, askLabel, "ask", primary = q != null,
                        enabled = !s.blocked, text = q != null && !show && wide && !host.filling) {
                        if (host.ready() != null) ask(false)
                    }
                    Fixed(if (expanded) Mark.NEXT else Mark.TOOLS, stringResource(if (expanded) R.string.tool_close else R.string.tool_more),
                        "more", selected = expanded) {
                        if (ime && !expanded && tight) visibility(false)
                        toggle()
                    }
                }
                if (show && pins.second.isNotEmpty()) Strip(second, pins.second, buttons, if (alt) numbers else emptyList(), Modifier.fillMaxWidth())
                if (expanded) Box(Modifier.fillMaxWidth().heightIn(max = if (ime) 244.dp else 312.dp)
                    .padding(horizontal = 8.dp).testTag("tool-panel")) {
                    if (draft) TemplateEditor(original, tools, { draft = false }) { item ->
                        val base = if (count == 2 && tools.split == null) tools.copy(split = tools.boundary) else tools
                        if (save(base.update(original, item))) draft = false
                    } else ToolPanel(panel, buttons, rows, count, { extend = !extend }, ::edit, ::save, if (show) null else toggle) {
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

@Composable private fun Fixed(mark: Mark, label: String, tag: String, primary: Boolean = false, selected: Boolean = false,
                              enabled: Boolean = true, text: Boolean = false, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val tint = when { !enabled -> colors.onSurface.copy(.35f); primary -> colors.primary; else -> colors.onSurface.copy(.82f) }
    Row(Modifier.testTag(tag).height(48.dp).widthIn(48.dp, 116.dp).clip(RoundedCornerShape(12.dp))
        .semantics { if (!text) contentDescription = label; if (selected) this.selected = true }
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        Glyph(mark, tint, Modifier.size(21.dp))
        if (text) Text(label, Modifier.padding(start = 5.dp, end = 6.dp), fontSize = 14.sp, color = tint, maxLines = 1, overflow = TextOverflow.Ellipsis)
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

@Composable internal fun Action(label: String, modifier: Modifier = Modifier, primary: Boolean = false,
                                enabled: Boolean = true, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Box(modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).clip(RoundedCornerShape(12.dp))
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick).padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center) {
        Text(label, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            color = when { !enabled -> colors.onSurfaceVariant.copy(alpha = .55f); primary -> colors.primary; else -> colors.onSurface })
    }
}

@Composable internal fun Hint(text: String) {
    Text(text, Modifier.padding(horizontal = 8.dp, vertical = 5.dp), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
