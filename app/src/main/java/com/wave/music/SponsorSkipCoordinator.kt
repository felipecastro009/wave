package com.wave.music

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Runs SponsorBlock skip checks only while the feature is enabled and a YouTube track is actually
 * playing. The fetch is owned by collectLatest: a track change, pause or disable cancels the old
 * polling loop and the fetch result is revalidated against the current track before it can seek.
 *
 * A pause/resume of the same track keeps the prepared segments and the manual-seek cooldown.
 */
internal class SponsorSkipCoordinator(
    private val enabled: StateFlow<Boolean>,
    private val playback: StateFlow<Playback>,
    private val positionMs: () -> Long,
    private val seekTo: (Long) -> Unit,
    private val fetch: suspend (String) -> List<SponsorSegment> = { SponsorBlockClient.fetchSegments(it) },
    private val controller: SponsorSkipController = SponsorSkipController(),
    private val tickMs: Long = 400L
) {
    fun start(scope: CoroutineScope): Job = scope.launch {
        var preparedTrackId: String? = null
        var segments: List<SponsorSegment> = emptyList()
        combine(enabled, playback) { flag, state ->
            if (flag && state.phase == PlaybackPhase.Playing && !state.track.isPodcast &&
                state.track.id.startsWith(YTM_PREFIX)
            ) state.track.id else null
        }.distinctUntilChanged().collectLatest { trackId ->
            if (trackId == null) return@collectLatest
            if (trackId != preparedTrackId) {
                preparedTrackId = trackId
                controller.onTrackChanged()
                val fetched = fetch(trackId.removePrefix(YTM_PREFIX))
                val current = playback.value
                if (!enabled.value || current.phase != PlaybackPhase.Playing || current.track.id != trackId) {
                    return@collectLatest
                }
                segments = fetched
            }
            while (isActive) {
                val current = playback.value
                if (!enabled.value || current.phase != PlaybackPhase.Playing || current.track.id != trackId) break
                val target = controller.targetSkipEndMs(positionMs(), segments)
                if (target != null) seekTo(target)
                delay(tickMs)
            }
        }
    }
}
