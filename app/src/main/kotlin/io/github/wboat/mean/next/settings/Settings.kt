package io.github.wboat.mean.next.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import io.github.wboat.mean.next.R
import io.github.wboat.mean.next.ai.validEndpoint
import io.github.wboat.mean.next.store.Preferences
import io.github.wboat.mean.next.ui.Field
import io.github.wboat.mean.next.ui.LineRow
import io.github.wboat.mean.next.ui.NextTheme
import io.github.wboat.mean.next.ui.PageBar
import io.github.wboat.mean.next.ui.SectionTitle
import io.github.wboat.mean.next.ui.ToggleRow

private val defaultEndpoint = Preferences().endpoint
private val sizes = listOf(16f, 18f, 20f, 22f)
private val spacings = listOf(1.5f, 1.75f, 2f)

@Composable
internal fun Settings(
    prefs: Preferences,
    connectionOnly: Boolean,
    saving: Boolean,
    onSave: (Preferences) -> Unit,
    onBack: () -> Unit,
) {
    // An existing key never becomes editable text. Changing the address revokes reuse
    // even if the user subsequently changes it back to the saved address.
    var draft by remember(prefs, connectionOnly) { mutableStateOf(prefs.copy(apiKey = "")) }
    var keepKey by remember(prefs, connectionOnly) { mutableStateOf(prefs.apiKey.isNotEmpty()) }
    var expanded by remember(prefs, connectionOnly) { mutableStateOf(connectionOnly) }
    val endpoint = draft.endpoint
    val candidate = if (keepKey && endpoint == prefs.endpoint) draft.copy(apiKey = prefs.apiKey) else draft
    val empty = endpoint == defaultEndpoint && candidate.model.isEmpty() && candidate.apiKey.isEmpty()
    val addressValid = remember(endpoint) { validEndpoint(endpoint) }
    val modelError = when {
        empty || !addressValid -> null
        candidate.model.isBlank() -> "请填写模型名称。"
        candidate.model.length > 256 || candidate.model.any { it.isISOControl() } ->
            "模型名称最多 256 个字符，不能包含控制字符。"
        else -> null
    }
    val keyError = when {
        empty || !addressValid || modelError != null -> null
        candidate.apiKey.isEmpty() && endpoint != prefs.endpoint && prefs.apiKey.isNotEmpty() ->
            "服务地址已更改，请重新输入密钥。"
        candidate.apiKey.isEmpty() -> "请填写这个服务的 API 密钥。"
        candidate.apiKey.length > 4096 || candidate.apiKey.any { it !in '!'..'~' } ->
            "密钥最多 4096 个字符，只能使用可见 ASCII 字符，不能包含空格。"
        else -> null
    }
    val valid = addressValid && modelError == null && keyError == null
    val canSave = !saving && valid && candidate != prefs

    Column(Modifier.fillMaxSize()) {
        PageBar(
            title = if (connectionOnly) "模型连接" else "设置",
            onBack = onBack,
            action = if (saving) "保存中" else "保存",
            enabled = canSave,
            onAction = { if (canSave) onSave(candidate) },
        )
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = 22.dp).padding(top = 12.dp, bottom = 36.dp),
        ) {
            if (!connectionOnly) {
                SectionTitle("纸面")
                Spacer(Modifier.height(12.dp))
                PaperSample(draft.serif, draft.size, draft.spacing, draft.dark)
                Spacer(Modifier.height(12.dp))
                ChoiceRow("字号", sizes, draft.size, !saving) { draft = draft.copy(size = it) }
                ChoiceRow("行距", spacings, draft.spacing, !saving) { draft = draft.copy(spacing = it) }
                ToggleRow("宋体", draft.serif, enabled = !saving) { draft = draft.copy(serif = it) }
                ToggleRow("深色模式", draft.dark, enabled = !saving) { draft = draft.copy(dark = it) }

                Spacer(Modifier.height(28.dp))
                SectionTitle("动效")
                ToggleRow("开启动效", draft.motion, enabled = !saving) { draft = draft.copy(motion = it) }
                ToggleRow("光标呼吸", draft.breathe, "停笔时，光标缓缓明灭。", !saving && draft.motion) {
                    draft = draft.copy(breathe = it)
                }

                Spacer(Modifier.height(28.dp))
                SectionTitle("联网")
            }
            if (!connectionOnly || prefs.offline) {
                ToggleRow("完全离线", draft.offline, "保留连接设置，暂停向模型发送内容。", !saving) {
                    draft = draft.copy(offline = it)
                }
            }
            if (!connectionOnly) {
                val status = when {
                    expanded -> "收起"
                    !valid -> "配置未完成 · 展开"
                    empty -> "未配置 · 展开"
                    else -> "已配置 · 展开"
                }
                LineRow("模型连接", status) { expanded = !expanded }
            }
            if (expanded) {
                Spacer(Modifier.height(12.dp))
                SectionTitle("服务基址")
                Field(endpoint, defaultEndpoint, Modifier.fillMaxWidth().semantics { contentDescription = "服务基址" }) { value ->
                    if (!saving && value != draft.endpoint) {
                        keepKey = false
                        draft = draft.copy(endpoint = value, apiKey = "")
                    }
                }
                Text(
                    if (addressValid) "使用兼容 OpenAI 的 HTTPS 服务。发送时自动追加 /chat/completions。"
                    else "请填写有效的 HTTPS 基址，去掉查询参数和末尾的 /chat/completions。",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (addressValid) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                )
                Spacer(Modifier.height(20.dp))
                SectionTitle("模型名称")
                Field(
                    draft.model,
                    "填写服务商提供的模型 ID",
                    Modifier.fillMaxWidth().semantics { contentDescription = "模型名称" },
                ) {
                    if (!saving) draft = draft.copy(model = it)
                }
                if (modelError != null) {
                    Text(modelError, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
                Spacer(Modifier.height(20.dp))
                SectionTitle("API 密钥")
                // Discard the field's undo history on address changes and keep it out of saved state.
                key(endpoint) {
                    CompositionLocalProvider(LocalSaveableStateRegistry provides null) {
                        Field(
                            draft.apiKey,
                            if (keepKey) "已保存，输入新密钥可替换" else "输入 API 密钥",
                            Modifier.fillMaxWidth().semantics { contentDescription = "API 密钥" },
                            secret = true,
                        ) {
                            if (!saving && endpoint == draft.endpoint) {
                                keepKey = false
                                draft = draft.copy(apiKey = it)
                            }
                        }
                    }
                }
                if (keyError != null) {
                    Text(keyError, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                } else if (empty && prefs.apiKey.isNotEmpty()) {
                    Text(
                        "保存后将清除本机的模型连接。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (!empty) {
                    TextButton(
                        enabled = !saving,
                        onClick = {
                            keepKey = false
                            draft = draft.copy(endpoint = defaultEndpoint, model = "", apiKey = "")
                        },
                        modifier = Modifier.align(Alignment.End),
                    ) { Text("清除连接", color = MaterialTheme.colorScheme.error) }
                }
            }
        }
    }
}

@Composable
private fun PaperSample(serif: Boolean, size: Float, spacing: Float, dark: Boolean) {
    val pageFont = remember { FontFamily(Font(R.font.mean_page)) }
    NextTheme(dark) {
        Text(
            "雨停了，檐下还在滴水。\n我把窗推开了一些。",
            modifier = Modifier.fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceContainerLow, RoundedCornerShape(18.dp))
                .padding(horizontal = 20.dp, vertical = 18.dp),
            color = MaterialTheme.colorScheme.onSurface,
            fontFamily = if (serif) pageFont else FontFamily.Default,
            fontSize = size.sp,
            lineHeight = spacing.em,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChoiceRow(
    title: String,
    choices: List<Float>,
    value: Float,
    enabled: Boolean,
    onSelect: (Float) -> Unit,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
        FlowRow(
            modifier = Modifier.weight(1f).selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End),
        ) {
            for (choice in choices) {
                val label = choice.toString().removeSuffix(".0")
                val selected = choice == value
                val colors = MaterialTheme.colorScheme
                Box(
                    Modifier.clip(RoundedCornerShape(16.dp))
                        .selectable(selected, enabled, Role.RadioButton) { onSelect(choice) }
                        .semantics { contentDescription = "$title $label" }
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .padding(vertical = 5.dp)
                        .then(if (selected) Modifier.background(colors.primary, RoundedCornerShape(14.dp)) else Modifier)
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        label,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (selected) colors.onPrimary else colors.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
