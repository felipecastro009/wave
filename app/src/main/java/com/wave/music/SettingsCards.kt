package com.wave.music

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Equalizer
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchColors
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.abs
import kotlinx.coroutines.delay

@Composable
internal fun settingsSwitchColors(): SwitchColors = SwitchDefaults.colors(
    checkedThumbColor = Neutral.onAccent,
    checkedTrackColor = Neutral.accent,
    uncheckedThumbColor = Neutral.ink.copy(alpha = .58f),
    uncheckedTrackColor = Neutral.surface,
    uncheckedBorderColor = Neutral.ink.copy(alpha = .18f)
)

/** One full-row switch target (>=56dp) with a single merged semantics leaf. */
@Composable
internal fun SettingsToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean = true,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    onCheckedChange: (Boolean) -> Unit
) {
    val colors = settingsSwitchColors()
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = 56.dp)
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        if (icon != null) SettingsIconBadge(icon)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                title,
                color = Neutral.ink,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Medium
            )
            Text(
                subtitle,
                color = NeutralMuted,
                style = MaterialTheme.typography.bodySmall
            )
        }
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = null,
            colors = colors
        )
    }
}

internal fun qualityLabelRes(quality: PlaybackQualityPreference): Int = when (quality) {
    PlaybackQualityPreference.Automatic -> R.string.audio_sources_quality_auto
    PlaybackQualityPreference.High -> R.string.audio_sources_quality_high
    PlaybackQualityPreference.Lossless -> R.string.audio_sources_quality_lossless
}

private fun speedLabel(speed: Float): String =
    if (speed % 1f == 0f) "${speed.toInt()}x" else "${speed}x"

@Composable
internal fun SettingsChevron(tint: androidx.compose.ui.graphics.Color) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Icon(
        if (rtl) Icons.Default.ChevronLeft else Icons.Default.ChevronRight,
        contentDescription = null,
        tint = tint
    )
}


@Composable
private fun SettingsNavigationRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    summary: String,
    onClick: () -> Unit
) {
    Row(
        Modifier.fillMaxWidth()
            .clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = onClick)
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        SettingsIconBadge(icon)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                title,
                color = Neutral.ink,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Medium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                summary,
                color = NeutralMuted,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        SettingsChevron(NeutralMuted)
    }
}

@Composable
internal fun PlaybackSettingsCard(
    model: MusicModel,
    index: String,
    openAudioSources: () -> Unit,
    openSoundTransitions: () -> Unit
) {
    val context = LocalContext.current
    val settings by model.audioSourceSettings.settings.collectAsStateWithLifecycle()
    val offlineOnly by model.offlineOnlyMode.collectAsStateWithLifecycle()
    val muzoState by model.muzoData.state.collectAsStateWithLifecycle()
    val permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE
    val hasLocalPermission = ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    val equalizerPreset by model.equalizerPreset.collectAsStateWithLifecycle()
    val normalizeLoudness by model.normalizeLoudness.collectAsStateWithLifecycle()
    val crossfadeSeconds by model.crossfadeSeconds.collectAsStateWithLifecycle()
    val skipSilence by model.skipSilence.collectAsStateWithLifecycle()
    val playbackSpeed by model.playbackSpeed.collectAsStateWithLifecycle()
    var showSpeedDialog by remember { mutableStateOf(false) }
    var showSleepDialog by remember { mutableStateOf(false) }

    val enabledCount = settings.enabledSourceCount(model.audioSourceRegistry)
    val qualityLabel = stringResource(qualityLabelRes(settings.quality))
    val enabledSummary = when {
        enabledCount == 0 -> stringResource(R.string.settings_quality_sources_none, qualityLabel)
        else -> pluralStringResource(R.plurals.settings_quality_sources_summary, enabledCount, qualityLabel, enabledCount)
    }
    val sourcesSummary = if (offlineOnly) {
        stringResource(R.string.settings_offline_only) + " · " + enabledSummary
    } else {
        enabledSummary
    }
    val eqLabel = when (equalizerPreset) {
        EqualizerPreset.Off -> stringResource(R.string.settings_off)
        EqualizerPreset.Studio -> stringResource(R.string.settings_eq_studio)
        EqualizerPreset.BassBoost -> stringResource(R.string.settings_eq_bass)
        EqualizerPreset.Vocal -> stringResource(R.string.settings_eq_vocal)
        EqualizerPreset.Acoustic -> stringResource(R.string.settings_eq_acoustic)
    }
    val anySoundEffect = hasActiveSoundEffects(
        equalizerIsOff = equalizerPreset == EqualizerPreset.Off,
        normalizeLoudness = normalizeLoudness,
        crossfadeSeconds = crossfadeSeconds,
        skipSilence = skipSilence
    )
    val soundSummary = if (!anySoundEffect) {
        stringResource(R.string.settings_sound_effects_disabled)
    } else {
        buildList {
            if (equalizerPreset != EqualizerPreset.Off) add("${stringResource(R.string.settings_equalizer)}: $eqLabel")
            if (normalizeLoudness) add(stringResource(R.string.settings_normalize_volume))
            if (crossfadeSeconds > 0) add("${stringResource(R.string.settings_crossfade)}: $crossfadeSeconds s")
            if (skipSilence) add(stringResource(R.string.settings_skip_silence))
        }.joinToString(" · ")
    }

    SettingsSection(stringResource(R.string.settings_playback_audio), index = index) {
        Column {
            SettingsNavigationRow(
                icon = Icons.Default.Tune,
                title = stringResource(R.string.settings_audio_sources),
                summary = sourcesSummary,
                onClick = openAudioSources
            )
            SettingsDivider()
            SettingsNavigationRow(
                icon = Icons.Default.Equalizer,
                title = stringResource(R.string.settings_sound_transitions),
                summary = soundSummary,
                onClick = openSoundTransitions
            )
            SettingsDivider()
            SettingsNavigationRow(
                icon = Icons.Default.Speed,
                title = stringResource(R.string.settings_podcast_speed),
                summary = if (abs(playbackSpeed - 1f) < 0.05f) stringResource(R.string.settings_speed_normal) else speedLabel(playbackSpeed),
                onClick = { showSpeedDialog = true }
            )
            SettingsDivider()
            SleepTimerNavigationRow(model) { showSleepDialog = true }
        }
    }

    if (showSpeedDialog) {
        PodcastSpeedDialog(
            speed = playbackSpeed,
            onSelect = { model.setPlaybackSpeed(it) },
            onDismiss = { showSpeedDialog = false }
        )
    }
    if (showSleepDialog) {
        SleepTimerDialogHost(model) { showSleepDialog = false }
    }
}

