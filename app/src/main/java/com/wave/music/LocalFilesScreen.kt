package com.wave.music

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/**
 * Local audio browser for FLAC/WAV/ALAC/MP3 files exposed by MediaStore. The files never leave
 * the device; the screen only asks for the narrow audio read permission and scans on demand.
 */
@Composable
internal fun LocalFilesScreen(model: MusicModel, back: () -> Unit) {
    val context = LocalContext.current
    val permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE
    var granted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED)
    }
    var requestedOnce by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        granted = allowed
        if (allowed) model.scanLocalAudio()
    }
    val tracks by model.localTracks.collectAsStateWithLifecycle()
    val scanning by model.localScanning.collectAsStateWithLifecycle()

    LaunchedEffect(granted) {
        if (granted && !requestedOnce) {
            requestedOnce = true
            model.scanLocalAudio()
        }
    }

    Column(
        Modifier.fillMaxSize()
            .background(Neutral.surface)
            .statusBarsPadding()
    ) {
        ContentTopBar(
            stringResource(R.string.local_files_title),
            Neutral,
            back,
            actions = {
                if (granted) {
                    IconButton(
                        onClick = { model.scanLocalAudio() },
                        enabled = !scanning,
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            Icons.Default.Refresh,
                            contentDescription = stringResource(R.string.local_files_scan_again),
                            tint = if (scanning) NeutralMuted else Neutral.ink
                        )
                    }
                }
            }
        )
        when {
            !granted -> LocalFilesPermission(
                onAllow = { launcher.launch(permission) }
            )
            scanning -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    stringResource(R.string.local_files_scanning),
                    color = NeutralMuted,
                    style = MaterialTheme.typography.bodyLarge
                )
            }
            tracks.isEmpty() -> Column(
                Modifier.fillMaxSize().padding(horizontal = 28.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Icon(Icons.Default.MusicNote, null, Modifier.size(42.dp), NeutralMuted)
                Spacer(Modifier.height(14.dp))
                Text(
                    stringResource(R.string.local_files_empty),
                    color = Neutral.ink,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(Modifier.height(16.dp))
                Button(onClick = { model.scanLocalAudio() }) {
                    Icon(Icons.Default.Refresh, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.local_files_scan_again))
                }
            }
            else -> LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 140.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                items(tracks, key = { it.id }) { track ->
                    Row(
                        Modifier.fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .clickable { model.play(tracks, track) }
                            .padding(horizontal = 10.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(
                            Modifier.size(48.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(Neutral.container),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Default.MusicNote, null, Modifier.size(24.dp), Neutral.accent)
                        }
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                track.title,
                                color = Neutral.ink,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Medium,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                listOf(track.artistLabel, track.record.name)
                                    .filter(String::isNotBlank)
                                    .joinToString(" · "),
                                color = NeutralMuted,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Text(
                            track.durationLabel,
                            color = NeutralMuted,
                            style = MaterialTheme.typography.labelMedium
                        )
                        IconButton(
                            onClick = { model.play(tracks, track) },
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(
                                Icons.Default.PlayArrow,
                                stringResource(R.string.play),
                                Modifier.size(26.dp),
                                Neutral.accent
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LocalFilesPermission(onAllow: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(horizontal = 28.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(Icons.Default.MusicNote, null, Modifier.size(42.dp), NeutralMuted)
        Spacer(Modifier.height(14.dp))
        Text(
            stringResource(R.string.local_files_permission_title),
            color = Neutral.ink,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold
        )
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(R.string.local_files_permission_body),
            color = NeutralMuted,
            style = MaterialTheme.typography.bodyMedium
        )
        Spacer(Modifier.height(18.dp))
        Button(onClick = onAllow) {
            Text(stringResource(R.string.local_files_allow))
        }
    }
}
