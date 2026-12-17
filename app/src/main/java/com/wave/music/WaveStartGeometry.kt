package com.wave.music

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min

/**
 * Timeline and screen mapping for the three-ribbon opening.
 *
 * The Compose animation starts from the exact same normalized Bezier geometry as the native
 * splash vector. The system-held static frame is not repeated here: the overlay begins at the
 * first expansion frame once the platform splash hands over.
 */
internal object WaveStartGeometry {
    const val SymbolWidthDp = WaveRibbonGeometry.SymbolWidthDp
    const val SymbolHeightDp = WaveRibbonGeometry.SymbolHeightDp
    const val SafeCircleDp = WaveRibbonGeometry.SplashSafeCircleDp

    // Normalized to the drawn sequence after the platform-held static frame.
    const val ExpansionEnd = .25f
    const val FusionEnd = .5625f
    const val RevealEnd = .875f
    const val RibbonLag = .012f

    const val FusionBaseFraction = .46f
    const val ExitBaseFraction = 1.16f
    const val WavePhaseStart = .5f
    const val WavePhaseTravel = .28f
    const val WaveBottomFraction = 1.35f
    const val WaveOverscanFraction = .12f

    val symbolMaxRadiusDp: Float
        get() = SymbolWidthDp * WaveRibbonGeometry.MaxRadius

    fun expansionProgress(t: Float): Float {
        val time = t.coerceIn(0f, 1f)
        if (time <= 0f) return 0f
        return MotionSystem.easeInOut.transform((time / ExpansionEnd).coerceIn(0f, 1f))
    }

    fun fusionProgress(t: Float): Float {
        val time = t.coerceIn(0f, 1f)
        if (time <= ExpansionEnd) return 0f
        return MotionSystem.easeInOut.transform(
            ((time - ExpansionEnd) / (FusionEnd - ExpansionEnd)).coerceIn(0f, 1f)
        )
    }

    /**
     * Color folds fade and are replaced by the final cyan/navy bands while the base silhouettes
     * morph into the single wave. Their own geometry follows late (squared fusion progress) so
     * the folds never balloon into large wedges while the three ribbons are still converging.
     */
    fun overlayBlend(t: Float): Float {
        val fusion = fusionProgress(t)
        if (fusion <= .05f) return 0f
        return MotionSystem.easeInOut.transform(((fusion - .05f) / .65f).coerceIn(0f, 1f))
    }

    fun waveDescent(t: Float): Float {
        val time = t.coerceIn(0f, 1f)
        if (time <= FusionEnd) return 0f
        return MotionSystem.easeInOut.transform(
            ((time - FusionEnd) / (1f - FusionEnd)).coerceIn(0f, 1f)
        )
    }

    /** Paper is opaque through the fusion and gives way to the composed Home during the reveal. */
    fun paperAlpha(t: Float): Float {
        val time = t.coerceIn(0f, 1f)
        if (time <= FusionEnd) return 1f
        return 1f - MotionSystem.easeOut.transform(
            ((time - FusionEnd) / (RevealEnd - FusionEnd)).coerceIn(0f, 1f)
        )
    }

    fun waveBase(height: Float, t: Float): Float =
        height * (FusionBaseFraction + (ExitBaseFraction - FusionBaseFraction) * waveDescent(t))

    fun waveAmplitude(height: Float, width: Float): Float =
        min(height * .075f, width * .10f)

    fun wavePhase(t: Float): Float = WavePhaseStart + WavePhaseTravel * waveDescent(t)

    fun bandThickness(height: Float, width: Float): Float =
        min(height * .055f, width * .115f)

    fun waveOverscan(width: Float): Float = width * WaveOverscanFraction

    fun waveBottom(height: Float): Float = height * WaveBottomFraction

    /** Top edge of the full-width wave at a screen x, with y increasing downward. */
    fun waveTop(height: Float, width: Float, x: Float, t: Float): Float {
        val base = waveBase(height, t)
        val amplitude = waveAmplitude(height, width)
        val phase = wavePhase(t)
        return base - amplitude * cos(2f * PI.toFloat() * (x / width - phase))
    }

    fun waveCrestMinimum(height: Float, width: Float, t: Float): Float =
        waveBase(height, t) - waveAmplitude(height, width)

    fun finalWaveIsClear(height: Float, width: Float): Boolean =
        waveCrestMinimum(height, width, 1f) > height
}

internal fun splashReducedPaperAlpha(t: Float): Float {
    val time = t.coerceIn(0f, 1f)
    return 1f - MotionSystem.easeOut.transform(((time - .22f) / .78f).coerceIn(0f, 1f))
}

internal fun splashReducedSymbolAlpha(t: Float): Float {
    val time = t.coerceIn(0f, 1f)
    return 1f - MotionSystem.easeOut.transform(((time - .05f) / .80f).coerceIn(0f, 1f))
}