@Composable
private fun SleepTimerDialogHost(model: MusicModel, onDismiss: () -> Unit) {
    val seconds by model.sleepTimerSeconds.collectAsStateWithLifecycle()
    SleepTimerDialog(
        seconds = seconds,
        onSelect = { model.setSleepTimer(it) },
        onDismiss = onDismiss
    )
}

@Composable
private fun SleepTimerNavigationRow(model: MusicModel, onClick: () -> Unit) {
    val sleepSeconds by model.sleepTimerSeconds.collectAsStateWithLifecycle()
    SettingsNavigationRow(
        icon = Icons.Default.Bedtime,
        title = stringResource(R.string.settings_sleep_timer),
        summary = sleepSeconds?.let { formatTime(it) } ?: stringResource(R.string.settings_off),
        onClick = onClick
    )
}

@Composable
private fun PodcastSpeedDialog(speed: Float, onSelect: (Float) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Neutral.container,
        titleContentColor = Neutral.ink,
        textContentColor = Neutral.ink,
        title = { Text(stringResource(R.string.settings_podcast_speed)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(1f, 1.25f, 1.5f, 2f).forEach { value ->
                    WaveChip(
                        label = speedLabel(value),
                        selected = abs(speed - value) < 0.05f,
                        onClick = { onSelect(value); onDismiss() },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.done)) }
        }
    )
}

@Composable
private fun SleepTimerDialog(seconds: Int?, onSelect: (Int?) -> Unit, onDismiss: () -> Unit) {
    val currentMinutes = seconds?.let { (it + 59) / 60 }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Neutral.container,
        titleContentColor = Neutral.ink,
        textContentColor = Neutral.ink,
        title = { Text(stringResource(R.string.settings_sleep_timer)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                WaveChip(
                    label = stringResource(R.string.settings_off),
                    selected = seconds == null,
                    onClick = { onSelect(null); onDismiss() },
                    modifier = Modifier.fillMaxWidth()
                )
                listOf(15, 30, 45, 60).forEach { minutes ->
                    WaveChip(
                        label = stringResource(R.string.minutes, minutes),
                        selected = currentMinutes == minutes,
                        onClick = { onSelect(minutes); onDismiss() },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.done)) }
        }
    )
}

