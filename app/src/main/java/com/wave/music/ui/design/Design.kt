@file:OptIn(androidx.compose.animation.ExperimentalSharedTransitionApi::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package com.wave.music

import android.animation.ValueAnimator
import android.content.res.Resources
import android.os.Trace
import androidx.annotation.DrawableRes
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.*
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.lerp
import coil3.compose.AsyncImage
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.request.crossfade
import coil3.toBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.tooling.preview.Preview
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.sin

internal val LocalDecorativeMotionAllowed = compositionLocalOf { true }

internal object MotionSystem {
    /**
     * Silences the frame loops that repaint a value nobody is watching.
     *
     * Set by the instrumented suite, never by the app. A `withFrameNanos` loop requests a frame every
     * vsync for as long as it runs, which keeps the composition permanently busy: Compose tests then
     * time out waiting for idle and cannot assert anything on the screen.
     *
     * It silences what no measurement is reading — the position smoother re-reading a value that
     * cannot change while paused, and the equalizer's phase loop, which runs only while the track
     * plays and only moves the height of three bars that the canvas draws either way.
     * What the flag must never do is change what the app shows to a user: it is never set outside a
     * test process, and every loop it reaches is a redraw of something already on screen.
     */
    @Volatile
    var quietLoops = false

    const val feedback = 120
    const val state = 200
    const val color = 360
    val easeOut = CubicBezierEasing(0.23f, 1f, 0.32f, 1f)
    val easeInOut = CubicBezierEasing(0.77f, 0f, 0.175f, 1f)
    val colorEasing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)
    fun reducedMotion(): Boolean = !ValueAnimator.areAnimatorsEnabled()
    fun <T> spatial(visibilityThreshold: T? = null): SpringSpec<T> =
        spring(dampingRatio = 0.86f, stiffness = Spring.StiffnessMediumLow, visibilityThreshold = visibilityThreshold)
    fun <T> tactile(): SpringSpec<T> =
        spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessMedium)
    fun <T> spatialSpec(visibilityThreshold: T? = null): FiniteAnimationSpec<T> =
        if (reducedMotion()) snap() else spatial(visibilityThreshold)
    fun <T> tweenSpec(durationMillis: Int = state): FiniteAnimationSpec<T> =
        if (reducedMotion()) snap() else tween(durationMillis, easing = easeOut)
    fun <T> colorSpec(): FiniteAnimationSpec<T> =
        if (reducedMotion()) snap() else tween(color, easing = colorEasing)

    @Composable
    fun decorative(active: Boolean): Boolean {
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        val state by lifecycle.currentStateFlow.collectAsState()
        return active && LocalDecorativeMotionAllowed.current &&
            state == Lifecycle.State.RESUMED && ValueAnimator.areAnimatorsEnabled()
    }
}

@Composable
internal fun Modifier.tactilePress(
    interactionSource: InteractionSource,
    pressedScale: Float = .955f
): Modifier {
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && !MotionSystem.reducedMotion()) pressedScale else 1f,
        animationSpec = if (MotionSystem.reducedMotion()) snap() else MotionSystem.tactile(),
        label = "tactile-press"
    )
    return graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

@Composable
internal fun ShimmerBox(
    modifier: Modifier,
    colors: Tones = Neutral,
    shape: androidx.compose.ui.graphics.Shape = RoundedCornerShape(14.dp)
) {
    val view = LocalView.current
    val loadingDescription = stringResource(R.string.loading)
    var viewportVisible by remember { mutableStateOf(true) }
    val animate = viewportVisible && MotionSystem.decorative(true)
    val alpha = if (animate) {
        rememberInfiniteTransition(label = "shimmer").animateFloat(
            initialValue = .55f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(900, easing = FastOutSlowInEasing), androidx.compose.animation.core.RepeatMode.Reverse),
            label = "shimmer-alpha"
        )
    } else rememberUpdatedState(.78f)
    Box(
        modifier
            .semantics {
                stateDescription = loadingDescription
                liveRegion = androidx.compose.ui.semantics.LiveRegionMode.Polite
            }
            .onGloballyPositioned { coordinates ->
                val bounds = coordinates.boundsInWindow()
                val visible = bounds.bottom > 0f && bounds.top < view.height &&
                    bounds.right > 0f && bounds.left < view.width
                if (viewportVisible != visible) viewportVisible = visible
            }
            .clip(shape)
            .graphicsLayer { this.alpha = alpha.value }
            .background(lerp(colors.container, colors.ink, .06f))
    )
}

internal data class Tones(
    val surface: Color,
    val container: Color,
    val ink: Color,
    val accent: Color,
    val onAccent: Color,
    val surfaceMid: Color = lerp(surface, ink, if (surface.luminance() > 0.5f) 0.05f else 0.07f),
    val surfaceHigh: Color = lerp(container, ink, if (surface.luminance() > 0.5f) 0.02f else 0.09f),
    val inkSecondary: Color = lerp(ink, surface, 0.28f),
    val inkMuted: Color = lerp(ink, surface, 0.40f),
    val accentSoft: Color = lerp(container, accent, 0.16f),
    val accentText: Color = accentText(accent, lerp(container, accent, 0.16f), ink)
) {
    val surfaceLow get() = container
    val selected get() = lerp(container, accent, .17f)
    val elevated get() = lerp(container, ink, .055f)
    val highlight get() = lerp(container, accent, .075f)
    val depth get() = Brush.verticalGradient(0f to container, .46f to highlight, 1f to surface)
    val borderSubtle: Color get() = ink.copy(alpha = if (surface.luminance() > .5f) .08f else .10f)
    /** Pale tonal ink for the stroke icons of the action dock: ink nudged toward accent. */
    val strokeInk get() = lerp(ink, accent, .22f)
}

enum class ThemeMode { System, Dark, Light }

internal val NeutralDark = Tones(
    surface = Color(0xFF101114),
    container = Color(0xFF17191E),
    ink = Color(0xFFF4F3F0),
    accent = Color(0xFF74A2FF),
    onAccent = Color(0xFF0B152B),
    surfaceMid = Color(0xFF1F222A),
    surfaceHigh = Color(0xFF232630),
    inkSecondary = Color(0xFFA7ABB5),
    inkMuted = Color(0xFF9499A7),
    accentSoft = Color(0xFF1E2E52),
    accentText = Color(0xFFB8CEFF)
)
internal val NeutralLight = Tones(
    surface = Color(0xFFF6F4EF),
    container = Color(0xFFFDFBF7),
    ink = Color(0xFF141518),
    accent = Color(0xFF0F52FF),
    onAccent = Color(0xFFFFFFFF),
    surfaceMid = Color(0xFFECE9E2),
    surfaceHigh = Color(0xFFF9F7F3),
    inkSecondary = Color(0xFF52555E),
    inkMuted = Color(0xFF5E616A),
    accentSoft = Color(0xFFDCE6FF),
    accentText = Color(0xFF0B3BC2)
)
internal val NeutralSelectionDark = Color(0xFF1E2E52)
internal val NeutralSelectionLight = Color(0xFFDCE6FF)
internal val NeutralMutedDark = Color(0xFF9499A7)
internal val NeutralMutedLight = Color(0xFF5E616A)

internal data class WaveThemeFlags(
    val isLight: Boolean = false,
    val isHighContrast: Boolean = false,
    val dynamicColors: Boolean = true
)

internal fun neutralTonesFor(light: Boolean, highContrast: Boolean): Tones = when {
    light -> if (highContrast) NeutralLightHighContrast else NeutralLight
    else -> if (highContrast) NeutralDarkHighContrast else NeutralDark
}

internal val LocalWaveThemeFlags = compositionLocalOf { WaveThemeFlags() }
internal val LocalWaveNeutralTones = compositionLocalOf { NeutralDark }

