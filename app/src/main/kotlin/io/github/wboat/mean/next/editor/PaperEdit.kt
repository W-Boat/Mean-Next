package io.github.wboat.mean.next.editor

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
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
import kotlin.math.abs
import kotlin.math.roundToInt

/** The Editable belongs to the IME. Only load a new document or patch an external edit. */
@SuppressLint("AppCompatCustomView")
class PaperEdit(context: Context) : EditText(context) {
    var changed: (Int, Int, String) -> Unit = { _, _, _ -> }
    var selected: (Int, Int) -> Unit = { _, _ -> }
    var compositionChanged: (Boolean) -> Unit = {}
    var requestRewrite: () -> Unit = {}
    var undoRequested: () -> Unit = {}
    var redoRequested: () -> Unit = {}
    var literalAt = false
    private val noWake: () -> Unit = {}
    var wakeRequested: () -> Unit = noWake
    var askRequested: () -> Unit = {}
    var boundary: () -> Unit = {}
    var manualInput: (Boolean) -> Unit = {}
    var onAnchor: (Float, Float, Float) -> Unit = { _, _, _ -> }
    var onScrollStart: () -> Unit = {}

    val composing: Boolean
        get() = BaseInputConnection.getComposingSpanStart(editableText) >= 0

    private val caret = PaperCaret(this)
    private val gaps = ParagraphGaps()
    private val wakeContext = WakeContext()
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
    private val pageFont = resources.getFont(R.font.mean_page)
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
            if (listening && reportedComposition && !composing) {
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
        typeface = pageFont
        // Keep the system insertion controller and drag handles enabled.
        textCursorDrawable = GradientDrawable().apply {
            setColor(Color.TRANSPARENT)
            setSize(inset, 1)
        }
        customSelectionActionModeCallback = RewriteMenu()
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {
                changingText = true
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
        val current = composing
        if (reportedComposition == current) return
        reportedComposition = current
        if (!current) removeCallbacks(checkComposition)
        compositionChanged(current)
    }

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
        val native = super.onCreateInputConnection(outAttrs) ?: return null
        return PaperConnection(native, this)
    }

    fun allowsCompanion(): Boolean = wakeContext.isProse(editableText, selectionEnd)

    internal fun tryWake(): Boolean {
        if (!listening || wakeRequested === noWake || literalAt || composing ||
            !wakeContext.canWake(editableText, selectionStart, selectionEnd)
        ) return false
        wakeRequested()
        return true
    }

