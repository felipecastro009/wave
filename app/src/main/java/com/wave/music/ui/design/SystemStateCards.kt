package com.wave.music

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/** Reusable offline banner with an explicit icon, semantic tone, copy and action. */
@Composable
internal fun OfflineBannerCard(
    onOpenDownloads: () -> Unit,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(22.dp)
    Row(
        modifier.fillMaxWidth().clip(shape).background(stateWarningSoft)
            .border(1.dp, stateWarning.copy(alpha = .30f), shape)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            Modifier.size(40.dp).clip(CircleShape).background(stateWarning.copy(alpha = .14f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(Icons.Default.CloudOff, null, Modifier.size(20.dp), stateWarning)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                stringResource(R.string.state_offline_title),
                color = stateWarning,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                stringResource(R.string.state_offline_body),
                color = Neutral.ink,
                style = MaterialTheme.typography.bodySmall
            )
        }
        Button(
            onClick = onOpenDownloads,
            modifier = Modifier.heightIn(min = 48.dp),
            shape = CircleShape,
            colors = ButtonDefaults.buttonColors(containerColor = stateWarning, contentColor = Neutral.onAccent),
            contentPadding = PaddingValues(horizontal = 14.dp)
        ) {
            Text(stringResource(R.string.state_open_downloads), maxLines = 1)
        }
    }
}

/** Reusable playback-failure card with explicit retry and optional skip actions. */
@Composable
internal fun TrackUnavailableCard(
    onRetry: () -> Unit,
    onSkip: (() -> Unit)?,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(22.dp)
    Column(
        modifier.fillMaxWidth().clip(shape).background(stateErrorSoft)
            .border(1.dp, stateError.copy(alpha = .30f), shape)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(
                Modifier.size(40.dp).clip(CircleShape).background(stateError.copy(alpha = .14f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Default.Warning, null, Modifier.size(20.dp), stateError)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    stringResource(R.string.state_unavailable),
                    color = stateError,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    stringResource(R.string.state_track_unavailable_body),
                    color = Neutral.ink,
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(
                onClick = onRetry,
                modifier = Modifier.heightIn(min = 48.dp),
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(containerColor = stateError, contentColor = Neutral.onAccent)
            ) {
                Icon(Icons.Default.Refresh, null, Modifier.size(18.dp))
                Text(
                    stringResource(R.string.retry),
                    modifier = Modifier.padding(start = 6.dp),
                    maxLines = 1
                )
            }
            if (onSkip != null) {
                TextButton(onClick = onSkip, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.state_skip), color = Neutral.ink)
                }
            }
        }
    }
}

/** Shimmering catalog placeholder rows reused while a remote list loads. */
@Composable
internal fun CatalogSkeletonList(
    count: Int,
    modifier: Modifier = Modifier
) {
    Column(
        modifier.fillMaxWidth().padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        repeat(count.coerceAtLeast(1)) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 64.dp)
                    .clip(RoundedCornerShape(16.dp)).clickable(enabled = false, onClick = {}),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                ShimmerBox(Modifier.size(56.dp), Neutral, RoundedCornerShape(10.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ShimmerBox(Modifier.fillMaxWidth(.72f).height(14.dp), Neutral, RoundedCornerShape(6.dp))
                    ShimmerBox(Modifier.fillMaxWidth(.44f).height(11.dp), Neutral, RoundedCornerShape(6.dp))
                }
                ShimmerBox(Modifier.width(24.dp).height(24.dp), Neutral, CircleShape)
            }
        }
    }
}
