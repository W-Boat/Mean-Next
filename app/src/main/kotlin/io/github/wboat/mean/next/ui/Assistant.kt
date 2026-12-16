package io.github.wboat.mean.next.ui

import android.animation.ValueAnimator
import android.app.Application
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.*
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import io.github.wboat.mean.next.R

@Composable internal fun PartnerPen(active: Boolean) {
    val pulse = if (active && LocalMotion.current && ValueAnimator.areAnimatorsEnabled()) {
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
    mark: Mark,
    click: () -> Unit,
) {
    IconCommand(mark, label, modifier, enabled, primary = accented, onClick = click)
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
    val app = s.getApplication<Application>()
    return when {
        q.unsupported -> app.getString(if (q.kind == "查证") R.string.inline_no_search else R.string.inline_no_run)
        q.quietOnly -> app.getString(R.string.inline_local)
        p.offline -> app.getString(R.string.inline_offline)
        !p.connected -> app.getString(R.string.inline_no_model)
        else -> buildList {
            if (q.workContext.isNotEmpty()) add("附本次作品资料")
            if (s.privatePaper || p.mode == 0) add(app.getString(R.string.inline_once))
            if (q.parent.isNotBlank() && s.sensing) add(app.getString(R.string.inline_with_answer))
            if (!q.continuous && !q.quick && s.guidance.isNotBlank()) add(app.getString(R.string.inline_with_prefs))
            if (q.includeQuote && q.quote.isNotBlank()) add(app.getString(R.string.inline_with_quote))
            add(p.model)
            if (q.includeQuote && q.quote.isNotBlank()) {
                // Expanded scope below shows the exact passage. Avoid laying out all 16K characters while typing.
                val excerpt = if (q.quote.length <= 96) q.quote else q.quote.take(96).dropLastWhile { it.isHighSurrogate() } + "…"
                add(app.getString(R.string.inline_quote_text, excerpt))
            }
        }.joinToString(" · ")
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun RequestDetails(
    s: Studio, q: Question, draft: DraftInput, onLiteral: () -> Unit, onKeep: () -> Unit,
) {
    val p = s.prefs
    fun modify(action: () -> Unit) {
        if (s.question !== q || s.blocked || !s.expanded || !draft.ready() || s.route != Route.PAPER || s.connecting) return
        s.pauseChat(q)
        action()
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        val guidance = if (!q.quietOnly && !q.continuous && !q.quick) s.guidance else ""
        if (!q.quietOnly && !q.unsupported && p.connected) {
            val instruction = when {
                q.input.isNotBlank() -> stringResource(R.string.inline_instruction)
                q.rewrite -> stringResource(R.string.inline_default_rewrite)
                else -> stringResource(R.string.inline_kind_instruction, q.kind)
            }
            val parts = mutableListOf(instruction)
            if (q.workContext.isNotEmpty()) parts.add("本次作品资料")
            if (q.includeQuote && q.quote.isNotBlank()) parts.add(stringResource(R.string.inline_original))
            if (q.parent.isNotBlank() && s.sensing) parts.add(stringResource(R.string.inline_selected_answer))
            if (guidance.isNotBlank()) parts.add(stringResource(R.string.inline_prefs))
            InlineNote(stringResource(R.string.inline_send_to, p.model, parts.joinToString("、")) +
                if (s.privatePaper || p.mode == 0) stringResource(R.string.inline_no_auto) else "")
        }
        if (!q.quietOnly && q.quote.isNotBlank()) {
            if (q.rewrite) Box(Modifier.heightIn(min = 48.dp), contentAlignment = Alignment.CenterStart) {
                InlineNote(stringResource(if (q.includeQuote) R.string.inline_quoted else R.string.inline_unquoted))
            } else ToggleRow(stringResource(R.string.inline_quoted), q.includeQuote, enabled = !s.blocked) { value ->
                modify { q.includeQuote = value }
            }
            if (q.includeQuote) Text(q.quote, style = passageStyle(s), color = MaterialTheme.colorScheme.onSurface)
        }
        if (!q.quietOnly && s.sensing && q.parent.isNotBlank() && q.parent != q.thread.lastOrNull()) {
            InlineNote(stringResource(R.string.inline_carry))
            Text(q.parent, style = passageStyle(s), color = MaterialTheme.colorScheme.primary)
        }
        if (guidance.isNotBlank()) InlineNote(guidance)
        if (!q.quietOnly && !q.unsupported && p.connected && !p.offline && !q.quick && !q.auto && !q.continuous && s.sensing)
            WorkContext(s, q)
        if (!q.rewrite) ChoiceStrip(kinds, q.kind) { kind ->
            modify { q.kind = kind; q.error = "" }
        }
        ChoiceStrip(styles, q.style) { style -> modify {
            q.style = style
            q.error = ""
            if (q.cardStyle) {
                q.cardStep = 3
                s.collapse(q)
            }
        } }
        FlowRow(Modifier.fillMaxWidth()) {
            InlineAction(stringResource(R.string.inline_new_line), mark = Mark.NEWLINE) { modify { draft.newLine() } }
            if (q.literal.isNotEmpty()) InlineAction(stringResource(R.string.inline_restore, q.literal), mark = Mark.UNDO) { modify(onLiteral) }
            if (q.input.isNotBlank()) InlineAction(stringResource(R.string.inline_convert), Modifier.testTag("inline-convert"), mark = Mark.INSERT) { modify(onKeep) }
            if (!q.quietOnly && p.connected) InlineAction(stringResource(R.string.inline_connection_check), mark = Mark.LINK) { modify { s.settings(true) } }
        }
    }
}

// Values to the left are request protocol keys, independent of the locale of the visible label.
private val kinds = mapOf("讨论" to R.string.inline_discussion, "续写" to R.string.glyph_continue,
    "仿写" to R.string.inline_imitate, "反驳" to R.string.inline_rebut, "陪伴" to R.string.inline_companion)
private val styles = mapOf("自动" to R.string.inline_auto_format, "展开" to R.string.inline_expand,
    "A2UI" to R.string.inline_surface, "HTML" to R.string.inline_html, "短答" to R.string.inline_brief,
    "反问" to R.string.inline_rhetorical, "备选" to R.string.inline_options)

@Composable internal fun scopeSummary(q: Question, summary: String): String {
    val intent = if (q.rewrite) R.string.glyph_rewrite else kinds[q.kind]
    return if (intent == null || q.kind == "讨论" || q.quietOnly) summary
    else stringResource(R.string.inline_intent, stringResource(intent), summary)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun ChoiceStrip(values: Map<String, Int>, selected: String, select: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    FlowRow(Modifier.fillMaxWidth().background(colors.surfaceVariant, RoundedCornerShape(12.dp)).selectableGroup(),
        horizontalArrangement = Arrangement.SpaceEvenly) {
        for ((key, name) in values) {
            val chosen = selected == key
            Box(Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).selectable(chosen, role = Role.RadioButton) { select(key) }
                .padding(4.dp).segmentInk(chosen, colors.surface, colors.outlineVariant), contentAlignment = Alignment.Center) {
                Text(stringResource(name), Modifier.padding(horizontal = 7.dp, vertical = 6.dp), fontSize = 13.sp,
                    lineHeight = 19.sp, color = if (chosen) colors.onSurface else colors.onSurfaceVariant,
                    fontWeight = if (chosen) FontWeight.SemiBold else FontWeight.Normal)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun AnswerOptions(s: Studio, q: Question, motion: Boolean, enabled: Boolean,
                                       initiallyOpen: Boolean = false,
                                       overflow: (@Composable (Boolean) -> Unit)? = null,
                                       trailing: (@Composable () -> Unit)? = null,
                                       actions: @Composable () -> Unit) {
    var more by remember(q) { mutableStateOf(initiallyOpen) }
    var compare by remember(q) { mutableStateOf(false) }
    var feedback by remember(q) { mutableStateOf(false) }
    val quoted = q.includeQuote && q.quote.isNotBlank()
    val canCompare = quoted || q.input.isNotBlank()
    BackHandler(more && enabled && (!initiallyOpen || compare || feedback)) {
        when {
            feedback -> feedback = false
            compare -> compare = false
            else -> more = false
        }
    }
    FlowRow(Modifier.fillMaxWidth()) {
        actions()
        if (!initiallyOpen && (overflow != null || canCompare || s.sensing)) {
            val state = stringResource(if (more) R.string.inline_more_open else R.string.inline_more_closed)
            InlineAction(stringResource(if (more) R.string.inline_hide else R.string.glyph_more),
                Modifier.testTag("inline-more").semantics { stateDescription = state }, enabled, accented = more, mark = Mark.MORE) {
                more = !more
            }
        }
        trailing?.invoke()
    }
    InlineOptions(more, motion) {
        Column {
            FlowRow(Modifier.fillMaxWidth()) {
                overflow?.invoke(enabled && more)
                if (canCompare) InlineAction(stringResource(when {
                    compare -> R.string.inline_hide_compare
                    quoted -> R.string.inline_compare
                    else -> R.string.inline_view_request
                }), Modifier.testTag("inline-compare"), enabled && more, accented = compare, mark = Mark.COMPARE) {
                    compare = !compare
                    feedback = false
                }
                if (s.sensing) InlineAction(stringResource(if (feedback) R.string.inline_hide_feedback else R.string.glyph_feedback),
                    Modifier.testTag("inline-feedback"), enabled && more, accented = feedback, mark = Mark.FEEDBACK) {
                    feedback = !feedback
                    compare = false
                }
            }
            InlineOptions(compare, motion) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (quoted) Text(q.quote, style = passageStyle(s), color = MaterialTheme.colorScheme.onSurface)
                    if (q.input.isNotBlank()) InlineNote(q.input)
                }
            }
            InlineOptions(feedback && s.sensing, motion) {
                Column {
                    val active = enabled && more && feedback && s.sensing
                    if (!s.prefs.learning) InlineNote(stringResource(R.string.inline_learning_off))
                    FlowRow(Modifier.fillMaxWidth()) {
                        if (s.prefs.learning) for ((event, label) in feedbackChoices) {
                            InlineAction(stringResource(label), enabled = active, mark = when (event) {
                                "short" -> Mark.SHORTEN
                                "question" -> Mark.ASK
                                "listen" -> Mark.LISTEN
                                else -> Mark.CONTINUE
                            }) { s.feedback(q, event) }
                        }
                        InlineAction(stringResource(R.string.inline_no_interrupt), enabled = active, mark = Mark.MOON) { s.feedback(q, "dismiss") }
                        if (q.feedback.isNotBlank()) InlineAction(stringResource(R.string.inline_undo_feedback), enabled = active, mark = Mark.UNDO) { s.feedback(q, "undo") }
                    }
                    if (q.feedback.isNotBlank()) Text(q.feedback, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

private val feedbackChoices = mapOf("short" to R.string.inline_shorter, "question" to R.string.inline_only_ask,
    "listen" to R.string.inline_listen, "continue" to R.string.inline_continue_more)
