package com.wave.music

import android.text.format.DateUtils
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch

@Composable
private fun syncPhaseLabel(phase: SyncPhase): String {
    return when (phase) {
        SyncPhase.SYNCED -> stringResource(R.string.sync_status_synced)
        SyncPhase.SYNCING -> stringResource(R.string.sync_status_syncing)
        SyncPhase.WAITING_CONNECTION -> stringResource(R.string.sync_status_waiting)
        SyncPhase.PENDING -> stringResource(R.string.sync_status_pending)
        SyncPhase.SESSION_EXPIRED -> stringResource(R.string.sync_status_expired)
        SyncPhase.REAUTH_REQUIRED -> stringResource(R.string.sync_status_reauth_required)
        SyncPhase.PARTIAL_FAILURE -> stringResource(R.string.sync_status_partial)
        SyncPhase.CONFLICT -> stringResource(R.string.sync_status_conflict)
    }
}

/** A disabled schedule does not erase an expired account or a partial failure requiring action. */
@Composable
internal fun syncSettingsStatusLabel(autoEnabled: Boolean, phase: SyncPhase?): String {
    val actionable = phase in setOf(SyncPhase.SESSION_EXPIRED, SyncPhase.REAUTH_REQUIRED, SyncPhase.PARTIAL_FAILURE)
    return if (!autoEnabled && !actionable) stringResource(R.string.sync_status_paused)
    else syncPhaseLabel(phase ?: SyncPhase.WAITING_CONNECTION)
}

@Composable
internal fun SyncSettingsCard(model: MusicModel, index: String) {
    SettingsSection(stringResource(R.string.settings_sync)) {
        SyncSettingsContent(model)
    }
}

