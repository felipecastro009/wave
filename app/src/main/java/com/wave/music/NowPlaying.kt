@file:OptIn(
    androidx.compose.animation.ExperimentalSharedTransitionApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class
)

package com.wave.music

import android.animation.ValueAnimator
import android.content.Intent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.*
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.basicMarquee
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.automirrored.outlined.QueueMusic
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.Lyrics
import androidx.compose.material.icons.outlined.Repeat
import androidx.compose.material.icons.outlined.RepeatOne
import androidx.compose.material.icons.rounded.Forward30
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.zIndex
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlinx.coroutines.launch
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.cos

internal fun miniPlayerBase(colors: Tones) = lerp(colors.container, colors.surface, .38f)

/** Retângulos de Play/Pause e Próxima, em coordenadas da raiz, numa fração do gesto Orbital → Sculpted. */
internal data class OrbitalControls(val primary: Rect, val next: Rect)

/**
 * Interpola a face principal como a camada compartilhada e afasta Próxima o mínimo necessário para manter
 * [gap] até a face. Próxima desliza até a borda de [area] e, sem folga, é comprimida pela borda interna,
 * como num grupo de botões conectado; nunca sai de [area]. Em 1,0 Sculpted fica intacto.
 */
internal fun orbitalControls(progress: Float, primaryFrom: Rect, primaryTo: Rect, nextTo: Rect, gap: Float, area: Rect): OrbitalControls {
    val primary = interpolateBounds(primaryFrom, primaryTo, progress.coerceIn(0f, 1f))
    val next = if (nextTo.left >= primaryTo.right) {
        val left = maxOf(nextTo.left, primary.right + gap)
        val shift = minOf(left - nextTo.left, (area.right - nextTo.right).coerceAtLeast(0f))
        Rect(left, nextTo.top, maxOf(left, nextTo.right + shift), nextTo.bottom)
    } else {
        val right = minOf(nextTo.right, primary.left - gap)
        val shift = maxOf(right - nextTo.right, (area.left - nextTo.left).coerceAtMost(0f))
        Rect(minOf(right, nextTo.left + shift), nextTo.top, right, nextTo.bottom)
    }
    return OrbitalControls(primary, next)
}

/**
 * Origem do título durante a expansão. Primeiro desce ao lado da capa e só depois desliza para a esquerda,
 * de modo que o título nunca fica a menos de [gap] da capa em movimento.
 */
internal fun titleOrigin(progress: Float, start: Rect, cover: Rect?, gap: Float): Offset {
    val descend = FastOutSlowInEasing.transform(((progress - .19f) / .20f).coerceIn(0f, 1f))
    val slide = FastOutSlowInEasing.transform(((progress - .39f) / .11f).coerceIn(0f, 1f))
    val sideX = maxOf(start.left, (cover?.right ?: start.left) + gap)
    val belowY = maxOf(start.top, (cover?.bottom ?: start.top) + gap)
    return Offset(sideX + (start.left - sideX) * slide, start.top + (belowY - start.top) * descend)
}

@Composable
internal fun MiniPlayer(
    model: MusicModel, playback: Playback, colors: Tones, expand: () -> Unit,
    modifier: Modifier, progress: State<Float>, sharedArtwork: Boolean,
    panelBounds: (Rect) -> Unit, coverBounds: (Rect) -> Unit, titleBounds: (Rect) -> Unit,
    primaryBounds: (Rect) -> Unit, sharedPrimary: Boolean,
    standalonePill: Boolean = false
) {
    val track = playback.track
    val latestMiniPlayback by rememberUpdatedState(playback)
    val miniTitleStyle = MaterialTheme.typography.titleSmall.copy(
        fontSize = 15.sp,
        fontWeight = FontWeight.SemiBold
    ).capFontScale()
    val miniArtistStyle = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp).capFontScale()
    // Keep the unified dock content fading only while the player panel expands over it.
    val miniContentVisible by remember(progress) {
        derivedStateOf { progress.value < .25f }
    }
    val atRest by remember(progress) { derivedStateOf { progress.value <= 0f } }
    val failed = playback.phase == PlaybackPhase.Failed
    val audioInfo by model.currentAudioInfo.collectAsStateWithLifecycle()
    val audioSettings by model.audioSourceSettings.settings.collectAsStateWithLifecycle()
    val codec = audioInfo?.takeIf { it.trackId == track.id && audioSettings.showQualityInfo }
        ?.codec?.takeIf(String::isNotBlank)?.uppercase()
    val continuity = LocalSurfaceContinuity.current
    val pillShape = RoundedCornerShape(FloatingTokens.miniRadius)
    val surfaceModifier = if (standalonePill) {
        val glass = continuity.floatingGlass && miniLabelsLegible(colors, continuity.miniOpacity)
        Modifier
            .clip(pillShape)
            .tonalTranslucency(
                FloatingTokens.miniTop(colors),
                miniPlayerBase(colors),
                if (glass) continuity.miniOpacity else if (continuity.enabled) MiniTranslucency else 1f,
                tonalVeil = !glass,
                pill = true
            )
            .border(1.dp, colors.ink.copy(alpha = .11f), pillShape)
    } else Modifier
    Column(
        Modifier.fillMaxWidth().onGloballyPositioned { panelBounds(it.boundsInRoot()) }
            .then(modifier).then(surfaceModifier).graphicsLayer {
                alpha = playerMiniChromeAlpha(progress.value)
            }
            .then(if (miniContentVisible) Modifier else Modifier.clearAndSetSemantics { hideFromAccessibility() })
    ) {
        val rowPadding = if (standalonePill) {
            Modifier.padding(start = FloatingTokens.miniInset, end = FloatingTokens.miniInset, top = FloatingTokens.miniInset)
        } else {
            Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
        }
        val miniArtSize = if (standalonePill) FloatingTokens.miniArtworkSize else UnifiedDockMiniArtworkDp
        val miniArtRadius = if (standalonePill) FloatingTokens.miniArtworkRadius else UnifiedDockMiniArtworkRadius
        Row(Modifier.fillMaxWidth().heightIn(min = if (standalonePill) 56.dp else UnifiedDockMiniRowHeight)
            .then(rowPadding),
            verticalAlignment = Alignment.CenterVertically) {
            val miniHaptics = LocalHapticFeedback.current
            val miniView = LocalView.current
            val miniScope = rememberCoroutineScope()
            val miniSwipe = remember { Animatable(0f) }
            val reducedMotion = MotionSystem.reducedMotion()
            val miniDensity = LocalDensity.current
            val miniThresholdPx = with(miniDensity) { swipeDistancePx(SWIPE_MINI_THRESHOLD_DP, miniDensity.density) }
            val miniClampPx = with(miniDensity) { 120.dp.toPx() }
            val miniExitPx = with(miniDensity) { 220.dp.toPx() }
            var miniSettleJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
            val miniVelocity = remember { androidx.compose.ui.input.pointer.util.VelocityTracker() }
            Row(Modifier.weight(1f).heightIn(min = 48.dp)
                .clipToBounds()
                .pointerInput(Unit) {
                    var miniArmed = false
                    var miniNextTarget: Track? = null
                    var miniPreviousTarget: Track? = null
                    detectHorizontalDragGestures(
                        onDragStart = {
                            miniArmed = false
                            miniSettleJob?.cancel()
                            miniVelocity.resetTracking()
                            val current = latestMiniPlayback
                            val previousAllowed = previousChangesTrack(
                                elapsedMsFromFraction(model.progress.value, current.track.seconds)
                            )
                            miniNextTarget = swipeNeighborIndex(current.index, current.queue.size, true)
                                ?.let(current.queue::getOrNull)
                            miniPreviousTarget = if (previousAllowed) {
                                swipeNeighborIndex(current.index, current.queue.size, false)
                                    ?.let(current.queue::getOrNull)
                            } else null
                        },
                        onDragEnd = {
                            miniArmed = false
                            val delta = miniSwipe.value
                            val vx = miniVelocity.calculateVelocity().x
                            val fastFlick = swipeFlingCrosses(vx, miniDensity.density)
                            val goNext = if (fastFlick) vx < 0f else delta < 0f
                            val target = if (goNext) miniNextTarget else miniPreviousTarget
                            if (target != null && (abs(delta) > miniThresholdPx || fastFlick)) {
                                if (!miniArmed) miniHaptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                miniSettleJob = miniScope.launch {
                                    if (!MotionSystem.reducedMotion()) {
                                        miniSwipe.animateTo(
                                            if (goNext) -miniExitPx else miniExitPx,
                                            MotionSystem.tweenSpec(110)
                                        )
                                    }
                                    if (goNext) model.next() else model.previous()
                                    if (!MotionSystem.reducedMotion()) {
                                        miniSwipe.snapTo(if (goNext) miniExitPx * .6f else -miniExitPx * .6f)
                                        miniSwipe.animateTo(0f, MotionSystem.spatialSpec())
                                    } else miniSwipe.snapTo(0f)
                                    miniNextTarget = null
                                    miniPreviousTarget = null
                                }
                            } else {
                                miniSettleJob = miniScope.launch {
                                    miniSwipe.animateTo(0f, MotionSystem.spatialSpec())
                                    miniNextTarget = null
                                    miniPreviousTarget = null
                                }
                            }
                        },
                        onDragCancel = {
                            miniArmed = false
                            miniSettleJob = miniScope.launch {
                                miniSwipe.animateTo(0f, MotionSystem.spatialSpec())
                                miniNextTarget = null
                                miniPreviousTarget = null
                            }
                        },
                        onHorizontalDrag = { change, dragAmount ->
                            change.consume()
                            miniVelocity.addPosition(change.uptimeMillis, change.position)
                            val next = (miniSwipe.value + dragAmount).coerceIn(-miniClampPx, miniClampPx)
                            val step = swipeThresholdStep(miniArmed, next, miniThresholdPx)
                            miniArmed = step.armed
                            when (step.event) {
                                SwipeThresholdEvent.Crossed -> miniHaptics.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
                                SwipeThresholdEvent.Reverted -> performSwipeDeactivateHaptic(miniView, miniHaptics)
                                SwipeThresholdEvent.None -> Unit
                            }
                            miniScope.launch(start = CoroutineStart.UNDISPATCHED) { miniSwipe.snapTo(next) }
                        }
                    )
                }
                .graphicsLayer {
                    translationX = miniSwipe.value
                    alpha = if (reducedMotion) 1f else (1f - abs(miniSwipe.value / miniExitPx) * .6f).coerceIn(.3f, 1f)
                }
                .clickable(onClickLabel = stringResource(R.string.open_player), onClick = expand),
                verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(miniArtSize)
                    .onGloballyPositioned { coverBounds(it.boundsInRoot()) }.testTag("orbital-artwork")) {
                    // Stays composed (transparent when the cover travels elsewhere) so its image is never reloaded.
                    Crossfade(
                        track.artwork to track.record.artworkUrl,
                        Modifier.graphicsLayer { alpha = if (sharedArtwork) 0f else 1f },
                        animationSpec = MotionSystem.colorSpec(),
                        label = "mini-art"
                    ) { (art, url) ->
                        PlaybackArtwork(art, Modifier.fillMaxSize(), miniArtRadius, colors, url, decodePx = 144)
                    }
                }
                Column(Modifier.weight(1f).padding(start = 12.dp, end = 6.dp)
                    .onGloballyPositioned { titleBounds(it.boundsInRoot()) }) {
                    Text(track.title, color = colors.ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = miniTitleStyle, fontWeight = FontWeight.SemiBold)
                    // Only a change of state is announced. The ordinary artist/codec line changes
                    // with every track, so making it a live region would turn the dock into chatter.
                    val announcesState = failed || playback.preparing ||
                        (playback.reconnecting && playback.phase != PlaybackPhase.Paused)
                    val subtitle = when {
                        failed -> stringResource(R.string.dock_tap_retry)
                        // A start that has not produced audio yet is preparing, not playing.
                        playback.preparing -> stringResource(R.string.player_preparing)
                        playback.reconnecting && playback.phase != PlaybackPhase.Paused ->
                            stringResource(R.string.reconnecting)
                        else -> {
                            val artist = if (model.realPlayback) displayArtist(track)
                            else stringResource(R.string.simulation_suffix, displayArtist(track))
                            if (codec != null) "$artist · $codec" else artist
                        }
                    }
                    Text(
                        subtitle,
                        modifier = if (announcesState) {
                            Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                        } else {
                            Modifier
                        },
                        color = if (failed) stateError else colors.inkSecondary,
                        style = miniArtistStyle,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Row(
                if (standalonePill) {
                    Modifier.clip(CircleShape)
                        .background(FloatingTokens.orbitalSurface(colors))
                        .border(1.dp, colors.ink.copy(alpha = .055f), CircleShape)
                        .testTag("orbital-capsule")
                } else Modifier.testTag("orbital-capsule"),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val haptics = LocalHapticFeedback.current
                val toggleInteraction = remember { MutableInteractionSource() }
                val toggleLabel = stringResource(playbackToggleLabelRes(playback.playing, failed, playback.preparing))
                IconButton(
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                        model.toggle()
                    },
                    modifier = Modifier.size(FloatingTokens.orbitalTarget)
                        .tactilePress(toggleInteraction, .90f)
                        .semantics { contentDescription = toggleLabel },
                    interactionSource = toggleInteraction
                ) {
                    if (failed) {
                        val retryColors = unifiedDockPlayColors(failed = true, music = colors)
                        Box(
                            Modifier.size(FloatingTokens.orbitalFace).testTag("orbital-face")
                                .clip(CircleShape).background(retryColors.background)
                                .onGloballyPositioned { primaryBounds(it.boundsInRoot()) },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Default.Refresh, null, Modifier.size(22.dp), tint = retryColors.tint)
                        }
                    } else {
                        PlaybackFace(
                            playback.playing, colors, CircleShape, 22.dp,
                            Modifier.size(FloatingTokens.orbitalFace).testTag("orbital-face")
                                .onGloballyPositioned { primaryBounds(it.boundsInRoot()) }
                                .graphicsLayer { alpha = if (sharedPrimary) 0f else 1f },
                            preparing = playback.preparing
                        )
                    }
                }
                TrackAction(Icons.Default.SkipNext, stringResource(R.string.next_track), colors.ink, model::next)
            }
        }
        // Wave progress with full scrub & haptics preserved on both pill and unified dock.
        Box(
            Modifier.fillMaxWidth()
                .padding(horizontal = if (standalonePill) 8.dp else 12.dp)
                .height(if (standalonePill) FloatingTokens.miniSeekHeight else UnifiedDockWaveHeight),
            contentAlignment = Alignment.Center
        ) {
            ExpressiveProgress(model, playback, colors, compact = true, motionVisible = atRest)
        }
    }
}

/** Largest square the expanded player gives the artwork. */
internal val PlayerCoverMaxSide = 390.dp

/** Height the artwork keeps when the player is too short and has to scroll instead. */
internal val PlayerCoverMinHeight = 120.dp

/** Below this viewport height the player scrolls rather than squeezing the artwork further. */
internal val PlayerScrollFallbackHeight = 520.dp

/** Square side the artwork may use inside its slot: never wider than the column, never taller than the slot. */
internal fun playerCoverSide(slotWidth: Dp, slotHeight: Dp): Dp =
    minOf(slotWidth - SpacingTokens.x40, slotHeight, PlayerCoverMaxSide).coerceAtLeast(0.dp)

