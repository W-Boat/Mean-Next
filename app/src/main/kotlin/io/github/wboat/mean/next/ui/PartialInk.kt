package io.github.wboat.mean.next.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.unit.dp

private const val stops = "。！？!?…．."
private const val closers = "\"'”’）】」』〕〉》)]}»"
private const val breaks = "\r\n\u2028\u2029"

/** Offsets belong to the exact candidate shown. Gaps stay in the source, including CRLF. */
internal class InkSentences(private val answer: String) {
    private val ranges = buildList {
        var at = 0
        while (at < answer.length) {
            if (answer[at].isWhitespace()) { at++; continue }
            val start = at
            while (at < answer.length && answer[at] !in breaks) {
                val ch = answer[at++]
                if (ch !in stops) continue
                // Keep decimals, dotted names and ordered-list markers intact.
                if (ch == '.' && at < answer.length && !answer[at].isWhitespace() &&
                    answer[at] !in stops && answer[at] !in closers) continue
                if (ch == '.' && at > start + 1 && answer[start].isDigit() &&
                    (start until at - 1).all { answer[it].isDigit() }) continue
                while (at < answer.length && (answer[at] in stops || answer[at] in closers)) at++
                break
            }
            var end = at
            while (answer[end - 1].isWhitespace()) end--
            add(start until end)
        }
    }
    val size get() = ranges.size
    operator fun get(index: Int) = answer.substring(ranges[index])

    /** Preview and adoption share this string. Never copy deselected words between two picks. */
    fun compose(selected: Set<Int>): String = buildString {
        var previous = -1
        for (i in ranges.indices) {
            if (i !in selected) continue
            val start = ranges[i].first
            val end = ranges[i].last + 1
            val gap = if (i == 0) 0 else ranges[i - 1].last + 1
            val previousEnd = if (previous < 0) 0 else ranges[previous].last + 1
            if (previous == i - 1) {
                append(answer, gap, start)
            } else {
                // Keep the destination paragraph's indent. If the skipped passage crossed
                // paragraphs, retain a line separator even when the next pick is mid-line.
                val line = (start - 1 downTo previousEnd).firstOrNull { answer[it] in breaks }
                if (previous < 0) {
                    if (line != null && line >= gap) append(answer, line + 1, start)
                } else if (line == null || line >= gap) {
                    append(answer, gap, start)
                } else {
                    if (answer[line] == '\n' && line > 0 && answer[line - 1] == '\r') append('\r')
                    append(answer[line])
                }
            }
            append(answer, start, if (i == ranges.lastIndex) answer.length else end)
            previous = i
        }
    }
}

@Composable internal fun PartialInk(q: Question, enabled: Boolean, adopt: (String) -> Unit) {
    if (!q.complete || q.running || q.stale || q.viewing >= 0) return
    val answer = q.chosen
    val pick = q.pick
    if (remember(answer) { answer.isBlank() }) return
    var open by remember(q, pick, answer) { mutableStateOf(false) }
    InlineAction("选句采纳", Modifier.testTag("partial-open"), enabled, mark = Mark.SELECT) { open = true }
    if (!open) return

    // Keep this modal above the full-answer actions. Neither the answer nor the preview
    // is put in saved instance state. Changing candidates closes the old selection.
    val parts = remember(answer) { InkSentences(answer) }
    val chosen = remember(parts) { mutableStateMapOf<Int, Boolean>() }
    val list = rememberLazyListState()
    var preview by remember(parts) { mutableStateOf<String?>(null) }
    var compare by remember(parts) { mutableStateOf(false) }
    val original = if (q.rewrite) q.target.text else q.quote
    val value = preview
    fun back() {
        if (value == null) open = false else { preview = null; compare = false }
    }
    Dialog(onDismissRequest = ::back) {
        val colors = MaterialTheme.colorScheme
        Surface(shape = MaterialTheme.shapes.extraLarge, color = colors.surface) {
            Column(Modifier.fillMaxWidth().heightIn(max = 560.dp).padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text(if (value == null) "选句 · ${chosen.size}/${parts.size}" else "写入预览",
                    Modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.titleMedium)
                if (value == null) {
                    LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false).testTag("partial-list"), state = list) {
                        items(parts.size, key = { it }) { index ->
                            val checked = index in chosen
                            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("partial-sentence-$index")
                                .toggleable(checked, enabled, Role.Checkbox) {
                                    if (it) chosen[index] = true else chosen.remove(index)
                                }.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Checkbox(checked, onCheckedChange = null, enabled = enabled)
                                Text(parts[index], Modifier.weight(1f), color = if (checked) colors.primary else colors.onSurface)
                            }
                        }
                    }
                } else {
                    LazyColumn(Modifier.weight(1f, fill = false).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (original.isNotBlank()) item {
                            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("partial-compare")
                                .toggleable(compare, enabled, Role.Checkbox) { compare = it },
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Checkbox(compare, onCheckedChange = null, enabled = enabled)
                                Text("对照原文")
                            }
                        }
                        if (compare) item { Text(original, Modifier.testTag("partial-original")) }
                        item { InlineNote(when {
                            q.rewrite && original == value -> "所选内容与原文相同，请重选"
                            q.rewrite -> "以下内容将替换整段选文"
                            else -> "以下内容将写在原文之后"
                        }) }
                        item { Text(value, Modifier.testTag("partial-result"), color = colors.primary) }
                    }
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = ::back, modifier = Modifier.weight(1f)) { Text(if (value == null) "取消" else "重选") }
                    if (value == null) {
                        TextButton(onClick = { preview = parts.compose(chosen.keys) }, enabled = enabled && chosen.isNotEmpty(),
                            modifier = Modifier.weight(1.6f).testTag("partial-preview")) { Text("预览") }
                    } else {
                        TextButton(onClick = {
                            if (open && enabled && q.complete && !q.running && !q.stale && q.viewing < 0 &&
                                q.pick == pick && q.chosen == answer && value.isNotBlank()) {
                                open = false
                                adopt(value)
                            }
                        }, enabled = enabled && (!q.rewrite || original != value),
                            modifier = Modifier.weight(1.6f).testTag("partial-adopt")) {
                            Text(if (q.rewrite) "替换原文" else "写入所选")
                        }
                    }
                }
            }
        }
    }
}
