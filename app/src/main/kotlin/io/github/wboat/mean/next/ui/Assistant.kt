package io.github.wboat.mean.next.ui

import android.animation.ValueAnimator
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import io.github.wboat.mean.next.R

@Composable internal fun PartnerPen(active: Boolean) {
    val pulse = if (active && ValueAnimator.areAnimatorsEnabled()) {
        rememberInfiniteTransition(label = "伙伴").animateFloat(.36f, 1f,
            infiniteRepeatable(tween(780, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "呼吸")
    } else null
    Box(Modifier.size(3.dp, 18.dp).graphicsLayer { alpha = pulse?.value ?: 1f }
        .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(2.dp)))
}

@Composable internal fun passageStyle(s: Studio): TextStyle {
    val p = s.prefs
    val page = remember { FontFamily(Font(R.font.mean_page)) }
    return TextStyle(fontFamily = if (p.serif) page else FontFamily.Default,
        fontSize = p.size.sp, lineHeight = p.spacing.em)
}

internal val Question.quietOnly: Boolean
    get() = kind == "陪伴" && (input.isBlank() || input.trim() == "静静陪我")

internal val Question.unsupported: Boolean get() = kind == "查证" || kind == "执行"

internal val Question.readyToSend: Boolean
    get() = !stale && !complete && !running && !unsupported && (rewrite || input.isNotBlank() || quietOnly ||
        (includeQuote && quote.isNotBlank() && kind in listOf("续写", "仿写", "反驳")))

@Composable internal fun Assistant(
    s: Studio, q: Question, onAdopt: () -> Unit, close: () -> Unit, collapse: () -> Unit,
    onLiteral: () -> Unit = {}, onKeep: () -> Unit = {},
) = key(q) {
    val colors = MaterialTheme.colorScheme
    val p = s.prefs
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val draft = remember { DraftInput() }
    val body = passageStyle(s)
    val canEdit = !q.stale && !q.running && !q.complete
    val scroll = key(canEdit, q.complete, q.pick) { rememberScrollState() }
    var feedbackOpen by remember { mutableStateOf(false) }
    var compare by remember { mutableStateOf(false) }
    val screen = androidx.compose.ui.platform.LocalWindowInfo.current.containerSize
    val shortAnswer = q.complete && (screen.width > screen.height ||
        screen.height < with(androidx.compose.ui.platform.LocalDensity.current) { 540.dp.roundToPx() })
    fun unfocus() { focus.clearFocus(); keyboard?.hide() }
    fun connect() { unfocus(); s.settings(true) }
    fun submit() {
        if (!draft.ready() || s.blocked || !q.readyToSend) return
        if (!q.quietOnly && !p.connected) { connect(); return }
        unfocus()
        s.send(q)
    }
    Column(Modifier.fillMaxWidth().testTag("partner")) {
        HorizontalDivider(color = colors.outlineVariant)
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            PartnerPen(q.running && p.breathe && p.motion)
            Text(when {
                q.running -> "正在回答"
                q.rewrite -> "改写选文"
                q.parent.isNotBlank() -> "追问"
                q.complete -> p.person
                else -> "问伙伴"
            }, Modifier.weight(1f).padding(start = 10.dp).semantics { heading() },
                fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            TextButton(onClick = collapse) { Text("收起") }
            IconAction(Mark.CLOSE, "结束并放弃这次提问", onClick = close)
        }
        // Measure the header and actions first. A single short reply only takes its natural height.
        Column(Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(scroll)
            .padding(horizontal = 20.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (q.stale) {
                Notice("正文已改变，这次回答不会替换原文。")
                TextButton(onClick = { s.ask(s.hasSelection && q.rewrite) }) { Text("按当前光标重新提问") }
            }
            if (canEdit) {
                InstructionField(s, q, draft, false, ::submit, onLiteral,
                    Modifier.fillMaxWidth().background(colors.surfaceVariant, RoundedCornerShape(14.dp))
                        .padding(horizontal = 12.dp, vertical = 4.dp))
            }
            if ((!shortAnswer || compare) && !q.quietOnly && (q.includeQuote || canEdit || q.rewrite) && q.quote.isNotBlank()) {
                Passage(q.quote, body, if (q.includeQuote) "原句" else "未引用原句",
                    if (canEdit && !q.rewrite) ({ q.includeQuote = !q.includeQuote }) else null, q.includeQuote)
            }
            if ((!shortAnswer || compare) && !q.quietOnly && q.parent.isNotBlank()) Passage(q.parent, body, "承接上次回答")
            if (canEdit) {
                SendScope(s, q)
                RequestTools(q, draft, onLiteral, onKeep)
            } else if ((!shortAnswer || compare) && q.input.isNotBlank()) Notice(q.input)
            if (q.complete) {
                if (q.options.size > 1) ChoiceButtons(s, q)
                SelectionContainer { Text(q.chosen, Modifier.testTag("complete-answer"), style = body, color = colors.primary) }
                if (!q.stale) {
                    Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                        if (shortAnswer) TextButton(onClick = { compare = !compare }) { Text(if (compare) "收起对照" else "对照原句") }
                        TextButton(onClick = { s.follow(q) }) { Text("追问") }
                        TextButton(onClick = { s.again(q) }) { Text(if (q.rewrite) "再改改" else "换一句") }
                        TextButton(onClick = { s.skip(q) }) { Text("略过") }
                        if (s.sensing) TextButton(onClick = { feedbackOpen = !feedbackOpen }) {
                            Text(if (feedbackOpen) "收起反馈" else "反馈")
                        }
                    }
                    if (feedbackOpen && s.sensing) Feedback(s, q)
                }
            } else if (q.answer.isNotBlank()) {
                Text(q.answer, style = body, color = colors.primary)
                if (!q.running) Notice("回答未完成，无法采纳。")
            }
            if (q.error.isNotEmpty() && !q.stale) Text(q.error, color = colors.error,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }, fontSize = 14.sp)
            if (canEdit && p.connected && q.error.isNotEmpty()) {
                TextButton(onClick = ::connect) { Text("检查模型连接") }
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End), verticalAlignment = Alignment.CenterVertically) {
            if (canEdit) TextButton(onClick = { draft.newLine() }) { Text("换行") }
            when {
                q.stale -> TextButton(onClick = close) { Text("回到正文") }
                q.running -> OutlinedButton(onClick = { s.stop(q) }) { Text("停止回答") }
                q.complete -> {
                    TextButton(onClick = close) { Text("放弃") }
                    Button(onClick = onAdopt, enabled = !s.blocked && q.chosen.isNotBlank(), modifier = Modifier.testTag("adopt")) {
                        Text(if (q.rewrite) "替换原句" else if (q.target.text.isEmpty()) "插入正文" else "插到选文后")
                    }
                }
                q.unsupported -> Button(onClick = { q.kind = "讨论"; q.error = "" }) { Text("改为普通提问") }
                !p.connected && !q.quietOnly -> Button(onClick = { if (draft.ready()) connect() }) {
                    Text(if (p.offline) "联网设置" else "连接模型")
                }
                else -> {
                    Button(onClick = ::submit, enabled = !s.blocked && q.readyToSend, modifier = Modifier.testTag("send")) {
                        Text(when {
                            q.quietOnly -> "静静陪我"
                            p.mode == 0 -> "仅这一次"
                            q.rewrite -> "生成建议"
                            else -> "发送"
                        })
                    }
                }
            }
        }
    }
}

