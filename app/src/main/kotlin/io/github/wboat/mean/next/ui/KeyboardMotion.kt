package io.github.wboat.mean.next.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import kotlin.math.roundToInt

/** Heights for two different keyboards both mean 'open'. Only a transition to or from zero swaps controls. */
internal fun keyboardFraction(from: Int, to: Int, current: Int, fallback: Float): Float = when {
    from > 0 && to > 0 -> 1f
    from == to -> if (current > 0) 1f else fallback
    else -> (current.toFloat() / maxOf(from, to)).coerceIn(0f, 1f)
}

private class KeyboardExtent(var height: Int = 0, var closing: Boolean = false)

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun keyboardReveal(
    visible: Boolean, ime: WindowInsets = WindowInsets.ime, start: WindowInsets = WindowInsets.imeAnimationSource,
    end: WindowInsets = WindowInsets.imeAnimationTarget, bars: WindowInsets = WindowInsets.systemBars.union(WindowInsets.displayCutout),
): State<Float> {
    val density = LocalDensity.current
    val target = if (visible) 1f else 0f
    if (!LocalMotion.current) return rememberUpdatedState(target)
    // A docked IME supplies its own clock. Never leave a second tween running behind it:
    // a short dismiss would otherwise reveal that tween again when the insets reset.
    val docked by remember(density, ime, start, end, bars) { derivedStateOf {
        // During normal opening/closing the endpoints are sufficient. Leave the live
        // bottom inset to layout instead of observing it in composition on every frame.
        val base = bars.getBottom(density)
        start.getBottom(density) > base || end.getBottom(density) > base || ime.getBottom(density) > base
    } }
    val fallback = remember { Animatable(0f) }
    // A reversal can report the *partial* height as the next source. Use the full
    // extent until an endpoint is reached, then accept a new candidate-row height.
    val extent = remember(density) { KeyboardExtent() }
    val endpoints by remember(density, start, end, bars) { derivedStateOf {
        val base = bars.getBottom(density)
        (start.getBottom(density) - base).coerceAtLeast(0) to (end.getBottom(density) - base).coerceAtLeast(0)
    } }
    val (from, to) = endpoints
    val source = remember(endpoints, extent) {
        when {
            from == to -> from
            to == 0 -> maxOf(from, extent.height)
            extent.closing && from < to && to == extent.height -> 0
            else -> from
        }
    }
    SideEffect {
        extent.height = if (to == 0) source else to
        extent.closing = to == 0 && source > 0
    }
    LaunchedEffect(docked, visible) {
        if (docked) {
            if (fallback.value != 0f) fallback.snapTo(0f)
        } else if (fallback.value != target) {
            // Floating keyboards have no bottom inset. Wait one frame for a late system target.
            if (visible) withFrameNanos { }
            if (!docked) fallback.animateTo(target, tween(if (visible) 150 else 138, easing = Settle))
        }
    }
    return remember(density, ime, source, to, bars, fallback, start, end) { derivedStateOf {
        val base = bars.getBottom(density)
        val current = ime.getBottom(density) - base
        keyboardFraction(source, to, current, if (!docked) fallback.value else 0f)
    } }
}

/** Premeasure the strip at full size. The idle label and buttons never share a hit area. */
internal fun Modifier.keyboardPart(progress: State<Float>, incoming: Boolean = true, grow: Boolean = false): Modifier =
    clipToBounds().layout { child, bounds ->
        val part = child.measure(bounds)
        val height = if (grow) (part.height * progress.value).roundToInt().coerceIn(bounds.minHeight, bounds.maxHeight) else part.height
        layout(part.width, height) {
            val p = progress.value
            val amount = when {
                grow -> ((p - .68f) / .32f).coerceIn(0f, 1f)
                incoming -> ((p - .16f) / .64f).coerceIn(0f, 1f)
                else -> (1f - p / .16f).coerceIn(0f, 1f)
            }
            // System insets already translate the bar. Keep symbols level with fixed commands.
            if (amount > 0f) part.placeRelativeWithLayer(0, (height - part.height) / 2) { alpha = amount }
        }
    }
