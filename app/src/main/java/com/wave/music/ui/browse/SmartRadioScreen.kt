package com.wave.music

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

private data class RadioModeOption(
    val mode: RadioGenerator.RadioMode,
    val titleRes: Int,
    val descRes: Int,
    val sourceRes: Int,
    val icon: ImageVector
)

private const val MAX_RADIO_SEEDS = 5

@Composable
internal fun SmartRadioScreen(
    model: MusicModel,
    playback: Playback,
    back: () -> Unit,
    onStarted: () -> Unit = back
) {
    val savedTracks by model.savedTracks.collectAsStateWithLifecycle(emptyList())
    val recentTracks by model.listeningHistory.collectAsStateWithLifecycle(emptyList())
    val offlineOnly by model.offlineOnlyMode.collectAsStateWithLifecycle()

    val candidateSeeds = remember(playback.queue, playback.index, savedTracks, recentTracks) {
        val current = listOfNotNull(playback.queue.getOrNull(playback.index))
        RadioGenerator.eligibleSeeds(current + savedTracks + recentTracks + playback.queue, limit = 30)
    }

    val options = remember {
        listOf(
            RadioModeOption(
                mode = RadioGenerator.RadioMode.Favorites,
                titleRes = R.string.smart_radio_mode_favorites,
                descRes = R.string.smart_radio_mode_favorites_desc,
                sourceRes = R.string.smart_radio_source_favorites,
                icon = Icons.Default.Favorite
            ),
            RadioModeOption(
                mode = RadioGenerator.RadioMode.Discovery,
                titleRes = R.string.smart_radio_mode_discovery,
                descRes = R.string.smart_radio_mode_discovery_desc,
                sourceRes = R.string.smart_radio_source_discovery,
                icon = Icons.Default.Explore
            ),
            RadioModeOption(
                mode = RadioGenerator.RadioMode.TrackSeed,
                titleRes = R.string.smart_radio_mode_track_seed,
                descRes = R.string.smart_radio_mode_track_seed_desc,
                sourceRes = R.string.smart_radio_source_track,
                icon = StrokeIcons.Radio
            ),
            RadioModeOption(
                mode = RadioGenerator.RadioMode.MultiSeed,
                titleRes = R.string.smart_radio_mode_multi_seed,
                descRes = R.string.smart_radio_mode_multi_seed_desc,
                sourceRes = R.string.smart_radio_source_mix,
                icon = Icons.Default.Shuffle
            )
        )
    }

    var selectedMode by remember { mutableStateOf(RadioGenerator.RadioMode.Favorites) }
    val selectedSeedIds = remember {
        mutableStateListOf<String>().apply {
            candidateSeeds.firstOrNull()?.id?.let(::add)
        }
    }
    var generating by remember { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf<String?>(null) }

    val activeOption = options.first { it.mode == selectedMode }
    val seedLimit = if (selectedMode == RadioGenerator.RadioMode.TrackSeed) 1 else MAX_RADIO_SEEDS
    val effectiveSeeds = remember(selectedMode, selectedSeedIds.toList(), candidateSeeds) {
        when (selectedMode) {
            RadioGenerator.RadioMode.TrackSeed -> {
                val chosen = selectedSeedIds.firstNotNullOfOrNull { id -> candidateSeeds.firstOrNull { it.id == id } }
                listOfNotNull(chosen ?: candidateSeeds.firstOrNull())
            }
            RadioGenerator.RadioMode.MultiSeed -> {
                val chosen = selectedSeedIds.mapNotNull { id -> candidateSeeds.firstOrNull { it.id == id } }
                    .take(MAX_RADIO_SEEDS)
                if (chosen.isNotEmpty()) chosen else candidateSeeds.take(3)
            }
            RadioGenerator.RadioMode.Favorites,
            RadioGenerator.RadioMode.Discovery -> candidateSeeds.take(MAX_RADIO_SEEDS)
        }
    }

    val emptyText = stringResource(R.string.smart_radio_empty)
    val offlineText = stringResource(R.string.smart_radio_offline)
    val needSeedText = stringResource(R.string.smart_radio_need_seed)
    val sourceLabel = stringResource(activeOption.sourceRes)

    val canPickSeeds = selectedMode == RadioGenerator.RadioMode.TrackSeed ||
        selectedMode == RadioGenerator.RadioMode.MultiSeed

    Column(
        Modifier
            .fillMaxSize()
            .background(Neutral.surface)
            .statusBarsPadding()
    ) {
        ContentTopBar(stringResource(R.string.smart_radio_title), Neutral, back)
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item("radio-intro") {
                Text(
                    stringResource(R.string.smart_radio_subtitle),
                    color = NeutralMuted,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(bottom = 4.dp)
                )
            }
            items(options, key = { it.mode.name }) { option ->
                val selected = option.mode == selectedMode
                val shape = RoundedCornerShape(18.dp)
                val bg = if (selected) lerp(Neutral.surfaceLow, Neutral.accent, .14f) else Neutral.surfaceLow
                val borderColor = if (selected) Neutral.accent.copy(alpha = .55f) else Neutral.borderSubtle
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(shape)
                        .background(bg)
                        .border(1.dp, borderColor, shape)
                        .selectable(selected = selected, enabled = !generating, role = Role.RadioButton) {
                            selectedMode = option.mode
                            statusMessage = null
                            if (option.mode == RadioGenerator.RadioMode.TrackSeed && selectedSeedIds.size > 1) {
                                val first = selectedSeedIds.first()
                                selectedSeedIds.clear()
                                selectedSeedIds.add(first)
                            }
                        }
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Box(
                        Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (selected) Neutral.accent.copy(alpha = .18f) else Neutral.container),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            option.icon,
                            contentDescription = null,
                            tint = if (selected) Neutral.accent else Neutral.ink,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            stringResource(option.titleRes),
                            color = Neutral.ink,
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            stringResource(option.descRes),
                            color = NeutralMuted,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Icon(
                        if (selected) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                        contentDescription = null,
                        tint = if (selected) Neutral.accent else NeutralMuted,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }
            if (canPickSeeds) {
                item("radio-seeds-header") {
                    Text(
                        if (seedLimit == 1) stringResource(R.string.smart_radio_seeds_single_header)
                        else stringResource(R.string.smart_radio_seeds_header, selectedSeedIds.size, seedLimit),
                        color = Neutral.ink,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        modifier = Modifier.padding(top = 8.dp, bottom = 2.dp)
                    )
                }
                if (candidateSeeds.isEmpty()) {
                    item("radio-no-seeds") {
                        Text(
                            needSeedText,
                            color = NeutralMuted,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(vertical = 8.dp)
                        )
                    }
                } else {
                    items(candidateSeeds, key = { "seed-${it.id}" }) { seed ->
                        val picked = seed.id in selectedSeedIds
                        val shape = RoundedCornerShape(14.dp)
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(shape)
                                .background(if (picked) lerp(Neutral.surfaceLow, Neutral.accent, .10f) else Neutral.surface)
                                .border(1.dp, if (picked) Neutral.accent.copy(alpha = .4f) else Neutral.borderSubtle, shape)
                                .toggleable(value = picked, enabled = !generating, role = Role.Checkbox) {
                                    statusMessage = null
                                    if (seedLimit == 1) {
                                        selectedSeedIds.clear()
                                        selectedSeedIds.add(seed.id)
                                    } else if (picked) {
                                        selectedSeedIds.remove(seed.id)
                                    } else if (selectedSeedIds.size < MAX_RADIO_SEEDS) {
                                        selectedSeedIds.add(seed.id)
                                    }
                                }
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            PlaybackArtwork(
                                seed.record.art,
                                Modifier.size(44.dp),
                                10.dp,
                                Neutral,
                                seed.record.artworkUrl
                            )
                            Column(Modifier.weight(1f)) {
                                Text(
                                    seed.title,
                                    color = Neutral.ink,
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    seed.artistLabel,
                                    color = NeutralMuted,
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Icon(
                                if (picked) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                                contentDescription = null,
                                tint = if (picked) Neutral.accent else NeutralMuted,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }
            if (statusMessage != null) {
                item("radio-status") {
                    Text(
                        statusMessage.orEmpty(),
                        color = Neutral.accent,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
            }
        }
        Box(
            Modifier
                .fillMaxWidth()
                .background(Neutral.surface)
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 12.dp)
        ) {
            Button(
                onClick = {
                    when {
                        offlineOnly -> statusMessage = offlineText
                        effectiveSeeds.isEmpty() -> statusMessage = needSeedText
                        else -> {
                            generating = true
                            statusMessage = null
                            model.startSmartRadio(
                                seeds = effectiveSeeds,
                                mode = selectedMode,
                                sourceLabel = sourceLabel,
                                onComplete = { count ->
                                    generating = false
                                    if (count > 0) onStarted() else statusMessage = emptyText
                                }
                            )
                        }
                    }
                },
                enabled = !generating && !offlineOnly && effectiveSeeds.isNotEmpty(),
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = Neutral.accent,
                    contentColor = Neutral.onAccent
                )
            ) {
                if (generating) {
                    CircularProgressIndicator(
                        Modifier.size(18.dp),
                        color = Neutral.onAccent,
                        strokeWidth = 2.dp
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(stringResource(R.string.smart_radio_generating))
                } else {
                    Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        stringResource(R.string.smart_radio_start),
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
                    )
                }
            }
        }
    }
}
