package io.github.wboat.mean.next.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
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
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.wboat.mean.next.R
import io.github.wboat.mean.next.ai.AnswerSurface
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable internal fun Modifier.paperCard(collapsed: Boolean = false): Modifier {
    val colors = MaterialTheme.colorScheme
    if (collapsed) return padding(horizontal = 10.dp).background(colors.surface)
    val shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp, bottomStart = 20.dp, bottomEnd = 20.dp)
    return padding(start = 10.dp, end = 10.dp, bottom = 9.dp).shadow(5.dp, shape).clip(shape)
        .background(colors.surfaceVariant).border(1.dp, colors.onSurfaceVariant.copy(.50f), shape)
}

internal fun cardSpace(available: Dp): Dp {
    val reserve = 48.dp + (available - 248.dp).coerceIn(0.dp, 62.dp)
    return (available - reserve).coerceAtLeast(48.dp)
}

private fun Density.stopHeight(step: Int, room: Dp, rich: Boolean = false): Float {
    val height = when (step) {
        0 -> 48.dp
        1 -> if (rich) (132.dp * fontScale.coerceIn(1f, 1.35f)) else 72.dp
        2 -> (room * .39f).coerceAtLeast(188.dp)
        3 -> (room * (if (fontScale > 1.3f) .67f else .61f)).coerceAtLeast(188.dp)
        else -> room
    }
    return minOf(room, height).toPx()
}

internal fun cardStop(stops: List<Float>, step: Int, origin: Float, distance: Float, threshold: Float): Int {
    if (abs(distance) < threshold) return step
    val target = origin - distance
    // Several stops can coincide in landscape. Prefer the closest distinct height in the drag direction.
    val choices = stops.indices.filter { if (distance > 0) stops[it] < origin else stops[it] > origin }
    return choices.minWithOrNull(compareBy<Int> { abs(stops[it] - target) }.thenBy { abs(it - step) }) ?: step
}

