package com.mai.wol.data

import org.junit.Assert.assertEquals
import org.junit.Test

class SavedOrderTest {

    private fun sort(order: List<Long>, newFirst: Boolean = false) =
        SavedOrder.sort(listOf(1L, 2L, 3L, 4L), order, newFirst) { it }

    @Test
    fun savedItemsComeInTheirOrderAndNewOnesKeepTheirs() {
        assertEquals(listOf(1L, 2L, 3L, 4L), sort(emptyList()))
        assertEquals(listOf(3L, 1L, 2L, 4L), sort(listOf(3, 99, 1)))
        assertEquals(listOf(2L, 4L, 3L, 1L), sort(listOf(3, 1), newFirst = true))
    }

    @Test
    fun orderingOneDeviceLeavesOtherSchedulesInPlace() {
        assertEquals(listOf(5L, 1L, 4L, 2L), SavedOrder.merge(listOf(4, 1, 5, 2), listOf(5, 4)))
    }

    @Test
    fun orderSurvivesStorage() {
        assertEquals(listOf(3L, 1L), SavedOrder.parse(SavedOrder.format(listOf(3, 1))))
        assertEquals(emptyList<Long>(), SavedOrder.parse(null))
        assertEquals(listOf(7L), SavedOrder.parse("x,7,"))
    }
}
