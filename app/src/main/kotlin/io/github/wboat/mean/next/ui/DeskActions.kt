package io.github.wboat.mean.next.ui

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.PersistableBundle
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.wboat.mean.next.R
import io.github.wboat.mean.next.editor.PaperEdit
import io.github.wboat.mean.next.text.Manuscript
import io.github.wboat.mean.next.text.Patch
import io.github.wboat.mean.next.revision.RevisionPanel
import kotlinx.coroutines.delay

internal data class DeskOrigin(val revision: Long, val a: Int, val b: Int, val viewport: Pair<Int, Int>)
internal class PendingPaste(val id: String, val rev: Long, val a: Int, val b: Int, val text: String) {
    fun valid(m: Manuscript) = m.id == id && rev == m.revision && a == m.start && b == m.end
}

internal fun outputText(source: String, gap: Boolean, trim: Boolean): String {
    if (!gap && !trim) return source
    val lines = source.lineSequence()
    return buildString(source.length) {
        var previous = false
        lines.forEachIndexed { i, line ->
            if (i > 0) append('\n')
            val content = line.isNotBlank()
            if (gap && previous && content) append('\n')
            append(if (trim) line.trimStart(' ', '\t', '　') else line)
            previous = content
        }
    }
}

internal fun copyPassage(context: Context, text: String, sensitive: Boolean): Boolean = try {
    val clip = ClipData.newPlainText("Mean", text)
    if (sensitive) clip.description.extras = PersistableBundle().apply {
        putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
    }
    requireNotNull(context.getSystemService(ClipboardManager::class.java)).setPrimaryClip(clip)
    true
} catch (_: Exception) { false }

/** Bound only while the matching writing surface is in the composition. */
internal class DeskHost(private val current: () -> PaperEdit?, private val deliver: (Patch) -> Unit) {
    fun apply(patch: Patch) = deliver(patch)
    private var hits = emptyList<IntRange>()
    private var pick = -1
    private var window: IntRange? = null
    private val painted = ArrayList<BackgroundColorSpan>()

    fun jump(a: Int, b: Int, saved: Pair<Int, Int>?) {
        val view = current() ?: return
        view.setSelection(a, b)
        if (saved != null) view.restoreViewport(saved.first, saved.second)
        else view.bringPointIntoView(b)
        refresh()
    }

    fun highlight(matches: List<IntRange>, index: Int) {
        if (matches === hits && index == pick && painted.isNotEmpty()) return
        hits = matches
        pick = index
        window = null
        refresh()
    }

