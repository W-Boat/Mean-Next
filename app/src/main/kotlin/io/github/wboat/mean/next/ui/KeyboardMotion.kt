package io.github.wboat.mean.next.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/** Heights for two different keyboards both mean 'open'. Only a transition to or from zero swaps controls. */
internal fun keyboardFraction(from: Int, to: Int, current: Int, fallback: Float): Float = when {
    from > 0 && to > 0 -> 1f
    from == to -> if (current > 0) 1f else fallback
    else -> (current.toFloat() / maxOf(from, to)).coerceIn(0f, 1f)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun keyboardReveal(visible: Boolean): State<Float> {
    val density = LocalDensity.current
    val ime = WindowInsets.ime
    val start = WindowInsets.imeAnimationSource
    val end = WindowInsets.imeAnimationTarget
    val bars = WindowInsets.systemBars.union(WindowInsets.displayCutout)
    val target = if (visible) 1f else 0f
    if (!LocalMotion.current) return rememberUpdatedState(target)
    // A floating keyboard or a host without animated insets still gets a short transition.
    val fallback = animateFloatAsState(target, tween(160, delayMillis = if (visible) 0 else 64, easing = Settle), label = "keyboard-tools")
    return remember(density, ime, start, end, bars, fallback) { derivedStateOf {
        val base = bars.getBottom(density)
        val from = (start.getBottom(density) - base).coerceAtLeast(0)
        val to = (end.getBottom(density) - base).coerceAtLeast(0)
        keyboardFraction(from, to, ime.getBottom(density) - base, if (from == to) fallback.value else 0f)
    } }
}

/** Premeasure the strip at full size. The idle label and buttons never share a hit area. */
internal fun Modifier.keyboardPart(progress: State<Float>, incoming: Boolean = true, grow: Boolean = false): Modifier =
    clipToBounds().layout { child, bounds ->
        val part = child.measure(bounds)
        val height = if (grow) (part.height * progress.value).roundToInt().coerceIn(bounds.minHeight, bounds.maxHeight) else part.height
        layout(part.width, height) {
            val p = progress.value
            val amount = if (incoming) ((p - .30f) / .70f).coerceIn(0f, 1f) else (1f - p / .30f).coerceIn(0f, 1f)
            if (amount > 0f) part.placeRelativeWithLayer(0, 0) {
                alpha = amount
                translationY = (1f - amount) * (if (incoming) 8.dp else (-5).dp).toPx()
            }
        }
    }