/** Compatibility bridge for non-Composable helpers; Composables should prefer [LocalWaveThemeFlags]. */
internal var isAppLightTheme by mutableStateOf(false)

/** Compatibility bridge for non-Composable helpers; Composables should prefer [LocalWaveThemeFlags]. */
internal var isHighContrast by mutableStateOf(false)

/** Compatibility bridge for non-Composable helpers; Composables should prefer [LocalWaveThemeFlags]. */
internal var dynamicColorsActive by mutableStateOf(true)

internal val stateError get() = if (isAppLightTheme) Color(0xFFB3261E) else Color(0xFFF2B8B5)
internal val stateErrorSoft get() = if (isAppLightTheme) Color(0xFFFDECEB) else Color(0xFF411B1B)
internal val stateWarning get() = if (isAppLightTheme) Color(0xFF8A5100) else Color(0xFFF5BE69)
internal val stateWarningSoft get() = if (isAppLightTheme) Color(0xFFFDF3DC) else Color(0xFF3B2A10)
internal val stateSuccess get() = if (isAppLightTheme) Color(0xFF0F6D45) else Color(0xFF7AD6A8)
internal val stateSuccessSoft get() = if (isAppLightTheme) Color(0xFFE3F5EC) else Color(0xFF143326)

internal const val AaContrast = 4.5f
internal const val AaaContrast = 7f

/** Contrast the accent guard asks for: AA normally, AAA when the system asks for more contrast. */
internal fun accentGuard(highContrast: Boolean = isHighContrast): Float = if (highContrast) AaaContrast else AaContrast

/** Pure black or white, whichever contrasts more with [background]. */
internal fun fullContrastInk(background: Color): Color = if (background.luminance() > .179f) Color.Black else Color.White

/** Neutral tones with full-contrast ink and an accent that keeps 7:1 on its surfaces and controls. */
internal fun highContrastTones(base: Tones): Tones {
    val surfaces = listOf(base.surface, base.container, base.surfaceMid, base.surfaceHigh)
    val ink = fullContrastInk(base.surface)
    val accent = accentLadder(base.accent, ink, listOf(base.surface, base.container, base.surfaceHigh), AaaContrast)
    val onAccent = fullContrastInk(accent)
    val accentText = accentLadder(base.accentText, ink, listOf(base.accentSoft), AaaContrast)
    val secondary = if (surfaces.all { contrast(ink, it) >= AaaContrast }) ink else base.inkSecondary
    val muted = if (surfaces.all { contrast(ink, it) >= AaaContrast }) ink else base.inkMuted
    return base.copy(
        ink = ink,
        accent = accent,
        onAccent = onAccent,
        inkSecondary = secondary,
        inkMuted = muted,
        accentText = accentText
    )
}

private val NeutralDarkHighContrast = highContrastTones(NeutralDark)
private val NeutralLightHighContrast = highContrastTones(NeutralLight)

internal val Neutral get() = neutralTonesFor(isAppLightTheme, isHighContrast)
internal val NeutralSelection get() = if (isAppLightTheme) NeutralSelectionLight else NeutralSelectionDark
internal val NeutralMuted get() = if (isHighContrast) Neutral.ink else if (isAppLightTheme) NeutralMutedLight else NeutralMutedDark

internal object DetailTokens {
    val editorialLabelGap = 12.dp
}

/** Returns the gap between the hero cover and the editorial label; titles without a label keep the approved rhythm. */
internal fun heroLabelGap(hasLabel: Boolean): Dp = if (hasLabel) DetailTokens.editorialLabelGap else 0.dp

/** Returns the gap above the hero title: the album title clears its cover; the playlist label already holds that gap. */
internal fun heroTitleGap(hasLabel: Boolean): Dp = if (hasLabel) 0.dp else DetailTokens.editorialLabelGap

/** Returns the row tones for an active track: a quiet fill over the surface tinted by the track palette, keeping 4.5:1 for its accent. */
internal fun activeTrackTones(base: Tones, music: Tones): Tones {
    val quiet = base.copy(container = base.surface)
    val tinted = quiet.copy(accent = music.accent)
    return if (contrast(tinted.accent, tinted.selected) >= 4.5f) tinted else quiet
}
internal object RadiusTokens {
    val thumb = 10.dp
    /** Icon tile inside cards and shortcut bars; was a 12.dp literal in nine places. */
    val iconTile = 12.dp
    val card = 14.dp
    /** Track row container; was a 16.dp literal in TrackShape and in thirteen other shapes. */
    val row = 16.dp
    val compactCard = 18.dp
    val mini = 20.dp
    /** Card row: the Library shortcut family and the editorial cards; was a 22.dp literal in 21 places. */
    val cardRow = 22.dp
    val recap = 24.dp
    val pill = 28.dp
    val sheet = 28.dp
}

internal object FloatingTokens {
    val miniRadius = RadiusTokens.mini
    val miniArtworkRadius = 12.dp
    val miniArtworkSize = 48.dp
    val miniInset = 10.dp
    val miniSeekHeight = 48.dp
    val miniInitialHeight = miniInset + miniArtworkSize + miniSeekHeight
    val orbitalTarget = 48.dp
    val orbitalFace = 40.dp
    val graphite = Color(0xFF22201D)
    val graphiteSelected = Color(0xFF383430)
    val graphiteInk = Color(0xFFEFECE6)
    // Missing/neutral covers use the same Cobalt/Alabaster brand fallback as the dynamic engine.
    val missingArtwork get() = if (isAppLightTheme) NeutralLight else NeutralDark
    val navigationHeight = 48.dp
    val navigationMaxWidth = 288.dp
    val navigationPadding = 4.dp
    val navigationTabPadding = 4.dp

    /** The standard capsule can grow to keep translated labels legible. */
    fun navigationWidth(available: Dp, widestLabel: Dp, slots: Int): Dp {
        val preferred = (widestLabel + navigationTabPadding * 2) * slots + navigationPadding * 2
        return preferred.coerceAtLeast(navigationMaxWidth).coerceAtMost(available)
    }

    fun navigationSlots(width: Dp, labelWidths: List<Dp>): List<Dp> {
        val count = labelWidths.size
        val equal = width / count
        val demand = labelWidths.map { (it + navigationTabPadding * 2 - navigationHeight).coerceAtLeast(0.dp) }
        if (equal <= navigationHeight || demand.max() + navigationHeight <= equal) return List(count) { equal }
        val remaining = width - navigationHeight * count
        val requested = demand.fold(0.dp, Dp::plus)
        val proportional = (remaining.value / requested.value).coerceAtMost(1f)
        val spare = (remaining - requested).coerceAtLeast(0.dp) / count
        return demand.map { navigationHeight + it * proportional + spare }
    }
    val surface get() = if (isAppLightTheme) Color(0xFFFFFFFF) else Color(0xFF22201D)
    val outline get() = if (isAppLightTheme) Color(0xFFDAD5C8) else Color(0xFF34302C)

    fun navigationSurface(context: Tones) =
        if (readableOn(context.surface) == Color.White) graphite else Color(0xFFF3F0EB)

    fun navigationSurface(context: Tones, music: Tones?, presence: Float): Color {
        val base = navigationSurface(context)
        val accent = music?.accent ?: return base
        val spread = maxOf(accent.red, accent.green, accent.blue) - minOf(accent.red, accent.green, accent.blue)
        val target = lerp(music.container, accent, if (base.luminance() < .2f) .42f else .22f)
        val amount = (.10f - spread * .04f - kotlin.math.abs(base.luminance() - target.luminance()) * .055f)
            .coerceIn(.04f, .10f)
        return lerp(base, target, amount * presence)
    }

    class NavigationColors(val surface: Color, val ink: Color, val selection: Color, val selectedInk: Color)

