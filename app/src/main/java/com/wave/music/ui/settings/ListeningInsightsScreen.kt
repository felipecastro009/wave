package com.wave.music

import android.content.Intent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/**
 * Whether the selected period has any listening at all. It is the play count that decides, not the
 * rounded listening time: a single short track is history, and hiding the whole summary behind a
 * "no history" card while one artist is listed underneath was wrong.
 */
internal fun ListeningInsightsSnapshot.hasListeningHistory(): Boolean = totalPlays > 0

/** "45m", "2h 5m", and "<1m" for a listen that happened but did not reach a full minute. */
internal fun insightTimeLabel(totalListeningMs: Long): String {
    val minutes = (totalListeningMs / 60_000L).toInt()
    if (minutes == 0 && totalListeningMs > 0L) return "<1m"
    val hours = minutes / 60
    return if (hours > 0) "${hours}h ${minutes % 60}m" else "${minutes}m"
}

internal fun ListeningInsightsSnapshot.peakHourDisplayRange(): String? {
    if (playsByHourBucket.getOrElse(peakHourBucket) { 0 } <= 0) return null
    fun hour(offset: Int) = ((peakHourBucket * 3 + offset) % 24).toString().padStart(2, '0') + "h"
    return "${hour(0)}–${hour(3)}"
}

internal fun insightBucketBarRatio(count: Int, maxCount: Int): Float =
    if (count <= 0) 0f else (count.toFloat() / maxCount.coerceAtLeast(1)).coerceIn(0.08f, 1f)

/**
 * Editorial Listening Insights screen powered strictly by local Room `play_events` telemetry.
 * Styled natively in Wave's Warm Obsidian / Mistura palette with tabular numerals (`tnum`).
 */
