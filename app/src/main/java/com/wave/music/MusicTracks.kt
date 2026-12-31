package com.wave.music

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Shared geometry of the track-row family.
 *
 * The five rows (search, album, playlist, artist, queue) used to carry three different heights
 * (64/68/70) and four different label gaps (6/9/9/10). One height and one gap now, so the same
 * list reads the same everywhere and one more track fits on screen.
 */
internal object TrackRowTokens {
    val height = 64.dp
    val labelGap = SpacingTokens.x10
}

private val TrackShape = RoundedCornerShape(RadiusTokens.row)

/** True when the running build uses the real Media3 player and real offline downloads. */
internal val LocalRealPlayback = staticCompositionLocalOf { false }

internal fun downloadBadgeLabelRes(realPlayback: Boolean): Int =
    if (realPlayback) R.string.filter_downloaded else R.string.simulated_download


@Composable
private fun TrackSurface(
    track: Track, colors: Tones, active: Boolean, playing: Boolean, height: Dp,
    onClick: () -> Unit, selection: Boolean? = null, divide: Boolean = true,
    body: @Composable RowScope.() -> Unit
) {
    val fill by animateColorAsState(
        when {
            selection == true -> colors.selected
            active -> colors.highlight
            else -> Color.Transparent
        },
        MotionSystem.tweenSpec(MotionSystem.state), label = "superfície da faixa"
    )
    val interaction = if (selection != null) Modifier.toggleable(
        value = selection, enabled = track.available, role = Role.Checkbox, onValueChange = { onClick() }
    ) else Modifier.clickable(enabled = track.available, role = Role.Button, onClick = onClick)
    val unavailable = stringResource(R.string.state_unavailable)
    val playingState = stringResource(R.string.state_playing)
    val pausedState = stringResource(R.string.state_paused)
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = height).clip(TrackShape).background(fill)
                .then(interaction).semantics {
                    if (!track.available) stateDescription = unavailable
                    else if (active) stateDescription = if (playing) playingState else pausedState
                }.padding(horizontal = 6.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            content = body
        )
        if (divide) HorizontalDivider(
            Modifier.padding(horizontal = 8.dp), thickness = Dp.Hairline,
            color = if (active || selection == true) Color.Transparent else colors.ink.copy(alpha = .11f)
        )
    }
}

@Composable
private fun TrackIndex(
    number: Int, padded: Boolean, active: Boolean, playing: Boolean, colors: Tones, selection: Boolean? = null
) {
    Box(Modifier.widthIn(min = 30.dp), contentAlignment = Alignment.Center) {
        when {
            selection == true -> Icon(Icons.Default.Check, null, Modifier.size(19.dp), colors.accent)
            active && selection == null -> Equalizer(playing, colors.accent)
            else -> Text(
                if (padded) number.toString().padStart(2, '0') else number.toString(),
                color = colors.trackSecondary,
                style = MaterialTheme.typography.bodySmall.copy(
                    fontFeatureSettings = "tnum",
                    fontWeight = FontWeight.SemiBold
                ),
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
        }
    }
}

private val Tones.trackSecondary get() = lerp(ink, surface, .20f)

@Composable
internal fun TrackArtwork(
    track: Track, colors: Tones, size: Dp = 44.dp, description: String? = null
) {
    val modifier = Modifier.size(size).clip(RoundedCornerShape(10.dp))
    val decodePx = with(androidx.compose.ui.platform.LocalDensity.current) {
        size.roundToPx().coerceIn(120, 256)
    }
    val artwork = track.artwork
    val unavailable = stringResource(R.string.artwork_unavailable)
    if (artwork != null) CatalogArtwork(
        artDrawable(artwork),
        if (description == null) modifier else modifier.semantics { contentDescription = description },
        track.record.artworkUrl,
        decodePx = decodePx
    )
    else Box(modifier.background(colors.container).semantics { contentDescription = unavailable },
        contentAlignment = Alignment.Center) {
        Icon(Icons.Default.MusicNote, null, Modifier.size(21.dp), colors.trackSecondary)
    }
}

// Returns the credited artists, or the given fallback when the track has none.
internal fun artistOrFallback(track: Track, fallback: String) = track.artistLabel.ifBlank { fallback }

// Artist text shown in the UI, with the localized "unknown artist" fallback.
@Composable
internal fun displayArtist(track: Track) = artistOrFallback(track, stringResource(R.string.unknown_artist))

internal fun titleLinesForFontScale(fontScale: Float, baseLines: Int = 1): Int =
    if (fontScale >= 1.3f) maxOf(baseLines, 2) else baseLines

@Composable
internal fun TrackLabel(
    track: Track, colors: Tones, modifier: Modifier = Modifier,
    active: Boolean = false, showDuration: Boolean = false, titleLines: Int = 1
) {
    val effectiveLines = titleLinesForFontScale(LocalDensity.current.fontScale, titleLines)
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        // Row titles read on the type scale: 17 sp was a literal that only this row used.
        TrackText(track.title, MaterialTheme.typography.titleMedium,
            if (active) colors.accent else colors.ink, effectiveLines)
        val artist = displayArtist(track)
        val subtitle = when {
            !track.available -> stringResource(R.string.track_unavailable, artist)
            showDuration && track.seconds > 0 -> "$artist · ${track.durationLabel}"
            else -> artist
        }
        TrackText(subtitle, MaterialTheme.typography.bodyMedium, colors.trackSecondary)
    }
}

