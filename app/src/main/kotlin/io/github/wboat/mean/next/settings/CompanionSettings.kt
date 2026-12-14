package io.github.wboat.mean.next.settings

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.wboat.mean.next.R
import io.github.wboat.mean.next.mind.CompanionMind
import io.github.wboat.mean.next.ui.Field
import io.github.wboat.mean.next.ui.IconCommand
import io.github.wboat.mean.next.ui.LineRow
import io.github.wboat.mean.next.ui.Mark
import io.github.wboat.mean.next.ui.SectionTitle
import io.github.wboat.mean.next.ui.ToggleRow

internal fun modeLabel(mode: Int) = when (mode) {
    0 -> "独处"
    2 -> "全时段陪伴"
    else -> "自动陪伴"
}

@Composable
internal fun CompanionPage(
    form: SettingsForm, connection: ConnectionState, enabled: Boolean, mind: CompanionMind?,
    reason: String, privatePaper: Boolean, onPrivate: (Boolean) -> Unit, quiet: Boolean,
    onQuiet: () -> Unit, onConnect: () -> Unit, onStyle: () -> Unit, onMemories: () -> Unit,
) {
    val p = form.draft
    if (reason.isNotBlank()) {
        SectionTitle("最近一次判断")
        Text(reason, style = MaterialTheme.typography.bodyLarge)
    }
    Options("陪伴方式", listOf(0, 1, 2), p.mode, enabled, ::modeLabel) { form.update(p.copy(mode = it)) }
    Note(when (p.mode) {
        0 -> stringResource(R.string.pref_alone_note)
        2 -> "写作间隙保留蓝色光标，输入时让开。只在合适的停顿给出提示，离开编辑器就停止。"
        else -> "停笔后在本机判断。对白、引用和组词时保持安静，继续写就让开。"
    })
    if (p.mode != 0) {
        Options("停笔多久再提示", listOf(3, 8, 15), p.pause, enabled, { "$it 秒" }) {
            form.update(p.copy(pause = it))
        }
    }
    SectionTitle("这篇文稿")
    PrivateSetting(privatePaper, enabled, onPrivate)
    if (!privatePaper && p.mode != 0 && form.savedMode != 0) {
        ToggleRow(
            "静静陪我", quiet,
            if (quiet) "关闭后立即回到原来的陪伴方式。" else "开启后回到正文，临时只留光标。不回复、不学习、不联网。",
            enabled,
        ) { if (it != quiet) onQuiet() }
    }
    SectionTitle("了解我")
    LineRow("偏好与文风", when {
        !form.styleValid -> "请检查称呼与偏好"
        !p.learning -> "本机学习已关闭"
        privatePaper || quiet || p.mode == 0 -> "本机学习已暂停"
        else -> "本机学习已开启"
    }, onStyle)
    if (mind != null) {
        val count = remember(mind) { mind.memories.size }
        LineRow("本机记忆", if (count == 0) "添加写作习惯" else "$count 条 · 查看、纠正或忘记", onMemories)
    }
    if (p.mode != 0) {
        SectionTitle("自动短答")
        if (!connection.configured || p.offline || form.connectionChanged) {
            LineRow("模型连接", if (p.offline) "完全离线中，自动短答已暂停" else connection.summary, onConnect)
        }
        if (connection.configured && form.connectionChanged) {
            Note("请先保存新的模型连接，再回到这里单独授权自动短答。")
        } else if (connection.configured || p.automatic) {
            SendPermission(form, enabled, automatic = true, available = connection.configured && !p.offline && !privatePaper && !quiet)
        } else Note("未配置模型时，只在本机提示。连接后仍需单独授权才会自动联网。")
    } else if (form.connectionChanged || !connection.valid) LineRow("模型连接", connection.summary, onConnect)
}

