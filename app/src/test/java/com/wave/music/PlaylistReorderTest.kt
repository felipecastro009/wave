package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class PlaylistReorderTest {
    private val list = listOf("a", "b", "c", "d")

    @Test fun movedShiftsItemDownAndUp() {
        assertEquals(listOf("b", "c", "a", "d"), list.moved(0, 2))
        assertEquals(listOf("a", "d", "b", "c"), list.moved(3, 1))
    }

    @Test fun movedIgnoresNoOpAndOutOfRange() {
        assertSame(list, list.moved(1, 1))
        assertSame(list, list.moved(-1, 2))
        assertSame(list, list.moved(0, 4))
    }

    @Test fun dragBelowOneRowOnlyAccumulatesDistance() {
        assertEquals(DragStep(1, 40f), dragReorderStep(40f, 100, 1, 0, 3))
    }

    @Test fun dragCrossingRowsMovesIndexAndKeepsRemainder() {
        assertEquals(DragStep(2, 20f), dragReorderStep(120f, 100, 1, 0, 3))
        assertEquals(DragStep(1, -70f), dragReorderStep(-170f, 100, 2, 0, 3))
    }

    @Test fun dragIsClampedAtFirstAndLastRow() {
        assertEquals(DragStep(0, 0f), dragReorderStep(-500f, 100, 1, 0, 3))
        assertEquals(DragStep(3, 0f), dragReorderStep(500f, 100, 1, 0, 3))
    }

    @Test fun dragWithUnknownRowHeightIsInert() {
        assertEquals(DragStep(2, 80f), dragReorderStep(80f, 0, 2, 0, 3))
    }
}