@Composable
internal fun StorageSettingsCard(model: MusicModel, index: String, openLocalFiles: () -> Unit) {
    val offlineOnly by model.offlineOnlyMode.collectAsStateWithLifecycle()
    val downloaded by model.downloaded.collectAsStateWithLifecycle()
    val offlineBytes by model.offlineBytes.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val formattedSize = remember(offlineBytes, context) {
        android.text.format.Formatter.formatShortFileSize(context, offlineBytes.coerceAtLeast(0L))
    }
    var confirmRemoveDownloads by remember { mutableStateOf(false) }
    var cacheCleared by remember { mutableStateOf(false) }
    var downloadsCleared by remember { mutableStateOf(false) }
    LaunchedEffect(cacheCleared) {
        if (cacheCleared) { delay(3000); cacheCleared = false }
    }
    LaunchedEffect(downloadsCleared) {
        if (downloadsCleared) { delay(3000); downloadsCleared = false }
    }
    val switchColors = settingsSwitchColors()

    SettingsSection(stringResource(R.string.settings_downloads_storage), index = index) {
        Column {
            SettingsNavigationRow(
                icon = Icons.Default.Folder,
                title = stringResource(R.string.local_files_title),
                summary = stringResource(R.string.settings_local_files_details_desc),
                onClick = openLocalFiles
            )
            SettingsDivider()
            SettingsToggleRow(
                title = stringResource(R.string.settings_offline_only),
                subtitle = stringResource(R.string.settings_offline_only_desc),
                checked = offlineOnly,
                icon = Icons.Default.CloudOff,
                onCheckedChange = { model.setOfflineOnlyMode(it) }
            )
            SettingsDivider()
            Row(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                SettingsIconBadge(StrokeIcons.DownloadDone)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        stringResource(R.string.settings_offline_downloads),
                        color = Neutral.ink,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        when {
                            downloadsCleared -> stringResource(R.string.settings_offline_cleared)
                            downloaded.isNotEmpty() -> pluralStringResource(
                                R.plurals.settings_offline_usage,
                                downloaded.size,
                                downloaded.size,
                                formattedSize
                            )
                            else -> stringResource(R.string.audio_sources_downloads_empty)
                        },
                        color = if (downloadsCleared) Neutral.accent else NeutralMuted,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                if (downloaded.isNotEmpty()) {
                    TextButton(
                        onClick = { confirmRemoveDownloads = true },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(stringResource(R.string.settings_remove_downloads), color = Neutral.accent)
                    }
                }
            }
            SettingsDivider()
            Row(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                SettingsIconBadge(if (cacheCleared) Icons.Default.Check else Icons.Default.CleaningServices)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        stringResource(R.string.settings_clear_temp_cache),
                        color = Neutral.ink,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        stringResource(if (cacheCleared) R.string.settings_cache_cleared else R.string.settings_clear_temp_cache_desc),
                        color = if (cacheCleared) Neutral.accent else NeutralMuted,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                TextButton(
                    onClick = { model.clearCaches(); cacheCleared = true },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.clear), color = Neutral.accent)
                }
            }
        }
    }

    if (confirmRemoveDownloads) {
        AlertDialog(
            onDismissRequest = { confirmRemoveDownloads = false },
            containerColor = Neutral.container,
            titleContentColor = Neutral.ink,
            textContentColor = Neutral.ink,
            title = { Text(stringResource(R.string.settings_remove_downloads_confirm_title)) },
            text = { Text(stringResource(R.string.settings_remove_downloads_confirm_body)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmRemoveDownloads = false
                    model.clearOfflineDownloads()
                    downloadsCleared = true
                }) { Text(stringResource(R.string.settings_remove_downloads)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmRemoveDownloads = false }) { Text(stringResource(R.string.cancel)) }
            }
        )
    }
}

