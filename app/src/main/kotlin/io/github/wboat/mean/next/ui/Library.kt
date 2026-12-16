package io.github.wboat.mean.next.ui

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.wboat.mean.next.R
import io.github.wboat.mean.next.store.Draft
import io.github.wboat.mean.next.store.Head
import io.github.wboat.mean.next.store.Preferences
import io.github.wboat.mean.next.store.Version
import io.github.wboat.mean.next.text.clippedInk
import io.github.wboat.mean.next.text.WritingCounts
import io.github.wboat.mean.next.text.writingCounts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.text.Collator
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val clock = DateTimeFormatter.ofPattern("HH:mm")
private val stamp = DateTimeFormatter.ofPattern("yyyy年M月d日  HH:mm:ss")
private val date = DateTimeFormatter.ofPattern("yyyy/M/d")

private enum class DraftOrder(val description: Int) {
    RECENT(R.string.library_recent), OLDEST(R.string.library_oldest), TITLE(R.string.library_by_title),
}

internal enum class DraftFilter(val label: Int) {
    ALL(R.string.library_all), PRIVATE(R.string.library_private), CURRENT(R.string.library_current),
}

internal fun List<Head>.matchingDrafts(term: String, filter: DraftFilter, privateIds: Set<String>, current: String?): List<Head> {
    if (term.isEmpty() && filter == DraftFilter.ALL) return this
    return this.filter { head ->
        val included = when (filter) {
            DraftFilter.ALL -> true
            DraftFilter.PRIVATE -> head.id in privateIds
            DraftFilter.CURRENT -> head.id == current
        }
        included && (term.isEmpty() || head.title.contains(term, true) || head.preview.contains(term, true))
    }
}

internal enum class SelectionMode { OFF, PICK, TXT, MARKDOWN }

// Only IDs survive recreation. While SAF owns the screen their order and format are frozen.
internal data class DraftSelection(
    val mode: SelectionMode = SelectionMode.OFF,
    val ids: Set<String> = emptySet(),
) {
    val active get() = mode != SelectionMode.OFF
    val pending get() = mode == SelectionMode.TXT || mode == SelectionMode.MARKDOWN

    fun include(results: Collection<String>) = if (pending) this else DraftSelection(SelectionMode.PICK, ids + results)

    fun invert(results: Set<String>): DraftSelection {
        if (pending) return this
        return DraftSelection(SelectionMode.PICK, (ids - results) + (results - ids))
    }

    fun beginExport(format: SelectionMode, order: List<String>): DraftSelection? {
        if (mode != SelectionMode.PICK || ids.isEmpty()) return null
        if (format != SelectionMode.TXT && format != SelectionMode.MARKDOWN) return null
        val snapshot = order.filterTo(linkedSetOf()) { it in ids }
        return if (snapshot == ids) DraftSelection(format, snapshot) else null
    }

    fun exportIds(format: SelectionMode, available: Set<String>): List<String>? =
        if (pending && mode == format && ids.isNotEmpty() && available.containsAll(ids)) ids.toList() else null

    fun finishExport() = if (pending) copy(mode = SelectionMode.PICK) else this

    fun save(): List<String> = listOf(mode.name) + ids

    companion object {
        fun restore(saved: List<String>): DraftSelection {
            val mode = SelectionMode.entries.firstOrNull { it.name == saved.firstOrNull() } ?: return DraftSelection()
            val ids = saved.drop(1).toSet()
            if (mode == SelectionMode.OFF || ids.size != saved.size - 1 || ids.any { it.isBlank() } ||
                (mode != SelectionMode.PICK && ids.isEmpty())) return DraftSelection()
            return DraftSelection(mode, ids)
        }
    }
}

private fun selectionSaver(heads: List<Head>) = listSaver<DraftSelection, String>(
    // Avoid a TransactionTooLargeException for exceptionally large libraries (UUIDs, UTF-16).
    save = { if (it.ids.size <= 2048) it.save() else emptyList() },
    restore = { saved ->
        val restored = DraftSelection.restore(saved)
        restored.takeIf { heads.mapTo(hashSetOf()) { head -> head.id }.containsAll(it.ids) }
    },
)

