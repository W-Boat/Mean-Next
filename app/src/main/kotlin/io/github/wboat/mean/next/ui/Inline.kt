package io.github.wboat.mean.next.ui

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.WindowInsets
import android.view.inputmethod.*
import android.widget.EditText
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.widget.doAfterTextChanged
import io.github.wboat.mean.next.R
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable internal fun Inline(
    s: Studio, q: Question, onAdopt: () -> Unit, onLiteral: () -> Unit, onKeep: () -> Unit,
    modifier: Modifier = Modifier, onSaveTurn: (Int) -> Unit = {}, onPortion: (String) -> Unit = {},
) = key(q) {
    val p = s.prefs
    val motion = p.motion && LocalMotion.current && ValueAnimator.areAnimatorsEnabled()
    val body = passageStyle(s)
    val draft = remember { DraftInput() }
    val scope = rememberCoroutineScope()
    val exit = remember { Animatable(0f) }
    var closing by remember { mutableStateOf(false) }
    fun close(skip: Boolean) {
        if (closing || s.question !== q || s.blocked) return
        closing = true
        s.pauseChat(q)
        scope.launch {
            if (motion) exit.animateTo(1f, tween(115, easing = FastOutLinearInEasing))
            if (s.question === q) {
                if (skip) s.skip(q) else s.dismissQuestion()
            }
        }
    }
    BoxWithConstraints(modifier.fillMaxWidth().testTag("inline").graphicsLayer {
        transformOrigin = TransformOrigin(0f, 0f)
        translationY = -6.dp.toPx() * exit.value
        alpha = 1f - exit.value
    }.padding(horizontal = if (q.docked) 0.dp else 2.dp)) {
        val short = maxHeight < 154.dp
        val density = LocalDensity.current
        val split = maxWidth < 340.dp || density.fontScale >= 1.25f || p.size * density.fontScale >= 23f
        val pinStop = q.running && maxHeight >= 100.dp && !(q.continuous && maxWidth < 188.dp * density.fontScale)
        val scroll = rememberScrollState()
        var historyHeight by remember { mutableIntStateOf(0) }
        // Keep the previous line in sight without following every arriving token or stealing a manual scroll.
        val peek = with(LocalDensity.current) {
            val lastCard = q.history.lastOrNull()?.folded == true
            minOf(if (short) 28.dp else if (lastCard) 110.dp else 48.dp, (maxHeight - 92.dp).coerceAtLeast(0.dp)).roundToPx()
        }
        LaunchedEffect(historyHeight, q.running || q.complete, short) {
            scroll.scrollTo((historyHeight - peek).coerceAtLeast(0))
        }
        Column(Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(scroll)) {
                if (q.history.isNotEmpty() && !q.stale) {
                    Column(Modifier.fillMaxWidth().onSizeChanged { historyHeight = it.height }) {
                        q.history.forEachIndexed { index, turn ->
                            val text = turn.readable
                            key(index, turn) {
                                fun act(action: () -> Unit) {
                                    if (closing || s.blocked || s.question !== q || q.running ||
                                        q.thread.getOrNull(index) != text || draft.field?.ready() == false) return
                                    s.pauseChat(q)
                                    action()
                                }
                                val saveLabel = stringResource(if (index == 0 && q.originalRewrite) R.string.inline_replace else R.string.inline_write)
                                val prompt = turn.prompt
                                if (prompt.isNotBlank()) Text(prompt, Modifier.testTag("thread-prompt-$index").padding(vertical = 5.dp),
                                    style = body, color = MaterialTheme.colorScheme.onSurface)
                                if (turn.folded) TurnTile(turn, index, !closing && !q.running && !s.blocked && !q.preediting) {
                                    act { q.viewing = index }
                                } else AnswerLine(text, body, motion, stringResource(R.string.inline_resume), saveLabel, stringResource(R.string.inline_discard),
                                    tag = "thread-answer-$index",
                                    enabled = !closing && !q.running && !s.blocked,
                                    follow = { act { s.resumeTurn(q, index) } },
                                    save = { act { onSaveTurn(index) } }, discard = { act { s.discardTurn(q, index) } })
                            }
                        }
                    }
                }
                Box(Modifier.fillMaxWidth()) {
                    when {
                        q.stale -> Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.inline_stale), Modifier.weight(1f), fontSize = 14.sp)
                            IconCommand(Mark.CLOSE, stringResource(R.string.inline_stale), enabled = !closing && !s.blocked) { close(false) }
                        }
                        q.running -> Column {
                            if (!pinStop) StopLine(s, q, motion) { close(false) }
                            if (q.continuous && q.input.isNotBlank()) TurnPrompt(q.input, body)
                            StreamingAnswer(q, body, motion && p.breathe)
                        }
                        q.complete -> Replies(s, q, body, motion, closing, onAdopt, onPortion, ::close)
                        q.auto && !s.expanded -> Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            PartnerPen(motion && p.breathe)
                            val ask = stringResource(R.string.inline_ask)
                            val skip = stringResource(R.string.inline_skip)
                            val review = stringResource(R.string.inline_review)
                            SwipeInk(Modifier.weight(1f), q, motion, !closing && !s.blocked,
                                stringResource(R.string.inline_release_review), skip, { s.detail(q) }, { close(true) }) { swipe ->
                                Text(q.error.ifBlank { q.hint.ifBlank { ask } }, style = body, color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                        .clickable(enabled = !closing && !s.blocked, role = Role.Button,
                                            onClickLabel = review, onClick = { s.detail(q) }).then(swipe)
                                        .padding(start = 10.dp, top = 6.dp, bottom = 6.dp))
                            }
                            InlineAction(skip, enabled = !closing && !s.blocked, mark = Mark.CLOSE) { close(true) }
                        }
                        else -> {
                            ComposeRequest(s, q, draft, onLiteral, onKeep, motion, short, split, closing) { close(false) }
                            val arriving = remember { q.typed && q.input.isEmpty() }
                            if (motion && arriving) MeltAt(q, body)
                        }
                    }
                    if (motion && q.running && !q.continuous && !q.quick && q.answer.isEmpty() && q.input.isNotBlank() && pinStop)
                        SentInk(q.input, body)
                }
            }
            if (pinStop) StopLine(s, q, motion) { close(false) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun StopLine(s: Studio, q: Question, motion: Boolean, close: () -> Unit) {
    FlowRow(Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            val stop = stringResource(R.string.inline_stop)
            Row(Modifier.testTag("inline-stop").heightIn(min = 48.dp).clickable(role = Role.Button,
                onClickLabel = stop) { if (s.question === q && q.running) s.stop(q) }.padding(end = 12.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                if (q.answer.isEmpty()) PartnerPen(motion && s.prefs.breathe)
                else Glyph(Mark.STOP, MaterialTheme.colorScheme.primary, Modifier.size(16.dp))
                Text(stop, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp, lineHeight = 19.sp)
            }
        }
        if (q.continuous) InlineAction(stringResource(R.string.inline_end), mark = Mark.CLOSE, click = close)
    }
}

@Composable private fun MeltAt(q: Question, body: TextStyle) {
    val fraction = remember(q) { Animatable(0f) }
    LaunchedEffect(q) { fraction.animateTo(1f, tween(184, easing = FastOutSlowInEasing)) }
    Text("@", style = body, color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.clearAndSetSemantics { }.graphicsLayer {
            val t = fraction.value
            val travel = ((t - .34f) / .66f).coerceIn(0f, 1f)
            transformOrigin = TransformOrigin(0f, .5f)
            scaleX = (1f - t * 2.7f).coerceAtLeast(.09f)
            translationX = q.originX * (1f - travel)
            translationY = q.originY * (1f - travel) + travel * (48.dp.toPx() - size.height) / 2f
            alpha = (1f - travel * travel).coerceIn(0f, 1f)
        })
}

// Only a non-interactive copy lingers. The native field relinquishes the IME immediately on send.
@Composable private fun SentInk(text: String, body: TextStyle) {
    val fade = remember { Animatable(0f) }
    var done by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        fade.animateTo(1f, tween(145, easing = Settle))
        done = true
    }
    if (!done) Text(text, style = body, color = MaterialTheme.colorScheme.onSurface, maxLines = 3,
        modifier = Modifier.clearAndSetSemantics { }.padding(top = 6.dp).graphicsLayer {
            val t = fade.value
            translationY = -8.dp.toPx() * t
            alpha = 1f - t
        })
}