@Composable
internal fun SoundTransitionsScreen(model: MusicModel, back: () -> Unit) {
    val equalizerPreset by model.equalizerPreset.collectAsStateWithLifecycle()
    val normalizeLoudness by model.normalizeLoudness.collectAsStateWithLifecycle()
    val crossfadeSeconds by model.crossfadeSeconds.collectAsStateWithLifecycle()
    val skipSilence by model.skipSilence.collectAsStateWithLifecycle()
    val switchColors = settingsSwitchColors()
    Column(
        Modifier.fillMaxSize().background(Neutral.surface).statusBarsPadding()
    ) {
        ContentTopBar(stringResource(R.string.settings_sound_transitions), Neutral, back)
        LazyColumn(
            Modifier.fillMaxSize().navigationBarsPadding(),
            contentPadding = PaddingValues(bottom = 36.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            if (BuildConfig.RC_PRIVATE) item("rc-private-lab") {
                val labStatus by model.rcLabStatus.collectAsStateWithLifecycle()
                SettingsSection(stringResource(R.string.rc_lab_title), index = "QA") {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                        TextButton(onClick = model::startRcAudioSample) { Text(stringResource(R.string.rc_lab_local)) }
                        TextButton(onClick = model::startRcDiscoverySample) { Text(stringResource(R.string.rc_lab_radio)) }
                        if (labStatus.isNotEmpty()) Text(labStatus, color = Neutral.ink)
                    }
                }
            }
            item("sound") {
                SettingsSection(stringResource(R.string.settings_sound_transitions), index = "01") {
                    Column {
                        Text(
                            stringResource(R.string.settings_equalizer),
                            color = Neutral.ink,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 8.dp)
                        )
                        FlowRow(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            listOf(
                                EqualizerPreset.Off to R.string.settings_off,
                                EqualizerPreset.Studio to R.string.settings_eq_studio,
                                EqualizerPreset.BassBoost to R.string.settings_eq_bass,
                                EqualizerPreset.Vocal to R.string.settings_eq_vocal,
                                EqualizerPreset.Acoustic to R.string.settings_eq_acoustic
                            ).forEach { (preset, labelRes) ->
                                WaveChip(
                                    label = stringResource(labelRes),
                                    selected = equalizerPreset == preset,
                                    onClick = { model.setEqualizerPreset(preset) }
                                )
                            }
                        }
                        SettingsDivider()
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            SettingsIconBadge(Icons.AutoMirrored.Filled.VolumeUp)
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    stringResource(R.string.settings_normalize_volume),
                                    color = Neutral.ink,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Medium
                                )
                                Text(
                                    stringResource(R.string.settings_normalize_volume_desc),
                                    color = NeutralMuted,
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                            Switch(
                                checked = normalizeLoudness,
                                onCheckedChange = { model.setNormalizeLoudness(it) },
                                colors = switchColors
                            )
                        }
                        SettingsDivider()
                        Text(
                            stringResource(R.string.settings_crossfade),
                            color = Neutral.ink,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 2.dp)
                        )
                        Text(
                            stringResource(R.string.settings_crossfade_desc),
                            color = NeutralMuted,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(horizontal = 16.dp)
                        )
                        FlowRow(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            listOf(
                                0 to stringResource(R.string.settings_off),
                                3 to "3 s",
                                5 to "5 s",
                                8 to "8 s"
                            ).forEach { (seconds, label) ->
                                WaveChip(
                                    label = label,
                                    selected = crossfadeSeconds == seconds,
                                    onClick = { model.setCrossfadeSeconds(seconds) }
                                )
                            }
                        }
                        SettingsDivider()
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            SettingsIconBadge(Icons.Default.FastForward)
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    stringResource(R.string.settings_skip_silence),
                                    color = Neutral.ink,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Medium
                                )
                                Text(
                                    stringResource(R.string.settings_skip_silence_desc),
                                    color = NeutralMuted,
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                            Switch(
                                checked = skipSilence,
                                onCheckedChange = { model.setSkipSilence(it) },
                                colors = switchColors
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun YouTubeMusicSourceScreen(model: MusicModel, back: () -> Unit) {
    val signedIn = model.ytmSession?.signedIn?.collectAsStateWithLifecycle()?.value == true
    val quality by model.audioQuality.collectAsStateWithLifecycle()

    Column(
        Modifier.fillMaxSize().background(Neutral.surface).statusBarsPadding()
    ) {
        ContentTopBar(stringResource(R.string.audio_sources_youtube), Neutral, back)
        LazyColumn(
            Modifier.fillMaxSize().navigationBarsPadding(),
            contentPadding = PaddingValues(bottom = 36.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            item("intro") {
                Column(Modifier.padding(horizontal = 22.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        stringResource(
                            if (signedIn) R.string.audio_sources_youtube_signed_in
                            else R.string.audio_sources_youtube_signed_out
                        ),
                        color = if (signedIn) Neutral.accent else NeutralMuted,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        stringResource(R.string.settings_ytm_quality_scope),
                        color = Neutral.ink,
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
            item("quality") {
                SettingsSection(stringResource(R.string.settings_ytm_quality), index = "01") {
                    Column(Modifier.padding(vertical = 6.dp)) {
                        FlowRow(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            listOf(
                                AudioQuality.High to R.string.settings_quality_high,
                                AudioQuality.Normal to R.string.settings_quality_normal,
                                AudioQuality.DataSaver to R.string.settings_quality_saver
                            ).forEach { (option, labelRes) ->
                                WaveChip(
                                    label = stringResource(labelRes),
                                    selected = quality == option,
                                    onClick = { model.setAudioQuality(option) }
                                )
                            }
                        }
                        Text(
                            stringResource(
                                when (quality) {
                                    AudioQuality.High -> R.string.settings_ytm_quality_help_high
                                    AudioQuality.Normal -> R.string.settings_ytm_quality_help_normal
                                    AudioQuality.DataSaver -> R.string.settings_ytm_quality_help_saver
                                }
                            ),
                            color = NeutralMuted,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
                        )
                    }
                }
            }
        }
    }
}