@Composable
internal fun ListeningInsightsScreen(
    model: MusicModel,
    openExplore: () -> Unit = {},
    back: () -> Unit
) {
    // The engine profile is period-independent; this screen shows the period the user picked.
    val insights by model.displayInsights.collectAsStateWithLifecycle(UserTasteProfile.compute(emptyList()))
    val period by model.insightPeriod.collectAsStateWithLifecycle()
    val history by model.listeningHistory.collectAsStateWithLifecycle()
    val savedTracks by model.savedTracks.collectAsStateWithLifecycle()
    val remoteLiked by model.accountLikedSongs.collectAsStateWithLifecycle()
    val trackLookup = remember(history, savedTracks, remoteLiked) {
        (history + savedTracks + remoteLiked).associateBy { it.id }
    }
    val topAlbums = remember(insights.topTracks, trackLookup) {
        val totals = HashMap<String, Pair<Record, Int>>()
        insights.topTracks.forEach { affinity ->
            val track = trackLookup[affinity.trackId] ?: return@forEach
            val current = totals[track.record.id]
            totals[track.record.id] = track.record to ((current?.second ?: 0) + affinity.playCount)
        }
        totals.values.sortedByDescending { it.second }.take(10)
    }
    val context = LocalContext.current
    val surface = Neutral.surface
    val cardBg = Neutral.container
    val ink = Neutral.ink
    val muted = Neutral.ink.copy(alpha = 0.62f)
    val accent = Neutral.accent
    val exportSubject = stringResource(R.string.insights_export_subject)
    var confirmClear by remember { mutableStateOf(false) }
    var exporting by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    val totalFormatted = insightTimeLabel(insights.totalListeningMs)
    val peakHourLabel = insights.peakHourDisplayRange()
    val bucketLabels = listOf("00h", "03h", "06h", "09h", "12h", "15h", "18h", "21h")
    val maxBucket = insights.playsByHourBucket.maxOrNull()?.coerceAtLeast(1) ?: 1

    Column(
        Modifier.fillMaxSize()
            .background(surface)
            .statusBarsPadding()
    ) {
        ContentTopBar(stringResource(R.string.listening_insights_title), Neutral, back)
        LazyColumn(
            modifier = Modifier.fillMaxSize().weight(1f),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 120.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
        item {
            val periods = listOf(
                InsightPeriod.Week to R.string.insights_period_week,
                InsightPeriod.Month to R.string.insights_period_month,
                InsightPeriod.HalfYear to R.string.insights_period_half_year,
                InsightPeriod.Year to R.string.insights_period_year,
                InsightPeriod.All to R.string.insights_period_all
            )
            LazyRow(
                Modifier.fillMaxWidth().horizontalEdgeFade(),
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(periods, key = { it.first.name }) { (candidate, label) ->
                    FilterChip(
                        selected = period == candidate,
                        onClick = { model.setInsightPeriod(candidate) },
                        label = { Text(stringResource(label), maxLines = 1) },
                        colors = FilterChipDefaults.filterChipColors(
                            containerColor = Neutral.container,
                            labelColor = Neutral.ink,
                            selectedContainerColor = Neutral.accentSoft,
                            selectedLabelColor = Neutral.accentText
                        )
                    )
                }
            }
        }

        if (!insights.hasListeningHistory()) {
            item("insights-empty") {
                val cardShape = RoundedCornerShape(22.dp)
                Column(
                    Modifier.fillMaxWidth().clip(cardShape).background(cardBg)
                        .border(1.dp, Neutral.borderSubtle, cardShape)
                        .padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Canvas(
                        Modifier.fillMaxWidth().height(96.dp).clip(RoundedCornerShape(16.dp))
                            .background(Neutral.surfaceLow).padding(16.dp)
                    ) {
                        val bars = listOf(.22f, .42f, .34f, .66f, .48f, .84f, .58f, .38f)
                        val gap = size.width * .035f
                        val barWidth = (size.width - gap * (bars.size - 1)) / bars.size
                        bars.forEachIndexed { i, ratio ->
                            val h = size.height * ratio
                            drawRoundRect(
                                color = if (i == 5) accent.copy(alpha = .55f) else ink.copy(alpha = .16f),
                                topLeft = Offset(i * (barWidth + gap), size.height - h),
                                size = Size(barWidth, h),
                                cornerRadius = CornerRadius(barWidth * .30f, barWidth * .30f)
                            )
                        }
                    }
                    Text(
                        stringResource(R.string.insights_no_history_in_period),
                        color = ink,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center
                    )
                    Button(
                        onClick = openExplore,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        shape = RoundedCornerShape(999.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Neutral.accent, contentColor = Neutral.onAccent)
                    ) { Text(stringResource(R.string.insights_explore_music), fontWeight = FontWeight.SemiBold) }
                }
            }
        } else {
        // Summary metrics grid
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                InsightMetricCard(
                    label = stringResource(R.string.insights_total_time),
                    value = totalFormatted,
                    cardBg = cardBg,
                    ink = ink,
                    muted = muted,
                    modifier = Modifier.weight(1f)
                )
                InsightMetricCard(
                    label = stringResource(R.string.insights_tracks_played),
                    value = insights.totalPlays.toString(),
                    cardBg = cardBg,
                    ink = ink,
                    muted = muted,
                    modifier = Modifier.weight(1f)
                )
            }
        }

        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                InsightMetricCard(
                    label = stringResource(R.string.insights_unique_artists),
                    value = insights.uniqueArtists.toString(),
                    cardBg = cardBg,
                    ink = ink,
                    muted = muted,
                    modifier = Modifier.weight(1f)
                )
                InsightMetricCard(
                    label = stringResource(R.string.insights_peak_hour),
                    value = peakHourLabel ?: "—",
                    cardBg = cardBg,
                    ink = ink,
                    muted = muted,
                    modifier = Modifier.weight(1f)
                )
            }
        }

        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                InsightMetricCard(
                    label = stringResource(R.string.insights_discovered_artists),
                    value = insights.discoveredArtists.toString(),
                    cardBg = cardBg,
                    ink = ink,
                    muted = muted,
                    modifier = Modifier.weight(1f)
                )
                InsightMetricCard(
                    label = stringResource(R.string.insights_streak_days),
                    value = insights.listeningStreakDays.toString(),
                    cardBg = cardBg,
                    ink = ink,
                    muted = muted,
                    modifier = Modifier.weight(1f)
                )
            }
        }

        // 24h activity bar chart (8 buckets of 3h)
        item {
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(20.dp))
                    .background(cardBg)
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text(
                    stringResource(R.string.insights_activity_by_hour),
                    color = ink,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold)
                )
                if (peakHourLabel == null) {
                    Text(stringResource(R.string.insights_no_history_in_period), color = muted,
                        style = MaterialTheme.typography.bodyMedium)
                } else Row(
                    Modifier
                        .fillMaxWidth()
                        .height(108.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.Bottom
                ) {
                    for (i in 0 until 8) {
                        val count = insights.playsByHourBucket.getOrElse(i) { 0 }
                        val ratio = insightBucketBarRatio(count, maxBucket)
                        val isPeak = i == insights.peakHourBucket && count > 0
                        Column(
                            Modifier.weight(1f),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Bottom
                        ) {
                            if (ratio > 0f) Box(
                                Modifier
                                    .fillMaxWidth(0.72f)
                                    .height((78f * ratio).dp)
                                    .clip(RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp))
                                    .background(if (isPeak) accent else ink.copy(alpha = 0.22f))
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                bucketLabels[i],
                                color = if (isPeak) accent else muted,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFeatureSettings = "tnum"
                                )
                            )
                        }
                    }
                }
            }
        }

        }
        if (insights.topArtists.isNotEmpty()) {
            item {
                Text(
                    stringResource(R.string.insights_top_artists),
                    color = ink,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
            itemsIndexed(insights.topArtists.take(10), key = { _, a -> a.artistKey }) { idx, artist ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(cardBg)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Text(
                        (idx + 1).toString().padStart(2, '0'),
                        color = accent,
                        style = MaterialTheme.typography.labelLarge.copy(
                            fontFeatureSettings = "tnum",
                            fontWeight = FontWeight.Bold
                        )
                    )
                    Text(
                        artist.displayLabel.replaceFirstChar { it.uppercase() },
                        color = ink,
                        style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        "${artist.playCount}×",
                        color = muted,
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontFeatureSettings = "tnum"
                        )
                    )
                }
            }
        }

        if (insights.topTracks.isNotEmpty()) {
            item {
                Text(
                    stringResource(R.string.insights_top_tracks),
                    color = ink,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
            itemsIndexed(insights.topTracks.take(10), key = { _, t -> t.trackId }) { idx, affinity ->
                val track = trackLookup[affinity.trackId]
                InsightRankedRow(
                    rank = idx + 1,
                    title = track?.title ?: affinity.trackId.removePrefix("ytm:"),
                    subtitle = track?.artistLabel ?: affinity.artistLabel,
                    count = affinity.playCount,
                    cardBg = cardBg,
                    ink = ink,
                    muted = muted,
                    accent = accent
                )
            }
        }

        if (topAlbums.isNotEmpty()) {
            item {
                Text(
                    stringResource(R.string.insights_top_albums),
                    color = ink,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
            itemsIndexed(topAlbums, key = { _, item -> item.first.id }) { idx, (record, count) ->
                InsightRankedRow(
                    rank = idx + 1,
                    title = record.name,
                    subtitle = record.artist,
                    count = count,
                    cardBg = cardBg,
                    ink = ink,
                    muted = muted,
                    accent = accent
                )
            }
        }

        // LGPD Export & Wipe controls
        item {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                FilledTonalButton(
                    onClick = {
                        // The export reads the database instead of the screen's snapshot, so it is
                        // a suspend call and the button reports that it is working.
                        exporting = true
                        scope.launch {
                            val json = model.exportProfileJson()
                            exporting = false
                            val intent = Intent(Intent.ACTION_SEND).apply {
                                type = "application/json"
                                putExtra(Intent.EXTRA_SUBJECT, exportSubject)
                                putExtra(Intent.EXTRA_TEXT, json)
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                            runCatching { context.startActivity(Intent.createChooser(intent, null)) }
                        }
                    },
                    enabled = !exporting,
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Default.Share, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.insights_export_json))
                }
                OutlinedButton(
                    onClick = { confirmClear = true },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Default.DeleteOutline, null, Modifier.size(18.dp))
                }
            }
        }
    }
    }
    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            containerColor = Neutral.container,
            titleContentColor = Neutral.ink,
            textContentColor = Neutral.ink,
            icon = { Icon(Icons.Default.DeleteOutline, null, tint = stateError) },
            title = { Text(stringResource(R.string.insights_clear_history_title), fontWeight = FontWeight.SemiBold) },
            text = { Text(stringResource(R.string.insights_clear_history_message)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmClear = false
                        model.clearTasteProfile()
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) { Text(stringResource(R.string.insights_clear_history_confirm), color = stateError) }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.cancel), color = NeutralMuted)
                }
            }
        )
    }
}

