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
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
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
import androidx.compose.ui.text.style.TextOverflow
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
    // Asked of the batch, not of the liked list: unliking the track being downloaded removed it from
    // `ids`, the card concluded nothing was running, and Retomar and Cancelar disappeared while the
    // download was still paused in the manager.
    val batchRunning by model.likesOfflineRunning.collectAsStateWithLifecycle()
    val running = batchRunning || activeFraction != null
    val loadFailed by model.likesLoadFailed.collectAsStateWithLifecycle()
    val retryLabel = stringResource(R.string.retry)
    val allDone = total > 0 && done == total
    // Everything that was missing is here, so the card has nothing left to do: no action, no bar,
    // no count to report. Loading and an empty collection keep the card, because both still have
    // something to explain. Requested by Felipe on the OPPO: with all 1628 downloaded the card
    // still offered a button, and a download control with no download to make is noise.
    val complete = !loading && allDone && !running && !requested
    val waitingForWifi = network != LikesOfflineNetwork.Local
    val pendingWifi = requested && waitingForWifi && !running
    // A request waiting for the liked list to finish loading is as pending as one waiting for Wi-Fi,
    // and it used to be neither: `requested` fed only the Wi-Fi sentence, so on Wi-Fi the button went
    // on looking idle, the tap opened nothing and no Cancelar appeared. The request stands until it
    // is served or cancelled, and the card has to say so.
    val pendingList = requested && !waitingForWifi && !running
    val pending = pendingWifi || pendingList
    val actionLabel = stringResource(R.string.offline_download_all)

    // The honest fraction, without the 3% floor the playlist batch uses to look alive: a bar that
    // starts at 3% before anything was downloaded is telling the person a number that is not true.
    val fraction = if (total > 0) {
        ((done.toFloat() + (activeFraction ?: 0f)) / total.toFloat()).coerceIn(0f, 1f)
    } else 0f

    // A stale failure must not outlive the attempt it belonged to.
    LaunchedEffect(running, requested, network) { if (running || requested) failed = false }

    val secondary = stringResource(
        likesOfflineLineRes(loading, total, pendingWifi, pendingList, failed, allDone),
        done,
        total
    )

    // The list below runs on 8dp between its rows, so the block takes the air of its own weight —
    // 12 above and 16 below. Before this the card sat 8dp from the first track, tighter than two
    // neighbouring tracks: Felipe read the whole block as glued to the collection.
    val outer = Modifier.fillMaxWidth().padding(
        start = SpacingTokens.x20,
        end = SpacingTokens.x20,
        top = SpacingTokens.x12,
        bottom = SpacingTokens.x16
    )

    if (complete) {
        AllLikesDownloadedRow(
            enabled = enabled,
            onCheckedChange = { checked ->
                haptics.performHapticFeedback(HapticFeedbackType.ToggleOn)
                model.setLikesOfflineEnabled(checked)
            },
            modifier = outer
        )
        return
    }

    Column(outer) {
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
                // The title "Curtidas offline" is gone: the screen is already called Músicas
                // curtidas, so it spent the block's most valuable line repeating the header. The
                // state takes its place and says something the header does not.
                Text(
                    secondary,
                    modifier = Modifier
                        .weight(1f)
                        .semantics { liveRegion = LiveRegionMode.Polite },
                    color = Neutral.ink,
                    style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
                    fontWeight = FontWeight.SemiBold
                )
                // The action sits beside the state, not under it: a full-width button made the
                // block shout louder than the collection it belongs to.
                // The action vanishes while the batch runs: the progress row below already says
                // what is happening, and a second control that changes meaning is one too many.
                // A collection whose pages did not all arrive cannot promise a size, but it can still
                // offer the one thing the screen otherwise never offers: asking again.
                if (loading && loadFailed && !running) {
                    Text(
                        retryLabel,
                        modifier = Modifier
                            // A tap target, not a label: 48 dp is the floor everything else here meets.
                            .heightIn(min = SpacingTokens.x48)
                            .clip(CircleShape)
                            .background(Neutral.accentSoft)
                            .clickable(role = Role.Button) { model.ensureLikedSongsComplete() }
                            .padding(horizontal = SpacingTokens.x16, vertical = SpacingTokens.x8)
                            .wrapContentHeight(),
                        color = Neutral.accent,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                if (!loading && total > 0 && !running) {
                    Box(
                        Modifier
                            .size(SpacingTokens.x48)
                            .clip(CircleShape)
                            .background(if (pending) Neutral.ink.copy(alpha = .05f) else Neutral.accentSoft)
                            .then(
                                if (!pending) {
                                    Modifier.clickable(role = Role.Button) {
                                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                        scope.launch {
                                            // Only a refusal is a failure. A list still loading is
                                            // a request that stands, and reporting it as an error
                                            // made the card say "try again" about a batch that was
                                            // going to start on its own.
                                            val start = model.requestLikesOfflineBatch()
                                            failed = start == LikesOfflineStart.IncompleteList &&
                                                !model.likesOfflineRequested.value
                                        }
                                    }
                                } else {
                                    Modifier
                                }
                            )
                            .semantics { contentDescription = actionLabel },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            StrokeIcons.Download,
                            null,
                            Modifier.size(20.dp),
                            tint = if (pending) NeutralMuted else Neutral.accent
                        )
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
                                model.cancelLikesOfflineBatch()
                            },
                            modifier = Modifier.heightIn(min = SpacingTokens.x48)
                        ) {
                            Text(stringResource(R.string.cancel), color = NeutralMuted)
                        }
                    }
                }
            } else if (pending) {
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

/**
 * The block once every liked track is on the device: one line, no card, no action.
 *
 * The card existed to report progress and to start a download. With nothing missing it has neither
 * job, and keeping it meant offering a button that could only ever say "already done". What is left
 * is the one decision that still has a future — whether likes that arrive from now on come down on
 * their own — so the switch stays, with its name beside it, and everything else goes.
 */
@Composable
private fun AllLikesDownloadedRow(
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val label = stringResource(R.string.likes_offline_auto)
    Row(
        modifier
            .heightIn(min = SpacingTokens.x48)
            // The whole line toggles, as in Settings: the label is small enough that making only
            // the switch itself tappable would put the target under a thumb's width.
            .toggleable(value = enabled, role = Role.Switch, onValueChange = onCheckedChange),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x8)
    ) {
        Box(
            Modifier.size(SpacingTokens.x28).clip(CircleShape).background(Neutral.accentSoft),
            contentAlignment = Alignment.Center
        ) {
            Icon(StrokeIcons.Check, null, Modifier.size(SpacingTokens.x16), tint = Neutral.accent)
        }
        Text(
            stringResource(R.string.likes_offline_all_done),
            modifier = Modifier.weight(1f),
            color = Neutral.ink,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            // The switch's own name is the part that must survive a long translation: this line
            // yields first, and the count is in the screen header anyway.
            overflow = TextOverflow.Ellipsis
        )
        Text(
            label,
            color = NeutralMuted,
            style = MaterialTheme.typography.bodySmall,
            maxLines = 1
        )
        Switch(checked = enabled, onCheckedChange = null, colors = settingsSwitchColors())
    }
}

