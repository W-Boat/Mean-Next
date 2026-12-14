package io.github.wboat.mean.next.ui

import android.animation.ValueAnimator
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import io.github.wboat.mean.next.R
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs

private val light = lightColorScheme(
    primary = Color(0xff234eab), onPrimary = Color.White, background = Color.White,
    onBackground = Color(0xff252527), surface = Color.White, onSurface = Color(0xff252527),
    surfaceVariant = Color(0xfff4f5f7), surfaceContainer = Color(0xfff4f5f7), surfaceContainerLow = Color(0xfff4f5f7),
    onSurfaceVariant = Color(0xff626974), outlineVariant = Color(0xffe5e7eb),
    secondaryContainer = Color(0xffeaf0fd), onSecondaryContainer = Color(0xff204994), error = Color(0xffad332b),
)
private val night = darkColorScheme(
    primary = Color(0xffa7c5ff), onPrimary = Color(0xff102653), background = Color(0xff1c1d20),
    onBackground = Color(0xffefefee), surface = Color(0xff1c1d20), onSurface = Color(0xffefefee),
    surfaceVariant = Color(0xff292b30), surfaceContainer = Color(0xff292b30), surfaceContainerLow = Color(0xff292b30),
    onSurfaceVariant = Color(0xffb3b8c2), outlineVariant = Color(0xff383b42),
    secondaryContainer = Color(0xff253857), onSecondaryContainer = Color(0xffc0d3ff), error = Color(0xffffafa8),
)

private val ivory = light.copy(background = Color(0xfffffcf7), surface = Color(0xfffffcf7),
    onBackground = Color(0xff302c29), onSurface = Color(0xff302c29), onSurfaceVariant = Color(0xff69625c),
    outlineVariant = Color(0xffe5e0dc), surfaceVariant = Color(0xfff5f0ea), surfaceContainerLow = Color(0xfff5f0ea))

internal val LocalMotion = compositionLocalOf { true }

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun NextTheme(dark: Boolean, warm: Boolean = false, content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = when { dark -> night; warm -> ivory; else -> light }) {
        // Material components install their own ripple even when LocalIndication is overridden.
        CompositionLocalProvider(LocalRippleConfiguration provides null) { content() }
    }
}

@Composable internal fun Feedback(enabled: Boolean, content: @Composable () -> Unit) {
    var systemMotion by remember { mutableStateOf(ValueAnimator.areAnimatorsEnabled()) }
    DisposableEffect(Unit) {
        val listener = ValueAnimator.DurationScaleChangeListener { systemMotion = it > 0f }
        ValueAnimator.registerDurationScaleChangeListener(listener)
        onDispose { ValueAnimator.unregisterDurationScaleChangeListener(listener) }
    }
    val motion = enabled && systemMotion
    CompositionLocalProvider(
        LocalMotion provides motion,
        LocalIndication provides PaperPress(motion, MaterialTheme.colorScheme.onSurface),
        content = content,
    )
}

private data class PaperPress(val motion: Boolean, val ink: Color) : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource) = PressNode(interactionSource, motion, ink)
}

private class PressNode(
    private val source: InteractionSource, private val motion: Boolean, private val ink: Color,
) : Modifier.Node(), DrawModifierNode {
    private val pressure = Animatable(0f)
    private var focused by mutableStateOf(false)

    override fun onAttach() {
        coroutineScope.launch {
            pressure.snapTo(0f)
            focused = false
            var animation: Job? = null
            val presses = mutableSetOf<PressInteraction.Press>()
            source.interactions.collect { event ->
                when (event) {
                    is FocusInteraction.Focus -> { focused = true; return@collect }
                    is FocusInteraction.Unfocus -> { focused = false; return@collect }
                    is PressInteraction.Press -> presses.add(event)
                    is PressInteraction.Release -> presses.remove(event.press)
                    is PressInteraction.Cancel -> presses.remove(event.press)
                    else -> return@collect
                }
                val down = presses.isNotEmpty()
                val target = if (down) 1f else 0f
                animation?.cancel()
                if (!motion) pressure.snapTo(target) else animation = launch {
                    // A quick tap in a scrolling row can dispatch both events in the same frame.
                    if (event is PressInteraction.Release && pressure.value < .5f) pressure.snapTo(.5f)
                    pressure.animateTo(target, tween(if (down) 85 else 165, easing = LinearOutSlowInEasing))
                }
            }
        }
    }

    override fun ContentDrawScope.draw() {
        val amount = pressure.value
        if (amount == 0f && !focused) {
            drawContent()
            return
        }
        val inset = minOf(.035f, 3.dp.toPx() / size.maxDimension.coerceAtLeast(1f))
        val radius = CornerRadius(minOf(14.dp.toPx(), size.minDimension / 2f))
        scale(if (motion) 1f - inset * amount else 1f) {
            this@draw.drawContent()
            drawRoundRect(ink.copy(alpha = amount * .075f), cornerRadius = radius)
            if (focused) drawRoundRect(ink.copy(alpha = .58f), cornerRadius = radius, style = Stroke(2.dp.toPx()))
        }
    }
}

