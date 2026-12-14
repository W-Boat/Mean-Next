package io.github.wboat.mean.next.ui

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.icu.text.BreakIterator
import android.os.SystemClock
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.WindowInsets
import android.view.inputmethod.*
import android.widget.EditText
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.widget.doAfterTextChanged
import io.github.wboat.mean.next.R
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable internal fun Inline(
    s: Studio, q: Question, onAdopt: () -> Unit, onLiteral: () -> Unit, onKeep: () -> Unit,
    modifier: Modifier = Modifier, onSaveTurn: (Int) -> Unit = {},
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
            if (motion) exit.animateTo(1f, tween(145, easing = FastOutSlowInEasing))
            if (s.question === q) {
                if (skip) s.skip(q) else s.dismissQuestion()
            }
        }
    }
    BoxWithConstraints(modifier.fillMaxWidth().testTag("inline").graphicsLayer {
        transformOrigin = TransformOrigin(0f, 0f)
        translationY = -10.dp.toPx() * exit.value
        scaleY = 1f - .24f * exit.value
        alpha = 1f - exit.value
    }) {
        val short = maxHeight < 154.dp
        val pinStop = q.running && maxHeight >= 100.dp
        val scroll = rememberScrollState()
        var historyHeight by remember { mutableIntStateOf(0) }
        // Keep the previous line in sight without following every arriving token or stealing a manual scroll.
        val peek = with(LocalDensity.current) {
            minOf(if (short) 28.dp else 48.dp, (maxHeight - 92.dp).coerceAtLeast(0.dp)).roundToPx()
        }
        LaunchedEffect(historyHeight, q.running || q.complete, short) {
            scroll.scrollTo((historyHeight - peek).coerceAtLeast(0))
        }
        Column(Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(scroll)) {
                if (q.thread.isNotEmpty() && !q.stale) {
                    Column(Modifier.fillMaxWidth().onSizeChanged { historyHeight = it.height }) {
                        q.thread.forEachIndexed { index, text ->
                            key(index, text) {
                                fun act(action: () -> Unit) {
                                    if (closing || s.blocked || s.question !== q || q.running ||
                                        q.thread.getOrNull(index) != text || draft.field?.ready() == false) return
                                    s.pauseChat(q)
                                    action()
                                }
                                val saveLabel = if (index == 0 && q.originalRewrite) "替换原句" else "保留这段为正文"
                                AnswerLine(text, body, motion, "继续这一段", saveLabel, "丢弃这段",
                                    modifier = Modifier.testTag("thread-answer-$index"),
                                    enabled = !q.running && !s.blocked,
                                    follow = { act { s.resumeTurn(q, index) } },
                                    save = { act { onSaveTurn(index) } }, discard = { act { s.discardTurn(q, index) } })
                            }
                        }
                    }
                }
                Box(Modifier.fillMaxWidth()) {
                    when {
                        q.stale -> InlineAction("正文已改变，关闭建议") { close(false) }
                        q.running -> Column {
                            if (!pinStop) StopLine(s, q, motion) { close(false) }
                            StreamingAnswer(q, body, motion)
                        }
                        q.complete -> Replies(s, q, body, motion, closing, onAdopt, ::close)
                        q.auto && !s.expanded -> Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            PartnerPen(motion && p.breathe)
                            Text(q.error.ifBlank { q.hint.ifBlank { "问伙伴" } }, style = body,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                                    .inkSwipes(q, motion, { s.detail(q) }, { close(true) })
                                    .clickable(role = Role.Button,
                                        onClickLabel = "核对原句与提问", onClick = { s.detail(q) })
                                    .padding(start = 10.dp, top = 6.dp, bottom = 6.dp))
                            InlineAction("略过") { close(true) }
                        }
                        else -> {
                            ComposeRequest(s, q, draft, onLiteral, onKeep, motion, short, closing) { close(false) }
                            val arriving = remember { q.typed && q.input.isEmpty() }
                            if (motion && arriving) MeltAt(q, body)
                        }
                    }
                    if (motion && q.running && !q.quick && q.input.isNotBlank()) SentInk(q.input, body)
                }
            }
            if (pinStop) StopLine(s, q, motion) { close(false) }
        }
    }
}

