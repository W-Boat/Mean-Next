package io.github.wboat.mean.next.ui

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import kotlin.math.abs

/** Reserve only the first toolbar row. Horizontal symbol browsing and the grid keep their own gestures. */
internal fun Modifier.keyboardGesture(visibility: (Boolean) -> Unit, firstRowOnly: Boolean = false) =
    pointerInput(firstRowOnly) {
        val threshold = maxOf(34.dp.toPx(), viewConfiguration.touchSlop * 2f)
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (firstRowOnly && down.position.y > 52.dp.toPx()) return@awaitEachGesture
            var handled = false
            while (true) {
                val change = awaitPointerEvent(PointerEventPass.Main).changes.singleOrNull() ?: break
                if (change.id != down.id || !change.pressed || !handled && change.isConsumed) break
                val movement = change.position - down.position
                if (!handled && abs(movement.x) > viewConfiguration.touchSlop && abs(movement.x) >= abs(movement.y)) break
                if (!handled && abs(movement.y) >= threshold && abs(movement.y) > abs(movement.x) * 1.6f) {
                    handled = true
                    visibility(movement.y < 0)
                }
                if (handled) change.consume()
            }
        }
    }