private class LastPage(var destination: Any, var depth: Int)

/** Animate only the destination. Retaining an outgoing AndroidView would keep a second input connection alive. */
@Composable internal fun Modifier.pageMotion(destination: Any, depth: Int): Modifier {
    val motion = LocalMotion.current
    val previous = remember { LastPage(destination, depth) }
    val slide = remember(destination, depth, motion) {
        Animatable(when {
            !motion || previous.destination == destination -> 0f
            previous.depth > depth -> -1f
            else -> 1f
        })
    }
    SideEffect { previous.destination = destination; previous.depth = depth }
    LaunchedEffect(slide) {
        if (slide.value != 0f) slide.animateTo(0f, tween(if (slide.value > 0f) 245 else 195, easing = LinearOutSlowInEasing))
    }
    if (!motion) return this
    val direction = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1f else 1f
    return graphicsLayer {
        translationX = slide.value * minOf(size.width * .055f, 24.dp.toPx()) * direction
        alpha = 1f - .38f * abs(slide.value)
    }
}

internal enum class Mark(val title: Int, val mirror: Boolean = false) {
    BACK(R.string.glyph_back, true), BOOK(R.string.glyph_book), ADD(R.string.glyph_add), CLOSE(R.string.glyph_close),
    GEAR(R.string.glyph_gear), UNDO(R.string.glyph_undo, true), REDO(R.string.glyph_redo, true), EXPORT(R.string.glyph_export),
    ARROW(R.string.glyph_arrow, true), SEND(R.string.glyph_send), STOP(R.string.glyph_stop), MOON(R.string.glyph_moon),
    PARTNER(R.string.glyph_partner), MORE(R.string.glyph_more), TOOLS(R.string.glyph_tools), KEYBOARD(R.string.glyph_keyboard),
    HIDE_KEYBOARD(R.string.glyph_hide_keyboard), OUTLINE(R.string.glyph_outline, true), READ(R.string.glyph_read),
    EDIT(R.string.glyph_edit), HISTORY(R.string.glyph_history), LOCK(R.string.glyph_lock), COPY(R.string.glyph_copy),
    PASTE(R.string.glyph_paste), SEARCH(R.string.glyph_search), REPLACE(R.string.glyph_replace, true), FORMAT(R.string.glyph_format, true),
    PIN(R.string.glyph_pin), CHECK(R.string.glyph_check), SORT(R.string.glyph_sort, true), SELECT(R.string.glyph_select),
    INVERT(R.string.glyph_invert), MERGE(R.string.glyph_merge), SAVE(R.string.glyph_save), PAPER(R.string.glyph_paper),
    SHARE(R.string.glyph_share, true), COMPARE(R.string.glyph_compare, true), RETRY(R.string.glyph_retry),
    FEEDBACK(R.string.glyph_feedback, true), DELETE(R.string.glyph_delete), DRAG(R.string.glyph_drag), ASK(R.string.glyph_ask),
    REWRITE(R.string.glyph_rewrite), CONTINUE(R.string.glyph_continue, true), AI(R.string.glyph_ai), FILTER(R.string.glyph_filter),
    TEMPLATE(R.string.glyph_template, true), PREVIOUS(R.string.glyph_previous), NEXT(R.string.glyph_next), RETURN(R.string.glyph_return),

    // Physical cursor movement always denotes the side of the visible line. Logical start/end follow direction.
    LEFT(R.string.glyph_left), RIGHT(R.string.glyph_right), EXTEND_LEFT(R.string.glyph_extend_left), EXTEND_RIGHT(R.string.glyph_extend_right),
    LINE_START(R.string.glyph_line_start, true), LINE_END(R.string.glyph_line_end, true), PARAGRAPH(R.string.glyph_paragraph),
    ALL(R.string.glyph_all), FIRST(R.string.glyph_first), LAST(R.string.glyph_last), COLLAPSE(R.string.glyph_collapse),
    FIND(R.string.glyph_find), RAISE(R.string.glyph_raise, true), LOWER(R.string.glyph_lower, true),
    INDENT(R.string.glyph_indent, true), OUTDENT(R.string.glyph_outdent, true),