@Composable
internal fun Player(
    model: MusicModel, playback: Playback, saved: Set<String>,
    back: () -> Unit, open: (String) -> Unit, colors: Tones,
    modifier: Modifier, panelClip: Modifier, progress: State<Float>, sharedArtwork: Boolean, drawBehindTop: Boolean,
    coverBounds: (Rect) -> Unit, titleBounds: (Rect) -> Unit,
    primaryBounds: (Rect) -> Unit, sharedPrimary: Boolean,
    openEpisodeSummary: () -> Unit, openEpisodeSearch: () -> Unit,
    onQueueVisibilityChanged: (Boolean) -> Unit = {},
    onModalOpen: (Boolean) -> Unit = {}
) {
    val track = playback.track
    var menu by remember { mutableStateOf(false) }
    var showQueue by remember { mutableStateOf(false) }
    // The sheet keeps the track it was opened for. `playback.track` moves on its own when the queue
    // advances, so a sheet left open across a track change used to add the next track — including to
    // the account copy, which is a write nobody asked for.
    var choosePlaylistFor by remember { mutableStateOf<Track?>(null) }
    var scrubbing by remember { mutableStateOf(false) }
    // The player's sheets are hosted here, inside the floating footer: tell the root to keep the
    // footer composed while one of them is open, or the keyboard would take the sheet down with it.
    LaunchedEffect(menu, choosePlaylistFor) { onModalOpen(menu || choosePlaylistFor != null) }
    // The root holds the footer composed while a sheet here owns the keyboard, and it only learns
    // that a sheet closed from this effect. Leaving composition — the queue ending, the player being
    // replaced — never emits a last value, so the flag stayed true and the footer kept covering the
    // keyboard of a search field that has nothing to do with the player.
    DisposableEffect(Unit) { onDispose { onModalOpen(false) } }
    val headerHaptics = LocalHapticFeedback.current
    val collapsed by remember(progress) { derivedStateOf { progress.value < .25f } }
    LaunchedEffect(collapsed) {
        if (collapsed && showQueue) showQueue = false
    }
    LaunchedEffect(showQueue) { onQueueVisibilityChanged(showQueue) }
    // M-Transicao choreography: player content enters after ~180ms/520ms (p = 0.35) with 24dp upward settle + fade.
    // All progress reads stay in layer/derived scopes so composition does not restart on every frame.
    val hideSemantics by remember(progress) { derivedStateOf { progress.value < .90f } }
    val marqueeReady by remember(progress) { derivedStateOf { progress.value >= .95f } }
    val playerMotionVisible by remember(progress) { derivedStateOf { progress.value > .28f } }
    val chromeLayer = Modifier.graphicsLayer { alpha = playerFullChromeAlpha(progress.value) }
    val playerContentLayer = Modifier.graphicsLayer {
        val chrome = playerFullChromeAlpha(progress.value)
        alpha = chrome
        if (!MotionSystem.reducedMotion()) {
            translationY = (1f - chrome) * SpacingTokens.x24.toPx()
        }
    }
    val swipeOffset = remember { Animatable(0f) }
    val swipeTravelPx = with(LocalDensity.current) { androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp.dp.toPx() }
    val density = LocalDensity.current
    val swipeThresholdPx = with(density) { swipeDistancePx(SWIPE_PLAYER_THRESHOLD_DP, density.density) }
    var swipeCommit by remember { mutableStateOf<SwipeCommit?>(null) }
    var swipeStartEntryId by remember { mutableStateOf("") }
    var dragNextNeighbor by remember { mutableStateOf<Track?>(null) }
    var dragPreviousNeighbor by remember { mutableStateOf<Track?>(null) }
    var dragNextNeighborId by remember { mutableStateOf<String?>(null) }
    var dragPreviousNeighborId by remember { mutableStateOf<String?>(null) }
    var swipeActive by remember { mutableStateOf(false) }
    val liveNextNeighbor = swipeNeighborIndex(playback.index, playback.queue.size, true)?.let(playback.queue::getOrNull)
    val livePreviousNeighbor = swipeNeighborIndex(playback.index, playback.queue.size, false)?.let(playback.queue::getOrNull)
    val latestPlayback by rememberUpdatedState(playback)
    // Derived so composition only restarts when the drag direction flips, not on every drag frame.
    val dragTowardNext by remember { derivedStateOf { swipeOffset.value < 0f } }
    // Once the transport has advanced to the frozen neighbor, hide the preview immediately so the
    // same media never appears twice while the commit coroutine releases the gesture.
    val activeCommit = swipeCommit?.takeIf { it.neighbor.id != playback.track.id }
    val swipeFrame = {
        val towardNext = swipeCommit?.towardNext ?: dragTowardNext
        val neighbor = when {
            swipeCommit != null -> activeCommit?.neighbor
            else -> if (towardNext) dragNextNeighbor else dragPreviousNeighbor
        }
        trackSwipeFrame(swipeOffset.value, swipeTravelPx, swipeThresholdPx, towardNext, neighbor != null)
    }
    // Idle keeps the previous neighbor composed (invisible) so Coil starts decoding it before the gesture.
    // While a gesture or settle is active, the captured neighbor stays frozen.
    val visibleNeighbor = when {
        swipeCommit != null -> activeCommit?.neighbor
        swipeActive -> if (dragTowardNext) dragNextNeighbor else dragPreviousNeighbor
        else -> if (dragTowardNext) liveNextNeighbor else livePreviousNeighbor
    }
    val queueDepthScale by animateFloatAsState(
        targetValue = if (showQueue && !MotionSystem.reducedMotion()) 0.94f else 1f,
        animationSpec = MotionSystem.spatialSpec(),
        label = "player-queue-depth-scale"
    )
    val queueDepthAlpha by animateFloatAsState(
        targetValue = if (showQueue) 0.56f else 1f,
        animationSpec = if (MotionSystem.reducedMotion()) snap() else tween(MotionSystem.state),
        label = "player-queue-depth-alpha"
    )
    val reducedMotion = MotionSystem.reducedMotion()
    val artHaptics = LocalHapticFeedback.current
    val artView = LocalView.current
    val artScope = rememberCoroutineScope()
    val latestProgress by rememberUpdatedState(progress)
    val swipeResistedMaxPx = with(LocalDensity.current) { 96.dp.toPx() }
    val swipeExitPx = swipeTravelPx
    val ink = colors.ink
    val surface = colors.surface
    val pillBg = ink.copy(alpha = .12f)
    val topCircleBg = colors.surfaceLow.copy(alpha = .88f)
    val topBorder = colors.borderSubtle

    BoxWithConstraints(
        Modifier.fillMaxSize()
            .then(panelClip)
            .then(if (sharedArtwork) Modifier else Modifier.background(
                Brush.verticalGradient(listOf(surface, lerp(surface, colors.accentSoft, .25f)))
            ))
            .then(if (hideSemantics) Modifier.clearAndSetSemantics { hideFromAccessibility() } else Modifier)
    ) {
        val viewportHeight = maxHeight
        // Very short viewports (split screen, oversized display size) scroll instead of losing the footer.
        val scrollable = viewportHeight < PlayerScrollFallbackHeight
        val coverShape = RoundedCornerShape(SpacingTokens.x24)

        // Foreground layout: top bar cleanly above the centered square cover, then controls below.
        Column(
            Modifier.fillMaxSize()
                .then(if (scrollable) Modifier.verticalScroll(rememberScrollState()) else Modifier)
                .graphicsLayer {
                    scaleX = queueDepthScale
                    scaleY = queueDepthScale
                    alpha = queueDepthAlpha
                }
                .then(
                    if (drawBehindTop) Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical))
                    else Modifier.navigationBarsPadding()
                )
        ) {
            // Top bar on the clean page backdrop: collapse on start, NOW PLAYING centered, options on end.
            Row(
                Modifier.fillMaxWidth()
                    .then(modifier)
                    .then(chromeLayer)
                    .padding(horizontal = SpacingTokens.x18, vertical = SpacingTokens.x8),
                verticalAlignment = Alignment.CenterVertically
            ) {
                MisturaCircleButton(
                    icon = Icons.Rounded.KeyboardArrowDown,
                    label = stringResource(R.string.collapse_player),
                    background = topCircleBg,
                    tint = ink,
                    circleSize = 42.dp,
                    iconSize = 22.dp,
                    borderColor = topBorder,
                    onClick = back
                )
                Text(
                    stringResource(R.string.now_playing).uppercase(),
                    Modifier.weight(1f).padding(horizontal = SpacingTokens.x8),
                    color = colors.inkSecondary,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 11.sp,
                        letterSpacing = 1.6.sp,
                        fontWeight = FontWeight.SemiBold
                    ),
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x4), verticalAlignment = Alignment.CenterVertically) {
                    if (track.isPodcast) {
                        MisturaCircleButton(
                            icon = Icons.Default.Search,
                            label = stringResource(R.string.podcast_excerpt_search),
                            background = topCircleBg,
                            tint = ink,
                            circleSize = 42.dp,
                            iconSize = SpacingTokens.x20,
                            borderColor = topBorder,
                            onClick = openEpisodeSearch
                        )
                    }
                    MisturaCircleButton(
                        icon = Icons.Default.MoreVert,
                        label = stringResource(R.string.more_options),
                        background = topCircleBg,
                        tint = ink,
                        circleSize = 42.dp,
                        iconSize = SpacingTokens.x20,
                        borderColor = topBorder,
                        onClick = { menu = true }
                    )
                }
            }

            // The artwork takes the height the metadata, controls and footer leave behind, so the
            // Lyrics/Queue/Sound row can never be pushed off-screen by a tall cover.
            BoxWithConstraints(
                modifier = if (scrollable) {
                    Modifier.fillMaxWidth().height(PlayerCoverMinHeight).padding(vertical = SpacingTokens.x8)
                } else {
                    Modifier.fillMaxWidth().weight(1f)
                },
                contentAlignment = Alignment.Center
            ) {
            val coverSide = playerCoverSide(maxWidth, maxHeight)
            // Clean square cover card positioned between the top bar and metadata stack.
            Box(
                Modifier.size(coverSide)
                    .shadow(SpacingTokens.x12, coverShape, clip = false)
                    .clip(coverShape)
                    .pointerInput(Unit) {
                        var artSettleJob: kotlinx.coroutines.Job? = null
                        var artArmed = false
                        val artVelocity = androidx.compose.ui.input.pointer.util.VelocityTracker()
                        detectHorizontalDragGestures(
                            onDragStart = {
                                artArmed = false
                                artSettleJob?.cancel()
                                swipeCommit = null
                                swipeActive = true
                                val current = latestPlayback
                                swipeStartEntryId = current.entryId
                                val previousAllowed = previousChangesTrack(
                                    elapsedMsFromFraction(model.progress.value, current.track.seconds)
                                )
                                val nextIndex = swipeNeighborIndex(current.index, current.queue.size, true)
                                val previousIndex = if (previousAllowed) {
                                    swipeNeighborIndex(current.index, current.queue.size, false)
                                } else null
                                dragNextNeighbor = nextIndex?.let(current.queue::getOrNull)
                                dragNextNeighborId = nextIndex?.let { current.entryIds.getOrNull(it) }
                                dragPreviousNeighbor = previousIndex?.let(current.queue::getOrNull)
                                dragPreviousNeighborId = previousIndex?.let { current.entryIds.getOrNull(it) }
                                artVelocity.resetTracking()
                            },
                            onDragEnd = {
                                artArmed = false
                                val delta = swipeOffset.value
                                val vx = artVelocity.calculateVelocity().x
                                val fastFlick = swipeFlingCrosses(vx, density.density)
                                val wantsCommit = latestProgress.value >= .95f && (abs(delta) > swipeThresholdPx || fastFlick)
                                val goNext = if (fastFlick) vx < 0f else delta < 0f
                                val target = if (goNext) dragNextNeighbor else dragPreviousNeighbor
                                val targetEntryId = if (goNext) dragNextNeighborId else dragPreviousNeighborId
                                if (wantsCommit && target != null) {
                                    // A fling that never crossed the distance threshold still gets one commit tick.
                                    if (!artArmed) artHaptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                    val before = swipeStartEntryId.ifEmpty { latestPlayback.entryId }
                                    artSettleJob = artScope.launch {
                                        if (MotionSystem.reducedMotion()) {
                                            if (goNext) model.next() else model.previous()
                                            swipeOffset.snapTo(0f)
                                        } else {
                                            swipeCommit = SwipeCommit(target, goNext, targetEntryId)
                                            swipeOffset.animateTo(if (goNext) -swipeExitPx else swipeExitPx, MotionSystem.tweenSpec(140))
                                            if (goNext) model.next() else model.previous()
                                            withTimeoutOrNull(600) {
                                                snapshotFlow { latestPlayback.entryId }.first { it != before }
                                            }
                                            swipeOffset.snapTo(0f)
                                            swipeCommit = null
                                        }
                                        dragNextNeighbor = null
                                        dragPreviousNeighbor = null
                                        dragNextNeighborId = null
                                        dragPreviousNeighborId = null
                                        swipeActive = false
                                    }
                                } else {
                                    artSettleJob = artScope.launch {
                                        swipeOffset.animateTo(0f, MotionSystem.spatialSpec())
                                        dragNextNeighbor = null
                                        dragPreviousNeighbor = null
                                        dragNextNeighborId = null
                                        dragPreviousNeighborId = null
                                        swipeActive = false
                                    }
                                }
                            },
                            onDragCancel = {
                                artArmed = false
                                artSettleJob = artScope.launch {
                                    swipeOffset.animateTo(0f, MotionSystem.spatialSpec())
                                    dragNextNeighbor = null
                                    dragPreviousNeighbor = null
                                    dragNextNeighborId = null
                                    dragPreviousNeighborId = null
                                    swipeActive = false
                                }
                            },
                            onHorizontalDrag = { change, dragAmount ->
                                if (latestProgress.value < .95f) return@detectHorizontalDragGestures
                                change.consume()
                                artVelocity.addPosition(change.uptimeMillis, change.position)
                                val next = resistedSwipeOffset(
                                    swipeOffset.value, dragAmount, dragNextNeighbor != null,
                                    dragPreviousNeighbor != null, swipeTravelPx, swipeResistedMaxPx
                                )
                                val step = swipeThresholdStep(artArmed, next, swipeThresholdPx)
                                artArmed = step.armed
                                when (step.event) {
                                    SwipeThresholdEvent.Crossed -> artHaptics.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
                                    SwipeThresholdEvent.Reverted -> performSwipeDeactivateHaptic(artView, artHaptics)
                                    SwipeThresholdEvent.None -> Unit
                                }
                                artScope.launch { swipeOffset.snapTo(next) }
                            }
                        )
                    }
                    .then(modifier)
                    // The animated panel clips this node during opening. Measure its full destination.
                    .onGloballyPositioned { coverBounds(Rect(it.localToRoot(Offset.Zero), it.size.toSize())) }
            ) {
                val peekNeighbor = visibleNeighbor
                if (peekNeighbor != null) {
                    Box(
                        Modifier.fillMaxSize()
                            .then(chromeLayer)
                            .graphicsLayer {
                                val frame = swipeFrame()
                                translationX = frame.neighborOffset
                                alpha = if (frame.neighborVisible) 1f else 0f
                            }
                            .clearAndSetSemantics { }
                    ) {
                        PlaybackArtwork(peekNeighbor.artwork, Modifier.fillMaxSize(), SpacingTokens.x0, colors, peekNeighbor.record.artworkUrl)
                    }
                }
                Box(
                    Modifier.fillMaxSize()
                        .graphicsLayer {
                            val offset = swipeOffset.value
                            val swipeFraction = (offset / swipeExitPx).coerceIn(-1f, 1f)
                            translationX = offset
                            alpha = if (reducedMotion) 1f else (1f - abs(swipeFraction) * .45f).coerceIn(.25f, 1f)
                        }
                ) {
                    if (!sharedArtwork) {
                        Crossfade(
                            track.artwork to track.record.artworkUrl,
                            animationSpec = if (reducedMotion) snap() else tween(MotionSystem.color),
                            label = "player-art"
                        ) { (art, url) ->
                            PlaybackArtwork(art, Modifier.fillMaxSize(), SpacingTokens.x0, colors, url)
                        }
                    }
                }
            }
            }

            Column(
                Modifier.fillMaxWidth()
                    .then(playerContentLayer)
                    .padding(horizontal = SpacingTokens.x24)
            ) {
                // Title + Artist + Favorite button (B-Player: 30sp Bold, 17sp artist, 48dp circular like).
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x12)
                ) {
                    Column(
                        Modifier.weight(1f)
                            .onGloballyPositioned { titleBounds(it.boundsInRoot()) }
                    ) {
                        Box {
                            AnimatedContent(
                                modifier = Modifier.graphicsLayer { alpha = swipeFrame().currentTitleAlpha },
                                targetState = Triple(playback.index, track.id, track.title to displayArtist(track)),
                                transitionSpec = {
                                    if (reducedMotion || activeCommit != null) fadeIn(snap()) togetherWith fadeOut(snap())
                                    else fadeIn(tween(MotionSystem.state)) togetherWith fadeOut(tween(MotionSystem.feedback))
                                },
                                label = "player-track-meta"
                            ) { (_, _, meta) ->
                                val titleStyle = WaveDisplayPlayer
                                val textMeasurer = rememberTextMeasurer()
                                val animateTitle = MotionSystem.decorative(marqueeReady && !showQueue && !scrubbing)
                                Column(verticalArrangement = Arrangement.spacedBy(SpacingTokens.x4)) {
                                    BoxWithConstraints(Modifier.fillMaxWidth()) {
                                        val titleWidthPx = with(LocalDensity.current) { maxWidth.roundToPx() }
                                        val measuredWidth = remember(meta.first, titleStyle, textMeasurer) {
                                            textMeasurer.measure(meta.first, style = titleStyle, maxLines = 1, softWrap = false).size.width
                                        }
                                        val titleOverflows = measuredWidth > titleWidthPx
                                        val scrollTitle = !reducedMotion && animateTitle && titleOverflows
                                        Text(
                                            meta.first,
                                            color = ink,
                                            style = titleStyle,
                                            maxLines = if (reducedMotion) 2 else 1,
                                            softWrap = reducedMotion,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.fillMaxWidth()
                                                .horizontalEdgeFade(SpacingTokens.x18, SpacingTokens.x18, enabled = scrollTitle)
                                                .then(
                                                    if (scrollTitle) Modifier.basicMarquee(iterations = Int.MAX_VALUE) else Modifier
                                                )
                                        )
                                    }
                                    Text(
                                        meta.second,
                                        color = ink.copy(alpha = .72f),
                                        style = MaterialTheme.typography.bodyLarge.copy(
                                            fontSize = 17.sp,
                                            lineHeight = 22.sp
                                        ),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.fillMaxWidth()
                                            .then(
                                                if (track.isPodcast) Modifier else Modifier.clickable {
                                                    if (track.id.startsWith(YTM_PREFIX)) {
                                                        model.detailTracks[track.id] = track
                                                        open("track-detail/artist/${track.id}")
                                                    } else open("artist/${track.record.id}")
                                                }
                                            )
                                            .padding(vertical = SpacingTokens.x2)
                                    )
                                }
                            }
                            val titleNeighbor = visibleNeighbor
                            if (titleNeighbor != null) {
                                Column(
                                    Modifier.graphicsLayer { alpha = swipeFrame().neighborTitleAlpha }.clearAndSetSemantics { },
                                    verticalArrangement = Arrangement.spacedBy(SpacingTokens.x4)
                                ) {
                                    Text(
                                        titleNeighbor.title,
                                        color = ink,
                                        style = WaveDisplayPlayer,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    Text(
                                        displayArtist(titleNeighbor),
                                        color = ink.copy(alpha = .72f),
                                        style = MaterialTheme.typography.bodyLarge.copy(
                                            fontSize = 17.sp,
                                            lineHeight = 22.sp
                                        ),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.fillMaxWidth().padding(vertical = SpacingTokens.x2)
                                    )
                                }
                            }
                        }
                    }
                    val haptics = LocalHapticFeedback.current
                    val favoriteKey = libraryKey(LibraryKind.Track, track.id)
                    val favorite = favoriteKey in saved
                    val favoriteInteraction = remember { MutableInteractionSource() }
                    val favoriteBg by animateColorAsState(
                        targetValue = colors.accentSoft,
                        animationSpec = if (reducedMotion) snap() else tween(180),
                        label = "player-like-bg"
                    )
                    val favoriteLabel = stringResource(if (favorite) R.string.remove_favorite else R.string.add_favorite)
                    Box(
                        Modifier.size(SpacingTokens.x48)
                            .tactilePress(favoriteInteraction, .92f)
                            .clip(CircleShape)
                            .background(favoriteBg)
                            .clickable(interactionSource = favoriteInteraction, indication = ripple(), role = Role.Button) {
                                haptics.performHapticFeedback(if (favorite) HapticFeedbackType.ToggleOff else HapticFeedbackType.ToggleOn)
                                model.save(favoriteKey, track)
                            }
                            .semantics {
                                contentDescription = favoriteLabel
                                selected = favorite
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            if (favorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                            null,
                            Modifier.size(22.dp),
                            tint = colors.accentText
                        )
                    }
                }

                Spacer(Modifier.height(SpacingTokens.x14))

                // Expressive wavy progress bar unified with the mini player and collapsed cookie bubble.
                Column(Modifier.fillMaxWidth()) {
                    ExpressiveProgress(
                        model = model,
                        playback = playback,
                        colors = colors,
                        motionVisible = playerMotionVisible && !showQueue,
                        onScrubbing = { scrubbing = it }
                    )
                    if (playback.phase == PlaybackPhase.Failed) {
                        Row(
                            Modifier.fillMaxWidth().padding(top = SpacingTokens.x10)
                                .clip(RoundedCornerShape(SpacingTokens.x16))
                                .background(stateErrorSoft)
                                .border(1.dp, stateError.copy(alpha = .30f), RoundedCornerShape(SpacingTokens.x16))
                                .padding(start = SpacingTokens.x14, end = SpacingTokens.x6, top = SpacingTokens.x8, bottom = SpacingTokens.x8),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x10)
                        ) {
                            Icon(Icons.Default.Warning, null, Modifier.size(SpacingTokens.x20), stateError)
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(SpacingTokens.x2)) {
                                Text(
                                    stringResource(R.string.state_unavailable),
                                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                                    color = stateError,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    stringResource(R.string.playback_interrupted),
                                    color = colors.ink,
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                            TextButton(
                                onClick = { model.toggle() },
                                modifier = Modifier.heightIn(min = SpacingTokens.x48)
                            ) {
                                Text(
                                    stringResource(R.string.retry),
                                    color = stateError,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(SpacingTokens.x10))
                    MisturaPlayerControls(
                        model = model,
                        playing = playback.playing,
                        failed = playback.phase == PlaybackPhase.Failed,
                        preparing = playback.preparing,
                        colors = colors,
                        primaryBounds = primaryBounds,
                        sharedPrimary = sharedPrimary,
                        isPodcast = track.isPodcast
                    )
                }

                Spacer(Modifier.height(SpacingTokens.x18))

                // Footer: three equal pills (Lyrics/Summary, Queue, Sound) with podcast speed/sleep above.
                val playingFrom by model.playingFrom.collectAsStateWithLifecycle()
                val source = playingFrom.takeUnless { track.isPodcast }
                val playbackSpeed by model.playbackSpeed.collectAsStateWithLifecycle()
                Column(
                    Modifier.fillMaxWidth().padding(bottom = SpacingTokens.x16),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(SpacingTokens.x10)
                ) {
                    if (track.isPodcast) {
                        val speeds = listOf(1f, 1.25f, 1.5f, 1.75f, 2f)
                        val timerSteps = listOf<Int?>(null, 15, 30, 45, 60)
                        val sleepSec by model.sleepTimerSeconds.collectAsStateWithLifecycle()
                        val speedLabel = if (playbackSpeed % 1f == 0f) "${playbackSpeed.toInt()}x" else "${playbackSpeed}x"
                        val speedActive = abs(playbackSpeed - 1f) > 0.05f
                        val timerActive = sleepSec != null
                        val timerMins = sleepSec?.let { (it + 59) / 60 }
                        val timerDescription = stringResource(R.string.settings_sleep_timer)
                        val speedInteraction = remember { MutableInteractionSource() }
                        val timerInteraction = remember { MutableInteractionSource() }
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x12),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                Modifier.widthIn(min = 60.dp).heightIn(min = SpacingTokens.x48)
                                    .tactilePress(speedInteraction, .94f)
                                    .clip(CircleShape)
                                    .background(if (speedActive) colors.accent else colors.surfaceLow)
                                    .border(1.dp, if (speedActive) colors.accent else colors.borderSubtle, CircleShape)
                                    .clickable(interactionSource = speedInteraction, indication = ripple(), role = Role.Button) {
                                        headerHaptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                        val idx = speeds.indexOfFirst { abs(it - playbackSpeed) < 0.05f }
                                        model.setPlaybackSpeed(speeds[(idx + 1) % speeds.size])
                                    }
                                    .padding(horizontal = SpacingTokens.x8),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    speedLabel,
                                    color = if (speedActive) colors.onAccent else colors.ink,
                                    style = MaterialTheme.typography.labelLarge.capFontScale().copy(fontFeatureSettings = "tnum"),
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Box(
                                Modifier.widthIn(min = 60.dp).heightIn(min = SpacingTokens.x48)
                                    .tactilePress(timerInteraction, .94f)
                                    .clip(CircleShape)
                                    .background(if (timerActive) colors.accent else colors.surfaceLow)
                                    .border(1.dp, if (timerActive) colors.accent else colors.borderSubtle, CircleShape)
                                    .clickable(interactionSource = timerInteraction, indication = ripple(), role = Role.Button) {
                                        headerHaptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                        val curIdx = timerSteps.indexOfFirst { it == timerMins }.let { if (it < 0) 0 else it }
                                        model.setSleepTimer(timerSteps[(curIdx + 1) % timerSteps.size])
                                    }
                                    .semantics { contentDescription = timerDescription },
                                contentAlignment = Alignment.Center
                            ) {
                                if (timerMins != null) {
                                    Text(
                                        "${timerMins}m",
                                        color = colors.onAccent,
                                        style = MaterialTheme.typography.labelLarge.capFontScale().copy(fontFeatureSettings = "tnum"),
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                } else {
                                    Icon(Icons.Default.Bedtime, null, Modifier.size(SpacingTokens.x20), tint = colors.ink)
                                }
                            }
                        }
                    } else if (source != null) {
                        // A blank route is a source with no place to open; it stays a plain label.
                        val route = source.route?.takeIf { it.isNotBlank() }
                        Row(
                            Modifier.heightIn(min = SpacingTokens.x48)
                                .clip(RoundedCornerShape(SpacingTokens.x14))
                                .then(if (route != null) Modifier.clickable(role = Role.Button) { open(route) } else Modifier)
                                .padding(horizontal = SpacingTokens.x8),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center
                        ) {
                            Text(
                                stringResource(R.string.playing_from) + " ",
                                color = colors.inkSecondary,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1
                            )
                            Text(
                                source.label,
                                color = colors.ink,
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x8),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        PlayerFooterPill(
                            icon = if (track.isPodcast) StrokeIcons.Sparkle else Icons.Outlined.Lyrics,
                            label = stringResource(if (track.isPodcast) R.string.ai_podcast_summary else R.string.lyrics),
                            active = true,
                            colors = colors,
                            onClick = { if (track.isPodcast) openEpisodeSummary() else open("lyrics") }
                        )
                        PlayerFooterPill(
                            icon = Icons.AutoMirrored.Outlined.QueueMusic,
                            label = stringResource(R.string.queue),
                            active = false,
                            colors = colors,
                            onClick = { showQueue = true }
                        )
                        PlayerFooterPill(
                            icon = Icons.AutoMirrored.Filled.PlaylistAdd,
                            label = stringResource(R.string.player_playlist_pill),
                            active = false,
                            colors = colors,
                            onClick = { choosePlaylistFor = track }
                        )
                    }
                }
            }
        }

        if (menu) {
            TrackActionsSheet(
                track = track,
                model = model,
                saved = saved,
                colors = colors,
                open = open,
                albumLabelRes = R.string.open_album,
                onDismiss = { menu = false }
            )
        }

        choosePlaylistFor?.let { chosen ->
            AddToPlaylistDialog(chosen, model) { choosePlaylistFor = null }
        }

        androidx.activity.compose.BackHandler(enabled = showQueue) { showQueue = false }
        val queueReducedMotion = MotionSystem.reducedMotion()
        androidx.compose.animation.AnimatedVisibility(
            visible = showQueue,
            enter = if (queueReducedMotion) androidx.compose.animation.EnterTransition.None else androidx.compose.animation.slideInVertically(MotionSystem.spatialSpec()) { it } + fadeIn(tween(180, easing = MotionSystem.easeOut)),
            exit = if (queueReducedMotion) androidx.compose.animation.ExitTransition.None else androidx.compose.animation.slideOutVertically(MotionSystem.spatialSpec()) { it } + fadeOut(tween(160, easing = MotionSystem.easeOut)),
            modifier = Modifier.fillMaxSize()
        ) {
            Box(
                Modifier.fillMaxSize()
                    .background(colors.surface)
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical))
            ) {
                QueueScreen(model, playback) { showQueue = false }
            }
        }
    }
}

