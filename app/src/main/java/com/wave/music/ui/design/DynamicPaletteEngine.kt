package com.wave.music

import android.graphics.Bitmap
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cbrt
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** Perceptual polar color: lightness, chroma and hue in degrees. */
internal data class Oklch(val l: Float, val c: Float, val h: Float)

/**
 * Pure Kotlin OKLCH engine for the Acústica Tinta dynamic palette.
 * No external libraries: sRGB ↔ Oklab ↔ OKLCH, cover seed extraction and WCAG AA/AAA reinforcement.
 */
internal object DynamicPaletteEngine {
    private const val MinSeedChroma = 0.04f

    private fun srgbToLinear(v: Float): Float =
        if (v <= 0.04045f) v / 12.92f else ((v + 0.055f) / 1.055f).pow(2.4f)

    private fun linearToSrgb(v: Float): Float =
        if (v <= 0.0031308f) v * 12.92f else 1.055f * v.pow(1f / 2.4f) - 0.055f

    /** Converts an sRGB color to OKLCH. */
    fun rgbToOklch(color: Color): Oklch {
        val r = srgbToLinear(color.red.coerceIn(0f, 1f))
        val g = srgbToLinear(color.green.coerceIn(0f, 1f))
        val b = srgbToLinear(color.blue.coerceIn(0f, 1f))

        val l = 0.4122214708f * r + 0.5363325363f * g + 0.0514459929f * b
        val m = 0.2119034982f * r + 0.6806995451f * g + 0.1073969566f * b
        val s = 0.0883024619f * r + 0.2817188376f * g + 0.6299787005f * b

        val lRoot = cbrt(l)
        val mRoot = cbrt(m)
        val sRoot = cbrt(s)

        val okL = 0.2104542553f * lRoot + 0.7936177850f * mRoot - 0.0040720468f * sRoot
        val okA = 1.9779984951f * lRoot - 2.4285922050f * mRoot + 0.4505937099f * sRoot
        val okB = 0.0259040371f * lRoot + 0.7827717662f * mRoot - 0.8086757660f * sRoot

        val chroma = sqrt(okA * okA + okB * okB)
        val hue = ((atan2(okB, okA) * 180f / kotlin.math.PI.toFloat()) + 360f) % 360f
        return Oklch(okL.coerceIn(0f, 1f), chroma, hue)
    }

    private fun oklchToLinear(l: Float, c: Float, h: Float): Triple<Float, Float, Float> {
        val hueRad = h * kotlin.math.PI.toFloat() / 180f
        val okA = c * cos(hueRad)
        val okB = c * sin(hueRad)

        val lRoot = l + 0.3963377774f * okA + 0.2158037573f * okB
        val mRoot = l - 0.1055613458f * okA - 0.0638541728f * okB
        val sRoot = l - 0.0894841775f * okA - 1.2914855480f * okB

        val ll = lRoot * lRoot * lRoot
        val mm = mRoot * mRoot * mRoot
        val ss = sRoot * sRoot * sRoot

        val r = 4.0767416621f * ll - 3.3077115913f * mm + 0.2309699292f * ss
        val g = -1.2684380046f * ll + 2.6097574011f * mm - 0.3413193965f * ss
        val b = -0.0041960863f * ll - 0.7034186147f * mm + 1.7076147010f * ss
        return Triple(r, g, b)
    }

    private fun inGamut(l: Float, c: Float, h: Float): Boolean {
        val (r, g, b) = oklchToLinear(l.coerceIn(0f, 1f), c.coerceAtLeast(0f), h)
        val eps = 0.0001f
        return r >= -eps && r <= 1f + eps && g >= -eps && g <= 1f + eps && b >= -eps && b <= 1f + eps
    }

    /** Converts OKLCH to sRGB, bisecting chroma until the color fits the sRGB gamut. */
    fun oklchToColor(l: Float, c: Float, h: Float): Color {
        val lightness = l.coerceIn(0f, 1f)
        val chroma = c.coerceAtLeast(0f)
        val hue = ((h % 360f) + 360f) % 360f
        val safeChroma = if (inGamut(lightness, chroma, hue)) chroma else {
            var low = 0f
            var high = chroma
            repeat(18) {
                val mid = (low + high) / 2f
                if (inGamut(lightness, mid, hue)) low = mid else high = mid
            }
            low
        }
        val (r, g, b) = oklchToLinear(lightness, safeChroma, hue)
        return Color(
            linearToSrgb(r.coerceIn(0f, 1f)).coerceIn(0f, 1f),
            linearToSrgb(g.coerceIn(0f, 1f)).coerceIn(0f, 1f),
            linearToSrgb(b.coerceIn(0f, 1f)).coerceIn(0f, 1f),
            1f
        )
    }