@Composable private fun ComposeRequest(
    s: Studio, q: Question, draft: DraftInput, onLiteral: () -> Unit, onKeep: () -> Unit,
    motion: Boolean, short: Boolean, split: Boolean, closing: Boolean, close: () -> Unit,
) {
    val p = s.prefs
    val colors = MaterialTheme.colorScheme
    val oneTime = s.privatePaper || p.mode == 0
    val connect = !p.connected && !q.quietOnly
    fun submit() {
        if (closing || !draft.ready() || s.blocked || s.connecting || s.question !== q || s.route != Route.PAPER) return
        s.pauseChat(q)
        when {
            q.unsupported -> { q.kind = "讨论"; q.error = "" }
            !q.quietOnly && !s.prefs.connected -> s.settings(true)
            q.readyToSend -> s.send(q)
        }
    }
    fun toggle() {
        if (closing || !draft.ready() || s.blocked || s.question !== q) return
        s.pauseChat(q)
        if (s.expanded) s.collapse(q) else s.detail(q)
    }
    Column(Modifier.fillMaxWidth()) {
        val available = !closing && !s.blocked && !s.connecting
        val summary = requestSummary(s, q)
        // Reposition the same AndroidView on resize so preedit, selection and the input connection survive.
        Layout(content = {
            InstructionField(s, q, draft, ::submit, onLiteral, Modifier.fillMaxWidth(), short)
            Row(verticalAlignment = Alignment.CenterVertically) {
                InlineAction(stringResource(when {
                    q.unsupported -> R.string.inline_discuss
                    q.quietOnly -> R.string.inline_accompany
                    connect -> R.string.inline_connect
                    oneTime -> R.string.inline_once
                    else -> R.string.glyph_send
                }), Modifier.testTag("send"), enabled = available && (connect || q.unsupported || q.readyToSend),
                    accented = true, mark = when {
                        q.unsupported -> Mark.ASK
                        q.quietOnly -> Mark.MOON
                        connect -> Mark.LINK
                        else -> Mark.SEND
                    }, click = ::submit)
                if (!q.docked) IconAction(Mark.CLOSE, stringResource(if (q.continuous) R.string.inline_end_discard else R.string.inline_cancel),
                    enabled = available, onClick = close)
            }
        }, modifier = Modifier.fillMaxWidth()) { children, limits ->
            val loose = limits.copy(minWidth = 0, minHeight = 0)
            val actions = children[1].measure(loose)
            val stacked = split || limits.maxWidth - actions.width < 192.dp.roundToPx()
            val field = children[0].measure(loose.copy(maxWidth = if (stacked) limits.maxWidth else limits.maxWidth - actions.width))
            val height = if (stacked) field.height + actions.height else maxOf(field.height, actions.height)
            layout(limits.maxWidth, height) {
                field.placeRelative(0, if (stacked) 0 else (height - field.height) / 2)
                actions.placeRelative(limits.maxWidth - actions.width, if (stacked) field.height else (height - actions.height) / 2)
            }
        }
        if (q.error.isNotBlank() && !(q.quick && connect && q.error == summary)) InlineNote(q.error, error = true)
        else if (q.docked && !q.continuous && !s.expanded && !short && q.style == "自动") InlineNote("AI 会根据问题选择文字、清单或互动页面。")
        else if (q.docked && !s.expanded && !short && q.style == "HTML") InlineNote("卡内运行互动页面。写入和追问只用静态文字。")
        else if (q.docked && !s.expanded && !short && q.style == "A2UI") InlineNote("可生成分栏、清单、选项、滑杆或问答。操作留在本机。")
        val scopeLabel = stringResource(if (s.expanded) R.string.inline_scope_hide else R.string.inline_scope)
        if (q.continuous && s.sensing && !connect && !q.quietOnly) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                val seconds = q.countdown
                if (seconds > 0) {
                    Text("$seconds 秒后发送", Modifier.weight(1f), color = colors.onSurfaceVariant, fontSize = 13.sp)
                    InlineAction(stringResource(R.string.inline_countdown, seconds), Modifier.testTag("pause-chat"),
                        accented = true, mark = Mark.PAUSE) { s.pauseChat(q) }
                } else Box(Modifier.weight(1f)) {
                    InlineNote(when {
                        s.expanded -> stringResource(R.string.inline_review_pause)
                        q.input.isNotBlank() -> stringResource(R.string.inline_paused)
                        q.parent != q.thread.lastOrNull() -> stringResource(R.string.inline_send_selected, p.chatDelay)
                        else -> stringResource(R.string.inline_send_last, p.chatDelay)
                    })
                }
                InlineAction(scopeLabel, Modifier.testTag("inline-scope"), enabled = available, accented = s.expanded, mark = Mark.SCOPE, click = ::toggle)
            }
        } else Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f).heightIn(min = 48.dp)
                .clickable(enabled = available, role = Role.Button, onClickLabel = scopeLabel, onClick = ::toggle),
                contentAlignment = Alignment.CenterStart) {
                Text(if (connect) summary else scopeSummary(q, summary), Modifier.padding(vertical = 5.dp),
                    maxLines = if (LocalDensity.current.fontScale > 1.3f) 4 else 2, overflow = TextOverflow.Ellipsis,
                    fontSize = 13.sp, lineHeight = 19.sp, color = colors.onSurfaceVariant)
            }
            InlineAction(scopeLabel, Modifier.testTag("inline-scope"), enabled = available, accented = s.expanded, mark = Mark.SCOPE, click = ::toggle)
        }
        InlineOptions(s.expanded, motion) { RequestDetails(s, q, draft, onLiteral, onKeep) }
        if (q.answer.isNotBlank()) {
            InlineNote(stringResource(R.string.inline_incomplete))
            Text(q.answer, style = passageStyle(s), color = colors.primary)
        }
    }
}