@Composable
private fun MisturaCircleButton(
    icon: ImageVector,
    label: String,
    background: Color,
    tint: Color,
    circleSize: Dp,
    iconSize: Dp,
    borderColor: Color? = null,
    onClick: () -> Unit
) {
    val haptics = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    Box(
        Modifier.size(SpacingTokens.x48)
            .tactilePress(interaction, .92f)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button) {
                haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                onClick()
            }
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center
    ) {
        Box(
            Modifier.size(circleSize)
                .clip(CircleShape)
                .background(background)
                .then(if (borderColor != null) Modifier.border(1.dp, borderColor, CircleShape) else Modifier),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, null, Modifier.size(iconSize), tint = tint)
        }
    }
}

@Composable
private fun RowScope.PlayerFooterPill(
    icon: ImageVector,
    label: String,
    active: Boolean,
    colors: Tones,
    onClick: () -> Unit
) {
    val haptics = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    val shape = CircleShape
    // A label that cannot fit degrades to icon-only instead of truncating: on a 360dp device
    // "Warteschlange" needs about 80dp of a ~59dp budget, and the old ellipsis left German users
    // with a permanent "Wartes…". The pill keeps its height and the row its rhythm, and the label
    // moves into the content description so TalkBack still says it.
    var labelFits by remember(label) { mutableStateOf(true) }
    Row(
        Modifier.weight(1f).height(SpacingTokens.x48)
            .tactilePress(interaction, .97f)
            .clip(shape)
            .background(if (active) colors.accentSoft else colors.surfaceLow)
            .border(1.dp, if (active) colors.accent.copy(alpha = .25f) else colors.borderSubtle, shape)
            .clickable(interactionSource = interaction, indication = ripple(), role = Role.Button) {
                haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                onClick()
            }
            .then(if (labelFits) Modifier else Modifier.semantics { contentDescription = label })
            .padding(horizontal = SpacingTokens.x8),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, Modifier.size(SpacingTokens.x18), if (active) colors.accentText else colors.ink)
        if (labelFits) {
            Spacer(Modifier.width(SpacingTokens.x6))
            Text(
                label,
                color = if (active) colors.accentText else colors.ink,
                style = MaterialTheme.typography.labelMedium.capFontScale().copy(fontFeatureSettings = null),
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                onTextLayout = { if (it.hasVisualOverflow) labelFits = false }
            )
        }
    }
}

