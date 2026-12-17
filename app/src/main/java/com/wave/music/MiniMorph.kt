package com.wave.music

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.Canvas
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.lerp
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialShapes
import androidx.compose.ui.graphics.asComposePath
import androidx.graphics.shapes.Morph
import androidx.graphics.shapes.toPath
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
private val cookieMorph by lazy { Morph(MaterialShapes.Circle, MaterialShapes.Cookie9Sided) }

/** The normalized Material shape morph scaled to the layer size. */
private class MorphShape(val morph: Morph, val progress: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val path = morph.toPath(progress)
        path.transform(android.graphics.Matrix().apply { setScale(size.width, size.height) })
        return Outline.Generic(path.asComposePath())
    }
}

/** Rounded rectangle until the circle is complete, then the circle morphs into the Material cookie shape. */
internal fun miniBubbleShape(radius: Float, cookie: Float): Shape =
    if (cookie > 0f) MorphShape(cookieMorph, cookie) else RoundedCornerShape(radius)

private class MorphClip(val width: Float, val height: Float, val radius: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density) =
        Outline.Rounded(RoundRect(Rect(0f, 0f, width, height), CornerRadius(radius)))
}

internal val MiniPlayerMaxWidth = 440.dp
internal val MiniSlotGap = 8.dp
private val MiniMinContentWidth = 164.dp
private val MiniCoverInset = FloatingTokens.miniInset
private val RingThickness = 2.5.dp

/**
 * Surface of the morphing container: the translucent mini player background that grows into the bubble. The
 * corner radius is derived from [progress] while drawing, so nothing recomposes during the animation.
 */
@Composable
internal fun MiniPlayerShell(
    progress: State<Float>, playback: Playback, colors: Tones, fraction: State<Float>, onOpen: () -> Unit, interactive: Boolean
) {
    val continuity = LocalSurfaceContinuity.current
    val glass = continuity.floatingGlass && miniLabelsLegible(colors, continuity.miniOpacity)
    val density = LocalDensity.current
    val interaction = remember { MutableInteractionSource() }
    val openLabel = stringResource(R.string.open_player)
    val label = openLabel + ", " + playback.track.title
    val percent = remember { java.text.NumberFormat.getPercentInstance() }
    Box(
        Modifier.fillMaxSize().testTag("mini-bubble")
            .tonalTranslucency(FloatingTokens.miniTop(colors), miniPlayerBase(colors),
                if (glass) continuity.miniOpacity else if (continuity.enabled) MiniTranslucency else 1f, tonalVeil = !glass, pill = true)
            .drawWithContent {
                drawContent()
                val cookie = miniCookieProgress(progress.value)
                val half = .5.dp.toPx()
                // The cookie border is the progress track, so no outline is drawn once the shape is a cookie.
                if (cookie <= 0f) {
                    val radius = miniMorphRadius(progress.value, size.width, size.height,
                        FloatingTokens.miniRadius.toPx(), MiniBubbleSize.toPx())
                    drawRoundRect(colors.ink.copy(alpha = .11f), Offset(half, half),
                        Size(size.width - half * 2, size.height - half * 2), CornerRadius(radius),
                        style = Stroke(1.dp.toPx()))
                }
            }
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, enabled = interactive,
                onClickLabel = openLabel, onClick = onOpen)
            .then(if (interactive) Modifier.semantics {
                contentDescription = label + ", " + percent.format(fraction.value.coerceIn(0f, 1f).toDouble())
            } else Modifier.clearAndSetSemantics { })
    )
}

/**
 * Progress drawn on the bubble's own cookie outline, like Cider: the whole outline is an opaque tonal track and
 * the played part is drawn over it in the play button tone, from the topmost point of the outline and clockwise.
 * The stroke is twice the visible strip and the layer is clipped to the cookie, so only the inner half remains.
 */