internal class DraftInput {
    var field: InstructionEdit? = null
    fun ready(): Boolean = field?.ready() == true
    fun newLine() { field?.newLine() }
}

@Composable private fun InstructionField(
    s: Studio, q: Question, draft: DraftInput, submit: () -> Unit, onLiteral: () -> Unit,
    modifier: Modifier, short: Boolean,
) {
    val colors = MaterialTheme.colorScheme
    val p = s.prefs
    val sizePx = with(LocalDensity.current) { p.size.sp.toPx() }
    val send by rememberUpdatedState(submit)
    val literal by rememberUpdatedState(onLiteral)
    val hint = stringResource(when {
        q.rewrite -> R.string.inline_rewrite_hint
        q.continuous || q.parent.isNotBlank() -> R.string.inline_follow
        q.kind == "陪伴" -> R.string.inline_quiet_hint
        else -> R.string.inline_ask_hint
    })
    AndroidView(factory = { context ->
        InstructionEdit(context, s.pageFont).apply {
            draft.field = this
            fun active() = draft.field === this && s.question === q && s.inlineVisible && !s.connecting &&
                !q.running && !q.complete && !q.stale
            setText(q.input)
            setSelection(length())
            onSubmit = { if (active()) send() }
            onRestore = {
                if (!active() || q.literal.isEmpty()) false else { literal(); true }
            }
            var wasPaused = false
            compositionChanged = { composing ->
                if (active()) {
                    if (composing) wasPaused = q.countdown == 0
                    s.preedit(q, composing)
                    // Selection-only and empty IME batches must not resume a manually paused follow-up.
                    // A real committed change schedules its own countdown in changeInput below.
                    if (!isFocused || !hasWindowFocus() || !composing && wasPaused) s.pauseChat(q)
                }
            }
            lostFocus = {
                wasPaused = true
                if (active()) s.pauseChat(q)
            }
            changed = { value ->
                if (active() && q.input != value) {
                    s.changeInput(q, value)
                    if (q.input != value) replaceDraft(q.input)
                    if (!isFocused || !hasWindowFocus()) s.pauseChat(q)
                }
            }
            if (q.error.isBlank()) post {
                if (active() && isAttachedToWindow && requestFocus()) windowInsetsController?.show(WindowInsets.Type.ime())
            }
        }
    }, modifier = modifier.heightIn(min = 48.dp).testTag("instruction"), onReset = null, onRelease = { field ->
        if (draft.field === field) {
            draft.field = null
            if (s.question === q && !q.running && !q.complete) {
                s.preedit(q, false)
                s.pauseChat(q)
            }
        }
        field.onSubmit = {}; field.onRestore = { false }; field.changed = {}
        field.compositionChanged = {}; field.lostFocus = {}
    }, update = { field ->
        field.appearance(hint, colors.onSurface.toArgb(), colors.onSurfaceVariant.toArgb(), sizePx, p.serif, if (short) 1 else 3)
        field.syncFromStudio(q.input)
    })
}

