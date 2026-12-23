package com.wave.music

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DragIndicator
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AudioSourcesScreen(
    model: MusicModel,
    back: () -> Unit,
    openLocalFiles: () -> Unit,
    openYouTubeMusicSource: () -> Unit,
    openMuzoData: () -> Unit
) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    // The Qobuz row is the only lossless source, and it depends on a shared community addon.
    // Its disclosure has to be reachable from the row itself, not from a wiki.
    var qobuzAddonInfoOpen by rememberSaveable { mutableStateOf(false) }
    val settings by model.audioSourceSettings.settings.collectAsStateWithLifecycle()
    val offlineOnly by model.offlineOnlyMode.collectAsStateWithLifecycle()
    val downloaded by model.downloaded.collectAsStateWithLifecycle()
    val localScanning by model.localScanning.collectAsStateWithLifecycle()
    val localCount by model.localAudioIndexCount.collectAsStateWithLifecycle()
    val localIndexLoaded by model.localAudioIndexLoaded.collectAsStateWithLifecycle()
    val signedIn = model.ytmSession?.signedIn?.collectAsStateWithLifecycle()?.value == true
    val muzoState by model.muzoData.state.collectAsStateWithLifecycle()
    val permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE
    val hasLocalPermission = ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    val visibleIds = remember(model.audioSourceRegistry) {
        model.audioSourceRegistry.orderedVisible().map { it.id }
    }
    val stored = settings.order.filter { it in visibleIds } + visibleIds.filter { it !in settings.order }
    var pendingOrder by remember(stored) { mutableStateOf<List<AudioSourceId>?>(null) }
    var dragId by remember { mutableStateOf<AudioSourceId?>(null) }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    val shown = pendingOrder ?: stored
    val latestStored by rememberUpdatedState(stored)
    val latestHeights = remember { mutableStateMapOf<AudioSourceId, Int>() }
    val latestOrder by rememberUpdatedState(shown)

    val usableIds = settings.usableSourceIds(
        registry = model.audioSourceRegistry,
        offlineOnly = offlineOnly,
        downloadsUsable = downloaded.isNotEmpty(),
        localFilesUsable = hasLocalPermission && (!localIndexLoaded || localCount > 0),
        youtubeUsable = model.youtube != null,
        muzoConnected = muzoState.connected && muzoState.creditConsent
    )
    val quality = settings.quality
    val qualityCaption = when (quality) {
        PlaybackQualityPreference.Automatic -> stringResource(R.string.audio_sources_quality_note_auto)
        PlaybackQualityPreference.High -> stringResource(R.string.audio_sources_quality_note_high)
        PlaybackQualityPreference.Lossless -> stringResource(
            if (settings.allowFallback) R.string.audio_sources_quality_note_lossless
            else R.string.audio_sources_quality_note_lossless_no_fallback
        )
    }
    val orderHelp = buildString {
        append(stringResource(R.string.audio_sources_order_help))
        when (quality) {
            PlaybackQualityPreference.Automatic -> {
                if (settings.prioritizeFastStart) {
                    append(' ').append(stringResource(R.string.audio_sources_order_auto_fast))
                }
            }
            PlaybackQualityPreference.High -> {
                append(' ').append(stringResource(R.string.audio_sources_order_high))
            }
            PlaybackQualityPreference.Lossless -> {
                append(' ').append(stringResource(
                    if (settings.allowFallback) R.string.audio_sources_order_lossless_fallback
                    else R.string.audio_sources_order_lossless_strict
                ))
                if (settings.losslessOnlyOnWifi) {
                    append(' ').append(stringResource(R.string.audio_sources_order_lossless_wifi))
                }
            }
        }
    }

    fun accessibilityMove(id: AudioSourceId, delta: Int) {
        val current = pendingOrder ?: latestStored
        val from = current.indexOf(id)
        val to = (from + delta).coerceIn(0, current.lastIndex)
        if (from < 0 || from == to) return
        val moved = current.moved(from, to)
        pendingOrder = moved
        dragOffset = 0f
        haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
        model.setAudioSourceOrder(moved)
    }

    Column(
        Modifier.fillMaxSize()
            .background(Neutral.surface)
            .statusBarsPadding()
    ) {
        ContentTopBar(stringResource(R.string.audio_sources_title), Neutral, back)
        LazyColumn(
            Modifier.fillMaxSize().navigationBarsPadding(),
            contentPadding = PaddingValues(bottom = 36.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            item("intro") {
                Text(
                    stringResource(R.string.audio_sources_subtitle),
                    color = Neutral.ink,
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.padding(horizontal = 22.dp)
                )
            }
            item("quality") {
                SettingsSection(stringResource(R.string.audio_sources_quality)) {
                    Column(Modifier.padding(vertical = 6.dp)) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)
                                .clip(CircleShape).background(Neutral.surfaceMid).padding(4.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            PlaybackQualityPreference.entries.forEach { option ->
                                val selected = quality == option
                                Box(
                                    Modifier.weight(1f).heightIn(min = 48.dp)
                                        .clip(CircleShape)
                                        .background(if (selected) Neutral.accent else Color.Transparent)
                                        .selectable(selected = selected, role = androidx.compose.ui.semantics.Role.RadioButton) {
                                            model.setPlaybackQualityPreference(option)
                                        }
                                        .padding(horizontal = 6.dp, vertical = 6.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        stringResource(qualityLabelRes(option)),
                                        color = if (selected) Neutral.onAccent else Neutral.inkSecondary,
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                        maxLines = 2,
                                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                        Text(
                            qualityCaption,
                            color = NeutralMuted,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
                        )
                    }
                }
            }
            item("order") {
                SettingsSection(stringResource(R.string.audio_sources_order)) {
                    Column {
                        Text(
                            orderHelp,
                            color = NeutralMuted,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
                        )
                        shown.forEachIndexed { index, id ->
                            key(id) {
                                val currentIndex by rememberUpdatedState(index)
                                val lastIndex by rememberUpdatedState(shown.lastIndex)
                                val reorderLabel = stringResource(R.string.reorder_item, titleForSource(id))
                                val moveUpLabel = stringResource(R.string.move_up)
                                val moveDownLabel = stringResource(R.string.move_down)
                                val hasDetails = id != AudioSourceId.Downloads && id != AudioSourceId.Qobuz
                                val openDetails: (() -> Unit)? = when (id) {
                                    AudioSourceId.LocalFiles -> openLocalFiles
                                    AudioSourceId.YouTubeMusic -> openYouTubeMusicSource
                                    AudioSourceId.MuzoData -> openMuzoData
                                    else -> null
                                }
                                val enabled = id in settings.enabled
                                val canDisable = enabled && settings.enabled.size > 1 &&
                                    (id !in usableIds || usableIds.size > 1)
                                val canEnable = id != AudioSourceId.MuzoData || muzoState.connected
                                val title = titleForSource(id)
                                val summary: String
                                val summaryAccent: Boolean
                                when (id) {
                                    AudioSourceId.Downloads -> {
                                        summary = if (downloaded.isEmpty()) {
                                            stringResource(R.string.audio_sources_downloads_empty)
                                        } else {
                                            pluralStringResource(R.plurals.audio_sources_downloads_count, downloaded.size, downloaded.size)
                                        }
                                        summaryAccent = false
                                    }
                                    AudioSourceId.LocalFiles -> {
                                        summary = when {
                                            !hasLocalPermission -> stringResource(R.string.audio_sources_local_permission)
                                            localScanning || !localIndexLoaded -> stringResource(R.string.local_files_scanning)
                                            localCount == 0 -> stringResource(R.string.local_files_empty)
                                            else -> pluralStringResource(R.plurals.audio_sources_local_count, localCount, localCount)
                                        }
                                        summaryAccent = !hasLocalPermission
                                    }
                                    AudioSourceId.YouTubeMusic -> {
                                        summary = stringResource(
                                            if (signedIn) R.string.audio_sources_youtube_signed_in
                                            else R.string.audio_sources_youtube_signed_out
                                        )
                                        summaryAccent = false
                                    }
                                    AudioSourceId.Qobuz -> {
                                        summary = stringResource(
                                            if (settings.usesCustomQobuzAddon) R.string.audio_sources_qobuz_desc_custom
                                            else R.string.audio_sources_qobuz_desc
                                        )
                                        summaryAccent = false
                                    }
                                    AudioSourceId.MuzoData -> {
                                        summary = when {
                                            !muzoState.configured -> stringResource(R.string.audio_sources_muzo_not_configured)
                                            !muzoState.connected -> stringResource(R.string.audio_sources_muzo_reconnect)
                                            enabled && !muzoState.creditConsent -> stringResource(R.string.audio_sources_muzo_credits_off)
                                            enabled -> stringResource(R.string.audio_sources_muzo_connected_on)
                                            else -> stringResource(R.string.audio_sources_muzo_connected_off)
                                        }
                                        summaryAccent = !muzoState.configured || !muzoState.connected || (enabled && !muzoState.creditConsent)
                                    }
                                    else -> {
                                        summary = ""
                                        summaryAccent = false
                                    }
                                }
                                Column(
                                    Modifier.fillMaxWidth()
                                        .zIndex(if (dragId == id) 1f else 0f)
                                        .offset { IntOffset(0, if (dragId == id) dragOffset.roundToInt() else 0) }
                                        .background(if (dragId == id) Neutral.surface else Color.Transparent)
                                        .onSizeChanged { latestHeights[id] = it.height }
                                ) {
                                    Row(
                                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Box(
                                            Modifier.size(48.dp)
                                                .clip(CircleShape)
                                                .background(if (dragId == id) Neutral.surface else Color.Transparent)
                                                .pointerInput(id) {
                                                    var localOffset = 0f
                                                    detectVerticalDragGestures(
                                                        onDragStart = {
                                                            localOffset = 0f
                                                            dragOffset = 0f
                                                            dragId = id
                                                        },
                                                        onDragCancel = {
                                                            dragId = null
                                                            dragOffset = 0f
                                                            pendingOrder = null
                                                        },
                                                        onDragEnd = {
                                                            val finalOrder = pendingOrder
                                                            dragId = null
                                                            dragOffset = 0f
                                                            finalOrder?.let { model.setAudioSourceOrder(it) }
                                                        }
                                                    ) { change, amount ->
                                                        change.consume()
                                                        localOffset += amount
                                                        var order = (pendingOrder ?: latestStored).toMutableList()
                                                        var changed = false
                                                        var index = order.indexOf(id)
                                                        val selfHeight = (latestHeights[id] ?: 1).coerceAtLeast(1)
                                                        while (localOffset > 0f && index in 0 until order.lastIndex) {
                                                            val nextId = order[index + 1]
                                                            val nextHeight = (latestHeights[nextId] ?: 1).coerceAtLeast(1)
                                                            if (localOffset > (selfHeight + nextHeight) / 2f) {
                                                                order[index] = nextId
                                                                order[index + 1] = id
                                                                localOffset -= nextHeight
                                                                index++
                                                                changed = true
                                                            } else break
                                                        }
                                                        while (localOffset < 0f && index > 0) {
                                                            val prevId = order[index - 1]
                                                            val prevHeight = (latestHeights[prevId] ?: 1).coerceAtLeast(1)
                                                            if (localOffset < -(selfHeight + prevHeight) / 2f) {
                                                                order[index] = prevId
                                                                order[index - 1] = id
                                                                localOffset += prevHeight
                                                                index--
                                                                changed = true
                                                            } else break
                                                        }
                                                        if (changed) {
                                                            pendingOrder = order
                                                            haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                                        }
                                                        dragOffset = localOffset
                                                    }
                                                }
                                                .semantics {
                                                    contentDescription = reorderLabel
                                                    customActions = listOfNotNull(
                                                        if (index > 0) CustomAccessibilityAction(moveUpLabel) {
                                                            accessibilityMove(id, -1)
                                                            true
                                                        } else null,
                                                        if (index < shown.lastIndex) CustomAccessibilityAction(moveDownLabel) {
                                                            accessibilityMove(id, 1)
                                                            true
                                                        } else null
                                                    )
                                                },
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                Icons.Default.DragIndicator,
                                                contentDescription = null,
                                                modifier = Modifier.size(20.dp),
                                                tint = Neutral.ink.copy(alpha = .55f)
                                            )
                                        }
                                        Column(
                                            Modifier.weight(1f)
                                                .then(
                                                    if (hasDetails && openDetails != null) {
                                                        Modifier.clickable(
                                                            role = androidx.compose.ui.semantics.Role.Button,
                                                            onClick = openDetails
                                                        )
                                                    } else Modifier
                                                )
                                                .heightIn(min = 48.dp)
                                                .padding(vertical = 2.dp),
                                            verticalArrangement = Arrangement.spacedBy(2.dp)
                                        ) {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Text(
                                                    title,
                                                    modifier = Modifier.weight(1f),
                                                    color = Neutral.ink,
                                                    style = MaterialTheme.typography.titleSmall,
                                                    fontWeight = FontWeight.SemiBold,
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                val badgeRes = when (id) {
                                                    AudioSourceId.Qobuz -> R.string.audio_quality_tier_hires
                                                    AudioSourceId.MuzoData -> if (!muzoState.configured) R.string.audio_sources_badge_requires_key else null
                                                    else -> null
                                                }
                                                if (badgeRes != null) {
                                                    val badgeBg = if (id == AudioSourceId.Qobuz) stateSuccessSoft else stateWarningSoft
                                                    val badgeFg = if (id == AudioSourceId.Qobuz) stateSuccess else stateWarning
                                                    Box(
                                                        Modifier.padding(start = 6.dp).clip(CircleShape)
                                                            .background(badgeBg)
                                                            .padding(horizontal = 7.dp, vertical = 2.dp)
                                                    ) {
                                                        Text(
                                                            stringResource(badgeRes),
                                                            color = badgeFg,
                                                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                                            maxLines = 1
                                                        )
                                                    }
                                                }
                                                if (id == AudioSourceId.Qobuz) {
                                                    IconButton(
                                                        onClick = {
                                                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                            qobuzAddonInfoOpen = !qobuzAddonInfoOpen
                                                        },
                                                        modifier = Modifier.size(40.dp)
                                                    ) {
                                                        Icon(
                                                            Icons.Default.Info,
                                                            contentDescription = stringResource(R.string.audio_sources_qobuz_info_label),
                                                            tint = if (qobuzAddonInfoOpen) Neutral.accentText else NeutralMuted,
                                                            modifier = Modifier.size(18.dp)
                                                        )
                                                    }
                                                }
                                                if (hasDetails) {
                                                    SettingsChevron(NeutralMuted)
                                                }
                                            }
                                            Text(
                                                summary,
                                                color = if (summaryAccent) Neutral.accent else NeutralMuted,
                                                style = MaterialTheme.typography.bodySmall,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            AnimatedVisibility(
                                                visible = id == AudioSourceId.Qobuz && qobuzAddonInfoOpen,
                                                enter = if (MotionSystem.reducedMotion()) {
                                                    androidx.compose.animation.fadeIn(androidx.compose.animation.core.snap())
                                                } else {
                                                    androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(MotionSystem.state)) +
                                                        androidx.compose.animation.expandVertically(androidx.compose.animation.core.tween(MotionSystem.state))
                                                },
                                                exit = if (MotionSystem.reducedMotion()) {
                                                    androidx.compose.animation.fadeOut(androidx.compose.animation.core.snap())
                                                } else {
                                                    androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(MotionSystem.feedback)) +
                                                        androidx.compose.animation.shrinkVertically(androidx.compose.animation.core.tween(MotionSystem.feedback))
                                                }
                                            ) {
                                                val tipShape = RoundedCornerShape(14.dp)
                                                Column(
                                                    Modifier.fillMaxWidth()
                                                        .padding(top = 6.dp)
                                                        .clip(tipShape)
                                                        .background(Neutral.surface)
                                                        .border(1.dp, Neutral.accent.copy(alpha = .24f), tipShape)
                                                        .padding(14.dp),
                                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                                ) {
                                                    Text(
                                                        stringResource(R.string.audio_sources_qobuz_info_label),
                                                        color = Neutral.accentText,
                                                        style = MaterialTheme.typography.labelLarge,
                                                        fontWeight = FontWeight.SemiBold
                                                    )
                                                    Text(
                                                        stringResource(R.string.audio_sources_qobuz_info_body),
                                                        color = NeutralMuted,
                                                        style = MaterialTheme.typography.bodySmall
                                                    )
                                                }
                                            }
                                        }
                                        Switch(
                                            checked = enabled,
                                            onCheckedChange = { model.setAudioSourceEnabled(id, it) },
                                            enabled = if (enabled) canDisable else canEnable,
                                            colors = settingsSwitchColors()
                                        )
                                    }
                                    if (id == AudioSourceId.Qobuz) {
                                        QobuzAddonPanel(model = model, expanded = qobuzAddonInfoOpen)
                                    }
                                    if (index < shown.lastIndex) SettingsDivider()
                                }
                            }
                        }
                        if (usableIds.isEmpty()) {
                            Text(
                                stringResource(R.string.audio_sources_no_usable),
                                color = NeutralMuted,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
                            )
                        }
                    }
                }
            }
            item("preferences") {
                SettingsSection(stringResource(R.string.audio_sources_preferences)) {
                    Column {
                        AudioPreferenceRow(
                            title = stringResource(R.string.audio_sources_lossless_wifi),
                            checked = settings.losslessOnlyOnWifi,
                            onCheckedChange = model::setLosslessOnlyOnWifi
                        )
                        SettingsDivider()
                        AudioPreferenceRow(
                            title = stringResource(R.string.audio_sources_allow_fallback),
                            checked = settings.allowFallback,
                            onCheckedChange = model::setAllowAudioFallback
                        )
                        SettingsDivider()
                        AudioPreferenceRow(
                            title = stringResource(R.string.audio_sources_fast_start),
                            checked = settings.prioritizeFastStart,
                            onCheckedChange = model::setPrioritizeFastStart
                        )
                        SettingsDivider()
                        AudioPreferenceRow(
                            title = stringResource(R.string.audio_sources_show_quality),
                            checked = settings.showQualityInfo,
                            onCheckedChange = model::setShowAudioQuality
                        )
                    }
                }
            }
        }
    }
}

