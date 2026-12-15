package io.github.wboat.mean.next.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.abs

internal val Settle = CubicBezierEasing(.2f, .76f, .24f, 1f)

private class Destination(var key: Any?, var depth: Int)

/** Keep only the new content mounted. In particular a transition must never retain a second IME owner. */
@Composable internal fun Modifier.arrive(key: Any, depth: Int = 0, vertical: Boolean = false,
                                       first: Boolean = false, page: Boolean = false): Modifier {
    val enabled = LocalMotion.current
    val previous = remember { Destination(if (first) null else key, depth) }
    val shift = remember(key, enabled) {
        Animatable(when {
            !enabled || previous.key == key -> 0f
            previous.depth > depth -> -1f
            else -> 1f
        })
    }
    SideEffect { previous.key = key; previous.depth = depth }
    if (!enabled) return this
    LaunchedEffect(shift) {
        if (shift.value != 0f) {
            val duration = when {
                page -> if (shift.value > 0f) 225 else 180
                vertical -> 195
                else -> 155
            }
            shift.animateTo(0f, tween(duration, easing = Settle))
        }
    }
    val sign = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1f else 1f
    return graphicsLayer {
        val t = shift.value
        translationX = if (vertical) 0f else t * sign * minOf(size.width * .05f, (if (page) 20 else 12).dp.toPx())
        translationY = if (vertical) t * minOf(size.height * .15f, 26.dp.toPx()) else 0f
        alpha = 1f - abs(t) * (if (vertical) .44f else .26f)
    }
}

/** The same footprint and hit rectangle throughout the selection transition, including wrapped rows. */
@Composable internal fun Modifier.segmentInk(active: Boolean, fill: Color, outline: Color? = null): Modifier {
    val target = if (active) 1f else 0f
    val selection = if (LocalMotion.current) animateFloatAsState(target, tween(145, easing = Settle), label = "selection") else null
    return drawBehind {
        val t = selection?.value ?: target
        if (t > 0f) {
            val pad = (1f - t) * minOf(3.dp.toPx(), size.minDimension / 2f)
            val start = Offset(pad, pad)
            val area = Size(size.width - 2 * pad, size.height - 2 * pad)
            val radius = CornerRadius((if (outline == null) 12 else 9).dp.toPx())
            drawRoundRect(fill, start, area, radius, alpha = t)
            if (outline != null) drawRoundRect(outline, start, area, radius, alpha = t, style = Stroke(.5.dp.toPx()))
        }
    }
}