// Composing spans and provisional text never enter the manuscript, saved view state or send timer.
@SuppressLint("AppCompatCustomView")
internal class InstructionEdit(context: Context, preparedFont: Typeface? = null) : EditText(context) {
    var onSubmit: () -> Unit = {}
    var onRestore: () -> Boolean = { false }
    var changed: (String) -> Unit = {}
    var compositionChanged: (Boolean) -> Unit = {}
    var lostFocus: () -> Unit = {}
    private var replacing = false
    private var preedit = false
    private var connectionId = 0L
    private var batchDepth = 0
    private var sawComposition = false
    private var committedAt = -1000L
    private val composing get() = BaseInputConnection.getComposingSpanStart(editableText) >= 0
    private val page by lazy(LazyThreadSafetyMode.NONE) { preparedFont ?: resources.getFont(R.font.mean_page) }
    private var lastSize = -1f

    init {
        background = null
        setPadding(0, 0, 0, 0)
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
        isSaveEnabled = false
        importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        importantForContentCapture = IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        imeOptions = EditorInfo.IME_ACTION_SEND or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        doAfterTextChanged { if (!replacing) syncDraft() }
        setOnFocusChangeListener { _, focused -> if (!focused) lostFocus() }
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (!hasWindowFocus) lostFocus()
    }