@Composable
internal fun MiniProgressRing(colors: Tones, fraction: State<Float>) {
    val trackColor = lerp(miniPlayerBase(colors), colors.ink, .35f)
    val playedColor = FloatingTokens.primaryControl(colors)
    val outline = remember { Path() }
    val segment = remember { Path() }
    val measure = remember { PathMeasure() }
    val geometry = remember { arrayOfNulls<CookieGeometry>(1) }
    Canvas(Modifier.fillMaxSize()) {
        val stroke = RingThickness.toPx() * 2f
        val current = geometry[0]?.takeIf { it.width == size.width && it.height == size.height } ?: run {
            val shape = miniBubbleShape(0f, 1f).createOutline(size, layoutDirection, this) as Outline.Generic
            outline.rewind(); outline.addPath(shape.path)
            measure.setPath(outline, false)
            val length = measure.length
            val samples = 180
            val xs = FloatArray(samples) { measure.getPosition(length * it / samples).x }
            val ys = FloatArray(samples) { measure.getPosition(length * it / samples).y }
            val top = length * cookieTopIndex(xs, ys, size.width / 2f) / samples
            val clockwise = measure.getPosition((top + 1f) % length).x >= measure.getPosition(top).x
            CookieGeometry(size.width, size.height, length, top, clockwise).also { geometry[0] = it }
        }
        measure.setPath(outline, false)
        drawPath(outline, trackColor, style = Stroke(stroke))
        for ((from, to) in cookieProgressRanges(current.length, current.top, fraction.value, current.clockwise)) {
            segment.rewind()
            if (measure.getSegment(from, to, segment, true)) {
                drawPath(segment, playedColor, style = Stroke(stroke, cap = StrokeCap.Round))
            }
        }
    }
}

private class CookieGeometry(val width: Float, val height: Float, val length: Float, val top: Float, val clockwise: Boolean)

/** The one cover shown while the morph runs; it travels and scales instead of being swapped for a second image. */
@Composable
internal fun MiniMorphCover(playback: Playback, colors: Tones) {
    val track = playback.track
    Crossfade(
        track.artwork to track.record.artworkUrl,
        animationSpec = MotionSystem.tweenSpec(MotionSystem.color),
        label = "mini-morph-art"
    ) { (art, url) -> PlaybackArtwork(art, Modifier.fillMaxSize(), 0.dp, colors, url) }
}

/**
 * One container for the mini player and its bubble, driven by a single [progress] (0 = mini, 1 = bubble) that is
 * read only in layout and layer lambdas, so the animation never recomposes. Layers from the bottom: the shell,
 * the mini player (measured at full width and clipped by the shrinking shell, fading out first), the traveling
 * cover and the progress ring. The mini is dropped from composition once it is fully transparent.
 */
