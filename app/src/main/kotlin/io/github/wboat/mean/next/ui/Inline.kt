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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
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
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable internal fun Inline(
    s: Studio, q: Question, onAdopt: () -> Unit, onLiteral: () -> Unit, onKeep: () -> Unit,
    modifier: Modifier = Modifier,
) = key(q) {
    val colors = MaterialTheme.colorScheme
    val p = s.prefs
    val motion = p.motion && ValueAnimator.areAnimatorsEnabled()
    val body = passageStyle(s)
    BoxWithConstraints(modifier.fillMaxWidth().testTag("inline")) {
        when {
            q.stale -> TextButton(onClick = s::dismissQuestion) { Text("正文已改变，关闭建议") }
            q.running -> Row(Modifier.heightIn(min = 48.dp).clickable(role = Role.Button,
                onClickLabel = "停止回答", onClick = { s.stop(q) }).padding(end = 12.dp)
                .semantics { liveRegion = LiveRegionMode.Polite }, verticalAlignment = Alignment.CenterVertically) {
                PartnerPen(motion && p.breathe)
                Text("停止回答", Modifier.padding(start = 12.dp), color = colors.primary, fontSize = 14.sp)
            }
            q.complete -> Replies(s, q, body, motion, onAdopt)
            q.auto -> Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                PartnerPen(motion && p.breathe)
                val hint = if (q.error.isEmpty()) q.hint.ifBlank { "问伙伴" } else "没能回答，查看原因"
                Text(hint, style = body, color = colors.primary,
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp).combinedClickable(
                        role = Role.Button, onClickLabel = "查看引用并确认提问", onLongClickLabel = "查看提问",
                        onLongClick = { s.detail(q) }, onClick = { s.detail(q) })
                        .inkSwipes(q, motion) { if (it == "skip") s.skip(q) else s.detail(q) }
                        .padding(start = 10.dp, top = 6.dp, bottom = 6.dp))
                TextButton(onClick = { s.skip(q) }) { Text("略过") }
            }
            else -> {
                val narrow = maxWidth < 280.dp || LocalDensity.current.fontScale > 1.35f
                ComposeRequest(s, q, onLiteral, onKeep, maxHeight < 100.dp, narrow)
                val arriving = remember(q) { q.typed && q.input.isEmpty() }
                if (motion && arriving) MeltAt(q, body)
            }
        }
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

