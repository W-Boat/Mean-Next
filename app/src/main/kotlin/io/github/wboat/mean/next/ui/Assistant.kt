package io.github.wboat.mean.next.ui

import android.animation.ValueAnimator
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.*
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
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

@Composable internal fun InlineAction(
    label: String, modifier: Modifier = Modifier, enabled: Boolean = true, accented: Boolean = false,
    click: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val ink = if (accented) colors.primary else colors.onSurfaceVariant
    Box(modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)
        .clickable(enabled = enabled, role = Role.Button, onClick = click)
        .padding(horizontal = 8.dp, vertical = 4.dp), contentAlignment = Alignment.Center) {
        Text(label, color = if (enabled) ink else ink.copy(alpha = .46f), fontSize = 14.sp, lineHeight = 20.sp)
    }
}

@Composable internal fun InlineNote(value: String, error: Boolean = false) {
    Text(value, if (error) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier,
        color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        fontSize = 13.sp, lineHeight = 20.sp)
}

@Composable internal fun InlineOptions(visible: Boolean, motion: Boolean, content: @Composable () -> Unit) {
    if (motion) {
        AnimatedVisibility(visible, enter = expandVertically(tween(160), Alignment.Top) + fadeIn(tween(140)),
            exit = shrinkVertically(tween(140), Alignment.Top) + fadeOut(tween(95))) { content() }
    } else if (visible) content()
}

// The compact line states what will leave the device. The same draft stays mounted while checking it.
internal fun requestSummary(s: Studio, q: Question): String {
    val p = s.prefs
    return when {
        q.unsupported -> if (q.kind == "查证") "无法联网查证，可改为讨论" else "无法代为执行，可改为讨论"
        q.quietOnly -> "只在本机陪伴，不联网"
        p.offline -> "已开启完全离线，要求留在本机"
        !p.connected -> "先连接模型，回来后再确认发送"
        else -> buildList {
            if (s.privatePaper || p.mode == 0) add("仅这一次")
            if (q.parent.isNotBlank() && s.sensing) add("含所选回答")
            if (!q.continuous && !q.quick && s.guidance.isNotBlank()) add("含偏好")
            if (q.includeQuote && q.quote.isNotBlank()) add("含原句")
            add(p.model)
            if (q.includeQuote && q.quote.isNotBlank()) add("「${q.quote}」")
        }.joinToString(" · ")
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun RequestDetails(
    s: Studio, q: Question, draft: DraftInput, onLiteral: () -> Unit, onKeep: () -> Unit,
) {
    val p = s.prefs
    fun modify(action: () -> Unit) {
        if (s.question !== q || s.blocked || !draft.ready()) return
        s.pauseChat(q)
        action()
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (!q.quietOnly && !q.unsupported && p.connected) {
            val instruction = when {
                q.input.isNotBlank() -> "本次要求"
                q.rewrite -> "默认要求「保留原意，改写得更自然」"
                else -> "${q.kind}要求"
            }
            val parts = buildList {
                add(instruction)
                if (q.includeQuote && q.quote.isNotBlank()) add("原句")
                if (q.parent.isNotBlank() && s.sensing) add("所选回答")
                if (!q.continuous && !q.quick && s.guidance.isNotBlank()) add("伙伴偏好")
            }
            InlineNote("将向 ${p.model} 发送${parts.joinToString("、")}。" +
                if (s.privatePaper || p.mode == 0) "仅限本次，不会自动追问。" else "")
        }
        if (!q.quietOnly && q.quote.isNotBlank()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                InlineNote(if (q.includeQuote) "引用原句" else "未引用原句")
                if (!q.rewrite) InlineAction(if (q.includeQuote) "移除引用" else "引用", accented = true) {
                    modify { q.includeQuote = !q.includeQuote }
                }
            }
            if (q.includeQuote) Text(q.quote, style = passageStyle(s), color = MaterialTheme.colorScheme.onSurface)
        }
        if (!q.quietOnly && s.sensing && q.parent.isNotBlank() && q.parent != q.thread.lastOrNull()) {
            InlineNote("承接所选回答")
            Text(q.parent, style = passageStyle(s), color = MaterialTheme.colorScheme.primary)
        }
        if (!q.quietOnly && !q.continuous && !q.quick && s.guidance.isNotBlank()) InlineNote(s.guidance)
        if (!q.rewrite) FlowRow(Modifier.fillMaxWidth()) {
            for (kind in listOf("讨论", "续写", "仿写", "反驳", "陪伴")) {
                Choice(kind, q.kind == kind) { modify { q.kind = kind; q.error = "" } }
            }
        }
        FlowRow(Modifier.fillMaxWidth()) {
            for (style in listOf("短答", "反问", "备选", "展开")) {
                Choice(style, q.style == style) { modify { q.style = style } }
            }
        }
        FlowRow(Modifier.fillMaxWidth()) {
            InlineAction("换行") { modify { draft.newLine() } }
            if (q.literal.isNotEmpty()) InlineAction("还原 ${q.literal}") { modify(onLiteral) }
            if (q.input.isNotBlank()) InlineAction("保留为正文") { modify(onKeep) }
            if (!q.quietOnly && p.connected) InlineAction("检查连接") { modify { s.settings(true) } }
        }
    }
}

@Composable private fun Choice(label: String, active: Boolean, click: () -> Unit) {
    InlineAction(if (active) "✓ $label" else label, Modifier.semantics { selected = active },
        accented = active, click = click)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun AnswerOptions(s: Studio, q: Question, motion: Boolean, actions: @Composable () -> Unit) {
    var compare by remember(q) { mutableStateOf(false) }
    var feedback by remember(q) { mutableStateOf(false) }
    val quoted = q.includeQuote && q.quote.isNotBlank()
    FlowRow(Modifier.fillMaxWidth()) {
        actions()
        if (quoted || q.input.isNotBlank()) InlineAction(when {
            compare -> "收起对照"
            quoted -> "对照原句"
            else -> "查看要求"
        }) { compare = !compare }
        if (s.sensing) InlineAction(if (feedback) "收起反馈" else "反馈") { feedback = !feedback }
    }
    InlineOptions(compare, motion) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (quoted) Text(q.quote, style = passageStyle(s), color = MaterialTheme.colorScheme.onSurface)
            if (q.input.isNotBlank()) InlineNote(q.input)
        }
    }
    InlineOptions(feedback && s.sensing, motion) {
        Column {
            if (!s.prefs.learning) InlineNote("自动学习已关闭，不记录表达偏好。")
            FlowRow(Modifier.fillMaxWidth()) {
                if (s.prefs.learning) for ((event, label) in listOf("short" to "再短些", "question" to "只提问",
                    "listen" to "只倾听", "continue" to "多续写")) {
                    InlineAction(label) { s.feedback(q, event) }
                }
                InlineAction("这次别打扰") { s.feedback(q, "dismiss") }
                if (q.feedback.isNotBlank()) InlineAction("撤销反馈") { s.feedback(q, "undo") }
            }
            if (q.feedback.isNotBlank()) Text(q.feedback, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