/**
 * The Qobuz disclosure sits under the row at full width: it now holds an address field, and the
 * row's text column is too narrow to read or edit one.
 */
@Composable
private fun QobuzAddonPanel(model: MusicModel, expanded: Boolean) {
    AnimatedVisibility(
        visible = expanded,
        enter = if (MotionSystem.reducedMotion()) {
            androidx.compose.animation.fadeIn(androidx.compose.animation.core.snap())
        } else {
            androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(MotionSystem.state)) +
                androidx.compose.animation.expandVertically(androidx.compose.animation.core.tween(MotionSystem.state))
        },
        exit = if (MotionSystem.reducedMotion()) {
            androidx.compose.animation.fadeOut(androidx.compose.animation.core.snap())
        } else {
            androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(MotionSystem.feedback)) +
                androidx.compose.animation.shrinkVertically(androidx.compose.animation.core.tween(MotionSystem.feedback))
        }
    ) {
        val tipShape = RoundedCornerShape(14.dp)
        Column(
            Modifier.fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, bottom = 12.dp)
                .clip(tipShape)
                .background(Neutral.surface)
                .border(1.dp, Neutral.accent.copy(alpha = .24f), tipShape)
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                stringResource(R.string.audio_sources_qobuz_info_label),
                color = Neutral.accentText,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                stringResource(R.string.audio_sources_qobuz_info_body),
                color = NeutralMuted,
                style = MaterialTheme.typography.bodySmall
            )
            QobuzAddonEditor(model)
        }
    }
}