@Composable
private fun MisturaPlayerControls(
    model: MusicModel,
    playing: Boolean,
    failed: Boolean,
    preparing: Boolean = false,
    colors: Tones,
    primaryBounds: ((Rect) -> Unit)? = null,
    sharedPrimary: Boolean = false,
    isPodcast: Boolean = false
) {
    val haptics = LocalHapticFeedback.current
    val prevInteraction = remember { MutableInteractionSource() }
    val centerInteraction = remember { MutableInteractionSource() }
    val nextInteraction = remember { MutableInteractionSource() }
    val prevIcon = if (isPodcast) Icons.Rounded.Replay10 else Icons.Rounded.SkipPrevious
    val nextIcon = if (isPodcast) Icons.Rounded.Forward30 else Icons.Rounded.SkipNext
    val prevLabel = stringResource(if (isPodcast) R.string.skip_back_10 else R.string.previous_track)
    val nextLabel = stringResource(if (isPodcast) R.string.skip_forward_30 else R.string.next_track)
    val toggleLabel = stringResource(playbackToggleLabelRes(playing, failed, preparing))
    val playColors = colors
    Row(
        Modifier.fillMaxWidth().padding(horizontal = SpacingTokens.x18),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier.size(64.dp)
                .tactilePress(prevInteraction, .90f)
                .clip(CircleShape)
                .clickable(interactionSource = prevInteraction, indication = ripple(bounded = false, radius = SpacingTokens.x32), role = Role.Button) {
                    haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                    if (isPodcast) model.seekBySeconds(-10) else model.previous()
                }
                .semantics { contentDescription = prevLabel },
            contentAlignment = Alignment.Center
        ) {
            Icon(prevIcon, null, Modifier.size(34.dp), tint = colors.ink)
        }
        Box(
            Modifier.size(80.dp)
                .tactilePress(centerInteraction, .93f)
                .clip(CircleShape)
                .clickable(interactionSource = centerInteraction, indication = ripple(), role = Role.Button) {
                    haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                    model.toggle()
                }
                .semantics { contentDescription = toggleLabel },
            contentAlignment = Alignment.Center
        ) {
            PlaybackFace(
                playing = playing,
                colors = playColors,
                shape = CircleShape,
                iconSize = 34.dp,
                retry = failed,
                preparing = preparing,
                modifier = Modifier.size(72.dp)
                    .onGloballyPositioned { primaryBounds?.invoke(it.boundsInRoot()) }
                    .graphicsLayer { alpha = if (sharedPrimary) 0f else 1f }
            )
        }
        Box(
            Modifier.size(64.dp)
                .tactilePress(nextInteraction, .90f)
                .clip(CircleShape)
                .clickable(interactionSource = nextInteraction, indication = ripple(bounded = false, radius = SpacingTokens.x32), role = Role.Button) {
                    haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                    if (isPodcast) model.seekBySeconds(30) else model.next()
                }
                .semantics { contentDescription = nextLabel },
            contentAlignment = Alignment.Center
        ) {
            Icon(nextIcon, null, Modifier.size(34.dp), tint = colors.ink)
        }
    }
}

@Composable
private fun QueueTimeRemaining(
    model: MusicModel,
    trackSeconds: Int,
    upcomingSeconds: Int,
    mutedInk: Color
) {
    val progressState = model.progress.collectAsStateWithLifecycle()
    val secondsLeft by remember(trackSeconds, upcomingSeconds, progressState) {
        derivedStateOf { upcomingSeconds + (trackSeconds * (1f - progressState.value)).toInt().coerceAtLeast(0) }
    }
    if (secondsLeft > 0) Text(
        stringResource(R.string.time_remaining, formatTime(secondsLeft)),
        color = mutedInk,
        style = MaterialTheme.typography.labelMedium.copy(
            fontFamily = WaveMono,
            fontFeatureSettings = "tnum"
        )
    )
}

@Composable
internal fun PlaybackArtwork(
    art: ArtKey?,
    modifier: Modifier,
    radius: Dp,
    colors: Tones,
    url: String? = null,
    sharedKey: String? = null,
    decodePx: Int? = null,
    onLoaded: (() -> Unit)? = null,
    contentAlignment: Alignment = Alignment.Center
) {
    val transition = LocalArtworkTransition.current
    val shared = if (transition != null && sharedKey != null) with(transition.shared) {
        Modifier.sharedElement(
            sharedContentState = rememberSharedContentState(sharedKey),
            animatedVisibilityScope = transition.visibility,
            boundsTransform = { _, _ -> MotionSystem.spatialSpec() },
            clipInOverlayDuringTransition = OverlayClip(RoundedCornerShape(radius))
        ).then(modifier)
    } else modifier
    val clipped = shared.clip(RoundedCornerShape(radius))
    val unavailable = stringResource(R.string.artwork_unavailable)
    if (art != null) CatalogArtwork(
        artDrawable(art), clipped, url, decodePx = decodePx, placeholder = colors,
        showPlaceholderIcon = false, onLoaded = onLoaded, contentAlignment = contentAlignment
    )
    else Box(clipped.background(colors.container).semantics { contentDescription = unavailable },
        contentAlignment = Alignment.Center) {
        Icon(Icons.Default.MusicNote, null, Modifier.size(SpacingTokens.x24), colors.ink)
    }
}

@Composable
internal fun PlaybackFace(playing: Boolean, colors: Tones, shape: androidx.compose.ui.graphics.Shape,
    iconSize: Dp, modifier: Modifier = Modifier, retry: Boolean = false, preparing: Boolean = false
) {
    val tint = colors.onAccent
    Box(modifier.clip(shape).background(FloatingTokens.primaryControl(colors)), contentAlignment = Alignment.Center) {
        if (retry) Icon(Icons.Default.Refresh, null, Modifier.size(iconSize), tint = tint)
        // A track that is still being resolved is not playing and not paused: the control must not
        // claim either. It shows the wait instead of a pause button over a position stuck at 0:00.
        else if (preparing) CircularProgressIndicator(
            modifier = Modifier.size(iconSize),
            color = tint,
            strokeWidth = SpacingTokens.x2
        )
        else Canvas(Modifier.size(iconSize)) {
            val u = size.width / 32
            if (playing) {
                for (x in listOf(8f, 18f)) drawRoundRect(tint, Offset(x*u, 6*u),
                    Size(6*u, 20*u), CornerRadius(1.8f*u))
            } else {
                val triangle = Path().apply {
                    moveTo(10*u, 6.5f*u)
                    quadraticTo(8*u, 5.3f*u, 8*u, 8*u)
                    lineTo(8*u, 24*u)
                    quadraticTo(8*u, 26.7f*u, 10*u, 25.5f*u)
                    lineTo(25*u, 17.4f*u)
                    quadraticTo(27.2f*u, 16*u, 25*u, 14.6f*u)
                    close()
                }
                drawPath(triangle, tint)
            }
        }
    }
}

internal val PLAYER_COVER_TITLE_MIN = SpacingTokens.x14
internal val PLAYER_COVER_TITLE_MAX = SpacingTokens.x48
internal val PLAYER_BOTTOM_GAP = SpacingTokens.x24

internal data class PlayerGaps(val coverTitle: Dp, val top: Dp)

/**
 * Spreads the spare vertical room of the maximized player. [content] is the content height with the cover-title gap at
 * its minimum; the bottom gap is fixed. The cover-title gap takes 40% of the spare room up to the maximum and the rest
 * goes above the cover; without spare room the minimum gap is returned and nothing is added above.
 */
internal fun playerGaps(viewport: Dp, content: Dp): PlayerGaps {
    val spare = (viewport - content - PLAYER_BOTTOM_GAP).coerceAtLeast(SpacingTokens.x0)
    val extra = minOf(spare * .4f, PLAYER_COVER_TITLE_MAX - PLAYER_COVER_TITLE_MIN)
    return PlayerGaps(PLAYER_COVER_TITLE_MIN + extra, spare - extra)
}