/**
 * Reuses twelve [Path] objects and the normalized control arrays. No Path, array, bitmap or
 * paint is allocated per animation frame; target contours are computed only when the fusion is
 * active. At and after fusion the three ribbons are coincident, so only three paths are drawn.
 */
internal class WaveStartRenderer {
    private val shapes = WaveRibbonGeometry.shapes
    private val segmentCount = WaveRibbonGeometry.SegmentCount
    private val paths = Array(shapes.size) { Path() }
    private val targetPaths = Array(3) { Path() }
    private val targetData = Array(3) { FloatArray(2 + segmentCount * 6) }
    private val pointX = FloatArray(segmentCount)
    private val pointY = FloatArray(segmentCount)
    private var width = -1f
    private var height = -1f
    private var symbolWidthPx = -1f

    fun ensure(newWidth: Float, newHeight: Float, newSymbolWidth: Float) {
        if (newWidth == width && newHeight == height && newSymbolWidth == symbolWidthPx) return
        width = newWidth
        height = newHeight
        symbolWidthPx = newSymbolWidth
    }

    fun draw(
        scope: DrawScope,
        progress: Float,
        full: Boolean,
        blue: Color,
        cyan: Color,
        navy: Color
    ) {
        if (width <= 0f || height <= 0f || symbolWidthPx <= 0f) return
        val fusion = if (full) WaveStartGeometry.fusionProgress(progress) else 0f
        if (fusion > 0f) buildTargets(progress)
        if (full && fusion >= .9999f) {
            buildTargetPath(targetPaths[0], targetData[0])
            buildTargetPath(targetPaths[1], targetData[1])
            buildTargetPath(targetPaths[2], targetData[2])
            scope.drawPath(targetPaths[0], blue)
            scope.drawPath(targetPaths[1], cyan)
            scope.drawPath(targetPaths[2], navy)
            return
        }
        // Base silhouettes converge first; they carry the outline of the forming wave.
        for (index in shapes.indices) {
            val shape = shapes[index]
            if (shape.layer != WaveRibbonLayer.Base) continue
            val expansion = if (full) {
                WaveStartGeometry.expansionProgress(
                    (progress - shape.ribbon * WaveStartGeometry.RibbonLag).coerceAtLeast(0f)
                )
            } else 0f
            buildMorphedPath(
                paths[index],
                shape,
                expansion,
                fusion,
                if (fusion > 0f) targetData[0] else null
            )
            scope.drawPath(paths[index], blue)
        }
        // The source crest/folds morph and dissolve; the final bands fade in over the blue base.
        val blend = if (full) WaveStartGeometry.overlayBlend(progress) else 0f
        val sourceAlpha = 1f - blend
        if (sourceAlpha > 0f) {
            for (index in shapes.indices) {
                val shape = shapes[index]
                if (shape.layer == WaveRibbonLayer.Base) continue
                val expansion = if (full) {
                    WaveStartGeometry.expansionProgress(
                        (progress - shape.ribbon * WaveStartGeometry.RibbonLag).coerceAtLeast(0f)
                    )
                } else 0f
                buildMorphedPath(
                    paths[index],
                    shape,
                    expansion,
                    fusion * fusion,
                    if (fusion > 0f) targetData[shape.layer.ordinal] else null
                )
                val color = when (shape.layer) {
                    WaveRibbonLayer.Base -> blue
                    WaveRibbonLayer.Crest -> cyan
                    WaveRibbonLayer.Fold -> navy
                }.copy(alpha = sourceAlpha)
                scope.drawPath(paths[index], color)
            }
        }
        if (blend > 0f) {
            buildTargetPath(targetPaths[1], targetData[1])
            buildTargetPath(targetPaths[2], targetData[2])
            scope.drawPath(targetPaths[1], cyan.copy(alpha = blend))
            scope.drawPath(targetPaths[2], navy.copy(alpha = blend))
        }
    }

    private fun buildMorphedPath(
        path: Path,
        shape: WaveRibbonShape,
        expansion: Float,
        fusion: Float,
        target: FloatArray?
    ) {
        path.reset()
        val expandedWidth = symbolWidthPx + (width * 1.14f - symbolWidthPx) * expansion
        // Normalized y already carries the visible height/width ratio, so both axes start from
        // the same scale as the native vector group. Expansion only stretches y by 1.45.
        val expandedHeight = symbolWidthPx + (symbolWidthPx * 1.45f - symbolWidthPx) * expansion
        val centerX = width / 2f
        val centerY = height / 2f
        val source = shape.controls
        val startX = centerX + shape.startX * expandedWidth
        val startY = centerY + shape.startY * expandedHeight
        if (target == null || fusion <= 0f) {
            path.moveTo(startX, startY)
            for (i in 0 until segmentCount) {
                val s = i * 6
                path.cubicTo(
                    centerX + source[s] * expandedWidth,
                    centerY + source[s + 1] * expandedHeight,
                    centerX + source[s + 2] * expandedWidth,
                    centerY + source[s + 3] * expandedHeight,
                    centerX + source[s + 4] * expandedWidth,
                    centerY + source[s + 5] * expandedHeight
                )
            }
            path.close()
            return
        }
        path.moveTo(mix(startX, target[0], fusion), mix(startY, target[1], fusion))
        for (i in 0 until segmentCount) {
            val s = i * 6
            val targetOffset = 2 + i * 6
            path.cubicTo(
                mix(centerX + source[s] * expandedWidth, target[targetOffset], fusion),
                mix(centerY + source[s + 1] * expandedHeight, target[targetOffset + 1], fusion),
                mix(centerX + source[s + 2] * expandedWidth, target[targetOffset + 2], fusion),
                mix(centerY + source[s + 3] * expandedHeight, target[targetOffset + 3], fusion),
                mix(centerX + source[s + 4] * expandedWidth, target[targetOffset + 4], fusion),
                mix(centerY + source[s + 5] * expandedHeight, target[targetOffset + 5], fusion)
            )
        }
        path.close()
    }

