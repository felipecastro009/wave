package com.wave.music

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MotionPerformanceTest {
    private val shrinkMs = floatArrayOf(0f, 40f, 80f, 120f, 160f)
    private val shrinkValue = floatArrayOf(0f, .54f, .72f, .87f, 1f)
    private val descentMs = floatArrayOf(160f, 200f, 240f, 280f, 320f, 360f)
    private val descentValue = floatArrayOf(0f, .16f, .45f, .75f, .94f, 1f)
    private val reopenMs = floatArrayOf(0f, 150f, 250f, 350f)
    private val reopenClock = floatArrayOf(360f, 160f, 35f, 0f)

    @Test fun precomputedConstantCurvesKeepTheSameValuesAsTheGeneralEvaluator() {
        for (t in 0..360) {
            val progress = t / 360f
            assertEquals(
                keyframeValue(progress * MiniMorphDurationMs, shrinkMs, shrinkValue),
                miniShrinkProgress(progress),
                0f
            )
            assertEquals(
                keyframeValue(progress * MiniMorphDurationMs, descentMs, descentValue),
                miniDescentProgress(progress),
                0f
            )
        }
        for (ms in 0..350) {
            assertEquals(
                keyframeValue(ms.toFloat(), reopenMs, reopenClock) / MiniMorphDurationMs,
                miniReopenProgress(ms.toFloat()),
                0f
            )
        }
    }

    @Test fun hotKeyframeEvaluatorDoesNotAllocateCoefficientArrays() {
        val source = File("src/main/java/com/wave/music/MiniCollapse.kt").readText()
        val body = source.substring(
            source.indexOf("internal fun keyframeValue("),
            source.indexOf("private fun keyframeSlope(")
        )
        assertFalse(body.contains("FloatArray("))
        assertTrue(source.contains("ShrinkCurve.value"))
        assertTrue(source.contains("DescentCurve.value"))
        assertTrue(source.contains("ReopenCurve.value"))
    }

    @Test fun hiddenMiniIsNotMeasuredAfterTheContentFade() {
        val source = File("src/main/java/com/wave/music/MiniMorph.kt").readText()
        assertTrue(source.contains("if (frame.miniAlpha > 0f) {"))
        val measureStart = source.indexOf("val miniPlaceable = if (frame.miniAlpha > 0f)")
        val measureEnd = source.indexOf("} else {", measureStart)
        assertTrue(measureStart >= 0 && measureEnd > measureStart)
        val measureBlock = source.substring(measureStart, measureEnd)
        assertTrue(measureBlock.contains("find(\"mini\")?.measure("))
        assertTrue(measureBlock.contains("Constraints.fixed"))
        assertTrue(source.contains("if (frame.miniAlpha > 0f) miniPlaceable?.placeWithLayer"))
    }
}