    fun appearance(label: String, ink: Int, muted: Int, sizePx: Float, serif: Boolean, lines: Int) {
        if (hint != label) hint = label
        if (currentHintTextColor != muted) setHintTextColor(muted)
        if (currentTextColor != ink || lastSize < 0) {
            setTextColor(ink)
            textCursorDrawable = GradientDrawable().apply {
                setColor(ink)
                setSize((resources.displayMetrics.density * 2f).roundToInt(), 1)
            }
        }
        val face = if (serif) page else Typeface.DEFAULT
        if (typeface != face) typeface = face
        if (lastSize != sizePx) { setTextSize(TypedValue.COMPLEX_UNIT_PX, sizePx); lastSize = sizePx }
        if (maxLines != lines) maxLines = lines
    }

    fun syncFromStudio(value: String) {
        if (!replacing && batchDepth == 0 && !composing && !preedit && !value.contentEquals(editableText)) replaceDraft(value)
    }

    fun replaceDraft(value: String) {
        replacing = true
        try { editableText.replace(0, length(), value); setSelection(length()) }
        finally { replacing = false }
    }

    private fun syncDraft() {
        val pending = composing
        if (pending) sawComposition = true
        val active = pending || batchDepth > 0
        if (active != preedit) {
            preedit = active
            if (!active && sawComposition) {
                committedAt = SystemClock.uptimeMillis()
                sawComposition = false
            }
            compositionChanged(active)
        }
        if (!active) changed(editableText.toString())
    }

    fun ready(): Boolean = !replacing && batchDepth == 0 && !composing && !preedit && isAttachedToWindow
    private fun safeKey() = ready() && SystemClock.uptimeMillis() - committedAt >= 150L
    private fun enter(): Boolean { if (safeKey()) onSubmit(); return true }
    private fun restore() = length() == 0 && safeKey() && onRestore()

