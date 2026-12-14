package io.github.wboat.mean.next.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.wboat.mean.next.mind.CompanionMind
import io.github.wboat.mean.next.mind.Memo
import io.github.wboat.mean.next.ui.Field
import io.github.wboat.mean.next.ui.IconCommand
import io.github.wboat.mean.next.ui.Mark
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private enum class MemoryAction { CREATE, EDIT, FORGET, CLEAR }

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MemoryPage(mind: CompanionMind, enabled: Boolean, sharing: Boolean, onMind: (String, String, String) -> Unit) {
    // Keep only one inline editor. Its unsaved text must survive scrolling off screen, never activity state.
    var action by remember { mutableStateOf<MemoryAction?>(null) }
    var target by remember { mutableStateOf<Memo?>(null) }
    var draft by remember { mutableStateOf("") }
    val focus = LocalFocusManager.current
    fun show(next: MemoryAction?, memo: Memo? = null) {
        focus.clearFocus()
        action = next
        target = memo
        draft = if (next == MemoryAction.EDIT) memo?.text.orEmpty() else ""
    }
    val cancel: () -> Unit = { show(null) }
    BackHandler(action != null, onBack = cancel)
    val edit: (String) -> Unit = { draft = it }
    val apply: (String) -> Unit = { value ->
        val memo = target
        cancel()
        if (memo == null) onMind("remember", "", value) else onMind("edit", memo.id, value)
    }
    val memories = remember(mind) { mind.memories }
    val date = remember { DateTimeFormatter.ofPattern("yyyy.MM.dd HH:mm").withZone(ZoneId.systemDefault()) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 22.dp, end = 22.dp, bottom = 36.dp)) {
        item(key = "intro", contentType = "intro") {
            Column {
                Note("这里的修改立即生效。纠正后的记忆将标为手动，重置学习时保留。")
                if (sharing) Note("已授权共享偏好。允许共享时，手动提问会带上手动记忆。")
                if (memories.isEmpty()) Text("还没有记忆。可以先记下一个写作习惯。", Modifier.padding(top = 16.dp))
                if (memories.size < 32) {
                    if (action == MemoryAction.CREATE) MemoEditor(null, draft, enabled, edit, cancel, apply)
                    else IconCommand(Mark.ADD, "添加记忆", enabled = enabled && action == null, primary = true) { show(MemoryAction.CREATE) }
                } else Note("已有 32 条记忆。忘记一条后可以继续添加。")
            }
        }
        items(memories, key = { "memo:${it.id}" }, contentType = { "memo" }) { memo ->
            Column {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Text(memo.text, Modifier.padding(top = 16.dp), style = MaterialTheme.typography.bodyLarge)
                Note("${memo.source} · ${date.format(Instant.ofEpochMilli(memo.time))}")
                when {
                    target?.id == memo.id && action == MemoryAction.EDIT -> MemoEditor(memo, draft, enabled, edit, cancel, apply)
                    target?.id == memo.id && action == MemoryAction.FORGET -> {
                        ConfirmAction("忘记这条记忆？", "立即删除，无法撤销。", "忘记", cancel) {
                            cancel()
                            onMind("forget", memo.id, "")
                        }
                    }
                    else -> FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        IconCommand(Mark.EDIT, "纠正", enabled = enabled && action == null) { show(MemoryAction.EDIT, memo) }
                        IconCommand(Mark.DELETE, "忘记", enabled = enabled && action == null, danger = true) {
                            show(MemoryAction.FORGET, memo)
                        }
                    }
                }
            }
        }
        if (memories.isNotEmpty()) item(key = "clear", contentType = "clear") {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            if (action == MemoryAction.CLEAR) ConfirmAction(
                "清空记忆与学习记录？", "立即删除全部手动和自动记忆、反馈与文风摘要。此操作无法撤销。",
                "全部清空", cancel,
            ) {
                cancel()
                onMind("clear", "", "")
            } else Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { Note("清空会永久删除全部记忆与学习记录。") }
                IconCommand(Mark.DELETE, "清空记忆与学习记录", enabled = enabled && action == null, danger = true) {
                    show(MemoryAction.CLEAR)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MemoEditor(memo: Memo?, text: String, enabled: Boolean, edit: (String) -> Unit, dismiss: () -> Unit, apply: (String) -> Unit) {
    val value = text.trim()
    Text(if (memo == null) "添加记忆" else "纠正记忆", Modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.titleMedium)
    CompositionLocalProvider(LocalSaveableStateRegistry provides null) {
        Field(text, "例如，保留人物说话时的停顿", Modifier.semantics { contentDescription = "记忆内容" },
            singleLine = false, enabled = enabled, onEdit = edit)
    }
    Note("${value.length} / 240 · 确认后立即生效", value.length > 240)
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        IconCommand(Mark.CLOSE, "取消", onClick = dismiss)
        IconCommand(Mark.CHECK, if (memo == null) "记住" else "确认纠正", primary = true,
            enabled = enabled && value.isNotBlank() && value.length <= 240 && value != memo?.text) { apply(value) }
    }
}
