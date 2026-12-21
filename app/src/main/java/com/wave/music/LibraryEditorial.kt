package com.wave.music

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal object LibraryLayoutTokens {
    val gutter = 24.dp
    val sectionGap = 16.dp
    val relatedGap = 8.dp
    val actionHeight = 48.dp
}

@Composable
private fun LibraryAddPill(compact: Boolean, onClick: () -> Unit) {
    val haptics = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    val description = stringResource(R.string.create_or_import_playlist)
    val label = stringResource(R.string.library_new)
    val tone = LocalScreenTones.current
    val shape = CircleShape
    Row(
        Modifier
            .heightIn(min = LibraryLayoutTokens.actionHeight)
            .then(if (compact) Modifier.width(48.dp) else Modifier)
            .tactilePress(interaction, .96f)
            .clip(shape)
            .background(tone.accent)
            .border(0.75.dp, tone.accent.copy(alpha = .24f), shape)
            .clickable(interactionSource = interaction, indication = ripple(), role = Role.Button) {
                haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                onClick()
            }
            .semantics { contentDescription = description }
            .padding(horizontal = if (compact) 0.dp else 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = if (compact) Arrangement.Center else Arrangement.spacedBy(6.dp)
    ) {
        Icon(Icons.Default.Add, null, Modifier.size(20.dp), tone.onAccent)
        if (!compact) {
            Text(
                label,
                color = tone.onAccent,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
internal fun LibraryEditorialHeader(
    query: String,
    onQuery: (String) -> Unit,
    onDone: () -> Unit,
    onAdd: () -> Unit
) {
    Column(
        Modifier.fillMaxWidth().padding(
            start = LibraryLayoutTokens.gutter, end = LibraryLayoutTokens.gutter,
            top = LibraryLayoutTokens.sectionGap
        ),
        verticalArrangement = Arrangement.spacedBy(LibraryLayoutTokens.sectionGap)
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val compact = maxWidth < 300.dp || LocalDensity.current.fontScale >= 1.5f
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    stringResource(R.string.nav_library),
                    color = Neutral.ink,
                    style = MaterialTheme.typography.headlineLarge.copy(
                        fontSize = 30.sp, lineHeight = 34.sp,
                        fontWeight = FontWeight.Bold, letterSpacing = (-.5).sp
                    ),
                    modifier = Modifier.weight(1f).semantics { heading() }
                )
                LibraryAddPill(compact = compact, onClick = onAdd)
            }
        }
        val label = stringResource(R.string.search_in_library)
        StudioSearchField(
            value = query, onValueChange = onQuery, hint = label, onSearch = onDone,
            modifier = Modifier.semantics { contentDescription = label }, useOuterInsets = false,
            backgroundColor = Neutral.surfaceLow
        )
    }
}

@Composable
internal fun LibraryDownloadsShortcut(
    onDownloads: () -> Unit,
    count: Int = 0,
    offlineSizeLabel: String = "",
    modifier: Modifier = Modifier,
    compact: Boolean = false
) {
    val interaction = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(22.dp)
    val tone = LocalScreenTones.current
    val subtitle = if (count > 0) {
        pluralStringResource(R.plurals.library_downloads_summary, count, count, offlineSizeLabel)
    } else {
        stringResource(R.string.audio_sources_downloads_empty)
    }
    Box(modifier.fillMaxWidth().then(
        if (compact) Modifier else Modifier.padding(
            horizontal = LibraryLayoutTokens.gutter, vertical = LibraryLayoutTokens.relatedGap
        )
    )) {
        Column(
            Modifier.fillMaxWidth().heightIn(min = if (compact) 116.dp else 64.dp)
                .tactilePress(interaction, .98f)
                .clip(shape)
                .background(Neutral.surfaceLow)
                .border(1.dp, Neutral.borderSubtle, shape)
                .clickable(interactionSource = interaction, indication = ripple(), role = Role.Button) {
                    onDownloads()
                }
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(tone.accentSoft),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(StrokeIcons.DownloadDone, null, Modifier.size(20.dp), tone.accentText)
                }
                Spacer(Modifier.weight(1f))
                SettingsChevron(NeutralMuted)
            }
            Text(
                stringResource(R.string.downloads),
                color = Neutral.ink,
                style = MaterialTheme.typography.titleMedium.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                subtitle,
                color = NeutralMuted,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
internal fun LibraryEditorialCollectionBar(
    count: Int, loading: Boolean, searching: Boolean, alphabetical: Boolean, onSort: () -> Unit
) {
    val accent = LocalScreenAccent.current
    val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = LibraryLayoutTokens.gutter)) {
        val title = stringResource(if (searching) R.string.saved_items else R.string.studio_eyebrow_library)
        val sorting = stringResource(if (alphabetical) R.string.sort_alphabetical else R.string.sort_catalog)
        val countLabel = if (loading) null else pluralStringResource(R.plurals.library_item_count, count, count)
        val stack = maxWidth < 288.dp * fontScale
        val heading: @Composable (Modifier) -> Unit = { modifier ->
            Row(
                modifier.heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Text(title, style = MaterialTheme.typography.labelLarge, color = Neutral.ink,
                        fontWeight = FontWeight.SemiBold, modifier = Modifier.semantics { heading() })
                    if (countLabel != null) Text(countLabel, style = MaterialTheme.typography.bodySmall, color = NeutralMuted)
                }
            }
        }
        val sortButton: @Composable () -> Unit = {
            // Preserve the actual provider/local group order; do not label it as a merged chronological sort.
            TextButton(
                onClick = onSort,
                modifier = Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp),
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
                colors = ButtonDefaults.textButtonColors(contentColor = accentText(accent, Neutral.surface, Neutral.ink))
            ) {
                Icon(Icons.AutoMirrored.Filled.Sort, null, Modifier.size(17.dp))
                Spacer(Modifier.width(5.dp))
                Text(sorting, style = MaterialTheme.typography.labelMedium, maxLines = 2)
            }
        }
        Column {
            if (stack) {
                Column(Modifier.fillMaxWidth()) {
                    heading(Modifier.fillMaxWidth())
                    sortButton()
                }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    heading(Modifier.weight(1f).padding(end = 4.dp))
                    sortButton()
                }
            }
            HorizontalDivider(color = Neutral.ink.copy(alpha = .12f))
        }
    }
}