    /** Returns the capsule colors; the active label falls back toward [NavigationColors.ink] until it keeps 4.5:1 on its pill. */
    fun navigationColors(context: Tones, music: Tones?, presence: Float): NavigationColors {
        val surface = navigationSurface(context, music, presence)
        val dark = surface.luminance() < .25f
        val ink = if (dark) graphiteInk else readableOn(surface)
        val rawAccent = music?.accent ?: ink
        val guard = accentGuard()
        val contextualAccent = if (contrast(rawAccent, surface) >= guard) rawAccent
            else lerp(music?.container ?: surface, ink, .70f)
        val musicalAccent = lerp(ink, contextualAccent, presence)
        val idleSelection = if (dark) graphiteSelected else lerp(surface, ink, .14f)
        val selection = lerp(idleSelection, lerp(surface, musicalAccent, .15f), presence)
        val selectedInk = listOf(musicalAccent, lerp(musicalAccent, ink, .46f))
            .firstOrNull { contrast(it, selection) >= guard } ?: ink
        return NavigationColors(surface, ink, selection, selectedInk)
    }

    fun orbitalSurface(music: Tones) = lerp(music.surface, music.container, .32f)
    fun primaryControl(music: Tones) = music.accent

    fun navigationSelection(context: Tones): Color {
        val tint = if (context == Neutral) context.ink else context.accent
        return lerp(navigationSurface(context), tint, .27f)
    }

    fun miniTop(music: Tones) = lerp(music.container, music.accent, .13f)

    fun queue(music: Tones): Tones {
        val accent = if (contrast(music.accent, surface) >= 4.5f) music.accent
            else if (isAppLightTheme) NeutralLight.accent
            else lerp(music.container, Color.White, .48f)
        return Tones(Neutral.surface, surface, Neutral.ink, accent, readableOn(accent))
    }
}

private val NeutralOutline = Color(0xFF8C857B)
private val paletteCache = ConcurrentHashMap<String, Tones>()
private val remotePaletteCache = LinkedHashMap<String, Tones>()
private val artworkCache = ConcurrentHashMap<Int, ImageBitmap>()

internal fun contrast(a: Color, b: Color): Float {
    val first = a.luminance()
    val second = b.luminance()
    return (maxOf(first, second) + .05f) / (minOf(first, second) + .05f)
}

/**
 * Smallest alpha at or above [floor] that keeps [foreground] at [minContrast] over every backdrop.
 * The foreground is composited over the backdrop before measuring, matching what the renderer draws.
 */
internal fun contrastSafeAlpha(
    foreground: Color,
    backgrounds: List<Color>,
    minContrast: Float,
    floor: Float
): Float {
    fun passes(alpha: Float): Boolean = backgrounds.all { background ->
        contrast(foreground.copy(alpha = alpha).over(background), background) >= minContrast
    }
    val start = floor.coerceIn(0f, 1f)
    if (passes(start)) return start
    if (!passes(1f)) return 1f
    var low = start
    var high = 1f
    repeat(12) {
        val mid = (low + high) / 2f
        if (passes(mid)) high = mid else low = mid
    }
    return high
}

/** Lerp ladder toward ink until the color reaches [minContrast] against every given background, then ink, then black or white. */
private fun accentLadder(accent: Color, ink: Color, backgrounds: List<Color>, minContrast: Float = AaContrast): Color =
    (listOf(accent) + listOf(.25f, .45f, .65f).map { lerp(accent, ink, it) } + ink + listOf(Color.Black, Color.White))
        .let { ladder -> ladder.firstOrNull { c -> backgrounds.all { contrast(c, it) >= minContrast } }
            ?: ladder.maxBy { c -> backgrounds.minOf { contrast(c, it) } } }

/**
 * Accent of the main screens: the playing track's accent when it reads on the page, else a darkened or lightened step of it.
 * [minContrast] is 4.5:1 by default and 7:1 when the system asks for more contrast.
 */
internal fun screenAccent(
    music: Tones?, mediaLoaded: Boolean, page: Tones = Neutral, minContrast: Float = accentGuard()
): Color =
    if (!mediaLoaded || music == null) {
        if (minContrast <= AaContrast) page.accent
        else accentLadder(page.accent, page.ink, listOf(page.surface, page.container), minContrast)
    } else accentLadder(music.accent, page.ink, listOf(page.surface, page.container), minContrast)

/** Accent text over a tonal surface, nudged toward ink until it reaches [minContrast] (4.5:1, or 7:1 in high contrast). */
internal fun accentText(accent: Color, background: Color, ink: Color, minContrast: Float = accentGuard()): Color =
    accentLadder(accent, ink, listOf(background), minContrast)

internal val LocalScreenAccent = compositionLocalOf { Neutral.accent }

/** Accent family for root screens: neutral surfaces plus the current track's safe accent. */
internal val LocalScreenTones = compositionLocalOf { Neutral }

internal fun screenTonesFor(base: Tones, accent: Color): Tones {
    if (accent == base.accent) return base
    val soft = lerp(base.container, accent, if (isAppLightTheme) .16f else .26f)
    val text = accentText(accent, soft, base.ink)
    return base.copy(
        accent = accent,
        onAccent = readableOn(accent),
        accentSoft = soft,
        accentText = text
    )
}

internal fun contextualLight(seed: Color): Tones {
    val channelMin = minOf(seed.red, seed.green, seed.blue)
    val channelMax = maxOf(seed.red, seed.green, seed.blue)
    val range = (channelMax - channelMin).coerceAtLeast(.01f)
    val chroma = if (range < .06f) NeutralLight.accent else Color(
        (seed.red - channelMin) / range,
        (seed.green - channelMin) / range,
        (seed.blue - channelMin) / range
    )
    val surface = lerp(Color(0xFFECEADF), chroma, .08f)
    val container = lerp(Color(0xFFF7F5EE), chroma, .10f)
    val ink = Color(0xFF1A1715)
    val accent = (0..8).map { step ->
        lerp(chroma, Color(0xFF101522), .30f + step * .08f)
    }.firstOrNull { contrast(it, container) >= 4.5f } ?: NeutralLight.accent
    return Tones(surface, container, ink, accent, readableOn(accent))
}

internal fun contextual(seed: Color, light: Boolean): Tones {
    val channelMin = minOf(seed.red, seed.green, seed.blue)
    val channelMax = maxOf(seed.red, seed.green, seed.blue)
    val range = (channelMax - channelMin).coerceAtLeast(.01f)
    val chroma = if (range < .06f) seed else Color(
        (seed.red - channelMin) / range,
        (seed.green - channelMin) / range,
        (seed.blue - channelMin) / range
    )
    val tinted = lerp(seed, chroma, .24f)
    val anchor = if (light) Color(0xFFEABA59) else Color(0xFF080C10)
    val start = if (light) .64f else .65f
    val highlight = lerp(tinted, Color.White, .48f)
    // V9-04-F01 tonal protection: pull the surface toward its anchor until the mini player labels keep 4.5:1.
    val candidates = (0..9).map { step ->
        val surface = lerp(tinted, anchor, start + (1f - start) * step / 9f)
        val ink = if (contrast(surface, Color(0xFF14100A)) >= 4.5f) Color(0xFF14100A) else Color.White
        val container = lerp(surface, ink, .10f)
        val accent = if (light) Color(0xFF291A04)
            else if (contrast(highlight, container) >= 4.5f) highlight else Color.White
        Tones(surface, container, ink, accent, readableOn(accent))
    }
    return candidates.firstOrNull { miniLabelsLegible(it) } ?: candidates.last()
}

/**
 * Translucency of the floating surfaces in the Hybrid and Tonal continuity modes (Adaptive Hybrid Option F).
 * High enough that content text behind them stays below a 1.08:1 ghost contrast (V16-02), with the mini player
 * still more opaque than the navigation.
 */
internal const val MiniTranslucency = .99f
internal const val NavigationTranslucency = .985f

