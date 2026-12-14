package io.github.wboat.mean.next.tools

import androidx.compose.foundation.background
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.wboat.mean.next.ui.Field

@Composable internal fun TemplateRow(
    item: ToolKey, tools: Toolbox, index: Int, insert: () -> Unit, pin: () -> Unit, edit: () -> Unit,
    remove: () -> Unit, move: (Int) -> Unit,
) {
    var deleting by remember(item) { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
        Action(item.label, Modifier.widthIn(max = 128.dp).semantics { contentDescription = "插入${item.label}" },
            primary = true, onClick = insert)
        if (deleting) {
            Action("取消") { deleting = false }
            Action("确认删除", onClick = remove)
        } else {
            Action(if (item in tools.pins) "取消固定" else "固定", onClick = pin)
            Action("编辑", onClick = edit)
            Action("删除") { deleting = true }
            if (tools.templates.size > 1) {
                Action("前移", enabled = index > 0) { move(-1) }
                Action("后移", enabled = index < tools.templates.lastIndex) { move(1) }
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
    val title = name.trim()
    val error = when {
        original == null && tools.templates.size >= MAX_KEYS -> "模板已满，请先移除不用的模板。"
        tools.templates.any { it != original && it.label == title } -> "这个名称已在使用。"
        title.length > MAX_TITLE -> "名称最多 $MAX_TITLE 个字符。"
        left.length + right.length > MAX_TEMPLATE -> "两侧内容合计最多 $MAX_TEMPLATE 个字符。"
        else -> null
    }
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Action("取消", onClick = close)
            Text(if (original == null) "新建模板" else "编辑模板", Modifier.weight(1f),
                textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 15.sp)
            Action("保存", primary = true, enabled = error == null && validTemplate(title, left, right)) {
                save(ToolKey.template(title, left, right))
            }
        }
        Field(name, "模板名称", Modifier.testTag("template-name")) { name = it }
        Field(left, "光标左侧", Modifier.testTag("template-left"), singleLine = false) { left = it }
        Field(right, "光标右侧", Modifier.testTag("template-right"), singleLine = false) { right = it }
        // Give both fragments their own space so a long left side cannot push the caret off-screen.
        Row(Modifier.fillMaxWidth().padding(vertical = 5.dp).semantics { contentDescription = "光标落点预览" },
            verticalAlignment = Alignment.CenterVertically) {
            Text(left.takeLast(48).dropWhile { it.isLowSurrogate() }.visibleBreaks(), Modifier.weight(1f),
                maxLines = 1, overflow = TextOverflow.StartEllipsis, textAlign = TextAlign.End)
            Spacer(Modifier.padding(horizontal = 2.dp).width(2.dp).height(22.dp).background(MaterialTheme.colorScheme.primary))
            Text(right.take(48).dropLastWhile { it.isHighSurrogate() }.visibleBreaks(), Modifier.weight(1f),
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Hint(error ?: "竖线表示光标落点，选中的文字会保留在两侧之间。")
    }
}

private fun String.visibleBreaks() = replace("\r\n", "↵").replace('\n', '↵').replace('\r', '↵')
