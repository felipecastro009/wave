package com.wave.music

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal enum class DetailKind {
    Album, Playlist, Artist;

    val heroTitleMaxLines: Int get() = if (this == Album) Int.MAX_VALUE else 2
}

internal val LocalEditorialTones = compositionLocalOf<(Tones) -> Unit> { {} }
internal fun editorialPhotoUnderBars(artist: Boolean, photoLoaded: Boolean, firstVisibleItemIndex: Int): Boolean =
    artist && photoLoaded && firstVisibleItemIndex == 0
/** Internal plumbing: reports when an artist hero photo occupies the top edge (system bars). */
internal val LocalEditorialPhoto = compositionLocalOf<(Boolean) -> Unit> { {} }

@Composable
internal fun adaptiveEditorialTitleStyle(title: String, artist: Boolean): androidx.compose.ui.text.TextStyle {
    val base = MaterialTheme.typography.headlineLarge
    if (artist) return base.copy(fontSize = 32.sp, lineHeight = 36.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.64).sp)
    val len = title.trim().length
    return when {
        len <= 16 -> base.copy(fontSize = 36.sp, lineHeight = 40.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.9).sp)
        len <= 28 -> base.copy(fontSize = 30.sp, lineHeight = 34.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.6).sp)
        else -> base.copy(fontSize = 24.sp, lineHeight = 29.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.4).sp)
    }
}