@Composable internal fun Library(s: Studio, back: () -> Unit) {
    if (s.shelfPage.isNotEmpty() && s.historyId == null) {
        ShelfPage(s, back)
        return
    }
    var query by remember { mutableStateOf("") }
    var order by rememberSaveable { mutableStateOf(DraftOrder.RECENT) }
    var filter by rememberSaveable { mutableStateOf(DraftFilter.ALL) }
    val recent = rememberLazyListState()
    val id = s.historyId
    val depth = when { id == null -> 0; s.preview == null -> 1; else -> 2 }
    Column(Modifier.fillMaxSize().pageMotion(depth, depth)) {
        if (id == null) {
            RecentDrafts(s, back, recent, order, { order = it }, filter, { filter = it }, query) {
                query = it.take(128).dropLastWhile { c -> c.isHighSurrogate() }
                recent.requestScrollToItem(0)
            }
        } else key(id) {
            val history = rememberLazyListState()
            val preview = s.preview
            if (preview == null) {
                History(s, id, history, back, s::viewVersion)
            } else key(s.previewKey) {
                VersionPreview(s, preview, s.versions.firstOrNull { it.key == s.previewKey }, back)
            }
        }
    }
}

@Composable private fun ColumnScope.RecentDrafts(
    s: Studio, back: () -> Unit, state: LazyListState, order: DraftOrder, sort: (DraftOrder) -> Unit,
    filter: DraftFilter, chooseFilter: (DraftFilter) -> Unit, query: String, edit: (String) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val resources = LocalResources.current
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    fun finishSearch() {
        focus.clearFocus()
        keyboard?.hide()
    }
    val heads = s.heads
    val saver = remember(heads) { selectionSaver(heads) }
    var selection by rememberSaveable(stateSaver = saver) { mutableStateOf(DraftSelection()) }
    val enabled = !s.blocked && !selection.pending
    val privateIds = s.privateIds
    val current = s.book?.id
    val damaged = s.damaged
    val zone = ZoneId.systemDefault()
    val today = LocalDate.now(zone)
    val term = query.trim()
    // Same-title numbers stay independent of filtering and modification order.
    val numbers = remember(heads) {
        buildMap<String, Int> {
            heads.groupBy { it.title }.values.filter { it.size > 1 }.forEach { peers ->
                peers.sortedBy { it.id }.forEachIndexed { index, head -> put(head.id, index + 1) }
            }
        }
    }
    val ordered = remember(heads, order) {
        when (order) {
            DraftOrder.RECENT -> heads // Notebook.index already orders by update time, then ID.
            DraftOrder.OLDEST -> heads.sortedBy { it.updated }
            DraftOrder.TITLE -> {
                val collator = Collator.getInstance(Locale.CHINA)
                heads.sortedWith(compareBy<Head, String>(collator) { it.title }.thenBy { it.id })
            }
        }
    }
    val filtered = term.isNotEmpty() || filter != DraftFilter.ALL
    val matches = remember(ordered, term, filter, privateIds, current) {
        ordered.matchingDrafts(term, filter, privateIds, current)
    }
    val matchIds = remember(matches) { matches.mapTo(linkedSetOf()) { it.id } }
    val groups = remember(matches, zone, order) {
        matches.groupBy { if (order == DraftOrder.TITLE) null else Instant.ofEpochMilli(it.updated).atZone(zone).toLocalDate() }
    }

    fun cancelSelection() {
        finishSearch()
        selection = DraftSelection()
    }
    BackHandler(enabled = selection.active && s.route == Route.LIBRARY && s.historyId == null) {
        if (!s.blocked) cancelSelection()
    }

    fun receive(format: SelectionMode, uri: Uri?) {
        val request = selection
        if (!request.pending || request.mode != format) {
            if (uri != null) s.message = resources.getString(R.string.library_expired)
            return
        }
        selection = request.finishExport()
        if (uri == null) return
        val ids = request.exportIds(format, s.heads.mapTo(hashSetOf()) { it.id })
        if (ids == null || s.route != Route.LIBRARY || s.historyId != null || s.blocked) {
            s.message = resources.getString(R.string.library_changed)
            return
        }
        s.exportBatch(ids, uri, format == SelectionMode.MARKDOWN)
    }
    val txt = rememberLauncherForActivityResult(remember { CreateDocument("text/plain") }) { receive(SelectionMode.TXT, it) }
    val markdown = rememberLauncherForActivityResult(remember { CreateDocument("text/markdown") }) { receive(SelectionMode.MARKDOWN, it) }

    Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        if (selection.active) {
            IconAction(Mark.CLOSE, stringResource(R.string.library_exit_pick), enabled, ::cancelSelection)
            Text(stringResource(R.string.library_count, selection.ids.size), Modifier.weight(1f).semantics { heading() }, fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold)
            val actionable = enabled && matchIds.isNotEmpty()
            IconAction(Mark.ALL, stringResource(if (filtered) R.string.library_pick_results else R.string.library_pick_all), actionable) {
                finishSearch()
                selection = selection.include(matchIds)
            }
            IconAction(Mark.INVERT, stringResource(if (filtered) R.string.library_invert_results else R.string.library_invert), actionable) {
                finishSearch()
                selection = selection.invert(matchIds)
            }
        } else {
            IconAction(Mark.BACK, stringResource(R.string.library_return), enabled, back)
            Text(stringResource(R.string.library_title), Modifier.weight(1f).semantics { heading() }, fontSize = 21.sp, fontWeight = FontWeight.SemiBold)
            if (heads.isNotEmpty()) IconAction(Mark.SELECT, stringResource(R.string.library_pick), enabled) {
                finishSearch()
                selection = DraftSelection(SelectionMode.PICK)
            }
            IconAction(Mark.GEAR, stringResource(R.string.library_settings), enabled) {
                finishSearch()
                s.settings(false)
            }
            IconAction(Mark.ADD, stringResource(R.string.library_new), enabled) {
                finishSearch()
                s.open(null)
            }
        }
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        val requester = remember { FocusRequester() }
        val hint = stringResource(R.string.library_search)
        if (query.isEmpty()) IconAction(Mark.SEARCH, stringResource(R.string.library_focus_search), enabled) {
            requester.requestFocus()
            keyboard?.show()
        } else IconAction(Mark.CLOSE, stringResource(R.string.library_clear), enabled) { edit("") }
        Field(query, hint, Modifier.weight(1f).focusRequester(requester), enabled = enabled, onEdit = edit)
        if (heads.size > 1) {
            LibraryMenu(Mark.SORT, "library-sort", stringResource(R.string.library_sort, stringResource(order.description)),
                enabled, DraftOrder.entries, order, { it.description }, ::finishSearch) {
                sort(it)
                state.requestScrollToItem(0)
            }
        }
        if (heads.isNotEmpty()) {
            LibraryMenu(Mark.FILTER, "library-filter", stringResource(R.string.library_filter, stringResource(filter.label)),
                enabled, DraftFilter.entries, filter, { it.label }, ::finishSearch) {
                chooseFilter(it)
                state.requestScrollToItem(0)
            }
        }
    }
    if (!selection.active && query.isEmpty()) ShelfLinks(s, ::finishSearch)
    LazyColumn(Modifier.fillMaxWidth().weight(1f), state = state, contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp)) {
        if (damaged > 0) item(key = "damage", contentType = "message") {
            Text(stringResource(R.string.library_damaged, damaged), color = colors.error,
                fontSize = 14.sp, modifier = Modifier.padding(vertical = 8.dp))
        }
        if (matches.isEmpty()) item(key = "empty", contentType = "message") {
            Text(when {
                filtered -> stringResource(R.string.library_no_match)
                damaged > 0 -> stringResource(R.string.library_unreadable)
                else -> stringResource(R.string.library_empty)
            }, Modifier.padding(vertical = 20.dp), color = colors.onSurfaceVariant)
            if (filtered) IconCommand(Mark.RETRY, stringResource(R.string.library_reset), enabled = enabled) {
                chooseFilter(DraftFilter.ALL)
                edit("")
            }
        }
        groups.forEach { (day, drafts) ->
            item(key = day?.toEpochDay() ?: "titles", contentType = "day") {
                val label = when (day) {
                    null -> stringResource(R.string.library_by_title)
                    today -> stringResource(R.string.library_today)
                    today.minusDays(1) -> stringResource(R.string.library_yesterday)
                    else -> if (day.year == today.year) stringResource(R.string.library_month_day, day.monthValue, day.dayOfMonth)
                        else stringResource(R.string.library_full_date, day.year, day.monthValue, day.dayOfMonth)
                }
                Row(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 3.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(label, Modifier.weight(1f).semantics { heading() }, fontSize = 14.sp,
                        fontWeight = FontWeight.Medium, color = colors.onSurfaceVariant)
                    if (day == groups.keys.first()) {
                        val count = if (filter != DraftFilter.ALL) stringResource(R.string.library_filtered, stringResource(filter.label), matches.size)
                            else stringResource(if (filtered) R.string.library_found else R.string.library_total, matches.size)
                        Text(count, fontSize = 13.sp, color = colors.onSurfaceVariant)
                    }
                }
            }
            items(drafts, key = { it.id }, contentType = { "draft" }) { head ->
                val instant = Instant.ofEpochMilli(head.updated).atZone(zone)
                DraftRow(head, clock.format(instant), if (day == null) date.format(instant) else null, numbers[head.id],
                    head.id == current, head.id in privateIds, enabled, term, selection.active, { head.id in selection.ids },
                    onToggle = {
                        finishSearch()
                        selection = selection.invert(setOf(head.id))
                    }, onOpen = {
                        finishSearch()
                        s.open(head.id)
                    }, onHistory = {
                        finishSearch()
                        s.history(head.id)
                    })
            }
        }
    }
    if (selection.ids.isNotEmpty()) {
        val outside = remember(selection.ids, matchIds) { selection.ids.count { it !in matchIds } }
        val alreadyPrivate = remember(selection.ids, privateIds) { selection.ids.count { it in privateIds } }
        BatchActions(selection.ids.size, outside, alreadyPrivate, enabled, ::finishSearch, onPrivate = {
            if (!s.blocked && !selection.pending) s.batchPrivate(selection.ids.toList())
        }, onExport = { format ->
            val request = selection.beginExport(format, ordered.map { it.id })
            if (request == null) {
                s.message = resources.getString(R.string.library_changed)
            } else if (!s.blocked) {
                val before = selection
                selection = request
                try {
                    val name = resources.getString(R.string.library_collection)
                    if (format == SelectionMode.MARKDOWN) markdown.launch("$name.md") else txt.launch("$name.txt")
                } catch (_: RuntimeException) {
                    selection = before
                    s.message = resources.getString(R.string.library_no_picker)
                }
            }
        })
    }
}

