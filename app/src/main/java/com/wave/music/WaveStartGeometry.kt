package com.wave.music

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * One ellipse of the launcher artwork, in the icon's own normalized units.
 *
 * The Sheet icon is not three waves: it is three overlapping layers, and each layer is a pair of
 * ellipses. Keeping that construction in the data (instead of baked path data) is what lets the
 * cold start open the artwork itself.
 */
internal data class WaveIconEllipse(val cx: Float, val cy: Float, val rx: Float, val ry: Float)

/**
 * One layer of the launcher artwork plus where it lands once the wave exists.
 *
 * @param rxFactor horizontal radius of the finished band, in slots.
 * @param ryFactor band thickness, in bands.
 * @param offsetFactor distance of the band centre below the waterline, in bands.
 */
internal data class WaveIconLayer(
    val ellipseA: WaveIconEllipse,
    val ellipseB: WaveIconEllipse,
    val rxFactor: Float,
    val ryFactor: Float,
    val offsetFactor: Float
) {
    fun ellipse(index: Int): WaveIconEllipse = if (index and 1 == 0) ellipseA else ellipseB
}

/**
 * Timeline and screen mapping for the cold-start opening.
 *
 * The first Compose frame repeats the native splash vector exactly: same paper, same ellipse
 * pairs, same size and centre. Nothing is drawn from the system-held static frame, so the hand-off
 * has no jump. From there each pair slides apart and flattens, the pairs multiply along the width
 * into bands, and the deep layer fills below the wave until it rolls off and the paper dissolves
 * on the already-composed Home.
 */
internal object WaveStartGeometry {
    /** Visible width of the artwork, matching the native splash vector. */
    const val SymbolWidthDp = 150f

    /** Width of the artwork in its own normalized units (-.5952 to .5952). */
    const val IconWidthUnits = 1.1904f

    /** Diameter of the Android 12+ splash mask the native vector has to fit. */
    const val SafeCircleDp = 192f

    /** Ellipses per layer once the band exists. Two read as a blob, twelve as a smooth band. */
    const val EllipsesPerRow = 12

    /** The layer that becomes the water below the wave. */
    const val DeepLayer = 2

    // Timeline, normalized over SplashWindowMs.
    const val BreathEnd = .08f
    const val OpenStart = .10f
    const val OpenEnd = .42f
    const val BandStart = .16f
    const val BandEnd = .48f
    const val FanEnd = .33f
    const val DeepStart = .34f
    const val DeepEnd = .58f
    const val RingStart = .42f
    const val RingEnd = .74f
    const val DescentStart = .58f
    const val DescentEnd = .92f
    const val RevealEnd = .92f

    // Wave shape, as fractions of the draw size.
    const val BandThicknessFraction = .055f
    const val BandThicknessWidthFraction = .115f
    const val AmplitudeFraction = .075f
    const val AmplitudeWidthFraction = .10f
    const val OverscanFraction = .12f
    const val FusionBaseFraction = .46f
    const val ExitBaseFraction = 1.16f
    const val WavePhaseStart = .5f
    const val WavePhaseTravel = .28f
    /** Depth of the water below the wave, as a fraction of the height. */
    const val DeepDepthFraction = .256f
    /** How far the layers fan apart while they are still fat and must not overlap. */
    const val FanSpread = 1.8f

    /** The launcher artwork, in drawing order: crest, body, deep. */
    val layers: List<WaveIconLayer> = listOf(
        WaveIconLayer(
            ellipseA = WaveIconEllipse(-.1024f, -.2176f, .3584f, .2816f),
            ellipseB = WaveIconEllipse(.2176f, -.1664f, .2688f, .2816f),
            rxFactor = 2.2f,
            ryFactor = .62f,
            offsetFactor = .5f
        ),
        WaveIconLayer(
            ellipseA = WaveIconEllipse(-.1280f, -.0064f, .4672f, .3840f),
            ellipseB = WaveIconEllipse(.2240f, .0000f, .3712f, .3392f),
            rxFactor = 2.2f,
            ryFactor = .66f,
            offsetFactor = 1.5f
        ),
        WaveIconLayer(
            ellipseA = WaveIconEllipse(-.1024f, .1344f, .4032f, .3456f),
            ellipseB = WaveIconEllipse(.1472f, .1536f, .3584f, .3392f),
            rxFactor = 2.4f,
            ryFactor = 1f,
            offsetFactor = 2f
        )
    )

    private fun within(t: Float, start: Float, end: Float): Float =
        ((t - start) / (end - start)).coerceIn(0f, 1f)

    private fun eased(progress: Float): Float = MotionSystem.easeInOut.transform(progress)

