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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.wboat.mean.next.R
import io.github.wboat.mean.next.mind.CompanionMind
import io.github.wboat.mean.next.store.Preferences
import io.github.wboat.mean.next.ui.IconCommand
import io.github.wboat.mean.next.ui.LineRow
import io.github.wboat.mean.next.ui.Mark
import io.github.wboat.mean.next.ui.PageBar
import io.github.wboat.mean.next.ui.SectionTitle
import io.github.wboat.mean.next.ui.ToggleRow
import io.github.wboat.mean.next.ui.pageMotion
import io.github.wboat.mean.next.ui.MotionFeedback
import io.github.wboat.mean.next.ui.LocalMotion

private enum class Page(val title: Int) {
    HOME(R.string.pref_home), CONNECTION(R.string.pref_connection), PAPER(R.string.pref_paper),
    INPUT(R.string.pref_input), FOCUS(R.string.pref_focus_motion), OUTPUT(R.string.pref_output),
    QUESTIONS(R.string.pref_questions), COMPANION(R.string.pref_companion),
    STYLE(R.string.pref_style), MEMORY(R.string.pref_memory),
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
    SettingsFeedback(draft.motion) {
        Column(Modifier.fillMaxSize().pageMotion(current, nav.depth)) {
            PageBar(
                title = stringResource(current.page.title), onBack = back,
                action = when {
                    current.page == Page.MEMORY || nav.pending != null -> ""
                    saving -> stringResource(R.string.pref_saving)
                    current.page == Page.CONNECTION -> stringResource(R.string.pref_save_connection)
                    else -> stringResource(R.string.pref_save)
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
                        ConfirmAction("放弃未保存的设置？", "各页未保存的修改将丢失。已立即生效的操作会保留。", "放弃修改",
                            { nav.pending = null }, mark = Mark.UNDO) {
                            val action = nav.pending
                            nav.pending = null
                            action?.invoke()
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
                if (current.page == Page.MEMORY) {
                    MemoryPage(mind, editing, prefs.useMemory, onMind)
                } else SettingsBody(current.scroll, draft.takeIf { current.page == Page.PAPER }) {
                    when (current.page) {
                        Page.HOME -> {
                            SectionTitle(stringResource(R.string.pref_writing))
                            LineRow(stringResource(Page.PAPER.title), stringResource(R.string.pref_paper_summary,
                                stringResource(if (draft.dark) R.string.pref_night else if (draft.warm) R.string.pref_warm else R.string.pref_white),
                                stringResource(if (draft.serif) R.string.pref_serif else R.string.pref_system_font), draft.size.toInt(),
                            )) { open(Page.PAPER) }
                            LineRow(stringResource(Page.INPUT.title), stringResource(R.string.pref_input_summary)) { open(Page.INPUT) }
                            LineRow(stringResource(Page.FOCUS.title), stringResource(R.string.pref_focus_summary)) { open(Page.FOCUS) }
                            LineRow(stringResource(Page.OUTPUT.title), stringResource(R.string.pref_output_summary)) { open(Page.OUTPUT) }
                            SectionTitle(stringResource(R.string.pref_partner_group))
                            LineRow(stringResource(Page.QUESTIONS.title), listOfNotNull(
                                if (draft.literalAt) null else stringResource(R.string.pref_at_short),
                                if (draft.literalHash) null else stringResource(R.string.pref_hash_short),
                                stringResource(R.string.pref_chat_summary, draft.chatDelay),
                            ).joinToString(" · ")) { open(Page.QUESTIONS) }
                            LineRow(stringResource(Page.COMPANION.title), when {
                                !form.styleValid -> "请检查称呼与偏好"
                                privatePaper -> "本篇私密"
                                quiet -> "静静陪我 · 临时"
                                else -> modeLabel(draft.mode) + if (draft.mode == 0) "" else " · 停笔 ${draft.pause} 秒"
                            }) { open(Page.COMPANION) }
                            LineRow(stringResource(Page.CONNECTION.title), connection.summary) { open(Page.CONNECTION) }
                            SectionTitle(stringResource(R.string.pref_privacy))
                            OfflineSetting(form, editing)
                            PrivateSetting(privatePaper, editing, onPrivate)
                            Note(stringResource(R.string.pref_storage_note))
                        }
                        Page.CONNECTION -> ConnectionPage(form, connection, editing, connectionOnly)
                        Page.PAPER -> PaperPage(form, editing)
                        Page.INPUT -> InputPage(form, editing)
                        Page.FOCUS -> FocusPage(form, editing)
                        Page.OUTPUT -> OutputPage(form, editing)
                        Page.QUESTIONS -> QuestionsPage(form, editing)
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
                            else -> Note(stringResource(R.string.pref_save_note))
                        }
                    }
                }
            }
        }
    }
}

@Composable private fun SettingsFeedback(enabled: Boolean, content: @Composable () -> Unit) {
    // Neither secret input nor local memories and writing preferences belong in the activity state.
    CompositionLocalProvider(LocalSaveableStateRegistry provides null) {
        MotionFeedback(LocalMotion.current && enabled, content)
    }
}

@Composable
private fun ColumnScope.SettingsBody(scroll: ScrollState, paper: Preferences?, content: @Composable ColumnScope.() -> Unit) {
    BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
        // Keep the sample beside the controls while scrolling. On short windows or at large
        // font scales let the whole page scroll, so the preview cannot crowd out the controls.
        val pin = paper != null && maxWidth >= 340.dp && maxHeight >= 500.dp &&
            with(LocalDensity.current) { 30.sp.toDp() } <= 34.dp
        Column(Modifier.fillMaxSize()) {
            if (pin && paper != null) PaperPreview(paper)
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll).padding(bottom = 36.dp)) {
                if (!pin && paper != null) PaperPreview(paper)
                Column(Modifier.padding(horizontal = 22.dp), content = content)
            }
        }
    }
}

@Composable
internal fun OfflineSetting(form: SettingsForm, enabled: Boolean) {
    ToggleRow(stringResource(R.string.pref_offline), form.draft.offline, stringResource(R.string.pref_offline_note), enabled) {
        form.update(form.draft.copy(offline = it))
    }
}

@Composable
internal fun PrivateSetting(privatePaper: Boolean, enabled: Boolean, onPrivate: (Boolean) -> Unit) {
    ToggleRow(stringResource(R.string.pref_private), privatePaper, stringResource(R.string.pref_private_note), enabled, onPrivate)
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
    destructive: Boolean = true, mark: Mark = if (destructive) Mark.DELETE else Mark.CHECK, confirm: () -> Unit,
) {
    BackHandler(onBack = dismiss)
    Column(Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
        Text(title, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.titleMedium)
        Note(message)
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            IconCommand(Mark.CLOSE, "取消", onClick = dismiss)
            IconCommand(mark, action, primary = !destructive, danger = destructive, onClick = confirm)
        }
    }
}
