package io.github.wboat.mean.next.editor

import android.annotation.SuppressLint
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.Editable
import android.text.InputType
import android.text.SpanWatcher
import android.text.Spannable
import android.text.Spanned
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.ActionMode
import android.view.Gravity
import android.view.KeyEvent
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import androidx.core.view.doOnPreDraw
import io.github.wboat.mean.next.R
import io.github.wboat.mean.next.markup.PaperDecoration
import io.github.wboat.mean.next.markup.PaperMarkup
import io.github.wboat.mean.next.store.Preferences
import io.github.wboat.mean.next.text.InkRange
import kotlin.math.abs
import kotlin.math.roundToInt

/** The Editable belongs to the IME. Only load a new document or patch an external edit. */
@SuppressLint("AppCompatCustomView")
class PaperEdit @JvmOverloads constructor(context: Context, preparedFont: Typeface? = null) : EditText(context) {
    var changed: (Int, Int, String) -> Unit = { _, _, _ -> }
    var selected: (Int, Int) -> Unit = { _, _ -> }
    var compositionChanged: (Boolean) -> Unit = {}
    var requestRewrite: () -> Unit = {}
    var undoRequested: () -> Unit = {}
    var redoRequested: () -> Unit = {}
    var literalAt = false
    var literalHash = false
    var cardAtTop = false
        set(value) { if (field != value) { field = value; invalidate() } }
    private val noWake: () -> Unit = {}
    var wakeRequested: () -> Unit = noWake
    var hashRequested: () -> Unit = noWake
    var handoffText: (String) -> Boolean = { false }
    private val noDrag: (String) -> Unit = {}
    private val noSwipe: (Boolean) -> Unit = {}
    var dragAction: (String) -> Unit = noDrag
    var keyboardSwipe: (Boolean) -> Unit = noSwipe
    internal val dragEnabled get() = dragAction !== noDrag
    internal val swipesEnabled get() = keyboardSwipe !== noSwipe
    var askRequested: () -> Unit = {}
    var boundary: () -> Unit = {}
    var manualInput: (Boolean) -> Unit = {}
    var onAnchor: (Float, Float, Float) -> Unit = { _, _, _ -> }
    var onScrollStart: () -> Unit = {}
    var applyInput: (at: Int, until: Int, value: String, a: Int, b: Int) -> Boolean = { at, until, value, a, b ->
        nativeEdit(InputSource.EXTERNAL) {
            editableText.replace(at, until, value)
            selectRange(a, b)
            true
        }
    }
    var onPaste: (String) -> Boolean = { false }
    var onCopy: () -> Boolean = { false }
    var onCut: () -> Boolean = { false }
    var templateNext: () -> Boolean = { false }

    private val hasComposingSpan: Boolean
        get() = BaseInputConnection.getComposingSpanStart(editableText) >= 0
    val composing: Boolean get() = reportedComposition || hasComposingSpan

    private val caret = PaperCaret(this)
    internal val decoration = PaperDecoration(this)
    private val gestures = PaperGestures(this)
    private var selectionTools: ActionMode? = null
    private val gaps = ParagraphGaps()
    private val markup by lazy { PaperMarkup(this) }
    private var markdownEnabled = false
    private var aiInk = Color.BLACK
    private var mutedInk = Color.GRAY
    private var inlineSpace: InlineSpace? = null
    private var spaceAt = -1
    private var tailSpace = 0
    private var spacing = false
    private val wakeContext = WakeContext()
    private val rules = InputRules(wakeContext)
    internal fun configureInput(p: Preferences, markdown: Boolean) = rules.configure(p, markdown)
    private var inputDepth = 0
    private var batchChanged = false
    private val main = Handler(Looper.getMainLooper())
    private var pendingHash: Char? = null
    private var hashStart = -1
    private var hashEnd = -1
    private var handoffUntil = 0L
    private val resolveHash = Runnable {
        if (inputDepth == 0) resolveCommand()
    }
    private var source = InputSource.EXTERNAL
    private var editing = false
    private var changingText = false
    private var pendingSelection = false
    private var removedBreak = false
    private var knownStart = -1
    private var knownEnd = -1
    private var pendingViewport: Pair<Int, Int>? = null
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var downY = 0f
    private var dragging = false
    private var scrollReported = false
    private val pageFont by lazy(LazyThreadSafetyMode.NONE) { preparedFont ?: resources.getFont(R.font.mean_page) }
    // TextView calls virtual methods before this class's fields are initialized.
    private var listening = false
    private var reportedComposition = false
    private var pendingKeyboard = false
    private var lastSize = 0f
    private var lastHeight = 0f
    private val showKeyboard = Runnable {
        if (pendingKeyboard && isFocused && hasWindowFocus()) {
            pendingKeyboard = false
            windowInsetsController?.show(WindowInsets.Type.ime())
        }
    }