@Composable
internal fun ExpressiveProgress(
    model: MusicModel, playback: Playback, colors: Tones, compact: Boolean = false, motionVisible: Boolean = true,
    queue: Boolean = false, onScrubbing: (Boolean) -> Unit = {}
) {
    val fraction = model.progress.collectAsStateWithLifecycle()
    val realSeconds by model.realDurationSeconds.collectAsStateWithLifecycle()
    val durationTrackId by model.realDurationTrackId.collectAsStateWithLifecycle()
    val effectiveSeconds = durationForTrack(
        playback.track.id, durationTrackId, realSeconds, playback.track.seconds
    )
    val probeArm = PlaybackProbe.arm
    if (probeArm != null) {
        // The extra observer is sampled only by the Composition control.
        val tick = if (probeArm == PlaybackProbe.Arm.Composition) PlaybackProbe.sliderInvalidation else 0
        val scope = remember(tick, motionVisible) { if (motionVisible) "slider-visible" else "slider-hidden" }
        SideEffect { PlaybackProbe.recordComposition(scope) }
    }
    val wave = MotionSystem.decorative(playback.playing && motionVisible)
    val hiddenProbeWave = probeArm == PlaybackProbe.Arm.Hidden && compact && !motionVisible &&
        playback.playing && ValueAnimator.areAnimatorsEnabled()
    val amplitude by animateFloatAsState(if (wave) 1f else 0f, if (MotionSystem.reducedMotion()) snap() else tween(MotionSystem.state), label = "amplitude")
    val previousPhase = remember { FloatArray(1) }
    val path = remember { Path() }
    val samples = remember { WaveSamples() }
    val density = LocalDensity.current
    val remainingDash = remember(density, compact) {
        with(density) {
            PathEffect.dashPathEffect(floatArrayOf((if (compact) 1.dp else SpacingTokens.x2).toPx(),
                (if (compact) 3.dp else SpacingTokens.x4).toPx()))
        }
    }
    val slider = remember { SliderState() }
    var dragging by remember { mutableStateOf(false) }
    val displayFraction = remember(slider, fraction) {
        derivedStateOf { if (dragging) slider.value else fraction.value }
    }
    val progressLabel = stringResource(R.string.track_progress)
    val progressStateFormat = stringResource(R.string.player_progress_state)
    val hapticView = LocalView.current
    val seekHaptics = remember { SeekHapticTracker() }
    val isPodcast = playback.track.isPodcast
    var showAudioInfo by remember(playback.track.id) { mutableStateOf(false) }
    val seekStep = accessibilitySeekStep(isPodcast)
    val seekBackLabel = stringResource(if (isPodcast) R.string.skip_back_30 else R.string.skip_back_10)
    val seekForwardLabel = stringResource(if (isPodcast) R.string.skip_forward_30 else R.string.skip_forward_10)
    LaunchedEffect(slider, fraction) {
        snapshotFlow { fraction.value }.collect { if (!dragging) slider.value = it }
    }
    val phase = if (wave && probeArm != PlaybackProbe.Arm.Wave || hiddenProbeWave) rememberInfiniteTransition(label = "onda").animateFloat(
        0f, 6.2831855f, infiniteRepeatable(tween(1050, easing = LinearEasing)), label = "fase"
    ) else null
    Column(Modifier.fillMaxWidth().padding(horizontal = if (compact) SpacingTokens.x10 else SpacingTokens.x0,
        vertical = if (compact) SpacingTokens.x0 else SpacingTokens.x6)) {
        Slider(
            state = slider,
            onValueChange = {
                val now = android.os.SystemClock.uptimeMillis()
                if (!dragging) onScrubbing(true)
                if (!dragging) seekHaptics.begin(hapticView, it, effectiveSeconds.toFloat(), now)
                else seekHaptics.move(hapticView, it, effectiveSeconds.toFloat(), now)
                dragging = true
                slider.value = it
            },
            onValueChangeFinished = {
                dragging = false
                onScrubbing(false)
                seekHaptics.end(hapticView)
                model.seek(slider.value)
            },
            // 48dp touch target in both sizes. The M3 Slider sizes itself to max(track, thumb) and ignores the
            // outer height, so the track canvas is 48dp tall; the drawing stays on its vertical center.
            modifier = Modifier.fillMaxWidth().requiredHeight(SpacingTokens.x48)
                .then(if (compact) Modifier.testTag("mini-progress") else Modifier)
                .semantics {
                    contentDescription = progressLabel
                    progressBarRangeInfo = ProgressBarRangeInfo(displayFraction.value.coerceIn(0f, 1f), 0f..1f)
                    progressStateDescription(displayFraction.value, effectiveSeconds) { elapsed, total ->
                        String.format(progressStateFormat, elapsed, total)
                    }?.let { stateDescription = it }
                    customActions = listOf(
                        CustomAccessibilityAction(seekBackLabel) { model.seekBySeconds(-seekStep); true },
                        CustomAccessibilityAction(seekForwardLabel) { model.seekBySeconds(seekStep); true }
                    )
                },
            thumb = { Box(Modifier.size(if (compact) 7.dp else SpacingTokens.x12).background(colors.accent, CircleShape)) },
            track = { state ->
                Canvas(Modifier.fillMaxWidth().height(SpacingTokens.x48)) {
                    val mid = size.height / 2f
                    val ripplePhase = phase?.value?.also { previousPhase[0] = it } ?: previousPhase[0]
                    val rtl = layoutDirection == androidx.compose.ui.unit.LayoutDirection.Rtl
                    fun x(value: Float) = if (rtl) size.width - value else value
                    val progressX = size.width * state.value
                    val segmentThickness = (if (compact) 1.2.dp else 1.7.dp).toPx()
                    val segmentStart = (progressX + SpacingTokens.x4.toPx()).coerceAtMost(size.width)
                    if (segmentStart < size.width) drawLine(
                        colors.inkMuted.copy(alpha = .25f), Offset(x(segmentStart), mid), Offset(x(size.width), mid),
                        strokeWidth = segmentThickness, cap = StrokeCap.Round, pathEffect = remainingDash
                    )
                    if (progressX > 0) {
                        val waveLength = (if (compact) SpacingTokens.x28 else 36.dp).toPx()
                        // The wave grows with the played width and is flat until one period is reached, so a few pixels of progress never draw a spike.
                        val waveHeight = (if (compact) 2.15.dp else 4.9.dp).toPx() * amplitude * (progressX / waveLength).coerceAtMost(1f)
                        val taperDistance = minOf(9.dp.toPx(), progressX * .36f)
                        path.rewind()
                        path.moveTo(x(0f), mid)
                        samples.update(progressX, waveLength, taperDistance)
                        val phaseSin = sin(ripplePhase) * waveHeight
                        val phaseCos = cos(ripplePhase) * waveHeight
                        for (step in 0 until samples.count) {
                            val waveY = samples.sine[step] * phaseCos - samples.cosine[step] * phaseSin
                            path.lineTo(x(progressX * (step + 1) / samples.count), mid + waveY)
                        }
                        drawPath(path, colors.accent, style = Stroke((if (compact) SpacingTokens.x2 else 3.4.dp).toPx(), cap = StrokeCap.Round))
                    }
                }
            }
        )
        if (!compact && !queue) {
            val audioInfo by model.currentAudioInfo.collectAsStateWithLifecycle()
            val audioSourceSettings by model.audioSourceSettings.settings.collectAsStateWithLifecycle()
            val feedback = playerFeedbackRes(playback.phase, playback.reconnecting)
            val qualityLabel = when {
                feedback != null -> null
                !model.realPlayback -> stringResource(R.string.simulation).uppercase()
                !audioSourceSettings.showQualityInfo -> null
                else -> audioInfo?.label
            }
            PlaybackTimeLabels(
                displayFraction, effectiveSeconds, colors, qualityLabel,
                onQualityClick = if (qualityLabel != null) ({ showAudioInfo = true }) else null
            )
            if (showAudioInfo) {
                val info = audioInfo?.takeIf { it.trackId == playback.track.id }
                if (info != null) AudioInfoDialog(info, onDismiss = { showAudioInfo = false })
                else LaunchedEffect(playback.track.id) { showAudioInfo = false }
            }
            if (feedback != null && playback.phase != PlaybackPhase.Failed) {
                Text(
                    stringResource(feedback),
                    modifier = Modifier.fillMaxWidth().padding(top = SpacingTokens.x6)
                        .semantics { liveRegion = LiveRegionMode.Polite },
                    color = colors.ink,
                    style = MaterialTheme.typography.bodySmall,
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}

private class WaveSamples {
    var count = 0
        private set
    var sine = FloatArray(0)
        private set
    var cosine = FloatArray(0)
        private set
    private var width = 0f
    private var period = 0f
    private var taper = 0f

    fun update(newWidth: Float, newPeriod: Float, newTaper: Float) {
        if (width == newWidth && period == newPeriod && taper == newTaper) return
        width = newWidth
        period = newPeriod
        taper = newTaper
        count = (width / 5).toInt().coerceAtLeast(2)
        if (sine.size < count) {
            sine = FloatArray(count + 32)
            cosine = FloatArray(count + 32)
        }
        for (step in 0 until count) {
            val position = width * (step + 1) / count
            val envelope = minOf(1f, position / taper, (width - position) / taper)
            val angle = position * 6.2831855f / period
            sine[step] = sin(angle) * envelope
            cosine[step] = cos(angle) * envelope
        }
    }
}

@Composable
private fun PlaybackTimeLabels(
    fraction: State<Float>,
    seconds: Int,
    colors: Tones,
    qualityLabel: String? = null,
    onQualityClick: (() -> Unit)? = null
) {
    val position by remember(seconds, fraction) { derivedStateOf { (seconds * fraction.value).toInt() } }
    val monoStyle = MaterialTheme.typography.labelMedium.copy(
        fontFeatureSettings = "tnum"
    )
    Box(
        Modifier.fillMaxWidth().heightIn(min = SpacingTokens.x28),
        contentAlignment = Alignment.Center
    ) {
        Text(
            if (seconds > 0) formatTime(position) else "—",
            Modifier.align(Alignment.CenterStart),
            color = colors.ink.copy(alpha = .82f),
            style = monoStyle
        )
        if (!qualityLabel.isNullOrBlank()) {
            val qualityInfoLabel = stringResource(R.string.settings_audio_quality)
            Box(
                Modifier.align(Alignment.Center)
                    .clip(RoundedCornerShape(RadiusTokens.pill))
                    .background(colors.surfaceMid)
                    .border(1.dp, colors.borderSubtle, RoundedCornerShape(RadiusTokens.pill))
                    .then(
                        if (onQualityClick != null) Modifier
                            .clickable(role = Role.Button, onClickLabel = qualityInfoLabel, onClick = onQualityClick)
                            .semantics { contentDescription = qualityInfoLabel }
                        else Modifier
                    )
                    .padding(horizontal = SpacingTokens.x12, vertical = SpacingTokens.x4),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    qualityLabel,
                    color = colors.inkSecondary,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFeatureSettings = "tnum",
                        fontSize = 11.sp,
                        letterSpacing = 0.8.sp,
                        fontWeight = FontWeight.Bold
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        Text(
            if (seconds > 0) "−${formatTime(seconds - position)}" else "–:––",
            Modifier.align(Alignment.CenterEnd),
            color = colors.ink.copy(alpha = .82f),
            style = monoStyle
        )
    }
}

internal fun showClearQueueAction(tab: String, hasUpcoming: Boolean): Boolean =
    tab == "Fila atual" && hasUpcoming

internal fun playbackToggleLabelRes(playing: Boolean, failed: Boolean, preparing: Boolean = false): Int = when {
    failed -> R.string.retry
    preparing -> R.string.player_preparing
    playing -> R.string.pause
    else -> R.string.play
}

internal fun playerFeedbackRes(phase: PlaybackPhase, reconnecting: Boolean): Int? = when {
    phase == PlaybackPhase.Failed -> R.string.playback_interrupted
    reconnecting && phase != PlaybackPhase.Paused -> R.string.reconnecting
    else -> null
}

internal fun queueMayOfferSimilar(track: Track, realPlayback: Boolean, offline: Boolean, hasProvider: Boolean): Boolean =
    hasProvider && track.canSeedSimilar(realPlayback, offline)

@Composable
internal fun QueueScreen(model: MusicModel, playback: Playback, back: () -> Unit) {
    var tab by rememberSaveable { mutableStateOf("Fila atual") }
    val haptics = LocalHapticFeedback.current
    val history by model.listeningHistory.collectAsStateWithLifecycle()
    val paletteRecord = remember(playback.track) {
        playback.track.artwork?.let { art ->
            if (playback.track.record.id == "mostarda" && playback.track.record == model.catalog.records[1]) playback.track.record
            else playback.track.record.copy(art = art)
        }
    }
    val currentColors = tones(paletteRecord, FloatingTokens.missingArtwork)
    // Internal tab keys stay stable; only the visible labels are localized.
    val destinations = listOf("Fila atual", "Histórico", "Recomendações")
    val destinationLabels = listOf(R.string.queue_current, R.string.queue_history, R.string.queue_recommendations)
        .map { stringResource(it) }
    var relatedTracks by remember(playback.track.id) { mutableStateOf<List<Track>>(emptyList()) }
    var relatedLoading by remember(playback.track.id) { mutableStateOf(false) }
    LaunchedEffect(playback.track.id, tab) {
        if (model.realPlayback && tab == "Recomendações" && relatedTracks.isEmpty()) {
            relatedLoading = true
            relatedTracks = model.youtube?.recommendations(playback.track.id).orEmpty()
            relatedLoading = false
        }
    }
    val upcoming = remember(playback.entryIds, playback.index) {
        playback.entryIds.mapIndexed { index, id -> id to index }.drop(playback.index + 1)
    }
    val offlineOnly by model.offlineOnlyMode.collectAsStateWithLifecycle()
    val disconnected = catalogDisconnected()
    val canAddSimilar = queueMayOfferSimilar(playback.track, model.realPlayback, offlineOnly || disconnected, model.youtube != null)
    var similarLoading by remember(playback.track.id) { mutableStateOf(false) }
    val similarScope = rememberCoroutineScope()
    val latestPlayback by rememberUpdatedState(playback)
    var confirmClear by rememberSaveable { mutableStateOf(false) }
    var showSaveQueue by remember { mutableStateOf(false) }
    var queuePlaylistName by remember { mutableStateOf("") }
    val ink = currentColors.ink
    val mutedInk = ink.copy(alpha = .65f)
    val queueTitleLines = titleLinesForFontScale(androidx.compose.ui.platform.LocalDensity.current.fontScale)
    val pillBg = ink.copy(alpha = .10f)
    val queueBg = Brush.verticalGradient(
        0f to currentColors.container,
        0.72f to currentColors.surface,
        1f to currentColors.surface
    )
    if (confirmClear) ModalBottomSheet(
        onDismissRequest = { confirmClear = false },
        containerColor = currentColors.container,
        contentColor = ink,
        shape = RoundedCornerShape(topStart = SpacingTokens.x28, topEnd = SpacingTokens.x28)
    ) {
        Column(
            Modifier.fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = SpacingTokens.x24)
                .padding(bottom = SpacingTokens.x24),
            verticalArrangement = Arrangement.spacedBy(SpacingTokens.x12)
        ) {
            Text(stringResource(R.string.clear_queue_title), color = ink, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text(stringResource(R.string.clear_queue_message), color = mutedInk, style = MaterialTheme.typography.bodyMedium)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x10, Alignment.End)) {
                TextButton(onClick = { confirmClear = false }) {
                    Text(stringResource(R.string.cancel), color = mutedInk)
                }
                Button(
                    onClick = {
                        model.clearUpcoming()
                        confirmClear = false
                        haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                    },
                    shape = RoundedCornerShape(RadiusTokens.pill),
                    colors = ButtonDefaults.buttonColors(containerColor = ink, contentColor = currentColors.surface)
                ) {
                    Text(stringResource(R.string.clear_queue))
                }
            }
        }
    }
    if (showSaveQueue) AlertDialog(
        onDismissRequest = { showSaveQueue = false },
        containerColor = currentColors.container,
        titleContentColor = ink,
        textContentColor = ink,
        title = { Text(stringResource(R.string.queue_save_playlist_title), fontWeight = FontWeight.SemiBold) },
        text = {
            OutlinedTextField(
                value = queuePlaylistName,
                onValueChange = { queuePlaylistName = it },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.new_playlist_name)) }
            )
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (queuePlaylistName.isNotBlank() && playback.queue.isNotEmpty()) {
                        model.createPlaylist(queuePlaylistName, playback.queue)
                        haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                        queuePlaylistName = ""
                        showSaveQueue = false
                    }
                },
                enabled = queuePlaylistName.isNotBlank() && playback.queue.isNotEmpty(),
                modifier = Modifier.heightIn(min = SpacingTokens.x48)
            ) { Text(stringResource(R.string.create_playlist), color = currentColors.accent) }
        },
        dismissButton = {
            TextButton(onClick = { showSaveQueue = false }, modifier = Modifier.heightIn(min = SpacingTokens.x48)) {
                Text(stringResource(R.string.cancel), color = mutedInk)
            }
        }
    )
    Column(Modifier.fillMaxSize().background(queueBg)) {
        // Mistura Queue header: "A seguir" (24sp Bold) on left, Clear + Close circular buttons on right.
        Row(
            Modifier.fillMaxWidth()
                .padding(start = SpacingTokens.x24, end = SpacingTokens.x20, top = SpacingTokens.x14, bottom = SpacingTokens.x10),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                stringResource(R.string.queue_up_next_title),
                color = ink,
                style = MaterialTheme.typography.headlineSmall.copy(
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.4).sp
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Row(horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x4), verticalAlignment = Alignment.CenterVertically) {
                MisturaCircleButton(
                    icon = Icons.AutoMirrored.Filled.PlaylistAdd,
                    label = stringResource(R.string.queue_save_playlist),
                    background = currentColors.surfaceLow,
                    tint = currentColors.ink,
                    circleSize = 42.dp,
                    iconSize = SpacingTokens.x20,
                    borderColor = currentColors.borderSubtle,
                    onClick = {
                        queuePlaylistName = ""
                        showSaveQueue = true
                    }
                )
                if (showClearQueueAction(tab, upcoming.isNotEmpty())) {
                    MisturaCircleButton(
                        icon = Icons.Default.PlaylistRemove,
                        label = stringResource(R.string.clear_queue),
                        background = pillBg,
                        tint = ink,
                        circleSize = 44.dp,
                        iconSize = SpacingTokens.x20,
                        onClick = { confirmClear = true }
                    )
                }
                MisturaCircleButton(
                    icon = Icons.Default.Close,
                    label = stringResource(R.string.back),
                    background = ink.copy(alpha = .12f),
                    tint = ink,
                    circleSize = 44.dp,
                    iconSize = SpacingTokens.x20,
                    onClick = back
                )
            }
        }
        QueueDestinations(destinationLabels, destinationLabels[destinations.indexOf(tab).coerceAtLeast(0)], currentColors) {
            val next = destinations[destinationLabels.indexOf(it)]
            if (next != tab) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
            tab = next
        }
        AnimatedContent(
            targetState = tab,
            modifier = Modifier.weight(1f),
            transitionSpec = {
                if (MotionSystem.reducedMotion()) fadeIn(snap()) togetherWith fadeOut(snap())
                else {
                    val forward = destinations.indexOf(targetState) >= destinations.indexOf(initialState)
                    val offset = { w: Int -> if (forward) w / 6 else -w / 6 }
                    val exitOffset = { w: Int -> if (forward) -w / 8 else w / 8 }
                    (slideInHorizontally(tween(MotionSystem.state, easing = MotionSystem.easeOut), offset) + fadeIn(tween(MotionSystem.state, easing = MotionSystem.easeOut)))
                        .togetherWith(slideOutHorizontally(tween(MotionSystem.feedback, easing = MotionSystem.easeOut), exitOffset) + fadeOut(tween(MotionSystem.feedback, easing = MotionSystem.easeOut)))
                }
            },
            label = "queue-tabs-content"
        ) { activeTab ->
        val queueScroll = rememberLazyListState()
        val queueSpatialSpec = remember { MotionSystem.spatialSpec<Float>() }
        val queuePlacementSpec = remember { MotionSystem.spatialSpec<IntOffset>() }
        val baseTitleStyle = MaterialTheme.typography.titleSmall
        val baseBodyStyle = MaterialTheme.typography.bodySmall
        val queueTitleStyle = remember(baseTitleStyle) {
            baseTitleStyle.copy(fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        }
        val queueSubtitleStyle = remember(baseBodyStyle) {
            baseBodyStyle
        }
        LazyColumn(
            Modifier.fillMaxSize()
                .verticalEdgeFade(topFade = SpacingTokens.x16, bottomFade = SpacingTokens.x32)
                .scrollAwareContinuity(queueScroll, lowerControls = SpacingTokens.x8),
            state = queueScroll,
            contentPadding = PaddingValues(top = SpacingTokens.x12, bottom = SpacingTokens.x16)
        ) {
            if (activeTab == "Fila atual") {
                item {
                    QueueNowPlaying(model, playback, currentColors)
                }
                item {
                    val upcomingSeconds = remember(upcoming, playback.queue) { upcoming.sumOf { playback.queue[it.second].seconds } }
                    Row(
                        Modifier.fillMaxWidth().padding(start = SpacingTokens.x24, end = SpacingTokens.x24, top = SpacingTokens.x14, bottom = SpacingTokens.x6),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            stringResource(R.string.up_next_count, upcoming.size),
                            color = mutedInk,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold
                        )
                        QueueTimeRemaining(model, playback.track.seconds, upcomingSeconds, mutedInk)
                    }
                }
                if (upcoming.isEmpty()) item {
                    Column(Modifier.padding(horizontal = SpacingTokens.x24, vertical = SpacingTokens.x14), verticalArrangement = Arrangement.spacedBy(SpacingTokens.x12)) {
                        Text(stringResource(R.string.queue_no_upcoming), color = mutedInk, style = MaterialTheme.typography.bodyMedium)
                        if (canAddSimilar) FilledTonalButton(
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                similarLoading = true
                                similarScope.launch {
                                    val seed = latestPlayback.track.id
                                    val recommendations = withTimeoutOrNull(8_000) { model.youtube?.recommendations(seed) }.orEmpty()
                                    val excluded = model.dislikedTrackIds.value + model.sessionEarlySkippedIds.value
                                    recommendations.uniqueSuggestions(existing = latestPlayback.queue, limit = SIMILAR_BATCH, excludedIds = excluded).forEach(model::enqueue)
                                    similarLoading = false
                                }
                            },
                            enabled = !similarLoading,
                            modifier = Modifier.heightIn(min = SpacingTokens.x48),
                            colors = ButtonDefaults.filledTonalButtonColors(containerColor = ink.copy(alpha = .14f), contentColor = ink)
                        ) {
                            if (similarLoading) CircularProgressIndicator(Modifier.size(SpacingTokens.x18), color = ink, strokeWidth = SpacingTokens.x2)
                            else Icon(Icons.Default.AutoAwesome, null, Modifier.size(SpacingTokens.x18))
                            Spacer(Modifier.width(SpacingTokens.x8))
                            Text(stringResource(R.string.queue_play_similar))
                        }
                    }
                }
                items(upcoming, key = { it.first }, contentType = { "queue_item" }) { (entryId, index) ->
                    val track = playback.queue[index]
                    val currentIndex by rememberUpdatedState(index)
                    val firstUpcoming by rememberUpdatedState(playback.index + 1)
                    val lastUpcoming by rememberUpdatedState(playback.queue.lastIndex)
                    var distance by remember { mutableFloatStateOf(0f) }
                    var rowHeight by remember { mutableIntStateOf(0) }
                    var raised by remember { mutableStateOf(false) }
                    val reorderLabel = stringResource(R.string.reorder_item, track.title)
                    val moveUpLabel = stringResource(R.string.move_up)
                    val moveDownLabel = stringResource(R.string.move_down)
                    val settle by animateFloatAsState(distance, queueSpatialSpec, label = "fila")
                    Box(
                        Modifier.animateItem(placementSpec = if (raised) null else queuePlacementSpec)
                            .zIndex(if (raised) 1f else 0f)
                            .offset { IntOffset(0, (if (raised) distance else settle).roundToInt()) }
                            .fillMaxWidth().heightIn(min = 64.dp).onSizeChanged { rowHeight = it.height }
                            .background(if (raised) ink.copy(alpha = .12f) else Color.Transparent)
                    ) {
                        val canUp = index > playback.index + 1
                        val canDown = index < playback.queue.lastIndex
                        fun move(to: Int): Boolean {
                            model.move(index, to)
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            return true
                        }
                        Row(
                            Modifier.fillMaxWidth()
                                .clickable(onClickLabel = stringResource(R.string.play), role = Role.Button) {
                                    model.playQueued(entryId)
                                }
                                .padding(start = SpacingTokens.x24, end = SpacingTokens.x12, top = SpacingTokens.x8, bottom = SpacingTokens.x8),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x14)
                        ) {
                            PlaybackArtwork(
                                track.artwork,
                                Modifier.size(SpacingTokens.x48),
                                SpacingTokens.x10,
                                currentColors,
                                track.record.artworkUrl,
                                decodePx = 144
                            )
                            Column(Modifier.weight(1f)) {
                                Text(
                                    track.title,
                                    color = ink,
                                    style = queueTitleStyle,
                                    maxLines = queueTitleLines,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    displayArtist(track),
                                    color = mutedInk,
                                    style = queueSubtitleStyle,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                TrackAction(
                                    Icons.Default.Close,
                                    stringResource(R.string.remove_from_queue, track.title),
                                    mutedInk
                                ) { model.remove(index) }
                                Box(
                                    Modifier.size(SpacingTokens.x48).pointerInput(entryId, model) {
                                        var dragIndex = 0
                                        detectVerticalDragGestures(
                                            onDragStart = { dragIndex = currentIndex; distance = 0f; raised = true },
                                            onDragCancel = { raised = false; distance = 0f },
                                            onDragEnd = { raised = false; distance = 0f }
                                        ) { change, amount ->
                                            change.consume()
                                            if (rowHeight > 0) {
                                                distance += amount
                                                while (distance >= rowHeight && dragIndex < lastUpcoming) {
                                                    model.move(dragIndex, dragIndex + 1)
                                                    dragIndex += 1
                                                    distance -= rowHeight
                                                    haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                                }
                                                while (distance <= -rowHeight && dragIndex > firstUpcoming) {
                                                    model.move(dragIndex, dragIndex - 1)
                                                    dragIndex -= 1
                                                    distance += rowHeight
                                                    haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                                }
                                                distance = distance.coerceIn(
                                                    if (dragIndex == firstUpcoming) 0f else -rowHeight.toFloat(),
                                                    if (dragIndex == lastUpcoming) 0f else rowHeight.toFloat()
                                                )
                                            }
                                        }
                                    }.semantics {
                                        contentDescription = reorderLabel
                                        customActions = listOfNotNull(
                                            if (canUp) CustomAccessibilityAction(moveUpLabel) { move(index - 1) } else null,
                                            if (canDown) CustomAccessibilityAction(moveDownLabel) { move(index + 1) } else null
                                        )
                                    },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(Icons.Default.DragHandle, null, Modifier.size(22.dp), tint = ink.copy(alpha = .50f))
                                }
                            }
                        }
                    }
                }
            } else {
                val tracks = if (activeTab == "Histórico") (playback.history + history).distinctBy(Track::id)
                    else if (model.realPlayback) relatedTracks else model.catalog.tracks.filter { it !in playback.queue }
                if (activeTab == "Recomendações" && relatedLoading) {
                    items(5) { TrackSkeleton() }
                } else if (tracks.isEmpty()) {
                    item { Text(stringResource(R.string.no_tracks_here), Modifier.padding(SpacingTokens.x24), color = mutedInk) }
                } else items(tracks, key = { it.id }) { track ->
                    Row(
                        Modifier.fillMaxWidth()
                            .heightIn(min = 64.dp)
                            .clickable(onClickLabel = stringResource(R.string.play), role = Role.Button) {
                                model.play(tracks, track)
                            }
                            .padding(start = SpacingTokens.x24, end = SpacingTokens.x12, top = SpacingTokens.x8, bottom = SpacingTokens.x8),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x14)
                    ) {
                        PlaybackArtwork(track.artwork, Modifier.size(SpacingTokens.x48), SpacingTokens.x10, currentColors, track.record.artworkUrl)
                        Column(Modifier.weight(1f)) {
                            Text(
                                track.title,
                                color = ink,
                                style = MaterialTheme.typography.titleSmall.copy(
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.SemiBold
                                ),
                                maxLines = queueTitleLines,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                displayArtist(track),
                                color = mutedInk,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (track.available) {
                            TrackAction(Icons.Default.Add, stringResource(R.string.add_to_queue), ink) {
                                model.enqueue(track)
                                haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                            }
                        }
                    }
                }
            }
        }
        }
        // Compact shuffle / repeat pill anchored at the bottom in the artwork palette.
        Row(
            Modifier.fillMaxWidth()
                .padding(horizontal = SpacingTokens.x24, vertical = SpacingTokens.x14)
                .clip(CircleShape)
                .background(currentColors.surfaceLow)
                .border(1.dp, currentColors.borderSubtle, CircleShape)
                .padding(SpacingTokens.x4),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val repeatLabel = stringResource(when (playback.repeat) {
                RepeatMode.Off -> R.string.repeat
                RepeatMode.All -> R.string.repeat_queue_action
                RepeatMode.One -> R.string.repeat_track_action
            })
            QueueToggle(
                Icons.Default.Shuffle,
                stringResource(if (playback.shuffled) R.string.shuffle_on else R.string.shuffle_label),
                playback.shuffled,
                currentColors
            ) {
                model.shuffle()
                haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
            }
            Box(Modifier.width(1.dp).height(SpacingTokens.x20).background(currentColors.borderSubtle))
            QueueToggle(
                if (playback.repeat == RepeatMode.One) Icons.Default.RepeatOne else Icons.Default.Repeat,
                repeatLabel,
                playback.repeat != RepeatMode.Off,
                currentColors
            ) {
                model.repeat()
                haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
            }
        }
    }
}