@Composable
private fun SendPermission(form: SettingsForm, enabled: Boolean, automatic: Boolean, available: Boolean) {
    val p = form.draft
    val checked = if (automatic) p.automatic else p.useMemory
    var asking by remember(p.endpoint, p.model, p.apiKey, available, enabled) { mutableStateOf(false) }
    val title = if (automatic) "自动联网短答" else "向当前服务发送偏好"
    val scope = if (automatic) {
        "停笔后判断适合接话时，自动发送当前完整句，不附带全文或偏好。每次请求都可能产生模型费用。"
    } else {
        "手动提问时可发送明确偏好和手动记忆。开启学习后还会附上自动偏好和文风摘要。自动短答不附带这些内容。"
    }
    fun change(value: Boolean) {
        form.update(if (automatic) p.copy(automatic = value) else p.copy(useMemory = value))
    }
    if (asking && available && enabled) {
        ConfirmAction(
            "允许$title？", "模型　${p.model}\n服务　${p.endpoint}\n$scope\n仅授权此连接，保存后生效。",
            "允许", { asking = false }, destructive = false,
        ) {
            asking = false
            change(true)
        }
    } else ToggleRow(
        title, checked, "${p.model} · $scope" + if (!available) " 当前暂停。" else "",
        enabled && (available || checked),
    ) { if (it) asking = true else change(false) }
}

@Composable
internal fun StylePage(
    form: SettingsForm, connection: ConnectionState, enabled: Boolean, mind: CompanionMind?,
    privatePaper: Boolean, quiet: Boolean, onMind: (String, String, String) -> Unit,
) {
    val p = form.draft
    SectionTitle("伙伴称呼")
    Field(p.person, "伙伴", Modifier.semantics { contentDescription = "伙伴称呼" }, enabled = enabled) {
        if (enabled) form.update(form.draft.copy(person = it))
    }
    if (p.person.isBlank() || p.person.length > 32) Note("请填写称呼，最多 32 个字符。", true)
    SectionTitle("希望伙伴怎样回应")
    Field(p.description, "例如，只提问，不续写", Modifier.semantics { contentDescription = "明确偏好" }, singleLine = false, enabled = enabled) {
        if (enabled) form.update(form.draft.copy(description = it))
    }
    if (p.description.length > 500) Note("偏好最多 500 个字符。", true)
    else Note("本机判断时优先遵循你写下的偏好。")
    SectionTitle("本机学习")
    ToggleRow("从反馈中学习", p.learning, "分开记录时机、用途和表达特征，不保存原句。独处、私密或静静陪我时暂停。", enabled) {
        form.update(p.copy(learning = it))
    }
    if (mind != null) {
        val status = remember(mind) { mind.status }
        val style = remember(mind) { mind.style }
        if (status.isNotBlank()) Note(status)
        if (style.isNotBlank()) {
            SectionTitle("文风摘要")
            Text(style)
        }
        if (mind.hasLearning) FeedbackActions(enabled, mind.canUndo, onMind)
    }
    SectionTitle("偏好共享")
    when {
        p.mode == 0 -> Note("独处时不向模型发送偏好。")
        !connection.configured -> Note("偏好留在本机。配置模型后，可在这里单独授权共享。")
        form.connectionChanged -> Note("请先保存新的模型连接，再回到这里单独授权共享。")
        else -> SendPermission(form, enabled, automatic = false, available = !privatePaper && !quiet && !p.offline)
    }
}

@Composable
private fun FeedbackActions(enabled: Boolean, canUndo: Boolean, onMind: (String, String, String) -> Unit) {
    var reset by remember { mutableStateOf(false) }
    Column(Modifier.padding(top = 8.dp)) {
        Note(if (canUndo) "撤回最近一次反馈或文风样本会立即生效。重置学习记录会保留手动记忆。" else "重置学习记录会保留手动记忆。")
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            if (canUndo) IconCommand(Mark.UNDO, "撤回最近一次反馈或文风样本", enabled = enabled) { onMind("undo", "", "") }
            IconCommand(Mark.DELETE, "重置学习记录", enabled = enabled, danger = true) { reset = true }
        }
    }
    if (reset && enabled) ConfirmAction(
        "重置学习记录？", "立即清除反馈、自动记忆、文风摘要和冷却记录，无法撤销。保留手动记忆和你填写的偏好。",
        "重置", { reset = false },
    ) {
        reset = false
        onMind("reset", "", "")
    }
}
