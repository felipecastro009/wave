package com.wave.music

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch

/**
 * "Curtidas offline" under the liked-songs header: the switch that keeps the collection downloaded,
 * the count and the expected size, and — while the batch runs — the progress with pause and cancel.
 *
 * The switch stays visible during a download instead of being replaced by the panel: turning the
 * mode off inside the panel would leave the switch with no way to cancel, and cancelling alone would
 * leave the mode on for the next like to start the batch again.
 *
 * [loading] is the account's liked pages still being read. The batch is never offered from an
 * incomplete list, because the size promised here would be wrong and the download would miss likes.
 */
@OptIn(ExperimentalMaterial3Api::class)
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
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val locale = LocalConfiguration.current.locales[0]
    var sheetOpen by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }

    val ids = remember(likedTracks) { likedTracks.map(Track::id) }
    val total = likedTracks.size
    val done = remember(ids, downloaded) { ids.count { it in downloaded } }
    // The manager publishes the per-track fraction, not the raw bytes: the block only needs the ring.
    val activeFraction = remember(ids, downloading) { ids.firstNotNullOfOrNull { downloading[it] } }
    val running = activeFraction != null
    val allDone = total > 0 && done == total
    val network = model.currentLikesOfflineNetwork()
    val waitingForWifi = enabled && !allDone && network != LikesOfflineNetwork.Local
    val fraction = if (total > 0) {
        ((done.toFloat() + (activeFraction ?: 0f)) / total.toFloat()).coerceIn(0.03f, 0.99f)
    } else 0f

    // A stale failure must not outlive the download it failed to start.
    LaunchedEffect(running, enabled) { if (running || !enabled) failed = false }

    val secondary = when {
        loading -> stringResource(R.string.loading)
        total == 0 -> stringResource(R.string.no_liked_tracks)
        // Before the failure: a batch held back by mobile data is waiting, not broken, and "try
        // again" would be advice that cannot work while the connection is what it is.
        waitingForWifi -> stringResource(R.string.likes_offline_waiting_wifi)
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
                .padding(vertical = SpacingTokens.x6)
        ) {
            Column(
                Modifier.padding(horizontal = SpacingTokens.x16, vertical = SpacingTokens.x6),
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
            if (running) {
                LinearProgressIndicator(
                    { fraction },
                    Modifier.fillMaxWidth()
                        .padding(horizontal = SpacingTokens.x16, vertical = SpacingTokens.x6)
                        .height(4.dp)
                        .clip(CircleShape),
                    color = Neutral.accent,
                    trackColor = Neutral.ink.copy(alpha = .12f)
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
                    TextButton(
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            model.cancelDownloads(ids)
                        },
                        modifier = Modifier.heightIn(min = SpacingTokens.x48)
                    ) {
                        Text(stringResource(R.string.offline_cancel_downloads), color = NeutralMuted)
                    }
                }
            }
            SettingsToggleRow(
                title = stringResource(R.string.likes_offline_auto),
                subtitle = stringResource(R.string.likes_offline_auto_hint),
                checked = enabled,
                // An empty or still-loading collection cannot be opted into, but a mode already on
                // must always be possible to turn off — otherwise the switch traps the person in it.
                enabled = enabled || (!loading && total > 0),
                onCheckedChange = { checked ->
                    haptics.performHapticFeedback(HapticFeedbackType.ToggleOn)
                    if (checked) {
                        sheetOpen = true
                    } else {
                        model.setLikesOfflineEnabled(false)
                    }
                }
            )
        }
    }

    if (sheetOpen) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { sheetOpen = false },
            sheetState = sheetState,
            shape = RoundedCornerShape(topStart = RadiusTokens.sheet, topEnd = RadiusTokens.sheet),
            containerColor = Neutral.container,
            contentColor = Neutral.ink
        ) {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = SpacingTokens.x20)
                    .padding(bottom = SpacingTokens.x24),
                verticalArrangement = Arrangement.spacedBy(SpacingTokens.x14)
            ) {
                Text(
                    stringResource(R.string.likes_offline_sheet_title),
                    color = Neutral.ink,
                    style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.SemiBold)
                )
                Text(
                    stringResource(R.string.likes_offline_sheet_body, total),
                    color = Neutral.ink,
                    style = MaterialTheme.typography.bodyMedium
                )
                Text(
                    stringResource(R.string.likes_offline_sheet_size, LikesOfflinePolicy.sizeLabel(total, locale)),
                    color = NeutralMuted,
                    style = MaterialTheme.typography.bodySmall
                )
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(
                        onClick = { sheetOpen = false },
                        modifier = Modifier.heightIn(min = SpacingTokens.x48)
                    ) {
                        Text(stringResource(R.string.likes_offline_dismiss), color = NeutralMuted)
                    }
                    TextButton(
                        onClick = {
                            sheetOpen = false
                            model.setLikesOfflineEnabled(true)
                            scope.launch {
                                failed = when (model.startLikesOfflineBatch()) {
                                    LikesOfflineStart.IncompleteList, LikesOfflineStart.NotOnWifi -> true
                                    else -> false
                                }
                            }
                        },
                        modifier = Modifier.heightIn(min = SpacingTokens.x48)
                    ) {
                        Text(stringResource(R.string.likes_offline_confirm), color = Neutral.accent)
                    }
                }
            }
        }
    }
}