    fun newLine() {
        if (!ready()) return
        val start = minOf(selectionStart, selectionEnd).coerceAtLeast(0)
        val end = maxOf(selectionStart, selectionEnd).coerceAtLeast(0)
        editableText.replace(start, end, "\n")
        setSelection((start + 1).coerceAtMost(length()))
        requestFocus()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) {
            if (event.repeatCount == 0 && safeKey()) {
                if (event.isShiftPressed) newLine() else enter()
            }
            return true
        }
        if ((keyCode == KeyEvent.KEYCODE_DEL || keyCode == KeyEvent.KEYCODE_Z && event.isCtrlPressed && !event.isShiftPressed) &&
            event.repeatCount == 0 && restore()) return true
        return super.onKeyDown(keyCode, event)
    }

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
        val native = super.onCreateInputConnection(outAttrs) ?: return null
        val generation = ++connectionId
        if (batchDepth > 0) {
            batchDepth = 0
            syncDraft()
            lostFocus()
        }
        outAttrs.imeOptions = outAttrs.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION.inv()
        return object : InputConnectionWrapper(native, false) {
            override fun beginBatchEdit(): Boolean {
                if (generation != connectionId || !super.beginBatchEdit()) return false
                batchDepth++
                if (batchDepth == 1) syncDraft()
                return true
            }
            override fun endBatchEdit(): Boolean {
                if (generation != connectionId || batchDepth == 0) return false
                return try { super.endBatchEdit() } finally {
                    batchDepth--
                    if (batchDepth == 0) syncDraft()
                }
            }
            override fun closeConnection() {
                super.closeConnection()
                if (generation == connectionId) {
                    connectionId++
                    batchDepth = 0
                    syncDraft()
                    lostFocus()
                }
            }
            // Wait for the IME to finish applying both the text and the composing spans.
            private fun updateText(edit: () -> Boolean): Boolean {
                if (generation != connectionId) return false
                replacing = true
                return try { edit() } finally { replacing = false; syncDraft() }
            }
            override fun setComposingText(text: CharSequence, newCursorPosition: Int): Boolean =
                updateText { super.setComposingText(text, newCursorPosition) }
            override fun setComposingText(text: CharSequence, newCursorPosition: Int, textAttribute: TextAttribute?): Boolean =
                updateText { super.setComposingText(text, newCursorPosition, textAttribute) }
            override fun setComposingRegion(start: Int, end: Int): Boolean =
                updateText { super.setComposingRegion(start, end) }
            override fun setComposingRegion(start: Int, end: Int, textAttribute: TextAttribute?): Boolean =
                updateText { super.setComposingRegion(start, end, textAttribute) }
            override fun finishComposingText(): Boolean {
                if (generation != connectionId) return false
                if (!composing && !preedit) return super.finishComposingText()
                return updateText { super.finishComposingText() }
            }
            override fun performEditorAction(editorAction: Int): Boolean {
                if (generation != connectionId) return false
                return if (editorAction == EditorInfo.IME_ACTION_SEND || editorAction == EditorInfo.IME_ACTION_DONE) enter()
                    else super.performEditorAction(editorAction)
            }
            override fun commitText(text: CharSequence, newCursorPosition: Int): Boolean =
                if (text.toString() == "\n") generation == connectionId && enter() else updateText { super.commitText(text, newCursorPosition) }
            override fun commitText(text: CharSequence, newCursorPosition: Int, textAttribute: TextAttribute?): Boolean =
                if (text.toString() == "\n") generation == connectionId && enter() else updateText { super.commitText(text, newCursorPosition, textAttribute) }
            override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean =
                generation == connectionId && beforeLength > 0 && afterLength == 0 && restore() || updateText { super.deleteSurroundingText(beforeLength, afterLength) }
            override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int): Boolean =
                generation == connectionId && beforeLength > 0 && afterLength == 0 && restore() || updateText { super.deleteSurroundingTextInCodePoints(beforeLength, afterLength) }
        }
    }
}

@Composable private fun TurnPrompt(text: String, body: TextStyle) {
    Text(text, Modifier.testTag("turn-prompt").padding(vertical = 5.dp),
        style = body, color = MaterialTheme.colorScheme.onSurface)
}

@Composable private fun Replies(
    s: Studio, q: Question, body: TextStyle, motion: Boolean, closing: Boolean, onAdopt: () -> Unit, onPortion: (String) -> Unit, close: (Boolean) -> Unit,
) {
    val options = q.options.ifEmpty { listOf(q.answer) }
    val pick = q.pick.coerceIn(options.indices)
    val followAllowed = s.sensing
    fun act(index: Int, action: () -> Unit) {
        if (closing || s.question !== q || !s.inlineVisible || s.blocked || q.stale || !q.complete || q.running) return
        q.pick = index
        if (q.chosen.isNotBlank()) action()
    }
    val saveLabel = stringResource(if (q.rewrite) R.string.inline_replace else R.string.inline_write)
    val discardLabel = stringResource(R.string.inline_discard)
    val tapLabel = stringResource(if (followAllowed) R.string.inline_follow else R.string.inline_pick)
    val enabled = !closing && !s.blocked
    Column(Modifier.fillMaxWidth()) {
        if (q.continuous && q.input.isNotBlank()) TurnPrompt(q.input, body)
        options.forEachIndexed { index, text ->
            key(index, text) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                    if (options.size > 1) Candidate(index, options.size, pick == index, enabled) { act(index) {} }
                    AnswerLine(text, body, motion, tapLabel, saveLabel, discardLabel,
                        modifier = Modifier.weight(1f), tag = "complete-answer", enabled = enabled,
                        follow = { act(index) { if (followAllowed) s.follow(q) } },
                        save = { act(index, onAdopt) }, discard = { act(index) { close(true) } })
                }
            }
        }
        AnswerOptions(s, q, motion, enabled, overflow = { active ->
            PartialInk(q, active) { portion -> act(pick) { onPortion(portion) } }
            InlineAction(stringResource(R.string.inline_retry), Modifier.testTag("inline-retry"), active, mark = Mark.RETRY) { act(pick) { s.again(q) } }
            if (!q.docked && q.options.isEmpty()) IconCommand(Mark.CARD, "在底卡中查看", Modifier.testTag("inline-card"), active) { s.openCard() }
            if (q.continuous) InlineAction(stringResource(R.string.inline_end), enabled = active, mark = Mark.CLOSE) { act(pick) { close(false) } }
        }, trailing = {
            InlineAction(discardLabel, Modifier.testTag("inline-discard"), enabled, mark = Mark.CLOSE) { act(pick) { close(true) } }
        }) {
            val color = MaterialTheme.colorScheme.primary.copy(alpha = if (enabled) 1f else .38f)
            Row(Modifier.testTag("inline-adopt").heightIn(min = 48.dp)
                .clickable(enabled = enabled, role = Role.Button, onClickLabel = saveLabel) { act(pick, onAdopt) }
                .padding(end = 12.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Glyph(Mark.CHECK, color, Modifier.size(17.dp))
                Text(saveLabel, color = color, fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium)
            }
        }
        if (!followAllowed) InlineNote(stringResource(R.string.inline_manual))
        if (q.error.isNotBlank()) InlineNote(q.error, error = true)
    }
}

