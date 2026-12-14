package io.github.wboat.mean.next.revision

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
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

@Composable private fun TitleBar(s: Studio, title: String, detail: String = "", canReturn: Boolean = false) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.padding(start = 8.dp).weight(1f).semantics { heading() },
            fontSize = 17.sp, fontWeight = FontWeight.Medium)
        if (detail.isNotEmpty()) Text(detail, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
        if (canReturn) IconAction(Mark.RETURN, stringResource(R.string.revision_origin)) { s.returnToOrigin() }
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
    Row(Modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(12.dp))
        .toggleable(active, enabled = enabled, role = Role.Checkbox, onValueChange = change)
        .padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(active, null, enabled = enabled)
        Text(label, Modifier.padding(start = 6.dp), fontSize = 14.sp, lineHeight = 20.sp,
            color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable private fun FormatPanel(s: Studio, doc: RevisionDocument, origin: Bounds, title: String) {
    var selection by remember(origin) { mutableStateOf(!origin.empty) }
    var rules by remember { mutableStateOf(Rules()) }
    var preview by remember { mutableStateOf<Prepare?>(null) }
    val markdown = s.markdown
    preview?.let { PreviewPanel(s, doc, it, false) { preview = null }; return }
    TitleBar(s, title)
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
        if (!origin.empty) Option(stringResource(R.string.revision_part), selection) { selection = it }
        Option(stringResource(R.string.revision_indent), rules.indent == Indent.Two) {
            rules = rules.copy(indent = if (it) Indent.Two else Indent.Keep)
        }
        Option(stringResource(R.string.revision_outdent), rules.indent == Indent.Remove) {
            rules = rules.copy(indent = if (it) Indent.Remove else Indent.Keep)
        }
        Option(stringResource(R.string.revision_trim), rules.trim) { rules = rules.copy(trim = it) }
        Option(stringResource(R.string.revision_fold), rules.fold) { rules = rules.copy(fold = it) }
        Option(stringResource(R.string.revision_gap), rules.gap) { rules = rules.copy(gap = it) }
        if (markdown) Notice(stringResource(R.string.revision_md_hint))
        Button(onClick = {
            val scope = if (selection) origin else doc.all
            val options = rules
            preview = { check -> doc.text.formatEdits(markdown, scope, options, check) }
        }, enabled = rules.trim || rules.fold || rules.gap || rules.indent != Indent.Keep,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("format-preview")) {
            Text(stringResource(R.string.revision_preview))
        }
    }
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
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
        IconAction(Mark.BACK, stringResource(R.string.revision_edit), enabled = !busy) { back() }
        Text(title, Modifier.padding(end = 8.dp).semantics { heading() }, fontSize = 16.sp, fontWeight = FontWeight.Medium)
        if (plan != null && plan.edits.isNotEmpty()) {
            Button(onClick = {
                if (doc.current(s.book) && s.desk == mode && !s.deskBusy) s.commitChanges(plan.edits)
            }, modifier = Modifier.heightIn(min = 48.dp).testTag("$mode-confirm"), enabled = !busy && !plan.tooLarge,
                contentPadding = PaddingValues(horizontal = 14.dp)) {
                Text(stringResource(if (replace) R.string.revision_confirm_replace else R.string.revision_confirm_format, plan.edits.size))
            }
        }
    }
    val before = stringResource(R.string.revision_before)
    val after = stringResource(R.string.revision_after)
    val empty = stringResource(R.string.revision_empty)
    val colors = MaterialTheme.colorScheme
    LazyColumn(Modifier.fillMaxWidth().testTag("revision-preview")) {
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
            Column(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(enabled = !busy, role = Role.Button) {
                if (doc.current(s.book)) s.jumpTo(edit.start, edit.end)
            }.padding(horizontal = 8.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                val old = doc.text.excerpt(edit.start, edit.end).visibleSpaces().ifEmpty { empty }
                val new = edit.value.excerpt(0, edit.value.length).visibleSpaces().ifEmpty { empty }
                ContextLine(doc.text, edit.start, edit.end, old, before)
                val left = plan.context(doc.text, index, before = true)
                val right = plan.context(doc.text, index, before = false)
                ContextLine(left + right, left.length, left.length, new, after, true)
            }
            HorizontalDivider(color = colors.outlineVariant)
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

@Composable internal fun ContextLine(
    text: String, start: Int, end: Int, value: String, label: String = "", primary: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    val head = text.excerpt(maxOf(0, start - 14), start).replace('\n', ' ').replace('\r', ' ')
    val tail = text.excerpt(end, minOf(text.length, end + 14)).replace('\n', ' ').replace('\r', ' ')
    Text(buildAnnotatedString {
        if (label.isNotEmpty()) withStyle(SpanStyle(color = colors.onSurfaceVariant, fontSize = 13.sp)) { append("$label  ") }
        append(head)
        withStyle(SpanStyle(color = if (primary) colors.primary else colors.onSurface,
            background = if (primary) colors.secondaryContainer else colors.surfaceVariant,
            fontWeight = FontWeight.Medium)) { append(value) }
        append(tail)
    }, fontSize = 15.sp, lineHeight = 22.sp)
}