/** Contrast between content text of any color seen through a surface at [opacity]: lower means less legible. */
internal fun ghostContrast(surface: Color, opacity: Float): Float =
    contrast(surface.copy(alpha = opacity).over(Color.White), surface.copy(alpha = opacity).over(Color.Black))

/** Returns the palette as [tones] renders it: the ink is recomputed against the container. */
internal fun rendered(palette: Tones) =
    Tones(palette.surface, palette.container, readableOn(palette.container), palette.accent, readableOn(palette.accent))

/** True when both mini player labels keep 4.5:1 on both gradient stops over the lightest and darkest content. */
internal fun miniLabelsLegible(palette: Tones, opacity: Float = MiniTranslucency): Boolean {
    val colors = rendered(palette)
    val labels = listOf(colors.ink, lerp(colors.ink, colors.container, .12f))
    return listOf(FloatingTokens.miniTop(colors), miniPlayerBase(colors)).all { stop ->
        labels.all { label ->
            listOf(Color.White, Color.Black).all { translucentContrast(label, stop, opacity, it) >= 4.5f }
        }
    }
}

// UI-layer mapping from the domain's neutral artwork key to the bundled drawable.
@DrawableRes
internal fun artDrawable(key: ArtKey): Int = when (key) {
    ArtKey.Jade -> R.drawable.jade
    ArtKey.Mustard -> R.drawable.mustard
    ArtKey.Amber -> R.drawable.amber
    ArtKey.Neon -> R.drawable.neon
    ArtKey.Night -> R.drawable.destaque_noite
    ArtKey.Focus -> R.drawable.destaque_foco
}

private fun paletteFlagsKey(): String = "${dynamicColorsActive}:${isHighContrast}"

private fun loadTones(resources: Resources, record: Record, light: Boolean): Tones {
    val drawable = artDrawable(record.art)
    val key = "$drawable:$light:${paletteFlagsKey()}"
    return paletteCache.computeIfAbsent(key) {
        Trace.beginSection("Wave.palette")
        try {
            val bitmap = BitmapFactory.decodeResource(resources, drawable, BitmapFactory.Options().apply { inSampleSize = 16 })
            val seed = bitmap?.let { DynamicPaletteEngine.extractSeedColor(it) }
            bitmap?.recycle()
            if (!dynamicColorsActive) brandTones(light) else DynamicPaletteEngine.dynamicTones(seed, light, isHighContrast)
        } finally {
            Trace.endSection()
        }
    }
}

private fun sampleTones(bitmap: Bitmap, light: Boolean): Tones {
    val seed = DynamicPaletteEngine.extractSeedColor(bitmap)
    return if (!dynamicColorsActive) brandTones(light)
    else DynamicPaletteEngine.dynamicTones(seed, light, isHighContrast)
}

@Composable
internal fun WarmCatalogArtwork(records: List<Record>) {
    val resources = LocalResources.current
    val light = LocalWaveThemeFlags.current.isLight
    LaunchedEffect(resources, records, light) {
        withContext(Dispatchers.Default) {
            for (record in records) {
                loadTones(resources, record, light)
                val drawable = artDrawable(record.art)
                if (artworkCache[drawable] == null) {
                    Trace.beginSection("Wave.coverDecode")
                    try {
                        BitmapFactory.decodeResource(resources, drawable)?.asImageBitmap()?.let {
                            artworkCache.putIfAbsent(drawable, it)
                        }
                    } finally {
                        Trace.endSection()
                    }
                }
            }
        }
    }
}

private val googleArtworkSize = Regex("""=(w\d+-h\d+|s\d+)[^/]*$""")
private val videoArtwork = Regex("""^/(vi|vi_webp)/([A-Za-z0-9_-]{11})/([a-z0-9_]+default)\.(jpg|webp)$""")

/** Stable decode size for a destination width; avoids requesting a new size while a shared cover is scaling. */
internal fun artworkRequestSize(widthPx: Float): Int = when {
    widthPx <= 544f -> 544
    widthPx <= 960f -> 960
    else -> 1080
}

internal fun preferredArtworkUrl(url: String, pixels: Int): String {
    val uri = runCatching { URI(url) }.getOrNull() ?: return url
    if (uri.scheme != "https" || uri.rawFragment != null) return url
    val host = uri.host ?: return url
    if (host == "i.ytimg.com") {
        val match = videoArtwork.matchEntire(uri.rawPath) ?: return url
        val variant = if (pixels > 640) "sddefault" else "hqdefault"
        return "https://i.ytimg.com/vi/${match.groupValues[2]}/$variant.jpg"
    }
    if (uri.rawQuery != null) return url
    if (!host.endsWith(".googleusercontent.com") && !host.endsWith(".ggpht.com") && host != "yt3.ggpht.com") return url
    val target = pixels.coerceAtLeast(120)
    return if (googleArtworkSize.containsMatchIn(url)) {
        url.replace(googleArtworkSize, "=w$target-h$target-l90-rj")
    } else {
        "$url=w$target-h$target-l90-rj"
    }
}

/**
 * Warms only the artwork-cache entries for the current and adjacent queue items. It never resolves
 * audio streams and uses the same preferred URL/size as [CatalogArtwork], so a track change can
 * crossfade from an image already in memory instead of flashing its placeholder.
 */
@Composable
internal fun WarmPlaybackArtwork(playback: Playback) {
    val context = LocalContext.current
    val trackIds = listOf(
        playback.queue.getOrNull(playback.index - 1),
        playback.queue.getOrNull(playback.index),
        playback.queue.getOrNull(playback.index + 1)
    ).mapNotNull { track -> track?.let { it.id to it.record.artworkUrl } }
    LaunchedEffect(context, trackIds) {
        val urls = trackIds.mapNotNull { it.second }.distinct()
        if (urls.isEmpty()) return@LaunchedEffect
        val requestSize = 1080
        withContext(Dispatchers.IO) {
            for (url in urls) {
                val request = ImageRequest.Builder(context)
                    .data(preferredArtworkUrl(url, requestSize))
                    .size(requestSize)
                    .allowHardware(true)
                    .build()
                runCatching { context.imageLoader.enqueue(request) }
            }
        }
    }
}

/**
 * Hardware-friendly vertical edge fade using conditional [CompositingStrategy.Offscreen]
 * and cached [BlendMode.DstIn] gradient so scrolling content dissolves transparently into
 * any dynamic artwork gradient or Warm Obsidian backdrop without color banding.
 */
internal fun Modifier.verticalEdgeFade(
    topFade: Dp = 18.dp,
    bottomFade: Dp = 28.dp,
    enabledProvider: () -> Boolean = { true }
): Modifier = this
    .graphicsLayer {
        compositingStrategy = if (enabledProvider()) CompositingStrategy.Offscreen else CompositingStrategy.Auto
    }
    .drawWithCache {
        val topPx = topFade.toPx()
        val bottomPx = bottomFade.toPx()
        val h = size.height
        val topStop = if (h > 0f && topPx > 0f) (topPx / h).coerceIn(0f, 0.45f) else 0f
        val bottomStop = if (h > 0f && bottomPx > 0f) (1f - bottomPx / h).coerceIn(0.55f, 1f) else 1f
        val fadeBrush = Brush.verticalGradient(
            0f to if (topStop > 0f) Color.Transparent else Color.Black,
            topStop to Color.Black,
            bottomStop to Color.Black,
            1f to if (bottomStop < 1f) Color.Transparent else Color.Black
        )
        onDrawWithContent {
            drawContent()
            if (enabledProvider() && (topStop > 0f || bottomStop < 1f)) {
                drawRect(brush = fadeBrush, blendMode = BlendMode.DstIn)
            }
        }
    }

/**
 * Horizontal edge fade for marquee rows and horizontal chip rails, mirrored in RTL.
 */