    // Replacing preedit removes the composing marker and reinstalls it within one edit.
    // Wait for the text delta or endBatchEdit before treating a removal as a commit.
    private val checkComposition = Runnable { reportComposition() }
    private val spans = object : SpanWatcher {
        override fun onSpanAdded(text: Spannable, what: Any, start: Int, end: Int) {
            if (listening && !reportedComposition && composing) reportComposition()
        }

        override fun onSpanRemoved(text: Spannable, what: Any, start: Int, end: Int) {
            if (listening && reportedComposition && !hasComposingSpan) {
                removeCallbacks(checkComposition)
                post(checkComposition)
            }
        }

        override fun onSpanChanged(text: Spannable, what: Any, os: Int, oe: Int, ns: Int, ne: Int) = Unit
    }

    init {
        isSaveEnabled = false
        importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        importantForContentCapture = IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
        background = null
        val inset = (2 * resources.displayMetrics.density).roundToInt()
        setPadding(inset, inset, inset, inset)
        gravity = Gravity.TOP or Gravity.START
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
            InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        imeOptions = EditorInfo.IME_ACTION_NONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI or
            EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        setHorizontallyScrolling(false)
        if (preparedFont != null) typeface = preparedFont
        // Keep the system insertion controller and drag handles enabled.
        textCursorDrawable = GradientDrawable().apply {
            setColor(Color.TRANSPARENT)
            setSize(inset, 1)
        }
        customSelectionActionModeCallback = RewriteMenu()
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {
                changingText = true
                gaps.before(s, start, count)
                removedBreak = listening && count > 0 && TextUtils.indexOf(s, '\n', start, start + count) >= 0
            }
            override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable) {
                changingText = false
                if (listening && !editing) reportSelection(selectionStart, selectionEnd, moved = false)
            }
        })
        watchSpans()
        listening = true
    }

    private fun watchSpans() {
        editableText.setSpan(spans, 0, length(), Spanned.SPAN_INCLUSIVE_INCLUSIVE)
    }

    private fun reportComposition() {
        if (!listening) return
        val current = hasComposingSpan
        if (reportedComposition == current) return
        if (!current && (editing || inputDepth > 0)) return
        reportedComposition = current
        if (current) handoffUntil = 0L else removeCallbacks(checkComposition)
        compositionChanged(current)
    }

    internal fun beginInputBatch() {
        if (inputDepth++ == 0) batchChanged = false
    }

    internal fun endInputBatch() {
        if (inputDepth == 0 || --inputDepth != 0) return
        reportComposition()
        if (listening && !editing) reportSelection(selectionStart, selectionEnd, false)
        if (pendingHash == '@' || pendingHash == '\n') resolveCommand()
        else if (pendingHash != null && !main.hasCallbacks(resolveHash)) main.post(resolveHash)
    }

    internal fun cancelHandoff() {
        handoffUntil = 0L
        flushHash()
    }

    private fun resolveCommand() {
        if (pendingHash == '\n') {
            if (takeHash() == null) return
            if (handoffUntil <= SystemClock.uptimeMillis() || !handoffText("\n")) insertLiteral('\n')
            handoffUntil = 0L
        } else if (pendingHash == '@') {
            if (literalAt || wakeRequested === noWake) flushHash()
            else if (takeHash() != null) wake(wakeRequested)
        } else if (literalHash || hashRequested === noWake) flushHash()
        else if (takeHash() != null) wake(hashRequested)
    }

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
        val native = super.onCreateInputConnection(outAttrs) ?: return null
        return PaperConnection(native, this)
    }

    fun allowsCompanion(): Boolean = wakeContext.isProse(editableText, selectionEnd)

    private fun applyChange(change: InputChange?): Boolean {
        change ?: return false
        if (change.at == change.until && change.value.isEmpty()) {
            selectRange(change.a, change.b)
            return true
        }
        return applyInput(change.at, change.until, change.value, change.a, change.b)
    }

    internal fun backspace(): Boolean {
        if (cancelHash()) return true
        if (!listening || composing || hasSelection()) return false
        val change = rules.erase(editableText, selectionEnd) ?: return false
        if (applyChange(change)) return true
        // A host may reject formatting while an inline answer is visible. Never let a
        // UTF-16 backspace split a grapheme even when that answer is being dismissed.
        if (change.until != selectionEnd || change.until - change.at <= 1 ||
            editableText[change.at].isWhitespace()) return false
        return nativeEdit(InputSource.DELETE) {
            editableText.delete(change.at, change.until)
            setSelection(change.at)
            true
        }
    }

    internal fun tapBelow() {
        if (!listening || composing || !isEnabled) return
        val at = length()
        setSelection(at)
        if (rules.tapEnd && at > 0) applyChange(InputChange(at, at, "\n"))
    }

    /** Only a standalone committed key can start a command. Subsequent keys win against a pending #. */
    internal fun interceptCommit(text: CharSequence, direct: Boolean, ime: Boolean = true): Boolean {
        if (flushHash() || !listening || composing || !direct || text.isEmpty() || inputDepth > 0 && batchChanged) return false
        if (ime && handoffUntil > SystemClock.uptimeMillis()) {
            if (inputDepth > 0 && text.length == 1 && text[0] == '\n') {
                hashStart = selectionStart
                hashEnd = selectionEnd
                pendingHash = '\n'
                return true
            }
            if (handoffText(text.toString())) return true
        }
        handoffUntil = 0L
        if (text.length != 1) return false
        when (val key = text[0]) {
            '@' -> {
                if (literalAt || wakeRequested === noWake ||
                    !wakeContext.canWake(editableText, selectionStart, selectionEnd)
                ) return false
                if (inputDepth == 0) wake(wakeRequested) else {
                    hashStart = selectionStart
                    hashEnd = selectionEnd
                    pendingHash = key
                }
            }
            '#', '＃' -> {
                if (literalHash || hashRequested === noWake ||
                    !wakeContext.canAsk(editableText, selectionStart, selectionEnd, rules.markdown, key)
                ) return false
                hashStart = selectionStart
                hashEnd = selectionEnd
                pendingHash = key
                val atLineStart = hashStart == hashEnd && editableText.getOrNull(hashStart - 1) == '\n'
                main.postDelayed(resolveHash, if (atLineStart) 320L else 220L)
            }
            '\t' -> return templateNext()
            '\n' -> return templateNext() || applyChange(rules.type(editableText, selectionStart, selectionEnd, key))
            else -> return applyChange(rules.type(editableText, selectionStart, selectionEnd, key))
        }
        return true
    }

    private fun wake(request: () -> Unit) {
        handoffUntil = SystemClock.uptimeMillis() + 350L
        request()
    }

    private fun takeHash(): Char? {
        val key = pendingHash ?: return null
        pendingHash = null
        main.removeCallbacks(resolveHash)
        return key.takeIf { listening && !composing && selectionStart == hashStart && selectionEnd == hashEnd }
    }

    internal fun flushHash(): Boolean {
        val key = takeHash() ?: return false
        return insertLiteral(key)
    }

    // Backspace during recognition cancels only the command, including on a reversed selection.
    internal fun cancelHash() = takeHash() != null

    fun insertLiteralHash(fullWidth: Boolean = false): Boolean = insertLiteral(if (fullWidth) '＃' else '#')

    private fun insertLiteral(key: Char): Boolean {
        if (!listening || composing || selectionStart < 0 || selectionEnd < 0) return false
        takeHash()
        val from = minOf(selectionStart, selectionEnd)
        val to = maxOf(selectionStart, selectionEnd)
        return nativeEdit(InputSource.TYPING) {
            editableText.replace(from, to, key.toString())
            setSelection(from + 1)
            true
        }
    }

    internal fun nativeEdit(kind: InputSource, edit: () -> Boolean): Boolean {
        if (!editing) flushHash()
        if (kind == InputSource.PREEDIT) handoffUntil = 0L
        val previous = source
        val nested = editing
        source = kind
        editing = true
        try {
            return edit()
        } finally {
            source = previous
            editing = nested
            reportComposition()
            // BaseInputConnection may first move to the end of a replacement range. Keep
            // the original directed selection until changed() has captured the undo state.
            if (!nested && listening) reportSelection(selectionStart, selectionEnd, moved = false)
        }
    }

    override fun onEndBatchEdit() {
        super.onEndBatchEdit()
        reportComposition()
    }

    override fun onTextChanged(text: CharSequence, start: Int, before: Int, count: Int) {
        super.onTextChanged(text, start, before, count)
        if (!listening) return
        if (inputDepth != 0) batchChanged = true
        gestures.cancel()
        takeHash()
        handoffUntil = 0L
        pendingViewport = null
        wakeContext.invalidate(start)
        gaps.update(editableText, start, count)
        if (composing) reportComposition()
        val added = TextUtils.substring(text, start, start + count)
        val separate = !composing && (source == InputSource.EXTERNAL || removedBreak || '\n' in added)
        if (separate) boundary()
        // Some IMEs confirm a word by removing its span with no further delta. The
        // host gates sensing on compositionChanged(false), independently of provenance.
        manualInput(count > 0 && (source == InputSource.TYPING || source == InputSource.PREEDIT))
        changed(start, before, added)
        pendingSelection = true
        if (separate) boundary()
        reportComposition()
    }

    override fun onSelectionChanged(selStart: Int, selEnd: Int) {
        super.onSelectionChanged(selStart, selEnd)
        if (listening && pendingHash != null && (selStart != hashStart || selEnd != hashEnd)) takeHash()
        if (listening && !editing && !changingText) reportSelection(selStart, selEnd, moved = true)
    }

    private fun reportSelection(start: Int, end: Int, moved: Boolean) {
        if (start < 0 || end < 0 || inputDepth > 0) return
        if (pendingSelection || start != knownStart || end != knownEnd) {
            if (moved && !pendingSelection && !composing && !reportedComposition) boundary()
            pendingSelection = false
            knownStart = start
            knownEnd = end
            selected(start, end)
            if (start == end) decoration.requestFollow()
        }
        refreshAnchor()
    }

    fun load(value: String, start: Int, end: Int) {
        decoration.reset()
        caret.reset()
        pendingViewport = null
        wakeContext.invalidate(0)
        silently {
            spacingBelow(0, 0)
            setText(value, BufferType.EDITABLE)
            watchSpans()
            gaps.reset(editableText)
            selectRange(start, end)
        }
    }

    /** UTF-16 offsets. Disjoint edits let the Editable move the composing spans in place. */
    fun patch(start: Int, removed: Int, inserted: String, selectStart: Int, selectEnd: Int) {
        val buffer = editableText
        require(start in 0..buffer.length && removed in 0..(buffer.length - start))
        pendingViewport = null
        wakeContext.invalidate(start)
        val from = BaseInputConnection.getComposingSpanStart(buffer)
        val to = BaseInputConnection.getComposingSpanEnd(buffer)
        val overlaps = from >= 0 && start < to && start + removed > from &&
            (removed != 0 || inserted.isNotEmpty())
        silently {
            beginBatchEdit()
            try {
                if (overlaps) BaseInputConnection.removeComposingSpans(buffer)
                if (removed != 0 || inserted.isNotEmpty()) {
                    buffer.replace(start, start + removed, inserted)
                    gaps.update(buffer, start, inserted.length)
                }
                selectRange(selectStart, selectEnd)
            } finally {
                endBatchEdit()
            }
        }
        if (overlaps && isFocused) context.getSystemService(InputMethodManager::class.java)?.restartInput(this)
        if (selectStart == selectEnd) decoration.requestFollow()
    }

    private inline fun silently(block: () -> Unit) {
        gestures.cancel()
        takeHash()
        handoffUntil = 0L
        val previous = listening
        if (previous) manualInput(false)
        listening = false
        try {
            block()
        } finally {
            pendingSelection = false
            knownStart = selectionStart
            knownEnd = selectionEnd
            listening = previous
            reportComposition()
            refreshAnchor()
        }
    }

    private fun selectRange(start: Int, end: Int) {
        val length = length()
        setSelection(start.coerceIn(0, length), end.coerceIn(0, length))
    }

    fun paragraphGap(dp: Int) {
        gaps.configure(editableText, (dp.coerceAtLeast(0) * resources.displayMetrics.density).roundToInt())
    }

    internal fun renderStyle(markdown: Boolean, ink: List<InkRange>, aiColor: Int, muted: Int) {
        markdownEnabled = markdown
        aiInk = aiColor
        mutedInk = muted
        refreshStyle(ink)
    }

    internal fun refreshStyle(ink: List<InkRange>) {
        markup.renderStyle(markdownEnabled, ink, aiInk, mutedInk)
    }

    /** Reserve room after the same visual line as getLineForOffset(at), without editing the text. */
    fun spacingBelow(at: Int, px: Int) {
        val text = editableText
        val amount = if (at in 0..text.length) px.coerceAtLeast(0) else 0
        val offset = at.coerceIn(0, text.length)
        // An empty final line has no character for a span. Only the scroll extent needs to grow.
        val tail = offset == text.length && (text.isEmpty() || text.last() == '\n')
        val padding = if (tail) amount else 0
        val index = if (tail || amount == 0) -1 else minOf(offset, text.lastIndex)
        val existing = inlineSpace
        val anchor = if (amount == 0) -1 else offset
        val unchanged = if (index < 0) existing == null else existing != null && existing.pixels == amount &&
            text.getSpanStart(existing) == index && text.getSpanEnd(existing) == index + 1
        if (padding == tailSpace && unchanged) {
            if (spaceAt != anchor) {
                spaceAt = anchor
                refreshAnchor()
            }
            return
        }
        spaceAt = anchor
        spacing = true
        try {
            existing?.let { text.removeSpan(it) }
            inlineSpace = null
            if (index >= 0) {
                val space = InlineSpace(amount)
                inlineSpace = space
                text.setSpan(space, index, index + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            if (padding != tailSpace) {
                setPadding(paddingLeft, paddingTop, paddingRight, paddingBottom - tailSpace + padding)
                tailSpace = padding
            }
        } finally {
            spacing = false
        }
        requestLayout()
        invalidate()
        refreshAnchor()
    }

    /** First visible visual line and the number of pixels already scrolled through it. */
    fun viewport(): Pair<Int, Int> {
        pendingViewport?.let { return it }
        val lines = layout ?: return 0 to 0
        val line = lines.getLineForVertical(scrollY)
        return lines.getLineStart(line) to (scrollY - lines.getLineTop(line)).coerceAtLeast(0)
    }

    fun restoreViewport(first: Int, offset: Int) {
        decoration.reset()
        val target = first.coerceIn(0, length()) to offset.coerceAtLeast(0)
        pendingViewport = target
        if (!isLayoutRequested && layout != null && height > 0) applyViewport(target)
        // TextView may still bring the selection into view on its first pre-draw.
        doOnPreDraw {
            if (pendingViewport === target) {
                pendingViewport = null
                applyViewport(target)
                refreshAnchor()
            }
        }
    }

    private fun applyViewport(target: Pair<Int, Int>) {
        val lines = layout ?: return
        val line = lines.getLineForOffset(target.first.coerceAtMost(lines.text.length))
        val top = lines.getLineTop(line)
        val offset = target.second.coerceAtMost((lines.getLineBottom(line) - top - 1).coerceAtLeast(0))
        val limit = (lines.height + extendedPaddingTop + extendedPaddingBottom - height).coerceAtLeast(0)
        scrollTo(scrollX, minOf(top + offset, limit))
    }

    override fun bringPointIntoView(offset: Int): Boolean =
        if (listening && pendingViewport == null && decoration.follow(offset)) true else super.bringPointIntoView(offset)

    private fun refreshAnchor() {
        if (!listening || changingText || editing || spacing || pendingViewport != null) return
        val lines = layout ?: return
        val at = if (spaceAt in 0..lines.text.length) spaceAt else selectionEnd
        if (at !in 0..lines.text.length || lines.lineCount == 0 ||
            lines.getLineEnd(lines.lineCount - 1) != lines.text.length) return
        val line = lines.getLineForOffset(at)
        val origin = (extendedPaddingTop - scrollY).toFloat()
        val extra = inlineSpace?.extra(editableText, lines, line) ?: 0
        onAnchor(compoundPaddingLeft + lines.getPrimaryHorizontal(at) - scrollX,
            origin + lines.getLineTop(line), origin + lines.getLineBottom(line) - extra)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        pendingViewport?.let(::applyViewport)
        refreshAnchor()
    }

    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        if (!listening) return
        if (dragging && !scrollReported && t != oldt) {
            scrollReported = true
            onScrollStart()
        }
        refreshAnchor()
    }

    internal fun hideSelectionTools(hide: Boolean) {
        selectionTools?.hide(if (hide) 60_000L else 0L)
    }

    @SuppressLint("ClickableViewAccessibility") // Taps are replayed to EditText, which handles accessibility clicks.
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                flushHash()
                handoffUntil = 0L
                pendingViewport = null
                downY = event.y
                dragging = false
                scrollReported = false
            }
            MotionEvent.ACTION_MOVE -> if (abs(event.y - downY) > touchSlop) dragging = true
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_UP -> dragging = false
        }
        val consumed = gestures.consume(event)
        decoration.touch(event, consumed)
        return consumed || passToEditor(event)
    }

    internal fun passToEditor(event: MotionEvent) = super.onTouchEvent(event)

    fun appearance(
        ink: Int, paper: Int, accent: Int, sizeSp: Float, lineHeight: Float,
        breathe: Boolean, motion: Boolean, serif: Boolean,
        pixels: Float = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sizeSp, resources.displayMetrics),
    ) {
        if (currentTextColor != ink) setTextColor(ink)
        val highlight = Color.argb(55, Color.red(accent), Color.green(accent), Color.blue(accent))
        if (highlightColor != highlight) highlightColor = highlight
        val face = if (serif) pageFont else Typeface.DEFAULT
        if (typeface != face || lastSize != pixels || lastHeight != lineHeight) {
            if (typeface != face) typeface = face
            if (lastSize != pixels) setTextSize(TypedValue.COMPLEX_UNIT_PX, pixels)
            setLineHeight((textSize * lineHeight).roundToInt())
            lastSize = pixels
            lastHeight = lineHeight
            caret.reset()
        }
        caret.style(ink, paper, breathe, motion)
        decoration.paper(paper)
        gestures.menu.style(paper, accent, motion)
    }

    fun focusForWriting() {
        if (!requestFocus()) return
        pendingKeyboard = true
        removeCallbacks(showKeyboard)
        post(showKeyboard)
    }

    fun cancelKeyboard() {
        pendingKeyboard = false
        removeCallbacks(showKeyboard)
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (!listening) return
        caret.reset()
        if (!hasWindowFocus) {
            gestures.cancel()
            cancelKeyboard()
            cancelHandoff()
        }
        if (hasWindowFocus && pendingKeyboard) post(showKeyboard)
    }

    override fun onFocusChanged(focused: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
        super.onFocusChanged(focused, direction, previouslyFocusedRect)
        if (!listening) return
        if (!focused) {
            gestures.cancel()
            cancelKeyboard()
            cancelHandoff()
        }
        caret.reset()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (listening) caret.reset()
    }

    override fun onDetachedFromWindow() {
        decoration.reset()
        gestures.cancel()
        takeHash()
        handoffUntil = 0L
        cancelKeyboard()
        caret.reset()
        super.onDetachedFromWindow()
        removeCallbacks(checkComposition)
        reportComposition()
    }

    override fun onDraw(canvas: Canvas) {
        // At maximum card height only a narrow strip of the manuscript remains. Keep the
        // native scroll offset and caret intact, omitting a cut-off preceding line if possible.
        val lines = layout
        val saved = if (cardAtTop && lines != null && scrollY > extendedPaddingTop && !hasSelection()) {
            val top = scrollY - extendedPaddingTop
            val first = lines.getLineForVertical(top)
            if (first + 1 < lines.lineCount && top > lines.getLineTop(first) &&
                lines.getLineBottom(first + 1) <= top + height - extendedPaddingBottom &&
                selectionEnd >= lines.getLineStart(first + 1)) {
                val checkpoint = canvas.save()
                canvas.clipRect(scrollX, extendedPaddingTop + lines.getLineTop(first + 1), scrollX + width, scrollY + height)
                checkpoint
            } else null
        } else null
        decoration.before(canvas)
        super.onDraw(canvas)
        decoration.after(canvas)
        caret.draw(canvas)
        if (saved != null) canvas.restoreToCount(saved)
        gestures.menu.draw(canvas)
    }

    override fun onTextContextMenuItem(id: Int): Boolean {
        if (!listening) return super.onTextContextMenuItem(id)
        cancelHandoff()
        when (id) {
            android.R.id.undo -> if (!composing) undoRequested()
            android.R.id.redo -> if (!composing) redoRequested()
            android.R.id.copy -> return !hasSelection() || onCopy() || super.onTextContextMenuItem(id)
            android.R.id.paste, android.R.id.pasteAsPlainText -> {
                if (composing) return true
                val clip = context.getSystemService(ClipboardManager::class.java)?.primaryClip
                if (clip != null && clip.itemCount > 0) {
                    val value = (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).text }.joinToString("\n")
                    if (value.isNotEmpty() && onPaste(value)) return true
                }
                return nativeEdit(InputSource.EXTERNAL) { super.onTextContextMenuItem(id) }
            }
            android.R.id.cut -> return composing || onCut() || nativeEdit(InputSource.EXTERNAL) { super.onTextContextMenuItem(id) }
            else -> return super.onTextContextMenuItem(id)
        }
        return true
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_DEL && event.hasNoModifiers() && backspace()) return true
        val continued = !KeyEvent.isModifierKey(keyCode) && flushHash()
        if (paperShortcut(keyCode, event)) return true
        val symbol = event.unicodeChar
        val at = symbol == '@'.code || keyCode == KeyEvent.KEYCODE_AT && event.hasNoModifiers()
        val hash = symbol == '#'.code || symbol == '＃'.code || keyCode == KeyEvent.KEYCODE_POUND && event.hasNoModifiers()
        val enter = keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
        if (!continued && !event.isCtrlPressed && !event.isMetaPressed && !event.isAltPressed) {
            val key = when {
                (at || hash) && event.repeatCount > 0 -> null
                at -> '@'
                hash -> if (symbol == '＃'.code) '＃' else '#'
                enter -> if (event.hasNoModifiers()) '\n' else null
                keyCode == KeyEvent.KEYCODE_TAB -> if (event.hasNoModifiers()) '\t' else null
                symbol in 1..0xffff -> symbol.toChar()
                else -> null
            }
            if (key != null && interceptCommit(key.toString(), direct = true, ime = false)) return true
        }
        val kind = when {
            keyCode == KeyEvent.KEYCODE_DEL || keyCode == KeyEvent.KEYCODE_FORWARD_DEL -> InputSource.DELETE
            at || hash || (symbol != 0 && !event.isCtrlPressed && !event.isMetaPressed) ||
                enter -> InputSource.TYPING
            else -> return super.onKeyDown(keyCode, event)
        }
        return nativeEdit(kind) { super.onKeyDown(keyCode, event) }
    }

    override fun onKeyShortcut(keyCode: Int, event: KeyEvent) =
        paperShortcut(keyCode, event) || super.onKeyShortcut(keyCode, event)

    private fun paperShortcut(keyCode: Int, event: KeyEvent): Boolean {
        if (event.hasModifiers(KeyEvent.META_CTRL_ON)) {
            if (keyCode == KeyEvent.KEYCODE_Z) return onTextContextMenuItem(android.R.id.undo)
            if (keyCode == KeyEvent.KEYCODE_Y) return onTextContextMenuItem(android.R.id.redo)
            if (keyCode == KeyEvent.KEYCODE_C) return onTextContextMenuItem(android.R.id.copy)
            if (keyCode == KeyEvent.KEYCODE_X) return onTextContextMenuItem(android.R.id.cut)
            if (keyCode == KeyEvent.KEYCODE_V) return onTextContextMenuItem(android.R.id.paste)
        }
        if (keyCode == KeyEvent.KEYCODE_Z && event.hasModifiers(KeyEvent.META_CTRL_ON or KeyEvent.META_SHIFT_ON)) {
            return onTextContextMenuItem(android.R.id.redo)
        }
        if (keyCode == KeyEvent.KEYCODE_J && event.hasModifiers(KeyEvent.META_ALT_ON)) {
            if (event.repeatCount == 0 && !composing) askRequested()
            return true
        }
        return false
    }

    private inner class RewriteMenu : ActionMode.Callback {
        private val ask = View.generateViewId()
        private val rewrite = View.generateViewId()
        private val continueWriting = View.generateViewId()

        override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
            selectionTools = mode
            menu.add(Menu.NONE, ask, Menu.NONE, "问伙伴").setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
            menu.add(Menu.NONE, rewrite, Menu.NONE, "改写").setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
            if (dragEnabled) menu.add(Menu.NONE, continueWriting, Menu.NONE, "续写")
            return true
        }

        override fun onPrepareActionMode(mode: ActionMode, menu: Menu) = false

        override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
            val action = when (item.itemId) {
                ask -> askRequested
                rewrite -> requestRewrite
                continueWriting -> { { dragAction("continue") } }
                else -> return false
            }
            if (!hasSelection() || composing) return true
            val start = selectionStart
            val end = selectionEnd
            // Finishing the system toolbar may collapse a selection before the host reads it.
            nativeEdit(InputSource.EXTERNAL) {
                mode.finish()
                selectRange(start, end)
                true
            }
            action()
            return true
        }

        override fun onDestroyActionMode(mode: ActionMode) {
            if (selectionTools === mode) selectionTools = null
        }
    }
}
