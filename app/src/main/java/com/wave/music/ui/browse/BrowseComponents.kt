package com.wave.music

import androidx.annotation.StringRes
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.foundation.Image
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.painterResource
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.activity.compose.BackHandler
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.async
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch


@Composable
internal fun SectionTitle(title: String, colors: Tones = Neutral, maxLines: Int = 1) {
    Text(
        title,
        Modifier.padding(start = SpacingTokens.x20, end = SpacingTokens.x20, top = SpacingTokens.x16, bottom = SpacingTokens.x6).semantics { heading() },
        color = colors.ink,
        style = WaveTitleSection,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis
    )
}

@Composable
internal fun SearchMoodCard(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    background: Color,
    contentColor: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(SpacingTokens.x18)
    Column(
        modifier.heightIn(min = 76.dp)
            .tactilePress(interaction, .97f)
            .clip(shape)
            .background(background)
            .border(1.dp, contentColor.copy(alpha = .14f), shape)
            .clickable(interactionSource = interaction, indication = ripple(), role = androidx.compose.ui.semantics.Role.Button, onClick = onClick)
            .padding(horizontal = SpacingTokens.x14, vertical = SpacingTokens.x12),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Icon(icon, null, Modifier.size(SpacingTokens.x20), contentColor)
        Text(
            label,
            color = contentColor,
            style = MaterialTheme.typography.titleSmall.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
internal fun Filters(labels: List<String>, selected: String, tones: Tones = LocalScreenTones.current,
    icons: List<androidx.compose.ui.graphics.vector.ImageVector> = emptyList(),
    selections: Set<String>? = null, onChange: (String) -> Unit
) {
    LazyRow(
        modifier = Modifier.horizontalEdgeFade(),
        contentPadding = PaddingValues(horizontal = SpacingTokens.x24),
        horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x8)
    ) {
        itemsIndexed(labels, key = { _, title -> title }) { index, title ->
            val icon = icons.getOrNull(index)
            val isSelected = selections?.contains(title) ?: (title == selected)
            WaveChip(
                label = title,
                selected = isSelected,
                onClick = { onChange(title) },
                icon = icon,
                tones = tones
            )
        }
    }
}

@Composable
internal fun RecordCaption(record: Record, route: String, open: (String) -> Unit, colors: Tones = Neutral) {
    Column(Modifier.fillMaxWidth().clickable { open(route) }.padding(top = SpacingTokens.x6, bottom = SpacingTokens.x4)) {
        Text(record.name.ifBlank { stringResource(R.string.home_release_untitled) },
            color = colors.ink, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(record.artist.ifBlank { stringResource(R.string.unknown_artist) },
            color = colors.ink.copy(alpha = .72f), style = MaterialTheme.typography.bodySmall, maxLines = 1,
            overflow = TextOverflow.Ellipsis)
    }
}

@Composable
internal fun RecordRow(
    record: Record, route: String, open: (String) -> Unit, subtitle: String,
    title: String = record.name, artworkKey: String? = null
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable { open(route) }.padding(horizontal = SpacingTokens.x16, vertical = SpacingTokens.x6),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x12)
    ) {
        if ((route.startsWith("mb-") || route.startsWith("ytm-")) && record.artworkUrl == null) {
            PlaybackArtwork(null, Modifier.size(52.dp), SpacingTokens.x10, FloatingTokens.missingArtwork)
        } else Cover(record, Modifier.size(52.dp), 10, sharedKey = artworkKey)
        Column(Modifier.weight(1f)) {
            Text(title, color = Neutral.ink, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, color = NeutralMuted, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Library row subtitle in "Type · detail" form; just [kindOnly] when the detail is blank. */
internal fun collectionSubtitle(detail: String, typed: String, kindOnly: String): String =
    if (detail.isBlank()) kindOnly else typed

@Composable
internal fun collectionSubtitle(detail: String, @StringRes typedRes: Int, @StringRes kindRes: Int): String =
    collectionSubtitle(detail, if (detail.isBlank()) "" else stringResource(typedRes, detail), stringResource(kindRes))

/** Genre tile background and label color: the genre color softened toward the page, nudged until the label reaches 4.5:1. */
internal fun genreTileColors(argb: Long, light: Boolean, surface: Color): Pair<Color, Color> {
    val base = Color(argb)
    var step = if (light) .35f else .55f
    var bg = lerp(base, surface, step)
    while (step < 1f && contrast(readableOn(bg), bg) < 4.5f) {
        step = minOf(1f, step + .05f)
        bg = lerp(base, surface, step)
    }
    return bg to readableOn(bg)
}

// Visible data-source label in Buscar: MusicBrainz attribution, loading or simulated-catalog fallback.
@Composable
internal fun SourceNote(text: String, colors: Tones = Neutral) {
    Text(text, Modifier.padding(horizontal = SpacingTokens.x16, vertical = SpacingTokens.x4),
        style = MaterialTheme.typography.bodySmall, color = colors.ink.copy(alpha = .76f))
}

@Composable
internal fun TrackMenu(
    track: Track, model: MusicModel, saved: Set<String>, colors: Tones, open: ((String) -> Unit)?,
    downloaded: Boolean? = null,
    onRemoveFromPlaylist: (() -> Unit)? = null
) {
    var expanded by remember { mutableStateOf(false) }
    TrackAction(Icons.Default.MoreVert, stringResource(R.string.options_for, track.title), colors.ink) { expanded = true }
    if (expanded) {
        TrackActionsSheet(
            track = track,
            model = model,
            saved = saved,
            colors = colors,
            open = open,
            downloaded = downloaded,
            onRemoveFromPlaylist = onRemoveFromPlaylist,
            onDismiss = { expanded = false }
        )
    }
}
