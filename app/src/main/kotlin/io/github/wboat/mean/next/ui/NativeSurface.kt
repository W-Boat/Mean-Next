package io.github.wboat.mean.next.ui

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.wboat.mean.next.ai.AnswerSurface
import io.github.wboat.mean.next.ai.SurfaceItem
import io.github.wboat.mean.next.ai.SurfaceNode
import java.time.LocalDate
import java.time.LocalTime

@Composable internal fun NativeSurface(q: CardState, surface: AnswerSurface, enabled: Boolean, change: (AnswerSurface) -> Unit) {
    val tree = surface.root
    if (tree == null) surface.items.indices.forEach { SurfaceLeaf(surface, it, enabled, change) }
    else Part(q, surface, tree, enabled, change, null)
}

@Composable private fun Part(q: CardState, surface: AnswerSurface, node: SurfaceNode, enabled: Boolean,
                             change: (AnswerSurface) -> Unit, tabs: SurfaceNode?) {
    val colors = MaterialTheme.colorScheme
    val children = node.children
    val index = node.index
    val shape = RoundedCornerShape(15.dp)
    val fields = q.localFields
    val pages = q.selectedTabs
    val page = pages[node] ?: 0
    val item = surface.items.getOrNull(index)
    val child: @Composable (SurfaceNode) -> Unit = { part ->
        key(part) { Part(q, surface, part, enabled, change, if (node.kind == "Tabs") node else tabs) }
    }
    when (node.kind) {
        "Row" -> BoxWithConstraints(Modifier.fillMaxWidth()) {
            if (maxWidth >= 128.dp * LocalDensity.current.fontScale * children.size) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    children.forEach { Box(Modifier.weight(1f)) { child(it) } }
                }
            } else Column { children.forEach { child(it) } }
        }
        "Card" -> Column(Modifier.fillMaxWidth().padding(vertical = 5.dp).background(colors.surface, shape)
            .border(.5.dp, colors.outlineVariant, shape).padding(14.dp)) { child(children.single()) }
        "Column", "List" -> Column(Modifier.fillMaxWidth()) { children.forEach { child(it) } }
        "Tabs" -> Column(Modifier.fillMaxWidth()) {
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                node.tabs.forEachIndexed { i, label ->
                    Box(Modifier.testTag("surface-tab-$i").heightIn(min = 48.dp).widthIn(min = 48.dp, max = 220.dp)
                        .selectable(page == i, enabled, Role.Tab) { pages[node] = i }
                        .padding(vertical = 4.dp).segmentInk(page == i, colors.secondaryContainer).padding(horizontal = 12.dp, vertical = 7.dp),
                        contentAlignment = Alignment.Center) { Text(label, fontSize = 15.sp) }
                }
            }
            Column(Modifier.fillMaxWidth().arrive(page, page).padding(top = 8.dp)) { child(children[page]) }
        }
        "Modal" -> {
            val trigger = children.first()
            val label = surface.items[if (trigger.index >= 0) trigger.index else trigger.children.single().index].text
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(enabled, role = Role.Button) { pages[node] = 1 - page },
                verticalAlignment = Alignment.CenterVertically) {
                Text(label, Modifier.weight(1f), color = colors.primary)
                Glyph(if (page == 0) Mark.NEXT else Mark.PREVIOUS, colors.primary, Modifier.size(19.dp))
            }
            if (page == 1) Column(Modifier.arrive(node, first = true, vertical = true).padding(start = 12.dp)) { child(children.last()) }
        }
        "Button:reset", "Button:next", "Button:previous" -> {
            val label = surface.items[children.single().index].text
            val current = tabs?.let { pages[it] } ?: 0
            val reset = node.kind == "Button:reset"
            val next = current + if (node.kind == "Button:next") 1 else -1
            val ready = enabled && (reset || tabs != null && next in tabs.children.indices)
            Row(Modifier.heightIn(min = 48.dp).clickable(ready, role = Role.Button) {
                if (reset) { fields.clear(); pages.clear(); q.initialSurface?.let(change) }
                else if (tabs != null) pages[tabs] = next
            }.padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Glyph(if (reset) Mark.RETRY else if (next > current) Mark.ARROW else Mark.BACK,
                    if (ready) colors.primary else colors.onSurfaceVariant, Modifier.size(18.dp))
                Text(label, Modifier.padding(start = 8.dp), color = if (ready) colors.primary else colors.onSurfaceVariant)
            }
        }
        else -> if (item != null) when (item.kind) {
            "choice" -> {
                val picks = fields[index].orEmpty().split(',').mapNotNull { it.toIntOrNull() }.toSet()
                Text(item.text, fontWeight = FontWeight.Medium, modifier = Modifier.padding(vertical = 6.dp))
                item.choices.forEachIndexed { i, label ->
                    val picked = i in picks
                    val control = if (item.limit == 1) Modifier.selectable(picked, enabled, Role.RadioButton) { fields[index] = i.toString() }
                    else Modifier.toggleable(picked, enabled && (picked || picks.size < item.limit), Role.Checkbox) {
                        fields[index] = (if (it) picks + i else picks - i).joinToString(",")
                    }
                    Row(Modifier.fillMaxWidth().testTag("choice-$index-$i").heightIn(min = 48.dp).then(control)
                        .padding(vertical = 3.dp).segmentInk(picked, colors.secondaryContainer).padding(9.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(label, Modifier.weight(1f), fontSize = 15.sp)
                        if (picked) Glyph(Mark.CHECK, colors.primary, Modifier.size(18.dp))
                    }
                }
            }
            "slider", "progress" -> {
                val value = fields[index]?.toFloatOrNull() ?: item.number
                Text("${item.text}　${value.toString().removeSuffix(".0")}", Modifier.padding(vertical = 6.dp))
                if (item.kind == "slider") Slider(value, { fields[index] = (kotlin.math.round(it * 100) / 100).coerceIn(item.min, item.max).toString() },
                    enabled = enabled, valueRange = item.min..item.max, modifier = Modifier.testTag("slider-$index"))
                else LinearProgressIndicator(progress = { (value - item.min) / (item.max - item.min) },
                    modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp))
            }
            "field" -> Field(fields[index].orEmpty(), item.text, enabled = enabled) {
                if (it.length <= 2048) fields[index] = it
            }
            "date", "time", "datetime" -> DateInput(item, fields[index].orEmpty(), enabled) { fields[index] = it }
            "icon" -> Text(when (item.text) {
                "check" -> "✓"; "star" -> "★"; "favorite" -> "♥"; "info" -> "ⓘ"; "warning" -> "⚠"; "schedule" -> "◷"
                "bookmark" -> "⚑"; "edit" -> "✎"; "search" -> "⚲"; "add" -> "+"; else -> "×"
            }, color = colors.primary, fontSize = 22.sp)
            else -> SurfaceLeaf(surface, index, enabled, change)
        }
    }
}

@Composable private fun DateInput(item: SurfaceItem, value: String, enabled: Boolean, set: (String) -> Unit) {
    val context = LocalContext.current
    var dialog by remember { mutableStateOf<android.app.Dialog?>(null) }
    DisposableEffect(Unit) { onDispose { dialog?.dismiss() } }
    fun time(date: String) {
        val now = LocalTime.now()
        dialog = TimePickerDialog(context, { _, h, m -> set((date + " " + LocalTime.of(h, m)).trim()) }, now.hour, now.minute, true).also { it.show() }
    }
    Text(item.text + if (value.isEmpty()) "" else "　$value", Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(enabled, role = Role.Button) {
        if (item.kind == "time") time("") else {
            val now = LocalDate.now()
            dialog = DatePickerDialog(context, { _, year, month, day ->
                val date = LocalDate.of(year, month + 1, day).toString()
                if (item.kind == "date") set(date) else time(date)
            }, now.year, now.monthValue - 1, now.dayOfMonth).also { it.show() }
        }
    }.padding(vertical = 12.dp), color = MaterialTheme.colorScheme.primary)
}
