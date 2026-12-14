package io.github.wboat.mean.next.editor

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.text.SpanWatcher
import android.text.Spannable
import android.text.Spanned
import android.text.TextUtils
import android.util.TypedValue
import android.view.ActionMode
import android.view.Gravity
import android.view.KeyEvent
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.WindowInsets
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import io.github.wboat.mean.next.R
import kotlin.math.roundToInt

/** The Editable belongs to the IME. Only load a new document or patch an external edit. */
@SuppressLint("AppCompatCustomView")
class PaperEdit(context: Context) : EditText(context) {
    var changed: (Int, Int, String) -> Unit = { _, _, _ -> }
    var selected: (Int, Int) -> Unit = { _, _ -> }
    var compositionChanged: (Boolean) -> Unit = {}
    var requestRewrite: () -> Unit = {}
    var undoRequested: () -> Unit = {}

    val composing: Boolean
        get() = BaseInputConnection.getComposingSpanStart(editableText) >= 0

    private val caret = PaperCaret(this)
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
        return object : InputConnectionWrapper(native, false) {
            // A keyboard can finish and immediately begin another word in a single batch.
            override fun finishComposingText(): Boolean {
                val finished = super.finishComposingText()
                reportComposition()
                return finished
            }
        }
    }

    override fun onEndBatchEdit() {
        super.onEndBatchEdit()
        reportComposition()
    }

    override fun onTextChanged(text: CharSequence, start: Int, before: Int, count: Int) {
        super.onTextChanged(text, start, before, count)
        if (!listening) return
        if (composing) reportComposition()
        changed(start, before, TextUtils.substring(text, start, start + count))
        reportComposition()
    }

    override fun onSelectionChanged(selStart: Int, selEnd: Int) {
        super.onSelectionChanged(selStart, selEnd)
        if (listening && selStart >= 0 && selEnd >= 0) selected(selStart, selEnd)
    }

    fun load(value: String, start: Int, end: Int) {
        caret.reset()
        silently {
            setText(value, BufferType.EDITABLE)
            watchSpans()
            selectRange(start, end)
        }
    }

    /** UTF-16 offsets. Disjoint edits let the Editable move the composing spans in place. */
    fun patch(start: Int, removed: Int, inserted: String, selectStart: Int, selectEnd: Int) {
        val buffer = editableText
        require(start in 0..buffer.length && removed in 0..(buffer.length - start))
        val from = BaseInputConnection.getComposingSpanStart(buffer)
        val to = BaseInputConnection.getComposingSpanEnd(buffer)
        val overlaps = from >= 0 && start < to && start + removed > from &&
            (removed != 0 || inserted.isNotEmpty())
        silently {
            beginBatchEdit()
            try {
                if (overlaps) BaseInputConnection.removeComposingSpans(buffer)
                if (removed != 0 || inserted.isNotEmpty()) buffer.replace(start, start + removed, inserted)
                selectRange(selectStart, selectEnd)
            } finally {
                endBatchEdit()
            }
        }
        if (overlaps && isFocused) context.getSystemService(InputMethodManager::class.java)?.restartInput(this)
    }

    private inline fun silently(block: () -> Unit) {
        val previous = listening
        listening = false
        try {
            block()
        } finally {
            listening = previous
            reportComposition()
        }
    }

    private fun selectRange(start: Int, end: Int) {
        val length = length()
        setSelection(start.coerceIn(0, length), end.coerceIn(0, length))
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
        android.R.id.redo -> true
        else -> super.onTextContextMenuItem(id)
    }

    override fun onKeyShortcut(keyCode: Int, event: KeyEvent): Boolean {
        if (event.hasModifiers(KeyEvent.META_CTRL_ON)) {
            if (keyCode == KeyEvent.KEYCODE_Z) return onTextContextMenuItem(android.R.id.undo)
            if (keyCode == KeyEvent.KEYCODE_Y) return true
        }
        if (keyCode == KeyEvent.KEYCODE_Z && event.hasModifiers(KeyEvent.META_CTRL_ON or KeyEvent.META_SHIFT_ON)) return true
        return super.onKeyShortcut(keyCode, event)
    }

    private inner class RewriteMenu : ActionMode.Callback {
        private val rewrite = View.generateViewId()

        override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
            menu.add(Menu.NONE, rewrite, Menu.NONE, "改写").setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
            return true
        }

        override fun onPrepareActionMode(mode: ActionMode, menu: Menu) = false

        override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
            if (item.itemId != rewrite) return false
            if (hasSelection()) requestRewrite()
            mode.finish()
            return true
        }

        override fun onDestroyActionMode(mode: ActionMode) = Unit
    }
}