    private fun buildTargetPath(path: Path, target: FloatArray) {
        path.reset()
        path.moveTo(target[0], target[1])
        for (i in 0 until segmentCount) {
            val offset = 2 + i * 6
            path.cubicTo(
                target[offset], target[offset + 1],
                target[offset + 2], target[offset + 3],
                target[offset + 4], target[offset + 5]
            )
        }
        path.close()
    }

    private fun buildTargets(progress: Float) {
        val band = WaveStartGeometry.bandThickness(height, width)
        buildTarget(0, 0f, bottomFollowsWave = false, band = band, progress = progress)
        buildTarget(1, 0f, bottomFollowsWave = true, band = band, progress = progress)
        buildTarget(2, band * 2f, bottomFollowsWave = false, band = band, progress = progress)
    }

    private fun buildTarget(
        layer: Int,
        topOffset: Float,
        bottomFollowsWave: Boolean,
        band: Float,
        progress: Float
    ) {
        val base = WaveStartGeometry.waveBase(height, progress)
        val amplitude = WaveStartGeometry.waveAmplitude(height, width)
        val phase = WaveStartGeometry.wavePhase(progress)
        val overscan = WaveStartGeometry.waveOverscan(width)
        val left = -overscan
        val right = width + overscan
        val bottom = WaveStartGeometry.waveBottom(height)
        val topCount = 20
        val sideCount = 4
        var index = 0
        // Clockwise contour: top left -> right, right side, bottom right -> left, left side.
        for (i in 0 until topCount) {
            val x = left + (right - left) * (i.toFloat() / (topCount - 1))
            pointX[index] = x
            pointY[index] = waveY(base, amplitude, phase, x) + topOffset
            index++
        }
        val waveRight = waveY(base, amplitude, phase, right)
        val topRight = waveRight + topOffset
        val bottomRight = if (bottomFollowsWave) waveRight + topOffset + band else bottom
        for (j in 1..sideCount) {
            val t = j.toFloat() / (sideCount + 1)
            pointX[index] = right
            pointY[index] = topRight + (bottomRight - topRight) * t
            index++
        }
        for (i in topCount - 1 downTo 0) {
            val x = left + (right - left) * (i.toFloat() / (topCount - 1))
            pointX[index] = x
            pointY[index] = if (bottomFollowsWave) {
                waveY(base, amplitude, phase, x) + topOffset + band
            } else {
                bottom
            }
            index++
        }
        val waveLeft = waveY(base, amplitude, phase, left)
        val topLeft = waveLeft + topOffset
        val bottomLeft = if (bottomFollowsWave) waveLeft + topOffset + band else bottom
        for (j in 1..sideCount) {
            val t = j.toFloat() / (sideCount + 1)
            pointX[index] = left
            pointY[index] = bottomLeft + (topLeft - bottomLeft) * t
            index++
        }
        val target = targetData[layer]
        target[0] = pointX[0]
        target[1] = pointY[0]
        for (i in 0 until segmentCount) {
            val p0 = (i - 1 + segmentCount) % segmentCount
            val p1 = i
            val p2 = (i + 1) % segmentCount
            val p3 = (i + 2) % segmentCount
            val c1x = pointX[p1] + (pointX[p2] - pointX[p0]) / 6f
            val c1y = pointY[p1] + (pointY[p2] - pointY[p0]) / 6f
            val c2x = pointX[p2] - (pointX[p3] - pointX[p1]) / 6f
            val c2y = pointY[p2] - (pointY[p3] - pointY[p1]) / 6f
            val offset = 2 + i * 6
            target[offset] = c1x
            target[offset + 1] = c1y
            target[offset + 2] = c2x
            target[offset + 3] = c2y
            target[offset + 4] = pointX[p2]
            target[offset + 5] = pointY[p2]
        }
    }

    private fun mix(start: Float, target: Float, fraction: Float): Float =
        start + (target - start) * fraction

    private fun waveY(base: Float, amplitude: Float, phase: Float, x: Float): Float =
        base - amplitude * cos(2f * PI.toFloat() * (x / width - phase))
}