@Composable
private fun QueueDestinations(labels: List<String>, tab: String, colors: Tones, onSelect: (String) -> Unit) {
    BoxWithConstraints(
        Modifier.padding(horizontal = SpacingTokens.x24).fillMaxWidth()
            .clip(CircleShape)
            .background(colors.surfaceLow)
            .border(1.dp, colors.borderSubtle, CircleShape)
            .padding(SpacingTokens.x4)
            .selectableGroup()
    ) {
        val width = maxWidth / labels.size
        val selected = labels.indexOf(tab)
        val offset by animateDpAsState(width * selected, MotionSystem.spatialSpec(), label = "destino da fila")
        Box(Modifier.matchParentSize()) {
            Box(
                Modifier.offset { IntOffset(offset.roundToPx(), 0) }
                    .width(width)
                    .fillMaxHeight()
                    .padding(horizontal = SpacingTokens.x2)
                    .clip(CircleShape)
                    .background(colors.accentSoft)
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            labels.forEach { label ->
                Box(
                    Modifier.weight(1f).heightIn(min = SpacingTokens.x48).clip(CircleShape)
                        .selectable(label == tab, role = Role.Tab, onClick = { onSelect(label) })
                        .padding(horizontal = SpacingTokens.x4, vertical = SpacingTokens.x4),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        label,
                        color = if (label == tab) colors.accentText else colors.inkSecondary,
                        style = MaterialTheme.typography.labelMedium.capFontScale(),
                        fontWeight = if (label == tab) FontWeight.SemiBold else FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center
                    )
                }
            }
        }
    }
}

@Composable
private fun QueueNowPlaying(model: MusicModel, playback: Playback, colors: Tones) {
    val track = playback.track
    val haptics = LocalHapticFeedback.current
    val queueTitleLines = titleLinesForFontScale(androidx.compose.ui.platform.LocalDensity.current.fontScale)
    val toggleInteraction = remember { MutableInteractionSource() }
    val toggleLabel = stringResource(playbackToggleLabelRes(playback.playing, playback.phase == PlaybackPhase.Failed))
    val cardShape = RoundedCornerShape(SpacingTokens.x18)
    Row(
        Modifier.fillMaxWidth()
            .padding(horizontal = SpacingTokens.x24, vertical = SpacingTokens.x4)
            .clip(cardShape)
            .background(colors.accentSoft)
            .border(1.dp, colors.accent.copy(alpha = .30f), cardShape)
            .padding(horizontal = SpacingTokens.x12, vertical = SpacingTokens.x10),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x12)
    ) {
        PlaybackArtwork(track.artwork, Modifier.size(SpacingTokens.x48), SpacingTokens.x10, colors, track.record.artworkUrl)
        Column(Modifier.weight(1f)) {
            Text(
                track.title,
                color = colors.ink,
                style = MaterialTheme.typography.titleSmall.copy(fontSize = 16.sp, fontWeight = FontWeight.SemiBold),
                maxLines = queueTitleLines,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                displayArtist(track),
                color = colors.inkSecondary,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Equalizer(playback.playing, colors.accent)
        Box(
            Modifier.size(SpacingTokens.x48)
                .tactilePress(toggleInteraction, .92f)
                .clip(CircleShape)
                .clickable(interactionSource = toggleInteraction, indication = ripple(), role = Role.Button) {
                    haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                    model.toggle()
                }
                .semantics { contentDescription = toggleLabel },
            contentAlignment = Alignment.Center
        ) {
            PlaybackFace(
                playing = playback.playing,
                colors = colors,
                shape = CircleShape,
                iconSize = SpacingTokens.x20,
                modifier = Modifier.size(42.dp),
                preparing = playback.preparing
            )
        }
    }
}

@Composable
private fun RowScope.QueueToggle(icon: ImageVector, label: String, active: Boolean, colors: Tones, onClick: () -> Unit) {
    val fillSpec: androidx.compose.animation.core.AnimationSpec<Color> =
        if (MotionSystem.reducedMotion()) snap() else tween(MotionSystem.state)
    val fill by animateColorAsState(if (active) colors.accent else colors.surfaceMid, fillSpec, label = "estado da fila")
    val tint = if (active) colors.onAccent else colors.inkSecondary
    Row(
        Modifier.weight(1f).heightIn(min = SpacingTokens.x48).padding(horizontal = SpacingTokens.x2)
            .clip(CircleShape).background(fill)
            .toggleable(active, role = Role.Switch, onValueChange = { onClick() })
            .padding(horizontal = SpacingTokens.x8, vertical = SpacingTokens.x6),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, Modifier.size(19.dp), tint)
        Text(
            label,
            Modifier.padding(start = 7.dp),
            color = tint,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/** Show id of a podcast episode (its record id), or null when unknown (placeholder ids from feeds without a show link). */
internal fun Track.podcastShowId(): String? =
    record.id.takeIf { isPodcast && it.isNotBlank() && !it.startsWith("ytm-podcast:") && !it.startsWith("ytm-album:") }

/** Seeds the show record like the Podcasts tab does, so the show screen has title and artwork immediately. */
internal fun openPodcastShow(track: Track, showId: String, model: MusicModel, open: (String) -> Unit) {
    if (showId !in model.remoteRecords) model.remoteRecords[showId] = track.record
    open("ytm-podcast/$showId")
}

internal fun downloadActionLabelRes(realPlayback: Boolean, downloading: Boolean, downloaded: Boolean): Int = when {
    downloading -> R.string.offline_cancel_download
    downloaded -> if (realPlayback) R.string.remove_download else R.string.remove_simulated_download
    else -> if (realPlayback) R.string.download_track else R.string.simulate_download
}

@Composable
internal fun TrackActionsSheet(
    track: Track,
    model: MusicModel,
    saved: Set<String>,
    colors: Tones,
    open: ((String) -> Unit)?,
    downloaded: Boolean? = null,
    albumLabelRes: Int = R.string.open_collection,
    onRemoveFromPlaylist: (() -> Unit)? = null,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    var choosePlaylistFor by remember { mutableStateOf<Track?>(null) }
    var showSleepOptions by remember { mutableStateOf(false) }
    var showEpisodeSummary by remember { mutableStateOf(false) }
    var showAudioInfo by remember { mutableStateOf(false) }
    val sleepRemaining by model.sleepTimerSeconds.collectAsStateWithLifecycle()
    val currentAudioInfo by model.currentAudioInfo.collectAsStateWithLifecycle()
    val audioSourceSettings by model.audioSourceSettings.settings.collectAsStateWithLifecycle()
    if (showEpisodeSummary) {
        EpisodeAiSummarySheet(
            track = track,
            model = model,
            colors = colors,
            openSettings = { open?.invoke("settings") },
            onDismiss = {
                showEpisodeSummary = false
                onDismiss()
            }
        )
        return
    }
    choosePlaylistFor?.let { chosen ->
        AddToPlaylistDialog(chosen, model) {
            choosePlaylistFor = null
            onDismiss()
        }
    }
    if (showAudioInfo) {
        val info = currentAudioInfo?.takeIf { it.trackId == track.id }
        if (info != null) {
            AudioInfoDialog(info, onDismiss = { showAudioInfo = false })
        } else {
            showAudioInfo = false
        }
    }
    val sheetColor = lerp(colors.surface, colors.container, .42f)
    val favoriteKey = libraryKey(LibraryKind.Track, track.id)
    val isFavorite = favoriteKey in saved
    val artistName = displayArtist(track)

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = RadiusTokens.sheet, topEnd = RadiusTokens.sheet),
        containerColor = sheetColor,
        contentColor = colors.ink,
        dragHandle = {
            Box(
                Modifier.padding(top = SpacingTokens.x12, bottom = SpacingTokens.x8)
                    .size(width = 36.dp, height = SpacingTokens.x4)
                    .clip(CircleShape)
                    .background(colors.ink.copy(alpha = .28f))
            )
        }
    ) {
        Column(
            Modifier.fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = SpacingTokens.x16)
                .padding(bottom = SpacingTokens.x24),
            verticalArrangement = Arrangement.spacedBy(SpacingTokens.x12)
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = SpacingTokens.x4),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x12)
            ) {
                TrackArtwork(track, colors, size = 52.dp)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(SpacingTokens.x2)) {
                    Text(
                        track.title,
                        color = colors.ink,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        listOf(artistName, track.record.name).filter(String::isNotBlank).joinToString(" · "),
                        color = colors.ink.copy(alpha = .74f),
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                FilledTonalIconToggleButton(
                    checked = isFavorite,
                    onCheckedChange = {
                        haptics.performHapticFeedback(
                            if (isFavorite) HapticFeedbackType.ToggleOff else HapticFeedbackType.ToggleOn
                        )
                        model.save(favoriteKey, track)
                    },
                    modifier = Modifier.size(SpacingTokens.x48),
                    colors = IconButtonDefaults.filledTonalIconToggleButtonColors(
                        containerColor = colors.container,
                        contentColor = colors.ink,
                        checkedContainerColor = colors.selected,
                        checkedContentColor = colors.accent
                    )
                ) {
                    Icon(
                        if (isFavorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                        stringResource(if (isFavorite) R.string.remove_favorite else R.string.add_favorite)
                    )
                }
            }

            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(colors.container)
            ) {
                if (track.isPodcast) {
                    SheetActionRow(
                        icon = Icons.Default.AutoAwesome,
                        label = stringResource(R.string.ai_podcast_summary),
                        subtitle = track.title,
                        colors = colors
                    ) {
                        showEpisodeSummary = true
                    }
                    HorizontalDivider(Modifier.padding(horizontal = SpacingTokens.x16), thickness = Dp.Hairline, color = colors.ink.copy(alpha = .10f))
                }
                val showId = track.podcastShowId()
                if (open != null && track.isPodcast) {
                    // An episode has no album or artist page: its equivalent destination is the show.
                    if (showId != null) {
                        SheetActionRow(
                            icon = Icons.Default.Album,
                            label = stringResource(R.string.view_show),
                            subtitle = track.record.name.takeIf(String::isNotBlank),
                            colors = colors
                        ) {
                            onDismiss()
                            openPodcastShow(track, showId, model, open)
                        }
                        HorizontalDivider(Modifier.padding(horizontal = SpacingTokens.x16), thickness = Dp.Hairline, color = colors.ink.copy(alpha = .10f))
                    }
                } else if (open != null) {
                    SheetActionRow(
                        icon = Icons.Default.Album,
                        label = stringResource(albumLabelRes),
                        subtitle = track.record.name.takeIf(String::isNotBlank),
                        colors = colors
                    ) {
                        onDismiss()
                        if (track.id.startsWith(YTM_PREFIX)) {
                            model.detailTracks[track.id] = track
                            open("track-detail/album/${track.id}")
                        } else open("record/${track.record.id}")
                    }
                    HorizontalDivider(Modifier.padding(horizontal = SpacingTokens.x16), thickness = Dp.Hairline, color = colors.ink.copy(alpha = .10f))
                    SheetActionRow(
                        icon = Icons.Default.Person,
                        label = stringResource(R.string.view_artist),
                        subtitle = artistName,
                        colors = colors
                    ) {
                        onDismiss()
                        if (track.id.startsWith(YTM_PREFIX)) {
                            model.detailTracks[track.id] = track
                            open("track-detail/artist/${track.id}")
                        } else open("artist/${track.record.id}")
                    }
                    HorizontalDivider(Modifier.padding(horizontal = SpacingTokens.x16), thickness = Dp.Hairline, color = colors.ink.copy(alpha = .10f))
                }
                if (track.available) {
                    SheetActionRow(
                        icon = Icons.AutoMirrored.Filled.QueueMusic,
                        label = stringResource(R.string.add_to_queue),
                        colors = colors
                    ) {
                        model.enqueue(track)
                        onDismiss()
                    }
                    HorizontalDivider(Modifier.padding(horizontal = SpacingTokens.x16), thickness = Dp.Hairline, color = colors.ink.copy(alpha = .10f))
                    SheetActionRow(
                        icon = Icons.AutoMirrored.Filled.PlaylistAdd,
                        label = stringResource(R.string.add_to_playlist),
                        colors = colors
                    ) {
                        choosePlaylistFor = track
                    }
                    if (onRemoveFromPlaylist != null) {
                        HorizontalDivider(Modifier.padding(horizontal = SpacingTokens.x16), thickness = Dp.Hairline, color = colors.ink.copy(alpha = .10f))
                        SheetActionRow(
                            icon = Icons.Default.Close,
                            label = stringResource(R.string.remove_from_playlist),
                            colors = colors
                        ) {
                            onDismiss()
                            onRemoveFromPlaylist()
                        }
                    }
                    val downloadedSet by model.downloaded.collectAsStateWithLifecycle()
                    val effectiveDownloaded = downloaded ?: (track.id in downloadedSet)
                    val downloadingNow = track.id in model.downloadingProgress.collectAsStateWithLifecycle().value
                    HorizontalDivider(Modifier.padding(horizontal = SpacingTokens.x16), thickness = Dp.Hairline, color = colors.ink.copy(alpha = .10f))
                    SheetActionRow(
                        icon = if (effectiveDownloaded) StrokeIcons.DownloadDone else StrokeIcons.Download,
                        label = stringResource(downloadActionLabelRes(model.realPlayback, downloadingNow, effectiveDownloaded)),
                        colors = colors
                    ) {
                        model.toggleDownload(track)
                        onDismiss()
                    }
                    HorizontalDivider(Modifier.padding(horizontal = SpacingTokens.x16), thickness = Dp.Hairline, color = colors.ink.copy(alpha = .10f))
                }
                if (audioSourceSettings.showQualityInfo && currentAudioInfo?.trackId == track.id) {
                    val info = currentAudioInfo
                    if (info != null) {
                        HorizontalDivider(Modifier.padding(horizontal = SpacingTokens.x16), thickness = Dp.Hairline, color = colors.ink.copy(alpha = .10f))
                        SheetActionRow(
                            icon = Icons.Default.HighQuality,
                            label = stringResource(R.string.settings_audio_quality),
                            subtitle = info.label.takeIf(String::isNotBlank)
                                ?: stringResource(R.string.state_unavailable),
                            colors = colors
                        ) {
                            showAudioInfo = true
                        }
                    }
                }
                SheetActionRow(
                    icon = Icons.Default.Bedtime,
                    label = stringResource(R.string.settings_sleep_timer),
                    subtitle = sleepRemaining?.let { formatTime(it) },
                    colors = colors
                ) {
                    showSleepOptions = !showSleepOptions
                }
                if (showSleepOptions) {
                    Row(
                        Modifier.fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(start = SpacingTokens.x16, end = SpacingTokens.x16, bottom = SpacingTokens.x12),
                        horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x8)
                    ) {
                        listOf(15, 30, 45, 60).forEach { mins ->
                            val selectedTimer = sleepRemaining != null && (sleepRemaining!! + 59) / 60 == mins
                            FilterChip(
                                selected = selectedTimer,
                                onClick = {
                                    model.setSleepTimer(if (selectedTimer) null else mins)
                                    haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                    onDismiss()
                                },
                                label = { Text(stringResource(R.string.minutes, mins), style = MaterialTheme.typography.labelMedium) },
                                colors = FilterChipDefaults.filterChipColors(
                                    containerColor = colors.surface,
                                    labelColor = colors.ink,
                                    selectedContainerColor = colors.selected,
                                    selectedLabelColor = colors.accent
                                )
                            )
                        }
                        if (sleepRemaining != null) {
                            FilterChip(
                                selected = false,
                                onClick = {
                                    model.setSleepTimer(null)
                                    onDismiss()
                                },
                                label = { Text(stringResource(R.string.settings_off), style = MaterialTheme.typography.labelMedium) },
                                colors = FilterChipDefaults.filterChipColors(
                                    containerColor = colors.surface,
                                    labelColor = colors.ink
                                )
                            )
                        }
                    }
                }
                if (!track.isPodcast) {
                    val dislikedIds by model.dislikedTrackIds.collectAsStateWithLifecycle()
                    val isDisliked = track.id in dislikedIds
                    HorizontalDivider(Modifier.padding(horizontal = SpacingTokens.x16), thickness = Dp.Hairline, color = colors.ink.copy(alpha = .10f))
                    SheetActionRow(
                        icon = if (isDisliked) Icons.Default.ThumbDown else Icons.Default.ThumbDownOffAlt,
                        label = stringResource(if (isDisliked) R.string.track_allow_recommend else R.string.track_dont_recommend),
                        colors = colors
                    ) {
                        // SheetActionRow already signals the row tap; do not tick twice.
                        model.toggleDislikeTrack(track)
                        onDismiss()
                    }
                }
                if (open != null) {
                    HorizontalDivider(Modifier.padding(horizontal = SpacingTokens.x16), thickness = Dp.Hairline, color = colors.ink.copy(alpha = .10f))
                    SheetActionRow(
                        icon = Icons.Default.Tune,
                        label = stringResource(R.string.settings_sound_transitions),
                        colors = colors
                    ) {
                        onDismiss()
                        open("sound-transitions")
                    }
                }
                HorizontalDivider(Modifier.padding(horizontal = SpacingTokens.x16), thickness = Dp.Hairline, color = colors.ink.copy(alpha = .10f))
                SheetActionRow(
                    icon = Icons.Default.Share,
                    label = stringResource(R.string.share),
                    colors = colors
                ) {
                    onDismiss()
                    val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                        .putExtra(Intent.EXTRA_TEXT, "${track.title} · $artistName")
                    context.startActivity(Intent.createChooser(send, null))
                }
            }
        }
    }
}