internal fun Modifier.horizontalEdgeFade(
    startFade: Dp = 20.dp,
    endFade: Dp = 20.dp,
    enabled: Boolean = true
): Modifier = this
    .graphicsLayer {
        compositingStrategy = if (enabled) CompositingStrategy.Offscreen else CompositingStrategy.Auto
    }
    .drawWithContent {
        drawContent()
        if (enabled && size.width > 0f) {
            val rtl = layoutDirection == androidx.compose.ui.unit.LayoutDirection.Rtl
            val leftPx = (if (rtl) endFade else startFade).toPx()
            val rightPx = (if (rtl) startFade else endFade).toPx()
            val w = size.width
            val leftStop = (leftPx / w).coerceIn(0f, 0.45f)
            val rightStop = (1f - rightPx / w).coerceIn(0.55f, 1f)
            if (leftStop > 0f || rightStop < 1f) {
                val brush = Brush.horizontalGradient(
                    0f to if (leftStop > 0f) Color.Transparent else Color.Black,
                    leftStop to Color.Black,
                    rightStop to Color.Black,
                    1f to if (rightStop < 1f) Color.Transparent else Color.Black
                )
                drawRect(brush = brush, blendMode = BlendMode.DstIn)
            }
        }
    }

/** Where a cover request currently stands: which URL variant and which retry round. */
internal data class ArtworkAttempt(val candidate: Int, val round: Int)

/** Extra full passes over the candidate URLs before the cover rests until the next resume. */
internal const val ArtworkRetryRounds = 3

/** Backoff before a new retry round: 1s, 2s, 4s, then capped at 8s. */
internal fun artworkRetryDelayMs(round: Int): Long =
    (1_000L shl round.coerceIn(0, 3)).coerceAtMost(8_000L)

/**
 * Next URL/round to try after a failure, or null when the retries are spent. A round walks every
 * candidate once (optimised size, then the original URL) before the next round starts over.
 */
internal fun nextArtworkAttempt(
    candidates: Int,
    current: ArtworkAttempt,
    rounds: Int = ArtworkRetryRounds
): ArtworkAttempt? = when {
    candidates <= 0 -> null
    current.candidate < candidates - 1 -> current.copy(candidate = current.candidate + 1)
    current.round < rounds -> ArtworkAttempt(candidate = 0, round = current.round + 1)
    else -> null
}

/** A cover request plus the callbacks that advance its retries. */
private class ArtworkLoader(
    val request: ImageRequest,
    val onSuccess: () -> Unit,
    val onError: () -> Unit
)

/**
 * Loads a cover with a retry policy instead of giving up on the first failure: the optimised URL is
 * tried first, then the URL as the catalog provided it, then both again with backoff. A cover that
 * ran out of retries is requested once more when the app returns to the foreground, so a flaky
 * connection does not leave a permanent placeholder on screen.
 */
@Composable
private fun rememberArtworkLoader(
    url: String,
    sizePx: Int,
    fadeMs: Int,
    onLoaded: (() -> Unit)?
): ArtworkLoader {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current
    val candidates = remember(url, sizePx) { listOf(preferredArtworkUrl(url, sizePx), url).distinct() }
    var attempt by remember(url) { mutableStateOf(ArtworkAttempt(candidate = 0, round = 0)) }
    var exhausted by remember(url) { mutableStateOf(false) }
    var generation by remember(url) { mutableIntStateOf(0) }
    val activeUrl = candidates[attempt.candidate.coerceIn(0, candidates.lastIndex)]

    DisposableEffect(lifecycleOwner, url) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME && exhausted) {
                exhausted = false
                attempt = ArtworkAttempt(candidate = 0, round = 0)
                generation++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val request = remember(context, activeUrl, sizePx, fadeMs, generation) {
        ImageRequest.Builder(context)
            .data(activeUrl)
            .size(sizePx)
            .allowHardware(true)
            .crossfade(fadeMs)
            // A retry must reach the network again instead of reusing the identical request.
            .apply { if (generation > 0) memoryCacheKey("$activeUrl#$generation") }
            .build()
    }

    return ArtworkLoader(
        request = request,
        onSuccess = { onLoaded?.invoke() },
        onError = {
            val next = nextArtworkAttempt(candidates.size, attempt)
            when {
                next == null -> exhausted = true
                next.round != attempt.round -> scope.launch {
                    delay(artworkRetryDelayMs(attempt.round))
                    attempt = next
                    generation++
                }
                else -> {
                    attempt = next
                    generation++
                }
            }
        }
    )
}

@Composable
internal fun CatalogArtwork(
    drawable: Int,
    modifier: Modifier = Modifier,
    url: String? = null,
    decodePx: Int? = null,
    placeholder: Tones? = null,
    showPlaceholderIcon: Boolean = true,
    onLoaded: (() -> Unit)? = null,
    contentAlignment: Alignment = Alignment.Center
) {
    val bitmap = artworkCache[drawable]
    val fallback = placeholder ?: FloatingTokens.missingArtwork
    if (url != null) {
        val fadeMs = if (MotionSystem.reducedMotion()) 0 else MotionSystem.state
        if (decodePx != null) {
            val capped = decodePx.coerceIn(120, 1080)
            val loader = rememberArtworkLoader(url, capped, fadeMs, onLoaded)
            Box(modifier) {
                Box(
                    Modifier.matchParentSize().background(fallback.container),
                    contentAlignment = Alignment.Center
                ) {
                    if (showPlaceholderIcon) Icon(
                        Icons.Default.MusicNote,
                        null,
                        Modifier.size(20.dp),
                        fallback.ink.copy(alpha = .55f)
                    )
                }
                AsyncImage(
                    model = loader.request,
                    contentDescription = null,
                    modifier = Modifier.matchParentSize(),
                    contentScale = ContentScale.Crop,
                    alignment = contentAlignment,
                    onSuccess = { loader.onSuccess() },
                    onError = { loader.onError() }
                )
            }
        } else {
            BoxWithConstraints(modifier) {
                val pixels = with(LocalDensity.current) { maxWidth.toPx() }
                val requestedSize = artworkRequestSize(pixels)
                val loader = rememberArtworkLoader(url, requestedSize, fadeMs, onLoaded)
                val iconSize = (maxWidth * .28f).coerceIn(18.dp, 40.dp)
                Box(
                    Modifier.matchParentSize().background(fallback.container),
                    contentAlignment = Alignment.Center
                ) {
                    if (showPlaceholderIcon) Icon(
                        Icons.Default.MusicNote,
                        null,
                        Modifier.size(iconSize),
                        fallback.ink.copy(alpha = .55f)
                    )
                }
                AsyncImage(
                    model = loader.request,
                    contentDescription = null,
                    modifier = Modifier.matchParentSize(),
                    contentScale = ContentScale.Crop,
                    alignment = contentAlignment,
                    onSuccess = { loader.onSuccess() },
                    onError = { loader.onError() }
                )
            }
        }
    } else if (bitmap == null) {
        Image(painterResource(drawable), null, modifier, contentScale = ContentScale.Crop, alignment = contentAlignment)
    } else {
        Image(bitmap, null, modifier, contentScale = ContentScale.Crop, alignment = contentAlignment)
    }
}

