package io.github.wboat.mean.next.revision

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.wboat.mean.next.R
import io.github.wboat.mean.next.text.TextChange
import io.github.wboat.mean.next.ui.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield

internal typealias Prepare = (check: () -> Unit) -> List<TextChange>

@Composable internal fun RevisionPanel(s: Studio, mode: String, modifier: Modifier = Modifier) {
    val m = s.book ?: return
    key(m, mode) {
        val origin = remember(m) { Bounds(minOf(m.start, m.end), maxOf(m.start, m.end)) }
        val opened = remember(m) { m.revision }
        val input = remember(m, mode, origin) {
            FindInput(if (mode == "find" && origin.end - origin.start in 1..256) m.slice(origin.start, origin.end) else "")
        }
        val revision = s.deskRevision
        var document by remember(m, revision) { mutableStateOf<RevisionDocument?>(null) }
        LaunchedEffect(m, revision) {
            yield()
            if (s.book === m && mode == s.desk && m.revision == revision) {
                document = s.revisionCache.document(m, s::snapshotForTools)
            }
        }
        val doc = document
        val title = stringResource(when (mode) {
            "find" -> R.string.revision_find
            "outline" -> R.string.revision_chapters
            else -> R.string.revision_format
        })
        Column(modifier.fillMaxWidth().heightIn(max = 440.dp).background(MaterialTheme.colorScheme.surface)
            .semantics { paneTitle = title }.testTag("revision-$mode").padding(horizontal = 12.dp)) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            when {
                doc == null -> Notice(stringResource(R.string.revision_working))
                opened != doc.revision && !origin.empty && mode != "outline" -> {
                    TitleBar(s, title)
                    Notice(stringResource(R.string.revision_new_selection))
                }
                mode == "find" -> FindPanel(s, doc, origin, input)
                mode == "outline" -> OutlinePanel(s, doc, title, opened == doc.revision)
                mode == "format" -> key(doc) { FormatPanel(s, doc, origin, title) }
            }
        }
    }
}

@Composable internal fun Notice(label: String, error: Boolean = false) {
    Text(label, Modifier.padding(horizontal = 8.dp, vertical = 10.dp).semantics { liveRegion = LiveRegionMode.Polite },
        color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        fontSize = 14.sp, lineHeight = 21.sp)
}

@Composable private fun TitleBar(s: Studio, title: String, detail: String = "", canReturn: Boolean = false,
    action: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.padding(start = 8.dp).weight(1f).semantics { heading() },
            fontSize = 16.sp, lineHeight = 24.sp, fontWeight = FontWeight.Medium)
        if (detail.isNotEmpty()) Text(detail, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
        if (canReturn) IconAction(Mark.RETURN, stringResource(R.string.revision_origin)) { s.returnToOrigin() }
        action()
        IconAction(Mark.CLOSE, stringResource(R.string.revision_close, title)) { s.closeDesk() }
    }
}

@Composable private fun OutlinePanel(s: Studio, doc: RevisionDocument, title: String, canReturn: Boolean) {
    val markdown = s.markdown
    var entries by remember(doc, markdown) { mutableStateOf<List<Heading>?>(null) }
    LaunchedEffect(doc, markdown) {
        val found = doc.headings(markdown)
        if (doc.current(s.book) && s.markdown == markdown) entries = found
    }
    val titles = entries
    TitleBar(s, title, titles?.let { stringResource(R.string.revision_headings, it.size) }.orEmpty(), canReturn)
    val colors = MaterialTheme.colorScheme
    LazyColumn(Modifier.fillMaxWidth().testTag("outline-list")) {
        if (titles.isNullOrEmpty()) item(key = "empty", contentType = "notice") {
            Notice(stringResource(when {
                titles == null -> R.string.revision_working
                markdown -> R.string.revision_empty_md
                else -> R.string.revision_empty_txt
            }))
        } else items(titles, key = { it.start }, contentType = { "title" }) { section ->
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button) {
                if (doc.current(s.book)) s.jumpTo(section.start, section.start)
            }.padding(start = (8 + 12 * (section.level - 1)).dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(section.title, Modifier.weight(1f).padding(end = 8.dp), fontSize = 16.sp, lineHeight = 23.sp,
                    fontWeight = if (section.level == 1) FontWeight.Medium else FontWeight.Normal)
                Text(stringResource(R.string.revision_line, section.line), fontSize = 13.sp, color = colors.onSurfaceVariant)
            }
        }
    }
}

