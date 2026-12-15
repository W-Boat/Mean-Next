package io.github.wboat.mean.next.tools

import android.widget.Toast
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import io.github.wboat.mean.next.R
import io.github.wboat.mean.next.ui.Glyph
import io.github.wboat.mean.next.ui.IconCommand
import io.github.wboat.mean.next.ui.Mark
import io.github.wboat.mean.next.ui.Studio
import io.github.wboat.mean.next.ui.LocalMotion
import io.github.wboat.mean.next.ui.Settle
import io.github.wboat.mean.next.ui.arrive
import kotlin.math.abs

internal enum class Shelf(val label: Int, val mark: Mark) {
    EDIT(R.string.tool_edit, Mark.EDIT), SYMBOLS(R.string.tool_symbols, Mark.SYMBOL),
    MARKDOWN(R.string.tool_markdown, Mark.FORMAT), TEMPLATES(R.string.tool_templates, Mark.TEMPLATE),
    PINS(R.string.tool_pins, Mark.PIN),
}

internal class PanelState {
    private val grids = mutableMapOf<Shelf, LazyGridState>()
    var shelf by mutableStateOf(Shelf.EDIT)
    fun grid(tab: Shelf) = grids.getOrPut(tab) { LazyGridState() }
}

@Composable internal fun rememberPanelState() = remember { PanelState() }

internal fun Studio.enabled(key: ToolKey) = !blocked && when (key.command) {
    Command.UNDO -> canUndo
    Command.REDO -> canRedo
    Command.COLLAPSE, Command.COPY -> hasSelection
    else -> true
}

internal class ToolButtons(
    val s: Studio, val host: ToolHost, val tools: Toolbox, val keyboard: State<Boolean>, val extend: Boolean,
    val use: (ToolKey) -> Unit, val pin: (ToolKey) -> Unit,
)

@Composable internal fun ToolKey.titleText(ime: Boolean = false) = when {
    command == Command.KEYBOARD && ime -> stringResource(R.string.tool_hide_keyboard)
    title != null -> stringResource(title)
    else -> label
}

@Composable internal fun ToolKey.Face(tint: Color, ime: Boolean = false) {
    val icon = if (command == Command.KEYBOARD && ime) Mark.HIDE_KEYBOARD else mark
    when {
        symbol -> Text(if (label.isBlank()) stringResource(if (label == "\n") R.string.tool_return else R.string.tool_space_key) else label,
            color = tint, fontSize = if (label.isBlank()) 14.sp else 20.sp, maxLines = 1)
        template -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Glyph(Mark.TEMPLATE, MaterialTheme.colorScheme.primary, Modifier.size(16.dp))
            Text(label, color = tint, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 14.sp)
        }
        icon == null -> Text(titleText(ime), fontSize = (22 - left.length).sp, fontWeight = FontWeight.Bold, color = tint, maxLines = 1)
        else -> Glyph(icon, tint, Modifier.size(22.dp))
    }
}