@Composable private fun ComposeRequest(
    s: Studio, q: Question, onLiteral: () -> Unit, onKeep: () -> Unit, tight: Boolean, narrow: Boolean,
) {
    val p = s.prefs
    val colors = MaterialTheme.colorScheme
    val draft = remember(q) { DraftInput() }
    val keyboard = LocalSoftwareKeyboardController.current
    val quoted = q.includeQuote && q.quote.isNotBlank()
    val hasGuidance = s.guidance.isNotBlank()
    val confirm = !q.quietOnly && (!p.connected || q.unsupported || q.parent.isNotBlank() ||
        hasGuidance || q.error.isNotBlank() || tight || narrow || p.model.length > 24 ||
        (quoted && (q.quote.length + p.model.length > 24 || '\n' in q.quote || '\n' in q.input)))
    val local = q.quietOnly
    fun submit() {
        if (!draft.ready() || s.blocked) return
        if (confirm || local != q.quietOnly || !local && draft.scopeClipped) { s.detail(q); return }
        if (!q.readyToSend) return
        keyboard?.hide()
        s.send(q)
    }
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            InstructionField(s, q, draft, true, ::submit, onLiteral, Modifier.weight(1f))
            if (!narrow) TextButton(onClick = { if (draft.ready()) s.detail(q) }) { Text(q.kind, maxLines = 1) }
            TextButton(onClick = ::submit, enabled = !s.blocked && (confirm || q.readyToSend),
                modifier = Modifier.testTag("send")) {
                Text(when {
                    q.quietOnly -> "陪我"
                    q.unsupported -> "说明"
                    !p.connected -> "连接"
                    confirm -> "核对"
                    p.mode == 0 -> "仅这一次"
                    else -> "发送"
                })
            }
            IconAction(Mark.CLOSE, "取消临时指令", onClick = s::dismissQuestion)
        }
        val scope = when {
            q.unsupported -> if (q.kind == "查证") "无法直接查证，可改为讨论" else "无法执行任务，可改为讨论"
            q.quietOnly -> "本机陪伴，不联网"
            p.offline -> "完全离线，要求保留在本机"
            !p.connected -> "连接后需确认发送"
            else -> p.model + (if (p.mode == 0) " · 仅这一次" else "") +
                (if (q.parent.isNotBlank()) " · 追问" else "") + (if (hasGuidance) " · 含偏好" else "")
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(if (quoted && !q.quietOnly) "$scope · 引用「${q.quote}」" else scope,
                Modifier.weight(1f).heightIn(min = 48.dp).clickable(role = Role.Button,
                    onClickLabel = "核对发送范围", onClick = { if (draft.ready()) s.detail(q) }).padding(vertical = 6.dp),
                maxLines = 2, overflow = TextOverflow.Ellipsis, onTextLayout = { draft.scopeClipped = it.hasVisualOverflow },
                fontSize = 13.sp, lineHeight = 19.sp, color = colors.onSurfaceVariant)
            if (!narrow && !q.quietOnly && !q.rewrite && q.quote.isNotBlank()) {
                TextButton(onClick = { q.includeQuote = !q.includeQuote }) { Text(if (quoted) "移除引用" else "引用") }
            }
            TextButton(onClick = { draft.newLine() }) { Text("换行") }
        }
        if (q.error.isNotBlank()) Text(q.error, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            color = colors.error, fontSize = 14.sp)
        if (narrow || q.literal.isNotEmpty() || q.input.isNotBlank()) Row(Modifier.horizontalScroll(rememberScrollState())) {
            if (narrow) TextButton(onClick = { if (draft.ready()) s.detail(q) }) { Text("提问方式 · ${q.kind}") }
            if (q.literal.isNotEmpty()) TextButton(onClick = { if (draft.ready()) onLiteral() }) { Text("还原 ${q.literal}") }
            if (q.input.isNotBlank()) TextButton(onClick = { if (draft.ready()) onKeep() }) { Text("保留为正文") }
        }
    }
}

// Only committed instruction text reaches Studio. The temporary Editable and its composing spans
// belong to this one field, and never to the manuscript or to Android's saved view hierarchy.
internal class DraftInput {
    var field: InstructionEdit? = null
    var scopeClipped = true
    fun ready(): Boolean = field?.ready() == true
    fun newLine() { field?.newLine() }
}

@Composable internal fun InstructionField(
    s: Studio, q: Question, draft: DraftInput, inline: Boolean, submit: () -> Unit,
    onLiteral: () -> Unit, modifier: Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val p = s.prefs
    val send by rememberUpdatedState(submit)
    val literal by rememberUpdatedState(onLiteral)
    val hint = when {
        q.rewrite -> "改写要求（可留空）"
        q.parent.isNotBlank() -> "继续追问"
        q.kind == "陪伴" -> "静静陪我"
        else -> "想问什么？"
    }
    AndroidView(factory = { context ->
        InstructionEdit(context).apply {
            draft.field = this
            setText(q.input)
            setSelection(length())
            onSubmit = { if (s.question === q && s.expanded != inline) send() }
            onRestore = {
                if (q.literal.isEmpty() || s.question !== q || s.expanded == inline) false
                else { literal(); true }
            }
            changed = { value ->
                if (s.question === q && s.expanded != inline && !q.running && !q.complete && !q.stale) {
                    s.changeInput(q, value)
                    if (q.input != value) replaceDraft(q.input)
                }
            }
            if (inline || p.connected && q.error.isEmpty()) post {
                if (draft.field === this && isAttachedToWindow && s.question === q && s.expanded != inline && requestFocus()) {
                    windowInsetsController?.show(WindowInsets.Type.ime())
                }
            }
        }
    }, modifier = modifier.heightIn(min = 48.dp).testTag("instruction"), onReset = null, onRelease = { field ->
        if (draft.field === field) draft.field = null
        field.onSubmit = {}; field.onRestore = { false }; field.changed = {}
    }, update = { field ->
        field.appearance(hint, colors.primary.toArgb(), colors.onSurfaceVariant.toArgb(),
            p.size, p.serif, if (inline) 3 else 5)
    })
}