@Composable internal fun Option(label: String, active: Boolean, enabled: Boolean = true, change: (Boolean) -> Unit) {
    Row(Modifier.heightIn(min = 48.dp)
        .toggleable(active, enabled = enabled, role = Role.Switch, onValueChange = change)
        .padding(horizontal = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Switch(active, null, enabled = enabled)
        Text(label, Modifier.padding(start = 4.dp), fontSize = 14.sp, lineHeight = 20.sp,
            color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable private fun FormatPanel(s: Studio, doc: RevisionDocument, origin: Bounds, title: String) {
    var selection by remember(origin) { mutableStateOf(!origin.empty) }
    var rules by remember { mutableStateOf(Rules()) }
    var preview by remember { mutableStateOf<Prepare?>(null) }
    val markdown = s.markdown
    preview?.let { PreviewPanel(s, doc, it, false) { preview = null }; return }
    TitleBar(s, title) {
        IconCommand(Mark.COMPARE, stringResource(R.string.revision_preview), Modifier.testTag("format-preview"),
            enabled = rules.trim || rules.fold || rules.gap || rules.indent != Indent.Keep, primary = true) {
            val scope = if (selection) origin else doc.all
            val options = rules
            preview = { check -> doc.text.formatEdits(markdown, scope, options, check) }
        }
    }
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 8.dp)) {
        if (!origin.empty) ToggleRow(stringResource(R.string.revision_part), selection) { selection = it }
        ToggleRow(stringResource(R.string.revision_indent), rules.indent == Indent.Two) {
            rules = rules.copy(indent = if (it) Indent.Two else Indent.Keep)
        }
        ToggleRow(stringResource(R.string.revision_outdent), rules.indent == Indent.Remove) {
            rules = rules.copy(indent = if (it) Indent.Remove else Indent.Keep)
        }
        ToggleRow(stringResource(R.string.revision_trim), rules.trim) { rules = rules.copy(trim = it) }
        ToggleRow(stringResource(R.string.revision_fold), rules.fold) { rules = rules.copy(fold = it) }
        ToggleRow(stringResource(R.string.revision_gap), rules.gap) { rules = rules.copy(gap = it) }
        if (markdown) Notice(stringResource(R.string.revision_md_hint))
    }
}

@Composable internal fun ChangeCount(count: Int) {
    Text(stringResource(R.string.revision_places, count), Modifier.padding(horizontal = 4.dp).semantics { hideFromAccessibility() },
        color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 14.sp, lineHeight = 20.sp)
}

@Composable internal fun PreviewPanel(s: Studio, doc: RevisionDocument, prepare: Prepare, replace: Boolean, back: () -> Unit) {
    var result by remember(doc, prepare) { mutableStateOf<Preview?>(null) }
    LaunchedEffect(doc, prepare) {
        val preview = withContext(Dispatchers.Default) {
            Preview(prepare { ensureActive() }, doc.text.length)
        }
        if (doc.current(s.book)) result = preview
    }
    val plan = result
    val busy = s.deskBusy
    val error = s.deskError
    val mode = if (replace) "find" else "format"
    val title = stringResource(if (replace) R.string.revision_preview_replace else R.string.revision_preview_format)
    BackHandler { if (busy) s.closeDesk() else back() }
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
        IconAction(Mark.BACK, stringResource(R.string.revision_edit), enabled = !busy) { back() }
        Text(title, Modifier.weight(1f).padding(end = 8.dp).semantics { heading() },
            fontSize = 16.sp, lineHeight = 24.sp, fontWeight = FontWeight.Medium)
        if (plan != null && plan.edits.isNotEmpty()) {
            ChangeCount(plan.edits.size)
            val label = stringResource(if (replace) R.string.revision_confirm_replace else R.string.revision_confirm_format, plan.edits.size)
            IconCommand(Mark.CHECK, label, Modifier.testTag("$mode-confirm"), enabled = !busy && !plan.tooLarge, primary = true) {
                if (doc.current(s.book) && s.desk == mode && !s.deskBusy) s.commitChanges(plan.edits)
            }
        }
    }
    val empty = AnnotatedString(stringResource(R.string.revision_empty))
    val colors = MaterialTheme.colorScheme
    val gutter = numberWidth(plan?.edits?.size ?: 0)
    LazyColumn(Modifier.fillMaxWidth().testTag("revision-preview"), contentPadding = PaddingValues(bottom = 8.dp)) {
        item(key = "status", contentType = "notice") {
            when {
                busy -> Notice(stringResource(R.string.revision_busy))
                error != null -> Notice(error, true)
                plan == null -> Notice(stringResource(R.string.revision_working))
                plan.tooLarge -> Notice(stringResource(R.string.revision_limit), true)
                plan.edits.isEmpty() -> Notice(stringResource(R.string.revision_no_changes))
                plan.needsHistory -> Notice(stringResource(R.string.revision_oversized))
            }
        }
        if (plan != null) itemsIndexed(plan.edits, key = { _, edit -> edit.start }, contentType = { _, _ -> "change" }) { index, edit ->
            val old = doc.text.excerpt(edit.start, edit.end).visibleSpaces()
            val new = edit.value.excerpt(0, edit.value.length).visibleSpaces()
            val before = contextLine(doc.text, edit.start, edit.end, old, colors, removed = true).ifEmpty { empty }
            val left = plan.context(doc.text, index, before = true)
            val right = plan.context(doc.text, index, before = false)
            val after = contextLine(left + right, left.length, left.length, new, colors).ifEmpty { empty }
            val description = stringResource(R.string.revision_change, index + 1, before.text, after.text)
            if (index > 0) HorizontalDivider(Modifier.padding(start = gutter + 20.dp, end = 8.dp),
                thickness = Dp.Hairline, color = colors.outlineVariant)
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(enabled = !busy, role = Role.Button) {
                if (doc.current(s.book)) s.jumpTo(edit.start, edit.end)
            }.padding(horizontal = 8.dp, vertical = 12.dp)) {
                Text((index + 1).toString(), Modifier.alignByBaseline().width(gutter).clearAndSetSemantics {},
                    color = colors.onSurfaceVariant, fontSize = 13.sp, textAlign = TextAlign.End)
                Column(Modifier.alignByBaseline().weight(1f).padding(start = 12.dp)
                    .clearAndSetSemantics { contentDescription = description }, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(before, color = colors.onSurfaceVariant, fontSize = 15.sp, lineHeight = 23.sp)
                    Text(after, color = colors.onSurface, fontSize = 15.sp, lineHeight = 23.sp)
                }
            }
        }
    }
}