/**
 * The sentence the card shows, as a resource id. Extracted from the composable for the same reason
 * the player's control labels are: so the state that used to go silent can be asserted.
 *
 * The last branch is the fix. The card described only the collection ("1629 faixas · 8,1 GB"), a
 * sentence that reads the same with two tracks missing as with none, so a batch that could not
 * download everything went back to it in silence. Measured on the OPPO (2026-12-25): two liked
 * tracks failed, the batch ended, and the card said exactly what it says when everything worked.
 * Now the count of what is here against what exists is the state, running or not.
 */
internal fun likesOfflineLineRes(
    loading: Boolean,
    total: Int,
    pendingWifi: Boolean,
    pendingList: Boolean,
    failed: Boolean,
    allDone: Boolean
): Int = when {
    loading -> R.string.loading
    total == 0 -> R.string.no_liked_tracks
    // Before the failure: a batch held back by mobile data is waiting, not broken, and "try again"
    // would be advice that cannot work while the connection is what it is.
    pendingWifi -> R.string.likes_offline_waiting_wifi
    // A request waiting for the liked list is also waiting, and it is the state that used to look
    // like nothing had happened at all.
    pendingList -> R.string.likes_offline_waiting_list
    failed -> R.string.ai_error_generic
    allDone -> R.string.offline_all_downloaded
    else -> R.string.likes_offline_progress
}
