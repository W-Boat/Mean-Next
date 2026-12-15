package io.github.wboat.mean.next.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal val Studio.cardNetwork get() = !privatePaper && !prefs.offline && prefs.mode != 0

@Composable internal fun CardSkeleton(intro: String, html: Boolean) {
    val colors = MaterialTheme.colorScheme
    val pulse = if (LocalMotion.current) rememberInfiniteTransition(label = "card").animateFloat(
        .48f, .90f, infiniteRepeatable(tween(960), RepeatMode.Reverse), label = "breathing") else null
    Text(intro.ifBlank { if (html) "我会把这段内容做成互动页面。" else "我会把要点整理成一张卡片。" },
        Modifier.testTag("card-intro").padding(vertical = 9.dp), fontSize = 17.sp, lineHeight = 26.sp)
    Column(Modifier.fillMaxWidth().testTag("card-skeleton").semantics {
        contentDescription = if (html) "正在生成互动页面" else "正在生成卡片"
        liveRegion = LiveRegionMode.Polite
    }.background(colors.surface, RoundedCornerShape(16.dp)).padding(16.dp)
        .graphicsLayer { alpha = pulse?.value ?: .72f }, verticalArrangement = Arrangement.spacedBy(13.dp)) {
        val ink = colors.onSurfaceVariant.copy(.17f)
        val pill = RoundedCornerShape(6.dp)
        Box(Modifier.fillMaxWidth(.46f).height(14.dp).background(ink, pill))
        if (html) Box(Modifier.fillMaxWidth().height(98.dp).background(ink, pill))
        else for (width in listOf(.94f, .73f, .85f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(17.dp).border(2.dp, ink, pill))
                Spacer(Modifier.width(10.dp))
                Box(Modifier.fillMaxWidth(width).height(10.dp).background(ink, pill))
            }
        }
        Box(Modifier.width(82.dp).height(30.dp).background(colors.primary.copy(.15f), RoundedCornerShape(16.dp)))
    }
}

@Composable internal fun TurnTile(turn: ConversationTurn, index: Int, enabled: Boolean, open: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(15.dp)
    val html = turn.card?.html
    val type = when {
        html?.external == true -> "互动页面 · 含外部资源"
        html != null -> "互动页面"
        turn.card?.surface != null -> "互动卡片"
        else -> "长回答"
    }
    val title = turn.readable.lineSequence().firstOrNull { it.isNotBlank() }?.removePrefix("- [ ] ")?.removePrefix("- [x] ").orEmpty()
    Row(Modifier.fillMaxWidth().heightIn(min = 58.dp).testTag(if (index < 0) "card-preview" else "thread-answer-$index")
        .clip(shape).background(colors.surface).border(.5.dp, colors.outlineVariant, shape)
        .clickable(enabled, role = Role.Button, onClickLabel = "展开全部", onClick = open)
        .padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Glyph(if (html != null) Mark.CODE else Mark.CARD, colors.primary, Modifier.size(22.dp))
        Column(Modifier.weight(1f).padding(horizontal = 11.dp)) {
            Text(title.ifBlank { turn.prompt }, fontWeight = FontWeight.Medium, fontSize = 15.sp, lineHeight = 21.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(type, color = colors.onSurfaceVariant, fontSize = 12.sp, lineHeight = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Glyph(Mark.ARROW, colors.onSurfaceVariant, Modifier.size(17.dp))
    }
}

@Composable internal fun PastCard(s: Studio, q: Question, turn: ConversationTurn, room: Dp, active: Boolean, adopt: (Int) -> Unit) {
    val index = q.viewing
    val state = turn.card
    val html = state?.html
    val surface = state?.surface
    var reading by remember(turn) { mutableStateOf(false) }
    var failed by remember(turn) { mutableStateOf(false) }
    val web = html != null && !reading && !failed
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(turn) { s.pauseChat(q); keyboard?.hide() }
    fun close() { if (active) q.viewing = -1 }
    BackHandler { close() }
    Column(Modifier.fillMaxWidth().height(room).testTag("past-card").paperCard()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            InlineAction("回到对话", Modifier.testTag("past-close"), enabled = active, mark = Mark.BACK, click = ::close)
            Text(turn.prompt.ifBlank { "第 ${index + 1} 轮" }, Modifier.weight(1f), maxLines = 1,
                overflow = TextOverflow.Ellipsis, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            if (html != null && !failed) InlineAction(if (web) "查看写入文字" else "回到互动", enabled = active,
                mark = if (web) Mark.BOOK else Mark.CARD) { reading = !reading }
        }
        if (html != null) InteractiveHtml(html, web, s.cardNetwork, Modifier.fillMaxWidth().weight(1f).padding(horizontal = 8.dp)) { failed = true }
        if (!web) Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
            if (failed) InlineNote("互动页面不可用，已显示静态文字。", error = true)
            if (state != null && surface != null) NativeSurface(state, surface, active) { next ->
                if (active && q.history.getOrNull(index) === turn) state.surface = next
            } else SelectionContainer { Text(turn.readable, fontSize = 17.sp, lineHeight = 27.sp) }
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween) {
            if (!web) InlineAction(if (index == 0 && q.originalRewrite) "替换选文" else "写入文稿", enabled = active, mark = Mark.INSERT) { adopt(index) }
            if (s.sensing) InlineAction("从这轮追问", Modifier.testTag("past-follow"), enabled = active, mark = Mark.FOLLOW) { s.resumeTurn(q, index) }
            InlineAction("移除本轮", enabled = active, mark = Mark.DELETE) { s.discardTurn(q, index) }
            InlineAction("收起", enabled = active, mark = Mark.NEXT, click = ::close)
        }
    }
}