@Composable internal fun ToolButtons.Key(item: ToolKey, compact: Boolean = false, number: Int = -1) {
    val colors = MaterialTheme.colorScheme
    val active = s.enabled(item)
    val joystick = item.command == Command.DRAG
    val fixed = item.command == Command.UNDO
    val pinned = fixed || item in tools.pins
    val ime = item.command == Command.KEYBOARD && keyboard.value
    val label = item.titleText(ime)
    val title = if (item.template) stringResource(R.string.tool_insert, label) else label
    val tag = when {
        !compact -> "tool-${item.id}"
        item.symbol -> "symbol-${if (item.label.isBlank()) stringResource(if (item.label == "\n") R.string.tool_break else R.string.tool_space_key) else item.label}"
        else -> "pin-${item.id}"
    }
    val pinState = stringResource(if (pinned) R.string.tool_pinned else R.string.tool_unpinned)
    val pinAction = stringResource(if (pinned) R.string.tool_unpin else R.string.tool_pin)
    val modifier = if (compact) Modifier.widthIn(48.dp, 112.dp).height(48.dp) else Modifier.fillMaxWidth().heightIn(min = 48.dp)
    if (fixed) {
        IconCommand(Mark.UNDO, title, modifier.testTag(tag).semantics { stateDescription = pinState }, enabled = active) { use(item) }
        return
    }
    val tint = when {
        !active -> colors.onSurface.copy(.34f)
        item.symbol && !pinned && item.label in s.suggestions -> colors.primary
        item.command == Command.DELETE -> colors.error
        joystick && extend -> colors.primary
        else -> colors.onSurface
    }
    val source = remember { MutableInteractionSource() }
    val feedback = if (compact) {
        val held = source.collectIsPressedAsState()
        val focused = source.collectIsFocusedAsState()
        Modifier.drawBehind {
            if (focused.value) drawRect(colors.secondaryContainer)
            else if (held.value) drawRect(colors.onSurface.copy(alpha = .055f))
        }
    } else Modifier
    Box(modifier.clip(RoundedCornerShape(10.dp)).then(feedback).testTag(tag)
        .semantics {
            contentDescription = title
            stateDescription = pinState
            if (!active) disabled()
        }.combinedClickable(interactionSource = source, indication = if (compact) null else LocalIndication.current,
            enabled = !s.blocked, role = Role.Button, onLongClickLabel = pinAction,
            onLongClick = { pin(item) }, onClick = { use(item) })
        .then(if (joystick && active) Modifier.cursorDrag(host, extend) else Modifier)
        .padding(horizontal = 3.dp, vertical = 3.dp), contentAlignment = Alignment.Center) {
        item.Face(tint, ime)
        if (number >= 0) Text(stringResource(R.string.tool_digit, (number + 1) % 10), Modifier.align(Alignment.TopEnd),
            fontSize = 11.sp, lineHeight = 13.sp, color = colors.primary, fontWeight = FontWeight.Bold)
    }
}

/** Travel is relative to the finger. A reversal moves more slowly and throws away forward residue. */
internal class Travel(private val unit: Float) {
    private var remainder = 0f
    private var axisX = true
    private var previous = 0f
    private var returning = false
    fun move(x: Float, y: Float, step: (Direction) -> Unit) {
        val horizontal = abs(x) >= abs(y)
        val distance = if (horizontal) x else y
        if (distance == 0f) return
        if (axisX != horizontal) {
            axisX = horizontal
            previous = 0f
            remainder = 0f
            returning = false
        }
        if (previous * distance < 0f) {
            returning = !returning
            remainder = 0f
        }
        previous = distance
        remainder += distance * if (returning) .58f else 1f
        val interval = if (horizontal) unit else unit * 1.55f
        val count = (remainder / interval).toInt()
        remainder -= count * interval
        val direction = when {
            horizontal -> if (count > 0) Direction.RIGHT else Direction.LEFT
            count > 0 -> Direction.DOWN
            else -> Direction.UP
        }
        repeat(abs(count).coerceAtMost(24)) { step(direction) }
    }
}

private fun Modifier.cursorDrag(host: ToolHost, extend: Boolean) = pointerInput(host, extend) {
    var travel = Travel(12.dp.toPx())
    detectDragGestures(onDragStart = {
        host.beginDrag()
        travel = Travel(12.dp.toPx())
    }) { change, drag ->
        change.consume()
        travel.move(drag.x, drag.y) { host.step(it, extend) }
    }
}

private val common = listOf(Command.COPY, Command.PASTE, Command.REDO, Command.FIND,
    Command.LEFT, Command.RIGHT, Command.EXTEND_LEFT, Command.EXTEND_RIGHT,
    Command.UNDO, Command.DRAG, Command.ALL, Command.PARAGRAPH, Command.COLLAPSE,
    Command.LINE_START, Command.LINE_END, Command.FIRST, Command.LAST, Command.RAISE, Command.LOWER,
    Command.INDENT, Command.OUTDENT, Command.FORMAT, Command.KEYBOARD, Command.DELETE).map { editing[it.ordinal] }