@SuppressLint("AppCompatCustomView")
internal class InstructionEdit(context: Context) : EditText(context) {
    var onSubmit: () -> Unit = {}
    var onRestore: () -> Boolean = { false }
    var changed: (String) -> Unit = {}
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

    fun replaceDraft(value: String) {
        replacing = true
        try { editableText.replace(0, length(), value); setSelection(length()) }
        finally { replacing = false }
    }

    private fun syncDraft() {
        if (composing) { preedit = true; return }
        if (preedit) { preedit = false; committedAt = SystemClock.uptimeMillis() }
        changed(editableText.toString())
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
            // Some IMEs replace the buffer before applying composing spans. Defer the watcher
            // until the whole operation is finished, including pure span changes.
            private fun updateText(edit: () -> Boolean): Boolean {
                if (composing) preedit = true
                replacing = true
                return try { edit() } finally { replacing = false; syncDraft() }
            }

            override fun setComposingText(text: CharSequence, newCursorPosition: Int): Boolean =
                updateText { super.setComposingText(text, newCursorPosition) }

            override fun setComposingText(text: CharSequence, newCursorPosition: Int, textAttribute: TextAttribute?): Boolean =
                updateText { super.setComposingText(text, newCursorPosition, textAttribute) }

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
                beforeLength > 0 && afterLength == 0 && restore() || super.deleteSurroundingText(beforeLength, afterLength)

            override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int): Boolean =
                beforeLength > 0 && afterLength == 0 && restore() || super.deleteSurroundingTextInCodePoints(beforeLength, afterLength)
        }
    }
}

private class InkPreview(source: String) {
    val text: String
    val abridged: Boolean
    val stops: List<Int>

    init {
        // Do not split a surrogate pair, an emoji sequence or a base character and its accents.
        val chars = BreakIterator.getCharacterInstance().apply { setText(source) }
        val ends = mutableListOf<Int>()
        var offset = 0
        var count = 0
        while (offset < source.length && count < 80) {
            val start = offset
            offset = chars.next()
            if (offset == BreakIterator.DONE) { offset = source.length; break }
            count++
            if (count % 2 == 0 || source[start] in "。，、！？…；：”’」』）》,.!?:;") {
                if (count % 2 != 0 && ends.isNotEmpty()) ends.removeAt(ends.lastIndex)
                ends += offset
            }
        }
        abridged = offset < source.length
        text = if (abridged) source.substring(0, offset) + "…" else source
        if (ends.lastOrNull() != text.length) ends += text.length
        stops = ends
    }
}

@Composable private fun Replies(s: Studio, q: Question, body: TextStyle, motion: Boolean, onAdopt: () -> Unit) {
    val options = q.options
    val previews = remember(options, q.answer) { options.ifEmpty { listOf(q.answer) }.map(::InkPreview) }
    val pick = q.pick.coerceIn(previews.indices)
    val adopt by rememberUpdatedState(onAdopt)
    fun act(index: Int, action: String) {
        if (s.question !== q || !s.inlineVisible || s.expanded || s.blocked || q.stale || !q.complete || q.running) return
        val selected = q.pick == index
        q.pick = index
        when (action) {
            "open" -> if (selected || previews.size == 1) s.detail(q)
            "adopt" -> if (previews[index].abridged) s.detail(q) else if (q.chosen.isNotBlank()) adopt()
            "again" -> s.again(q)
            "skip" -> s.skip(q)
            "follow" -> s.follow(q)
            "detail" -> s.detail(q)
        }
    }
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).semantics { liveRegion = LiveRegionMode.Polite }) {
        previews.forEachIndexed { index, preview ->
            InkLine(preview, index, previews.size, index == pick, body, motion) { act(index, it) }
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
            TextButton(onClick = { act(pick, "adopt") }, modifier = Modifier.testTag("inline-adopt")) {
                Text(when {
                    previews[pick].abridged -> "查看全文"
                    q.rewrite -> "替换原句"
                    else -> "采纳"
                })
            }
            TextButton(onClick = { act(pick, "again") }) { Text("换一句") }
            TextButton(onClick = { act(pick, "skip") }) { Text("略过") }
            TextButton(onClick = { act(pick, "follow") }) { Text("追问") }
            if (!previews[pick].abridged) TextButton(onClick = { act(pick, "detail") }) { Text("详情") }
        }
        if (q.error.isNotBlank()) Text(q.error, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            color = MaterialTheme.colorScheme.error, fontSize = 14.sp)
    }
}

