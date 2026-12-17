package com.wave.music

import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Test

/** V15-12 (KI-003): Fila e Letras recebem o backdrop localizado inferior da Opção F sob os controles em fluxo. */
class LowerBackdropTest {
    @Test fun inFlowControlsEnableBackdropWithoutFloatingFooter() =
        assertTrue(lowerBackdropActive(120f, canScrollForward = true, floatingHeight = 0.dp, lowerControls = 8.dp))

    @Test fun floatingFooterStillEnablesBackdrop() =
        assertTrue(lowerBackdropActive(120f, canScrollForward = true, floatingHeight = 64.dp, lowerControls = 0.dp))

    @Test fun noFooterAndNoControlsKeepsBackdropOff() =
        assertFalse(lowerBackdropActive(120f, canScrollForward = true, floatingHeight = 0.dp, lowerControls = 0.dp))

    @Test fun endOfListKeepsBackdropOff() =
        assertFalse(lowerBackdropActive(120f, canScrollForward = false, floatingHeight = 64.dp, lowerControls = 8.dp))

    @Test fun keyboardOrOffModeCollapseHeightAndKeepBackdropOff() =
        assertFalse(lowerBackdropActive(0f, canScrollForward = true, floatingHeight = 64.dp, lowerControls = 8.dp))
}