@Composable
internal fun MiniPlayerMorph(
    progress: State<Float>, collapsed: Boolean, beside: Boolean, navigationHeight: State<Int>,
    miniHeight: MutableIntState, modifier: Modifier = Modifier,
    navigationWidthPx: Int = 0,
    shell: @Composable (interactive: Boolean) -> Unit, cover: @Composable () -> Unit,
    ring: @Composable () -> Unit, mini: @Composable (coverHidden: Boolean) -> Unit
) {
    val direction = LocalLayoutDirection.current
    val miniHidden by remember { derivedStateOf { progress.value >= MiniContentEnd } }
    val shellShown by remember { derivedStateOf { progress.value > .001f } }
    val ringShown by remember { derivedStateOf { progress.value > .8f } }
    val interactive by remember { derivedStateOf { progress.value >= MiniContentEnd } }
    Layout(
        content = {
            if (shellShown) Box(Modifier.layoutId("shell")) { shell(collapsed || interactive) }
            // The mini and the traveling cover stay composed for good, so their images are never discarded and
            // reloaded (no placeholder flash). Beyond the content fade the mini is simply not placed.
            Box(Modifier.layoutId("mini").onSizeChanged { miniHeight.intValue = it.height }
                .then(if (miniHidden) Modifier.clearAndSetSemantics { } else Modifier)) {
                mini(shellShown)
            }
            Box(Modifier.layoutId("cover")) { cover() }
            if (ringShown) Box(Modifier.layoutId("ring")) { ring() }
        },
        modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp)
    ) { measurables, constraints ->
        val availableWidth = constraints.maxWidth
        val miniWidth = minOf(availableWidth, MiniPlayerMaxWidth.roundToPx())
        val bubbleSize = MiniBubbleSize.roundToPx()
        val coverSize = FloatingTokens.miniArtworkSize.roundToPx()
        fun find(id: String) = measurables.firstOrNull { it.layoutId == id }
        val geometry = miniBubbleGeometry(
            availableWidth.toFloat(), navigationWidthPx.toFloat(), bubbleSize.toFloat(),
            MiniBubbleGap.toPx(), beside, direction
        )
        val frame = miniMorphFrame(
            progress.value, availableWidth.toFloat(), miniWidth.toFloat(), miniHeight.intValue.toFloat(),
            bubbleSize.toFloat(), MiniSlotGap.toPx(), MiniBubbleGap.toPx(),
            beside, navigationHeight.value.toFloat(), FloatingTokens.miniRadius.toPx(),
            miniCover = coverSize.toFloat(), miniCoverInset = MiniCoverInset.toPx(),
            bubbleCoverInset = 0f, miniCoverRadius = FloatingTokens.miniArtworkRadius.toPx(),
            collapsedRightEdge = geometry.bubbleRight, layoutDirection = direction
        )
        val width = frame.width.roundToInt().coerceAtLeast(1)
        val height = frame.height.roundToInt().coerceAtLeast(1)
        val shellPlaceable = find("shell")?.measure(Constraints.fixed(width, height))
        // The mini content is laid out at the current width (text truncates, like Cider) and clipped by the shell.
        val miniLayoutWidth = width.coerceAtLeast(MiniMinContentWidth.roundToPx())
        // Once the content fade ends the mini is not placed; measuring it every frame would remeasure
        // text while completely hidden. Keep it composed for image continuity, but skip the measure.
        val miniPlaceable = if (frame.miniAlpha > 0f) {
            find("mini")?.measure(
                Constraints.fixed(miniLayoutWidth, miniHeight.intValue.coerceAtLeast(0))
                    .copy(minHeight = 0, maxHeight = Constraints.Infinity)
            )
        } else {
            null
        }
        val coverPlaceable = find("cover")?.measure(Constraints.fixed(coverSize, coverSize))
        val ringPlaceable = find("ring")?.measure(Constraints.fixed(bubbleSize, bubbleSize))
        // Keep the morph's own measured height stable while the bubble descends. Its drawn bottom
        // still follows the same frame; the stable bound avoids invalidating the footer row every frame.
        val stableBottom = if (beside) {
            maxOf(
                frame.slotHeight,
                miniHeight.intValue.toFloat() + MiniSlotGap.toPx() +
                    navigationHeight.value / 2f + bubbleSize / 2f
            )
        } else {
            miniHeight.intValue.toFloat() + MiniSlotGap.toPx()
        }
        layout(availableWidth, stableBottom.roundToInt()) {
            val x = frame.x.roundToInt()
            val y = frame.y.roundToInt()
            shellPlaceable?.placeWithLayer(x, y) {
                alpha = frame.bubbleAlpha
                shape = miniBubbleShape(frame.radius, frame.cookie)
                clip = true
            }
            if (frame.miniAlpha > 0f) miniPlaceable?.placeWithLayer(x, y) {
                alpha = frame.miniAlpha
                shape = MorphClip(frame.width, frame.height, frame.radius)
                clip = true
            }
            coverPlaceable?.placeWithLayer((frame.x + frame.coverX).roundToInt(), (frame.y + frame.coverY).roundToInt()) {
                alpha = if (progress.value > .001f) 1f else 0f
                transformOrigin = TransformOrigin(0f, 0f)
                scaleX = frame.coverScale
                scaleY = frame.coverScale
                shape = miniBubbleShape(frame.coverRadius, frame.cookie)
                clip = true
            }
            ringPlaceable?.placeWithLayer(x, y) {
                alpha = frame.ringAlpha
                // Clipped by the bubble shape, so the wave never crosses the scalloped edge.
                shape = miniBubbleShape(frame.radius, frame.cookie)
                clip = true
            }
        }
    }
}
