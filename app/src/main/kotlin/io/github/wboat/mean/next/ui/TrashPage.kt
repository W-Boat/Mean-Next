package io.github.wboat.mean.next.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.wboat.mean.next.store.Head
import io.github.wboat.mean.next.store.Shelf
import java.time.Instant
import java.time.ZoneId

internal fun Shelf.trashRows(heads: List<Head>): List<Head> = heads.filter { place(it.id).trashed > 0L }
    .sortedByDescending { place(it.id).trashed }

internal fun Shelf.dueForRemoval(id: String, now: Long): Boolean {
    val then = place(id).trashed
    return then > 0 && now >= then && (now - then) / 86_400_000L >= retention
}

internal fun Shelf.restorePlaces(ids: Collection<String>): Shelf {
    val catalog = books.associateBy { it.id }
    return changePlaces(ids.filter { place(it).trashed > 0L }) { p ->
        val book = catalog[p.book]
        val volume = book?.volumes?.find { it.id == p.volume }
        p.copy(book = book?.id.orEmpty(), volume = volume?.id.orEmpty(), trashed = 0L)
    }
}

@Composable internal fun TrashPage(s: Studio) {
    val shelf = s.shelf
    val heads = s.allHeads
    val rows = remember(heads, shelf) { shelf.trashRows(heads) }
    val byId = remember(rows) { rows.associateBy { it.id } }
    val now = remember(rows, shelf.retention) { System.currentTimeMillis() }
    val due = remember(byId, now, shelf) { byId.keys.filterTo(linkedSetOf()) { shelf.dueForRemoval(it, now) } }
    val enabled = !s.blocked
    val colors = MaterialTheme.colorScheme
    val zone = ZoneId.systemDefault()
    var selection by remember(rows) { mutableStateOf(emptySet<String>()) }
    var pending by remember(rows, shelf) { mutableStateOf(emptySet<String>()) }
    val picking = selection.isNotEmpty()
    fun restore(ids: Set<String>) {
        s.editShelf(shelf.restorePlaces(ids)); selection = emptySet()
    }
    BackHandler(enabled = picking && enabled) { selection = emptySet() }
    Column(Modifier.fillMaxSize().testTag("trash-page")) {
        if (picking) {
            Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconAction(Mark.CLOSE, "退出多选", enabled) { selection = emptySet() }
                Text("已选 ${selection.size} 篇", Modifier.weight(1f))
                TextButton({ selection = byId.keys }, enabled = enabled) { Text("全选") }
            }
        }
        LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
            if (!picking) item {
                ShelfHint("建议保留 ${shelf.retention} 天。到期后仍需确认才会删除。")
                ShelfStrip {
                    listOf(7, 30, 90).forEach { days ->
                        FilterChip(shelf.retention == days, { s.editShelf(shelf.copy(retention = days)) },
                            label = { Text("$days 天") }, enabled = enabled, modifier = Modifier.testTag("trash-days-$days"))
                    }
                }
                if (rows.isEmpty()) ShelfHint("回收站为空。") else ShelfStrip {
                    TextButton({ selection = byId.keys }, enabled = enabled) { Text("全选 ${rows.size} 篇") }
                    if (due.isNotEmpty()) TextButton({ pending = due }, enabled = enabled) { Text("清理到期的 ${due.size} 篇") }
                    TextButton({ pending = byId.keys }, enabled = enabled) { Text("清空回收站", color = colors.error) }
                }
            }
            items(rows, key = { it.id }) { head ->
                val p = shelf.place(head.id)
                val date = Instant.ofEpochMilli(p.trashed).atZone(zone).toLocalDate()
                val checked = head.id in selection
                val title = head.title.ifBlank { "无标题" }
                fun toggle() { selection = if (checked) selection - head.id else selection + head.id }
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (picking) Checkbox(checked, { toggle() }, enabled = enabled)
                    Column(Modifier.weight(1f).heightIn(min = 56.dp).combinedClickable(enabled = enabled,
                        onLongClickLabel = "多选", onClickLabel = "选择$title", onLongClick = { toggle() }, onClick = { toggle() })
                        .padding(horizontal = 10.dp, vertical = 10.dp)) {
                        Text(title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(listOfNotNull(shelf.location(p), "归档".takeIf { p.archived }, "私密".takeIf { head.id in s.privateIds }).joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text("$date 移入" + if (head.id in due) " · 已到期" else "", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    }
                    if (!picking) {
                        IconCommand(Mark.UNDO, "还原$title", Modifier.testTag("trash-restore-${head.id}"), enabled = enabled) { restore(setOf(head.id)) }
                        IconCommand(Mark.DELETE, "永久删除$title", Modifier.testTag("trash-delete-${head.id}"), enabled = enabled, danger = true) { pending = setOf(head.id) }
                    }
                }
            }
        }
        if (picking) ShelfStrip {
            TextButton({ restore(selection) }, enabled = enabled) { Text("还原所选") }
            TextButton({ pending = selection }, enabled = enabled) { Text("永久删除", color = colors.error) }
        }
    }
    if (pending.isNotEmpty()) {
        val targets = pending
        val sample = targets.take(3).mapNotNull { byId[it]?.title?.ifBlank { "无标题" } }.joinToString("、") { "《${it.take(32)}》" }
        AlertDialog(onDismissRequest = { pending = emptySet() }, title = { Text("永久删除 ${targets.size} 篇文稿？") },
            text = { Text(sample + (if (targets.size > 3) "等" else "") + "及其本机历史将被删除，无法撤销。") },
            dismissButton = { TextButton({ pending = emptySet() }) { Text("取消") } },
            confirmButton = { TextButton({ pending = emptySet(); selection = emptySet(); s.purgeTrash(targets) },
                Modifier.testTag("trash-confirm"), enabled = enabled && targets.all { shelf.place(it).trashed > 0 && s.book?.id != it }) {
                Text("永久删除", color = colors.error)
            } })
    }
}
