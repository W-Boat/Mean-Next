package io.github.wboat.mean.next.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.wboat.mean.next.mind.CompanionMind
import io.github.wboat.mean.next.mind.Memo
import io.github.wboat.mean.next.ui.Field
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
internal fun MemoryPage(mind: CompanionMind, enabled: Boolean, sharing: Boolean, onMind: (String, String, String) -> Unit) {
    var creating by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<Memo?>(null) }
    var forgetting by remember { mutableStateOf<Memo?>(null) }
    var clearing by remember { mutableStateOf(false) }
    val memories = remember(mind) { mind.memories }
    val date = remember { DateTimeFormatter.ofPattern("yyyy.MM.dd HH:mm").withZone(ZoneId.systemDefault()) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 22.dp, end = 22.dp, bottom = 36.dp)) {
        item(key = "intro", contentType = "intro") {
            Column {
                Note("这里的修改立即生效。纠正后的记忆将标为手动，重置学习时保留。")
                if (sharing) Note("已授权共享偏好。允许共享时，手动提问会带上手动记忆。")
                if (memories.isEmpty()) Text("还没有记忆。可以先记下一个写作习惯。", Modifier.padding(top = 16.dp))
                if (memories.size < 32) {
                    TextButton(enabled = enabled, onClick = { creating = true }) { Text("添加记忆") }
                } else Note("已有 32 条记忆。忘记一条后可以继续添加。")
            }
        }
        items(memories, key = { "memo:${it.id}" }, contentType = { "memo" }) { memo ->
            Column {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Text(memo.text, Modifier.padding(top = 16.dp), style = MaterialTheme.typography.bodyLarge)
                Note("${memo.source} · ${date.format(Instant.ofEpochMilli(memo.time))}")
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(enabled = enabled, onClick = { editing = memo }) { Text("纠正") }
                    TextButton(enabled = enabled, onClick = { forgetting = memo }) {
                        Text("忘记", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
        if (memories.isNotEmpty()) item(key = "clear", contentType = "clear") {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            TextButton(enabled = enabled, onClick = { clearing = true }) {
                Text("清空记忆与学习记录", color = MaterialTheme.colorScheme.error)
            }
        }
    }
    if (creating || editing != null) {
        val memo = editing
        fun closeEditor() {
            creating = false
            editing = null
        }
        MemoEditor(memo, enabled, ::closeEditor) { value ->
            closeEditor()
            if (memo == null) onMind("remember", "", value) else onMind("edit", memo.id, value)
        }
    }
    forgetting?.let { memo ->
        ConfirmAction("忘记这条记忆？", "${memo.text}\n\n立即删除，无法撤销。", "忘记", { forgetting = null }) {
            forgetting = null
            onMind("forget", memo.id, "")
        }
    }
    if (clearing) ConfirmAction(
        "清空记忆与学习记录？", "立即删除全部手动和自动记忆、反馈与文风摘要。此操作无法撤销。",
        "全部清空", { clearing = false },
    ) {
        clearing = false
        onMind("clear", "", "")
    }
}

@Composable
private fun MemoEditor(memo: Memo?, enabled: Boolean, dismiss: () -> Unit, apply: (String) -> Unit) {
    var text by remember(memo) { mutableStateOf(memo?.text.orEmpty()) }
    val value = text.trim()
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(if (memo == null) "添加记忆" else "纠正记忆") },
        text = {
            CompositionLocalProvider(LocalSaveableStateRegistry provides null) {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Field(text, "例如，保留人物说话时的停顿", Modifier.semantics { contentDescription = "记忆内容" }, singleLine = false) {
                        text = it
                    }
                    Note("${value.length} / 240 · 确认后立即生效", value.length > 240)
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = enabled && value.isNotBlank() && value.length <= 240 && value != memo?.text,
                onClick = { apply(value) },
            ) { Text(if (memo == null) "记住" else "确认纠正") }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("取消") } },
    )
}
