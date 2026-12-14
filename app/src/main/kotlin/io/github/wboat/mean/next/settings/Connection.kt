package io.github.wboat.mean.next.settings

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.wboat.mean.next.ai.validEndpoint
import io.github.wboat.mean.next.store.Preferences
import io.github.wboat.mean.next.ui.Field
import io.github.wboat.mean.next.ui.SectionTitle
import io.github.wboat.mean.next.ui.TextButton

private val defaultEndpoint = Preferences().endpoint

/** One unsaved draft shared across pages. The saved secret is never put into a field. */
internal class SettingsForm(private val saved: Preferences) {
    var draft by mutableStateOf(saved.copy(apiKey = ""))
        private set
    var keepKey by mutableStateOf(saved.apiKey.isNotEmpty())
        private set
    var keyEditor by mutableIntStateOf(0)
        private set
    val candidate: Preferences
        get() = if (keepKey && draft.endpoint == saved.endpoint) draft.copy(apiKey = saved.apiKey) else draft
    val changed get() = candidate != saved
    val savedMode get() = saved.mode
    val connectionChanged get() = candidate.let {
        it.endpoint != saved.endpoint || it.model != saved.model || it.apiKey != saved.apiKey
    }
    val styleValid get() = draft.person.isNotBlank() && draft.person.length <= 32 && draft.description.length <= 500
    val clearing get() = saved.apiKey.isNotEmpty() && !keepKey
    val revoking get() = (saved.automatic && !draft.automatic) || (saved.useMemory && !draft.useMemory)

    fun update(next: Preferences) {
        val moved = next.endpoint != draft.endpoint
        val replaceKey = next.apiKey != draft.apiKey
        // Changing back to a former address or model must not restore trust automatically.
        if (moved || replaceKey) keepKey = false
        if (moved) keyEditor++
        draft = when {
            moved || replaceKey || next.model != draft.model -> next.copy(
                apiKey = if (moved) "" else next.apiKey, automatic = false, useMemory = false,
            )
            next.mode == 0 -> next.copy(automatic = false, useMemory = false)
            next.offline -> next.copy(automatic = false)
            else -> next
        }
    }

    fun clearConnection() {
        keepKey = false
        keyEditor++
        draft = draft.copy(endpoint = defaultEndpoint, model = "", apiKey = "", automatic = false, useMemory = false)
    }

    @Composable
    fun connection(): ConnectionState {
        val value = candidate
        val address = value.endpoint
        val addressValid = remember(address) { validEndpoint(address) }
        val empty = address == defaultEndpoint && value.model.isEmpty() && value.apiKey.isEmpty()
        val modelError = when {
            empty || !addressValid -> null
            value.model.isBlank() -> "请填写模型名称。"
            value.model.length > 256 || value.model.any { it.isISOControl() } -> "模型名称最多 256 个字符，不能包含控制字符。"
            else -> null
        }
        val keyError = when {
            empty || !addressValid || modelError != null -> null
            value.apiKey.isEmpty() && address != saved.endpoint && saved.apiKey.isNotEmpty() -> "服务地址已更改，请重新输入密钥。"
            value.apiKey.isEmpty() -> "请填写这个服务的 API 密钥。"
            value.apiKey.length > 4096 || value.apiKey.any { it !in '!'..'~' } -> "密钥最多 4096 个字符，只能使用可见 ASCII 字符，不能包含空格。"
            else -> null
        }
        return ConnectionState(empty, addressValid, modelError, keyError, value.model)
    }
}

internal class ConnectionState(
    val empty: Boolean, val addressValid: Boolean, val modelError: String?, val keyError: String?, model: String,
) {
    val valid = addressValid && modelError == null && keyError == null
    val configured = valid && !empty
    val summary = when {
        !valid -> "配置未完成"
        empty -> "未配置"
        model.length > 36 -> "已配置 · ${model.take(36).dropLastWhile { it.isHighSurrogate() }}…"
        else -> "已配置 · $model"
    }
}