    QUOTE(R.string.glyph_quote, true), BOLD(R.string.glyph_bold), ITALIC(R.string.glyph_italic), STRIKE(R.string.glyph_strike),
    LINK(R.string.glyph_link), LIST(R.string.glyph_list, true), NUMBERED(R.string.glyph_numbered), TODO(R.string.glyph_todo),
    DONE(R.string.glyph_done), CODE(R.string.glyph_code), CODE_BLOCK(R.string.glyph_code_block), FORMULA(R.string.glyph_formula),
    FOOTNOTE(R.string.glyph_footnote),
    MINUS(R.string.glyph_minus), SYMBOL(R.string.glyph_symbol), DATE(R.string.glyph_date), SLOT(R.string.glyph_slot),
    UNPIN(R.string.glyph_unpin), SCOPE(R.string.inline_scope), NEWLINE(R.string.inline_new_line, true),
    PAUSE(R.string.glyph_pause), LISTEN(R.string.inline_listen), SHORTEN(R.string.inline_shorter),
    FOLLOW(R.string.glyph_follow, true), INSERT(R.string.inline_write, true),
    EXIT(R.string.glyph_exit, true), HALF(R.string.glyph_half), CARD(R.string.glyph_card),
}

@Composable internal fun Glyph(mark: Mark, color: Color, modifier: Modifier = Modifier) {
    val palette = MaterialTheme.colorScheme
    val ink = if (mark == Mark.PARTNER) palette.onSurface.copy(alpha = color.alpha) else color
    val accent = palette.primary.copy(alpha = color.alpha)
    Spacer(modifier.size(24.dp).drawWithCache {
        val bounds = android.graphics.RectF(0f, 0f, size.width, size.height)
        val pen = ink.toArgb()
        val blue = accent.toArgb()
        onDrawBehind {
            drawGlyph(drawContext.canvas.nativeCanvas, mark, bounds, pen, blue, layoutDirection == LayoutDirection.Rtl)
        }
    })
}

@Composable internal fun IconAction(mark: Mark, label: String, enabled: Boolean = true, onClick: () -> Unit) {
    IconAction(mark, label, enabled, null, onClick)
}

@Composable internal fun IconAction(mark: Mark, label: String, enabled: Boolean = true, selected: Boolean?, onClick: () -> Unit) {
    IconCommand(mark, label, enabled = enabled, selected = selected, onClick = onClick)
}

private object LabelPosition : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection,
                                   popupContentSize: IntSize): IntOffset {
        val x = (anchorBounds.center.x - popupContentSize.width / 2).coerceIn(0, (windowSize.width - popupContentSize.width).coerceAtLeast(0))
        val y = anchorBounds.top - popupContentSize.height
        return IntOffset(x, if (y >= 0) y else anchorBounds.bottom)
    }
}

/** A long press only identifies the action. No navigation, focus transfer or command on release. */
@Composable internal fun IconCommand(mark: Mark, label: String, modifier: Modifier = Modifier, enabled: Boolean = true,
                                     primary: Boolean = false, danger: Boolean = false, selected: Boolean? = null,
                                     onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val focused by source.collectIsFocusedAsState()
    var hint by remember(mark, label) { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    Box(modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).semantics {
        contentDescription = label
        if (selected != null) this.selected = selected
    }.combinedClickable(interactionSource = source, indication = null, enabled = enabled, role = Role.Button,
        onLongClickLabel = "显示操作名称", onLongClick = { hint = true }, onClick = onClick), contentAlignment = Alignment.Center) {
        IconFace(mark, enabled, selected == true, focused, pressed,
            tint = when { danger -> colors.error; primary -> colors.primary; else -> colors.onSurface })
        if (hint) {
            LaunchedEffect(Unit) { kotlinx.coroutines.delay(1800); hint = false }
            Popup(popupPositionProvider = LabelPosition, onDismissRequest = { hint = false }) {
                Text(label, Modifier.widthIn(max = 260.dp).background(colors.onSurface, RoundedCornerShape(8.dp))
                    .padding(horizontal = 12.dp, vertical = 7.dp), color = colors.surface, fontSize = 14.sp, lineHeight = 20.sp)
            }
        }
    }
}