    internal fun nativeEdit(kind: InputSource, edit: () -> Boolean): Boolean {
        val previous = source
        val nested = editing
        source = kind
        editing = true
        try {
            return edit()
        } finally {
            reportComposition()
            source = previous
            editing = nested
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
        pendingViewport = null
        wakeContext.invalidate(start)
        gaps.update(editableText, start, count)
        if (composing) reportComposition()
        val added = TextUtils.substring(text, start, start + count)
        val separate = source == InputSource.EXTERNAL || removedBreak || '\n' in added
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
        if (listening && !editing && !changingText) reportSelection(selStart, selEnd, moved = true)
    }

    private fun reportSelection(start: Int, end: Int, moved: Boolean) {
        if (start < 0 || end < 0) return
        if (pendingSelection || start != knownStart || end != knownEnd) {
            if (moved && !pendingSelection && !composing && !reportedComposition) boundary()
            pendingSelection = false
            knownStart = start
            knownEnd = end
            selected(start, end)
        }
        refreshAnchor()
    }

    fun load(value: String, start: Int, end: Int) {
        caret.reset()
        pendingViewport = null
        wakeContext.invalidate(0)
        silently {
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
    }

    private inline fun silently(block: () -> Unit) {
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

    /** First visible visual line and the number of pixels already scrolled through it. */
    fun viewport(): Pair<Int, Int> {
        pendingViewport?.let { return it }
        val lines = layout ?: return 0 to 0
        val line = lines.getLineForVertical(scrollY)
        return lines.getLineStart(line) to (scrollY - lines.getLineTop(line)).coerceAtLeast(0)
    }

    fun restoreViewport(first: Int, offset: Int) {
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

    private fun refreshAnchor() {
        if (!listening || changingText || editing || pendingViewport != null) return
        val lines = layout ?: return
        val at = selectionEnd
        if (at !in 0..lines.text.length || lines.lineCount == 0) return
        val line = lines.getLineForOffset(at)
        val origin = (extendedPaddingTop - scrollY).toFloat()
        onAnchor(compoundPaddingLeft + lines.getPrimaryHorizontal(at) - scrollX,
            origin + lines.getLineTop(line), origin + lines.getLineBottom(line))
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

    @SuppressLint("ClickableViewAccessibility") // All events, including clicks, remain with EditText.
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pendingViewport = null
                downY = event.y
                dragging = false
                scrollReported = false
            }
            MotionEvent.ACTION_MOVE -> if (abs(event.y - downY) > touchSlop) dragging = true
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_UP -> dragging = false
        }
        return super.onTouchEvent(event)
    }

    fun appearance(
        ink: Int, paper: Int, accent: Int, sizeSp: Float, lineHeight: Float,
        breathe: Boolean, motion: Boolean, serif: Boolean,
    ) {
        if (currentTextColor != ink) setTextColor(ink)
        val highlight = Color.argb(55, Color.red(accent), Color.green(accent), Color.blue(accent))
        if (highlightColor != highlight) highlightColor = highlight
        val face = if (serif) pageFont else Typeface.DEFAULT
        if (typeface != face || lastSize != sizeSp || lastHeight != lineHeight) {
            if (typeface != face) typeface = face
            if (lastSize != sizeSp) setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
            setLineHeight((textSize * lineHeight).roundToInt())
            lastSize = sizeSp
            lastHeight = lineHeight
            caret.reset()
        }
        caret.style(ink, paper, breathe, motion)
    }

    fun focusForWriting() {
        if (!requestFocus()) return
        pendingKeyboard = true
        removeCallbacks(showKeyboard)
        post(showKeyboard)
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (!listening) return
        caret.reset()
        if (hasWindowFocus && pendingKeyboard) post(showKeyboard)
    }

    override fun onFocusChanged(focused: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
        super.onFocusChanged(focused, direction, previouslyFocusedRect)
        if (!listening) return
        if (!focused) pendingKeyboard = false
        caret.reset()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (listening) caret.reset()
    }

    override fun onDetachedFromWindow() {
        pendingKeyboard = false
        removeCallbacks(showKeyboard)
        caret.reset()
        super.onDetachedFromWindow()
        removeCallbacks(checkComposition)
        reportComposition()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        caret.draw(canvas)
    }

    override fun onTextContextMenuItem(id: Int): Boolean = when (id) {
        android.R.id.undo -> {
            undoRequested()
            true
        }
        android.R.id.redo -> {
            redoRequested()
            true
        }
        android.R.id.paste, android.R.id.pasteAsPlainText, android.R.id.cut ->
            nativeEdit(InputSource.EXTERNAL) { super.onTextContextMenuItem(id) }
        else -> super.onTextContextMenuItem(id)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (paperShortcut(keyCode, event)) return true
        val symbol = event.unicodeChar
        val at = symbol == '@'.code || keyCode == KeyEvent.KEYCODE_AT && event.hasNoModifiers()
        if (at && event.repeatCount == 0 && tryWake()) return true
        val kind = when {
            keyCode == KeyEvent.KEYCODE_DEL || keyCode == KeyEvent.KEYCODE_FORWARD_DEL -> InputSource.DELETE
            at || (symbol != 0 && !event.isCtrlPressed && !event.isMetaPressed) ||
                keyCode == KeyEvent.KEYCODE_ENTER -> InputSource.TYPING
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

        override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
            menu.add(Menu.NONE, ask, Menu.NONE, "问伙伴").setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
            menu.add(Menu.NONE, rewrite, Menu.NONE, "改写").setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
            return true
        }

        override fun onPrepareActionMode(mode: ActionMode, menu: Menu) = false

        override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
            val action = when (item.itemId) {
                ask -> askRequested
                rewrite -> requestRewrite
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

        override fun onDestroyActionMode(mode: ActionMode) = Unit
    }
}
