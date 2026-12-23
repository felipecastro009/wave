package com.wave.music

import android.text.format.Formatter
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

internal enum class DownloadHealthIssue { Healthy, Missing, Corrupt, SizeMismatch }

internal data class DownloadHealthItem(
    val track: Track,
    val fileName: String,
    val expectedBytes: Long,
    val actualBytes: Long,
    val issue: DownloadHealthIssue
) {
    val isHealthy: Boolean get() = issue == DownloadHealthIssue.Healthy
}

internal data class DownloadHealthReport(
    val items: List<DownloadHealthItem>,
    val orphanFiles: List<String> = emptyList(),
    val orphanBytes: Long = 0L
) {
    val broken: List<DownloadHealthItem> get() = items.filterNot(DownloadHealthItem::isHealthy)
    val totalCount: Int get() = items.size
}

@Composable
internal fun DownloadHealthScreen(model: MusicModel, back: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var report by remember { mutableStateOf<DownloadHealthReport?>(null) }
    var scanning by remember { mutableStateOf(true) }
    var scanToken by remember { mutableIntStateOf(0) }
    // Bulk removal is confirmed in Settings; a single row was deleted on one tap of a trash icon,
    // which is the same destructive action with no undo. It now asks the same way.
    var pendingRemoval by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(scanToken) {
        scanning = true
        report = model.auditOfflineDownloads()
        scanning = false
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(Neutral.surface)
            .statusBarsPadding()
    ) {
        ContentTopBar(stringResource(R.string.download_health_title), Neutral, back)
        LazyColumn(
            Modifier.fillMaxSize().navigationBarsPadding(),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            val current = report
            if (scanning || current == null) {
                item("loading") {
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 32.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CircularProgressIndicator(Modifier.size(24.dp), color = Neutral.accent, strokeWidth = 2.5.dp)
                    }
                }
            } else {
                item("summary") {
                    val brokenCount = current.broken.size
                    val shape = RoundedCornerShape(22.dp)
                    val allGood = brokenCount == 0 && current.orphanFiles.isEmpty()
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clip(shape)
                            .background(if (allGood) Neutral.container else Neutral.accent.copy(alpha = .10f))
                            .border(1.dp, if (allGood) Neutral.borderSubtle else Neutral.accent.copy(alpha = .28f), shape)
                            .padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Icon(
                                if (allGood) Icons.Default.CheckCircle else Icons.Default.Warning,
                                null,
                                tint = Neutral.accent
                            )
                            Text(
                                when {
                                    current.totalCount == 0 -> stringResource(R.string.download_health_empty)
                                    brokenCount == 0 -> stringResource(R.string.download_health_summary_ok, current.totalCount)
                                    else -> stringResource(R.string.download_health_summary_issues, brokenCount, current.totalCount)
                                },
                                color = Neutral.ink,
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold)
                            )
                        }
                        if (current.orphanFiles.isNotEmpty()) {
                            val sizeLabel = Formatter.formatShortFileSize(context, current.orphanBytes.coerceAtLeast(0L))
                            Text(
                                "${stringResource(R.string.download_health_orphans, current.orphanFiles.size)} ($sizeLabel)",
                                color = NeutralMuted,
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            FilledTonalButton(
                                onClick = { scanToken++ },
                                shape = CircleShape,
                                modifier = Modifier.heightIn(min = 44.dp)
                            ) {
                                Icon(Icons.Default.Refresh, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.download_health_rescan))
                            }
                            if (current.orphanFiles.isNotEmpty()) {
                                FilledTonalButton(
                                    onClick = {
                                        scope.launch {
                                            model.cleanOrphanDownloadParts()
                                            scanToken++
                                        }
                                    },
                                    shape = CircleShape,
                                    modifier = Modifier.heightIn(min = 44.dp)
                                ) {
                                    Icon(Icons.Default.CleaningServices, null, Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(stringResource(R.string.download_health_clean_orphans))
                                }
                            }
                        }
                        if (brokenCount > 0) {
                            Button(
                                onClick = {
                                    current.broken.forEach { model.removeOfflineDownload(it.track.id) }
                                    scanToken++
                                },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = Neutral.accent,
                                    contentColor = Neutral.onAccent
                                ),
                                shape = CircleShape,
                                modifier = Modifier.heightIn(min = 44.dp)
                            ) {
                                Icon(Icons.Default.Delete, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.download_health_remove_broken))
                            }
                        }
                    }
                }
                items(current.broken, key = { "broken-${it.track.id}" }) { entry ->
                    val issueLabel = when (entry.issue) {
                        DownloadHealthIssue.Missing -> stringResource(R.string.download_health_missing)
                        DownloadHealthIssue.Corrupt -> stringResource(R.string.download_health_corrupt)
                        DownloadHealthIssue.SizeMismatch -> stringResource(R.string.download_health_size_mismatch)
                        DownloadHealthIssue.Healthy -> ""
                    }
                    val shape = RoundedCornerShape(16.dp)
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(shape)
                            .background(Neutral.surfaceLow)
                            .border(1.dp, Neutral.borderSubtle, shape)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        TrackArtwork(entry.track, Neutral, 48.dp)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                entry.track.title,
                                color = Neutral.ink,
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                listOf(entry.track.artistLabel, issueLabel).filter(String::isNotBlank).joinToString(" · "),
                                color = NeutralMuted,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (model.realPlayback) {
                            TextButton(onClick = {
                                model.removeOfflineDownload(entry.track.id)
                                model.downloadTracks(listOf(entry.track))
                                scanToken++
                            }) {
                                Text(stringResource(R.string.download_health_repair))
                            }
                        }
                        IconButton(onClick = { pendingRemoval = entry.track.id }) {
                            Icon(Icons.Default.Delete, stringResource(R.string.remove_download), tint = NeutralMuted)
                        }
                    }
                }
            }
        }
    }
    val removal = pendingRemoval
    if (removal != null) {
        AlertDialog(
            onDismissRequest = { pendingRemoval = null },
            containerColor = Neutral.container,
            titleContentColor = Neutral.ink,
            textContentColor = Neutral.ink,
            title = { Text(stringResource(R.string.remove_download)) },
            text = { Text(stringResource(R.string.settings_remove_downloads_confirm_body)) },
            confirmButton = {
                TextButton(onClick = {
                    pendingRemoval = null
                    model.removeOfflineDownload(removal)
                    scanToken++
                }) { Text(stringResource(R.string.remove_download)) }
            },
            dismissButton = {
                TextButton(onClick = { pendingRemoval = null }) { Text(stringResource(R.string.cancel)) }
            }
        )
    }
}