@Composable private fun <T> LibraryMenu(
    mark: Mark, tag: String, description: String, enabled: Boolean, choices: List<T>, value: T,
    label: (T) -> Int, finishSearch: () -> Unit, pick: (T) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box(Modifier.testTag(tag)) {
        IconAction(mark, description, enabled, selected = value != choices.first()) {
            finishSearch()
            open = true
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            choices.forEach { choice ->
                DropdownMenuItem(text = { Text(stringResource(label(choice))) },
                    modifier = Modifier.semantics { selected = value == choice },
                    leadingIcon = { RadioButton(selected = value == choice, onClick = null) },
                    onClick = { open = false; pick(choice) })
            }
        }
    }
}

private enum class BatchAction { EXPORT, PRIVATE }

@Composable private fun BatchActions(
    count: Int, outside: Int, alreadyPrivate: Int, enabled: Boolean, finishSearch: () -> Unit,
    onPrivate: () -> Unit, onExport: (SelectionMode) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    var dialog by remember { mutableStateOf<BatchAction?>(null) }
    val hidden = if (outside > 0) stringResource(R.string.library_hidden, outside) else ""
    HorizontalDivider(color = colors.outlineVariant)
    if (hidden.isNotEmpty()) Text(hidden, Modifier.padding(start = 20.dp, top = 6.dp), fontSize = 13.sp,
        lineHeight = 18.sp, color = colors.onSurfaceVariant)
    val exportLabel = stringResource(if (count == 1) R.string.library_export else R.string.library_merge)
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceEvenly) {
        IconCommand(Mark.LOCK, stringResource(if (alreadyPrivate == count) R.string.library_all_private else R.string.library_make_private),
            enabled = enabled && alreadyPrivate < count) {
            finishSearch()
            dialog = BatchAction.PRIVATE
        }
        IconCommand(if (count == 1) Mark.EXPORT else Mark.MERGE, exportLabel, enabled = enabled, primary = true) {
            finishSearch()
            dialog = BatchAction.EXPORT
        }
    }
    when (dialog) {
        BatchAction.PRIVATE -> AlertDialog(onDismissRequest = { dialog = null },
            title = { Text(stringResource(R.string.library_private_title, count)) },
            text = { Text(hidden + stringResource(R.string.library_private_note), Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = {
                IconCommand(Mark.LOCK, stringResource(R.string.library_make_private), enabled = enabled, primary = true) {
                    dialog = null
                    onPrivate()
                }
            },
            dismissButton = { IconCommand(Mark.CLOSE, stringResource(R.string.library_cancel)) { dialog = null } })
        BatchAction.EXPORT -> AlertDialog(onDismissRequest = { dialog = null },
            title = { Text(stringResource(R.string.library_export_title, count)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    val privacy = if (alreadyPrivate > 0) stringResource(R.string.library_export_private, alreadyPrivate) else ""
                    Text(hidden + privacy + stringResource(R.string.library_export_note))
                    for ((mode, title) in listOf(SelectionMode.TXT to R.string.library_txt, SelectionMode.MARKDOWN to R.string.library_md)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(title), Modifier.weight(1f))
                            IconCommand(Mark.EXPORT, stringResource(title)) { dialog = null; onExport(mode) }
                        }
                    }
                }
            }, confirmButton = { IconCommand(Mark.CLOSE, stringResource(R.string.library_cancel)) { dialog = null } })
        null -> Unit
    }
}

