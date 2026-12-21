package com.wave.music

import android.text.format.DateUtils
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.automirrored.outlined.QueueMusic
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.Stroke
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

@Composable
internal fun PodcastEditorialHeading(
    title: String,
    top: Int = 20,
    trailing: String? = null
) {
    Row(
        Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = top.dp, bottom = 6.dp),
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
    val duration = track.durationLabel.takeIf { track.seconds > 0 }
    val detail = when {
        remaining != null -> stringResource(R.string.time_remaining, DateUtils.formatElapsedTime(remaining))
        resume != null -> null
        else -> duration
    }
    val show = track.record.name.takeIf { it.isNotBlank() && it != track.title }
        ?: track.artistLabel.takeIf(String::isNotBlank)
    PodcastEditorialCard(
        title = track.title, byline = show, detail = detail,
        artwork = track.artwork, artworkUrl = track.record.artworkUrl,
        progress = resume?.fraction, resultsLead = false, onAction = onPlay, onDetails = onDetails,
        onQueue = onQueue, durationBadge = track.durationLabel.takeIf { track.seconds > 0 }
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
private fun PodcastEditorialCard(
    title: String, byline: String?, detail: String?, artwork: ArtKey?, artworkUrl: String?,
    progress: Float?, resultsLead: Boolean, onAction: () -> Unit, onDetails: (() -> Unit)? = null,
    onQueue: (() -> Unit)? = null, durationBadge: String? = null
) {
    val coverTones = tones(Record("podcast-editorial", title, byline.orEmpty(), "Podcast", artwork ?: ArtKey.Focus, artworkUrl), Neutral)
    val accent = coverTones.accent
    val tinted = lerp(Neutral.container, accent, .08f)
    val cardStart = lerp(tinted, accent, .16f)
    val frame = RoundedCornerShape(24.dp)
    val actionLabel = stringResource(when {
        resultsLead -> R.string.open_collection
        progress != null -> R.string.podcasts_resume
        else -> R.string.play
    })
    val playLabel = if (progress == null && !resultsLead) stringResource(R.string.play_item, title) else actionLabel
    BoxWithConstraints(
        Modifier.padding(horizontal = 24.dp, vertical = 7.dp).fillMaxWidth().clip(frame)
            .background(Brush.linearGradient(listOf(cardStart, Neutral.container)))
    ) {
        // Cover-tinted editorial treatment; no animated layers or new artwork requests.
        Canvas(Modifier.matchParentSize()) {
            val origin = Offset(size.width * .94f, size.height * .08f)
            repeat(4) { ring ->
                drawCircle(accent.copy(alpha = .12f), size.width * (.21f + ring * .1f),
                    origin, style = Stroke(width = 1.dp.toPx()))
            }
        }
        if (!durationBadge.isNullOrBlank()) {
            Box(
                Modifier.align(Alignment.TopEnd).padding(14.dp)
                    .clip(CircleShape).background(coverTones.accentSoft)
                    .border(1.dp, coverTones.accent.copy(alpha = .24f), CircleShape)
                    .padding(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Text(
                    durationBadge,
                    color = coverTones.accentText,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFeatureSettings = "tnum",
                        fontWeight = FontWeight.Bold
                    ),
                    maxLines = 1
                )
            }
        }
        val stack = maxWidth < 260.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
        val art: @Composable (Int) -> Unit = { size ->
            PlaybackArtwork(artwork, Modifier.size(size.dp), 16.dp, FloatingTokens.missingArtwork, artworkUrl)
        }
        val labels: @Composable (Modifier) -> Unit = { modifier ->
            Column(modifier, verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(title, style = MaterialTheme.typography.titleLarge.copy(
                    fontWeight = FontWeight.SemiBold, letterSpacing = (-.4).sp
                ), color = Neutral.ink, maxLines = if (stack) 4 else 3, overflow = TextOverflow.Ellipsis)
                if (byline != null) {
                    Text(byline, style = MaterialTheme.typography.bodySmall,
                        color = NeutralMuted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                if (!detail.isNullOrBlank()) Text(detail,
                    color = NeutralMuted, style = MaterialTheme.typography.bodySmall)
            }
        }
        Column(Modifier.fillMaxWidth().padding(15.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(if (progress != null) R.string.podcasts_continue else R.string.podcasts_spotlight_tag),
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                color = accentText(accent, tinted, Neutral.ink), modifier = Modifier.semantics { heading() })
            if (stack) {
                art(56)
                labels(Modifier.fillMaxWidth())
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    art(76)
                    labels(Modifier.weight(1f))
                }
            }
            if (progress != null) {
                LinearProgressIndicator(
                    progress = { progress.coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().height(4.dp),
                    color = accentText(accent, tinted, Neutral.ink),
                    trackColor = Neutral.ink.copy(alpha = .16f)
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
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = coverTones.accent,
                            contentColor = coverTones.onAccent
                        )
                    ) {
                        if (!resultsLead) {
                            Icon(Icons.Default.PlayArrow, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(5.dp))
                        }
                        // The long item title is already displayed above; keep the actual action concise.
                        Text(actionLabel,
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis)
                    }
                }
                val queue: @Composable (Modifier) -> Unit = { modifier ->
                    if (onQueue != null) {
                        FilledTonalButton(
                            onClick = onQueue,
                            modifier = modifier.heightIn(min = 48.dp),
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = coverTones.accentSoft,
                                contentColor = coverTones.accentText
                            ),
                            contentPadding = PaddingValues(horizontal = 12.dp)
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
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                        ) {
                            Text(
                                stringResource(R.string.podcasts_details),
                                color = accentText(accent, cardStart, Neutral.ink),
                                style = MaterialTheme.typography.labelLarge,
                                maxLines = 1
                            )
                            Spacer(Modifier.width(2.dp))
                            Icon(
                                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                null,
                                Modifier.size(18.dp),
                                accentText(accent, cardStart, Neutral.ink)
                            )
                        }
                    }
                }
                if (stackActions) {
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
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
