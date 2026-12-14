package io.github.wboat.mean.next.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.wboat.mean.next.R
import io.github.wboat.mean.next.ai.AnswerSurface
import kotlin.math.abs

/** The handle owns resizing. Text selection, the checklist and body scroll keep their own gestures. */
@Composable internal fun AnswerCard(s: Studio, q: Question, room: Dp, adopt: () -> Unit,
                                   conversation: @Composable (Modifier) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val motion = LocalMotion.current
    val steps = listOf(48.dp, 72.dp, room * .39f, room * .61f, room).mapIndexed { i, height ->
        height.coerceIn(minOf(room, if (i >= 2) 188.dp else 48.dp), room)
    }
    val step = q.cardStep
    val active = !s.blocked && !q.preediting && s.question === q && !q.stale
    val scroll = remember(q) { ScrollState(q.cardScroll) }
    DisposableEffect(q) { onDispose { q.cardScroll = scroll.value } }
    val density = LocalDensity.current
    var drag by remember(room) { mutableFloatStateOf(0f) }
    val destination by animateDpAsState(steps[step], tween(if (motion) 210 else 0), label = "paper-edge")
    val height = if (drag == 0f) destination else (steps[step] - with(density) { drag.toDp() }).coerceIn(48.dp, room)
    val surface = q.surface
    val caption = stringResource(if (q.style == "A2UI" || surface != null) R.string.inline_surface else R.string.inline_expand)
    fun snap(next: Int) {
        if (!active) return
        s.pauseChat(q)
        q.cardStep = next.coerceIn(0, 4)
    }
    BackHandler(step > 0 && active && !s.expanded) { snap(if (step > 1) 1 else 0) }
    val small = step < 2 || height < 128.dp
    val shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp)
    val line = colors.outlineVariant
    Column(Modifier.fillMaxWidth().height(height).testTag("answer-card")
        .padding(horizontal = if (step == 0) 0.dp else 6.dp).shadow(if (step == 0) 0.dp else 6.dp, shape)
        .clip(shape).background(colors.surface).semantics { paneTitle = caption }) {
        val label = if (small) "展开回答" else "收起回答"
        Box(Modifier.fillMaxWidth().height(minOf(height, if (step == 1) 72.dp else 57.dp))
            .pointerInput(room, step, active) {
                if (active) detectVerticalDragGestures(onDragCancel = { drag = 0f }, onDragEnd = {
                    val d = drag
                    drag = 0f
                    if (abs(d) >= 20.dp.toPx()) {
                        val target = steps[step].toPx() - d
                        val nearest = steps.indices.minBy { abs(steps[it].toPx() - target) }
                        snap(if (d > 0) minOf(nearest, step - 1) else maxOf(nearest, step + 1))
                    }
                }) { change, dy -> change.consume(); drag += dy }
            }) {
            Box(Modifier.align(Alignment.TopCenter).padding(top = 7.dp).size(32.dp, 3.dp)
                .background(colors.onSurfaceVariant.copy(.34f), CircleShape))
            Row(Modifier.fillMaxSize().padding(start = 16.dp, end = 4.dp, top = if (step == 0) 0.dp else 7.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).fillMaxHeight().testTag("card-handle").semantics {
                    customActions = listOf(CustomAccessibilityAction("向上展开") { snap(step + 1); active },
                        CustomAccessibilityAction("向下收起") { snap(step - 1); active })
                }.clickable(enabled = active, role = Role.Button, onClickLabel = label) { snap(if (small) 3 else 1) },
                    verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(2.dp, 15.dp).background(colors.primary, CircleShape))
                    Spacer(Modifier.width(9.dp))
                    Text(when {
                        q.running -> "正在回答…"
                        step == 1 -> q.answer.substringBefore('\n').ifBlank { q.input }.ifBlank { caption }
                        else -> caption
                    }, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = if (step == 1) colors.onSurface else colors.onSurfaceVariant)
                }
                IconAction(if (small || step < 4) Mark.PREVIOUS else Mark.NEXT,
                    if (step == 4) "收至半屏" else "向上展开", active) { snap(if (step == 4) 3 else if (small) 3 else 4) }
                IconAction(Mark.CLOSE, "关闭回答", active) { s.dismissQuestion() }
            }
        }
        if (!small) {
            if (!q.complete && !q.running || q.options.isNotEmpty()) {
                conversation(Modifier.weight(1f).padding(horizontal = 16.dp))
            } else {
                Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(scroll).padding(horizontal = 20.dp)) {
                    if (surface != null) Checklist(surface, active) { next ->
                        if (active && q.surface === surface) { q.surface = next; q.answer = next.plainText }
                    } else {
                        if (q.input.isNotBlank()) Text(q.input, Modifier.padding(bottom = 12.dp), fontWeight = FontWeight.SemiBold,
                            fontSize = 19.sp, lineHeight = 28.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (q.answer.isNotBlank()) SelectionContainer {
                            Text(q.answer, Modifier.testTag("card-text"), style = passageStyle(s), color = colors.primary)
                        }
                        if (q.running && q.answer.isBlank()) Text(if (q.style == "A2UI") "正在整理清单…" else "正在写…",
                            fontSize = 14.sp, color = colors.onSurfaceVariant)
                    }
                    if (q.error.isNotBlank()) InlineNote(q.error, error = true)
                    Spacer(Modifier.height(12.dp))
                }
                HorizontalDivider(Modifier.padding(horizontal = 18.dp), thickness = .5.dp, color = line)
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    if (q.running) InlineAction("停止回答", enabled = active, mark = Mark.STOP) { s.stop(q) }
                    else {
                        InlineAction(stringResource(if (q.rewrite) R.string.inline_replace else R.string.inline_write),
                            Modifier.testTag("card-adopt"), enabled = active, accented = true, click = adopt)
                        if (s.sensing) InlineAction("追问", Modifier.testTag("card-follow"), enabled = active) { s.follow(q) }
                        InlineAction(stringResource(R.string.inline_retry), enabled = active) { s.again(q) }
                    }
                    InlineAction("收起", Modifier.testTag("card-fold"), enabled = active) { snap(1) }
                }
            }
        }
    }
}