@Composable
internal fun SyncSettingsContent(model: MusicModel, signedIn: Boolean = true) {
    val status by model.syncStatus.collectAsStateWithLifecycle()
    val autoSyncEnabled by model.syncAutoEnabled.collectAsStateWithLifecycle()
    val historyEnabled by model.syncHistoryEnabled.collectAsStateWithLifecycle()
    val conflicts by model.syncConflicts.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val exportedText = stringResource(R.string.sync_backup_exported)
    val errorText = stringResource(R.string.ai_error_generic)
    val restoredText = stringResource(R.string.sync_backup_restored)
    val invalidText = stringResource(R.string.sync_backup_invalid)
    var preview by remember { mutableStateOf<BackupData?>(null) }
    var backupError by remember { mutableStateOf(false) }
    var conflict by remember { mutableStateOf<PlaylistSyncRow?>(null) }
    val lastSuccess = status?.lastSuccessAtMs ?: 0L
    val pending = status?.pending ?: 0
    val phaseLabel = syncSettingsStatusLabel(autoSyncEnabled, status?.phase)
    val showRetry = status?.phase == SyncPhase.PARTIAL_FAILURE || status?.phase == SyncPhase.SESSION_EXPIRED

    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) scope.launch {
            val ok = model.exportBackup(uri)
            Toast.makeText(
                context,
                if (ok) exportedText else errorText,
                Toast.LENGTH_SHORT
            ).show()
        }
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val result = model.previewBackup(uri)
            val data = result.getOrNull()
            if (data == null) backupError = true else preview = data
        }
    }
    Column {
        if (signedIn) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                SettingsIconBadge(Icons.Default.Sync)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        phaseLabel,
                        color = Neutral.ink,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Medium
                    )
                    if (pending > 0) {
                        Text(
                            "${stringResource(R.string.sync_pending_changes)} · $pending",
                            color = NeutralMuted,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    if (lastSuccess > 0L) {
                        val relative = remember(lastSuccess) {
                            DateUtils.getRelativeTimeSpanString(lastSuccess, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString()
                        }
                        Text(
                            "${stringResource(R.string.sync_last_success)} · $relative",
                            color = NeutralMuted,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }
            SettingsDivider()
            SettingsToggleRow(
                title = stringResource(R.string.onboarding_sync_auto),
                subtitle = stringResource(R.string.onboarding_sync_auto_desc),
                checked = autoSyncEnabled,
                onCheckedChange = { model.setSyncAutoEnabled(it) }
            )
            SettingsDivider()
            SettingsToggleRow(
                title = stringResource(R.string.sync_history_title),
                subtitle = stringResource(R.string.sync_history_desc),
                checked = historyEnabled && autoSyncEnabled,
                enabled = autoSyncEnabled,
                onCheckedChange = { model.setSyncHistoryEnabled(it) }
            )
            if (showRetry) {
                SettingsDivider()
                TextButton(
                    onClick = { model.syncNow() },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                ) { Text(stringResource(R.string.sync_retry)) }
            }
        } else {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                SettingsIconBadge(Icons.Default.CloudOff)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        stringResource(R.string.ytm_signed_out),
                        color = Neutral.ink,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        stringResource(R.string.sync_backup_local_title),
                        color = NeutralMuted,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }
        SettingsDivider()
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                stringResource(R.string.sync_backup_local_title),
                color = Neutral.ink,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Medium
            )
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val stacked = maxWidth < 260.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
                if (stacked) {
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilledTonalButton(
                            onClick = { exportLauncher.launch("wave-backup.json") },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        ) { Text(stringResource(R.string.sync_backup_export), maxLines = 2) }
                        FilledTonalButton(
                            onClick = { importLauncher.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        ) { Text(stringResource(R.string.sync_backup_import), maxLines = 2) }
                    }
                } else {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(
                            onClick = { exportLauncher.launch("wave-backup.json") },
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                        ) { Text(stringResource(R.string.sync_backup_export), maxLines = 2) }
                        FilledTonalButton(
                            onClick = { importLauncher.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) },
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                        ) { Text(stringResource(R.string.sync_backup_import), maxLines = 2) }
                    }
                }
            }
            Text(
                stringResource(R.string.sync_backup_desc),
                color = NeutralMuted,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 2.dp, vertical = 2.dp)
            )
        }
        if (signedIn && conflicts.isNotEmpty()) {
            SettingsDivider()
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    "${stringResource(R.string.sync_status_conflict)} · ${conflicts.size}",
                    color = Neutral.ink,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f)
                )
                TextButton(
                    onClick = { conflict = conflicts.first() },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) { Text(stringResource(R.string.sync_conflict_resolve)) }
            }
        }
    }

    preview?.let { data ->
        AlertDialog(
            onDismissRequest = { preview = null },
            title = { Text(stringResource(R.string.sync_backup_preview)) },
            text = {
                Text(
                    "${data.favorites.size} ${stringResource(R.string.favorites)} · " +
                        "${data.playlists.size} ${stringResource(R.string.playlists)}"
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val restore = data
                    preview = null
                    scope.launch {
                        val ok = model.restoreBackup(restore)
                        Toast.makeText(
                            context,
                            if (ok) restoredText else invalidText,
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }) { Text(stringResource(R.string.sync_backup_restore)) }
            },
            dismissButton = {
                TextButton(onClick = { preview = null }) { Text(stringResource(R.string.cancel)) }
            }
        )
    }
    if (backupError) {
        AlertDialog(
            onDismissRequest = { backupError = false },
            title = { Text(stringResource(R.string.sync_backup_title)) },
            text = { Text(stringResource(R.string.sync_backup_invalid)) },
            confirmButton = {
                TextButton(onClick = { backupError = false }) { Text(stringResource(R.string.back)) }
            }
        )
    }
    conflict?.let { row ->
        SyncConflictDialog(row.localPlaylistId, model) { conflict = null }
    }
}

