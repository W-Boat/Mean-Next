package io.github.wboat.mean.next.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.wboat.mean.next.mind.CompanionMind
import io.github.wboat.mean.next.store.Preferences
import io.github.wboat.mean.next.ui.LineRow
import io.github.wboat.mean.next.ui.PageBar
import io.github.wboat.mean.next.ui.SectionTitle
import io.github.wboat.mean.next.ui.TextButton
import io.github.wboat.mean.next.ui.ToggleRow
import io.github.wboat.mean.next.ui.pageMotion

private enum class Page(val title: String) {
    HOME("设置"), CONNECTION("模型连接"), PAPER("纸面排版"), INPUT("输入与动效"),
    COMPANION("我的伙伴"), STYLE("偏好与文风"), MEMORY("本机记忆"),
}

private class Destination(val page: Page, val scroll: ScrollState = ScrollState(0))

private class SettingsNavigation(root: Page) {
    private var stack by mutableStateOf(listOf(Destination(root)))
    val current get() = stack.last()
    val depth get() = stack.size
    var pending by mutableStateOf<(() -> Unit)?>(null)
    fun open(page: Page) { stack = stack + Destination(page) }
    fun leave(changed: Boolean, action: () -> Unit) {
        if (changed) pending = action else action()
    }
    fun back(changed: Boolean, action: () -> Unit) {
        if (stack.size == 1) leave(changed, action) else stack = stack.dropLast(1)
    }
}