    /** Extracts the dominant saturated seed from an ARGB pixel buffer; null for neutral or unusable covers. */
    fun extractSeedColorPixels(pixels: IntArray): Color? {
        if (pixels.isEmpty()) return null
        val bucketWeights = FloatArray(24)
        val bucketR = FloatArray(24)
        val bucketG = FloatArray(24)
        val bucketB = FloatArray(24)
        for (argb in pixels) {
            val alpha = ((argb ushr 24) and 0xFF) / 255f
            if (alpha < 0.5f) continue
            val r = ((argb ushr 16) and 0xFF) / 255f
            val g = ((argb ushr 8) and 0xFF) / 255f
            val b = (argb and 0xFF) / 255f
            val oklch = rgbToOklch(Color(r, g, b, 1f))
            if (oklch.l < 0.14f || oklch.l > 0.92f) continue
            val weight = oklch.c.pow(1.6f) * (1f - abs(oklch.l - 0.52f))
            if (weight <= 0f) continue
            val bucket = floor(oklch.h / 15f).toInt().coerceIn(0, 23)
            bucketWeights[bucket] += weight
            bucketR[bucket] += r * weight
            bucketG[bucket] += g * weight
            bucketB[bucket] += b * weight
        }
        val winner = bucketWeights.indices.maxByOrNull { bucketWeights[it] } ?: return null
        val total = bucketWeights[winner]
        if (total <= 0f) return null
        val seed = Color(bucketR[winner] / total, bucketG[winner] / total, bucketB[winner] / total, 1f)
        val seedOklch = rgbToOklch(seed)
        return if (seedOklch.c < MinSeedChroma) null else seed
    }

    /**
     * Extracts the cover seed from an already small (48px) mutable/hardware-disabled bitmap.
     * Callers on the UI thread should offload this to a background dispatcher.
     */
    fun extractSeedColor(bitmap: Bitmap): Color? {
        if (bitmap.width <= 0 || bitmap.height <= 0) return null
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        return extractSeedColorPixels(pixels)
    }

    private fun minContrast(color: Color, backgrounds: List<Color>): Float =
        backgrounds.minOf { contrast(color, it) }

    private fun nudgeLightness(
        start: Oklch,
        darker: Boolean,
        minRatio: Float,
        backgrounds: List<Color>,
        maxSteps: Int = 80
    ): Color {
        var current = oklchToColor(start.l, start.c, start.h)
        if (minContrast(current, backgrounds) >= minRatio) return current
        var lightness = start.l
        repeat(maxSteps) {
            lightness = (lightness + if (darker) -0.01f else 0.01f).coerceIn(0f, 1f)
            current = oklchToColor(lightness, start.c, start.h)
            if (minContrast(current, backgrounds) >= minRatio) return current
            if (lightness <= 0f || lightness >= 1f) return@repeat
        }
        return current
    }

    private fun ensureColor(
        foreground: Color,
        backgrounds: List<Color>,
        minRatio: Float,
        toward: Color
    ): Color {
        if (minContrast(foreground, backgrounds) >= minRatio) return foreground
        for (step in 1..24) {
            val candidate = lerp(foreground, toward, step / 24f)
            if (minContrast(candidate, backgrounds) >= minRatio) return candidate
        }
        return backgrounds.maxByOrNull { contrast(fullContrastInk(it), it) }
            ?.let { fullContrastInk(it) } ?: foreground
    }

    private fun reinforceBrand(base: Tones, light: Boolean, highContrast: Boolean): Tones {
        val surfaces = listOf(base.surface, base.container, base.surfaceMid, base.surfaceHigh)
        var ink = ensureColor(base.ink, surfaces, 10f, if (light) Color.Black else Color.White)
        if (minContrast(ink, surfaces) < 10f) ink = if (light) Color.Black else Color.White
        val secondary = if (highContrast) ink else ensureColor(base.inkSecondary, surfaces, 4.6f, ink)
        val muted = if (highContrast) ink else ensureColor(base.inkMuted, surfaces, 4.6f, ink)
        var accent = base.accent
        val accentFloor = if (highContrast) 7f else 3.2f
        accent = ensureColor(accent, listOf(base.surface, base.surfaceHigh, base.container), accentFloor, ink)
        var onAccent = base.onAccent
        val onAccentFloor = if (highContrast || !light) 7f else 4.6f
        if (contrast(onAccent, accent) < onAccentFloor) {
            val best = listOf(Color.Black, Color.White).maxByOrNull { contrast(it, accent) } ?: Color.White
            onAccent = best
        }
        var accentText = base.accentText
        val textFloor = if (highContrast) 7f else 6f
        accentText = ensureColor(accentText, listOf(base.accentSoft), textFloor, ink)
        val accentSoft = base.accentSoft
        return base.copy(
            ink = ink,
            accent = accent,
            onAccent = onAccent,
            inkSecondary = secondary,
            inkMuted = muted,
            accentSoft = accentSoft,
            accentText = accentText
        )
    }

