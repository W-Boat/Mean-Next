package io.github.wboat.mean.next.tools

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.wboat.mean.next.R
import io.github.wboat.mean.next.ui.Field
import io.github.wboat.mean.next.ui.IconCommand
import io.github.wboat.mean.next.ui.Mark
import java.time.LocalDateTime

@Composable internal fun TemplateRow(
    item: ToolKey, tools: Toolbox, index: Int, insert: () -> Unit, pin: () -> Unit, edit: () -> Unit,
    remove: () -> Unit, move: (Int) -> Unit,
) {
    var deleting by remember(item) { mutableStateOf(false) }
    val description = stringResource(R.string.tool_insert, item.label)
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.widthIn(56.dp, 130.dp).heightIn(min = 48.dp).semantics { contentDescription = description }
            .combinedClickable(role = Role.Button, onClick = insert, onLongClickLabel = stringResource(R.string.tool_edit), onLongClick = edit)
            .padding(horizontal = 6.dp), contentAlignment = Alignment.Center) {
            item.Face(MaterialTheme.colorScheme.onSurface)
        }
        if (deleting) {
            Text(stringResource(R.string.tool_confirm_delete), Modifier.clearAndSetSemantics { }.padding(horizontal = 6.dp),
                color = MaterialTheme.colorScheme.error, fontSize = 13.sp)
            IconCommand(Mark.CLOSE, stringResource(R.string.tool_cancel)) { deleting = false }
            IconCommand(Mark.CHECK, stringResource(R.string.tool_confirm_delete), danger = true, onClick = remove)
        } else {
            val pinned = item in tools.pins
            IconCommand(if (pinned) Mark.UNPIN else Mark.PIN, stringResource(if (pinned) R.string.tool_unpin else R.string.tool_pins),
                selected = pinned, onClick = pin)
            IconCommand(Mark.EDIT, stringResource(R.string.tool_edit), onClick = edit)
            IconCommand(Mark.DELETE, stringResource(R.string.tool_delete_template), danger = true) { deleting = true }
            if (tools.templates.size > 1) {
                IconCommand(Mark.PREVIOUS, stringResource(R.string.tool_before), enabled = index > 0) { move(-1) }
                IconCommand(Mark.NEXT, stringResource(R.string.tool_after), enabled = index < tools.templates.lastIndex) { move(1) }
            }
        }
    }
}

@Composable internal fun TemplateEditor(
    original: ToolKey?, tools: Toolbox, close: () -> Unit, save: (ToolKey) -> Unit,
) {
    var name by remember(original) { mutableStateOf(original?.label.orEmpty()) }
    var left by remember(original) { mutableStateOf(original?.left.orEmpty()) }
    var right by remember(original) { mutableStateOf(original?.right.orEmpty()) }
    var wrap by remember(original) { mutableStateOf(original?.wrap ?: true) }
    val colors = MaterialTheme.colorScheme
    val fragments = remember(left, right) {
        val now = LocalDateTime.now()
        expandFragment(left.take(MAX_TEMPLATE), now) to expandFragment(right.take(MAX_TEMPLATE), now)
    }
    val title = name.trim().ifEmpty {
        (fragments.first.text + fragments.second.text).trim().lineSequence().first().take(MAX_TITLE).dropLastWhile { it.isHighSurrogate() }
    }
    val error = when {
        original == null && tools.templates.size >= MAX_KEYS -> stringResource(R.string.tool_templates_full)
        tools.templates.any { it != original && it.label == title } -> stringResource(R.string.tool_duplicate)
        title.length > MAX_TITLE -> stringResource(R.string.tool_title_limit, MAX_TITLE)
        left.length + right.length > MAX_TEMPLATE -> stringResource(R.string.tool_text_limit, MAX_TEMPLATE)
        else -> null
    }
    val hasContent = fragments.first.text.isNotEmpty() || fragments.second.text.isNotEmpty()
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconCommand(Mark.CLOSE, stringResource(R.string.tool_cancel), onClick = close)
            Text(stringResource(if (original == null) R.string.tool_create else R.string.tool_edit_template), Modifier.weight(1f),
                textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 15.sp)
            IconCommand(Mark.SAVE, stringResource(R.string.tool_save), Modifier.testTag("template-save"), primary = true,
                enabled = error == null && hasContent && validTemplate(title, left, right)) {
                save(ToolKey.template(title, left, right, wrap))
            }
        }
        Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Field(name, stringResource(R.string.tool_name), Modifier.testTag("template-name")) { name = it }
            Field(left, stringResource(R.string.tool_left_text), Modifier.testTag("template-left"), singleLine = false) { left = it }
            Field(right, stringResource(R.string.tool_right_text), Modifier.testTag("template-right"), singleLine = false) { right = it }
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                ToolSegments(listOf(R.string.tool_wrap, R.string.tool_replace), if (wrap) 0 else 1, "template-mode") { wrap = it == 0 }
                Spacer(Modifier.width(8.dp))
                IconCommand(Mark.DATE, stringResource(R.string.tool_date), Modifier.testTag("template-date")) { left += DATE_EXAMPLE }
                IconCommand(Mark.SLOT, stringResource(R.string.tool_add_slot), Modifier.testTag("template-slot")) { right += SLOT }
            }
            val description = stringResource(R.string.tool_preview)
            val marker = stringResource(R.string.tool_marker)
            val breaks = stringResource(R.string.tool_return)
            val style = SpanStyle(color = colors.primary)
            val preview = buildAnnotatedString {
                val (a, b) = fragments
                val shown = a.text + b.text
                val stops = (a.stops + a.text.length + b.stops.map { a.text.length + it }).distinct()
                var at = 0
                for (offset in stops + shown.length) {
                    append(shown.substring(at, offset).replace("\r\n", breaks).replace("\n", breaks).replace("\r", breaks))
                    if (offset < shown.length) withStyle(style) { append(marker) }
                    at = offset
                }
                if (stops.last() == shown.length) withStyle(style) { append(marker) }
            }
            Text(preview, Modifier.fillMaxWidth().semantics { contentDescription = description }.padding(8.dp),
                fontSize = 16.sp, textAlign = TextAlign.Center, maxLines = 4, overflow = TextOverflow.Ellipsis)
            Hint(error ?: stringResource(R.string.tool_template_hint, SLOT, DATE_EXAMPLE))
        }
    }
}
