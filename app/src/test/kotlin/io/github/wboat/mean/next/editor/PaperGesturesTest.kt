package io.github.wboat.mean.next.editor

import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import androidx.test.core.app.ApplicationProvider
import io.github.wboat.mean.next.store.Preferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

class SelectionTargetsTest {
    @Test fun narrowViewLeavesAllActionsToTheSystem() {
        assertTrue(SelectionTargets(50f, 20f, 170f, 76f, 1f).items.isEmpty())
    }

    @Test fun allLabelsRemainReachableNearCornersAndTheFingerIsNeverATarget() {
        for ((width, height) in listOf(340f to 480f, 270f to 180f, 480f to 110f)) {
            for (x in listOf(3f, width * .5f, width - 3f)) for (y in listOf(4f, height * .5f, height - 4f)) {
                val layout = SelectionTargets(x, y, width, height, 1f)
                assertEquals(listOf("改写", "续写", "提问", "复制"), layout.items.map { it.label })
                assertEquals(listOf("rewrite", "continue", "ask", "copy"), layout.items.map { it.id })
                val (up, right, down, left) = layout.items
                if (height > 110f) {
                    assertTrue(up.y < right.y && right.y < down.y && left.x < up.x && up.x < right.x)
                } else assertTrue(layout.items.all { it.y == up.y })
                assertNull(layout.hit(x, y))
                assertNull(layout.hit(x - 12, y + 8))
                assertNull(layout.hit(-1f, -1f))
                for (item in layout.items) {
                    assertTrue(item.x in 34f..(width - 34f))
                    assertTrue(item.y in 24f..(height - 24f))
                    assertEquals(item, layout.hit(item.x, item.y))
                }
            }
        }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PaperGesturesTest {
    private fun editor() = PaperEdit(ApplicationProvider.getApplicationContext()).apply {
        layoutParams = android.view.ViewGroup.LayoutParams(350, 440)
        val value = "一行\n二行\n三行\n四行\nselected text"
        load(value, value.length, value.indexOf('s'))
        fun exact(px: Int) = View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY)
        measure(exact(350), exact(440))
        layout(0, 0, 350, 440)
    }

    private var downAt = 0L
    private fun PaperEdit.touch(action: Int, x: Float, y: Float) {
        val now = SystemClock.uptimeMillis()
        if (action == MotionEvent.ACTION_DOWN) downAt = now
        val event = MotionEvent.obtain(downAt, now, action, x, y, 0)
        try {
            assertTrue(onTouchEvent(event))
        } finally {
            event.recycle()
        }
    }

    @Test fun secondHoldCommitsOnlyTheReleasedTargetAndKeepsDirectedSelection() {
        val view = editor()
        val actions = mutableListOf<String>()
        view.dragAction = { actions += it }
        val selection = view.selectionStart to view.selectionEnd
        val lines = checkNotNull(view.layout)
        val x = lines.getPrimaryHorizontal(view.selectionEnd + 4) + view.compoundPaddingLeft
        val y = lines.getLineBaseline(lines.getLineForOffset(view.selectionEnd)) + view.extendedPaddingTop - 3f
        val target = SelectionTargets(x, y, 350f, 440f, 1f).items.first()
        fun hold() {
            view.touch(MotionEvent.ACTION_DOWN, x, y)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ViewConfiguration.getLongPressTimeout() + 30L))
            view.touch(MotionEvent.ACTION_MOVE, target.x, target.y)
        }
        hold()
        view.touch(MotionEvent.ACTION_CANCEL, target.x, target.y)
        hold()
        view.touch(MotionEvent.ACTION_UP, x, y)
        hold()
        assertTrue(actions.isEmpty())
        view.touch(MotionEvent.ACTION_UP, target.x, target.y)
        assertEquals(listOf(target.id), actions)
        assertEquals(selection, view.selectionStart to view.selectionEnd)
    }

    @Test fun blankTapOptionAddsOnlyOneLineAndNeverAppliesToASwipe() {
        val view = editor()
        val original = view.text.toString()
        view.keyboardSwipe = {}
        fun tap() {
            view.touch(MotionEvent.ACTION_DOWN, 170f, 350f)
            view.touch(MotionEvent.ACTION_UP, 170f, 350f)
        }
        tap()
        assertEquals(original.length, view.selectionEnd)
        assertEquals(original, view.text.toString())
        view.configureInput(Preferences(tapEnd = true), markdown = false)
        view.touch(MotionEvent.ACTION_DOWN, 150f, 300f)
        view.touch(MotionEvent.ACTION_MOVE, 150f, 230f)
        view.touch(MotionEvent.ACTION_UP, 150f, 230f)
        assertEquals(original, view.text.toString())
        tap()
        assertEquals(original + "\n", view.text.toString())
    }

    @Test fun swipeOnBlankPaperIsBidirectionalAndPreservesSelection() {
        val view = editor()
        val selection = view.selectionStart to view.selectionEnd
        val requests = mutableListOf<Boolean>()
        view.keyboardSwipe = { requests += it }
        for (dy in listOf(-75f, 90f, -16f)) {
            view.touch(MotionEvent.ACTION_DOWN, 150f, 300f)
            view.touch(MotionEvent.ACTION_MOVE, 151f, 300f + dy)
            view.touch(MotionEvent.ACTION_UP, 151f, 300f + dy)
        }
        view.touch(MotionEvent.ACTION_DOWN, 150f, 300f)
        view.touch(MotionEvent.ACTION_MOVE, 150f, 230f)
        view.touch(MotionEvent.ACTION_CANCEL, 150f, 230f)
        assertEquals(listOf(true, false), requests)
        assertEquals(selection, view.selectionStart to view.selectionEnd)
    }
}
