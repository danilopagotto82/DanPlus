package com.nuvio.tv.ui.screens.home

import com.nuvio.tv.ui.screens.settings.OrderDraft
import org.junit.Assert.assertEquals
import org.junit.Test

class HomeVisualOrderTest {
    @Test fun moveWholeVisibleRowAcrossHiddenRowsAndRestoreBaseline() {
        val original = listOf("a", "hidden", "b", "c")
        val draft = OrderDraft(1 to 9L, original)
        val visible = setOf("a", "b", "c")
        val moved = moveVisibleHomeRow(draft, "b", visible, -1)
        assertEquals(listOf("b", "a", "hidden", "c"), moved.keys)
        assertEquals(listOf("b", "a", "c"), moved.keys.filter { it in visible })
        assertEquals(original, moved.baseline)
        assertEquals(original, draft.keys)
        assertEquals(draft.owner, moved.owner)
        val down = moveVisibleHomeRow(moved, "b", visible, 1)
        assertEquals(listOf("a", "b", "c"), down.keys.filter { it in visible })
        assertEquals(original.toSet(), down.keys.toSet())
        assertEquals(original, OrderDraft(draft.owner, draft.baseline).keys)
    }

    @Test fun boundariesInvalidKeysAndDirectionsDoNotChangeDraft() {
        val draft = OrderDraft(2 to 4L, listOf("a", "hidden", "b"))
        val visible = setOf("a", "b")
        assertEquals(draft, moveVisibleHomeRow(draft, "a", visible, -1))
        assertEquals(draft, moveVisibleHomeRow(draft, "b", visible, 1))
        assertEquals(draft, moveVisibleHomeRow(draft, "hidden", visible, 1))
        assertEquals(draft, moveVisibleHomeRow(draft, "missing", visible, -1))
        assertEquals(draft, moveVisibleHomeRow(draft, "a", visible, 0))
    }
}