@Composable
internal fun tones(record: Record?, fallback: Tones = LocalWaveNeutralTones.current, forceDark: Boolean = false): Tones {
    val resources = LocalResources.current
    val context = LocalContext.current
    val themeFlags = LocalWaveThemeFlags.current
    val light = if (forceDark) false else themeFlags.isLight
    val dynamic = themeFlags.dynamicColors
    val highContrast = themeFlags.isHighContrast
    val flags = "${dynamic}:${highContrast}"
    val url = record?.artworkUrl
    val cacheKey = url?.let { "$it:$light:$flags" }
    val localKey = record?.let { "${artDrawable(it.art)}:$light:$flags" }
    val artKey: Any? = cacheKey ?: (record?.art to light to flags)
    val cached = if (cacheKey == null) localKey?.let { paletteCache[it] }
        else synchronized(remotePaletteCache) { remotePaletteCache[cacheKey] }
    // Keep the previous track's resolved palette while the next cover is loading, so changing
    // songs transitions cover-to-cover instead of flashing brand blue first.
    val lastResolved = remember(light, flags) { mutableStateOf<Tones?>(null) }
    val initial = cached ?: lastResolved.value
        ?: if (record == null) fallback else if (!dynamic) brandTones(light, highContrast) else fallback
    var raw by remember(light, flags, record?.id, url) { mutableStateOf(initial) }
    LaunchedEffect(artKey, fallback, light, flags, dynamic, highContrast) {
        val resolved = when {
            cached != null -> cached
            record == null -> fallback
            !dynamic -> brandTones(light, highContrast)
            url != null && cacheKey != null -> {
                val request = ImageRequest.Builder(context).data(url).size(48).allowHardware(false).build()
                val result = context.imageLoader.execute(request) as? SuccessResult
                if (result == null) DynamicPaletteEngine.dynamicTones(null, light, highContrast) else withContext(Dispatchers.Default) {
                    val sampled = sampleTones(result.image.toBitmap(), light)
                    sampled.also {
                        synchronized(remotePaletteCache) {
                            if (remotePaletteCache.size >= 64) remotePaletteCache.remove(remotePaletteCache.keys.first())
                            remotePaletteCache[cacheKey] = it
                        }
                    }
                }
            }
            else -> withContext(Dispatchers.Default) {
                loadTones(resources, record, light)
            }
        }
        lastResolved.value = resolved
        raw = resolved
    }
    if (PlaybackProbe.arm == PlaybackProbe.Arm.Color) return raw
    return key(light, flags, record?.id, url) {
        val colorSpec: AnimationSpec<Color> = MotionSystem.colorSpec()
        val surface by animateColorAsState(raw.surface, colorSpec, label = "surface")
        val container by animateColorAsState(raw.container, colorSpec, label = "container")
        val ink by animateColorAsState(raw.ink, colorSpec, label = "ink")
        val accent by animateColorAsState(raw.accent, colorSpec, label = "accent")
        val onAccent by animateColorAsState(raw.onAccent, colorSpec, label = "on-accent")
        val surfaceMid by animateColorAsState(raw.surfaceMid, colorSpec, label = "surface-mid")
        val surfaceHigh by animateColorAsState(raw.surfaceHigh, colorSpec, label = "surface-high")
        val inkSecondary by animateColorAsState(raw.inkSecondary, colorSpec, label = "ink-secondary")
        val inkMuted by animateColorAsState(raw.inkMuted, colorSpec, label = "ink-muted")
        val accentSoft by animateColorAsState(raw.accentSoft, colorSpec, label = "accent-soft")
        val accentText by animateColorAsState(raw.accentText, colorSpec, label = "accent-text")
        Tones(surface, container, ink, accent, onAccent, surfaceMid, surfaceHigh, inkSecondary, inkMuted, accentSoft, accentText)
    }
}

internal fun readableOn(background: Color): Color =
    if (contrast(Color(0xFF101010), background) >= 4.5f) Color(0xFF101010) else Color.White

/** Preserves the accent hue while nudging it toward readable ink until body-text contrast is met. */
internal fun readableAccentText(
    accent: Color,
    background: Color,
    minimum: Float = 4.5f
): Color {
    var candidate = accent
    repeat(16) {
        if (contrast(candidate, background) >= minimum) return candidate
        candidate = lerp(candidate, readableOn(background), .12f)
    }
    return readableOn(background)
}

@Composable
internal fun WaveTheme(
    mode: ThemeMode = ThemeMode.Dark,
    dynamicColorsEnabled: Boolean = true,
    content: @Composable () -> Unit
) {
    val light = when (mode) {
        ThemeMode.Light -> true
        ThemeMode.Dark -> false
        ThemeMode.System -> !androidx.compose.foundation.isSystemInDarkTheme()
    }
    val highContrast = systemWantsMoreContrast(LocalContext.current)
    val themeFlags = WaveThemeFlags(
        isLight = light,
        isHighContrast = highContrast,
        dynamicColors = dynamicColorsEnabled
    )
    val neutralTones = neutralTonesFor(light, highContrast)
    // Keep legacy top-level flags in sync for non-Composable palette helpers during incremental migration.
    isAppLightTheme = light
    isHighContrast = highContrast
    dynamicColorsActive = dynamicColorsEnabled
    val baseScheme = if (light) {
        lightColorScheme(
            surface = NeutralLight.surface, background = NeutralLight.surface, onSurface = NeutralLight.ink,
            onBackground = NeutralLight.ink, primary = NeutralLight.accent, onPrimary = NeutralLight.onAccent,
            primaryContainer = NeutralLight.accentSoft, onPrimaryContainer = NeutralLight.accentText,
            secondary = NeutralLight.inkSecondary, onSecondary = Color.White,
            secondaryContainer = NeutralLight.accentSoft, onSecondaryContainer = NeutralLight.accentText,
            tertiary = NeutralLight.accent, onTertiary = NeutralLight.onAccent,
            tertiaryContainer = NeutralLight.accentSoft, onTertiaryContainer = NeutralLight.accentText,
            surfaceVariant = NeutralLight.surfaceMid, onSurfaceVariant = NeutralMutedLight,
            surfaceContainerLow = NeutralLight.container, surfaceContainer = NeutralLight.surfaceMid,
            surfaceContainerHigh = NeutralLight.surfaceHigh, surfaceContainerHighest = NeutralSelectionLight,
            outline = NeutralMutedLight, outlineVariant = lerp(NeutralLight.surfaceMid, NeutralLight.ink, .12f)
        )
    } else {
        darkColorScheme(
            surface = NeutralDark.surface, background = NeutralDark.surface, onSurface = NeutralDark.ink,
            onBackground = NeutralDark.ink, primary = NeutralDark.accent, onPrimary = NeutralDark.onAccent,
            primaryContainer = NeutralDark.accentSoft, onPrimaryContainer = NeutralDark.accentText,
            secondary = NeutralDark.inkSecondary, onSecondary = NeutralDark.surface,
            secondaryContainer = NeutralDark.accentSoft, onSecondaryContainer = NeutralDark.accentText,
            tertiary = NeutralDark.accent, onTertiary = NeutralDark.onAccent,
            tertiaryContainer = NeutralDark.accentSoft, onTertiaryContainer = NeutralDark.accentText,
            surfaceVariant = NeutralDark.surfaceMid, onSurfaceVariant = NeutralMutedDark,
            surfaceContainerLow = NeutralDark.container, surfaceContainer = NeutralDark.surfaceMid,
            surfaceContainerHigh = NeutralDark.surfaceHigh, surfaceContainerHighest = NeutralSelectionDark,
            outline = NeutralOutline, outlineVariant = lerp(NeutralDark.surfaceMid, NeutralDark.ink, .14f)
        )
    }
    val scheme = if (!highContrast) baseScheme else neutralTones.let { n ->
        baseScheme.copy(onSurface = n.ink, onBackground = n.ink, onSurfaceVariant = n.ink, primary = n.accent, tertiary = n.accent)
    }
    CompositionLocalProvider(
        LocalWaveThemeFlags provides themeFlags,
        LocalWaveNeutralTones provides neutralTones
    ) {
        MaterialExpressiveTheme(
            motionScheme = MotionScheme.expressive(),
            colorScheme = scheme,
            typography = WaveTypography, content = content
        )
    }
}