@Composable private fun Candidate(index: Int, count: Int, chosen: Boolean, enabled: Boolean, pick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val description = stringResource(R.string.inline_choice, index + 1, count)
    Row(Modifier.testTag("inline-choice-${index + 1}").sizeIn(minWidth = 48.dp, minHeight = 48.dp)
        .semantics { selected = chosen; contentDescription = description }
        .clickable(enabled = enabled, role = Role.RadioButton, onClick = pick).padding(end = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(stringResource(R.string.inline_number, index + 1), Modifier.clearAndSetSemantics {},
            fontWeight = FontWeight.Medium, fontSize = 15.sp, lineHeight = 22.sp,
            color = if (chosen) colors.primary else colors.onSurfaceVariant)
        if (chosen) Glyph(Mark.CHECK, colors.primary, Modifier.size(18.dp)) else Spacer(Modifier.size(18.dp))
    }
}

@Composable private fun AnswerLine(
    text: String, body: TextStyle, motion: Boolean, tapLabel: String, saveLabel: String, discardLabel: String,
    modifier: Modifier = Modifier, tag: String, enabled: Boolean, follow: () -> Unit, save: () -> Unit, discard: () -> Unit,
) {
    val state = stringResource(R.string.inline_unwritten)
    SwipeInk(modifier, text, motion, enabled, saveLabel, discardLabel, save, discard) { swipe ->
        Text(text, style = body, color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(tag)
                .clickable(enabled = enabled, role = Role.Button, onClickLabel = tapLabel, onClick = follow)
                .then(swipe).semantics {
                    stateDescription = state
                    if (enabled) customActions = listOf(CustomAccessibilityAction(saveLabel) { save(); true },
                        CustomAccessibilityAction(discardLabel) { discard(); true })
                }.padding(vertical = 6.dp))
    }
}

// Keep the tagged node and its actions on the text. Only the artwork moves. The cue follows the touched line
// so it also stays visible halfway through a long, scrolled answer.
@Composable private fun SwipeInk(
    modifier: Modifier, key: Any, motion: Boolean, enabled: Boolean, rightLabel: String, leftLabel: String,
    right: () -> Unit, left: () -> Unit, content: @Composable (Modifier) -> Unit,
) {
    val dx = remember(key, enabled, motion) { mutableFloatStateOf(0f) }
    val scope = rememberCoroutineScope()
    val anchor = remember(key) { mutableIntStateOf(0) }
    var cue by remember(dx) { mutableIntStateOf(0) }
    val view = LocalView.current
    val save by rememberUpdatedState(right)
    val discard by rememberUpdatedState(left)
    val gestures = if (!enabled) Modifier else Modifier.pointerInput(dx, view) {
        var returning: Job? = null
        val swipe = 48.dp.toPx()
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            returning?.cancel()
            val origin = dx.floatValue
            var dragging = false
            var signalled = false
            anchor.intValue = down.position.y.roundToInt()
            try {
                while (true) {
                    val change = awaitPointerEvent().changes.singleOrNull() ?: break
                    if (change.id != down.id || change.isConsumed) break
                    val delta = change.position - down.position
                    if (!dragging && delta.getDistance() >= viewConfiguration.touchSlop) {
                        if (abs(delta.y) >= abs(delta.x)) break
                        dragging = true
                    }
                    if (dragging) {
                        change.consume()
                        if (abs(delta.y) > abs(delta.x) * 1.4f && abs(delta.y) > viewConfiguration.touchSlop) break
                        // Keep the commit threshold tied to this finger, independent of the artwork's return.
                        val raw = delta.x + origin
                        val excess = (abs(raw) - swipe).coerceAtLeast(0f)
                        dx.floatValue = raw.coerceIn(-swipe, swipe) + kotlin.math.sign(raw) * swipe * excess / (swipe + excess)
                        val armed = abs(delta.x) >= swipe
                        cue = when {
                            abs(delta.x) < viewConfiguration.touchSlop -> 0
                            delta.x > 0 -> if (armed) 2 else 1
                            else -> if (armed) -2 else -1
                        }
                        if (armed && !signalled) {
                            signalled = true
                            view.performHapticFeedback(HapticFeedbackConstants.GESTURE_THRESHOLD_ACTIVATE)
                        }
                    }
                    if (!change.pressed) {
                        if (dragging) when {
                            delta.x >= swipe -> save()
                            delta.x <= -swipe -> discard()
                        }
                        break
                    }
                }
            } finally {
                cue = 0
                val from = dx.floatValue
                if (!motion || from == 0f) dx.floatValue = 0f else returning = scope.launch {
                    animate(from, 0f, animationSpec = tween(155, easing = Settle)) { value, _ -> dx.floatValue = value }
                }
            }
        }
    }.graphicsLayer {
        if (motion) {
            translationX = dx.floatValue * .72f
            alpha = (1f - abs(dx.floatValue) / 265.dp.toPx()).coerceIn(.62f, 1f)
        }
    }
    Box(modifier) {
        content(gestures)
        if (cue != 0 && enabled) {
            val colors = MaterialTheme.colorScheme
            val label = stringResource(when {
                abs(cue) == 2 -> R.string.inline_release
                cue > 0 -> R.string.inline_swipe_right
                else -> R.string.inline_swipe_left
            }, if (cue > 0) rightLabel else leftLabel)
            Layout(modifier = Modifier.matchParentSize(), content = {
                Text(label, Modifier
                    .testTag("inline-swipe").semantics { liveRegion = LiveRegionMode.Polite }
                    .background(if (abs(cue) == 2) colors.secondaryContainer else colors.surfaceVariant, RoundedCornerShape(12.dp))
                    .padding(horizontal = 12.dp, vertical = 6.dp), fontSize = 14.sp, lineHeight = 20.sp,
                    fontWeight = FontWeight.Medium, color = if (abs(cue) == 2) colors.onSecondaryContainer else colors.onSurface)
            }) { children, bounds ->
                val tip = children.single().measure(bounds.copy(minWidth = 0, minHeight = 0))
                layout(bounds.maxWidth, bounds.maxHeight) {
                    val top = (anchor.intValue - tip.height / 2).coerceIn(0, bounds.maxHeight - tip.height)
                    tip.placeRelative((bounds.maxWidth - tip.width) / 2, top)
                }
            }
        }
    }
}