    /** Post-validates any token set against WCAG AA (or AAA when [highContrast] is true). */
    fun enforceContrast(tones: Tones, light: Boolean, highContrast: Boolean): Tones =
        reinforceBrand(tones, light, highContrast)

    /**
     * Derives the full Acústica Tinta token set from a seed, enforcing WCAG AA normally and AAA in high contrast.
     * A null or near-neutral seed falls back to the Cobalt/Alabaster brand palette.
     */
    fun dynamicTones(seed: Color?, light: Boolean, highContrast: Boolean = isHighContrast): Tones {
        val seedOklch = seed?.let { rgbToOklch(it) }
        val baseBrand = if (light) NeutralLight else NeutralDark
        if (seedOklch == null || seedOklch.c < MinSeedChroma) {
            return reinforceBrand(if (highContrast) highContrastTones(baseBrand) else baseBrand, light, highContrast)
        }
        val hue = seedOklch.h
        val sourceC = seedOklch.c
        val surfaceMid: Oklch
        val surfaceHigh: Oklch
        val surfaceLow: Oklch
        val surface: Oklch
        val inkSpec: Oklch
        val secondarySpec: Oklch
        val mutedSpec: Oklch
        val accentSpec: Oklch
        val accentSoftSpec: Oklch
        val accentTextSpec: Oklch
        val onAccentInit: Color

        if (light) {
            surface = Oklch(0.968f, min(sourceC * 0.14f, 0.018f), hue)
            surfaceLow = Oklch(0.990f, min(sourceC * 0.09f, 0.012f), hue)
            surfaceMid = Oklch(0.932f, min(sourceC * 0.22f, 0.028f), hue)
            surfaceHigh = Oklch(0.978f, min(sourceC * 0.12f, 0.016f), hue)
            inkSpec = Oklch(0.20f, min(sourceC * 0.18f, 0.024f), hue)
            secondarySpec = Oklch(0.44f, min(sourceC * 0.20f, 0.032f), hue)
            mutedSpec = Oklch(0.49f, min(sourceC * 0.16f, 0.024f), hue)
            accentSpec = Oklch(0.46f, sourceC.coerceIn(0.12f, 0.19f), hue)
            onAccentInit = Color.White
            accentSoftSpec = Oklch(0.91f, min(sourceC * 0.36f, 0.055f), hue)
            accentTextSpec = Oklch(0.36f, sourceC.coerceIn(0.11f, 0.17f), hue)
        } else {
            surface = Oklch(0.175f, min(sourceC * 0.16f, 0.022f), hue)
            surfaceLow = Oklch(0.215f, min(sourceC * 0.18f, 0.026f), hue)
            surfaceMid = Oklch(0.260f, min(sourceC * 0.22f, 0.032f), hue)
            surfaceHigh = Oklch(0.295f, min(sourceC * 0.22f, 0.034f), hue)
            inkSpec = Oklch(0.962f, min(sourceC * 0.10f, 0.016f), hue)
            secondarySpec = Oklch(0.785f, min(sourceC * 0.22f, 0.036f), hue)
            mutedSpec = Oklch(0.695f, min(sourceC * 0.18f, 0.030f), hue)
            accentSpec = Oklch(0.765f, sourceC.coerceIn(0.12f, 0.17f), hue)
            onAccentInit = oklchToColor(0.19f, min(sourceC * 0.25f, 0.04f), hue)
            accentSoftSpec = Oklch(0.31f, min(sourceC * 0.42f, 0.075f), hue)
            accentTextSpec = Oklch(0.89f, min(sourceC * 0.35f, 0.065f), hue)
        }
        val surfaceColor = oklchToColor(surface.l, surface.c, surface.h)
        val lowColor = oklchToColor(surfaceLow.l, surfaceLow.c, surfaceLow.h)
        val midColor = oklchToColor(surfaceMid.l, surfaceMid.c, surfaceMid.h)
        val highColor = oklchToColor(surfaceHigh.l, surfaceHigh.c, surfaceHigh.h)
        val surfaces = listOf(surfaceColor, lowColor, midColor, highColor)

        var ink = nudgeLightness(inkSpec, darker = light, minRatio = 10f, backgrounds = surfaces)
        if (minContrast(ink, surfaces) < 10f) ink = if (light) Color.Black else Color.White
        val secondary = if (highContrast) ink
            else nudgeLightness(secondarySpec, darker = light, minRatio = 4.6f, backgrounds = surfaces)
        val muted = if (highContrast) ink
            else nudgeLightness(mutedSpec, darker = light, minRatio = 4.6f, backgrounds = surfaces)
        val accentSoft = oklchToColor(accentSoftSpec.l, accentSoftSpec.c, accentSoftSpec.h)

        var accentColor = nudgeLightness(accentSpec, darker = light, minRatio = 3.2f, backgrounds = listOf(surfaceColor, highColor))
        val onAccentFloor = if (highContrast || !light) 7f else 4.6f
        var onAccent = ensureColor(onAccentInit, listOf(accentColor), onAccentFloor, if (light) Color.Black else Color.White)
        if (contrast(onAccent, accentColor) < onAccentFloor) {
            // Prefer keeping white/dark ink and moving accent lightness away until the pair passes.
            var l = accentSpec.l
            var resolved = false
            while (!resolved) {
                l = (l + if (light) -0.01f else 0.01f).coerceIn(0f, 1f)
                accentColor = oklchToColor(l, accentSpec.c, accentSpec.h)
                if (contrast(onAccentInit, accentColor) >= onAccentFloor || l <= 0f || l >= 1f) resolved = true
            }
            if (contrast(onAccentInit, accentColor) >= onAccentFloor) onAccent = onAccentInit
            // Guarantee the pair even for extreme seeds.
            if (contrast(onAccent, accentColor) < onAccentFloor) {
                onAccent = listOf(Color.Black, Color.White).maxByOrNull { contrast(it, accentColor) } ?: onAccent
            }
        }
        // Re-check accent graphic contrast after the onAccent adjustment.
        if (minContrast(accentColor, listOf(surfaceColor, highColor)) < 3.2f) {
            accentColor = nudgeLightness(rgbToOklch(accentColor), darker = light, minRatio = 3.2f,
                backgrounds = listOf(surfaceColor, highColor))
            if (contrast(onAccent, accentColor) < onAccentFloor) {
                onAccent = ensureColor(onAccent, listOf(accentColor), onAccentFloor, if (light) Color.Black else Color.White)
            }
        }
        var accentTextColor = nudgeLightness(accentTextSpec, darker = light, minRatio = if (highContrast) 7f else 6f,
            backgrounds = listOf(accentSoft))
        // Fallback to ink if the soft background is too close after gamut mapping.
        val textFloor = if (highContrast) 7f else 4.5f
        if (contrast(accentTextColor, accentSoft) < (if (highContrast) 7f else 6f)) {
            accentTextColor = ensureColor(accentTextColor, listOf(accentSoft), textFloor, ink)
        }

        return Tones(
            surface = surfaceColor,
            container = lowColor,
            ink = ink,
            accent = accentColor,
            onAccent = onAccent,
            surfaceMid = midColor,
            surfaceHigh = highColor,
            inkSecondary = secondary,
            inkMuted = muted,
            accentSoft = accentSoft,
            accentText = accentTextColor
        )
    }
}