@Composable internal fun IconFace(mark: Mark, enabled: Boolean, selected: Boolean, focused: Boolean, pressed: Boolean,
                                 modifier: Modifier = Modifier, sample: Boolean = false, tint: Color = MaterialTheme.colorScheme.onSurface) {
    val colors = MaterialTheme.colorScheme
    val down = if (pressed && enabled) 1f else 0f
    val pressure = if (LocalMotion.current && !sample) animateFloatAsState(down,
        tween(if (pressed) 85 else 165, easing = LinearOutSlowInEasing), label = "icon") else null
    val shape = RoundedCornerShape(13.dp)
    Box(modifier.size(48.dp).padding(3.dp).graphicsLayer {
        val scale = 1f - .045f * (pressure?.value ?: if (sample) down else 0f)
        scaleX = scale
        scaleY = scale
    }.background(if (selected) colors.secondaryContainer else Color.Transparent, shape)
        .then(if (focused && enabled) Modifier.border(2.dp, colors.primary, shape) else Modifier)
        .drawBehind { drawRoundRect(colors.onSurface.copy(.1f * (pressure?.value ?: down)), cornerRadius = CornerRadius(13.dp.toPx())) },
        contentAlignment = Alignment.Center) {
        val ink = if (selected) colors.onSecondaryContainer else tint
        Glyph(mark, ink.copy(alpha = if (enabled) 1f else .36f), Modifier.size(21.dp))
    }
}

@Composable internal fun PageBar(title: String, onBack: () -> Unit, action: String, enabled: Boolean, onAction: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        IconAction(Mark.BACK, stringResource(R.string.glyph_back), onClick = onBack)
        Text(title, Modifier.weight(1f).semantics { heading() }, fontSize = 20.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold)
        if (action.isNotBlank()) IconCommand(if (action == stringResource(R.string.library_recover)) Mark.COPY else Mark.SAVE,
            action, enabled = enabled, primary = true, onClick = onAction)
    }
}

@Composable internal fun SectionTitle(text: String) {
    Text(text, Modifier.padding(top = 24.dp, bottom = 8.dp).semantics { heading() }, fontSize = 14.sp,
        fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable private fun RowScope.RowText(title: String, detail: String) {
    Column(Modifier.weight(1f).padding(vertical = 13.dp, horizontal = 1.dp)) {
        Text(title, fontSize = 16.sp, lineHeight = 24.sp)
        if (detail.isNotEmpty()) Text(detail, Modifier.padding(top = 3.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 14.sp, lineHeight = 20.sp)
    }
}

@Composable internal fun ToggleRow(title: String, checked: Boolean, detail: String = "", enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        RowText(title, detail)
        val colors = MaterialTheme.colorScheme
        val target = if (checked) 1f else 0f
        val travel = if (LocalMotion.current) animateFloatAsState(target,
            tween(170, easing = LinearOutSlowInEasing), label = "开关") else null
        Spacer(Modifier.size(43.dp, 26.dp).drawBehind {
            val fraction = travel?.value ?: target
            val x = if (layoutDirection == LayoutDirection.Rtl) 1f - fraction else fraction
            val half = size.height / 2f
            drawRoundRect(lerp(colors.onSurface.copy(.23f), colors.primary, fraction), cornerRadius = CornerRadius(half))
            drawCircle(lerp(Color.White, colors.onPrimary, fraction), radius = half - 3.dp.toPx(),
                center = Offset(half + x * (size.width - size.height), half))
        })
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

@Composable internal fun LineRow(title: String, detail: String = "", onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(role = Role.Button, onClick = onClick),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        RowText(title, detail)
        Glyph(Mark.ARROW, MaterialTheme.colorScheme.onSurfaceVariant, Modifier.size(17.dp))
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

@Composable internal fun Field(value: String, hint: String, modifier: Modifier = Modifier,
                               secret: Boolean = false, singleLine: Boolean = true, enabled: Boolean = true,
                               onEdit: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val shape = RoundedCornerShape(15.dp)
    BasicTextField(value, onEdit, modifier.fillMaxWidth().heightIn(min = 50.dp).background(colors.surfaceVariant, shape)
        .border(1.dp, if (focused) colors.primary.copy(.48f) else Color.Transparent, shape)
        .semantics { contentDescription = hint }.padding(horizontal = 14.dp, vertical = 11.dp),
        enabled = enabled, singleLine = singleLine, maxLines = if (singleLine) 1 else 4,
        textStyle = TextStyle(color = colors.onSurface, fontSize = 16.sp, lineHeight = 24.sp),
        interactionSource = interaction, cursorBrush = SolidColor(colors.primary),
        keyboardOptions = KeyboardOptions(keyboardType = if (secret) KeyboardType.Password else KeyboardType.Text,
            autoCorrectEnabled = if (secret) false else null),
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        decorationBox = { field ->
            Box(contentAlignment = Alignment.CenterStart) {
                if (value.isEmpty()) Text(hint, color = colors.onSurfaceVariant, fontSize = 15.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                field()
            }
        })
}