@Composable private fun StreamingAnswer(q: Question, body: TextStyle, motion: Boolean) {
    val text = q.answer
    if (text.isEmpty()) {
        // Reserve one line even before the first token so a short request keeps its height.
        Spacer(Modifier.height(48.dp))
        return
    }
    val ink = MaterialTheme.colorScheme.primary
    // Draw a caret in the same line box as the finished answer. No extra glyph in the
    // measured string, no replay of earlier lines and no animation restart per token.
    val pulse = if (motion) rememberInfiniteTransition(label = "行间落笔").animateFloat(.46f, 1f,
        infiniteRepeatable(tween(720, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "笔尖") else null
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    Text(text, style = body, color = ink, onTextLayout = { layout = it },
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("stream-answer").padding(vertical = 6.dp).drawWithCache {
            val result = layout
            val tail = result?.takeIf { it.layoutInput.text.text == text }?.getCursorRect(text.length)
            val width = 1.5.dp.toPx()
            val half = body.fontSize.toPx() * .45f
            onDrawWithContent {
                drawContent()
                if (tail != null && size.width >= width) {
                    val x = tail.center.x.coerceIn(width / 2, size.width - width / 2)
                    val y = tail.center.y
                    drawLine(ink, Offset(x, y - half), Offset(x, y + half), width, alpha = pulse?.value ?: 1f)
                }
            }
        })
}