@Composable
internal fun SyncConflictDialog(playlistId: Long, model: MusicModel, onDismiss: () -> Unit) {
    // Which playlist is being decided used to be invisible: the screen offered three answers about
    // "this playlist" without ever naming it, and the entry point picks the first conflict.
    val playlists by model.playlists.collectAsStateWithLifecycle()
    val name = playlists.firstOrNull { it.id == playlistId }?.name
    // The yardstick of the question as it was shown. Handed back with the answer, so an answer that
    // arrives after the account moved is recognised as an answer to a question nobody is asking.
    var askedReference by remember(playlistId) { mutableStateOf<String?>(null) }
    var referenceLoaded by remember(playlistId) { mutableStateOf(false) }
    LaunchedEffect(playlistId) {
        askedReference = model.pendingConflictReference(playlistId)
        referenceLoaded = true
    }
    // An answer is only worth taking once the question it answers has been read. The buttons used to
    // be live immediately, so a fast tap sent "no reference" and the engine — correctly — discarded a
    // real answer.
    val canAnswer = referenceLoaded && askedReference != null
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.sync_status_conflict)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (name != null) {
                    Text(
                        name,
                        color = Neutral.ink,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        // A long name must not push the three answers out of the dialog.
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Text(stringResource(R.string.sync_conflict_desc))
                TextButton(
                    onClick = { model.resolvePlaylistConflict(playlistId, "local", askedReference); onDismiss() },
                    enabled = canAnswer,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) { Text(stringResource(R.string.sync_conflict_local)) }
                TextButton(
                    onClick = { model.resolvePlaylistConflict(playlistId, "remote", askedReference); onDismiss() },
                    enabled = canAnswer,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) { Text(stringResource(R.string.sync_conflict_remote)) }
                TextButton(
                    onClick = { model.resolvePlaylistConflict(playlistId, "both", askedReference); onDismiss() },
                    enabled = canAnswer,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) { Text(stringResource(R.string.sync_conflict_both)) }
                // The question can be gone while the mark that raised it stays: an answer taken
                // while the network was down, or a process death between deleting the reference and
                // clearing the mark. Three disabled answers and a Cancel was a dead end — the
                // playlist stayed marked and the dialog came back forever. Retrying re-evaluates the
                // account and asks again if it still disagrees.
                if (referenceLoaded && !canAnswer) {
                    TextButton(
                        onClick = { model.retryPlaylistSync(playlistId); onDismiss() },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) { Text(stringResource(R.string.sync_retry)) }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        }
    )
}

@Composable
internal fun SyncPreviewHost(model: MusicModel) {
    val signedIn = model.ytmSession?.signedIn?.collectAsStateWithLifecycle()?.value == true
    val decisionMade by model.syncAutoDecisionMade.collectAsStateWithLifecycle()
    val localFavorites by model.localFavoriteIds.collectAsStateWithLifecycle()
    val localPlaylists by model.playlists.collectAsStateWithLifecycle()
    if (!signedIn || decisionMade || model.currentSyncAutoDecision() != null) return

    val localLiked = localFavorites.count { it.startsWith("track:") }
    val localAlbums = localFavorites.count { it.startsWith("album:") }
    val localArtists = localFavorites.count { it.startsWith("artist:") }
    if (localPlaylists.isEmpty() && localLiked + localAlbums + localArtists == 0) return

    fun keepLocal() {
        model.setSyncPreferences(autoEnabled = false, historyEnabled = model.syncHistoryEnabled.value)
        model.markSyncPreviewSeen()
    }

    AlertDialog(
        onDismissRequest = { keepLocal() },
        title = { Text(stringResource(R.string.sync_preview_ready_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (localPlaylists.isNotEmpty()) {
                    Text("${localPlaylists.size} ${stringResource(R.string.playlists)}")
                }
                if (localLiked > 0) Text("$localLiked ${stringResource(R.string.liked)}")
                if (localAlbums > 0) Text("$localAlbums ${stringResource(R.string.albums)}")
                if (localArtists > 0) Text("$localArtists ${stringResource(R.string.artists)}")
                if (localPlaylists.isNotEmpty()) {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(max = 180.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        localPlaylists.forEach { playlist ->
                            Text(
                                "· ${playlist.name}",
                                style = MaterialTheme.typography.bodySmall,
                                color = Neutral.ink,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
                Text(
                    stringResource(R.string.sync_preview_local_preserved),
                    style = MaterialTheme.typography.bodySmall,
                    color = NeutralMuted,
                    modifier = Modifier.padding(top = 6.dp)
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                model.setSyncPreferences(autoEnabled = true, historyEnabled = model.syncHistoryEnabled.value)
                model.markSyncPreviewSeen()
            }) { Text(stringResource(R.string.sync_preview_activate)) }
        },
        dismissButton = {
            TextButton(onClick = { keepLocal() }) {
                Text(stringResource(R.string.sync_preview_keep_local))
            }
        }
    )
}