    /** The whole mass compresses once before the gesture: the icon "loads". */
    fun breath(t: Float): Float {
        val time = t.coerceIn(0f, 1f)
        // sin(pi) is not exactly zero in Float; the envelope must never dip below rest.
        return maxOf(
            0f,
            sin(PI.toFloat() * within(time, 0f, BreathEnd)) *
                (1f - within(time, OpenStart, OpenEnd))
        )
    }

    fun openProgress(t: Float): Float = eased(within(t.coerceIn(0f, 1f), OpenStart, OpenEnd))

    fun bandProgress(t: Float): Float = eased(within(t.coerceIn(0f, 1f), BandStart, BandEnd))

    fun deepProgress(t: Float): Float = eased(within(t.coerceIn(0f, 1f), DeepStart, DeepEnd))

    /** Signed spread of the layers around their band position; zero at both ends. */
    fun fanOffset(t: Float): Float =
        sin(PI.toFloat() * within(t.coerceIn(0f, 1f), 0f, FanEnd)) * FanSpread

    fun waveDescent(t: Float): Float = eased(within(t.coerceIn(0f, 1f), DescentStart, DescentEnd))

    /** Fraction of the single-ellipse pulse that has expanded, for ring [index]. */
    fun ringProgress(t: Float, index: Int): Float =
        within(t.coerceIn(0f, 1f), RingStart + .06f * index, RingEnd)

    fun bandThickness(height: Float, width: Float): Float =
        min(height * BandThicknessFraction, width * BandThicknessWidthFraction)

    fun waveAmplitude(height: Float, width: Float): Float =
        min(height * AmplitudeFraction, width * AmplitudeWidthFraction)

    fun waveOverscan(width: Float): Float = width * OverscanFraction

    fun waveBase(height: Float, t: Float): Float =
        height * (FusionBaseFraction +
            (ExitBaseFraction - FusionBaseFraction) * waveDescent(t))

    fun wavePhase(t: Float): Float = WavePhaseStart + WavePhaseTravel * waveDescent(t)

    /**
     * Centre of a finished band, in px below the waterline.
     *
     * The deep layer passes its own radius so the sum puts its top edge exactly at two bands: the
     * waterline stays continuous while the water fills downward.
     */
    fun bandCenter(row: Int, band: Float, radius: Float = 0f): Float =
        if (row == DeepLayer) band * 2f + radius else band * layers[row].offsetFactor

    /** Waterline at a screen x, with y increasing downward. */
    fun waveTop(height: Float, width: Float, x: Float, t: Float): Float {
        if (width <= 0f) return waveBase(height, t)
        val phase = wavePhase(t)
        return waveBase(height, t) -
            waveAmplitude(height, width) * cos(2f * PI.toFloat() * (x / width - phase))
    }

    /** Paper is opaque until the wave starts to leave, then gives way to the composed Home. */
    fun paperAlpha(t: Float): Float =
        1f - MotionSystem.easeOut.transform(within(t.coerceIn(0f, 1f), DescentStart, RevealEnd))

    /** True once the lowest point of the finished wave is already off the bottom edge. */
    fun finalWaveIsClear(height: Float, width: Float): Boolean {
        val band = bandThickness(height, width)
        val bottomOfDeep = waveBase(height, 1f) +
            band * 2f + height * DeepDepthFraction +
            min(height * DeepDepthFraction, waveAmplitude(height, width))
        return bottomOfDeep > height
    }

    /** Furthest visible point of the artwork from its centre, as the native mask measures it. */
    fun symbolMaxRadiusDp(samples: Int = 180): Float {
        val k = SymbolWidthDp / IconWidthUnits
        var radius = 0f
        for (layer in layers) {
            for (index in 0..1) {
                val ellipse = layer.ellipse(index)
                for (i in 0 until samples) {
                    val angle = 2f * PI.toFloat() * i / samples
                    val x = ellipse.cx + ellipse.rx * cos(angle)
                    val y = ellipse.cy + ellipse.ry * sin(angle)
                    radius = maxOf(radius, hypot(x, y) * k)
                }
            }
        }
        return radius
    }
}

/**
 * Draws the opening from the launcher geometry.
 *
 * Every frame is [WaveStartGeometry.EllipsesPerRow] times three `drawOval` calls on interpolated
 * centre and radii: no path is rebuilt, no allocation grows with the animation, and the shapes
 * never need a curve-morphology pass. At [progress] zero the ellipses are the icon's own vector.
 */