@Composable
private fun TrackText(text: String, style: TextStyle, color: Color, maxLines: Int = 1) {
    Text(text, color = color, style = style, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
}

@Composable
internal fun TrackAction(icon: ImageVector, label: String, color: Color, onClick: () -> Unit) {
    IconButton(onClick, modifier = Modifier.size(48.dp)) {
        Icon(icon, label, tint = color, modifier = Modifier.size(20.dp))
    }
}

@Composable
private fun TrackFavorite(track: Track, saved: Boolean, colors: Tones, onClick: () -> Unit) {
    val haptics = LocalHapticFeedback.current
    TrackAction(
        if (saved) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
        stringResource(if (saved) R.string.unlike_track else R.string.like_track, track.title),
        if (saved) colors.accent else colors.trackSecondary
    ) {
        haptics.performHapticFeedback(if (saved) HapticFeedbackType.ToggleOff else HapticFeedbackType.ToggleOn)
        onClick()
    }
}

/** Duration badge for long live sets and mixes in search results. */
internal fun trackDurationBadgeRes(track: Track): Int? = when {
    track.seconds <= 900 -> null
    track.title.contains("ao vivo", ignoreCase = true) || track.title.contains("live", ignoreCase = true) -> R.string.badge_live
    else -> R.string.badge_mix
}

@Composable
internal fun SearchTrackItem(
    track: Track, active: Boolean, playing: Boolean, downloaded: Boolean, colors: Tones,
    onClick: () -> Unit, menu: @Composable () -> Unit
) {
    TrackSurface(track, colors, active, playing, TrackRowTokens.height, onClick) {
        TrackArtwork(track, colors, description = stringResource(R.string.artwork_of, track.title))
        TrackLabel(track, colors, Modifier.weight(1f).padding(horizontal = TrackRowTokens.labelGap), active, titleLines = 2)
        if (active) Equalizer(playing, colors.accent)
        trackDurationBadgeRes(track)?.let { badgeRes ->
            Box(
                Modifier.padding(end = 6.dp).clip(RoundedCornerShape(999.dp))
                    .background(colors.surfaceMid)
                    .padding(horizontal = 7.dp, vertical = 2.dp)
            ) {
                Text(
                    stringResource(badgeRes),
                    color = colors.inkSecondary,
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    maxLines = 1
                )
            }
        }
        TrackDownloadBadge(downloaded, colors)
        TrackDuration(track.durationLabel.takeIf { track.seconds > 0 }.orEmpty(), colors)
        menu()
    }
}

@Composable
internal fun DownloadProgressGlyph(
    downloaded: Boolean,
    progress: Float?,
    colors: Tones,
    label: String,
    modifier: Modifier = Modifier.size(48.dp),
    ringSize: Dp = 24.dp,
    idleTint: Color = colors.trackSecondary,
    paused: Boolean = false,
    onClick: () -> Unit
) {
    val isDownloading = progress != null
    val smoothProgress by animateFloatAsState(
        targetValue = (progress ?: 0f).coerceIn(0f, 1f),
        // A progress arc is motion too: reduced motion jumps straight to the new value.
        animationSpec = if (MotionSystem.reducedMotion()) snap() else tween(MotionSystem.feedback),
        label = "download-progress"
    )
    val stateKey = when {
        isDownloading -> 1
        downloaded -> 2
        else -> 0
    }
    IconButton(onClick = onClick, modifier = modifier) {
        AnimatedContent(
            targetState = stateKey,
            transitionSpec = {
                if (MotionSystem.reducedMotion()) fadeIn(snap()) togetherWith fadeOut(snap())
                else (fadeIn(tween(MotionSystem.feedback)) + scaleIn(initialScale = .82f, animationSpec = tween(MotionSystem.feedback)))
                    .togetherWith(fadeOut(tween(MotionSystem.feedback)))
            },
            label = "download-state-morph"
        ) { state ->
            when (state) {
                1 -> Box(Modifier.size(ringSize), contentAlignment = Alignment.Center) {
                    if (smoothProgress > 0.02f) {
                        CircularProgressIndicator(
                            progress = { smoothProgress },
                            modifier = Modifier.size(ringSize),
                            color = if (paused) colors.accent.copy(alpha = .55f) else colors.accent,
                            trackColor = colors.ink.copy(alpha = .16f),
                            strokeWidth = 2.4.dp
                        )
                    } else {
                        CircularProgressIndicator(
                            modifier = Modifier.size(ringSize),
                            color = if (paused) colors.accent.copy(alpha = .55f) else colors.accent,
                            trackColor = colors.ink.copy(alpha = .16f),
                            strokeWidth = 2.4.dp
                        )
                    }
                    Icon(
                        StrokeIcons.Download,
                        label,
                        Modifier.size(ringSize * 0.52f),
                        colors.accent
                    )
                }
                2 -> Icon(StrokeIcons.DownloadDone, label, Modifier.size(24.dp), colors.accent)
                else -> Icon(StrokeIcons.Download, label, Modifier.size(24.dp), idleTint)
            }
        }
    }
}

@Composable
private fun TrackDownloadBadge(downloaded: Boolean, colors: Tones, downloadProgress: Float? = null) {
    if (downloadProgress != null) {
        val smooth by animateFloatAsState(
            targetValue = downloadProgress.coerceIn(0f, 1f),
            animationSpec = if (MotionSystem.reducedMotion()) snap() else tween(MotionSystem.feedback),
            label = "row-download-progress"
        )
        val percent = percentLabel(downloadProgress, LocalConfiguration.current.locales[0])
        val progressDescription = stringResource(R.string.offline_download_progress, percent)
        Box(Modifier.padding(end = 6.dp).size(20.dp).clearAndSetSemantics { contentDescription = progressDescription },
            contentAlignment = Alignment.Center) {
            if (smooth > 0.02f) {
                CircularProgressIndicator(
                    progress = { smooth },
                    modifier = Modifier.size(18.dp),
                    color = colors.accent,
                    trackColor = colors.ink.copy(alpha = .16f),
                    strokeWidth = 2.dp
                )
            } else {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    color = colors.accent,
                    trackColor = colors.ink.copy(alpha = .16f),
                    strokeWidth = 2.dp
                )
            }
            Icon(StrokeIcons.Download, null, Modifier.size(10.dp), colors.accent)
        }
        return
    }
    if (!downloaded) return
    Box(Modifier.padding(end = 6.dp).size(18.dp), contentAlignment = Alignment.Center) {
        val badgeLabel = stringResource(downloadBadgeLabelRes(LocalRealPlayback.current))
        Icon(StrokeIcons.DownloadDone, badgeLabel, Modifier.size(16.dp), colors.accent)
    }
}

