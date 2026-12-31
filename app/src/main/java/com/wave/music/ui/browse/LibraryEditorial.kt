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
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal object LibraryLayoutTokens {
    val gutter = 24.dp
    val sectionGap = 16.dp
    /** Breathing room between distinct sections in the Biblioteca "Tudo" hub. */
    val hubSectionGap = 24.dp
    val relatedGap = 8.dp
    val actionHeight = 48.dp
    /** One shortcut action is one bar; the family keeps a single height at every font scale. */
    val shortcutHeight = 72.dp
    /** Icon tile of the shortcut bars, shared by Curtidas, Downloads and Arquivos locais. */
    val shortcutIcon = 44.dp
    /** One folder card minimum height in the 2-column grid. */
    val folderRow = 68.dp
    /** Sub-header of a collection group inside Seu acervo; 28 dp at every font scale. */
    val groupHeader = 28.dp
}

/**
 * The single action of a section header, shared by Pastas and Seu acervo.
 *
 * Pastas used a 34 dp pill and Seu acervo a 48 dp text button, so the same kind of secondary action
 * read as two different weights — and the pill was under the 48 dp touch minimum. One height, one
 * colour, one optional icon slot.
 */
@Composable
internal fun LibrarySectionAction(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null
) {
    val accent = LocalScreenAccent.current
    TextButton(
        onClick = onClick,
        modifier = modifier
            .heightIn(min = LibraryLayoutTokens.actionHeight)
            .widthIn(min = LibraryLayoutTokens.actionHeight),
        contentPadding = PaddingValues(horizontal = SpacingTokens.x6, vertical = SpacingTokens.x4),
        colors = ButtonDefaults.textButtonColors(contentColor = accentText(accent, Neutral.surface, Neutral.ink))
    ) {
        if (icon != null) {
            Icon(icon, null, Modifier.size(17.dp))
            Spacer(Modifier.width(SpacingTokens.x6))
        }
        Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 2)
    }
}

/**
 * Type sub-header of Seu acervo.
 *
 * Shown only while the "Tudo" chip is active. With a type chip selected the chip already says the
 * type, and repeating it in the list would be a second control for the same information.
 */
@Composable
internal fun LibraryGroupHeader(title: String, count: Int, modifier: Modifier = Modifier) {
    Row(
        modifier
            .fillMaxWidth()
            .height(LibraryLayoutTokens.groupHeader)
            .padding(horizontal = LibraryLayoutTokens.gutter),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x8)
    ) {
        Text(
            title.uppercase(),
            color = Neutral.ink.copy(alpha = .72f),
            style = MaterialTheme.typography.labelLarge.copy(letterSpacing = .9.sp),
            fontWeight = FontWeight.Bold,
            modifier = Modifier.semantics { heading() }
        )
        Text(count.toString(), color = NeutralMuted, style = MaterialTheme.typography.bodySmall)
    }
}

/**
 * Single header of a Biblioteca hub shelf: section title, optional count and optional "See all".
 */
@Composable
internal fun LibraryHubSectionHeader(
    title: String,
    count: Int? = null,
    onSeeAll: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val accent = LocalScreenAccent.current
    Row(
        modifier
            .fillMaxWidth()
            .padding(start = LibraryLayoutTokens.gutter, end = LibraryLayoutTokens.gutter, top = LibraryLayoutTokens.hubSectionGap)
            .heightIn(min = 36.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x8)
    ) {
        Row(
            Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x8)
        ) {
            Text(
                title,
                color = Neutral.ink,
                style = MaterialTheme.typography.titleMedium.copy(
                    fontSize = 19.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-.2).sp
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { heading() }
            )
            if (count != null && count > 0) {
                Text(
                    count.toString(),
                    color = NeutralMuted,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium)
                )
            }
        }
        if (onSeeAll != null) {
            TextButton(
                onClick = onSeeAll,
                modifier = Modifier.heightIn(min = LibraryLayoutTokens.actionHeight),
                contentPadding = PaddingValues(horizontal = SpacingTokens.x6, vertical = SpacingTokens.x4),
                colors = ButtonDefaults.textButtonColors(contentColor = accentText(accent, Neutral.surface, Neutral.ink))
            ) {
                Text(stringResource(R.string.see_all), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, Modifier.size(18.dp))
            }
        }
    }
}

/**
 * Filter-chip header matching the Hub "Tudo" typography and spacing.
 */
@Composable
internal fun LibraryHubFilterHeader(
    title: String,
    count: Int?,
    alphabetical: Boolean,
    onSort: () -> Unit,
    modifier: Modifier = Modifier
) {
    val sorting = stringResource(if (alphabetical) R.string.sort_alphabetical else R.string.sort_catalog)
    Row(
        modifier
            .fillMaxWidth()
            .padding(start = LibraryLayoutTokens.gutter, end = LibraryLayoutTokens.gutter, top = LibraryLayoutTokens.hubSectionGap)
            .heightIn(min = 36.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x8)
    ) {
        Row(
            Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x8)
        ) {
            Text(
                title,
                color = Neutral.ink,
                style = MaterialTheme.typography.titleMedium.copy(
                    fontSize = 19.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-.2).sp
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { heading() }
            )
            if (count != null && count > 0) {
                Text(
                    count.toString(),
                    color = NeutralMuted,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium)
                )
            }
        }
        LibrarySectionAction(label = sorting, onClick = onSort, icon = Icons.AutoMirrored.Filled.Sort)
    }
}

