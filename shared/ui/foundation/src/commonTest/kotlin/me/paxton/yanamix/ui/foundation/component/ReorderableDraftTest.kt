package me.paxton.yanamix.ui.foundation.component

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ReorderableDraftTest {
    @Test
    fun moveStepMovesItemAndCommitsUpdatedOrder() {
        val draft = ReorderableDraft(listOf("a", "b", "c")) { it }
        val commits = mutableListOf<List<String>>()

        assertTrue(draft.moveStep(fromIndex = 0, delta = 1) { commits += it })
        assertEquals(listOf("b", "a", "c"), draft.items)
        assertEquals(listOf(listOf("b", "a", "c")), commits)

        assertTrue(draft.moveStep(fromIndex = 2, delta = -1) { commits += it })
        assertEquals(listOf("b", "c", "a"), draft.items)
        assertEquals(listOf(listOf("b", "a", "c"), listOf("b", "c", "a")), commits)
    }

    @Test
    fun moveStepRejectsBoundaryOutOfBoundsAndZeroDeltaWithoutCommitting() {
        val draft = ReorderableDraft(listOf("a", "b")) { it }
        val commits = mutableListOf<List<String>>()

        assertFalse(draft.moveStep(fromIndex = 0, delta = -1) { commits += it })
        assertFalse(draft.moveStep(fromIndex = 1, delta = 1) { commits += it })
        assertFalse(draft.moveStep(fromIndex = 0, delta = 0) { commits += it })
        assertFalse(draft.moveStep(fromIndex = -1, delta = 1) { commits += it })
        assertFalse(draft.moveStep(fromIndex = 2, delta = -1) { commits += it })

        assertEquals(listOf("a", "b"), draft.items)
        assertEquals(emptyList(), commits)
    }

    @Test
    fun moveStepIsNoOpWhileDragging() {
        val draft = ReorderableDraft(listOf("a", "b", "c")) { it }
        val commits = mutableListOf<List<String>>()
        draft.onDragStarted()

        assertFalse(draft.moveStep(fromIndex = 0, delta = 1) { commits += it })
        assertEquals(listOf("a", "b", "c"), draft.items)
        assertEquals(emptyList(), commits)
    }
}