@Composable private fun Checklist(surface: AnswerSurface, enabled: Boolean, change: (AnswerSurface) -> Unit) {
    val colors = MaterialTheme.colorScheme
    surface.items.forEachIndexed { index, item ->
        when (item.kind) {
            "title" -> Text(item.text, Modifier.padding(bottom = 8.dp).semantics { heading() },
                fontSize = 21.sp, lineHeight = 30.sp, fontWeight = FontWeight.SemiBold)
            "heading" -> Text(item.text, Modifier.padding(vertical = 4.dp).semantics { heading() },
                fontSize = 15.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium)
            "divider" -> HorizontalDivider(Modifier.padding(vertical = 12.dp), thickness = .5.dp, color = colors.outlineVariant)
            "check" -> Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("card-check-$index")
                .toggleable(item.checked, enabled = enabled, role = Role.Checkbox) { checked ->
                    change(surface.copy(items = surface.items.toMutableList().apply { set(index, item.copy(checked = checked)) }))
                }, verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(19.dp).border(1.5.dp, if (item.checked) colors.primary else colors.onSurfaceVariant, CircleShape),
                    contentAlignment = Alignment.Center) {
                    if (item.checked) Glyph(Mark.CHECK, colors.primary, Modifier.size(12.dp))
                }
                Text(item.text, Modifier.padding(start = 12.dp, top = 6.dp, bottom = 6.dp), fontSize = 16.sp, lineHeight = 24.sp,
                    color = if (item.checked) colors.onSurfaceVariant else colors.onSurface,
                    textDecoration = if (item.checked) TextDecoration.LineThrough else null)
            }
            else -> Text(item.text, fontSize = 15.sp, lineHeight = 24.sp, color = colors.onSurfaceVariant)
        }
    }
}
