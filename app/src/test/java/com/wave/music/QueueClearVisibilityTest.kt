package com.wave.music

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QueueClearVisibilityTest {
    @Test fun clearQueueIsLimitedToTheCurrentQueueWithUpcomingItems() {
        assertTrue(showClearQueueAction("Fila atual", hasUpcoming = true))
        assertFalse(showClearQueueAction("Fila atual", hasUpcoming = false))
        assertFalse(showClearQueueAction("Histórico", hasUpcoming = true))
        assertFalse(showClearQueueAction("Recomendações", hasUpcoming = true))
    }
}