@Composable
private fun SheetActionRow(
    icon: ImageVector,
    label: String,
    subtitle: String? = null,
    colors: Tones,
    onClick: () -> Unit
) {
    val haptics = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp)
            .tactilePress(interaction, .975f)
            .clickable(interactionSource = interaction, indication = ripple(), role = Role.Button) {
                haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                onClick()
            }
            .padding(horizontal = SpacingTokens.x14, vertical = SpacingTokens.x10),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x14)
    ) {
        Box(
            Modifier.size(38.dp).clip(CircleShape).background(colors.highlight),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, null, Modifier.size(SpacingTokens.x20), colors.accent)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(
                label,
                color = colors.ink,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    subtitle,
                    color = colors.ink.copy(alpha = .78f),
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
internal fun LyricsScreen(model: MusicModel, playback: Playback, back: () -> Unit, colors: Tones,
    presentation: LyricsPresentation? = null
) {
    val fraction = model.progress.collectAsStateWithLifecycle()
    val realSec by model.realDurationSeconds.collectAsStateWithLifecycle()
    val durationTrackId by model.realDurationTrackId.collectAsStateWithLifecycle()
    val track = playback.track
    val durationMs = (durationForTrack(track.id, durationTrackId, realSec, track.seconds).takeIf { it > 0 } ?: 180) * 1000L
    var remoteLyrics by remember(track.id) { mutableStateOf<Lyrics?>(null) }
    var richLyricLines by remember(track.id) { mutableStateOf<List<RichLyricLine>>(emptyList()) }
    var lyricsLoading by remember(track.id) {
        mutableStateOf(presentation == null && model.realPlayback)
    }
    var lyricsTransient by remember(track.id) { mutableStateOf(false) }
    var lyricsRetry by remember(track.id) { mutableIntStateOf(0) }
    val langTag = androidx.compose.ui.platform.LocalConfiguration.current.locales[0].toLanguageTag()
    LaunchedEffect(track.id, presentation, model.realPlayback, langTag, lyricsRetry) {
        if (presentation == null && model.realPlayback) {
            lyricsLoading = true
            lyricsTransient = false
            remoteLyrics = null
            richLyricLines = emptyList()
            val fetched = MultiProviderLyrics.fetchBest(track, langTag) {
                if (track.id.startsWith(YTM_PREFIX)) model.youtube?.ytmLyrics(track.id) else null
            }
            remoteLyrics = fetched.lyrics
            richLyricLines = fetched.richLines
            lyricsTransient = fetched.transient
            lyricsLoading = false
        } else {
            lyricsLoading = false
            lyricsTransient = false
        }
    }
    val lyrics = remember(track, presentation, model.realPlayback, remoteLyrics) {
        val fixture = { originalLyrics.forTrack(track) as Lyrics.Synced }
        when (presentation) {
            LyricsPresentation.Synced -> fixture()
            LyricsPresentation.Plain -> Lyrics.Plain(fixture().lines.map(LyricLine::text))
            LyricsPresentation.Unavailable -> Lyrics.Unavailable
            null -> if (model.realPlayback) remoteLyrics ?: Lyrics.Unavailable else fixture()
        }
    }
    val lines = (lyrics as? Lyrics.Synced)?.lines.orEmpty()
    val interpolatedMs = rememberInterpolatedLyricsMs(
        trackId = track.id,
        playing = playback.playing,
        reportedMsProvider = { (fraction.value * durationMs).toLong() },
        durationMs = durationMs
    )
    val active by remember(lines) {
        derivedStateOf { activeLyricLine(lines, interpolatedMs.value) }
    }
    var sync by rememberSaveable(playback.track.id) { mutableStateOf(true) }
    var seekFlashIndex by remember(track.id) { mutableStateOf<Int?>(null) }
    LaunchedEffect(seekFlashIndex) {
        val flash = seekFlashIndex ?: return@LaunchedEffect
        kotlinx.coroutines.delay(420)
        if (seekFlashIndex == flash) seekFlashIndex = null
    }
    val aiScope = rememberCoroutineScope()
    // Translation is not gated on a Gemini key: the keyless provider is the default and needs no
    // configuration. A key, when present, only replaces the provider with a better one.
    val appContext = LocalContext.current.applicationContext
    val keylessTranslator = remember(appContext) {
        KeylessLyricsTranslator(cacheDir = appContext.cacheDir)
    }
    var showTranslation by remember(playback.track.id) { mutableStateOf(false) }
    var translatedLines by remember(playback.track.id) { mutableStateOf<List<String>?>(null) }
    var translating by remember(playback.track.id) { mutableStateOf(false) }
    var translateError by remember(playback.track.id) { mutableStateOf<String?>(null) }
    // Cleared when the provider answers that the song is already in the interface language:
    // there is then nothing to translate, so the chip has nothing to offer for this track.
    var translationApplies by remember(playback.track.id) { mutableStateOf(true) }
    val list = rememberLazyListState()
    LaunchedEffect(list) {
        list.interactionSource.interactions.collect { if (it is DragInteraction.Start) sync = false }
    }
    val reducedMotion = MotionSystem.reducedMotion()
    val haptics = LocalHapticFeedback.current
    val lyricsBg = Brush.verticalGradient(
        0f to colors.container,
        0.72f to colors.surface,
        1f to colors.surface
    )
    Column(
        Modifier.fillMaxSize()
            .background(lyricsBg)
    ) {
        // B-Letra header: 44dp artwork (r=10), title 15sp SemiBold + artist 13sp, circular close button on right.
        Row(
            Modifier.fillMaxWidth()
                .padding(start = SpacingTokens.x24, end = SpacingTokens.x20, top = SpacingTokens.x12, bottom = SpacingTokens.x8),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x12)
        ) {
            Crossfade(
                playback.track.artwork to playback.track.record.artworkUrl,
                animationSpec = if (reducedMotion) snap() else tween(MotionSystem.color),
                label = "lyrics-art"
            ) { (art, url) ->
                PlaybackArtwork(art, Modifier.size(44.dp), SpacingTokens.x10, colors, url, decodePx = 144)
            }
            Column(Modifier.weight(1f)) {
                Text(
                    playback.track.title,
                    color = colors.ink,
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    displayArtist(playback.track),
                    color = colors.ink.copy(alpha = .70f),
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            MisturaCircleButton(
                icon = Icons.Default.Close,
                label = stringResource(R.string.back),
                background = colors.ink.copy(alpha = .12f),
                tint = colors.ink,
                circleSize = 44.dp,
                iconSize = SpacingTokens.x20,
                onClick = back
            )
        }
        if (translationApplies && !lyricsLoading) {
            val rawLines = when (val l = lyrics) {
                is Lyrics.Synced -> l.lines.map { it.text }
                is Lyrics.Plain -> l.lines
                else -> emptyList()
            }
            if (rawLines.isNotEmpty()) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = SpacingTokens.x24, vertical = SpacingTokens.x2),
                    horizontalArrangement = Arrangement.Start,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FilterChip(
                        selected = showTranslation,
                        onClick = {
                            if (showTranslation) {
                                showTranslation = false
                            } else if (translatedLines != null) {
                                showTranslation = true
                            } else if (!translating) {
                                translating = true
                                translateError = null
                                aiScope.launch {
                                    try {
                                        // A configured key stays an upgrade, never a prerequisite.
                                        val apiKey = model.geminiApiKey()
                                        if (apiKey != null) {
                                            val result = GeminiClient.translateLines(apiKey, rawLines, langTag)
                                            translatedLines = result
                                            showTranslation = result != null
                                            if (result == null) translateError = GeminiClient.lastError ?: "Error"
                                        } else {
                                            when (val result =
                                                keylessTranslator.translate(track.id, rawLines, langTag)) {
                                                is KeylessTranslation.Translated -> {
                                                    translatedLines = result.lines
                                                    showTranslation = true
                                                }
                                                is KeylessTranslation.SameLanguage -> {
                                                    // Already in the interface language: show nothing.
                                                    translatedLines = null
                                                    showTranslation = false
                                                    translationApplies = false
                                                }
                                                KeylessTranslation.Unavailable -> {
                                                    translateError = "unavailable"
                                                }
                                            }
                                        }
                                    } finally {
                                        translating = false
                                    }
                                }
                            }
                        },
                        leadingIcon = { Icon(Icons.Default.AutoAwesome, null, Modifier.size(SpacingTokens.x16)) },
                        label = {
                            Text(
                                stringResource(
                                    when {
                                        translating -> R.string.ai_lyrics_loading
                                        showTranslation -> R.string.ai_lyrics_original
                                        else -> R.string.ai_lyrics_translate
                                    }
                                ),
                                style = MaterialTheme.typography.labelMedium
                            )
                        },
                        shape = RoundedCornerShape(RadiusTokens.pill),
                        border = null,
                        colors = FilterChipDefaults.filterChipColors(
                            containerColor = colors.ink.copy(alpha = .10f),
                            labelColor = colors.ink,
                            iconColor = colors.ink,
                            selectedContainerColor = colors.ink.copy(alpha = .22f),
                            selectedLabelColor = colors.ink,
                            selectedLeadingIconColor = colors.ink
                        )
                    )
                }
                translateError?.let {
                    Text(
                        stringResource(R.string.ai_error_generic),
                        Modifier.fillMaxWidth().padding(horizontal = SpacingTokens.x24, vertical = SpacingTokens.x2),
                        color = colors.ink.copy(alpha = .72f),
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }
        if (lyricsLoading) {
            Column(
                Modifier.weight(1f).fillMaxWidth().padding(horizontal = SpacingTokens.x24, vertical = 36.dp),
                verticalArrangement = Arrangement.spacedBy(22.dp)
            ) {
                listOf(.74f, .90f, .62f, .84f, .52f).forEach { w ->
                    ShimmerBox(Modifier.fillMaxWidth(w).height(30.dp), colors, RoundedCornerShape(SpacingTokens.x10))
                }
            }
        } else if (lyrics == Lyrics.Unavailable) {
            Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = SpacingTokens.x24), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(SpacingTokens.x10)) {
                    Icon(Icons.Default.Lyrics, null, Modifier.size(SpacingTokens.x40), colors.ink.copy(alpha = .45f))
                    ContentNotice(
                        stringResource(R.string.lyrics_unavailable),
                        stringResource(R.string.lyrics_unavailable_hint),
                        retry = if (lyricsTransient) ({ lyricsRetry++ }) else null,
                        colors = colors
                    )
                }
            }
        } else if (lyrics is Lyrics.Plain) {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                LazyColumn(
                    Modifier.fillMaxSize().verticalEdgeFade(topFade = SpacingTokens.x48, bottomFade = 56.dp),
                    contentPadding = PaddingValues(horizontal = SpacingTokens.x24, vertical = SpacingTokens.x24),
                    verticalArrangement = Arrangement.spacedBy(SpacingTokens.x16)
                ) {
                    item {
                        Text(
                            stringResource(R.string.lyrics_unsynced),
                            color = colors.ink.copy(alpha = .60f),
                            style = MaterialTheme.typography.labelLarge
                        )
                    }
                    itemsIndexed(lyrics.lines, key = { index, _ -> "${track.id}-plain-$index" }) { index, line ->
                        val translated = if (showTranslation) translatedLines?.getOrNull(index)?.takeIf(String::isNotBlank) else null
                        Column(Modifier.fillMaxWidth()) {
                            Text(
                                line,
                                color = colors.ink,
                                style = MaterialTheme.typography.headlineSmall.copy(
                                    fontSize = 26.sp,
                                    lineHeight = 32.sp,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = (-0.4).sp
                                )
                            )
                            androidx.compose.animation.AnimatedVisibility(
                                visible = translated != null,
                                enter = if (reducedMotion) fadeIn(snap()) else fadeIn(tween(MotionSystem.state)),
                                exit = if (reducedMotion) fadeOut(snap()) else fadeOut(tween(MotionSystem.feedback))
                            ) {
                                Text(
                                    translated.orEmpty(),
                                    Modifier.padding(top = SpacingTokens.x4),
                                    color = colors.ink.copy(alpha = .68f),
                                    style = MaterialTheme.typography.bodyMedium
                                )
                            }
                        }
                    }
                }
            }
        } else BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val readingSpace = (maxHeight * .22f).coerceIn(SpacingTokens.x28, 136.dp)
            val offset = with(LocalDensity.current) { readingSpace.roundToPx() }
            val lyricBackgrounds = remember(colors) { listOf(colors.container, colors.surface, colors.accentSoft) }
            val karaokeDimAlpha = remember(colors) {
                contrastSafeAlpha(colors.ink, lyricBackgrounds, AaContrast, .42f)
            }
            LaunchedEffect(active, sync, offset) {
                if (sync) {
                    if (ValueAnimator.areAnimatorsEnabled()) list.animateScrollToItem(active, -offset)
                    else list.scrollToItem(active, -offset)
                }
            }
            LazyColumn(
                Modifier.fillMaxSize()
                    .verticalEdgeFade(topFade = SpacingTokens.x48, bottomFade = 56.dp)
                    .scrollAwareContinuity(list, lowerControls = SpacingTokens.x8),
                state = list,
                contentPadding = PaddingValues(start = SpacingTokens.x24, end = SpacingTokens.x24, top = readingSpace, bottom = readingSpace * 1.6f),
                verticalArrangement = Arrangement.spacedBy(SpacingTokens.x18)
            ) {
                itemsIndexed(lines, key = { index, line -> "${track.id}-$index-${line.atMs}" }) { index, line ->
                    val delta = index - active
                    val current = delta == 0
                    val flash = seekFlashIndex == index
                    val highlighted = current || flash
                    val floor = when {
                        current -> 1f
                        abs(delta) == 1 -> .72f
                        else -> .58f
                    }
                    // L1 floor first, then raise it only when the composited text would fail contrast.
                    val lineAlphaTarget = contrastSafeAlpha(colors.ink, lyricBackgrounds, AaContrast, floor)
                    val verseAlpha by animateFloatAsState(
                        targetValue = lineAlphaTarget,
                        animationSpec = if (reducedMotion) snap() else tween(MotionSystem.state, easing = MotionSystem.easeOut),
                        label = "verso-opacidade"
                    )
                    val lineWeight = when {
                        current -> FontWeight.Bold
                        abs(delta) == 1 -> FontWeight.SemiBold
                        else -> FontWeight.Medium
                    }
                    val verseSize = if (current) 25.sp else 24.sp
                    val verseLineHeight = if (current) 31.sp else 30.sp
                    val activeFill by animateColorAsState(
                        targetValue = if (highlighted) colors.accentSoft.copy(alpha = if (current) 1f else .55f) else Color.Transparent,
                        animationSpec = if (reducedMotion) snap() else tween(MotionSystem.state),
                        label = "verso-realce"
                    )
                    val translated = if (showTranslation) translatedLines?.getOrNull(index)?.takeIf(String::isNotBlank) else null
                    val richLine = richLyricLines.getOrNull(index)
                    val romanized = richLine?.romanized
                    val shareCtx = androidx.compose.ui.platform.LocalContext.current
                    Column(
                        Modifier.fillMaxWidth()
                            .heightIn(min = SpacingTokens.x48)
                            .clip(RoundedCornerShape(SpacingTokens.x18))
                            .background(activeFill)
                            .combinedClickable(
                                onClickLabel = stringResource(R.string.seek_to_verse), role = Role.Button,
                                onClick = {
                                    haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                    seekFlashIndex = index
                                    model.seek(line.atMs / durationMs.toFloat())
                                    sync = true
                                },
                                onLongClick = {
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    LyricsCardShare.shareLyricCard(
                                        context = shareCtx,
                                        verse = line.text,
                                        trackTitle = track.title,
                                        artist = track.artistLabel.ifBlank { track.record.artist },
                                        colors = colors
                                    )
                                }
                            )
                            .semantics { selected = current }
                            .padding(horizontal = if (highlighted) SpacingTokens.x14 else SpacingTokens.x0, vertical = if (highlighted) SpacingTokens.x12 else SpacingTokens.x2),
                        verticalArrangement = Arrangement.Center
                    ) {
                        val wordAnnotated = if (current && richLine != null && richLine.words.isNotEmpty()) {
                            val nowPos = interpolatedMs.value
                            androidx.compose.ui.text.buildAnnotatedString {
                                richLine.words.forEachIndexed { wi, word ->
                                    if (wi > 0) append(" ")
                                    val spoken = nowPos >= word.startMs
                                    pushStyle(
                                        androidx.compose.ui.text.SpanStyle(
                                            // Absolute alphas, never parent alpha × child alpha.
                                            color = colors.ink.copy(alpha = if (spoken) verseAlpha else karaokeDimAlpha)
                                        )
                                    )
                                    append(word.text)
                                    pop()
                                }
                            }
                        } else null
                        if (wordAnnotated != null) {
                            Text(
                                wordAnnotated,
                                style = MaterialTheme.typography.headlineMedium.copy(
                                    fontWeight = lineWeight,
                                    fontSize = verseSize,
                                    lineHeight = verseLineHeight,
                                    letterSpacing = (-0.4).sp
                                )
                            )
                        } else {
                            Text(
                                line.text,
                                color = colors.ink.copy(alpha = verseAlpha),
                                style = MaterialTheme.typography.headlineMedium.copy(
                                    fontWeight = lineWeight,
                                    fontSize = verseSize,
                                    lineHeight = verseLineHeight,
                                    letterSpacing = (-0.4).sp
                                )
                            )
                        }
                        if (!romanized.isNullOrBlank()) {
                            Text(
                                romanized,
                                Modifier.padding(top = 3.dp),
                                color = colors.ink.copy(alpha = verseAlpha),
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                        androidx.compose.animation.AnimatedVisibility(
                            visible = translated != null,
                            enter = if (reducedMotion) fadeIn(snap()) else fadeIn(tween(MotionSystem.state)),
                            exit = if (reducedMotion) fadeOut(snap()) else fadeOut(tween(MotionSystem.feedback))
                        ) {
                            Text(
                                translated.orEmpty(),
                                Modifier.padding(top = SpacingTokens.x4),
                                color = colors.ink.copy(alpha = verseAlpha),
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                    }
                }
            }
            androidx.compose.animation.AnimatedVisibility(
                visible = !sync && lyrics is Lyrics.Synced,
                enter = if (reducedMotion) fadeIn(snap()) else fadeIn(tween(MotionSystem.state, easing = MotionSystem.easeOut)),
                exit = if (reducedMotion) fadeOut(snap()) else fadeOut(tween(MotionSystem.feedback, easing = MotionSystem.easeOut)),
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = SpacingTokens.x12)
            ) {
                FilledTonalButton(
                    onClick = { sync = true },
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = colors.ink.copy(alpha = .16f),
                        contentColor = colors.ink
                    )
                ) { Text(stringResource(R.string.resume_sync)) }
            }
        }
        // B-Letra footer: slim 5dp straight progress bar + centered minimal transport (prev 48dp, play 64dp, next 48dp).
        Column(
            Modifier.fillMaxWidth()
                .padding(start = SpacingTokens.x24, end = SpacingTokens.x24, top = SpacingTokens.x4, bottom = SpacingTokens.x20),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            if (!model.realPlayback && lyrics != Lyrics.Unavailable) {
                Text(
                    stringResource(R.string.lyrics_simulation),
                    Modifier.padding(bottom = SpacingTokens.x4),
                    color = colors.ink.copy(alpha = .58f),
                    style = MaterialTheme.typography.labelSmall
                )
            }
            ExpressiveProgress(model, playback, colors, motionVisible = true, queue = true)
            Spacer(Modifier.height(SpacingTokens.x6))
            MisturaCompactControls(model, playback.playing, failed = playback.phase == PlaybackPhase.Failed, colors, isPodcast = track.isPodcast)
        }
    }
}

