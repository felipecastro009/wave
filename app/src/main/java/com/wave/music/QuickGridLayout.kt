package com.wave.music

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

/** Home module-local measures matching the approved Editorial reference. */
internal const val QuickGridMaxTracks = 5
internal val QuickGridHeroMinHeight = 100.dp
internal val QuickGridRowMinHeight = 58.dp
/** 48dp menu target + two 5dp paddings = the 58dp compact row reference. */
internal val QuickGridRowVerticalPadding = 5.dp
internal val QuickGridHeroToRowsGap = 9.dp

// Horizontal alignment: the tonal card's own inset is independent from where its controls begin.
// The first cover starts at 24dp and every menu target is centered 36dp from the logical end.
internal val QuickGridBackgroundStartInset = 13.dp
internal val QuickGridBackgroundEndInset = 12.dp
internal val QuickGridHeroContentStartInset = 11.dp
internal val QuickGridHeroContentEndInset = 0.dp
internal val QuickGridHeroVerticalPadding = 11.dp
internal val QuickGridRowStartInset = 24.dp
internal val QuickGridRowEndInset = 12.dp
internal val QuickGridMenuTarget = 48.dp
internal val QuickGridHeroArtSize = 78.dp
internal val QuickGridCompactHeroArtSize = 62.dp
internal val QuickGridRowArtSize = 46.dp

/**
 * The reference h2 has a 13px bottom margin. MisturaSectionTitle already contributes 8dp of its own
 * bottom padding; this module adds only the remaining 5dp, without changing the shared title.
 */
internal val QuickGridTitleToHeroGap = 13.dp
internal val QuickGridTitleRowBottomPadding = 8.dp
internal val QuickGridTitleSpacer = QuickGridTitleToHeroGap - QuickGridTitleRowBottomPadding

internal data class QuickGridPlan(val hero: Track?, val rows: List<Track>) {
    val visible: Boolean get() = hero != null
}

internal fun quickGridPlan(listenedTracks: List<Track>): QuickGridPlan {
    val shown = listenedTracks.take(QuickGridMaxTracks)
    return QuickGridPlan(hero = shown.firstOrNull(), rows = shown.drop(1))
}

/**
 * Height from the top of the hero card to the bottom of the last compact row, including only the
 * single 9dp gap after the card. The global LazyColumn spacing and the section title are outside it.
 */
internal fun quickGridContentHeight(
    heroHeight: Dp,
    rowHeights: List<Dp>,
    heroToRowsGap: Dp = QuickGridHeroToRowsGap
): Dp {
    if (rowHeights.isEmpty()) return heroHeight
    return heroHeight + heroToRowsGap + rowHeights.fold(0.dp) { total, height -> total + height }
}

internal data class QuickGridHorizontalGeometry(
    val artworkLeft: Dp,
    val menuCenterX: Dp
)

/**
 * Physical horizontal positions for the measured cover edge and menu center. The production layout
 * uses logical start/end padding; this helper mirrors the same constants for LTR and RTL checks.
 */
internal fun quickGridHorizontalGeometry(
    hero: Boolean,
    compact: Boolean,
    width: Dp,
    layoutDirection: LayoutDirection
): QuickGridHorizontalGeometry {
    val artworkSize = when {
        hero && compact -> QuickGridCompactHeroArtSize
        hero -> QuickGridHeroArtSize
        else -> QuickGridRowArtSize
    }
    val startInset = if (hero) QuickGridBackgroundStartInset + QuickGridHeroContentStartInset
    else QuickGridRowStartInset
    val endInset = if (hero) QuickGridBackgroundEndInset + QuickGridHeroContentEndInset
    else QuickGridRowEndInset
    val menuCenterFromEnd = endInset + QuickGridMenuTarget / 2f
    val artworkLeft = if (layoutDirection == LayoutDirection.Rtl) width - startInset - artworkSize
    else startInset
    val menuCenterX = if (layoutDirection == LayoutDirection.Rtl) menuCenterFromEnd
    else width - menuCenterFromEnd
    return QuickGridHorizontalGeometry(artworkLeft, menuCenterX)
}
