package com.wave.music

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Science
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.Update
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/** The one line About keeps: it navigates, and the subtitle carries the updater's state. */
@Composable
internal fun UpdaterSettingsRow(openUpdater: () -> Unit) {
    val prefs by UpdateController.prefs.collectAsStateWithLifecycle()
    val state by UpdateController.state.collectAsStateWithLifecycle()
    val available by UpdateController.availableRelease.collectAsStateWithLifecycle()
    SettingsNavigationRow(
        icon = Icons.Default.SystemUpdate,
        title = stringResource(R.string.updater_title),
        summary = updateStatusLine(
            checking = state is UpdateUiState.Checking,
            available = available,
            state = state,
            lastCheckedLabel = UpdateController.formatLastChecked(prefs.lastCheckedAtMillis)
        ),
        summaryAccent = available != null,
        onClick = openUpdater
    )
}

/**
 * Updates as a page of its own, reached from one row in About, the way audio sources are reached
 * from Playback. The four rows it replaces were loose inside the About card: two switches, a
 * switch and a chevron, with no place that answered "which version am I on, and which channel does
 * this build follow". The channel is read from the installed build and is not a setting — see
 * `UpdateController.followsPrereleases`.
 */
@Composable
internal fun UpdaterScreen(back: () -> Unit) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val prefs by UpdateController.prefs.collectAsStateWithLifecycle()
    val state by UpdateController.state.collectAsStateWithLifecycle()
    val available by UpdateController.availableRelease.collectAsStateWithLifecycle()
    val checking = state is UpdateUiState.Checking
    val lastCheckedLabel = UpdateController.formatLastChecked(prefs.lastCheckedAtMillis)
    val followsPrereleases = UpdateController.followsPrereleases()
    val hasFlow = state !is UpdateUiState.Idle &&
        state !is UpdateUiState.UpToDate &&
        state !is UpdateUiState.Checking

    Column(
        Modifier.fillMaxSize()
            .background(Neutral.surface)
            .statusBarsPadding()
    ) {
        ContentTopBar(stringResource(R.string.updater_title), Neutral, back)
        LazyColumn(
            Modifier.fillMaxSize().navigationBarsPadding(),
            contentPadding = PaddingValues(bottom = 36.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            item("app") {
                SettingsSection(stringResource(R.string.updater_section_app)) {
                    Column {
                        Row(
                            Modifier.fillMaxWidth().padding(SpacingTokens.x16),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x12)
                        ) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(SpacingTokens.x8)) {
                                Text(
                                    "Wave ${BuildConfig.VERSION_NAME}",
                                    color = Neutral.ink,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold
                                )
                                UpdaterStatusPill(
                                    label = stringResource(
                                        if (followsPrereleases) R.string.updater_channel_beta
                                        else R.string.updater_channel_stable
                                    ),
                                    icon = if (followsPrereleases) Icons.Default.Science else Icons.Default.VerifiedUser,
                                    bg = Neutral.accentSoft,
                                    fg = Neutral.accentText
                                )
                                Text(
                                    stringResource(
                                        if (followsPrereleases) R.string.updater_channel_beta_note
                                        else R.string.updater_channel_stable_note
                                    ),
                                    color = NeutralMuted,
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                            if (checking) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(20.dp),
                                    strokeWidth = 2.dp,
                                    color = Neutral.accent
                                )
                            }
                        }
                        SettingsDivider()
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = SpacingTokens.x16, vertical = SpacingTokens.x6),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x12)
                        ) {
                            TextButton(
                                onClick = {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    // The page draws the result inline, so a check never throws a
                                    // sheet on top of the page that asked for it.
                                    UpdateController.checkNow(context, openSheetOnAvailable = false)
                                },
                                enabled = !checking
                            ) {
                                Text(stringResource(R.string.settings_check_updates))
                            }
                            Spacer(Modifier.weight(1f))
                            Text(
                                if (checking) stringResource(R.string.settings_updates_checking)
                                else lastCheckedLabel?.let { stringResource(R.string.updater_last_checked, it) }
                                    ?: stringResource(R.string.settings_updates_latest),
                                color = if (available != null) Neutral.accent else NeutralMuted,
                                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum")
                            )
                        }
                    }
                }
            }
            if (hasFlow) {
                item("flow") {
                    Column(
                        Modifier.fillMaxWidth()
                            .padding(horizontal = 16.dp)
                            .clip(RoundedCornerShape(22.dp))
                            .background(Neutral.container)
                            .border(1.dp, Neutral.borderSubtle, RoundedCornerShape(22.dp))
                            .padding(SpacingTokens.x16),
                        verticalArrangement = Arrangement.spacedBy(SpacingTokens.x14)
                    ) {
                        UpdateStateBody(
                            state = state,
                            context = context,
                            onDismiss = { UpdateController.clearTransientState() }
                        )
                    }
                }
            }
            item("automatic") {
                SettingsSection(stringResource(R.string.updater_section_automatic)) {
                    Column {
                        SettingsToggleRow(
                            title = stringResource(R.string.updater_auto_check_title),
                            subtitle = stringResource(R.string.updater_auto_check_desc),
                            checked = prefs.autoCheckEnabled,
                            icon = Icons.Default.Update,
                            onCheckedChange = { UpdateController.setAutoCheckEnabled(context, it) }
                        )
                        SettingsDivider()
                        SettingsToggleRow(
                            title = stringResource(R.string.updater_wifi_only_title),
                            subtitle = stringResource(R.string.updater_wifi_only_desc),
                            checked = prefs.wifiOnly,
                            icon = Icons.Default.Wifi,
                            onCheckedChange = { UpdateController.setWifiOnly(context, it) }
                        )
                    }
                }
            }
        }
    }
}
