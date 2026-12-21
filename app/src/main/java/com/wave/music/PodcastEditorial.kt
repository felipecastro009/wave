package com.wave.music

import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.automirrored.outlined.QueueMusic
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Never repeat the current mini-player item or offer remote-only resume offline. */
internal fun podcastEditorialResume(
    progress: List<PodcastProgress>, activeTrackId: String?, offline: Boolean, downloaded: Set<String>
): PodcastProgress? = progress.firstOrNull {
    it.trackId != activeTrackId && it.fraction.isFinite() && it.fraction > 0f && it.fraction < 1f &&
        (!offline || it.trackId in downloaded)
}

internal fun podcastEditorialDownloads(
    offlineTracks: List<Track>, knownTracks: List<Track>, downloaded: Set<String>
): List<Track> = (offlineTracks + knownTracks)
    .filter { it.isPodcast && it.id in downloaded }
    .distinctBy(Track::id)

/** Compact editorial duration for podcast pills (e.g. "58 min", "2h 51m"). */
private fun formatPodcastBadgeDuration(seconds: Int): String {
    val mins = ((seconds + 30) / 60).coerceAtLeast(1)
    val h = mins / 60
    val m = mins % 60
    return when {
        h > 0 && m > 0 -> "${h}h ${m}m"
        h > 0 -> "${h}h"
        else -> "$m min"
    }
}

private val viewCountNoisePattern = Regex("""(?i)\b\d[\d.,\s]*(?:mil|k|m|mi)?\s*(?:visualiza[çc][õo]es|views?|vistas|visualizaciones|vues)\b""")

private fun cleanPodcastByline(raw: String?): String? =
    raw?.trim()?.takeIf { it.isNotBlank() && !viewCountNoisePattern.containsMatchIn(it) }

@Composable
internal fun PodcastEditorialHeading(
    title: String,
    top: Int = 24,
    trailing: String? = null
) {
    Row(
        Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = top.dp, bottom = 8.dp),
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            title, color = Neutral.ink, modifier = Modifier.weight(1f).semantics { heading() },
            style = MaterialTheme.typography.titleLarge.copy(fontSize = 22.sp, lineHeight = 26.sp,
                fontWeight = FontWeight.SemiBold, letterSpacing = (-.35).sp),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        if (!trailing.isNullOrBlank()) {
            Text(
                trailing,
                color = NeutralMuted,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(bottom = 2.dp)
            )
        }
    }
}

@Composable
internal fun PodcastEditorialLead(
    track: Track, progress: PodcastProgress? = null, onDetails: (() -> Unit)? = null,
    onQueue: (() -> Unit)? = null, onPlay: () -> Unit
) {
    val resume = progress?.takeIf { it.fraction.isFinite() && it.fraction > 0f && it.fraction < 1f }
    val remaining = resume?.takeIf { it.durationSeconds > 0 }?.let {
        ((1f - it.fraction) * it.durationSeconds).toLong().coerceAtLeast(1L)
    }
    val duration = track.seconds.takeIf { it > 0 }?.let(::formatPodcastBadgeDuration)
    val detail = when {
        remaining != null -> stringResource(R.string.time_remaining, DateUtils.formatElapsedTime(remaining))
        resume != null -> null
        else -> duration
    }
    val show = cleanPodcastByline(track.record.name.takeIf { it.isNotBlank() && it != track.title })
        ?: cleanPodcastByline(track.artistLabel)
    PodcastEditorialCard(
        title = track.title, byline = show, detail = detail,
        artwork = track.artwork, artworkUrl = track.record.artworkUrl,
        progress = resume?.fraction, resultsLead = false, onAction = onPlay, onDetails = onDetails,
        onQueue = onQueue, durationBadge = duration
    )
}

@Composable
internal fun PodcastEditorialShowLead(show: Record, onOpen: () -> Unit) {
    PodcastEditorialCard(
        title = show.name, byline = show.artist.takeIf { it.isNotBlank() && it != show.name },
        detail = stringResource(R.string.podcast_singular), artwork = show.art,
        artworkUrl = show.artworkUrl, progress = null, resultsLead = true, onAction = onOpen
    )
}