@Composable private fun StopLine(s: Studio, q: Question, motion: Boolean, close: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        PartnerPen(motion && s.prefs.breathe)
        InlineAction("停止回答", accented = true) { s.stop(q) }
        if (q.continuous) InlineAction("结束对话", click = close)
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
        fade.animateTo(1f, tween(180, easing = FastOutSlowInEasing))
        done = true
    }
    if (!done) Text(text, style = body, color = MaterialTheme.colorScheme.onSurface, maxLines = 3,
        modifier = Modifier.clearAndSetSemantics { }.padding(top = 6.dp).graphicsLayer {
            val t = fade.value
            transformOrigin = TransformOrigin(0f, .5f)
            scaleY = 1f - .96f * t
            scaleX = 1f - .28f * t
            translationY = -7.dp.toPx() * t
            alpha = 1f - t * t
        })
}

@Composable private fun ComposeRequest(
    s: Studio, q: Question, draft: DraftInput, onLiteral: () -> Unit, onKeep: () -> Unit,
    motion: Boolean, short: Boolean, closing: Boolean, close: () -> Unit,
) {
    val p = s.prefs
    val colors = MaterialTheme.colorScheme
    val oneTime = s.privatePaper || p.mode == 0
    val connect = !p.connected && !q.quietOnly
    fun submit() {
        if (closing || !draft.ready() || s.blocked || s.connecting || s.question !== q) return
        s.pauseChat(q)
        when {
            q.unsupported -> { q.kind = "讨论"; q.error = "" }
            !q.quietOnly && !s.prefs.connected -> s.settings(true)
            q.readyToSend -> s.send(q)
        }
    }
    fun toggle() {
        if (closing || !draft.ready() || s.blocked) return
        s.pauseChat(q)
        if (s.expanded) s.collapse(q) else s.detail(q)
    }
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            InstructionField(s, q, draft, ::submit, onLiteral, Modifier.weight(1f), short)
            InlineAction(when {
                q.unsupported -> "改为讨论"
                q.quietOnly -> "陪我"
                connect -> "连接"
                oneTime -> "仅这一次"
                else -> "发送"
            }, Modifier.testTag("send"), enabled = !closing && !s.blocked && (connect || q.unsupported || q.readyToSend),
                accented = true, click = ::submit)
            IconAction(Mark.CLOSE, if (q.continuous) "结束对话并丢弃暂留回答" else "取消临时指令", onClick = close)
        }
        if (q.error.isNotBlank() && !(q.quick && connect && q.error == requestSummary(s, q))) InlineNote(q.error, error = true)
        if (q.continuous && s.sensing && !connect && !q.quietOnly) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                val seconds = q.countdown
                if (seconds > 0) InlineAction("${seconds} 秒后发送 · 停止", Modifier.weight(1f).testTag("pause-chat"), accented = true) {
                    s.pauseChat(q)
                } else Box(Modifier.weight(1f)) {
                    InlineNote(when {
                        s.expanded -> "核对中，暂停自动发送"
                        q.input.isNotBlank() -> "已暂停，继续输入后重新计时"
                        q.parent != q.thread.lastOrNull() -> "停笔 ${p.chatDelay} 秒发送，只带所选回答"
                        else -> "停笔 ${p.chatDelay} 秒发送，只带上次回答"
                    })
                }
                InlineAction(if (s.expanded) "收起" else "核对", click = ::toggle)
            }
        } else Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(requestSummary(s, q), Modifier.weight(1f).heightIn(min = 48.dp)
                .clickable(role = Role.Button,
                    onClickLabel = if (s.expanded) "收起发送范围" else "核对发送范围", onClick = ::toggle)
                .padding(vertical = 5.dp), maxLines = 2, overflow = TextOverflow.Ellipsis,
                fontSize = 13.sp, lineHeight = 19.sp, color = colors.onSurfaceVariant)
            InlineAction(if (s.expanded) "收起" else "${q.kind} · 核对", click = ::toggle)
        }
        InlineOptions(s.expanded, motion) { RequestDetails(s, q, draft, onLiteral, onKeep) }
        if (q.answer.isNotBlank()) {
            InlineNote("回答未完成，无法采纳。")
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
    val send by rememberUpdatedState(submit)
    val literal by rememberUpdatedState(onLiteral)
    val hint = when {
        q.rewrite -> "改写要求（可留空）"
        q.continuous || q.parent.isNotBlank() -> "继续追问"
        q.kind == "陪伴" -> "静静陪我"
        else -> "想问什么？"
    }
    AndroidView(factory = { context ->
        InstructionEdit(context).apply {
            draft.field = this
            fun active() = draft.field === this && s.question === q && s.inlineVisible && !s.connecting &&
                !q.running && !q.complete && !q.stale
            setText(q.input)
            setSelection(length())
            onSubmit = { if (active()) send() }
            onRestore = {
                if (!active() || q.literal.isEmpty()) false else { literal(); true }
            }
            compositionChanged = { composing ->
                if (active()) {
                    s.preedit(q, composing)
                    if (!isFocused || !hasWindowFocus()) s.pauseChat(q)
                }
            }
            lostFocus = { if (active()) s.pauseChat(q) }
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
        field.appearance(hint, colors.onSurface.toArgb(), colors.onSurfaceVariant.toArgb(), p.size, p.serif, if (short) 1 else 3)
        field.syncFromStudio(q.input)
    })
}

// Composing spans and provisional text never enter the manuscript, saved view state or send timer.
@SuppressLint("AppCompatCustomView")
internal class InstructionEdit(context: Context) : EditText(context) {
    var onSubmit: () -> Unit = {}
    var onRestore: () -> Boolean = { false }
    var changed: (String) -> Unit = {}
    var compositionChanged: (Boolean) -> Unit = {}
    var lostFocus: () -> Unit = {}
    private var replacing = false
    private var preedit = false
    private var committedAt = -1000L
    private val composing get() = BaseInputConnection.getComposingSpanStart(editableText) >= 0
    private val page = resources.getFont(R.font.mean_page)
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

    fun appearance(label: String, ink: Int, muted: Int, sp: Float, serif: Boolean, lines: Int) {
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
        if (lastSize != sp) { setTextSize(sp); lastSize = sp }
        if (maxLines != lines) maxLines = lines
    }

    fun syncFromStudio(value: String) {
        if (!replacing && !composing && !preedit && !value.contentEquals(editableText)) replaceDraft(value)
    }

    fun replaceDraft(value: String) {
        replacing = true
        try { editableText.replace(0, length(), value); setSelection(length()) }
        finally { replacing = false }
    }

    private fun syncDraft() {
        val active = composing
        if (active != preedit) {
            preedit = active
            if (!active) committedAt = SystemClock.uptimeMillis()
            compositionChanged(active)
        }
        if (!active) changed(editableText.toString())
    }

    fun ready(): Boolean = !composing && !preedit && isAttachedToWindow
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
        outAttrs.imeOptions = outAttrs.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION.inv()
        return object : InputConnectionWrapper(native, false) {
            // Wait for the IME to finish applying both the text and the composing spans.
            private fun updateText(edit: () -> Boolean): Boolean {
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
                if (!composing && !preedit) return super.finishComposingText()
                return updateText { super.finishComposingText() }
            }
            override fun performEditorAction(editorAction: Int): Boolean =
                if (editorAction == EditorInfo.IME_ACTION_SEND || editorAction == EditorInfo.IME_ACTION_DONE) enter()
                else super.performEditorAction(editorAction)
            override fun commitText(text: CharSequence, newCursorPosition: Int): Boolean =
                if (text.toString() == "\n") enter() else updateText { super.commitText(text, newCursorPosition) }
            override fun commitText(text: CharSequence, newCursorPosition: Int, textAttribute: TextAttribute?): Boolean =
                if (text.toString() == "\n") enter() else updateText { super.commitText(text, newCursorPosition, textAttribute) }
            override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean =
                beforeLength > 0 && afterLength == 0 && restore() || updateText { super.deleteSurroundingText(beforeLength, afterLength) }
            override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int): Boolean =
                beforeLength > 0 && afterLength == 0 && restore() || updateText { super.deleteSurroundingTextInCodePoints(beforeLength, afterLength) }
        }
    }
}