@Composable
private fun TrackDuration(duration: String, colors: Tones) {
    if (duration.isBlank()) return
    Text(duration, Modifier.padding(start = 2.dp).widthIn(min = 34.dp),
        color = colors.trackSecondary, style = MaterialTheme.typography.bodySmall.copy(
            fontFeatureSettings = "tnum",
            textAlign = TextAlign.End
        ), maxLines = 1)
}

@Composable
internal fun AlbumTrackItem(
    track: Track, position: Int, active: Boolean, playing: Boolean, saved: Boolean,
    downloaded: Boolean, selection: Boolean?, colors: Tones, onClick: () -> Unit,
    onFavorite: () -> Unit, onDownload: () -> Unit, downloadProgress: Float? = null,
    menu: @Composable () -> Unit
) {
    TrackSurface(track, colors, active, playing, TrackRowTokens.height, onClick, selection) {
        TrackIndex(position, false, active, playing, colors, selection)
        TrackLabel(track, colors, Modifier.weight(1f).padding(start = TrackRowTokens.labelGap), active, showDuration = true)
        if (selection == null) {
            if (track.available) TrackDownloadBadge(downloaded, colors, downloadProgress)
            TrackFavorite(track, saved, colors, onFavorite)
            menu()
        }
    }
}

@Composable
internal fun PlaylistTrackItem(
    track: Track, position: Int, active: Boolean, playing: Boolean, downloaded: Boolean,
    selection: Boolean?, colors: Tones, onClick: () -> Unit, downloadProgress: Float? = null,
    handle: (@Composable () -> Unit)? = null,
    menu: @Composable () -> Unit
) {
    TrackSurface(track, colors, active, playing, TrackRowTokens.height, onClick, selection) {
        TrackIndex(position, false, active, playing, colors, selection)
        TrackArtwork(track, colors)
        TrackLabel(track, colors, Modifier.weight(1f).padding(horizontal = TrackRowTokens.labelGap), active)
        TrackDownloadBadge(downloaded, colors, downloadProgress)
        TrackDuration(track.durationLabel.takeIf { track.seconds > 0 }.orEmpty(), colors)
        if (selection == null) {
            menu()
            handle?.invoke()
        }
    }
}

