package com.wave.music

import android.animation.ValueAnimator
import android.app.ActivityManager
import android.content.Context
import android.os.Build
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

internal enum class ContinuityMode { Off, Tonal, Hybrid }

@Immutable
internal data class SurfaceContinuity(
    val mode: ContinuityMode,
    val top: Dp,
    val navigationInset: Dp,
    val floatingHeight: Dp,
    val upper: Color,
    val lower: Color,
    val hero: Boolean = false,
    val keyboard: Boolean = false,
    val miniPlayer: Boolean = false,
    val floatingProtection: Float = 1f,
    val glassSupported: Boolean = false,
    val floatingProtectionProvider: () -> Float = { floatingProtection }
) {
    val enabled get() = mode != ContinuityMode.Off
    val bottom get() = if (keyboard) 0.dp else navigationInset + floatingHeight
    val floatingGlass get() = glassSupported && mode == ContinuityMode.Hybrid && !keyboard
    val miniOpacity get() = if (enabled) MiniTranslucency else 1f
    val navigationOpacity get() = if (enabled) NavigationTranslucency else 1f

    fun padding(top: Dp = this.top, bottom: Dp = this.bottom,
        start: Dp = 0.dp, end: Dp = 0.dp) =
        PaddingValues(start = start, top = top, end = end, bottom = bottom)
}

internal val LocalSurfaceContinuity = compositionLocalOf {
    SurfaceContinuity(ContinuityMode.Off, 0.dp, 0.dp, 0.dp, Color.Black, Color.Black)
}

@Composable
internal fun continuityInsets(insets: WindowInsets, lifted: Boolean): Pair<Dp, Dp> {
    val density = LocalDensity.current
    return if (!lifted) 0.dp to 0.dp else with(density) {
        insets.getTop(this).toDp() to insets.getBottom(this).toDp()
    }
}

internal fun contextualEdge(base: Color, music: Color?, hasMedia: Boolean) =
    if (music != null && hasMedia) lerp(base, music, .10f) else base

internal fun continuityProgress(first: Int, offset: Int, thresholdPx: Float): Float =
    if (first > 0) 1f else (offset / thresholdPx.coerceAtLeast(1f)).coerceIn(0f, 1f)

internal const val PartialHeroProtection = .86f

/** Returns the top protection of a collapsing header: the scroll already tints the bar before the title docks, and docking makes it solid. */
internal fun collapsingProtection(docking: Float, scroll: Float): Float =
    maxOf(docking, PartialHeroProtection * scroll).coerceIn(0f, 1f)

/** Returns whether the lower localized backdrop applies: content must continue under a floating footer or under in-flow controls (Fila, Letras). */
internal fun lowerBackdropActive(lowerHeightPx: Float, canScrollForward: Boolean, floatingHeight: Dp, lowerControls: Dp): Boolean =
    lowerHeightPx > 0f && canScrollForward && (floatingHeight > 0.dp || lowerControls > 0.dp)

@Composable
internal fun supportsFloatingGlass(): Boolean {
    val context = LocalContext.current
    val manager = remember(context) { context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager }
    return Build.VERSION.SDK_INT >= 31 && manager?.isLowRamDevice == false && ValueAnimator.areAnimatorsEnabled()
}