private fun String.visibleSpaces() = replace("\r\n", "\n").map {
    when {
        it.lineBreak() -> '↵'
        it == ' ' -> '·'
        it == '　' -> '□'
        it == '\t' -> '⇥'
        else -> it
    }
}.joinToString("")

@Composable internal fun numberWidth(count: Int) = with(LocalDensity.current) {
    (count.toString().length * 9).sp.toDp().coerceAtLeast(16.dp)
}

// Look past the displayed context by up to one surrogate pair to detect a clipped line.
internal fun contextLine(
    text: String, start: Int, end: Int, value: String, colors: ColorScheme, removed: Boolean = false,
) = buildAnnotatedString {
    val limit = 8
    val head = text.excerpt(maxOf(0, start - limit - 2), start).takeLastWhile { !it.lineBreak() }
    val tail = text.excerpt(end, end + minOf(text.length - end, limit + 2)).takeWhile { !it.lineBreak() }
    if (head.length > limit) append('…')
    append(head.excerpt(maxOf(0, head.length - limit), head.length))
    val emphasis = if (removed) SpanStyle(textDecoration = TextDecoration.LineThrough)
        else SpanStyle(color = colors.primary, fontWeight = FontWeight.Medium)
    withStyle(emphasis) { append(value) }
    append(tail.excerpt(0, minOf(limit, tail.length)))
    if (tail.length > limit) append('…')
}