/** The brand Cobalt/Alabaster fallback used when dynamic colors are off or a cover is neutral. */
internal fun brandTones(light: Boolean, highContrast: Boolean = isHighContrast): Tones =
    DynamicPaletteEngine.dynamicTones(null, light, highContrast)

internal fun rgbToOklch(color: Color): Oklch = DynamicPaletteEngine.rgbToOklch(color)

internal fun oklchToColor(l: Float, c: Float, h: Float): Color = DynamicPaletteEngine.oklchToColor(l, c, h)

internal fun extractSeedColor(bitmap: Bitmap): Color? = DynamicPaletteEngine.extractSeedColor(bitmap)

internal fun extractSeedColorPixels(pixels: IntArray): Color? =
    DynamicPaletteEngine.extractSeedColorPixels(pixels)

/** Main entry point for Acústica Tinta: derives dynamic tokens or the Cobalt brand fallback. */
internal fun dynamicTones(
    seed: Color?,
    light: Boolean,
    highContrast: Boolean = isHighContrast
): Tones = DynamicPaletteEngine.dynamicTones(seed, light, highContrast)

/** Post-validates a palette: AA normally, AAA when [highContrast] is true. */
internal fun enforceContrast(tones: Tones, light: Boolean, highContrast: Boolean = isHighContrast): Tones =
    DynamicPaletteEngine.enforceContrast(tones, light, highContrast)