@Composable
internal fun EditorialDetail(
    title: String,
    kind: DetailKind,
    colors: Tones,
    back: () -> Unit,
    hero: @Composable (Modifier) -> Unit,
    heroTitleStyle: androidx.compose.ui.text.TextStyle? = null,
    heroTitleAlign: TextAlign? = null,
    compactHero: Boolean = false,
    photoLoaded: Boolean = false,
    content: LazyListScope.() -> Unit
) {
    val list = rememberLazyListState()
    val header = rememberCollapsingHeader(list, titleItemIndex = 0, fromRest = compactHero)
    val parent = LocalSurfaceContinuity.current
    val publishTones = LocalEditorialTones.current
    LaunchedEffect(colors) { publishTones(colors) }
    val artist = kind == DetailKind.Artist
    val publishPhoto = LocalEditorialPhoto.current
    val latestPublishPhoto by rememberUpdatedState(publishPhoto)
    // The photo still owns the top edge while the hero item is the first visible list item.
    val photoUnderBars = editorialPhotoUnderBars(artist, photoLoaded, list.firstVisibleItemIndex)
    LaunchedEffect(photoUnderBars) {
        if (artist) latestPublishPhoto(photoUnderBars)
    }
    val edge = parent.copy(upper = colors.surface, lower = colors.container, hero = true)
    // The flying title must use the same style and alignment as the hero's own title slot.
    val heroStyle = heroTitleStyle ?: adaptiveEditorialTitleStyle(title, artist)
    CompositionLocalProvider(LocalSurfaceContinuity provides edge) {
        Box(Modifier.fillMaxSize().background(
            Brush.verticalGradient(
                0f to lerp(colors.surface, colors.accent, .14f),
                .45f to lerp(colors.surface, colors.container, .52f),
                1f to colors.surface
            )
        )) {
            LazyColumn(
                Modifier.fillMaxSize().scrollAwareContinuity(list, DetailHeaderHeight, collapsingHeader = header),
                state = list,
                contentPadding = edge.padding(top = 0.dp, bottom = edge.bottom + 20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                item("hero") { hero(header.heroAnchor()) }
                content()
            }
            AdaptiveCollapsingHeader(
                title = title,
                colors = colors,
                back = back,
                state = header,
                textAlign = heroTitleAlign ?: if (artist) TextAlign.Start else TextAlign.Center,
                heroMaxLines = kind.heroTitleMaxLines,
                heroTitleStyle = heroStyle
            )
        }
    }
}

@Composable
internal fun EditorialHero(
    kind: DetailKind,
    title: String,
    colors: Tones,
    titleModifier: Modifier = Modifier,
    subtitle: String = "",
    metadata: String = "",
    eyebrow: String = "",
    hasArtwork: Boolean = true,
    onSubtitle: (() -> Unit)? = null,
    artwork: @Composable (Modifier, Int) -> Unit
) {
    val artist = kind == DetailKind.Artist
    val topInset = LocalSurfaceContinuity.current.top
    val titleStyle = adaptiveEditorialTitleStyle(title, artist)
    BoxWithConstraints(
        Modifier.fillMaxWidth(),
        contentAlignment = Alignment.Center
    ) {
        val heroWidth = minOf(maxWidth, 560.dp)
        if (artist) {
            val fullBleedHeight = (heroWidth / 1.16f).coerceIn(290.dp, 400.dp)
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                val heroModifier = if (!hasArtwork) {
                    Modifier.width(heroWidth).heightIn(min = topInset + 220.dp)
                } else {
                    Modifier.width(heroWidth).height(fullBleedHeight)
                }
                Box(heroModifier) {
                    if (!hasArtwork) {
                        val initials = remember(title) {
                            title.trim().split(Regex("[\\s\\-]+"))
                                .filter(String::isNotBlank)
                                .take(2)
                                .mapNotNull { it.firstOrNull()?.uppercaseChar() }
                                .joinToString("")
                        }
                        Column(
                            Modifier.fillMaxWidth().background(Brush.verticalGradient(
                                0f to lerp(colors.surface, colors.accent, .18f),
                                .58f to colors.container,
                                1f to colors.surface
                            )).padding(top = topInset + 56.dp, start = 18.dp, end = 18.dp, bottom = 14.dp),
                            verticalArrangement = Arrangement.spacedBy(16.dp)
                        ) {
                            Box(
                                Modifier.align(Alignment.CenterHorizontally)
                                    .size(84.dp)
                                    .clip(CircleShape)
                                    .background(lerp(colors.container, colors.accent, .22f))
                                    .border(1.dp, colors.accent.copy(alpha = .35f), CircleShape),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    initials.ifBlank { "♪" },
                                    color = colors.ink,
                                    style = MaterialTheme.typography.headlineLarge,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                if (eyebrow.isNotBlank()) {
                                    Text(
                                        eyebrow,
                                        color = colors.accent,
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Text(title, titleModifier,
                                    color = colors.ink, style = titleStyle,
                                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                                if (metadata.isNotBlank()) {
                                    Text(metadata, color = colors.ink.copy(alpha = .78f),
                                        style = MaterialTheme.typography.bodySmall,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    } else {
                        artwork(Modifier.fillMaxSize(), 0)
                        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
                            0f to colors.surface.copy(alpha = .34f),
                            .38f to Color.Transparent,
                            .72f to colors.surface.copy(alpha = .80f),
                            1f to colors.surface
                        )))
                        Column(
                            Modifier.align(Alignment.BottomStart).padding(start = 18.dp, end = 18.dp, bottom = 14.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            if (eyebrow.isNotBlank()) {
                                Text(
                                    eyebrow,
                                    color = colors.accent,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Text(title, titleModifier,
                                color = colors.ink, style = titleStyle,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                            if (metadata.isNotBlank()) {
                                Text(metadata, color = colors.ink.copy(alpha = .78f),
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        } else {
            // Option A — Floating Editorial Cover: crisp 1:1 artwork with tonal ambient shadow,
            // clean status-bar legibility in both Light and Dark themes, zero washed-out haze.
            val coverSize = (heroWidth * 0.62f).coerceIn(210.dp, 260.dp)
            val coverShape = RoundedCornerShape(20.dp)
            Column(
                Modifier.width(heroWidth)
                    .padding(top = topInset + 56.dp, start = 22.dp, end = 22.dp, bottom = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Box(
                    Modifier.size(coverSize)
                        .shadow(
                            elevation = 20.dp,
                            shape = coverShape,
                            ambientColor = colors.accent.copy(alpha = .32f),
                            spotColor = colors.ink.copy(alpha = .26f)
                        )
                        .clip(coverShape)
                        .border(0.75.dp, colors.ink.copy(alpha = .10f), coverShape)
                ) {
                    artwork(Modifier.fillMaxSize(), 20)
                }
                Column(
                    Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (eyebrow.isNotBlank()) {
                        Text(
                            eyebrow.uppercase(),
                            color = colors.accent,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                                letterSpacing = 1.1.sp
                            ),
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center
                        )
                    }
                    Text(
                        title,
                        titleModifier,
                        color = colors.ink,
                        style = titleStyle,
                        maxLines = kind.heroTitleMaxLines,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center
                    )
                    if (subtitle.isNotBlank()) {
                        val action = if (onSubtitle == null) Modifier.padding(top = 2.dp)
                        else Modifier.heightIn(min = 48.dp).clickable(role = Role.Button, onClick = onSubtitle)
                            .padding(horizontal = 8.dp)
                        Row(
                            action,
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(7.dp)
                        ) {
                            Box(
                                Modifier.size(7.dp)
                                    .clip(CircleShape)
                                    .background(colors.accent)
                            )
                            Text(
                                subtitle,
                                color = colors.ink.copy(alpha = .88f),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    if (metadata.isNotBlank()) {
                        Text(
                            metadata,
                            color = colors.ink.copy(alpha = .68f),
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center
                        )
                    }

                }
            }
        }
    }
}