/** The handle owns resizing. Text selection, the checklist and body scroll keep their own gestures. */
@Composable internal fun AnswerCard(s: Studio, q: Question, room: Dp, liveRoom: Density.() -> Dp, adopt: () -> Unit,
                                   adoptTurn: (Int) -> Unit, adoptPortion: (String) -> Unit,
                                   conversation: @Composable (Modifier) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val motion = LocalMotion.current
    val density = LocalDensity.current
    val rich = q.card.structured || q.building != null
    val steps = remember(density, room, rich) { List(5) { density.stopHeight(it, room, rich) } }
    val step = q.cardStep
    var reviewing by remember(q) { mutableStateOf(false) }
    val active = !s.blocked && !q.preediting && s.question === q && !q.stale
    val past = q.history.getOrNull(q.viewing)
    if (past != null) {
        PastCard(s, q, past, room, active, adoptTurn)
        return
    }
    val scroll = remember(q) { ScrollState(q.cardScroll) }
    DisposableEffect(q) { onDispose { q.cardScroll = scroll.value } }
    // Rebase immediately when the viewport changes. Drag samples only invalidate measurement.
    val position = remember(steps, motion) { Animatable(steps[step]) }
    var direct by remember(position) { mutableFloatStateOf(Float.NaN) }
    var release by remember(position) { mutableIntStateOf(0) }
    var dragging by remember(position) { mutableStateOf(false) }
    val height = remember(position, step) {
        { if (!direct.isNaN()) direct else if (motion) position.value else steps[step] }
    }
    LaunchedEffect(position, step, dragging, release) {
        if (dragging) return@LaunchedEffect
        if (!direct.isNaN()) {
            position.snapTo(direct)
            direct = Float.NaN
        }
        if (motion && position.value != steps[step]) {
            val far = abs(position.value - steps[step]) > with(density) { 150.dp.toPx() }
            position.animateTo(steps[step], tween(if (far) 220 else 155, easing = Settle))
        }
    }
    val surface = q.surface
    val html = q.html
    var reading by remember(html) { mutableStateOf(false) }
    var failed by remember(html) { mutableStateOf(false) }
    val web = html != null && !reading && !reviewing && !failed
    val caption = when {
        html != null || q.style == "HTML" -> if (reading || failed) "HTML · 文字" else "HTML · 互动"
        q.style == "A2UI" || surface != null -> "A2UI · 互动"
        q.continuous -> "追问 · 第 ${q.history.size + 1} 轮"
        q.style == "展开" -> stringResource(R.string.inline_expand)
        else -> "回答"
    }
    fun snap(next: Int) {
        if (!active) return
        s.pauseChat(q)
        q.cardStep = next.coerceIn(0, 4)
    }
    BackHandler(step > 0 && active && !s.expanded) { snap(if (step > 1) 1 else 0) }
    BackHandler(reviewing && active) { reviewing = false }
    val small = step < 2 || room < 128.dp
    val line = colors.onSurfaceVariant.copy(alpha = .22f)
    val checks = surface?.items?.count { it.kind == "check" } ?: 0
    val done = surface?.items?.count { it.kind == "check" && it.checked } ?: 0
    Column(Modifier.fillMaxWidth().layout { child, bounds ->
        // Follow the current IME frame in measure, without launching another spring or tween.
        val correction = stopHeight(step, liveRoom(), rich) - steps[step]
        val px = (height() + correction).roundToInt().coerceIn(bounds.minHeight, bounds.maxHeight)
        val card = child.measure(bounds.copy(minHeight = px, maxHeight = px))
        layout(card.width, px) { card.placeRelative(0, 0) }
    }.testTag("answer-card")
        .paperCard(step == 0)
        .semantics { paneTitle = caption }) {
        val label = if (small) "展开回答" else "收起回答"
        Box(Modifier.fillMaxWidth().height(if (step == 1 && !rich) 72.dp else 57.dp)
            .pointerInput(position, step, active) {
                if (!active) return@pointerInput
                var start = 0f
                var delta = 0f
                fun finish() { dragging = false; release++ }
                try {
                    detectVerticalDragGestures(onDragStart = {
                        s.pauseChat(q)
                        start = height()
                        direct = start
                        delta = 0f
                        dragging = true
                    }, onDragCancel = { finish() }, onDragEnd = {
                        snap(cardStop(steps, step, start, delta, 20.dp.toPx()))
                        finish()
                    }) { change, dy ->
                        change.consume()
                        delta += dy
                        direct = (start - delta).coerceIn(steps.first(), steps.last())
                    }
                } finally { if (dragging) finish() }
            }) {
            if (step == 0) Box(Modifier.fillMaxSize().testTag("card-edge").semantics { contentDescription = label }
                .clickable(enabled = active, role = Role.Button) { snap(if (rich) 4 else 3) }, contentAlignment = Alignment.Center) {
                Box(Modifier.fillMaxWidth(.46f).height(3.dp).background(colors.primary.copy(.48f), CircleShape))
            } else {
            Box(Modifier.align(Alignment.TopCenter).padding(top = 9.dp).size(38.dp, 3.dp)
                .background(colors.onSurfaceVariant.copy(.52f), CircleShape))
            Row(Modifier.fillMaxSize().padding(start = 17.dp, end = 6.dp, top = 9.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).fillMaxHeight().testTag("card-handle").semantics {
                    customActions = listOf(CustomAccessibilityAction("向上展开") { snap(step + 1); active },
                        CustomAccessibilityAction("向下收起") { snap(step - 1); active })
                }.clickable(enabled = active, role = Role.Button, onClickLabel = label) { snap(if (!small) 1 else if (rich) 4 else 3) },
                    verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(2.dp, 15.dp).background(colors.primary, CircleShape))
                    Spacer(Modifier.width(9.dp))
                    Text(when {
                        q.running -> "正在回答…"
                        step == 1 && rich -> q.card.intro.ifBlank { q.input }.ifBlank { caption }
                        step == 1 -> q.answer.substringBefore('\n').ifBlank { q.input }.ifBlank { caption }
                        reviewing -> "回看与反馈"
                        checks > 0 -> "$caption　$done / $checks"
                        else -> caption
                    }, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = if (step == 1) colors.onSurface else colors.onSurfaceVariant)
                }
                if (html != null && !failed && !reviewing && !small) {
                    IconCommand(if (reading) Mark.CARD else Mark.BOOK, if (reading) "回到互动" else "查看写入文字",
                        Modifier.testTag("html-mode"), enabled = active) { reading = !reading }
                }
                CardIcon(if (step == 4) Mark.HALF else Mark.PREVIOUS,
                    if (step == 4) "收至半屏" else "向上展开", active) { snap(if (step == 4 || small && !rich) 3 else 4) }
                CardIcon(Mark.CLOSE, "关闭回答", active) { s.dismissQuestion() }
            }
            }
        }
        if (step == 1 && q.complete && rich) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { TurnTile(q.currentTurn(), -1, active) { snap(4) } }
                if (s.sensing) InlineAction("追问", Modifier.testTag("card-follow"), enabled = active, mark = Mark.FOLLOW) { s.follow(q) }
            }
        } else if (!rich && small && motion && step < 2 && q.answer.isNotBlank()) {
            // A clipped excerpt fills the receding sheet. No controls or input connection linger.
            val visible by remember(position, height) { derivedStateOf { height() > with(density) { 85.dp.toPx() } } }
            if (visible) Text(q.answer.take(320), Modifier.clearAndSetSemantics { }.padding(horizontal = 17.dp),
                fontSize = 16.sp, lineHeight = 25.sp, color = colors.onSurfaceVariant, maxLines = 8)
        }
        if (html != null) InteractiveHtml(html, web && !small, s.cardNetwork, Modifier.fillMaxWidth().weight(1f).padding(horizontal = 8.dp)) { failed = true }
        if (!small) {
            if (!q.complete && !q.running || q.options.isNotEmpty()) {
                conversation(Modifier.weight(1f).padding(horizontal = 16.dp))
            } else {
                val reviewScroll = rememberScrollState()
                if (!web) Column(Modifier.fillMaxWidth().weight(1f).padding(bottom = 6.dp).arrive(reviewing, if (reviewing) 1 else 0)
                    .verticalScroll(if (reviewing) reviewScroll else scroll)
                    .padding(horizontal = 17.dp)) {
                    if (reviewing) {
                        AnswerOptions(s, q, motion, active, initiallyOpen = true) {
                            PartialInk(q, active, adoptPortion)
                            InlineAction(stringResource(R.string.inline_retry), enabled = active, mark = Mark.RETRY) { s.again(q) }
                        }
                        q.history.forEachIndexed { index, previous ->
                            HorizontalDivider(Modifier.padding(vertical = 10.dp), thickness = .5.dp, color = line)
                            if (previous.prompt.isNotBlank()) Text(previous.prompt, Modifier.testTag("review-prompt-$index").padding(bottom = 5.dp),
                                fontWeight = FontWeight.SemiBold, fontSize = 16.sp, lineHeight = 24.sp)
                            if (previous.folded) TurnTile(previous, index, active) { s.pauseChat(q); q.viewing = index }
                            else Text(previous.answer, fontSize = 15.sp, lineHeight = 25.sp, color = colors.onSurfaceVariant)
                        }
                    } else if (q.running && q.building != null) {
                        if (q.receivingCard) CardSkeleton(q.card.intro, q.building == "HTML")
                        else Text(q.card.intro.ifBlank { "正在准备…" }, Modifier.testTag("card-intro").padding(vertical = 9.dp),
                            fontSize = 17.sp, lineHeight = 26.sp)
                    } else if (surface != null) NativeSurface(q.card, surface, active) { next ->
                        if (!s.blocked && s.question === q && q.surface === surface) { q.surface = next; q.answer = next.plainText }
                    } else {
                        if (failed) InlineNote("互动页面不可用，已显示静态文字。", error = true)
                        if (q.input.isNotBlank()) Text(q.input, Modifier.padding(bottom = 10.dp), fontWeight = FontWeight.SemiBold,
                            fontSize = 19.sp, lineHeight = 28.sp)
                        if (q.answer.isNotBlank()) SelectionContainer {
                            val size = (s.prefs.size - 2f).coerceIn(15f, 23f)
                            Text(q.answer, Modifier.testTag("card-text"), color = lerp(colors.onSurface, colors.primary, .15f),
                                fontSize = size.sp, lineHeight = (size * 1.58f).sp,
                                style = MaterialTheme.typography.bodyLarge.copy(lineBreak = LineBreak.Paragraph))
                        }
                        if (q.running && q.answer.isBlank()) Text(when (q.style) {
                            "A2UI" -> "正在组织卡片…"
                            "HTML" -> "正在制作互动页面…"
                            else -> "正在写…"
                        },
                            fontSize = 14.sp, color = colors.onSurfaceVariant)
                    }
                    if (q.error.isNotBlank()) InlineNote(q.error, error = true)
                    Spacer(Modifier.height(12.dp))
                }
                HorizontalDivider(Modifier.padding(horizontal = 18.dp), thickness = .5.dp, color = line)
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 9.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    if (q.running) InlineAction("停止回答", enabled = active, mark = Mark.STOP) { s.stop(q) }
                    else if (reviewing) InlineAction("回到回答", Modifier.testTag("card-resume"), enabled = active, mark = Mark.BACK) {
                        reviewing = false
                    } else {
                        if (web) InlineAction("预览写入文字", Modifier.testTag("html-preview"), enabled = active, mark = Mark.BOOK) { reading = true }
                        else InlineAction(stringResource(if (q.rewrite) R.string.inline_replace else R.string.inline_write),
                            Modifier.testTag("card-adopt"), enabled = active, accented = true,
                            mark = if (q.rewrite) Mark.REPLACE else Mark.INSERT, click = adopt)
                        if (s.sensing) InlineAction("追问", Modifier.testTag("card-follow"), enabled = active, mark = Mark.FOLLOW) { s.follow(q) }
                        CardIcon(Mark.RETRY, stringResource(R.string.inline_retry), active) { s.again(q) }
                        CardIcon(Mark.MORE, "回看与反馈", active) { reviewing = true }
                    }
                    InlineAction("收起", Modifier.testTag("card-fold"), enabled = active, mark = Mark.NEXT) { snap(1) }
                }
            }
        }
    }
}

