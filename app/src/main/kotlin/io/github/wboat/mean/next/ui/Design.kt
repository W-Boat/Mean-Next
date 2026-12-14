package io.github.wboat.mean.next.ui

import android.animation.ValueAnimator
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.node.DrawModifierNode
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

// Use the same press source as the Material surface. No second click handler or semantics node.
@Composable internal fun TextButton(
    onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    shape: Shape = ButtonDefaults.textShape, colors: ButtonColors = ButtonDefaults.textButtonColors(),
    elevation: ButtonElevation? = null, border: BorderStroke? = null,
    contentPadding: PaddingValues = ButtonDefaults.TextButtonContentPadding,
    interactionSource: MutableInteractionSource? = null, content: @Composable RowScope.() -> Unit,
) {
    val source = interactionSource ?: remember { MutableInteractionSource() }
    androidx.compose.material3.TextButton(onClick, modifier.indication(source, LocalIndication.current), enabled,
        shape, colors, elevation, border, contentPadding, source, content)
}

@Composable internal fun Button(
    onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    shape: Shape = ButtonDefaults.shape, colors: ButtonColors = ButtonDefaults.buttonColors(),
    elevation: ButtonElevation? = null, border: BorderStroke? = null,
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    interactionSource: MutableInteractionSource? = null, content: @Composable RowScope.() -> Unit,
) {
    val source = interactionSource ?: remember { MutableInteractionSource() }
    androidx.compose.material3.Button(onClick, modifier.indication(source, LocalIndication.current), enabled,
        shape, colors, elevation, border, contentPadding, source, content)
}

@Composable internal fun OutlinedButton(
    onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    shape: Shape = ButtonDefaults.outlinedShape, colors: ButtonColors = ButtonDefaults.outlinedButtonColors(),
    elevation: ButtonElevation? = null, border: BorderStroke? = ButtonDefaults.outlinedButtonBorder(enabled),
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    interactionSource: MutableInteractionSource? = null, content: @Composable RowScope.() -> Unit,
) {
    val source = interactionSource ?: remember { MutableInteractionSource() }
    androidx.compose.material3.OutlinedButton(onClick, modifier.indication(source, LocalIndication.current), enabled,
        shape, colors, elevation, border, contentPadding, source, content)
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
    return graphicsLayer {
        translationX = slide.value * minOf(size.width * .055f, 24.dp.toPx())
        alpha = 1f - .38f * abs(slide.value)
    }
}

internal enum class Mark { BACK, BOOK, ADD, CLOSE, GEAR, UNDO, REDO, EXPORT, ARROW, SEND, STOP, MOON }

@Composable internal fun Glyph(mark: Mark, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.size(22.dp)) {
        scale(size.minDimension / 24f, pivot = Offset.Zero) {
            val pen = Stroke(1.8f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            fun line(x: Float, y: Float, a: Float, b: Float) = drawLine(color, Offset(x,y), Offset(a,b), 1.8f, StrokeCap.Round)
            fun path(make: Path.() -> Unit) = drawPath(Path().apply(make), color, style = pen)
            when (mark) {
                Mark.BACK -> path { moveTo(15f,4f); lineTo(7f,12f); lineTo(15f,20f) }
                Mark.ARROW -> path { moveTo(9f,6f); lineTo(15f,12f); lineTo(9f,18f) }
                Mark.ADD -> { line(4f,12f,20f,12f); line(12f,4f,12f,20f) }
                Mark.CLOSE -> { line(5f,5f,19f,19f); line(5f,19f,19f,5f) }
                Mark.BOOK -> path {
                    moveTo(2f,4f); quadraticTo(7f,2f,12f,5f); quadraticTo(17f,2f,22f,4f)
                    lineTo(22f,19f); quadraticTo(17f,17f,12f,20f); quadraticTo(7f,17f,2f,19f)
                    close(); moveTo(12f,5f); lineTo(12f,20f)
                }
                Mark.GEAR -> {
                    line(3f,7f,6f,7f); line(12f,7f,21f,7f); drawCircle(color,3f,Offset(9f,7f),style=pen)
                    line(3f,17f,12f,17f); line(18f,17f,21f,17f); drawCircle(color,3f,Offset(15f,17f),style=pen)
                }
                Mark.UNDO -> path {
                    moveTo(9f,4f); lineTo(3f,10f); lineTo(9f,16f); moveTo(3f,10f); lineTo(14f,10f)
                    cubicTo(22f,10f,22f,20f,15f,20f)
                }
                Mark.REDO -> path {
                    moveTo(15f,4f); lineTo(21f,10f); lineTo(15f,16f); moveTo(21f,10f); lineTo(10f,10f)
                    cubicTo(2f,10f,2f,20f,9f,20f)
                }
                Mark.MOON -> path {
                    moveTo(10f,2.5f); cubicTo(-2f,5f,1f,22f,13f,21f)
                    quadraticTo(19f,20.5f,21f,14f); cubicTo(14f,16f,8f,10f,10f,2.5f); close()
                }
                Mark.EXPORT -> path {
                    moveTo(4f,13f); lineTo(4f,21f); lineTo(20f,21f); lineTo(20f,13f)
                    moveTo(12f,15f); lineTo(12f,2f); moveTo(7f,7f); lineTo(12f,2f); lineTo(17f,7f)
                }
                Mark.SEND -> path { moveTo(12f,20f); lineTo(12f,4f); moveTo(5f,11f); lineTo(12f,4f); lineTo(19f,11f) }
                Mark.STOP -> drawRect(color, Offset(6f,6f), androidx.compose.ui.geometry.Size(12f,12f))
            }
        }
    }
}

@Composable internal fun IconAction(mark: Mark, label: String, enabled: Boolean = true, onClick: () -> Unit) {
    Box(Modifier.size(48.dp).clip(CircleShape).semantics { contentDescription = label }
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick), contentAlignment = Alignment.Center) {
        Glyph(mark, MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 1f else .28f))
    }
}

@Composable internal fun PageBar(title: String, onBack: () -> Unit, action: String, enabled: Boolean, onAction: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        IconAction(Mark.BACK, "返回", onClick = onBack)
        Text(title, Modifier.weight(1f).semantics { heading() }, fontSize = 20.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold)
        if (action.isNotBlank()) TextButton(enabled = enabled, onClick = onAction) { Text(action, fontSize = 16.sp) }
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
