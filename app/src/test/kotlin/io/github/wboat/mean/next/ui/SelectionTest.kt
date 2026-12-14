package io.github.wboat.mean.next.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextDecoration
import io.github.wboat.mean.next.store.Draft
import io.github.wboat.mean.next.store.Head
import io.github.wboat.mean.next.text.InkRange
import org.junit.Assert.*
import org.junit.Test

class SelectionTest {
    @Test fun searchCombinesWithFiltersAndKeepsHiddenChecksInExportOrder() {
        val all = listOf(Head("b", "星空", "夜色", 3L), Head("c", "同名", "rain", 2L), Head("a", "同名", "Rain", 1L))
        val privateIds = setOf("a", "b")
        assertSame(all, all.matchingDrafts("", DraftFilter.ALL, privateIds, null))
        val found = all.matchingDrafts("RAIN", DraftFilter.PRIVATE, privateIds, "c")
        assertEquals(listOf(all.last()), found)
        assertEquals(listOf(all[1]), all.matchingDrafts("同名", DraftFilter.CURRENT, privateIds, "c"))
        assertTrue(all.matchingDrafts("", DraftFilter.CURRENT, privateIds, null).isEmpty())
        val selected = DraftSelection().include(setOf("c")).invert(found.mapTo(hashSetOf()) { it.id })
        val request = requireNotNull(selected.beginExport(SelectionMode.TXT, all.map { it.id }))
        assertEquals(listOf("c", "a"), request.exportIds(SelectionMode.TXT, setOf("a", "b", "c")))
    }

    @Test fun longPressStartsSelectionAndRemovingTheLastCheckKeepsTheToolbar() {
        val initial = DraftSelection()
        assertFalse(initial.active)
        val first = initial.invert(setOf("a"))
        assertEquals(setOf("a"), first.ids)
        val empty = first.invert(setOf("a"))
        assertTrue(empty.active)
        assertTrue(empty.ids.isEmpty())
        assertNull(empty.beginExport(SelectionMode.TXT, listOf("a")))
        assertEquals(empty, DraftSelection.restore(empty.save()))
    }

    @Test fun selectAllAndInvertOperateOnVisibleIdsWithoutLosingEarlierSearches() {
        val previouslySelected = DraftSelection().include(listOf("hidden", "b"))
        val visible = setOf("a", "b", "c")
        val all = previouslySelected.include(visible)
        assertEquals(setOf("hidden", "a", "b", "c"), all.ids)
        assertEquals(all, all.include(visible))
        assertEquals(setOf("hidden"), all.invert(visible).ids)
        assertEquals(setOf("hidden", "a", "c"), previouslySelected.invert(visible).ids)
        assertEquals(previouslySelected, previouslySelected.invert(visible).invert(visible))
        assertEquals(previouslySelected, previouslySelected.invert(emptySet()))
    }

    @Test fun pickerFreezesFullListOrderAndFormatThroughRecreation() {
        val picked = DraftSelection().include(listOf("b", "a", "hidden"))
        val order = listOf("hidden", "a", "unselected", "b")
        val request = requireNotNull(picked.beginExport(SelectionMode.MARKDOWN, order))
        val restored = DraftSelection.restore(request.save())
        assertTrue(restored.pending)
        assertSame(restored, restored.invert(setOf("b")))
        assertSame(restored, restored.include(listOf("new")))
        assertNull(restored.beginExport(SelectionMode.TXT, order))
        assertNull(restored.exportIds(SelectionMode.TXT, order.toSet()))
        assertNull(restored.exportIds(SelectionMode.MARKDOWN, setOf("b", "a")))
        assertEquals(listOf("hidden", "a", "b"), restored.exportIds(SelectionMode.MARKDOWN, order.reversed().toSet()))
    }

    @Test fun completingOrCancellingPickerRetainsChecksButCannotReplayTheRequest() {
        val picked = DraftSelection().include(listOf("a", "b"))
        assertNull(picked.beginExport(SelectionMode.TXT, listOf("a")))
        val pending = requireNotNull(picked.beginExport(SelectionMode.TXT, listOf("a", "b")))
        assertEquals(listOf("a", "b"), pending.exportIds(SelectionMode.TXT, picked.ids))
        val finished = pending.finishExport()
        assertEquals(picked, finished)
        assertNull(finished.exportIds(SelectionMode.TXT, picked.ids))
        assertFalse(DraftSelection().active)
    }

    @Test fun invalidSnapshotsNeverBecomeAnExportRequest() {
        for (record in listOf(emptyList(), listOf("OLD", "a"), listOf("TXT"), listOf("TXT", ""),
            listOf("MARKDOWN", "a", "a"), listOf("OFF", "a"))) {
            assertEquals(DraftSelection(), DraftSelection.restore(record))
        }
    }

    @Test fun previewClipsAiInkToEachUtf16SectionWithoutChangingTheText() {
        val draft = Draft("a", "甲🌙乙丙丁", 0, 0, 1L, ink = listOf(InkRange(1, 5)))
        val first = previewText(draft, 0 until 3, Color.Blue)
        val second = previewText(draft, 3 until 6, Color.Blue)
        assertEquals(draft.text, first.text + second.text)
        assertEquals(1 to 3, first.spanStyles.single().let { it.start to it.end })
        assertEquals(0 to 2, second.spanStyles.single().let { it.start to it.end })
        assertEquals(Color.Blue, second.spanStyles.single().item.color)
        assertEquals(TextDecoration.Underline, first.spanStyles.single().item.textDecoration)
        val unlined = previewText(draft, 0 until 3, Color.Blue, underline = false)
        assertEquals(Color.Blue, unlined.spanStyles.single().item.color)
        assertNull(unlined.spanStyles.single().item.textDecoration)
        assertTrue(previewText(draft, 5 until 6, Color.Blue).spanStyles.isEmpty())
    }
}
