package com.wave.music

import androidx.compose.ui.geometry.Rect
import org.junit.Assert.*
import org.junit.Test

class PlayerControlsGeometryTest {
    // Referência em px com densidade 1: tela de 412 × 915, mini player acima da navegação.
    private val orbitalFace = Rect(294f, 780f, 334f, 820f)
    private val sculptedFace = Rect(150f, 820f, 262f, 899.5f)
    private val sculptedNext = Rect(266f, 828f, 378f, 891.8f)
    private val gap = 4f
    // Área dos controles: largura da tela menos o padding horizontal de 20 do player.
    private val area = Rect(20f, 0f, 392f, 915f)

    private fun overlapArea(a: Rect, b: Rect): Float =
        maxOf(0f, minOf(a.right, b.right) - maxOf(a.left, b.left)) *
            maxOf(0f, minOf(a.bottom, b.bottom) - maxOf(a.top, b.top))

    private val sweep = (0..100).map { it / 100f }

    @Test fun playPauseAndNextNeverIntersectAtKeyFractions() {
        for (p in listOf(0f, .25f, .5f, .75f, 1f)) {
            val c = orbitalControls(p, orbitalFace, sculptedFace, sculptedNext, gap, area)
            assertEquals("área em $p", 0f, overlapArea(c.primary, c.next), 0f)
        }
    }

    @Test fun playPauseAndNextNeverIntersectAcrossTheSweep() {
        for (p in sweep) {
            val c = orbitalControls(p, orbitalFace, sculptedFace, sculptedNext, gap, area)
            assertEquals("área em $p", 0f, overlapArea(c.primary, c.next), 0f)
            assertTrue("distância mínima em $p", c.next.left - c.primary.right >= gap - 1e-3f)
        }
    }

    @Test fun mirroredLayoutAlsoKeepsZeroArea() {
        val width = 412f
        fun Rect.mirror() = Rect(width - right, top, width - left, bottom)
        for (p in sweep) {
            val c = orbitalControls(p, orbitalFace.mirror(), sculptedFace.mirror(), sculptedNext.mirror(), gap, area.mirror())
            assertEquals("área RTL em $p", 0f, overlapArea(c.primary, c.next), 0f)
        }
    }

    @Test fun nextNeverLeavesTheControlsArea() {
        for (p in sweep) {
            val next = orbitalControls(p, orbitalFace, sculptedFace, sculptedNext, gap, area).next
            assertTrue("Próxima sai da área em $p", next.right <= area.right + 1e-3f)
            assertTrue("largura negativa em $p", next.width >= 0f)
        }
    }

    @Test fun endpointsPreserveOrbitalAndSculpted() {
        val start = orbitalControls(0f, orbitalFace, sculptedFace, sculptedNext, gap, area)
        val end = orbitalControls(1f, orbitalFace, sculptedFace, sculptedNext, gap, area)
        assertEquals(orbitalFace, start.primary)
        assertEquals(sculptedFace, end.primary)
        assertEquals(sculptedNext, end.next)
    }

    @Test fun nextMovesContinuously() {
        var previous = orbitalControls(0f, orbitalFace, sculptedFace, sculptedNext, gap, area).next.left
        for (p in sweep.drop(1)) {
            val left = orbitalControls(p, orbitalFace, sculptedFace, sculptedNext, gap, area).next.left
            assertTrue("salto em $p", kotlin.math.abs(left - previous) <= 3f)
            previous = left
        }
    }

    @Test fun titleKeepsMinimumGapFromMovingCover() {
        val miniCover = Rect(26f, 778f, 74f, 826f)
        val fullCover = Rect(16f, 150f, 396f, 532f)
        val miniTitle = Rect(86f, 784f, 280f, 820f)
        val fullTitle = Rect(20f, 546f, 340f, 640f)
        val titleGap = 8f
        for (p in sweep) {
            val cover = interpolateBounds(miniCover, fullCover, p)
            val origin = titleOrigin(p, interpolateBounds(miniTitle, fullTitle, p), cover, titleGap)
            val clear = origin.x >= cover.right + titleGap - 1e-3f || origin.y >= cover.bottom + titleGap - 1e-3f
            assertTrue("título encosta na capa em $p", clear)
        }
        val end = titleOrigin(1f, fullTitle, fullCover, titleGap)
        assertEquals(fullTitle.left, end.x, 1e-3f)
        assertEquals(fullTitle.top, end.y, 1e-3f)
    }
}