@Composable
internal fun Modifier.scrollAwareContinuity(
    state: LazyListState,
    elevatedHeader: Dp = 0.dp,
    lowerControls: Dp = 0.dp,
    collapsingHeader: CollapsingHeaderState? = null
): Modifier {
    val edge = LocalSurfaceContinuity.current
    val veil = edge.enabled || edge.floatingHeight > 0.dp || lowerControls > 0.dp
    if (!edge.enabled && collapsingHeader == null && !veil) return this
    val blur = edge.floatingGlass
    val density = LocalDensity.current
    val effects = if (blur) remember(density) {
        with(density) { listOf(2.dp, 4.dp, 6.dp).map { BlurEffect(it.toPx(), it.toPx(), TileMode.Clamp) } }
    } else emptyList()
    val source = if (blur) rememberGraphicsLayer() else null
    val stripe = if (blur) rememberGraphicsLayer() else null
    val feather = if (blur) rememberGraphicsLayer() else null

    return drawWithContent {
        val scroll = continuityProgress(state.firstVisibleItemIndex, state.firstVisibleItemScrollOffset, 42.dp.toPx())
        val progress = collapsingHeader?.let { collapsingProtection(it.protection, scroll) } ?: scroll
        val topHeight = if (!edge.enabled && collapsingHeader == null) 0f else (edge.top + elevatedHeader + if (edge.hero) 25.dp else 22.dp).toPx()
            .coerceAtMost(size.height * .25f)
        val upperBlur = topHeight > 0f && progress >= .10f
        if (source != null && stripe != null && feather != null && upperBlur) {
            val drawScope = this
            source.record { drawScope.drawContent() }
            drawLayer(source)
            fun strip(y: Float, height: Float, strength: Float,
                stripLayer: androidx.compose.ui.graphics.layer.GraphicsLayer,
                maskLayer: androidx.compose.ui.graphics.layer.GraphicsLayer) {
                val w = size.width.roundToInt()
                val h = height.roundToInt()
                if (w <= 0 || h <= 0) return
                val extent = IntSize(w, h)
                stripLayer.record(drawScope, layoutDirection, extent) { translate(top = -y) { drawLayer(source) } }
                stripLayer.renderEffect = effects[(strength * (effects.size - 1)).roundToInt()]
                stripLayer.clip = true
                maskLayer.compositingStrategy = CompositingStrategy.Offscreen
                maskLayer.record(drawScope, layoutDirection, extent) {
                    drawLayer(stripLayer)
                    val solid = Color.White.copy(alpha = .15f + strength * .33f)
                    drawRect(Brush.verticalGradient(listOf(solid, Color.Transparent)), blendMode = BlendMode.DstIn)
                }
                translate(top = y) { drawLayer(maskLayer) }
            }
            val blurHeight = if (collapsingHeader == null) topHeight
                else (edge.top + elevatedHeader).toPx().coerceAtMost(topHeight)
            strip(0f, blurHeight, progress, stripe, feather)
        } else drawContent()

        if (topHeight > 0f && (edge.hero || (collapsingHeader == null && progress > 0f))) {
            val heroBaseAlpha = if (isAppLightTheme) .44f else .57f
            val alpha = if (edge.hero) heroBaseAlpha + (.87f - heroBaseAlpha) * progress else .86f * progress
            val safeStop = (edge.top.toPx() / topHeight).coerceIn(0f, .78f)
            val heroScrim = if (isAppLightTheme) Color.Black.copy(alpha = .78f) else Color.Black
            val tint = if (edge.hero && progress < 1f) lerp(heroScrim, edge.upper, progress) else edge.upper
            drawRect(
                Brush.verticalGradient(0f to tint.copy(alpha = alpha),
                    safeStop to tint.copy(alpha = alpha * .83f), 1f to Color.Transparent, endY = topHeight),
                size = Size(size.width, topHeight)
            )
        }
        if (topHeight > 0f && collapsingHeader != null && progress > 0f) {
            val controlsEnd = (edge.top + elevatedHeader - 10.dp).toPx().coerceAtMost(topHeight)
            val solid = edge.upper.copy(alpha = progress)
            drawRect(Brush.verticalGradient(
                0f to solid, (controlsEnd / topHeight).coerceIn(0f, 1f) to solid,
                1f to Color.Transparent, endY = topHeight
            ), size = Size(size.width, topHeight))
        }
        val lowerSolidHeightPx = lowerSolidHeight(
            edge.navigationInset, edge.floatingHeight, edge.miniPlayer,
            edge.floatingProtectionProvider(), lowerControls
        ).toPx()
        if (lowerSolidHeightPx > 0f && lowerBackdropActive(size.height, state.canScrollForward, edge.floatingHeight, lowerControls)) {
            val solidTop = (size.height - lowerSolidHeightPx).coerceAtLeast(0f)
            val fadePx = LowerFade.toPx()
            val fadeTop = (solidTop - fadePx).coerceAtLeast(0f)
            val span = (size.height - fadeTop).coerceAtLeast(1f)
            val solidStop = ((solidTop - fadeTop) / span).coerceIn(0f, 1f)
            val solid = edge.lower.copy(alpha = LowerSolidAlpha)
            drawRect(
                brush = Brush.verticalGradient(
                    0f to solid.copy(alpha = 0f),
                    solidStop to solid,
                    1f to solid,
                    startY = fadeTop,
                    endY = size.height
                ),
                topLeft = Offset(0f, fadeTop),
                size = Size(size.width, size.height - fadeTop)
            )
        }
    }
}

/** Length of the fade above the solid bottom strip, so list content leaves smoothly without a hard cut. */
internal val LowerFade = 12.dp

/** Alpha of the solid bottom strip behind the floating surfaces: opaque, so no content reads through it. */
internal const val LowerSolidAlpha = 1f

/** Distance from the bottom edge to the middle of the navigation pill: 12 dp bottom padding plus half of its 56 dp. */
internal val NavigationPillMiddle = 40.dp

/**
 * Height of the solid strip, from the screen bottom: it reaches the top of the mini player when it is visible,
 * otherwise the vertical middle of the navigation pill. The footer part shrinks with [protection] while the nav slides away.
 */
internal fun lowerSolidHeight(navigationInset: Dp, floatingHeight: Dp, miniPlayer: Boolean, protection: Float, lowerControls: Dp): Dp =
    navigationInset + (if (miniPlayer) floatingHeight else floatingHeight.coerceAtMost(NavigationPillMiddle)) * protection + lowerControls

/** Composes this color, with its alpha, over an opaque [backdrop] in sRGB, as the renderer blends it. */
internal fun Color.over(backdrop: Color): Color {
    val a = alpha
    return Color(red * a + backdrop.red * (1 - a), green * a + backdrop.green * (1 - a),
        blue * a + backdrop.blue * (1 - a), 1f)
}

/** WCAG 2.x contrast of [ink] on a [surface] drawn at [opacity] over the [backdrop] content. */
internal fun translucentContrast(ink: Color, surface: Color, opacity: Float, backdrop: Color): Float {
    val composed = surface.copy(alpha = opacity).over(backdrop)
    return contrast(ink.over(composed), composed)
}

/**
 * Floating surface gradient over the blurred content. The opaque tonal veil is the fallback when blur is unavailable.
 */
internal fun Modifier.tonalTranslucency(
    top: Color, bottom: Color, opacity: Float, tonalVeil: Boolean, pill: Boolean = false
) = drawBehind {
    drawRect(Brush.verticalGradient(listOf(top.copy(alpha = opacity), bottom.copy(alpha = opacity))))
    if (tonalVeil && opacity < 1f) {
        val rim = ProtectionRim.toPx()
        val radius = if (pill) ((size.height - rim * 2) / 2f).coerceAtLeast(0f)
            else (FloatingTokens.miniRadius - ProtectionRim).toPx()
        drawRoundRect(Brush.verticalGradient(listOf(top, bottom)), Offset(rim, rim),
            Size(size.width - rim * 2, size.height - rim * 2), CornerRadius(radius))
    }
}

/** Translucent edge kept around the opaque veil; matches the navigation padding, inside the mini player inset. */
internal val ProtectionRim = 4.dp