@Composable private fun InkLine(
    preview: InkPreview, index: Int, count: Int, chosen: Boolean, body: TextStyle, motion: Boolean,
    act: (String) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val adoptLabel = if (preview.abridged) "查看全文" else "采纳"
    val clickLabel = if (chosen) "查看详情" else "选中备选 ${index + 1}"
    val mark = when {
        count == 1 -> Modifier
        chosen -> Modifier.background(colors.secondaryContainer, RoundedCornerShape(10.dp))
        else -> Modifier
    }
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).then(mark), verticalAlignment = Alignment.CenterVertically) {
        if (count > 1) Text(if (chosen) "✓" else (index + 1).toString(),
            Modifier.padding(horizontal = 8.dp).clearAndSetSemantics { }, fontSize = 14.sp, color = colors.primary)
        val gestures = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).semantics {
            if (count > 1) selected = chosen
            stateDescription = (if (count > 1) "第 ${index + 1} 个备选，共 $count 个。" else "") +
                if (preview.abridged) "仅为预览，展开后可采纳。" else "尚未写入正文。"
            customActions = listOf(
                CustomAccessibilityAction(adoptLabel) { act("adopt"); true },
                CustomAccessibilityAction("换一句") { act("again"); true },
                CustomAccessibilityAction("略过") { act("skip"); true },
            )
        }.combinedClickable(role = Role.Button, onClickLabel = clickLabel, onClick = { act("open") },
            onLongClickLabel = "追问", onLongClick = { act("follow") })
            .inkSwipes(preview, motion, act)
        InkText(preview, body, motion, gestures.padding(vertical = 6.dp))
    }
}

@Composable private fun Modifier.inkSwipes(key: Any, motion: Boolean, act: (String) -> Unit): Modifier {
    val dx = remember(key) { mutableFloatStateOf(0f) }
    val perform by rememberUpdatedState(act)
    return pointerInput(key) {
        val swipe = 48.dp.toPx()
        val deep = 132.dp.toPx()
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            var dragging = false
            try {
                while (true) {
                    val event = awaitPointerEvent()
                    val change = event.changes.singleOrNull() ?: break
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
                            delta.x >= swipe -> perform("adopt")
                            delta.x <= -deep -> perform("skip")
                            delta.x <= -swipe -> perform("again")
                        }
                        break
                    }
                }
            } finally { dx.floatValue = 0f }
        }
    }.graphicsLayer {
        if (motion) {
            translationX = dx.floatValue * .66f
            alpha = (1f - abs(dx.floatValue) / 235.dp.toPx()).coerceIn(.3f, 1f)
        }
    }
}

@Composable private fun InkText(preview: InkPreview, body: TextStyle, motion: Boolean, modifier: Modifier) {
    val progress = remember(preview, motion) { Animatable(if (motion) 0f else 1f) }
    var layout by remember(preview) { mutableStateOf<TextLayoutResult?>(null) }
    LaunchedEffect(preview, motion) {
        if (motion) progress.animateTo(1f, tween((preview.stops.size * 48).coerceIn(120, 940), easing = LinearEasing))
    }
    // Lay out the final text once. Revealing grapheme groups never rewraps or re-announces the line.
    Text(preview.text, style = body, color = MaterialTheme.colorScheme.primary, onTextLayout = { layout = it },
        modifier = modifier.drawWithContent {
            val result = layout
            val visible = (progress.value * preview.stops.size).toInt()
            when {
                result == null || visible >= preview.stops.size -> drawContent()
                visible > 0 -> clipPath(result.getPathForRange(0, preview.stops[visible - 1])) { this@drawWithContent.drawContent() }
                else -> Unit
            }
        })
}