@Composable private fun Replies(
    s: Studio, q: Question, body: TextStyle, motion: Boolean, closing: Boolean, onAdopt: () -> Unit, close: (Boolean) -> Unit,
) {
    val options = q.options.ifEmpty { listOf(q.answer) }
    val pick = q.pick.coerceIn(options.indices)
    val followAllowed = s.sensing
    fun act(index: Int, action: () -> Unit) {
        if (closing || s.question !== q || !s.inlineVisible || s.blocked || q.stale || !q.complete || q.running) return
        q.pick = index
        if (q.chosen.isNotBlank()) action()
    }
    val saveLabel = if (q.rewrite) "替换原句" else "采纳"
    Column(Modifier.fillMaxWidth()) {
        options.forEachIndexed { index, text ->
            key(index, text) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                    if (options.size > 1) InlineAction(if (pick == index) "✓" else (index + 1).toString(),
                        Modifier.semantics { selected = index == pick; contentDescription = "选中备选 ${index + 1}" },
                        accented = pick == index) { act(index) {} }
                    AnswerLine(text, body, motion, if (followAllowed) "继续追问" else "选中回答", saveLabel, "略过",
                        modifier = Modifier.weight(1f).testTag("complete-answer"), enabled = !closing && !s.blocked,
                        follow = { act(index) { if (followAllowed) s.follow(q) } },
                        save = { act(index, onAdopt) }, discard = { act(index) { close(true) } })
                }
            }
        }
        AnswerOptions(s, q, motion) {
            InlineAction(saveLabel, Modifier.testTag("inline-adopt"), enabled = !closing && !s.blocked, accented = true) {
                act(pick, onAdopt)
            }
            InlineAction("略过") { act(pick) { close(true) } }
            InlineAction(if (q.rewrite) "再改改" else "换一句") { act(pick) { s.again(q) } }
            if (q.continuous) InlineAction("结束对话") { act(pick) { close(false) } }
        }
        if (!followAllowed) InlineNote("仅本次发送，不会带入上次回答。")
        if (q.error.isNotBlank()) InlineNote(q.error, error = true)
    }
}