@Composable
private fun MisturaCompactControls(
    model: MusicModel,
    playing: Boolean,
    failed: Boolean,
    colors: Tones,
    isPodcast: Boolean
) {
    val haptics = LocalHapticFeedback.current
    val prevInteraction = remember { MutableInteractionSource() }
    val centerInteraction = remember { MutableInteractionSource() }
    val nextInteraction = remember { MutableInteractionSource() }
    val prevIcon = if (isPodcast) Icons.Rounded.Replay10 else Icons.Rounded.SkipPrevious
    val nextIcon = if (isPodcast) Icons.Rounded.Forward30 else Icons.Rounded.SkipNext
    val prevLabel = stringResource(if (isPodcast) R.string.skip_back_10 else R.string.previous_track)
    val nextLabel = stringResource(if (isPodcast) R.string.skip_forward_30 else R.string.next_track)
    val toggleLabel = stringResource(playbackToggleLabelRes(playing, failed))
    val playColors = colors
    Row(
        horizontalArrangement = Arrangement.spacedBy(36.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier.size(SpacingTokens.x48)
                .tactilePress(prevInteraction, .90f)
                .clip(CircleShape)
                .clickable(interactionSource = prevInteraction, indication = ripple(bounded = false, radius = SpacingTokens.x24), role = Role.Button) {
                    haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                    if (isPodcast) model.seekBySeconds(-10) else model.previous()
                }
                .semantics { contentDescription = prevLabel },
            contentAlignment = Alignment.Center
        ) {
            Icon(prevIcon, null, Modifier.size(SpacingTokens.x28), tint = colors.ink)
        }
        Box(
            Modifier.size(64.dp)
                .tactilePress(centerInteraction, .93f)
                .clip(CircleShape)
                .clickable(interactionSource = centerInteraction, indication = ripple(), role = Role.Button) {
                    haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                    model.toggle()
                }
                .semantics { contentDescription = toggleLabel },
            contentAlignment = Alignment.Center
        ) {
            PlaybackFace(
                playing = playing,
                colors = playColors,
                shape = CircleShape,
                iconSize = 26.dp,
                modifier = Modifier.fillMaxSize()
            )
        }
        Box(
            Modifier.size(SpacingTokens.x48)
                .tactilePress(nextInteraction, .90f)
                .clip(CircleShape)
                .clickable(interactionSource = nextInteraction, indication = ripple(bounded = false, radius = SpacingTokens.x24), role = Role.Button) {
                    haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                    if (isPodcast) model.seekBySeconds(30) else model.next()
                }
                .semantics { contentDescription = nextLabel },
            contentAlignment = Alignment.Center
        ) {
            Icon(nextIcon, null, Modifier.size(SpacingTokens.x28), tint = colors.ink)
        }
    }
}

/**
 * 60/120Hz interpolated playback clock for lyrics sync.
 * Advances smoothly via [withFrameNanos] while playing and applies gentle drift correction
 * against ExoPlayer's coarse progress updates (snapping immediately on seeks > 450ms).
 */
@Composable
internal fun rememberInterpolatedLyricsMs(
    trackId: String,
    playing: Boolean,
    reportedMsProvider: () -> Long,
    durationMs: Long,
    playbackSpeed: Float = 1f
): State<Long> {
    val state = remember(trackId) { mutableLongStateOf(reportedMsProvider().coerceIn(0L, durationMs)) }
    val latestReported by rememberUpdatedState(reportedMsProvider)
    val latestSpeed by rememberUpdatedState(playbackSpeed)
    LaunchedEffect(trackId, playing, durationMs) {
        state.longValue = latestReported().coerceIn(0L, durationMs)
        // Both branches below run a `withFrameNanos` loop that requests a frame every vsync and keeps
        // the composition permanently busy — the reason an instrumented test never sees the screen
        // idle. The suite turns the whole smoother off; the position it drives is read once above.
        if (MotionSystem.quietLoops) return@LaunchedEffect
        if (!playing) {
            while (true) {
                withFrameNanos {
                    val target = latestReported().coerceIn(0L, durationMs)
                    if (state.longValue != target) state.longValue = target
                }
            }
        }
        var lastFrameNs = 0L
        while (true) {
            withFrameNanos { frameNs ->
                val reported = latestReported().coerceIn(0L, durationMs)
                if (lastFrameNs == 0L) {
                    lastFrameNs = frameNs
                    state.longValue = reported
                    return@withFrameNanos
                }
                val dtMs = ((frameNs - lastFrameNs) / 1_000_000f).coerceIn(0f, 120f)
                lastFrameNs = frameNs
                val predicted = (state.longValue + (dtMs * latestSpeed)).toLong().coerceIn(0L, durationMs)
                val drift = reported - predicted
                state.longValue = when {
                    abs(drift) > 450L -> reported
                    abs(drift) > 40L -> (predicted + (drift * 0.25f).toLong()).coerceIn(0L, durationMs)
                    else -> predicted
                }
            }
        }
    }
    return state
}