    fun refresh() {
        if (hits.isEmpty() && painted.isEmpty()) return
        val view = current() ?: return
        val text = view.editableText
        val layout = view.layout ?: return
        val first = layout.getLineStart(layout.getLineForVertical(view.scrollY))
        val end = layout.getLineEnd(layout.getLineForVertical(view.scrollY + view.height))
        val range = first until end
        if (range == window) return
        window = range
        painted.forEach(text::removeSpan)
        painted.clear()
        var low = 0
        var high = hits.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (hits[mid].last < first) low = mid + 1 else high = mid
        }
        for (i in low until hits.size) {
            val hit = hits[i]
            if (hit.first >= end) break
            if (hit.isEmpty() || hit.first < 0 || hit.last >= text.length) continue
            val span = BackgroundColorSpan(if (i == pick) 0x75e29416 else 0x40efba38)
            painted.add(span)
            text.setSpan(span, hit.first, hit.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }
}

@Composable internal fun DeskStatus(s: Studio, m: Manuscript, modifier: Modifier) {
    val p = s.prefs
    val colors = MaterialTheme.colorScheme
    // Read revision counters inside this small composition, outside the native view host.
    val values = remember(m, s.deskRevision, s.selectionRevision, s.typing, p.punctuation, p.englishWords, p.count) {
        if (s.typing || !p.count) null else m.counts(p.punctuation, p.englishWords)
    }
    var justSaved by remember(m) { mutableStateOf(false) }
    LaunchedEffect(s.saving) {
        justSaved = s.saving == SaveState.SAVED
        if (justSaved) { delay(1600); justSaved = false }
    }
    Row(modifier.heightIn(min = 48.dp).clickable(role = Role.Button, onClickLabel = stringResource(R.string.desk_stats)) {
        s.openDesk("counts")
    }.padding(horizontal = 9.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (s.privatePaper) Glyph(Mark.LOCK, colors.onSurfaceVariant, Modifier.size(16.dp))
        val info = buildList {
            if (values != null && m.length > 0) add(if (s.hasSelection) stringResource(R.string.desk_selection, values.selected)
                else stringResource(R.string.desk_words, values.total))
            if (s.saving == SaveState.WRITING) add(stringResource(R.string.desk_saving))
            else if (justSaved && m.length > 0) add(stringResource(R.string.desk_saved))
        }
        if (info.isNotEmpty()) Text(info.joinToString(" · "), color = colors.onSurfaceVariant, fontSize = 13.sp, maxLines = 2)
    }
}

@Composable private fun DeskItem(icon: Mark, title: Int, tag: String, enabled: Boolean = true,
    checked: Boolean = false, action: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val ink = when { checked -> colors.primary; enabled -> colors.onSurface; else -> colors.onSurfaceVariant }
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag(tag).semantics { if (checked) selected = true }
        .clickable(enabled = enabled, role = Role.Button, onClick = action).padding(horizontal = 12.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Glyph(icon, ink, Modifier.size(20.dp))
        Text(stringResource(title), Modifier.weight(1f), color = ink, fontSize = 15.sp, lineHeight = 21.sp)
        if (checked) Glyph(Mark.CHECK, ink, Modifier.size(16.dp))
    }
}

@Composable internal fun DeskPanel(s: Studio, m: Manuscript, modifier: Modifier,
    hide: () -> Unit, export: (Boolean, Boolean) -> Unit) {
    val mode = s.desk
    if (mode in listOf("find", "format", "outline")) {
        RevisionPanel(s, mode, modifier)
        return
    }
    val colors = MaterialTheme.colorScheme
    Column(modifier.fillMaxWidth().testTag("desk-$mode").background(colors.surface)) {
        HorizontalDivider(color = colors.outlineVariant)
        Row(Modifier.padding(start = 20.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(when (mode) {
                "counts" -> R.string.desk_stats
                "paste" -> R.string.desk_paste
                "type" -> R.string.desk_type
                "export" -> R.string.desk_export
                else -> R.string.desk_more
            }), Modifier.weight(1f).semantics { heading() }, fontSize = 16.sp)
            IconAction(Mark.CLOSE, stringResource(R.string.desk_close)) { s.closeDesk() }
        }
        key(mode) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(start = 8.dp, end = 8.dp, bottom = 8.dp)) {
                when (mode) {
                    "counts" -> {
                        val p = s.prefs
                        val c = remember(m, s.deskRevision, s.selectionRevision, s.typing, p.punctuation, p.englishWords) {
                            if (s.typing) null else m.counts(p.punctuation, p.englishWords)
                        }
                        if (c != null) {
                            Text(stringResource(R.string.desk_totals, c.total, c.ai, c.total - c.ai), Modifier.padding(12.dp))
                            if (s.hasSelection) Text(stringResource(R.string.desk_selection, c.selected), Modifier.padding(horizontal = 12.dp))
                            Text(stringResource(R.string.desk_count_note), Modifier.padding(12.dp), color = colors.onSurfaceVariant, fontSize = 14.sp)
                        }
                        DeskItem(Mark.PAPER, R.string.desk_settings, "count-settings") { s.settings(false) }
                    }
                    "paste" -> s.paste?.let { item ->
                        val amount = remember(item) { item.text.codePointCount(0, item.text.length) }
                        Text(stringResource(R.string.desk_paste_size, amount), Modifier.padding(horizontal = 12.dp))
                        Text(item.text.take(180).dropLastWhile(Char::isHighSurrogate), Modifier.padding(12.dp), maxLines = 3,
                            color = colors.onSurfaceVariant, fontSize = 14.sp)
                        if (item.text.length > 262144 || kotlin.math.abs(item.b-item.a) > 262144)
                            Text(stringResource(R.string.desk_recover_only), Modifier.padding(horizontal = 12.dp), color = colors.error)
                        s.deskError?.let { Text(it, color = colors.error) }
                        DeskItem(Mark.PASTE, R.string.desk_original, "paste-original", !s.deskBusy) { s.confirmPaste(false) }
                        DeskItem(Mark.FORMAT, R.string.desk_clean, "paste-clean", !s.deskBusy) { s.confirmPaste(true) }
                    }
                    "type" -> listOf(R.string.desk_inherit, R.string.desk_plain, R.string.desk_md).forEachIndexed { i, title ->
                        DeskItem(Mark.FORMAT, title, "format-$i", checked = s.format == i - 1) {
                            s.changeFormat(i - 1); s.closeDesk()
                        }
                    }
                    "export" -> {
                        var selected by remember { mutableStateOf(false) }
                        if (s.hasSelection) Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(selected, { selected = it })
                            Text(stringResource(R.string.desk_export_selection))
                        }
                        DeskItem(Mark.EXPORT, R.string.desk_txt_export, "export-txt") { export(false, selected) }
                        DeskItem(Mark.EXPORT, R.string.desk_md_export, "export-md") { export(true, selected) }
                    }
                    else -> {
                        val items = listOf<@Composable () -> Unit>(
                            { DeskItem(Mark.SEARCH, R.string.desk_find, "desk-find") { s.openDesk("find") } },
                            { DeskItem(Mark.OUTLINE, R.string.desk_outline, "desk-outline") { s.openDesk("outline") } },
                            { DeskItem(Mark.READ, R.string.desk_read, "desk-read") { hide(); s.openDesk("read") } },
                            { DeskItem(Mark.FORMAT, if (s.markdown) R.string.desk_now_md else R.string.desk_now_txt, "desk-type") { s.openDesk("type") } },
                            { DeskItem(Mark.HISTORY, R.string.desk_history, "desk-history", s.saving != SaveState.BLANK) { hide(); s.library(true) } },
                            { DeskItem(Mark.EXPORT, R.string.desk_export, "desk-export", m.length > 0) { s.openDesk("export") } },
                            { DeskItem(Mark.EDIT, R.string.desk_format, "desk-format") { s.openDesk("format") } },
                            { DeskItem(Mark.PAPER, R.string.desk_settings, "desk-paper") { hide(); s.settings(false) } },
                            { DeskItem(Mark.COPY, if (s.hasSelection) R.string.desk_copy_part else R.string.desk_copy, "desk-copy", m.length > 0) { if (s.copyText()) s.closeDesk() } },
                            { DeskItem(Mark.PARTNER, R.string.desk_partner, "desk-partner") { hide(); s.closeDesk(); s.partner() } },
                            { DeskItem(Mark.REDO, R.string.desk_redo, "desk-redo", s.canRedo) { s.closeDesk(); s.redo()?.let { s.deskHost?.apply(it) } } },
                            { DeskItem(Mark.LOCK, R.string.desk_private, "desk-private", checked = s.privatePaper) { s.setPrivate(!s.privatePaper) } },
                        )
                        val columns = if (androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.3f) 1 else 2
                        items.chunked(columns).forEach { cells -> Row(Modifier.fillMaxWidth()) {
                            cells.forEach { cell -> Box(Modifier.weight(1f)) { cell() } }
                        } }
                    }
                }
            }
        }
    }
}
