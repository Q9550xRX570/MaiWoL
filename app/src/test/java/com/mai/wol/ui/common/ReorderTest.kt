package com.mai.wol.ui.common

import org.junit.Assert.assertEquals
import org.junit.Test

class ReorderTest {

    @Test
    fun itemMovesWhenItPassesTheMiddleOfItsNeighbour() {
        // 100 tall at 200, between a 60 tall item at 130 and a 300 tall one at 310.
        fun step(start: Float) = reorderStep(start, 100, 130, 60, 310, 300)
        assertEquals(0, step(200f))
        assertEquals(0, step(350f))
        assertEquals(1, step(361f))
        assertEquals(0, step(161f))
        assertEquals(-1, step(159f))
        assertEquals(0, reorderStep(-500f, 100, null, 0, 310, 300))
    }

    @Test
    fun itemDoesNotJumpBackAfterMoving() {
        // Right after passing the 300 tall item, that one sits at 200 and the dragged item at 510.
        assertEquals(0, reorderStep(361f, 100, 200, 300, null, 0))
    }

    @Test
    fun moveSkipsItemsThatAreFilteredOut() {
        assertEquals(listOf("x", "b", "a", "c"), listOf("a", "x", "b", "c").moved("a", "b"))
        assertEquals(listOf("b", "a", "x", "c"), listOf("a", "x", "b", "c").moved("b", "a"))
        assertEquals(listOf("a"), listOf("a").moved("a", "gone"))
    }
}
