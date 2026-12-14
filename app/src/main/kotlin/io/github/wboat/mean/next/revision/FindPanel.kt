package io.github.wboat.mean.next.revision

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.wboat.mean.next.R
import io.github.wboat.mean.next.ui.*
import kotlinx.coroutines.delay

internal class FindInput(selection: String) {
    var query by mutableStateOf(selection)
    var replacement by mutableStateOf("")
    var replacing by mutableStateOf(false)
    var caseSensitive by mutableStateOf(false)
    var selectionOnly by mutableStateOf(false)
}

@Composable internal fun FindPanel(s: Studio, doc: RevisionDocument, origin: Bounds, input: FindInput) {
    val replacing = input.replacing
    val search = Search(input.query, input.caseSensitive, if (input.selectionOnly) origin else doc.all)
    var result by remember(doc, search) { mutableStateOf<Matches?>(null) }
    var current by remember(doc, search) { mutableIntStateOf(-1) }
    var all by remember(doc, search) { mutableStateOf(true) }
    val exceptions = remember(doc, search) { mutableStateSetOf<Int>() }
    var preview by remember(doc, search) { mutableStateOf<Prepare?>(null) }
    val list = rememberLazyListState()
    val away by remember(list) { derivedStateOf { list.firstVisibleItemIndex > 0 } }
    var first by remember(doc, search) { mutableIntStateOf(0) }
    fun jump(found: Matches, index: Int) {
        if (index !in 0 until found.size || !doc.current(s.book) || s.desk != "find") return
        current = index
        s.highlight(found.ranges, index)
        s.jumpTo(found.start(index), found.end(index))
    }
    DisposableEffect(s, doc, search) {
        onDispose { s.highlight(emptyList(), -1) }
    }
    LaunchedEffect(doc, search) {
        list.requestScrollToItem(0)
        if (search.query.isEmpty()) return@LaunchedEffect
        delay(120)
        val found = doc.find(search)
        if (!doc.current(s.book) || s.desk != "find" || input.query != search.query || input.caseSensitive != search.caseSensitive ||
            (if (input.selectionOnly) origin else doc.all) != search.bounds) return@LaunchedEffect
        result = found
        if (found.size > 0) {
            first = found.atOrAfter(origin.start)
            jump(found, first)
        }
    }
    preview?.let { PreviewPanel(s, doc, it, true) { preview = null }; return }
    val found = result ?: Matches.None
    val count = found.size
    val selected = Picks(all, exceptions.toSet())
    val chosen = selected.count(count)
    val colors = MaterialTheme.colorScheme
    fun step(delta: Int) {
        if (count == 0) return
        val index = (current + count + delta) % count
        jump(found, index)
        first = index
        list.requestScrollToItem(0)
    }
    fun prepare(picks: Picks) {
        val value = input.replacement
        preview = { check -> found.replace(doc.text, value, picks, check) }
    }
    Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Field(input.query, stringResource(R.string.revision_find_field), Modifier.weight(1f).heightIn(max = 76.dp).testTag("find-text"),
            singleLine = false) { input.query = it }
        if (away) IconAction(Mark.FIRST, stringResource(R.string.revision_controls)) { list.requestScrollToItem(0) }
        IconAction(Mark.PREVIOUS, stringResource(R.string.revision_previous), enabled = count > 0) { step(-1) }
        IconAction(Mark.NEXT, stringResource(R.string.revision_next), enabled = count > 0) { step(1) }
        IconAction(Mark.CLOSE, stringResource(R.string.revision_close_find)) { s.closeDesk() }
    }
    LazyColumn(Modifier.fillMaxWidth().testTag("find-results"), state = list) {
        item(key = "controls", contentType = "controls") {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                if (count > 0) {
                    val announce = stringResource(R.string.revision_announce, current + 1, count)
                    Text(stringResource(R.string.revision_count, current + 1, count),
                        Modifier.padding(horizontal = 8.dp).clearAndSetSemantics {
                            this[SemanticsProperties.TestTag] = "find-count"
                            contentDescription = announce
                            liveRegion = LiveRegionMode.Polite
                        }, color = colors.primary, fontSize = 14.sp)
                }
                TextButton(onClick = { input.replacing = !replacing }, modifier = Modifier.testTag("find-replace")
                    .heightIn(min = 48.dp).semantics { this.selected = replacing }) {
                    Glyph(Mark.REPLACE, colors.primary, Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.revision_replace))
                }
                if (!origin.empty) Option(stringResource(R.string.revision_part), input.selectionOnly) { input.selectionOnly = it }
                Option(stringResource(R.string.revision_case), input.caseSensitive) { input.caseSensitive = it }
                IconAction(Mark.RETURN, stringResource(R.string.revision_origin)) { s.returnToOrigin() }
            }
            if (replacing) {
                Field(input.replacement, stringResource(R.string.revision_replace_field), Modifier.testTag("replace-text"),
                    singleLine = false) { input.replacement = it }
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                    Option(stringResource(R.string.revision_pick_all), count > 0 && chosen == count, count > 0) {
                        all = it
                        exceptions.clear()
                    }
                    TextButton(onClick = { prepare(Picks(false, setOf(current))) }, enabled = current >= 0,
                        modifier = Modifier.testTag("find-current").heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.revision_current))
                    }
                    TextButton(onClick = { prepare(selected) }, enabled = chosen > 0,
                        modifier = Modifier.testTag("find-preview").heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.revision_chosen, chosen))
                    }
                }
            }
            if (count == 0) Notice(stringResource(when {
                input.query.isEmpty() -> R.string.revision_query_hint
                result == null -> R.string.revision_working
                input.selectionOnly -> R.string.revision_none_selected
                else -> R.string.revision_none
            }))
        }
        // Start at the requested match and wrap in document order. Navigation keeps controls in view.
        val offset = first
        items(count, key = { found.start((offset + it) % count) }, contentType = { "match" }) { row ->
            val index = (offset + row) % count
            val active = index == current
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                .then(if (active) Modifier.background(colors.secondaryContainer) else Modifier),
                verticalAlignment = Alignment.CenterVertically) {
                if (replacing) {
                    val label = stringResource(R.string.revision_pick_one, index + 1)
                    Checkbox(index in selected, onCheckedChange = {
                        if (!exceptions.add(index)) exceptions.remove(index)
                    }, modifier = Modifier.size(48.dp).semantics { contentDescription = label })
                }
                val start = found.start(index)
                val end = found.end(index)
                Row(Modifier.weight(1f).heightIn(min = 48.dp).semantics { this.selected = active }
                    .clickable(role = Role.Button) { jump(found, index) }.padding(8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text((index + 1).toString(), Modifier.padding(end = 8.dp), color = colors.onSurfaceVariant, fontSize = 13.sp)
                    ContextLine(doc.text, start, end, doc.text.excerpt(start, end).replace("\r\n", "↵")
                        .replace('\n', '↵').replace('\r', '↵'), primary = true)
                }
            }
        }
    }
}
