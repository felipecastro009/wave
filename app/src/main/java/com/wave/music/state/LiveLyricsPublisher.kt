package com.wave.music

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.ensureActive

@Composable
internal fun LiveLyricsPublisher(model: MusicModel, track: Track?, playing: Boolean) {
    val liveLyricsEnabled by model.liveLyricsNotification.collectAsStateWithLifecycle()
    LaunchedEffect(liveLyricsEnabled) {
        PlaybackServiceBridge.liveLyricsEnabled.value = liveLyricsEnabled
        if (!liveLyricsEnabled) PlaybackServiceBridge.liveLyricLine.value = null
    }
    LaunchedEffect(model, liveLyricsEnabled, track, playing) {
        PlaybackServiceBridge.liveLyricLine.value = null
        if (!liveLyricsEnabled || track == null || track.isPodcast || !playing || !model.realPlayback) {
            PlaybackServiceBridge.liveLyricLine.value = null
            return@LaunchedEffect
        }
        val fetched = MultiProviderLyrics.fetchBest(track) {
            if (track.id.startsWith(YTM_PREFIX)) model.youtube?.ytmLyrics(track.id) else null
        }
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        val synced = (fetched.lyrics as? Lyrics.Synced)?.lines
        if (synced.isNullOrEmpty()) {
            PlaybackServiceBridge.liveLyricLine.value = null
            return@LaunchedEffect
        }
        val durationMs = ((model.realDurationSeconds.value.takeIf { it > 0 } ?: track.seconds).takeIf { it > 0 } ?: 180) * 1000L
        while (true) {
            val posMs = (model.progress.value * durationMs).toLong()
            val idx = activeLyricLine(synced, posMs)
            PlaybackServiceBridge.liveLyricLine.value = synced.getOrNull(idx)?.text
            kotlinx.coroutines.delay(500L)
        }
    }
}
