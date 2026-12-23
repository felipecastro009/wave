package com.wave.music

import java.io.File
import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every surface that shows the Wave mark carries the launcher artwork. The adaptive foreground
 * (`ic_wave_foreground`) is the master: three overlapping layers, each one a pair of ellipses.
 * The monochrome icon, the in-app mark and the native splash symbol are derived from it, and a
 * derived mark that drifts from the master stops looking like the icon the user taps.
 *
 * The marks are read as resources instead of rendered, so the comparison is on the same numbers
 * the platform drawing uses.
 */
class LauncherMarkTest {
    @Test fun theLauncherForegroundIsThreeLayersOfTwoEllipses() {
        val xml = drawable("ic_wave_foreground")
        assertEquals(3, paths(xml).size)
        assertEquals(6, ellipses(xml).size)
        assertEquals(listOf("#00B4FF", "#0055FF", "#1842C8"), paths(xml).map { it.color })
    }

    @Test fun everyDerivedMarkCarriesTheLauncherEllipses() {
        val master = ellipses(drawable("ic_wave_foreground"))
        listOf(
            "ic_wave_monochrome",
            "ic_wave_mark",
            "ic_wave_notification",
            "ic_wave_start_symbol",
        ).forEach { name ->
            val derived = ellipses(drawable(name))
            assertEquals("$name must carry the six launcher ellipses", master.size, derived.size)
            master.forEachIndexed { index, expected ->
                val actual = derived[index]
                assertEquals("$name ellipse $index cx", expected.cx, actual.cx, .0001f)
                assertEquals("$name ellipse $index cy", expected.cy, actual.cy, .0001f)
                assertEquals("$name ellipse $index rx", expected.rx, actual.rx, .0001f)
                assertEquals("$name ellipse $index ry", expected.ry, actual.ry, .0001f)
            }
        }
    }

    @Test fun theInAppMarkPaintsTheThreeLauncherLayers() {
        val xml = drawable("ic_wave_mark")
        assertEquals(listOf("#00B4FF", "#0055FF", "#1842C8"), paths(xml).map { it.color })
        assertEquals(70f, groupScale(xml), .001f)
        assertEquals(54f, groupTranslate(xml), .001f)
    }

    @Test fun theInAppMarkFitsTheRoundedTile() {
        // 83 dp of width inside the 108 dp tile: the mark keeps the optical weight the ribbon
        // mark had and still leaves a real margin to the rounded border.
        val reach = reachInDp(drawable("ic_wave_mark"))
        assertEquals(41.67f, reach, .1f)
        assertTrue("the mark must stay clear of the tile border", reach <= 48f)
        assertTrue("the mark must not shrink into a dot", reach >= 40f)
    }

    @Test fun theNotificationIsOneWhiteSilhouetteInsideTheSlot() {
        // The status bar tints what it finds and shows nothing else: one colour, no shading, and
        // 22 dp of the 24 dp slot, which is the widest the artwork can go and still be drawn whole.
        val xml = drawable("ic_wave_notification")
        assertEquals(3, paths(xml).size)
        assertEquals(setOf("#FFFFFFFF"), paths(xml).map { it.color }.toSet())
        val reach = reachInDp(xml)
        assertEquals(11.01f, reach, .1f)
        assertTrue("the silhouette must not be cropped by the slot", reach <= 11.5f)
        assertTrue("the silhouette must not shrink into a dot", reach >= 10f)
    }

    @Test fun noMarkDrawsAHandTunedCurve() {
        // The retired three-ribbon identity was a chain of hand-fitted cubic segments. Any mark
        // that still carries one has not been migrated to the launcher artwork.
        listOf(
            "ic_wave_foreground",
            "ic_wave_monochrome",
            "ic_wave_mark",
            "ic_wave_notification",
            "ic_wave_start_symbol",
        ).forEach { name ->
            paths(drawable(name)).forEach { path ->
                assertFalse("$name still carries a cubic segment", path.data.contains(" C "))
            }
        }
    }

    private fun drawable(name: String) = File("src/main/res/drawable/$name.xml").readText()

    private fun groupScale(xml: String) =
        Regex("""android:scaleX="([-\d.]+)"""").find(xml)!!.groupValues[1].toFloat()

    private fun groupTranslate(xml: String) =
        Regex("""android:translateX="([-\d.]+)"""").find(xml)!!.groupValues[1].toFloat()

    /** Furthest visible point of the drawing from its own centre, in viewport units. */
    private fun reachInDp(xml: String): Float {
        val scale = groupScale(xml)
        return ellipses(xml).maxOf { ellipse -> ellipse.furthestFromCentre() } * scale
    }

    private fun WaveIconEllipse.furthestFromCentre(): Float {
        var furthest = 0f
        for (step in 0 until 720) {
            val angle = step * (Math.PI / 360.0)
            val dx = (cx + rx * cos(angle)).toFloat()
            val dy = (cy + ry * sin(angle)).toFloat()
            val distance = kotlin.math.sqrt(dx * dx + dy * dy)
            if (distance > furthest) furthest = distance
        }
        return furthest
    }

    private class MarkPath(val color: String, val data: String)

    private fun paths(xml: String): List<MarkPath> =
        Regex("""<path([^>]*?)/>""").findAll(xml).map { match ->
            val body = match.groupValues[1]
            MarkPath(
                color = Regex("""android:fillColor="([^"]+)"""").find(body)!!.groupValues[1],
                data = Regex("""android:pathData="([^"]+)"""").find(body)!!.groupValues[1]
            )
        }.toList()

    private fun ellipses(xml: String): List<WaveIconEllipse> = paths(xml).flatMap { path ->
        Regex("""M (-?[\d.]+),(-?[\d.]+) a ([-\d.]+),([-\d.]+) 0 1,0 ([-\d.]+),0""")
            .findAll(path.data).map { match ->
                val (x, y, rx, ry, dx) = match.destructured
                WaveIconEllipse(
                    cx = x.toFloat() + dx.toFloat() / 2f,
                    cy = y.toFloat(),
                    rx = rx.toFloat(),
                    ry = ry.toFloat()
                )
            }.toList()
    }
}