@Composable private fun AnswerLine(
    text: String, body: TextStyle, motion: Boolean, tapLabel: String, saveLabel: String, discardLabel: String,
    modifier: Modifier = Modifier, enabled: Boolean, follow: () -> Unit, save: () -> Unit, discard: () -> Unit,
) {
    val gestures = if (!enabled) Modifier else Modifier
        .clickable(role = Role.Button, onClickLabel = tapLabel, onClick = follow)
        .inkSwipes(text, motion, save, discard)
        .semantics {
            stateDescription = "暂未写入正文"
            customActions = listOf(CustomAccessibilityAction(saveLabel) { save(); true },
                CustomAccessibilityAction(discardLabel) { discard(); true })
        }
    Text(text, style = body, color = MaterialTheme.colorScheme.primary,
        modifier = modifier.fillMaxWidth().heightIn(min = 48.dp).then(gestures).padding(vertical = 6.dp))
}

@Composable private fun Modifier.inkSwipes(key: Any, motion: Boolean, right: () -> Unit, left: () -> Unit): Modifier {
    val dx = remember(key) { mutableFloatStateOf(0f) }
    val save by rememberUpdatedState(right)
    val discard by rememberUpdatedState(left)
    return pointerInput(key) {
        val swipe = 48.dp.toPx()
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            var dragging = false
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
                        dx.floatValue = delta.x
                    }
                    if (!change.pressed) {
                        if (dragging) when {
                            delta.x >= swipe -> save()
                            delta.x <= -swipe -> discard()
                        }
                        break
                    }
                }
            } finally { dx.floatValue = 0f }
        }
    }.graphicsLayer {
        if (motion) {
            translationX = dx.floatValue * .6f
            alpha = (1f - abs(dx.floatValue) / 235.dp.toPx()).coerceIn(.3f, 1f)
        }
    }
}

@Composable private fun StreamingAnswer(q: Question, body: TextStyle, motion: Boolean) {
    val text = q.answer
    if (text.isEmpty()) return
    val ink = MaterialTheme.colorScheme.primary
    if (!motion) {
        Text(text, style = body, color = ink)
        return
    }
    // Animate only the newly received graphemes. Earlier lines retain their positions and layout.
    val chars = remember { BreakIterator.getCharacterInstance() }
    val fall = remember { Animatable(0f) }
    var previous by remember { mutableIntStateOf(0) }
    var start by remember { mutableIntStateOf(0) }
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    LaunchedEffect(text) {
        chars.setText(text)
        val boundary = previous.coerceAtMost(text.length)
        start = if (chars.isBoundary(boundary)) boundary else chars.preceding(boundary).coerceAtLeast(0)
        previous = text.length
        fall.snapTo(0f)
        fall.animateTo(1f, tween(130, easing = LinearOutSlowInEasing))
    }
    Text(text, style = body, color = ink, onTextLayout = { layout = it },
        modifier = Modifier.padding(vertical = 6.dp).drawWithCache {
            val result = layout
            val tail = if (result != null && result.layoutInput.text.text == text && start < text.length)
                result.getPathForRange(start, text.length) else null
            onDrawWithContent {
                val progress = fall.value
                if (tail == null || progress >= 1f) drawContent() else {
                    clipPath(tail, ClipOp.Difference) { this@onDrawWithContent.drawContent() }
                    translate(top = -5.dp.toPx() * (1f - progress)) {
                        clipPath(tail) { this@onDrawWithContent.drawContent() }
                    }
                }
            }
        })
}