internal data class ArtworkTransition(val shared: SharedTransitionScope, val visibility: AnimatedVisibilityScope)
internal val LocalArtworkTransition = compositionLocalOf<ArtworkTransition?> { null }

@Composable
internal fun Cover(record: Record, modifier: Modifier = Modifier, radius: Int = 14, sharedKey: String? = null) {
    val transition = LocalArtworkTransition.current
    val artwork = if (transition != null && sharedKey != null) with(transition.shared) {
        Modifier.sharedElement(
            sharedContentState = rememberSharedContentState(sharedKey),
            animatedVisibilityScope = transition.visibility,
            boundsTransform = { _, _ -> MotionSystem.spatialSpec() }
        ).then(modifier)
    } else modifier
    CatalogArtwork(artDrawable(record.art), artwork.clip(RoundedCornerShape(radius.dp)), record.artworkUrl)
}

@Composable
internal fun Glyph(icon: ImageVector, label: String, tint: Color, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.size(48.dp)) {
        Icon(icon, label, tint = tint)
    }
}

@Composable
internal fun TonalPlayButton(
    colors: Tones, onClick: () -> Unit, label: String, modifier: Modifier = Modifier,
    playing: Boolean = false, shape: androidx.compose.ui.graphics.Shape = CircleShape
) {
    val interaction = remember { MutableInteractionSource() }
    val fill = lerp(colors.container, colors.accent, .78f)
    IconButton(onClick, modifier.size(48.dp).tactilePress(interaction, .90f), interactionSource = interaction) {
        Box(Modifier.size(38.dp).background(fill, shape), contentAlignment = Alignment.Center) {
            Icon(if (playing) Icons.Default.Pause else Icons.Default.PlayArrow, label,
                Modifier.size(22.dp), readableOn(fill))
        }
    }
}

@Composable
internal fun ContentTopBar(
    title: String, colors: Tones, back: () -> Unit, titleOpacity: Float = 1f,
    titleStyle: androidx.compose.ui.text.TextStyle? = null,
    actions: @Composable RowScope.() -> Unit = {}
) {
    Row(Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
            Box(
                Modifier.size(42.dp)
                    .background(colors.surface.copy(alpha = .72f), CircleShape)
                    .border(0.75.dp, colors.ink.copy(alpha = .14f), CircleShape)
            )
            Glyph(Icons.AutoMirrored.Filled.ArrowBack, androidx.compose.ui.res.stringResource(R.string.back), colors.ink, back)
        }
        if (titleOpacity > 0f) {
            Text(title, Modifier.weight(1f).padding(start = 8.dp).graphicsLayer { alpha = titleOpacity },
                color = colors.ink, style = titleStyle ?: MaterialTheme.typography.titleLarge,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        } else Spacer(Modifier.weight(1f))
        actions()
    }
}