@Composable private fun CardIcon(mark: Mark, label: String, enabled: Boolean, onClick: () -> Unit) {
    IconCommand(mark, label, enabled = enabled, onClick = onClick)
}

@Composable internal fun SurfaceLeaf(surface: AnswerSurface, index: Int, enabled: Boolean, change: (AnswerSurface) -> Unit) {
    val colors = MaterialTheme.colorScheme
    surface.items[index].let { item ->
        when (item.kind) {
            "title" -> Text(item.text, Modifier.padding(bottom = 10.dp).semantics { heading() },
                fontSize = 19.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold)
            "heading" -> Text(item.text, Modifier.padding(vertical = 4.dp).semantics { heading() },
                fontSize = 15.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium)
            "divider" -> HorizontalDivider(Modifier.padding(vertical = 12.dp), thickness = .5.dp, color = colors.onSurfaceVariant.copy(.22f))
            "check" -> Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("card-check-$index")
                .toggleable(item.checked, enabled = enabled, role = Role.Checkbox) { checked ->
                    change(surface.copy(items = surface.items.toMutableList().apply { set(index, item.copy(checked = checked)) }))
                }, verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(19.dp).border(1.5.dp, if (item.checked) colors.primary else colors.onSurfaceVariant, CircleShape),
                    contentAlignment = Alignment.Center) {
                    val checked = if (item.checked) 1f else 0f
                    val tick = if (LocalMotion.current) animateFloatAsState(checked,
                        tween(if (item.checked) 165 else 100, easing = Settle), label = "check") else null
                    Glyph(Mark.CHECK, colors.primary, Modifier.size(12.dp).graphicsLayer {
                        val t = tick?.value ?: checked
                        alpha = t
                        scaleX = .55f + .45f * t
                        scaleY = scaleX
                    })
                }
                Text(item.text, Modifier.padding(start = 12.dp, top = 6.dp, bottom = 6.dp), fontSize = 16.sp, lineHeight = 24.sp,
                    color = if (item.checked) colors.onSurfaceVariant else colors.onSurface,
                    textDecoration = if (item.checked) TextDecoration.LineThrough else null)
            }
            else -> Text(item.text, Modifier.padding(bottom = 8.dp), fontSize = 16.sp, lineHeight = 26.sp, color = colors.onSurface)
        }
    }
}
