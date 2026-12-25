package com.wave.music

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch

/**
 * "Curtidas offline" in the liked drill-in: two separate things that used to be one dialog.
 *
 * The button downloads the collection that exists now, and the switch arms automatic downloads for
 * likes that arrive later. Coupling them made the collection an implicit consequence of a switch —
 * turning on "download new likes" should never be the only way to download the ones already there.
 *
 * Every state the block can be in has text; none of them is a blank space or a silent tap.
 */
@Composable
internal fun LikesOfflineBlock(
    model: MusicModel,
    likedTracks: List<Track>,
    loading: Boolean
) {
    val enabled by model.likesOfflineEnabled.collectAsStateWithLifecycle()
    val downloaded by model.downloaded.collectAsStateWithLifecycle()
    val downloading by model.downloadingProgress.collectAsStateWithLifecycle()
    val paused by model.downloadsPaused.collectAsStateWithLifecycle()
    val requested by model.likesOfflineRequested.collectAsStateWithLifecycle()
    val network by model.likesOfflineNetwork.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val locale = LocalConfiguration.current.locales[0]
    var failed by remember { mutableStateOf(false) }

    val ids = remember(likedTracks) { likedTracks.map(Track::id) }
    val total = likedTracks.size
    val done = remember(ids, downloaded) { ids.count { it in downloaded } }
    // The manager publishes the per-track fraction, not the raw bytes: the block only needs the ring.
    val activeFraction = remember(ids, downloading) { ids.firstNotNullOfOrNull { downloading[it] } }
    val running = activeFraction != null
    val allDone = total > 0 && done == total
    val waitingForWifi = network != LikesOfflineNetwork.Local
    val pendingWifi = requested && waitingForWifi && !running
    val actionLabel = stringResource(R.string.offline_download_all)

    // The honest fraction, without the 3% floor the playlist batch uses to look alive: a bar that
    // starts at 3% before anything was downloaded is telling the person a number that is not true.
    val fraction = if (total > 0) {
        ((done.toFloat() + (activeFraction ?: 0f)) / total.toFloat()).coerceIn(0f, 1f)
    } else 0f

    // A stale failure must not outlive the attempt it belonged to.
    LaunchedEffect(running, requested, network) { if (running || requested) failed = false }

    val secondary = when {
        loading -> stringResource(R.string.loading)
        total == 0 -> stringResource(R.string.no_liked_tracks)
        // Before the failure: a batch held back by mobile data is waiting, not broken, and "try
        // again" would be advice that cannot work while the connection is what it is.
        pendingWifi -> stringResource(R.string.likes_offline_waiting_wifi)
        failed -> stringResource(R.string.ai_error_generic)
        running -> stringResource(R.string.likes_offline_progress, done, total)
        allDone -> stringResource(R.string.offline_all_downloaded)
        else -> stringResource(
            R.string.likes_offline_summary,
            total,
            LikesOfflinePolicy.sizeLabel(total, locale)
        )
    }

    Column(Modifier.fillMaxWidth().padding(horizontal = SpacingTokens.x20, vertical = SpacingTokens.x4)) {
        Column(
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(RadiusTokens.compactCard))
                .background(Neutral.container)
                .padding(vertical = SpacingTokens.x8)
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(start = SpacingTokens.x16, end = SpacingTokens.x8, top = SpacingTokens.x4),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(
                    Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(SpacingTokens.x2)
                ) {
                    Text(
                        stringResource(R.string.likes_offline_title),
                        color = Neutral.ink,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        secondary,
                        color = NeutralMuted,
                        style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                    )
                }
                // The action sits beside the title, not under it: a full-width button made the
                // block shout louder than the collection it belongs to.
                // The action vanishes while the batch runs: the progress row below already says
                // what is happening, and a second control that changes meaning is one too many.
                if (!loading && total > 0 && !running) {
                    Box(
                        Modifier
                            .size(SpacingTokens.x48)
                            .clip(CircleShape)
                            .background(if (pendingWifi) Neutral.ink.copy(alpha = .05f) else Neutral.accentSoft)
                            .then(
                                if (!running && !allDone && !pendingWifi) {
                                    Modifier.clickable(role = Role.Button) {
                                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                        scope.launch {
                                            failed = model.requestLikesOfflineBatch() == LikesOfflineStart.IncompleteList
                                        }
                                    }
                                } else {
                                    Modifier
                                }
                            )
                            .semantics { contentDescription = actionLabel },
                        contentAlignment = Alignment.Center
                    ) {
                        when {
                            allDone -> Icon(
                                StrokeIcons.DownloadDone,
                                null,
                                Modifier.size(20.dp),
                                tint = Neutral.accent
                            )
                            else -> Icon(
                                StrokeIcons.Download,
                                null,
                                Modifier.size(20.dp),
                                tint = if (pendingWifi) NeutralMuted else Neutral.accent
                            )
                        }
                    }
                }
            }
            if (running) {
                LinearProgressIndicator(
                    { fraction },
                    Modifier.fillMaxWidth()
                        .padding(horizontal = SpacingTokens.x16, vertical = SpacingTokens.x6)
                        .height(4.dp)
                        .clip(CircleShape),
                    color = Neutral.accent,
                    trackColor = Neutral.ink.copy(alpha = .12f),
                    // Material3 Expressive draws a dot at the end of the track. Read against a
                    // dark card it looks like the bar finished, which it has not — Felipe saw
                    // "complete" in a batch at 4%. The bar alone tells the truth.
                    drawStopIndicator = {}
                )
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = SpacingTokens.x8),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        percentLabel(fraction, locale),
                        color = NeutralMuted,
                        style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                        modifier = Modifier.weight(1f).padding(start = SpacingTokens.x8)
                    )
                    TextButton(
                        onClick = { model.setDownloadsPaused(!paused) },
                        modifier = Modifier.heightIn(min = SpacingTokens.x48)
                    ) {
                        Text(
                            stringResource(
                                if (paused) R.string.offline_resume_downloads else R.string.offline_pause_downloads
                            ),
                            color = Neutral.ink
                        )
                    }
                    // Cancel only shows once the batch is paused. Running, "pause" is the only
                    // decision worth making, and two buttons that look like they do the same thing
                    // is how the pair read to Felipe: cancelling keeps every finished file anyway.
                    if (paused) {
                        TextButton(
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                model.cancelDownloads(ids)
                            },
                            modifier = Modifier.heightIn(min = SpacingTokens.x48)
                        ) {
                            Text(stringResource(R.string.cancel), color = NeutralMuted)
                        }
                    }
                }
            } else if (pendingWifi) {
                // Waiting is not a dead end: the request starts on its own when Wi-Fi arrives, and
                // this is how it is undone before that.
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = SpacingTokens.x8),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            model.cancelLikesOfflineRequest()
                        },
                        modifier = Modifier.heightIn(min = SpacingTokens.x48)
                    ) {
                        Text(stringResource(R.string.cancel), color = NeutralMuted)
                    }
                }
            }
            SettingsToggleRow(
                title = stringResource(R.string.likes_offline_auto),
                subtitle = stringResource(R.string.likes_offline_auto_hint),
                checked = enabled,
                // The automatic mode only needs a list to arm against; it never blocks the button
                // above, which is the only thing that may touch the collection.
                enabled = enabled || (!loading && total > 0),
                onCheckedChange = { checked ->
                    haptics.performHapticFeedback(HapticFeedbackType.ToggleOn)
                    model.setLikesOfflineEnabled(checked)
                }
            )
        }
    }
}