@Composable internal fun ToolPanel(
    panel: PanelState, buttons: ToolButtons, rows: Int, count: Int, toggleExtend: () -> Unit,
    edit: (ToolKey?) -> Unit, save: (Toolbox, Int) -> Boolean, collapse: (() -> Unit)?, quick: () -> Unit,
) {
    val tools = buttons.tools
    val shelf = panel.shelf
    val colors = MaterialTheme.colorScheme
    val grid = panel.grid(shelf)
    val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    val context = LocalContext.current
    val unit = when (shelf) { Shelf.SYMBOLS -> 49.dp * scale; Shelf.MARKDOWN -> 60.dp * scale; else -> 64.dp }
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            val index = shelf.ordinal.toFloat()
            val indicator = if (LocalMotion.current) animateFloatAsState(index, tween(180, easing = Settle), label = "shelf") else null
            Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()).selectableGroup().drawBehind {
                val center = ((indicator?.value ?: index) + .5f) * size.width / Shelf.entries.size
                val x = if (layoutDirection == LayoutDirection.Rtl) size.width - center else center
                val y = size.height - 1.dp.toPx()
                drawLine(colors.onSurface, Offset(x - 10.dp.toPx(), y), Offset(x + 10.dp.toPx(), y),
                    strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
            }, horizontalArrangement = Arrangement.SpaceAround) {
                for (tab in Shelf.entries) {
                    val active = tab == shelf
                    val label = stringResource(tab.label)
                    Box(Modifier.testTag("tool-tab-${tab.name}").semantics { selected = active; contentDescription = label }
                        .size(48.dp).combinedClickable(role = Role.Tab, onClick = { panel.shelf = tab },
                            onLongClick = { Toast.makeText(context, label, Toast.LENGTH_SHORT).show() }),
                        contentAlignment = Alignment.Center) {
                        Glyph(tab.mark, if (active) colors.onSurface else colors.onSurfaceVariant, Modifier.size(22.dp))
                    }
                }
            }
            if (collapse != null) IconCommand(Mark.NEXT, stringResource(R.string.tool_close), Modifier.testTag("more"), onClick = collapse)
        }
        Spacer(Modifier.height(8.dp))
        val body = Modifier.weight(1f).arrive(shelf, shelf.ordinal)
        key(shelf) {
            LazyVerticalGrid(GridCells.Adaptive(unit), body.testTag("tool-grid-${shelf.name}"),
                state = grid, contentPadding = PaddingValues(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                when (shelf) {
                    Shelf.PINS -> item("manage", span = { GridItemSpan(maxLineSpan) }, contentType = "pins") {
                        PinEditor(tools, rows, count, save)
                    }
                    Shelf.TEMPLATES -> {
                        item("create", span = { GridItemSpan(maxLineSpan) }, contentType = "create") {
                            IconCommand(Mark.ADD, stringResource(R.string.tool_create), Modifier.testTag("template-new").fillMaxWidth(), primary = true) { edit(null) }
                        }
                        itemsIndexed(tools.templates, key = { _, item -> item.id }, span = { _, _ -> GridItemSpan(maxLineSpan) },
                            contentType = { _, _ -> "template" }) { index, item ->
                            TemplateRow(item, tools, index, { buttons.use(item) }, { buttons.pin(item) }, { edit(item) },
                                { save(tools.remove(item), count) }, { save(tools.move(item, it, inTemplates = true), count) })
                        }
                    }
                    else -> {
                        val keys = when (shelf) {
                            Shelf.SYMBOLS -> punctuation
                            Shelf.MARKDOWN -> markdown
                            else -> common
                        }
                        if (shelf == Shelf.EDIT) item("quick", contentType = "quick") {
                            IconCommand(Mark.PARTNER, stringResource(R.string.tool_quick), Modifier.fillMaxWidth().testTag("ask-last"),
                                enabled = !buttons.s.blocked, primary = true, onClick = quick)
                        }
                        items(keys, key = { it.id }, contentType = { it.id.first() }, span = {
                            GridItemSpan(if (it.command == Command.DRAG) minOf(maxLineSpan, 3) else 1)
                        }) { item ->
                            if (item.command == Command.DRAG) Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.weight(1f)) { buttons.Key(item) }
                                IconCommand(Mark.SELECT, stringResource(R.string.tool_extend), Modifier.width(64.dp).testTag("tool-extend"),
                                    selected = buttons.extend, primary = buttons.extend, onClick = toggleExtend)
                            } else buttons.Key(item)
                        }
                        item("help", span = { GridItemSpan(maxLineSpan) }, contentType = "help") {
                            Hint(stringResource(if (shelf == Shelf.MARKDOWN && !buttons.s.markdown) R.string.tool_plain_hint else R.string.tool_pin_hint))
                        }
                    }
                }
            }
        }
    }
}