@Composable
internal fun PodcastEditorialResumeRow(
    track: Track,
    progress: PodcastProgress,
    onOpen: () -> Unit,
    onPlay: () -> Unit
) {
    val coverTones = tones(
        Record("podcast-resume-row", track.title, track.artistLabel, "Podcast", track.artwork ?: ArtKey.Focus, track.record.artworkUrl),
        LocalScreenTones.current
    )
    val remaining = progress.takeIf { it.fraction.isFinite() && it.fraction > 0f && it.fraction < 1f && it.durationSeconds > 0 }?.let {
        ((1f - it.fraction) * it.durationSeconds).toLong().coerceAtLeast(1L)
    }
    val show = cleanPodcastByline(track.record.name.takeIf { it.isNotBlank() && it != track.title })
        ?: cleanPodcastByline(track.artistLabel)
    val remainingText = remaining?.let { stringResource(R.string.time_remaining, DateUtils.formatElapsedTime(it)) }
        ?: track.seconds.takeIf { it > 0 }?.let(::formatPodcastBadgeDuration)
    val detail = listOfNotNull(show, remainingText).joinToString(" · ")
    val shape = RoundedCornerShape(20.dp)
    val interaction = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val playInteraction = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val playLabel = stringResource(R.string.podcasts_resume)
    Column(
        Modifier.padding(start = 24.dp, end = 24.dp, top = 4.dp, bottom = 10.dp)
            .fillMaxWidth()
            .clip(shape)
            .background(coverTones.accentSoft)
            .border(1.dp, coverTones.accent.copy(alpha = .20f), shape)
            .tactilePress(interaction, .98f)
            .clickable(
                interactionSource = interaction,
                indication = ripple(),
                role = androidx.compose.ui.semantics.Role.Button,
                onClick = onOpen
            )
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            PlaybackArtwork(
                track.artwork,
                Modifier.size(56.dp),
                14.dp,
                coverTones,
                track.record.artworkUrl,
                decodePx = 144
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    track.title,
                    color = coverTones.ink,
                    style = MaterialTheme.typography.titleLarge.copy(
                        fontSize = 17.sp,
                        lineHeight = 21.sp,
                        fontWeight = FontWeight.SemiBold
                    ),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (detail.isNotBlank()) {
                    Text(
                        detail,
                        color = coverTones.inkSecondary,
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontSize = 13.sp,
                            fontFeatureSettings = "tnum"
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Box(
                Modifier.size(48.dp)
                    .tactilePress(playInteraction, .92f)
                    .clip(CircleShape)
                    .background(coverTones.accent)
                    .clickable(
                        interactionSource = playInteraction,
                        indication = ripple(),
                        role = androidx.compose.ui.semantics.Role.Button,
                        onClick = onPlay
                    )
                    .semantics { contentDescription = playLabel },
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Default.PlayArrow, null, Modifier.size(24.dp), tint = coverTones.onAccent)
            }
        }
        LinearProgressIndicator(
            progress = { progress.fraction.coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 12.dp)
                .height(3.dp).clip(CircleShape),
            color = coverTones.accent,
            trackColor = coverTones.accent.copy(alpha = .18f)
        )
    }
}

@Composable
private fun PodcastEditorialCard(
    title: String, byline: String?, detail: String?, artwork: ArtKey?, artworkUrl: String?,
    progress: Float?, resultsLead: Boolean, onAction: () -> Unit, onDetails: (() -> Unit)? = null,
    onQueue: (() -> Unit)? = null, durationBadge: String? = null
) {
    val coverTones = tones(Record("podcast-editorial", title, byline.orEmpty(), "Podcast", artwork ?: ArtKey.Focus, artworkUrl), LocalScreenTones.current)
    val accent = coverTones.accent
    val tinted = lerp(Neutral.container, accent, .08f)
    val frame = RoundedCornerShape(24.dp)
    val actionLabel = stringResource(when {
        resultsLead -> R.string.open_collection
        progress != null -> R.string.podcasts_resume
        else -> R.string.play
    })
    val playLabel = if (progress == null && !resultsLead) stringResource(R.string.play_item, title) else actionLabel
    val eyebrow = stringResource(if (progress != null) R.string.podcasts_resume else R.string.podcasts_spotlight_tag).uppercase()
    BoxWithConstraints(
        Modifier.padding(horizontal = 24.dp, vertical = 2.dp).fillMaxWidth().clip(frame)
            .background(Brush.verticalGradient(listOf(coverTones.accentSoft, tinted)))
            .border(1.dp, coverTones.accent.copy(alpha = .20f), frame)
    ) {
        val stack = maxWidth < 260.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
        val art: @Composable (Int) -> Unit = { height ->
            val width = (height * 1.56f).toInt()
            PlaybackArtwork(artwork, Modifier.size(width = width.dp, height = height.dp), 16.dp, coverTones, artworkUrl, decodePx = 288)
        }
        val labels: @Composable (Modifier) -> Unit = { modifier ->
            Column(modifier, verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(title, style = MaterialTheme.typography.titleLarge.copy(
                    fontSize = 18.sp, lineHeight = 22.sp,
                    fontWeight = FontWeight.SemiBold, letterSpacing = (-.25).sp
                ), color = coverTones.ink, maxLines = if (stack) 3 else 2, overflow = TextOverflow.Ellipsis)
                val meta = listOfNotNull(byline, detail).joinToString(" · ")
                if (meta.isNotBlank()) {
                    Text(meta, style = MaterialTheme.typography.bodySmall.copy(
                        fontSize = 13.sp,
                        fontFeatureSettings = "tnum"
                    ), color = coverTones.inkSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    eyebrow,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 11.sp,
                        letterSpacing = 0.8.sp,
                        fontWeight = FontWeight.Bold
                    ),
                    color = coverTones.accentText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).semantics { heading() }
                )
                if (!durationBadge.isNullOrBlank()) {
                    Box(
                        Modifier.clip(CircleShape)
                            .background(Neutral.container.copy(alpha = .82f))
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Text(
                            durationBadge,
                            color = coverTones.accentText,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFeatureSettings = "tnum",
                                fontWeight = FontWeight.SemiBold
                            ),
                            maxLines = 1
                        )
                    }
                }
            }
            if (stack) {
                art(64)
                labels(Modifier.fillMaxWidth())
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    art(72)
                    labels(Modifier.weight(1f))
                }
            }
            if (progress != null) {
                LinearProgressIndicator(
                    progress = { progress.coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().height(3.dp).clip(CircleShape),
                    color = coverTones.accent,
                    trackColor = coverTones.accent.copy(alpha = .18f)
                )
            }
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val stackActions = (onDetails != null || onQueue != null) &&
                    maxWidth < 300.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
                val primary: @Composable (Modifier) -> Unit = { modifier ->
                    FilledTonalButton(
                        onClick = onAction,
                        modifier = modifier.heightIn(min = 48.dp).semantics {
                            if (playLabel != actionLabel) contentDescription = playLabel
                        },
                        shape = CircleShape,
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = coverTones.accent,
                            contentColor = coverTones.onAccent
                        ),
                        contentPadding = PaddingValues(horizontal = 18.dp)
                    ) {
                        if (!resultsLead) {
                            Icon(Icons.Default.PlayArrow, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(5.dp))
                        }
                        Text(actionLabel,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis)
                    }
                }
                val queue: @Composable (Modifier) -> Unit = { modifier ->
                    if (onQueue != null) {
                        FilledTonalButton(
                            onClick = onQueue,
                            modifier = modifier.heightIn(min = 48.dp),
                            shape = CircleShape,
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = Neutral.container.copy(alpha = .86f),
                                contentColor = coverTones.accentText
                            ),
                            contentPadding = PaddingValues(horizontal = 14.dp)
                        ) {
                            Icon(Icons.AutoMirrored.Outlined.QueueMusic, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(5.dp))
                            Text(
                                stringResource(R.string.queue),
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1
                            )
                        }
                    }
                }
                val details: @Composable (Modifier) -> Unit = { modifier ->
                    if (onDetails != null) {
                        TextButton(
                            onClick = onDetails,
                            modifier = modifier.heightIn(min = 48.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
                        ) {
                            Text(
                                stringResource(R.string.podcasts_details),
                                color = coverTones.accentText,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1
                            )
                        }
                    }
                }
                if (stackActions) {
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        primary(Modifier.fillMaxWidth())
                        if (onQueue != null && onDetails != null) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                queue(Modifier.weight(1f))
                                details(Modifier.weight(1f))
                            }
                        } else {
                            details(Modifier.fillMaxWidth())
                            queue(Modifier.fillMaxWidth())
                        }
                    }
                } else {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        primary(Modifier.weight(1f))
                        queue(Modifier)
                        details(Modifier)
                    }
                }
            }
        }
    }
}