internal class WaveStartRenderer {
    fun draw(
        scope: DrawScope,
        progress: Float,
        full: Boolean,
        symbolWidthPx: Float,
        colors: List<Color>
    ) {
        val width = scope.size.width
        val height = scope.size.height
        if (width <= 0f || height <= 0f || symbolWidthPx <= 0f) return
        val t = progress.coerceIn(0f, 1f)
        val open = if (full) WaveStartGeometry.openProgress(t) else 0f
        val bandK = if (full) WaveStartGeometry.bandProgress(t) else 0f
        val deepK = if (full) WaveStartGeometry.deepProgress(t) else 0f
        val fan = if (full) WaveStartGeometry.fanOffset(t) else 0f
        val breath = WaveStartGeometry.breath(t)
        val ripple = if (full) sin(PI.toFloat() *
            ((t - WaveStartGeometry.OpenStart) /
                (WaveStartGeometry.OpenEnd - WaveStartGeometry.OpenStart)).coerceIn(0f, 1f)) * 7f
        else 0f
        val band = WaveStartGeometry.bandThickness(height, width)
        val overscan = WaveStartGeometry.waveOverscan(width)
        val slot = (width + 2f * overscan) / WaveStartGeometry.EllipsesPerRow
        val unit = symbolWidthPx / WaveStartGeometry.IconWidthUnits
        val squash = 1f - .035f * breath
        val squeeze = 1f - .05f * breath
        val centerX = width / 2f
        val centerY = height / 2f
        val waterline = { x: Float -> WaveStartGeometry.waveTop(height, width, x, t) }

        for (row in WaveStartGeometry.layers.indices) {
            val layer = WaveStartGeometry.layers[row]
            val color = colors.getOrNull(row) ?: continue
            // The crest leads, the deep layer trails: the wave reads from the top down.
            val lag = .06f * row
            val rowOpen = MotionSystem.easeInOut.transform(
                ((open - lag) / (1f - lag)).coerceIn(0f, 1f)
            )
            val rowBand = MotionSystem.easeInOut.transform(
                ((bandK - lag) / (1f - lag)).coerceIn(0f, 1f)
            )
            val rowDeep = if (row == WaveStartGeometry.DeepLayer) deepK else 0f
            val driftPhase = sin(2f * PI.toFloat() * (open * 1.15f + row * .17f))
            val driftY = ripple * .5f * cos(PI.toFloat() * row * .6f)
            for (index in 0 until WaveStartGeometry.EllipsesPerRow) {
                val ellipse = layer.ellipse(index)
                val restX = centerX + ellipse.cx * unit * squeeze + ripple * driftPhase
                val restY = centerY + ellipse.cy * unit * squash + driftY
                val restRx = ellipse.rx * unit * squeeze
                val restRy = ellipse.ry * unit * squash

                val waveX = -overscan + slot * (index + .5f)
                val thinRy = lerp(restRy, band * layer.ryFactor, rowBand)
                // The deep layer's top edge stays pinned at two bands while the water fills down.
                val ry = if (row == WaveStartGeometry.DeepLayer) {
                    lerp(thinRy, height * WaveStartGeometry.DeepDepthFraction, rowDeep)
                } else {
                    thinRy
                }
                val offset = WaveStartGeometry.bandCenter(row, band, ry)
                val waveY = waterline(waveX) + offset + (row - 1) * fan * band

                val cx = lerp(restX, waveX, rowOpen)
                val cy = lerp(restY, waveY, rowOpen)
                val rx = lerp(restRx, slot * layer.rxFactor, rowOpen)
                if (rx <= 0f || ry <= 0f) continue
                scope.drawOval(
                    color = color,
                    topLeft = Offset(cx - rx, cy - ry),
                    size = Size(rx * 2f, ry * 2f)
                )
            }
        }
    }

    /** Two rings leaving the crest: the first beat of the surface. They stay behind the art. */
    fun drawRings(scope: DrawScope, progress: Float, ringColor: Color) {
        val width = scope.size.width
        val height = scope.size.height
        if (width <= 0f || height <= 0f) return
        val t = progress.coerceIn(0f, 1f)
        val center = Offset(width / 2f, height * WaveStartGeometry.FusionBaseFraction)
        for (index in 0..1) {
            val ring = WaveStartGeometry.ringProgress(t, index)
            if (ring <= 0f || ring >= 1f) continue
            scope.drawCircle(
                color = ringColor.copy(alpha = .55f * (1f - ring).pow(1.6f)),
                radius = (.08f + .80f * ring) * (width * .55f),
                center = center,
                style = Stroke(width = with(scope) { 2.2f.dp.toPx() })
            )
        }
    }

    private fun lerp(start: Float, end: Float, fraction: Float): Float =
        start + (end - start) * fraction
}

/** Short bridge for a warm, non-launcher or in-process start: the mark fades, nothing travels. */
internal fun splashReducedPaperAlpha(t: Float): Float {
    val time = t.coerceIn(0f, 1f)
    return 1f - MotionSystem.easeOut.transform(((time - .22f) / .78f).coerceIn(0f, 1f))
}

internal fun splashReducedSymbolAlpha(t: Float): Float {
    val time = t.coerceIn(0f, 1f)
    return 1f - MotionSystem.easeOut.transform(((time - .05f) / .80f).coerceIn(0f, 1f))
}