/** The editor owns scrolling and closes the form only after a successful write. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun InlineConnection(prefs: Preferences, saving: Boolean, onSave: (Preferences) -> Unit, onBack: () -> Unit) {
    val form = remember(prefs) { SettingsForm(prefs) }
    val connection = form.connection()
    val focus = LocalFocusManager.current
    CompositionLocalProvider(LocalSaveableStateRegistry provides null) {
        Column(Modifier.fillMaxWidth()) {
            Text("连接模型", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
            ConnectionPage(form, connection, !saving, connectionOnly = false, compact = true)
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(enabled = !saving, onClick = { focus.clearFocus(); onBack() }) { Text("返回") }
                TextButton(enabled = !saving && form.changed && connection.configured,
                    onClick = { focus.clearFocus(); onSave(form.candidate) }) {
                    Text(if (saving) "保存中" else "保存连接")
                }
            }
        }
    }
}

@Composable
internal fun ConnectionPage(
    form: SettingsForm, connection: ConnectionState, enabled: Boolean, connectionOnly: Boolean, compact: Boolean = false,
) {
    val draft = form.draft
    val endpoint = draft.endpoint
    val showOffline = remember(form, connectionOnly) { connectionOnly || form.draft.offline }
    if (showOffline) OfflineSetting(form, enabled)
    @Composable fun Label(text: String) {
        if (compact) Text(text, Modifier.padding(top = 6.dp, bottom = 3.dp), style = MaterialTheme.typography.labelLarge)
        else SectionTitle(text)
    }
    Label("HTTPS 服务基址")
    Field(endpoint, defaultEndpoint, Modifier.semantics { contentDescription = "服务基址" }, enabled = enabled) { value ->
        if (enabled && value != form.draft.endpoint) form.update(form.draft.copy(endpoint = value))
    }
    if (connection.addressValid) {
        if (!compact) Note("使用兼容 OpenAI 的 HTTPS 服务。发送时自动追加 /chat/completions。")
    } else {
        Note("请填写有效的 HTTPS 基址，去掉查询参数和末尾的 /chat/completions。", true)
    }
    Label("模型名称")
    Field(draft.model, "填写服务商提供的模型 ID", Modifier.semantics { contentDescription = "模型名称" }, enabled = enabled) {
        if (enabled) form.update(form.draft.copy(model = it))
    }
    connection.modelError?.let { Note(it, true) }
    Label("API 密钥")
    // Drop the editor's undo history on every address change, including after clearing the form.
    val editor = form.keyEditor
    key(editor) {
        Field(
            draft.apiKey, if (form.keepKey) "已保存，输入新密钥可替换" else "输入 API 密钥",
            Modifier.semantics { contentDescription = "API 密钥" }, secret = true, enabled = enabled,
        ) {
            if (enabled && editor == form.keyEditor) form.update(form.draft.copy(apiKey = it))
        }
    }
    connection.keyError?.let { Note(it, true) }
    when {
        connection.empty && form.clearing -> Note("保存后将清除本机的模型连接。")
        form.revoking -> Note("保存后，如需自动短答或共享偏好，请在「我的伙伴」重新授权。")
        compact -> Note("兼容 OpenAI 的服务。保存只写入本机，返回后再确认发送。")
        else -> Note("保存连接不会发送文稿。自动短答和共享偏好需在「我的伙伴」单独授权。")
    }
    if (!connection.empty && !compact) {
        var clearing by remember(form, enabled) { mutableStateOf(false) }
        if (clearing) ConfirmAction("清除模型连接？", "保存后将移除模型和密钥，并关闭自动短答与偏好共享。",
            "清除连接", { clearing = false }) {
            clearing = false
            form.clearConnection()
        } else Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
            TextButton(enabled = enabled, onClick = { clearing = true }) {
                Text("清除连接", color = MaterialTheme.colorScheme.error)
            }
        }
    }
}
