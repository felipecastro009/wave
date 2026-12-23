package com.wave.music

import android.util.Log
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** One entry per app process: a configuration change or a second Activity must not replay the full entrance. */
internal object WaveSplashGate {
    private var claimed = false

    /** Claims the single cold-start entrance slot of this process. */
    fun claim(): Boolean {
        if (claimed) return false
        claimed = true
        return true
    }
}

internal enum class SplashLaunchKind { Full, Reduced, None }

/**
 * Classifies the entrance without treating saved state as the launch type.
 *
 * - A first Activity in a new process, opened normally from the launcher: full brand.
 * - A new Activity in an existing process (warm), a non-launcher intent (notification, widget,
 *   media search) or a task opened from history: short symbol bridge only.
 * - A hot resume, a configuration recreation, onboarding, a fixture, a probe or reduced motion:
 *   no Compose entrance.
 */
internal fun splashLaunchKind(
    firstActivityInProcess: Boolean,
    recreating: Boolean,
    launcherStart: Boolean,
    launchedFromHistory: Boolean,
    onboardingCompleted: Boolean,
    reducedMotion: Boolean,
    fixture: Boolean,
    probe: Boolean
): SplashLaunchKind {
    if (recreating || !onboardingCompleted || reducedMotion || fixture || probe) return SplashLaunchKind.None
    if (!firstActivityInProcess) return SplashLaunchKind.Reduced
    return if (launcherStart && !launchedFromHistory) SplashLaunchKind.Full else SplashLaunchKind.Reduced
}

internal enum class WaveSplashMode { Full, Reduced }

internal const val SplashWindowMs = 900
internal const val ReducedWindowMs = 236
private const val ColdSplashGraceMs = 500L
private const val WarmSplashGraceMs = 64L

internal fun splashGraceMs(waitForNativeSplash: Boolean): Long =
    if (waitForNativeSplash) ColdSplashGraceMs else WarmSplashGraceMs

/** Guards onFinished so cancellation and a late exit signal cannot deliver two completions. */
internal class SplashCompletionGate {
    private var finished = false
    val isFinished: Boolean get() = finished

    fun finish(): Boolean {
        if (finished) return false
        finished = true
        return true
    }
}

/**
 * Native opening of the launcher artwork. The platform splash and the Compose opening share one
 * normalized geometry: three overlapping layers, each a pair of ellipses. After the system's
 * static frame hands over, the pairs slide apart and flatten, multiply along the width into bands,
 * the deep layer fills below the waterline, and the paper gives way to the already-composed Home.
 * No wordmark and no second splash are drawn.
 */
@Composable
internal fun WaveSplashOverlay(
    mode: WaveSplashMode,
    started: State<Boolean>,
    waitForNativeSplash: Boolean,
    systemLight: Boolean,
    onFinished: () -> Unit
) {
    if (RecomposeCounter.enabled) SideEffect { RecomposeCounter.record("splash") }
    val latestFinished by rememberUpdatedState(onFinished)
    val completion = remember { SplashCompletionGate() }
    if (MotionSystem.reducedMotion()) {
        LaunchedEffect(Unit) {
            if (completion.finish()) latestFinished()
        }
        return
    }

    val progress = remember { Animatable(0f) }
    val renderer = remember { WaveStartRenderer() }
    val density = LocalDensity.current
    val symbolWidthPx = with(density) { WaveStartGeometry.SymbolWidthDp.dp.toPx() }
    val full = mode == WaveSplashMode.Full
    // First frame equals the background actually shown by the platform splash. If the saved app
    // theme differs from the system theme, the paper dissolves into the real Home in one pass.
    val paper = colorResource(
        if (systemLight) R.color.wave_start_paper_light else R.color.wave_start_paper_dark
    )
    val crestColor = colorResource(R.color.wave_start_crest)
    val bodyColor = colorResource(R.color.wave_start_body)
    val deepColor = colorResource(R.color.wave_start_deep)
    val layerColors = remember(crestColor, bodyColor, deepColor) {
        listOf(crestColor, bodyColor, deepColor)
    }

    LaunchedEffect(mode, waitForNativeSplash) {
        // Android 12+ releases the native splash at the first app frame; older platforms signal
        // the first draw of the bridge window. The Compose layer is already behind it with the
        // same geometry, so it may only start after that handoff.
        var signaled = started.value
        if (!signaled) {
            signaled = withTimeoutOrNull(splashGraceMs(waitForNativeSplash)) {
                snapshotFlow { started.value }.first { it }
            } ?: false
        }
        Log.d("WaveSplash", "overlay mode=$mode waitNative=$waitForNativeSplash signaled=$signaled graceDone")
        val duration = if (full) SplashWindowMs else ReducedWindowMs
        try {
            progress.animateTo(1f, tween(duration, easing = LinearEasing))
        } finally {
            if (completion.finish()) {
                Log.d("WaveSplash", "overlay finished mode=$mode")
                latestFinished()
            }
        }
    }

    // Hot reads stay in the layer/draw phases. Reading progress.value in composition would
    // recompose this opening subtree every frame while the native/Compose handoff animated.
    Box(
        Modifier.fillMaxSize()
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        event.changes.forEach { it.consume() }
                    }
                }
            }
            .clearAndSetSemantics { }
    ) {
        Box(
            Modifier.fillMaxSize()
                .graphicsLayer {
                    val t = progress.value
                    alpha = if (full) WaveStartGeometry.paperAlpha(t) else splashReducedPaperAlpha(t)
                }
                .background(paper)
        )
        Canvas(
            Modifier.fillMaxSize()
                .clipToBounds()
                .graphicsLayer {
                    val t = progress.value
                    alpha = if (full) 1f else splashReducedSymbolAlpha(t)
                }
                .clearAndSetSemantics { }
        ) {
            val t = progress.value
            if (full) renderer.drawRings(this, t, crestColor)
            renderer.draw(this, if (full) t else 0f, full, symbolWidthPx, layerColors)
        }
    }
}