@Composable private fun Notice(value: String) {
    Text(value, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 14.sp, lineHeight = 21.sp)
}

@Composable private fun Passage(
    text: String, body: TextStyle, title: String, toggle: (() -> Unit)? = null, included: Boolean = true,
) {
    var open by remember(text) { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().background(colors.surfaceVariant, RoundedCornerShape(12.dp))
        .padding(horizontal = 12.dp, vertical = 6.dp)) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
            Notice(title)
            if (toggle != null) TextButton(onClick = toggle) { Text(if (included) "移除引用" else "引用") }
            if (included) TextButton(onClick = { open = !open }) { Text(if (open) "收起原文" else "查看全文") }
        }
        if (included) Text(text, style = body, maxLines = if (open) Int.MAX_VALUE else 2,
            overflow = TextOverflow.Ellipsis, color = colors.onSurface)
    }
}

@Composable private fun SendScope(s: Studio, q: Question) {
    val p = s.prefs
    when {
        q.unsupported -> Notice(if (q.kind == "查证") "伙伴无法联网查证。可改为讨论查证思路。" else "伙伴无法代你执行任务。可改为讨论步骤。")
        q.quietOnly -> Notice("这次只在本机陪伴，不联网、不学习。")
        p.offline -> Notice("完全离线已开启。可保留要求，联网设置更改后再确认发送。")
        !p.connected -> Notice("先连接模型。返回后会保留原句和要求，等你确认再发送。")
        else -> {
            val scope = buildList {
                add(when {
                    q.input.isNotBlank() -> "本次要求"
                    q.rewrite -> "默认要求「保留原意，改写得更自然」"
                    else -> "${q.kind}要求"
                })
                if (q.includeQuote && q.quote.isNotBlank()) add("引用原句")
                if (q.parent.isNotBlank()) add("上次回答")
                if (s.guidance.isNotBlank()) add("伙伴偏好")
            }
            Notice("将向 ${p.model} 发送${scope.joinToString("、")}。" +
                if (p.mode == 0) "仅限本次，之后继续独处。" else "")
            if (s.guidance.isNotBlank()) Notice(s.guidance)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun RequestTools(q: Question, draft: DraftInput, onLiteral: () -> Unit, onKeep: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    FlowRow(Modifier.fillMaxWidth()) {
        TextButton(onClick = { open = !open }) { Text(if (open) "收起方式" else "${q.kind} · ${q.style}") }
        if (q.literal.isNotEmpty()) TextButton(onClick = { if (draft.ready()) onLiteral() }) { Text("还原 ${q.literal}") }
        if (q.input.isNotBlank()) TextButton(onClick = { if (draft.ready()) onKeep() }) { Text("保留为正文") }
    }
    if (open) {
        if (!q.rewrite) FlowRow(Modifier.fillMaxWidth()) {
            for (kind in listOf("讨论", "续写", "仿写", "反驳", "陪伴")) {
                Choice(kind, q.kind == kind) { q.kind = kind; q.error = "" }
            }
        }
        FlowRow(Modifier.fillMaxWidth()) {
            for (style in listOf("短答", "反问", "备选", "展开")) Choice(style, q.style == style) { q.style = style }
        }
    }
}

@Composable private fun Choice(label: String, active: Boolean, click: () -> Unit) {
    TextButton(onClick = click, modifier = Modifier.semantics { selected = active }) {
        Text(if (active) "✓ $label" else label)
    }
}

@Composable private fun ChoiceButtons(s: Studio, q: Question) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
        q.options.indices.forEach { index -> Choice("备选 ${index + 1}", index == q.pick) { if (!s.blocked) q.pick = index } }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun Feedback(s: Studio, q: Question) {
    if (!s.prefs.learning) Notice("自动学习已关闭，不记录表达偏好。")
    FlowRow(Modifier.fillMaxWidth()) {
        if (s.prefs.learning) for ((event, label) in listOf("short" to "再短些", "question" to "只提问",
            "listen" to "只倾听", "continue" to "多续写")) {
            TextButton(onClick = { s.feedback(q, event) }) { Text(label) }
        }
        TextButton(onClick = { s.feedback(q, "dismiss") }) { Text("这次别打扰") }
        if (q.feedback.isNotBlank()) TextButton(onClick = { s.feedback(q, "undo") }) { Text("撤销反馈") }
    }
    if (q.feedback.isNotBlank()) Text(q.feedback, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, fontSize = 14.sp)
}