@Composable
private fun InsightMetricCard(
    label: String,
    value: String,
    cardBg: androidx.compose.ui.graphics.Color,
    ink: androidx.compose.ui.graphics.Color,
    muted: androidx.compose.ui.graphics.Color,
    modifier: Modifier = Modifier
) {
    Column(
        modifier
            .clip(RoundedCornerShape(18.dp))
            .background(cardBg)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(
            value,
            color = ink,
            style = MaterialTheme.typography.headlineSmall.copy(
                fontWeight = FontWeight.ExtraBold,
                fontSize = 24.sp,
                fontFeatureSettings = "tnum"
            )
        )
        Text(label, color = muted, style = MaterialTheme.typography.labelMedium)
    }
}


@Composable
private fun InsightRankedRow(
    rank: Int,
    title: String,
    subtitle: String,
    count: Int,
    cardBg: androidx.compose.ui.graphics.Color,
    ink: androidx.compose.ui.graphics.Color,
    muted: androidx.compose.ui.graphics.Color,
    accent: androidx.compose.ui.graphics.Color
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(cardBg)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text(
            rank.toString().padStart(2, '0'),
            color = accent,
            style = MaterialTheme.typography.labelLarge.copy(
                fontFeatureSettings = "tnum",
                fontWeight = FontWeight.Bold
            )
        )
        Column(Modifier.weight(1f)) {
            Text(
                title,
                color = ink,
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (subtitle.isNotBlank()) {
                Text(
                    subtitle,
                    color = muted,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        Text(
            "${count}×",
            color = muted,
            style = MaterialTheme.typography.labelMedium.copy(
                fontFeatureSettings = "tnum"
            )
        )
    }
}
