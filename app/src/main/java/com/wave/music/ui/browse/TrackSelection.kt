package com.wave.music

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.QueueMusic
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/**
 * Lightweight long-press multi-selection state for track lists.
 * Lives per screen; cleared on back press or after completing a batch action.
 */
@Stable
internal class TrackSelectionState {
    var selectedIds by mutableStateOf<Set<String>>(emptySet())
        private set

    val isActive: Boolean get() = selectedIds.isNotEmpty()
    val count: Int get() = selectedIds.size

    fun isSelected(trackId: String): Boolean = trackId in selectedIds

    fun start(trackId: String) {
        selectedIds = selectedIds + trackId
    }

    fun toggle(trackId: String) {
        selectedIds = if (trackId in selectedIds) selectedIds - trackId else selectedIds + trackId
    }

    fun clear() {
        selectedIds = emptySet()
    }

    fun selectedTracks(pool: List<Track>): List<Track> =
        if (selectedIds.isEmpty()) emptyList()
        else pool.distinctBy(Track::id).filter { it.id in selectedIds }
}

@Composable
internal fun rememberTrackSelectionState(): TrackSelectionState = remember { TrackSelectionState() }

@Composable
internal fun TrackSelectionActionBar(
    state: TrackSelectionState,
    pool: List<Track>,
    model: MusicModel,
    colors: Tones = Neutral,
    modifier: Modifier = Modifier
) {
    val haptics = LocalHapticFeedback.current
    var showPlaylistPicker by remember { mutableStateOf(false) }
    val playlists by model.playlists.collectAsStateWithLifecycle()
    val selectedTracks = remember(state.selectedIds, pool) { state.selectedTracks(pool) }

    AnimatedVisibility(
        visible = state.isActive,
        modifier = modifier,
        enter = slideInVertically { it } + fadeIn(),
        exit = slideOutVertically { it } + fadeOut()
    ) {
        val barShape = RoundedCornerShape(24.dp)
        Column(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 10.dp)
                .clip(barShape)
                .background(colors.container)
                .border(1.dp, colors.accent.copy(alpha = .28f), barShape)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                IconButton(
                    onClick = state::clear,
                    modifier = Modifier.size(36.dp).clip(CircleShape)
                ) {
                    Icon(Icons.Default.Close, stringResource(R.string.selection_clear), tint = colors.ink)
                }
                Text(
                    stringResource(R.string.selection_count, state.count),
                    color = colors.ink,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                SelectionActionPill(
                    icon = Icons.AutoMirrored.Filled.PlaylistPlay,
                    label = stringResource(R.string.selection_play_next),
                    colors = colors
                ) {
                    haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                    val targetIdx = model.playback.value.index + 1
                    selectedTracks.asReversed().forEach { track ->
                        model.enqueue(track)
                        val lastIdx = model.playback.value.queue.lastIndex
                        if (lastIdx > targetIdx) model.move(lastIdx, targetIdx)
                    }
                    state.clear()
                }
                SelectionActionPill(
                    icon = Icons.Default.QueueMusic,
                    label = stringResource(R.string.selection_add_queue),
                    colors = colors
                ) {
                    haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                    selectedTracks.forEach { model.enqueue(it) }
                    state.clear()
                }
                if (playlists.isNotEmpty()) {
                    SelectionActionPill(
                        icon = Icons.AutoMirrored.Filled.PlaylistAdd,
                        label = stringResource(R.string.selection_add_playlist),
                        colors = colors
                    ) {
                        showPlaylistPicker = true
                    }
                }
                SelectionActionPill(
                    icon = Icons.Default.Favorite,
                    label = stringResource(R.string.selection_favorite),
                    colors = colors
                ) {
                    haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                    selectedTracks.forEach { track ->
                        val key = libraryKey(LibraryKind.Track, track.id)
                        if (key !in model.saved.value) model.save(key, track)
                    }
                    state.clear()
                }
                if (model.realPlayback) {
                    SelectionActionPill(
                        icon = StrokeIcons.Download,
                        label = stringResource(R.string.selection_download),
                        colors = colors
                    ) {
                        haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                        model.downloadTracks(selectedTracks)
                        state.clear()
                    }
                }
            }
        }
    }

    if (showPlaylistPicker) {
        AlertDialog(
            onDismissRequest = { showPlaylistPicker = false },
            containerColor = colors.container,
            titleContentColor = colors.ink,
            textContentColor = colors.ink,
            title = { Text(stringResource(R.string.selection_add_playlist)) },
            text = {
                Column(Modifier.fillMaxWidth()) {
                    playlists.forEachIndexed { idx, playlist ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .clickable {
                                    selectedTracks.forEach { model.addToPlaylist(playlist.id, it) }
                                    showPlaylistPicker = false
                                    state.clear()
                                }
                                .padding(horizontal = 8.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                playlist.name,
                                color = colors.ink,
                                style = MaterialTheme.typography.bodyLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (idx < playlists.lastIndex) HorizontalDivider(color = colors.ink.copy(alpha = .08f))
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showPlaylistPicker = false }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }
}

@Composable
private fun SelectionActionPill(
    icon: ImageVector,
    label: String,
    colors: Tones,
    onClick: () -> Unit
) {
    Row(
        Modifier
            .heightIn(min = 40.dp)
            .clip(CircleShape)
            .background(colors.accent.copy(alpha = .14f))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Icon(icon, null, Modifier.size(18.dp), tint = colors.accent)
        Text(
            label,
            color = colors.ink,
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1
        )
        Spacer(Modifier.width(1.dp))
    }
}