@Composable
internal fun LibraryLikedShortcut(subtitle: String, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val tone = LocalScreenTones.current
    val shape = RoundedCornerShape(22.dp)
    Row(
        Modifier.fillMaxWidth().padding(
            horizontal = LibraryLayoutTokens.gutter, vertical = LibraryLayoutTokens.relatedGap
        ).heightIn(min = 72.dp)
            .tactilePress(interaction, .98f)
            .clip(shape)
            .background(Neutral.surfaceLow)
            .border(1.dp, Neutral.borderSubtle, shape)
            .clickable(interactionSource = interaction, indication = ripple(), role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            Modifier.size(48.dp).clip(RoundedCornerShape(12.dp)).background(tone.accent),
            contentAlignment = Alignment.Center
        ) {
            Icon(Icons.Default.Favorite, null, Modifier.size(24.dp), tone.onAccent)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                stringResource(R.string.liked),
                color = Neutral.ink,
                style = MaterialTheme.typography.titleMedium.copy(fontSize = 16.sp, fontWeight = FontWeight.SemiBold),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                subtitle,
                color = NeutralMuted,
                style = MaterialTheme.typography.bodySmall
            )
        }
        SettingsChevron(NeutralMuted)
    }
}

@Composable
internal fun LibraryLocalFilesShortcut(onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val interaction = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(22.dp)
    val tone = LocalScreenTones.current
    Column(
        modifier.fillMaxWidth().heightIn(min = 116.dp)
            .tactilePress(interaction, .98f)
            .clip(shape)
            .background(Neutral.surfaceLow)
            .border(1.dp, Neutral.borderSubtle, shape)
            .clickable(interactionSource = interaction, indication = ripple(), role = Role.Button, onClick = onOpen)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(tone.accentSoft),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Default.Folder, null, Modifier.size(20.dp), tone.accentText)
            }
            Spacer(Modifier.weight(1f))
            SettingsChevron(NeutralMuted)
        }
        Text(
            stringResource(R.string.local_files_title),
            color = Neutral.ink,
            style = MaterialTheme.typography.titleMedium.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            stringResource(R.string.library_local_formats),
            color = NeutralMuted,
            style = MaterialTheme.typography.bodySmall,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis
        )
    }
}