@Composable
internal fun ArtistPopularTrackItem(
    track: Track, position: Int, active: Boolean, playing: Boolean, saved: Boolean,
    colors: Tones, onClick: () -> Unit, onFavorite: () -> Unit, menu: @Composable () -> Unit
) {
    TrackSurface(track, colors, active, playing, TrackRowTokens.height, onClick) {
        TrackIndex(position, false, active, playing, colors)
        TrackArtwork(track, colors)
        TrackLabel(track, colors, Modifier.weight(1f).padding(start = TrackRowTokens.labelGap), active, showDuration = true)
        TrackFavorite(track, saved, colors, onFavorite)
        menu()
    }
}

@Composable
internal fun QueueTrackItem(
    track: Track, colors: Tones, active: Boolean = false, playing: Boolean = false,
    onClick: () -> Unit, leading: @Composable () -> Unit = {}, trailing: @Composable () -> Unit
) {
    TrackSurface(track, colors, active, playing, TrackRowTokens.height, onClick, divide = !active) {
        leading()
        TrackArtwork(track, colors, if (active) 48.dp else 44.dp)
        TrackLabel(track, colors, Modifier.weight(1f).padding(start = TrackRowTokens.labelGap), active, showDuration = true)
        trailing()
    }
}

/**
 * Returns the id of the entry that should render as active. Prefers the exact queue entry, then falls back to the
 * first entry with the same track id (the queue may have been built from another surface). Null before playback starts.
 */
internal fun activeEntryId(entries: List<TrackEntry>, playback: Playback): String? {
    if (!playback.hasStarted) return null
    return entries.firstOrNull { it.id == playback.entryId }?.id
        ?: entries.firstOrNull { it.track.id == playback.track.id }?.id
}