@Composable
internal fun MusicActionGroup(
    colors: Tones,
    saved: Boolean,
    play: () -> Unit,
    save: (() -> Unit)?,
    shuffle: (() -> Unit)?,
    primaryLabel: String? = null,
    primaryIcon: ImageVector = StrokeIcons.Play,
    leading: (@Composable () -> Unit)? = null,
    download: (@Composable () -> Unit)? = null,
    more: (@Composable (secondaryInMenu: Boolean) -> Unit)? = null
) {
    val haptics = LocalHapticFeedback.current
    val isDark = readableOn(colors.surface) == Color.White
    val dockFill = lerp(colors.surface, if (isDark) Color.Black else colors.ink, if (isDark) .34f else .08f)
    val effectiveLabel = primaryLabel ?: androidx.compose.ui.res.stringResource(
        if (primaryIcon == StrokeIcons.Pause) R.string.pause else R.string.play
    )
    // Narrow screens give the icon group a larger share (still fixed) so four icons keep fitting.
    val narrow = isNarrowPhoneWidth(windowWidthDp())
    // Action Bar Pill: tonal dock, primary pill with a fixed width share (label changes never resize it)
    // and the secondary stroke icons evenly distributed over the remaining width.
    Row(
        Modifier.fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .height(64.dp)
            .clip(CircleShape)
            .background(dockFill)
            .padding(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        val primaryInteraction = remember { MutableInteractionSource() }
        Button(
            onClick = play,
            modifier = Modifier
                .weight(1f)
                .height(52.dp)
                .tactilePress(primaryInteraction, .95f)
                .semantics { contentDescription = effectiveLabel },
            shape = CircleShape,
            interactionSource = primaryInteraction,
            colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = colors.onAccent),
            contentPadding = PaddingValues(horizontal = 12.dp)
        ) {
            AnimatedContent(
                targetState = primaryIcon to effectiveLabel,
                modifier = Modifier.clearAndSetSemantics {},
                transitionSpec = {
                    if (MotionSystem.reducedMotion()) fadeIn(snap()) togetherWith fadeOut(snap())
                    else fadeIn(tween(MotionSystem.feedback)) togetherWith fadeOut(tween(MotionSystem.feedback))
                },
                contentAlignment = Alignment.Center,
                label = "primary-action-morph"
            ) { (icon, text) ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(icon, contentDescription = null, Modifier.size(22.dp))
                    Text(
                        text,
                        Modifier.weight(1f, fill = false),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = androidx.compose.ui.text.font.FontWeight.Medium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
        val hasSecondaryActions = shuffle != null || leading != null || download != null || save != null || more != null
        if (hasSecondaryActions) {
            val slot = Modifier.weight(1f)
            Row(
                Modifier.weight(if (narrow) 1.3f else 1f),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (shuffle != null) {
                    Box(slot, contentAlignment = Alignment.Center) {
                        Glyph(StrokeIcons.Shuffle, androidx.compose.ui.res.stringResource(R.string.play_shuffled), colors.strokeInk, shuffle)
                    }
                }
                if (leading != null) {
                    Box(slot, contentAlignment = Alignment.Center) { leading() }
                }
                if (download != null) {
                    Box(slot, contentAlignment = Alignment.Center) { download() }
                }
                if (save != null) {
                    Box(slot, contentAlignment = Alignment.Center) {
                        IconButton(
                            onClick = {
                                haptics.performHapticFeedback(
                                    if (saved) HapticFeedbackType.ToggleOff else HapticFeedbackType.ToggleOn
                                )
                                save()
                            },
                            modifier = Modifier.size(48.dp)
                        ) {
                            AnimatedContent(
                                targetState = saved,
                                transitionSpec = {
                                    if (MotionSystem.reducedMotion()) fadeIn(snap()) togetherWith fadeOut(snap())
                                    else (fadeIn(tween(MotionSystem.feedback)) + scaleIn(initialScale = .82f, animationSpec = tween(MotionSystem.feedback)))
                                        .togetherWith(fadeOut(tween(MotionSystem.feedback)))
                                },
                                label = "save-morph"
                            ) { isSaved ->
                                Icon(
                                    if (isSaved) StrokeIcons.HeartFilled else StrokeIcons.Heart,
                                    androidx.compose.ui.res.stringResource(
                                        if (isSaved) R.string.remove_from_library else R.string.save_to_library
                                    ),
                                    Modifier.size(24.dp),
                                    tint = if (isSaved) colors.accent else colors.strokeInk
                                )
                            }
                        }
                    }
                }
                if (more != null) {
                    Box(slot, contentAlignment = Alignment.Center) { more(false) }
                }
            }
        }
    }
}

@Composable
internal fun WaveMark(
    size: Dp = 56.dp,
    modifier: Modifier = Modifier
) {
    val themeFlags = LocalWaveThemeFlags.current
    val neutralTones = LocalWaveNeutralTones.current
    val markBackdrop = if (themeFlags.isLight) Color.White else neutralTones.surfaceLow
    val markShape = RoundedCornerShape(percent = 24)
    Box(
        modifier = modifier
            .size(size)
            .clip(markShape)
            .background(markBackdrop)
            .border(1.dp, neutralTones.borderSubtle, markShape),
        contentAlignment = Alignment.Center
    ) {
        Image(
            painter = painterResource(R.drawable.ic_wave_mark),
            contentDescription = null,
            modifier = Modifier.fillMaxSize()
        )
    }
}

@Composable
internal fun WaveChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    tones: Tones = LocalScreenTones.current,
    labelWrap: Boolean = false
) {
    val haptics = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    val shape = CircleShape
    val bg = if (selected) tones.accentSoft else tones.surfaceLow
    val fg = if (selected) tones.accentText else tones.inkSecondary
    val border = if (selected) tones.accent.copy(alpha = .25f) else tones.borderSubtle
    Row(
        modifier = modifier
            .heightIn(min = 48.dp)
            .tactilePress(interaction, .97f)
            .clip(shape)
            .background(bg)
            .border(1.dp, border, shape)
            .clickable(interactionSource = interaction, indication = ripple(), role = androidx.compose.ui.semantics.Role.Tab) {
                haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                onClick()
            }
            .padding(horizontal = 15.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = if (labelWrap) Arrangement.Center else Arrangement.spacedBy(6.dp)
    ) {
        if (selected) {
            Icon(Icons.Default.Check, null, Modifier.size(16.dp), fg)
        } else if (icon != null) {
            Icon(icon, null, Modifier.size(16.dp), fg)
        }
        Text(
            label,
            color = fg,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (selected) androidx.compose.ui.text.font.FontWeight.SemiBold else androidx.compose.ui.text.font.FontWeight.Medium,
            maxLines = if (labelWrap) 2 else 1,
            softWrap = labelWrap,
            overflow = TextOverflow.Ellipsis,
            textAlign = if (labelWrap) androidx.compose.ui.text.style.TextAlign.Center else androidx.compose.ui.text.style.TextAlign.Unspecified
        )
    }
}

@Composable
internal fun StudioSearchField(
    value: String,
    onValueChange: (String) -> Unit,
    hint: String,
    onSearch: () -> Unit,
    modifier: Modifier = Modifier,
    useOuterInsets: Boolean = true,
    backgroundColor: Color = Neutral.surfaceMid,
    onFocusChange: (Boolean) -> Unit = {}
) {
    var focused by remember { mutableStateOf(false) }
    val inset by animateDpAsState(if (focused) 8.dp else 16.dp, MotionSystem.spatialSpec(), label = "campo de busca")
    TextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.fillMaxWidth()
            .heightIn(min = 52.dp)
            .then(if (useOuterInsets) Modifier.padding(horizontal = inset, vertical = 8.dp) else Modifier)
            .border(1.dp, Neutral.borderSubtle, RoundedCornerShape(RadiusTokens.pill))
            .onFocusChanged {
                focused = it.hasFocus
                onFocusChange(it.hasFocus)
            },
        placeholder = { Text(hint, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
        trailingIcon = {
            if (value.isNotBlank()) {
                Glyph(Icons.Default.Close, androidx.compose.ui.res.stringResource(R.string.clear_search), Neutral.ink) {
                    onValueChange("")
                }
            }
        },
        singleLine = true,
        shape = RoundedCornerShape(RadiusTokens.pill),
        colors = TextFieldDefaults.colors(
            focusedContainerColor = backgroundColor,
            unfocusedContainerColor = backgroundColor,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent
        ),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { onSearch() })
    )
}

internal fun formatTime(seconds: Int): String {
    val safe = seconds.coerceAtLeast(0)
    val hours = safe / 3600
    return if (hours > 0) {
        "$hours:${((safe % 3600) / 60).toString().padStart(2, '0')}:${(safe % 60).toString().padStart(2, '0')}"
    } else {
        "${safe / 60}:${(safe % 60).toString().padStart(2, '0')}"
    }
}

@Composable
internal fun Equalizer(playing: Boolean, color: Color) {
    val active = MotionSystem.decorative(playing)
    val phase = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(active) {
        // Third frame loop in the app, and the one that wakes when a test turns animations on to
        // measure a transition. Under test it stays off: it redraws a decoration nobody is reading.
        if (!active || MotionSystem.quietLoops) return@LaunchedEffect
        var lastNanos = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            val dt = ((now - lastNanos) / 1_000_000_000f).coerceIn(0f, .05f)
            lastNanos = now
            phase.floatValue = (phase.floatValue + dt * 8.37758f) % 6.2831855f
        }
    }
    Canvas(Modifier.size(28.dp)) {
        for (bar in 0..2) {
            val x = size.width * (.25f + bar * .25f)
            val height = size.height * (.48f + .16f * sin(phase.floatValue + bar * 2f))
            drawLine(color, Offset(x, size.height * .76f), Offset(x, size.height * .76f - height), 3.dp.toPx())
        }
    }
}

@Preview(widthDp = 360, showBackground = true, backgroundColor = 0xFF0F0E0D)
@Preview(widthDp = 412, fontScale = 1.5f, showBackground = true, backgroundColor = 0xFF0F0E0D)
@Composable
private fun ActionGroupPreview() {
    WaveTheme {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(
                Neutral, contextual(Color(0xFF32E3A0), false), contextual(Color(0xFFF5BA31), true),
                contextual(Color(0xFFFFB77C), false), contextual(Color(0xFF9060C6), false)
            ).forEach { colors ->
                MusicActionGroup(colors, false, {}, {}, {}) {
                    Glyph(StrokeIcons.MoreVertical, androidx.compose.ui.res.stringResource(R.string.more_options), colors.strokeInk) {}
                }
            }
        }
    }
}

/** Locale the app UI currently uses; set by [AppLanguages.wrap] before API 33, otherwise the process default. */
internal object AppLocale {
    @Volatile var current: java.util.Locale? = null
    fun get(): java.util.Locale = current ?: java.util.Locale.getDefault()
}

private val titleCaseSmallWords: Map<String, Set<String>> = mapOf(
    "pt" to setOf("de", "da", "do", "das", "dos", "e", "a", "o", "as", "os", "em", "na", "no", "nas", "nos", "com", "para"),
    "es" to setOf("de", "del", "la", "las", "el", "los", "y", "e", "o", "u", "en", "con", "para", "por", "a", "al"),
    "it" to setOf("di", "del", "dello", "della", "dei", "degli", "delle", "da", "in", "con", "su", "per", "tra", "fra", "e", "ed", "il", "lo", "la", "i", "gli", "le", "a", "al"),
    "fr" to setOf("de", "du", "des", "la", "le", "les", "et", "en", "au", "aux", "à", "dans", "sur", "pour", "par", "avec", "ou"),
    "en" to setOf("a", "an", "the", "and", "but", "or", "nor", "for", "of", "in", "on", "at", "to", "by", "from", "with", "as", "vs")
)

/**
 * Converts titles that are entirely upper-case (at least 3 letters, digits and punctuation ignored)
 * to title case using [locale]. Connector words stay lower-case after the first word only for languages with a
 * word list (pt, es, it, fr, en); other languages just capitalise each word. Scripts without case and
 * mixed-case titles are returned unchanged.
 */
internal fun String.displayCase(locale: java.util.Locale = AppLocale.get()): String {
    val letters = filter(Char::isLetter)
    if (letters.length < 3 || letters != letters.uppercase(locale) || letters == letters.lowercase(locale)) return this
    val small = titleCaseSmallWords[locale.language].orEmpty()
    var first = true
    return split(" ").joinToString(" ") { word ->
        val lower = word.lowercase(locale)
        val out = if (!first && lower in small) lower
        else lower.indexOfFirst(Char::isLetter).let { i ->
            if (i < 0) lower else lower.substring(0, i) + lower[i].titlecase(locale) + lower.substring(i + 1)
        }
        first = false
        out
    }
}