@Composable
internal fun Settings(
    prefs: Preferences,
    connectionOnly: Boolean,
    saving: Boolean,
    onSave: (Preferences) -> Unit,
    onBack: () -> Unit,
    companionOnly: Boolean,
    mind: CompanionMind,
    reason: String,
    privatePaper: Boolean,
    onPrivate: (Boolean) -> Unit,
    onMind: (String, String, String) -> Unit,
    onQuiet: () -> Unit,
    quiet: Boolean,
) {
    val root = when {
        connectionOnly -> Page.CONNECTION
        companionOnly -> Page.COMPANION
        else -> Page.HOME
    }
    val form = remember(prefs, root) { SettingsForm(prefs) }
    val draft = form.draft
    val connection = form.connection()
    val nav = remember(root) { SettingsNavigation(root) }
    val current = nav.current
    val editing = !saving && nav.pending == null
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val clearFocus: () -> Unit = {
        focus.clearFocus()
        keyboard?.hide()
    }
    val open: (Page) -> Unit = { page ->
        if (editing) { clearFocus(); nav.open(page) }
    }
    val back: () -> Unit = {
        if (nav.pending != null) nav.pending = null
        else if (!saving) { clearFocus(); nav.back(form.changed, onBack) }
    }
    BackHandler(onBack = back)
    val canSave = editing && form.changed && connection.valid && form.styleValid
    // Neither secret input nor local memories and writing preferences belong in the activity state.
    CompositionLocalProvider(LocalSaveableStateRegistry provides null) {
        Column(Modifier.fillMaxSize().pageMotion(current, nav.depth)) {
            PageBar(
                title = current.page.title, onBack = back,
                action = when {
                    current.page == Page.MEMORY || nav.pending != null -> ""
                    saving -> "保存中"
                    else -> "保存"
                },
                enabled = canSave,
                onAction = {
                    if (canSave) {
                        clearFocus()
                        onSave(form.candidate)
                    }
                },
            )
            key(current) {
                if (nav.pending != null) {
                    Column(Modifier.heightIn(max = 232.dp).verticalScroll(rememberScrollState()).padding(horizontal = 22.dp)) {
                        ConfirmAction("放弃未保存的设置？", "已立即生效的操作会保留。", "放弃修改", { nav.pending = null }) {
                            val action = nav.pending
                            nav.pending = null
                            action?.invoke()
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
                if (current.page == Page.MEMORY) {
                    MemoryPage(mind, editing, prefs.useMemory, onMind)
                } else Column(
                    Modifier.weight(1f).fillMaxWidth().verticalScroll(current.scroll)
                        .padding(horizontal = 22.dp).padding(bottom = 36.dp),
                ) {
                    when (current.page) {
                        Page.HOME -> {
                            SectionTitle("伙伴与连接")
                            LineRow("模型连接", connection.summary) { open(Page.CONNECTION) }
                            LineRow("我的伙伴", when {
                                !form.styleValid -> "请检查称呼与偏好"
                                privatePaper -> "本篇私密"
                                quiet -> "静静陪我 · 临时"
                                else -> modeLabel(draft.mode) + if (draft.mode == 0) "" else " · 停笔 ${draft.pause} 秒"
                            }) { open(Page.COMPANION) }
                            SectionTitle("纸面与输入")
                            LineRow("纸面排版", listOf(
                                if (draft.dark) "深色" else if (draft.warm) "暖纸" else "白纸",
                                if (draft.serif) "宋体" else "系统字体", "${draft.size.toInt()} sp",
                            ).joinToString(" · ")) { open(Page.PAPER) }
                            LineRow("输入与动效", listOfNotNull(
                                if (draft.literalAt) null else "@ 提问",
                                if (draft.literalHash) null else "# 发送",
                                "连聊停笔 ${draft.chatDelay} 秒",
                            ).joinToString(" · ")) {
                                open(Page.INPUT)
                            }
                            SectionTitle("隐私")
                            OfflineSetting(form, editing)
                            PrivateSetting(privatePaper, editing, onPrivate)
                        }
                        Page.CONNECTION -> ConnectionPage(form, connection, editing, connectionOnly)
                        Page.PAPER -> PaperPage(form, editing)
                        Page.INPUT -> InputPage(form, editing)
                        Page.COMPANION -> CompanionPage(
                            form, connection, editing, mind, reason, privatePaper, onPrivate, quiet,
                            onQuiet = { if (editing) { clearFocus(); nav.leave(form.changed, onQuiet) } }, onConnect = { open(Page.CONNECTION) },
                            onStyle = { open(Page.STYLE) }, onMemories = { open(Page.MEMORY) },
                        )
                        Page.STYLE -> StylePage(form, connection, editing, mind, privatePaper, quiet, onMind)
                        Page.MEMORY -> Unit
                    }
                    if (form.changed && nav.pending == null) {
                        Spacer(Modifier.height(16.dp))
                        when {
                            !connection.valid && current.page != Page.CONNECTION -> Note("模型连接尚未填完，请返回检查。", true)
                            !form.styleValid && current.page != Page.STYLE -> Note("请在「我的伙伴」检查称呼与偏好。", true)
                            else -> Note("点右上角「保存」后，所有页面的设置一起生效。")
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun OfflineSetting(form: SettingsForm, enabled: Boolean) {
    ToggleRow("完全离线", form.draft.offline, "保留连接设置，暂停所有模型请求并关闭自动短答。", enabled) {
        form.update(form.draft.copy(offline = it))
    }
}

@Composable
internal fun PrivateSetting(privatePaper: Boolean, enabled: Boolean, onPrivate: (Boolean) -> Unit) {
    ToggleRow("本篇私密", privatePaper, "立即生效。暂停自动陪伴、连聊、学习和偏好共享。手动提问需逐次确认。", enabled, onPrivate)
}

@Composable
internal fun Note(text: String, error: Boolean = false) {
    Text(
        text, Modifier.padding(vertical = 5.dp), style = MaterialTheme.typography.bodyMedium,
        color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ConfirmAction(
    title: String, message: String, action: String, dismiss: () -> Unit,
    destructive: Boolean = true, confirm: () -> Unit,
) {
    BackHandler(onBack = dismiss)
    Column(Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
        Text(title, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.titleMedium)
        Note(message)
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = dismiss) { Text("取消") }
            TextButton(onClick = confirm) {
                Text(action, color = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
            }
        }
    }
}