@Composable private fun DraftRow(
    head: Head, time: String, day: String?, number: Int?, current: Boolean, privateDraft: Boolean,
    enabled: Boolean, term: String, selecting: Boolean, isChecked: () -> Boolean,
    onToggle: () -> Unit, onOpen: () -> Unit, onHistory: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val checked = selecting && isChecked()
    val suffix = number?.let { stringResource(R.string.library_duplicate, it) }
    val detail = listOfNotNull(day, suffix, if (current) stringResource(R.string.library_current) else null,
        if (privateDraft) stringResource(R.string.library_private) else null).joinToString("　")
    val action = if (selecting) Modifier.toggleable(checked, enabled, Role.Checkbox) { onToggle() }
        else Modifier.combinedClickable(enabled = enabled, role = Role.Button, onClickLabel = stringResource(R.string.library_open),
            onLongClickLabel = stringResource(R.string.library_long_pick), onLongClick = onToggle, onClick = onOpen)
    Row(Modifier.fillMaxWidth().then(action)) {
        Column(Modifier.weight(1f).padding(end = 8.dp, top = 10.dp, bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(excerpt(head.title, term, colors.primary), fontWeight = FontWeight.SemiBold, fontSize = 17.sp,
                lineHeight = 24.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (head.preview.isNotBlank()) Text(excerpt(head.preview, term, colors.primary), color = colors.onSurfaceVariant,
                fontSize = 14.sp, lineHeight = 21.sp, maxLines = if (number != null || term.isNotEmpty()) 2 else 1,
                overflow = TextOverflow.Ellipsis)
            if (detail.isNotEmpty()) Text(detail, color = if (current) colors.primary else colors.onSurfaceVariant,
                fontSize = 13.sp, lineHeight = 19.sp)
        }
        Column(Modifier.widthIn(min = 58.dp).padding(top = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(time, color = colors.onSurfaceVariant, fontSize = 13.sp, lineHeight = 19.sp)
            if (selecting) {
                Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                    Checkbox(checked, onCheckedChange = null, enabled = enabled)
                }
            } else {
                IconAction(Mark.HISTORY, stringResource(R.string.library_history_label, head.title, suffix.orEmpty()), enabled, onHistory)
            }
        }
    }
    HorizontalDivider(color = colors.outlineVariant)
}

// Bring a match near the end of a long summary into the visible lines.
private fun excerpt(value: String, term: String, highlight: Color) = buildAnnotatedString {
    val match = if (term.isEmpty()) -1 else value.indexOf(term, ignoreCase = true)
    if (match < 0) append(value) else {
        if (match > 5) append('…') else append(value, 0, match)
        val start = length
        append(value, match, value.length)
        addStyle(SpanStyle(color = highlight, fontWeight = FontWeight.SemiBold), start, start + term.length)
    }
}

@Composable private fun History(
    s: Studio, id: String, state: LazyListState, back: () -> Unit, view: (String) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val enabled = !s.blocked
    val zone = ZoneId.systemDefault()
    val name = remember(s.heads, id) { s.heads.firstOrNull { it.id == id }?.title }
    val latest = s.latestNonBlankKey
    val snapshots = s.versions
    val versions = remember(snapshots, latest) {
        snapshots.sortedWith(compareByDescending<Version> { it.key == latest }.thenByDescending { it.time })
    }
    val unreadable = s.historyCurrent == null
    PageBar(stringResource(R.string.library_history), back, stringResource(R.string.library_checkpoint),
        enabled && !unreadable, s::checkpoint)
    LazyColumn(Modifier.fillMaxSize(), state = state, contentPadding = PaddingValues(horizontal = 22.dp, vertical = 8.dp)) {
        if (latest != null || unreadable) item(key = "notice", contentType = "message") {
            Text(stringResource(if (unreadable) R.string.library_missing_current else R.string.library_blank_prompt),
                color = colors.onSurfaceVariant, fontSize = 15.sp, lineHeight = 23.sp)
        } else if (name != null) item(key = "name", contentType = "title") {
            Text(name, Modifier.padding(bottom = 12.dp), fontSize = 18.sp, fontWeight = FontWeight.Medium,
                lineHeight = 26.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (versions.isEmpty()) item(key = "empty", contentType = "message") {
            Text(stringResource(if (enabled) R.string.library_history_empty else R.string.library_history_loading), color = colors.onSurfaceVariant)
        }
        items(versions, key = { "version:${it.key}" }, contentType = { "version" }) { version ->
            Row(Modifier.fillMaxWidth().clickable(enabled, role = Role.Button, onClickLabel = stringResource(R.string.library_open_version)) {
                view(version.key)
            }.padding(vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(end = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (version.key == latest) Text(stringResource(R.string.library_recent_nonblank),
                        Modifier.testTag("history-recent"), color = colors.primary, fontWeight = FontWeight.SemiBold)
                    Text(stamp.format(Instant.ofEpochMilli(version.time).atZone(zone)), fontSize = 15.sp,
                        fontWeight = FontWeight.Medium, lineHeight = 22.sp)
                    if (version.reason.isNotBlank()) Text(version.reason, color = colors.onSurfaceVariant, fontSize = 14.sp)
                    Text(listOf(version.title, version.preview).filter { it.isNotBlank() }.joinToString("　"),
                        maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 15.sp, lineHeight = 23.sp)
                }
                Glyph(Mark.ARROW, colors.onSurfaceVariant, Modifier.size(17.dp))
            }
            HorizontalDivider(color = colors.outlineVariant)
        }
    }
}

private enum class PreviewTab(val label: Int, val tag: String) {
    DIFF(R.string.library_diff, "history-diff"), VERSION(R.string.library_version, "history-version"),
    CURRENT(R.string.library_now, "history-current"),
}

private class PreviewBody(val counts: WritingCounts, val sections: List<IntRange>)
private class PreviewData(val version: PreviewBody, val current: PreviewBody?, val diff: HistoryDiff?)

@Composable private fun VersionPreview(s: Studio, draft: Draft, version: Version?, back: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val prefs = s.prefs
    val current = s.historyCurrent?.takeIf { it.id == draft.id }
    val zone = ZoneId.systemDefault()
    val time = stamp.format(Instant.ofEpochMilli(version?.time ?: draft.updated).atZone(zone))
    val now = current?.let { stamp.format(Instant.ofEpochMilli(it.updated).atZone(zone)) }
    var confirm by remember { mutableStateOf(false) }
    var tab by rememberSaveable { mutableStateOf(if (current == null) PreviewTab.VERSION else PreviewTab.DIFF) }
    val data by produceState<PreviewData?>(null, draft, current, prefs.punctuation, prefs.englishWords) {
        value = withContext(Dispatchers.Default) {
            fun body(d: Draft): PreviewBody {
                ensureActive()
                val counts = writingCounts(d.text, d.ink, prefs.punctuation, prefs.englishWords)
                ensureActive()
                return PreviewBody(counts, previewSections(d.text))
            }
            val saved = body(draft)
            val live = current?.let(::body)
            ensureActive()
            PreviewData(saved, live, current?.let { compareHistory(draft, it) })
        }
    }
    PageBar(stringResource(R.string.library_preview), back, stringResource(R.string.library_recover),
        !s.blocked && tab != PreviewTab.CURRENT) { confirm = true }
    if (current != null) Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)
        .background(colors.surfaceVariant, RoundedCornerShape(15.dp)).padding(3.dp).selectableGroup(),
        verticalAlignment = Alignment.CenterVertically) {
        PreviewTab.entries.forEach { choice ->
            val active = choice == tab
            Box(Modifier.weight(1f).testTag(choice.tag)
                .segmentInk(active, colors.secondaryContainer)
                .selectable(active, role = Role.Tab) { tab = choice }.heightIn(min = 48.dp).padding(vertical = 6.dp),
                contentAlignment = Alignment.Center) {
                Text(stringResource(choice.label), textAlign = TextAlign.Center, fontSize = 16.sp, lineHeight = 24.sp,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (active) colors.onSecondaryContainer else colors.onSurfaceVariant)
            }
        }
    }
    HorizontalDivider(color = colors.outlineVariant)
    val review = data
    val content = Modifier.fillMaxSize().arrive(tab, tab.ordinal)
    if (review == null) Text(stringResource(R.string.library_comparing), Modifier.padding(22.dp), color = colors.onSurfaceVariant)
    else key(tab) {
        val diff = review.diff.takeIf { tab == PreviewTab.DIFF }
        val showingCurrent = tab == PreviewTab.CURRENT && current != null
        val source = if (showingCurrent) requireNotNull(current) else draft
        val sections = if (showingCurrent) review.current?.sections.orEmpty() else review.version.sections
        val ink = colors.primary
        LazyColumn(content.testTag("history-ready"), contentPadding = PaddingValues(horizontal = 22.dp, vertical = 12.dp)) {
            item(key = "info", contentType = "info") {
                if (!showingCurrent) VersionInfo(R.string.library_version, time, review.version.counts)
                if ((showingCurrent || diff != null) && now != null && review.current != null) {
                    VersionInfo(R.string.library_now, now, review.current.counts)
                }
                if (current == null) Text(stringResource(R.string.library_missing_current), color = colors.onSurfaceVariant)
                if (!showingCurrent) Text(stringResource(R.string.library_copy_note),
                    color = colors.onSurfaceVariant, fontSize = 14.sp, lineHeight = 21.sp)
                if (source.ink.isNotEmpty() || (diff != null && !current?.ink.isNullOrEmpty())) {
                    Text(stringResource(if (prefs.markAi) R.string.library_ai_hint else R.string.library_ai_color),
                        color = colors.primary, fontSize = 14.sp, lineHeight = 21.sp)
                }
                HorizontalDivider(Modifier.padding(vertical = 14.dp), color = colors.outlineVariant)
            }
            if (diff != null && current != null) {
                item(key = "summary", contentType = "summary") {
                    val summary = when {
                        diff.sameText && diff.sameInk -> stringResource(R.string.library_same)
                        diff.sameText -> stringResource(R.string.library_ink_changed)
                        diff.added + diff.removed == 0 -> stringResource(R.string.library_spacing_changed)
                        else -> stringResource(R.string.library_changes, diff.added, diff.removed)
                    }
                    Text(summary, Modifier.testTag("history-summary").semantics { heading() }, fontWeight = FontWeight.Medium)
                    if (diff.grouped) Text(stringResource(R.string.library_grouped), fontSize = 14.sp, color = colors.onSurfaceVariant)
                    if (diff.changes.size < diff.added + diff.removed) Text(stringResource(R.string.library_limited, diff.changes.size),
                        fontSize = 14.sp, color = colors.onSurfaceVariant)
                }
                if (diff.inkExcerpt != null) item(key = "ink", contentType = "ink") {
                    SectionTitle(stringResource(R.string.library_version))
                    PreviewText(draft, diff.inkExcerpt, ink, prefs, draft.text.indices)
                    SectionTitle(stringResource(R.string.library_now))
                    PreviewText(current, diff.inkExcerpt, ink, prefs, current.text.indices)
                }
                items(diff.changes, key = { if (it.added) it.number else -it.number }, contentType = { "change" }) { change ->
                    val label = if (change.added) R.string.library_added else R.string.library_removed
                    Text(stringResource(label, change.number), Modifier.padding(top = 18.dp, bottom = 4.dp),
                        color = if (change.added) colors.primary else colors.error, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    PreviewText(if (change.added) current else draft, change.excerpt, ink, prefs, change.range)
                }
            } else {
                if (sections.isEmpty()) item(key = "empty", contentType = "message") {
                    Text(stringResource(R.string.library_blank), color = colors.onSurfaceVariant)
                }
                items(sections, key = { it.first }, contentType = { "text" }) { range ->
                    PreviewText(source, range, ink, prefs)
                }
            }
        }
    }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false },
        title = { Text(stringResource(R.string.library_copy_title)) },
        text = { Text(stringResource(R.string.library_copy_body, time), Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = {
            IconCommand(Mark.COPY, stringResource(R.string.library_recover), Modifier.testTag("history-confirm"),
                enabled = !s.blocked, primary = true) {
                confirm = false
                if (s.preview === draft) s.recover()
            }
        },
        dismissButton = { IconCommand(Mark.CLOSE, stringResource(R.string.library_cancel)) { confirm = false } })
}

@Composable private fun VersionInfo(label: Int, time: String, counts: WritingCounts) {
    Text(stringResource(R.string.library_info, stringResource(label), time), fontWeight = FontWeight.Medium,
        fontSize = 15.sp, lineHeight = 22.sp)
    Text(stringResource(R.string.library_stats, counts.total, counts.ai), Modifier.padding(bottom = 10.dp),
        color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 14.sp, lineHeight = 21.sp)
}

@Composable private fun PreviewText(draft: Draft, range: IntRange, ink: Color, prefs: Preferences, whole: IntRange = range) {
    val content = remember(draft, range, ink, whole, prefs.markAi) {
        buildAnnotatedString {
            if (range.first > whole.first) append('…')
            append(previewText(draft, range, ink, prefs.markAi))
            if (range.last < whole.last) append('…')
        }
    }
    Text(content, fontSize = prefs.size.sp, lineHeight = (prefs.spacing * prefs.size).sp,
        fontFamily = if (prefs.serif) FontFamily.Serif else FontFamily.SansSerif)
}

internal fun previewText(draft: Draft, range: IntRange, inkColor: Color, underline: Boolean = true) = buildAnnotatedString {
    append(draft.text, range.first, range.last + 1)
    val style = SpanStyle(color = inkColor, textDecoration = if (underline) TextDecoration.Underline else null)
    draft.ink.clippedInk(range.first, range.last + 1).forEach { addStyle(style, it.start, it.end) }
}