/**
 * B.3: point the only lossless source at your own addon. It lives inside the existing Qobuz
 * disclosure, so nothing new appears for anyone who never opens it, and saving is an explicit
 * action — every save re-plans playback, so it must not fire on each keystroke.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QobuzAddonEditor(model: MusicModel) {
    val settings by model.audioSourceSettings.settings.collectAsStateWithLifecycle()
    // Re-seeded whenever the stored address changes, so a reset never leaves stale text behind.
    var input by rememberSaveable(settings.qobuzAddonUrl) { mutableStateOf(settings.effectiveQobuzAddonUrl) }
    var testing by remember { mutableStateOf(false) }
    var probe by remember { mutableStateOf<QobuzAddonProbeResult?>(null) }
    var savedCustom by remember { mutableStateOf<Boolean?>(null) }
    val scope = rememberCoroutineScope()
    val normalized = normalizeQobuzAddonUrl(input)
    val canSave = canSaveQobuzAddon(input, settings)
    // Typing something unusable disables both actions, so say why instead of leaving them dead.
    val typedButInvalid = input.isNotBlank() && normalized == null
    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedContainerColor = Neutral.surface,
        unfocusedContainerColor = Neutral.surface,
        focusedBorderColor = Neutral.accent.copy(alpha = .6f),
        unfocusedBorderColor = Neutral.ink.copy(alpha = .10f),
        focusedTextColor = Neutral.ink,
        unfocusedTextColor = Neutral.ink
    )

    OutlinedTextField(
        value = input,
        onValueChange = {
            input = it
            probe = null
            savedCustom = null
        },
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        singleLine = true,
        label = { Text(stringResource(R.string.audio_sources_qobuz_addon_url_label)) },
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri),
        shape = RoundedCornerShape(16.dp),
        colors = fieldColors
    )
    Text(
        stringResource(R.string.audio_sources_qobuz_addon_url_help),
        color = NeutralMuted,
        style = MaterialTheme.typography.bodySmall
    )
    FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        TextButton(
            onClick = {
                testing = true
                probe = null
                savedCustom = null
                scope.launch {
                    val result = model.testQobuzAddon(input)
                    probe = result
                    testing = false
                }
            },
            enabled = normalized != null && !testing
        ) {
            Text(
                stringResource(
                    if (testing) R.string.audio_sources_qobuz_addon_testing
                    else R.string.audio_sources_qobuz_addon_test
                )
            )
        }
        TextButton(
            onClick = {
                if (model.setQobuzAddonUrl(input)) {
                    savedCustom = model.audioSourceSettings.settings.value.usesCustomQobuzAddon
                    probe = null
                }
            },
            enabled = canSave
        ) {
            Text(stringResource(R.string.audio_sources_qobuz_addon_save))
        }
        if (settings.usesCustomQobuzAddon) {
            TextButton(
                onClick = {
                    if (model.setQobuzAddonUrl(null)) {
                        savedCustom = false
                        probe = null
                    }
                }
            ) {
                Text(stringResource(R.string.audio_sources_qobuz_addon_reset))
            }
        }
    }
    val status: Pair<String, Boolean>? = when (val result = probe) {
        null -> when {
            typedButInvalid -> stringResource(R.string.audio_sources_qobuz_addon_invalid) to true
            savedCustom == true -> stringResource(R.string.audio_sources_qobuz_addon_saved) to false
            savedCustom == false -> stringResource(R.string.audio_sources_qobuz_addon_saved_community) to false
            else -> null
        }
        is QobuzAddonProbeResult.Ok ->
            stringResource(R.string.audio_sources_qobuz_addon_ok, result.name) to false
        QobuzAddonProbeResult.InsecureUrl ->
            stringResource(R.string.audio_sources_qobuz_addon_invalid) to true
        is QobuzAddonProbeResult.InvalidUrl ->
            stringResource(R.string.audio_sources_qobuz_addon_invalid) to true
        is QobuzAddonProbeResult.NotAnAddon ->
            stringResource(R.string.audio_sources_qobuz_addon_not_addon) to true
        is QobuzAddonProbeResult.Unreachable ->
            stringResource(R.string.audio_sources_qobuz_addon_unreachable) to true
        is QobuzAddonProbeResult.RateLimited ->
            stringResource(
                R.string.audio_sources_qobuz_addon_ratelimited,
                (result.retryAfterMs / 1_000L).toInt()
            ) to true
    }
    status?.let { (text, isError) ->
        Text(
            text,
            color = if (isError) MaterialTheme.colorScheme.error else Neutral.accent,
            style = MaterialTheme.typography.bodySmall
        )
    }
}

@Composable
private fun titleForSource(id: AudioSourceId): String = when (id) {
    AudioSourceId.Downloads -> stringResource(R.string.audio_sources_downloads)
    AudioSourceId.LocalFiles -> stringResource(R.string.local_files_title)
    AudioSourceId.YouTubeMusic -> stringResource(R.string.audio_sources_youtube)
    AudioSourceId.Qobuz -> stringResource(R.string.audio_sources_qobuz)
    AudioSourceId.MuzoData -> stringResource(R.string.muzo_title)
    else -> id.key
}

@Composable
private fun AudioPreferenceRow(title: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            title,
            modifier = Modifier.weight(1f),
            color = Neutral.ink,
            style = MaterialTheme.typography.bodyMedium
        )
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = settingsSwitchColors()
        )
    }
}

private fun audioPreferenceRes(preference: PlaybackQualityPreference): Int = when (preference) {
    PlaybackQualityPreference.Automatic -> R.string.audio_sources_quality_auto
    PlaybackQualityPreference.High -> R.string.audio_sources_quality_high
    PlaybackQualityPreference.Lossless -> R.string.audio_sources_quality_lossless
}

private fun audioReasonRes(reason: AudioResolutionReason): Int = when (reason) {
    AudioResolutionReason.NoLosslessSource -> R.string.audio_reason_no_lossless
    AudioResolutionReason.NoCompatibleSource -> R.string.audio_sources_no_usable
    AudioResolutionReason.NetworkRestriction -> R.string.audio_sources_order_lossless_wifi
    AudioResolutionReason.Offline -> R.string.audio_sources_offline_note
    AudioResolutionReason.CreditsNotAuthorized -> R.string.audio_sources_muzo_credits_off
    AudioResolutionReason.ProviderError -> R.string.audio_reason_provider
}

@Composable
internal fun AudioInfoDialog(info: AudioStreamInfo, onDismiss: () -> Unit) {
    val currentLocale = LocalConfiguration.current.locales[0]
    val tierRes = if (info.resolutionIssue != null) {
        R.string.state_unavailable
    } else when (AudioQualityVerifier.classify(info)) {
        AudioQualityClass.HiRes -> R.string.audio_quality_tier_lossless
        AudioQualityClass.Lossless -> R.string.audio_quality_tier_lossless
        AudioQualityClass.High -> R.string.audio_quality_tier_high
        AudioQualityClass.Standard -> R.string.audio_quality_tier_standard
        AudioQualityClass.Unknown -> R.string.audio_quality_tier_unknown
    }
    val providerRes = when (info.provider) {
        AudioSourceId.Downloads.key -> R.string.audio_sources_downloads
        AudioSourceId.LocalFiles.key -> R.string.local_files_title
        AudioSourceId.YouTubeMusic.key -> R.string.audio_sources_youtube
        AudioSourceId.Qobuz.key -> R.string.audio_sources_qobuz
        AudioSourceId.MuzoData.key -> R.string.muzo_title
        else -> null
    }
    val matchRes = when (info.matchKind) {
        LocalMatchKind.RecordingIdentity.name -> R.string.audio_info_match_identity
        LocalMatchKind.Metadata.name -> R.string.audio_info_match_metadata
        "CATALOG" -> R.string.audio_info_match_catalog
        else -> null
    }
    val fields = mutableListOf<Pair<String, String>>()
    providerRes?.let { fields += stringResource(R.string.audio_info_source) to stringResource(it) }
    val format = info.format?.takeIf(String::isNotBlank)
    if (format != null) fields += stringResource(R.string.audio_info_format) to format
    if (info.codec.isNotBlank()) fields += stringResource(R.string.audio_info_codec) to info.codec
    if (info.bitDepth > 0) fields += stringResource(R.string.audio_info_bit_depth) to "${info.bitDepth}-bit"
    if (info.sampleRateHz > 0) fields += stringResource(R.string.audio_info_sample_rate) to
        String.format(Locale.US, "%.1f kHz", info.sampleRateHz / 1000f).replace(".0", "")
    if (info.bitrateKbps > 0) fields += stringResource(R.string.audio_info_bitrate) to
        "${if (info.inputDetected) "" else "~"}${info.bitrateKbps} kbps"
    matchRes?.let { fields += stringResource(R.string.audio_info_match) to stringResource(it) }
    fields += stringResource(R.string.audio_sources_quality) to stringResource(audioPreferenceRes(info.qualityPreference))
    info.normalizationGain?.let { gain ->
        val value = if (!info.normalizationRequested) stringResource(R.string.settings_off)
        else if (gain == 1f) "0 dB"
        else String.format(currentLocale, "%+.1f dB", 20 * kotlin.math.log10(gain.toDouble()))
        fields += stringResource(R.string.settings_normalize_volume) to value
    }
    val reason = info.fallbackReason ?: info.resolutionIssue
    if (reason != null) {
        fields += stringResource(R.string.audio_info_reason) to stringResource(audioReasonRes(reason))
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Neutral.container,
        titleContentColor = Neutral.ink,
        textContentColor = Neutral.ink,
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    stringResource(tierRes).uppercase(currentLocale),
                    color = Neutral.accent,
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontFamily = WaveMono,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.2.sp
                    )
                )
                Text(
                    stringResource(R.string.settings_audio_quality),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(R.string.audio_info_source_only), style = MaterialTheme.typography.bodySmall)
                fields.forEach { (label, value) ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(
                            label,
                            modifier = Modifier.weight(0.42f),
                            color = NeutralMuted,
                            style = MaterialTheme.typography.bodySmall
                        )
                        Text(
                            value,
                            modifier = Modifier.weight(0.58f),
                            color = Neutral.ink,
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.done)) }
        }
    )
}