@Composable
internal fun LibraryHubArtistCard(
    name: String,
    art: ArtKey,
    artworkUrl: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null
) {
    val interaction = remember { MutableInteractionSource() }
    val tone = LocalScreenTones.current
    Column(
        modifier
            .width(84.dp)
            .tactilePress(interaction, .96f)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(SpacingTokens.x6)
    ) {
        if (!artworkUrl.isNullOrBlank()) {
            PlaybackArtwork(art, Modifier.size(72.dp), 36.dp, FloatingTokens.missingArtwork, artworkUrl)
        } else {
            val initials = remember(name) {
                name.trim().split(Regex("\\s+")).filter { it.isNotBlank() }.take(2)
                    .joinToString("") { it.first().uppercase() }.ifBlank { "?" }
            }
            Box(
                Modifier.size(72.dp).clip(CircleShape).background(tone.accentSoft),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    initials,
                    color = tone.accentText,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                )
            }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(
                name,
                color = Neutral.ink,
                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                textAlign = TextAlign.Center,
                maxLines = if (subtitle != null) 1 else 2,
                overflow = TextOverflow.Ellipsis
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    subtitle,
                    color = NeutralMuted,
                    style = MaterialTheme.typography.labelSmall,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
internal fun LibraryHubAlbumCard(
    title: String,
    artist: String,
    art: ArtKey,
    artworkUrl: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val interaction = remember { MutableInteractionSource() }
    Column(
        modifier
            .width(136.dp)
            .tactilePress(interaction, .97f)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick),
        verticalArrangement = Arrangement.spacedBy(SpacingTokens.x6)
    ) {
        PlaybackArtwork(art, Modifier.size(136.dp), SpacingTokens.x14, FloatingTokens.missingArtwork, artworkUrl)
        Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(
                title,
                color = Neutral.ink,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (artist.isNotBlank()) {
                Text(
                    artist,
                    color = NeutralMuted,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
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

/**
 * One shortcut action is one bar: icon tile, title, subtitle and chevron on a single row.
 *
 * The three Library shortcuts share this shape at every font scale. Before, Curtidas was a
 * bar and Downloads/Arquivos locais were a two-column pair that only became this same stacked
 * shape at 1.5x, so the composition had two forms depending on the font scale.
 */
@Composable
private fun LibraryShortcutBar(
    title: String,
    subtitle: String,
    icon: @Composable () -> Unit,
    iconSolid: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val interaction = remember { MutableInteractionSource() }
    val tone = LocalScreenTones.current
    val shape = RoundedCornerShape(RadiusTokens.cardRow)
    Row(
        modifier.fillMaxWidth()
            .heightIn(min = LibraryLayoutTokens.shortcutHeight)
            .tactilePress(interaction, .98f)
            .clip(shape)
            .background(Neutral.surfaceLow)
            .clickable(interactionSource = interaction, indication = ripple(), role = Role.Button, onClick = onClick)
            .padding(horizontal = SpacingTokens.x14, vertical = SpacingTokens.x12),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x12)
    ) {
        Box(
            Modifier.size(LibraryLayoutTokens.shortcutIcon)
                .clip(RoundedCornerShape(RadiusTokens.iconTile))
                .background(if (iconSolid) tone.accent else tone.accentSoft),
            contentAlignment = Alignment.Center
        ) { icon() }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(SpacingTokens.x4)) {
            Text(
                title,
                color = Neutral.ink,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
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
        SettingsChevron(NeutralMuted)
    }
}

@Composable
internal fun LibraryDownloadsShortcut(
    onDownloads: () -> Unit,
    count: Int = 0,
    offlineSizeLabel: String = "",
    modifier: Modifier = Modifier
) {
    val tone = LocalScreenTones.current
    val subtitle = if (count > 0) {
        pluralStringResource(R.plurals.library_downloads_summary, count, count, offlineSizeLabel)
    } else {
        stringResource(R.string.audio_sources_downloads_empty)
    }
    LibraryShortcutBar(
        title = stringResource(R.string.downloads),
        subtitle = subtitle,
        icon = { Icon(StrokeIcons.DownloadDone, null, Modifier.size(20.dp), tone.accentText) },
        iconSolid = false,
        onClick = onDownloads,
        modifier = modifier
    )
}

@Composable
internal fun LibraryEditorialCollectionBar(
    count: Int, loading: Boolean, searching: Boolean, alphabetical: Boolean, onSort: () -> Unit
) {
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
            LibrarySectionAction(label = sorting, onClick = onSort, icon = Icons.AutoMirrored.Filled.Sort)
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
internal fun LibraryLikedShortcut(subtitle: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val tone = LocalScreenTones.current
    LibraryShortcutBar(
        title = stringResource(R.string.liked),
        subtitle = subtitle,
        icon = { Icon(Icons.Default.Favorite, null, Modifier.size(22.dp), tone.onAccent) },
        iconSolid = true,
        onClick = onClick,
        modifier = modifier
    )
}

@Composable
internal fun LibraryLocalFilesShortcut(onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val tone = LocalScreenTones.current
    LibraryShortcutBar(
        title = stringResource(R.string.local_files_title),
        subtitle = stringResource(R.string.library_local_formats),
        icon = { Icon(Icons.Default.Folder, null, Modifier.size(20.dp), tone.accentText) },
        iconSolid = false,
        onClick = onOpen,
        modifier = modifier
    )
}
